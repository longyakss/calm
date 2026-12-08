package com.example.calm.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 下载限速令牌桶的纯计算部分 DownloadSpeedLimit.plan（2026-12-08 补测）。
 *
 * 只测「该睡多久 / 桶余量剩多少」，不真的睡、不读时钟——等待时长逻辑能脱离真实时间验证。
 * 单位：限速 kbps（千字节/秒），时间纳秒，1 秒 = 1e9 纳秒。
 */
class DownloadSpeedLimitTest {

    private val sec = 1_000_000_000L
    private val plan = { bytes: Int, kbps: Int, elapsed: Long, allowance: Long ->
        DownloadSpeedLimit.plan(bytes, kbps, elapsed, allowance)
    }

    @Test
    fun unlimited_neverSleeps() {
        val p = plan(10_000_000, 0, sec, 0)
        assertEquals(0L, p.sleepMs)
        assertEquals(0L, p.allowanceAfter)
    }

    @Test
    fun nonPositiveBytes_neverSleeps() {
        assertEquals(0L, plan(0, 100, sec, 0).sleepMs)
        assertEquals(0L, plan(-5, 100, sec, 0).sleepMs)
    }

    @Test
    fun timeSinceLastCallRefillsBucket() {
        // 1000 KB/s 限速，间隔 100ms 攒下 100KB 额度，读 50KB 不用睡
        val kbps = 1000
        val elapsed = 100_000_000L
        val p = plan(50 * 1024, kbps, elapsed, 0)
        assertEquals(0L, p.sleepMs)
        assertTrue("应剩余额度", p.allowanceAfter > 0)
    }

    @Test
    fun readingMoreThanRefilled_sleepsProportionally() {
        // 1000 KB/s，无间隔读 100KB → 需要 100ms
        val p = plan(100 * 1024, 1000, 0, 0)
        assertEquals(100L, p.sleepMs)
        assertEquals(0L, p.allowanceAfter)
    }

    @Test
    fun sleepIsCeiledToWholeMs() {
        // 1000 KB/s 读 1 字节 = 1000ns → 向上取整到 1ms
        val p = plan(1, 1000, 0, 0)
        assertEquals(1L, p.sleepMs)
    }

    @Test
    fun sleepIsCappedAtTwoSeconds() {
        // 1 KB/s 读 10000KB 本该睡 10000 秒，必须封顶 2 秒，否则读循环会触发 OkHttp 读超时
        val p = plan(10_000 * 1024, 1, 0, 0)
        assertEquals(2_000L, p.sleepMs)
    }

    @Test
    fun burstIsCappedAtOneSecond() {
        // 空闲很久攒下大量额度后读 1 字节，扣除后仍远超上限 → 封顶到 1 秒
        val p = plan(1, 1, 60 * sec, 0)
        assertEquals(DownloadSpeedLimit.MAX_ALLOWANCE_FOR_TEST, p.allowanceAfter)
    }

    @Test
    fun allowanceNeverGoesNegative_afterSleep() {
        val p = plan(100 * 1024, 1000, 0, 0)
        assertEquals(0L, p.allowanceAfter)
    }

    @Test
    fun positiveAllowanceConsumedBeforeSleeping() {
        // 桶里有 50KB 额度，读 100KB → 只差 50KB → 睡 50ms
        val p = plan(100 * 1024, 1000, 0, 50L * 1000 * 1000 * 1024 / 1024) // 50ms 的额度
        assertEquals(50L, p.sleepMs)
    }

    @Test
    fun negativeElapsedIsTreatedAsZero() {
        // 时钟回拨（负数间隔）不应倒扣额度
        val p = plan(10 * 1024, 1000, -5 * sec, 0)
        assertEquals(10L, p.sleepMs)
    }

    @Test
    fun steadyState_matchesLimitOverManyCalls() {
        // 按「读到就调一次」的稳态模拟：1 秒内总睡眠 ≈ 读入字节 / 限速 的秒数
        val kbps = 100
        val chunk = 10 * 1024
        var allowance = 0L
        var totalSleepMs = 0L
        repeat(10) { // 读 100KB
            val p = plan(chunk, kbps, 0, allowance)
            totalSleepMs += p.sleepMs
            allowance = p.allowanceAfter
        }
        // 100KB / 100KB/s = 1 秒
        assertEquals(1000L, totalSleepMs)
    }
}
