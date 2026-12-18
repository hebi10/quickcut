#!/usr/bin/env python3
"""Compare the paired Android exports with the exact selected frames of the 30 fps fixtures."""
from array import array
import csv
import json
import os
import re
import statistics
import subprocess
import sys
from pathlib import Path

CUTS = {
    "aligned": [(2000, 8000)],
    "single": [(700, 8700)],
    "multi": [(700, 3700), (4700, 8700)],
    "hevc": [(700, 8700)],
    "hdr": [(700, 8700)],
    "fullhd": [(700, 8700)],
    "mute": [(700, 8700)],
}
ENGINES = ("current", "media3")
ROUNDS = {"1", "2", "3"}
VIDEO_FIELDS = ("codec_name", "width", "height", "pix_fmt", "color_primaries",
                "color_transfer", "color_space", "color_range")


def run(*command):
    result = subprocess.run(command, capture_output=True, text=True, timeout=90)
    if result.returncode:
        raise RuntimeError(f"{command[0]} failed: {result.stderr[-300:]}")
    return result


def probe(path):
    raw = json.loads(run(
        "ffprobe", "-v", "error", "-of", "json", "-show_entries",
        "format=size,duration:stream=codec_type,start_time,duration,avg_frame_rate,"
        "bits_per_raw_sample,profile," + ",".join(VIDEO_FIELDS), path,
    ).stdout)
    video = next(s for s in raw["streams"] if s["codec_type"] == "video")
    audio = [s for s in raw["streams"] if s["codec_type"] == "audio"]
    return {"video": video, "audio": audio, "size": int(raw["format"]["size"]),
            "durationMs": round(float(raw["format"]["duration"]) * 1000, 2)}


def hashes(path, select="null"):
    # One independent hash for each decoded picture. No frame-rate conversion.
    output = run("ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:v:0",
                 "-vf", select, "-fps_mode", "passthrough", "-f", "framemd5", "-").stdout
    values = [line.split(",")[-1].strip() for line in output.splitlines() if line and not line.startswith("#")]
    if not values:
        raise ValueError("No decoded frames")
    return values


def metrics(source, output, select, count):
    # Normalize timestamps to frame index only AFTER selecting the original half-open intervals.
    normalize = f"trim=end_frame={count},settb=1/30,setpts=N,split=2"
    graph = (f"[0:v:0]{select},{normalize}[r1][r2];"
             f"[1:v:0]{normalize}[v1][v2];"
             "[v1][r1]psnr[p];[v2][r2]ssim[s]")
    log = run("ffmpeg", "-hide_banner", "-nostats", "-xerror", "-i", source, "-i", output,
              "-filter_complex", graph, "-map", "[p]", "-map", "[s]", "-f", "null", "-").stderr
    psnr = re.search(r"average:([0-9.]+|inf)", log)
    ssim = re.search(r"All:(-?[0-9.]+)", log)
    if not psnr or not ssim:
        raise ValueError("Missing PSNR or SSIM")
    return {"psnrDb": "inf" if psnr[1] == "inf" else round(float(psnr[1]), 3),
            "ssim": float(ssim[1])}


def check_tones(path, intervals):
    # 100 ms probes, skipping 100 ms around cuts and source tone changes.
    pcm = array("h", subprocess.check_output(
        ["ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:a:0",
         "-ac", "1", "-ar", "16000", "-f", "s16le", "-"], timeout=60))
    if sys.byteorder == "big":
        pcm.byteswap()
    offset = 0
    failures = []
    probes = 0
    for start, stop in intervals:
        for t in range(start + 100, stop - 199, 200):
            if not 100 <= t % 2000 <= 1800:
                continue
            at = offset + t - start
            sample = pcm[at * 16:(at + 100) * 16]
            hz = sum(a < 0 <= b for a, b in zip(sample, sample[1:])) * 10
            expected = 440 + 220 * (t // 2000)
            probes += 1
            if len(sample) != 1600 or abs(hz - expected) > 30:
                failures.append(at)
        offset += stop - start
    return {"probes": probes, "failedAtMs": failures}


def analyze(case, rows, files, source, reference, original, select):
    good = [r for r in rows if not r["error"] and r["file"]]
    result = {
        "successes": len(good), "attempts": len(rows),
        "methods": sorted({r["method"] for r in good}),
        "errors": [r["error"] for r in rows if r["error"]],
        "notes": [],
    }
    notes = result["notes"]
    if len(rows) != len(ROUNDS) or {r["round"] for r in rows} != ROUNDS:
        notes.append("회차 누락 또는 중복")
    if any(bool(r["file"]) == bool(r["error"]) for r in rows):
        notes.append("파일명 또는 실패 사유 기록 오류")
    if not good:
        return result
    times = [int(r["elapsedMs"]) for r in good]
    result.update(elapsedMs=times, medianMs=statistics.median(times))
    for row in good:
        if len(files.get(row["file"], [])) != 1:
            notes.append(f"파일 누락 또는 중복 ({row['round']}회차)")
    sample = good[0]["file"]
    if len(files.get(sample, [])) != 1:
        return result
    output = files[sample][0]
    exported = probe(output)
    result.update(sample=sample, output=exported)
    src, dst = original["video"], exported["video"]
    expected_ms = sum(b - a for a, b in CUTS[case])
    result["durationDeltaMs"] = round(exported["durationMs"] - expected_ms, 2)
    if abs(result["durationDeltaMs"]) > 1000 / 30:
        notes.append("길이 차이 1프레임 초과")
    if bool(exported["audio"]) != (case != "mute" and bool(original["audio"])):
        notes.append("오디오 유무 불일치")
    elif exported["audio"]:
        result["tones"] = check_tones(output, CUTS[case])
        if result["tones"]["failedAtMs"]:
            notes.append("오디오 주파수 불일치")
    changed = [f for f in VIDEO_FIELDS if src.get(f) != dst.get(f)]
    if changed:
        notes.append("변경 " + ",".join(changed))
    frames = hashes(output)
    result["frames"] = len(frames)
    comparable = not any(k in changed for k in ("width", "height", "pix_fmt"))
    if len(reference) != len(frames):
        notes.append("프레임 수 불일치")
    if comparable:
        n = min(len(reference), len(frames))
        result["comparedFrames"] = n
        result["identicalFrames"] = sum(a == b for a, b in zip(reference, frames))
        result["identicalPercent"] = round(result["identicalFrames"] * 100 / n, 2)
        try:
            result.update(metrics(source, output, select, n))
        except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired) as exc:
            result["metricError"] = str(exc)
            notes.append("PSNR/SSIM 측정값 누락")
    else:
        notes.append("픽셀 형식 또는 해상도가 달라 화질 점수 제외")
    return result


def main(results, fixtures):
    manifests = list(results.rglob("bench.csv"))
    if len(manifests) != 1:
        raise ValueError(f"Expected exactly one bench.csv, found {len(manifests)}")
    with manifests[0].open(encoding="utf-8-sig", newline="") as stream:
        rows = list(csv.DictReader(stream))
    files = {}
    for path in results.rglob("*.mp4"):
        files.setdefault(path.name, []).append(path)
    report = {}
    issues = []
    if any(r["case"] not in CUTS or r["engine"] not in ENGINES for r in rows):
        issues.append("Unknown case or engine")
    lines = [
        "## QuickCut 내보내기 실측",
        "성공한 회차만 시간 중앙값에 반영합니다. 화질은 첫 성공본과 원본 절단 구간을 표시 순서로 비교합니다. "
        "프레임 수가 다르면 짧은 쪽까지만 비교하며 경계 이동도 점수에 영향을 줍니다. "
        "색상·HDR 메타데이터나 음성 동기화가 보존되었다는 증거로 사용할 수 없습니다.",
        "",
        "| 입력 | 경로 | 성공 | 중앙값 ms | 처리 방식 | 프레임 | 길이 차 ms | PSNR dB | SSIM | 동일 프레임 % | 비고 |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for case, intervals in CUTS.items():
        source = fixtures / (case + ".mp4")
        select = "select='" + "+".join(
            f"between(n,{a * 30 // 1000},{b * 30 // 1000 - 1})" for a, b in intervals
        ) + "'"
        item = report[case] = {"cutsMs": intervals}
        try:
            item["source"] = probe(source)
            reference = hashes(source, select)
            item["expectedFrames"] = len(reference)
            if len(reference) != sum((b - a) * 30 // 1000 for a, b in intervals):
                raise ValueError("Unexpected source frame count")
        except (OSError, ValueError, RuntimeError, StopIteration, KeyError, subprocess.TimeoutExpired) as exc:
            issues.append(f"{case} source: {exc}")
            continue
        for engine in ENGINES:
            data = [r for r in rows if r["case"] == case and r["engine"] == engine]
            try:
                info = analyze(case, data, files, source, reference, item["source"], select)
            except (OSError, ValueError, RuntimeError, StopIteration, KeyError, subprocess.TimeoutExpired) as exc:
                issues.append(f"{case} {engine}: {exc}")
                continue
            item[engine] = info
            if info["successes"] != len(ROUNDS) or info["notes"]:
                issues.append(f"{case} {engine}: see notes and errors")
            fields = [case, engine, f'{info["successes"]}/{len(ROUNDS)}', info.get("medianMs", "-"),
                      ", ".join(info["methods"]) or "-", f'{info.get("frames", "-")}/{len(reference)}',
                      info.get("durationDeltaMs", "-"), info.get("psnrDb", "-"),
                      info.get("ssim", "-"), info.get("identicalPercent", "-"),
                      "; ".join(info["notes"] + info["errors"]) or "—"]
            lines.append("| " + " | ".join(str(f).replace("|", "/").replace("\n", " ") for f in fields) + " |")
            print("BENCH", json.dumps({"case": case, "engine": engine, "expectedFrames": len(reference),
                                       **info}, ensure_ascii=False), flush=True)
        baseline = item.get("current", {}).get("medianMs")
        candidate = item.get("media3", {}).get("medianMs")
        if baseline and candidate:
            ratio = round(candidate / baseline, 3)
            item["media3OverCurrentMs"] = ratio
            print(f"RATIO {case} media3/current={ratio}")
    (results / "comparison.json").write_text(
        json.dumps({"results": report, "issues": issues}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    if issues:
        lines.extend(["", "실패, 누락 또는 출력 차이가 있습니다. comparison.json에서 확인하세요."])
        for issue in issues:
            print("CHECK", issue)
    print("\n".join(lines))
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a", encoding="utf-8") as stream:
            print("\n".join(lines), file=stream)
    # A completed comparison is evidence, not an automatic release decision.
    if len(rows) != len(CUTS) * len(ENGINES) * len(ROUNDS) or any(
        engine not in item or any("누락" in n or "기록 오류" in n for n in item[engine]["notes"])
        for item in report.values() for engine in ENGINES
    ):
        raise SystemExit("Incomplete comparison evidence")


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
