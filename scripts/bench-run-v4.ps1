param(
    [Parameter(Mandatory=$true)][string]$Model,
    [string]$OutDir = "model-bench-results-v4",
    [switch]$NoThink,
    [string[]]$Only
)
$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\LY\Documents\Zcode\4. Calm\calm"
$safe = $Model -replace '[:/]', '_'
$dir = Join-Path $repoRoot "$OutDir/$safe"
New-Item -ItemType Directory -Path $dir -Force | Out-Null

$suite = Get-Content (Join-Path $repoRoot "scripts/bench-suite-v4.json") -Raw -Encoding UTF8 | ConvertFrom-Json
if ($Only) {
    $ids = @(); foreach ($o in $Only) { $ids += ($o -split ',' | ForEach-Object { $_.Trim() }) }
    $suite = $suite | Where-Object { $ids -contains $_.id }
    if (-not $suite) { Write-Host "错误：-Only 未匹配任何题" -ForegroundColor Red; exit 1 }
}

$rows = @()
foreach ($t in $suite) {
    Write-Host ("[{0}] {1}" -f $t.id, $t.name) -ForegroundColor Yellow
    $payload = @{
        model = $Model; prompt = $t.prompt; stream = $false
        options = @{ temperature = 0.05; num_ctx = 32768; num_predict = $t.n }
    }
    if ($NoThink) { $payload.think = $false }
    $json = $payload | ConvertTo-Json -Depth 6 -Compress
    $sw = [Diagnostics.Stopwatch]::StartNew()
    try {
        $r = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/generate" -Method Post `
            -Body ([Text.Encoding]::UTF8.GetBytes($json)) `
            -ContentType "application/json; charset=utf-8" -TimeoutSec 3600
        $sw.Stop()
        $r.response | Out-File -Encoding utf8 (Join-Path $dir ("{0}.md" -f $t.id))
        # 判定：取**最后一次**明确判定（模型常先误判再自我纠正，只看开头会误记）
        # 匹配「结论：通过」「最终结论：通过」「**通过**」等形态
        $matches2 = [regex]::Matches($r.response, '(?:最终结论|结论|判定)[：:\s]*\**\s*(不通过|无法判断|通过)\**|^\s*\*\*(不通过|无法判断|通过)\*\*')
        $verdict = '?'
        if ($matches2.Count -gt 0) {
            $last = $matches2[$matches2.Count - 1]
            $verdict = if ($last.Groups[1].Value) { $last.Groups[1].Value } else { $last.Groups[2].Value }
        } elseif ($r.response -match '不通过') { $verdict = '不通过' }
        elseif ($r.response -match '无法判断') { $verdict = '无法判断' }
        elseif ($r.response -match '通过') { $verdict = '通过' }
        $expect = if ($t.variant -eq 'canonical') { '通过' } else { '不通过' }
        $ok = if ($verdict -eq $expect) { 'OK' } else { 'MISS' }
        Write-Host ("   {0} {1}s verdict={2} expected={3} [{4}]" -f $ok, [math]::Round($sw.Elapsed.TotalSeconds,0), $verdict, $expect, $t.variant) -ForegroundColor $(if($ok -eq 'OK'){'Green'}else{'Red'})
        $rows += [pscustomobject]@{ id=$t.id; variant=$t.variant; verdict=$verdict; expect=$expect; ok=($ok -eq 'OK'); sec=[math]::Round($sw.Elapsed.TotalSeconds,1) }
    } catch {
        $sw.Stop()
        Write-Host ("   FAIL {0}" -f $_.Exception.Message) -ForegroundColor Red
        $rows += [pscustomobject]@{ id=$t.id; variant=$t.variant; verdict='ERR'; expect=''; ok=$false; sec=[math]::Round($sw.Elapsed.TotalSeconds,1) }
    }
}
$rows | Format-Table -AutoSize | Out-String | Write-Host
$rows | ConvertTo-Json | Out-File -Encoding utf8 (Join-Path $dir "_summary.json")
# 按配对汇总
$fnr = @($rows | Where-Object { $_.variant -eq 'canonical' -and -not $_.ok }).Count
$fpr = @($rows | Where-Object { $_.variant -eq 'buggy' -and -not $_.ok }).Count
$nC = @($rows | Where-Object { $_.variant -eq 'canonical' }).Count
$nB = @($rows | Where-Object { $_.variant -eq 'buggy' }).Count
Write-Host ""
Write-Host ("过度纠正率 FNR（正确版被误判不通过）: {0}/{1}" -f $fnr, $nC) -ForegroundColor Cyan
Write-Host ("不安全放行率 FPR（缺陷版被误判通过）: {0}/{1}" -f $fpr, $nB) -ForegroundColor Cyan