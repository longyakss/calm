package com.example.calm.plugins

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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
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

/** RSS 文章 */
data class RssItem(
    val title: String,
    val pubDate: String,
    val summary: String,
    val content: String,
    val link: String
)

/** 订阅源持久化（DataStore：feeds_json） */
object RssSourceStore {
    private val Context.rssStore by preferencesDataStore(name = "calm_rss_feeds")
    private val KEY_FEEDS = stringPreferencesKey("feeds_json")

    fun feedsFlow(context: Context): Flow<List<String>> =
        context.applicationContext.rssStore.data.map { prefs ->
            runCatching {
                val arr = JSONArray(prefs[KEY_FEEDS] ?: "[]")
                (0 until arr.length()).map { arr.optString(it) }
            }.getOrDefault(emptyList())
        }

    suspend fun addFeed(context: Context, url: String) {
        context.applicationContext.rssStore.edit { prefs ->
            val list = feedsList(prefs).filterNot { it == url } + url
            prefs[KEY_FEEDS] = JSONArray(list).toString()
        }
    }

    suspend fun removeFeed(context: Context, url: String) {
        context.applicationContext.rssStore.edit { prefs ->
            prefs[KEY_FEEDS] = JSONArray(feedsList(prefs).filterNot { it == url }).toString()
        }
    }

    private fun feedsList(prefs: androidx.datastore.preferences.core.Preferences): List<String> =
        runCatching {
            val arr = JSONArray(prefs[KEY_FEEDS] ?: "[]")
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
}

/**
 * 本地 RSS/Atom 订阅阅读器
 * - OkHttp 拉取 XML + XmlPullParser 解析（兼容 RSS 2.0 item 与 Atom entry）
 * - 文章阅读复用 UnifiedTextReaderView（ReaderScene.RSS_READER，独立排版与皮肤）
 */
@Composable
fun RssReaderScreen(
    onClose: () -> Unit,
    onOpenLink: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feeds by RssSourceStore.feedsFlow(context)
        .collectAsStateWithLifecycle(initialValue = emptyList())

    var items by remember { mutableStateOf<List<RssItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var readingItem by remember { mutableStateOf<RssItem?>(null) }
    var style by remember { mutableStateOf(ReaderStyle()) }
    var showSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { style = ReaderSettings.load(context, ReaderScene.RSS) }

    fun refresh(url: String) {
        loading = true
        scope.launch {
            items = withContext(Dispatchers.IO) { fetchFeed(url) }
            loading = false
            if (items.isEmpty()) Toast.makeText(context, "拉取失败，请检查订阅源地址", Toast.LENGTH_SHORT).show()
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
            Text("RSS 阅读器", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraLarge)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .clickable { refresh(feed) }
                ) {
                    Text(
                        text = feed.substringAfter("//").take(24),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 12.dp, top = 6.dp, bottom = 6.dp)
                    )
                    IconButton(onClick = {
                        scope.launch { RssSourceStore.removeFeed(context, feed) }
                    }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "删除源", Modifier.size(12.dp))
                    }
                }
            }
            item {
                TextButton(onClick = { if (feeds.isNotEmpty()) refresh(feeds.first()) }) {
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

    // 添加订阅源
    if (showAddDialog) {
        var url by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("添加订阅源") },
            text = {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("RSS/Atom 链接") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = url.trim().startsWith("http"),
                    onClick = {
                        scope.launch { RssSourceStore.addFeed(context, url.trim()) }
                        showAddDialog = false
                    }
                ) { Text("添加") }
            },
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("取消") } }
        )
    }

    // 文章阅读（RSS_READER 场景独立排版）
    readingItem?.let { item ->
        var showSettingsLocal by remember { mutableStateOf(false) }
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
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "浏览器打开原文")
                        }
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
