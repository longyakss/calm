package com.example.calm.plugins

import com.example.calm.plugins.ai.AiSummaryDialog
import com.example.calm.ui.icons.CalmIcons

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.calm.NetworkClient
import com.example.calm.core.JsonListStore
import com.example.calm.reader.ReaderScene
import com.example.calm.reader.ReaderSettings
import com.example.calm.reader.ReaderStyle
import com.example.calm.reader.ReaderStyleSheet
import com.example.calm.reader.UnifiedTextReaderView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.nio.charset.Charset
import com.example.calm.core.rememberFlow

/** RSS 文章 */
data class RssItem(
    val title: String,
    val pubDate: String,
    val summary: String,
    val content: String,
    val link: String
)

/** 订阅源持久化（DataStore：feeds_json）。2026-12-05 迁移到 JsonListStore。 */
object RssSourceStore {
    private val Context.rssStore by preferencesDataStore(name = "calm_rss_feeds")

    /**
     * 元素是裸 URL 字符串，JsonListStore 只支持 JSONObject，
     * 所以用单字段 Map 包一层：`{"url":"https://..."}`。
     */
    private val store: JsonListStore<Map<String, String>> =
        JsonListStore.fixed(
            storeRef = { it.rssStore },
            keyName = "feeds_json",
            encode = { m -> JSONObject().put("url", m["url"] ?: "") },
            decode = { o -> mapOf("url" to o.optString("url")) }
        )

    fun feedsFlow(context: Context): Flow<List<String>> =
        store.flow(context).map { list -> list.mapNotNull { it["url"]?.takeIf(String::isNotBlank) } }

    suspend fun addFeed(context: Context, url: String) {
        store.edit(context) { list ->
            val urls = list.mapNotNull { it["url"] }
            (urls.filterNot { it == url } + url).map { mapOf("url" to it) }
        }
    }

    suspend fun removeFeed(context: Context, url: String) {
        store.edit(context) { list ->
            list.filterNot { it["url"] == url }
        }
    }
}


/**
 * RSSHub 支持：
 * - 可配置实例地址（默认公共实例 rsshub.rssforever.com，官方 rsshub.app 限流易崩）
 * - 路由模式：输入 /namespace/route 即可自动拼实例
 * - 拉取失败自动用备用公共实例重试（多实例容错）
 */
object RssHubConfig {
    /** 常用公共实例（官方 rsshub.app 限流严重，放最后兜底） */
    val PUBLIC_INSTANCES = listOf(
        "https://rsshub.rssforever.com",
        "https://rsshub.pseudoyu.com",
        "https://rsshub.app"
    )

    /**
     * 生效公共实例列表：远程配置优先，内置兜底合并去重。
     * 远程实例排前（优先使用），内置仍保留（远程拉取失败或远程实例全挂时兜底）。
     */
    fun effectiveInstances(context: Context): List<String> {
        val remote = com.example.calm.core.RemoteConfig.current(context).rsshubInstances
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotBlank() }
        return (remote + PUBLIC_INSTANCES.map { it.trimEnd('/') }).distinct()
    }
    const val DEFAULT_INSTANCE = "https://rsshub.rssforever.com"
    private val KEY = androidx.datastore.preferences.core.stringPreferencesKey("instance")
    private val Context.dataStore by androidx.datastore.preferences.preferencesDataStore(name = "calm_rsshub_instance")

    fun instanceFlow(context: Context): kotlinx.coroutines.flow.Flow<String> =
        context.dataStore.data.map { it[KEY] ?: DEFAULT_INSTANCE }

    suspend fun loadInstance(context: Context): String =
        instanceFlow(context).first()

    suspend fun saveInstance(context: Context, instance: String) {
        context.dataStore.edit { it[KEY] = instance.trimEnd('/') }
    }

    /** 判断 URL 是否属于某已知 RSSHub 实例（含用户自定义实例） */
    fun matchesInstance(url: String, instance: String): Boolean =
        url.startsWith(instance.trimEnd('/') + "/")

    /** 抽取 URL 中实例之后的路由路径 */
    fun routeOf(url: String, instance: String): String? =
        if (matchesInstance(url, instance)) url.removePrefix(instance.trimEnd('/') + "/") else null

    /** 拼接 RSSHub 请求地址：route 去首斜杠；accessKey 非空时按 md5(path+key) 追加 ?key= */
    fun buildUrl(instance: String, route: String, accessKey: String? = null): String {
        val path = route.trim().trimStart('/')
        val base = instance.trimEnd('/')
        if (accessKey.isNullOrBlank()) return "$base/$path"
        val md = java.security.MessageDigest.getInstance("MD5")
            .digest(("/$path" + accessKey).toByteArray(Charsets.UTF_8))
        val key = md.joinToString("") { "%02x".format(it) }
        return "$base/$path?key=$key"
    }
}

/**
 * 本地 RSS/Atom 订阅阅读器
 * - OkHttp 拉取 XML + XmlPullParser 解析（兼容 RSS 2.0 item 与 Atom entry）
 * - 文章阅读复用 UnifiedTextReaderView（ReaderScene.RSS，独立排版与皮肤）
 */
@Composable
fun RssReaderScreen(
    onClose: () -> Unit,
    onOpenLink: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feeds by rememberFlow(context) { RssSourceStore.feedsFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var items by remember { mutableStateOf<List<RssItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    // 当前选中的订阅源：刷新按钮刷它，而不是恒刷第一个源
    var selectedFeed by remember { mutableStateOf<String?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    // 删除订阅源二次确认（chip 上的 × 只有 24dp，易误触）
    var pendingDeleteFeed by remember { mutableStateOf<String?>(null) }
    var showInstanceDialog by remember { mutableStateOf(false) }
    var showWizard by remember { mutableStateOf(false) }
    var rsshubInstance by remember { mutableStateOf(RssHubConfig.DEFAULT_INSTANCE) }
    LaunchedEffect(Unit) {
        rsshubInstance = RssHubConfig.loadInstance(context)
    }
    var readingItem by remember { mutableStateOf<RssItem?>(null) }
    var style by remember { mutableStateOf(ReaderStyle()) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { style = ReaderSettings.load(context, ReaderScene.RSS) }

    fun refresh(url: String) {
        selectedFeed = url
        loading = true
        scope.launch {
            val (result, via) = withContext(Dispatchers.IO) { fetchFeedWithFallback(url, context) }
            items = result
            loading = false
            when {
                items.isNotEmpty() && via != null ->
                    Toast.makeText(context, "原实例拉取失败，已切换备用实例", Toast.LENGTH_SHORT).show()
                items.isEmpty() ->
                    Toast.makeText(context, "拉取失败，请检查订阅源地址", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text("RSS 阅读器", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            // 当前 RSSHub 实例常驻可见，否则只在设置对话框里才知道自己在用哪个实例
            Text(
                text = rsshubInstance.substringAfter("//").take(28),
                fontSize = 10.sp,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp)
            )
            IconButton(onClick = { showInstanceDialog = true }) {
                Icon(Icons.Default.Settings, contentDescription = "RSSHub 实例设置")
            }
            IconButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "添加订阅源")
            }
        }

        // 订阅源 chips
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 16.dp)
        ) {
            items(feeds.size) { index ->
                val feed = feeds[index]
                val isCurrent = feed == selectedFeed
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraLarge)
                        .background(
                            if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.secondaryContainer
                        )
                        .clickable { refresh(feed) }
                ) {
                    Text(
                        text = feed.substringAfter("//").take(24),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp)
                    )
                    IconButton(onClick = { pendingDeleteFeed = feed }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "删除源", Modifier.size(12.dp))
                    }
                }
            }
            item {
                TextButton(onClick = {
                    val target = selectedFeed ?: feeds.firstOrNull()
                    if (target != null) refresh(target)
                }) {
                    Icon(Icons.Default.Refresh, contentDescription = null, Modifier.size(16.dp))
                    Text("刷新", fontSize = 12.sp)
                }
            }
        }

        when {
            loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            items.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        "点击「+」添加 RSS/Atom 订阅源\n选择源标签后即可拉取文章",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }
            else -> {
                LazyColumn(contentPadding = PaddingValues(vertical = 4.dp)) {
                    items(items, key = { it.link.ifBlank { it.title } }) { item ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { readingItem = item }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                item.title,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (item.pubDate.isNotBlank()) {
                                Text(item.pubDate, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                            }
                            if (item.summary.isNotBlank()) {
                                Text(
                                    item.summary,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.outline,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
    }

    // 添加订阅源（直接链接 或 RSSHub 路由）
    if (showAddDialog) {
        var url by remember { mutableStateOf("") }
        var route by remember { mutableStateOf("") }
        var accessKey by remember { mutableStateOf("") }
        var rsshubMode by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("添加订阅源") },
            text = {
                Column {
                    Text(
                        text = "从网页 URL 智能识别 RSSHub 路由 →",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showAddDialog = false
                                showWizard = true
                            }
                            .padding(vertical = 6.dp)
                    )
                    HorizontalDivider()
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rsshubMode, onCheckedChange = { rsshubMode = it })
                        Text("RSSHub 路由模式", fontSize = 13.sp)
                    }
                    if (rsshubMode) {
                        Text(
                            text = "实例：$rsshubInstance",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        OutlinedTextField(
                            value = route,
                            onValueChange = { route = it },
                            label = { Text("路由，如 bilibili/user/diygod") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(
                            value = accessKey,
                            onValueChange = { accessKey = it },
                            label = { Text("访问 key（自建实例可选）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("RSS/Atom 链接") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                val canConfirm = if (rsshubMode) route.trim().isNotEmpty() && !route.trim().startsWith("http")
                                 else url.trim().startsWith("http")
                TextButton(
                    enabled = canConfirm,
                    onClick = {
                        val addedUrl = if (rsshubMode) {
                            RssHubConfig.buildUrl(rsshubInstance, route, accessKey.trim().ifBlank { null })
                        } else url.trim()
                        scope.launch {
                            RssSourceStore.addFeed(context, addedUrl)
                            // 添加后直接拉取，不必再手动点 chip（与向导路径一致地给成功反馈）
                            refresh(addedUrl)
                            Toast.makeText(context, "订阅已添加", Toast.LENGTH_SHORT).show()
                        }
                        showAddDialog = false
                    }
                ) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("取消") } }
        )
    }

    // RSSHub 智能订阅向导（URL → 路由 → 参数 → 实例 → 确认）
    if (showWizard) {
        RssHubWizardSheet(
            context = context,
            currentInstance = rsshubInstance,
            onDismiss = { showWizard = false },
            onConfirm = { finalUrl ->
                scope.launch {
                    RssSourceStore.addFeed(context, finalUrl)
                    refresh(finalUrl) // 添加后自动拉取，不用再点 chip
                    Toast.makeText(context, "订阅已添加", Toast.LENGTH_SHORT).show()
                }
                showWizard = false
            }
        )
    }

    // RSSHub 实例配置对话框
    if (showInstanceDialog) {
        var instanceInput by remember { mutableStateOf(rsshubInstance) }
        AlertDialog(
            onDismissRequest = { showInstanceDialog = false },
            title = { Text("RSSHub 实例") },
            text = {
                Column {
                    OutlinedTextField(
                        value = instanceInput,
                        onValueChange = { instanceInput = it },
                        label = { Text("实例地址") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "官方 rsshub.app 限流易崩，推荐公共实例：",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    RssHubConfig.effectiveInstances(context).forEach { inst ->
                        Text(
                            text = inst,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    instanceInput = inst
                                }
                                .padding(vertical = 4.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = instanceInput.trim().startsWith("http"),
                    onClick = {
                        scope.launch {
                            RssHubConfig.saveInstance(context, instanceInput.trim())
                            rsshubInstance = instanceInput.trim().trimEnd('/')
                        }
                        showInstanceDialog = false
                        Toast.makeText(context, "实例已保存", Toast.LENGTH_SHORT).show()
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                Row {
                    // 重置为默认实例：改错时不必手敲回默认地址
                    TextButton(onClick = {
                        scope.launch {
                            RssHubConfig.saveInstance(context, RssHubConfig.DEFAULT_INSTANCE)
                            rsshubInstance = RssHubConfig.DEFAULT_INSTANCE
                        }
                        instanceInput = RssHubConfig.DEFAULT_INSTANCE
                        Toast.makeText(context, "已重置为默认实例", Toast.LENGTH_SHORT).show()
                    }) { Text("恢复默认", fontSize = 12.sp) }
                    TextButton(onClick = { showInstanceDialog = false }) { Text("取消") }
                }
            }
        )
    }

    // 删除订阅源二次确认
    pendingDeleteFeed?.let { feed ->
        AlertDialog(
            onDismissRequest = { pendingDeleteFeed = null },
            title = { Text("删除订阅源") },
            text = {
                Text(
                    "确定删除「${feed.substringAfter("//").take(40)}」？删除后需要重新添加。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteFeed = null
                    scope.launch { RssSourceStore.removeFeed(context, feed) }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteFeed = null }) { Text("取消") }
            }
        )
    }

    // 文章阅读（RSS 场景独立排版）
    readingItem?.let { item ->
        var showSettingsLocal by remember { mutableStateOf(false) }
        var showAiSummary by remember { mutableStateOf(false) }
        Dialog(
            onDismissRequest = { readingItem = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp)
                ) {
                    IconButton(onClick = { readingItem = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "关闭")
                    }
                    Text(
                        item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (item.link.isNotBlank()) {
                        IconButton(onClick = { onOpenLink(item.link); readingItem = null }) {
                            Icon(CalmIcons.OpenInNew, contentDescription = "浏览器打开原文")
                        }
                    }
                    TextButton(onClick = { showAiSummary = true }) {
                        Text("AI总结", fontSize = 12.sp)
                    }
                    TextButton(onClick = { showSettingsLocal = !showSettingsLocal }) {
                        Text("排版", fontSize = 12.sp)
                    }
                }
                UnifiedTextReaderView(
                    paragraphs = item.content.ifBlank { item.summary.ifBlank { "（无正文）" } }
                        .lines().filter { it.isNotBlank() },
                    style = style,
                    modifier = Modifier.weight(1f),
                    resetScrollKey = item.link.ifBlank { item.title }
                )
            }

            if (showAiSummary) {
                AiSummaryDialog(
                    title = item.title,
                    paragraphs = item.content.ifBlank { item.summary }.lines().filter { !it.startsWith("{{img:") && it.isNotBlank() },
                    onDismiss = { showAiSummary = false }
                )
            }

            if (showSettingsLocal) {
                ReaderStyleSheet(
                    context = context,
                    scene = ReaderScene.RSS,
                    style = style,
                    onStyleChange = { next ->
                        style = next
                        scope.launch { ReaderSettings.save(context, ReaderScene.RSS, next) }
                    },
                    onDismiss = { showSettingsLocal = false }
                )
            }
        }
    }
}

/** OkHttp 拉取 + XmlPullParser 解析（RSS 2.0 / Atom 兼容） */
private fun fetchFeed(url: String): List<RssItem> = runCatching {
    val request = Request.Builder().url(url).build()
    NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) return emptyList()
        val xml = resp.body?.bytes()?.let { bytes ->
            String(bytes, detectCharset(bytes))
        } ?: return emptyList()
        parseFeedXml(xml)
    }
}.getOrDefault(emptyList())

/**
 * 带实例容错的拉取：直接拉失败时，若 URL 属于任一已知 RSSHub 实例，
 * 依次用其余公共实例替换重试（公共实例单点常崩/限流）。
 */
private fun fetchFeedWithFallback(url: String, context: Context): Pair<List<RssItem>, String?> {
    val direct = fetchFeed(url)
    if (direct.isNotEmpty()) return direct to null
    val instances = RssHubConfig.effectiveInstances(context)
    for (instance in instances) {
        val route = RssHubConfig.routeOf(url, instance) ?: continue
        for (alt in instances) {
            if (alt == instance) continue
            val items = fetchFeed(RssHubConfig.buildUrl(alt, route))
            if (items.isNotEmpty()) return items to alt
        }
    }
    return emptyList<RssItem>() to null
}

private fun detectCharset(bytes: ByteArray): Charset {
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) return Charsets.UTF_8
    val strict = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
        true
    }.getOrDefault(false)
    return if (strict) Charsets.UTF_8 else runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)
}

private fun parseFeedXml(xml: String): List<RssItem> {
    val parser = XmlPullParserFactory.newInstance().newPullParser()
    parser.setInput(StringReader(xml))
    val items = mutableListOf<RssItem>()
    var eventType = parser.eventType

    var inItem = false
    var currentTitle = ""
    var currentDate = ""
    var currentSummary = ""
    var currentContent = ""
    var currentLink = ""
    var feedType = ""

    while (eventType != XmlPullParser.END_DOCUMENT) {
        when (eventType) {
            XmlPullParser.START_TAG -> {
                when (parser.name.lowercase()) {
                    "item" -> { inItem = true; feedType = "rss" }
                    "entry" -> { inItem = true; feedType = "atom" }
                    "title" -> if (inItem) currentTitle = safeText(parser)
                    "pubdate", "published", "updated" -> if (inItem) currentDate = safeText(parser)
                    "description" -> if (inItem && feedType == "rss") {
                        currentSummary = stripHtml(safeText(parser)).take(200)
                        currentContent = stripHtml(safeText(parser))
                    }
                    "summary" -> if (inItem && feedType == "atom") currentSummary = stripHtml(safeText(parser)).take(200)
                    "content" -> if (inItem && feedType == "atom") currentContent = stripHtml(safeText(parser))
                    "encoded" -> if (inItem && feedType == "rss") currentContent = stripHtml(safeText(parser))
                    "link" -> if (inItem) {
                        if (feedType == "atom") {
                            val href = parser.getAttributeValue(null, "href")
                            if (!href.isNullOrBlank()) currentLink = href
                            safeText(parser).let { if (it.isNotBlank() && currentLink.isBlank()) currentLink = it }
                        } else {
                            currentLink = safeText(parser)
                        }
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                when (parser.name.lowercase()) {
                    "item", "entry" -> {
                        if (currentTitle.isNotBlank()) {
                            items.add(
                                RssItem(
                                    title = currentTitle,
                                    pubDate = currentDate,
                                    summary = currentSummary.ifBlank { currentContent.take(150) },
                                    content = currentContent.ifBlank { currentSummary },
                                    link = currentLink
                                )
                            )
                        }
                        currentTitle = ""; currentDate = ""; currentSummary = ""; currentContent = ""; currentLink = ""
                        inItem = false
                    }
                }
            }
        }
        eventType = parser.next()
    }
    return items
}

/** 安全读取当前标签文本（处理 CDATA） */
private fun safeText(parser: XmlPullParser): String = try {
    parser.next()
    parser.text ?: ""
} catch (_: Exception) {
    ""
}

/** 剥离 HTML 标签并反转义常见实体 */
private fun stripHtml(html: String): String = html
    .replace(Regex("<[^>]+>"), "\n")
    .replace("&nbsp;", " ")
    .replace("&amp;", "&")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .lines()
    .map { it.trim() }
    .filter { it.isNotEmpty() }
    .joinToString("\n")
