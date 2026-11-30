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
    // spine 用普通可变持有：它只在整书解包完成时写一次，
    // 放进 Compose 状态会导致 update 块读取状态、触发整列 when 重组、WebView 反复重建
    val spineRef = remember { java.util.concurrent.atomic.AtomicReference<List<String>>(emptyList()) }
    var spineSize by remember { mutableIntStateOf(0) }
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
            spineRef.set(files)
            spineSize = files.size
            baseDir = outDir
            registerSpine(outDir, files)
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
                text = if (spineSize == 0) "EPUB" else "第 ${chapter + 1}/${spineSize} 章",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { if (chapter > 0) chapter-- }, enabled = chapter > 0) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "上一章")
            }
            IconButton(
                onClick = {
                    val n = spineRef.get().size
                    if (chapter < n - 1) chapter++
                },
                enabled = chapter < spineSize - 1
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
                            // JS 仅用于插图失败提示/章节拼接（本地注入，不执行书内容脚本）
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
                                    view?.evaluateJavascript(EPUB_IMAGE_FALLBACK_JS, null)
                                }
                            }
                        }.also { webView = it }
                    },
                    update = { /* 章节切换由下方 LaunchedEffect(chapter) 驱动 */ }
                )
                // 章节切换统一入口：读 spineRef(非状态),显式 loadUrl
                LaunchedEffect(chapter, spineSize, dir.absolutePath) {
                    val wv = webView ?: return@LaunchedEffect
                    val rel = spineRef.get().getOrNull(chapter) ?: return@LaunchedEffect
                    val target = File(dir, rel)
                    if (!target.exists()) {
                        android.widget.Toast.makeText(context, "章节文件缺失：$rel", android.widget.Toast.LENGTH_SHORT).show()
                        return@LaunchedEffect
                    }
                    wv.loadUrl("file://" + target.absolutePath)
                    // 壳页兜底：章文件正文过少时，把后续章节拼入同一文档
                    kotlinx.coroutines.delay(600)
                    runCatching { appendFollowingIfShell(wv, dir, chapter) }
                }
            }
        }
    }
}

/**
 * 壳页兜底：某些 EPUB 的 spine 章文件只是封面/目录，正文散在后续文件中。
 * 若当前页正文过少（<400 字），把后续最多 5 个章节文件按序拼进同一文档，
 * 并把相对图片/CSS 路径改写为绝对 file:// 路径，插图照常显示。
 */
private fun appendFollowingIfShell(wv: WebView, dir: File, chapter: Int) {
    val probe = "javascript:(function(){" +
        "if(!document.body||document.body.dataset.calmAppended)return -1;" +
        "return document.body.innerText.replace(/\\s/g,'').length;})();"
    wv.evaluateJavascript(probe) { raw ->
        val n = raw?.trim()?.trim('"')?.toIntOrNull() ?: return@evaluateJavascript
        if (n < 0 || n >= 400) return@evaluateJavascript
        val sb = StringBuilder()
        for (i in (chapter + 1)..(chapter + 5)) {
            if (i < 0) break
            sb.append(chapterHtml(dir, i))
        }
        if (sb.isEmpty()) return@evaluateJavascript
        val b64 = android.util.Base64.encodeToString(
            sb.toString().toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP
        )
        val js = "javascript:(function(){try{" +
            "if(!document.body||document.body.dataset.calmAppended)return;" +
            "document.body.dataset.calmAppended='1';" +
            "var s=atob('$b64');" +
            "var d=document.createElement('div');" +
            "d.style.marginTop='24px';d.style.paddingTop='12px';" +
            "d.style.borderTop='1px dashed rgba(128,128,128,.4)';" +
            "d.innerHTML=s;" +
            "document.body.appendChild(d);" +
            "document.querySelectorAll('img').forEach(function(im){if(!im.complete||im.naturalWidth===0)showImgError(im);});" +
            "}catch(e){}})();"
        wv.evaluateJavascript(js, null)
    }
}

/** 读取第 i 章文件并返回可内联的 HTML 片段（图片/链接相对路径改写为 file:// 绝对路径） */
private fun chapterHtml(dir: File, index: Int): String {
    val files = spineCache.getOrPut(dir.absolutePath) { emptyList() }
    val rel = files.getOrNull(index) ?: return ""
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

/** spine 列表缓存（章节 HTML 拼接时按索引取文件） */
private val spineCache = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

/** 外层读取:登记 spine 用于 chapterHtml 查表 */
internal fun registerSpine(dir: File, rels: List<String>) {
    spineCache[dir.absolutePath] = rels
}

/** 插图加载失败兜底：把损坏/缺失的 <img> 替换成可见占位与文件名 */
private const val EPUB_IMAGE_FALLBACK_JS =
    "javascript:(function(){" +
        "if(window.__calmImgFallback)return;window.__calmImgFallback=true;" +
        "window.showImgError=function(im){" +
        "try{if(im.dataset.calmErr)return;im.dataset.calmErr='1';" +
        "var span=document.createElement('span');" +
        "span.style.cssText='display:inline-block;padding:8px 12px;border:1px dashed #c66;" +
        "color:#c66;font-size:13px;border-radius:4px;margin:6px 0;';" +
        "var src=im.getAttribute('src')||'';" +
        "var name=src.split('/').pop();" +
        "try{name=decodeURIComponent(name);}catch(e2){}" +
        "span.textContent='[插图加载失败]'+(name?': '+name:'');" +
        "if(im.parentNode){im.parentNode.replaceChild(span,im);}" +
        "}catch(e){}};" +
        "document.querySelectorAll('img').forEach(function(im){" +
        "if(im.complete&&im.naturalWidth===0)showImgError(im);" +
        "else im.addEventListener('error',function(){showImgError(im);});" +
        "});" +
        "})();"
