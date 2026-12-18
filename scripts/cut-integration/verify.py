"""Verify targeted XML and independently decode the app's ordinary and HDR cuts."""
from collections import Counter
import json
import re
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def verify_reports(root):
    expected = {
        "Stage18TextEditorScreensInstrumentedTest": ("largeFontTabletRendersPinnedApplyAndMultipleLayers",),
        "CutIntegrationTest": ("contentUriPreservesSourceAndCopiesSafeTail", "pqPrefix",
                               "hlgPrefix", "rotatedVideoRetainsNativePath", "wholeFilesJoinWithoutEncoding",
                               "hdrRefusesUnverifiedFallbackInEveryClip"),
        "NativeSmartCutInstrumentedTest": ("main10SdrUsesPartialProcessingAndPreservesColor",
                                          "hdr10UsesPartialProcessingAndPreservesColor",
                                          "hlgUsesPartialProcessingAndPreservesColor",
                                          "mutedNativePartialExportKeepsTheCopiedMiddleAndRemovesTheAudioTrack",
                                          "threeSecondStartAndTrimmedTailKeepTheirFramesWhileTheMiddleIsCopied",
                                          "reorderedBFramesKeepTheirCopiedMiddleAndDecodeAcrossBothJoins"),
    }
    found = Counter()
    for report in root.rglob("TEST-*.xml"):
        for case in ET.parse(report).iter("testcase"):
            key = (case.attrib["classname"].split(".")[-1], case.attrib["name"])
            assert all(case.find(tag) is None for tag in ("skipped", "failure", "error")), key
            found[key] += 1
    assert found == Counter((cls, name) for cls, names in expected.items() for name in names), found
    print("Verified", len(found), "targeted instrumentation cases")


def run(*args):
    return subprocess.run(args, check=True, stdout=subprocess.PIPE, timeout=90).stdout


def hashes(path):
    raw = run("ffmpeg", "-v", "error", "-xerror", "-i", path, "-map", "0:v:0",
              "-fps_mode", "passthrough", "-f", "framemd5", "-")
    return [line.split(b",")[-1].strip() for line in raw.splitlines() if line and not line.startswith(b"#")]


def frames(path):
    return json.loads(run("ffprobe", "-v", "error", "-select_streams", "v:0",
                          "-show_frames", "-of", "json", path))["frames"]


def aac_packets(path, count):
    info = json.loads(run("ffprobe", "-v", "error", "-select_streams", "a:0", "-show_packets",
                          "-show_entries", "stream=codec_name,sample_rate,time_base:packet=pts,data_hash",
                          "-show_data_hash", "sha256", "-of", "json", path))
    stream, = info["streams"]
    assert (stream["codec_name"], int(stream["sample_rate"])) == ("aac", 48000), path
    numerator, denominator = map(int, stream["time_base"].split("/"))
    packets = info["packets"]
    assert len(packets) == count, (path, len(packets), count)
    for i, packet in enumerate(packets):
        # At most one PCM sample of rounding, including the 8-second splice.
        error = packet["pts"] * numerator * 48000 - i * 1024 * denominator
        assert abs(error) <= denominator, (path, i, packet)
    return [packet["data_hash"] for packet in packets]


def signal(frame):
    return ([frame[key] for key in ("pix_fmt", "color_range", "color_space", "color_primaries", "color_transfer")],
            [side for side in frame.get("side_data_list", [])
             if side["side_data_type"] in ("Mastering display metadata", "Content light level metadata")])


def verify_cut(root, case):
    output, = root.rglob(case + ".mp4")
    source = Path("app/src/androidTest/assets/quickcut_" + ("keyframes" if case == "avc" else case) + ".mp4")
    out = hashes(output)
    expected = {"rotated": 135, "avc": 90, "hlg": 51, "pq": 51}[case]
    assert len(out) == expected, case
    run("ffmpeg", "-v", "error", "-xerror", "-i", output, "-map", "0:a:0", "-f", "null", "-")
    if case != "rotated":
        assert out[-51:] == hashes(source)[60:111], case
        decoded = frames(output)
        assert len(decoded) == expected
        for i, frame in enumerate(decoded):
            assert abs(float(frame["best_effort_timestamp_time"]) - i / 30) < 0.000002, case
        if case == "avc":
            graph = ("[0:v]trim=start_frame=21:end_frame=60,settb=1/30,setpts=N[a];"
                     "[1:v]trim=end_frame=39,settb=1/30,setpts=N[b];[a][b]ssim=stats_file=-")
            stats = run("ffmpeg", "-v", "error", "-xerror", "-i", source, "-i", output,
                        "-filter_complex", graph, "-an", "-f", "null", "-").decode()
            values = [float(v) for v in re.findall(r"All:([0-9.]+)", stats)]
            assert len(values) == 39 and min(values) >= 0.95, values
            print("AVC edge minimum SSIM", min(values))
        if case in ("pq", "hlg"):
            transfer = "smpte2084" if case == "pq" else "arib-std-b67"
            assert signal(decoded[0])[0] == ["yuv420p10le", "tv", "bt2020nc", "bt2020", transfer]
            if case == "pq":
                assert len(signal(decoded[0])[1]) == 2
            assert list(map(signal, decoded)) == list(map(signal, frames(source)[60:111])), case
    print("Verified production cut", case, len(out), "decoded frames and audio")


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Assertions required")
    outputs = Path("app/build/outputs")
    verify_reports(outputs / "androidTest-results/connected")
    joined, = (outputs / "connected_android_test_additional_output").rglob("joined.mp4")
    sources = [Path("app/src/androidTest/assets/quickcut_" + name + ".mp4") for name in ("join_a", "join_b")]
    assert hashes(joined) == hashes(sources[0]) + hashes(sources[1])
    decoded = frames(joined)
    assert len(decoded) == 480
    assert all(abs(float(f["best_effort_timestamp_time"]) - i / 30) < .001 for i, f in enumerate(decoded))
    first_audio, second_audio = [aac_packets(source, 375) for source in sources]
    assert first_audio != second_audio
    assert aac_packets(joined, 750) == first_audio + second_audio
    run("ffmpeg", "-v", "error", "-xerror", "-i", joined, "-map", "0:a:0", "-f", "null", "-")
    print("Verified 480 joined frames and 750 AAC packet hashes, order, timestamps and audio decoding")
    for name in ("avc", "pq", "hlg", "rotated"):
        verify_cut(outputs / "connected_android_test_additional_output", name)
