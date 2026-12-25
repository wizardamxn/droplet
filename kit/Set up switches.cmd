@echo off
setlocal EnableExtensions DisableDelayedExpansion
title Droplet switches
cd /d "%~dp0"

rem Double-click this file. It prepares Droplet's switches on the phone that is connected by USB.
rem It starts phone\switch-helper.sh on the phone, which you can read in any text editor.

set "JOB=%~1"
if not defined JOB set "JOB=setup"
set "LIST=%TEMP%\droplet-phones.txt"
set "THERE=/data/local/tmp/droplet-switches.sh"
set "TOLD="
set "RESULT=%~dp0result.txt"
set "INSTALLED="

echo.
echo   Droplet: set up switches
echo   ------------------------
echo.

if not exist "phone\switch-helper.sh" (
  echo   Unzip the whole droplet-themes folder first, then double-click this file inside it.
  goto failed
)

rem ---- find adb, Google's tool for talking to a phone ----

set "ADB="
if defined DROPLET_ADB set "ADB=%DROPLET_ADB%"
if not defined ADB if exist "%~dp0platform-tools\adb.exe" set "ADB=%~dp0platform-tools\adb.exe"
if not defined ADB if exist "%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" set "ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe"
if not defined ADB for %%A in (adb.exe) do if not "%%~$PATH:A"=="" set "ADB=%%~$PATH:A"
if defined ADB goto phone

echo WAITING  adb is not on this computer yet > "%RESULT%"
echo   This needs adb, Google's free tool for talking to a phone. It is not on this computer yet.
echo   It will be downloaded from dl.google.com into this folder. Close this window if you do not want that.
echo.
pause
echo.
curl.exe -L --fail -o "platform-tools.zip" "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
if errorlevel 1 (
  echo.
  echo   The download did not work. Check the internet connection and try again.
  goto failed
)
tar.exe -xf "platform-tools.zip"
if not exist "platform-tools\adb.exe" (
  echo   The download could not be unzipped. Unzip platform-tools.zip here yourself, then try again.
  goto failed
)
del "platform-tools.zip"
set "ADB=%~dp0platform-tools\adb.exe"
echo.

rem ---- wait for the phone ----

:phone
"%ADB%" start-server >nul 2>&1

:look
"%ADB%" devices > "%LIST%" 2>nul
set "STATE=none"
set "PHONE="
set "COUNT=0"
for /f "usebackq skip=1 tokens=1,2" %%A in ("%LIST%") do call :seen "%%A" "%%B"
if "%STATE%"=="device" if "%COUNT%"=="1" goto found
if %COUNT% GTR 1 set "STATE=many"
if "%STATE%"=="%TOLD%" goto again
set "TOLD=%STATE%"
echo WAITING  for the phone, state: %STATE% > "%RESULT%"
if "%STATE%"=="many" echo   More than one phone is connected. Unplug the others.
if "%STATE%"=="unauthorized" echo   Unlock the phone. It asks "Allow USB debugging?". Tap Allow.
if "%STATE%"=="offline" echo   The phone is not answering. Unplug the cable and plug it in again.
if "%STATE%"=="none" call :howto
echo   Waiting for the phone...
echo.

:again
ping -n 3 127.0.0.1 >nul
goto look

:seen
if "%~2"=="" goto :eof
set /a COUNT+=1
set "PHONE=%~1"
set "STATE=%~2"
goto :eof

:howto
echo   No phone found yet. On the phone:
echo.
echo     1. Open Settings, search for "build number", and tap it 7 times quickly.
echo     2. In Settings, search for "Developer options" and open it.
echo     3. Turn on USB debugging.
echo     4. Connect the phone to this computer with a USB cable that can also copy files.
echo     5. The phone asks "Allow USB debugging?". Tap Allow.
echo.
goto :eof

rem ---- do the work ----

:found
echo   Phone found.
echo.
"%ADB%" -s "%PHONE%" push "phone\switch-helper.sh" "%THERE%" >nul 2>&1
if errorlevel 1 (
  echo   The file could not be copied to the phone. Unplug the cable, plug it in again and try once more.
  goto failed
)
echo   Working. This takes up to 15 seconds.
echo.
"%ADB%" -s "%PHONE%" shell sh "%THERE%" %JOB% > "%RESULT%" 2>&1
set "CODE=%ERRORLEVEL%"
type "%RESULT%"
if not "%CODE%"=="3" goto checked
if defined INSTALLED goto checked
if not exist "droplet-launcher.apk" goto checked

echo.
echo   This folder has the newest Droplet, so it will be installed now. Your settings stay.
echo   Look at the phone and allow the installation if it asks.
echo.
echo WAITING  for the installation > "%RESULT%"
"%ADB%" -s "%PHONE%" install -r "droplet-launcher.apk" > "%RESULT%" 2>&1
set "CODE=%ERRORLEVEL%"
type "%RESULT%"
if not "%CODE%"=="0" goto failed
set "INSTALLED=1"
echo.
goto found

:checked
rem What the phone says about Wi-Fi goes into result.txt too, for whoever helps you.
if "%JOB%"=="setup" "%ADB%" -s "%PHONE%" shell sh "%THERE%" report >> "%RESULT%" 2>&1
if not "%CODE%"=="0" goto failed
echo.
echo   Finished. You can unplug the phone and try the Wi-Fi switch.
if exist "%LIST%" del "%LIST%"
echo.
if not defined DROPLET_TEST pause
exit /b 0

:failed
echo.
echo   Not finished. If you need help, send a picture of this window, or the file result.txt from this folder.
if exist "%LIST%" del "%LIST%"
echo.
if not defined DROPLET_TEST pause
exit /b 1
