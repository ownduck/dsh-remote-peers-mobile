@echo off
rem Build the remote-peers APK by calling android\build.ps1.
rem Prefers pwsh 7 and falls back to Windows PowerShell.
setlocal
set "PS1=%~dp0android\build.ps1"
if not exist "%PS1%" (
  echo [build] android\build.ps1 not found
  exit /b 1
)

set "PS_CMD=powershell -NoProfile -ExecutionPolicy Bypass -File"
where pwsh >nul 2>nul
if not errorlevel 1 set "PS_CMD=pwsh -NoProfile -File"

%PS_CMD% "%PS1%" %*
if errorlevel 1 (
  echo [build] failed
  exit /b 1
)

echo [build] ok: %~dp0android\out\remote-peers-mobile.apk
endlocal
