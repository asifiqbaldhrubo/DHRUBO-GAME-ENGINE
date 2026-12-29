#!/bin/sh
# Turns on the overlay, locks, goes home, and fails on any crash.
mkdir -p shots
pkg=com.dhrubo.force120
adb install -g Force120Hz.apk || exit 1
adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow
adb logcat -c
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null
  set -- $(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -F "text=\"$1\"" | head -1 \
    | sed 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/')
  [ $# -eq 4 ] || return 1
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2))
  sleep 3
}
fail=0
adb shell am start -W -n $pkg/.MainActivity
sleep 12
adb exec-out screencap -p > shots/home.png
tap "FPS overlay" || fail=1
tap "Turn on 120 Hz" || fail=1
adb exec-out screencap -p > shots/locked.png
adb shell input keyevent HOME
sleep 4
adb exec-out screencap -p > shots/overlay.png
adb shell dumpsys activity services $pkg | grep -q RateService || fail=1
adb logcat -d -b crash > shots/crash.txt
grep -q $pkg shots/crash.txt && fail=1
exit $fail
