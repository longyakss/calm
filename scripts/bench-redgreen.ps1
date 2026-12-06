#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Red-Green 自证 —— 证明"模型写的测试"到底有没有在测东西

.DESCRIPTION
    问题：模型写的测试"全部通过"，可能是假通过 —— 因为它根本没测到东西。
    「一个从不失败的测试，是未经验证的 oracle，它可能对所有输入都通过。」

    做法（red-green proof）：
      1. 先正常跑 → 必须全绿（green）
      2. 备份生产代码 → 注入一个确定的 bug → 再跑
      3. 必须变红（red）。若仍全绿，说明测试没覆盖到这个行为
      4. 无论成败，**还原生产代码**

    判定：
      - green + red  → **VALID**（测试有效，真的能拦住错误）
      - green + green → **HOLLOW**（空壳测试：改坏了都不报，等于没测）
      - 不 green     → **FAILED**（本来就不通过，无需再证）

.PARAMETER Model
    只测某个模型的结果；省略则测全部

.PARAMETER Case
    只测某道题（2-A / 2-B / 2-C）

.PARAMETER KeepGoing
    注入后不还原（仅调试用，危险）

.EXAMPLE
    ./bench-redgreen.ps1 -Case 2-A -Model qwen3-coder:30b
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
# 注入表：每道题 → 被测生产文件 + 一个确定的、可验证的 bug 注入
#
# 注入原则：
#   - 必须是**行为改变**（不是改注释、不是改空格）
#   - 必须能编译
#   - 必须能被"一个像样的测试"发现
#   - 必须可精确还原（用字符串替换 + 原样写回）
# ============================================================
$injections = @{
    '2-A' = @{
        File  = 'app/src/main/java/com/example/calm/core/Formatters.kt'
        From  = '"%.1f %s", v, SIZE_UNITS[i]'
        To    = '"%.0f %s", v, SIZE_UNITS[i]:-1]'   # 改坏：精度 1→0，且单位降一档
        Desc  = 'bytes() 精度改为 0 位小数且单位降一档'
    }
    '2-B' = @{
        File  = 'app/src/main/java/com/example/calm/browser/UrlCleaner.kt'
        From  = 'name !in exactParams && prefixParams.none { name.startsWith(it) }'
        To    = 'true'
        Desc  = 'clean() 不再剥离任何追踪参数（全部保留）'
    }
    '2-C' = @{
        File  = 'app/src/main/java/com/example/calm/identity/IdentityManager.kt'
        From  = '.replace("; wv", "")'
        To    = '.replace("; wvx", "")'              # 改坏：匹配不到真实 UA
        Desc  = 'sanitizeUa() 不再剥离 "; wv" 标记'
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
    $pkg = $defaultPkg
    if ($code -match '(?m)^\s*package\s+([\w.]+)') { $pkg = $Matches[1] }
    if (-not ($code -match '(?m)^\s*package\s+[\w.]+')) { $code = "package $pkg`n`n$code" }

    $uniqueClass = "ModelGen_" + ($id -replace '[^A-Za-z0-9]', '_')
    $code = [regex]::Replace($code, '(?m)^(\s*)(?:public\s+)?class\s+\w+', "`$1class $uniqueClass", 1)

    New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
    $file = Join-Path $tmpDir "$uniqueClass.kt"
    [System.IO.File]::WriteAllText($file, $code, (New-Object Text.UTF8Encoding($false)))
    return $uniqueClass
}

function Run-Test([string]$uniqueClass) {
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & .\gradlew.bat ":app:testDebugUnitTest" "--tests" "*$uniqueClass*" --console=plain 2>&1 | Out-String
        $exit = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevEAP
    }
    return [pscustomobject]@{
        Exit    = $exit
        Green   = ($exit -eq 0)
        Compile = ($out -match '^e: |Compilation error|Unresolved reference')
        Tail    = (($out -split "`n" | Select-String -Pattern 'FAILED|^e: ' | Select-Object -First 2) -join ' | ')
    }
}

# ============================================================
# 主流程
# ============================================================
$models = if ($Model) { @($Model) } else {
    Get-ChildItem -Directory $SourceDir | ForEach-Object { $_.Name }
}

Write-Host "======== Red-Green 自证 ========" -ForegroundColor Cyan
Write-Host "证明「测试是否真的在测东西」：改坏生产代码后，测试必须变红" -ForegroundColor DarkGray
Write-Host ""

$results = @()

foreach ($m in $models) {
    $srcDir = Join-Path $repoRoot "$SourceDir/$m"
    if (-not (Test-Path $srcDir)) { continue }

    foreach ($id in $Case) {
        $inj = $injections[$id]
        if (-not $inj) { continue }

        $target = Join-Path $repoRoot $inj.File
        $uniqueClass = Prepare-TestFile -id $id -srcDir $srcDir
        if (-not $uniqueClass) { continue }

        Write-Host "[$m / $id] $($inj.Desc)" -ForegroundColor Yellow

        $origBytes = $null
        $injected = $false
        try {
            # --- 第 1 步：green（必须原本就通过）---
            $g = Run-Test $uniqueClass
            if ($g.Compile) {
                Write-Host "   SKIP 编译失败，无法做 red-green" -ForegroundColor DarkYellow
                $results += [pscustomobject]@{ Model=$m; Case=$id; Verdict='SKIP'; Detail='编译失败' }
                continue
            }
            if (-not $g.Green) {
                Write-Host "   SKIP 原本就不通过（$($g.Tail)），无需证明" -ForegroundColor DarkYellow
                $results += [pscustomobject]@{ Model=$m; Case=$id; Verdict='SKIP'; Detail='原本失败' }
                continue
            }
            Write-Host "   GREEN 原本通过 ✓" -ForegroundColor Green

            # --- 第 2 步：备份 + 注入 ---
            $origBytes = [System.IO.File]::ReadAllBytes($target)
            $text = [System.IO.File]::ReadAllText($target, [System.Text.Encoding]::UTF8)
            if (-not $text.Contains($inj.From)) {
                Write-Host "   注入点未找到（生产代码已变），跳过" -ForegroundColor DarkYellow
                $results += [pscustomobject]@{ Model=$m; Case=$id; Verdict='SKIP'; Detail='注入点缺失' }
                continue
            }
            $mutated = $text.Replace($inj.From, $inj.To)
            # 保持原编码（Formatters.kt 等是 LF，UrlCleaner 是 LF）
            [System.IO.File]::WriteAllText($target, $mutated, (New-Object System.Text.UTF8Encoding($false)))
            $injected = $true

            # --- 第 3 步：red（注入后必须变红）---
            $r = Run-Test $uniqueClass
            if ($r.Green) {
                Write-Host "   RED?  改坏了仍然全绿 → HOLLOW 空壳测试" -ForegroundColor Red
                $results += [pscustomobject]@{ Model=$m; Case=$id; Verdict='HOLLOW'; Detail='改坏后仍通过' }
            } else {
                Write-Host "   RED 改坏后失败 ✓ → VALID 测试有效" -ForegroundColor Green
                $results += [pscustomobject]@{ Model=$m; Case=$id; Verdict='VALID'; Detail=$r.Tail }
            }
        } finally {
            # --- 第 4 步：无条件还原 ---
            if ($injected -and -not $KeepGoing -and $origBytes) {
                [System.IO.File]::WriteAllBytes($target, $origBytes)
            }
            Remove-Item (Join-Path $tmpDir "$uniqueClass.kt") -Force -ErrorAction SilentlyContinue
        }
    }
}

Remove-Item $tmpDir -Recurse -Force -ErrorAction SilentlyContinue

# 还原校验：生产代码必须与 git 一致
Write-Host ""
$dirty = git status --porcelain -- app/src/main/java 2>$null
if ($dirty) {
    Write-Host "警告：生产代码未完全还原！" -ForegroundColor Red
    Write-Host $dirty -ForegroundColor Red
    Write-Host "  用 git checkout -- app/src/main/java 恢复" -ForegroundColor Yellow
} else {
    Write-Host "生产代码已全部还原（git 干净）" -ForegroundColor Green
}

Write-Host ""
$results | Format-Table -AutoSize | Out-String | Write-Host

$valid   = @($results | Where-Object { $_.Verdict -eq 'VALID' }).Count
$hollow  = @($results | Where-Object { $_.Verdict -eq 'HOLLOW' }).Count
$skip    = @($results | Where-Object { $_.Verdict -eq 'SKIP' }).Count
Write-Host ("有效测试 {0} / 空壳测试 {1} / 跳过 {2}" -f $valid, $hollow, $skip) -ForegroundColor Cyan

if ($JsonOut) { $results | ConvertTo-Json | Out-File -Encoding utf8 $JsonOut }

if ($hollow -gt 0) { exit 1 }
exit 0
