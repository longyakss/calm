package com.example.calm.downloader

import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * B 站视频解析器：
 * view API（BV→cid/标题）+ playurl API（platform=html5 直链 trick），
 * 返回**单文件完整 mp4**（免登录 720p 上限；音视频合一，无需合并）。
 * CDN 要求 Referer=bilibili，下载时必须携带。
 */
object BilibiliResolver {

    data class Resolved(
        val bvid: String,
        val title: String,
        val url: String,      // 单文件直链（音视频合一）
        val size: Long,
        val qualityLabel: String,
        val referer: String = "https://m.bilibili.com/",
    )

    private const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    fun isBilibiliPage(url: String): Boolean =
        url.contains("bilibili.com/video") || url.contains("b23.tv")

    fun bvidFrom(url: String): String? =
        Regex("(BV[A-Za-z0-9]{10})").find(url)?.groupValues?.get(1)

    private fun getJson(url: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", "https://m.bilibili.com/")
            .build()
        NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("接口返回 HTTP ${resp.code}")
            val body = resp.body?.string() ?: throw Exception("接口空响应")
            val d = JSONObject(body)
            if (d.optInt("code", -1) != 0) throw Exception("接口错误：${d.optString("message")}")
            return d
        }
    }

    suspend fun resolve(pageUrl: String): Resolved = withContext(Dispatchers.IO) {
        checkFeatureEnabled()
        val bvid = bvidFrom(pageUrl) ?: throw Exception("未找到 BV 号")
        val view = getJson("https://api.bilibili.com/x/web-interface/view?bvid=$bvid")
        val data = view.optJSONObject("data") ?: throw Exception("视频信息缺失")
        val title = data.optString("title").ifBlank { bvid }
        val cid = data.optLong("cid", 0L)
        if (cid == 0L) throw Exception("未找到分 P 信息")

        val play = getJson(
            "https://api.bilibili.com/x/player/playurl?bvid=$bvid&cid=$cid&qn=64&platform=html5&high_quality=1"
        )
        val playData = play.optJSONObject("data") ?: throw Exception("播放数据缺失")
        val durls = playData.optJSONArray("durl") ?: throw Exception("该视频需要登录或仅提供 DASH 流")
        if (durls.length() == 0) throw Exception("无可用直链")
        val d0 = durls.optJSONObject(0) ?: throw Exception("无可用直链")
        val url = d0.optString("url").takeIf { it.isNotBlank() } ?: throw Exception("无可用直链")
        var size = d0.optLong("size", 0L)
        val quality = playData.optInt("quality", 0)
        val label = when (quality) {
            80 -> "1080p"
            64 -> "720p"
            32 -> "480p"
            16 -> "360p"
            else -> "qn$quality"
        }
        if (size <= 0) {
            // size 未知时 HEAD 探测
            runCatching {
                NetworkClient.okHttpClient.newCall(
                    Request.Builder().url(url).head()
                        .header("User-Agent", UA)
                        .header("Referer", "https://m.bilibili.com/")
                        .build()
                ).execute().use { resp -> size = resp.header("Content-Length")?.toLongOrNull() ?: 0L }
            }
        }
        Resolved(bvid = bvid, title = title, url = url, size = size, qualityLabel = "$label (MP4)")
    }

    /** 远程功能开关：featureFlags["bilibiliDownload"] 为 false 时禁止解析（默认允许）。 */
    private fun checkFeatureEnabled() {
        if (com.example.calm.core.RemoteConfig.currentOrDefault().featureFlags["bilibiliDownload"] == false) {
            throw Exception("该功能暂不可用（服务调整中）")
        }
    }
}
