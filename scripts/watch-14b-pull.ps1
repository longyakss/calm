# 监控 deepseek-r1:14b pull 完成并自动验证
$ErrorActionPreference = 'Continue'
$modelDir = 'C:\AI\zibiancheng\deepseek-r114b'
$resultFile = 'C:\Users\LY\Documents\Zcode\4. Calm\model-bench-results\14b-自动监控日志.txt'

function Log($m) {
    $line = "$(Get-Date -Format 'MM-dd HH:mm:ss') $m"
    Add-Content -Path $resultFile -Value $line -Encoding UTF8
    Write-Host $line
}

Log "开始监控 deepseek-r1:14b pull 进度（每 10 分钟检查一次，最多 8 小时）"

for ($i = 0; $i -lt 48; $i++) {
    Start-Sleep -Seconds 600
    # 检查是否有完整 blob（非 partial）
    $blobs = Get-ChildItem (Join-Path $modelDir 'blobs') -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'partial' -and $_.Length -gt 8GB }
    $partials = Get-ChildItem (Join-Path $modelDir 'blobs') -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match 'partial' -and $_.Length -gt 100MB }

    if ($blobs) {
        Log "检测到完整 blob，pull 可能完成，开始验证..."
        & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $PSScriptRoot 'verify-14b.ps1')
        Log "验证完成，见 model-bench-results\14b-验证结果.md"
        break
    } elseif ($partials) {
        $mb = [math]::Round($partials[0].Length/1MB)
        Log "下载中... $mb MB / 8572 MB"
    } else {
        Log "等待中（无明显下载活动）"
    }
}
Log "监控结束"
