#!/usr/bin/env bash
set -euo pipefail

scope=${CAPTURE_SCOPE:-editor}
extra_test_args=()
case "$scope" in
  review)
    [[ "${GITHUB_ACTIONS:-}" == true ]] || exit 2
    ui=com.hebi.quickcut.ui
    media=com.hebi.quickcut.media
    selected=(
      "$ui.StudioDesignInstrumentedTest"
      "$ui.EditorRecoveryUiInstrumentedTest"
      "$ui.TimelineStripInstrumentedTest"
      "$ui.FastCutConsentInstrumentedTest"
      "$ui.TrimInputInstrumentedTest#savingUnchangedRoundedFieldsPreservesPreviouslyAcceptedPreciseTimes"
      "$ui.TrimInputInstrumentedTest#splitIsDisabledWhenPreciseRemainderIsUnderMinimumDespiteRoundedDisplay"
      "$ui.Stage15ExportQualityScreensInstrumentedTest"
      "$ui.Stage16CropScreensInstrumentedTest"
      "$media.Stage16CropExportInstrumentedTest#croppedVideoIsEncodedAtSquareAspectAndOriginalRemains"
      "$media.Stage16CropExportInstrumentedTest#cropPersistsAcrossEditSessionAndNamedProjectStorage"
      "$media.Stage17AudioExportInstrumentedTest"
      "$media.Stage18TextOverlayInstrumentedTest"
    )
    tests=$(IFS=,; echo "${selected[*]}")
    extra_test_args+=(-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true)
    ;;
  home)
    tests=com.hebi.quickcut.ui.ThemeModeInstrumentedTest
    extra_test_args+=(-Pandroid.testInstrumentationRunnerArguments.publishHomeCaptures=true)
    ;;
  editor)
    trim=com.hebi.quickcut.ui.TrimInputInstrumentedTest
    tests="com.hebi.quickcut.ui.EditorDesignInstrumentedTest,$trim#narrowQuickTrimWithLargeFontKeepsSaveOptionsReachable,$trim#landscapeQuickTrimWithLargeFontKeepsSaveOptionsReachable"
    ;;
  *) echo "Unknown focused capture: $scope" >&2; exit 2 ;;
esac

test_status=0
gradle --no-daemon :app:connectedDebugAndroidTest \
  "-Pandroid.testInstrumentationRunnerArguments.class=$tests" "${extra_test_args[@]}" || test_status=$?

capture_status=0
if [[ "$scope" == review ]]; then
  mkdir -p quickcut-design-review
  for name in stage16_crop_{vertical,square,free,largefont} stage15_export_{auto,quality,unsupported} ui05b_export_completed; do
    timeout 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$name.png" \
      > "quickcut-design-review/$name.png" || capture_status=$?
  done
  python3 - <<'PY' || capture_status=$?
from pathlib import Path
from runpy import run_path
from xml.etree import ElementTree

verify = run_path("scripts/stage20-evidence-verify.py")["verify_png"]
for image in Path("quickcut-design-review").glob("*.png"):
    print(image.name, verify(image))
reports = Path("app/build/outputs/androidTest-results/connected").rglob("TEST-*.xml")
tests = [t for report in reports for t in ElementTree.parse(report).iter("testcase")]
if len(tests) != 27 or len({(t.get("classname"), t.get("name")) for t in tests}) != 27:
    raise SystemExit(f"Expected 27 distinct focused review cases, found {len(tests)}")
if any(t.find(tag) is not None for t in tests for tag in ("failure", "error", "skipped")):
    raise SystemExit("Focused review had failures, errors or skipped cases")
PY
elif [[ "$scope" == home ]]; then
  mkdir -p quickcut-design-review
  outputs=app/build/outputs/connected_android_test_additional_output
  for file in theme_light_home.png theme_dark_home.png; do
    mapfile -d '' -t captures < <(find "$outputs" -type f -name "$file" -print0)
    if (( ${#captures[@]} != 1 )); then
      echo "Expected exactly one Gradle capture of $file, found ${#captures[@]}" >&2
      capture_status=1
      continue
    fi
    cp "${captures[0]}" "quickcut-design-review/$file" || capture_status=$?
  done
  python3 - <<'PY' || capture_status=$?
from pathlib import Path
from runpy import run_path

verify_png = run_path("scripts/stage20-evidence-verify.py")["verify_png"]
for mode in ("light", "dark"):
    image = Path("quickcut-design-review") / f"theme_{mode}_home.png"
    print(f"{image}: {verify_png(image)}")
PY
else
  timeout 20s adb pull /data/local/tmp/quickcut-design-review quickcut-design-review \
    || capture_status=$?
fi

if (( test_status != 0 )); then exit "$test_status"; fi
exit "$capture_status"
