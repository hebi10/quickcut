"""Offline audit of every paired export from the synthetic Android 30 fps benchmark."""
from array import array
from collections import Counter
import csv
import hashlib
import itertools
import json
import os
from pathlib import Path
import re
from statistics import median
import subprocess
import sys

# Half-open frame indices match the 30 fps generated inputs. Closed IDRs every 60 frames.
CUTS = {k: [(21, 261)] for k in ("single", "fullhd", "mute", "hevc", "hdr")}
CUTS.update(aligned=[(60, 240)], multi=[(21, 111), (141, 261)])
ENGINES = ("current", "own")
METADATA = ("codec_name", "width", "height", "pix_fmt", "color_space",
            "color_primaries", "color_transfer", "color_range")


def run(*args):
    proc = subprocess.run(args, capture_output=True, timeout=100)
    if proc.returncode:
        raise RuntimeError(f"{args[0]} failed: {proc.stderr.decode(errors='replace')[-600:]}")
    return proc


def probe(path):
    raw = json.loads(run("ffprobe", "-v", "error", "-of", "json", "-show_entries",
                         "format=size,duration:stream=codec_type,start_time,duration,profile,"
                         "sample_rate,channels," + ",".join(METADATA), path).stdout)
    video, = (s for s in raw["streams"] if s["codec_type"] == "video")
    return {"video": video, "audio": [s for s in raw["streams"] if s["codec_type"] == "audio"],
            "size": int(raw["format"]["size"]), "ms": float(raw["format"]["duration"]) * 1000}


def packets(path):
    raw = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_data",
                         "-show_entries", "stream=codec_name,extradata:packet=pts_time,pos,size",
                         "-of", "json", path).stdout)
    stream = raw["streams"][0]
    codec = stream["codec_name"]
    config = bytes.fromhex("".join(
        line.split(":", 1)[1].strip().split("  ", 1)[0]
        for line in stream["extradata"].splitlines() if line.strip()
    ))
    width = (config[{"h264": 4, "hevc": 21}[codec]] & 3) + 1
    if config[0] != 1 or width == 3:
        raise ValueError("Unsupported MP4 codec configuration")
    samples = []
    with path.open("rb") as media:
        for packet in raw["packets"]:
            media.seek(int(packet["pos"]))
            size = int(packet["size"])
            data = media.read(size)
            cursor, slices = 0, []
            while cursor < size:
                n = int.from_bytes(data[cursor:cursor + width], "big")
                cursor += width
                if not n or cursor + n > len(data):
                    raise ValueError("Invalid NAL length")
                nal = data[cursor:cursor + n]
                cursor += n
                # Ignore parameter sets and SEI, but include the complete slice headers.
                vcl = ((nal[0] >> 1) & 63) <= 31 if codec == "hevc" else 1 <= (nal[0] & 31) <= 5
                if vcl:
                    slices.append(hashlib.sha256(nal).digest())
            if not slices:
                raise ValueError("No VCL in video sample")
            samples.append((round(float(packet["pts_time"]) * 1e6), slices))
    return sorted(samples, key=lambda x: x[0])


def decode(path):
    raw = run("ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:v:0",
              "-fps_mode", "passthrough", "-f", "framemd5", "-").stdout
    hashes = [line.split(b",")[-1].strip() for line in raw.splitlines()
              if line and not line.startswith(b"#")]
    if not hashes:
        raise ValueError("No decoded frames")
    return hashes


def thumbnails(path):
    raw = run("ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:v:0",
              "-vf", "scale=64:36:flags=area,format=gray", "-fps_mode", "passthrough",
              "-f", "rawvideo", "-").stdout
    return [raw[i:i + 2304] for i in range(0, len(raw), 2304)]


def splice_check(selected, intact, source, output):
    # Near every transition, a duplicated picture can have a different decoded
    # hash after encoding. Report strong nearest-neighbor offsets separately.
    boundaries = {0, len(selected)}
    for i in range(1, len(selected)):
        prev, frame = selected[i-1:i+1]
        if prev + 1 != frame or (prev in intact) != (frame in intact) or frame % 60 == 0:
            boundaries.add(i)
    probes = {i for b in boundaries for i in range(max(0, b-2), min(len(selected), b+2))}
    suspects = []
    for i in sorted(probes):
        target = selected[i]
        distances = {n: sum(abs(a - b) for a, b in zip(output[i], source[n]))
                     for n in range(max(0, target-2), min(len(source), target+3))}
        best = min(distances, key=distances.get)
        if best != target and distances[best] < 0.8 * distances[target]:
            suspects.append({"output": i, "expected": target, "nearest": best})
    return dict(probeCount=len(probes), potentialOffsets=suspects)


def quality(source, path, cuts):
    select = "+".join(f"between(n,{lo},{hi - 1})" for lo, hi in cuts)
    split = "settb=1/30,setpts=N,split=2"
    graph = (f"[0:v:0]select='{select}',{split}[a][b];[1:v:0]{split}[x][y];"
             "[x][a]psnr[p];[y][b]ssim[s]")
    log = run("ffmpeg", "-hide_banner", "-nostats", "-xerror", "-i", source, "-i", path,
              "-filter_complex", graph, "-map", "[p]", "-map", "[s]", "-f", "null", "-").stderr.decode()
    psnr = re.search(r"average:([0-9.]+|inf)", log)
    ssim = re.search(r"All:(-?[0-9.]+)", log)
    if not psnr or not ssim:
        raise ValueError("Missing PSNR or SSIM")
    return {"psnrDb": "inf" if psnr[1] == "inf" else float(psnr[1]), "ssim": float(ssim[1])}


def tones(path, cuts):
    pcm = array("h", run("ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:a:0",
                         "-ac", "1", "-ar", "16000", "-f", "s16le", "-").stdout)
    if sys.byteorder == "big":
        pcm.byteswap()
    offset, probes, failed = 0, 0, []
    for lo, hi in cuts:
        # Each generated tone lasts two seconds. Avoid windows crossing a tone change or splice.
        for i in range(lo + 3, hi - 5, 6):
            if not 3 <= i % 60 <= 54:
                continue
            at = round((offset + i - lo) * 16000 / 30)
            window = pcm[at:at + 1600]
            hz = sum(a < 0 <= b for a, b in zip(window, window[1:])) * 10
            probes += 1
            if len(window) != 1600 or abs(hz - 440 - 220 * (i // 60)) > 30:
                failed.append(round(at / 16))
        offset += hi - lo
    return dict(probes=probes, failedAtMs=failed, pcmMs=len(pcm) / 16)


def audit(source, src, pictures, compressed, luma, row, path):
    case = row["case"]
    cuts = CUTS[case]
    selected = [i for lo, hi in cuts for i in range(lo, hi)]
    reference = [pictures[i] for i in selected]
    expected = len(reference)
    duration = expected * 1000 / 30
    notes = row["notes"]
    out = row["output"] = probe(path)
    changed = [k for k in METADATA if src["video"].get(k) != out["video"].get(k)]
    if changed:
        notes.append("metadata " + ",".join(changed))
    video = out["video"]
    start = float(video["start_time"]) * 1000
    length = float(video["duration"]) * 1000
    if max(abs(length - duration), abs(out["ms"] - duration)) > 1000 / 30:
        notes.append("duration drift > one frame")
    if len(out["audio"]) != (0 if case == "mute" else 1):
        notes.append("audio track count")
    elif out["audio"]:
        track = out["audio"][0]
        skew = float(track["start_time"]) * 1000 - start
        row["avStartMs"] = round(skew, 2)
        row["avEndMs"] = round(skew + float(track["duration"]) * 1000 - length, 2)
        if max(abs(skew), abs(row["avEndMs"])) > 1000 / 30:
            notes.append("A/V skew > one frame")
        audio = row["tones"] = tones(path, cuts)
        if audio["failedAtMs"] or abs(audio["pcmMs"] - duration) > 1000 / 30:
            notes.append("audio tone or PCM length")
    decoded = decode(path)
    actual = packets(path)
    row.update(expected=expected, frames=len(decoded), packets=len(actual))
    if len(actual) != expected or len(decoded) != expected:
        notes.append("frame count")
        return
    row["maxPtsErrorUs"] = max(abs(t - round(i * 1e6 / 30)) for i, (t, _) in enumerate(actual))
    if row["maxPtsErrorUs"] > 1000:
        notes.append("timestamp deviation > 1ms")
    row["duplicates"] = [i for i in range(1, expected)
                         if decoded[i] == decoded[i-1] and reference[i] != reference[i-1]]
    if row["duplicates"]:
        notes.append("unexpected repeated pictures")
    # All complete GOPs included in the cut, including the second range of multi.
    intact = {i for lo, hi in cuts for i in range((lo + 59) // 60 * 60, hi // 60 * 60)}
    copied = [j for j, i in enumerate(selected) if i in intact]
    row["fullGopFrames"] = len(copied)
    row["sameVcl"] = sum(compressed[selected[j]][1] == actual[j][1] for j in copied)
    row["sameGopPixels"] = sum(reference[j] == decoded[j] for j in copied)
    if min(row["sameVcl"], row["sameGopPixels"]) != len(copied):
        notes.append("full GOP changed")
    row["samePixels"] = sum(a == b for a, b in zip(reference, decoded))
    if not set(changed).intersection(("width", "height", "pix_fmt")):
        row.update(quality(source, path, cuts))
        row["splices"] = splice_check(selected, intact, luma, thumbnails(path))
        if row["splices"]["potentialOffsets"]:
            notes.append("possible boundary shift")


def main(results, fixtures):
    bench, = results.rglob("bench.csv")
    with bench.open(encoding="utf-8-sig", newline="") as stream:
        rows = list(csv.DictReader(stream))
    rounds = ("1", "2", "3")
    slots = Counter((r["case"], r["engine"], r["round"]) for r in rows)
    expected = Counter(itertools.product(CUTS, ENGINES, rounds))
    missing = []
    if slots != expected:
        missing.append(f"missing: {expected - slots}, extra: {slots - expected}")
    outputs = {}
    for path in results.rglob("*.mp4"):
        outputs.setdefault(path.name, []).append(path)
    used = Counter(r["file"] for r in rows if r["file"])
    if any(count != 1 for count in used.values()) or set(used) != set(outputs):
        missing.append("Repeated file references or unclaimed MP4 outputs")
    report = {"missing": missing, "trials": rows, "cases": {}}
    summary = [
        "## QuickCut 자체 엔진 비교",
        "시간은 캐시 파일 생성과 Android 검증을 마친 회차의 중앙값이며 갤러리 저장은 제외합니다. "
        "화질은 원본에서 선택한 프레임과 비교합니다. 파일을 만들지 않은 지원 제외는 성공 횟수에 넣지 않습니다.",
        "",
        "|입력|경로|파일 반환|이상 없음|시간 ms|SSIM 중앙값|전체 GOP VCL 일치 최솟값|비고|",
        "|---|---|---|---|---|---|---|---|",
    ]
    for case, cuts in CUTS.items():
        item = report["cases"][case] = {"sourceRangesFrames": cuts}
        source = fixtures / (case + ".mp4")
        try:
            src = item["input"] = probe(source)
            pictures = decode(source)
            compressed = packets(source)
            luma = thumbnails(source)
            if (len(pictures), len(compressed), len(luma)) != (300, 300, 300):
                raise ValueError("Unexpected fixture length")
            if any(abs(t - round(i * 1e6 / 30)) > 1000 for i, (t, _) in enumerate(compressed)):
                raise ValueError("Unexpected fixture PTS")
        except (OSError, RuntimeError, ValueError, KeyError, IndexError, subprocess.SubprocessError) as exc:
            missing.append(f"{case} reference: {exc}")
            continue
        for engine in ENGINES:
            trials = sorted((r for r in rows if r["case"] == case and r["engine"] == engine),
                            key=lambda r: r["round"])
            times = {}
            for r in trials:
                notes = r["notes"] = []
                if bool(r["file"]) == bool(r["error"]):
                    missing.append(f"{case}/{engine}/{r['round']} ambiguous result")
                    notes.append("invalid record")
                elif r["error"]:
                    rejected = (case == "hdr" and engine == "own"
                                and re.search(r"unsupported|rejected|HdrBoundaryException", r["error"], re.I))
                    notes.append("unsupported" if rejected else "export failed")
                elif len(outputs.get(r["file"], [])) != 1:
                    missing.append(f"Expected exactly one file: {r['file']}")
                    notes.append("file count")
                else:
                    times[r["round"]] = int(r["elapsedMs"])
                    try:
                        audit(source, src, pictures, compressed, luma, r, outputs[r["file"]][0])
                    except (OSError, RuntimeError, ValueError, KeyError, IndexError,
                            subprocess.SubprocessError) as exc:
                        notes.append("audit failed")
                        r["auditError"] = str(exc)
                        missing.append(f"{r['file']}: {exc}")
                print("TRIAL", json.dumps(r, ensure_ascii=False), flush=True)
            scores = [r["ssim"] for r in trials if "ssim" in r]
            matches = [r for r in trials if "sameVcl" in r]
            seen = sorted({n for r in trials for n in r["notes"]})
            stats = item[engine] = {
                "timesMs": times,
                "medianMs": median(times.values()) if times else None,
                "noIssues": sum(not r["notes"] for r in trials),
                "ssimMedian": median(scores) if scores else None,
                "ssimCount": len(scores),
                "sameVclMin": min((r["sameVcl"] for r in matches), default=None),
                "notes": seen,
            }
            vcl = f"{stats['sameVclMin']}/{matches[0]['fullGopFrames']}" if matches else "—"
            summary.append(f"|{case}|{engine}|{len(times)}/{len(rounds)}|{stats['noIssues']}|"
                           f"{stats['medianMs'] or '—'}|{stats['ssimMedian'] if scores else '—'}|"
                           f"{vcl}|{', '.join(seen) or '—'}|")
        current, own = (item[e] for e in ENGINES)
        a, b = current["timesMs"], own["timesMs"]
        item["pairedTimeRatios"] = {k: round(b[k] / a[k], 3) for k in rounds if a.get(k) and k in b}
        if len(item["pairedTimeRatios"]) == len(rounds):
            item["ownOverCurrentMs"] = round(own["medianMs"] / current["medianMs"], 3)
        print("CASE", case, json.dumps(item, ensure_ascii=False), flush=True)
    summary.extend(["", "audit.json에 회차별 품질, 음성 신호 및 시간 오차를 기록했습니다. 경계 이동 의심 표시는 주변 두 프레임까지 축소 영상으로 비교한 참고값입니다. "
                    "이 실험은 실제 기기의 재생 호환성이나 배포 적합성을 보장하지 않습니다."])
    decode_file = bench.parent / "android-decode.txt"
    decoded = decode_file.read_text().splitlines() if decode_file.is_file() else []
    expected_decodes = Counter(Path(r["file"]).stem for r in rows if r["file"] and r["round"] == "1")
    if Counter(line.partition(" ")[0] for line in decoded) != expected_decodes:
        missing.append("Incomplete Android decoder report")
    if any(not line.endswith("ok=true") for line in decoded if "-own-" in line):
        missing.append("Android playback regression")
    for case in CUTS:
        if case == "hdr" and all(r["error"] == "HdrBoundaryException" for r in rows
                                 if r["case"] == case and r["engine"] == "own"):
            continue  # A separate mandatory device probe verifies the exact capability error.
        own = report["cases"].get(case, {}).get("own", {})
        if own.get("noIssues") != 3 or own.get("ssimCount") != 3:
            missing.append(f"{case}: incomplete or invalid platform exports {own.get('notes')}")
    report["androidDecode"] = decoded
    for line in decoded:
        print("PLAYBACK", line, flush=True)
    summary.extend(["", "### Android sequential playback probe", "", "~~~", *decoded, "~~~"])
    if missing:
        summary.append("측정 근거가 불완전합니다. audit.json의 missing 항목을 확인하세요.")
    (results / "audit.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n",
                                        encoding="utf-8")
    print("\n".join(summary))
    if destination := os.getenv("GITHUB_STEP_SUMMARY"):
        with open(destination, "a", encoding="utf-8") as output:
            print("\n".join(summary), file=output)
    if missing:
        raise SystemExit("Incomplete evidence: " + str(missing))


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
