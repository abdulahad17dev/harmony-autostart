@echo off
setlocal


set "APK=%~1"
if "%APK%"=="" (
    echo Usage: install.bat app.apk [package.name]
    exit /b 1
)
if not exist "%APK%" (
    echo APK not found: %APK%
    exit /b 1
)

adb get-state >nul 2>&1
if errorlevel 1 (
    echo No adb device connected.
    exit /b 1
)

REM The session module requires the standard adb shell mode.
REM If the unit's adb is in another mode, restore the standard one.
set "AUID="
for /f "usebackq" %%U in (`adb shell id -u`) do set "AUID=%%U"
if "%AUID%"=="0" (
    echo Switching adb to standard mode...
    adb unroot >nul 2>&1
    adb wait-for-device
    timeout /t 3 /nobreak >nul
)

for %%F in ("%APK%") do set "SIZE=%%~zF"
echo APK: %APK%  (%SIZE% bytes)

REM -- 1. Stage the package in the unit's session directory -------
adb push "%APK%" /data/local/tmp/vehicle-session-alsk/session.apk >nul
adb shell chmod 644 /data/local/tmp/vehicle-session-alsk/session.apk

REM -- 2. Make sure the session helper module is on the unit ------
adb shell "test -f /data/local/tmp/hdb-alsk.dex"
if errorlevel 1 (
    adb push "%~dp0hdb-alsk.dex" /data/local/tmp/hdb-alsk.dex >nul
)

REM -- 3. Create the install session (vehicle installer, user 11) -
set "SID="
for /f "tokens=2 delims==" %%S in ('adb shell "CLASSPATH=/data/local/tmp/hdb-alsk.dex app_process /system/bin VehicleSessionInstaller create 11 /data/local/tmp/vehicle-session-alsk/session.apk 2>&1 | tr -d '\r'" ^| findstr /C:"SESSION_ID="') do set "SID=%%S"

if "%SID%"=="" (
    echo Session create failed - check device connection.
    exit /b 1
)
echo Session: %SID%

REM -- 4. Stream the package into the session ---------------------
adb shell pm install-write -S %SIZE% %SID% base /data/local/tmp/vehicle-session-alsk/session.apk

REM -- 5. Commit --------------------------------------------------
set "RES="
for /f "delims=" %%R in ('adb shell "pm install-commit %SID% 2>&1 | tr -d '\r'"') do set "RES=%%R"
echo Commit: %RES%

echo %RES% | findstr /C:"Success" >nul
if errorlevel 1 (
    echo Install FAILED.
    exit /b 1
)

REM -- 6. Restart the app if package name was given ---------------
if not "%~2"=="" (
    adb shell am force-stop %~2
    timeout /t 1 /nobreak >nul
    adb shell monkey --user 11 -p %~2 -c android.intent.category.LAUNCHER 1 >nul 2>&1
    echo Restarted: %~2
)

echo Done.
exit /b 0
