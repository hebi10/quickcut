#!/usr/bin/env bash
# Only used by the opt-in store capture on an isolated Actions runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${CAPTURE_SCOPE:-}" == store ]]
art=scripts/store-recapture-coast.png
[[ "$(git hash-object "$art")" == 8863d09453bb3215c41f78f35d02c1d682db525c ]]
mkdir -p app/src/androidTest/assets
cp scripts/store-scenes/StoreScenes.kt app/src/androidTest/java/com/hebi/quickcut/ui/
# Encode real MP4/AAC inputs. The 8 s clip cuts between three views at 2.5 and 6 s.
# The source picture is the project's existing coastal artwork. No UI is composited.
for duration in 8 10 12 15; do
  case "$duration" in
    8) frame="crop=1120:630:x='if(lt(t,2.5),0,if(lt(t,6),260,552))':y='if(lt(t,2.5),0,if(lt(t,6),136,310))'" ;;
    10) frame='crop=864:486:806:20' ;;
    12) frame='crop=960:540:190:396' ;;
    15) frame='crop=800:450:870:440' ;;
  esac
  ffmpeg -hide_banner -loglevel error -nostdin -n \
    -loop 1 -framerate 30 -i "$art" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000" \
    -vf "$frame,scale=960:540,format=yuv420p" \
    -af "volume='0.75+0.35*sin(3.4*t)+0.18*sin(29*t)':eval=frame" \
    -t "$duration" -c:v libx264 -crf 17 -preset veryfast -g 30 -sc_threshold 0 \
    -c:a aac -b:a 96k -metadata creation_time=2026-05-22T10:00:00Z \
    -movflags +faststart "app/src/androidTest/assets/coast-$duration.mp4"
done
