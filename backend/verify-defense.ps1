param([switch]$AuditOnly,[switch]$ReportsOnly)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (!$AuditOnly -and !$ReportsOnly) {
    & mvn.cmd -B -ntp -Pp3c test checkstyle:check org.apache.maven.plugins:maven-pmd-plugin:3.21.2:pmd
    if ($LASTEXITCODE) { throw '构建、测试或规范扫描未完成，请检查 Maven 输出。' }
}
if (!$AuditOnly) {
    [xml]$report = Get-Content target/pmd.xml -Raw -Encoding utf8
    $items = @($report.SelectNodes("//*[local-name()='violation']"))
    if ($report.SelectNodes("//*[local-name()='error' or local-name()='configerror']").Count) {
        throw 'PMD 存在解析或配置错误。'
    }
    $items | Group-Object rule | Sort-Object Count -Descending | Format-Table Count,Name | Out-Host
    Write-Host "P3C 共 $($items.Count) 条待复核。详见 target/site/pmd.html"
    if ($items | Where-Object { $_.rule -in 'TransactionMustHaveRollbackRule','AvoidManuallyCreateThreadRule' }) {
        throw '事务回滚或手工创建线程的规则未通过。'
    }
}
if (!(Test-Path target)) { New-Item -ItemType Directory target | Out-Null }
$rows = @(Get-Content sql/defense-audit.sql | docker exec -i aies-dev-mysql-1 sh -c 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -uroot --batch ai_evaluate')
if ($LASTEXITCODE) { throw 'MySQL 只读审计未执行成功。' }
$rows | Set-Content target/defense-audit.tsv -Encoding utf8
$rows | Out-Host
function Get-AuditRow([string]$label) {
    $i = [array]::IndexOf($rows,$label)
    if ($i -lt 0 -or $i+1 -ge $rows.Count) {throw "缺少检查结果 $label"}
    return $rows[$i+1]
}
$keys = Get-AuditRow "checked_keys`tbroken_links"
$total = Get-AuditRow 'fk_total'
if ($keys -ne "$total`t0" -or [int]$total -eq 0) { throw '外键覆盖数或关联完整性异常。' }
$start = [array]::IndexOf($rows, "rule_name`tviolations")
if ($start -lt 0 -or ($rows.Count-$start-1) -ne 7) {
    throw '逻辑检查未完整执行、存在缺失主键或相同索引，请检查 TSV。'
}
foreach ($row in $rows[($start+1)..($rows.Count-1)]) {
    if ($row -notmatch '^[a-z_]+\t0$') {throw "关联检查异常 $row"}
}
Write-Host "只读检查完成。$total 条外键、7 项逻辑关联与唯一性检查均通过。"


$codes = Get-Content src/main/java/com/aies/common/PermissionConstants.java | Select-String 'public static final String' | ForEach-Object {($_.Line -split '"')[1]}
$db = 'SELECT perm_code FROM sys_permission;' | docker exec -i aies-dev-mysql-1 sh -c 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD mysql -N -uroot ai_evaluate'
if ($LASTEXITCODE -or !$codes -or !$db -or (Compare-Object $codes $db -CaseSensitive)) {throw '权限码与数据库不一致或读取失败。'}
Write-Host "RBAC 权限码逐项比对通过，共 $($codes.Count) 项。"
