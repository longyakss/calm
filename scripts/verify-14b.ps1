# 14B 模型自动验证脚本
# 用途：Ollama pull 完成后，自动验证模型是否可用并记录结果
# 用法：pull 完成后手动运行，或由外部调度

$base = 'C:\AI\zibiancheng\deepseek-r114b'
$logFile = 'C:\Users\LY\Documents\Zcode\4. Calm\model-bench-results\14b-验证结果.md'
$ErrorActionPreference = 'Continue'

function Write-Log($msg) {
    Write-Host $msg
    Add-Content -Path $logFile -Value $msg -Encoding UTF8
}

"" | Out-File -FilePath $logFile -Encoding UTF8
Write-Log "# deepseek-r1:14b 部署验证结果"
Write-Log ""
Write-Log "验证时间: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
Write-Log ""

# 1. 检查模型是否在列表中
Write-Log "## 1. 模型列表检查"
Get-Process ollama -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 3
$env:OLLAMA_MODELS = $base
$env:OLLAMA_CONTEXT_LENGTH = '16384'
$env:OLLAMA_FLASH_ATTENTION = '0'
$env:OLLAMA_KEEP_ALIVE = '2h'
Start-Process -FilePath 'C:\AI\zibiancheng\app\ollama.exe' -ArgumentList 'serve' -WindowStyle Hidden
Start-Sleep -Seconds 12

$models = & 'C:\AI\zibiancheng\app\ollama.exe' list 2>&1
Write-Log "```"
Write-Log ($models -join "`n")
Write-Log "```"

$hasModel = $models -match 'deepseek-r1'
Write-Log ""
Write-Log "模型存在: $hasModel"
Write-Log ""

if (-not $hasModel) {
    Write-Log "## 结论：❌ pull 未完成或失败"
    Write-Log ""
    Write-Log "请检查："
    Write-Log "- 磁盘空间是否足够（需 9GB）"
    Write-Log "- 网络是否中断"
    Write-Log "- 可重新运行: ``ollama pull deepseek-r1:14b``"
    exit 1
}

# 2. 基础推理测试
Write-Log "## 2. 基础推理测试"
$body = @{
    model = 'deepseek-r1:14b'
    prompt = '1+1等于几？只回答数字'
    stream = $false
    options = @{ num_predict = 200; temperature = 0.1 }
} | ConvertTo-Json -Depth 5

$sw = [System.Diagnostics.Stopwatch]::StartNew()
try {
    $r = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/generate' -Method Post `
        -Body ([System.Text.Encoding]::UTF8.GetBytes($body)) `
        -ContentType 'application/json' -TimeoutSec 1200
    $sw.Stop()
    Write-Log "耗时: $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
    Write-Log ""
    Write-Log "回复内容："
    Write-Log '```'
    Write-Log $r.response
    Write-Log '```'
    Write-Log ""

    # 判断是否乱码
    $resp = $r.response
    $isGarbled = $resp -match '^[A-Za-z0-9"%#&;$<>!=/\\*+-]{10,}$' -or ($resp.Length -gt 0 -and $resp -notmatch '[\u4e00-\u9fa5]|[0-9]')
    Write-Log "是否乱码: $isGarbled"
    Write-Log ""

    if ($isGarbled) {
        Write-Log "## 结论：❌ 模型可加载但输出乱码"
        Write-Log ""
        Write-Log "与之前 9 次排查结论一致——该 GGUF 与 Ollama 存在兼容问题。"
        Write-Log "即使完整 pull 也无法解决，建议放弃 14B。"
    } else {
        Write-Log "## 结论：✅ 模型可用！"
        Write-Log ""
        Write-Log "可以运行完整评测："
        Write-Log '```'
        Write-Log 'cd "C:\Users\LY\Documents\Zcode\4. Calm\calm"'
        Write-Log 'powershell -NoProfile -ExecutionPolicy Bypass -File scripts\bench-run.ps1 -Model deepseek-r1:14b -OutDir "C:\Users\LY\Documents\Zcode\4. Calm\model-bench-results"'
        Write-Log '```'
    }
} catch {
    $sw.Stop()
    Write-Log "调用失败: $($_.Exception.Message)"
    if ($_.ErrorDetails) { Write-Log $_.ErrorDetails.Message }
    Write-Log ""
    Write-Log "## 结论：❌ 模型加载失败"
}

Write-Log ""
Write-Log "---"
Write-Log "验证完成"
