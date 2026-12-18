"""Additional strict checks for long sources and 10-bit output, independent of thumbnail support."""
from pathlib import Path
import csv
import json
from statistics import median
import sys

from audit import audit, decode, packets, probe, run, thumbnails, tones


def hdr_metadata(path):
    frame = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0",
                           "-read_intervals", "%+#10", "-show_frames", "-of", "json", path).stdout)
    return [s for s in frame["frames"][0].get("side_data_list", [])
            if s["side_data_type"] in {"Mastering display metadata", "Content light level metadata"}]


def verify(root, src, case, first, end):
    source = src / (("long" if case == "tail" else case.split("-")[0]) + ".mp4")
    dest, = root.rglob(case + ".m4v")
    info = probe(dest)
    video = info["video"]
    assert abs(info["ms"] - (end - first) * 1000 / 30) < 34, info
    assert len(info["audio"]) == int(case != "long"), info
    pictures = decode(dest)
    assert len(pictures) == end - first
    full = range(((first + 59) // 60) * 60, (end // 60) * 60)
    if case.endswith("-prefix"):
        full = range(first, end)
    orig = decode(source)
    encoded, out = packets(source), packets(dest)
    assert len(out) == len(pictures)
    assert all(abs(pts - round(i * 1e6 / 30)) <= 1 for i, (pts, _) in enumerate(out))
    assert all(orig[i] == pictures[i-first] and encoded[i][1] == out[i-first][1] for i in full)
    if case.startswith(("hdr", "hlg")):
        pq = case.startswith("hdr")
        assert video["pix_fmt"] == "yuv420p10le" and video["color_primaries"] == "bt2020", info
        assert video["color_transfer"] == ("smpte2084" if pq else "arib-std-b67")
        assert video["color_space"] == "bt2020nc" and video["color_range"] == "tv"
        assert hdr_metadata(source) == hdr_metadata(dest)
        if pq:
            assert len(hdr_metadata(dest)) == 2, hdr_metadata(dest)
        audio = tones(dest, [(first, end)])
        assert not audio["failedAtMs"] and abs(audio["pcmMs"] - len(pictures)*1000/30) < 34, audio
        if "-" in case:
            frames = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0",
                                    "-show_frames", "-of", "json", dest).stdout)["frames"]
            if not pq:
                repeated = bytes.fromhex("000000064e0193011280")
                assert repeated in source.read_bytes()
                assert dest.read_bytes().count(repeated) == sum(f["key_frame"] for f in frames)
            for frame in frames:
                for key in ("color_transfer", "color_primaries", "color_range", "color_space", "pix_fmt"):
                    assert frame[key] == video[key], frame
                if frame["key_frame"]:
                    static = [m for m in frame.get("side_data_list", []) if m["side_data_type"] in
                              {"Mastering display metadata", "Content light level metadata"}]
                    assert static == hdr_metadata(source), static
            if first == 21:
                row = dict(case="hdr", notes=[])
                audit(source, probe(source), orig, encoded, thumbnails(source), row, dest)
                print("HDR_SPLICE", case, row, flush=True)
                assert not row["notes"] and row["ssim"] >= 0.98
    if case == "tail":
        assert info["audio"][0]["channels"] == 2 and info["audio"][0]["sample_rate"] == "48000"
        pcm = run("ffmpeg", "-v", "error", "-xerror", "-i", dest, "-map", "0:a:0", "-f", "s16le", "-").stdout
        assert abs(len(pcm) / 4 - 8 * 48000) < 1024 and any(pcm)
    print("PRESERVED", case, len(pictures), len(full), video, flush=True)


def speed(root, src):
    path, = root.rglob("speed.csv")
    rows = list(csv.DictReader(path.read_text().splitlines()))
    assert len(rows) == 12
    source = src / "single.mp4"
    orig, coded = decode(source), packets(source)
    trials = {}
    for name in ("before", "after"):
        sample = [r for r in rows if r["engine"] == name]
        assert [int(r["round"]) for r in sample] == list(range(1, 7))
        dest, = root.rglob(name + ".m4v")
        row = trials[name] = dict(case="single", notes=[])
        audit(source, probe(source), orig, coded, thumbnails(source), row, dest)
        assert not row["notes"], row
        for field in ("writeMs", "totalMs", "bytes"):
            row[field] = median(int(r[field]) for r in sample)
        row["rounds"] = [int(r["totalMs"]) for r in sample]
        print("PAIRED", name, row, flush=True)
        if name == "after":
            decoded, packets_out = decode(dest), packets(dest)
            assert all(orig[i] == decoded[i-21] and coded[i][1] == packets_out[i-21][1] for i in range(60, 261))
    assert trials["after"]["ssim"] >= trials["before"]["ssim"] - 0.0001


if __name__ == "__main__":
    root, src = map(Path, sys.argv[1:])
    assert __debug__ and not list(root.rglob("forbidden.m4v"))
    speed(root, src)
    for args in [("hdr", 60, 240), ("hlg", 60, 240), ("tail", 8721, 8961), ("long", 0, 9000)]:
        verify(root, src, *args)
    for name in ("hdr", "hlg"):
        status, = root.rglob(name + "-device.txt")
        evidence = status.read_text()
        print("HDR_DEVICE", name, evidence[:900], flush=True)
        if " saved " in evidence:
            verify(root, src, name + "-device", 21, 261)
        else:
            assert "No compatible P010 codec" in evidence and not list(root.rglob(name + "-device.m4v"))
        verify(root, src, name + "-prefix", 60, 241)
        verify(root, src, name + "-fixture", 21, 261)
