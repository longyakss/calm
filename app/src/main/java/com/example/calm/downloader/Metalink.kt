package com.example.calm.downloader

import com.example.calm.NetworkClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader

/**
 * Metalink4 解析（aria2 同款能力，RFC 5854）：
 * 输入 .metalink/.meta4 文本 → 文件名 + 镜像 URL 列表（按 priority 排序）+ 可选哈希。
 * 解析结果直接喂给多镜像分段引擎。
 */
data class MetalinkFile(
    val fileName: String,
    val urls: List<String>,      // 已按 priority 排序
    val size: Long,              // 0=未知
    val hashSha256: String?,     // 完成后可校验（暂不强制）
)

object MetalinkParser {

    /** 解析 Metalink4 XML 文本；解析失败返回 null */
    fun parse(xml: String): List<MetalinkFile>? = runCatching {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))

        val files = mutableListOf<MetalinkFile>()
        var currentName: String? = null
        var currentUrls = mutableListOf<Pair<Int, String>>() // priority to url
        var currentPriority = 99
        var currentSize = 0L
        var currentHash: String? = null
        var text: StringBuilder? = null

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT) {
            when (eventType) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "file" -> {
                        currentName = parser.getAttributeValue(null, "name")
                        currentUrls = mutableListOf()
                        currentSize = 0L
                        currentHash = null
                    }
                    "url" -> {
                        currentPriority = parser.getAttributeValue(null, "priority")?.toIntOrNull() ?: 99
                        text = StringBuilder()
                    }
                    "size" -> text = StringBuilder()
                    "hash" -> {
                        if (parser.getAttributeValue(null, "type") == "sha-256") text = StringBuilder()
                    }
                }
                XmlPullParser.TEXT -> text?.append(parser.text)
                XmlPullParser.END_TAG -> when (parser.name) {
                    "url" -> {
                        val u = text?.toString()?.trim().orEmpty()
                        if (u.startsWith("http")) currentUrls.add(currentPriority to u)
                        text = null
                    }
                    "size" -> {
                        currentSize = text?.toString()?.trim()?.toLongOrNull() ?: 0L
                        text = null
                    }
                    "hash" -> {
                        currentHash = text?.toString()?.trim()
                        text = null
                    }
                    "file" -> {
                        val name = currentName ?: return@runCatching null
                        if (currentUrls.isNotEmpty()) {
                            files.add(
                                MetalinkFile(
                                    fileName = name,
                                    urls = currentUrls.sortedBy { it.first }.map { it.second }.distinct(),
                                    size = currentSize,
                                    hashSha256 = currentHash,
                                )
                            )
                        }
                        currentName = null
                    }
                }
            }
            eventType = parser.next()
        }
        files.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /**
     * 若 url 是 .metalink/.meta4 链接则下载并解析，返回展开结果；普通直链返回 null。
     * 调用方（DownloadManager.enqueueDownload）在 IO 线程内调用。
     */
    suspend fun expandIfMetalink(url: String, cookie: String?): Pair<String, List<MetalinkFile>>? {
        val lower = url.substringBefore('?').lowercase()
        if (!lower.endsWith(".metalink") && !lower.endsWith(".meta4")) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = okhttp3.Request.Builder()
                    .url(url)
                    .apply { cookie?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) } }
                    .build()
                NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string() ?: return@runCatching null
                    val files = parse(body) ?: return@runCatching null
                    url to files
                }
            }.getOrNull()
        }
    }
}
