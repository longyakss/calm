package com.example.calm.reader

import com.example.calm.ui.icons.CalmIcons

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.widget.Toast
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.reader.novel.BookChapter
import com.example.calm.reader.novel.BookParser
import com.example.calm.reader.novel.TxtBookIndex
import com.example.calm.reader.tts.CalmTtsManager
import com.example.calm.reader.tts.TtsSource
import com.example.calm.ui.blockTouchPassthrough
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import com.example.calm.core.rememberFlow

/** 自定义网络 TTS API 配置（DataStore 持久化） */
data class TtsNetworkConfig(
    val method: String = "GET",
    val urlTemplate: String = "",
    val headers: Map<String, String> = emptyMap(),
    val bodyTemplate: String = "",
    val rate: Float = 1.0f
)

private val Context.ttsConfigStore by preferencesDataStore(name = "calm_tts_source")
private val KEY_TTS_NETWORK = stringPreferencesKey("network_json")

/** TTS 网络源配置存取 */
object TtsSourceStore {
    fun networkFlow(context: Context) =
        context.applicationContext.ttsConfigStore.data.map { prefs -> decode(prefs[KEY_TTS_NETWORK]) }

    suspend fun loadNetwork(context: Context): TtsNetworkConfig? =
        networkFlow(context).first()

    suspend fun saveNetwork(context: Context, config: TtsNetworkConfig) {
        context.applicationContext.ttsConfigStore.edit { prefs ->
            prefs[KEY_TTS_NETWORK] = JSONObject()
                .put("method", config.method)
                .put("url", config.urlTemplate)
                .put("body", config.bodyTemplate)
                .put("rate", config.rate.toDouble())
                .put("headers", JSONObject(config.headers))
                .toString()
        }
    }

    /** 清除网络 TTS 源：回到「未配置接口」状态（原来只能保存不能清） */
    suspend fun clearNetwork(context: Context) {
        context.applicationContext.ttsConfigStore.edit { prefs ->
            prefs.remove(KEY_TTS_NETWORK)
        }
    }

    private fun decode(json: String?): TtsNetworkConfig? = runCatching {
        val o = JSONObject(json ?: return null)
        val headers = mutableMapOf<String, String>()
        val h = o.optJSONObject("headers") ?: JSONObject()
        h.keys().forEach { k -> headers[k] = h.optString(k) }
        TtsNetworkConfig(
            method = o.optString("method", "GET"),
            urlTemplate = o.optString("url"),
            headers = headers,
            bodyTemplate = o.optString("body"),
            rate = o.optDouble("rate", 1.0).toFloat()
        )
    }.getOrNull()
}

/**
 * 小说阅读器
 * - TXT/EPUB/UMD/JAR 解析（TXT 走字节偏移流式索引，大文件不 OOM）
 * - UnifiedTextReaderView 渲染 + ReaderStyleSheet 独立排版
 * - 三源 TTS 听书：当前段高亮 + 自动滚动跟随，章末自动连播下一章
 */
@OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)
@Composable
fun NovelReaderScreen(
    book: File,
    initialChapter: Int = 0,
    onExit: () -> Unit,
    onProgressChanged: (Int, Int) -> Unit = { _, _ -> }
) {
    // Office 文档走专用渲染器：WebView + docx-preview 忠实还原原文排版
    // （标题层级/表格/列表/图片/加粗都能保留；纯文本提取做不到）
    val officeExt = book.extension.lowercase()
    if (officeExt == "docx" || officeExt == "pptx") {
        OfficeDocumentReader(file = book, onExit = onExit)
        return
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tts = remember { CalmTtsManager.getInstance(context) }

    // 返回手势退出，并停止朗读
    BackHandler {
        tts.stop()
        onExit()
    }
    // 界面销毁（切书/退出）时停止朗读
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { tts.stop() }
    }

    // 解析状态
    var fullChapters by remember { mutableStateOf<List<BookChapter>?>(null) }
    var txtIndex by remember { mutableStateOf<TxtBookIndex?>(null) }
    var chapterCount by remember { mutableIntStateOf(0) }
    var parseError by remember { mutableStateOf<String?>(null) }
    var parsed by remember { mutableStateOf(false) }

    // 音量键翻章接管标记：漫画侧有同名标记，小说侧此前漏挂，ReaderShortcuts.active 恒 false，
    // 导致 ReaderShortcuts.pageDelta 的 collect 是死代码、音量键完全无效。
    com.example.calm.reader.ReaderShortcutsActiveMarker()
    // 阅读模式（非 TTS）滚动到底自动续章，默认开启，可在排版设置里关闭
    var autoNextChapter by remember { mutableStateOf(true) }
    var lastAutoAdvancedRead by remember { mutableIntStateOf(-1) }

    // 阅读状态
    var currentChapter by remember { mutableIntStateOf(initialChapter) }
    var chapterParagraphs by remember { mutableStateOf<List<String>>(emptyList()) }
    var loadingChapter by remember { mutableStateOf(false) }

    // 面板状态
    var style by remember { mutableStateOf(ReaderStyle()) }
    var showToc by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showTtsPanel by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var currentHighlight by remember { mutableIntStateOf(-1) }
    var lastAutoAdvanced by remember { mutableIntStateOf(-1) }
    // 全文搜索（定版 #14 · R1）
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    // 功能清单 #12：段内进度 + 书签/划线
    val readerListState = androidx.compose.foundation.lazy.rememberLazyListState()
    // 顶部/底部浮动栏实测高度（含状态栏/导航栏 inset），用于给正文留出可滚动的安全区，
    // 否则章末最后几行会被底栏和进度条永久盖住，滚动到底也看不到（用户实测反馈）。
    val readerDensity = LocalDensity.current
    var topBarHeightDp by remember { mutableFloatStateOf(0f) }
    var bottomBarHeightDp by remember { mutableFloatStateOf(0f) }
    var lastScrolledChapter by remember { mutableIntStateOf(currentChapter) }
    // 点正文：收起/弹出顶部栏与底部栏（沉浸阅读）
    var barsVisible by remember { mutableStateOf(true) }
    // 切章回到顶部：LazyListState 是跨章共享的，不重置会停在新章的中段/末尾
    //（若新章更短则直接卡在其末尾，表现为「下一章打不开/看不到开头」）。
    LaunchedEffect(currentChapter) {
        if (currentChapter != lastScrolledChapter) {
            lastScrolledChapter = currentChapter
            readerListState.scrollToItem(0)
        }
    }
    val marks by rememberFlow(context, book.absolutePath) { ReaderMarks.marksFlow(it, book.absolutePath) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    var showMarks by remember { mutableStateOf(false) }
    // 功能清单 #11：EPUB 原版排版(WebView 渲染,保留自带 CSS/字体/图片)
    var showEpubOriginal by remember { mutableStateOf(false) }
    var didRestore by remember { mutableStateOf(false) }
    if (showEpubOriginal && book.extension.lowercase() == "epub") {
        EpubReaderScreen(book = book, initialChapter = currentChapter) { chapter ->
            // 原版 WebView 里翻到的章节回传给纯文本模式，避免切回纯文本落回旧章节
            currentChapter = chapter
            showEpubOriginal = false
        }
        return
    }

    fun chapterTitle(index: Int): String = fullChapters?.getOrNull(index)?.title
        ?: txtIndex?.chapters?.getOrNull(index)?.title
        ?: "第${index + 1}章"

    // 1. 解析书（IO）
    LaunchedEffect(book) {
        try {
            val result = withContext(Dispatchers.IO) { BookParser.parse(book) }
            fullChapters = result.chapters
            chapterCount = result.chapters.size
        } catch (e: Exception) {
            android.util.Log.e("CalmParse", "parse failed: " + book.name, e)
            if (e.message?.contains("加密") == true) {
                // 加密变体（UMD/JAR 内嵌加密章节）：明确报错，不做 TXT 回退（会显示乱码）
                parseError = e.message ?: "该文件为加密格式，暂不支持"
            } else runCatching {
                // EPUB/UMD/JAR 失败时回退 TXT 流式解析（JAR/UMD 电子书常见混合格式）
                val idx = withContext(Dispatchers.IO) { BookParser.buildTxtIndex(book) }
                txtIndex = idx
                chapterCount = idx.chapters.size
            }.onFailure { parseError = e.message ?: "解析失败" }
        }
        if (currentChapter >= chapterCount) currentChapter = 0
        parsed = true
    }

    fun startTtsForChapter() {
        if (chapterParagraphs.isNotEmpty()) {
            tts.speak(chapterParagraphs, 0)
            currentHighlight = 0
        }
    }

    // 2. 章节内容加载
    suspend fun loadChapter() {
        loadingChapter = true
        val text = withContext(Dispatchers.IO) {
            fullChapters?.getOrNull(currentChapter)?.content
                ?: txtIndex?.let { BookParser.loadTxtChapter(book, it, currentChapter) }
        }
        chapterParagraphs = splitLongParagraphs(
            text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        )
        loadingChapter = false
        if (listening) startTtsForChapter()
    }

    LaunchedEffect(parsed, currentChapter, chapterCount) {
        if (parsed && chapterCount > 0) {
            loadChapter()
            onProgressChanged(currentChapter, 0)
        }
    }

    // 首次加载恢复段内位置（读书架保存的段落序号 lastPosition）
    LaunchedEffect(chapterParagraphs) {
        if (!didRestore && chapterParagraphs.isNotEmpty()) {
            didRestore = true
            val fid = BookFingerprint.ofPath(book.absolutePath)
            val saved = BookshelfStore.currentBooks(context)
                .firstOrNull {
                    it.path == book.absolutePath || (fid.isNotBlank() && it.bookId == fid)
                }?.lastPosition ?: 0
            if (saved > 0 && saved < chapterParagraphs.size) {
                readerListState.scrollToItem(saved)
            }
        }
    }

    // 段内进度回写（滚动停止约 1 秒后防抖落盘）
    LaunchedEffect(readerListState) {
        snapshotFlow { readerListState.firstVisibleItemIndex }
            .debounce(1000)
            .collect { idx ->
                if (idx >= 0 && !loadingChapter) onProgressChanged(currentChapter, idx)
            }
    }

    // 3. 听书高亮跟随 + 章末自动连播
    LaunchedEffect(tts.currentParagraph, chapterParagraphs.size) {
        val p = tts.currentParagraph
        if (listening && p >= 0 && p < chapterParagraphs.size) currentHighlight = p
    }
    LaunchedEffect(listening) {
        if (!listening) {
            tts.stop()
            currentHighlight = -1
        }
    }
    // 音量键翻章（听书场景免手持）
    LaunchedEffect(Unit) {
        com.example.calm.reader.ReaderShortcuts.pageDelta.collect { delta ->
            if (delta > 0 && currentChapter < chapterCount - 1) currentChapter++
            if (delta < 0 && currentChapter > 0) currentChapter--
        }
    }
    LaunchedEffect(listening, tts.hasTask, tts.isPlaying, tts.isPaused, currentChapter) {
        if (listening && parsed && !loadingChapter && chapterParagraphs.isNotEmpty() &&
            !tts.hasTask && !tts.isPlaying && !tts.isPaused
        ) {
            if (currentChapter < chapterCount - 1 && lastAutoAdvanced != currentChapter) {
                lastAutoAdvanced = currentChapter // 防同帧双触发跳两章
                currentChapter++ // 触发加载并自动继续朗读
            } else if (currentChapter >= chapterCount - 1) {
                listening = false
                currentHighlight = -1
            }
        }
    }

    // 阅读模式：滚到章末自动续下一章（仅非 TTS；给开关，默认开）。
    // canScrollBackward 守卫避免短章节一加载就判定到底而连环跳章。
    val atChapterBottom by remember(readerListState) {
        androidx.compose.runtime.derivedStateOf {
            val info = readerListState.layoutInfo
            info.totalItemsCount > 0 &&
                info.visibleItemsInfo.lastOrNull()?.index == info.totalItemsCount - 1 &&
                !readerListState.canScrollForward
        }
    }
    LaunchedEffect(atChapterBottom, currentChapter, chapterCount) {
        if (atChapterBottom && !listening && parsed && !loadingChapter && autoNextChapter &&
            readerListState.canScrollBackward && currentChapter < chapterCount - 1 &&
            lastAutoAdvancedRead != currentChapter
        ) {
            lastAutoAdvancedRead = currentChapter
            currentChapter++
        }
    }

    // 初始化排版配置
    LaunchedEffect(Unit) { style = ReaderSettings.load(context, ReaderScene.NOVEL) }

    // 根节点挡住触摸：加载中/切章/出错时内容区只有进度圈或一行提示，没有 pointer-input，
    // 点击会穿透到同一容器里更靠后的兄弟节点（曾因此点到底下的浏览器网页）。见 ui/TouchIsolation.kt
    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockTouchPassthrough()
            .background(Color(style.skin.background))
    ) {
        // 正文渲染
        when {
            parseError != null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("解析失败：$parseError", color = Color(style.skin.textColor))
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = onExit) { Text("返回") }
                    }
                }
            }
            loadingChapter || !parsed -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(style.skin.textColor))
                }
            }
            else -> {
                UnifiedTextReaderView(
                    paragraphs = chapterParagraphs,
                    style = style,
                    currentHighlight = if (listening) currentHighlight else -1,
                    autoScrollOnHighlight = listening,
                    resetScrollKey = currentChapter,
                    listState = readerListState,
                    // 上下浮动栏（含状态栏/导航栏）不参与布局，正文要多留可滚动空间，
                    // 否则短章节的最后一行会永久藏在底栏/进度条下面
                    contentPadding = PaddingValues(
                        top = (topBarHeightDp + 8f).dp,
                        bottom = (bottomBarHeightDp + 36f).dp
                    ),
                    onTap = { barsVisible = !barsVisible },
                    markedParagraphs = marks.filter { it.chapter == currentChapter }.map { it.para }.toSet(),
                    onMark = { paraIdx, text ->
                        scope.launch {
                            ReaderMarks.addMark(
                                context, book.absolutePath,
                                ReaderMark("bookmark", currentChapter, paraIdx, text.take(40), System.currentTimeMillis())
                            )
                            Toast.makeText(context, "书签已添加", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }
        }

        // 顶部浮动栏（点正文可收起/弹出；收起动画中尺寸会变，只在显示时更新实测高度，正文不跟着跳）
        AnimatedVisibility(
            visible = barsVisible,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top)
        ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { if (barsVisible) topBarHeightDp = with(readerDensity) { it.height.toDp().value } }
                .background(Color(style.skin.background).copy(alpha = 0.92f))
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            IconButton(onClick = onExit) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出", tint = Color(style.skin.textColor))
            }
            Text(
                text = chapterTitle(currentChapter),
                color = Color(style.skin.textColor),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (officeExt == "epub") {
                TextButton(onClick = { showEpubOriginal = !showEpubOriginal }) {
                    Text(if (showEpubOriginal) "纯文本" else "原版", fontSize = 12.sp)
                }
            }
            IconButton(onClick = { showSearch = true }) {
                Icon(Icons.Default.Search, contentDescription = "全文搜索", tint = Color(style.skin.textColor))
            }
            IconButton(onClick = { showMarks = true }) {
                Icon(CalmIcons.Checklist, contentDescription = "书签列表", tint = Color(style.skin.textColor))
            }
            IconButton(onClick = { showToc = true }) {
                Icon(Icons.AutoMirrored.Filled.List, contentDescription = "目录", tint = Color(style.skin.textColor))
            }
            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Default.Settings, contentDescription = "排版", tint = Color(style.skin.textColor))
            }
        }
        }

        // 底部浮动操作栏（进度条 + 功能栏一起随 barsVisible 收起/弹出）
        AnimatedVisibility(
            visible = barsVisible,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
        Column(modifier = Modifier.fillMaxWidth()) {
// 段内进度条（功能清单 #12：拖动定位段落；跟随滚动实时更新）
        if (chapterParagraphs.size > 3) {
            val paraIdx = readerListState.firstVisibleItemIndex.coerceIn(0, chapterParagraphs.size - 1)
            var dragging by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragging ?: paraIdx.toFloat(),
                onValueChange = { dragging = it },
                onValueChangeFinished = {
                    dragging?.let { v ->
                        scope.launch { readerListState.scrollToItem(v.toInt().coerceIn(0, chapterParagraphs.size - 1)) }
                    }
                    dragging = null
                },
                valueRange = 0f..(chapterParagraphs.size - 1).coerceAtLeast(1).toFloat(),
                modifier = Modifier
                    .padding(top = 4.dp, start = 24.dp, end = 24.dp)
                    .height(22.dp)
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { if (barsVisible) bottomBarHeightDp = with(readerDensity) { it.height.toDp().value } }
                .background(Color(style.skin.background).copy(alpha = 0.92f))
                .navigationBarsPadding()
                .padding(vertical = 4.dp)
        ) {
            TextButton(
                enabled = currentChapter > 0,
                onClick = { currentChapter-- }
            ) {
                Text("上一章", color = if (currentChapter > 0) Color(style.skin.textColor) else Color.Gray, fontSize = 13.sp)
            }
            // 听书：单击开始/暂停，长按打开听书设置（原两个入口合并，底栏少一项）
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .combinedClickable(
                        onClick = { listening = !listening },
                        onLongClick = { showTtsPanel = true }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        if (listening) CalmIcons.Pause else CalmIcons.Headphones,
                        contentDescription = if (listening) "暂停听书（长按设置）" else "开始听书（长按设置）",
                        tint = if (listening) MaterialTheme.colorScheme.primary else Color(style.skin.textColor)
                    )
                    // 听书时标出正在用的朗读源，三种源同图标时看不出区别
                    if (listening) {
                        Text(
                            text = when (val s = tts.source) {
                                is TtsSource.Network -> "网络"
                                is TtsSource.System ->
                                    if (s.enginePackage.isNullOrBlank()) "系统" else "第三方"
                            },
                            fontSize = 9.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            IconButton(onClick = {
                scope.launch {
                    val para = readerListState.firstVisibleItemIndex
                    val text = chapterParagraphs.getOrNull(para)?.take(40) ?: chapterTitle(currentChapter)
                    ReaderMarks.addMark(
                        context, book.absolutePath,
                        ReaderMark("bookmark", currentChapter, para, text, System.currentTimeMillis())
                    )
                    Toast.makeText(context, "书签已添加", Toast.LENGTH_SHORT).show()
                }
            }) {
                Icon(CalmIcons.Bookmarks, contentDescription = "添加书签", tint = Color(style.skin.textColor), modifier = Modifier.size(20.dp))
            }
            Text(
                text = "${currentChapter + 1}/$chapterCount",
                color = Color(style.skin.textColor),
                fontSize = 12.sp
            )
            TextButton(
                enabled = currentChapter < chapterCount - 1,
                onClick = { currentChapter++ }
            ) {
                Text(
                    "下一章",
                    color = if (currentChapter < chapterCount - 1) Color(style.skin.textColor) else Color.Gray,
                    fontSize = 13.sp
                )
            }
            // 听书设置入口已合并到上一项长按，底栏少一个同级入口
        }
        }
        }

        // 书签/划线列表（功能清单 #12：点击跳转、删除）
        if (showMarks) {
            ModalBottomSheet(onDismissRequest = { showMarks = false }) {
                Column(modifier = Modifier.heightIn(max = 520.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "书签与划线（${marks.size}）",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        // 划线创建入口：此前只能删不能建
                        TextButton(onClick = {
                            scope.launch {
                                val para = readerListState.firstVisibleItemIndex
                                val text = chapterParagraphs.getOrNull(para)?.take(40)
                                    ?: chapterTitle(currentChapter)
                                ReaderMarks.addMark(
                                    context, book.absolutePath,
                                    ReaderMark(
                                        "note", currentChapter, para, text,
                                        System.currentTimeMillis()
                                    )
                                )
                                Toast.makeText(context, "已添加划线", Toast.LENGTH_SHORT).show()
                            }
                        }) { Text("添加划线", fontSize = 12.sp) }
                    }
                    if (marks.isEmpty()) {
                        Text(
                            "暂无书签。长按正文段落可加书签，底部栏书签按钮标记当前段落。",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(24.dp)
                        )
                    } else {
                        LazyColumn {
                            items(marks.size) { idx ->
                                val m = marks[idx]
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            currentChapter = m.chapter
                                            showMarks = false
                                            scope.launch {
                                                kotlinx.coroutines.delay(400)
                                                readerListState.scrollToItem(m.para.coerceAtLeast(0))
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        if (m.type == "note") "划" else "书",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(end = 10.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(m.label, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            chapterTitle(m.chapter) + " · 第${m.para + 1}段",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.outline
                                        )
                                    }
                                    TextButton(onClick = {
                                        scope.launch { ReaderMarks.removeMark(context, book.absolutePath, m) }
                                    }) { Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 目录弹层
        if (showToc) {
            ModalBottomSheet(onDismissRequest = { showToc = false }) {
                Column(modifier = Modifier.heightIn(max = 560.dp)) {
                    Text(
                        text = "目录（$chapterCount 章）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                    // 打开即定位到当前章（功能清单 #13：目录可点击跳转的可用性补全）
                    val tocListState = rememberLazyListState()
                    LaunchedEffect(showToc, currentChapter) {
                        if (showToc && currentChapter in 0 until chapterCount) {
                            tocListState.scrollToItem(currentChapter)
                        }
                    }
                    LazyColumn(state = tocListState) {
                        items(chapterCount) { index ->
                            Text(
                                text = chapterTitle(index),
                                fontSize = 14.sp,
                                color = if (index == currentChapter) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                fontWeight = if (index == currentChapter) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        currentChapter = index
                                        showToc = false
                                    }
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                    }
                }
            }
        }

        // 全文搜索（定版 #14 · R1）
        if (showSearch) {
            SearchPanel(
                chapterTitle = ::chapterTitle,
                fullChapters = fullChapters,
                txtIndex = txtIndex,
                book = book,
                chapterCount = chapterCount,
                currentChapter = currentChapter,
                chapterParagraphs = chapterParagraphs,
                onJump = { chapter, para ->
                    currentChapter = chapter
                    showSearch = false
                    // 跳转后滚动到命中段落；loadChapter 异步完成后由 activePara 驱动滚动
                    scope.launch {
                        readerListState.scrollToItem(para.coerceAtLeast(0))
                    }
                },
                onDismiss = { showSearch = false }
            )
        }

        // 排版设置
        if (showSettings) {
            ReaderStyleSheet(
                context = context,
                scene = ReaderScene.NOVEL,
                style = style,
                onStyleChange = { style = it },
                onDismiss = { showSettings = false },
                extraContent = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("滚动到底自动续章", fontSize = 12.sp)
                            Text(
                                "关闭后读完一章需手动点「下一章」",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                        Switch(
                            checked = autoNextChapter,
                            onCheckedChange = { autoNextChapter = it }
                        )
                    }
                }
            )
        }

        // 听书设置
        if (showTtsPanel) {
            TtsSourcePanel(
                tts = tts,
                onDismiss = { showTtsPanel = false }
            )
        }
    }
}

// ================= TTS 源面板 =================
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun TtsSourcePanel(tts: CalmTtsManager, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engines = remember { tts.availableEngines(context) }
    var networkConfig by remember { mutableStateOf<TtsNetworkConfig?>(null) }
    var showNetworkEditor by remember { mutableStateOf(false) }
    var showClearNetworkConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { networkConfig = TtsSourceStore.loadNetwork(context) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 560.dp)
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text("听书朗读源", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))

            // 系统默认
            SourceRow(
                title = "系统默认 TTS",
                subtitle = "Android 原生语音",
                selected = tts.source is TtsSource.System && (tts.source as TtsSource.System).enginePackage == null,
                onClick = { tts.applySource(TtsSource.System(rate = (tts.source as? TtsSource.System)?.rate ?: 1.0f)) }
            )

            // 本机第三方引擎
            Text(
                text = "本机第三方引擎（${engines.size}）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
            Column(modifier = Modifier.heightIn(max = 160.dp)) {
                engines.forEach { engine ->
                    val pkg = engine.name
                    val selected = tts.source is TtsSource.System && (tts.source as TtsSource.System).enginePackage == pkg
                    SourceRow(
                        title = engine.label.ifBlank { pkg },
                        subtitle = pkg,
                        selected = selected,
                        onClick = { tts.applySource(TtsSource.System(enginePackage = pkg, rate = (tts.source as? TtsSource.System)?.rate ?: 1.0f)) }
                    )
                }
            }

            // 网络源
            Text(
                text = "自定义网络 TTS API",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                val netSelected = tts.source is TtsSource.Network
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            networkConfig?.let { cfg ->
                                tts.applySource(
                                    TtsSource.Network(
                                        method = cfg.method,
                                        urlTemplate = cfg.urlTemplate,
                                        headers = cfg.headers,
                                        bodyTemplate = cfg.bodyTemplate,
                                        rate = cfg.rate
                                    )
                                )
                            }
                        }
                ) {
                    Text(
                        if (netSelected) "网络源（使用中）" else "网络源",
                        fontSize = 14.sp,
                        color = if (networkConfig == null) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        networkConfig?.urlTemplate?.take(48) ?: "未配置接口",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1
                    )
                }
                TextButton(onClick = { showNetworkEditor = true }) { Text("配置", fontSize = 12.sp) }
                // 清除网络源配置：原来只能保存不能清，配错了回不到「未配置接口」
                if (networkConfig != null) {
                    TextButton(onClick = { showClearNetworkConfirm = true }) {
                        Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 语速
            val currentRate = when (val s = tts.source) {
                is TtsSource.System -> s.rate
                is TtsSource.Network -> s.rate
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("语速", fontSize = 12.sp, modifier = Modifier.width(40.dp))
                Slider(
                    value = currentRate,
                    onValueChange = { v ->
                        when (val s = tts.source) {
                            is TtsSource.System -> tts.applySource(s.copy(rate = v))
                            is TtsSource.Network -> tts.applySource(s.copy(rate = v))
                        }
                    },
                    valueRange = 0.5f..3.0f,
                    modifier = Modifier.weight(1f)
                )
                Text(String.format("%.1fx", currentRate), fontSize = 12.sp, modifier = Modifier.width(44.dp))
            }

            // 定时关闭
            Text("定时关闭", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(15, 30, 60).forEach { minutes ->
                    val remainMin = tts.sleepUntil?.let { end ->
                        ((end - System.currentTimeMillis()) / 60000L).toInt() + 1
                    }
                    val label = remainMin?.takeIf { it > 0 && tts.sleepUntil != null && remainMin <= minutes }?.let { "$it 分钟后" } ?: "$minutes 分钟"
                    OutlinedButton(onClick = { tts.setSleepTimer(minutes) }) {
                        Text(label, fontSize = 12.sp)
                    }
                }
                TextButton(onClick = { tts.setSleepTimer(0) }) {
                    Text("取消", fontSize = 12.sp)
                }
            }
        }

        // 清除网络源配置二次确认
        if (showClearNetworkConfirm) {
            AlertDialog(
                onDismissRequest = { showClearNetworkConfirm = false },
                title = { Text("删除网络 TTS 配置") },
                text = { Text("将清除已保存的网络 TTS 接口地址与请求模板，回到未配置状态。确定继续？", fontSize = 13.sp) },
                confirmButton = {
                    TextButton(onClick = {
                        scope.launch {
                            TtsSourceStore.clearNetwork(context)
                            networkConfig = null
                            showClearNetworkConfirm = false
                            // 删配置时若正在用网络源，退回系统默认，避免继续用已失效的地址
                            if (tts.source is TtsSource.Network) {
                                tts.applySource(TtsSource.System())
                            }
                            Toast.makeText(context, "已删除网络 TTS 配置", Toast.LENGTH_SHORT).show()
                        }
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { showClearNetworkConfirm = false }) { Text("取消") }
                }
            )
        }

        // 网络源配置编辑器
        if (showNetworkEditor) {
            var cfg = networkConfig ?: TtsNetworkConfig()
            var method by remember { mutableStateOf(cfg.method) }
            var url by remember { mutableStateOf(cfg.urlTemplate) }
            var headers by remember {
                mutableStateOf(cfg.headers.entries.joinToString("\n") { "${it.key}: ${it.value}" })
            }
            var body by remember { mutableStateOf(cfg.bodyTemplate) }
            AlertDialog(
                onDismissRequest = { showNetworkEditor = false },
                title = { Text("网络 TTS 配置") },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text("{{text}} 正文占位符；{{rate}} 语速占位符", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                        Spacer(Modifier.height(8.dp))
                        Row {
                            FilterChip(selected = method == "GET", onClick = { method = "GET" }, label = { Text("GET") })
                            Spacer(Modifier.width(8.dp))
                            FilterChip(selected = method == "POST", onClick = { method = "POST" }, label = { Text("POST") })
                        }
                        OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("接口 URL 模板") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(value = headers, onValueChange = { headers = it }, label = { Text("请求头（每行 Key: Value）") }, modifier = Modifier.fillMaxWidth().heightIn(max = 90.dp))
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("POST Body 模板") }, modifier = Modifier.fillMaxWidth().heightIn(max = 90.dp))
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val headersMap = headers.lines()
                            .mapNotNull { line ->
                                val i = line.indexOf(':')
                                if (i > 0) line.substring(0, i).trim() to line.substring(i + 1).trim() else null
                            }
                            .toMap()
                        val newCfg = TtsNetworkConfig(method, url.trim(), headersMap, body, cfg.rate)
                        scope.launch {
                            TtsSourceStore.saveNetwork(context, newCfg)
                            networkConfig = newCfg
                            tts.applySource(
                                TtsSource.Network(newCfg.method, newCfg.urlTemplate, newCfg.headers, newCfg.bodyTemplate, newCfg.rate)
                            )
                        }
                        showNetworkEditor = false
                    }) { Text("保存并使用") }
                },
                dismissButton = {
                    TextButton(onClick = { showNetworkEditor = false }) { Text("取消") }
                }
            )
        }
    }
}

@Composable
private fun SourceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp)
    ) {
        Icon(
            if (selected) Icons.Default.CheckCircle else CalmIcons.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, fontSize = 14.sp)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 超长段落预切分：单个 Text 过大时滑动/划词卡顿；按句读边界切成 ≤maxLen 字的块 */
private fun splitLongParagraphs(paras: List<String>, maxLen: Int = 800): List<String> {
    val bounds = charArrayOf('。', '！', '？', '；', '…', '，', '.', '!', '?', ';')
    return buildList {
        paras.forEach { para ->
            if (para.length <= maxLen) {
                add(para)
            } else {
                var rest = para
                while (rest.length > maxLen) {
                    val cut = rest.substring(0, maxLen).lastIndexOfAny(bounds)
                    val at = if (cut > maxLen / 2) cut + 1 else maxLen
                    add(rest.substring(0, at))
                    rest = rest.substring(at)
                }
                if (rest.isNotEmpty()) add(rest)
            }
        }
    }
}

// ================= 全文搜索面板（定版 #14 · R1） =================

/**
 * 全文搜索面板：当前章节内跳转 + 全书搜索。
 * - 当前章节：对 `chapterParagraphs` 做 indexOf，列出命中段落序号，点击滚到那段
 * - 全书搜索：对 fullChapters（内存）或 txtIndex（TXT 流式逐章 load）扫关键词，
 *   结果列 (章 + 段落 + 上下文)，点击跳章并定位段落
 * - 可取消：搜索放在 LaunchedEffect(query) 里，改词/关面板即自动取消上一次协程
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchPanel(
    chapterTitle: (Int) -> String,
    fullChapters: List<com.example.calm.reader.novel.BookChapter>?,
    txtIndex: com.example.calm.reader.novel.TxtBookIndex?,
    book: File,
    chapterCount: Int,
    currentChapter: Int,
    chapterParagraphs: List<String>,
    onJump: (chapter: Int, para: Int) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var allHits by remember { mutableStateOf<List<FullTextSearch.Hit>>(emptyList()) }
    val scope = rememberCoroutineScope()

    // 当前章节命中段落
    val chapterHits = remember(query, chapterParagraphs) {
        FullTextSearch.searchInChapter(chapterParagraphs, query)
    }

    // 全书搜索：query 变化即重新搜（改词自动取消上一次 LaunchedEffect 协程）
    LaunchedEffect(query) {
        val term = query.trim()
        if (term.isEmpty() || chapterCount == 0) {
            allHits = emptyList(); searching = false; return@LaunchedEffect
        }
        searching = true
        allHits = kotlinx.coroutines.withContext(Dispatchers.IO) {
            val provider = if (fullChapters != null) {
                FullTextSearch.providerOf(fullChapters)
            } else if (txtIndex != null) {
                // TXT：逐章流式读。取消由外层 withContext + LaunchedEffect(query) 保证：
                // 改词/关面板即取消整个搜索协程（单章 IO 很快，取消粒度在章间）。
                FullTextSearch.ChapterProvider { i ->
                    txtIndex.chapters.getOrNull(i)?.let {
                        com.example.calm.reader.novel.BookParser.loadTxtChapter(book, txtIndex, i)
                    }
                }
            } else {
                return@withContext emptyList()
            }
            FullTextSearch.searchAll(
                chapterCount = chapterCount,
                chapterTitle = chapterTitle,
                provider = provider,
                query = term,
                maxHits = 200
            )
        }
        searching = false
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.heightIn(max = 600.dp).padding(horizontal = 16.dp)) {
            Text("全文搜索", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("输入关键词", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )

            val term = query.trim()
            when {
                term.isEmpty() -> {
                    Text("输入关键词后：当前章节直接跳转，全书搜索列出所有命中。", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    Spacer(Modifier.height(16.dp))
                }
                else -> {
                    // 当前章节命中
                    if (chapterHits.isNotEmpty()) {
                        Text("当前章节 · 命中 ${chapterHits.size} 处", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        LazyColumn(modifier = Modifier.heightIn(max = 180.dp)) {
                            items(chapterHits.size) { i ->
                                val para = chapterHits[i]
                                Text(
                                    text = "第 ${para + 1} 段：${chapterParagraphs.getOrNull(para)?.take(40).orEmpty()}…",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().clickable { onJump(currentChapter, para) }.padding(vertical = 6.dp)
                                )
                            }
                        }
                    }
                    // 全书搜索
                    if (searching) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("全书搜索中…", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                        }
                    } else if (allHits.isNotEmpty()) {
                        Text("全书 · 命中 ${allHits.size} 处", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                            items(allHits.size) { i ->
                                val h = allHits[i]
                                Column(
                                    modifier = Modifier.fillMaxWidth().clickable { onJump(h.chapter, h.para) }.padding(vertical = 6.dp)
                                ) {
                                    Text(h.chapterTitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${h.context}", fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    } else if (chapterHits.isEmpty()) {
                        Text("全书无命中", fontSize = 12.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}
