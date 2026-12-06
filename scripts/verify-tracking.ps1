#!/usr/bin/env pwsh
<#
.SYNOPSIS
    验证机制效果追踪 —— 记录每次运行的真实拦截/发现，用于事后评估

.DESCRIPTION
    问题：造了一堆验证工具，但没有证据说明它们**真的拦到过东西**。
    「机制有效」不能靠感觉，要有拦截记录。

    本脚本做三件事：
      1. 采集当前快照（单测数、行覆盖、钩子状态）
      2. 与上次快照对比，算出变化
      3. 维护一个事件日志（拦截/放行/误报），供日后统计

.PARAMETER Event
    记一条事件：-Event intercept|miss|falsepositive|skip
    配合 -Mechanism 和 -Note

.PARAMETER Snapshot
    只采集快照，不记事件

.PARAMETER Report
    输出当前统计（命中率、机制使用频次）

.EXAMPLE
    ./verify-tracking.ps1 -Snapshot
    ./verify-tracking.ps1 -Event intercept -Mechanism verify-gate -Note "提交时发现禁用符号"
    ./verify-tracking.ps1 -Report
#>
param(
    [ValidateSet('intercept','miss','falsepositive','skip','')]
    [string]$Event = '',
    [string]$Mechanism = '',
    [string]$Note = '',
    [switch]$Snapshot,
    [switch]$Report
)

$ErrorActionPreference = "Stop"
# 控制台按 UTF-8 输出，避免中文经 GBK 解码变乱码
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $repoRoot

$trackDir = Join-Path $repoRoot 'scripts/verify-tracking'
New-Item -ItemType Directory -Path $trackDir -Force | Out-Null
$eventsFile   = Join-Path $trackDir 'events.md'
$snapshotFile = Join-Path $trackDir 'snapshots.md'

# ============================================================
# 采集快照
# ============================================================
function Get-Snapshot {
    $unitTests = 0
    $unitFailures = 0
    $resultsDir = 'app/build/test-results/testDebugUnitTest'
    if (Test-Path $resultsDir) {
        Get-ChildItem $resultsDir -Filter '*.xml' | ForEach-Object {
            $r = [System.IO.File]::ReadAllText($_.FullName)
            if ($r -match 'tests="(\d+)"') { $unitTests += [int]$Matches[1] }
            if ($r -match 'failures="(\d+)"') { $unitFailures += [int]$Matches[1] }
        }
    }

    # JaCoCo
    $linePct = 0; $lineCovered = 0; $lineTotal = 0
    $jacocoXml = 'app/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml'
    if (Test-Path $jacocoXml) {
        $x = [System.IO.File]::ReadAllText($jacocoXml)
        $idx = $x.LastIndexOf('</package>')
        $tail = if ($idx -ge 0) { $x.Substring($idx) } else { $x }
        $m = [regex]::Match($tail, '<counter type="LINE" missed="(\d+)" covered="(\d+)"/>')
        if ($m.Success) {
            $lineCovered = [int]$m.Groups[2].Value
            $lineTotal = $lineCovered + [int]$m.Groups[1].Value
            if ($lineTotal -gt 0) { $linePct = [math]::Round($lineCovered * 100.0 / $lineTotal, 1) }
        }
    }

    $hooksPath = git config core.hooksPath
    $hookActive = ($hooksPath -eq '.githooks')

    # 各机制脚本是否存在
    $mechanisms = @(
        'scripts/verify-gate.ps1'
        'scripts/bench-verify-tests.ps1'
        'scripts/bench-redgreen.ps1'
        'scripts/bench-coverage.ps1'
        'scripts/jacoco-report.ps1'
    )
    $present = @($mechanisms | Where-Object { Test-Path $_ }).Count

    return [pscustomobject]@{
        Time         = (Get-Date).ToString('yyyy-MM-dd HH:mm')
        Commit       = (git rev-parse --short HEAD)
        UnitTests    = $unitTests
        Failures     = $unitFailures
        LineCovered  = $lineCovered
        LineTotal    = $lineTotal
        LinePct      = $linePct
        HookActive   = $hookActive
        Mechanisms   = "$present/$($mechanisms.Count)"
    }
}

# ============================================================
# 记事件
# ============================================================
if ($Event) {
    if (-not $Mechanism) { Write-Host "记事件需要 -Mechanism" -ForegroundColor Red; exit 1 }
    if (-not (Test-Path $eventsFile)) {
        $header = @"
# 验证机制事件日志

> 记录机制**实际拦到/漏掉**了什么，用于评估效果。
> 由 ``scripts/verify-tracking.ps1 -Event ...`` 追加。

| 时间 | 事件 | 机制 | 说明 | commit |
|---|---|---|---|---|
"@
        [System.IO.File]::WriteAllText($eventsFile, $header, (New-Object Text.UTF8Encoding($false)))
    }
    $commit = (git rev-parse --short HEAD)
    $line = "| $(Get-Date -Format 'yyyy-MM-dd HH:mm') | $Event | $Mechanism | $Note | $commit |"
    [System.IO.File]::AppendAllText($eventsFile, "$line`r`n", (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "已记录: [$Event] $Mechanism — $Note" -ForegroundColor Green
    exit 0
}

# ============================================================
# 快照
# ============================================================
if ($Snapshot) {
    if (-not (Test-Path $snapshotFile)) {
        $header = @"
# 验证机制快照

> 每次采集一行，用于对比「机制引入后有没有让指标变好」。
> 由 ``scripts/verify-tracking.ps1 -Snapshot`` 追加。

| 时间 | commit | 单测 | 失败 | 行覆盖 | 覆盖率 | 钩子 | 机制在位 |
|---|---|---|---|---|---|---|---|
"@
        [System.IO.File]::WriteAllText($snapshotFile, $header, (New-Object Text.UTF8Encoding($false)))
    }
    $s = Get-Snapshot
    $line = "| $($s.Time) | $($s.Commit) | $($s.UnitTests) | $($s.Failures) | $($s.LineCovered)/$($s.LineTotal) | $($s.LinePct)% | $(if($s.HookActive){'开'}else{'关'}) | $($s.Mechanisms) |"
    [System.IO.File]::AppendAllText($snapshotFile, "$line`r`n", (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "快照已记录：" -ForegroundColor Green
    $s | Format-List
    exit 0
}

# ============================================================
# 报告
# ============================================================
$s = Get-Snapshot
Write-Host "======== 验证机制追踪 ========" -ForegroundColor Cyan
Write-Host ""
Write-Host "当前状态：" -ForegroundColor Yellow
Write-Host ("  提交       : {0}" -f $s.Commit)
Write-Host ("  单测       : {0} 个，{1} 失败" -f $s.UnitTests, $s.Failures)
Write-Host ("  行覆盖     : {0}/{1} = {2}%" -f $s.LineCovered, $s.LineTotal, $s.LinePct)
Write-Host ("  pre-commit : {0}" -f $(if ($s.HookActive) { '已启用' } else { '未启用' }))
Write-Host ("  机制在位   : {0}" -f $s.Mechanisms)
Write-Host ""

# 事件统计
if (Test-Path $eventsFile) {
    $lines = [System.IO.File]::ReadAllLines($eventsFile, [System.Text.Encoding]::UTF8) | Where-Object { $_ -match '^\| https' -or $_ -match '^\| \d{4}-' }
    if ($lines.Count -gt 0) {
        Write-Host "事件记录（共 $($lines.Count) 条）：" -ForegroundColor Yellow
        $intercepts = @($lines | Where-Object { $_ -match '\| intercept \|' }).Count
        $misses     = @($lines | Where-Object { $_ -match '\| miss \|' }).Count
        $fps        = @($lines | Where-Object { $_ -match '\| falsepositive \|' }).Count
        $skips      = @($lines | Where-Object { $_ -match '\| skip \|' }).Count
        Write-Host ("  拦截成功 (intercept)     : {0}" -f $intercepts) -ForegroundColor Green
        Write-Host ("  漏掉 (miss)              : {0}" -f $misses) -ForegroundColor $(if($misses -gt 0){'Red'}else{'DarkGray'})
        Write-Host ("  误报 (falsepositive)     : {0}" -f $fps) -ForegroundColor $(if($fps -gt 0){'Yellow'}else{'DarkGray'})
        Write-Host ("  跳过 (skip)              : {0}" -f $skips) -ForegroundColor DarkGray
        $denom = $intercepts + $misses
        if ($denom -gt 0) {
            Write-Host ("  有效拦截率                : {0}%" -f [math]::Round($intercepts * 100.0 / $denom, 0)) -ForegroundColor Cyan
        }
        Write-Host ""
        Write-Host "最近 5 条：" -ForegroundColor DarkGray
        $lines | Select-Object -Last 5 | ForEach-Object { Write-Host "  $_" }
    } else {
        Write-Host "事件记录：空" -ForegroundColor DarkGray
    }
} else {
    Write-Host "事件记录：尚未建立（第一次 -Event 时创建）" -ForegroundColor DarkGray
}

Write-Host ""
if (Test-Path $snapshotFile) {
    Write-Host "历次快照：" -ForegroundColor Yellow
    [System.IO.File]::ReadAllLines($snapshotFile, [System.Text.Encoding]::UTF8) | Where-Object { $_ -match '^\| \d{4}-' } | ForEach-Object {
        $p = $_ -split '\|'
        Write-Host ("  {0}  commit={1}  单测={2}  覆盖={3} 钩子={4}" -f $p[1].Trim(), $p[2].Trim(), $p[3].Trim(), $p[6].Trim(), $p[7].Trim())
    }
} else {
    Write-Host "快照：尚未建立" -ForegroundColor DarkGray
}
exit 0
