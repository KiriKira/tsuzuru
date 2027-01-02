#!/usr/bin/env bash
# Installs the app on the running emulator, drives it, and collects pictures and the report.
set -uo pipefail
mkdir -p shots
# The emulator is slow enough for its own launcher to be reported as hanging, on top of the app, which then gets no keyboard.
# Android looks at this setting only when something about the screen changes.
adb shell settings put global hide_error_dialogs 1
adb shell settings put system font_scale 1.1
adb shell settings put system font_scale 1.0
adb shell settings put secure show_ime_with_hard_keyboard 1
adb install -r app/build/outputs/apk/bench/app-bench.apk || exit 1
adb install -r app/build/outputs/apk/androidTest/bench/app-bench-androidTest.apk || exit 1
# The phone does this by itself after a day or so.
adb shell cmd package compile -m speed -f moe.kirikira.tsuzuru
# This also takes away the dialog if the launcher was reported as hanging before that.
adb shell am force-stop com.google.android.apps.nexuslauncher
# Android reads patterns more strictly than desktop Java does, so each one in the code is tried out there.
grep -rhoE 'Regex\("([^"\\]|\\.)*"' app/src/main core/src/main | cut -c7- > patterns.txt
adb push patterns.txt /data/local/tmp/patterns.txt
adb logcat -c
timeout 900 adb shell am instrument -w ${ONLY:+-e only $ONLY} moe.kirikira.tsuzuru.test/moe.kirikira.tsuzuru.Shots | tee shots/instrument.txt
adb pull /sdcard/Android/data/moe.kirikira.tsuzuru/files/shots/. shots/ >/dev/null
adb logcat -d -s AndroidRuntime:E shots:I tsuzuru:E > shots/logcat.txt
cat shots/logcat.txt | tail -60
# Small copies go to the log as text, so the run can be reviewed from the log alone.
for f in shots/small/*.webp; do
  [ -e "$f" ] && echo "@@ $(basename "$f") $(base64 -w0 "$f")"
done

if [ -n "${ONLY:-}" ]; then grep -q "^OK" shots/instrument.txt; exit; fi

# The shrunk release is what people install, so it has to open an article with everything in it too.
adb logcat -c
adb install -r app/build/outputs/apk/release/app-release.apk || exit 1
adb shell "am start -W -a android.intent.action.SEND -t text/plain -n moe.kirikira.tsuzuru/.MainActivity --es android.intent.extra.SUBJECT release --es android.intent.extra.TEXT '# A

**b** and \`c\`

\$\$
x^2
\$\$

| a | b |
| - | - |
| 1 | 2 |

- [x] done'"
sleep 6
adb exec-out screencap -p > shots/90-release.png
convert shots/90-release.png -resize 540x -quality 72 shots/90-release.webp 2>/dev/null || { sudo apt-get install -y -q imagemagick >/dev/null 2>&1; convert shots/90-release.png -resize 540x -quality 72 shots/90-release.webp; }
echo "@@ 90-release.webp $(base64 -w0 shots/90-release.webp)"
# Killed and started from its icon, it comes back to that article.
adb shell input keyevent HOME
sleep 2
adb shell am force-stop moe.kirikira.tsuzuru
adb shell am start -W -n moe.kirikira.tsuzuru/.MainActivity
sleep 4
adb exec-out screencap -p > shots/91-return.png
convert shots/91-return.png -resize 540x -quality 72 shots/91-return.webp
echo "@@ 91-return.webp $(base64 -w0 shots/91-return.webp)"
adb logcat -d -s AndroidRuntime:E tsuzuru:E | tail -40
adb shell pidof moe.kirikira.tsuzuru >/dev/null && echo "release runs" || { echo "release does not run"; exit 1; }
# The icon as the system cuts and sizes it: among the other apps, and large.
adb shell input keyevent HOME
sleep 2
adb shell input swipe 540 1900 540 400 200
sleep 3
adb exec-out screencap -p > shots/92-icon.png
adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:moe.kirikira.tsuzuru
sleep 3
adb exec-out screencap -p > shots/93-icon-large.png
for n in 92-icon 93-icon-large; do
  convert shots/$n.png -resize 540x -quality 80 shots/$n.webp
  echo "@@ $n.webp $(base64 -w0 shots/$n.webp)"
done
# A release signed with a private key goes on top of a preview and keeps the articles; never the other way round.
K=$(mktemp -d)
echo throwaway > "$K/pass"
keytool -genkeypair -keystore "$K/k.jks" -storepass:file "$K/pass" -alias any -keyalg RSA -keysize 2048 -validity 30 -dname CN=throwaway >/dev/null 2>&1
scripts/sign.sh app/build/outputs/apk/release/app-release.apk "$K/signed.apk" "$K/k.jks" "$K/pass" || exit 1
adb install -r "$K/signed.apk" || { echo "a release does not go on top of a preview"; exit 1; }
if adb install -r app/build/outputs/apk/release/app-release.apk; then echo "a preview replaced a release"; exit 1; fi
adb shell am start -W -n moe.kirikira.tsuzuru/.MainActivity
sleep 4
adb exec-out screencap -p > shots/94-signed.png
convert shots/94-signed.png -resize 540x -quality 72 shots/94-signed.webp
echo "@@ 94-signed.webp $(base64 -w0 shots/94-signed.webp)"
echo "signed release updates the preview"
grep -q "^OK" shots/instrument.txt
