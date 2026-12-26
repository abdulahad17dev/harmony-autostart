# harmony-autostart

**Boot autostart for Huawei / AVATR-based head units (ALSK-G318).**

On this head unit the system app `com.huawei.cardispctrlsvc` calls `ContentResolver.call("startProc")` at every boot to a dangling `ContentProvider` authority. This project owns that authority and launches the user's chosen apps automatically — no root, no `RECEIVE_BOOT_COMPLETED`, no ADB.

---

## Components

| Component | Package | Role | Size |
|-----------|---------|------|------|
| **noticecenter** | `com.avatr.ivi.noticecenter` | Boot-triggered ContentProvider | 12 KB (Java, R8) |
| **autostarter** | `com.redautostart` | User-chosen app launcher with badge overlay | 67 KB (Kotlin, R8) |

**Flow:** `CarDispCtrlSvc` (uid 10126) → `ContentResolver.call(..., "startProc")` → `PendingIntent.getForegroundService()` → `AutostartService` → launches selected apps one by one.

---

## 1. How it works

### 1.1 The firmware side (`CarDispCtrlSvc.apk`)

```java
static {
    WHITE_LIST = new ArrayList<>();
    WHITE_LIST.add("com.avatr.ivi.noticecenter");   // the ONLY entry
}

Uri uri = Uri.parse("content://" + pkg + ".provider");
getContentResolver().call(uri, "startProc", null, bundle);
```

Four triggers (all verified):

| Trigger | `reason` | Condition |
|---------|----------|-----------|
| `KeepAliveService.onCreate()` | `start_frist` (typo) | Boot |
| `IviPowerManager` listener | `start_str` | `getIviPowerState() == 2` |
| `USER_UNLOCKED` broadcast | `start_user_unlock` | User 11 unlocked |
| `onUserSwitchComplete` | `start_user_switch` | User switch |

### 1.2 Our side

`NoticecenterProvider.call("startProc")`:
1. writes a durable marker to `files/startproc_hit.txt`
2. launches `com.redautostart/.AutostartService` via `PendingIntent.getForegroundService()`
3. returns a `Bundle`

`AutostartService`:
1. shows a badge overlay (40×40dp) to bypass Huawei's `AwareAppStartupPolicy`
2. waits 700ms for the system to register the window as visible
3. launches user-selected apps via `getLaunchIntentForPackage()` + `startActivity()`, with a configurable delay between each

### 1.3 Reboot evidence

```
method=startProc arg=null callingUid=10126 reason=start_user_unlock
method=startProc arg=null callingUid=10126 reason=start_str
    | STRATEGY2 PendingIntent(foregroundSvc) SENT
AutoStart: start: [app.revanced.android.gms, app.revanced.android.youtube]
AutoStart: launched app.revanced.android.gms
AutoStart: launched app.revanced.android.youtube
AutoStart: done
```

---

## 2. Environment

| | |
|---|---|
| Device | ALSK-G318 (`My DEEPAL G318`), HarmonyOS / Android 12, API 31 |
| Build | `user`, SELinux Enforcing, **no root** |
| Active user | `11` (user 0 = owner, user 10 = NoLoginUser) |
| Target | `com.redautostart` / `.AutostartService` |

Always use `--user 11` with `pm` / `content call`.

---

## 3. Project layout

```
harmony-autostart/
├── AndroidManifest.xml              # noticecenter provider
├── build.bat                        # javac → R8 → aapt2 → apksigner
├── proguard-rules.pro               # R8 keep rule for NoticecenterProvider
├── install.sh                       # one-shot: build → install → grant → test
├── src/.../NoticecenterProvider.java
├── installer/                       # VehicleSessionInstaller (session install)
├── README.md
├── API.md                            # universal autostart API guide (RedProvider)
│
└── autostarter/                     # com.redautostart (Gradle / Kotlin)
    ├── app/src/main/java/com/redautostart/
    │   ├── AutostartService.kt       (foreground service + badge)
    │   ├── MainActivity.kt           (app selection UI)
    │   ├── AppCatalog.kt             (launchable app list)
    │   ├── AppBoard.kt               (drag & drop reorder)
    │   └── Prefs.kt                  (SharedPreferences)
    ├── app/src/main/res/             (layouts, drawables, strings)
    ├── app/build.gradle.kts
    ├── settings.gradle.kts
    └── gradlew / gradlew.bat
```

---

## 4. Build

### noticecenter

```bash
cmd //c build.bat
```

Requires: JDK 11+, Android SDK (build-tools 34.0.0, platform 33).

Output: `build/noticecenter.apk`.

### autostarter

```bash
cd autostarter
./gradlew :app:assembleRelease
```

Requires: JDK 17+, Android SDK (platform 36).

Output: `autostarter/app/build/outputs/apk/release/app-release.apk`.

---

## 5. Install

### 5.1 noticecenter

```bash
ADB=/path/to/adb S=R3267H453187 bash install.sh
```

Uses `VehicleSessionInstaller` (session install, bypasses Huawei consent gate).

### 5.2 autostarter

```bash
adb push app-release.apk /data/local/tmp/vehicle-session-alsk/session.apk
adb shell CLASSPATH=/data/local/tmp/hdb-alsk.dex app_process /system/bin VehicleSessionInstaller create 11 /data/local/tmp/vehicle-session-alsk/session.apk
# write + commit with the returned SESSION_ID
```

### 5.3 One-time permissions

```bash
# noticecenter — BAL exemption
adb shell cmd appops set --user 11 com.avatr.ivi.noticecenter SYSTEM_ALERT_WINDOW allow

# autostarter — badge overlay
adb shell cmd appops set --user 11 com.redautostart SYSTEM_ALERT_WINDOW allow
```

Both persist across reboot.

---

## 6. Verification

```bash
# test the autostart chain
adb shell content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider --method startProc

# read the durable marker
adb shell content call --user 11 --uri content://com.avatr.ivi.noticecenter.provider --method getlog

# check autostarter logs
adb logcat -d -b all | grep AutoStart
```

---

## 7. Provider API

### 7.1 noticecenter — `com.avatr.ivi.noticecenter.provider`

| Method | Description |
|--------|-------------|
| `startProc` | Writes marker + launches `AutostartService` via PendingIntent |
| `getlog` | Returns the durable marker (`files/startproc_hit.txt`) |

### 7.2 Universal autostart API — `com.redautostart.provider`

`com.redautostart` exposes its own `ContentProvider`: any app registers once and is launched at
every boot, without `BOOT_COMPLETED`, root or ADB.

| Method | Description |
|--------|-------------|
| `register` | Add an app (`type=activity`) or a foreground service (`type=service`) to the boot list |
| `unregister` | Remove from the boot list |
| `isRegistered` | Check registration |
| `list` / `getState` | Read the current boot list and configuration |
| `autostart` | Trigger the whole launch chain immediately |

Full integration guide, copy-paste Kotlin client (no dependencies), `<queries>` requirement and
ADB verification commands: **[API.md](API.md)**.

---

## 8. How the badge bypass works

Huawei's `AwareAppStartupPolicy` silently blocks `startActivity()` from background processes *unless* the caller has a visible window. 1px and fully transparent windows don't count.

The autostarter creates a real 40×40dp badge overlay (`TYPE_APPLICATION_OVERLAY`, `FLAG_NOT_TOUCHABLE`) in the top-right corner, waits 700ms for the system to register it, then launches apps. Without the badge, logcat shows:

```
AppStart: req:A, alw:0[AB], result=102
```

With the badge, launches proceed normally.

---

## 9. Troubleshooting

| Symptom | Fix |
|---------|-----|
| `Could not find provider` | Add `--user 11` to `content call`; call once more (first call starts the process) |
| `startProc` logged but nothing launches | SAW appop not `allow`: `cmd appops set --user 11 com.avatr.ivi.noticecenter SYSTEM_ALERT_WINDOW allow` |
| Autostarter finishes immediately (`done` with `[]`) | Open autostarter UI and select apps |
| logcat empty after reboot | Huawei logd drops app INFO logs during boot — read the marker via `--method getlog` |
| `INSTALL_FAILED_CONFLICTING_PROVIDER` | Another app owns the authority — remove/rebuild it first |

---

## 10. Security note

This is a **firmware configuration weakness**, not an exploit: the system trusts a package name from a compiled-in whitelist and calls a `ContentProvider` without verifying ownership. Our code runs with its own uid.

Vendor fix: drop AVATR whitelist entries on non-AVATR builds, verify package signature before `ContentResolver.call()`, and stop swallowing the `IllegalArgumentException` that hides the dangling reference.
