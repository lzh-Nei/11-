$url='http://127.0.0.1:8082'
Write-Host '1 / 容器、健康状态、端口'
Invoke-Aies ps -a
Write-Host '2 / Nginx 实际配置'
Invoke-Aies exec -T nginx nginx -t
Invoke-Aies exec -T nginx cat /etc/nginx/conf.d/default.conf
Write-Host '3 / 前端首页与静态资源'
$homepage=Invoke-WebRequest "$url/" -UseBasicParsing -TimeoutSec 10
$asset=[regex]::Match($homepage.Content,'/assets/[^"]+\.js').Value
if (!$asset) {throw '未找到前端脚本'}
$js=Invoke-WebRequest "$url$asset" -UseBasicParsing -TimeoutSec 10
if ($js.Headers['X-AIES-Upstream'] -or $js.Headers['Content-Type'] -notmatch 'javascript') {throw '静态资源异常'}
Write-Host "GET / $($homepage.StatusCode) | GET $asset $($js.StatusCode) | $($js.Headers['Cache-Control'])"
Write-Host '4 / 双应用轮询，响应头显示真实后端地址'
Invoke-Aies exec -T app hostname -i
Invoke-Aies exec -T app2 hostname -i
$counts=@{}
1..10 | ForEach-Object {
  $resp=Invoke-WebRequest "$url/api/health" -UseBasicParsing -TimeoutSec 10
  $node=[string]$resp.Headers['X-AIES-Upstream']
  $body=if ($resp.Content -is [byte[]]) {[Text.Encoding]::UTF8.GetString($resp.Content)} else {$resp.Content}
  if (!$node -or ($body | ConvertFrom-Json).status -ne 'UP') {throw '后端异常'}
  $counts[$node]++
  Write-Host "GET /api/health  $($resp.StatusCode)  UP  $node"
}
$counts | Format-Table | Out-Host
if ($counts.Count -ne 2) {throw '未观测到两个节点'}
Write-Host '5 / Java、OCR、MySQL 与 Flyway'
Invoke-Aies exec -T app java -version
Invoke-Aies exec -T app2 tesseract --list-langs
$sql='select version() as mysql_version; select count(*) as tables_count from information_schema.tables where table_schema=database(); select version,success from flyway_schema_history order by installed_rank; select count(*) as users from sys_user; select count(*) as submissions from submission; select provider,model_name from llm_config;'
$sql | docker compose -p $project -f compose-dev.yml exec -T mysql sh -c 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -t -uroot ai_evaluate'
if ($LASTEXITCODE) {throw '数据库查询失败'}
Write-Host '6 / Redis、Kafka、Elasticsearch、MinIO、Ollama'
Invoke-Aies exec -T redis redis-cli ping
Invoke-Aies exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
Invoke-Aies exec -T elasticsearch curl -fsS http://localhost:9200/_cluster/health
Invoke-Aies logs --tail 5 minio-init
Invoke-Aies exec -T ollama ollama list
Write-Host "验收脚本完成。请打开 $url/ 演示登录，使用原有账号 。"
