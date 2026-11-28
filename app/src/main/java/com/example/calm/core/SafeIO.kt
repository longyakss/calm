package com.example.calm.core

import android.util.Log

/**
 * 外部输入的防御性工具（统一三条规则）：
 *
 * ① **失败可见**：返回带 `ERR:` 前缀的错误串，而不是静默 null —— 调用方必须展示给用户
 * ② **降级路径**：主路径失败时调用方应提供 fallback（如 docx→纯文本、页面→换 UA）
 * ③ **重试上限**：重试次数必须有限，禁止无限循环卡死在"加载中"
 *
 * 背景：连续踩过 4 次同类坑——UA 带 wv 站点返占位页、docx 表格拍平、pptx 渲染失败、
 * 图片 162 张超时失败。根因都是"外部输入没兜底 + 失败无提示"。
 */
object SafeIO {

    private const val TAG = "CalmSafeIO"

    /** 带指数退避的重试上限（默认 3 次） */
    const val DEFAULT_RETRIES = 3

    /**
     * 执行一个可能失败的外部任务，失败时返回 Result 而不是抛异常。
     *
     * @param label 用于日志的任务名（如 "docx解析"、"章节抓取"）
     * @param maxAttempts 最大尝试次数（含首次），必须 ≥1
     * @param backoffMs 首次退避毫秒数，之后指数增长（上限 4 倍）
     * @param block 实际任务
     */
    fun <T> attempt(
        label: String,
        maxAttempts: Int = DEFAULT_RETRIES,
        backoffMs: Long = 500L,
        block: () -> T
    ): Result<T> {
        val attempts = maxAttempts.coerceAtLeast(1)
        var lastError: Throwable? = null
        for (i in 1..attempts) {
            val r = runCatching(block)
            r.onSuccess { return r }
            lastError = r.exceptionOrNull()
            Log.w(TAG, "$label 第 $i/$attempts 次失败: ${lastError?.message}")
            if (i < attempts) {
                // 指数退避，但保证线程不被长时间阻塞（调用方通常在 IO 线程）
                val delay = (backoffMs shl (i - 1)).coerceAtMost(backoffMs * 4)
                runCatching { Thread.sleep(delay) }
            }
        }
        return Result.failure(lastError ?: IllegalStateException("$label 失败（未知原因）"))
    }

    /**
     * 给用户看的统一错误文案：`失败原因 + 建议`。
     * 用于 Toast / 对话框，避免"白屏"或"正在加载"卡死。
     */
    fun userMessage(label: String, error: Throwable?): String {
        val raw = error?.message?.takeIf { it.isNotBlank() } ?: error?.javaClass?.simpleName ?: "未知错误"
        val hint = when {
            raw.contains("超时", true) || raw.contains("timeout", true) -> "（网络超时，请检查网络后重试）"
            raw.contains("HTTP 403") -> "（站点拒绝访问，可能需要登录或更换浏览器身份）"
            raw.contains("HTTP 404") -> "（资源不存在或已下架）"
            raw.contains("HTTP 429", true) -> "（请求过于频繁，请稍后再试）"
            raw.contains("未知主机", true) || raw.contains("UnknownHost", true) ->
                "（域名解析失败，请检查网络或开启 GitHub 加速）"
            raw.contains("权限", true) || raw.contains("Permission", true) ->
                "（缺少存储权限，请到设置授予全盘访问）"
            else -> ""
        }
        return "$label 失败：$raw$hint"
    }

    /** 判定一个返回值是否代表"内容不可用"（各站点反爬占位页/截断标记） */
    fun looksLikeBlockedPage(html: String?): Boolean {
        val h = html ?: return true
        if (h.length < 200) return true
        return listOf(
            "內容加載失敗", "内容加载失败", "閱讀器升級", "阅读器升级",
            "浏览器似乎无法完美使用", "请输入验证码", "人机验证", "Access Denied",
            "Just a moment...", "Cloudflare"
        ).any { h.contains(it, ignoreCase = true) }
    }
}
