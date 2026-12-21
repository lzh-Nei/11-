@echo off
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0deploy\run.ps1" demo
if errorlevel 1 (
  echo FAILED
  pause
  exit /b 1
)

pause
