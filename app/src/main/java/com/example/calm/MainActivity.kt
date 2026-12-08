package com.example.calm

import com.example.calm.ui.icons.CalmIcons

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import com.example.calm.browser.BookmarkHistoryStore
import com.example.calm.browser.BookmarkScreen
import com.example.calm.browser.BrowserTabManager
import com.example.calm.browser.HistoryScreen
import com.example.calm.browser.CalmWebViewContainer
import com.example.calm.browser.ResourceSnifferSheet
import com.example.calm.browser.UrlCleaner
import com.example.calm.browser.SniffedResource
import com.example.calm.browser.TabSwitcherSheet
import com.example.calm.browser.WebDebugSheet
import com.example.calm.core.ThemeManager
import com.example.calm.core.WebDebugBridge
import com.example.calm.downloader.DownloadCenterScreen
import com.example.calm.downloader.DownloadManager
import com.example.calm.identity.IdentityManager
import com.example.calm.identity.IdentitySwitcherSheet
import com.example.calm.plugins.BatchImageGrabberSheet
import com.example.calm.plugins.RssReaderScreen
import com.example.calm.plugins.UserscriptSheet
import com.example.calm.plugins.WebComicModeSheet
import com.example.calm.plugins.WebReaderModeSheet
import com.example.calm.plugins.WebTranslateSheet
import com.example.calm.vault.PasswordVaultScreen
import com.example.calm.media.CalmVideoPlayerScreen
import com.example.calm.reader.BookshelfScreen
import com.example.calm.reader.BookshelfStore
import com.example.calm.reader.NovelReaderScreen
import com.example.calm.reader.ShelfBook
import com.example.calm.reader.comic.ComicReaderScreen
import com.example.calm.core.rememberFlow

/** 外部「用 Calm 打开」视频/音频的转交状态（ACTION_VIEW → CalmVideoPlayerScreen） */
object ExternalPlay {
    var url by mutableStateOf<String?>(null)
    var title by mutableStateOf<String?>(null)
    var isAudio by mutableStateOf(false)
}

/** 系统级「用 Calm 打开」普通网页 URL：转交浏览器新开标签加载 */
object ExternalWeb {
    var pendingUrl by mutableStateOf<String?>(null)
}

/** 系统级「用 Calm 打开」电子书/文档（txt/epub/umd/jar/mobi/azw3/pdf） */
object ExternalBook {
    var file by mutableStateOf<java.io.File?>(null)
}

/**
 * 系统画中画（PiP）状态桥接（定版 #9 · 方案 A）。
 *
 * MainActivity 在 onPictureInPictureModeChanged 里写回 [inPip]，
 * CalmBrowserShell / FloatingVideoOverlay 读它决定「是否隐藏浏览器 UI、只留视频」。
 * 用 Compose mutableStateOf 做进程级可观察状态，避免手动广播/Listener 样板。
 */
object PiPState {
    var inPip by mutableStateOf(false)

    /** 进入/退出 PiP 的播放控制回调（由小窗在进入 PiP 前注册，退 PiP 后清空） */
    var onTogglePlay: (() -> Unit)? = null

    fun reset() {
        inPip = false
        onTogglePlay = null
    }
}

/**
 * 外部 Intent 的统一路由（2026-12-04 Code Review 问题 6）。
 *
 * 原实现是三个 `object` 各自 `resolve(intent)`，靠 **调用顺序 + 互相读对方的状态** 决定优先级：
 * ```
 * ExternalPlay.resolve(intent)   // 先
 * ExternalBook.resolve(intent)   // 再
 * ExternalWeb.resolve(intent)    // 最后，内部判断 ExternalPlay.url == null && ExternalBook.file == null
 * ```
 * 这是一条隐式的顺序契约——`onCreate` 里把三行换个位置就会静默变成「网页抢走视频链接」，
 * 而且没人知道这条契约的存在。现在优先级只在一个函数里、按 视频/音频 → 电子书 → 网页 显式匹配一次。
 */
object ExternalIntentRouter {

    /** 播放器能接的扩展名（与 ExternalPlay 原匹配集一致，保持行为不变） */
    private val PLAY_EXTS = Regex(
        ".*\\.(mp4|mkv|avi|mov|flv|webm|m4a|mp3|flac|wav|ogg|aac)(\\?.*)?",
        RegexOption.IGNORE_CASE
    )
    private val AUDIO_EXTS = Regex(".*\\.(m4a|mp3|flac|wav|ogg|aac)(\\?.*)?", RegexOption.IGNORE_CASE)

    /**
     * 按优先级路由一次：视频/音频 → 电子书/PDF → 网页。
     *
     * @return 命中的目标（仅供日志/调试，调用方无需关心）
     */
    fun route(intent: Intent?): String? {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        val type = intent.type ?: ""

        // ① 视频/音频：MIME 优先，其次按扩展名（部分文件管理器不给 MIME）
        val looksPlayable = type.startsWith("video/") || type.startsWith("audio/") || uri.toString().matches(PLAY_EXTS)
        if (looksPlayable) {
            ExternalPlay.isAudio = type.startsWith("audio/") || uri.toString().matches(AUDIO_EXTS)
            ExternalPlay.url = uri.toString()
            ExternalPlay.title = runCatching { uri.lastPathSegment ?: uri.toString() }.getOrNull()
            return "play"
        }

        val path = uri.path ?: return null

        // ② 电子书/PDF：扩展名在阅读器支持集内且文件确实存在
        val ext = path.substringAfterLast('.', "").lowercase()
        val supported = com.example.calm.core.FileTypes.ebook + setOf("pdf")
        if (ext in supported && java.io.File(path).exists()) {
            ExternalBook.file = java.io.File(path)
            return "book"
        }

        // ③ 其余 http(s) 链接交给浏览器
        if (path.startsWith("http") || uri.toString().startsWith("http")) {
            ExternalWeb.pendingUrl = uri.toString()
            return "web"
        }
        return null
    }
}

class MainActivity : androidx.fragment.app.FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 全局单例提前初始化（幂等）：任何入口（嗅探下载/文件管理等）都安全
        DownloadManager.init(this)
        ThemeManager.init(this)
        // GitHub 直连加速与操作日志中心（复刻旧版，幂等初始化）
        com.example.calm.plugins.GithubProxyManager.init(this)
        com.example.calm.core.LogStore.init(this)
        com.example.calm.browser.VideoPlayPolicy.init(this)
        com.example.calm.media.VideoQualityPolicy.init(this)
        com.example.calm.core.WebDebugBridge.install(this) // debug 期 WebView 可观测性（P5）
        com.example.calm.core.LogStore.log(this, "App", "应用启动")
        // 身份态加载（2026-12-04 Code Review 问题 2①）：原实现是 runBlocking(IO) { IdentityManager.load() }，
        // 冷启动时主线程要等 DataStore 建库 + 读盘 +（首次还要写回），是可感知的启动卡顿甚至 ANR 风险。
        // 现在改为在 CalmApp.onCreate 后台发起（见 CalmApp），这里不再阻塞等待。
        ExternalIntentRouter.route(intent)
        setContent {
            ThemeManager.AppThemeWrapper {
                CalmBrowserShell()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        ExternalIntentRouter.route(intent)
    }

    /**
     * 系统画中画模式切换回调（定版 #9 · 方案 A）：
     * 写回 [PiPState.inPip]，让 Compose 层据此隐藏/恢复浏览器 UI。
     * 退出 PiP 时清空播放控制回调（画面已回 app 内，控制条由小窗接管）。
     */
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        PiPState.inPip = isInPictureInPictureMode
        if (!isInPictureInPictureMode) {
            PiPState.onTogglePlay = null
        }
    }

    /** 阅读场景（漫画/小说）音量键翻页/翻章；dispatchKeyEvent 在 ComponentActivity 被 @RestrictTo，此处是有意覆盖 */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (com.example.calm.reader.ReaderShortcuts.active && event.action == android.view.KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    com.example.calm.reader.ReaderShortcuts.emit(1)
                    return true
                }
                android.view.KeyEvent.KEYCODE_VOLUME_UP -> {
                    com.example.calm.reader.ReaderShortcuts.emit(-1)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

// 常用网站数据模型
data class QuickSite(val name: String, val url: String, val iconChar: String)

// 浏览器右上角三点菜单及工具页面枚举
enum class SubModule(val title: String, val icon: ImageVector, val needsPage: Boolean = false) {
    NONE("浏览器", CalmIcons.Public),
    DOWNLOADS("下载中心", CalmIcons.Download),
    BOOKMARKS("书签", CalmIcons.Bookmarks),
    HISTORY("历史记录", CalmIcons.History),
    RSS("RSS 阅读器", CalmIcons.RssFeed),
    PASSWORD_VAULT("密码管理器", CalmIcons.Key),
    MEDIA_SNIFFER("资源嗅探", CalmIcons.Radar, needsPage = true),
    WEB_DEBUG("网页调试", CalmIcons.Code, needsPage = true),
    GITHUB_ACCEL("GitHub 辅助访问", CalmIcons.Speed, needsPage = true),
    APP_LOGS("操作日志", CalmIcons.FactCheck),
    SETTINGS("设置", Icons.Default.Settings)
}

@OptIn(
    ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)
@Composable
fun CalmBrowserShell() {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current

    // 权限状态监听
    var hasAllFilesPermission by remember { mutableStateOf(checkStoragePermission(context)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAllFilesPermission = checkStoragePermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // 浏览器核心状态：多标签 WebView 管理器
    var isHomePage by remember { mutableStateOf(true) }
    var searchInput by remember { mutableStateOf("") }
    val manager = remember { BrowserTabManager() }
    WebDebugBridge.register(manager) // 登记给 debug 广播桥（进程级静态持有，无重组开销）
    val currentTab = manager.currentTab()

    // 菜单与子模块弹窗状态
    var showTopMenu by remember { mutableStateOf(false) }
    var showBottomMoreSheet by remember { mutableStateOf(false) }
    var activeSubModule by remember { mutableStateOf(SubModule.NONE) }
    var showTabSwitcher by remember { mutableStateOf(false) }
    var showSnifferSheet by remember { mutableStateOf(false) }
    var showDebugSheet by remember { mutableStateOf(false) }
    var playingMedia by remember { mutableStateOf<SniffedResource?>(null) }
    var openedComic by remember { mutableStateOf<Pair<File, Int>?>(null) } // 漫画文件 + 起始页
    var openedNovel by remember { mutableStateOf<Pair<File, Int>?>(null) } // 小说文件 + 起始章
    var clipboardLink by remember { mutableStateOf<String?>(null) }        // 剪贴板检测到的链接
    var showAddBookmark by remember { mutableStateOf(false) }
    val linkRegex = remember { Regex("https?://[A-Za-z0-9\\-._~:/?#@!$&'()*+,;=%]+") }
    val readerScope = rememberCoroutineScope()

    // 极客插件面板
    var showReaderMode by remember { mutableStateOf(false) }
    var showTranslator by remember { mutableStateOf(false) }
    var showGrabber by remember { mutableStateOf(false) }
    var showUserscript by remember { mutableStateOf(false) }
    var showWebComic by remember { mutableStateOf(false) }
    var showAiChat by remember { mutableStateOf(false) }
    var showIdentitySheet by remember { mutableStateOf(false) }
    var showAdBlockRules by remember { mutableStateOf(false) }
    val adBlockEnabled by rememberFlow(context) { com.example.calm.plugins.AdBlockManager.enabledFlow(it) }
        .collectAsStateWithLifecycle(initialValue = false)
    val adBlockRules by rememberFlow(context) { com.example.calm.plugins.AdBlockManager.customRulesFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    /**
     * 漫画 / 小说共用的打开流程：先对齐书架再开阅读器。
     * [resumeFrom] 给出阅读器起始位置：命中书架条目用条目里的进度，否则看是否新建了条目。
     */
    fun openBookOnShelf(
        file: File,
        addToShelf: Boolean,
        type: String,
        initialProgress: Int,
        resumeFrom: (shelf: ShelfBook?, freshEntry: Boolean) -> Int
    ) {
        activeSubModule = SubModule.NONE
        readerScope.launch {
            val abs = file.absolutePath
            val shelf = BookshelfStore.touchBook(context, abs, file.name)
            var fresh = false
            if (shelf == null && addToShelf) {
                BookshelfStore.addBook(
                    context,
                    ShelfBook(
                        path = abs,
                        name = file.name,
                        type = type,
                        lastChapter = if (type == BookshelfStore.TYPE_NOVEL) initialProgress else 0,
                        lastPosition = if (type == BookshelfStore.TYPE_COMIC) initialProgress else 0
                    )
                )
                fresh = true
            }
            val progress = resumeFrom(shelf, fresh)
            if (type == BookshelfStore.TYPE_COMIC) openedComic = file to progress
            else openedNovel = file to progress
        }
    }

    /**
     * 打开漫画（自动加入书架，进度记忆）。
     *
     * addToShelf=false：从文件管理临时打开，不新增书架条目；但这本漫画若本来就在书架上，
     * 仍续上它的进度（见 [openNovel] 的说明）。
     */
    fun openComic(file: File, initialPage: Int = 0, addToShelf: Boolean = true) {
        openBookOnShelf(file, addToShelf, BookshelfStore.TYPE_COMIC, initialPage) { shelf, fresh ->
            if (shelf != null) shelf.lastPosition else if (fresh) initialPage else 0
        }
    }

    /**
     * 打开小说（默认加入书架；addToShelf=false 时仅临时阅读）。
     *
     * 2026-12-08 回归修复：原先「入书架」分支每次打开都用 `lastChapter = 入参` 的新条目
     * 替换同书旧条目，章内位置被清零；「临时阅读」分支则完全不看书架。结果是文件改名后
     * （书架条目旧路径失效，只能从文件管理打开）进度必丢，内容指纹在这条路上形同虚设。
     * 现在统一先按 path / 指纹对齐书架条目（[BookshelfStore.touchBook]）：
     * - 已在书架上 → 续它的进度，不替换条目（改名/移动则原地更新路径）
     * - 不在书架上 → 入书架分支新增条目并记下入参进度；临时阅读从 0 开始
     */
    fun openNovel(file: File, initialChapter: Int = 0, addToShelf: Boolean = true) {
        openBookOnShelf(file, addToShelf, BookshelfStore.TYPE_NOVEL, initialChapter) { shelf, fresh ->
            if (shelf != null) shelf.lastChapter else if (fresh) initialChapter else 0
        }
    }


    // 所有标签关闭时回到主页
    LaunchedEffect(manager.tabs.size) {
        if (manager.tabs.isEmpty()) isHomePage = true
    }

    // 新建/切换到空白标签页时默认展示主页
    LaunchedEffect(currentTab?.id) {
        val t = currentTab
        if (t != null && t.pendingUrl == null && t.webView == null && !t.url.startsWith("http")) {
            isHomePage = true
        }
    }

    // 无痕身份全部标签关闭后销毁其数据（Cookie 等）
    var hadIncognitoTabs by remember { mutableStateOf(false) }
    LaunchedEffect(manager.tabs.map { it.identityId }.toSet().joinToString(",")) {
        val hasIncognito = manager.tabs.any { it.identityId == com.example.calm.identity.BrowserIdentity.INCOGNITO_ID }
        if (hadIncognitoTabs && !hasIncognito) {
            IdentityManager.clearAllCookies()
        }
        hadIncognitoTabs = hasIncognito
    }

    // 返回手势：关闭子模块 → 网页后退 → 回主页 → 主页时关闭当前标签页（全部关闭才退出应用）
    BackHandler(
        enabled = activeSubModule != SubModule.NONE ||
            !isHomePage ||
            currentTab?.canGoBack == true ||
            manager.tabs.isNotEmpty()
    ) {
        when {
            activeSubModule != SubModule.NONE -> activeSubModule = SubModule.NONE
            currentTab?.canGoBack == true -> currentTab.webView?.goBack()
            manager.tabs.isNotEmpty() -> {
                val tab = manager.currentTab()
                if (tab != null) manager.closeTab(tab.id) // 关一个标签页，其余保留
            }
            else -> isHomePage = true
        }
    }

    // 常用网站：书签同步到主页的站点（优先显示）+ 内置默认
    val savedQuickSites by rememberFlow(context) { BookmarkHistoryStore.quickSitesFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val quickSites = remember(savedQuickSites) {
        val builtin = listOf(
            QuickSite("GitHub", "https://github.com", "G"),
            QuickSite("必应搜索", "https://bing.com", "B"),
            QuickSite("知乎", "https://zhihu.com", "知"),
            QuickSite("B站", "https://bilibili.com", "B"),
            QuickSite("GreasyFork", "https://greasyfork.org", "油"),
            QuickSite("Wikipedia", "https://wikipedia.org", "W")
        )
        val synced = savedQuickSites.map {
            QuickSite(it.name.take(6), it.url, it.name.take(1).uppercase())
        }
        synced + builtin
    }

    // 触发网页访问动作（链接自动清洗：粘贴/输入的 http(s) 链接加载前剥离追踪参数）
    fun openUrlOrSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val targetUrl = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            UrlCleaner.clean(trimmed)
        } else if (trimmed.contains(".") && !trimmed.contains(" ")) {
            UrlCleaner.clean("https://$trimmed")
        } else {
            "https://bing.com/search?q=${Uri.encode(trimmed)}"
        }
        val tab = manager.currentTab() ?: manager.newTab()
        manager.loadInTab(tab, targetUrl, displayTitle = trimmed)
        searchInput = targetUrl
        isHomePage = false
        focusManager.clearFocus()
    }

    /** 搜索栏/网址栏获得焦点时嗅探剪贴板中的链接 */
    fun checkClipboardLink() {
        runCatching {
            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val text = cm.primaryClip?.getItemAt(0)?.text?.toString() ?: return
            val found = linkRegex.find(text)?.value ?: return
            if (found != currentTab?.url) clipboardLink = found
        }
    }

    /** 复制当前页链接（清洗后） */
    fun copyCleanLink() {
        val url = currentTab?.url ?: return
        val cleaned = UrlCleaner.clean(url)
        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("clean_link", cleaned))
        Toast.makeText(context, "已复制纯净链接", Toast.LENGTH_SHORT).show()
    }

    /** 分享当前页链接（清洗后） */
    fun shareCleanLink() {
        val url = currentTab?.url ?: return
        val cleaned = UrlCleaner.clean(url)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, cleaned)
        }
        context.startActivity(Intent.createChooser(send, "分享链接"))
    }

    // 整页阅读器覆盖层（小说/漫画，含外部打开的电子书）打开期间，内容区不再组合浏览器页/主页：
    // 阅读器自己铺满内容区，底下留一个活着的网页只是个隐藏的可交互层
    val externalBookFile = ExternalBook.file
    val readerOverlayOpen = openedNovel != null || openedComic != null ||
        (externalBookFile != null && externalBookFile.extension.lowercase() != "pdf")
    // 任意全屏覆盖层（阅读器 / 播放器 / 外部电子书）打开时，底部五键栏必须优先关闭覆盖层，
    // 否则 Home 无效、返回/前进会作用到底下被遮住的网页（2026-12-06 交互审计 P0）。
    val anyOverlayOpen = openedComic != null || openedNovel != null ||
        playingMedia != null || ExternalBook.file != null

    Scaffold(
        topBar = {
            // PiP 态隐藏浏览器顶栏（定版 #9 · 方案 A）：让系统小窗只显示视频画面
            if (!PiPState.inPip) {
            Column {
                // 全盘存储权限提示条（未授权时显示）
                if (!hasAllFilesPermission) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "请授予全盘存储权限以管理文件、漫画与密码备份",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = { requestAllFilesPermission(context) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("去授权", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }

                // 当进入网页时，顶部显示：网址/网页名 + 刷新 + 三个点菜单
                if (!isHomePage && activeSubModule == SubModule.NONE) {
                    var editingUrl by remember { mutableStateOf(false) }
                    var urlDraft by remember { mutableStateOf("") }
                    val urlFocus = remember { FocusRequester() }
                    Surface(
                        tonalElevation = 3.dp,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (editingUrl) {
                                    // 原地编辑网址：在当前页唤起键盘
                                    OutlinedTextField(
                                        value = urlDraft,
                                        onValueChange = { urlDraft = it },
                                        placeholder = { Text("输入网址", fontSize = 13.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(20.dp),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                        keyboardActions = KeyboardActions(onGo = {
                                            editingUrl = false
                                            openUrlOrSearch(urlDraft)
                                        }),
                                        trailingIcon = {
                                            IconButton(onClick = { editingUrl = false }) {
                                                Icon(Icons.Default.Close, contentDescription = "取消编辑", Modifier.size(16.dp))
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .focusRequester(urlFocus)
                                    )
                                    LaunchedEffect(Unit) { urlFocus.requestFocus() }
                                } else {
                                    // 网址/网页名胶囊栏（点击原地编辑网址，不跳主页）
                                    Surface(
                                        shape = RoundedCornerShape(20.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp)
                                            .clickable {
                                                urlDraft = currentTab?.url ?: ""
                                                editingUrl = true
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            // 当前身份迷你色点（点击切换身份）
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .background(
                                                        Color(IdentityManager.identityById(IdentityManager.activeIdCached).iconColor),
                                                        CircleShape
                                                    )
                                                    .clickable { showIdentitySheet = true }
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.Default.Lock,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = currentTab?.title?.ifEmpty { currentTab.url } ?: "新标签页",
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            // 桌面版 UA 模式标识：切了 UA 但界面没有任何提示，容易忘了自己在桌面模式
                                            if (manager.desktopMode) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                                ) {
                                                    Text(
                                                        text = "桌面",
                                                        fontSize = 9.sp,
                                                        color = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                            // 刷新按钮
                            IconButton(onClick = { currentTab?.webView?.reload() }) {
                                Icon(Icons.Default.Refresh, contentDescription = "刷新")
                            }

                            // 书签星标：未收藏→打开「添加标签」表单；已收藏→直接移除（原来只会加不会减）
                            var urlBookmarked by remember { mutableStateOf(false) }
                            LaunchedEffect(currentTab?.url) {
                                urlBookmarked = currentTab?.url?.let {
                                    com.example.calm.browser.BookmarkHistoryStore.isBookmarked(context, it)
                                } ?: false
                            }
                            IconButton(onClick = {
                                val url = currentTab?.url
                                if (urlBookmarked && url != null) {
                                    readerScope.launch {
                                        com.example.calm.browser.BookmarkHistoryStore.removeBookmark(context, url)
                                        urlBookmarked = false
                                        Toast.makeText(context, "已移除书签", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    showAddBookmark = true
                                }
                            }) {
                                Icon(
                                    if (urlBookmarked) Icons.Default.Star else CalmIcons.StarBorder,
                                    contentDescription = if (urlBookmarked) "移除书签" else "添加书签",
                                    tint = if (urlBookmarked) Color(0xFFFFB300) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // 右上角三个点菜单（有嗅探资源时显示角标）
                            Box {
                                IconButton(onClick = { showTopMenu = true }) {
                                    BadgedBox(
                                        badge = {
                                            if ((currentTab?.sniffed?.size ?: 0) > 0) {
                                                Badge { Text(currentTab!!.sniffed.size.toString()) }
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "更多功能")
                                    }
                                }
                                DropdownMenu(
                                    expanded = showTopMenu,
                                    onDismissRequest = { showTopMenu = false }
                                ) {
                                    // 复制/分享当前页链接（自动清洗）
                                    val pageUrl = currentTab?.url ?: ""
                                    DropdownMenuItem(
                                        text = { Text("复制链接（纯净）") },
                                        enabled = pageUrl.startsWith("http"),
                                        onClick = {
                                            showTopMenu = false
                                            copyCleanLink()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("分享链接（纯净）") },
                                        enabled = pageUrl.startsWith("http"),
                                        onClick = {
                                            showTopMenu = false
                                            shareCleanLink()
                                        }
                                    )
                                    HorizontalDivider()
                                    SubModule.entries
                                        .filter { it.needsPage }
                                        .forEach { module ->
                                            DropdownMenuItem(
                                                text = { Text(module.title) },
                                                leadingIcon = {
                                                    Icon(module.icon, contentDescription = null)
                                                },
                                                onClick = {
                                                    showTopMenu = false
                                                    when (module) {
                                                        SubModule.MEDIA_SNIFFER -> showSnifferSheet = true
                                                        SubModule.WEB_DEBUG -> showDebugSheet = true
                                                        SubModule.PASSWORD_VAULT -> activeSubModule = SubModule.PASSWORD_VAULT
                                                        SubModule.RSS -> activeSubModule = SubModule.RSS
                                                        else -> activeSubModule = module
                                                    }
                                                }
                                            )
                                        }

                                    HorizontalDivider()
                                    // ===== 页面工具（当前网页的阅读/抓取/翻译） =====
                                    Text(
                                        text = "页面工具",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp)
                                    )
                                    DropdownMenuItem(
                                        text = { Text("阅读模式") },
                                        leadingIcon = { Icon(CalmIcons.MenuBook, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showReaderMode = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("漫画模式") },
                                        leadingIcon = { Icon(CalmIcons.Image, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showWebComic = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("双语离线翻译") },
                                        leadingIcon = { Icon(CalmIcons.Translate, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showTranslator = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("保存离线(MHTML)") },
                                        leadingIcon = { Icon(CalmIcons.FileDownload, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            savePageOffline(context, currentTab)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("整页截图") },
                                        leadingIcon = { Icon(CalmIcons.Image, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            captureFullPage(context, currentTab)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("批量抓图打包") },
                                        leadingIcon = { Icon(CalmIcons.Image, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showGrabber = true
                                        }
                                    )

                                    HorizontalDivider()

                                    // ===== 脚本与拦截（低频入口降级到设置/脚本面板） =====
                                    Text(
                                        text = "脚本与拦截",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp)
                                    )
                                    DropdownMenuItem(
                                        text = { Text("油猴脚本") },
                                        leadingIcon = { Icon(CalmIcons.Code, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showUserscript = true
                                        }
                                    )
                                    // 脚本注册的菜单命令(功能清单 #6 GM_registerMenuCommand 等价)
                                    val scriptMenus = currentTab?.scriptMenuCommands ?: emptyList()
                                    scriptMenus.forEach { (label, cbId) ->
                                        DropdownMenuItem(
                                            text = { Text("脚本·$label") },
                                            leadingIcon = { Icon(CalmIcons.Code, contentDescription = null) },
                                            onClick = {
                                                showTopMenu = false
                                                val wv = currentTab?.webView
                                                wv?.evaluateJavascript(
                                                    "try{(window['__calmMenuCb_'+'$cbId']||function(){})()}catch(e){}",
                                                    null
                                                )
                                            }
                                        )
                                    }
                                    // 屏蔽开关与规则管理合并为一条（打开的就是同一个对话框，规则页内含总开关）
                                    DropdownMenuItem(
                                        text = { Text("广告屏蔽（${if (adBlockEnabled) "开" else "关"}，已拦 ${currentTab?.adBlockedCount ?: 0}）· 管理规则") },
                                        leadingIcon = { Icon(CalmIcons.Block, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            showAdBlockRules = true
                                        }
                                    )
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("桌面版网页") },
                                        trailingIcon = {
                                            Switch(
                                                checked = manager.desktopMode,
                                                onCheckedChange = { manager.toggleDesktopMode() }
                                            )
                                        },
                                        onClick = { manager.toggleDesktopMode() }
                                    )
                                }
                            }
                        }

                            // 加载进度动画（网址栏下方细进度条）
                            val loadProgress = currentTab?.progress ?: 100
                            if (loadProgress < 100) {
                                LinearProgressIndicator(
                                    progress = { loadProgress / 100f },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(2.dp)
                                )
                            }
                        }
                    }
                }
            }
            } // !PiPState.inPip
        },
        bottomBar = {
            // 主页与网页浏览状态底部五键常驻；后退/前进按当前标签页历史栈动态可用
            if (!PiPState.inPip) {
            Surface(tonalElevation = 3.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    IconButton(
                        onClick = {
                            when {
                                openedComic != null -> openedComic = null
                                openedNovel != null -> openedNovel = null
                                playingMedia != null -> playingMedia = null
                                ExternalBook.file != null -> ExternalBook.file = null
                                activeSubModule != SubModule.NONE -> activeSubModule = SubModule.NONE
                                currentTab?.canGoBack == true -> currentTab.webView?.goBack()
                                else -> isHomePage = true
                            }
                        },
                        enabled = anyOverlayOpen || activeSubModule != SubModule.NONE ||
                            (currentTab?.canGoBack == true) || !isHomePage
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    IconButton(
                        onClick = { currentTab?.webView?.goForward() },
                        // 覆盖层打开时禁用前进，避免作用到底下被遮住的网页
                        enabled = !anyOverlayOpen && currentTab?.canGoForward == true
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "前进")
                    }
                    IconButton(onClick = { showBottomMoreSheet = true }) {
                        Icon(CalmIcons.MoreHoriz, contentDescription = "更多")
                    }
                    IconButton(onClick = {
                        when {
                            openedComic != null -> openedComic = null
                            openedNovel != null -> openedNovel = null
                            playingMedia != null -> playingMedia = null
                            ExternalBook.file != null -> ExternalBook.file = null
                            else -> {
                                activeSubModule = SubModule.NONE
                                isHomePage = true
                            }
                        }
                    }) {
                        Icon(Icons.Default.Home, contentDescription = "主页")
                    }
                    IconButton(onClick = { showTabSwitcher = true }) {
                        BadgedBox(
                            badge = {
                                if (manager.tabs.isNotEmpty()) {
                                    Badge { Text(manager.tabs.size.toString()) }
                                }
                            }
                        ) {
                            Icon(CalmIcons.Tab, contentDescription = "标签页")
                        }
                    }
                }
            }
            } // !PiPState.inPip
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                readerOverlayOpen -> Spacer(Modifier.fillMaxSize())
                activeSubModule == SubModule.DOWNLOADS -> DownloadCenterScreen(
                    onClose = { activeSubModule = SubModule.NONE },
                    onOpenNovel = { file, chapter -> openNovel(file, chapter) },
                    onOpenComic = { file, page -> openComic(file, page) },
                    // 文件管理里打开的文件只做临时阅读,不写入书架
                    onOpenFile = { file, asComic ->
                        if (asComic) openComic(file, 0, addToShelf = false)
                        else openNovel(file, 0, addToShelf = false)
                    }
                )
                activeSubModule == SubModule.BOOKMARKS -> BookmarkScreen(
                    onClose = { activeSubModule = SubModule.NONE },
                    onOpenUrl = { url ->
                        // 单击书签：自动跳转到新标签页
                        manager.newTab(url)
                        activeSubModule = SubModule.NONE
                        isHomePage = false
                    },
                    onOpenNewTab = { url ->
                        manager.newTab(url)
                        activeSubModule = SubModule.NONE
                        isHomePage = false
                    },
                    onOpenBackground = { url -> manager.newTab(url, switchTo = false) }
                )
                activeSubModule == SubModule.HISTORY -> HistoryScreen(
                    onClose = { activeSubModule = SubModule.NONE },
                    onOpenUrl = { url ->
                        // 单击历史记录：直接转入新标签页（与书签一致）
                        manager.newTab(url)
                        activeSubModule = SubModule.NONE
                        isHomePage = false
                    }
                )
                activeSubModule == SubModule.PASSWORD_VAULT -> PasswordVaultScreen(
                    onClose = { activeSubModule = SubModule.NONE }
                )
                activeSubModule == SubModule.RSS -> RssReaderScreen(
                    onClose = { activeSubModule = SubModule.NONE },
                    onOpenLink = { url ->
                        // 用当前浏览器标签打开原文
                        val tab = manager.currentTab() ?: manager.newTab()
                        manager.loadInTab(tab, url, displayTitle = url)
                        activeSubModule = SubModule.NONE
                        isHomePage = false
                    }
                )
                activeSubModule == SubModule.GITHUB_ACCEL -> com.example.calm.plugins.GitHubAccelScreen(
                    onBack = { activeSubModule = SubModule.NONE }
                )
                activeSubModule == SubModule.APP_LOGS -> com.example.calm.core.AppLogScreen(
                    onBack = { activeSubModule = SubModule.NONE }
                )
                activeSubModule == SubModule.SETTINGS -> com.example.calm.core.SettingsScreen(
                    onBack = { activeSubModule = SubModule.NONE },
                    onOpenGithub = { activeSubModule = SubModule.GITHUB_ACCEL },
                    onOpenLogs = { activeSubModule = SubModule.APP_LOGS }
                )
                activeSubModule != SubModule.NONE -> SubModulePlaceholder(activeSubModule)
                isHomePage -> Box(Modifier.fillMaxSize()) {
                    HomePageContent(
                        searchInput = searchInput,
                        currentUrl = currentTab?.url ?: "",
                        onSearchInputChanged = { searchInput = it },
                        onSearch = { openUrlOrSearch(searchInput) },
                        onSearchFocused = { checkClipboardLink() },
                        quickSites = quickSites,
                        onQuickSiteClick = { openUrlOrSearch(it.url) },
                        onOpenModule = { activeSubModule = it }
                    )
                    // 剪贴板链接智能嗅探提示气泡
                    clipboardLink?.let { raw ->
                        val cleaned = UrlCleaner.clean(raw)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .statusBarsPadding()
                                .padding(top = 96.dp, start = 16.dp, end = 16.dp)
                                .clickable {
                                    clipboardLink = null
                                    openUrlOrSearch(cleaned)
                                }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Icon(
                                    CalmIcons.Link,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "检测到剪贴板链接，是否打开？",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = cleaned,
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.outline,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(onClick = { clipboardLink = null }) {
                                    Icon(Icons.Default.Close, contentDescription = "忽略", Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                else -> CalmWebViewContainer(
                    manager,
                    Modifier.fillMaxSize(),
                    onExpandVideo = { url, title ->
                        playingMedia = com.example.calm.browser.SniffedResource(url, "video", title.ifBlank { "视频" })
                    }
                )
            }

            if (showBottomMoreSheet) {
                ModalBottomSheet(onDismissRequest = { showBottomMoreSheet = false }) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp)
                            .padding(bottom = 24.dp)
                    ) {
                        // 当前身份胶囊切换条
                        val currentIdentity = IdentityManager.identityById(IdentityManager.activeIdCached)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showIdentitySheet = true }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .background(Color(currentIdentity.iconColor), CircleShape)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "当前身份：" + currentIdentity.name + (if (currentIdentity.isIncognito) "（无痕）" else ""),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "点击切换身份（Cookie 独立隔离）",
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.outline
                                    )
                                }
                                Text("切换 ▾", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        // 设置入口（外观/浏览/加速/日志等全部聚合到设置页）
                        ListItem(
                            headlineContent = { Text("设置") },
                            leadingContent = { Icon(Icons.Default.Settings, contentDescription = null) },
                            modifier = Modifier.clickable {
                                showBottomMoreSheet = false
                                activeSubModule = SubModule.SETTINGS
                            }
                        )
                        Spacer(Modifier.height(4.dp))

                        HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))
                        Text(
                            text = "功能",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(4.dp))

                        // AI 助手：纯对话，不依赖当前网页
                        ListItem(
                            headlineContent = { Text("AI 助手") },
                            leadingContent = { Icon(CalmIcons.AutoAwesome, contentDescription = null) },
                            modifier = Modifier.clickable {
                                showBottomMoreSheet = false
                                showAiChat = true
                            }
                        )

                        SubModule.entries
                            .filter {
                                it != SubModule.NONE && !it.needsPage &&
                                    it != SubModule.SETTINGS &&
                                    // 操作日志是排障入口，已在设置页；底部抽屉不再重复列一条
                                    it != SubModule.APP_LOGS
                            }
                            .forEach { module ->
                                ListItem(
                                    headlineContent = { Text(module.title) },
                                    leadingContent = { Icon(module.icon, contentDescription = null) },
                                    modifier = Modifier.clickable {
                                        showBottomMoreSheet = false
                                        when (module) {
                                            SubModule.MEDIA_SNIFFER -> showSnifferSheet = true
                                            SubModule.WEB_DEBUG -> showDebugSheet = true
                                            else -> activeSubModule = module
                                        }
                                    }
                                )
                            }
                    }
                }
            }

            // 多标签页切换器
            if (showTabSwitcher) {
                TabSwitcherSheet(
                    manager = manager,
                    onDismiss = { showTabSwitcher = false },
                    onNewTab = {
                        manager.newTab()
                        isHomePage = true
                        showTabSwitcher = false
                    }
                )
            }

            // 资源嗅探面板
            if (showSnifferSheet) {
                ResourceSnifferSheet(
                    manager = manager,
                    onDismiss = { showSnifferSheet = false },
                    onPlay = {
                        if (it.type == "audio") {
                            playingMedia = it
                        } else {
                            // 视频：一律小窗启动（可展开全屏）
                            com.example.calm.media.FloatingVideo.embedUrl = null
                            com.example.calm.media.FloatingVideo.url = it.url
                            com.example.calm.media.FloatingVideo.title = it.title.ifBlank { "视频" }
                            com.example.calm.media.FloatingVideo.fromWebPage = true
                        }
                        showSnifferSheet = false
                    }
                )
            }

            // 网页调试面板
            if (showDebugSheet) {
                WebDebugSheet(manager = manager, onDismiss = { showDebugSheet = false })
            }

            // 添加标签（书签）弹窗：网站名 / 网址 / 选择文件夹
            if (showAddBookmark) {
                AddBookmarkDialog(
                    initialTitle = currentTab?.title?.takeIf { it.isNotBlank() && it != "新标签页" } ?: "",
                    initialUrl = currentTab?.url ?: "",
                    onDismiss = { showAddBookmark = false },
                    onConfirm = { name, url, folder ->
                        readerScope.launch {
                            val targetUrl = url.trim()
                            // 同 URL 视为重复：加书签前先判断，提示用户会覆盖而不是静默替换
                            val existed = com.example.calm.browser.BookmarkHistoryStore
                                .bookmarksFlow(context).first()
                                .any { it.url == targetUrl }
                            com.example.calm.browser.BookmarkHistoryStore.addBookmark(
                                context,
                                com.example.calm.browser.BookmarkItem(
                                    url = targetUrl,
                                    title = name.trim().ifBlank { targetUrl },
                                    folder = folder.trim()
                                )
                            )
                            Toast.makeText(
                                context,
                                if (existed) "该网址已在书签中，已更新" else "已添加书签",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        showAddBookmark = false
                    }
                )
            }

            // 外部「用 Calm 打开」的普通网页 → 新标签加载
            LaunchedEffect(ExternalWeb.pendingUrl) {
                ExternalWeb.pendingUrl?.let { url ->
                    manager.newTab(url)
                    isHomePage = false
                    ExternalWeb.pendingUrl = null
                }
            }

            // 在线播放嗅探到的视频/音频（网页直链 → 统一播放器，带下载键，与被文件模式 UI 一致）
            playingMedia?.let { media ->
                CalmVideoPlayerScreen(
                    videoUrl = media.url,
                    videoTitle = media.title.ifBlank { "在线播放" },
                    onBack = { playingMedia = null },
                    downloadUrl = media.url
                )
            }

            // 网页视频悬浮播放图标（定版 #9 · 参考 Alook）：检测到网页视频播放时浮出，
            // 不自动弹窗打断浏览；点按图标才拉起播放器（直链→统一播放器带下载键，YouTube→embed 小窗）
            if (com.example.calm.media.WebVideoBadge.has && playingMedia == null) {
                com.example.calm.media.WebVideoBadgeFab(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 96.dp),
                    onOpen = {
                        val direct = com.example.calm.media.WebVideoBadge.url
                        val embed = com.example.calm.media.WebVideoBadge.embedUrl
                        val badgeTitle = com.example.calm.media.WebVideoBadge.title
                        val page = com.example.calm.media.WebVideoBadge.pageUrl
                        com.example.calm.media.WebVideoBadge.clear()
                        if (direct != null) {
                            // 直链：统一全屏播放器（下载键 + 跨 App 画中画）
                            playingMedia = com.example.calm.browser.SniffedResource(
                                direct, "video", badgeTitle.ifBlank { "视频" }
                            )
                        } else if (embed != null) {
                            // 无直链（YouTube 等）：embed 小窗兜底
                            com.example.calm.media.FloatingVideo.embedUrl = embed
                            com.example.calm.media.FloatingVideo.url = page.ifBlank { embed }
                            com.example.calm.media.FloatingVideo.title = badgeTitle.ifBlank { "视频" }
                            com.example.calm.media.FloatingVideo.fromWebPage = true
                        }
                    }
                )
            }

            // 网页视频小窗（全局挂载：主页/浏览页均可弹出；展开转全屏）
            com.example.calm.media.FloatingVideoOverlay(
                onExpandFullscreen = { url, title ->
                    com.example.calm.media.FloatingVideo.url = null
                    playingMedia = com.example.calm.browser.SniffedResource(url, "video", title.ifBlank { "视频" })
                }
            )

            // 外部「用 Calm 打开」的视频/音频：视频小窗，音频全屏
            ExternalPlay.url?.let { url ->
                if (ExternalPlay.isAudio) {
                    CalmVideoPlayerScreen(
                        videoUrl = url,
                        videoTitle = ExternalPlay.title ?: "外部播放",
                        onBack = { ExternalPlay.url = null }
                    )
                } else {
                    LaunchedEffect(url) {
                        com.example.calm.media.FloatingVideo.embedUrl = null
                        com.example.calm.media.FloatingVideo.url = url
                        com.example.calm.media.FloatingVideo.title = ExternalPlay.title ?: "外部播放"
                        com.example.calm.media.FloatingVideo.fromWebPage = false
                        ExternalPlay.url = null
                    }
                }
            }

            // 漫画阅读器（书架/文件管理打开，进度回写书架）
            openedComic?.let { (file, startPage) ->
                ComicReaderScreen(
                    comic = file,
                    initialPage = startPage,
                    onExit = { openedComic = null },
                    onProgressChanged = { page ->
                        readerScope.launch {
                            BookshelfStore.updateProgress(context, file.absolutePath, 0, page)
                        }
                    }
                )
            }

            // 小说阅读器（书架/文件管理打开，章节进度回写书架）
            // key(路径)：换书时丢弃上一本的阅读状态（章节/滚动/原版模式），否则
            // 同一调用位会复用 remember，打开新书会停在上本书的章号甚至原版模式。
            openedNovel?.let { (file, startChapter) ->
                androidx.compose.runtime.key(file.absolutePath) {
                    NovelReaderScreen(
                        book = file,
                        initialChapter = startChapter,
                        onExit = { openedNovel = null },
                        onProgressChanged = { chapter, para ->
                            readerScope.launch {
                                BookshelfStore.updateProgress(context, file.absolutePath, chapter, para)
                            }
                        }
                    )
                }
            }

            // 极客插件面板
            if (showReaderMode) {
                WebReaderModeSheet(manager = manager, onDismiss = { showReaderMode = false })
            }
            if (showTranslator) {
                WebTranslateSheet(manager = manager, onDismiss = { showTranslator = false })
            }
            if (showGrabber) {
                BatchImageGrabberSheet(manager = manager, onDismiss = { showGrabber = false })
            }
            if (showUserscript) {
                UserscriptSheet(manager = manager, onDismiss = { showUserscript = false })
            }
            if (showWebComic) {
                WebComicModeSheet(manager = manager, onDismiss = { showWebComic = false })
            }
            if (showAiChat) {
                com.example.calm.plugins.ai.AiChatSheet(onDismiss = { showAiChat = false })
            }

            // 外部「用 Calm 打开」的电子书/文档（txt/epub/umd/jar/mobi/azw3 → 阅读器；pdf → 查看器）
            externalBookFile?.let { bf ->
                if (bf.extension.lowercase() == "pdf") {
                    com.example.calm.files.PdfViewerOverlay(
                        file = bf,
                        onDismiss = { ExternalBook.file = null }
                    )
                } else {
                    androidx.compose.runtime.key(bf.absolutePath) {
                        NovelReaderScreen(
                            book = bf,
                            initialChapter = 0,
                            onExit = { ExternalBook.file = null },
                            onProgressChanged = { _, _ -> }
                        )
                    }
                }
            }

            // 身份切换面板
            if (showIdentitySheet) {
                IdentitySwitcherSheet(manager = manager, onDismiss = { showIdentitySheet = false })
            }
            if (showAdBlockRules) {
                AdBlockRulesDialog(
                    rules = adBlockRules,
                    onDismiss = { showAdBlockRules = false }
                )
            }
        }
    }
}

// 主页：搜索框 + 常用网站宫格
@Composable
fun HomePageContent(
    searchInput: String,
    currentUrl: String,
    onSearchInputChanged: (String) -> Unit,
    onSearch: () -> Unit,
    onSearchFocused: () -> Unit = {},
    quickSites: List<QuickSite>,
    onQuickSiteClick: (QuickSite) -> Unit,
    onOpenModule: (SubModule) -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.weight(1.1f))

        // 居中搜索栏（获得焦点时嗅探剪贴板链接）
        OutlinedTextField(
            value = searchInput,
            onValueChange = onSearchInputChanged,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { if (it.isFocused) onSearchFocused() },
            placeholder = { Text("搜索或输入网址") },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() })
        )

        // 搜索栏下方显示当前网址
        if (currentUrl.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = currentUrl,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 常用功能快捷条：把藏得较深的高频入口提到主页
        // （图标 + 文字，点击直达；不占用快捷站点的位置）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            listOf(
                Triple("下载", CalmIcons.Download) { onOpenModule(SubModule.DOWNLOADS) },
                Triple("文件", CalmIcons.Folder) {
                    com.example.calm.downloader.DownloadCenterEntry.requestTab(2)
                    onOpenModule(SubModule.DOWNLOADS)
                },
                Triple("书签", Icons.Default.Star) { onOpenModule(SubModule.BOOKMARKS) },
                Triple("历史", CalmIcons.History) { onOpenModule(SubModule.HISTORY) },
                Triple("RSS", CalmIcons.RssFeed) { onOpenModule(SubModule.RSS) },
                Triple("设置", Icons.Default.Settings) { onOpenModule(SubModule.SETTINGS) }
            ).forEach { (label, icon, action) ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = action)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        icon,
                        contentDescription = label,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(5),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(quickSites) { site ->
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onQuickSiteClick(site) }
                        .padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = site.iconChar,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = site.name,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Spacer(modifier = Modifier.weight(0.9f))
    }
}

// 子模块占位页（阶段四起逐个实装）
@Composable
fun SubModulePlaceholder(module: SubModule) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = module.icon,
            contentDescription = null,
            modifier = Modifier.size(72.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(text = module.title, style = MaterialTheme.typography.titleLarge)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "该模块开发中，敬请期待",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.outline
        )
    }
}

// 添加标签（书签）弹窗：网站名 / 网址 / 选择文件夹
@Composable
fun AddBookmarkDialog(
    initialTitle: String,
    initialUrl: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String, folder: String) -> Unit
) {
    val context = LocalContext.current
    val folders by rememberFlow(context) { com.example.calm.browser.BookmarkHistoryStore.bookmarksFlow(it) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val existingFolders = remember(folders) { folders.map { it.folder }.filter { it.isNotBlank() }.distinct() }

    var name by remember { mutableStateOf(initialTitle) }
    var url by remember { mutableStateOf(initialUrl) }
    var folder by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加标签") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("网站名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("网址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Text("选择文件夹", fontSize = 13.sp)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(vertical = 6.dp)
                ) {
                    FilterChip(
                        selected = folder.isBlank(),
                        onClick = { folder = "" },
                        label = { Text("未分组", fontSize = 12.sp) }
                    )
                    existingFolders.take(3).forEach { f ->
                        FilterChip(
                            selected = folder == f,
                            onClick = { folder = f },
                            label = { Text(f, fontSize = 12.sp, maxLines = 1) }
                        )
                    }
                }
                OutlinedTextField(
                    value = folder,
                    onValueChange = { folder = it },
                    label = { Text("文件夹名称（留空 = 未分组）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = url.trim().startsWith("http"),
                onClick = { onConfirm(name, url, folder) }
            ) { Text("完成", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

// 检查全盘存储权限（Android 11+ 走 MANAGE_EXTERNAL_STORAGE，以下走 WRITE_EXTERNAL_STORAGE）
// 实现已收敛到 StorageDirs.hasFullAccess（2026-12-04 Code Review 问题 3a，原 2 份实现之一）
private fun checkStoragePermission(context: android.content.Context): Boolean =
    com.example.calm.core.StorageDirs.hasFullAccess(context)

fun requestAllFilesPermission(context: android.content.Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }
}

/** 离线保存目录:全盘权限用 Download/离线保存,否则应用专属目录 */
/** 离线保存目录:全盘权限用 Download/离线保存,否则应用专属目录（决策已收敛到 StorageDirs） */
private fun offlineSaveDir(context: android.content.Context): java.io.File =
    com.example.calm.core.StorageDirs.downloadsSubDir(
        context, com.example.calm.core.StorageDirs.SUB_OFFLINE_PAGE
    )

/**
 * 网页保存离线(功能清单 #9):WebView.saveWebArchive 输出 MHTML,
 * 包含页面全部子资源,离线可用 Calm 重新打开
 */
private fun savePageOffline(context: android.content.Context, tab: com.example.calm.browser.BrowserTab?) {
    val webView = tab?.webView
    if (webView == null) {
        android.widget.Toast.makeText(context, "请先打开网页", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val title = (tab.title.ifBlank { webView.title ?: "page" })
        .replace(Regex("[\\\\/:*?\"<>|]"), "_").take(60)
    val name = "${title}_${System.currentTimeMillis()}.mht"
    val dir = offlineSaveDir(context)
    runCatching {
        dir.mkdirs()
        val target = java.io.File(dir, name)
        webView.saveWebArchive(target.absolutePath)
        if (!target.exists() || target.length() == 0L) {
            android.widget.Toast.makeText(context, "保存失败:WebView 未返回归档", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), null, null)
        com.example.calm.core.LogStore.log("离线保存", "${target.name} (${target.length() / 1024}KB)")
        android.widget.Toast.makeText(
            context, "已保存到 ${dir.name}/${name.take(30)}", android.widget.Toast.LENGTH_SHORT
        ).show()
    }.onFailure {
        android.widget.Toast.makeText(context, "保存失败:${it.message ?: it.javaClass.simpleName}", android.widget.Toast.LENGTH_SHORT).show()
        com.example.calm.core.LogStore.log("离线保存", "失败 ${it.message}")
    }
}

/**
 * 整页截图(功能清单 #5)：分段 + PixelCopy。
 *
 * 踩过的坑（实测记录）：
 *  1. `Bitmap.createBitmap(width, contentHeight)` 在 1080×20000 的长页是 86MB 单张，
 *     加 WebView 自身占用必 OOM。
 *  2. 改用「软件图层 + 逐屏 scrollTo + draw(canvas)」后实测截出的是**纯白图**
 *     （三张分片 md5 相同、mean=255）——WebView 在 software layer 下 draw 拿不到内容。
 *  3. 正解是 PixelCopy：从 Window 的 Surface 拷贝真实像素。
 *
 * 实现：串行推进每一屏（scrollTo → 等重排 → PixelCopy → 回调里交后台编码 → 下一屏），
 * 内存里同时只有 1 张视口高的位图（约 10MB）。
 */
private fun captureFullPage(context: android.content.Context, tab: com.example.calm.browser.BrowserTab?) {
    val webView = tab?.webView
    if (webView == null) {
        android.widget.Toast.makeText(context, "请先打开网页", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
        android.widget.Toast.makeText(context, "系统版本过低，暂不支持整页截图", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val activity = webView.context as? android.app.Activity
    val window = activity?.window
    if (window == null) {
        android.widget.Toast.makeText(context, "截图需要在应用内打开网页", android.widget.Toast.LENGTH_SHORT).show()
        return
    }

    val viewportW = webView.width
    val viewportH = webView.height
    val contentH = webView.contentHeight
    if (viewportW <= 0 || viewportH <= 0 || contentH <= 0) {
        android.widget.Toast.makeText(context, "页面尚未渲染完成", android.widget.Toast.LENGTH_SHORT).show()
        return
    }

    val dir = offlineSaveDir(context)
    dir.mkdirs()
    val baseName = "截图_${System.currentTimeMillis()}"
    val segCount = ((contentH + viewportH - 1) / viewportH).coerceAtLeast(1)
    val originScrollY = webView.scrollY
    com.example.calm.core.LogStore.log("整页截图", "开始：$segCount 段，content=${viewportW}x$contentH")

    val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "calm-screenshot-writer").apply { isDaemon = true }
    }
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    var saved = 0
    var failed: String? = null

    fun finish() {
        webView.scrollTo(0, originScrollY)
        writer.shutdown()
        val err = failed
        if (err != null) {
            android.widget.Toast.makeText(context, "截图失败：$err", android.widget.Toast.LENGTH_SHORT).show()
            com.example.calm.core.LogStore.log("整页截图", "失败 $err（已保存 $saved/$segCount 段）")
        } else {
            android.widget.Toast.makeText(
                context,
                if (segCount == 1) "整页截图已保存到「离线保存」" else "已保存 $saved 段截图到「离线保存」",
                android.widget.Toast.LENGTH_LONG
            ).show()
            com.example.calm.core.LogStore.log("整页截图", "完成 $saved 段 → ${dir.name}/$baseName")
        }
        android.media.MediaScannerConnection.scanFile(
            context,
            dir.listFiles { f -> f.name.startsWith(baseName) }?.map { it.absolutePath }?.toTypedArray() ?: emptyArray(),
            arrayOf("image/png"), null
        )
    }

    fun captureSegment(i: Int) {
        if (failed != null || i >= segCount) { finish(); return }
        webView.scrollTo(0, i * viewportH)
        // 等滚动后的重排真正绘制完成，再拷贝像素
        handler.postDelayed({
            if (failed != null) { finish(); return@postDelayed }
            val bmp = android.graphics.Bitmap.createBitmap(viewportW, viewportH, android.graphics.Bitmap.Config.ARGB_8888)
            val loc = IntArray(2).also { webView.getLocationInWindow(it) }
            val srcRect = android.graphics.Rect(loc[0], loc[1], loc[0] + viewportW, loc[1] + viewportH)
            try {
                android.view.PixelCopy.request(
                    window,
                    srcRect,
                    bmp,
                    { result ->
                        if (result == android.view.PixelCopy.SUCCESS) {
                            writer.execute {
                                try {
                                    val name = if (segCount == 1) "$baseName.png" else "${baseName}_${i + 1}.png"
                                    java.io.FileOutputStream(java.io.File(dir, name)).use { out ->
                                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                                    }
                                } catch (e: Throwable) {
                                    failed = e.message ?: e.javaClass.simpleName
                                } finally {
                                    bmp.recycle()
                                    handler.post {
                                        if (failed == null) saved++
                                        captureSegment(i + 1)
                                    }
                                }
                            }
                        } else {
                            bmp.recycle()
                            failed = "PixelCopy 失败(code=$result)"
                            handler.post { finish() }
                        }
                    },
                    handler
                )
            } catch (e: Throwable) {
                bmp.recycle()
                failed = e.message ?: e.javaClass.simpleName
                finish()
            }
        }, 200L)
    }

    handler.postDelayed({ captureSegment(0) }, 300L)
}

