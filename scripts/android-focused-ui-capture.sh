#!/usr/bin/env bash
set -euo pipefail

scope=${CAPTURE_SCOPE:-editor}
extra_test_args=()
case "$scope" in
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
if [[ "$scope" == home ]]; then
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
