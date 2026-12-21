param([ValidateSet('start','demo')][string]$Action='start')
$ErrorActionPreference='Stop'
Set-Location (Split-Path $PSScriptRoot)
$project='aies-dev'
function Invoke-Aies {
  & docker compose -p aies-dev -f compose-dev.yml @args
  if ($LASTEXITCODE) {throw 'Compose failed'}
}
Invoke-Aies config -q
if ($Action -eq 'demo') { . "$PSScriptRoot/check.ps1"; return }
$existing=docker ps -a --filter label=com.docker.compose.project=aies-dev --format '{{.Names}}'
if ($LASTEXITCODE -or $existing -notcontains 'aies-dev-app-1') {throw '未找到原开发容器。新机请用 deploy/offline。'}
function Start-Existing($services) {
  foreach ($name in $services) {
    $container="aies-dev-$name-1"
    if ($existing -contains $container) {
      if ((docker inspect --format '{{.State.Running}}' $container) -ne 'true') {
        docker start $container
        if ($LASTEXITCODE) {throw "Failed to start $name"}
      }
    } elseif ($name -ne 'ocr') {throw "Missing $name"}
  }
}
function Wait-Ready($services) {
  foreach ($name in $services) {
    for ($i=0;$i -lt 90;$i++) {
      $status=docker inspect --format '{{.State.Health.Status}}' "aies-dev-$name-1"
      if ($status -eq 'healthy') {break}
      Start-Sleep 2
    }
    if ($status -ne 'healthy') {throw "Check logs for $name"}
  }
}
$base='mysql','redis','elasticsearch','kafka','ollama','minio'
Start-Existing ($base+@('ocr'))
Wait-Ready $base
Start-Existing @('app')
Wait-Ready @('app')
Invoke-Aies up -d --no-recreate --no-deps --pull never --no-build app2
Wait-Ready @('app2')
Start-Existing @('nginx')
Wait-Ready @('nginx')
Invoke-Aies exec -T nginx nginx -t
Write-Host 'http://localhost:8082/  https://localhost:9443/'
