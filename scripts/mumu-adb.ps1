# MuMu 模拟器自动发现与连接
#
# 背景（2026-12-06 实测）：
#   - 文档写 MuMu 在 127.0.0.1:16384，instance-1 在 16416
#   - 但实际启动哪个端口是不确定的：本次实例监听 16416，而 .nemu 配置文件里写的仍是 16384
#   - 结论：不要读配置文件，也不要相信固定端口，从「实际监听端口」反查
#
# 发现策略（按可靠性排序，命中即返回）：
#   1) MuMu 虚拟机进程（MuMuVMMHeadless 等）实际 LISTEN 的本地端口 → 逐个试 adb connect
#   2) 扫描 16384-16500 端口段（MuMu 多开实例惯例区间）
#   3) 已连接的 adb 设备里找机型匹配 MuMu 特征
#
# 用法：
#   .\mumu-adb.ps1                    # 自动发现并连接，打印设备序列号
#   .\mumu-adb.ps1 -Quiet             # 只返回序列号（供其他脚本调用）
#   .\mumu-adb.ps1 -Disconnect        # 断开所有模拟器连接
#   .\mumu-adb.ps1 -List              # 只列出候选端口，不连接

[CmdletBinding()]
param(
    [switch]$Quiet,
    [switch]$Disconnect,
    [switch]$List,
    [int[]]$PortCandidates = @(),
    [int]$PortRangeStart = 16384,
    [int]$PortRangeEnd = 16500
)

$ErrorActionPreference = 'Stop'

$Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path $Adb)) {
    Write-Error "找不到 adb: $Adb"
    exit 1
}

function Write-Info([string]$msg) { if (-not $Quiet) { Write-Host $msg } }

# ---------- 断开模式 ----------
if ($Disconnect) {
    $devices = & $Adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match '^(\S+)' } |
        ForEach-Object { ($_ -split '\s+')[0] } | Where-Object { $_ -match '^(127\.0\.0\.1|localhost):' }
    foreach ($d in $devices) {
        & $Adb disconnect $d 2>$null | Out-Null
        Write-Info "已断开 $d"
    }
    if (-not $devices) { Write-Info "没有已连接的模拟器" }
    exit 0
}

# ---------- 候选端口收集 ----------
$candidates = [System.Collections.Generic.List[int]]::new()

# 1) MuMu 虚拟机进程监听端口（最可靠）
$mumuProcNames = @('MuMuVMMHeadless', 'MuMuNxDevice', 'MuMuNxMain', 'NemuHeadless', 'MuMuPlayer')
$mumuPids = @(Get-Process -ErrorAction SilentlyContinue |
    Where-Object { $mumuProcNames -contains $_.ProcessName } |
    Select-Object -ExpandProperty Id)

if ($mumuPids.Count -gt 0) {
    # MuMu 的 adb 转发端口只绑在 127.0.0.1 上，这是重要特征
    $listeners = @(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $mumuPids -contains $_.OwningProcess -and $_.LocalAddress -in @('127.0.0.1', '0.0.0.0', '::') })

    foreach ($l in $listeners) {
        # 只保留高位端口（排除 12530 这类内部服务），并按 adb 常见区间过滤
        if ($l.LocalPort -ge 5555 -and $l.LocalPort -le 17000) {
            if (-not $candidates.Contains([int]$l.LocalPort)) { $candidates.Add([int]$l.LocalPort) }
        }
    }
    Write-Info "MuMu 进程监听的高位端口: $($candidates -join ', ')"
} else {
    Write-Info "未发现 MuMu 相关进程（模拟器可能没启动）"
}

# 2) 端口段扫描（MuMu 多开惯例区间）
for ($p = $PortRangeStart; $p -le $PortRangeEnd; $p++) {
    if (-not $candidates.Contains($p)) { $candidates.Add($p) }
}

# 3) 显式指定的端口优先
if ($PortCandidates.Count -gt 0) {
    $preferred = [System.Collections.Generic.List[int]]::new()
    foreach ($p in $PortCandidates) { if (-not $preferred.Contains($p)) { $preferred.Add($p) } }
    foreach ($p in $candidates) { if (-not $preferred.Contains($p)) { $preferred.Add($p) } }
    $candidates = $preferred
}

if ($List) {
    Write-Info "候选端口: $($candidates -join ', ')"
    exit 0
}

# ---------- 逐个尝试连接 ----------
# 先清理失效连接，避免 adb 里堆积 offline 设备
& $Adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match 'offline' } | ForEach-Object {
    $serial = ($_ -split '\s+')[0]
    & $Adb disconnect $serial 2>$null | Out-Null
}

$connected = $null
foreach ($port in $candidates) {
    $target = "127.0.0.1:$port"
    $out = & $Adb connect $target 2>&1 | Out-String
    if ($out -notmatch 'connected to') { continue }

    # connect 成功不代表设备可用（可能是别的东西占着端口），确认 state=device
    Start-Sleep -Milliseconds 250
    $state = (& $Adb -s $target get-state 2>&1 | Out-String).Trim()
    if ($state -eq 'device') {
        $connected = $target
        Write-Info "已连接: $target"
        break
    } else {
        & $Adb disconnect $target 2>$null | Out-Null
    }
}

if (-not $connected) {
    Write-Error "未找到可用的 MuMu 模拟器。请确认模拟器已启动；" +
        "若监听端口不在 $PortRangeStart-$PortRangeEnd，用 -PortCandidates <端口> 指定。"
    exit 1
}

# 输出序列号（-Quiet 时只有这一行，方便 other 脚本 $dev = & .\mumu-adb.ps1 -Quiet）
if ($Quiet) {
    Write-Output $connected
} else {
    $model = (& $Adb -s $connected shell getprop ro.product.model 2>$null | Out-String).Trim()
    $sdk = (& $Adb -s $connected shell getprop ro.build.version.sdk 2>$null | Out-String).Trim()
    Write-Info "机型: $model (API $sdk)"
    Write-Output $connected
}
