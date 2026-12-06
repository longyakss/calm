package com.example.calm.browser

import android.util.Base64
import android.webkit.CookieManager
import java.net.HttpURLConnection
import java.net.URL

/**
 * 原生 HTTP 抓取（绕过 CORS 与 Referer 校验），供油猴脚本的 `fetchHtml` / `fetchBinary` 使用。
 *
 * 合并前 `CalmWebViewContainer` 里有两份几乎逐行重复的实现（2026-12-04 Code Review 方案 E）：
 * `fetchHtml`（带 Cookie、手机 UA、10MB 上限、读超时 30s）与 `httpGetBase64`（无 Cookie、桌面 UA、
 * 20MB 上限、读超时 60s、关 keep-alive）。二者的差别**只有这四项**，
 * 超时/重定向/响应码校验/大小上限/异常处理完全一致。
 *
 * 设计取舍：
 * - **错误通道保持 `"ERR:" + reason]`**。油猴脚本依赖这个协议判断失败，换 `Result` 会破坏已发布脚本
 *   （评审文档曾建议改 Result，这里不采纳）；这里用 [BridgeOutcome] 在内部传递，调用方仍拼 `"ERR:"`。
 * - 上限与超时按现有实现逐项对齐，不按评审文档示例里的数字。
 */
object HttpBridge {

    /** 手机 UA：移动站对手机 UA 直出全文，桌面 UA 会落到 PC 版反爬（内容截断） */
    const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /** 图床场景 UA：部分图床对移动 UA 返回降质图，统一用桌面 UA */
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private const val MAX_URL_LENGTH = 2000
    private const val CONNECT_TIMEOUT_MS = 15_000

    /** 内部结果：成功带字符串，失败带 `"ERR:"` 之后的 reason */
    sealed interface BridgeOutcome {
        data class Ok(val value: String) : BridgeOutcome
        data class Err(val reason: String) : BridgeOutcome
    }

    /** 抓网页文本（复用 WebView Cookie + 手机 UA，上限 10MB，读超时 30s） */
    fun fetchHtmlText(url: String, referer: String): BridgeOutcome =
        getBytes(
            url = url,
            referer = referer,
            accept = "text/html,application/xhtml+xml,*/*;q=0.8",
            userAgent = MOBILE_UA,
            readTimeoutMs = 30_000,
            maxBytes = 10L * 1024 * 1024,
            useCookies = true
        ).let { bytes ->
            when (bytes) {
                is ByteResult.Ok -> BridgeOutcome.Ok(String(bytes.bytes, Charsets.UTF_8))
                is ByteResult.Err -> BridgeOutcome.Err(bytes.reason)
            }
        }

    /** 跨域取图 → base64（桌面 UA，上限 20MB，读超时 60s，关 keep-alive） */
    fun fetchImageBase64(url: String, referer: String): BridgeOutcome =
        getBytes(
            url = url,
            referer = referer,
            accept = "image/*,*/*;q=0.8",
            userAgent = DESKTOP_UA,
            readTimeoutMs = 60_000,
            maxBytes = 20L * 1024 * 1024,
            useCookies = false,
            closeConnection = true
        ).let { bytes ->
            when (bytes) {
                is ByteResult.Ok -> BridgeOutcome.Ok(Base64.encodeToString(bytes.bytes, Base64.NO_WRAP))
                is ByteResult.Err -> BridgeOutcome.Err(bytes.reason)
            }
        }

    /**
     * POST JSON（定版 #15 · 解析器热更新脚本用）。
     *
     * innertube 等接口需要 POST JSON body + 自定义 UA/Referer，`getBytes` 只支持 GET；
     * 这里补一个 POST 通道，返回响应体文本。仍复用 Cookie 与大小上限防呆。
     *
     * @param jsonBody 已序列化的 JSON 字符串
     */
    fun postJson(
        url: String,
        jsonBody: String,
        referer: String = "",
        userAgent: String = DESKTOP_UA,
        accept: String = "application/json,*/*;q=0.8"
    ): BridgeOutcome {
        if (url.isBlank() || url.length > MAX_URL_LENGTH || !url.startsWith("http")) {
            return BridgeOutcome.Err("非法地址")
        }
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setRequestProperty("User-Agent", userAgent)
                conn.setRequestProperty("Accept", accept)
                if (referer.startsWith("http")) conn.setRequestProperty("Referer", referer)
                runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { conn.setRequestProperty("Cookie", it) }
                conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code !in 200..299) return BridgeOutcome.Err("HTTP $code")
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size > 10L * 1024 * 1024) return BridgeOutcome.Err("过大 ${bytes.size}B")
                BridgeOutcome.Ok(String(bytes, Charsets.UTF_8))
            } finally {
                runCatching { conn.disconnect() }
            }
        } catch (e: Exception) {
            BridgeOutcome.Err(e.message ?: e.javaClass.simpleName)
        }
    }

    private sealed interface ByteResult {
        class Ok(val bytes: ByteArray) : ByteResult
        data class Err(val reason: String) : ByteResult
    }

    private fun getBytes(
        url: String,
        referer: String,
        accept: String,
        userAgent: String,
        readTimeoutMs: Int,
        maxBytes: Long,
        useCookies: Boolean = false,
        closeConnection: Boolean = false
    ): ByteResult {
        if (url.isBlank() || url.length > MAX_URL_LENGTH || !url.startsWith("http")) {
            return ByteResult.Err("非法地址")
        }
        val conn = try {
            URL(url).openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return ByteResult.Err(e.message ?: e.javaClass.simpleName)
        }
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", accept)
            if (referer.startsWith("http")) conn.setRequestProperty("Referer", referer)
            if (closeConnection) {
                conn.setRequestProperty("Accept-Encoding", "identity")
                conn.setRequestProperty("Connection", "close")
            }
            if (useCookies) {
                runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { conn.setRequestProperty("Cookie", it) }
            }
            val code = conn.responseCode
            if (code !in 200..299) return ByteResult.Err("HTTP $code")
            val declared = conn.contentLengthLong
            if (declared > maxBytes) return ByteResult.Err("过大 ${declared}B")
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size > maxBytes) return ByteResult.Err("过大 ${bytes.size}B")
            return ByteResult.Ok(bytes)
        } catch (e: Exception) {
            return ByteResult.Err(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { conn.disconnect() }
        }
    }
}
