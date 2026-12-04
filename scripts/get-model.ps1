# 通用 Ollama 模型下载器（aria2 + SHA256 校验 + 自动重试）
# 用法: .\get-model.ps1 -Name "phi4:14b" -Dir "C:\AI\zibiancheng\phi4-14b"

param(
    [Parameter(Mandatory=$true)][string]$Name,
    [Parameter(Mandatory=$true)][string]$Dir,
    [int]$Threads = 8,
    [int]$MaxRetries = 3
)

$ErrorActionPreference = 'Continue'
$aria2 = 'C:\Users\LY\Tools\aria2\aria2c.exe'
$registry = 'https://registry.ollama.ai/v2/library'

$parts = $Name -split ':'
$lib = $parts[0]
$tag = if ($parts.Count -gt 1) { $parts[1] } else { 'latest' }

$blobsDir = Join-Path $Dir 'blobs'
$maniDir = Join-Path $Dir "manifests-v2\ollama.com\library\$lib"
New-Item -ItemType Directory -Path $blobsDir -Force | Out-Null
New-Item -ItemType Directory -Path $maniDir -Force | Out-Null

$logFile = Join-Path $Dir 'download.log'
function Log($m) {
    $line = "$(Get-Date -Format 'HH:mm:ss') $m"
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    Write-Host "[$Name] $m"
}

Log "==== 开始下载 $Name ===="

# 1. 拿 manifest
try {
    $manifest = Invoke-RestMethod -Uri "$registry/$lib/manifests/$tag" -TimeoutSec 60
    Log "manifest 获取成功，$($manifest.layers.Count) 个 layer"
} catch {
    Log "✗ manifest 获取失败: $($_.Exception.Message)"
    exit 1
}

# 2. 组装所有需要下载的 blob
$allBlobs = @()
foreach ($l in $manifest.layers) {
    $allBlobs += @{ Digest = $l.digest; Size = $l.size; Type = $l.mediaType.Split('/')[-1] }
}
$allBlobs += @{ Digest = $manifest.config.digest; Size = $manifest.config.size; Type = 'config' }

# 3. 逐个下载并校验
$failed = @()
foreach ($b in $allBlobs) {
    $hash = $b.Digest -replace 'sha256:', ''
    $target = Join-Path $blobsDir "sha256-$hash"
    $sizeMB = [math]::Round($b.Size / 1MB, 1)

    if ($b.Size -eq 0) {
        Log "跳过空 layer: $($b.Type)"
        continue
    }

    # 已存在且正确则跳过
    if (Test-Path -LiteralPath $target) {
        $actualSize = (Get-Item -LiteralPath $target).Length
        if ($actualSize -eq $b.Size) {
            Log "计算 $($b.Type) 校验..."
            $actualHash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLower()
            if ($actualHash -eq $hash) {
                Log "✓ $($b.Type) 已存在且校验通过"
                continue
            }
            Log "✗ $($b.Type) 校验失败，重新下载"
            Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
        } else {
            Log "✗ $($b.Type) 大小不符（$actualSize ≠ $($b.Size)），重新下载"
            Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
        }
    }

    # 下载
    $success = $false
    for ($attempt = 1; $attempt -le $MaxRetries; $attempt++) {
        Log "下载 $($b.Type) ($sizeMB MB) 尝试 $attempt/$MaxRetries"
        $url = "$registry/$lib/blobs/$($b.Digest)"

        & $aria2 "-x$Threads" "-s$Threads" '-k1M' '--continue=true' '--allow-overwrite=true' `
            '--auto-file-renaming=false' '--max-tries=3' '--retry-wait=5' `
            '-d' $blobsDir '-o' "sha256-$hash" $url `
            '--console-log-level=warn' '--summary-interval=30' 2>&1 | Out-Null

        if (-not (Test-Path -LiteralPath $target)) {
            Log "  ✗ 未产生文件"
            continue
        }

        $actualSize = (Get-Item -LiteralPath $target).Length
        if ($actualSize -ne $b.Size) {
            Log "  ✗ 大小不符: $actualSize ≠ $($b.Size)"
            Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
            continue
        }

        Log "  计算 SHA256..."
        $actualHash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLower()
        if ($actualHash -ne $hash) {
            Log "  ✗ 哈希不符: $($actualHash.Substring(0,16)) ≠ $($hash.Substring(0,16))"
            Remove-Item -LiteralPath $target -Force -ErrorAction SilentlyContinue
            continue
        }

        Log "  ✓ 校验通过"
        $success = $true
        break
    }

    if (-not $success) {
        $failed += $b.Type
    }
}

if ($failed.Count -gt 0) {
    Log "✗✗ 以下文件下载失败: $($failed -join ', ')"
    exit 1
}

# 4. 写 manifest
Log "写入 manifest..."
$layers = @()
foreach ($l in $manifest.layers) {
    $hash = $l.digest -replace 'sha256:', ''
    $target = Join-Path $blobsDir "sha256-$hash"
    $layers += [ordered]@{
        mediaType = $l.mediaType
        digest = $l.digest
        size = if (Test-Path -LiteralPath $target) { (Get-Item -LiteralPath $target).Length } else { 0 }
    }
}

$configHash = $manifest.config.digest -replace 'sha256:', ''
$configTarget = Join-Path $blobsDir "sha256-$configHash"

$obj = [ordered]@{
    schemaVersion = 2
    mediaType = 'application/vnd.docker.distribution.manifest.v2+json'
    config = [ordered]@{
        mediaType = 'application/vnd.docker.container.image.v1+json'
        digest = $manifest.config.digest
        size = if (Test-Path -LiteralPath $configTarget) { (Get-Item -LiteralPath $configTarget).Length } else { 0 }
    }
    layers = $layers
}

$json = $obj | ConvertTo-Json -Depth 8
[System.IO.File]::WriteAllText((Join-Path $maniDir $tag), $json, (New-Object System.Text.UTF8Encoding($false)))
Log "✓ manifest 已写入"

# 5. 写启动脚本
$batName = "start-$($lib -replace '[^a-zA-Z0-9]','-').bat"
$batPath = Join-Path $Dir $batName
$batContent = @"
@echo off
set OLLAMA_MODELS=$Dir
set OLLAMA_CONTEXT_LENGTH=16384
set OLLAMA_FLASH_ATTENTION=0
set OLLAMA_KEEP_ALIVE=2h
"C:\AI\zibiancheng\app\ollama.exe" serve
"@
$batContent | Out-File -FilePath $batPath -Encoding ascii
Log "✓ 启动脚本: $batPath"
Log "==== 完成 ===="
