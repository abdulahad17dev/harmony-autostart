@echo off
setlocal
rem ============================================================================
rem  harmony-autostart / build.bat
rem  Builds the standalone com.avatr.ivi.noticecenter APK.
rem  Override the paths with environment variables if your SDK/JDK differ:
rem     ANDROID_HOME          - Android SDK root
rem     ANDROID_BUILD_TOOLS   - full path to build-tools dir (e.g. ...\34.0.0)
rem     ANDROID_PLATFORM      - full path to platforms\android-33
rem     JAVA_HOME             - JDK root (uses %JAVA_HOME%\bin)
rem ============================================================================

set "PROJECT=%~dp0"
set "SRC=%PROJECT%src"
set "OUT=%PROJECT%build"

if not "%ANDROID_HOME%"=="" (set "SDK=%ANDROID_HOME%") else (set "SDK=%LOCALAPPDATA%\Android\Sdk")
if "%SDK%"=="" set "SDK=C:\Users\%USERNAME%\AppData\Local\Android\Sdk"
if not "%ANDROID_BUILD_TOOLS%"=="" (set "BT=%ANDROID_BUILD_TOOLS%") else (set "BT=%SDK%\build-tools\34.0.0")
if not "%ANDROID_PLATFORM%"=="" (set "PLATFORM=%ANDROID_PLATFORM%") else (set "PLATFORM=%SDK%\platforms\android-33")
if not "%JAVA_HOME%"=="" (set "JDK=%JAVA_HOME%\bin") else (set "JDK=C:\Program Files\Java\jdk-24\bin")

echo SDK      : %SDK%
echo BUILDTOOLS: %BT%
echo PLATFORM : %PLATFORM%
echo JDK      : %JDK%

rem --- debug keystore (generated on first build; excluded from git) ----------
if not exist "%PROJECT%dev.keystore" (
    echo === [0/6] Generating dev.keystore ===
    "%JDK%\keytool.exe" -genkeypair -alias androiddebugkey -keypass android -storepass android -keystore "%PROJECT%dev.keystore" -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >nul 2>&1
    if errorlevel 1 ( echo ERROR: keytool failed & exit /b 1 )
)

echo === [1/6] Clean ===
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%" 2>nul
mkdir "%OUT%\classes" 2>nul

echo === [2/6] Compile Java ===
dir /s /b "%SRC%\*.java" > "%OUT%\sources.txt"
"%JDK%\javac.exe" -source 11 -target 11 -classpath "%PLATFORM%\android.jar" -d "%OUT%\classes" @"%OUT%\sources.txt" 2>&1
if errorlevel 1 ( echo ERROR: javac failed & exit /b 1 )
echo   Compilation OK

echo === [3/6] R8 minify + dex ===
set "OUTJAR=%OUT%\classes.jar"
"%JDK%\jar.exe" cf "%OUTJAR%" -C "%OUT%\classes" .
if errorlevel 1 ( echo ERROR: jar cf failed & exit /b 1 )
"%JDK%\java.exe" -cp "%BT%\lib\d8.jar" com.android.tools.r8.R8 --release --min-api 22 --lib "%PLATFORM%\android.jar" --pg-conf "%PROJECT%proguard-rules.pro" --output "%OUT%" "%OUTJAR%" 2>&1
if errorlevel 1 ( echo ERROR: R8 failed & exit /b 1 )
echo   R8 OK

echo === [4/6] aapt2 compile resources ===
call "%BT%\aapt2.exe" compile --dir "%PROJECT%res" -o "%OUT%\res.zip" 2>&1
if errorlevel 1 ( echo ERROR: aapt2 compile failed & exit /b 1 )

echo === [5/6] aapt2 link (targetSdk 22 = auto-granted SYSTEM_ALERT_WINDOW) ===
call "%BT%\aapt2.exe" link -o "%OUT%\base.apk" -I "%PLATFORM%\android.jar" --manifest "%PROJECT%AndroidManifest.xml" --min-sdk-version 22 --target-sdk-version 22 "%OUT%\res.zip" 2>&1
if errorlevel 1 ( echo ERROR: aapt2 link failed & exit /b 1 )
echo   Link OK

echo === [6/6] add dex + sign ===
pushd "%OUT%"
"%JDK%\jar.exe" uf base.apk classes.dex 2>&1
call "%BT%\zipalign.exe" -f 4 base.apk aligned.apk 2>&1
call "%BT%\apksigner.bat" sign --v2-signing-enabled true --v3-signing-enabled false --min-sdk-version 24 --ks "%PROJECT%dev.keystore" --ks-pass pass:android --key-pass pass:android --out noticecenter.apk aligned.apk 2>&1
popd

echo === BUILD DONE ===
dir "%OUT%\noticecenter.apk"
