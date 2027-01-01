#!/usr/bin/env bash
# The editor together with the keyboard Typemore on the running emulator, unfolded like a foldable phone:
# as many dp as 1968x2184 at 420, with fewer pixels, since the emulator draws without a GPU.
# Usage: keyboard.sh <folder with the three apps> <phase, see Together.kt>
set -uo pipefail
mkdir -p shots
K=dev.typemore.ime
# Before the screen changes, which is when Android looks at it, see device.sh.
adb shell settings put global hide_error_dialogs 1
adb shell wm size 1230x1366
adb shell wm density 262
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r "$1"/app-bench.apk || exit 1
adb install -r "$1"/app-bench-androidTest.apk || exit 1
adb install -r "$1"/keyboard.apk || exit 1
adb shell cmd package compile -m speed -f moe.kirikira.tsuzuru
adb shell cmd package compile -m speed -f $K
case $2 in
  notes) SET='<string name="apps">moe.kirikira.tsuzuru NOTES -1</string>' ;;
  *) SET='<boolean name="pad" value="true" />' ;;
esac
# The settings have to be there before the keyboard runs for the first time.
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map><int name="guide" value="2" /><string name="news">9.9.9</string><string name="tools">UNDO REDO CLIP MODES</string>%s</map>\n' "$SET" > prefs.xml
adb shell run-as $K mkdir -p shared_prefs
adb shell "run-as $K sh -c 'cat > shared_prefs/typemore.xml'" < prefs.xml
for _ in $(seq 30); do adb shell ime list -a -s | grep -q $K && break; sleep 1; done
adb shell ime enable $K/.ime.TypemoreService
adb shell ime set $K/.ime.TypemoreService
# It unpacks its dictionaries first.
for _ in $(seq 30); do adb shell run-as $K ls files 2> /dev/null | grep -q '^zh' && break; sleep 1; done
adb shell am force-stop com.google.android.apps.nexuslauncher
adb logcat -c
timeout 300 adb shell am instrument -w -e phase "$2" moe.kirikira.tsuzuru.test/moe.kirikira.tsuzuru.Together | tee "shots/$2.txt"
adb pull /sdcard/Android/data/moe.kirikira.tsuzuru/files/shots/. shots/ > /dev/null
adb logcat -d -s AndroidRuntime:E tsuzuru:E Choreographer:I | tail -40
# Small copies go to the log as text, so the run can be reviewed from the log alone.
for f in shots/small/*.webp; do
  [ -e "$f" ] && echo "@@ $(basename "$f") $(base64 -w0 "$f")"
done
grep -q "^OK" "shots/$2.txt"
