# MuMu 模拟器自动发现与连接（v3：探测不到 → 自动拉起「装了 Calm 的实例」）
#
# 背景（2026-12-07 实测）：
#   - MuMu 有多个实例（如 0「雷索纳斯」、1「MuMu安卓设备-1」），**Calm 只装在其中一个**
#   - 旧脚本默认拉起实例 0，可能拉到没装 Calm 的实例，白等
#   - 本脚本：先探测；探测不到就拉起实例，并**校验目标实例是否装了 Calm**，
#     没装则关掉继续试下一个，直到找到装了 Calm 的
#
# 用法：
#   .\mumu-adb.ps1                    # 自动找装 Calm 的实例并连接（探测+拉起）
#   .\mumu-adb.ps1 -Quiet             # 只返回序列号
#   .\mumu-adb.ps1 -Disconnect        # 断开所有模拟器连接
#   .\mumu-adb.ps1 -List              # 只列出候选端口
#   .\mumu-adb.ps1 -VmIndex 1         # 只操作指定实例（不自动遍历）
#   .\mumu-adb.ps1 -NoAutoLaunch      # 只探测，不拉起

[CmdletBinding()]
param(
    [switch]$Quiet,
    [switch]$Disconnect,
    [switch]$List,
    [int[]]$PortCandidates = @(),
    [int]$PortRangeStart = 16384,
    [int]$PortRangeEnd = 16500,
    [bool]$AutoLaunch = $true,
    [int]$VmIndex = -1,          # -1 = 自动遍历找装了 Calm 的实例
    [string]$Package = "com.example.calm",
    [string]$MuMuCli = "C:\Game\mumu\MuMuPlayer\nx_main\mumu-cli.exe",
    [int]$LaunchTimeoutSec = 60
)

# native 命令（adb/mumu-cli）往 stderr 写内容是正常探测结果，不能被 Stop 当致命错误
$ErrorActionPreference = 'Continue'

$Adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path $Adb)) {
    Write-Error "找不到 adb: $Adb"
    exit 1
}

function Write-Info([string]$msg) { if (-not $Quiet) { Write-Host $msg } }

# 上次成功连上的「装了 Calm 的实例」索引（跨次记忆，避免每次遍历拉起所有实例）
$StateFile = Join-Path $PSScriptRoot ".mumu-calm-instance"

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

# ---------- 端口收集 ----------
function Get-MumuProcessPorts {
    $mumuProcNames = @('MuMuVMMHeadless', 'MuMuNxDevice', 'MuMuNxMain', 'NemuHeadless', 'MuMuPlayer')
    $mumuPids = @(Get-Process -ErrorAction SilentlyContinue |
        Where-Object { $mumuProcNames -contains $_.ProcessName } |
        Select-Object -ExpandProperty Id)
    if ($mumuPids.Count -eq 0) { return @() }
    return @(Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
        Where-Object {
            $mumuPids -contains $_.OwningProcess -and
            $_.LocalPort -ge 5555 -and $_.LocalPort -le 17000
        } |
        Select-Object -ExpandProperty LocalPort |
        Sort-Object -Unique)
}

function Get-CandidatePorts {
    $ports = [System.Collections.Generic.List[int]]::new()
    foreach ($p in $PortCandidates) { if (-not $ports.Contains([int]$p)) { $ports.Add([int]$p) } }
    foreach ($p in (Get-MumuProcessPorts)) { if (-not $ports.Contains([int]$p)) { $ports.Add([int]$p) } }
    return $ports
}

# ---------- 连接与服务校验 ----------
& $Adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match 'offline' } | ForEach-Object {
    $serial = ($_ -split '\s+')[0]
    & $Adb disconnect $serial 2>$null | Out-Null
}

function Connect-FirstPort([System.Collections.Generic.List[int]]$ports) {
    foreach ($port in $ports) {
        $target = "127.0.0.1:$port"
        $state = (& $Adb -s $target get-state 2>$null | Out-String).Trim()
        if ($state -eq 'device') { return $target }
        $out = (& $Adb connect $target 2>$null | Out-String)
        if ($out -notmatch 'connected to') { continue }
        Start-Sleep -Milliseconds 250
        $state = (& $Adb -s $target get-state 2>$null | Out-String).Trim()
        if ($state -eq 'device') { return $target }
        & $Adb disconnect $target 2>$null | Out-Null
    }
    return $null
}

# 校验目标设备是否装了 Calm（大包安装/未安装时 pm 会慢一点，容忍）
function Test-CalmPackage([string]$serial) {
    $pkgs = (& $Adb -s $serial shell "pm list packages" 2>$null | Out-String)
    return $pkgs -match [regex]::Escape($Package)
}

# 探测已连接设备里装了 Calm 的那个
function Find-ConnectedCalmDevice {
    $devices = & $Adb devices 2>$null | Select-Object -Skip 1 | Where-Object { $_ -match '^(\S+)\s+device' } |
        ForEach-Object { ($_ -split '\s+')[0] } | Where-Object { $_ -match '^(127\.0\.0\.1|localhost):' }
    foreach ($d in $devices) {
        if (Test-CalmPackage $d) { return $d }
    }
    return $null
}

# 列出 MuMu 实例索引
function Get-MumuInstanceIndexes {
    if (-not (Test-Path $MuMuCli)) { return @() }
    $json = (& $MuMuCli info --vmindex all 2>$null | Out-String)
    if (-not $json.Trim().StartsWith("{")) { return @() }
    $obj = $json | ConvertFrom-Json
    return @($obj.PSObject.Properties.Name | Sort-Object)
}

# 启动指定实例并等它有 adb 连接（返回 serial 或 $null）
function Launch-And-Wait([int]$idx) {
    Write-Info "拉起实例 $idx …"
    (& $MuMuCli control --vmindex $idx launch 2>$null | Out-String) | Out-Null
    $deadline = (Get-Date).AddSeconds($LaunchTimeoutSec)
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 4
        $cand = Get-CandidatePorts
        if ($cand.Count -gt 0) {
            $dev = Connect-FirstPort $cand
            if ($dev) { return $dev }
        }
    }
    return $null
}

function Stop-Instance([int]$idx) {
    (& $MuMuCli control --vmindex $idx shutdown 2>$null | Out-String) | Out-Null
}

if ($List) {
    Write-Info "MuMu 进程监听端口: $((Get-MumuProcessPorts) -join ', ')"
    Write-Info "候选端口: $((Get-CandidatePorts) -join ', ')"
    Write-Info "实例索引: $((Get-MumuInstanceIndexes) -join ', ')"
    exit 0
}

# ---------- 第一轮：探测 ----------
Write-Info "探测中…"
$connected = Find-ConnectedCalmDevice
if ($connected) {
    Write-Info "已连接（且装了 $Package）: $connected"
} else {
    # 端口没连上时，先试进程端口
    $cand = Get-CandidatePorts
    if ($cand.Count -gt 0) {
        $dev = Connect-FirstPort $cand
        if ($dev -and (Test-CalmPackage $dev)) {
            $connected = $dev
            Write-Info "已连接: $dev"
        } elseif ($dev) {
            Write-Info "已连接 $dev 但未装 $Package，继续找…"
            & $Adb disconnect $dev 2>$null | Out-Null
        }
    }
}

# ---------- 第二轮：拉起装了 Calm 的实例 ----------
if (-not $connected -and $AutoLaunch) {
    if (-not (Test-Path $MuMuCli)) {
        Write-Error "未探测到可用模拟器，且找不到 mumu-cli: $MuMuCli"
        exit 1
    }
    $indexes = if ($VmIndex -ge 0) { @($VmIndex) } else { Get-MumuInstanceIndexes }
    if ($indexes.Count -eq 0) {
        Write-Error "未能读取 MuMu 实例列表（mumu-cli info 无输出）"
        exit 1
    }
    # 优先上次成功的实例（记住哪个装了 Calm），再遍历兜底
    $lastIdx = $null
    if (Test-Path $StateFile) {
        $raw = (Get-Content $StateFile -Raw -ErrorAction SilentlyContinue)
        if ($raw -and $raw.Trim() -match '^\d+$') { $lastIdx = [int]$raw.Trim() }
    }
    if ($lastIdx -ne $null -and ($indexes -contains $lastIdx)) {
        $indexes = @($lastIdx) + @($indexes | Where-Object { $_ -ne $lastIdx })
        Write-Info "优先尝试上次装 $Package 的实例: $lastIdx"
    }
    Write-Info "按顺序尝试实例: $($indexes -join ', ')"

    foreach ($idx in $indexes) {
        $dev = Launch-And-Wait $idx
        if (-not $dev) {
            Write-Info "实例 $idx 启动超时，跳过"
            Stop-Instance $idx
            continue
        }
        if (Test-CalmPackage $dev) {
            $connected = $dev
            Write-Info "实例 $idx 已装 $Package，连接: $dev"
            try { Set-Content -Path $StateFile -Value "$idx" -Encoding ASCII -NoNewline } catch { }
            break
        }
        Write-Info "实例 $idx 未装 $Package，关闭后继续"
        & $Adb disconnect $dev 2>$null | Out-Null
        Stop-Instance $idx
    }
}

# ---------- 结果 ----------
if (-not $connected) {
    Write-Error ("未找到装了 $Package 的 MuMu 实例（已探测+尝试拉起，" +
        "超时 ${LaunchTimeoutSec}s/实例）。可手动启动目标实例后重试。")
    exit 1
}

if ($Quiet) {
    Write-Output $connected
} else {
    $model = (& $Adb -s $connected shell getprop ro.product.model 2>$null | Out-String).Trim()
    $sdk = (& $Adb -s $connected shell getprop ro.build.version.sdk 2>$null | Out-String).Trim()
    Write-Info "机型: $model (API $sdk)"
    Write-Output $connected
}
