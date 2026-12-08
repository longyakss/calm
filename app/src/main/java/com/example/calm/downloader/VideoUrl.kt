package com.example.calm.downloader

import java.net.URI

/**
 * 解析器共用的 URL 识别（2026-12-08 抽出，便于单测）。
 *
 * 原先两个解析器都用 `url.contains(...)` 做字符串包含判断：
 * - 大小写敏感：`WWW.BILIBILI.COM/VIDEO/...` 识别不到
 * - 不认主机边界：`https://evil.example.com/?x=bilibili.com/video` 会被当成 B 站页面
 * 改为解析出主机名后按域名后缀匹配（`bilibili.com` 及其子域、`b23.tv` 及其子域）。
 * 解析失败（不是合法 URL）一律视为「不是目标站点」。
 */
internal object VideoUrl {

    /** 去掉 `www.` 前缀的主机名，解析失败返回空串 */
    fun host(url: String): String = runCatching {
        URI(url.trim()).host?.removePrefix("www.")?.lowercase().orEmpty()
    }.getOrDefault("")

    /** [host] 是否等于 [domain] 或属于其子域（避免 `notbilibili.com` 误中） */
    fun isHostOf(url: String, domain: String): Boolean {
        val h = host(url)
        return h == domain || h.endsWith(".$domain")
    }

    fun isBilibili(url: String): Boolean = isHostOf(url, "bilibili.com") || isHostOf(url, "b23.tv")

    fun isYouTube(url: String): Boolean =
        isHostOf(url, "youtube.com") || isHostOf(url, "youtube-nocookie.com") || isHostOf(url, "youtu.be")

    /** BV 号：`BV` + 10 位 [0-9A-Za-z] */
    private val BV = Regex("BV[0-9A-Za-z]{10}")

    fun bvid(url: String): String? = BV.find(url)?.value

    /** YouTube 视频 id（11 位）；支持 `?v=`、`&v=`、`/shorts/`、`/embed/`、`youtu.be/` */
    fun youtubeVideoId(url: String): String? {
        val id = "[A-Za-z0-9_-]{11}"
        return Regex("[?&]v=($id)").find(url)?.groupValues?.get(1)
            ?: Regex("/shorts/($id)").find(url)?.groupValues?.get(1)
            ?: Regex("/embed/($id)").find(url)?.groupValues?.get(1)
            ?: Regex("youtu\\.be/($id)").find(url)?.groupValues?.get(1)
    }
}
