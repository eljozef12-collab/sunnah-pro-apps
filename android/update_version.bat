@echo off
setlocal enabledelayedexpansion

set GRADLE_FILE=app\build.gradle

if not exist "%GRADLE_FILE%" (
    echo [ERROR] %GRADLE_FILE% not found!
    pause
    exit /b
)

:: Extract current values
for /f "tokens=2" %%a in ('findstr /R /C:"versionCode [0-9]*" "%GRADLE_FILE%"') do set CUR_CODE=%%a
for /f "tokens=2 delims= " %%a in ('findstr /R /C:"versionName \".*\"" "%GRADLE_FILE%"') do set CUR_NAME=%%a
set CUR_NAME=!CUR_NAME:"=!
for /f "tokens=4 delims=, " %%a in ('findstr /R /C:"buildConfigField \"int\", \"BUNDLED_WEB_VERSION\"" "%GRADLE_FILE%"') do set CUR_WEB=%%a
set CUR_WEB=!CUR_WEB:"=!
set CUR_WEB=!CUR_WEB: =!

echo ==============================================
echo  Current APK versionCode   : !CUR_CODE!
echo  Current APK versionName   : !CUR_NAME!
echo  Current BUNDLED_WEB_VER   : !CUR_WEB!
echo ==============================================
echo.

set /p NEW_CODE="Enter NEW APK versionCode (Current: !CUR_CODE!): "
if "!NEW_CODE!"=="" set NEW_CODE=!CUR_CODE!

set /p NEW_NAME="Enter NEW APK versionName (Current: !CUR_NAME!): "
if "!NEW_NAME!"=="" set NEW_NAME=!CUR_NAME!

set /p NEW_WEB="Enter NEW Bundled Web Version (Current: !CUR_WEB!): "
if "!NEW_WEB!"=="" set NEW_WEB=!CUR_WEB!

:: Update file silently using advanced PowerShell regex (avoiding quote escaping hell)
powershell -Command "(Get-Content '%GRADLE_FILE%') -replace 'versionCode\s+\d+', 'versionCode %NEW_CODE%' | Set-Content '%GRADLE_FILE%' -Encoding UTF8"
powershell -Command "(Get-Content '%GRADLE_FILE%') -replace 'versionName\s+\x22.*?\x22', 'versionName \x22%NEW_NAME%\x22' | Set-Content '%GRADLE_FILE%' -Encoding UTF8"
powershell -Command "(Get-Content '%GRADLE_FILE%') -replace 'buildConfigField\s+\x22int\x22,\s+\x22BUNDLED_WEB_VERSION\x22,\s+\x22\d+\x22', 'buildConfigField \x22int\x22, \x22BUNDLED_WEB_VERSION\x22, \x22%NEW_WEB%\x22' | Set-Content '%GRADLE_FILE%' -Encoding UTF8"

echo.
echo [SUCCESS] Build versions updated successfully!
echo New APK versionCode   : !NEW_CODE!
echo New APK versionName   : !NEW_NAME!
echo New BUNDLED_WEB_VER   : !NEW_WEB!
echo.
pause