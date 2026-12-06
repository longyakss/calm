# 把模型生成的测试代码真正编译并运行
#
# 为什么需要这个：
#   v1-v3 的「写测试」分数全靠人眼评审（v3 给 30b 打了 18/18 满分），
#   但从未编译过。人眼分不出「看起来对」和「真的能跑」。
#   这个脚本把评审换成机器判定：编译失败、断言失败都算不通过。
#
# 用法：
#   ./bench-verify-tests.ps1 -Model qwen3-coder:30b                  # 跑 v2 的 2-A/2-B/2-C
#   ./bench-verify-tests.ps1 -Model qwen3-coder:30b -SourceDir model-bench-results-v2
#
# 做法：
#   1. 从 model-bench-results*/<模型>/2-X.md 里抽出 Kotlin 代码
#   2. 类名改成唯一（避免与仓库里已有的 FormattersTest 等同名类冲突）
#   3. 写进 app/src/test/java/_modelgen/ 下
#   4. gradlew --tests 只跑这一个类
#   5. 无论如何都删掉临时文件

param(
    [Parameter(Mandatory = $true)][string]$Model,
    [string]$SourceDir = "model-bench-results-v2",
    [string[]]$Only,
    [string]$JsonOut = ""
)

$ErrorActionPreference = "Stop"
$repoRoot = "C:\Users\LY\Documents\Zcode\4. Calm\calm"
Set-Location $repoRoot

$safe = $Model -replace '[:/]', '_'
$srcDir = Join-Path $repoRoot "$SourceDir/$safe"
if (-not (Test-Path $srcDir)) { Write-Host "找不到结果目录: $srcDir" -ForegroundColor Red; exit 1 }

$tasks = if ($Only) { $Only } else { @('2-A', '2-B', '2-C') }
$tmpDir = Join-Path $repoRoot "app/src/test/java/_modelgen"
New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null

function Get-KotlinCode([string]$text) {
    # 优先取带 kotlin 标记的代码块
    $m = [regex]::Match($text, '(?s)```(?:kotlin|kt)\s*\n(.*?)```')
    if ($m.Success) { return $m.Groups[1].Value.Trim() }
    # 其次取任意代码块
    $m = [regex]::Match($text, '(?s)```\w*\s*\n(.*?)```')
    if ($m.Success) { return $m.Groups[1].Value.Trim() }
    # 没有围栏：整段当代码（30b 就常这样直接输出裸 .kt）
    return $text.Trim()
}

function Ensure-Package([string]$code, [string]$pkg) {
    if ($code -match '(?m)^\s*package\s+[\w.]+') { return $code }
    return "package $pkg`n`n$code"
}

$results = @()
foreach ($id in $tasks) {
    $mdPath = Join-Path $srcDir "$id.md"
    if (-not (Test-Path $mdPath)) { Write-Host "[$id] 缺结果文件，跳过" -ForegroundColor DarkYellow; continue }

    Write-Host "[$id] 提取并编译…" -ForegroundColor Yellow
    $raw = [System.IO.File]::ReadAllText($mdPath, [Text.Encoding]::UTF8)
    # 去掉 BOM：PowerShell 的 Out-File -Encoding utf8 会写入 U+FEFF，
    # 留在代码开头会让 Kotlin 报一堆 "Expecting a top level declaration"
    $raw = $raw.TrimStart([char]0xFEFF)
    $code = Get-KotlinCode $raw

    # 判定包名：沿用模型写的 package；没写就按题目给默认值
    $defaultPkg = switch ($id) {
        '2-A' { 'com.example.calm.core' }
        '2-B' { 'com.example.calm.browser' }
        '2-C' { 'com.example.calm.identity' }
        default { 'com.example.calm' }
    }
    $pkg = $defaultPkg
    if ($code -match '(?m)^\s*package\s+([\w.]+)') { $pkg = $Matches[1] }
    $code = Ensure-Package $code $pkg

    # 类名唯一化：避免与仓库已有测试类冲突（30b 就起名 FormattersTest）
    $uniqueClass = "ModelGen_" + ($id -replace '[^A-Za-z0-9]', '_')
    $code = [regex]::Replace($code, '(?m)^(\s*)(?:public\s+)?class\s+\w+', "`$1class $uniqueClass", 1)

    $file = Join-Path $tmpDir "$uniqueClass.kt"
    [System.IO.File]::WriteAllText($file, $code, (New-Object Text.UTF8Encoding($false)))

    $passed = $false
    $detail = ""
    # gradlew 往 stderr 写日志时，如果 EAP=Stop 会被 PowerShell 当成异常抛出
    # （表现为「执行异常: 」空消息）。这里临时放宽。
    $prevEAP = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $out = & .\gradlew.bat ":app:testDebugUnitTest" "--tests" "*$uniqueClass*" --console=plain 2>&1 | Out-String
        $exit = $LASTEXITCODE
        if ($exit -eq 0) {
            $passed = $true
            $detail = "编译通过 + 全部断言通过"
        } else {
            # 区分「编译失败」和「断言失败」，两者都算不通过但意义不同
            # Kotlin 编译器用 "e: file:line:col ..."，javac 用 "error:"，两者都抓
            $errLines = $out -split "`n" | Select-String -Pattern '^e: |error:|Unresolved reference' | Select-Object -First 3
            if ($errLines) {
                $errs = ($errLines | ForEach-Object { $_.Line.Trim() }) -join ' | '
                $detail = "编译失败: " + ($errs -replace '\s+', ' ')
            } else {
                $fails = ($out -split "`n" | Select-String -Pattern 'FAILED|tests completed.*failed' | Select-Object -First 3) -join ' | '
                $detail = "断言失败: " + ($fails -replace '\s+', ' ').Trim()
            }
        }
    } catch {
        $detail = "执行异常: $($_.Exception.Message)"
    } finally {
        $ErrorActionPreference = $prevEAP
        Remove-Item $file -Force -ErrorAction SilentlyContinue
    }

    $mark = if ($passed) { 'PASS' } else { 'FAIL' }
    $color = if ($passed) { 'Green' } else { 'Red' }
    Write-Host ("   $mark  $detail") -ForegroundColor $color
    $results += [pscustomobject]@{ id = $id; passed = $passed; detail = $detail }
}

# 清空临时目录
Remove-Item $tmpDir -Recurse -Force -ErrorAction SilentlyContinue

Write-Host ""
$results | Format-Table -AutoSize | Out-String | Write-Host
$n = $results.Count
$p = @($results | Where-Object { $_.passed }).Count
Write-Host ("可执行测试通过率: {0}/{1}" -f $p, $n) -ForegroundColor Cyan

if ($JsonOut) {
    $results | ConvertTo-Json | Out-File -Encoding utf8 $JsonOut
}
