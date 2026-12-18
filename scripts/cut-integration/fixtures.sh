#!/usr/bin/env bash
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true ]]
mkdir -p app/src/androidTest/assets
# Use the same blue preview clip as the full text editor instrumentation.
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i color=c=blue:s=320x240:r=30 \
  -f lavfi -i sine=frequency=440:sample_rate=44100 \
  -t 3 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
  -c:a aac -b:a 64k -shortest \
  -metadata creation_time=2021-01-01T00:00:00Z \
  app/src/androidTest/assets/quickcut_fixture.mp4

# Match the AVC and Main10 sources used by android-emulator-check.sh.
# Deterministic 2-second sync boundaries: reproduce a 4-second head trim.
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i testsrc2=size=320x240:rate=30 \
  -f lavfi -i sine=frequency=880:sample_rate=44100 \
  -t 8 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
  -g 60 -keyint_min 60 -sc_threshold 0 \
  -c:a aac -b:a 64k -shortest \
  app/src/androidTest/assets/quickcut_keyframes.mp4

# Different pictures and audio, matching codec headers. The join must keep source order.
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i testsrc2=size=320x240:rate=30 \
  -f lavfi -i sine=frequency=440:sample_rate=44100 \
  -vf hflip -t 8 -c:v libx264 -preset ultrafast -pix_fmt yuv420p \
  -g 60 -keyint_min 60 -sc_threshold 0 -c:a aac -b:a 64k -shortest \
  app/src/androidTest/assets/quickcut_second.mp4

# 8 seconds at 48 kHz is exactly 375 AAC-LC access units. Split off the
# encoder's first priming unit, then remux the remaining raw ADTS stream at
# time zero. Neither a negative PTS nor an MP4 edit list is needed for a join.
join_fixture() {
  local name="$1" video="$2" tone="$3"
  local audio="build/join-audio/$name"
  ffmpeg -hide_banner -loglevel error -y \
    -f lavfi -i "sine=frequency=$tone:sample_rate=48000:duration=8" \
    -c:a aac -profile:a aac_low -b:a 64k \
    -f segment -segment_frames 1 -segment_format adts "$audio-%d.aac"
  ffmpeg -hide_banner -loglevel error -y \
    -i "app/src/androidTest/assets/quickcut_$video.mp4" -f aac -i "$audio-1.aac" \
    -map 0:v:0 -map 1:a:0 -c copy -bsf:a aac_adtstoasc -use_editlist 0 \
    "app/src/androidTest/assets/quickcut_$name.mp4"
}
mkdir -p build/join-audio
join_fixture join_a keyframes 880
join_fixture join_b second 440

# Closed GOP B-frames reproduce downloaded videos with reordered timestamps.
ffmpeg -hide_banner -loglevel error -y \
  -f lavfi -i testsrc2=size=320x240:rate=30 \
  -f lavfi -i 'aevalsrc=0.1*sin(2*PI*(440+220*floor(t/2))*t):s=44100' \
  -t 8 -c:v libx264 -preset medium -pix_fmt yuv420p \
  -bf 2 -g 60 -keyint_min 60 -sc_threshold 0 -flags +cgop \
  -c:a aac -b:a 64k -shortest \
  app/src/androidTest/assets/quickcut_bframes.mp4

# Preserve a phone-style display transform without rotating encoded pixels.
ffmpeg -hide_banner -loglevel error -y \
  -display_rotation:v:0 -90 -i app/src/androidTest/assets/quickcut_bframes.mp4 -c copy \
  app/src/androidTest/assets/quickcut_rotated.mp4
for hdr_variant in sdr pq hlg; do
  hdr_primaries=bt2020
  hdr_matrix=bt2020nc
  hdr_extra=''
  case "$hdr_variant" in
    sdr) hdr_primaries=bt709; hdr_matrix=bt709; hdr_transfer=bt709 ;;
    pq) hdr_transfer=smpte2084; hdr_extra=':master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50):max-cll=1000,400' ;;
    hlg) hdr_transfer=arib-std-b67 ;;
  esac
  for bframes in 2 0; do
    name=main10_$hdr_variant
    if [[ "$bframes" == 0 ]]; then
      [[ "$hdr_variant" != sdr ]] || continue
      name=$hdr_variant
    fi
    ffmpeg -v error -y -f lavfi -i 'testsrc2=size=320x240:rate=30' \
      -f lavfi -i 'sine=frequency=660:sample_rate=44100' -t 8 \
      -c:v libx265 -preset fast -pix_fmt yuv420p10le -color_range tv \
      -color_primaries "$hdr_primaries" -colorspace "$hdr_matrix" -color_trc "$hdr_transfer" \
      -x265-params "pools=1:frame-threads=1:keyint=60:min-keyint=60:scenecut=0:open-gop=0:bframes=$bframes:log-level=error:repeat-headers=1$hdr_extra" \
      -tag:v hvc1 -c:a aac -b:a 64k -shortest "app/src/androidTest/assets/quickcut_$name.mp4"
  done
done
