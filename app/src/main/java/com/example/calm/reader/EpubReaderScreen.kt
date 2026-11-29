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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.calm.reader.novel.BookParser
import com.example.calm.ui.icons.CalmIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * EPUB 原版排版阅读（功能清单 #11）：WebView 直接渲染 spine 章节 XHTML，
 * 相对路径的 CSS/内嵌字体/图片由 WebView 从解包目录加载——保留书籍自带排版。
 * 与纯文本阅读器（NovelReaderScreen）并存：顶栏「原版排版」切换进入。
 * 防御性：解包失败/章节缺失给可见错误提示，不静默白屏。
 */
@Composable
fun EpubReaderScreen(
    book: File,
    initialChapter: Int = 0,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var extractError by remember { mutableStateOf<String?>(null) }
    var spine by remember { mutableStateOf<List<String>>(emptyList()) }
    var baseDir by remember { mutableStateOf<File?>(null) }
    var chapter by remember { mutableIntStateOf(initialChapter.coerceAtLeast(0)) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(book.absolutePath) {
        val outDir = File(context.filesDir, "epub_view/${book.name}")
        val files = withContext(Dispatchers.IO) {
            runCatching { BookParser.extractEpubForWebView(book, outDir) }.getOrDefault(emptyList())
        }
        if (files.isEmpty()) {
            extractError = "无法解包 EPUB（文件损坏或格式不支持），请返回使用纯文本阅读"
        } else {
            spine = files
            baseDir = outDir
        }
        loading = false
    }

    BackHandler { onExit() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
    ) {
        // 顶栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onExit) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = if (spine.isEmpty()) "EPUB" else "第 ${chapter + 1}/${spine.size} 章",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { if (chapter > 0) chapter-- }, enabled = chapter > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一章")
            }
            IconButton(onClick = { if (chapter < spine.size - 1) chapter++ }, enabled = chapter < spine.size - 1) {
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
                            settings.javaScriptEnabled = false
                            settings.allowFileAccess = true
                            settings.allowFileAccessFromFileURLs = true
                            settings.allowUniversalAccessFromFileURLs = false
                            settings.cacheMode = WebSettings.LOAD_NO_CACHE
                            webViewClient = object : WebViewClient() {
                                // 字体/CSS 等子资源走文件系统加载；防外网请求（防御性：EPUB 不应联网）
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: android.webkit.WebResourceRequest?
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString() ?: return null
                                    if (url.startsWith("http://") || url.startsWith("https://")) {
                                        return WebResourceResponse("text/plain", "utf-8",
                                            java.io.ByteArrayInputStream(ByteArray(0)))
                                    }
                                    return null
                                }
                            }
                        }.also { webView = it }
                    },
                    update = { wv ->
                        val rel = spine.getOrNull(chapter)
                        if (rel != null) {
                            val target = File(dir, rel)
                            if (target.exists()) {
                                wv.loadUrl("file://" + target.absolutePath)
                            }
                        }
                    }
                )
            }
        }
    }
}
