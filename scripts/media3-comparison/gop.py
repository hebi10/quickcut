"""Check the first successful MP4 per engine against one complete source GOP."""

import csv
import hashlib
import json
import subprocess
import sys
from fractions import Fraction
from pathlib import Path


CASES = ("aligned", "single", "multi", "hevc", "hdr", "mute", "fullhd")
TOLERANCE_US = 1_000


def vcl_hashes(packet, codec, width):
    # MP4 length-prefixed samples. Exclude parameter sets and SEI, not slice headers.
    hashes = []
    cursor = 0
    while cursor < len(packet):
        size = int.from_bytes(packet[cursor:cursor + width], "big")
        cursor += width
        if not size or cursor + size > len(packet):
            raise ValueError("Invalid NAL length")
        nal = packet[cursor:cursor + size]
        cursor += size
        vcl = ((nal[0] >> 1) & 63) <= 31 if codec == "hevc" else 1 <= (nal[0] & 31) <= 5
        if vcl:
            hashes.append(hashlib.sha256(nal).hexdigest())
    if not hashes:
        raise ValueError("No VCL data in video sample")
    return hashes


def gop(path, start):
    probe = subprocess.run([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_data",
        "-show_entries", "stream=codec_name,time_base,extradata:packet=pts,pos,size",
        "-of", "json", str(path),
    ], capture_output=True, check=True, timeout=60)
    data = json.loads(probe.stdout)
    stream = data["streams"][0]
    codec = stream["codec_name"]
    # Read lengthSizeMinusOne from avcC or hvcC, since ffprobe exposes the
    # raw sample offsets and the container may use 1, 2 or 4 byte lengths.
    config = bytes.fromhex("".join(
        line.split(":", 1)[1].strip().split("  ", 1)[0]
        for line in stream["extradata"].splitlines() if line.strip()
    ))
    width = (config[{"h264": 4, "hevc": 21}[codec]] & 3) + 1
    if config[0] != 1 or width == 3:
        raise ValueError("Unsupported AVC/HEVC configuration")
    tick = Fraction(stream["time_base"]) * 1_000_000
    frames = []
    with path.open("rb") as media:
        for packet in data["packets"]:
            pts = round(int(packet["pts"]) * tick)
            # Retain a frame up to 1 ms early, but not the next GOP's first frame.
            if not start - TOLERANCE_US <= pts < start + 2_000_000 - TOLERANCE_US:
                continue
            media.seek(int(packet["pos"]))
            size = int(packet["size"])
            payload = media.read(size)
            if len(payload) != size:
                raise ValueError("Truncated MP4 sample")
            frames.append((pts, vcl_hashes(payload, codec, width)))
    return codec, sorted(frames, key=lambda frame: frame[0])


def compare(source, output, case):
    start = 6_000_000 if case == "multi" else 4_000_000
    # Multi retains 0.7–3.7 s followed by 4.7–8.7 s.
    offset = {"aligned": 2_000_000, "multi": 1_700_000}.get(case, 700_000)
    src_codec, before = gop(source, start)
    dst_codec, after = gop(output, start - offset)
    result = dict(sourceStartUs=start, outputStartUs=start - offset,
                  sourceCodec=src_codec, outputCodec=dst_codec,
                  sourceFrames=len(before), outputFrames=len(after))
    if len(before) != 60 or len({pts for pts, _ in before}) != 60:
        return dict(result, status="unassessed", reason="invalid reference GOP")
    if len(after) != 60:
        return dict(result, status="different", reason="frame count")
    delta = max(abs(a - offset - b) for (a, _), (b, _) in zip(before, after))
    matches = sum(x == y for (_, x), (_, y) in zip(before, after))
    same = src_codec == dst_codec and delta <= TOLERANCE_US and matches == 60
    return dict(result, status="identical" if same else "different",
                matchingVclFrames=matches, maxPtsErrorUs=delta)


def main(results, fixtures):
    bench, = results.rglob("bench.csv")
    with bench.open(encoding="utf-8-sig", newline="") as stream:
        rows = list(csv.DictReader(stream))
    report = []
    for case in CASES:
        for engine in ("current", "media3"):
            row = next((r for r in rows if r["case"] == case and r["engine"] == engine
                        and not r["error"].strip() and r["file"].strip()), None)
            item = dict(case=case, engine=engine, status="unassessed")
            if row is None:
                item["reason"] = "no successful export"
            else:
                item.update(file=row["file"], round=row["round"])
                try:
                    output, = results.rglob(row["file"])
                    item.update(compare(fixtures / (case + ".mp4"), output, case))
                except (OSError, ValueError, KeyError, IndexError, ZeroDivisionError,
                        subprocess.SubprocessError) as error:
                    item["reason"] = str(error)
            report.append(item)
            print(json.dumps(item, ensure_ascii=False))
    (results / "gop.json").write_text(
        json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
