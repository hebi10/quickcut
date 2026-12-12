#!/usr/bin/env bash
set -euo pipefail

package=com.hebi.quickcut
editor=$package.ui.EditorDesignInstrumentedTest
tests=(
  "$package.ui.Stage13ReferenceScreensInstrumentedTest#populatedProjectsToolsAndSettingsHaveRealScreenCaptures"
  "$package.ui.Stage13ReferenceScreensInstrumentedTest#selectedVideoGridCapturesActualFixtureThumbnailsAndState"
  "$package.ui.Stage15ExportQualityScreensInstrumentedTest#actualSaveSettingsAllowAutomaticAndExplicitQualitySelection"
  "$package.ui.DialogDesignInstrumentedTest#previousEditRecoveryDialogOffersReconnect"
  "$package.ui.ThemeModeInstrumentedTest#lightAndDarkHomeRenderRealDistinctScreenshots"
)
classes=$(IFS=,; printf '%s' "${tests[*]}")
gradle --no-daemon -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
  :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$classes"

output=quickcut-design-review
mkdir -p "$output"
for name in dialog_edit_recovery.png; do
  timeout --kill-after=2s 20s adb pull "/data/local/tmp/quickcut-design-review/$name" "$output/$name"
done
for name in stage13_projects_populated.png stage13_tools.png stage13_settings.png \
    stage13_gallery_one_selected.png stage15_export_auto.png ui05b_export_completed.png \
    theme_light_home.png theme_dark_home.png ui03a_light_tools.png ui03a_light_settings.png; do
  timeout --kill-after=2s 20s adb exec-out run-as "$package" cat "files/design-review/$name" > "$output/$name"
done

python3 - <<'PY'
from pathlib import Path
from runpy import run_path
from xml.etree import ElementTree

verify_png = run_path('scripts/stage20-evidence-verify.py')['verify_png']
images = sorted(Path('quickcut-design-review').glob('*.png'))
if len(images) != 11:
    raise SystemExit(f'Expected 11 screenshots, got {len(images)}')
for image in images:
    print(f'{image.name}: {verify_png(image)}')

reports = sorted(Path('app/build/outputs/androidTest-results/connected').rglob('TEST-*.xml'))
tests = [case for report in reports for case in ElementTree.parse(report).iter('testcase')]
if len(tests) != 5 or any(case.find(tag) is not None for case in tests for tag in ('failure', 'error', 'skipped')):
    raise SystemExit(f'Expected 5 passing capture tests, got {len(tests)} recorded tests')
print(f'Verified {len(tests)} capture tests')
PY
