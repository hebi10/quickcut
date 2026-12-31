#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
RESULTS=app/build/outputs/androidTest-results/connected
REPORTS=app/build/reports/androidTests/connected
PREFLIGHT=quickcut-native-preflight-results
api29_stage="${QUICKCUT_API29_STAGE:-all}"
phase_dir=quickcut-api29-full-suite
first_failure=0
last_status=0

run_checked() {
  local label="$1"
  shift
  last_status=0
  "$@" || last_status=$?
  if [[ "$last_status" -ne 0 ]]; then
    echo "::error::$label failed (exit $last_status)"
    if [[ "$first_failure" -eq 0 ]]; then first_failure="$last_status"; fi
  fi
  return 0
}

case "$api29_stage" in
  all) ;;
  offscreen|regular)
    if [[ "${QUICKCUT_EMULATOR_API:-}" != 29 ]]; then
      echo "::error::Isolated instrumentation stages require API 29."
      exit 2
    fi
    ;;
  *)
    echo "::error::Unknown API 29 instrumentation stage."
    exit 2
    ;;
esac

run_api29_phase() {
  local phase="$1" budget="$2"
  shift 2
  local phase_status
  local xmls=()
  rm -rf "$RESULTS" "$REPORTS"
  run_checked "API29 full-suite phase $phase" timeout --kill-after=30s "$budget" gradle --no-daemon \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true :app:connectedDebugAndroidTest \
    "$@"
  phase_status="$last_status"
  if [[ "$phase_status" -ne 0 ]]; then
    timeout --kill-after=2s 15s adb logcat -d -v threadtime \
      -s QuickCutApi29Probe:I TestRunner:I AndroidRuntime:E ActivityManager:E \
      > "quickcut-host-diagnostics/api29-$phase-failure.log" || true
    timeout --kill-after=2s 10s adb shell dumpsys activity processes \
      > "quickcut-host-diagnostics/api29-$phase-processes.txt" || true
  fi
  mapfile -d '' xmls < <(find "$RESULTS" -name 'TEST-*.xml' -print0 2>/dev/null)
  if [[ "${#xmls[@]}" -ne 1 ]]; then
    run_checked "Require one API29 $phase XML result" false
  else
    run_checked "Preserve API29 $phase XML" cp -- "${xmls[0]}" "$phase_dir/TEST-api29-$phase.xml"
  fi
  if ! python3 "$SCRIPT_DIR/ci-android-health.py" --expected-api 29; then
    echo "::error::API29 emulator lost its connection after phase $phase; stop remaining test phases."
    if [[ "$phase_status" -ne 0 ]]; then exit "$phase_status"; fi
    exit 86
  fi
}

run_api29_offscreen() {
  run_api29_phase offscreen_single 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.export.BackgroundExportInstrumentedTest#actualExportFinishesOffscreenAndItsResultSurvivesActivityRecreation"
  run_api29_phase offscreen_batch 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.export.BackgroundExportInstrumentedTest#batchContinuesToTheSecondFileAndPublishesBothWhileScreenIsOff"
  run_api29_phase media3 15m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.export.BackgroundMedia3ExportInstrumentedTest"
}

if [[ "$api29_stage" == offscreen ]]; then
  rm -rf "$phase_dir" quickcut-stage20-evidence quickcut-ui08a-evidence
  mkdir -p "$phase_dir" quickcut-host-diagnostics
  run_api29_offscreen
  if [[ "$first_failure" -ne 0 ]]; then exit "$first_failure"; fi
  printf '%s\n' "${QUICKCUT_SOURCE_SHA:-}" > "$phase_dir/offscreen-source-sha"
  exit 0
fi
if [[ "$api29_stage" == regular ]] && {
    [[ ! -f "$phase_dir/offscreen-source-sha" ]] ||
    [[ "$(cat "$phase_dir/offscreen-source-sha")" != "${QUICKCUT_SOURCE_SHA:-}" ]]; }; then
  echo "::error::Successful offscreen results for this source are required before regular API29 QA."
  exit 1
fi

# Preserve focused evidence before the mandatory unfiltered run can replace it.
rm -rf "$PREFLIGHT" "$RESULTS" "$REPORTS" quickcut-main10-preflight quickcut-stage20-evidence
mkdir -p "$PREFLIGHT/results" "$PREFLIGHT/reports"
run_checked "Clear preflight Main10 evidence" timeout --kill-after=2s 10s adb shell rm -rf /data/local/tmp/quickcut-main10
run_checked "Native preflight" timeout --kill-after=30s 10m gradle --no-daemon \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.media.NativeSmartCutInstrumentedTest
preflight_gradle_status="$last_status"
# Isolate package removal from required post-test evidence collection. This
# device check also proves the installed AGP honored the retention option.
run_checked "Require retained test APK after preflight" timeout --kill-after=2s 10s adb shell pm path com.hebi.quickcut.test
if [[ -d "$RESULTS" ]]; then
  run_checked "Preserve preflight XML" cp -a "$RESULTS/." "$PREFLIGHT/results/"
else
  run_checked "Require preflight XML directory" false
fi
if [[ -d "$REPORTS" ]]; then
  run_checked "Preserve preflight reports" cp -a "$REPORTS/." "$PREFLIGHT/reports/"
fi
# Unique device directories survive app uninstall; snapshot preflight evidence too.
if ! timeout --kill-after=2s 10s adb pull /data/local/tmp/quickcut-native-diagnostics "$PREFLIGHT/diagnostics"; then
  echo "::warning::Optional preflight native diagnostics were unavailable."
fi
run_checked "Pull preflight Main10 evidence" timeout --kill-after=2s 10s adb pull /data/local/tmp/quickcut-main10 quickcut-main10-preflight
run_checked "Verify preflight Main10 evidence" python3 "$SCRIPT_DIR/verify-android-main10.py" quickcut-main10-preflight
printf 'gradle_exit=%s\nphase_exit=%s\n' "$preflight_gradle_status" "$first_failure" > "$PREFLIGHT/status.txt"

# Native failures must not hide UI/recovery results. Always run the full suite,
# using fresh XML so a preflight report cannot satisfy the unfiltered gate.
rm -rf "$RESULTS" "$REPORTS" quickcut-main10-full
# Only API35 has observed a Pixel Launcher ANR obscuring editor/IME tests.
# The watchdog accepts an exact system "Wait" dialog only; never QuickCut
# crashes, arbitrary popups, or a failed instrumented test.
if [[ "${QUICKCUT_EMULATOR_API:-}" == "35" ]]; then
  mkdir -p quickcut-host-diagnostics
  # A failed or interrupted Gradle run can leave AndroidJUnitRunner active.
  # Only use UiAutomation again after native preflight completed normally.
  if [[ "$preflight_gradle_status" -eq 0 ]]; then
    run_checked "Verify API35 input focus after native preflight" \
      python3 "$SCRIPT_DIR/android-startup-check.py" --verify-input-focus
  fi
  # A concurrent uiautomator dump can register another UiAutomationService
  # while AndroidJUnitRunner owns it, causing widespread false test failures.
  : > quickcut-host-diagnostics/android-instrumentation-running
  python3 -u "$SCRIPT_DIR/android-system-anr-watchdog.py" \
    --max-seconds 3600 --poll-seconds 2 \
    > quickcut-host-diagnostics/system-anr-watchdog.log 2>&1 &
  system_anr_watchdog_pid=$!
  stop_system_anr_watchdog() {
    rm -f quickcut-host-diagnostics/android-instrumentation-running
    if kill -0 "$system_anr_watchdog_pid" 2>/dev/null; then
      kill "$system_anr_watchdog_pid" 2>/dev/null || true
      wait "$system_anr_watchdog_pid" || true
    fi
  }
  trap stop_system_anr_watchdog EXIT
fi
run_checked "Clear full-suite Main10 evidence" timeout --kill-after=2s 10s adb shell rm -rf /data/local/tmp/quickcut-main10
# API29: preserve all 292 original tests, but separate the date/Media3
# codec stress classes into fresh instrumentation processes. Consecutive
# API29 media tests have repeatedly wedged the emulator service at test 105.
if [[ "${QUICKCUT_EMULATOR_API:-}" == 29 ]]; then
  if [[ "$api29_stage" == all ]]; then rm -rf "$phase_dir"; fi
  mkdir -p "$phase_dir" quickcut-host-diagnostics
  # Keep the 286 regular cases separate from the date and screen-off cases.
  api29_exclusions="-Pandroid.testInstrumentationRunnerArguments.notClass=com.hebi.quickcut.media.BatchDateExportInstrumentedTest,com.hebi.quickcut.export.BackgroundExportInstrumentedTest,com.hebi.quickcut.export.BackgroundMedia3ExportInstrumentedTest"
  run_api29_phase date 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.media.BatchDateExportInstrumentedTest"
  # Split the 286-case instrumentation process that repeatedly lost adb after
  # finishing its last test. Both groups still require exact unique-case coverage.
  run_api29_phase remaining_ui 15m "$api29_exclusions" \
    "-Pandroid.testInstrumentationRunnerArguments.package=com.hebi.quickcut.ui"
  run_api29_phase remaining_other 20m "$api29_exclusions" \
    "-Pandroid.testInstrumentationRunnerArguments.notPackage=com.hebi.quickcut.ui"
  if [[ "$api29_stage" == all ]]; then run_api29_offscreen; fi

  rm -rf "$RESULTS"
  mkdir -p "$RESULTS/debug"
  for phase in date remaining_ui remaining_other offscreen_single offscreen_batch media3; do
    if [[ -f "$phase_dir/TEST-api29-$phase.xml" ]]; then
      run_checked "Restore API29 $phase XML" \
        cp -- "$phase_dir/TEST-api29-$phase.xml" "$RESULTS/debug/"
    fi
  done
  run_checked "Require all 292 original API29 tests" \
    python3 "$SCRIPT_DIR/verify-api29-complete-suite.py" "$RESULTS/debug"
elif [[ "${QUICKCUT_EMULATOR_API:-}" == 35 ]]; then
  # The native class passed on its own but its keyframe-boundary export stalled
  # inside the regular API35 suite. Isolate it and both offscreen Media3 methods.
  api35_dir=quickcut-api35-full-suite
  rm -rf "$api35_dir"
  mkdir -p "$api35_dir"
  run_api35_phase() {
    local phase="$1" budget="$2"
    shift 2
    local xmls=()
    rm -rf "$RESULTS" "$REPORTS"
    run_checked "API35 full-suite phase $phase" timeout --kill-after=30s "$budget" gradle --no-daemon \
      -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true :app:connectedDebugAndroidTest \
      "$@"
    if [[ "$last_status" -ne 0 ]]; then
      timeout --kill-after=2s 15s adb logcat -d -t 1000 -v threadtime \
        -s QuickCutExport:I QuickCutApi29Probe:I TestRunner:I MediaCodec:W CCodec:W AndroidRuntime:E \
        > "quickcut-host-diagnostics/api35-$phase-failure.log" || true
      timeout --kill-after=2s 10s adb shell dumpsys window displays \
        > "quickcut-host-diagnostics/api35-$phase-windows.txt" || true
      timeout --kill-after=2s 10s adb logcat -d -b events -v threadtime \
        -s am_anr:I am_crash:I \
        > "quickcut-host-diagnostics/api35-$phase-errors.txt" || true
    fi
    mapfile -d '' xmls < <(find "$RESULTS" -name 'TEST-*.xml' -print0 2>/dev/null)
    if [[ "${#xmls[@]}" -ne 1 ]]; then
      run_checked "Require one API35 $phase XML result" false
    else
      run_checked "Preserve API35 $phase XML" cp -- "${xmls[0]}" \
        "$api35_dir/TEST-api35-$phase.xml"
    fi
  }
  native_suite=com.hebi.quickcut.media.NativeSmartCutInstrumentedTest
  foreground_suites=com.hebi.quickcut.ui.Stage18TextEditorScreensInstrumentedTest,com.hebi.quickcut.ui.TrimInputInstrumentedTest
  # These screenshots and IME checks require actual window focus. Run them before
  # the long suite, where late Pixel Launcher ANRs have obscured the editor.
  run_api35_phase foreground 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=$foreground_suites"
  run_api35_phase native 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=$native_suite"
  run_api35_phase regular 20m \
    "-Pandroid.testInstrumentationRunnerArguments.notClass=com.hebi.quickcut.export.BackgroundMedia3ExportInstrumentedTest,$native_suite,$foreground_suites"
  run_api35_phase media3_publish 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.export.BackgroundMedia3ExportInstrumentedTest#media3ProcessingPublishesAValidOutputAfterAppSwitchAndScreenOff"
  run_api35_phase media3_cancel 10m \
    "-Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.export.BackgroundMedia3ExportInstrumentedTest#cancellingOffscreenMedia3ProcessingLeavesNoGalleryOutputOrStagedWriter"
  rm -rf "$RESULTS"
  mkdir -p "$RESULTS/debug"
  for phase in foreground native regular media3_publish media3_cancel; do
    if [[ -f "$api35_dir/TEST-api35-$phase.xml" ]]; then
      run_checked "Restore API35 $phase XML" cp -- \
        "$api35_dir/TEST-api35-$phase.xml" "$RESULTS/debug/"
    fi
  done
  run_checked "Require all 292 original API35 tests" \
    python3 "$SCRIPT_DIR/verify-api35-complete-suite.py" "$RESULTS/debug"
  rm -f quickcut-host-diagnostics/android-instrumentation-running
else
  run_checked "Full instrumentation suite" timeout --kill-after=30s 20m gradle --no-daemon \
    -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true :app:connectedDebugAndroidTest
fi
run_checked "Pull full-suite Main10 evidence" timeout --kill-after=2s 10s adb pull /data/local/tmp/quickcut-main10 quickcut-main10-full
run_checked "Verify full-suite Main10 evidence" python3 "$SCRIPT_DIR/verify-android-main10.py" quickcut-main10-full
# Only fixture-generated MP4s are archived; never capture user-selected media.
mkdir -p quickcut-stage20-media
for name in stage17-source.mp4 stage17-output.mp4 stage17-audio-track.txt; do
  if timeout --kill-after=2s 12s adb exec-out run-as com.hebi.quickcut cat "files/stage20-audio-evidence/$name" > "quickcut-stage20-media/$name" \
      && [[ -s "quickcut-stage20-media/$name" ]]; then
    echo "Synthetic MP4 audio QA evidence captured: $name"
  else
    rm -f "quickcut-stage20-media/$name"
    echo "::warning::Synthetic audio evidence unavailable: $name"
  fi
done
run_checked "Verify full-suite XML" python3 - <<'PYCODE'
from pathlib import Path
import xml.etree.ElementTree as ET

results = Path('app/build/outputs/androidTest-results/connected')
cases = set()
for report in sorted(results.rglob('TEST-*.xml')):
    root = ET.parse(report).getroot()
    for suite in root.iter('testsuite'):
        if any(int(suite.get(field, '0')) for field in ('failures', 'errors', 'skipped')):
            raise SystemExit(f'Full instrumentation suite has failed or skipped tests: {report}')
    for case in root.iter('testcase'):
        key = (case.get('classname'), case.get('name'))
        if not all(key):
            raise SystemExit(f'Instrumentation test has no stable identity: {report}')
        if any(case.find(field) is not None for field in ('failure', 'error', 'skipped')):
            raise SystemExit(f'Full instrumentation test did not pass: {key}')
        cases.add(key)
if len(cases) < 152:
    raise SystemExit(f'Expected at least 152 distinct full-suite tests, found {len(cases)}')
print(f'Full instrumentation suite verified: {len(cases)} distinct tests, no failures, errors, or skips')
PYCODE
# An optional review image cannot replace a required test or verification failure.
if ! timeout --kill-after=2s 10s adb pull /sdcard/Android/data/com.hebi.quickcut/files/quickcut-fast-review.png quickcut-fast-review.png; then
  echo "::warning::Optional fast-review screenshot was unavailable; instrumentation results are unchanged."
fi
if ! timeout --kill-after=2s 10s adb pull /data/local/tmp/quickcut-design-review quickcut-design-review; then
  echo "::warning::Optional design screenshots were unavailable; instrumentation results are unchanged."
fi
# UI-06-A: screenshots must come from the actual Android dialog windows
# preserved by DialogDesignInstrumentedTest (not Compose-only offscreen images).
run_checked "Verify UI-06-A Android dialog, diagnostics and original safety evidence" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYUI06A'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for name in (
    "dialog_save_settings.png",
    "dialog_original_delete.png",
    "dialog_export_method.png",
    "dialog_export_cancel.png",
    "dialog_export_finalizing.png",
    "dialog_edit_recovery.png",
    "dialog_diagnostics.png",
    "dialog_task_error.png",
    "ui06a_preview_recovery.png",
    "dialog_save_large_font.png",
    "dialog_export_analysis_large_font.png",
    "dialog_licenses.png",
):
    dimensions = validator.verify_png(Path("quickcut-design-review") / name)
    print(f"Verified UI-06-A Android dialog screenshot: {name} {dimensions}")
PYUI06A
# UI-04-A captures are written by the existing real-player Android editor test.
# Capture names are mandatory, and fake/error output never satisfies the PNG gate.
run_checked "Verify UI-04-A quick and detailed light/dark editor evidence" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYUI04A'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for mode in ("quick_trim", "detailed"):
    for theme in ("light", "dark"):
        name = f"editor_design_{mode}_{theme}.png"
        path = Path("quickcut-design-review") / name
        dimensions = validator.verify_png(path)
        print(f"UI-04-A verified: {name} {dimensions}")
PYUI04A
# Stage 7 screenshots are stored in the debuggable app's private files. Pull
# them with run-as instead of relying on scoped-storage shell access or UIAutomation pipes.
mkdir -p quickcut-design-review
for file in stage7_home.png stage7_projects_empty.png stage7_onboarding.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 7 screenshot preserved: $file"
  else
    echo "::error::Stage 7 screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
# Stage 1-A theme evidence is rendered from real Compose UI in both selected modes.
for file in theme_light_home.png theme_dark_home.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Theme 1-A screenshot preserved: $file"
  else
    echo "::error::Theme 1-A screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify light/dark theme screenshots" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYTHEME'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for name in ("theme_light_home.png", "theme_dark_home.png"):
    dimensions = validator.verify_png(Path("quickcut-design-review") / name)
    print("Verified theme screenshot: " + name + " " + str(dimensions))
PYTHEME
# UI-03-A: each navigation tab must be a real light/dark Compose screenshot.
for theme in light dark; do
  for tab in home projects tools settings; do
    file="ui03a_${theme}_${tab}.png"
    if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
      echo "UI-03-A screenshot preserved: $file"
    else
      echo "::error::UI-03-A screenshot missing or empty: $file"
      if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
    fi
  done
done
run_checked "Verify actual UI-03-A light/dark navigation screenshots" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYUI03A'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for theme in ("light", "dark"):
    for tab in ("home", "projects", "tools", "settings"):
        name = f"ui03a_{theme}_{tab}.png"
        dimensions = validator.verify_png(Path("quickcut-design-review") / name)
        print("Verified UI-03-A screenshot: " + name + " " + str(dimensions))
PYUI03A
# UI-07-A: every key workflow has a matched light/dark screenshot from the
# actual Android window. Missing images and identical pairs must fail CI.
mkdir -p quickcut-design-review
for screen in onboarding projects gallery batch extraction crop audio text \
    save_options completed progress original_delete error_dialog export_cancel; do
  for theme in light dark; do
    file="ui07a_${theme}_${screen}.png"
    if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat \
        "files/design-review/$file" > "quickcut-design-review/$file" && \
        [[ -s "quickcut-design-review/$file" ]]; then
      echo "UI-07-A Android screenshot preserved: $file"
    else
      echo "::error::UI-07-A Android screenshot missing or empty: $file"
      if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
    fi
  done
done
run_checked "Verify 20 matched light/dark Android UI screenshots" \
    python3 "$SCRIPT_DIR/verify-ui07a-visual-matrix.py" \
        --screenshots quickcut-design-review \
        --out quickcut-ui07a-evidence/visual-matrix.json
# Stage 13 reference states are rendered from decoded local video fixtures, not demo placeholders.
# Keep them as a separate required screenshot set without weakening the Stage 7 evidence.
for file in stage13_home_populated.png stage13_projects_populated.png stage13_tools.png \
    stage13_settings.png stage13_gallery_selected.png stage13_gallery_one_selected.png \
    stage13_projects_empty_large_font.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 13 screenshot preserved: $file"
  else
    echo "::error::Stage 13 screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
# Stage 15: real Android save-settings screens, including unsupported capability feedback.
for file in stage15_export_auto.png stage15_export_quality.png \
    stage15_export_unsupported.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 15 screenshot preserved: $file"
  else
    echo "::error::Stage 15 screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
# A failed adb cat may write an error string and still produce a non-empty file.
# Require PNG signature, IHDR integrity and plausible device dimensions.
run_checked "Verify Stage 15 screenshots are actual PNG images" python3 - <<'PYVERIFY'
from pathlib import Path
import struct
import zlib

for name in ("stage15_export_auto.png", "stage15_export_quality.png", "stage15_export_unsupported.png"):
    path = Path("quickcut-design-review") / name
    data = path.read_bytes() if path.exists() else b""
    if len(data) < 33 or data[:8] != bytes.fromhex("89504e470d0a1a0a"):
        raise SystemExit(f"Not a PNG screenshot: {path}")
    if struct.unpack(">I", data[8:12])[0] != 13 or data[12:16] != b"IHDR":
        raise SystemExit(f"Missing PNG IHDR: {path}")
    width, height = struct.unpack(">II", data[16:24])
    if not (200 <= width <= 10000 and 200 <= height <= 10000):
        raise SystemExit(f"Invalid screenshot dimensions: {path} ({width}x{height})")
    recorded = struct.unpack(">I", data[29:33])[0]
    if recorded != zlib.crc32(data[12:29]) & 0xffffffff:
        raise SystemExit(f"Corrupted PNG IHDR checksum: {path}")
    print(f"Verified Stage 15 PNG: {name} ({width}x{height})")
PYVERIFY
# UI-05-B: state screenshots are actual Android renders. Controlled progress
# values are UI fixtures; Stage19/20 separately verify real media exports.
for file in ui05b_export_progress.png ui05b_export_finalizing.png \
    ui05b_export_completed.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "UI-05-B screenshot preserved: $file"
  else
    echo "::error::UI-05-B screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify UI-05-B Android export/progress/completed screenshots" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYUI05B'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for name in (
    "ui05b_export_progress.png",
    "ui05b_export_finalizing.png",
    "ui05b_export_completed.png",
):
    dimensions = validator.verify_png(Path("quickcut-design-review") / name)
    print(f"Verified UI-05-B screenshot: {name} {dimensions}")
PYUI05B
# Stage 16 real crop UI renders must exist on every tested API.
for file in stage16_crop_vertical.png stage16_crop_square.png \
    stage16_crop_free.png stage16_crop_largefont.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 16 screenshot preserved: $file"
  else
    echo "::error::Stage 16 screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify Stage 16 screenshots are actual PNG images" python3 - <<'PYCROP'
from pathlib import Path
import struct
import zlib
for name in ("stage16_crop_vertical.png", "stage16_crop_square.png",
             "stage16_crop_free.png", "stage16_crop_largefont.png"):
    p = Path("quickcut-design-review") / name
    data = p.read_bytes() if p.exists() else b""
    if len(data) < 33 or data[:8] != bytes.fromhex("89504e470d0a1a0a"):
        raise SystemExit(f"Invalid Stage16 PNG: {p}")
    if data[12:16] != b"IHDR" or int.from_bytes(data[8:12], "big") != 13:
        raise SystemExit(f"Missing Stage16 IHDR: {p}")
    width, height = struct.unpack(">II", data[16:24])
    if width < 200 or height < 200:
        raise SystemExit(f"Bad Stage16 capture geometry: {p}")
    if zlib.crc32(data[12:29]) & 0xffffffff != int.from_bytes(data[29:33], "big"):
        raise SystemExit(f"Corrupt Stage16 capture header: {p}")
PYCROP
# adb exec-out can return success and put a missing-file error in stdout.
# Keep that output out of the evidence directory's PNGs. Full checks still run below.
pull_extraction_png() {
  local output="quickcut-design-review/$1"
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$1" > "$output.part" &&
      cmp -s -n 8 "$output.part" <(printf '\x89PNG\r\n\x1a\n') &&
      mv -f -- "$output.part" "$output"; then
    return 0
  fi
  rm -f -- "$output.part"
  return 1
}
# Stage 14: phone, three-segment and large-font tablet screenshots from the real Android UI.
for file in stage14_extraction_one.png stage14_extraction_three.png \
    stage14_extraction_tablet_largefont.png; do
  if pull_extraction_png "$file"; then
    echo "Stage 14 screenshot preserved: $file"
  else
    echo "::error::Stage 14 missing or invalid capture: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
# UI-04-B: four original Android screen captures for segment and batch/template work.
for file in ui04b_extraction_three.png ui04b_extraction_largefont.png \
    ui04b_batch_setup.png ui04b_batch_templates.png; do
  if pull_extraction_png "$file"; then
    echo "UI-04-B screenshot preserved: $file"
  else
    echo "::error::UI-04-B missing or invalid capture: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify UI-04-B Android extraction and batch/template screenshots" python3 - "$SCRIPT_DIR/stage20-evidence-verify.py" <<'PYUI04B'
from pathlib import Path
import importlib.util
import sys

spec = importlib.util.spec_from_file_location("stage20_images", sys.argv[1])
validator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(validator)
for name in (
    "ui04b_extraction_three.png",
    "ui04b_extraction_largefont.png",
    "ui04b_batch_setup.png",
    "ui04b_batch_templates.png",
):
    dimensions = validator.verify_png(Path("quickcut-design-review") / name)
    print(f"Verified UI-04-B screenshot: {name} {dimensions}")
PYUI04B
# Stage 17 audio controls must be real Android PNG captures, not generated mockups.
for file in stage17_audio_default.png stage17_audio_fades.png \
    stage17_audio_muted.png stage17_audio_largefont.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 17 screenshot captured: $file"
  else
    echo "::error::Stage 17 screenshot missing or empty: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify Stage 17 screenshots are actual Android PNG images" python3 - <<'PYPNG'
from pathlib import Path
import struct
import zlib
names = ("stage17_audio_default.png", "stage17_audio_fades.png",
         "stage17_audio_muted.png", "stage17_audio_largefont.png")
for name in names:
    p = Path("quickcut-design-review") / name
    data = p.read_bytes() if p.exists() else b""
    if len(data) < 50 or data[:8] != bytes.fromhex("89504e470d0a1a0a"):
        raise SystemExit(f"Invalid Stage 17 PNG: {p}")
    if int.from_bytes(data[8:12], "big") != 13 or data[12:16] != b"IHDR":
        raise SystemExit(f"Missing Stage 17 PNG IHDR: {p}")
    w, h = struct.unpack(">II", data[16:24])
    if w < 200 or h < 200:
        raise SystemExit(f"Invalid Stage 17 screenshot dimensions: {p} ({w}x{h})")
    if zlib.crc32(data[12:29]) & 0xffffffff != int.from_bytes(data[29:33], "big"):
        raise SystemExit(f"Corrupt Stage 17 PNG header: {p}")
    print(f"Stage 17 verified: {name} ({w}x{h})")
PYPNG
# Stage 18: text layer UI must be verified using screenshots from the real Android app.
for file in stage18_text_empty.png stage18_text_selected.png \
    stage18_text_styled.png stage18_text_largefont.png; do
  if timeout --kill-after=2s 20s adb exec-out run-as com.hebi.quickcut cat "files/design-review/$file" > "quickcut-design-review/$file" && [[ -s "quickcut-design-review/$file" ]]; then
    echo "Stage 18 screenshot preserved: $file"
  else
    echo "::error::Stage 18 screenshot missing: $file"
    if [[ "$first_failure" -eq 0 ]]; then first_failure=1; fi
  fi
done
run_checked "Verify Stage 18 screenshots are PNG images" python3 - <<'PYSTAGE18'
from pathlib import Path
from struct import unpack
import zlib
for name in ("stage18_text_empty.png", "stage18_text_selected.png",
             "stage18_text_styled.png", "stage18_text_largefont.png"):
    p = Path("quickcut-design-review") / name
    data = p.read_bytes() if p.exists() else b""
    if len(data) < 50 or data[:8] != bytes.fromhex("89504e470d0a1a0a"):
        raise SystemExit(f"Invalid Stage 18 PNG: {p}")
    if unpack(">I", data[8:12])[0] != 13 or data[12:16] != b"IHDR":
        raise SystemExit(f"Invalid Stage 18 PNG IHDR: {p}")
    w, h = unpack(">II", data[16:24])
    if w < 200 or h < 200:
        raise SystemExit(f"Bad Stage 18 screenshot size: {p} ({w}x{h})")
    if unpack(">I", data[29:33])[0] != zlib.crc32(data[12:29]) & 0xffffffff:
        raise SystemExit(f"Corrupt Stage 18 PNG: {p}")
    print(f"Verified Stage 18 PNG: {name} {w}x{h}")
PYSTAGE18
if [[ "$first_failure" -eq 0 ]]; then
  run_checked "Stage 20 mandatory test and PNG evidence" python3 "$SCRIPT_DIR/stage20-evidence-verify.py" \
    --xml "$RESULTS" --screenshots quickcut-design-review \
    --manifest quickcut-stage20-evidence/verified-screens-and-tests.json
else
  # Still evaluate all evidence for diagnostics; never issue an approved manifest after an earlier failure.
  run_checked "Stage 20 mandatory test and PNG evidence" python3 "$SCRIPT_DIR/stage20-evidence-verify.py" \
    --xml "$RESULTS" --screenshots quickcut-design-review
fi
# UI-08-A: a release readiness report is issued only after all mandatory
# Android tests, media evidence, and the 40-screen visual matrix succeeded.
# The generated file is not a Google Play release authorization.
if [[ "$first_failure" -eq 0 ]]; then
  run_checked "UI-08-A full regression and release evidence" \
    python3 "$SCRIPT_DIR/verify-ui08a-release-evidence.py" \
      --api "${QUICKCUT_EMULATOR_API:-unknown}" \
      --xml "$RESULTS" \
      --screenshots quickcut-design-review \
      --stage20 quickcut-stage20-evidence/verified-screens-and-tests.json \
      --ui07a quickcut-ui07a-evidence/visual-matrix.json \
      --png-script "$SCRIPT_DIR/stage20-evidence-verify.py" \
      --out quickcut-ui08a-evidence/release-qa.json
fi
if [[ "$first_failure" -ne 0 ]]; then
  echo "::error::Instrumentation failed; preserving the first failure (exit $first_failure)."
  exit "$first_failure"
fi
echo "QuickCut Android export instrumentation tests passed"
