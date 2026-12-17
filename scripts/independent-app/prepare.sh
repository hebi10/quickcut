#!/usr/bin/env bash
set -euo pipefail
# Populate a new project only in the ephemeral CI workspace. No release workflow reads it.
[[ "$GITHUB_ACTIONS" == true ]]
dir="$RUNNER_TEMP/independent"
mkdir "$dir"
cp settings.gradle.kts build.gradle.kts gradle.properties "$dir/"
base="$dir/app/src"
main="$base/main"
tests="$base/androidTest"
media="java/com/hebi/quickcut/media"
mkdir -p "$main/assets" "$tests/$media" "$tests/assets"
cp scripts/independent-app/build.gradle.kts "$dir/app/"
cp -R app/src/test "$base/"
cp -R third_party/licenses "$main/assets/"
tar -C app/src/main --exclude=NativeSmartCutTrimmer.kt -cf - AndroidManifest.xml res java | tar -C "$main" -xf -
test ! -e "$main/$media/NativeSmartCutTrimmer.kt"
cp scripts/independent-app/PlatformTrimmer.kt "$main/$media/"
cp scripts/independent-cut/{AacTimeline,AvcBoundary,AvcColor,GopPlan,HdrEdge,HdrSignal,HevcConfig,IndependentCut,TrialMp4}.kt "$main/$media/"
# Also guard validation failures caught after the trimmer returns successfully.
exporter="$main/$media/VideoExporter.kt"
test "$(grep -Fc 'val media3Result = if (nativeResult == null) {' "$exporter")" -eq 1
sed -i '/val media3Result = if (nativeResult == null) {/a\                if (nativeEligible && exportMode != ExportMode.FAST_ONLY) NativeSmartCutTrimmer.checkFallback(context, timeline)' "$exporter"
grep -Fq 'if (nativeEligible && exportMode != ExportMode.FAST_ONLY) NativeSmartCutTrimmer.checkFallback(context, timeline)' "$exporter"
cp app/src/androidTest/"$media"/Stage{15,16,17,18,19,20}*.kt "$tests/$media/"
cp scripts/independent-app/CandidateExportTest.kt "$tests/$media/"
if grep -RE 'System\.loadLibrary|external fun |NativeSmartCutBridge' "$main/java"; then
  echo "Unexpected JNI bridge" >&2
  exit 1
fi
fixture() {
  local name=$1 video=$2 seconds=$3 frequency=$4
  shift 4
  ffmpeg -nostdin -hide_banner -loglevel error -f lavfi -i "$video" \
    -f lavfi -i "sine=frequency=$frequency:sample_rate=44100" -t "$seconds" -threads 1 \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -b:a 64k -shortest "$@" \
    "$tests/assets/quickcut_$name.mp4"
}
fixture fixture color=c=blue:s=320x240:r=30 3 440 -metadata creation_time=2021-01-01T00:00:00Z
fixture quality_hd_720 testsrc2=size=1280x720:rate=15 1.6 440 -g 30
fixture quality_fullhd_1080 testsrc2=size=1920x1080:rate=10 1.6 440 -g 20
fixture keyframes testsrc2=size=320x240:rate=30 8 880 -g 60 -keyint_min 60 -sc_threshold 0
fixture bframes testsrc2=size=320x240:rate=30 8 440 -preset medium -bf 2 -g 60 -keyint_min 60 -sc_threshold 0 -flags +cgop
ffmpeg -nostdin -hide_banner -loglevel error -display_rotation:v:0 -90 \
    -i "$tests/assets/quickcut_bframes.mp4" -c copy "$tests/assets/quickcut_rotated.mp4"
for name in hdr hlg; do
  transfer=arib-std-b67
  display=''
  if [[ "$name" == hdr ]]; then
    transfer=smpte2084
    display=':master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50):max-cll=1000,400'
  fi
  ffmpeg -nostdin -hide_banner -loglevel error -f lavfi -i 'testsrc2=size=320x240:rate=30' \
    -f lavfi -i 'sine=frequency=440:sample_rate=44100' -t 4 -c:a aac -b:a 96k -shortest \
    -c:v libx265 -preset fast -pix_fmt yuv420p10le -tag:v hvc1 -color_range tv -color_primaries bt2020 \
    -colorspace bt2020nc -color_trc "$transfer" \
    -x265-params "pools=1:frame-threads=1:keyint=60:min-keyint=60:scenecut=0:open-gop=0:bframes=0:log-level=error:repeat-headers=1$display" \
    "$tests/assets/quickcut_$name.mp4"
done
