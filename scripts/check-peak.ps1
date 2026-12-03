# 判断当前是否为 DeepSeek 高峰时段
# 用法: .\check-peak.ps1
#
# 规则（官方）：
#   高峰 = 工作日(周一~周五，不含法定节假日) 9:00-12:00 与 14:00-18:00
#   其余时段 = 空闲（半价），含 12:00-14:00、18:00-次日9:00、周末、法定节假日

$now = Get-Date
$hour = $now.Hour
$dow = $now.DayOfWeek
$isWeekend = $dow -in @('Saturday', 'Sunday')

# 中国法定节假日（需人工维护，此处仅示例；维护后填入）
$holidays = @(
    # '2026-01-01', '2026-02-17', ...
)
$isHoliday = $holidays -contains $now.ToString('yyyy-MM-dd')

$inMorningPeak = ($hour -ge 9 -and $hour -lt 12)
$inAfternoonPeak = ($hour -ge 14 -and $hour -lt 18)
$isPeak = (-not $isWeekend) -and (-not $isHoliday) -and ($inMorningPeak -or $inAfternoonPeak)

# 计算距下一个时段切换的时间
function Get-NextBoundary {
    param($now, $isPeak)
    $today = $now.Date
    if ($isPeak) {
        if ($now.Hour -lt 12) { $b = $today.AddHours(12) }
        else { $b = $today.AddHours(18) }
    } else {
        if ($now.Hour -lt 9) { $b = $today.AddHours(9) }
        elseif ($now.Hour -lt 14 -and $now.Hour -ge 12) { $b = $today.AddHours(14) }
        else { $b = $today.AddDays(1).AddHours(9) }
    }
    return $b
}

Write-Host ""
Write-Host "  时间：$($now.ToString('yyyy-MM-dd HH:mm'))  $($dow)"
Write-Host "  状态：" -NoNewline
if ($isPeak) {
    Write-Host "🔴 高峰时段（全额价格）" -ForegroundColor Red
} else {
    Write-Host "🟢 空闲时段（半价）" -ForegroundColor Green
}
if ($isHoliday) { Write-Host "  （法定节假日，按空闲计）" -ForegroundColor Green }
if ($isWeekend) { Write-Host "  （周末，按空闲计）" -ForegroundColor Green }

$nb = Get-NextBoundary -now $now -isPeak $isPeak
$span = $nb - $now
Write-Host "  下次切换：$($nb.ToString('HH:mm'))（还有 $($span.Hours) 小时 $($span.Minutes) 分）"
Write-Host ""

if ($isPeak) {
    Write-Host "  ⚠ 现在是高峰时段。长任务建议等 $($nb.ToString('HH:mm')) 后再跑。" -ForegroundColor Yellow
} else {
    Write-Host "  ✅ 现在是半价时段，适合跑长任务。" -ForegroundColor Green
}
Write-Host ""
