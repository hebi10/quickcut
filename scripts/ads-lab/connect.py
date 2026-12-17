"""Connect the demo banner only inside a throwaway platform-editor build on Actions."""
from pathlib import Path
import os
import re
import shutil
from zipfile import ZipFile
import sys

if os.environ.get("GITHUB_ACTIONS") != "true" or not __debug__:
    raise SystemExit("CI only")

host = Path(__file__).resolve().parent
module = host.parent / "independent-ads"
root = Path(os.environ["RUNNER_TEMP"]) / "independent" / "app"
gradle = root / "build.gradle.kts"
assert "com.hebi.quickcut.independentlab" in gradle.read_text()
assert 'withBuildType("release")' in gradle.read_text() and "it.enable = false" in gradle.read_text()
assert not list(root.rglob("NativeSmartCutTrimmer.kt"))

if sys.argv[1:] == ["verify"]:
    apk, = (root / "build/outputs/apk/debug").glob("*.apk")
    with ZipFile(apk) as zipfile:
        for name in zipfile.namelist():
            if name.endswith(".so"):
                assert not re.search(b"quickcut_smartcut|ffmpeg|libav(codec|format)|x26[45]",
                                     name.encode()+zipfile.read(name), re.I)
        parts = [zipfile.read(name) for name in zipfile.namelist() if name.endswith(".dex")]
        for symbol in [b"/IndependentCut;", b"/HomeAdSlotKt;", b"/HomeBannerPreview;",
                       b"Lcom/google/android/gms/ads/MobileAds;", b"/UserMessagingPlatform;"]:
            assert any(symbol in part for part in parts), symbol
        assert not any(b"quickcut_smartcut" in part or b"/NativeSmartCutBridge;" in part for part in parts)
        print("Verified isolated editor with demo slot, Google Mobile Ads and UMP")
    raise SystemExit(0)

assert sys.argv[1:] == ["connect"]
debug = root / "src/debug"
shutil.copytree(module / "src/debug", debug)
shutil.copy(host / "HomeAdSlot.kt", debug / "java")
assert not list((root / "src/main").rglob("*.so"))
unit_ids = set()
for file in debug.rglob("*"):
    if file.suffix in {".kt", ".xml"}:
        unit_ids.update(re.findall(r"ca-app-pub-\d+[~/]\d+", file.read_text()))
assert unit_ids == {"ca-app-pub-3940256099942544~3347511713", "ca-app-pub-3940256099942544/9214589741"}
deps = [s for s in (module / "build.gradle.kts").read_text().splitlines() if "debugImplementation(" in s]
assert len(deps) == 3
with gradle.open("a") as out:
    out.write("\ndependencies {\n" + "\n".join(deps) + "\n}\n")

# Exact anchors, no modifications to the checked-out app or its build configuration.
studio = root / "src/main/java/com/hebi/quickcut/ui/StudioHome.kt"
code = studio.read_text()
for anchor, addition in [
    ("    val contentScroll = rememberScrollState()", "    val demo = androidx.compose.runtime.remember { DemoSession() }"),
    ('                    StudioSettingsPanel("진단 및 정보") {',
     '                    StudioSettingsPanel("광고 테스트") { DemoSettings(demo) }'),
    ("        NavigationBar(", "        HomeAdSlot(demo, selectedTab == 0)"),
]:
    assert code.count(anchor) == 1
    code = code.replace(anchor, addition + "\n" + anchor)
studio.write_text(code)
tests = root / "src/androidTest/java"
shutil.copy(host / "HomeAdsLabTest.kt", tests)
shutil.copy("editor-base/app/src/androidTest/java/com/hebi/quickcut/ui/StudioDesignInstrumentedTest.kt", tests)
