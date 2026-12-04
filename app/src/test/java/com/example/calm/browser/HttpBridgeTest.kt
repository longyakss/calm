package com.example.calm.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [HttpBridge] 的参数校验与错误通道测试。
 *
 * 不触网：只覆盖「非法地址」与「错误字符串仍是 `ERR:` 协议」这两件必须保持不变的事
 * （油猴脚本依赖 `"ERR:"` 前缀判断失败）。
 * 网络分支（超时、大小上限、Cookie）在真机回归里验，不在这里用假 socket 造。
 */
class HttpBridgeTest {

    @Test
    fun `空地址 返回非法地址`() {
        val r = HttpBridge.fetchHtmlText("", "")
        assertEquals("非法地址", (r as HttpBridge.BridgeOutcome.Err).reason)
    }

    @Test
    fun `非 http 协议 返回非法地址`() {
        listOf("ftp://a.cn/x", "file:///sdcard/a.txt", "javascript:void(0)", "about:blank").forEach { u ->
            val r = HttpBridge.fetchHtmlText(u, "")
            assertEquals("expect $u", "非法地址", (r as HttpBridge.BridgeOutcome.Err).reason)
        }
    }

    @Test
    fun `超长地址 返回非法地址`() {
        val u = "http://a.cn/" + "a".repeat(2000)
        assertTrue(u.length > 2000)
        val r = HttpBridge.fetchImageBase64(u, "")
        assertEquals("非法地址", (r as HttpBridge.BridgeOutcome.Err).reason)
    }

    @Test
    fun `错误走 BridgeOutcome_Err 而不是抛异常`() {
        // 调用方（CalmWebViewContainer）会把它拼成 "ERR:${reason}"，这里守住「不抛」这个契约
        val r = runCatching { HttpBridge.fetchImageBase64("", "") }.getOrNull()
        assertTrue(r is HttpBridge.BridgeOutcome.Err)
    }

    @Test
    fun `两家 UA 常量保持原值`() {
        assertEquals(true, HttpBridge.MOBILE_UA.contains("Mobile Safari"))
        assertEquals(true, HttpBridge.DESKTOP_UA.contains("Windows NT 10.0"))
        assertTrue(HttpBridge.MOBILE_UA != HttpBridge.DESKTOP_UA)
    }
}
