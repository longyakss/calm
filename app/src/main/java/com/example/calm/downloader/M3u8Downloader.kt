package com.example.calm.downloader

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Calm 弱网抗断流 m3u8 视频流下载器
 * - 兼容主播放列表（自动选取最高带宽子列表）
 * - 支持 #EXT-X-KEY AES-128 密钥解密（含 IV 缺省时按媒体序号推导）
 * - 4 并发下载切片，单片独立指数退避重试（1s→16s，最多 10 次）
 * - 切片落盘临时目录，已存在切片自动跳过，天然支持断点恢复
 * - 全部切片完成后顺序合并为完整 .mp4/.ts 文件
 */
class M3u8Downloader(private val client: OkHttpClient, private val cookie: String? = null) {

    /** HLS 加密描述 */
    private data class KeyInfo(val method: String, val keyUri: String?, val ivHex: String?)

    /** 单个 ts 切片 */
    private data class Segment(val index: Int, val url: String, val key: KeyInfo?, val mediaSequence: Long)

    companion object {
        private const val MAX_RETRIES = 10
        private const val PAUSE_SIGNAL = "PAUSE_REQUESTED"
    }

    /** 密钥缓存（同一密钥 URI 只拉取一次） */
    private val keyCache = HashMap<String, ByteArray>()

    /**
     * 下载 m3u8 并合并输出
     * @param onProgress 已完成切片数 / 总切片数 / 已下载字节
     * @param isStopped 暂停探测（返回 true 时抛出 PAUSE 信号，临时文件保留供恢复）
     */
    suspend fun downloadTo(
        playlistUrl: String,
        outFile: File,
        onProgress: suspend (doneSegs: Int, totalSegs: Int, downloadedBytes: Long) -> Unit,
        isStopped: () -> Boolean
    ) {
        val tempDir = File(outFile.parentFile, outFile.name + "_tmp")
        tempDir.mkdirs()

        // 1. 取主播放列表文本，再决定用哪个地址做相对 URI 的基准
        // 2026-12-05 MuMu 回归发现的真实缺陷：
        //   原实现把 resolveMediaPlaylist() 的返回值（类型是「文本」）当「URL」传给 httpGetText/parseSegments。
        //   只要清单里没有 #EXT-X-STREAM-INF（普通单层 m3u8 全是这种），mediaUrl 就是整段 m3u8 文本，
        //   切片相对 URI 无从 resolve，最终报 Expected URL scheme 'http' ... → 任务必然失败。
        // 现在：文本与基准地址分开返回；是子列表时基准换成子列表的真实地址。
        val resolved = resolvePlaylist(playlistUrl, isStopped)
        val mediaUrl = resolved.baseUrl
        val playlist = resolved.text
        val segments = parseSegments(mediaUrl, playlist)
        require(segments.isNotEmpty()) { "m3u8 中未解析到任何切片" }
        val total = segments.size

        // 2. 并发下载切片（单片独立重试，已有切片跳过实现断点恢复）
        val done = AtomicInteger(0)
        val bytes = AtomicLong(0)
        val semaphore = Semaphore(4) // 4 并发，弱网友好
        var lastReport = 0L
        coroutineScope {
            segments.forEach { seg ->
                launch(Dispatchers.IO) {
                    semaphore.acquire()
                    try {
                        if (isStopped()) throw IOException(PAUSE_SIGNAL)
                        val segFile = File(tempDir, String.format(Locale.US, "seg_%05d.ts", seg.index))
                        if (!segFile.exists() || segFile.length() == 0L) {
                            downloadSegment(seg, segFile, isStopped)
                        }
                        bytes.addAndGet(segFile.length())
                        val d = done.incrementAndGet()
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 500) {
                            lastReport = now
                            onProgress(d, total, bytes.get())
                        }
                    } finally {
                        semaphore.release()
                    }
                }
            }
        }
        if (isStopped()) throw IOException(PAUSE_SIGNAL)
        onProgress(total, total, bytes.get())

        // 3. 顺序合并切片为完整文件
        outFile.parentFile?.mkdirs()
        outFile.outputStream().use { out ->
            tempDir.listFiles()?.sortedBy { it.name }?.forEach { f ->
                f.inputStream().use { it.copyTo(out) }
            }
        }
        tempDir.deleteRecursively()
    }

    /** 播放列表解析结果：文本 + 相对 URI 的基准地址 */
    private data class PlaylistText(val text: String, val baseUrl: String)

    /**
     * 主播放列表：若含 #EXT-X-STREAM-INF 则递归选最高 BANDWIDTH 子列表（最多 3 层防环）。
     *
     * 返回**文本与基准地址**两部分：切片/KEY 的相对 URI 必须相对「子列表的真实地址」解析，
     * 不能相对清单内容本身。
     */
    private suspend fun resolvePlaylist(url: String, isStopped: () -> Boolean, depth: Int = 0): PlaylistText {
        val text = httpGetText(url, isStopped)
        if (!text.contains("#EXT-X-STREAM-INF") || depth >= 3) return PlaylistText(text, url)

        var bestBandwidth = -1L
        var bestUri: String? = null
        var pendingBandwidth = -1L
        text.lines().forEach { line ->
            val t = line.trim()
            when {
                t.startsWith("#EXT-X-STREAM-INF") -> {
                    pendingBandwidth = Regex("BANDWIDTH=(\\d+)").find(t)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                }
                t.isNotEmpty() && !t.startsWith("#") -> {
                    if (pendingBandwidth > bestBandwidth) {
                        bestBandwidth = pendingBandwidth
                        bestUri = resolveUrl(url, t)
                    }
                    pendingBandwidth = -1L
                }
            }
        }
        val child = bestUri ?: return PlaylistText(text, url)
        return resolvePlaylist(child, isStopped, depth + 1)
    }

    /** 解析媒体播放列表：切片 URL、AES-128 KEY、IV、媒体序号 */
    private fun parseSegments(mediaUrl: String, playlist: String): List<Segment> {
        val result = mutableListOf<Segment>()
        var curKey: KeyInfo? = null
        var mediaSequence = 0L
        playlist.lines().forEach { raw ->
            val line = raw.trim()
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    curKey = parseKeyTag(mediaUrl, line)
                }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    result.add(Segment(result.size, resolveUrl(mediaUrl, line), curKey, mediaSequence))
                    mediaSequence++
                }
            }
        }
        return result
    }

    /** 解析 #EXT-X-KEY:METHOD=AES-128,URI="...",IV=0x... */
    private fun parseKeyTag(mediaUrl: String, line: String): KeyInfo? {
        val attrs = line.substringAfter(":")
        val method = Regex("METHOD=([A-Za-z0-9-]+)").find(attrs)?.groupValues?.get(1) ?: "NONE"
        if (method == "NONE") return null
        val uri = Regex("URI=\"([^\"]+)\"").find(attrs)?.groupValues?.get(1)?.let { resolveUrl(mediaUrl, it) }
        val iv = Regex("IV=0x([0-9a-fA-F]+)").find(attrs)?.groupValues?.get(1)
        return KeyInfo(method, uri, iv)
    }

    /** 下载并解密单个切片（独立指数退避重试） */
    private suspend fun downloadSegment(seg: Segment, outFile: File, isStopped: () -> Boolean) {
        var attempt = 0
        while (true) {
            attempt++
            try {
                val raw = httpGetBytes(seg.url, isStopped)
                val data = if (seg.key != null && seg.key.method == "AES-128" && seg.key.keyUri != null) {
                    val key = fetchKey(seg.key.keyUri, isStopped)
                    val iv = seg.key.ivHex?.hexToBytes() ?: defaultIv(seg.mediaSequence)
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                    cipher.doFinal(raw)
                } else {
                    raw
                }
                outFile.parentFile?.mkdirs()
                outFile.writeBytes(data)
                return
            } catch (e: IOException) {
                if (isStopped() || e.message == PAUSE_SIGNAL) throw e
                if (attempt >= MAX_RETRIES) throw IOException("切片 ${seg.index} 重试 $attempt 次仍失败", e)
                delay(backoffDelayMs(attempt))
            }
        }
    }

    /** 拉取 AES-128 密钥（带缓存与重试） */
    private suspend fun fetchKey(keyUri: String, isStopped: () -> Boolean): ByteArray {
        keyCache[keyUri]?.let { return it }
        var attempt = 0
        while (true) {
            attempt++
            try {
                val key = httpGetBytes(keyUri, isStopped)
                keyCache[keyUri] = key
                return key
            } catch (e: IOException) {
                if (isStopped() || e.message == PAUSE_SIGNAL) throw e
                if (attempt >= MAX_RETRIES) throw IOException("密钥拉取失败：$keyUri", e)
                delay(backoffDelayMs(attempt))
            }
        }
    }

    /** 弱网指数退避：1s→2s→4s→8s→16s，封顶 16s */
    private fun backoffDelayMs(attempt: Int): Long =
        ((1L shl (attempt - 1)) * 1000L).coerceAtMost(16_000L)

    /** 拉取文本（播放列表） */
    private suspend fun httpGetText(url: String, isStopped: () -> Boolean): String =
        String(httpGetBytes(url, isStopped), Charsets.UTF_8)

    /** 拉取字节数据（复用 NetworkClient OkHttp，自动带 GitHub 镜像与 60s 超时） */
    private suspend fun httpGetBytes(url: String, isStopped: () -> Boolean): ByteArray =
        withRetries(url, isStopped) { resp ->
            resp.body?.bytes() ?: throw IOException("空响应体")
        }

    private suspend fun <T> withRetries(
        url: String,
        isStopped: () -> Boolean,
        block: suspend (okhttp3.Response) -> T
    ): T {
        var attempt = 0
        while (true) {
            attempt++
            if (isStopped()) throw IOException(PAUSE_SIGNAL)
            try {
                val request = Request.Builder().url(url)
                    .apply { cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
                    .build()
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
                    return block(resp)
                }
            } catch (e: IOException) {
                if (isStopped() || e.message == PAUSE_SIGNAL) throw e
                if (attempt >= MAX_RETRIES) throw IOException("请求失败：$url", e)
                delay(backoffDelayMs(attempt))
            }
        }
    }

    /** 相对地址 → 绝对地址 */
    private fun resolveUrl(baseUrl: String, child: String): String =
        try {
            URI(baseUrl).resolve(child).toString()
        } catch (e: Exception) {
            if (child.startsWith("http")) child else URI(baseUrl).resolve("./$child").toString()
        }

    /** IV 缺省时按 HLS 规范：媒体序号的 16 字节大端表示 */
    private fun defaultIv(mediaSequence: Long): ByteArray {
        val iv = ByteArray(16)
        var seq = mediaSequence
        for (i in 15 downTo 0) {
            iv[i] = (seq and 0xFF).toByte()
            seq = seq ushr 8
        }
        return iv
    }

    private fun String.hexToBytes(): ByteArray {
        val clean = if (length % 2 != 0) "0$this" else this
        return ByteArray(clean.length / 2) { i ->
            ((Character.digit(clean[i * 2], 16) shl 4) + Character.digit(clean[i * 2 + 1], 16)).toByte()
        }
    }
}
