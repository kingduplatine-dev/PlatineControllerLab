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
sleep 15
APP_PID="$(adb shell pidof -s com.platinelab.controller | xargs)"
test -n "$APP_PID"
adb logcat -d --pid="$APP_PID" > test-results/logcat.txt
if grep -E 'FATAL EXCEPTION|AndroidRuntime: FATAL|RENDERER_GONE|Uncaught (TypeError|ReferenceError|SyntaxError)' test-results/logcat.txt; then
  echo "FAIL: fatal Android or uncaught JavaScript error detected."
  exit 1
fi
grep -q 'PAGE_FINISHED' test-results/logcat.txt
# UIAutomator must produce a real hierarchy; a failed dump must never be treated as a pass.
if ! adb shell uiautomator dump /sdcard/window.xml > test-results/uiautomator.txt 2>&1; then
  cat test-results/uiautomator.txt
  echo "FAIL: UI hierarchy could not be inspected."
  exit 1
fi
adb pull /sdcard/window.xml test-results/window.xml
test -s test-results/window.xml
# Capture the actual screen before classifying any Android system dialog.
adb exec-out screencap -p > test-results/emulator-home.png
adb shell dumpsys window windows > test-results/windows-after-launch.txt
grep -q 'com.platinelab.controller' test-results/windows-after-launch.txt
# Retry briefly: software-rendered CI images can transiently show a System UI warning.
for attempt in $(seq 1 4); do
  if ! grep -Eiq "System UI isn't responding|System UI not responding" test-results/window.xml; then break; fi
  sleep 10
  adb shell uiautomator dump /sdcard/window.xml > test-results/uiautomator-retry.txt 2>&1 || true
  adb pull /sdcard/window.xml test-results/window.xml >/dev/null 2>&1 || true
done
if grep -Eiq "Platine Controller Lab isn't responding|com.platinelab.controller.*not responding|Application Not Responding: com.platinelab.controller" test-results/window.xml test-results/windows-after-launch.txt; then
  echo "FAIL: application ANR detected."
  exit 1
fi
if grep -Eiq "System UI isn't responding|System UI not responding" test-results/window.xml; then
  echo "WARN: CI emulator System UI is unresponsive; app-specific ANR was not detected."
fi
echo "PASS: APK installed, MainActivity resumed, WebView loaded, no fatal Android/JavaScript errors, and no application-owned ANR."
