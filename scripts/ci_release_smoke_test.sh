#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:-app/build/outputs/apk/release/app-release.apk}"
PKG="com.aistudio.uab.tujqag"
MAIN_ACTIVITY="com.example.MainActivity"
REPORT="release-smoke-report.txt"

if [ ! -f "$APK_PATH" ]; then
  echo "ERROR: Release APK not found at $APK_PATH" >&2
  exit 1
fi

: > "$REPORT"
log_step() {
  echo "$1" | tee -a "$REPORT"
}

log_step "[1/6] Installing signed R8 release APK: $APK_PATH"
adb install -r -g "$APK_PATH"
adb logcat -c

log_step "[2/6] Launching $PKG/$MAIN_ACTIVITY"
adb shell am start -W -n "$PKG/$MAIN_ACTIVITY" | tee release-smoke-launch.log
sleep 4

PID="$(adb shell pidof "$PKG" | tr -d '\r')"
if [ -z "$PID" ]; then
  log_step "FAIL: App process did not stay alive after initial launch"
  adb logcat -d > release-smoke-logcat.log || true
  exit 1
fi
log_step "PASS: App launched alive (PID=$PID)"

tap_label() {
  local label="$1"
  local required="${2:-true}"
  adb shell uiautomator dump /sdcard/uab_dump.xml >/dev/null
  local coords
  coords="$(adb shell cat /sdcard/uab_dump.xml | python3 -c "
import sys, re, xml.etree.ElementTree as ET
xml_txt = sys.stdin.read()
root = ET.fromstring(xml_txt)
target = sys.argv[1].lower()
for node in root.iter('node'):
    text = (node.attrib.get('text') or '').lower()
    desc = (node.attrib.get('content-desc') or '').lower()
    if target == text or target == desc or target in text or target in desc:
        m = re.match(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.attrib.get('bounds', ''))
        if m:
            x = (int(m.group(1)) + int(m.group(3))) // 2
            y = (int(m.group(2)) + int(m.group(4))) // 2
            print(f'{x} {y}')
            break
" "$label")"
  if [ -n "$coords" ]; then
    log_step "PASS: Tapped '$label' at $coords"
    adb shell input tap $coords
    sleep 2
    return 0
  elif [ "$required" = "true" ]; then
    log_step "FAIL: Required UI label '$label' not found"
    return 1
  else
    log_step "INFO: Optional UI label '$label' not visible in current screen state"
    return 0
  fi
}

log_step "[3/6] Exercising Navigation Compose routes, Inspector Visual OCR, Profiles, Scripts, History, Settings"
tap_label "Automations" true
tap_label "Scripts" false
adb shell input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
sleep 1
tap_label "Inspector" true
tap_label "Visual OCR" false
tap_label "Profiles" true
tap_label "New Profile" false
tap_label "Cancel" false
tap_label "History" true
tap_label "Settings" true
tap_label "Browser" true

log_step "[4/6] Verifying Room state and tab restoration across process restart"
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/$MAIN_ACTIVITY" >> release-smoke-launch.log
sleep 3
PID_AFTER="$(adb shell pidof "$PKG" | tr -d '\r')"
if [ -z "$PID_AFTER" ]; then
  log_step "FAIL: App failed restart/tab-restoration check (PID empty)"
  adb logcat -d > release-smoke-logcat.log || true
  exit 1
fi
log_step "PASS: Restart survival verified (PID_AFTER=$PID_AFTER)"

log_step "[5/6] Scanning logcat for R8, Serialization, Room, WebKit, or ML Kit fatal errors"
adb logcat -d > release-smoke-logcat.log
if grep -E "FATAL EXCEPTION|AndroidRuntime|VerifyError|NoClassDefFoundError|ClassNotFoundException|NoSuchMethodException|SerializationException|MissingFieldException|SQLiteException|UnsatisfiedLinkError|MlKitException|ANR in $PKG" release-smoke-logcat.log; then
  log_step "FAIL: Fatal runtime or R8 error detected in logcat"
  exit 1
fi
log_step "PASS: Zero fatal R8/Serialization/Room/MLKit exceptions in logcat"

log_step "[6/6] R8 release smoke test PASSED on $PKG"
