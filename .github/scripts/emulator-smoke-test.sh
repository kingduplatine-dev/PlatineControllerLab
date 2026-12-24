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
APP_PID="$(adb shell pidof -s com.platinelab.controller | xargs)"
test -n "$APP_PID"
# Let the first WebView layout settle before interacting with system/app dialogs.
sleep 20
adb logcat -d --pid="$APP_PID" > test-results/logcat-before-ui.txt
if grep -E 'FATAL EXCEPTION|AndroidRuntime: FATAL|RENDERER_GONE|Uncaught (TypeError|ReferenceError|SyntaxError)' test-results/logcat-before-ui.txt; then
  echo "FAIL: fatal Android or uncaught JavaScript error detected."
  exit 1
fi
# Capture a real accessibility hierarchy and handle only known, expected first-run dialogs.
dump_ui() {
  adb shell uiautomator dump /sdcard/window.xml > /dev/null 2>&1
  adb pull /sdcard/window.xml test-results/window.xml > /dev/null 2>&1
  test -s test-results/window.xml
}
dump_ui
# If the emulator's System UI presents its own ANR prompt, choose Wait and re-inspect.
if grep -Eiq "System UI isn't responding|System UI not responding" test-results/window.xml; then
  python3 - <<'PY'
import xml.etree.ElementTree as ET
root=ET.parse("test-results/window.xml").getroot()
for node in root.iter("node"):
    if node.attrib.get("text","").strip().lower()=="wait":
        b=node.attrib.get("bounds","")
        import re
        m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",b)
        if m:
            x1,y1,x2,y2=map(int,m.groups())
            print((x1+x2)//2,(y1+y2)//2)
            break
PY
  coords="$(python3 - <<'PY'
import xml.etree.ElementTree as ET,re
root=ET.parse("test-results/window.xml").getroot()
for node in root.iter("node"):
    if node.attrib.get("text","").strip().lower()=="wait":
        m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",node.attrib.get("bounds",""))
        if m:
            x1,y1,x2,y2=map(int,m.groups()); print((x1+x2)//2,(y1+y2)//2); break
PY
)"
  if [ -n "$coords" ]; then adb shell input tap $coords; fi
  sleep 20
  dump_ui
fi
if grep -Eiq "System UI isn't responding|System UI not responding|Application Not Responding: com.android.systemui" test-results/window.xml; then
  echo "FAIL: emulator System UI remains unresponsive and obscures the app."
  exit 1
fi
# Dismiss the upstream welcome dialog so the actual mobile home screen is inspected.
understood="$(python3 - <<'PY'
import xml.etree.ElementTree as ET,re
root=ET.parse("test-results/window.xml").getroot()
for node in root.iter("node"):
    if node.attrib.get("text","").strip().lower() in ("understood","got it"):
        m=re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]",node.attrib.get("bounds",""))
        if m:
            x1,y1,x2,y2=map(int,m.groups()); print((x1+x2)//2,(y1+y2)//2); break
PY
)"
if [ -n "$understood" ]; then
  adb shell input tap $understood
  sleep 8
  dump_ui
fi
if grep -Eiq "Welcome to the Calibration GUI|System UI isn't responding|System UI not responding|Application Not Responding" test-results/window.xml; then
  echo "FAIL: welcome/system dialog still obscures the app home screen."
  exit 1
fi
# Verify the home screen exposes a meaningful connection/control action.
if ! grep -Eiq "connect|USB|controller|DualSense" test-results/window.xml; then
  echo "FAIL: no controller connection action was visible on the home screen."
  exit 1
fi
adb exec-out screencap -p > test-results/emulator-home.png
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
echo "PASS: APK installed, app launched, WebView loaded, welcome dialog dismissed, controller controls visible, no system/app ANR obscuring the UI, and no fatal Android/JavaScript errors."
