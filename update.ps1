﻿<#
.SYNOPSIS
  AIES 一键更新：本地构建 → 打包 → 上传 → 触发云端 update.sh（含备份与自动回滚）

.DESCRIPTION
  默认流程：mvn clean package（含单测）→ npm run build → 上传 jar/dist/update.sh
            → 云端备份旧版本 → 替换 → 重启 app → 健康检查（失败自动回滚）

.EXAMPLE
  .\update.ps1                 # 标准发布：跑单测 + 前后端全量构建
  .\update.ps1 -SkipTests      # 跳过单测，仅构建
  .\update.ps1 -SkipBuild      # 用现有产物，只重传+替换（调 nginx/compose 后的快速重发）
  .\update.ps1 -Key D:\keys\key.pem
#>
param(
  [string]$Server = "ubuntu@106.55.56.175",
  [string]$Key = "",
  [switch]$SkipBuild,
  [switch]$SkipTests
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

if ([string]::IsNullOrWhiteSpace($Key)) {
  $Key = Join-Path (Split-Path -Parent $root) "key.pem"
}
if (-not (Test-Path $Key)) {
  throw "找不到密钥文件：$Key（用 -Key 指定路径）"
}

$sshOpt = @(
  "-i", $Key,
  "-o", "BatchMode=yes",
  "-o", "StrictHostKeyChecking=no",
  "-o", "UserKnownHostsFile=$env:TEMP\aies_kh"
)

$jar     = Join-Path $root "backend\target\aies-server-1.0.0.jar"
$distDir = Join-Path $root "frontend\dist"
$updater = Join-Path $root "update.sh"
$tmp     = Join-Path $env:TEMP "aies_update"
$tgz     = Join-Path $tmp "dist.tgz"

if (-not $SkipBuild) {
  Write-Host "==> 构建后端（mvn clean package）" -ForegroundColor Green
  Push-Location (Join-Path $root "backend")
  try {
    if ($SkipTests) { & mvn -q clean package "-DskipTests" } else { & mvn -q clean package }
    if ($LASTEXITCODE -ne 0) { throw "mvn package 失败，已中止发布" }
  } finally { Pop-Location }

  Write-Host "==> 构建前端（npm run build）" -ForegroundColor Green
  Push-Location (Join-Path $root "frontend")
  try {
    & npm run build
    if ($LASTEXITCODE -ne 0) { throw "npm run build 失败，已中止发布" }
  } finally { Pop-Location }
}

if (-not (Test-Path $jar)) { throw "缺少 jar 产物：$jar" }
if (-not (Test-Path (Join-Path $distDir "index.html"))) { throw "缺少前端产物：$distDir\index.html" }

Write-Host "==> 打包前端 dist" -ForegroundColor Green
New-Item -ItemType Directory -Force -Path $tmp | Out-Null
if (Test-Path $tgz) { Remove-Item $tgz -Force }
& tar -czf $tgz -C (Join-Path $root "frontend") dist
if ($LASTEXITCODE -ne 0) { throw "前端打包失败" }

Write-Host "==> 上传产物到 $Server" -ForegroundColor Green
& scp @sshOpt $jar $tgz $updater "${Server}:/tmp/"
if ($LASTEXITCODE -ne 0) { throw "上传失败，未改动云端任何文件" }

Write-Host "==> 云端替换与重启" -ForegroundColor Green
& ssh @sshOpt $Server "sudo install -m 755 /tmp/update.sh /opt/aies/update.sh && sudo bash /opt/aies/update.sh /tmp/aies-server-1.0.0.jar /tmp/dist.tgz"
if ($LASTEXITCODE -ne 0) { throw "云端更新未成功（脚本已尝试自动回滚，见上方输出）" }

Write-Host "==> 发布完成：http://106.55.56.175" -ForegroundColor Green
