#!/usr/bin/env bash
# Runs on the CI runner while the emulator is up. Results go to ./report.
set -x
mkdir -p report
gradle :app:installDebug :app:installDebugAndroidTest --stacktrace || exit 1
adb logcat -c
adb shell am instrument -w com.baker.clipforge.test/androidx.test.runner.AndroidJUnitRunner | tee report/result.txt
adb logcat -d -v brief '*:E' SmokeTest:I AiTest:I ProTest:I AiEditTest:I ClipForge:I | grep -E -A30 'ClipForge|SmokeTest|AiTest|AiEditTest|ProTest|AndroidRuntime|Transformer|ExoPlayer' | head -n 700 > report/errors.txt
# Thousands of random taps and swipes, to shake out crashes and freezes.
for seed in 7 1234; do
  adb logcat -c
  adb shell monkey -p com.baker.clipforge -s $seed --pct-syskeys 0 --throttle 100 -v 3000 > /tmp/monkey.txt 2>&1
  echo "== seed $seed: $(grep -cE 'CRASH|NOT RESPONDING' /tmp/monkey.txt) problems, $(grep -E 'Events injected' /tmp/monkey.txt)" >> report/monkey.txt
  grep -A30 -E 'CRASH|NOT RESPONDING' /tmp/monkey.txt | head -80 >> report/monkey.txt
done
adb pull /sdcard/Android/data/com.baker.clipforge/files/shots report/ || true
# One frame from the middle of the exported video, to compare with the preview.
if [ -f report/shots/export.mp4 ]; then
  ffprobe -v error -show_entries stream=codec_type,width,height,duration -of compact report/shots/export.mp4 > report/export.txt
  ffmpeg -v error -ss 1 -i report/shots/export.mp4 -frames:v 1 report/shots/7-export-frame.png
  rm report/shots/export.mp4
fi
for name in reframed captioned arabic; do
  if [ -f report/shots/$name.mp4 ]; then
    for t in 0.5 2.5 4.5; do
      ffmpeg -v error -ss $t -i report/shots/$name.mp4 -frames:v 1 -vf scale=360:-2 "report/shots/8-$name-$t.png"
    done
    rm report/shots/$name.mp4
  fi
done
frames() { # file, then times
  local name=$1; shift
  [ -f report/shots/$name.mp4 ] || return 0
  echo "== $name" >> report/probe.txt
  ffprobe -v error -select_streams v -show_entries stream=codec_name,width,height,avg_frame_rate,nb_frames:stream_side_data=rotation \
    -of compact report/shots/$name.mp4 >> report/probe.txt
  for t in "$@"; do
    ffmpeg -v error -ss $t -i report/shots/$name.mp4 -frames:v 1 -vf scale=360:-2 "report/shots/p-$name-$t.png"
  done
  rm report/shots/$name.mp4
}
frames person 1
frames blurred 1
frames keyed 1
frames keyedvideo 1 2.5
frames transitions 1.7 3.2 4.7 5.95 7.45
frames queued0 1
frames queued1 1
grep -q "^OK (" report/result.txt
