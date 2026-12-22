# harmony-autostart

**Boot-autostart proof-of-concept for a dangling `ContentProvider` authority on Huawei / AVATR-based head units (ALSK-G318).**

> ⚠️ **Research / educational PoC for a device you own or are explicitly authorized to test.**
> The techniques below (package-name squatting of an unreferenced system contract, Huawei install-consent bypass via `PackageInstaller` sessions, Android 12 background-activity-start workaround) are documented to explain and reproduce an observed firmware behavior. Do not use on third-party devices.

---

## TL;DR

On this head unit the persistent system app `com.huawei.cardispctrlsvc` (`uid 10126`) has a hardcoded keep-alive whitelist containing the string `com.avatr.ivi.noticecenter` — a package of the **AVATR** firmware branch that is **not installed** on this Deepal/Exeed unit. At every boot / power-on / user unlock it computes

```
content://<whitelist entry>.provider
  → content://com.avatr.ivi.noticecenter.provider
```

and calls `ContentResolver.call(uri, "startProc", null, bundle)` to "wake" that package. Since no owner exists, the authority is **free**: any third-party app can declare it and receive a boot-triggered call from the system — **no root, no `RECEIVE_BOOT_COMPLETED`, no adb, no launcher**.

This project contains **two components**:

| Component | Role | Package | Size |
|-----------|------|---------|------|
| **noticecenter** | Boot-triggered provider — receives `startProc` from the system | `com.avatr.ivi.noticecenter` | 12 KB (Java) |
| **autostarter** | User-chosen app launcher — lets the user pick which apps to launch at boot | `com.redautostart` | 67 KB (Kotlin, R8) |

On `startProc`, noticecenter launches `com.redautostart/.AutostartService` via `PendingIntent.getForegroundService()`. The autostarter then opens the user's selected apps one by one. Verified across a real reboot.

---

## 1. How it works

### 1.1 The firmware side (`CarDispCtrlSvc.apk`, decompiled `KeepAliveService.java`)

```java
// static initializer
static {
    WHITE_LIST = new ArrayList<>();
    WHITE_LIST.add("com.avatr.ivi.noticecenter");   // the ONLY entry
}

// wakeClient(String pkg, String reason)
Uri uri = Uri.parse("content://" + pkg + ".provider");   // authority computed, never hardcoded
Bundle bundle = new Bundle();
bundle.putString("reason", reason);
getContentResolver().call(
    ContentProviderEx.maybeAddUserId(uri, ActivityManagerEx.getCurrentUser()),
    "startProc", null, bundle);                          // arg == null
```

`startAutoStartClient(reason)` iterates `WHITE_LIST` → `case 4: wakeClient(pkg, reason)`.

Four triggers (all verified in code):

| Trigger | `reason` | Condition |
|---|---|---|
| `onCreate()` of `KeepAliveService` | `start_frist` (typo in firmware) | service start at boot |
| `IviPowerManager` power listener | `start_str` | `getIviPowerState() == 2` |
| `android.intent.action.USER_UNLOCKED` receiver | `start_user_unlock` | `currentUser != 0` (device uses user **11**) |
| `UserSwitchObserver.onUserSwitchComplete` | `start_user_switch` | user switch |

`KeepAliveService` runs in `u0_a126`, `PROCESS_STATE_PERSISTENT`, starts right after boot.

### 1.2 Our side

`com.avatr.ivi.noticecenter` declares:

```xml
<provider
    android:name=".NoticecenterProvider"
    android:authorities="com.avatr.ivi.noticecenter.provider"
    android:exported="true" />
```

`NoticecenterProvider.call("startProc", ...)`:
1. writes a **durable marker** to `files/startproc_hit.txt` (survives reboot; `logcat` does **not** — Huawei logd drops app INFO logs during boot churn);
2. launches `com.redautostart/.AutostartService` (user 11) via `PendingIntent.getForegroundService()`;
3. returns a small `Bundle`.

`getlog` method returns the marker over `content call` (`run-as` is blocked on this device even for debuggable apps).

### 1.3 Decisive reboot evidence (2026-12-22)

Two reboots were verified. The **final** one (`verify_reboot.sh`, uptime ~2 h 46 min after boot ~02:44, power-on at 05:26) produced several real system calls in the durable marker:

```
2026-12-22 02:43:34 method=startProc arg=null callingUid=10126 reason=start_user_unlock extras=[reason]
2026-12-22 02:53:25 method=startProc arg=null callingUid=10126 reason=start_str extras=[reason]
2026-12-22 05:26:52 method=startProc arg=null callingUid=10126 reason=start_str extras=[reason]
                                  | STRATEGY2 PendingIntent SENT (with BG-start options)
```

And the visual launch is proven independently of the marker:

```
logcat: 05:28:14 input_focus: [Focus entering ... redteam.tube/redteam.tube.MainActivity ...]
        05:28:16 wm_pause_activity ... redteam.tube/.MainActivity ...
dumpsys activity recents: Task #1101264 A=1110091:redteam.tube U=11
        mLastPausedActivity: ActivityRecord{... u11 redteam.tube/.MainActivity ...}
```

(i.e. it came to the foreground at power-on; the head unit later switched to `ActivityCarControl`, which is why a top-activity check minutes later shows a different app.)

`cmd package list packages --uid 10126` → `com.huawei.cardispctrlsvc`.
`arg=null` matches `wakeClient` exactly; our own simulations are always `arg=<something>, callingUid=2000`.

Also confirmed at that reboot:
- `service.adb.tcp.port` **empty**, no `*:5555`, `adbd` USB-only → the `adb tcpip` install method is **not persistent**;
- `mCurrentUser=11`; provider visible for user 11;
- `logcat -b all -d | grep G318_SQUAT` empty → use the marker, not logcat.

---

## 2. Environment

| | |
|---|---|
| Device | ALSK-G318 (`My DEEPAL G318`), HarmonyOS-flavoured Android 12 / API 31 |
| Build | `user`, SELinux Enforcing, bootloader locked, **no root/su** |
| Active user | `11` (user 0 = owner, user 10 = NoLoginUser) |
| `ro.logsystem.usertype` | `3` (non-commercial) |
| Verified target app | `com.redautostart` / `.AutostartService`, uid varies, installed for user 11 only |
| adb | `/c/platform-tools/adb.exe`, serial `R3267H453187` (USB) |

`pm list packages` (default user 0) does **not** show `com.redautostart` or our app — always use `--user 11`.

---

## 3. Project layout

```
harmony-autostart/
├── AndroidManifest.xml                 # package com.avatr.ivi.noticecenter, exported provider
├── build.bat                           # javac -> d8 -> aapt2 -> zipalign -> apksigner
├── res/values/strings.xml              # app_name
├── src/com/avatr/ivi/noticecenter/
│   └── NoticecenterProvider.java       # startProc + getlog + test strategies
├── installer/
│   ├── install.bat                      # PackageInstaller session install (user 11)
│   └── hdb-alsk.dex                    # VehicleSessionInstaller helper
├── install.sh                           # one-shot: build -> install -> grant -> test
├── verify_reboot.sh                    # post-reboot evidence collector
├── FINDINGS.md                         # full research report (background, all findings)
├── README.md                          # this file
└── .gitignore                          # build/, *.apk, dev.keystore excluded
```

Generated locally and **not committed**: `build/noticecenter.apk`, `dev.keystore`.

---

## 4. Build

### Requirements

- Windows + `cmd` (the build chain uses `.bat` helpers); Git Bash for the `.sh` wrappers
- JDK 11+ (`javac`, `jar`, `keytool`)
- Android SDK: `build-tools/34.0.0` (`aapt2`, `d8`, `zipalign`, `apksigner`), `platforms/android-33`

### Paths

`build.bat` resolves paths in this order (override with env vars):

| Variable | Default |
|---|---|
| `ANDROID_HOME` | `%LOCALAPPDATA%\Android\Sdk` |
| `ANDROID_BUILD_TOOLS` | `%SDK%\build-tools\34.0.0` |
| `ANDROID_PLATFORM` | `%SDK%\platforms\android-33` |
| `JAVA_HOME` | `C:\Program Files\Java\jdk-24` (uses `%JAVA_HOME%\bin`) |

Example for a different machine:

```bat
set ANDROID_HOME=D:\Android\Sdk
set ANDROID_BUILD_TOOLS=D:\Android\Sdk\build-tools\34.0.0
set ANDROID_PLATFORM=D:\Android\Sdk\platforms\android-33
set JAVA_HOME=C:\Program Files\Java\jdk-17
cmd //c build.bat
```

### Build

```bash
cd harmony-autostart
cmd //c build.bat
```

Steps: clean → `javac -source 11 -target 11` → `d8 --min-api 22` → `aapt2 compile/link`
(**`--min-sdk-version 22 --target-sdk-version 22`** — see §6) → `jar uf classes.dex` →
`zipalign` → `apksigner` (v2).

`dev.keystore` is **auto-generated on first build** (debug key, `storepass`/`keypass` = `android`, alias `androiddebugkey`). It is excluded from git — regenerate locally.

Output: `build/noticecenter.apk` (~12.7 KB).

---

## 5. Install (read this carefully)

### 5.1 Why NOT `adb install`

```
adb install -r build/noticecenter.apk
pm install -r -g /data/local/tmp/noticecenter.apk
→ Failure [INSTALL_FAILED_ABORTED: User rejected permissions]
```

Huawei's consent gate blocks ordinary installs of this APK. **`pm` also cannot read files from `/sdcard`** (`system_server` has no `fuse` access) — stage files under `/data/local/tmp`.

### 5.2 The working method: `PackageInstaller` session

`installer/install.bat <apk> <package>`:

1. `adb push` APK → `/data/local/tmp/vehicle-session-alsk/session.apk`, `chmod 644`
2. `CLASSPATH=/data/local/tmp/hdb-alsk.dex app_process /system/bin VehicleSessionInstaller create 11 ...` → `SESSION_ID=<id>`
3. `pm install-write -S <size> <id> base <apk>`
4. `pm install-commit <id>` → `Success`

This installs for **user 11** (the active user). One device must be connected (`install.bat` calls `adb` without `-s`).

### 5.3 Authority conflict — important ordering

Two apps cannot declare the same authority. If you previously had the provider in another app (e.g. `com.rt.marketinstaller`), you **must**:

1. remove the `<provider>` from that app's manifest, rebuild and reinstall it **first** (frees the authority),
2. only then install `harmony-autostart`.

Plain `pm path com.avatr.ivi.noticecenter` stays empty on user 0 by design — verify with:

```bash
adb shell "pm list packages --user 11 | grep noticecenter"
adb shell "dumpsys package com.avatr.ivi.noticecenter | grep -A3 'ContentProvider Authorities'"
```

### 5.4 One-time `SYSTEM_ALERT_WINDOW` appop

Android 12 blocks background activity starts. The launch needs SAW (see §6):

```bash
adb shell "cmd appops set --user 11 com.avatr.ivi.noticecenter SYSTEM_ALERT_WINDOW allow"
adb shell "cmd appops get  --user 11 com.avatr.ivi.noticecenter SYSTEM_ALERT_WINDOW"
# expect: SYSTEM_ALERT_WINDOW: allow
```

The appop is stored in `/data/system/appops.xml` → **persists across reboot**.
`targetSdk 22` gives `install permissions: SYSTEM_ALERT_WINDOW: granted=true` automatically, but the appop is `ignore` — BAL is **not** lifted until the explicit `allow`.

### 5.5 One-shot install

```bash
ADB=/c/platform-tools/adb.exe S=R3267H453187 bash install.sh
```

Runs: build → session install → appop grant → ownership check → force-stop both apps → `startProc` → prints `ResumedActivity`. Expected:

```
mResumedActivity: ActivityRecord{... u11 redteam.tube/.MainActivity ...}
```

---

## 6. Android 12 BAL research (all strategies tested)

| Strategy | Result |
|---|---|
| `context.startActivity(FLAG_ACTIVITY_NEW_TASK)` | **silently blocked** — no exception, no activity (`default_background_activity_starts_enabled=false`) |
| `Runtime.exec("am start --user 11 -n redteam.tube/...")` from app uid | `SecurityException: package=com.android.shell does not belong to uid=1110129` |
| `PendingIntent` + hidden `ActivityOptions.setPendingIntentBackgroundActivityStartMode(int)` | `NoSuchMethodException` |
| `PendingIntent` + public `setPendingIntentBackgroundActivityLaunchAllowed(boolean)` | `NoSuchMethodError` (string exists in `framework.jar`, no runtime method) |
| Bundle key `android.pendingIntent.backgroundActivityAllowed = 1` (found in framework/services dex) | alone **insufficient** |
| **`SYSTEM_ALERT_WINDOW` appop `allow` + `PendingIntent.send(options)`** | ✅ **WORKS** |

Final code: `startProc` → `pendingIntent()` only (the silent `direct` and 4-second failing `am` were removed). Test methods `direct` / `pi` / `am` / `all` remain for diagnostics.

---

## 6.5 Experiment 1 — can an APP uid install an APK directly (no shell/adbd)?

**Answer: NO on this build (both paths tested).** Staged canary: `tv_mykey.apk` (`uz.i_tv.player`, 22 405 427 bytes) at `/data/local/tmp/harmony-autostart/pending.apk`, staged by shell (mode 644, dir 755) — the provider **sees it** (`apk=true/22405427`), so the path/internal-storage is NOT the problem.

| Method (from provider, `uid=1110205`) | Result |
|---|---|
| `installtest`: `app_process CLASSPATH=hdb-alsk.dex VehicleSessionInstaller create 11 ...` | ❌ `IllegalStateException: Requires ADB shell on Android 12. uid=1110205 sdk=31` — the DEX自身 checks the caller uid |
| `apitest`: public `PackageInstaller.createSession` + reflection spoof of `SessionParams.installerPackageName = com.huawei.appinstaller.car` | ❌ spoof succeeded, but `SecurityException: Package com.huawei.appinstaller.car does not belong to 1110205` |
| `apitest2`: same but **default** installerPackageName (our own pkg) | ⚠️ `createSession OK sid=...`, `openWrite OK bytes=22405427`, `commit()` no exception; `PackageInstallerSession: handleStreamValidateAndCommit, session ready, begin to verify & install uz.i_tv.player` — **but then silently aborts**: `mProgress=0.8`, `mFinalStatus=0`, package never installed (`NameNotFoundException`) |
| **Control: same APK from SHELL** (`VehicleSessionInstaller` + `pm install-write` + `pm install-commit`) | ✅ `Success` → `package:/data/app/.../uz.i_tv.player.../base.apk` installed |

Why the app-uid session is rejected (from `services.jar` → `PackageInstallerService.createSession` / `updateHwInstallFlags`):

- `callingUid == 2000 || 0` → `params.installFlags |= 32` (`INSTALL_FROM_ADB`), installerPackageName cleared. For app uid → `params.installFlags &= -33` (ADB flag removed) and `|= 2` (`INSTALL_REPLACE_EXISTING`).
- Huawei `hwInstallFlags` bits `4` (`HW_FLAG_DISABLE_APP_VERIFY`) and `32` (`HW_FLAG_IGNORE_APP_VERIFY`) are **stripped** unless the caller holds `com.huawei.permission.INSTALL_APP_DISABLE_VERIFY` — which is `signature|privileged` (unobtainable).
- `hw_adb_install=true` (in `HwAdbManager.startPackageInstallerForConfirm`) is an intent extra for the system `CONFIRM_INSTALL` flow, not something a third-party session can set.
- `setprop service.adb.tcp.port` / `persist.adb.tcp.port` both **denied** for shell (`adbd_config_prop`, SELinux); only `adbd` itself sets it when a USB host runs `adb tcpip 5555`.

**Conclusion:** direct install from the app's own uid is blocked by Huawei PMS policy. The autostart trigger still works (verified after all rebuilds), so the next stage is the ADB-client fallback (`AdbClient` from `marketinstaller` → `127.0.0.1:5555`) plus one-time arming of `adbd` TCP after reboot (phone USB-OTG `adb tcpip 5555`, or a privileged deputy).

---

## 7. Verification commands

```bash
AUTHORITY=com.avatr.ivi.noticecenter.provider

# simulate the real boot call (callingUid will be 2000 = shell, unlike the real 10126)
adb shell "content call --user 11 --uri content://$AUTHORITY --method startProc --extra reason:s:start_frist"

# durable marker
adb shell "content call --user 11 --uri content://$AUTHORITY --method getlog"

# who calls us
adb shell "cmd package list packages --uid 10126"

# visible result
adb shell "dumpsys activity activities | grep ResumedActivity | head -2"
```

### After a real reboot

```bash
ADB=/c/platform-tools/adb.exe S=R3267H453187 bash verify_reboot.sh
```

It writes `reboot_check.txt` with uptime, authority owner, **durable marker**, adbd state, SAW appop and top activity. Expect:

- marker: `method=startProc arg=null callingUid=10126`, `STRATEGY2 PendingIntent SENT`
- top: `redteam.tube/.MainActivity`
- `service.adb.tcp.port` empty, no `:5555`

> `logcat` is unreliable here — Huawei logd drops third-party INFO logs during boot churn. The marker file is the evidence.

---

## 8. What we verified (fact table)

| Claim | Status |
|---|---|
| Vendor package `com.avatr.ivi.noticecenter` installed | ❌ NO (absent on this Deepal unit); our app is an **exact-name double** |
| String `com.avatr.ivi.noticecenter.provider` hardcoded in firmware | ❌ NO — computed as `"content://" + pkg + ".provider"` |
| `com.avatr.ivi.noticecenter` in `KeepAliveService.WHITE_LIST` | ✅ YES, only entry, `CarDispCtrlSvc.apk` |
| System calls `startProc` at boot / power-on / unlock / switch | ✅ 4 triggers in code |
| Real call after reboot | ✅ `02:43:34 start_user_unlock` + `05:26:52 start_str`, `arg=null`, `callingUid=10126` (cardispctrlsvc) |
| Authority free before squatting | ✅ `dumpsys activity providers` empty |
| Squat survives reboot | ✅ YES |
| Squat gives root/system privileges | ❌ NO — code runs in its own uid; `Binder.getCallingUid()` only reports the caller |
| `adb tcpip 5555` / adbd TCP survives reboot | ❌ NO — prop empty after boot, adbd USB-only |
| `adb install` / `pm install` of this APK works | ❌ NO — `INSTALL_FAILED_ABORTED: User rejected permissions`; use session install |
| `redteam.tube` launched from stopped state by `startProc` | ✅ YES (`ResumedActivity` + `input_focus` at boot + recents task) |
| `targetSdk 22` auto-grant of SAW is enough for BAL | ❌ NO — appop `ignore`, need explicit `allow` |

Full background (engineering mode, market `ExtdInstPkgActivity`, `scanInstallApk`, HMF modules, neighboring AVATR refs): see **[FINDINGS.md](FINDINGS.md)**.

---

## 9. Provider API (methods of `call()`)

| Method | Behavior |
|---|---|
| `startProc` | marker + launch `redteam.tube` (production path) |
| `getlog` | returns `files/startproc_hit.txt` |
| `installtest` | Experiment 1a: VehicleSessionInstaller from app uid |
| `apitest` / `apitest2` | Experiment 1b: public `PackageInstaller` (spoofed / default installerPackageName) |
| `direct` / `pi` / `am` / `all` | BAL diagnostics (`InstallStatusReceiver` writes commit status) |

Marker line format:

```
2026-12-22 02:35:31 method=startProc arg=null callingUid=10126 reason=start_frist extras=[reason]
                                   | STRATEGY2 PendingIntent SENT (with BG-start options)
```

---

## 10. Features / roadmap for the future

- [x] Standalone exact-name app, exported provider, durable marker, `getlog`
- [x] Session-install + one-time appop grant, one-shot `install.sh`
- [x] Visible autostart proof (`com.redautostart` → user-chosen apps) from fully stopped state
- [x] Reboot verification script + full research report
- [ ] **Replace the launch with an install**: on `startProc`, invoke `AdbClient` / session-install → automatic APK install at every power-on (the original goal). ❗ Experiment 1 (§6.5) proved a direct app-uid session does NOT work; use the ADB-client path.
- [ ] **Auto-arm `adbd` TCP after reboot**: phone as USB-OTG host running `adb tcpip 5555`, or a privileged deputy (both `service.adb.tcp.port` and `persist.adb.tcp.port` are SELinux-denied for shell).
- [ ] **Configurable target** (package/activity/method) via `SharedPreferences` or intent extras instead of hardcoded `TARGET_PKG`
- [ ] **Remove the one-time appop grant**: find a BAL path that does not need `SYSTEM_ALERT_WINDOW` (e.g. an exported system deputy with `START_ACTIVITIES_FROM_BACKGROUND`, or a PendingIntent created by the system caller)
- [ ] **Other dangling AVATR contracts**: `content://com.avatr.ivi.vehiclemode.control/` (BOOTWIZARD_URI), `sceneworld://com.avatr.ivi.sceneworld/squarecontrol` (implicit VIEW in `HwCarControl`), action `com.avatr.ivi.sceneworld.REMOTESCREEN` — additional boot/UI triggers
- [ ] Multi-user support (user 0 currently not installed; `maybeAddUserId` targets the current user)
- [ ] Portable Linux/macOS build (`build.sh` with `aapt2`/`d8`/`apksigner` directly)
- [ ] CI (GitHub Actions) building the APK artifact
- [ ] Optional foreground `Service` / notification instead of an Activity for a silent proof

---

## 11. Troubleshooting

| Symptom | Cause / fix |
|---|---|
| `INSTALL_FAILED_ABORTED: User rejected permissions` | `adb install` blocked → use `installer/install.bat` (session install) |
| `Could not find provider: ...` | app installed only on user 11 → add `--user 11` to every `content call`; call once more (first call starts the process) |
| `Error: Can't open file: /sdcard/...` | `system_server` cannot read `fuse` → push to `/data/local/tmp` |
| `INSTALL_FAILED_CONFLICTING_PROVIDER` | another app still owns the authority → remove/rebuild/reinstall it first (§5.3) |
| `startProc` logged but nothing launches | SAW appop not `allow` → `cmd appops set --user 11 ... SYSTEM_ALERT_WINDOW allow` |
| `logcat` empty after reboot | normal (Huawei logd) → read the marker via `--method getlog` |
| `pm path com.avatr.ivi.noticecenter` empty | expected on user 0 → `pm list packages --user 11` |
| `am start` from provider fails `com.android.shell ... uid` | app executes `am` under its own uid; use `PendingIntent.send()` (§6) |
| adbd TCP gone after reboot | expected; `persist.sys.usb.config=manufacture,adb` keeps USB only |

---

## 12. Security note

This is a **configuration weakness in the firmware**, not an exploit with privilege escalation: the system trusts a package name from a compiled-in whitelist and calls a `ContentProvider` authority without verifying its owner. Our code executes with its own uid; `Binder.getCallingUid() == 10126` merely identifies the caller and cannot be borrowed.

Vendor-side fixes: drop AVATR whitelist entries on non-AVATR builds (or gate them by `VehicleModelDiff`/`isCarTypeAvatr()`), verify package existence/signature of the resolved provider before `ContentResolver.call()`, reserve the authority in a signature-protected system provider, and stop swallowing the `IllegalArgumentException` that currently hides the dangling reference.

---

## 13. License / author

Research PoC, 2026-12-22. Provided as-is for authorized device research. See [FINDINGS.md](FINDINGS.md) for the complete investigation log.
