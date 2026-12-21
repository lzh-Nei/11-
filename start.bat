@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy\run.ps1" start
if errorlevel 1 (
  echo FAILED
  pause
  exit /b 1
)
start "" "http://127.0.0.1:8082/"
pause
