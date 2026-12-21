#!/usr/bin/env bash
# harmony-autostart / verify_reboot.sh
# Run AFTER a reboot. Proves the SYSTEM (uid 10126 = com.huawei.cardispctrlsvc)
# called startProc by itself and that redteam.tube was launched, with no commands.
# Overrides: ADB=/path/to/adb  S=<serial>  USER_ID=11
set -e
cd "$(dirname "$0")"
ADB=${ADB:-adb}
S=${S:-}
USER_ID=${USER_ID:-11}
PKG=com.avatr.ivi.noticecenter
AUTHORITY=com.avatr.ivi.noticecenter.provider
LOG=reboot_check.txt

adb_sh() {
    if [ -n "$S" ]; then "$ADB" -s "$S" shell "$1"; else "$ADB" shell "$1"; fi
}
out() { echo "$*" | tee -a "$LOG"; }

: > "$LOG"
out "[*] waiting for device (USB adb; TCP :5555 is expected to be GONE)"
"$ADB" wait-for-device
"$ADB" devices | tee -a "$LOG"

out ""
out "=== 1. UPTIME / CURRENT USER ==="
adb_sh "cat /proc/uptime; dumpsys activity 2>/dev/null | grep -iE 'mCurrentUser' | head -2" 2>&1 | tee -a "$LOG"

out ""
out "=== 2. LOGCAT (Huawei logd often drops it - marker below is primary) ==="
adb_sh "logcat -b all -d 2>/dev/null | grep -i G318_SQUAT" 2>&1 | tee -a "$LOG"

out ""
out "=== 3. AUTHORITY OWNER ==="
adb_sh "dumpsys package $PKG 2>/dev/null | grep -A3 'ContentProvider Authorities' | head -6" 2>&1 | tee -a "$LOG"

out ""
out "=== 4. DURABLE MARKER (THE KEY ONE) ==="
adb_sh "content call --user $USER_ID --uri content://$AUTHORITY --method getlog 2>&1" 2>&1 | tee -a "$LOG"
out "EXPECT: 'method=startProc arg=null callingUid=10126'  (= com.huawei.cardispctrlsvc)"
out "         and 'STRATEGY2 PendingIntent SENT'"

out ""
out "=== 5. ADBD TCP PERSISTENCE? (expected: EMPTY prop, no :5555) ==="
adb_sh "getprop service.adb.tcp.port; getprop persist.sys.usb.config; ss -tln 2>/dev/null | grep 5555; ps -A -o PID,USER,ETIME,NAME | grep -iE 'adbd|cardispctrlsvc'" 2>&1 | tee -a "$LOG"

out ""
out "=== 6. SAW APPOP (BAL exemption, must be 'allow') ==="
adb_sh "cmd appops get --user $USER_ID $PKG SYSTEM_ALERT_WINDOW" 2>&1 | tee -a "$LOG"

out ""
out "=== 7. VISIBLE AUTOSTART PROOF ==="
adb_sh "dumpsys activity activities 2>/dev/null | grep -E 'ResumedActivity' | head -3" 2>&1 | tee -a "$LOG"
out "EXPECT: redteam.tube/.MainActivity on top"

out ""
out "[*] saved to $LOG"
