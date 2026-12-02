package com.example.calm.core

import org.junit.Test
import org.junit.Assert.*

/**
 * Formatters 单元测试。
 *
 * 来源：由本地模型 qwen3-coder:30b 生成初稿，经人工审校修正后定稿。
 * 覆盖：bytes() 的零值/单位边界/舍入，duration() 的 padHour 分支/跨小时/负值/毫秒截断。
 */
class FormattersTest {

    // ================= bytes =================

    @Test
    fun bytes_zeroAndNegative_returnsDefaultZeroText() {
        assertEquals("0 B", Formatters.bytes(0L))
        assertEquals("0 B", Formatters.bytes(-1L))
        assertEquals("", Formatters.bytes(0L, ""))
        assertEquals("—", Formatters.bytes(-5L, "—"))
    }

    @Test
    fun bytes_belowOneKb_showsRawBytesWithoutDecimal() {
        assertEquals("1 B", Formatters.bytes(1L))
        assertEquals("512 B", Formatters.bytes(512L))
        assertEquals("1023 B", Formatters.bytes(1023L))
    }

    @Test
    fun bytes_exactUnitBoundaries() {
        assertEquals("1.0 KB", Formatters.bytes(1024L))
        assertEquals("1.0 MB", Formatters.bytes(1024L * 1024))
        assertEquals("1.0 GB", Formatters.bytes(1024L * 1024 * 1024))
        assertEquals("1.0 TB", Formatters.bytes(1024L * 1024 * 1024 * 1024))
    }

    @Test
    fun bytes_keepsOneDecimal() {
        assertEquals("1.5 KB", Formatters.bytes(1536L))
        assertEquals("2.5 GB", Formatters.bytes((2.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun bytes_beyondTb_staysAtTbUnit() {
        // 单位表到 TB 为止：超过 TB 仍以 TB 显示，不会再升 PB
        val twoTb = 2L * 1024 * 1024 * 1024 * 1024
        assertEquals("2.0 TB", Formatters.bytes(twoTb))
        assertEquals("2048.0 TB", Formatters.bytes(twoTb * 1024))
    }

    // ================= duration =================

    @Test
    fun duration_subHour_formatsAsMmSs() {
        assertEquals("00:00", Formatters.duration(0L))
        assertEquals("00:01", Formatters.duration(1000L))
        assertEquals("00:59", Formatters.duration(59_000L))
        assertEquals("01:00", Formatters.duration(60_000L))
        assertEquals("59:59", Formatters.duration(3599_000L))
    }

    @Test
    fun duration_overHour_padHourTrue() {
        assertEquals("01:00:00", Formatters.duration(3_600_000L, padHour = true))
        assertEquals("01:01:01", Formatters.duration(3_661_000L, padHour = true))
        assertEquals("25:00:00", Formatters.duration(90_000_000L, padHour = true))
    }

    @Test
    fun duration_overHour_padHourFalse() {
        assertEquals("1:00:00", Formatters.duration(3_600_000L, padHour = false))
        assertEquals("1:01:01", Formatters.duration(3_661_000L, padHour = false))
        assertEquals("25:00:00", Formatters.duration(90_000_000L, padHour = false))
    }

    @Test
    fun duration_millisecondsTruncatedNotRounded() {
        assertEquals("00:00", Formatters.duration(999L))
        assertEquals("00:01", Formatters.duration(1000L))
        assertEquals("00:01", Formatters.duration(1999L))
        assertEquals("00:02", Formatters.duration(2000L))
    }

    @Test
    fun duration_negativeTreatedAsZero() {
        assertEquals("00:00", Formatters.duration(-1000L))
        assertEquals("00:00", Formatters.duration(-5000L, padHour = false))
    }

    // ================= ThreadSafeDate =================

    @Test
    fun threadSafeDate_formatsExpectedShapes() {
        // 断言输出形态（不锁死具体时区）
        val hhmmss = ThreadSafeDate.nowHhmmss(0L)
        val ymdhm = ThreadSafeDate.ymdHm(0L)
        assertTrue("HH:mm:ss 形态，实际：$hhmmss", Regex("""\d{2}:\d{2}:\d{2}""").matches(hhmmss))
        assertTrue("yyyy-MM-dd HH:mm 形态，实际：$ymdhm", Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""").matches(ymdhm))
    }
}
