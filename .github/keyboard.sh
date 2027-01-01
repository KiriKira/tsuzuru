#!/usr/bin/env bash
# The editor together with the keyboard Typemore on the running emulator, unfolded like a foldable phone.
# Usage: keyboard.sh <keyboard.apk, built to be debugged>
set -uo pipefail
mkdir -p shots
K=dev.typemore.ime
adb shell wm size 1968x2184
adb shell wm density 420
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r app/build/outputs/apk/bench/app-bench.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/bench/app-bench-androidTest.apk || exit 1
adb install -r "$1" || exit 1
adb shell cmd package compile -m speed -f moe.kirikira.tsuzuru
adb shell cmd package compile -m speed -f $K
run() { # phase, settings of the keyboard
  adb shell am force-stop $K
  printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><int name="guide" value="2" /><string name="news">9.9.9</string>%s</map>\n' "$2" > prefs.xml
  adb shell run-as $K mkdir -p shared_prefs
  adb shell "run-as $K sh -c 'cat > shared_prefs/typemore.xml'" < prefs.xml
  adb shell ime enable $K/.ime.TypemoreService
  adb shell ime set $K/.ime.TypemoreService
  sleep "${3:-5}"
  adb logcat -c
  timeout 600 adb shell am instrument -w -e phase "$1" moe.kirikira.tsuzuru.test/moe.kirikira.tsuzuru.Together | tee "shots/$1.txt"
  adb pull /sdcard/Android/data/moe.kirikira.tsuzuru/files/shots/. shots/ > /dev/null
  adb logcat -d -s AndroidRuntime:E tsuzuru:E | tail -40
}
run pad '<boolean name="pad" value="true" /><string name="tools">UNDO REDO CLIP MODES</string>' 40
run notes '<string name="apps">moe.kirikira.tsuzuru NOTES -1</string><string name="tools">UNDO REDO CLIP MODES</string>'
for f in shots/small/*.webp; do
  [ -e "$f" ] && echo "@@ $(basename "$f") $(base64 -w0 "$f")"
done
! grep -L "^OK" shots/pad.txt shots/notes.txt | grep .
