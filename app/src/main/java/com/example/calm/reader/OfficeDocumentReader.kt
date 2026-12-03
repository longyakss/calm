package com.example.calm.reader

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import com.example.calm.ui.blockTouchPassthrough

/**
 * Office 文档阅读器（docx）：WebView + docx-preview 渲染。
 * 相比纯文本提取，能忠实保留原文排版——标题层级、表格行列与边框、列表、图片、加粗等。
 * 解析库（jszip / docx-preview）已打包进 assets，完全离线。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OfficeDocumentReader(
    file: File,
    onExit: () -> Unit
) {
    BackHandler { onExit() }

    var webView by remember { mutableStateOf<WebView?>(null) }
    var pageReady by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var renderTimedOut by remember { mutableStateOf(false) }
    // 由 JS 侧渲染完成时置 true（见 viewer.html 的 CalmBridge.docxReady 回调）
    var rendered by remember { mutableStateOf(false) }
    var reloadKey by remember { mutableIntStateOf(0) }

    // 防御：15 秒没渲染出内容就给出可操作提示，而不是一直停在「正在渲染…」
    LaunchedEffect(pageReady, reloadKey, rendered) {
        if (!pageReady || rendered) return@LaunchedEffect
        kotlinx.coroutines.delay(15_000)
        if (!rendered) renderTimedOut = true
    }

    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val isPptx = file.extension.equals("pptx", ignoreCase = true)

    // 预读文件（base64）放后台；WebView onPageFinished 时直接注入，
    // 避免依赖 webView 状态时序（曾出现页面停在「正在渲染…」的竞态）
    var fileB64 by remember(file) { mutableStateOf<String?>(null) }
    LaunchedEffect(file) {
        fileB64 = withContext(Dispatchers.IO) {
            runCatching { android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP) }
                .getOrElse { e ->
                    error = "读取失败：${e.message}"
                    null
                }
        }
    }

    // 兜底：若页面先就绪、base64 后到，则补发一次渲染（重复调用是幂等的——会重建容器）
    LaunchedEffect(fileB64, pageReady) {
        val b64 = fileB64 ?: return@LaunchedEffect
        if (!pageReady) return@LaunchedEffect
        val web = webView ?: return@LaunchedEffect
        val fn = if (isPptx) "calmRenderPptx" else "calmRenderDocx"
        // 仅在尚未渲染出内容时补发，避免与 onPageFinished 的注入重复
        web.evaluateJavascript(
            "(function(){var c=document.getElementById('container');" +
                "if(c&&!c.querySelector('.ppt-slide')&&!c.querySelector('section.docx')){" +
                "window.$fn(${org.json.JSONObject.quote(b64)}, " +
                "${org.json.JSONObject().put("dark", isDark).toString()});}})()",
            null
        )
    }

    // 根节点挡住触摸：顶栏（文件名/留白）不在自家 WebView 的范围内，点击会穿透到后面更靠后的兄弟节点。见 ui/TouchIsolation.kt
    Column(
        modifier = Modifier
            .fillMaxSize()
            .blockTouchPassthrough()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp)
        ) {
            IconButton(onClick = onExit) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
            }
            Text(
                text = file.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            androidx.compose.runtime.key(reloadKey) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        // 便于用 chrome://inspect / CDP 排查渲染问题
                        // 仅 debug 构建开启（release 暴露 chrome://inspect）
                        if (com.example.calm.BuildConfig.DEBUG) {
                            WebView.setWebContentsDebuggingEnabled(true)
                        }
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = true
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        settings.builtInZoomControls = false
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                pageReady = true
                                // 页面就绪后在此直接注入（不依赖外部 LaunchedEffect 的状态时序）
                                val b64 = fileB64 ?: return
                                val fn = if (isPptx) "calmRenderPptx" else "calmRenderDocx"
                                val opts = org.json.JSONObject().put("dark", isDark).toString()
                                view.evaluateJavascript(
                                    "window.$fn(${org.json.JSONObject.quote(b64)}, $opts)", null
                                )
                            }

                            override fun shouldInterceptRequest(
                                view: WebView,
                                request: WebResourceRequest
                            ): WebResourceResponse? {
                                // 图片等资源若来自 docx 内部 blob 以外地址，禁止联网
                                return null
                            }
                        }
                        // JS 侧渲染完成会把 document.title 置为 CALM_DOCX_READY：
                        // 用它作为「渲染成功」信号（比轮询 evaluateJavascript 可靠）
                        webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onReceivedTitle(view: android.webkit.WebView?, title: String?) {
                                if (title == "CALM_DOCX_READY") {
                                    rendered = true
                                    renderTimedOut = false
                                }
                            }
                        }
                        loadUrl("file:///android_asset/docxviewer/viewer.html")
                        webView = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            } // key(reloadKey)

            error?.let { msg ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    Text(msg, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp))
                }
            }
            if (!pageReady && error == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            // 防御：渲染 15 秒无结果 → 给出可操作提示（重试/返回），不再无限转圈
            if (renderTimedOut && error == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(32.dp)
                    ) {
                        Text(
                            "文档渲染超时",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "可能是文件过大或格式不受支持。可重试，或用其他应用打开。",
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.outline
                        )
                        Spacer(Modifier.height(16.dp))
                        Row {
                            OutlinedButton(onClick = {
                                renderTimedOut = false
                                rendered = false
                                pageReady = false
                                reloadKey++
                            }) { Text("重试") }
                            Spacer(Modifier.width(12.dp))
                            TextButton(onClick = onExit) { Text("返回") }
                        }
                    }
                }
            }
        }
    }
}

/** 判断给 WebView 用的深色模式 */
private fun androidx.compose.ui.graphics.Color.luminance(): Float =
    0.2126f * red + 0.7152f * green + 0.0722f * blue
