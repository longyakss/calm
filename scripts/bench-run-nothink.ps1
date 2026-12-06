param([string]$Model, [string[]]$Only)
$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\LY\Documents\Zcode\4. Calm\calm"
$srcRoot  = Join-Path $repoRoot "app/src/main/java/com/example/calm"
$safe = $Model -replace '[:/]', '_'
$dir  = Join-Path $repoRoot "model-bench-results/$safe"
New-Item -ItemType Directory -Path $dir -Force | Out-Null

$suite = Get-Content (Join-Path $repoRoot "scripts/bench-suite.json") -Raw -Encoding UTF8 | ConvertFrom-Json
if ($Only) { $suite = $suite | Where-Object { $Only -contains $_.id } }

function Get-SourceText([string]$code) {
    if ([string]::IsNullOrWhiteSpace($code)) { return "" }
    if ($code -eq "snippet:suggest") { return (Get-Content (Join-Path $repoRoot "scripts/bench-snippet.kt") -Raw -Encoding UTF8) }
    if ($code -eq "snippet:parseepub") { return [System.IO.File]::ReadAllText((Join-Path $repoRoot "scripts/bench-snippet-parseepub.kt"), [System.Text.Encoding]::UTF8) }
    return [System.IO.File]::ReadAllText((Join-Path $srcRoot $code), [System.Text.Encoding]::UTF8)
}

foreach ($t in $suite) {
    Write-Host ("[{0}] {1}" -f $t.id, $t.name) -ForegroundColor Yellow
    $codeText = Get-SourceText $t.code
    $fullPrompt = if ($codeText) { $t.prompt + "`n`n" + $codeText } else { $t.prompt }
    $payload = @{
        model   = $Model
        prompt  = $fullPrompt
        stream  = $false
        think   = $false
        options = @{ temperature = 0.05; num_ctx = 16384; num_predict = $t.n }
    } | ConvertTo-Json -Depth 6 -Compress
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    try {
        $resp = Invoke-RestMethod -Uri "http://127.0.0.1:11434/api/generate" -Method Post `
            -Body ([System.Text.Encoding]::UTF8.GetBytes($payload)) `
            -ContentType "application/json; charset=utf-8" -TimeoutSec 3600
        $sw.Stop()
        $resp.response | Out-File -Encoding utf8 (Join-Path $dir ("{0}.md" -f $t.id))
        Write-Host ("   OK {0}s / {1} chars" -f [math]::Round($sw.Elapsed.TotalSeconds,1), $resp.response.Length) -ForegroundColor Green
    } catch {
        $sw.Stop()
        Write-Host ("   FAIL {0}" -f $_.Exception.Message) -ForegroundColor Red
    }
}