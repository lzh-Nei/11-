@echo off
setlocal enabledelayedexpansion
echo === AIES Kafka (KRaft single node) ===
set "KAFKA_HOME=C:\aies-runtime\kafka\kafka_2.13-3.7.2"
rem 优先用 JDK17 的标准安装路径，没有则回退到 JAVA_HOME（Kafka 3.7.2 同样支持 JDK 21）
set "JAVA_HOME_LOCAL=C:\Program Files\Java\jdk-17.0.4.1"
if not exist "%JAVA_HOME_LOCAL%\bin\java.exe" set "JAVA_HOME_LOCAL=%JAVA_HOME%"
set "JAVA_EXE=%JAVA_HOME_LOCAL%\bin\java.exe"
rem Kafka 3.7.2 Windows bat joins 119 jars into one CLASSPATH and hits "input line too long".
rem Java wildcard classpath avoids that: -cp "%KAFKA_HOME%\libs\*"
set "CP=%KAFKA_HOME%\libs\*"
set "LOG4J=-Dlog4j.configuration=file:%KAFKA_HOME%/config/tools-log4j.properties"

if not exist "%KAFKA_HOME%\libs" (
  echo Kafka not found at %KAFKA_HOME%
  pause
  exit /b 1
)

netstat -ano | findstr ":9092" | findstr "LISTENING" >nul 2>&1
if not errorlevel 1 (
  echo Kafka 9092 is already running.
  pause
  exit /b 0
)

cd /d "%KAFKA_HOME%"
if not exist "C:\aies-runtime\kafka\data\meta.properties" (
  echo Formatting KRaft storage ...
  set "KID="
  for /f "delims=" %%i in ('"%JAVA_EXE%" -cp "%CP%" %LOG4J% kafka.tools.StorageTool random-uuid') do if not defined KID set "KID=%%i"
  "%JAVA_EXE%" -cp "%CP%" %LOG4J% kafka.tools.StorageTool format -t !KID! -c "%KAFKA_HOME%\config\kraft\server.properties"
)

echo Starting Kafka broker at localhost:9092 ...
"%JAVA_EXE%" -Xmx1G -Xms1G -server -XX:+UseG1GC -XX:MaxGCPauseMillis=20 -XX:InitiatingHeapOccupancyPercent=35 -XX:+ExplicitGCInvokesConcurrent -Djava.awt.headless=true -Dkafka.logs.dir=C:/aies-runtime/kafka/logs %LOG4J% -cp "%CP%" kafka.Kafka "%KAFKA_HOME%\config\kraft\server.properties"
