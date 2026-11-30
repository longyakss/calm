package com.example.calm.browser

import com.example.calm.ui.icons.CalmIcons

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons


import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.calm.NetworkClient
import com.example.calm.core.Formatters
import coil.compose.AsyncImage
import com.example.calm.downloader.DownloadManager
import com.example.calm.downloader.BilibiliResolver
import com.example.calm.downloader.YouTubeResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONTokener
import java.io.IOException

/**
 * 资源嗅探面板：五分类 Tab（视频/音频/图片/文档/链接）
 * - 前四类来自 shouldInterceptRequest 网络请求拦截（含安装包）
 * - 「链接」主动注入 JS 扫描 DOM 下载直链（含官网安装包 / 带 download 属性 / 文本含"下载"的链接）
 * - 图片条目：超小缩略图 + 像素尺寸 + 文件大小（HEAD/Range 探测），无链接无标题噪音
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ResourceSnifferSheet(
    manager: BrowserTabManager,
    onDismiss: () -> Unit,
    onPlay: (SniffedResource) -> Unit
) {
    val context = LocalContext.current
    val tab = manager.currentTab()
    val scope = rememberCoroutineScope()
    var tabIndex by remember { mutableStateOf(0) }
    var renameTarget by remember { mutableStateOf<SniffedResource?>(null) }
    // 批量选择：全选 + 下载所选（音/视频/文档 Tab）
    var selectMode by remember { mutableStateOf(false) }
    var selectedUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var linkResources by remember { mutableStateOf<List<SniffedResource>>(emptyList()) }
    var linkScanning by remember { mutableStateOf(false) }
    var imageMeta by remember { mutableStateOf<Map<String, ImageMeta>>(emptyMap()) }
    var mediaSize by remember { mutableStateOf<Map<String, String>>(emptyMap()) } // 音视频文件大小

    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    /** 深度探测：模拟点击「下载」按钮 + 派发合成 play 事件；捕获直链静默归入下载候选（不弹窗不真下载） */
    var deepProbeRunning by remember { mutableStateOf(false) }
    fun deepProbe() {
        val webView = tab?.webView
        if (webView == null) {
            toast("请先打开网页")
            return
        }
        val tabId = tab.id
        DownloadLinkScanner.DeepProbeState.start(tabId)
        deepProbeRunning = true
        toast("深度探测中：模拟点击下载按钮 / 扫描媒体直链…")
        var windowMs = 12_000L
        webView.evaluateJavascript(DownloadLinkScanner.DEEP_CLICK_JS) { res ->
            // JS 返回 {dl:点击数, audio:待探测音频数}：音频按 140ms/条 限速 load()，据此延长探测窗口
            runCatching {
                val json = org.json.JSONObject(
                    org.json.JSONTokener(res.trimEnd()).nextValue().toString()
                )
                val audio = json.optInt("audio", 0)
                if (audio > 0) {
                    windowMs = (20_000L + audio * 140L).coerceAtMost(330_000L)
                    toast("深度探测中：模拟点击下载按钮 / 探测 $audio 条音频…")
                }
            }.onFailure { android.util.Log.w("ResourceSniffer", "deep probe result parse: $res") }
        }
        // 探测窗口过后自动结束并汇总
        scope.launch {
            kotlinx.coroutines.delay(windowMs)
            val count = DownloadLinkScanner.DeepProbeState.finish(tabId)
            deepProbeRunning = false
            if (count != null) {
                toast(if (count > 0) "深度探测结束：捕获 $count 条直链，见「链接」等 Tab" else "深度探测结束：未发现新直链")
            }
        }
    }

    /** 下载候选 → 嗅探资源：仅 视频/音频/图片/文档 进各自 Tab，其余（安装包/压缩包/下载/链接）一律归「链接」Tab */
    fun candidateToResource(c: DownloadCandidate): SniffedResource {
        val type = when (c.typeLabel) {
            "视频" -> "video"
            "音频" -> "audio"
            "图片" -> "image"
            "文档" -> "doc"
            else -> "link"
        }
        return SniffedResource(c.url, type, c.name)
    }

    fun scanPageLinks() {
        val webView = tab?.webView
        if (webView == null) {
            toast("请先打开网页")
            return
        }
        linkScanning = true
        webView.evaluateJavascript(LINK_SCAN_JS) { json ->
            val parsed = runCatching {
                val raw = JSONTokener(json ?: "null").nextValue().toString()
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val u = o.optString("u")
                    if (u.isBlank()) null else SniffedResource(u, "link", o.optString("t"))
                }
            }.getOrDefault(emptyList())
            linkResources = parsed
            linkScanning = false
        }
    }

    // 图片元信息探测（尺寸 + 大小）
    val imageUrls = tab?.sniffed?.filter { it.type == "image" }?.map { it.url } ?: emptyList()
    LaunchedEffect(tabIndex, imageUrls) {
        if (tabIndex == 2 && imageUrls.isNotEmpty() && imageUrls.size > imageMeta.size) {
            imageMeta = withContext(Dispatchers.IO) { probeImageMeta(imageUrls.take(30)) }
        }
    }

    fun defaultName(resource: SniffedResource): String =
        resource.suggestedName
            ?: resource.url.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }
            ?: "download"

    /** 批量入队：每条 URL 独立取 Cookie，文件名用默认规则 */
    fun enqueueBatch(items: List<SniffedResource>) {
        if (items.isEmpty()) { toast("未选择任何资源"); return }
        for (r in items) {
            val cookie = runCatching {
                android.webkit.CookieManager.getInstance().getCookie(r.url)
            }.getOrNull()
            DownloadManager.enqueueDownload(r.url, defaultName(r), cookie = cookie)
        }
        toast("已加入下载队列 ${items.size} 项")
        selectedUrls = emptySet()
        selectMode = false
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "资源嗅探",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                // 深度探测常驻标题右侧（原来藏在「链接」Tab 里，语音类页面不好找）
                TextButton(onClick = { deepProbe() }, enabled = !deepProbeRunning) {
                    Text(if (deepProbeRunning) "探测中…" else "深度探测", fontSize = 12.sp)
                }
            }
            Text(
                text = tab?.title?.takeIf { it.isNotBlank() } ?: "当前标签页",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
            )

            // YouTube 页面：VISIONOS 解析候选（双流合并下载，绕过 SABR 限制）
            val ytUrl = tab?.url ?: ""
            var ytResolved by remember(ytUrl) { mutableStateOf<YouTubeResolver.Resolved?>(null) }
            var ytError by remember(ytUrl) { mutableStateOf<String?>(null) }
            LaunchedEffect(ytUrl) {
                ytResolved = null
                ytError = null
                val web = tab?.webView ?: return@LaunchedEffect
                // SPA 注意：tab.url 可能滞后，读页面实时 location.href
                web.evaluateJavascript("location.href") { json ->
                    runCatching {
                        val pageUrl = org.json.JSONTokener(json ?: "\"\"").nextValue()?.toString() ?: ""
                        val vid = YouTubeResolver.videoIdFrom(pageUrl) ?: return@runCatching
                        val ytCookie = runCatching {
                            android.webkit.CookieManager.getInstance().getCookie("https://www.youtube.com")
                        }.getOrNull()
                        scope.launch {
                            runCatching { YouTubeResolver.resolve(vid, ytCookie) }
                                .onSuccess { ytResolved = it }
                                .onFailure { ytError = it.message ?: "解析失败" }
                        }
                    }
                }
            }
            ytError?.let { err ->
                Text(
                    text = "YouTube 解析失败：$err",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            ytResolved?.let { yt ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(10.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = yt.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "YouTube 视频解析 · 选择清晰度下载（音视频自动合并）",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                    // 画质列表：每行清晰度+大小+独立下载
                    yt.options.forEach { opt ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = opt.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.width(110.dp)
                            )
                            Text(
                                text = if (opt.size > 0) Formatters.bytes(opt.size, zero = "—") else "大小探测中",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                DownloadManager.enqueueYouTubeDownload(yt, opt)
                                toast("已加入下载队列：${opt.label}（自动合并音频）")
                            }) { Text("下载", fontSize = 12.sp) }
                        }
                    }
                    if (yt.options.size > 1) {
                        Text(
                            text = "注：下载为纯视频流 + 音频流自动合并，文件稍大于原始视频",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(horizontal = 10.dp)
                        )
                    }
                }
            }

            // B 站页面：HTML5 直链解析候选（单文件 mp4，免合并）
            var biliResolved by remember(ytUrl) { mutableStateOf<BilibiliResolver.Resolved?>(null) }
            var biliError by remember(ytUrl) { mutableStateOf<String?>(null) }
            LaunchedEffect(ytUrl) {
                biliResolved = null
                biliError = null
                val web = tab?.webView ?: return@LaunchedEffect
                web.evaluateJavascript("location.href") { json ->
                    runCatching {
                        val pageUrl = org.json.JSONTokener(json ?: "\"\"").nextValue()?.toString() ?: ""
                        if (!BilibiliResolver.isBilibiliPage(pageUrl)) return@runCatching
                        scope.launch {
                            runCatching { BilibiliResolver.resolve(pageUrl) }
                                .onSuccess { biliResolved = it }
                                .onFailure { biliError = it.message ?: "解析失败" }
                        }
                    }
                }
            }
            biliResolved?.let { bili ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(10.dp)) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bili.title,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "B站视频 · ${bili.qualityLabel} · ${Formatters.bytes(bili.size, zero = "—")}",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Button(onClick = {
                            DownloadManager.enqueueBilibiliDownload(bili)
                            toast("已加入下载队列")
                        }) { Text("下载", fontSize = 12.sp) }
                    }
                }
            }

            // 五分类 Tab
            TabRow(selectedTabIndex = tabIndex) {
                val labels = listOf("视频", "音频", "图片", "文档", "链接")
                labels.forEachIndexed { index, label ->
                    Tab(
                        selected = tabIndex == index,
                        onClick = {
                            tabIndex = index
                            if (index == 4 && linkResources.isEmpty()) scanPageLinks()
                        },
                        text = {
                            val count = when (index) {
                                0 -> tab?.sniffed?.count { it.type == "video" } ?: 0
                                1 -> tab?.sniffed?.count { it.type == "audio" } ?: 0
                                2 -> tab?.sniffed?.count { it.type == "image" } ?: 0
                                3 -> tab?.sniffed?.count { it.type == "doc" } ?: 0
                                else -> {
                    val captured = tab?.sniffed?.filter { it.type == "link" } ?: emptyList()
                    val scanned = linkResources.filter { lr -> captured.none { c -> c.url == lr.url } }
                    val candidates = tab?.downloadCandidates?.size ?: 0
                    candidates + captured.size + scanned.size
                }
                }
                            Text(if (count > 0) "$label $count" else label)
                        }
                    )
                }
            }

            // 链接 Tab 操作条：重新扫描 + 深度探测（模拟点击，URL 经钩子回传）
            if (tabIndex == 4) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(onClick = { scanPageLinks() }, enabled = !linkScanning) {
                        Text(if (linkScanning) "扫描中…" else "重新扫描", fontSize = 12.sp)
                    }
                }
            }

            // 音/视频/文档 Tab：批量选择操作条（全选 / 下载所选）
            if (tabIndex in 0..3) {
                val resCount = tab?.sniffed?.count {
                    (tabIndex == 0 && it.type == "video") ||
                        (tabIndex == 1 && it.type == "audio") ||
                        (tabIndex == 2 && it.type == "image") ||
                        (tabIndex == 3 && it.type == "doc")
                } ?: 0
                if (resCount > 0) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (!selectMode) {
                            TextButton(onClick = {
                                selectMode = true
                                selectedUrls = emptySet()
                            }) { Text("全选", fontSize = 12.sp) }
                        } else {
                            TextButton(onClick = { selectMode = false; selectedUrls = emptySet() }) {
                                Text("退出选择", fontSize = 12.sp)
                            }
                            TextButton(onClick = {
                                val all = tab?.sniffed?.filter {
                                    (tabIndex == 0 && it.type == "video") ||
                                        (tabIndex == 1 && it.type == "audio") ||
                                        (tabIndex == 2 && it.type == "image") ||
                                        (tabIndex == 3 && it.type == "doc")
                                } ?: emptyList()
                                selectedUrls = if (selectedUrls.size >= all.size) emptySet() else all.map { it.url }.toSet()
                            }) {
                                Text(if (selectedUrls.size >= resCount && resCount > 0) "取消全选" else "全选", fontSize = 12.sp)
                            }
                            TextButton(
                                enabled = selectedUrls.isNotEmpty(),
                                onClick = {
                                    val items = tab?.sniffed?.filter { it.url in selectedUrls } ?: emptyList()
                                    enqueueBatch(items)
                                }
                            ) { Text("下载所选(${selectedUrls.size})", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            // 下载候选按类型分流：媒体类进各自 Tab，「链接」Tab 只留 link/doc 类候选
            val candidateResources = tab?.downloadCandidates?.map { candidateToResource(it) } ?: emptyList()
            // YouTube 解析卡片接管后，隐藏 SABR 分块流噪音条目（无清晰度/大小且不可直载）
            val isYtResolved = ytResolved != null
            val resources: List<SniffedResource> = when (tabIndex) {
                0 -> (tab?.sniffed?.filter { it.type == "video" } ?: emptyList())
                    .filter { !isYtResolved || !it.url.contains("videoplayback") } +
                    candidateResources.filter { it.type == "video" }
                1 -> (tab?.sniffed?.filter { it.type == "audio" } ?: emptyList())
                    .filter { !isYtResolved || !it.url.contains("videoplayback") } +
                    candidateResources.filter { it.type == "audio" }
                2 -> (tab?.sniffed?.filter { it.type == "image" } ?: emptyList()) +
                    candidateResources.filter { it.type == "image" }
                3 -> (tab?.sniffed?.filter { it.type == "doc" } ?: emptyList()) +
                    candidateResources.filter { it.type == "doc" }
                else -> {
                    // 原实现用嵌套 none{} 判重：O(scanned × (captured + candidates))。
                    // 改为先收集已存在 URL 的 Set，再做一次过滤，降为 O(n + m)。
                    val mediaTypes = setOf("video", "audio", "image")
                    val linkCandidates = candidateResources.filter { it.type !in mediaTypes }
                    val captured = tab?.sniffed?.filter { it.type == "link" } ?: emptyList()
                    val existingUrls = HashSet<String>(captured.size + linkCandidates.size)
                    captured.mapTo(existingUrls) { it.url }
                    linkCandidates.mapTo(existingUrls) { it.url }
                    val scanned = linkResources.filterNot { it.url in existingUrls }
                    linkCandidates + scanned + captured
                }
            }
            val resourcesSignature = resources.map { it.url }

            // 音视频文件大小探测（HEAD Content-Length，异步逐个）
            LaunchedEffect(tabIndex, resourcesSignature) {
                if (tabIndex == 0 || tabIndex == 1) {
                    resourcesSignature.forEach { url ->
                        launch {
                            val size = withContext(Dispatchers.IO) { probeMediaSize(url) }
                            if (size.isNotBlank()) mediaSize = mediaSize + (url to size)
                        }
                    }
                }
                // 下载候选已带 HEAD 探测的大小，直接填表
                if (tabIndex == 4) {
                    tab?.downloadCandidates?.forEach { c ->
                        if (c.sizeText.isNotBlank()) mediaSize = mediaSize + (c.url to c.sizeText)
                    }
                }
            }

            if (resources.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when {
                            tabIndex == 4 && linkScanning -> "正在扫描页面下载链接…"
                            tabIndex == 4 -> "未发现下载直链\n可在页面点击下载按钮后再扫描"
                            else -> "尚未嗅探到资源\n播放网页中的视频/音频后自动记录"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            } else {
                // 每次进入新页面嗅探即清空重来，列表平铺展示当前页面资源
                LazyColumn(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (tabIndex == 4) {
                        // 链接 Tab：平铺（下载候选优先）
                        items(resources, key = { it.url }) { resource ->
                            ResourceItemRow(
                                resource = resource,
                                sizeText = mediaSize[resource.url] ?: "",
                                onPlay = { onPlay(resource) },
                                onDownload = { renameTarget = resource }
                            )
                        }
                    } else {
                        items(resources, key = { it.url }) { resource ->
                            if (tabIndex == 2) {
                                ImageResourceRow(
                                    resource = resource,
                                    meta = imageMeta[resource.url],
                                    onDownload = { renameTarget = resource }
                                )
                            } else {
                                val selectable = selectMode && tabIndex in 0..3
                                ResourceItemRow(
                                    resource = resource,
                                    sizeText = mediaSize[resource.url] ?: "",
                                    selected = if (selectable) resource.url in selectedUrls else null,
                                    onToggle = if (selectable) { {
                                        selectedUrls = if (resource.url in selectedUrls)
                                            selectedUrls - resource.url else selectedUrls + resource.url
                                    } } else null,
                                    onPlay = { onPlay(resource) },
                                    onDownload = { renameTarget = resource }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 下载确认弹窗（支持手动微调文件名）
    renameTarget?.let { resource ->
        var name by remember(resource.url) { mutableStateOf(defaultName(resource)) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("下载资源") },
            text = {
                Column {
                    Text(
                        text = resource.url,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("文件名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    // 携带页面 Cookie（YouTube 等站点的直链需要登录态/时效签名）
                    val cookie = runCatching {
                        android.webkit.CookieManager.getInstance().getCookie(resource.url)
                    }.getOrNull()
                    DownloadManager.enqueueDownload(
                        resource.url,
                        name.trim().ifBlank { null },
                        cookie = cookie
                    )
                    toast("已加入下载队列")
                    renameTarget = null
                }) { Text("开始下载") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            }
        )
    }
}

// ================= 图片资源行：缩略图 + 尺寸/大小 =================
@Composable
private fun ImageResourceRow(
    resource: SniffedResource,
    meta: ImageMeta?,
    onDownload: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(10.dp)
        ) {
            // 超小缩略图
            AsyncImage(
                model = resource.url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meta?.dimension ?: "图片",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = meta?.size ?: "…",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            IconButton(onClick = onDownload) {
                Icon(CalmIcons.Download, contentDescription = "下载", Modifier.size(20.dp))
            }
        }
    }
}

private data class ImageMeta(val dimension: String, val size: String)

/** HEAD 探测音视频文件大小 */
private suspend fun probeMediaSize(url: String): String = withContext(Dispatchers.IO) {
    runCatching {
        NetworkClient.okHttpClient.newCall(Request.Builder().url(url).head().build()).execute().use { resp ->
            val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
            if (len > 0) Formatters.bytes(len, zero = "—") else ""
        }
    }.getOrDefault("")
}

/** 探测图片尺寸与文件大小（HEAD 取大小 + Range 前段解析像素尺寸） */
private suspend fun probeImageMeta(urls: List<String>): Map<String, ImageMeta> =
    withContext(Dispatchers.IO) {
        val result = java.util.concurrent.ConcurrentHashMap<String, ImageMeta>()
        val semaphore = Semaphore(4)
        val jobs = urls.map { url ->
            launch {
                semaphore.acquire()
                try {
                    val client = NetworkClient.okHttpClient
                    // 1. HEAD 拿文件大小
                    var sizeBytes: Long = -1
                    runCatching {
                        client.newCall(Request.Builder().url(url).head().build()).execute().use { resp ->
                            sizeBytes = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                        }
                    }
                    // 2. Range 取前 96KB 解析像素尺寸
                    if (!result.containsKey(url)) {
                        runCatching {
                            val request = Request.Builder().url(url)
                                .header("Range", "bytes=0-98303")
                                .build()
                            client.newCall(request).execute().use { resp ->
                                val bytes = resp.body?.let { body ->
                                    val buf = ByteArray(98_304)
                                    var off = 0
                                    val stream = body.byteStream()
                                    while (off < buf.size) {
                                        val n = stream.read(buf, off, buf.size - off)
                                        if (n <= 0) break
                                        off += n
                                    }
                                    buf.copyOf(off)
                                }
                                if (bytes != null) {
                                    val dim = parseImageDimensions(bytes)
                                    if (dim != null) {
                                        result[url] = ImageMeta(
                                            dimension = "${dim.first}×${dim.second}",
                                            size = if (sizeBytes > 0) Formatters.bytes(sizeBytes, zero = "—") else "—"
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!result.containsKey(url)) {
                        result[url] = ImageMeta(
                            dimension = "—",
                            size = if (sizeBytes > 0) Formatters.bytes(sizeBytes, zero = "—") else "—"
                        )
                    }
                } finally {
                    semaphore.release()
                }
            }
        }
        jobs.forEach { it.join() }
        result.toMap()
    }

/** 从图片文件头解析像素尺寸（PNG / GIF / JPEG / WebP-VP8X） */
private fun parseImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
    if (bytes.size < 24) return null
    // PNG: IHDR 宽高在 16..24（大端）
    if (bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte()) {
        val w = ((bytes[16].toInt() and 0xFF) shl 24) or ((bytes[17].toInt() and 0xFF) shl 16) or
            ((bytes[18].toInt() and 0xFF) shl 8) or (bytes[19].toInt() and 0xFF)
        val h = ((bytes[20].toInt() and 0xFF) shl 24) or ((bytes[21].toInt() and 0xFF) shl 16) or
            ((bytes[22].toInt() and 0xFF) shl 8) or (bytes[23].toInt() and 0xFF)
        return w to h
    }
    // GIF: 6..10 小端
    if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
        val w = (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8)
        val h = (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8)
        return w to h
    }
    // WebP
    if (bytes[0] == 'R'.code.toByte() && bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()) {
        when {
            bytes[12] == 'V'.code.toByte() && bytes[13] == 'P'.code.toByte() && bytes[14] == 'X'.code.toByte() -> {
                val w = 1 + ((bytes[24].toInt() and 0xFF) or ((bytes[25].toInt() and 0xFF) shl 8) or ((bytes[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[27].toInt() and 0xFF) or ((bytes[28].toInt() and 0xFF) shl 8) or ((bytes[29].toInt() and 0xFF) shl 16))
                return w to h
            }
            bytes[12] == 'V'.code.toByte() && bytes[13] == 'P'.code.toByte() && bytes[14] == '8'.code.toByte() -> {
                // VP8/VP8L 简化：跳过
            }
        }
    }
    // JPEG: 扫描 SOF0/1/2 标记
    if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
        var i = 2
        while (i + 9 < bytes.size) {
            if (bytes[i] != 0xFF.toByte()) { i++; continue }
            val marker = bytes[i + 1].toInt() and 0xFF
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                val h = ((bytes[i + 5].toInt() and 0xFF) shl 8) or (bytes[i + 6].toInt() and 0xFF)
                val w = ((bytes[i + 7].toInt() and 0xFF) shl 8) or (bytes[i + 8].toInt() and 0xFF)
                return w to h
            }
            val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
            if (len <= 0) return null
            i += 2 + len
        }
    }
    return null
}

/** 分辨率解析：quality/resolution/size 参数 → YouTube itag 映射 → 路径特征（如 1080P） */
private fun sniffResolution(url: String): String? {
    // 1) 显式参数
    runCatching {
        val uri = android.net.Uri.parse(url)
        listOf("quality_label", "quality", "resolution", "qualityLabel").forEach { key ->
            uri.getQueryParameter(key)?.let { q ->
                if (q.contains("p") || q.contains("x") || q.matches(Regex("\\d{3,4}"))) {
                    return q.uppercase().removeSuffix("PP").let { if (it.endsWith("P") || it.contains("x")) it else "${it}p" }
                }
            }
        }
        // size=1920x1080
        uri.getQueryParameter("size")?.let { s ->
            if (s.matches(Regex("\\d+x\\d+"))) return s
        }
        // 2) YouTube itag 映射（视频）
        uri.getQueryParameter("itag")?.toIntOrNull()?.let { itag ->
            return itagResolutions[itag]
        }
    }
    // 3) 路径/全 URL 特征 1080P / 720p
    return Regex("(\\d{3,4}[pPkK])").find(url)?.groupValues?.get(1)?.uppercase()
        ?.replace("K", "k")?.let { if (it.endsWith("k")) it else it }
}

private val itagResolutions = mapOf(
    17 to "144p", 18 to "360p", 22 to "720p", 36 to "240p", 37 to "1080p",
    135 to "480p", 136 to "720p", 137 to "1080p", 138 to "2160p",
    160 to "144p", 242 to "240p", 243 to "360p", 244 to "480p",
    247 to "720p", 248 to "1080p", 271 to "1440p", 278 to "144p",
    298 to "720p", 299 to "1080p", 308 to "1440p", 315 to "2160p",
    394 to "144p", 395 to "240p", 396 to "360p", 397 to "480p",
    398 to "720p", 399 to "1080p", 400 to "1440p", 402 to "2160p"
)

/** 页面分组标签：取最后两级路径（如 youtube.com/shorts/xxx → shorts/xxx），根页面取域名 */
private fun shortPageLabel(pageUrl: String): String {
    if (pageUrl.isBlank()) return "未知页面"
    return runCatching {
        val uri = android.net.Uri.parse(pageUrl)
        val host = uri.host ?: pageUrl
        val segs = uri.pathSegments?.filter { it.isNotBlank() } ?: emptyList()
        if (segs.isEmpty()) host
        else host + "/" + segs.takeLast(2).joinToString("/")
    }.getOrDefault(pageUrl.take(40))
}


// ================= 链接扫描脚本（含官网安装包增强） =================
private const val LINK_SCAN_JS =
    "javascript:(function(){" +
        "var seen={};" +
        "function push(u,t){if(u&&u.indexOf('http')===0&&!seen[u]){seen[u]=1;out.push({u:u,t:(t||'').trim().substring(0,60)});}}" +
        "var out=[];" +
        "var links=document.querySelectorAll('a[href]');" +
        "for(var i=0;i<links.length;i++){" +
        "var a=links[i];var href=a.href||'';" +
        "if(!href||href.indexOf('http')!==0)continue;" +
        "var hasDl=a.hasAttribute('download');" +
        "var extMatch=/\\.(apk|exe|dmg|ipa|zip|rar|7z|msi|gz|torrent)(\\?|#|$)/i.test(href);" +
        "var text=(a.textContent||'').trim();" +
        "if(hasDl||extMatch){push(href,text);continue;}" +
        "if(/下载|download/i.test(text)&&/game|client|pkg|dl|download/i.test(href)){push(href,text);}" +
        "}" +
        "return JSON.stringify(out.slice(0,60));" +
        "})();"

// ================= 非图片资源行 =================
@Composable
private fun ResourceItemRow(
    resource: SniffedResource,
    sizeText: String,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
    selected: Boolean? = null,
    onToggle: (() -> Unit)? = null
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .let { m -> if (onToggle != null) m.clickable { onToggle() } else m }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // 选择模式：顶部勾选行
            if (selected != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    androidx.compose.material3.Checkbox(
                        checked = selected,
                        onCheckedChange = { onToggle?.invoke() }
                    )
                    Text(
                        if (selected) "已选" else "未选",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            val ext = resource.url.substringBefore('?').substringAfterLast('.').lowercase()
            // 分辨率：URL quality/resolution 参数 → itag 映射 → 路径特征，三级解析
            val resolution = remember(resource.url) { sniffResolution(resource.url) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        ext in setOf("apk", "exe", "dmg", "ipa", "msi") -> "安装包"
                        ext in setOf("zip", "rar", "7z", "gz", "tar", "torrent") -> "压缩包"
                        resource.type == "doc" -> "文档"
                        resource.url.substringBefore('?').contains(".m3u8") -> "流媒体"
                        resource.type == "audio" -> "音频"
                        resource.type == "video" -> "视频"
                        else -> "链接"
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (resolution != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = resolution,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = resource.suggestedName
                        ?: resource.title.ifBlank { "未命名资源" },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(4.dp))
            // 大小 + 分辨率摘要行（不显示冗长链接）
            val metaLine = buildList {
                if (sizeText.isNotBlank()) add("大小 $sizeText")
                if (resolution != null && resource.type == "video") add("分辨率 $resolution")
            }.joinToString(" · ")
            if (metaLine.isNotBlank()) {
                Text(
                    text = metaLine,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                // 仅音视频提供在线播放
                if (resource.type == "video" || resource.type == "audio") {
                    TextButton(onClick = onPlay) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("在线播放", fontSize = 12.sp)
                    }
                }
                TextButton(onClick = onDownload) {
                    Icon(CalmIcons.Download, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("离线下载", fontSize = 12.sp)
                }
                TextButton(onClick = {
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("sniff_url", resource.url))
                    Toast.makeText(context, "下载链接已复制", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(CalmIcons.ContentCopy, contentDescription = null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制链接", fontSize = 12.sp)
                }
            }
        }
    }
}
