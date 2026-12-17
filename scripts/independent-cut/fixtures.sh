#!/usr/bin/env bash
set -euo pipefail
assets="${1:?provide fixture directory}"
encode() {
  local name=$1 size=$2
  shift 2
  ffmpeg -hide_banner -loglevel error -nostdin \
    -f lavfi -i "testsrc2=size=$size:rate=30" \
    -f lavfi -i 'aevalsrc=0.1*sin(2*PI*(440+220*floor(t/2))*t):s=44100' \
    -t 10 "$@" -c:a aac -b:a 96k -shortest "$assets/$name.mp4"
}
avc=(-c:v libx264 -preset medium -pix_fmt yuv420p -g 60 -keyint_min 60 -sc_threshold 0 -flags +cgop)
encode single 640x360 "${avc[@]}" -bf 0
cp "$assets/single.mp4" "$assets/aligned.mp4"
cp "$assets/single.mp4" "$assets/mute.mp4"
encode multi 640x360 "${avc[@]}" -bf 2
encode fullhd 1920x1080 "${avc[@]}" -bf 2
opts='pools=1:frame-threads=1:keyint=60:min-keyint=60:scenecut=0:open-gop=0:bframes=2:log-level=error'
encode hevc 640x360 -c:v libx265 -preset fast -pix_fmt yuv420p -tag:v hvc1 -x265-params "$opts"
# PQ metadata and 10-bit samples exercise format preservation, not perceptual HDR fidelity.
encode hdr 640x360 -c:v libx265 -preset fast -pix_fmt yuv420p10le -tag:v hvc1 \
  -color_range tv -color_primaries bt2020 -colorspace bt2020nc -color_trc smpte2084 \
  -x265-params "$opts:repeat-headers=1:master-display=G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50):max-cll=1000,400"
encode hlg 640x360 -c:v libx265 -preset fast -pix_fmt yuv420p10le -tag:v hvc1 \
  -color_range tv -color_primaries bt2020 -colorspace bt2020nc -color_trc arib-std-b67 \
  -x265-params "$opts:repeat-headers=1"
ffmpeg -hide_banner -loglevel error -nostdin -f lavfi -i 'testsrc2=size=160x120:rate=30' \
  -f lavfi -i 'sine=frequency=770:sample_rate=48000' -t 300 -c:v libx264 -preset veryfast \
  -g 60 -sc_threshold 0 -flags +cgop -bf 2 -ac 2 -c:a aac -b:a 96k "$assets/long.mp4"
# Reference edges only. Never copied to the app or used in the timed device test.
for name in hdr hlg; do
  trc=smpte2084
  if [[ "$name" == hlg ]]; then trc=arib-std-b67; fi
  for edge in head tail; do
    start=21; end=60
    if [[ "$edge" == tail ]]; then start=240; end=261; fi
    ffmpeg -nostdin -hide_banner -loglevel error -i "$assets/$name.mp4" -an \
      -vf "trim=start_frame=$start:end_frame=$end,setpts=PTS-STARTPTS" \
      -pix_fmt yuv420p10le -c:v libx265 -preset fast -crf 15 -color_range tv \
      -color_primaries bt2020 -colorspace bt2020nc -color_trc "$trc" \
      -x265-params "pools=1:frame-threads=1:bframes=0:keyint=60:scenecut=0:open-gop=0:repeat-headers=0:log-level=error" \
      -tag:v hev1 "$assets/$name-$edge.mp4"
  done
done
