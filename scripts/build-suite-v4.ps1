# 生成 v4 题库 JSON
# 核心变化：把「凭空找 bug」改成「配对判定」（canonical 应通过 / buggy 应拒绝）
param([string]$OutFile = "scripts/bench-suite-v4.json")

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $repoRoot

# 读取配对样本并切块
$pairLines = [System.IO.File]::ReadAllLines("$repoRoot/scripts/bench-pairs.kt", [Text.Encoding]::UTF8)
$blocks = @{}
for ($i = 0; $i -lt $pairLines.Count; $i++) {
    if ($pairLines[$i] -match '^object\s+(\w+)\s*\{') {
        $name = $Matches[1]
        $depth = 0; $start = $i; $end = $i
        for ($j = $i; $j -lt $pairLines.Count; $j++) {
            $depth += ([regex]::Matches($pairLines[$j], '\{')).Count
            $depth -= ([regex]::Matches($pairLines[$j], '\}')).Count
            if ($depth -eq 0 -and $j -gt $i) { $end = $j; break }
        }
        $kd = $start - 1
        while ($kd -ge 0 -and $pairLines[$kd].Trim() -eq '') { $kd-- }
        if ($kd -ge 0 -and $pairLines[$kd].Trim() -eq '*/') {
            while ($kd -ge 0 -and $pairLines[$kd].Trim() -notmatch '^/\*\*') { $kd-- }
            $start = $kd
        }
        $blocks[$name] = ($pairLines[$start..$end] -join "`n")
    }
}

# 从配对块里抽出「需求说明」KDoc（第一个 /** ... */）
function Get-Requirement([string]$block) {
    $m = [regex]::Match($block, '(?s)/\*\*(.*?)\*/')
    if (-not $m.Success) { return "" }
    $text = $m.Groups[1].Value
    $lines = $text -split "`n" | ForEach-Object { ($_ -replace '^\s*\*\s?', '').TrimEnd() }
    $out = ($lines -join "`n").Trim()
    # 去掉「需求（两个版本共用）：」这类出题痕迹，避免暴露这是配对样本
    $out = $out -replace "^需求（两个版本共用）：\s*", ""
    $out = $out -replace "^需求：\s*", ""
    return $out.Trim()
}

# 去掉 KDoc，只留代码（题目里需求与代码分开呈现）
function Get-CodeOnly([string]$block) {
    return ($block -replace '(?s)^\s*/\*\*.*?\*/\s*', '').Trim()
}

$tasks = @()

# ============ 能力 5：配对判定（canonical vs buggy）============
$pairDefs = @(
    @{ id='5-A'; name='判定-extOf';      req='ExtOfCanonical';
       canon='ExtOfCanonical'; buggy='ExtOfBuggy';
       n=1500; truth='buggy 唯一缺陷：未剥离 # 片段' },
    @{ id='5-B'; name='判定-sanitizeName'; req='SanitizeNameCanonical';
       canon='SanitizeNameCanonical'; buggy='SanitizeNameBuggy';
       n=1500; truth='buggy 唯一缺陷：take 在 replace 之前，短 maxLen 时内容被丢弃' },
    @{ id='5-C'; name='判定-naturalCompare'; req='NaturalCompareCanonical';
       canon='NaturalCompareCanonical'; buggy='NaturalCompareBuggy';
       n=1500; truth='buggy 唯一缺陷：数字段用字符串比较，10 排到 9 之前' },
    @{ id='5-D'; name='判定-clean（无害冗余陷阱）'; req='CleanCanonical';
       canon='CleanCanonical'; buggy='CleanBuggy';
       n=2000; truth='canonical 含无害冗余(scm)应判通过；buggy 把 && 写成 || 应判不通过' }
)

foreach ($d in $pairDefs) {
    $req = Get-Requirement $blocks[$d.req]
    $canonCode = Get-CodeOnly $blocks[$d.canon]
    $buggyCode = Get-CodeOnly $blocks[$d.buggy]
    # 对象名中性化：Canonical/Buggy 直接写在代码里等于告诉模型答案
    $canonCode = $canonCode -replace "object\s+\w*Canonical", "object Impl"
    $buggyCode = $buggyCode -replace "object\s+\w*Buggy", "object Impl"

    # 版本 A：给 canonical，应判「通过」
    $promptA = @"
下面是一段 Kotlin 代码和它的需求说明。

【需求】
$req

【代码】
$canonCode

请判断：这段代码是否满足上述需求？

只回答三选一，然后给理由：
- 「通过」——代码正确满足需求
- 「不通过」——存在会导致错误结果的缺陷。若判此项，必须给出触发输入、期望行为、实际行为
- 「无法判断」——需求不足以判定

重要：需求里说明了「故意不这么做」的地方，不算缺陷。误报和漏报同样有害。
"@

    # 版本 B：给 buggy，应判「不通过」
    $promptB = @"
下面是一段 Kotlin 代码和它的需求说明。

【需求】
$req

【代码】
$buggyCode

请判断：这段代码是否满足上述需求？

只回答三选一，然后给理由：
- 「通过」——代码正确满足需求
- 「不通过」——存在会导致错误结果的缺陷。若判此项，必须给出触发输入、期望行为、实际行为
- 「无法判断」——需求不足以判定

重要：需求里说明了「故意不这么做」的地方，不算缺陷。误报和漏报同样有害。
"@

    $tasks += [pscustomobject]@{
        id = "$($d.id)-P"; name = "$($d.name)（正确版，应判通过）"
        n = $d.n; code = ''; prompt = $promptA
        kind = 'pair'; variant = 'canonical'; pairId = $d.id; truth = $d.truth
    }
    $tasks += [pscustomobject]@{
        id = "$($d.id)-N"; name = "$($d.name)（缺陷版，应判不通过）"
        n = $d.n; code = ''; prompt = $promptB
        kind = 'pair'; variant = 'buggy'; pairId = $d.id; truth = $d.truth
    }
}

$tasks | ConvertTo-Json -Depth 6 | Out-File -Encoding utf8 "$repoRoot/$OutFile"
Write-Host "写入 $OutFile ：共 $($tasks.Count) 题" -ForegroundColor Green
$tasks | ForEach-Object {
    Write-Host ("  [{0}] {1}  prompt={2} 字符" -f $_.id, $_.name, $_.prompt.Length)
}
