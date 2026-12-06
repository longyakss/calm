package com.example.calm.reader

import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.calm.reader.novel.BookParser
import com.example.calm.ui.blockTouchPassthrough
import com.example.calm.ui.icons.CalmIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * EPUB 原版排版阅读（功能清单 #11）：WebView 直接渲染目录条目对应的章节 XHTML，
 * 相对路径的 CSS/内嵌字体/图片由 WebView 从解包目录加载——保留书籍自带排版。
 * 章节按 NCX/nav 目录条目聚合（一章 = 一个目录条目 + 其后的续章文件），
 * 与纯文本阅读器的章节划分/序号一致；顶栏「原版/纯文本」切换。
 * 防御性：解包失败/章节缺失给可见错误提示，不静默白屏。
 */
@Composable
fun EpubReaderScreen(
    book: File,
    initialChapter: Int = 0,
    onExit: (chapter: Int) -> Unit
) {
    val context = LocalContext.current

    // 插图失败兜底 JS 从 assets/js 加载（P6：消灭字符串常量转义）
    val imageFallbackJs = remember { com.example.calm.core.Assets.loadJs(context, "epub_image_fallback.js") }

    var extractError by remember { mutableStateOf<String?>(null) }
    // 章节列表用普通可变持有：它只在整书解包完成时写一次，
    // 放进 Compose 状态会导致 update 块读取状态、触发整列 when 重组、WebView 反复重建
    val chaptersRef = remember { java.util.concurrent.atomic.AtomicReference<List<BookParser.EpubViewChapter>>(emptyList()) }
    val chapterCountRef = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    var chapterCount by remember { mutableIntStateOf(0) }
    var baseDir by remember { mutableStateOf<File?>(null) }
    var chapter by remember { mutableIntStateOf(initialChapter.coerceAtLeast(0)) }
    var loading by remember { mutableStateOf(true) }
    // 当前章需要拼接的续章 HTML（loadUrl 前设置，onPageFinished 时一次性插入）
    val pendingAppendRef = remember { java.util.concurrent.atomic.AtomicReference<String?>(null) }

    LaunchedEffect(book.absolutePath) {
        val outDir = File(context.filesDir, "epub_view/${book.name}")
        val chapters = withContext(Dispatchers.IO) {
            runCatching { BookParser.extractEpubForWebView(book, outDir) }.getOrDefault(emptyList())
        }
        if (chapters.isEmpty()) {
            extractError = "无法解包 EPUB（文件损坏或格式不支持），请返回使用纯文本阅读"
        } else {
            chaptersRef.set(chapters)
            chapterCountRef.set(chapters.size)
            chapterCount = chapters.size
            baseDir = outDir
            // initialChapter 来自纯文本阅读器，两边章节划分一致，越界时收敛到最后一章
            if (chapter >= chapters.size) chapter = chapters.size - 1
        }
        loading = false
    }

    BackHandler { onExit(chapter) }

    // 根节点挡住触摸：解包中/出错时内容区没有 pointer-input，点击会穿透到后面更靠后的兄弟节点。见 ui/TouchIsolation.kt
    Column(
        modifier = Modifier
            .fillMaxSize()
            .blockTouchPassthrough()
            .statusBarsPadding()
    ) {
        // 顶栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = { onExit(chapter) }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            val chapterTitle = chaptersRef.get().getOrNull(chapter)?.title
            Text(
                text = if (chapterCount == 0) "EPUB" else (chapterTitle ?: "第 ${chapter + 1} 章"),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (chapterCount > 0) {
                Text(
                    text = "${chapter + 1}/$chapterCount",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )
                Spacer(Modifier.width(4.dp))
            }
            // 与原版模式对称的「纯文本」切换：把当前章节回传给纯文本阅读器
            TextButton(onClick = { onExit(chapter) }) {
                Text("纯文本", fontSize = 12.sp)
            }
            IconButton(onClick = { if (chapter > 0) chapter-- }, enabled = chapter > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一章")
            }
            IconButton(
                onClick = { if (chapter < chapterCountRef.get() - 1) chapter++ },
                enabled = chapter < chapterCount - 1
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "下一章")
            }
        }

        when {
            loading -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            extractError != null -> {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(extractError!!, color = MaterialTheme.colorScheme.error)
                }
            }
            else -> {
                val dir = baseDir ?: return
                var webView by remember { mutableStateOf<WebView?>(null) }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            // JS 仅用于插图失败提示/续章拼接（本地注入，不执行书内容脚本）
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = false
                            settings.allowFileAccess = true
                            settings.allowFileAccessFromFileURLs = true
                            settings.allowUniversalAccessFromFileURLs = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            webViewClient = object : WebViewClient() {
                                // 字体/CSS/图片走文件系统加载；http(s) 一律拦截（EPUB 不应联网）
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: android.webkit.WebResourceRequest?
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString() ?: return null
                                    if (url.startsWith("http://") || url.startsWith("https://")) {
                                        return WebResourceResponse(
                                            "text/plain", "utf-8",
                                            java.io.ByteArrayInputStream(ByteArray(0))
                                        )
                                    }
                                    return null
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    // 插图失败兜底：损坏/缺失也显示可见占位（失败可见）
                                    view?.evaluateJavascript(imageFallbackJs, null)
                                    // 续章拼接：一章拆在多个 xhtml 文件时，把后续文件正文追加到当前页
                                    val extra = pendingAppendRef.getAndSet(null) ?: return
                                    view?.evaluateJavascript(buildAppendJs(extra), null)
                                }
                            }
                        }.also { webView = it }
                    },
                    update = { /* 章节切换由下方 LaunchedEffect(chapter) 驱动 */ }
                )
                // 章节切换统一入口：读 chaptersRef(非状态),显式 loadUrl
                LaunchedEffect(chapter, chapterCount, dir.absolutePath) {
                    val wv = webView ?: return@LaunchedEffect
                    val chapterData = chaptersRef.get().getOrNull(chapter) ?: return@LaunchedEffect
                    val first = chapterData.files.firstOrNull() ?: return@LaunchedEffect
                    val target = File(dir, first)
                    if (!target.exists()) {
                        android.widget.Toast.makeText(context, "章节文件缺失：$first", android.widget.Toast.LENGTH_SHORT).show()
                        return@LaunchedEffect
                    }
                    // 续章正文在本页 onPageFinished 时插入（相对图片/链接改写为 file:// 绝对路径）
                    val extra = chapterData.files.drop(1)
                        .joinToString("") { chapterHtml(dir, it) }
                        .ifBlank { null }
                    pendingAppendRef.set(extra)
                    wv.loadUrl("file://" + target.absolutePath)
                }
            }
        }
    }
}

/**
 * 把续章 HTML 片段插入当前 WebView 文档。用 base64 传输避免引号/换行转义问题；
 * 注意 atob 得到的是「字节串」，必须按 UTF-8 解码后再给 innerHTML（否则中文变乱码）。
 * 插入后对坏图触发 showImgError（函数由 epub_image_fallback.js 定义，缺失时跳过）。
 */
private fun buildAppendJs(extraHtml: String): String {
    val b64 = android.util.Base64.encodeToString(
        extraHtml.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
    )
    return "javascript:(function(){try{" +
        "if(!document.body)return;" +
        "var bin=atob('$b64');" +
        "var bytes=new Uint8Array(bin.length);" +
        "for(var i=0;i<bin.length;i++)bytes[i]=bin.charCodeAt(i);" +
        "var s=new TextDecoder('utf-8').decode(bytes);" +
        "var d=document.createElement('div');" +
        "d.style.marginTop='24px';d.style.paddingTop='12px';" +
        "d.style.borderTop='1px dashed rgba(128,128,128,.4)';" +
        "d.innerHTML=s;" +
        "document.body.appendChild(d);" +
        "if(typeof showImgError==='function'){" +
        "document.querySelectorAll('img').forEach(function(im){if(!im.complete||im.naturalWidth===0)showImgError(im);});" +
        "}" +
        "}catch(e){}})();"
}

/** 读取续章文件并返回可内联的 HTML 片段（图片/链接相对路径改写为 file:// 绝对路径） */
private fun chapterHtml(dir: File, rel: String): String {
    val f = File(dir, rel)
    if (!f.exists()) return ""
    val raw = runCatching { f.readText() }.getOrNull() ?: return ""
    val body = Regex("<body[^>]*>([\\s\\S]*)</body>", RegexOption.IGNORE_CASE)
        .find(raw)?.groupValues?.get(1) ?: raw
    val baseDir = f.parentFile ?: dir
    return body
        .replace(Regex("(<(?:img|image|source)\\b[^>]*?\\b(?:src|xlink:href)\\s*=\\s*[\"'])(?!https?://|file:|data:|#)([^\"']+)",
            RegexOption.IGNORE_CASE)) { m ->
            m.groupValues[1] + java.io.File(baseDir, m.groupValues[2].substringBefore('#')).toURI().toString()
        }
        .replace(Regex("(<link\\b[^>]*?\\bhref\\s*=\\s*[\"'])(?!https?://|file:|data:)([^\"']+)",
            RegexOption.IGNORE_CASE)) { m ->
            m.groupValues[1] + java.io.File(baseDir, m.groupValues[2].substringBefore('#')).toURI().toString()
        }
}
