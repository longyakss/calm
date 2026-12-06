package com.example.calm.downloader

import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * YouTube 视频解析器（移植自 yt-dlp 的 VISIONOS 客户端方案，免 PO Token）：
 * 调 innertube player API（clientName=VISIONOS/101）拿 adaptive 直链，
 * 选 最佳 mp4 视频流（avc1，itag 137/136/135…）+ 最佳 m4a 音频流（itag 140），
 * 下载后用 mp4parser 合并成完整 mp4。
 *
 * 经验来源：《视频下载器踩坑经验.md》——爬对抗型解析不可手搓签名，选活跃维护客户端形态。
 */
object YouTubeResolver {

    data class Resolved(
        val videoId: String,
        val title: String,
        val videoUrl: String,   // 视频流（可能无声）
        val audioUrl: String,   // 音频流 m4a
        val videoSize: Long,
        val audioSize: Long,
        val videoLabel: String, // 如 "1080p (avc1)"
        val options: List<Option> = emptyList(), // 全部可选画质（含大小）
        val audioSizeBest: Long = audioSize,
    )

    /** 单个可选画质 */
    data class Option(
        val itag: Int,
        val height: Int,
        val label: String,   // "1080p (avc1)"
        val size: Long,
        val url: String,
    )

    private const val ENDPOINT = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"

    /** 首次成功解析缓存的访客令牌：复用后同 IP 后续请求不易触发 bot 校验（yt-dlp 同款做法，持久化） */
    @Volatile
    private var cachedVisitorData: String? = null

    private var prefs: android.content.SharedPreferences? = null

    /** 在 DownloadManager.init 时调用（应用上下文持久化访客令牌） */
    fun init(context: android.content.Context) {
        if (prefs != null) return
        prefs = context.getSharedPreferences("calm_yt_resolver", android.content.Context.MODE_PRIVATE)
        cachedVisitorData = prefs?.getString("visitorData", null)
    }

    private fun saveVisitor(v: String) {
        cachedVisitorData = v
        prefs?.edit()?.putString("visitorData", v)?.apply()
    }

    /** 从任意 YouTube 页面 URL 提取 videoId */
    fun videoIdFrom(url: String): String? =
        Regex("[?&]v=([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)
            ?: Regex("/shorts/([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)
            ?: Regex("youtu\\.be/([A-Za-z0-9_-]{11})").find(url)?.groupValues?.get(1)

    fun isYouTubePage(url: String): Boolean =
        url.contains("youtube.com") || url.contains("youtu.be")

    /** 解析（网络线程）：cookie 传入浏览器 YouTube 登录态可过 bot 校验。失败抛异常，消息面向用户 */
    suspend fun resolve(videoId: String, cookie: String? = null): Resolved = withContext(Dispatchers.IO) {
        checkFeatureEnabled()
        val body = JSONObject().apply {
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject().apply {
                        put("clientName", "VISIONOS")
                        put("clientVersion", "1.02")
                        put("deviceMake", "Apple")
                        put("deviceModel", "RealityDevice17,1")
                        put("userAgent", VISIONOS_UA)
                        put("osName", "visionOS")
                        put("osVersion", "26.5.23O471")
                        put("hl", "en")
                        put("gl", "US")
                        cachedVisitorData?.takeIf { it.isNotBlank() }?.let { put("visitorData", it) }
                    }
                )
            )
        }.toString().toRequestBody("application/json".toMediaType())

        val request = Request.Builder()
            .url(ENDPOINT)
            .header("X-YouTube-Client-Name", "101")
            .header("X-YouTube-Client-Version", "1.02")
            .header("User-Agent", VISIONOS_UA)
            .apply { cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
            .post(body)
            .build()

        val text = NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("解析服务返回 HTTP ${resp.code}")
            resp.body?.string() ?: throw Exception("解析服务空响应")
        }
        val d = JSONObject(text)
        // 缓存访客令牌（yt-dlp 同款：同一 visitor 后续请求不易触发 bot 校验）
        d.optJSONObject("responseContext")?.optString("visitorData")?.takeIf { it.isNotBlank() }?.let {
            saveVisitor(it)
        }
        val status = d.optJSONObject("playabilityStatus")?.optString("status") ?: ""
        if (status != "OK") {
            val reason = d.optJSONObject("playabilityStatus")?.optString("reason").orEmpty()
            throw Exception(if (reason.isNotBlank()) "视频不可解析：$reason" else "视频不可解析（status=$status）")
        }
        val details = d.optJSONObject("videoDetails")
        val title = details?.optString("title")?.ifBlank { null } ?: videoId

        val sd = d.optJSONObject("streamingData") ?: throw Exception("解析结果无流数据")
        val formats = sd.optJSONArray("adaptiveFormats") ?: throw Exception("解析结果无可用流")

        var bestVideo: JSONObject? = null
        var bestAudio: JSONObject? = null
        var bestVideoScore = -1L
        var bestAudioScore = -1L
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (f.has("signatureCipher")) continue // 加密流不处理（VISIONOS 正常情况直出 url）
            val url = f.optString("url").takeIf { it.isNotBlank() } ?: continue
            val mime = f.optString("mimeType").lowercase()
            val size = f.optLong("contentLength", 0L)
            val itag = f.optInt("itag", 0)
            if (mime.startsWith("video/mp4")) {
                // mp4 容器流（avc1/av01）可被 mp4parser 合并；webm 容器流排除
                val height = f.optInt("height", 0)
                val prefer = if (mime.contains("avc1")) 5_000L else 0L // avc1 硬解兼容性加分
                val score = height * 10L + itag + prefer
                if (score > bestVideoScore && height in 240..2160) {
                    bestVideoScore = score
                    bestVideo = f
                }
            } else if (mime.startsWith("audio/") && mime.contains("mp4a")) {
                if (size > bestAudioScore) {
                    bestAudioScore = size
                    bestAudio = f
                }
            }
        }
        val v = bestVideo ?: throw Exception("未找到可下载的视频流（该视频可能受限）")
        val a = bestAudio ?: throw Exception("未找到可下载的音频流")
        val height = v.optInt("height", 0)

        // 全部 mp4 视频画质选项（去重按高度取最大体积流）
        val options = sortedSetOf(Comparator<Option> { o1, o2 -> o2.height - o1.height })
        val pendingProbe = mutableListOf<Pair<Int, Option>>() // contentLength 缺失的候选，稍后 HEAD 探测
        for (i in 0 until formats.length()) {
            val f = formats.optJSONObject(i) ?: continue
            if (f.has("signatureCipher")) continue
            val mime = f.optString("mimeType").lowercase()
            if (!mime.startsWith("video/mp4")) continue
            val h = f.optInt("height", 0)
            if (h !in 144..4320) continue
            val codec = if (mime.contains("avc1")) "avc1" else "av01"
            val itag = f.optInt("itag", 0)
            var size = f.optLong("contentLength", 0L)
            val opt = Option(itag, h, "${h}p ($codec)", size, f.optString("url"))
            val sameH = options.firstOrNull { it.height == h }
            if (sameH == null) {
                options.add(opt)
                if (size <= 0L) pendingProbe.add(options.indexOf(opt) to opt)
            } else if (codec == "avc1" && sameH.label.contains("av01")) {
                options.remove(sameH)
                options.add(opt)
            }
        }
        // YouTube 部分流不带 contentLength：HEAD 探测补齐（最多 6 条，失败保持 0）
        if (pendingProbe.isNotEmpty()) {
            for ((idx, opt) in pendingProbe.take(6)) {
                runCatching {
                    NetworkClient.okHttpClient.newCall(
                        Request.Builder().url(opt.url).head().build()
                    ).execute().use { resp ->
                        val len = resp.header("Content-Length")?.toLongOrNull()
                            ?: resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: 0L
                        if (len > 0) {
                            options.remove(options.firstOrNull { it.height == opt.height })
                            options.add(opt.copy(size = len))
                        }
                    }
                }
            }
        }

        Resolved(
            videoId = videoId,
            title = title,
            videoUrl = v.optString("url"),
            audioUrl = a.optString("url"),
            videoSize = v.optLong("contentLength", 0L),
            audioSize = a.optLong("contentLength", 0L),
            videoLabel = if (height > 0) "${height}p (avc1)" else "mp4 (avc1)",
            options = options.toList(),
        )
    }

    private const val VISIONOS_UA =
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"

    /** 远程功能开关：featureFlags["youtubeDownload"] 为 false 时禁止解析（默认允许）。 */
    private fun checkFeatureEnabled() {
        val flags = com.example.calm.core.RemoteConfig.currentOrDefault().featureFlags
        if (flags["youtubeDownload"] == false) {
            throw Exception("该功能暂不可用（服务调整中）")
        }
    }
}
