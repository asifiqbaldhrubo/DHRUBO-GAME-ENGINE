#!/bin/sh
# Shares a video link and a photo link to the app and checks both reach the gallery.
mkdir -p shots
pkg=com.dhrubo.downloader
adb install -g test.apk || exit 1
adb logcat -c
raw="https://raw.githubusercontent.com/$GITHUB_REPOSITORY/$GITHUB_SHA/downloader/test"
share() { adb shell am start -W -n $pkg/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "$1"; }
adb shell am start -W -n $pkg/.MainActivity
sleep 30
adb exec-out screencap -p > shots/home.png
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  set -- $(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -F "text=\"$1" | head -1 \
    | sed 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/')
  [ $# -eq 4 ] || return 1
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
}
fail=0
share "$raw/photo.jpg"; sleep 15
adb exec-out screencap -p > shots/options.png
tap "Download JPEG" || fail=1; sleep 10
adb shell ls /sdcard/Pictures/Downloader | tee shots/photo.txt | grep -q . || fail=1
share "$raw/clip.mp4"; sleep 30
tap "Download MP4" || fail=1; sleep 20
adb shell ls /sdcard/Movies/Downloader | tee shots/video.txt | grep -q . || fail=1
adb exec-out screencap -p > shots/done.png
# A web page, so the engine has to read it and then download from what it read.
(cd downloader/test && python3 -m http.server 8000 >/dev/null 2>&1 &)
adb shell rm -rf /sdcard/Movies/Downloader
share "http://10.0.2.2:8000/page.html"; sleep 40
adb exec-out screencap -p > shots/page.png
tap "Download MP4" || tap "Download best" || fail=1; sleep 30
adb shell ls /sdcard/Movies/Downloader | tee shots/engine.txt | grep -q . || fail=1
# A real video site, for information only: sites often block test servers.
share "https://www.youtube.com/watch?v=aqz-KE-bpKQ"; sleep 120
adb exec-out screencap -p > shots/site.png
adb logcat -d -s Downloader:* > shots/log.txt
adb logcat -d -b crash > shots/crash.txt
grep -q $pkg shots/crash.txt && fail=1
# The packed engine must be the fresh one, not the library's old copy.
grep -q "older than 90 days" shots/log.txt && fail=1
exit $fail
