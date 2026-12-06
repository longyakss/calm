#!/usr/bin/env pwsh
<#
.SYNOPSIS
    验证机制复查提醒 —— 到时弹窗，告诉用户要做什么

.DESCRIPTION
    背景：2026-12-06 为「验证过 = 真的验证过吗」造了 5 个机制：
      verify-gate / bench-verify-tests / bench-redgreen / bench-coverage / jacoco-report
    约定观察 2 天，2026-12-08 22:00 复查效果。

    本脚本由 Windows 计划任务触发，做两件事：
      1. 先跑 -Report 采集当前数据（失败不影响弹窗）
      2. 弹出对话框，显示复查要点与操作入口

    为什么用 MessageBox 而不是 Toast：
      Toast 几秒就消失，很容易错过；MessageBox 会一直等到用户点「知道了」。
      对「两天后要回来做事」这种提醒，**不消失**比好看重要。

.PARAMETER AutoClose
    自动关闭秒数（默认 0 = 不自动关闭，等人点）

.PARAMETER NoPopup
    只跑报告，不弹窗（用于手动采集数据）

.EXAMPLE
    ./remind-verify-review.ps1
    ./remind-verify-review.ps1 -NoPopup
#>
param(
    [int]$AutoClose = 0,
    [switch]$NoPopup
)

$ErrorActionPreference = "Continue"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$logDir = Join-Path $repoRoot 'build/reminders'
$logFile = Join-Path $logDir 'verify-review.log'

New-Item -ItemType Directory -Path $logDir -Force | Out-Null

function Write-Log([string]$msg) {
    $line = "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] $msg"
    [System.IO.File]::AppendAllText($logFile, "$line`r`n", (New-Object System.Text.UTF8Encoding($false)))
}

Write-Log "=== 复查提醒触发 ==="

# ============================================================
# 1. 采集当前数据
# ============================================================
$reportText = ""
$snapshotOk = $false
try {
    Push-Location $repoRoot
    $scriptPath = Join-Path $repoRoot 'scripts/verify-tracking.ps1'
    if (Test-Path $scriptPath) {
        # verify-tracking.ps1 用 Write-Host 输出，Write-Host 不进管道
        # 所以改用 Start-Process 重定向到临时文件再读
        # 用 cmd 重定向，不用 Start-Process -RedirectStandardOutput：
        # 后者在本机会撞 "NO_PROXY / no_proxy 重复键" 的 Environment 异常。
        $tmpReport = Join-Path $logDir '_report.tmp'
        Remove-Item $tmpReport -Force -ErrorAction SilentlyContinue
        $cmdLine = "powershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$scriptPath`" -Report > `"$tmpReport`" 2>&1"
        $exitCode = (cmd /c $cmdLine) ; $exitCode = $LASTEXITCODE
        if (Test-Path $tmpReport) {
            $reportText = [System.IO.File]::ReadAllText($tmpReport, [System.Text.Encoding]::UTF8)
            Remove-Item $tmpReport -Force -ErrorAction SilentlyContinue
        }
        $snapshotOk = $reportText.Length -gt 50
        Write-Log "报告采集 exit=$exitCode，长度 $($reportText.Length)"
    } else {
        Write-Log "找不到 verify-tracking.ps1"
    }
} catch {
    Write-Log "报告采集失败: $($_.Exception.Message)"
} finally {
    Pop-Location
}

# 提取关键数字用于弹窗摘要
$summary = @()
if ($snapshotOk) {
    if ($reportText -match '单测\s*:\s*(\d+)\s*个，(\d+)\s*失败') {
        $summary += "单测 $($Matches[1]) 个（失败 $($Matches[2])）"
    }
    if ($reportText -match '行覆盖\s*:\s*\d+/\d+\s*=\s*([\d\.]+)%') {
        $summary += "行覆盖 $($Matches[1])%"
    }
    if ($reportText -match '拦截成功 \(intercept\)\s*:\s*(\d+)') { $ic = $Matches[1] } else { $ic = '?' }
    if ($reportText -match '漏掉 \(miss\)\s*:\s*(\d+)') { $mi = $Matches[1] } else { $mi = '?' }
    if ($reportText -match '误报 \(falsepositive\)\s*:\s*(\d+)') { $fp = $Matches[1] } else { $fp = '?' }
    $summary += "拦截 $ic / 漏掉 $mi / 误报 $fp"
}

if ($NoPopup) {
    Write-Host "报告已采集（未弹窗）："
    Write-Host $reportText
    Write-Log "NoPopup 模式，仅采集"
    exit 0
}

# ============================================================
# 2. 弹窗提醒
# ============================================================
$title = "Calm 验证机制复查（12-08 到期）"

$bodyLines = @()
$bodyLines += "2026-12-06 建立的 5 个验证机制，今天该评估效果了。"
$bodyLines += ""
$bodyLines += "【当前数据】"
if ($summary.Count -gt 0) {
    foreach ($s in $summary) { $bodyLines += "  · $s" }
} else {
    $bodyLines += "  （报告采集失败，请手动运行 verify-tracking.ps1）"
}
$bodyLines += ""
$bodyLines += "【要做的 4 件事】"
$bodyLines += "  1. 跑 Report 看累计事件"
$bodyLines += "  2. 读 events.md 看这 2 天新增了什么"
$bodyLines += "  3. 对照判定表下结论（拦截率>=80%好 / 误报>30%要重构）"
$bodyLines += "  4. 填「复查记录」表并提交"
$bodyLines += ""
$bodyLines += "【重点检查】"
$bodyLines += "  · miss 为 0 不等于没盲区 —— 主动抽查近期 commit"
$bodyLines += "  · bench-* 是评测工具不是门禁，intercept 不会自然增长"
$bodyLines += "  · 事件太少（<3 条）就如实说「样本不足」，别硬下结论"
$bodyLines += ""
$bodyLines += "【操作】"
$bodyLines += "  cd C:\Users\LY\Documents\Zcode\4. Calm\calm"
$bodyLines += "  dir docs/testing/Calm-验证机制追踪.md  # 判定表在 #五.3"
$bodyLines += ""
$bodyLines += "详细数据见：build\reminders\verify-review.log"

$body = $bodyLines -join "`r`n"

Write-Log "准备弹窗，摘要: $($summary -join ' | ')"

try {
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing

    $form = New-Object System.Windows.Forms.Form
    $form.Text = $title
    $form.Size = New-Object System.Drawing.Size(620, 560)
    $form.StartPosition = 'CenterScreen'
    $form.TopMost = $true
    $form.MaximizeBox = $false
    $form.MinimizeBox = $false
    $form.BackColor = [System.Drawing.Color]::FromArgb(250, 250, 250)

    $header = New-Object System.Windows.Forms.Label
    $header.Text = $title
    $header.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 14, [System.Drawing.FontStyle]::Bold)
    $header.ForeColor = [System.Drawing.Color]::FromArgb(30, 100, 180)
    $header.Location = New-Object System.Drawing.Point(20, 14)
    $header.Size = New-Object System.Drawing.Size(560, 32)
    $form.Controls.Add($header)

    $text = New-Object System.Windows.Forms.TextBox
    $text.Multiline = $true
    $text.ReadOnly = $true
    $text.ScrollBars = 'Vertical'
    $text.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10)
    $text.Location = New-Object System.Drawing.Point(20, 54)
    $text.Size = New-Object System.Drawing.Size(560, 420)
    $text.Text = $body
    $text.BackColor = [System.Drawing.Color]::White
    $text.SelectionStart = 0
    $text.SelectionLength = 0      # 不选中全文，否则打开时一片蓝色高亮
    $form.Controls.Add($text)

    $btnOk = New-Object System.Windows.Forms.Button
    $btnOk.Text = "知道了（稍后处理）"
    $btnOk.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10)
    $btnOk.Location = New-Object System.Drawing.Point(330, 484)
    $btnOk.Size = New-Object System.Drawing.Size(160, 32)
    $btnOk.DialogResult = [System.Windows.Forms.DialogResult]::OK
    $form.Controls.Add($btnOk)

    $btnOpen = New-Object System.Windows.Forms.Button
    $btnOpen.Text = "打开追踪文档"
    $btnOpen.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10)
    $btnOpen.Location = New-Object System.Drawing.Point(160, 484)
    $btnOpen.Size = New-Object System.Drawing.Size(160, 32)
    $btnOpen.Add_Click({
        $doc = Join-Path $repoRoot 'docs/testing/Calm-验证机制追踪.md'
        if (Test-Path $doc) { Start-Process $doc } else { Start-Process explorer.exe $repoRoot }
        Write-Log "用户点击「打开追踪文档」"
    })
    $form.Controls.Add($btnOpen)

    $btnNo = New-Object System.Windows.Forms.Button
    $btnNo.Text = "本次不再提醒"
    $btnNo.Font = New-Object System.Drawing.Font('Microsoft YaHei UI', 10)
    $btnNo.Location = New-Object System.Drawing.Point(20, 484)
    $btnNo.Size = New-Object System.Drawing.Size(130, 32)
    $btnNo.DialogResult = [System.Windows.Forms.DialogResult]::Cancel
    $form.Controls.Add($btnNo)

    # AutoClose 用于自测：超时视为「忽略」，**不能**当成用户点了「不再提醒」
    $script:autoClosed = $false
    if ($AutoClose -gt 0) {
        $timer = New-Object System.Windows.Forms.Timer
        $timer.Interval = $AutoClose * 1000
        $timer.Add_Tick({
            $script:autoClosed = $true
            $form.DialogResult = [System.Windows.Forms.DialogResult]::OK
            $form.Close()
        })
        $timer.Start()
    }

    $form.AcceptButton = $btnOk
    $form.CancelButton = $btnNo
    $form.Add_Shown({ $form.Activate() })
    $result = $form.ShowDialog()

    Write-Log "用户关闭弹窗，结果: $result"

    # 点「打开追踪文档」后，脚本已退出；点「知道了」也退出
    # 只有明确点「本次不再提醒」才写标记文件（示意已处理）
    if ($script:autoClosed) {
        Write-Log "AutoClose 超时自动关闭（不算用户处理）"
    } elseif ($result -eq [System.Windows.Forms.DialogResult]::Cancel) {
        $marker = Join-Path $logDir 'verify-review.done'
        [System.IO.File]::WriteAllText($marker, (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), (New-Object System.Text.UTF8Encoding($false)))
        Write-Log "用户选择「本次不再提醒」，已写标记"
    }
} catch {
    Write-Log "弹窗失败: $($_.Exception.Message)"
    # 弹窗失败时退回控制台提示，至少不静默
    Write-Host "复查提醒（弹窗失败，改用控制台）:" -ForegroundColor Yellow
    Write-Host $body
    Read-Host "按回车关闭"
}
