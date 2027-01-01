#!/usr/bin/env bash
# Installs the app on the running emulator, drives it, and collects pictures and the report.
set -uo pipefail
mkdir -p shots
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r app/build/outputs/apk/bench/app-bench.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/bench/app-bench-androidTest.apk || exit 1
# The phone does this by itself after a day or so.
adb shell cmd package compile -m speed -f moe.kirikira.tsuzuru
adb logcat -c
timeout 600 adb shell am instrument -w moe.kirikira.tsuzuru.test/moe.kirikira.tsuzuru.Shots | tee shots/instrument.txt
adb pull /sdcard/Android/data/moe.kirikira.tsuzuru/files/shots/. shots/ >/dev/null
adb logcat -d -s AndroidRuntime:E shots:I tsuzuru:E > shots/logcat.txt
cat shots/logcat.txt | tail -60
# Small copies go to the log as text, so the run can be reviewed from the log alone.
for f in shots/small/*.webp; do
  [ -e "$f" ] && echo "@@ $(basename "$f") $(base64 -w0 "$f")"
done
grep -q "^OK" shots/instrument.txt
