@echo off
setlocal
set "APPROOT=%LOCALAPPDATA%\AIUsageWidget"
set "VERSION="
set "CURRENT="
set "WIDGET_PAYLOAD=%~dp0payload.zip"
set "WIDGET_JAR=%APPROOT%\app\token-usage-widget.jar"
set "WIDGET_JAR_HASH="
(
    set /p VERSION=
    set /p WIDGET_JAR_HASH=
)<"%~dp0version.txt"
if not defined VERSION exit /b 1
if not defined WIDGET_JAR_HASH exit /b 1
if exist "%APPROOT%\version.txt" set /p CURRENT=<"%APPROOT%\version.txt"
if not exist "%APPROOT%\AIUsageWidget.exe" set "CURRENT="

if /I "%CURRENT%"=="%VERSION%" (
    powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference = 'Stop'; Import-Module (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Utility\Microsoft.PowerShell.Utility.psd1') -Force; if (!(Test-Path -LiteralPath $env:WIDGET_JAR) -or (Get-FileHash -LiteralPath $env:WIDGET_JAR).Hash -ne $env:WIDGET_JAR_HASH) { exit 1 }"
    if errorlevel 1 set "CURRENT="
)

if /I not "%CURRENT%"=="%VERSION%" (
    if not exist "%APPROOT%" mkdir "%APPROOT%"
    powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "$ErrorActionPreference = 'Stop'; Import-Module (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Utility\Microsoft.PowerShell.Utility.psd1') -Force; Import-Module (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Archive\Microsoft.PowerShell.Archive.psd1') -Force; Expand-Archive -LiteralPath $env:WIDGET_PAYLOAD -DestinationPath $env:APPROOT -Force; if ((Get-FileHash -LiteralPath $env:WIDGET_JAR).Hash -ne $env:WIDGET_JAR_HASH) { throw 'Installed JAR verification failed' }"
    if errorlevel 1 (
        echo AI Usage Widget extraction failed.
        pause
        exit /b 1
    )
    copy /y "%~dp0version.txt" "%APPROOT%\version.txt" >nul
    rem Create a desktop shortcut for the widget (continue even if this fails).
    powershell.exe -NoProfile -ExecutionPolicy Bypass -Command "try { $ws = New-Object -ComObject WScript.Shell; $lnk = $ws.CreateShortcut((Join-Path ([Environment]::GetFolderPath('Desktop')) 'AI Usage Widget.lnk')); $lnk.TargetPath = '%APPROOT%\AIUsageWidget.exe'; $lnk.WorkingDirectory = '%APPROOT%'; $lnk.IconLocation = '%APPROOT%\AIUsageWidget.exe,0'; $lnk.Description = 'AI Account Usage Widget'; $lnk.Save() } catch { }"
)

start "" "%APPROOT%\AIUsageWidget.exe"
endlocal
