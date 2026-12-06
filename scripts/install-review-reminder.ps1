#!/usr/bin/env pwsh
<#
.SYNOPSIS
    注册「验证机制复查」Windows 计划任务

.DESCRIPTION
    在 2026-12-08 22:00 触发弹窗提醒。
    为什么用 Windows 计划任务而不是 dsh 的 schedule_create：
      - schedule_create 只在 DSH 会话里排队，DSH 没开就看不到
      - Windows 计划任务与 DSH 无关，开机就会执行

.PARAMETER Time
    触发时间，默认 2026-12-08 22:00

.PARAMETER Remove
    删除该计划任务

.EXAMPLE
    ./install-review-reminder.ps1
    ./install-review-reminder.ps1 -Remove
#>
param(
    [string]$Time = '2026-12-08 22:00',
    [switch]$Remove
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$taskName = 'Calm-验证机制复查'
$scriptPath = Join-Path $repoRoot 'scripts/remind-verify-review.ps1'

if ($Remove) {
    $t = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
    if ($t) {
        Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
        Write-Host "已删除计划任务：$taskName" -ForegroundColor Green
    } else {
        Write-Host "计划任务不存在：$taskName" -ForegroundColor DarkGray
    }
    exit 0
}

if (-not (Test-Path $scriptPath)) {
    Write-Host "找不到提醒脚本：$scriptPath" -ForegroundColor Red
    exit 1
}

$trigger = New-ScheduledTaskTrigger -Once -At ([datetime]::ParseExact($Time, 'yyyy-MM-dd HH:mm', $null))

$action = New-ScheduledTaskAction `
    -Execute 'powershell.exe' `
    -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$scriptPath`"" `
    -WorkingDirectory $repoRoot

# 以当前用户身份、仅登录时运行（弹窗必须可见，不能用 S4U 或最高权限）
$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable `
    -ExecutionTimeLimit (New-TimeSpan -Hours 2)

$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive

# 若已存在同名任务，先删
$existing = Get-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
if ($existing) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false
}

Register-ScheduledTask `
    -TaskName $taskName `
    -Trigger $trigger `
    -Action $action `
    -Settings $settings `
    -Principal $principal `
    -Description "Calm 验证机制效果复查提醒（2026-12-06 设定，观察期 2 天）" | Out-Null

Write-Host "已注册计划任务：$taskName" -ForegroundColor Green
Write-Host ("  触发时间 : {0}" -f $Time)
Write-Host ("  执行脚本 : {0}" -f $scriptPath)
Write-Host ("  日志位置 : {0}" -f (Join-Path $repoRoot 'build/reminders/verify-review.log'))
Write-Host ""
Write-Host "手动测试（立即弹窗）：" -ForegroundColor Yellow
Write-Host "  Start-ScheduledTask -TaskName '$taskName'"
Write-Host "删除任务：" -ForegroundColor Yellow
Write-Host "  powershell -File scripts\install-review-reminder.ps1 -Remove"

Get-ScheduledTask -TaskName $taskName | Select-Object TaskName, State | Format-Table -AutoSize
(Get-ScheduledTaskInfo -TaskName $taskName) | Select-Object NextRunTime, LastRunTime, LastTaskResult | Format-List
