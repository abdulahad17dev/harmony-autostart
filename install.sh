#!/usr/bin/env bash
# harmony-autostart / install.sh
# One-shot: build -> session-install (Huawei consent bypass) -> grant BAL exemption -> test.
#
# Requirements: one device connected via USB adb (adb devices shows exactly one).
# Overrides:  ADB=/path/to/adb  S=<serial>  USER_ID=11
set -e
cd "$(dirname "$0")"

ADB=${ADB:-adb}
S=${S:-}
USER_ID=${USER_ID:-11}
PKG=com.avatr.ivi.noticecenter
AUTHORITY=com.avatr.ivi.noticecenter.provider
TARGET=com.redautostart

adb_sh() {
    if [ -n "$S" ]; then "$ADB" -s "$S" shell "$1"; else "$ADB" shell "$1"; fi
}

echo "[*] waiting for a device"
"$ADB" wait-for-device
"$ADB" devices

echo "[*] build (build.bat)"
cmd //c build.bat 2>&1 | grep -E "Compilation OK|R8 OK|Link OK|BUILD DONE|ERROR" || true
test -f build/noticecenter.apk || { echo "ERROR: APK not built"; exit 1; }

echo "[*] session install via VehicleSessionInstaller (user $USER_ID)"
cmd //c "installer\install.bat build\noticecenter.apk $PKG" 2>&1 | grep -E "Session:|Success|Commit|Done|FAILED" || true

echo "[*] one-time grant of SYSTEM_ALERT_WINDOW appop (BAL exemption)"
adb_sh "cmd appops set --user $USER_ID $PKG SYSTEM_ALERT_WINDOW allow"
adb_sh "cmd appops get --user $USER_ID $PKG SYSTEM_ALERT_WINDOW"

echo "[*] authority owner"
adb_sh "dumpsys package 2>/dev/null | grep -A2 '$AUTHORITY' | head -4"

echo "[*] visible autostart test (both apps stopped = fresh-boot simulation)"
adb_sh "am force-stop --user $USER_ID $TARGET" >/dev/null 2>&1 || true
adb_sh "am force-stop --user $USER_ID $PKG" >/dev/null 2>&1 || true
sleep 2
adb_sh "content call --user $USER_ID --uri content://$AUTHORITY --method startProc --extra reason:s:start_frist 2>&1" | head -2
sleep 4
adb_sh "dumpsys activity activities 2>/dev/null | grep -E 'ResumedActivity' | head -2"

echo "[*] done. AutostartService will launch selected apps."
