#!/usr/bin/env bash
set -euo pipefail
media=com.hebi.quickcut.media
suite="$media.NativeSmartCutInstrumentedTest"
classes="$media.CutIntegrationTest,$suite#main10SdrUsesPartialProcessingAndPreservesColor"
classes+=",$suite#hdr10UsesPartialProcessingAndPreservesColor,$suite#hlgUsesPartialProcessingAndPreservesColor"
gradle --no-daemon :app:connectedDebugAndroidTest \
    "-Pandroid.testInstrumentationRunnerArguments.class=$classes"
adb pull /data/local/tmp/quickcut-main10 cut-main10
