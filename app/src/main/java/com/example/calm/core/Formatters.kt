package com.example.calm.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 全项目统一的格式化工具。
 *
 * 合并前存在 6 份重复实现，且已经漂移：
 *  - 4 份 formatBytes/formatSize（单位表 B..GB 与 B..TB 不一致、空值返回 ''/—/0 B 三种）
 *  - 2 份时长格式化（小时位补零不一致）
 * 统一后用 [bytes] 的 [zero] 参数与 [duration] 的 [padHour] 参数保留各处 UI 差异。
 */
object Formatters {

    /** 单位表统一到 TB（原 DownloadLinkScanner/ResourceSnifferSheet 只到 GB，>1024GB 时会显示 "1024.0 GB"） */
    private val SIZE_UNITS = arrayOf("B", "KB", "MB", "GB", "TB")

    /**
     * 人类可读文件大小。
     * @param zero 非正数时的返回文案：''（下载扫描）、"—"（资源嗅探）、"0 B"（其余）
     */
    fun bytes(bytes: Long, zero: String = "0 B"): String {
        if (bytes <= 0) return zero
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < SIZE_UNITS.lastIndex) { v /= 1024; i++ }
        // 字节数本身不显示小数，与原有实现一致
        return if (i == 0) "$bytes B" else String.format(Locale.US, "%.1f %s", v, SIZE_UNITS[i])
    }

    /**
     * 时长 HH:MM:SS（>1 小时）或 MM:SS。
     * @param padHour 小时位是否补零：播放器 true，小窗 false
     */
    fun duration(ms: Long, padHour: Boolean = true): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = TimeUnit.SECONDS.toHours(total)
        val m = TimeUnit.SECONDS.toMinutes(total) % 60
        val s = total % 60
        return if (h > 0) {
            if (padHour) String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
            else String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }
}

/**
 * 线程安全的日期格式化。
 *
 * 问题背景（Code Review 发现）：SimpleDateFormat 非线程安全，而
 * BrowserTabManager.now() 会被主线程（onConsoleMessage）与 WebView JS 桥线程
 * 并发调用；共享同一实例曾可能抛 ArrayIndexOutOfBoundsException 崩溃。
 * ThreadLocal 为每个线程持有一份实例，避免加锁开销。
 */
object ThreadSafeDate {

    private val hhmmss = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    }
    private val ymdhm = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    }

    /** "HH:mm:ss" —— 控制台/日志时间戳 */
    fun nowHhmmss(ts: Long = System.currentTimeMillis()): String = hhmmss.get()!!.format(Date(ts))

    /** "yyyy-MM-dd HH:mm" —— 书签/历史列表 */
    fun ymdHm(ts: Long): String = ymdhm.get()!!.format(Date(ts))
}
