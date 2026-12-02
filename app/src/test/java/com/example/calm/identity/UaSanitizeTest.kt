package com.example.calm.identity

import org.junit.Assert.*
import org.junit.Test

/**
 * UA 净化回归测试（纯 JVM，不依赖 Android）。
 *
 * 背景：2026-12-02 发现真实 bug——`sanitizedDefaultUa` 原先只删 `"; wv"`，
 * 但 Android 10+ 主流 WebView UA 末尾是 `"... Safari/537.36 wv"`（空格分隔），
 * 导致 wv 标记在部分设备上未被剥离、站点仍能识别为 WebView 而降级。
 */
class UaSanitizeTest {

    @Test
    fun `剥离末尾空格形态的 wv`() {
        val raw = "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36 wv"
        val out = IdentityManager.sanitizeUa(raw)
        assertFalse("不应残留独立 wv 标记，实际：$out", Regex("\\bwv\\b").containsMatchIn(out))
        assertTrue("应保留主体 UA", out.contains("Chrome/120.0.0.0"))
    }

    @Test
    fun `剥离分号形态的 wv`() {
        val raw = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Version/4.0 Chrome/114.0.0.0 Mobile Safari/537.36; wv"
        val out = IdentityManager.sanitizeUa(raw)
        assertFalse("不应残留 wv，实际：$out", Regex("\\bwv\\b").containsMatchIn(out))
    }

    @Test
    fun `剥离括号内的 wv`() {
        val raw = "Mozilla/5.0 (Linux; Android 13; SM-G991B; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36"
        val out = IdentityManager.sanitizeUa(raw)
        assertFalse("不应残留 wv，实际：$out", Regex("\\bwv\\b").containsMatchIn(out))
        assertTrue("括号结构应保持完整", out.contains("SM-G991B"))
    }

    @Test
    fun `剥离 Version 4点0 标记`() {
        val raw = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36"
        val out = IdentityManager.sanitizeUa(raw)
        assertFalse("不应残留 Version/4.0，实际：$out", out.contains("Version/4.0"))
        assertTrue("Chrome 版本应保留", out.contains("Chrome/120.0.0.0"))
    }

    @Test
    fun `连续空格折叠为单个`() {
        val raw = "Mozilla/5.0  (Linux;  Android 13)   AppleWebKit/537.36"
        val out = IdentityManager.sanitizeUa(raw)
        assertFalse("不应有连续空格，实际：$out", out.contains("  "))
    }

    @Test
    fun `干净 UA 原样保留`() {
        val raw = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        assertEquals(raw, IdentityManager.sanitizeUa(raw))
    }

    @Test
    fun `空字符串不崩溃`() {
        assertEquals("", IdentityManager.sanitizeUa(""))
    }

    @Test
    fun `净化结果已无 webview 特征`() {
        // 端到端：常见 WebView UA 净化后不应再带 WebView 痕迹
        val webViewUas = listOf(
            "Mozilla/5.0 (Linux; Android 13; SM-G991B) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36 wv",
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/114.0.0.0 Mobile Safari/537.36; wv",
            "Mozilla/5.0 (Linux; Android 13; SM-G991B; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36"
        )
        webViewUas.forEach { raw ->
            val out = IdentityManager.sanitizeUa(raw)
            assertFalse("残留 wv：$out", Regex("\\bwv\\b").containsMatchIn(out))
            assertFalse("残留 Version/4.0：$out", out.contains("Version/4.0"))
        }
    }
}
