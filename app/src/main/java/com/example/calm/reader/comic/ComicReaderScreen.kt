package com.example.calm.reader.comic

import com.example.calm.ui.blockTouchPassthrough
import com.example.calm.ui.icons.CalmIcons

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack



import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.calm.files.ArchiveHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** 漫画页引用：本地图片文件 / 压缩包条目（免解压按需提取） / PDF 页（PdfRenderer 按需渲染） */
sealed class ComicPage {
    abstract val key: String

    data class LocalFile(val file: File) : ComicPage() {
        override val key: String get() = file.absolutePath
    }

    data class ZipEntry(val archive: File, val entryPath: String) : ComicPage() {
        override val key: String get() = archive.absolutePath + "!" + entryPath
    }

    data class PdfPage(val file: File, val pageIndex: Int) : ComicPage() {
        override val key: String get() = file.absolutePath + "#pdf" + pageIndex
    }
}

enum class ComicMode(val label: String) {
    WEBTOON("条漫"),
    PAGED("页漫")
}

/**
 * 双模式看漫画阅读器
 * - 支持本地图片文件夹与 .cbz/.zip 漫画包（免解压按页流式加载）
 * - 条漫模式：LazyColumn 上下无缝连续滚动，支持双指缩放
 * - 页漫模式：HorizontalPager 左右翻页，支持日漫从右到左方向切换，双指缩放
 * - 点击画面呼出/隐藏控制栏，随时切换模式与方向
 */
@Composable
fun ComicReaderScreen(
    comic: File,
    initialPage: Int = 0,
    onExit: () -> Unit,
    onProgressChanged: (Int) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    var pages by remember { mutableStateOf<List<ComicPage>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var mode by remember { mutableStateOf(ComicMode.WEBTOON) }
    var rtl by remember { mutableStateOf(true) } // 页漫默认日漫方向（从右到左）
    var showControls by remember { mutableStateOf(true) }
    var currentPage by remember { mutableIntStateOf(0) }

    // 页列表加载（IO）
    LaunchedEffect(comic) {
        pages = withContext(Dispatchers.IO) { loadComicPages(comic) }
        loading = false
        currentPage = initialPage.coerceIn(0, maxOf(pages.size - 1, 0))
    }

    LaunchedEffect(currentPage) {
        if (pages.isNotEmpty()) onProgressChanged(currentPage.coerceIn(0, pages.size - 1))
    }

    // 返回手势退出阅读器
    BackHandler { onExit() }
    // 音量键翻页接管
    com.example.calm.reader.ReaderShortcutsActiveMarker()

    // 根节点挡住触摸：加载中/无图片时内容区只有进度圈或一行提示，没有 pointer-input，
    // 点击会穿透到同一容器里更靠后的兄弟节点（曾因此点到底下的浏览器网页）。见 ui/TouchIsolation.kt
    Box(
        modifier = Modifier
            .fillMaxSize()
            .blockTouchPassthrough()
            .background(Color.Black)
    ) {
        when {
            loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
            }
            pages.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("未找到图片页面", color = Color.White)
                }
            }
            mode == ComicMode.WEBTOON -> {
                WebtoonPager(
                    pages = pages,
                    initialPage = currentPage,
                    onCurrentChanged = { currentPage = it },
                    onPageTap = { showControls = !showControls }
                )
            }
            else -> {
                PagedPager(
                    pages = pages,
                    initialPage = currentPage,
                    rtl = rtl,
                    onCurrentChanged = { currentPage = it },
                    onPageTap = { showControls = !showControls }
                )
            }
        }

        // 控制栏
        if (showControls && !loading) {
            // 顶部栏
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .statusBarsPadding()
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                IconButton(onClick = onExit) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出", tint = Color.White)
                }
                Text(
                    text = comic.name,
                    color = Color.White,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                // 模式切换
                TextButton(onClick = { mode = if (mode == ComicMode.WEBTOON) ComicMode.PAGED else ComicMode.WEBTOON }) {
                    Icon(
                        if (mode == ComicMode.WEBTOON) CalmIcons.MenuBook else CalmIcons.ViewAgenda,
                        contentDescription = null,
                        Modifier.size(16.dp),
                        tint = Color.White
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (mode == ComicMode.WEBTOON) "切页漫" else "切条漫",
                        color = Color.White,
                        fontSize = 12.sp
                    )
                }
                // 页漫方向切换（仅页漫模式显示）
                if (mode == ComicMode.PAGED) {
                    TextButton(onClick = { rtl = !rtl }) {
                        Icon(
                            CalmIcons.SwapHoriz,
                            contentDescription = null,
                            Modifier.size(16.dp),
                            tint = Color.White
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (rtl) "日漫" else "普通", color = Color.White, fontSize = 12.sp)
                    }
                }
            }

            // 底部页码
            Text(
                text = "${(currentPage + 1).coerceAtMost(pages.size)} / ${pages.size}",
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 12.dp)
            )
        }
    }
}

// ================= 条漫模式：连续滚动 =================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WebtoonPager(
    pages: List<ComicPage>,
    initialPage: Int,
    onCurrentChanged: (Int) -> Unit,
    onPageTap: () -> Unit
) {
    val listState = rememberLazyListState()

    LaunchedEffect(pages, initialPage) {
        if (pages.isNotEmpty()) {
            listState.scrollToItem(initialPage.coerceIn(0, pages.size - 1))
        }
    }
    LaunchedEffect(listState, pages.size) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            onCurrentChanged(index.coerceIn(0, maxOf(pages.size - 1, 0)))
        }
    }
    // 音量键：条漫滚动约一屏
    LaunchedEffect(listState, pages.size) {
        com.example.calm.reader.ReaderShortcuts.pageDelta.collect { delta ->
            if (pages.isEmpty()) return@collect
            val viewport = listState.layoutInfo.viewportSize.height.toFloat().coerceAtLeast(1f)
            if (delta > 0) {
                listState.animateScrollBy(viewport * 0.9f)
            } else {
                listState.animateScrollBy(-viewport * 0.9f)
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(0.dp) // 无缝零间距
    ) {
        itemsIndexed(pages, key = { _, page -> page.key }) { _, page ->
            ComicPageImage(
                page = page,
                webtoon = true,
                onTap = onPageTap,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ================= 页漫模式：左右翻页 =================
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PagedPager(
    pages: List<ComicPage>,
    initialPage: Int,
    rtl: Boolean,
    onCurrentChanged: (Int) -> Unit,
    onPageTap: () -> Unit
) {
    val pagerState = rememberPagerState(initialPage = initialPage.coerceIn(0, maxOf(pages.size - 1, 0))) {
        pages.size
    }
    LaunchedEffect(pagerState, pages.size) {
        snapshotFlow { pagerState.currentPage }.collect { index ->
            onCurrentChanged(index.coerceIn(0, maxOf(pages.size - 1, 0)))
        }
    }
    // 音量键：单页翻页
    LaunchedEffect(pagerState, pages.size) {
        com.example.calm.reader.ReaderShortcuts.pageDelta.collect { delta ->
            if (pages.isEmpty()) return@collect
            val target = (pagerState.currentPage + delta).coerceIn(0, pages.size - 1)
            pagerState.animateScrollToPage(target)
        }
    }

    // 日漫 RTL：从右往左翻
    androidx.compose.runtime.CompositionLocalProvider(
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { index ->
            ComicPageImage(
                page = pages[index],
                webtoon = false,
                onTap = onPageTap,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

// ================= 单页渲染（双指缩放 + 双击复位 + 加载状态） =================
@Composable
private fun ComicPageImage(
    page: ComicPage,
    webtoon: Boolean,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var scale by remember(page.key) { mutableStateOf(1f) }
    var offsetX by remember(page.key) { mutableStateOf(0f) }
    var offsetY by remember(page.key) { mutableStateOf(0f) }

    // 压缩包条目按需提取到缓存 / PDF 页按需渲染
    var imageModel: Any? by remember(page.key) { mutableStateOf((page as? ComicPage.LocalFile)?.file) }
    LaunchedEffect(page.key) {
        when (page) {
            is ComicPage.ZipEntry -> {
                imageModel = withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "comic_pages/" + page.archive.name + "_" + page.archive.length() % 1000000)
                    val dest = File(dir, page.entryPath.substringAfterLast('/'))
                    if (!dest.exists() || dest.length() == 0L) {
                        ArchiveHelper.extractEntry(page.archive, page.entryPath, dest)
                    }
                    dest.takeIf { it.exists() && it.length() > 0 }
                }
            }
            is ComicPage.PdfPage -> {
                imageModel = withContext(Dispatchers.IO) {
                    renderPdfPageToCache(context, page.file, page.pageIndex)
                }
            }
            else -> Unit
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        val model = imageModel
        if (model != null) {
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = if (webtoon) ContentScale.FillWidth else ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offsetX
                        translationY = offsetY
                    }
                    .pointerInput(page.key) {
                        // 双指捏合缩放（精确消费：未放大时单指拖动透传给翻页/滚动）
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val zoomChange = event.calculateZoom()
                                if (zoomChange != 1f) {
                                    scale = (scale * zoomChange).coerceIn(1f, 5f)
                                    if (scale > 1f) {
                                        val pan = event.calculatePan()
                                        offsetX += pan.x
                                        offsetY += pan.y
                                    } else {
                                        offsetX = 0f
                                        offsetY = 0f
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .pointerInput(page.key) {
                        detectTapGestures(
                            onTap = { onTap() },
                            onDoubleTap = {
                                if (scale > 1f) {
                                    scale = 1f
                                    offsetX = 0f
                                    offsetY = 0f
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    }
            )
        } else {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp))
        }
    }
}

// ================= 页列表加载与自然排序 =================

/** 文件夹：本地图片文件；压缩包：图片条目（免解压）；PDF：逐页渲染 */
private suspend fun loadComicPages(comic: File): List<ComicPage> = withContext(Dispatchers.IO) {
    if (comic.extension.lowercase() == "pdf") {
        runCatching {
            android.os.ParcelFileDescriptor.open(comic, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                val renderer = android.graphics.pdf.PdfRenderer(pfd)
                val pages = (0 until renderer.pageCount).map { ComicPage.PdfPage(comic, it) }
                renderer.close()
                pages
            }
        }.getOrDefault(emptyList())
    } else if (comic.isDirectory) {
        comic.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in ArchiveHelper.imageExtensions }
            ?.sortedWith { a, b -> a.name.naturalCompare(b.name) }
            ?.map { ComicPage.LocalFile(it) }
            ?: emptyList()
    } else {
        ArchiveHelper.listEntries(comic)
            .filter { entry ->
                !entry.isDirectory &&
                    !entry.path.contains("__MACOSX") &&
                    entry.path.substringAfterLast('.').lowercase() in ArchiveHelper.imageExtensions
            }
            .sortedWith(Comparator { a, b -> a.path.naturalCompare(b.path) })
            .map { ComicPage.ZipEntry(comic, it.path) }
    }
}

/** 自然排序：数字段按数值比较（1, 2, 10 而非 1, 10, 2） */
private fun String.naturalCompare(other: String): Int {
    var i = 0
    var j = 0
    while (true) {
        if (i >= length && j >= other.length) return 0
        if (i >= length) return -1
        if (j >= other.length) return 1
        val ca = this[i]
        val cb = other[j]
        if (ca.isDigit() && cb.isDigit()) {
            var i2 = i
            while (i2 < length && this[i2].isDigit()) i2++
            var j2 = j
            while (j2 < other.length && other[j2].isDigit()) j2++
            val na = substring(i, i2).toLongOrNull() ?: 0L
            val nb = other.substring(j, j2).toLongOrNull() ?: 0L
            if (na != nb) return if (na < nb) -1 else 1
            i = i2
            j = j2
        } else {
            val d = ca.compareTo(cb)
            if (d != 0) return d
            i++
            j++
        }
    }
}

/** PdfRenderer 渲染单页到缓存 JPEG（2x 缩放保证清晰度） */
private fun renderPdfPageToCache(context: android.content.Context, pdfFile: File, pageIndex: Int): File? = runCatching {
    val cacheDir = File(
        context.cacheDir,
        "comic_pdf/" + pdfFile.name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_") + "_" + pdfFile.length() % 1000000
    )
    cacheDir.mkdirs()
    val dest = File(cacheDir, "page_$pageIndex.jpg")
    if (dest.exists() && dest.length() > 0) return dest

    android.os.ParcelFileDescriptor.open(pdfFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
        val renderer = android.graphics.pdf.PdfRenderer(pfd)
        renderer.use { r ->
            if (pageIndex >= r.pageCount) return null
            r.openPage(pageIndex).use { page ->
                val scale = 2f
                val w = (page.width * scale).toInt()
                val h = (page.height * scale).toInt()
                val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                bmp.eraseColor(android.graphics.Color.WHITE)
                val matrix = android.graphics.Matrix().apply { setScale(scale, scale) }
                page.render(bmp, null, matrix, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                dest.outputStream().use { out ->
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                }
                bmp.recycle()
            }
        }
    }
    dest.takeIf { it.exists() && it.length() > 0 }
}.getOrNull()
