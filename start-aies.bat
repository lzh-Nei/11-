@echo off
chcp 65001 >nul
setlocal
set BASE=%~dp0

echo ==========================================
echo         AIES 本地开发环境 一键启动
echo ==========================================
echo.

netstat -ano | findstr ":6379" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
  echo [1/5] Redis 未运行，启动中 ...
  start "AIES-Redis" /min "D:\ZenTao\bin\redis\redis-server.exe" "D:\ZenTao\bin\redis\redis.windows.conf" --port 6379 --bind 127.0.0.1
  timeout /t 3 /nobreak >nul
) else (
  echo [1/5] Redis 已运行 6379
)

netstat -ano | findstr ":9092" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
  echo [2/5] Kafka 未运行，启动中（约 12 秒）...
  start "AIES-Kafka" /min cmd /c ""%BASE%start-kafka.bat""
  timeout /t 14 /nobreak >nul
) else (
  echo [2/5] Kafka 已运行 9092
)

netstat -ano | findstr ":9200" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
  echo [3/5] Elasticsearch 未运行，启动中（约 40 秒，窗口最小化请勿关闭）...
  start "AIES-ES" /min cmd /c "set ES_JAVA_HOME=C:\aies-runtime\elasticsearch\jdk&& C:\aies-runtime\elasticsearch\bin\elasticsearch.bat"
) else (
  echo [3/5] Elasticsearch 已运行 9200
)

netstat -ano | findstr ":8080" | findstr "LISTENING" >nul 2>&1
if errorlevel 1 (
  echo [4/5] 后端未运行，用 jar 启动（如已在 IDEA 中启动可忽略）...
  set MYSQL_PASSWORD=xianxian644
  set REDIS_PASSWORD=pass4Redis
  set KAFKA_BOOTSTRAP_SERVERS=localhost:9092
  set FILESTORE_MODE=local
  set SEARCH_ES_URIS=http://localhost:9200
  set JWT_SECRET=aies-local-dev-jwt-secret-key-please-change-in-production-0123456789abcdef0123456789abcdef
  cd /d "%BASE%backend"
  if exist "target\aies-server-1.0.0.jar" (
    start "AIES-Backend" cmd /k "set MYSQL_PASSWORD=xianxian644&& set REDIS_PASSWORD=pass4Redis&& set KAFKA_BOOTSTRAP_SERVERS=localhost:9092&& set FILESTORE_MODE=local&& set SEARCH_ES_URIS=http://localhost:9200&& set JWT_SECRET=aies-local-dev-jwt-secret-key-please-change-in-production-0123456789abcdef0123456789abcdef&& java -jar target\aies-server-1.0.0.jar"
  ) else (
    echo   未找到 jar 包，请先执行: mvn -DskipTests package
  )
) else (
  echo [4/5] 后端已运行 8080
)

echo [5/5] 启动前端 ...
cd /d "%BASE%frontend"
if not exist node_modules (
  echo   首次运行，安装前端依赖 ...
  call npm install
)
start "AIES-Frontend" cmd /k "npm run dev"

echo.
echo ==========================================
echo  前端页面 : http://localhost:5173
echo  健康检查 : http://localhost:8080/api/health
echo  测试账号 : admin / teacher / student
echo  统一密码 : Aies@123456
echo ==========================================
echo.
echo 提示：首次启动请等 ES 和前端各 40 秒左右再访问页面。
pause
