@echo off
rem Remove build outputs produced by build.bat. Source, libs and the debug keystore stay.
setlocal
set "OUT=%~dp0android\out"
set "LIB=%~dp0android\lib\arm64-v8a"

if exist "%OUT%" (
  rmdir /s /q "%OUT%"
  echo [clean] removed android\out
) else (
  echo [clean] android\out already gone
)

if exist "%LIB%" (
  del /q "%LIB%\*.so" 2>nul
  echo [clean] removed android\lib\arm64-v8a\*.so
)

if exist "%~dp0android\debug.jks" echo [clean] kept android\debug.jks
echo [clean] done
endlocal
