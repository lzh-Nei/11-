# AIES 本地开发一键启动：MySQL → Elasticsearch/Canal → 后端
# 用法：powershell -ExecutionPolicy Bypass -File .\start-backend.ps1
# 前端另开终端：cd frontend; npm run dev
# 说明：MySQL 为便携进程（非 Windows 服务），端口 8082 / 3306 已被占用时脚本会直接退出。

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$backendDir = Join-Path $root 'backend'
$jarPath = Join-Path $backendDir 'target\aies-server-1.0.0.jar'

Write-Host '== 1/4 检查 8082 端口 ==' -ForegroundColor Cyan
if (Get-NetTCPConnection -LocalPort 8082 -State Listen -ErrorAction SilentlyContinue) {
    Write-Host '8082 已被占用，后端可能已在运行；请先停止后再执行。' -ForegroundColor Yellow
    exit 1
}

Write-Host '== 2/4 确保 MySQL 运行 ==' -ForegroundColor Cyan
$mysqlUp = [bool](Test-NetConnection -ComputerName 127.0.0.1 -Port 3306 -InformationLevel Quiet -WarningAction SilentlyContinue)
if (-not $mysqlUp) {
    $mysqld = 'C:\Program Files\MySQL\MySQL Server 8.1\bin\mysqld.exe'
    $myini = 'D:\11\.tools\my.ini'
    if (-not (Test-Path $mysqld) -or -not (Test-Path $myini)) {
        Write-Host "未找到 mysqld 或 my.ini，请手动启动 MySQL 后重试。" -ForegroundColor Red
        exit 1
    }
    Write-Host '  启动本机 MySQL ...' -ForegroundColor DarkGray
    # 通过 WMI 创建独立进程，避免随当前终端退出
    Invoke-CimMethod -ClassName Win32_Process -MethodName Create -Arguments @{
        CommandLine = "`"$mysqld`" --defaults-file=$myini"
    } | Out-Null
    for ($i = 0; $i -lt 45; $i++) {
        $mysqlUp = [bool](Test-NetConnection -ComputerName 127.0.0.1 -Port 3306 -InformationLevel Quiet -WarningAction SilentlyContinue)
        if ($mysqlUp) { break }
        Start-Sleep -Seconds 1
    }
    if (-not $mysqlUp) {
        Write-Host '  MySQL 启动失败，请查看 D:\11\.tools\mysql-error.log' -ForegroundColor Red
        exit 1
    }
}

Write-Host '== 3/4 启动 Elasticsearch / Canal ==' -ForegroundColor Cyan
$dockerVersion = $null
if (Get-Command docker -ErrorAction SilentlyContinue) {
    $dockerVersion = docker info --format '{{.ServerVersion}}' 2>$null
}
$dockerOk = [bool]$dockerVersion
if ($dockerOk) {
    docker compose -f (Join-Path $root 'compose-search.yml') up -d
} else {
    Write-Host '  Docker 未运行：本次退回 MySQL ngram 降级链路。' -ForegroundColor Yellow
}

Write-Host '== 4/4 启动后端 ==' -ForegroundColor Cyan
$env:SERVER_PORT = '8082'
$env:MYSQL_HOST = '127.0.0.1'
$env:MYSQL_USER = 'root'
$env:MYSQL_PASSWORD = ''
$env:SPRING_DATASOURCE_URL = 'jdbc:mysql://127.0.0.1:3306/ai_evaluate_qq?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8&createDatabaseIfNotExist=true'
$env:REDIS_HOST = '127.0.0.1'
$env:RABBITMQ_HOST = '127.0.0.1'
$env:FILESTORE_MODE = 'local'
$env:JWT_SECRET = 'aies-dev-jwt-hs512-secret-0123456789abcdef0123456789abcdef-DO-NOT-USE-IN-PROD'
$env:SEARCH_ES_URIS = 'http://127.0.0.1:9200'
$env:SEARCH_ES_ENABLED = if ($dockerOk) { 'true' } else { 'false' }
$env:SEARCH_CANAL_ENABLED = if ($dockerOk) { 'true' } else { 'false' }
$env:SEARCH_CANAL_HOST = '127.0.0.1'
$env:SEARCH_CANAL_PORT = '11111'
$env:SEARCH_CANAL_DESTINATION = 'example'

if (-not (Test-Path $jarPath)) {
    Write-Host '未找到后端 jar，请先在 backend 目录执行 Maven package。' -ForegroundColor Red
    exit 1
}
Write-Host "  java -jar $jarPath" -ForegroundColor DarkGray
Set-Location $backendDir
java -jar $jarPath
