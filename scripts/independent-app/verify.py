"""Check the disposable editor only. The release source and license gates run separately."""
from pathlib import Path
import hashlib
import json
import re
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile


def verify_apk():
    apk, = Path("app/build/outputs/apk/debug").glob("*.apk")
    runtime = Path("dependencies.txt").read_text()
    forbidden = r"quickcut_smartcut|ffmpeg|libav(codec|format|util)|libsw(resample|scale)|x26[45]|play-services-ads|user-messaging-platform"
    assert "androidx.media3:media3-transformer" in runtime and " FAILED" not in runtime
    assert not re.search(forbidden, runtime, re.I)
    with ZipFile(apk) as package:
        libs = [name for name in package.namelist() if name.endswith(".so")]
        for name in libs:
            assert not re.search(forbidden, name, re.I), name
            assert not re.search(forbidden.encode(), package.read(name), re.I), name
        dex = [package.read(name) for name in package.namelist() if name.endswith(".dex")]
        assert dex and any(b"/IndependentCut;" in item for item in dex)
        for component in (b"/HdrEdge;", b"/HdrSignal;"):
            assert any(component in item for item in dex), component
        for item in dex:
            assert b"quickcut_smartcut" not in item and b"/NativeSmartCutBridge;" not in item
            assert b"Lcom/google/android/gms/ads/MobileAds;" not in item
    result = dict(apkSha256=hashlib.sha256(apk.read_bytes()).hexdigest(), nativeLibraries=libs)
    Path("inventory.json").write_text(json.dumps(result, indent=2))
    print("INVENTORY", result)


def reports():
    expected = {p.stem for p in Path("app/src/androidTest/java").rglob("*Test.kt")}
    found = set()
    for xml in Path("app/build/outputs/androidTest-results/connected").rglob("TEST-*.xml"):
        for case in ET.parse(xml).iter("testcase"):
            key = (case.attrib["classname"].split(".")[-1], case.attrib["name"])
            assert key not in found and not any(case.find(k) is not None for k in ("failure", "error", "skipped")), key
            found.add(key)
    print("EDITOR", len(found), sorted(found))
    assert len(found) >= 23 and {name for name, _ in found} == expected, expected


if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Assertions must be enabled")
    if len(sys.argv) == 1:
        verify_apk()
    else:
        reports()
