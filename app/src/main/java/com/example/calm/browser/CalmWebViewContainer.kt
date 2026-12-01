package com.example.calm.browser

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.FrameLayout
import android.widget.Toast
import com.example.calm.downloader.DownloadManager
import com.example.calm.plugins.AdBlockManager
import com.example.calm.plugins.Userscript
import com.example.calm.plugins.UserscriptManager
import com.example.calm.vault.PasswordVaultRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLDecoder

/** 容器级后台协程域（历史记录等轻量后台任务） */
private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** WebView 下载监听捕获的请求 */
data class WebDownloadRequest(val url: String, val fileName: String)

/** 桌面版 UA（UA 切换用） */
private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

/**
 * 增强型多标签 WebView 核心组件
 * - 每个标签页独立 WebView 实例，切换标签保留页面状态
 * - shouldInterceptRequest 媒体嗅探钩子（.m3u8/.mp4/.mp3/.flv/.aac/.webm 等）
 * - setDownloadListener 下载接管：解析 Content-Disposition 文件名 + Cookie 传递 → DownloadManager
 * - onConsoleMessage Console 日志捕获
 * - 长按输入框 JS 钩子 → CalmBridge.onInputLongPressed（阶段六密码管理器预留）
 */
@Composable
fun CalmWebViewContainer(
    manager: BrowserTabManager,
    modifier: Modifier = Modifier,
    onExpandVideo: (String, String) -> Unit = { _, _ -> }
) {    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingDownload by remember { mutableStateOf<WebDownloadRequest?>(null) }
    var pendingExternalUrl by remember { mutableStateOf<String?>(null) }
    var containerRef by remember { mutableStateOf<FrameLayout?>(null) }

    // 广告屏蔽开关（实时）
    var adBlockEnabled by remember { mutableStateOf(false) }
    var adBlockRules by remember { mutableStateOf<List<String>>(emptyList()) }
    var subscribedDomains by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(Unit) {
        AdBlockManager.enabledFlow(context).collect { adBlockEnabled = it }
    }
    LaunchedEffect(Unit) {
        AdBlockManager.customRulesFlow(context).collect { adBlockRules = it }
    }
    LaunchedEffect(Unit) {
        com.example.calm.plugins.AdBlockManager.subscribedDomainsFlow(context).collect { subscribedDomains = it }
    }

    // 油猴脚本（页面加载完成时按 @match 注入）
    var userScripts by remember { mutableStateOf<List<Userscript>>(emptyList()) }
    LaunchedEffect(Unit) {
        UserscriptManager.scriptsFlow(context).collect { userScripts = it }
    }

    // 长按输入框自动填充流程
    var autofillDomain by remember { mutableStateOf<String?>(null) }
    var autofillMatched by remember { mutableStateOf<com.example.calm.vault.VaultEntry?>(null) }
    var autofillPwdInput by remember { mutableStateOf("") }

    // 划词：翻译 / AI 解释浮条
    var selectedText by remember { mutableStateOf<String?>(null) }
    var textResult by remember { mutableStateOf<Pair<String, String>?>(null) }
    var textResultBusy by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx -> FrameLayout(ctx).also { containerRef = it } },
            modifier = Modifier.fillMaxSize()
        )

        // 划词浮条：翻译（ML Kit 离线）/ AI 解释
        selectedText?.let { text ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(22.dp))
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "「${text.take(16)}…」",
                    color = Color.White,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 110.dp)
                )
                TextButton(onClick = {
                    selectedText = null
                    textResultBusy = true
                    textResult = "翻译" to ""
                    scope.launch {
                        val result = com.example.calm.plugins.translateTextToChinese(text)
                        textResultBusy = false
                        textResult = "翻译" to (result ?: "翻译失败（首次使用需联网下载语言包）")
                    }
                }) { Text("翻译", color = Color.White, fontSize = 12.sp) }
                TextButton(onClick = {
                    selectedText = null
                    textResultBusy = true
                    textResult = "AI 解释" to ""
                    scope.launch {
                        val cfg = com.example.calm.plugins.ai.AiAssistantManager.loadConfig(context)
                        val result = runCatching {
                            com.example.calm.plugins.ai.AiAssistantManager.chatStream(
                                cfg,
                                listOf(
                                    "system" to "用中文简洁解释用户给定的词语或句子，包括含义、背景与用法，不超过 150 字。",
                                    "user" to text
                                )
                            ) { delta ->
                                val cur = textResult
                                if (cur != null && cur.first == "AI 解释") textResult = "AI 解释" to (cur.second + delta)
                            }
                        }.getOrElse { e -> "请求失败：${e.message}\n\n请先在「AI 助手 → ⚙」中配置服务" }
                        textResultBusy = false
                        textResult = "AI 解释" to result
                    }
                }) { Text("AI 解释", color = Color.White, fontSize = 12.sp) }
                IconButton(onClick = { selectedText = null }) {
                    Icon(Icons.Default.Close, contentDescription = "忽略", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }
        }
    }

    // 当前标签页变化：切换挂载的 WebView（延迟创建 + 销毁已关闭标签的实例）
    val current = manager.currentTab()
    LaunchedEffect(current?.id, containerRef) {
        val container = containerRef ?: return@LaunchedEffect
        // 释放已关闭标签页的 WebView（先脱离父容器再 destroy）
        manager.doomedWebViews.removeAll { web ->
            (web.parent as? ViewGroup)?.removeView(web)
            web.destroy()
            true
        }
        container.removeAllViews()
        if (current != null) {
            val web = current.webView ?: createWebView(
                context = context,
                manager = manager,
                tab = current,
                adBlockEnabled = adBlockEnabled,
                adBlockRules = adBlockRules,
                subscribedDomains = subscribedDomains,
                userScripts = { userScripts },
                onDownloadRequest = { pendingDownload = it },
                onExternalLink = { pendingExternalUrl = it },
                onAutofillRequest = { domain, _ ->
                    // 长按输入框 → 密码库验证 → 自动填充
                    if (!PasswordVaultRepository.isInitialized(context)) {
                        Toast.makeText(context, "密码库为空，请先在「密码管理器」添加账号", Toast.LENGTH_SHORT).show()
                    } else {
                        scope.launch {
                            val matched = PasswordVaultRepository.matchEntries(context, domain)
                            if (matched.isEmpty()) {
                                Toast.makeText(context, "没有匹配「$domain」的保存账号", Toast.LENGTH_SHORT).show()
                            } else {
                                autofillDomain = domain
                                autofillMatched = matched.first()
                                autofillPwdInput = ""
                            }
                        }
                    }
                },
                onTextSelected = { text ->
                    if (text != selectedText) selectedText = text
                },
                onLinkCaptured = { url ->
                    if (DownloadLinkScanner.DeepProbeState.isActive(current.id)) {
                        // 深度探测中：捕获直链静默归入下载候选（不弹下载确认框）
                        DownloadLinkScanner.DeepProbeState.captured++
                        val probeUrl = url
                        containerScope.launch {
                            val c = DownloadLinkScanner.probe(
                                current.url,
                                listOf(probeUrl to "深度探测")
                            ).firstOrNull() ?: DownloadCandidate(
                                probeUrl, probeUrl.substringAfterLast('/'), "链接", "", "click"
                            )
                            if (current.downloadCandidates.none { it.url == c.url }) {
                                current.downloadCandidates.add(c.copy(source = "click"))
                            }
                        }
                    } else {
                        // 常规点击捕获：弹下载确认（Cookie 传递）
                        pendingDownload = WebDownloadRequest(
                            url,
                            guessFileName(url, null, null)
                        )
                        // 点击捕获的直链被 preventDefault，不会产生网络请求——主动录入嗅探列表
                        // 归类规则：视频/音频/图片/文档保持原类；安装包/压缩包等其余一律归「链接」Tab
                        val capType0 = detectResourceType(url) ?: "link"
                        val ext = url.substringBefore('?').substringAfterLast('.').lowercase()
                        val capType = if (capType0 == "doc" && ext in setOf("apk", "exe", "msi", "dmg", "ipa", "zip", "rar", "7z", "gz", "tar", "torrent")) {
                            "link"
                        } else {
                            capType0
                        }
                        manager.currentTab()?.let { capTab ->
                            manager.addSniffed(capTab, SniffedResource(url, capType, capTab.title, pageUrl = capTab.url))
                        }
                    }
                }
            ).also { current.webView = it }
            // 视频播放轮询：YouTube 等站点的 media 事件不冒泡出播放器封装，
            // 每 2 秒读一次 <video> 播放态 + src（blob 或直链），比事件钩子可靠
            containerScope.launch {
                val pollWeb = web
                val pollTab = current
                val reported = mutableSetOf<String>()
                while (pollTab.webView === pollWeb && pollWeb.parent != null) {
                    kotlinx.coroutines.delay(2000)
                    if (!com.example.calm.browser.VideoPlayPolicy.forceInternalPlayer) continue
                    runCatching {
                        pollWeb.evaluateJavascript(VIDEO_POLL_JS) { json ->
                            runCatching {
                                val src = org.json.JSONTokener(json ?: "null").nextValue()?.toString() ?: ""
                                if (src.isNotBlank() && src !in reported) {
                                    reported.add(src)
                                    handleWebVideoPlaying(pollTab, manager, src)
                                }
                            }
                        }
                    }
                }
            }
            (web.parent as? ViewGroup)?.removeView(web)
            container.addView(
                web,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            current.pendingUrl?.let {
                web.loadUrl(it)
                current.pendingUrl = null
            }
            current.url = web.url ?: current.url
            current.canGoBack = web.canGoBack()
            current.canGoForward = web.canGoForward()
        }
    }

    // 桌面 / 手机 UA 切换实时生效
    LaunchedEffect(manager.desktopMode) {
        manager.tabs.forEach { tab ->
            tab.webView?.settings?.userAgentString = if (manager.desktopMode) {
                DESKTOP_UA
            } else {
                // 净化的默认 UA（去 wv 标记，兼容识别 WebView 就降级的站点）
                com.example.calm.identity.IdentityManager.sanitizedDefaultUa(context)
            }
        }
    }

    // 下载确认弹窗 → 移交 DownloadManager（带 Cookie）
    pendingDownload?.let { request ->
        AlertDialog(
            onDismissRequest = { pendingDownload = null },
            title = { Text("下载文件") },
            text = {
                Text(
                    text = "${request.fileName}\n\n${request.url}",
                    maxLines = 6
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val cookie = CookieManager.getInstance().getCookie(request.url)
                    DownloadManager.enqueueDownload(request.url, request.fileName, cookie)
                    pendingDownload = null
                }) { Text("开始下载") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("download_url", request.url))
                        Toast.makeText(context, "下载链接已复制", Toast.LENGTH_SHORT).show()
                    }) { Text("复制链接") }
                    TextButton(onClick = { pendingDownload = null }) { Text("取消") }
                }
            }
        )
    }

    // 跳转外部应用二次确认弹窗（严禁静默跳转）
    pendingExternalUrl?.let { url ->
        val scheme = runCatching { Uri.parse(url).scheme }.getOrNull() ?: "未知协议"
        AlertDialog(
            onDismissRequest = { pendingExternalUrl = null },
            title = { Text("网页请求打开外部应用") },
            text = {
                Text(
                    text = "网页请求通过「$scheme」协议唤起外部应用：\n\n$url\n\n\n仅对你信任的目标允许跳转。",
                    maxLines = 8
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = pendingExternalUrl
                    pendingExternalUrl = null
                    if (target != null) launchExternal(context, target)
                }) { Text("允许跳转") }
            },
            dismissButton = {
                TextButton(onClick = { pendingExternalUrl = null }) { Text("取消") }
            }
        )
    }

    // 长按输入框自动填充：验证（指纹/主密码）后精准注入
    val autofillEntry = autofillMatched
    if (autofillDomain != null && autofillEntry != null) {
        val current = manager.currentTab()
        val biometricReady = remember {
            PasswordVaultRepository.isBiometricEnabled(context) && context is androidx.fragment.app.FragmentActivity && runCatching {
                androidx.biometric.BiometricManager.from(context).canAuthenticate(
                    androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                        androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                ) == androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
            }.getOrDefault(false)
        }

        // 已启用生物识别时自动拉起指纹校验
        LaunchedEffect(autofillDomain) {
            if (biometricReady) {
                val activity = context as androidx.fragment.app.FragmentActivity
                runCatching {
                    val prompt = androidx.biometric.BiometricPrompt(
                        activity,
                        androidx.core.content.ContextCompat.getMainExecutor(activity),
                        object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                            override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) {
                                injectAutofill(current?.webView, autofillEntry)
                                autofillDomain = null
                                autofillMatched = null
                            }
                        }
                    )
                    prompt.authenticate(
                        androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                            .setTitle("自动填充验证")
                            .setSubtitle("验证身份以填入「${autofillEntry.domain}」的保存账号")
                            .setAllowedAuthenticators(
                                androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK or
                                    androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
                            )
                            .build()
                    )
                }
            }
        }

        AlertDialog(
            onDismissRequest = {
                autofillDomain = null
                autofillMatched = null
            },
            title = { Text("自动填充") },
            text = {
                Column {
                    Text(
                        text = "匹配到「${autofillEntry.domain}」的保存账号：\n${autofillEntry.username}",
                        maxLines = 4
                    )
                    Spacer(Modifier.height(8.dp))
                    if (biometricReady) {
                        Text("已拉起指纹/面容校验，也可使用主密码：", fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = autofillPwdInput,
                        onValueChange = { autofillPwdInput = it },
                        label = { Text("主密码") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = autofillPwdInput.isNotEmpty(),
                    onClick = {
                        if (PasswordVaultRepository.verifyMasterPassword(context, autofillPwdInput)) {
                            injectAutofill(current?.webView, autofillEntry)
                            autofillDomain = null
                            autofillMatched = null
                        } else {
                            Toast.makeText(context, "主密码错误", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text("验证并填充") }
            },
            dismissButton = {
                TextButton(onClick = {
                    autofillDomain = null
                    autofillMatched = null
                }) { Text("取消") }
            }
        )
    }

    // 翻译 / AI 解释结果弹窗
    textResult?.let { (title, content) ->
        AlertDialog(
            onDismissRequest = { textResult = null },
            title = { Text(title) },
            text = {
                Box(modifier = Modifier.heightIn(max = 320.dp)) {
                    if (content.isBlank()) {
                        Text("…", color = MaterialTheme.colorScheme.outline)
                    } else {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(content, fontSize = 14.sp, lineHeight = 20.sp)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { textResult = null }) { Text("关闭") }
            }
        )
    }
}

// ================= WebView 创建与配置 =================

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(
    context: Context,
    manager: BrowserTabManager,
    tab: BrowserTab,
    adBlockEnabled: Boolean,
    adBlockRules: List<String>,
    subscribedDomains: Set<String> = emptySet(),
    // getter 而非快照:WebView 长存,脚本导入/启停后必须读到最新列表
    userScripts: () -> List<Userscript>,
    onDownloadRequest: (WebDownloadRequest) -> Unit,
    onExternalLink: (String) -> Unit,
    onAutofillRequest: (String, String) -> Unit,
    onTextSelected: (String) -> Unit,
    onLinkCaptured: (String) -> Unit
): WebView = WebView(context).apply {
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        setSupportZoom(true)
        builtInZoomControls = true
        displayZoomControls = false
        useWideViewPort = true
        loadWithOverviewMode = true
        // 混合内容兼容（https 页面加载 http 资源）
        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        cacheMode = WebSettings.LOAD_DEFAULT
        mediaPlaybackRequiresUserGesture = false
        // 身份 UA 伪装：按标签页所属身份应用（全局桌面开关优先）
        userAgentString = if (manager.desktopMode) {
            DESKTOP_UA
        } else {
            com.example.calm.identity.IdentityManager.uaStringFor(context, tab.identityId)
        }
        setSupportMultipleWindows(true)

        // 隐私无痕身份：禁用表单/密码保存、关闭缓存与 DOM 存储
        if (tab.identityId == com.example.calm.identity.IdentityManager.INCOGNITO_ID) {
            @Suppress("DEPRECATION")
            settings.savePassword = false
            @Suppress("DEPRECATION")
            settings.saveFormData = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.domStorageEnabled = false
        }
    }

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            return if (url.startsWith("http://") || url.startsWith("https://")) {
                false // 页内加载
            } else {
                onExternalLink(url) // 二次确认后再跳转
                true
            }
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
            tab.progress = 0
            url?.let { u ->
                tab.url = u
                // 记录访问主域（身份 Cookie 池备份范围）
                runCatching {
                    java.net.URI(u).host?.let { host ->
                        if (host.isNotBlank() && host !in tab.visitedHosts) {
                            tab.visitedHosts.add(host)
                        }
                    }
                }
            }
            // 每次进入新页面（新网站或子页面）都清空重来：嗅探/下载候选/小窗待接管全部刷新
            tab.sniffed.clear()
            tab.downloadCandidates.clear()
            com.example.calm.media.FloatingVideo.awaitingBlob = false
        }

        override fun onPageFinished(view: WebView, url: String) {
            tab.url = view.url ?: url
            tab.title = (view.title ?: tab.title).ifEmpty { tab.title }
            tab.progress = 100
            tab.canGoBack = view.canGoBack()
            tab.canGoForward = view.canGoForward()
            tab.autofillPrompting = false
            injectInputHook(view)
            injectPasswordProbe(view)
            // 历史记录（隐私无痕身份不记录）
            if (url.startsWith("http") && tab.identityId != com.example.calm.identity.IdentityManager.INCOGNITO_ID) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    containerScope.launch {
                        com.example.calm.browser.BookmarkHistoryStore.addHistory(
                            context.applicationContext, url, tab.title
                        )
                    }
                }
            }
            // 划词监听注入
            android.util.Log.d("CalmSel", "inject hook ")
            view.evaluateJavascript(TEXT_SELECTION_HOOK_JS, null)
            // 仅 debug 构建开启：release 包开着会让 chrome://inspect 可读网页 Cookie/密码
            if (com.example.calm.BuildConfig.DEBUG) {
                android.webkit.WebView.setWebContentsDebuggingEnabled(true)
            }
            // 下载直链捕获注入（点击官网下载按钮瞬间回传直链）
            view.evaluateJavascript(LINK_CAPTURE_HOOK_JS, null)
            // 网页视频强制小窗：拦截 <video> play 事件 → 内置播放器（设置页可关）
            if (com.example.calm.browser.VideoPlayPolicy.forceInternalPlayer) {
                view.evaluateJavascript(VIDEO_HOOK_JS, null)
            }
            // 下载候选自动扫描（进入新页面自动跑，零点击零下载；HEAD 探测分类在嗅探面板展示）
            if (url.startsWith("http")) {
                runCatching { autoScanDownloadCandidates(view, url, tab) }
            }
            // 油猴脚本：注入匹配当前 URL 的已启用脚本
            // evaluateJavascript 而非 loadUrl("javascript:")：后者按 URL 解析，
            // 脚本里的 %、# 等字符会被转义/截断（大脚本必踩）
            // 页面即将重注入:清掉上一页的菜单命令(新脚本马上会重新注册)
            tab.scriptMenuCommands.clear()
            UserscriptManager.scriptsForUrl(userScripts(), url).forEach { script ->
                runCatching { view.evaluateJavascript(GM_MENU_SHIM_JS + script.code, null) }
            }
        }

        // 广告屏蔽 + 资源嗅探钩子（不拦截资源本身）
        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            val url = request?.url?.toString() ?: return null
            if (adBlockEnabled && AdBlockManager.shouldBlock(url, adBlockRules, subscribedDomains)) {
                tab.adBlockedCount++
                return WebResourceResponse(
                    "text/plain", "UTF-8", java.io.ByteArrayInputStream(ByteArray(0))
                )
            }
            val type = detectResourceType(url) ?: return null
            // 图片链接原图化：去除 CDN 缩略图参数，显示与下载均为原图
            val finalUrl = if (type == "image") originalImageUrl(url) else url
            // 本回调在 WebView 网络线程执行，多请求线程并发：投递主线程写嗅探列表，
            // 避免与去重遍历并发触发 ConcurrentModificationException 导致进程崩溃
            // 注意：网络线程严禁调用 view.url 等 WebView 方法（跨线程崩溃），页面地址用 tab.url 状态值
            val pageUrl = tab.url
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                manager.addSniffed(tab, SniffedResource(finalUrl, type, tab.title, pageUrl = pageUrl))
            }
            return null
        }
    }

    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            tab.progress = newProgress
            view?.let {
                tab.canGoBack = it.canGoBack()
                tab.canGoForward = it.canGoForward()
            }
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            if (!title.isNullOrBlank()) tab.title = title
        }

        // Console 日志捕获
        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
            consoleMessage?.let { cm ->
                val level = when (cm.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> "ERROR"
                    ConsoleMessage.MessageLevel.WARNING -> "WARN"
                    ConsoleMessage.MessageLevel.DEBUG, ConsoleMessage.MessageLevel.TIP -> "DEBUG"
                    else -> "LOG"
                }
                val location = cm.sourceId()?.takeIf { it.isNotBlank() }?.let { " (${it.substringAfterLast('/')}:${cm.lineNumber()})" } ?: ""
                manager.addConsole(tab, ConsoleLogEntry(BrowserTabManager.now(), level, cm.message() + location))
            }
            return true
        }

        // target=_blank / window.open → 新建标签页
        override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message?): Boolean {
            if (view == null || resultMsg == null) return false
            val transient = WebView(view.context)
            // 安装包/压缩包等直链：接管为下载确认（否则白屏无响应）
            transient.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                onDownloadRequest(WebDownloadRequest(url, guessFileName(url, contentDisposition, mimeType)))
            }
            transient.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, url: String): Boolean {
                    val target = if (url.startsWith("http")) url else v.url ?: return false
                    manager.newTab(target)
                    v.destroy()
                    return true
                }
            }
            (resultMsg.obj as? WebView.WebViewTransport)?.webView = transient
            resultMsg.sendToTarget()
            return true
        }
    }

    // 下载接管：解析文件名 → 弹窗确认 → DownloadManager（Cookie 传递）
    // 深度探测期间：静默归入下载候选，不弹下载确认框
    setDownloadListener { url, _, contentDisposition, mimeType, _ ->
        if (DownloadLinkScanner.DeepProbeState.isActive(tab.id)) {
            DownloadLinkScanner.DeepProbeState.captured++
            containerScope.launch {
                val c = DownloadLinkScanner.probe(tab.url, listOf(url to "深度探测"))
                    .firstOrNull() ?: DownloadCandidate(
                    url, guessFileName(url, contentDisposition, mimeType), "链接", "", "click"
                )
                if (tab.downloadCandidates.none { it.url == c.url }) {
                    tab.downloadCandidates.add(c.copy(source = "click"))
                }
            }
        } else {
            onDownloadRequest(WebDownloadRequest(url, guessFileName(url, contentDisposition, mimeType)))
        }
    }

    // 密码管理器桥：长按输入框触发自动填充；划词桥：选中文字回调
    addJavascriptInterface(
        CalmBridge(context, tab, manager, onAutofillRequest, onTextSelected, onLinkCaptured),
        "CalmBridge"
    )
}

/** GM_registerMenuCommand shim(功能清单 #6):脚本回调挂 window,原生菜单点击时触发 */
private const val GM_MENU_SHIM_JS =
    "javascript:(function(){" +
        "if(window.__calmGmMenuReady)return;" +
        "window.__calmGmMenuReady=true;" +
        "window.GM_registerMenuCommand=function(label,fn){" +
        "try{var id='m'+(window.__calmMenuSeq=(window.__calmMenuSeq||0)+1);" +
        "window['__calmMenuCb_'+id]=fn;" +
        "CalmBridge.registerMenuCommand(String(label),id);return id;}catch(e){return null;}" +
        "};" +
        "})();"

/**
 * 密码表单自动探测(功能清单 #10):页面加载后/聚焦密码框时上报一次,
 * 原生侧匹配密码库命中才弹填充,不会无脑打扰
 */
private fun injectPasswordProbe(view: WebView) {
    val js = "javascript:(function(){" +
        "if(window.__calmPwdProbe)return;window.__calmPwdProbe=true;" +
        "var ping=function(){" +
        "try{var p=document.querySelector('input[type=password]');" +
        "if(p&&p.offsetParent!==null)CalmBridge.onPasswordFormDetected(String(location.hostname));}catch(e){}" +
        "};" +
        "setTimeout(ping,800);" +
        "document.addEventListener('focusin',function(e){" +
        "if(e.target&&e.target.type==='password'){try{CalmBridge.onPasswordFormDetected(String(location.hostname));}catch(e2){}}}" +
        ",true);" +
        "})();"
    runCatching { view.evaluateJavascript(js, null) }
}

/** 长按输入框轻量化 JS 钩子（contextmenu 兼容安卓长按） */
private const val INPUT_HOOK_JS =
    "javascript:(function(){" +
        "document.addEventListener('contextmenu',function(e){" +
        "var el=e.target;" +
        "if(el&&(el.tagName==='INPUT'||el.tagName==='TEXTAREA')){" +
        "if(window.CalmBridge){window.CalmBridge.onInputLongPressed(location.hostname||'unknown',el.type||'text');}" +
        "}" +
        "},true);" +
        "})();"

private fun injectInputHook(view: WebView) {
    view.loadUrl(INPUT_HOOK_JS)
}

/**
 * 下载候选自动扫描：进入新页面即跑（零点击零下载）。
 * JS 扫出「下载/download」文本链接 → HEAD 探测 Content-Type/Disposition/Length → 分类角标。
 */
private fun autoScanDownloadCandidates(view: WebView, pageUrl: String, tab: BrowserTab) {
    view.evaluateJavascript(DownloadLinkScanner.SCAN_JS) { json ->
        runCatching {
            val raw = org.json.JSONTokener(json ?: "null").nextValue().toString()
            val obj = org.json.JSONObject(raw)
            val links = mutableListOf<Pair<String, String>>()
            val arr = obj.optJSONArray("links") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("u")
                if (u.startsWith("http") &&
                    tab.downloadCandidates.none { it.url == u } &&
                    tab.sniffed.none { it.url == u }
                ) {
                    links.add(u to o.optString("t"))
                }
            }
            if (links.isEmpty()) return@runCatching
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                containerScopeLaunchProbe(pageUrl, links, tab)
            }
        }
    }
}

private fun containerScopeLaunchProbe(pageUrl: String, links: List<Pair<String, String>>, tab: BrowserTab) {
    containerScope.launch {
        val candidates = DownloadLinkScanner.probe(pageUrl, links)
        candidates.forEach { c ->
            if (tab.downloadCandidates.none { it.url == c.url }) {
                tab.downloadCandidates.add(c)
            }
        }
    }
}

/** 下载直链捕获：拦截 <a> 下载类点击 与 window.open（含 JS 动态生成的官网安装包链接） */
private const val LINK_CAPTURE_HOOK_JS =
    "javascript:(function(){" +
        "if(window.__calmLinkHook)return;" +
        "window.__calmLinkHook=true;" +
        "function report(u){if(u&&String(u).indexOf('http')===0&&window.CalmBridge)window.CalmBridge.onLinkCaptured(String(u));}" +
        "document.addEventListener('click',function(e){" +
        "var el=e.target;" +
        "while(el&&el.tagName!=='A')el=el.parentElement;" +
        "if(el){" +
        "var href=el.href||'';" +
        "var text=(el.textContent||'').trim();" +
        "var extDl=/\\.(apk|exe|dmg|ipa|zip|rar|7z|msi|torrent)(\\?|#|\\$)/i.test(href)||el.hasAttribute('download');" +
        "if(extDl){" +
        "e.preventDefault();" +
        "report(href||el.getAttribute('href')||'');" +
        "}" +
        "}" +
        "},true);" +
        "var origOpen=window.open;" +
        "window.open=function(u){var fu=u?String(u):'';try{if(fu&&fu.indexOf('http')!==0){fu=new URL(fu,location.href).toString();}}catch(e){}if(fu)report(fu);if(window.__calmDeepUntil&&Date.now()<window.__calmDeepUntil){return null;}" +
        "return origOpen.apply(window,arguments);};" +
        "})();"

// 网页视频强制小窗钩子：捕获 video 元素 play 事件，暂停 WebView 原生播放并回传直链
private const val VIDEO_HOOK_JS =
    "javascript:(function(){" +
        "if(window.__calmVidHook)return;" +
        "window.__calmVidHook=true;" +
        "document.addEventListener('play',function(e){" +
        "var v=e.target;" +
        "if(!v||v.tagName!=='VIDEO')return;" +
        "var src=v.currentSrc||v.src||'';" +
        "if(!src&&v.querySelector){var s=v.querySelector('source');src=s?s.src||'':'';}" +
        "if(src&&String(src).indexOf('http')===0){" +
        "v.pause();" +
        "if(window.CalmBridge)window.CalmBridge.onVideoClicked(String(src));" +
        "}" +
        "},true);" +
        "})();"

/** 划词监听：selectionchange 防抖后回调选中文本（≤300 字符） */private const val TEXT_SELECTION_HOOK_JS =
    "javascript:(function(){" +
        "if(window.__calmSelHook)return;" +
        "window.__calmSelHook=true;" +
        "var timer=null;" +
        "document.addEventListener('selectionchange',function(){" +
        "if(timer)clearTimeout(timer);" +
        "timer=setTimeout(function(){" +
        "var s=window.getSelection?String(window.getSelection()):'';" +
        "s=s.trim();" +
        "if(s&&s.length<=300){if(window.CalmBridge)window.CalmBridge.onTextSelected(s);}" +
        "},400);" +
        "},false);" +
        "})();"

/** 小窗启动后禁掉原视频：暂停页面内所有 <video>，避免双音频 */
private const val PAUSE_VIDEOS_JS =
    "javascript:(function(){" +
        "var vs=document.querySelectorAll('video');var n=0;" +
        "for(var i=0;i<vs.length;i++){try{if(!vs[i].paused){vs[i].pause();n++;}}catch(e){}}" +
        "return String(n);" +
        "})();"

/** 视频播放轮询：返回正在播放的 <video> 的 src（blob 或直链），空串表示无 */
private const val VIDEO_POLL_JS =
    "javascript:(function(){" +
        "var vs=document.querySelectorAll('video');" +
        "for(var i=0;i<vs.length;i++){" +
        "var v=vs[i];" +
        "if(v&&!v.paused&&v.currentTime>0){return v.currentSrc||v.src||'';}" +
        "}" +
        "return '';" +
        "})();"

/** 清除网页选区 */
private fun clearWebViewSelection(view: WebView) {
    view.evaluateJavascript(
        "javascript:(function(){var s=window.getSelection();if(s)s.removeAllRanges();})();", null
    )
}

/** 密码管理器入口：长按输入框回调；划词入口：选中文字回调 */
class CalmBridge(
    private val context: Context,
    private val tab: BrowserTab,
    private val manager: BrowserTabManager,
    private val onAutofillRequest: (String, String) -> Unit,
    private val onTextSelectedCb: (String) -> Unit,
    private val onLinkCapturedCb: (String) -> Unit
) {

    /**
     * 油猴脚本公共保存接口：脚本在网页内生成文件（EPUB/TXT 等）后调
     * CalmBridge.saveFile(文件名, mimeType, base64) 落盘到公共 Download 目录。
     * 本方法在 WebView 的 JS 桥后台线程执行，可直接同步 IO。
     * 返回 "ok" 或错误描述，脚本据此提示。
     */
    @JavascriptInterface
    fun saveFile(filename: String, mimeType: String, base64: String): String {
        if (filename.isBlank()) return "文件名为空"
        // 防路径穿越：只留文件名本身
        val safeName = filename.replace(Regex("[\\\\/:*?\"<>|]"), "_").substringAfterLast('/')
        if (base64.isBlank()) return "内容为空"
        val data = try {
            android.util.Base64.decode(base64, android.util.Base64.NO_WRAP)
        } catch (e: IllegalArgumentException) {
            return "base64 解码失败"
        }
        return try {
            val hasFullAccess = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R &&
                    android.os.Environment.isExternalStorageManager()
            val dir = if (hasFullAccess) {
                @Suppress("DEPRECATION")
                File(
                    android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    ), "Documents"
                )
            } else {
                File(
                    context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)
                        ?: context.filesDir, "Documents"
                )
            }
            dir.mkdirs()
            // 同名覆盖
            val target = File(dir, safeName)
            java.io.RandomAccessFile(target, "rw").use { raf ->
                raf.setLength(0)
                raf.write(data)
            }
            // 媒体库扫描：让文件管理器/书架立即可见
            runCatching {
                android.media.MediaScannerConnection.scanFile(
                    context, arrayOf(target.absolutePath), arrayOf(mimeType), null
                )
            }
            // 闭环：脚本产出同步到下载中心「已完成」+ 应用日志（此前只返回 "ok"，用户在别处找不到文件）
            runCatching {
                com.example.calm.core.LogStore.log(
                    "脚本保存", "$safeName → ${target.absolutePath}"
                )
                kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                com.example.calm.downloader.DownloadDatabase.getInstance(context)
                    .downloadDao().insert(
                        com.example.calm.downloader.DownloadEntity(
                            url = "calm-script://saveFile",
                            fileName = safeName,
                            localPath = target.absolutePath,
                            downloadedBytes = data.size.toLong(),
                            totalSize = data.size.toLong(),
                            status = com.example.calm.downloader.DownloadEntity.STATUS_COMPLETED,
                            supportResume = false
                        )
                    )
                }
            }.onFailure { android.util.Log.w("CalmBridge", "脚本文件登记失败", it) }
            "ok"
        } catch (e: Exception) {
            "保存失败: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /**
     * 密码表单自动探测回调(功能清单 #10):密码库有该域名条目时,
     * 走与长按填充相同的授权链路(生物识别/主密码确认后注入)
     */
    @JavascriptInterface
    fun onPasswordFormDetected(hostname: String) {
        if (hostname.isBlank()) return
        val hasMatch = runCatching {
            com.example.calm.vault.PasswordVaultRepository.matchEntries(context, hostname).isNotEmpty()
        }.getOrDefault(false)
        if (hasMatch && !tab.autofillPrompting) {
            tab.autofillPrompting = true
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                onAutofillRequest(hostname, "password")
            }
        }
    }

    /**
     * 脚本菜单命令(功能清单 #6,GM_registerMenuCommand 等价):
     * 脚本调 CalmBridge.registerMenuCommand(标签, 回调ID),条目进浏览器 ⋮ 菜单;
     * 点击时原生 evaluateJavascript 调 window['__calmMenuCb_'+id]()
     */
    @JavascriptInterface
    fun registerMenuCommand(label: String, callbackId: String) {
        if (label.isBlank() || callbackId.isBlank() || callbackId.length > 64) return
        val cleanLabel = label.take(40)
        tab.scriptMenuCommands.removeAll { it.second == callbackId }
        tab.scriptMenuCommands.add(cleanLabel to callbackId)
        if (tab.scriptMenuCommands.size > 20) tab.scriptMenuCommands.removeAt(0)
    }

    /** 同步桥废弃提示:每进程每方法只记一次,提示脚本作者迁移到 Async 版(功能清单 #7) */
    private fun warnSyncBridgeOnce(method: String) {
        if (syncBridgeWarned.add(method)) {
            android.util.Log.w("CalmBridge", "同步桥 $method 已废弃,请迁移到 ${method}Async(callbackId, ...)")
        }
    }

    /** 油猴脚本公共提示接口：CalmBridge.toast("消息") 弹系统 Toast */
    @JavascriptInterface
    fun toast(msg: String) {
        if (msg.isBlank() || msg.length > 200) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * 异步取图（推荐）：同步桥会阻塞页面 JS 线程（下载几十张图时页面假死），
     * 异步版把网络放到线程池，结果通过 window.__calmBridgeCb(id, payload) 回传。
     */
    @JavascriptInterface
    fun fetchBinaryAsync(callbackId: String, url: String, referer: String) {
        ioPool.execute { deliverBridgeResult(callbackId, fetchBinary(url, referer)) }
    }

    /** 异步抓网页（推荐）：同上，结果经 window.__calmBridgeCb 回传 */
    @JavascriptInterface
    fun fetchHtmlAsync(callbackId: String, url: String, referer: String) {
        ioPool.execute { deliverBridgeResult(callbackId, fetchHtml(url, referer)) }
    }

    /** 异步保存文件：大文件 base64 解码/落盘同样不占页面 JS 线程 */
    @JavascriptInterface
    fun saveFileAsync(callbackId: String, filename: String, mimeType: String, base64: String) {
        ioPool.execute { deliverBridgeResult(callbackId, saveFile(filename, mimeType, base64)) }
    }

    /** 回调页面 JS：payload 为普通字符串（HTML/base64/"ERR:xxx"/"ok"） */
    private fun deliverBridgeResult(callbackId: String, payload: String) {
        if (callbackId.isBlank()) return
        val web = tab.webView ?: return
        val js = "window.__calmBridgeCb&&window.__calmBridgeCb(" +
                org.json.JSONObject.quote(callbackId) + "," +
                org.json.JSONObject.quote(payload) + ")"
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { web.evaluateJavascript(js, null) }
        }
    }

    /**
     * 油猴脚本跨域取图接口:网页 fetch 受 CORS 限制且图床校验 Referer,
     * 由原生层带 Referer/UA 直接抓取。返回 base64 数据或 "ERR:原因"。
     * 沙箱线程同步执行,限 20MB。**同步版会阻塞页面 JS,脚本请优先用 fetchBinaryAsync**
     */
    @JavascriptInterface
    @Deprecated("阻塞页面 JS,脚本请迁移 fetchBinaryAsync(功能清单 #7 同步桥异步化收尾)")
    fun fetchBinary(url: String, referer: String): String {
        warnSyncBridgeOnce("fetchBinary")
        return httpGetBase64(url, referer, "image/*,*/*;q=0.8", DESKTOP_UA)
    }

    /**
     * 油猴脚本抓网页接口:部分小说站(如 bilinovel)对页面内 fetch 返回占位提示,
     * 由原生层带 WebView Cookie 请求可取到完整 HTML。返回 HTML 文本或 "ERR:原因"。
     * **同步版会阻塞页面 JS,脚本请优先用 fetchHtmlAsync**
     */
    @JavascriptInterface
    @Deprecated("阻塞页面 JS,脚本请迁移 fetchHtmlAsync(功能清单 #7 同步桥异步化收尾)")
    fun fetchHtml(url: String, referer: String): String {
        warnSyncBridgeOnce("fetchHtml")
        if (url.isBlank() || url.length > 2000 || !url.startsWith("http")) return "ERR:非法地址"
        // 复用 WebView Cookie(登录态/Cloudflare)
        val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        // 手机 UA:移动站对手机 UA 直出全文,桌面 UA 会落到 PC 版反爬(内容截断)
        val mobileUa = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        return try {
            val conn = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", mobileUa)
            if (referer.startsWith("http")) conn.setRequestProperty("Referer", referer)
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            if (!cookies.isNullOrBlank()) conn.setRequestProperty("Cookie", cookies)
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return "ERR:HTTP $code"
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (bytes.size > 10 * 1024 * 1024) return "ERR:过大"
            String(bytes, Charsets.UTF_8)
        } catch (e: Exception) {
            "ERR:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    /** fetchBinary 实现:原生 HTTP GET → base64 */
    private fun httpGetBase64(url: String, referer: String, accept: String, ua: String): String {
        if (url.isBlank() || url.length > 2000 || !url.startsWith("http")) return "ERR:非法地址"
        return try {
            val conn = java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 15000
            // 图床(img3.readpai.com)常见 200 但传输缓慢/中途 stall:124KB 可能耗时 30s+,
            // 读超时给足 60s;关闭 keep-alive 避免复用被 CDN 吊住的连接
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", ua)
            if (referer.startsWith("http")) conn.setRequestProperty("Referer", referer)
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Connection", "close")
            val code = conn.responseCode
            if (code !in 200..299) {
                conn.disconnect()
                return "ERR:HTTP $code"
            }
            val len = conn.contentLengthLong
            if (len > 20L * 1024 * 1024) {
                conn.disconnect()
                return "ERR:过大 ${len}B"
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } catch (e: Exception) {
            "ERR:" + (e.message ?: e.javaClass.simpleName)
        }
    }

    @JavascriptInterface
    fun onInputLongPressed(domain: String, fieldType: String) {
        manager.addConsole(
            tab,
            ConsoleLogEntry(
                BrowserTabManager.now(),
                "HOOK",
                "长按输入框 → domain=$domain fieldType=$fieldType"
            )
        )
        // 回主线程处理自动填充请求
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onAutofillRequest(domain, fieldType)
        }
    }

    /** 下载直链捕获：官网 JS 动态生成的安装包/压缩包链接（点击瞬间回传） */
    @JavascriptInterface
    fun onLinkCaptured(url: String) {
        if (url.isBlank() || url.length > 2000) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onLinkCapturedCb(url.trim())
        }
    }

    /** 划词：网页选中文字回调（防抖由 JS 侧完成） */
    @JavascriptInterface
    fun onTextSelected(text: String) {
        if (text.isBlank() || text.length > 300) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onTextSelectedCb(text.trim())
        }
    }

    /** 网页视频点击/轮询发现播放：统一转交主线程处理 */
    @JavascriptInterface
    fun onVideoClicked(url: String) {
        if (url.isBlank() || url.length > 2000) return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            handleWebVideoPlaying(tab, manager, url.trim())
        }
    }

    companion object {
        /** 同步桥废弃警告去重(功能清单 #7) */
        private val syncBridgeWarned = java.util.Collections.synchronizedSet(mutableSetOf<String>())

        /** 桥接异步任务线程池：限量并发，避免脚本批量抓图时线程爆炸 */
        private val ioPool = java.util.concurrent.Executors.newFixedThreadPool(4) { r ->
            Thread(r, "calm-bridge-io").apply { isDaemon = true }
        }
    }
}

/**
 * 网页视频播放统一入口（点击钩子 + 轮询两条路都会走）：
 * - 深度探测中：只录入嗅探列表，不弹小窗
 * - blob:/data: 源（YouTube/B站 MSE）：置位待接管 + 3 秒兜底用最近嗅探直链弹窗
 * - 直链：直接弹小窗
 */
fun handleWebVideoPlaying(tab: BrowserTab, manager: BrowserTabManager, url: String) {
    pauseWebVideos(tab)
    if (DownloadLinkScanner.DeepProbeState.isActive(tab.id) &&
        !url.startsWith("blob:") && !url.startsWith("data:")
    ) {
        val type = detectResourceType(url) ?: "video"
        manager.addSniffed(
            tab,
            SniffedResource(url.trim(), type, tab.title, pageUrl = tab.url)
        )
        DownloadLinkScanner.DeepProbeState.captured++
        return
    }
    if (url.startsWith("blob:") || url.startsWith("data:")) {
        // 视频确认播放：此刻页面标题已是视频名，把早前嗅探时按站点名（如 "YouTube"）误命名的条目批量重命名
        runCatching {
            val base = tab.title
                .replace(Regex("\\s*[-–|]\\s*(YouTube|bilibili|哔哩哔哩)\\s*$"), "")
                .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
                .take(30)
            if (base.isNotBlank() && !base.equals("YouTube", true) && !base.equals("哔哩哔哩", true)) {
                var n = 0
                for (i in tab.sniffed.indices) {
                    val r = tab.sniffed[i]
                    val stale = r.suggestedName == null ||
                        r.suggestedName.startsWith("《YouTube》") ||
                        r.suggestedName.startsWith("《哔哩哔哩》")
                    if (r.type == "video" && stale) {
                        n++
                        val name = if (n == 1) "$base.mp4" else "${base}_$n.mp4"
                        tab.sniffed[i] = r.copy(suggestedName = name)
                    }
                }
            }
        }
        // YouTube/B站是 SPA：tab.url 可能仍是旧页面，blob 播放时必须读页面实时 location.href
        // 提取 videoId → 小窗用官方 embed 播放器（SABR 流 ExoPlayer 解析不了）；
        // 非 YouTube → awaitingBlob 等嗅探直链，3 秒兜底用最近直链弹窗
        tryBlobPopup(tab, manager, null, tab.title)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (com.example.calm.media.FloatingVideo.awaitingBlob &&
                com.example.calm.media.FloatingVideo.url == null
            ) {
                // 优先视频流（YouTube DASH 音视频分离，纯音频会黑屏）
                val last = tab.sniffed.lastOrNull { it.type == "video" }
                    ?: tab.sniffed.lastOrNull { it.type == "audio" }
                if (last != null) {
                    tryBlobPopup(tab, manager, last.url, last.suggestedName ?: tab.title)
                }
            }
        }, 3000)
    } else {
        com.example.calm.media.FloatingVideo.url = url.trim()
        com.example.calm.media.FloatingVideo.title = tab.title
        // 网页视频：允许小窗内「下载」按钮
        com.example.calm.media.FloatingVideo.fromWebPage = true
    }
}



// ================= 资源嗅探特征匹配（五分类） =================

private val videoExtensions = setOf("mp4", "webm", "flv", "mkv", "avi", "mov", "ts", "m4v", "mpd")
private val audioExtensions = setOf("mp3", "aac", "m4a", "wav", "ogg", "flac")
private val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
private val docExtensions = setOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt",
    "epub", "zip", "rar", "7z", "gz", "tar",
    "apk", "exe", "dmg", "ipa", "msi", "torrent"
)

/** 图片 URL 原图化：剥离 B站 @缩放段 / OSS 处理参数 / 常见缩略图命名段 */
private fun originalImageUrl(url: String): String = runCatching {
    var u = url
    u = u.replace(Regex("@[^/?#]*\\.(webp|jpg|jpeg|png|gif|heic|avif)", RegexOption.IGNORE_CASE), "")
    u = u.replace(Regex("[?&]x-oss-process=[^&]*", RegexOption.IGNORE_CASE), "")
    u = u.replace(Regex("(_thumb|\\.thumb|_preview)(?=\\.)", RegexOption.IGNORE_CASE), "")
    u
}.getOrDefault(url)

/** 判断 URL 资源类型：video / audio / image / doc，非资源返回 null */
fun detectResourceType(url: String): String? {
    val path = url.substringBefore('?').lowercase()
    if (path.contains("favicon")) return null // 排除站点图标噪音
    // YouTube/流媒体直链无扩展名（videoplayback?mime=video%2Fmp4），按参数识别
    if (path.contains("videoplayback")) {
        val mime = url.substringAfter("mime=", "").substringBefore("&").lowercase()
        return when {
            mime.startsWith("audio") -> "audio"
            mime.startsWith("video") -> "video"
            else -> "video"
        }
    }
    val ext = path.substringAfterLast('.', "")
    return when {
        path.contains(".m3u8") || ext in videoExtensions -> "video"
        ext in audioExtensions -> "audio"
        ext in imageExtensions -> "image"
        ext in docExtensions -> "doc"
        else -> null
    }
}

// ================= 下载文件名解析 =================

/** Content-Disposition → URL → mimeType 三级文件名解析 */
private fun guessFileName(url: String, contentDisposition: String?, mimeType: String?): String {
    contentDisposition?.let { cd ->
        Regex("filename\\*=UTF-8''([^;]+)", RegexOption.IGNORE_CASE).find(cd)
            ?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
            ?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(cd)
            ?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    }
    url.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }?.let {
        return runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)
    }
    val ext = mimeType?.substringAfter('/')?.takeIf { it.length in 1..5 && it != "plain" } ?: "bin"
    return "download_${System.currentTimeMillis()}.$ext"
}

/** 长按输入框 → 验证通过后精准注入账号密码（兼容 Vue/React 现代框架响应式绑定） */
private fun injectAutofill(webView: WebView?, entry: com.example.calm.vault.VaultEntry) {
    if (webView == null) return
    val credsJson = org.json.JSONObject()
        .put("u", entry.username)
        .put("p", entry.password)
        .toString()
    val encoded = android.util.Base64.encodeToString(
        credsJson.toByteArray(Charsets.UTF_8),
        android.util.Base64.NO_WRAP
    )
    val js = "javascript:(function(){" +
        "var creds=JSON.parse(decodeURIComponent(escape(atob('$encoded'))));" +
        "var pwdInputs=document.querySelectorAll('input[type=password]');" +
        "if(pwdInputs.length===0)return;" +
        "var target=pwdInputs[0];" +
        "var form=target.closest('form')||document;" +
        "var candidates=form.querySelectorAll('input[type=text],input[type=email],input:not([type])');" +
        "var user=null;" +
        "for(var i=0;i<candidates.length;i++){var el=candidates[i];if(el.offsetParent!==null)user=el;}" +
        "function setValue(el,v){" +
        "var desc=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');" +
        "if(desc&&desc.set){desc.set.call(el,v);}else{el.value=v;}" +
        "el.dispatchEvent(new Event('input',{bubbles:true}));" +
        "el.dispatchEvent(new Event('change',{bubbles:true}));" +
        "}" +
        "if(user)setValue(user,creds.u);" +
        "setValue(target,creds.p);" +
        "})();"
    runCatching { webView.evaluateJavascript(js, null) }
}

/** 非 http(s) 协议（tel:/mailto:/intent: 等）经用户确认后交给系统应用处理 */
private fun launchExternal(context: Context, url: String) {
    try {
        val intent = if (url.startsWith("intent://")) {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    } catch (_: Exception) {
    }
}

/** 小窗接管后暂停页面内所有原视频（避免双音频），日志记录暂停数量 */
fun pauseWebVideos(tab: BrowserTab) {
    tab.webView?.evaluateJavascript(PAUSE_VIDEOS_JS) { n ->
    }
}
