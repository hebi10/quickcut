#!/usr/bin/env bash
set -euo pipefail

package=com.hebi.quickcut
editor=$package.ui.EditorDesignInstrumentedTest
tests=(
  "$package.ui.Stage13ReferenceScreensInstrumentedTest#populatedProjectsToolsAndSettingsHaveRealScreenCaptures"
  "$editor#quickAndDetailedShowResultTimeWithoutChangingTrimBounds"
  "$editor#batchEmptySelectedAndDropdownRemainUsable"
  "$package.ui.Stage14ExtractionScreensInstrumentedTest#singleAndTripleSegmentScreensAreCaptured"
  "$package.ui.Stage16CropScreensInstrumentedTest#verticalSquareAndFreeformHaveRealVideoCapture"
  "$package.ui.Stage17AudioScreensInstrumentedTest#defaultFadeAndMutedAudioStatesProduceActualAndroidScreens"
  "$package.ui.Stage18TextEditorScreensInstrumentedTest#textEditEmptyEntrySelectedColorAndTimingCapture"
)
trap 'if [ $? -ne 0 ]; then mkdir -p quickcut-design-review; adb exec-out run-as com.hebi.quickcut cat files/design-review/preview_rejected.png > quickcut-design-review/preview_rejected.png || true; fi' EXIT
classes=$(IFS=,; printf '%s' "${tests[*]}")
gradle --no-daemon -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
  :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes"

output=quickcut-design-review
mkdir -p "$output"
for name in editor_design_quick_trim.png editor_design_detailed.png editor_design_batch_selected.png; do
  timeout --kill-after=2s 20s adb pull "/data/local/tmp/quickcut-design-review/$name" "$output/$name"
done
for name in stage13_home_populated.png stage14_extraction_three.png stage16_crop_square.png \
    stage17_audio_fades.png stage18_text_styled.png; do
  timeout --kill-after=2s 20s adb exec-out run-as "$package" cat "files/design-review/$name" > "$output/$name"
done

python3 - <<'PY'
from pathlib import Path
from runpy import run_path
from xml.etree import ElementTree

verify_png = run_path('scripts/stage20-evidence-verify.py')['verify_png']
images = sorted(Path('quickcut-design-review').glob('*.png'))
if len(images) != 8:
    raise SystemExit(f'Expected 8 screenshots, got {len(images)}')
for image in images:
    print(f'{image.name}: {verify_png(image)}')

reports = sorted(Path('app/build/outputs/androidTest-results/connected').rglob('TEST-*.xml'))
tests = [case for report in reports for case in ElementTree.parse(report).iter('testcase')]
if len(tests) != 7 or any(case.find(tag) is not None for case in tests for tag in ('failure', 'error', 'skipped')):
    raise SystemExit(f'Expected 7 passing capture tests, got {len(tests)} recorded tests')
print(f'Verified {len(tests)} capture tests')
PY
