package com.example.calm.browser

import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.calm.identity.IdentityManager
import com.example.calm.core.ThreadSafeDate
import java.text.SimpleDateFormat

/**
 * 嗅探到的资源
 * type: "video" | "audio" | "image" | "doc" | "link"
 * suggestedName: 智能生成的可读文件名（视频/音频/文档自动生成，如 《网页标题》_1080P.m3u8）
 */
data class SniffedResource(
    val url: String,
    val type: String,
    val title: String,
    val suggestedName: String? = null,
    val pageUrl: String = ""   // 所属页面 URL（嗅探面板按页面分组）
)

/** 网页控制台日志条目（level: LOG | WARN | ERROR | JS | HOOK） */
data class ConsoleLogEntry(val time: String, val level: String, val message: String)

/**
 * 单个浏览器标签页的实时状态（Compose 可观察）
 * WebView 实例随标签页保留，切换标签不丢页面状态
 */
class BrowserTab(val id: Long, val identityId: String = IdentityManager.activeIdCached) {
    var title: String by mutableStateOf("新标签页")
    var url: String by mutableStateOf("")
    var progress: Int by mutableStateOf(0)
    var canGoBack: Boolean by mutableStateOf(false)
    var canGoForward: Boolean by mutableStateOf(false)

    /** 本标签页已拦截的广告请求数（AdBlock 实时统计） */
    var adBlockedCount: Int by mutableIntStateOf(0)

    /** 密码表单填充提示进行中(功能清单 #10 防重复弹窗;页面加载时重置) */
    var autofillPrompting: Boolean = false

    /** 脚本注册的菜单命令（功能清单 #6 GM_registerMenuCommand 等价）:label to callbackId */
    val scriptMenuCommands: MutableList<Pair<String, String>> =
        java.util.concurrent.CopyOnWriteArrayList()

    /** WebView 尚未创建时暂存待加载地址 */
    var pendingUrl: String? = null

    /** 该标签页的 WebView 实例（首次显示时延迟创建） */
    var webView: WebView? = null

    /** 嗅探到的媒体资源列表 */
    val sniffed = mutableStateListOf<SniffedResource>()

    /** 网页 Console 日志列表 */
    val consoleLogs = mutableStateListOf<ConsoleLogEntry>()

    /** 本标签页访问过的主域列表（身份 Cookie 池备份依据） */
    val visitedHosts = mutableStateListOf<String>()

    /** 下载候选（页面加载自动扫描「下载/download」文本链接 + HEAD 探测分类） */
    val downloadCandidates = mutableStateListOf<DownloadCandidate>()
}

/**
 * 多标签页与媒体嗅探状态管理器
 */
class BrowserTabManager {

    val tabs = mutableStateListOf<BrowserTab>()
    var currentTabId: Long by mutableStateOf(-1L)
    var desktopMode: Boolean by mutableStateOf(false)

    /** 待销毁的 WebView（对应已关闭标签页），由容器在切换时统一释放，避免内存泄漏 */
    internal val doomedWebViews = mutableListOf<WebView>()

    private var idSeed = 0L

    fun newTab(loadUrl: String? = null, identityId: String? = null, switchTo: Boolean = true): BrowserTab {
        val tab = BrowserTab(++idSeed, identityId ?: IdentityManager.activeIdCached)
        if (loadUrl != null) tab.pendingUrl = loadUrl
        tabs.add(tab)
        if (switchTo) currentTabId = tab.id
        return tab
    }

    fun closeTab(id: Long) {
        val tab = tabs.firstOrNull { it.id == id } ?: return
        if (id == currentTabId) {
            val idx = tabs.indexOf(tab)
            val next = tabs.getOrNull(idx + 1) ?: tabs.getOrNull(idx - 1)
            currentTabId = next?.id ?: -1L
        }
        tabs.remove(tab)
        tab.webView?.let { doomedWebViews.add(it) }
        tab.webView = null
        // 关掉最后一个标签页时补一个空白标签，否则 currentTab 为 null、内容区空白且底栏前进后退全灰，
        // 用户只能靠主页键绕出去。这里保证任何时候至少有一个标签。
        if (tabs.isEmpty()) newTab()
    }

    fun switchTo(id: Long) {
        if (tabs.any { it.id == id }) currentTabId = id
    }

    fun currentTab(): BrowserTab? = tabs.firstOrNull { it.id == currentTabId }

    /** 指定身份下全部标签页访问过的主域并集（Cookie 池备份范围） */
    fun hostsOfIdentity(identityId: String): List<String> =
        tabs.filter { it.identityId == identityId }.flatMap { it.visitedHosts.toList() }

    /** 按各标签页所属身份应用 UA */
    fun applyIdentityUa(identityId: String, ua: String) {
        tabs.filter { it.identityId == identityId }.forEach { tab ->
            runCatching { tab.webView?.settings?.userAgentString = ua }
        }
    }

    /** 在指定标签加载地址（WebView 未创建时挂起待加载） */
    fun loadInTab(tab: BrowserTab, url: String, displayTitle: String? = null) {
        tab.url = url
        if (displayTitle != null) tab.title = displayTitle
        tab.progress = 0
        val web = tab.webView
        if (web != null) {
            web.loadUrl(url)
        } else {
            tab.pendingUrl = url
        }
    }

    /** 桌面 / 手机 UA 全局切换 */
    fun toggleDesktopMode() {
        desktopMode = !desktopMode
    }

    /** 嗅探资源去重添加（上限 200 条），并自动生成智能文件名 */
    fun addSniffed(tab: BrowserTab, resource: SniffedResource) {
        if (tab.sniffed.any { it.url == resource.url }) return
        var named = resource
        if (resource.type in setOf("video", "audio", "doc") && resource.suggestedName == null) {
            named = resource.copy(suggestedName = suggestName(tab, resource))
        }
        if (tab.sniffed.size >= 200) tab.sniffed.removeAt(0)
        tab.sniffed.add(named)
        if (resource.type == "video") android.util.Log.i("CalmVid", "sniffed video: " + resource.url.take(500))
        // blob: 播放待接管：视频直链嗅探到即决策弹窗（YouTube→embed；其它→直链；忽略纯音频防黑屏）
        if (com.example.calm.media.FloatingVideo.awaitingBlob &&
            resource.type == "video"
        ) {
            tryBlobPopup(
                tab, this, resource.url, named.suggestedName ?: tab.title
            )
        }
    }

    /**
     * 视频等资源智能重命名：结合网页标题 + 分辨率/序号
     * 例：《我的网页》_1080P.m3u8 / 《我的网页》_视频2.mp4
     */
    private fun suggestName(tab: BrowserTab, resource: SniffedResource): String {
        // 优先用 URL 自带的 title/filename/name 参数（YouTube 等 CDN 直链常带原始标题）
        val fromUrlParam = runCatching {
            val uri = android.net.Uri.parse(resource.url)
            listOf("title", "filename", "name", "file").firstNotNullOfOrNull { key ->
                uri.getQueryParameter(key)?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()?.let { raw ->
            runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: raw
        }

        val base = fromUrlParam
            ?: resource.title.ifBlank {
                resource.url.substringBefore('?').substringAfterLast('/')
            }
            // 剥掉站点后缀（如 "- YouTube"），播放中的页面标题即视频名
            .replace(Regex("\\s*[-–|]\\s*(YouTube|Bilibili|哔哩哔哩|bilibili)\\s*$"), "")
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .take(30)
            .ifBlank { "资源" }
        val ext = resource.url.substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.length in 1..5 && it !in setOf("php", "html", "aspx", "jsp") }
            ?: when (resource.type) {
                "video" -> "mp4"
                "audio" -> "mp3"
                else -> "pdf"
            }
        // URL 中的分辨率特征（1080P / 720p 等）
        val resolution = Regex("(\\d{3,4}[pPkK])").find(resource.url)?.groupValues?.get(1)?.lowercase()
        val count = tab.sniffed.count { it.title == resource.title && it.type == resource.type } + 1
        val typeLabel = when (resource.type) {
            "video" -> "视频"
            "audio" -> "音频"
            "doc" -> "文档"
            else -> ""
        }
        return when {
            resolution != null -> "《$base》_$resolution.$ext"
            count > 1 -> "《$base》_${typeLabel}$count.$ext"
            else -> "《$base》.$ext"
        }
    }

    /** 控制台日志追加（上限 500 条） */
    fun addConsole(tab: BrowserTab, entry: ConsoleLogEntry) {
        if (tab.consoleLogs.size >= 500) tab.consoleLogs.removeAt(0)
        tab.consoleLogs.add(entry)
    }

    companion object {
        // 原为共享 SimpleDateFormat：onConsoleMessage(主线程) 与 JS 桥线程并发调用会崩，
        // 改用 ThreadSafeDate（每线程独立实例）
        fun now(): String = ThreadSafeDate.nowHhmmss()
    }
}

/**
 * blob 播放弹窗决策（异步读页面真实 location.href）：
 * - YouTube videoId 存在 → 小窗用官方 embed 播放器
 * - 否则有直链 → 直链弹窗；否则置 awaitingBlob 等嗅探
 */
fun tryBlobPopup(tab: BrowserTab, manager: BrowserTabManager, directUrl: String?, title: String) {
    val decide: (String) -> Unit = { pageUrl ->
        val videoId = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(pageUrl)?.groupValues?.get(1)
            ?: Regex("/shorts/([A-Za-z0-9_-]{11})").find(pageUrl)?.groupValues?.get(1)
        pauseWebVideos(tab)
        android.util.Log.i("CalmVid", "blob popup pageUrl=${pageUrl.take(60)} videoId=$videoId direct=${directUrl?.take(40)}")
        if (videoId != null) {
            com.example.calm.media.FloatingVideo.awaitingBlob = false
            // YouTube 无直链：浮出播放图标，点击后走 embed 小窗（Alook 式，不自动弹窗）
            com.example.calm.media.WebVideoBadge.showEmbed(
                "https://m.youtube.com/watch?v=$videoId", pageUrl, title
            )
        } else if (directUrl != null) {
            com.example.calm.media.FloatingVideo.awaitingBlob = false
            com.example.calm.media.WebVideoBadge.showDirect(directUrl, title)
        } else {
            com.example.calm.media.FloatingVideo.awaitingBlob = true
        }
    }
    val web = tab.webView
    if (web == null) {
        decide(tab.url)
    } else {
        web.evaluateJavascript("location.href") { json ->
            runCatching {
                val pageUrl = org.json.JSONTokener(json ?: "\"\"").nextValue()?.toString() ?: tab.url
                decide(pageUrl)
            }.onFailure { decide(tab.url) }
        }
    }
}
