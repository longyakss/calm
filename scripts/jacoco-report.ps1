#!/usr/bin/env pwsh
<#
.SYNOPSIS
    JaCoCo 覆盖率报告解析 —— 按类输出行覆盖率，并支持与注入点覆盖率对照

.DESCRIPTION
    前置：先跑 ./gradlew :app:jacocoTestReport 生成 XML。

    为什么需要这个脚本：
      JaCoCo 的 HTML 报告适合人看，但：
      1. 521 个 class 页面，找指定类很费劲
      2. XML 里 counter 是嵌套的（bundle > package > class > method），
         直接正则抓第一个会抓错（我第一次就抓成了「0/1」，实际是 100%）
      3. 需要和 bench-coverage.ps1 的注入点覆盖率并排看

.PARAMETER Class
    只看指定类（简名，如 Formatters / UrlCleaner / IdentityManager）

.PARAMETER Top
    按行数排序显示前 N 个类（默认 20）

.PARAMETER FailUnder
    若整体行覆盖率低于该百分比，退出码 1（可用于 CI 门禁）

.EXAMPLE
    ./jacoco-report.ps1
    ./jacoco-report.ps1 -Class Formatters,UrlCleaner
    ./jacoco-report.ps1 -FailUnder 5
#>
param(
    [string[]]$Class = @(),
    [int]$Top = 20,
    [double]$FailUnder = 0,
    [switch]$Quiet
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $repoRoot

# -File 方式传参时，"-Class A,B" 会被当成单个字符串 "A,B"（不是数组）。
# 这里统一拆开，避免和 bench-run.ps1 的 -Only 踩同一个坑（E-005）。
$classNames = @()
foreach ($c in $Class) {
    $classNames += ($c -split ',' | ForEach-Object { $_.Trim() })
}
$classNames = $classNames | Where-Object { $_ }

$xmlPath = Join-Path $repoRoot 'app/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml'
if (-not (Test-Path $xmlPath)) {
    Write-Host "找不到 JaCoCo 报告：" -ForegroundColor Red
    Write-Host "  $xmlPath" -ForegroundColor DarkGray
    Write-Host "先跑：./gradlew :app:testDebugUnitTest :app:jacocoTestReport" -ForegroundColor Yellow
    exit 2
}

$xml = [System.IO.File]::ReadAllText($xmlPath)

# ============================================================
# 解析：以 <class ...> ... </class> 为单位
#
# 关键：counter 在 JaCoCo XML 里是嵌套的
#   <report>
#     <counter .../>            <- 全局（最后那几个）
#     <package>
#       <class name="...">
#         <method name="..."><counter/></method>
#         <counter type="LINE" .../>    <- 类级（在 method 之后）
#       </class>
#       <counter type="LINE" .../>      <- 包级
#     </package>
#   </report>
# 抓类级 LINE 必须限定在 </method> 之后到 </class> 之前。
# ============================================================
function Get-ClassLineCounter([string]$classBody) {
    # 移除所有 <method>...</method>，剩下的 counter 才是类级
    $withoutMethods = [regex]::Replace($classBody, '(?s)<method\b.*?</method>', '')
    $m = [regex]::Match($withoutMethods, '<counter type="LINE" missed="(\d+)" covered="(\d+)"/>')
    if ($m.Success) {
        return [pscustomobject]@{
            Missed  = [int]$m.Groups[1].Value
            Covered = [int]$m.Groups[2].Value
        }
    }
    return $null
}

function Get-GlobalCounter([string]$type) {
    # 全局 counter 在最后一个 </package> 之后
    $idx = $xml.LastIndexOf('</package>')
    $tail = if ($idx -ge 0) { $xml.Substring($idx) } else { $xml }
    $m = [regex]::Match($tail, '<counter type="' + $type + '" missed="(\d+)" covered="(\d+)"/>')
    if ($m.Success) {
        return [pscustomobject]@{ Missed = [int]$m.Groups[1].Value; Covered = [int]$m.Groups[2].Value }
    }
    return $null
}

$classes = @()
foreach ($cm in [regex]::Matches($xml, '(?s)<class name="([^"]+)"[^>]*>(.*?)</class>')) {
    $fullName = $cm.Groups[1].Value
    $body = $cm.Groups[2].Value
    $lc = Get-ClassLineCounter $body
    if (-not $lc) { continue }
    $total = $lc.Covered + $lc.Missed
    $classes += [pscustomobject]@{
        Class   = $fullName.Replace('/', '.')
        Short   = ($fullName -split '/')[-1]
        Covered = $lc.Covered
        Missed  = $lc.Missed
        Total   = $total
        Pct     = if ($total -gt 0) { [math]::Round($lc.Covered * 100.0 / $total, 1) } else { 0 }
    }
}

# ============================================================
# 输出
# ============================================================
$lineC = Get-GlobalCounter 'LINE'
$branchC = Get-GlobalCounter 'BRANCH'
$instrC = Get-GlobalCounter 'INSTRUCTION'

$linePct = if ($lineC -and ($lineC.Covered + $lineC.Missed) -gt 0) {
    [math]::Round($lineC.Covered * 100.0 / ($lineC.Covered + $lineC.Missed), 1)
} else { 0 }

if (-not $Quiet) {
    Write-Host "======== JaCoCo 行覆盖率 ========" -ForegroundColor Cyan
    Write-Host "报告: app/build/reports/jacoco/jacocoTestReport/html/index.html" -ForegroundColor DarkGray
    Write-Host ""
    Write-Host ("  全局行覆盖  : {0}/{1} = {2}%" -f $lineC.Covered, ($lineC.Covered + $lineC.Missed), $linePct) -ForegroundColor Green
    if ($branchC) {
        $bp = [math]::Round($branchC.Covered * 100.0 / ($branchC.Covered + $branchC.Missed), 1)
        Write-Host ("  分支覆盖    : {0}/{1} = {2}%" -f $branchC.Covered, ($branchC.Covered + $branchC.Missed), $bp)
    }
    if ($instrC) {
        $ip = [math]::Round($instrC.Covered * 100.0 / ($instrC.Covered + $instrC.Missed), 1)
        Write-Host ("  指令覆盖    : {0}/{1} = {2}%" -f $instrC.Covered, ($instrC.Covered + $instrC.Missed), $ip)
    }
    Write-Host ("  类数        : {0}" -f $classes.Count)
    Write-Host ""
}

# 指定类
if ($classNames.Count -gt 0) {
    Write-Host "=== 指定类 ===" -ForegroundColor Yellow
    foreach ($cn in $classNames) {
        $hit = $classes | Where-Object { $_.Short -eq $cn -or $_.Class -eq $cn }
        if (-not $hit) {
            Write-Host ("  {0,-24} 未找到（可能被排除或未编译）" -f $cn) -ForegroundColor DarkYellow
            continue
        }
        foreach ($h in $hit) {
            $color = if ($h.Pct -ge 80) { 'Green' } elseif ($h.Pct -ge 40) { 'Yellow' } else { 'Red' }
            Write-Host ("  {0,-24} {1,3}%  覆盖 {2,-4} 未覆盖 {3,-4} 共 {4}" -f $h.Short, $h.Pct, $h.Covered, $h.Missed, $h.Total) -ForegroundColor $color
        }
    }
    Write-Host ""
}

# Top N（按未覆盖行数排序，最该关注的在前）
if (-not $Quiet) {
    Write-Host ("=== 未覆盖行最多的 {0} 个类 ===" -f $Top) -ForegroundColor Yellow
    $classes | Where-Object { $_.Missed -gt 0 } |
        Sort-Object -Property Missed -Descending |
        Select-Object -First $Top |
        ForEach-Object {
            Write-Host ("  {0,-40} {1,5}%  漏 {2,-5} / {3}" -f $_.Short, $_.Pct, $_.Missed, $_.Total)
        }
    Write-Host ""
}

if ($FailUnder -gt 0) {
    if ($linePct -lt $FailUnder) {
        Write-Host ("覆盖率 {0}% 低于门槛 {1}%" -f $linePct, $FailUnder) -ForegroundColor Red
        exit 1
    }
}

if ($Quiet) { Write-Output $linePct }
exit 0
