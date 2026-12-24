#!/usr/bin/env bash
set -Eeuo pipefail
mkdir -p test-results
trap 'status=$?; echo "SMOKE_EXIT=$status"; adb devices -l > test-results/adb-devices.txt 2>&1 || true; adb logcat -d -b all > test-results/logcat-all.txt 2>&1 || true; adb shell getprop > test-results/getprop.txt 2>&1 || true; adb shell service list > test-results/services.txt 2>&1 || true; adb shell dumpsys package > test-results/package-service.txt 2>&1 || true; adb shell dumpsys activity activities > test-results/activities.txt 2>&1 || true; adb shell dumpsys window windows > test-results/windows.txt 2>&1 || true; exit "$status"' EXIT
adb wait-for-device
adb get-state
ready=0
for attempt in $(seq 1 90); do
  if adb shell cmd package list packages >/dev/null 2>&1; then ready=1; break; fi
  sleep 2
done
test "$ready" -eq 1
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop com.platinelab.controller
adb shell am start -W -n com.platinelab.controller/.MainActivity
resumed=""
for attempt in $(seq 1 60); do
  resumed="$(adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' || true)"
  if echo "$resumed" | grep -q 'com.platinelab.controller/.MainActivity'; then break; fi
  sleep 2
done
echo "$resumed"
echo "$resumed" | grep -q 'com.platinelab.controller/.MainActivity'
page_loaded=0
for attempt in $(seq 1 90); do
  if adb logcat -d -s PlatineWebView:I | grep -q 'PAGE_FINISHED url=https://appassets.androidplatform.net/assets/www/index.html'; then page_loaded=1; break; fi
  sleep 2
done
test "$page_loaded" -eq 1
sleep 8
APP_PID="$(adb shell pidof -s com.platinelab.controller | xargs)"
test -n "$APP_PID"
adb logcat -d --pid="$APP_PID" > test-results/logcat.txt
! grep -E 'FATAL EXCEPTION|AndroidRuntime|RENDERER_GONE' test-results/logcat.txt
adb shell dumpsys window windows > test-results/windows-after-launch.txt
grep -q 'com.platinelab.controller' test-results/windows-after-launch.txt
adb exec-out screencap -p > test-results/emulator-home.png
adb shell uiautomator dump /sdcard/window.xml >/dev/null 2>&1 || true
adb pull /sdcard/window.xml test-results/window.xml >/dev/null 2>&1 || true
if [ -f test-results/window.xml ]; then
  ! grep -E "System UI isn't responding|Close app" test-results/window.xml
fi
echo "PASS: APK installed, MainActivity resumed, local WebView page finished loading, app process alive, no fatal app/renderer crash."
