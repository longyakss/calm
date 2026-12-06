#requires -Version 5.1
<#
.SYNOPSIS
    判断当前是否处于 DeepSeek 高峰时段（全额）或空闲时段（半价）。

.DESCRIPTION
    官方规则（见 OPERATING_RULES.md §零）：
      高峰 = 工作日（周一~周五，不含中国法定节假日）9:00-12:00 与 14:00-18:00
      空闲 = 其余全部时段（12:00-14:00、18:00-次日 9:00、周末、法定节假日全天），价格为高峰的一半

    判定顺序（刻意如此，不要调换）：
      1. 先查法定节假日 —— 节假日优先级最高，即使是周一到周五也全天空闲
      2. 再查调休上班日 —— 见下方「调休口径」
      3. 再看是否在 9-12 / 14-18 窗口内
      4. 最后才看周几

.PARAMETER At
    模拟某个时刻，用于验证与回放。默认当前时间。
    例：-At '2026-10-01 10:00'

.PARAMETER Json
    输出单行 JSON，供脚本/AI 解析。字段见下方 $result。

.PARAMETER Quiet
    静默模式，只靠退出码传达状态：0=空闲(半价)  2=高峰(全额)  1=出错。

.PARAMETER MakeupAsIdle
    把调休上班日按空闲处理。默认不传 = 调休上班日按**高峰**（见下方「调休口径」说明）。

.PARAMETER SelfTest
    跑内置断言（覆盖周末/节假日/调休/边界四种情形），用于改动后回归。

.EXAMPLE
    .\check-peak.ps1
    .\check-peak.ps1 -Json
    .\check-peak.ps1 -Quiet; if ($LASTEXITCODE -eq 2) { '现在很贵' }
    .\check-peak.ps1 -At '2026-02-14 10:00'    # 春节假期后的调休上班日（周六）
    .\check-peak.ps1 -SelfTest

.NOTES
    「下次切换」用「逐分钟向前扫描状态翻转」实现，而不是手写 if-else 推算边界。
    旧版用 if-else 堆叠，在周末与节假日会给出错误提示（周日 12:42 报「14:00 切换」，
    实际周日全天空闲、真正的切换点是周一 09:00）。扫描法没有这个盲区，代价是
    最多 8 天 × 1440 分钟的循环，实测可接受。

    调休口径（重要）：本脚本默认把「调休上班日」当作**高峰**，这是刻意选的不对称方向。
      若 DeepSeek 实际按日历周一到周五收费 → 调休周六其实半价，我们多提醒一次（只损失等待）
      若 DeepSeek 按「工作日」收费 → 调休周六全额，我们没漏报（不损失钱）
    两个方向的代价不对等，所以默认偏保守。若确认官方按日历周一到周五收费，
    加 -MakeupAsIdle 即可纠正。
#>
param(
    [datetime]$At = (Get-Date),
    [switch]$Json,
    [switch]$Quiet,
    [switch]$MakeupAsIdle,
    [switch]$SelfTest
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# ============================================================================
# 一、中国法定节假日数据（需要每年维护）
#
# 每年 11 月前后国务院办公布次年安排，届时把新的一年加进下面两张表即可。
# 数据缺年时脚本不会静默猜 —— 会明确警告「该年数据未收录」并说明误判方向。
#
# 来源：
#   2026 —— 国办发明电〔2025〕7号，2025-11-04 发布
#   2027 —— 国办发明电〔2026〕10号，2026-11-05 发布
# ============================================================================

$HolidayRanges = @{
    # 元旦 1/1-1/3；春节 2/15-2/23；清明 4/4-4/6；劳动节 5/1-5/5
    # 端午 6/19-6/21；中秋 9/25-9/27；国庆 10/1-10/7
    2026 = @(
        @('2026-01-01', '2026-01-03'),
        @('2026-02-15', '2026-02-23'),
        @('2026-04-04', '2026-04-06'),
        @('2026-05-01', '2026-05-05'),
        @('2026-06-19', '2026-06-21'),
        @('2026-09-25', '2026-09-27'),
        @('2026-10-01', '2026-10-07')
    )
    # 元旦 1/1-1/3；春节 2/5-2/13；清明 4/3-4/5；劳动节 5/1-5/5
    # 端午 6/9（1天）；中秋 9/15（1天）；国庆 10/1-10/7
    2027 = @(
        @('2027-01-01', '2027-01-03'),
        @('2027-02-05', '2027-02-13'),
        @('2027-04-03', '2027-04-05'),
        @('2027-05-01', '2027-05-05'),
        @('2027-06-09', '2027-06-09'),
        @('2027-09-15', '2027-09-15'),
        @('2027-10-01', '2027-10-07')
    )
}

# 调休上班日：本来是周六/周日，但国务院安排上班的日子。
# 2026：1/4(日)、2/14(六)、2/28(六)、5/9(六)、9/20(日)、10/10(六)
# 2027：1/31(日)、2/14(日)、5/8(六)、9/26(日)、10/9(六)
$MakeupWorkdays = @{
    2026 = @('2026-01-04', '2026-02-14', '2026-02-28', '2026-05-09', '2026-09-20', '2026-10-10')
    2027 = @('2027-01-31', '2027-02-14', '2027-05-08', '2027-09-26', '2027-10-09')
}

# ---- 展开成哈希集合（O(1) 查表，避免每次比较都遍历区间）----
$script:HolidaySet = New-Object 'System.Collections.Generic.HashSet[string]'
$script:MakeupSet = New-Object 'System.Collections.Generic.HashSet[string]'
$script:KnownYears = New-Object 'System.Collections.Generic.HashSet[int]'

foreach ($year in $HolidayRanges.Keys) {
    [void]$script:KnownYears.Add([int]$year)
    foreach ($range in $HolidayRanges[$year]) {
        $start = [datetime]::ParseExact($range[0], 'yyyy-MM-dd', $null)
        $end = [datetime]::ParseExact($range[1], 'yyyy-MM-dd', $null)
        for ($d = $start; $d -le $end; $d = $d.AddDays(1)) {
            [void]$script:HolidaySet.Add($d.ToString('yyyy-MM-dd'))
        }
    }
}
foreach ($year in $MakeupWorkdays.Keys) {
    foreach ($day in $MakeupWorkdays[$year]) {
        [void]$script:MakeupSet.Add($day)
    }
}

$script:MakeupCountsAsPeak = -not $MakeupAsIdle.IsPresent

# ============================================================================
# 二、核心判定
# ============================================================================

function Test-PeakTime {
    <# 判断某个时刻是否高峰。返回 $true=高峰(全额) / $false=空闲(半价)。 #>
    param([Parameter(Mandatory)][datetime]$When)

    $key = $When.ToString('yyyy-MM-dd')

    # 1. 法定节假日优先：周一到周五也全天空闲
    if ($script:HolidaySet.Contains($key)) { return $false }

    # 2. 不在 9-12 / 14-18 窗口内 → 一定是空闲（含 12-14 午间）
    $h = $When.Hour
    $inWindow = (($h -ge 9) -and ($h -lt 12)) -or (($h -ge 14) -and ($h -lt 18))
    if (-not $inWindow) { return $false }

    # 3. 调休上班日：默认按高峰（保守，见 .NOTES）
    if ($script:MakeupSet.Contains($key)) { return $script:MakeupCountsAsPeak }

    # 4. 最后看周几
    $dow = $When.DayOfWeek
    return ($dow -ne [System.DayOfWeek]::Saturday) -and ($dow -ne [System.DayOfWeek]::Sunday)
}

function Get-PeakReason {
    <# 给出「为什么是这个状态」的一句话理由，供展示与排错。 #>
    param([Parameter(Mandatory)][datetime]$When)

    $key = $When.ToString('yyyy-MM-dd')
    $h = $When.Hour
    $inWindow = (($h -ge 9) -and ($h -lt 12)) -or (($h -ge 14) -and ($h -lt 18))

    if ($script:HolidaySet.Contains($key)) { return '法定节假日' }
    if ($script:MakeupSet.Contains($key) -and $inWindow) {
        if ($script:MakeupCountsAsPeak) { return '调休上班日（默认按高峰）' } else { return '调休上班日（按空闲处理）' }
    }
    if ($When.DayOfWeek -eq [System.DayOfWeek]::Saturday -or $When.DayOfWeek -eq [System.DayOfWeek]::Sunday) { return '周末' }
    if ($inWindow) { return '工作日高峰时段' }
    if ($h -ge 12 -and $h -lt 14) { return '午间空闲（12:00-14:00）' }
    if ($h -lt 9) { return '凌晨空闲（00:00-09:00）' }
    return '夜间空闲（18:00-次日 09:00）'
}

function Get-NextChange {
    <#
        找出下一个「价格状态翻转」的时刻。
        实现：把当前时刻截断到分钟，逐分钟往前扫描，第一次状态不同即为切换点。
        扫描法比手写 if-else 推算可靠 —— 周末/节假日/跨天都不会算错。
    #>
    param([Parameter(Mandatory)][datetime]$From)

    $current = Test-PeakTime -When $From
    $cursor = $From.Date.AddHours($From.Hour).AddMinutes($From.Minute)
    $limit = 8 * 24 * 60   # 最长扫 8 天，足够跨过任何假期

    for ($i = 1; $i -le $limit; $i++) {
        $probe = $cursor.AddMinutes($i)
        if ((Test-PeakTime -When $probe) -ne $current) { return $probe }
    }
    return $null
}

function Format-Span {
    <# 把 TimeSpan 写成「1 小时 19 分」这样的人话。 #>
    param([Parameter(Mandatory)][TimeSpan]$Span)

    if ($Span.TotalMinutes -lt 1) { return '不到 1 分钟' }
    $totalMinutes = [int][math]::Floor($Span.TotalMinutes)
    $days = [int][math]::Floor($totalMinutes / 1440)
    $hours = [int][math]::Floor(($totalMinutes % 1440) / 60)
    $minutes = $totalMinutes % 60

    $parts = @()
    if ($days -gt 0) { $parts += "$days 天" }
    if ($hours -gt 0) { $parts += "$hours 小时" }
    if ($minutes -gt 0 -or $parts.Count -eq 0) { $parts += "$minutes 分" }
    return ($parts -join ' ')
}

function Get-WeekdayLabel {
    param([Parameter(Mandatory)][System.DayOfWeek]$DayOfWeek)
    switch ($DayOfWeek) {
        ([System.DayOfWeek]::Monday) { return '周一' }
        ([System.DayOfWeek]::Tuesday) { return '周二' }
        ([System.DayOfWeek]::Wednesday) { return '周三' }
        ([System.DayOfWeek]::Thursday) { return '周四' }
        ([System.DayOfWeek]::Friday) { return '周五' }
        ([System.DayOfWeek]::Saturday) { return '周六' }
        ([System.DayOfWeek]::Sunday) { return '周日' }
    }
    return '?'
}

# ============================================================================
# 三、自检（改动本脚本后务必跑一次）
# ============================================================================

if ($SelfTest) {
    # 用例格式：时刻, 期望状态(peak/idle), 期望切换时刻（空 = 不校验）
    $cases = @(
        @('2026-12-06 12:41', 'idle', '2026-12-07 09:00'),   # 周日中午 → 周一 09:00（旧版错报 14:00）
        @('2026-12-06 20:00', 'idle', '2026-12-07 09:00'),   # 周日晚 → 周一 09:00
        @('2026-12-07 08:30', 'idle', '2026-12-07 09:00'),   # 周一早 → 09:00 进高峰
        @('2026-12-07 09:30', 'peak', '2026-12-07 12:00'),   # 周一上午高峰 → 12:00
        @('2026-12-07 12:00', 'idle', '2026-12-07 14:00'),   # 边界：12:00 整已空闲
        @('2026-12-07 12:30', 'idle', '2026-12-07 14:00'),   # 午间空闲
        @('2026-12-07 14:30', 'peak', '2026-12-07 18:00'),   # 下午高峰
        @('2026-12-07 18:30', 'idle', '2026-12-08 09:00'),   # 周一晚 → 周二 09:00
        @('2026-12-11 18:30', 'idle', '2026-12-14 09:00'),   # 周五晚 → 下周一 09:00（跨周末）
        @('2026-10-01 10:00', 'idle', '2026-10-08 09:00'),   # 国庆（周四）全天空闲 → 长假后首个工作日
        @('2026-09-25 10:00', 'idle', '2026-09-28 09:00'),   # 中秋（周五）→ 9/28 周一
        @('2026-02-14 10:00', 'peak', '2026-02-14 12:00'),   # 春节调休上班（周六）→ 默认按高峰
        @('2026-04-04 10:00', 'idle', '2026-04-07 09:00'),   # 清明（周六，节假日压过周末）
        @('2027-01-01 10:00', 'idle', '2027-01-04 09:00')    # 2027 元旦（周五）
    )

    $failed = 0
    foreach ($case in $cases) {
        $when = [datetime]::ParseExact($case[0], 'yyyy-MM-dd HH:mm', $null)
        $expectState = $case[1]
        $expectNext = $case[2]

        $actualPeak = Test-PeakTime -When $when
        $actualState = if ($actualPeak) { 'peak' } else { 'idle' }
        $next = Get-NextChange -From $when
        $actualNext = if ($null -eq $next) { '(无)' } else { $next.ToString('yyyy-MM-dd HH:mm') }

        $stateOk = $actualState -eq $expectState
        $nextOk = $actualNext -eq $expectNext
        if ($stateOk -and $nextOk) {
            Write-Host ("  [OK]   {0}  {1,-4}  下次 {2}" -f $case[0], $actualState, $actualNext) -ForegroundColor Green
        }
        else {
            $failed++
            Write-Host ("  [FAIL] {0}  期望 {1}/{2}  实际 {3}/{4}" -f $case[0], $expectState, $expectNext, $actualState, $actualNext) -ForegroundColor Red
        }
    }

    Write-Host ''
    if ($failed -eq 0) {
        Write-Host ("  全部 {0} 个用例通过" -f $cases.Count) -ForegroundColor Green
        exit 0
    }
    Write-Host ("  {0} / {1} 个用例失败" -f $failed, $cases.Count) -ForegroundColor Red
    exit 1
}

# ============================================================================
# 四、正式输出
# ============================================================================

$isPeak = Test-PeakTime -When $At
$reason = Get-PeakReason -When $At
$next = Get-NextChange -From $At
$nextPeak = if ($null -ne $next) { Test-PeakTime -When $next } else { $null }
$span = if ($null -ne $next) { $next - $At } else { [TimeSpan]::Zero }

# 数据完整性检查：当前年或下次切换所在年未收录，必须说出来，不能静默猜
$yearWarnings = @()
foreach ($y in @($At.Year, $(if ($null -ne $next) { $next.Year } else { $At.Year }))) {
    if (-not $script:KnownYears.Contains([int]$y)) {
        $msg = "未收录 $y 年节假日/调休数据：该年的法定节假日可能被误报为高峰（无害，只会多提醒），调休上班日可能被误报为空闲（可能多付费）。"
        if ($yearWarnings -notcontains $msg) { $yearWarnings += $msg }
    }
}

$result = [ordered]@{
    time              = $At.ToString('yyyy-MM-dd HH:mm:ss')
    weekday           = Get-WeekdayLabel -DayOfWeek $At.DayOfWeek
    isPeak            = $isPeak
    state             = if ($isPeak) { 'peak' } else { 'idle' }
    price             = if ($isPeak) { 'full' } else { 'half' }
    reason            = $reason
    isHoliday         = $script:HolidaySet.Contains($At.ToString('yyyy-MM-dd'))
    isMakeupWorkday   = $script:MakeupSet.Contains($At.ToString('yyyy-MM-dd'))
    nextChangeAt      = if ($null -ne $next) { $next.ToString('yyyy-MM-dd HH:mm') } else { $null }
    nextChangeWeekday = if ($null -ne $next) { Get-WeekdayLabel -DayOfWeek $next.DayOfWeek } else { $null }
    nextIsPeak        = $nextPeak
    minutesToChange   = if ($null -ne $next) { [int][math]::Floor($span.TotalMinutes) } else { $null }
    dataWarnings      = $yearWarnings
}

if ($Json) {
    $result | ConvertTo-Json -Depth 4 -Compress
    if ($isPeak) { exit 2 } else { exit 0 }
}

if ($Quiet) {
    if ($isPeak) { exit 2 } else { exit 0 }
}

# ---- 人读输出 ----
Write-Host ''
Write-Host ("  时间：{0}  {1}" -f $At.ToString('yyyy-MM-dd HH:mm'), (Get-WeekdayLabel -DayOfWeek $At.DayOfWeek))
Write-Host '  状态：' -NoNewline
if ($isPeak) {
    Write-Host '🔴 高峰时段（全额价格）' -ForegroundColor Red
}
else {
    Write-Host '🟢 空闲时段（半价）' -ForegroundColor Green
}
Write-Host ("        原因：{0}" -f $reason) -ForegroundColor DarkGray

if ($null -ne $next) {
    $nextLabel = if ($nextPeak) { '🔴 高峰（全额）' } else { '🟢 空闲（半价）' }
    Write-Host ("  下次切换：{0} {1} → {2}" -f $next.ToString('MM-dd HH:mm'), (Get-WeekdayLabel -DayOfWeek $next.DayOfWeek), $nextLabel)
    Write-Host ("             还有 {0}" -f (Format-Span -Span $span)) -ForegroundColor DarkGray

    # 长任务跨越边界提醒（对应 OPERATING_RULES §0.2②）
    if ($span.TotalMinutes -lt 30) {
        Write-Host ("  ⚠ 距切换不到 30 分钟，长任务会跨入{0}，建议等切换后再开工。" -f $(if ($nextPeak) { '高峰' } else { '空闲' })) -ForegroundColor Yellow
    }
}

foreach ($w in $yearWarnings) {
    Write-Host ("  ⚠ {0}" -f $w) -ForegroundColor Yellow
}

Write-Host ''
if ($isPeak) {
    Write-Host '  ⚠ 现在是高峰时段。按 OPERATING_RULES §0.2① 先提醒用户，长任务建议等切换后再跑。' -ForegroundColor Yellow
}
else {
    Write-Host '  ✅ 现在是半价时段，适合跑长任务。' -ForegroundColor Green
}
Write-Host ''

# 三种输出格式统一用退出码传达状态，调用方无需解析文本：
#   0 = 空闲(半价)   2 = 高峰(全额)   1 = 出错
if ($isPeak) { exit 2 } else { exit 0 }
