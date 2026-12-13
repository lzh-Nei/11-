@echo off
chcp 65001 >nul
echo === AIES local dev environment ===
set REDIS_HOME=C:\aies-runtime\redis

"%REDIS_HOME%\redis-cli.exe" -h 127.0.0.1 -p 6379 ping >nul 2>&1
if errorlevel 1 (
  echo Starting Redis ...
  start "AIES-Redis" /min "%REDIS_HOME%\redis-server.exe" "%REDIS_HOME%\redis.windows.conf" --port 6379 --bind 127.0.0.1
) else (
  echo Redis is already running.
)

netstat -ano | findstr ":9092" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
  echo Starting Kafka ...
  start "AIES-Kafka" /min cmd /c ""%~dp0start-kafka.bat""
) else (
  echo Kafka is already running.
)

cd /d "%~dp0frontend"
if not exist node_modules (
  echo Installing frontend dependencies ...
  call npm install
)
echo Starting frontend dev server at http://localhost:5173 ...
start "AIES-Frontend" cmd /k "npm run dev"

echo.
echo Backend: open the backend folder in IntelliJ IDEA and run "AIES (AiesApplication)".
echo Health : http://localhost:8080/api/health
echo Frontend: http://localhost:5173
pause
