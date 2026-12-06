#!/usr/bin/env pwsh
<#
.SYNOPSIS
    多注入点覆盖率 —— 测试到底测到了几成行为

.DESCRIPTION
    单个 red-green 只回答「有没有测到东西」，不回答「测全了没有」。
    本脚本对每个被测函数注入 N 个**互相独立**的 bug，统计能让测试变红的比例。

    覆盖率 = 变红的注入点数 / 总注入点数

    高覆盖 = 测试确实守住了这个函数的多数行为分支
    低覆盖 = 测试只覆盖了少数路径，其余分支改坏了也不报警

.DESCRIPTION
    与 bench-redgreen.ps1 的区别：
      - redgreen：1 道题 1 个注入点，判定 VALID/HOLLOW
      - 本脚本：1 道题 N 个注入点，给出覆盖率百分比

.PARAMETER Model
    只测某个模型

.PARAMETER Case
    只测某道题

.EXAMPLE
    ./bench-coverage.ps1 -Case 2-B -Model qwen3-coder:30b
#>
param(
    [string]$Model = "",
    [string[]]$Case = @('2-A', '2-B', '2-C'),
    [string]$SourceDir = "model-bench-results-v2",
    [switch]$KeepGoing,
    [string]$JsonOut = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $repoRoot
$tmpDir = Join-Path $repoRoot "app/src/test/java/_modelgen"

# ============================================================
# 注入清单
#
# 设计原则：
#   1. **行为改变**：每一条都必须改变输出，不能是纯重构
#   2. **可编译**：改完必须是合法 Kotlin
#   3. **互相独立**：不同注入覆盖不同代码路径，不能全打在一处
#   4. **可精确替换**：用 From/To 字符串，且 From 在文件中唯一
# ============================================================
$injectionSets = @{
    '2-A' = @{
        File = 'app/src/main/java/com/example/calm/core/Formatters.kt'
        Points = @(
            @{ Id='A1'; Desc='bytes 小数位 1→0';
               From='"%.1f %s", v, SIZE_UNITS[i]'; To='"%.0f %s", v, SIZE_UNITS[i]' }
            @{ Id='A2'; Desc='bytes 单位索引降一档';
               From='"%.1f %s", v, SIZE_UNITS[i]'; To='"%.1f %s", v, SIZE_UNITS[i-1]' }
            @{ Id='A3'; Desc='bytes 零值判断 <= 改 <（0 变成走正常路径）';
               From='if (bytes <= 0) return zero'; To='if (bytes < 0) return zero' }
            @{ Id='A4'; Desc='bytes 换算门槛 1024→1000';
               From='while (v >= 1024 && i < SIZE_UNITS.lastIndex)'; To='while (v >= 1000 && i < SIZE_UNITS.lastIndex)' }
            @{ Id='A5'; Desc='duration 小数秒四舍五入而非截断';
               From='val total = (ms / 1000).coerceAtLeast(0)'; To='val total = ((ms + 500) / 1000).coerceAtLeast(0)' }
            @{ Id='A6'; Desc='duration 负数钳制失效';
               From='val total = (ms / 1000).coerceAtLeast(0)'; To='val total = (ms / 1000)' }
            @{ Id='A7'; Desc='duration padHour=false 时仍补零';
               From='else String.format(Locale.US, "%d:%02d:%02d", h, m, s)'; To='else String.format(Locale.US, "%02d:%02d:%02d", h, m, s)' }
            @{ Id='A8'; Desc='duration 无小时时也走 HH:MM:SS 分支';
               From='return if (h > 0) {'; To='return if (h >= 0) {' }
        )
    }
    '2-B' = @{
        File = 'app/src/main/java/com/example/calm/browser/UrlCleaner.kt'
        Points = @(
            @{ Id='B1'; Desc='不再剥离任何追踪参数';
               From='name !in exactParams && prefixParams.none { name.startsWith(it) }'; To='true' }
            @{ Id='B2'; Desc='只查精确表，忽略前缀表';
               From='name !in exactParams && prefixParams.none { name.startsWith(it) }'; To='name !in exactParams' }
            @{ Id='B3'; Desc='只查前缀表，忽略精确表';
               From='name !in exactParams && prefixParams.none { name.startsWith(it) }'; To='prefixParams.none { name.startsWith(it) }' }
            @{ Id='B4'; Desc='不剥离 m. 移动端前缀'; From='(https?://)m'; To='(https?://)nope' }
            @{ Id='B5'; Desc='非 http 输入也继续处理';
               From='if (!url.startsWith("http")) return url'; To='if (false) return url' }
            @{ Id='B6'; Desc='fragment 不再保留';
               From='if (fragment.isNotBlank()) result += "#" + fragment'; To='if (false) result += "#" + fragment' }
            @{ Id='B7'; Desc='参数名不再小写化（大小写敏感）';
               From='val name = p.substringBefore(''='').lowercase()'; To='val name = p.substringBefore(''='')' }
        )
    }
    '2-C' = @{
        File = 'app/src/main/java/com/example/calm/identity/IdentityManager.kt'
        Points = @(
            @{ Id='C1'; Desc='不剥离 "; wv"';
               From='.replace("; wv", "")'; To='.replace("; wvX", "")' }
            @{ Id='C2'; Desc='不剥离 " wv"（空格形态）';
               From='.replace(" wv", "")'; To='.replace(" wvX", "")' }
            @{ Id='C3'; Desc='不剥离 Version/4.0';
               From='.replace("Version/4.0 ", "")'; To='.replace("Version/9.9 ", "")' }
            @{ Id='C4'; Desc='不折叠连续空白'; From='{2,}'; To='{3,}' }
            @{ Id='C5'; Desc='不 trim 首尾';
               From='        .trim()'; To='        .trimEnd()' }
        )
    }
}

function Get-KotlinCode([string]$text) {
    $m = [regex]::Match($text, '(?s)```(?:kotlin|kt)\s*\n(.*?)```')
    if ($m.Success) { return $m.Groups[1].Value.Trim() }
    $m = [regex]::Match($text, '(?s)```\w*\s*\n(.*?)```')
    if ($m.Success) { return $m.Groups[1].Value.Trim() }
    return $text.Trim()
}

function Prepare-TestFile([string]$id, [string]$srcDir) {
    $mdPath = Join-Path $srcDir "$id.md"
    if (-not (Test-Path $mdPath)) { return $null }
    $raw = [System.IO.File]::ReadAllText($mdPath, [Text.Encoding]::UTF8).TrimStart([char]0xFEFF)
    $code = Get-KotlinCode $raw

    $defaultPkg = switch ($id) {
        '2-A' { 'com.example.calm.core' }
        '2-B' { 'com.example.calm.browser' }
        '2-C' { 'com.example.calm.identity' }
        default { 'com.example.calm' }
    }
    if (-not ($code -match '(?m)^\s*package\s+[\w.]+')) { $code = "package $defaultPkg`n`n$code" }

    $uniqueClass = "CovGen_" + ($id -replace '[^A-Za-z0-9]', '_')
    $code = [regex]::Replace($code, '(?m)^(\s*)(?:public\s+)?class\s+\w+', "`$1class $uniqueClass", 1)

    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
    [System.IO.File]::WriteAllText((Join-Path $tmpDir "$uniqueClass.kt"), $code, (New-Object Text.UTF8Encoding($false)))
    return $uniqueClass
}

function Run-Test([string]$uniqueClass) {
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & .\gradlew.bat ":app:testDebugUnitTest" "--tests" "*$uniqueClass*" --console=plain 2>&1 | Out-String
        $exit = $LASTEXITCODE
    } finally { $ErrorActionPreference = $prevEAP }
    $compileErr = [bool]([regex]::IsMatch($out, '(?m)^e: |Compilation error|Unresolved reference'))
    return [pscustomobject]@{ Green = ($exit -eq 0); Compile = $compileErr }
}

$models = if ($Model) {
    # 允许传 qwen3-coder:30b 或 qwen3-coder_30b，统一成目录名形式
    @($Model -replace '[:/]', '_')
} else {
    Get-ChildItem -Directory $SourceDir | ForEach-Object { $_.Name }
}

Write-Host "======== 多注入点覆盖率 ========" -ForegroundColor Cyan
Write-Host "对每个被测函数注入 N 个独立 bug，统计能让测试变红的比例" -ForegroundColor DarkGray
Write-Host ""

$allRows = @()

foreach ($m in $models) {
    $srcDir = Join-Path $repoRoot "$SourceDir/$m"
    if (-not (Test-Path $srcDir)) { continue }

    foreach ($id in $Case) {
        $set = $injectionSets[$id]
        if (-not $set) { continue }

        $target = Join-Path $repoRoot $set.File
        $uniqueClass = Prepare-TestFile -id $id -srcDir $srcDir
        if (-not $uniqueClass) { continue }

        # 先验 green：原本不通过就不必统计覆盖率
        $base = Run-Test $uniqueClass
        if ($base.Compile) {
            Write-Host "[$m / $id] SKIP 编译失败" -ForegroundColor DarkYellow
            Remove-Item (Join-Path $tmpDir "$uniqueClass.kt") -Force -ErrorAction SilentlyContinue
            continue
        }
        if (-not $base.Green) {
            Write-Host "[$m / $id] SKIP 原本不通过" -ForegroundColor DarkYellow
            Remove-Item (Join-Path $tmpDir "$uniqueClass.kt") -Force -ErrorAction SilentlyContinue
            continue
        }

        Write-Host "[$m / $id] 测试原本通过，开始注入 $($set.Points.Count) 个点" -ForegroundColor Yellow

        $origBytes = [System.IO.File]::ReadAllBytes($target)
        $origText = [System.IO.File]::ReadAllText($target, [Text.Encoding]::UTF8)
        $caught = 0; $total = 0; $notFound = @(); $details = @()

        try {
            foreach ($p in $set.Points) {
                if (-not $origText.Contains($p.From)) { $notFound += $p.Id; continue }
                $total++
                $mutated = $origText.Replace($p.From, $p.To)
                [System.IO.File]::WriteAllText($target, $mutated, (New-Object System.Text.UTF8Encoding($false)))
                try {
                    $r = Run-Test $uniqueClass
                    if ($r.Compile) {
                        # 注入导致编译失败 → 不计入覆盖（那是编译器发现的）
                        $details += "$($p.Id):编译失败(不计)"
                    } elseif ($r.Green) {
                        $details += "$($p.Id):未见"       # 改坏了仍绿 → 测试没覆盖
                    } else {
                        $caught++
                        $details += "$($p.Id):已捕获"
                    }
                } finally {
                    [System.IO.File]::WriteAllBytes($target, $origBytes)
                }
            }
        } finally {
            if (-not $KeepGoing) { [System.IO.File]::WriteAllBytes($target, $origBytes) }
            Remove-Item (Join-Path $tmpDir "$uniqueClass.kt") -Force -ErrorAction SilentlyContinue
        }

        $rate = if ($total -gt 0) { [math]::Round($caught * 100.0 / $total, 0) } else { 0 }
        $color = if ($rate -ge 80) { 'Green' } elseif ($rate -ge 50) { 'Yellow' } else { 'Red' }
        Write-Host ("   覆盖率 {0}%  ({1}/{2})  {3}" -f $rate, $caught, $total, ($details -join '  ')) -ForegroundColor $color

        $allRows += [pscustomobject]@{
            Model = $m; Case = $id
            Caught = $caught; Total = $total; Rate = $rate
            NotFound = ($notFound -join ',')
        }
    }
}

Remove-Item $tmpDir -Recurse -Force -ErrorAction SilentlyContinue

Write-Host ""
$dirty = git status --porcelain -- app/src/main/java 2>$null
if ($dirty) {
    Write-Host "警告：生产代码未还原！" -ForegroundColor Red
    Write-Host $dirty -ForegroundColor Red
} else {
    Write-Host "生产代码已全部还原（git 干净）" -ForegroundColor Green
}

Write-Host ""
$allRows | Format-Table -AutoSize | Out-String | Write-Host

if ($JsonOut) { $allRows | ConvertTo-Json | Out-File -Encoding utf8 $JsonOut }
exit 0
