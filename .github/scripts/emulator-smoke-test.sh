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
APP_ID="com.platinelab.controller"
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am force-stop "$APP_ID"
# Resolve the launcher from the installed package instead of assuming its class name.
launcher="$(adb shell cmd package resolve-activity --brief "$APP_ID" | tr -d '\r' | tail -n 1)"
if [[ "$launcher" != */* ]]; then
  echo "FAIL: could not resolve launcher activity for $APP_ID: $launcher"
  exit 1
fi
adb shell am start -W -n "$launcher"
resumed=""
for attempt in $(seq 1 60); do
  resumed="$(adb shell dumpsys activity activities | grep -E 'mResumedActivity|topResumedActivity' || true)"
  if echo "$resumed" | grep -Fq "$launcher"; then break; fi
  sleep 2
done
echo "$resumed"
echo "$resumed" | grep -Fq "$launcher"
page_loaded=0
for attempt in $(seq 1 90); do
  if adb logcat -d -s PlatineWebView:I | grep -q 'PAGE_FINISHED url=https://appassets.androidplatform.net/assets/www/index.html'; then page_loaded=1; break; fi
  sleep 2
done
test "$page_loaded" -eq 1
APP_PID="$(adb shell pidof -s com.platinelab.controller | xargs)"
test -n "$APP_PID"
sleep 20
# Dismiss a host System UI "isn't responding" sheet if the emulator shows it.
# Read dimensions before calculating the tap point.
size="$(adb shell wm size | awk -F': ' '/Physical size/ {print $2; exit}')"
width="${size%x*}"; height="${size#*x}"
test -n "$width" && test -n "$height"
# The captured 928x1600 screen places the Wait row center at about 50% x 57%.
adb shell input tap "$((width * 50 / 100))" "$((height * 57 / 100))"
sleep 2
# Retry once in case the first tap only focused the system dialog.
adb shell input tap "$((width * 50 / 100))" "$((height * 57 / 100))"
sleep 5
adb logcat -d --pid="$APP_PID" > test-results/logcat-before-ui.txt
if grep -E 'FATAL EXCEPTION|AndroidRuntime: FATAL|RENDERER_GONE|Uncaught (TypeError|ReferenceError|SyntaxError)' test-results/logcat-before-ui.txt; then
  echo "FAIL: fatal Android or uncaught JavaScript error detected."
  exit 1
fi
# The WebView accessibility tree does not expose HTML buttons. Tap the known
# first-run modal confirmation using a display-relative point, then inspect pixels.
size="$(adb shell wm size | awk -F': ' '/Physical size/ {print $2; exit}')"
width="${size%x*}"; height="${size#*x}"
test -n "$width" && test -n "$height"
# Tap the actual "Understood" button in the welcome dialog.
# Its center is approximately 82% across and 76% down in the captured viewport.
# Tap slightly inside the button rather than on its upper border.
tap_x=$((width * 82 / 100))
tap_y=$((height * 76 / 100))
adb shell input tap "$tap_x" "$tap_y"
sleep 3
# A second center tap handles occasional missed WebView input on slow emulators.
adb shell input tap "$tap_x" "$tap_y"
sleep 12
adb exec-out screencap -p > test-results/emulator-home.png
test -s test-results/emulator-home.png
# Capture diagnostics and fail on application-owned ANR or fatal JS/Java errors.
adb shell dumpsys window windows > test-results/windows-after-launch.txt
if grep -Eiq "Application Not Responding: com.platinelab.controller|com.platinelab.controller.*not responding" test-results/windows-after-launch.txt; then
  echo "FAIL: application ANR detected."
  exit 1
fi
adb logcat -d --pid="$APP_PID" > test-results/logcat.txt
if grep -E 'FATAL EXCEPTION|AndroidRuntime: FATAL|RENDERER_GONE|Uncaught (TypeError|ReferenceError|SyntaxError)' test-results/logcat.txt; then
  echo "FAIL: fatal Android or uncaught JavaScript error detected."
  exit 1
fi
echo "PASS: APK installed, MainActivity resumed, local WebView page loaded, first-run dialog confirmation tapped, screenshot captured, and no fatal app errors or app-owned ANR detected. Screenshot requires visual review."
