"""Additional strict checks for long sources and 10-bit output, independent of thumbnail support."""
from pathlib import Path
import json
import sys

from audit import decode, packets, probe, run


def hdr_metadata(path):
    frame = json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0",
                           "-read_intervals", "%+#10", "-show_frames", "-of", "json", path).stdout)
    return [s for s in frame["frames"][0].get("side_data_list", [])
            if s["side_data_type"] in {"Mastering display metadata", "Content light level metadata"}]


def verify(root, src, case, first, end):
    source = src / (("long" if case == "tail" else case) + ".mp4")
    dest, = root.rglob(case + ".m4v")
    info = probe(dest)
    video = info["video"]
    assert abs(info["ms"] - (end - first) * 1000 / 30) < 34, info
    assert len(info["audio"]) == int(case != "long"), info
    pictures = decode(dest)
    assert len(pictures) == end - first
    full = range(((first + 59) // 60) * 60, (end // 60) * 60)
    orig = decode(source)
    encoded, out = packets(source), packets(dest)
    assert len(out) == len(pictures)
    assert all(abs(pts - round(i * 1e6 / 30)) <= 1 for i, (pts, _) in enumerate(out))
    assert all(orig[i] == pictures[i-first] and encoded[i][1] == out[i-first][1] for i in full)
    if case in ("hdr", "hlg"):
        assert video["pix_fmt"] == "yuv420p10le" and video["color_primaries"] == "bt2020", info
        assert video["color_transfer"] == ("smpte2084" if case == "hdr" else "arib-std-b67")
        assert video["color_space"] == "bt2020nc" and video["color_range"] == "tv"
        assert hdr_metadata(source) == hdr_metadata(dest)
        if case == "hdr":
            assert len(hdr_metadata(dest)) == 2, hdr_metadata(dest)
    if case == "tail":
        assert info["audio"][0]["channels"] == 2 and info["audio"][0]["sample_rate"] == "48000"
        pcm = run("ffmpeg", "-v", "error", "-xerror", "-i", dest, "-map", "0:a:0", "-f", "s16le", "-").stdout
        assert abs(len(pcm) / 4 - 8 * 48000) < 1024 and any(pcm)
    print("PRESERVED", case, len(pictures), len(full), video, flush=True)


if __name__ == "__main__":
    root, src = map(Path, sys.argv[1:])
    assert __debug__ and not list(root.rglob("forbidden.m4v"))
    for args in [("hdr", 60, 240), ("hlg", 60, 240), ("tail", 8721, 8961), ("long", 0, 9000)]:
        verify(root, src, *args)
