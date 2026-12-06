#!/usr/bin/env pwsh
<#
.SYNOPSIS
    Verify Gate —— 把"验证"从人的纪律变成机器的门

.DESCRIPTION
    解决的问题（E-013）：验证做了、报了干净，但跑在最后一次修改**之前**。
    这是 TOCTOU 的单线程版本 —— check 与 use 之间插了一次写操作。

    根治手段：内容指纹绑定。
    验证结论不再是「文件我验过了」，而是「**这个哈希**我验过了」。

    工作方式：
      1. 记录当前工作区（已跟踪文件）的内容指纹
      2. 跑全部检查
      3. 再算一次指纹
      4. 两者不一致 → 说明检查期间文件被改过 → 检查结果作废，拒绝通过

.PARAMETER Baseline
    只记录指纹，不跑检查。返回指纹供后续 --Check 比对。

.PARAMETER ExpectHash
    断言点：要求当前指纹必须等于该值。用于「跑完检查后、提交前」这一刻。

.PARAMETER Quick
    只跑快速检查（符号扫描 + 文档一致性），不跑 gradle。

.EXAMPLE
    # 方式 A：一把梭（记录 → 检查 → 复验，全在一进程内）
    ./verify-gate.ps1 -All

.EXAMPLE
    # 方式 B：分两段，适合检查要跑很久（如 gradle）
    $h = ./verify-gate.ps1 -Baseline
    ./gradlew :app:testDebugUnitTest
    ./verify-gate.ps1 -ExpectHash $h        # 若期间动过文件，这里会失败
#>
param(
    [switch]$All,
    [switch]$Quick,
    [switch]$Baseline,
    [switch]$ExpectHash,
    [string]$Hash,
    [switch]$Quiet
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $repoRoot

function Write-Step([string]$msg, [string]$color = "Cyan") {
    if (-not $Quiet) { Write-Host $msg -ForegroundColor $color }
}

# ============================================================
# 指纹计算
# 只算「已跟踪文件 + 未跟踪但非忽略文件」，排除 build/.git/.gradle
# 用文件路径 + 内容 SHA256 拼接后再整体哈希，保证顺序稳定
# ============================================================
function Get-WorkspaceHash {
    # 必须关闭 quotepath，否则含中文的路径会被 git 输出成 "\\344\\270\\255..." 形式，
    # Test-Path 会报 Illegal characters in path
    $paths = @()
    $paths += @(git -c core.quotepath=false ls-files)
    $paths += @(git -c core.quotepath=false ls-files --others --exclude-standard)
    $paths = $paths | Where-Object { $_ } | Sort-Object -Unique

    # 补上「被 .gitignore 排除、但位于工作区且可读」的文件。
    # 原因：自测发现未跟踪且被忽略的文件（如 build/ 下产物、临时目录）改动后检测不到，
    # 而它们同样可能是交付物。排除真正的重型目录以免每次哈希几百 MB。
    $heavy = @('build/', '.git/', '.gradle/', 'node_modules/', '.idea/', 'captures/')
    $ignored = @(git -c core.quotepath=false ls-files --others --ignored --exclude-standard 2>$null)
    foreach ($ig in $ignored) {
        if (-not $ig) { continue }
        $norm = $ig -replace '\\', '/'
        $skip = $false
        foreach ($hv in $heavy) { if ($norm.Contains($hv)) { $skip = $true; break } }
        if ($skip) { continue }
        $paths += $ig
    }
    $paths = $paths | Where-Object { $_ } | Sort-Object -Unique

    $sb = [System.Text.StringBuilder]::new()
    foreach ($p in $paths) {
        if (-not (Test-Path -LiteralPath $p)) { [void]$sb.Append("$p`t<deleted>`n"); continue }
        try {
            $bytes = [System.IO.File]::ReadAllBytes((Resolve-Path -LiteralPath $p).Path)
            $sha = [System.Security.Cryptography.SHA256]::Create()
            $digest = [System.BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-', '').ToLower()
            [void]$sb.Append("$p`t$digest`n")
        } catch {
            [void]$sb.Append("$p`t<unreadable>`n")
        }
    }
    $final = [System.Security.Cryptography.SHA256]::Create()
    $h = [System.BitConverter]::ToString(
        $final.ComputeHash([System.Text.Encoding]::UTF8.GetBytes($sb.ToString()))
    ).Replace('-', '').ToLower()
    return [pscustomobject]@{ Hash = $h; FileCount = $paths.Count }
}

# ============================================================
# 检查项
# 每项返回 @{ Name; Ok; Detail }
# ============================================================

# --- 检查 1：禁用符号（全仓库，E-013 的直接来源）---
function Test-ForbiddenSymbols {
    $files = Get-ChildItem -Recurse -File -Include *.md, *.kt, *.kts, *.ps1, *.json, *.yml, *.yaml, *.bat -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -notmatch '\\build\\|\\\.git\\|\\\.gradle\\|\\node_modules\\' }
    $hits = @()
    foreach ($f in $files) {
        $c = [System.IO.File]::ReadAllText($f.FullName, [System.Text.Encoding]::UTF8)
        if ($c -match [char]0x00A7) {
            $hits += $f.FullName.Replace("$repoRoot\", "")
        }
    }
    if ($hits.Count -eq 0) {
        return [pscustomobject]@{ Name = "禁用符号扫描"; Ok = $true; Detail = "$($files.Count) 个文件干净" }
    }
    return [pscustomobject]@{ Name = "禁用符号扫描"; Ok = $false; Detail = "命中: " + ($hits -join ", ") }
}

# --- 检查 2：文档章节编号一致性（**仅提示，不阻塞**）---
# 为什么降级为 advisory：
#   判定「某个 #X 属于哪个文件」必须靠启发式（看有没有提到别的文档名），
#   而文档里跨文件引用常省略后缀（如「ARCHITECTURE #8.3.1」），启发式必然误报。
#   实测误报率 > 50%，降级为提示。**一个经常误报的门，人会开始习惯性忽略它，门就废了。**
#   真正的防呆靠 #四 R-04（生成后搜泄漏词）与人工复核。
function Test-DocSectionRefs {
    $docs = Get-ChildItem -File -Filter *.md -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch '^(node_modules)$' }
    $problems = @()
    foreach ($d in $docs) {
        $text = [System.IO.File]::ReadAllText($d.FullName, [System.Text.Encoding]::UTF8)
        # 收集本文档实际存在的章节号（## 一、### 2.1、## 三.4 等）
        $declared = [regex]::Matches($text, '(?m)^#{1,4}\s+([〇一二三四五六七八九十]+|[0-9]+(?:\.[0-9]+)*)[、.\s]') |
            ForEach-Object { $_.Groups[1].Value }
        if ($declared.Count -eq 0) { continue }

        # 逐行扫描，排除明显的跨文件引用（带扩展名，或全大写常量名）
        $lines = $text -split "`n"
        $lineNo = 0
        foreach ($line in $lines) {
            $lineNo++
            $isCrossFile = $false
            if ($line -match '[A-Za-z0-9_\u4e00-\u9fff\-]+\.(md|kt|kts|ps1|json|yml|yaml)') { $isCrossFile = $true }
            if ($line -match '\b[A-Z][A-Z_]{4,}\b') { $isCrossFile = $true }
            if ($isCrossFile) { continue }
            $refs = [regex]::Matches($line, '#([〇一二三四五六七八九十]+|[0-9]+(?:\.[0-9]+)+)') |
                ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique
            foreach ($r in $refs) {
                if ($declared -notcontains $r -and $declared -notcontains ($r -split '\.')[0]) {
                    $problems += "$($d.Name):L$lineNo #$r"
                }
            }
        }
    }
    if ($problems.Count -eq 0) {
        return [pscustomobject]@{ Name = "文档章节引用"; Ok = $true; Detail = "$($docs.Count) 篇文档引用自洽"; Advisory = $false }
    }
    # 仅提示，不影响 Ok
    return [pscustomobject]@{ Name = "文档章节引用"; Ok = $true; Detail = "提示（不阻塞，可能跨文件）: " + (($problems | Select-Object -First 3) -join " | "); Advisory = $true }
}

# --- 检查 3：PowerShell 脚本 BOM（OPERATING_RULES 3.1）---
function Test-PsBom {
    $scripts = Get-ChildItem -Recurse -File -Include *.ps1 -ErrorAction SilentlyContinue |
        Where-Object { $_.FullName -notmatch '\\build\\|\\\.git\\|\\\.gradle\\' }
    $bad = @()
    foreach ($s in $scripts) {
        $b = [System.IO.File]::ReadAllBytes($s.FullName)
        $hasBom = ($b.Length -ge 3 -and $b[0] -eq 0xEF -and $b[1] -eq 0xBB -and $b[2] -eq 0xBF)
        $hasCjk = $false
        $txt = [System.IO.File]::ReadAllText($s.FullName, [System.Text.Encoding]::UTF8)
        if ($txt -match '[\u4e00-\u9fff]') { $hasCjk = $true }
        if ($hasCjk -and -not $hasBom) { $bad += $s.Name }
    }
    if ($bad.Count -eq 0) {
        return [pscustomobject]@{ Name = "PS 脚本 BOM"; Ok = $true; Detail = "$($scripts.Count) 个脚本，含中文的均有 BOM" }
    }
    return [pscustomobject]@{ Name = "PS 脚本 BOM"; Ok = $false; Detail = "缺 BOM: " + ($bad -join ", ") }
}

# --- 检查 4：git 敏感文件（AGENTS.md 禁区）---
function Test-SensitiveFiles {
    $sensitive = @('release.keystore', 'keystore.properties', 'local.properties')
    $staged = git diff --cached --name-only
    $hit = @()
    foreach ($pat in $sensitive) {
        $hit += @($staged | Where-Object { $_ -match [regex]::Escape($pat) })
    }
    if ($hit.Count -eq 0) {
        return [pscustomobject]@{ Name = "敏感文件"; Ok = $true; Detail = "暂存区无签名/本地配置" }
    }
    return [pscustomobject]@{ Name = "敏感文件"; Ok = $false; Detail = "暂存了: " + ($hit -join ", ") }
}

# --- 检查 5：是否存在残留临时目录 ---
function Test-Leftovers {
    $bad = @()
    if (Test-Path 'app/src/test/java/_modelgen') { $bad += '_modelgen' }
    foreach ($d in @('build/_dry', 'build/_p0verify')) {
        if (Test-Path $d) { $bad += $d }
    }
    if ($bad.Count -eq 0) {
        return [pscustomobject]@{ Name = "临时文件残留"; Ok = $true; Detail = "干净" }
    }
    return [pscustomobject]@{ Name = "临时文件残留"; Ok = $false; Detail = "残留: " + ($bad -join ", ") }
}

# ============================================================
# 主流程
# ============================================================
if ($Baseline) {
    $r = Get-WorkspaceHash
    if ($Quiet) { Write-Output $r.Hash } else {
        Write-Host "工作区指纹: $($r.Hash)" -ForegroundColor Cyan
        Write-Host "文件数    : $($r.FileCount)" -ForegroundColor DarkGray
    }
    exit 0
}

if ($ExpectHash) {
    $r = Get-WorkspaceHash
    if ($r.Hash -eq $Hash) {
        if (-not $Quiet) { Write-Host "OK 指纹一致，验证结果有效" -ForegroundColor Green }
        exit 0
    } else {
        Write-Host "过期!验证期间文件被改动过，之前跑的检查结果作废。" -ForegroundColor Red
        Write-Host "  期望: $Hash" -ForegroundColor DarkGray
        Write-Host "  实际: $($r.Hash)" -ForegroundColor DarkGray
        Write-Host "  → 请重新跑一遍全部检查（这就是 E-013 那类错误的拦截点）" -ForegroundColor Yellow
        exit 1
    }
}

Write-Step "======== Verify Gate ========" "Cyan"

$before = Get-WorkspaceHash
Write-Step ("起始指纹: {0}  ({1} 个文件)" -f $before.Hash, $before.FileCount) "DarkGray"

$checks = @()
$checks += Test-ForbiddenSymbols
$checks += Test-DocSectionRefs
$checks += Test-PsBom
$checks += Test-SensitiveFiles
$checks += Test-Leftovers

$failed = 0
foreach ($c in $checks) {
    $mark = if ($c.Ok) { "PASS" } else { "FAIL" }
    $color = if ($c.Ok) { "Green" } else { "Red" }
    Write-Host ("  [{0}] {1}: {2}" -f $mark, $c.Name, $c.Detail) -ForegroundColor $color
    if (-not $c.Ok) { $failed++ }
}

if ($All -and -not $Quick) {
    Write-Step "  跑 gradle 单测…" "Yellow"
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $out = & .\gradlew.bat :app:testDebugUnitTest --console=plain 2>&1 | Out-String
    $exit = $LASTEXITCODE
    $ErrorActionPreference = $prevEAP
    if ($exit -eq 0) {
        Write-Host "  [PASS] gradle 单测" -ForegroundColor Green
    } else {
        Write-Host "  [FAIL] gradle 单测：" -ForegroundColor Red
        ($out -split "`n" | Select-String -Pattern 'FAILED|error:' | Select-Object -First 3) | ForEach-Object { Write-Host "         $($_.Line.Trim())" -ForegroundColor Red }
        $failed++
    }

    # ---- Android Lint ----
    # 为什么加：2026-12-06 推送后发现 CI 连续失败，原因是 lintDebug 报
    # CalmDownloadWorker 的 MissingPermission —— 本地从来不跑 lint，
    # 「单测全绿」和 CI 的标准不一致，问题只能等 CI 跑完 4 分钟才暴露。
    #
    # 为什么只放在 -All：lint 约 2 分钟，放 pre-commit（-Quick）会让每次提交都变慢。
    Write-Step "  跑 Android Lint…（约 2 分钟）" "Yellow"
    $lintEAP = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    $lintOut = & .\gradlew.bat :app:lintDebug --console=plain 2>&1 | Out-String
    $lintExit = $LASTEXITCODE
    $ErrorActionPreference = $lintEAP
    if ($lintExit -eq 0) {
        Write-Host "  [PASS] Android Lint" -ForegroundColor Green
    } else {
        Write-Host "  [FAIL] Android Lint：" -ForegroundColor Red
        # lint 的错误格式：<文件>:<行>: Error: <说明> [<规则名>]
        # 注意 Windows 路径含盘符冒号（C:\...），所以用 '\.kt:<数字>:' 定位更稳
        $lintErrs = $lintOut -split "`n" |
            Select-String -Pattern '\.(kt|java|xml):\d+:\s*(Error|Warning):' |
            Select-Object -Unique -First 5
        if ($lintErrs) {
            $lintErrs | ForEach-Object { Write-Host "         $($_.Line.Trim())" -ForegroundColor Red }
        } else {
            Write-Host "         （未解析到具体错误行，见 app/build/reports/lint-results-debug.html）" -ForegroundColor Red
        }
        Write-Host "         报告: app/build/reports/lint-results-debug.html" -ForegroundColor DarkGray
        $failed++
    }
}

# 关键一步：检查跑完后再算一次指纹
$after = Get-WorkspaceHash
if ($after.Hash -ne $before.Hash) {
    Write-Host "" 
    Write-Host ("过期!检查期间工作区被改动（{0} → {1}）" -f $before.Hash.Substring(0,12), $after.Hash.Substring(0,12)) -ForegroundColor Red
    Write-Host "  本次检查结果作废。这就是 E-013 那类错误 —— 验证跑在修改之前。" -ForegroundColor Yellow
    $failed++
} else {
    Write-Host ("  指纹未变，检查结果有效: {0}" -f $after.Hash.Substring(0,16)) -ForegroundColor DarkGray
}

Write-Host ""
if ($failed -gt 0) {
    Write-Host "GATE FAILED ($failed 项)" -ForegroundColor Red
    exit 1
} else {
    Write-Host "GATE PASSED" -ForegroundColor Green
    Write-Host "指纹: $($after.Hash)" -ForegroundColor DarkGray
    exit 0
}
