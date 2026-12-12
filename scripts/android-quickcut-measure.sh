#!/usr/bin/env bash
set -euo pipefail
gradle --no-daemon -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
 :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.hebi.quickcut.editor.ReleaseObservationTest
adb exec-out run-as com.hebi.quickcut cat files/qc_observations.txt | tee qc_observations.txt
test "$(wc -l < qc_observations.txt)" -eq 4
