# Register a current-user task only. Never replace an existing task.
$ErrorActionPreference = 'Stop'
$taskName = 'AIES-MySQL-DailySnapshot'
$python = (Get-Command python.exe -CommandType Application | Select-Object -First 1).Source
$script = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot 'log-recovery.py')).Path
$action = New-ScheduledTaskAction -Execute $python -Argument ('-I "' + $script + '" due') -WorkingDirectory $PSScriptRoot
$trigger = New-ScheduledTaskTrigger -Daily -At '03:15'
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 30) -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 20) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
$current = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$principal = New-ScheduledTaskPrincipal -UserId $current -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Principal $principal -Description 'AIES daily local MySQL snapshot including binlog coordinates. No import, no automatic deletion.'
