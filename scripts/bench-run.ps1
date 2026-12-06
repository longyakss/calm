#!/usr/bin/env pwsh
<#
.SYNOPSIS
  模型能力测试套件 —— 按 scripts/bench-suite.json 逐题调用本地模型并保存回答。

.DESCRIPTION
  题库与评分标准见 scripts/model-bench-suite.md。
  本脚本只负责执行与存档，评分需人工对照标准答案进行。

.EXAMPLE
  ./bench-run.ps1 -Model qwen3-coder:30b
  ./bench-run.ps1 -Model qwen3-coder:30b -Only 3-A,3-B
  ./bench-run.ps1 -Model qwen3:14b -NoThink
  ./bench-run.ps1 -Model qwen3-coder:30b -DryRun
#>
param(
    [Parameter(Mandatory = $true)][string]$Model,
    [string]$OutDir = "model-bench-results",
    [string]$OllamaUrl = "http://127.0.0.1:11434",
    [switch]$DryRun,
    [switch]$NoThink,
    [string[]]$Only
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$srcRoot  = Join-Path $repoRoot "app/src/main/java/com/example/calm"

$safe = $Model -replace '[:/]', '_'
$dir  = Join-Path $OutDir $safe
if (-not $DryRun) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }

$suitePath = Join-Path $repoRoot "scripts/bench-suite.json"
$suite = Get-Content $suitePath -Raw -Encoding UTF8 | ConvertFrom-Json
if ($Only) {
    # -File 方式传参时，"-Only 3-A,3-B" 会被当成单个字符串 "3-A,3-B"（不是数组），
    # 直接 -contains 匹配不上，会静默跑 0 题。这里统一拆开兼容两种写法。
    $onlyIds = @()
    foreach ($o in $Only) { $onlyIds += ($o -split ',' | ForEach-Object { $_.Trim() }) }
    $onlyIds = $onlyIds | Where-Object { $_ }
    $suite = $suite | Where-Object { $onlyIds -contains $_.id }
    if (-not $suite) {
        Write-Host "错误：-Only 未匹配到任何题目。可用 id：$((Get-Content $suitePath -Raw -Encoding UTF8 | ConvertFrom-Json).id -join ', ')" -ForegroundColor Red
        exit 1
    }
}

$snippetPath = Join-Path $repoRoot "scripts/bench-snippet.kt"
$snippet = if (Test-Path $snippetPath) { Get-Content $snippetPath -Raw -Encoding UTF8 } else { "" }

function Get-SourceText([string]$code) {
    if ([string]::IsNullOrWhiteSpace($code)) { return "" }
    if ($code -eq "snippet:suggest") { return $snippet }
    if ($code -eq "snippet:parseepub") {
        $ep = Join-Path $repoRoot "scripts/bench-snippet-parseepub.kt"
        if (Test-Path $ep) { return [System.IO.File]::ReadAllText($ep, [System.Text.Encoding]::UTF8) }
        return ""
    }
    $p = Join-Path $srcRoot $code
    if (-not (Test-Path $p)) { throw "找不到源码: $p" }
    [System.IO.File]::ReadAllText($p, [System.Text.Encoding]::UTF8)
}

function Invoke-Ollama([string]$Prompt, [int]$NumPredict) {
    $payload = @{
        model   = $Model
        prompt  = $Prompt
        stream  = $false
        options = @{ temperature = 0.05; num_ctx = 16384; num_predict = $NumPredict }
    }
    # 思考型模型（qwen3 系列）必须显式关闭思考：
    # 默认开启时 num_predict 会被思考过程吃光，实测 12 题里 4 题返回 0 字符。
    # 注意 /no_think prompt 后缀在本机 Ollama 0.40.19 上无效，只能走 API 参数。
    if ($NoThink) { $payload.think = $false }
    $json = $payload | ConvertTo-Json -Depth 6 -Compress
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $resp = Invoke-RestMethod -Uri "$OllamaUrl/api/generate" -Method Post `
            -Body ([System.Text.Encoding]::UTF8.GetBytes($json)) `
            -ContentType "application/json; charset=utf-8" -TimeoutSec 3600
        $sw.Stop()
        [pscustomobject]@{ Ok=$true; Text=$resp.response; Err=$null; Sec=[math]::Round($sw.Elapsed.TotalSeconds,1) }
    } catch {
        $sw.Stop()
        [pscustomobject]@{ Ok=$false; Text=""; Err=$_.Exception.Message; Sec=[math]::Round($sw.Elapsed.TotalSeconds,1) }
    }
}

Write-Host "===== 模型：$Model =====" -ForegroundColor Cyan
Write-Host "题目数：$($suite.Count)" -ForegroundColor DarkGray

$rows = @()
foreach ($t in $suite) {
    Write-Host ("[{0}] {1}" -f $t.id, $t.name) -ForegroundColor Yellow

    $codeText = Get-SourceText $t.code
    $fullPrompt = if ($codeText) { $t.prompt + "`n`n" + $codeText } else { $t.prompt }

    if ($DryRun) {
        Write-Host ("   prompt {0} 字符（代码 {1} 字符）" -f $fullPrompt.Length, $codeText.Length) -ForegroundColor DarkGray
        continue
    }

    $r = Invoke-Ollama $fullPrompt $t.n
    $outFile = Join-Path $dir ("{0}.md" -f $t.id)
    if ($r.Ok) {
        $r.Text | Out-File -Encoding utf8 $outFile
        Write-Host ("   OK  {0}s / {1} 字符" -f $r.Sec, $r.Text.Length) -ForegroundColor Green
    } else {
        ("调用失败: " + $r.Err) | Out-File -Encoding utf8 $outFile
        Write-Host ("   FAIL {0}" -f $r.Err) -ForegroundColor Red
    }
    $rows += [pscustomobject]@{ id=$t.id; name=$t.name; ok=$r.Ok; sec=$r.Sec; chars=$r.Text.Length }
}

if (-not $DryRun) {
    $rows | Format-Table -AutoSize | Out-String | Write-Host
    $rows | ConvertTo-Json | Out-File -Encoding utf8 (Join-Path $dir "_summary.json")
    Write-Host "结果目录: $dir" -ForegroundColor Cyan
}
