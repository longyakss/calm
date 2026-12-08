# Calm 代码地图（CODE_MAP.md）

> 用途：**用户让我改某个功能时，先查本表定位文件，不要乱找。**
> 路径前缀统一省略 `calm/app/src/main/java/com/example/calm/`。

---

## 0. 全局入口

| 功能模块 | 核心文件 | 关键函数 / 标识 |
|---|---|---|
| 应用入口 / 主路由 | `MainActivity.kt` | `CalmBrowserShell()`(:215)、`SubModule` 枚举（:196）、主 `when` 路由（:803~931）、`BackHandler`（:344）；**阅读器覆盖层打开期间内容区留空**：`readerOverlayOpen`（:430）→ 主 `when` 首分支（:804），底下不再组合浏览器页/主页 |
| 主页 / 搜索 | `MainActivity.kt` | `HomePageContent()`（:1202）、`openUrlOrSearch()`（:378）、`checkClipboardLink()`（:396） |
| 网页 ⋮ 菜单 | `MainActivity.kt` | :562~688（复制/分享链接、嗅探、调试、阅读/漫画模式、翻译、批量抓图、油猴、广告屏蔽、桌面版） |
| 底部「更多」抽屉 | `MainActivity.kt` | :893~991（身份胶囊 :908、设置 :944、AI 助手 :963、其余 SubModule :972） |
| 底部五键栏 | `MainActivity.kt` | :706~757（返回/前进/更多/主页/标签页） |
| 外部 Intent 入口 | `MainActivity.kt` | `ExternalIntentRouter.route()`(显式优先级 视频/音频→电子书→网页)、`ExternalPlay`/`ExternalBook`/`ExternalWeb`（只存状态）、分发 :140~190 |
| **存储目录决策** | `core/StorageDirs.kt` | `hasFullAccess()`、`publicDownloads()`、`downloadsRoot()`、`downloadsSubDir(ctx, sub)`、`appPicturesDir()`；常量 `SUB_DOCUMENTS`/`SUB_OFFLINE_PAGE`/`SUB_IMAGE_GRAB`。**新增任何落盘位置都走这里**，不要再手写 `isExternalStorageManager()` 分支 |
| **文件类型事实源** | `core/FileTypes.kt` | `video/audio/image/archive/text/ebook/document/packageFile`、**`playable`(=video−mpd)**、`extOf`/`isVideo`/`isPlayable`/`isEbook`、`downloadFolderFor`、`sanitizeName`、`naturalCompare`/`naturalOrder`。`.mpd` 能分类不能播放（缺 media3-dash） |
| 打开小说/漫画 | `MainActivity.kt` | `openNovel(file, chapter, addToShelf)`（:300）、`openComic(file, page, addToShelf)`（:280） |
| Application / 图片 Referer | `CalmApp.kt` | `CalmApp.onCreate`、`ImageRefererInterceptor`（:33） |
| 全局网络单例 | `NetworkClient.kt` | `NetworkClient.okHttpClient`、`rewriteUrl`、`GithubMirrorInterceptor` |

---

## 1. 浏览器

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| **原生 HTTP 抓取（油猴桥）** | `browser/HttpBridge.kt` | `fetchHtmlText()`、`fetchImageBase64()`、`BridgeOutcome`；合并原先 `fetchHtml` / `httpGetBase64` 两份重复实现，**错误仍是 `"ERR:"+reason` 协议**（勿改 Result） |
| WebView 容器 / JS 注入 / 下载拦截 | `browser/CalmWebViewContainer.kt` | `CalmWebViewContainer()`(:92)、`createWebView()`(:500)、`shouldInterceptRequest`(:617 广告拦截)、`onPageFinished`(:574 脚本注入/历史)、`detectResourceType()`、`originalImageUrl()`、`handleWebVideoPlaying()` |
| JS 桥（脚本/app 接口） | `browser/CalmWebViewContainer.kt` | `class CalmBridge`：`saveFileAsync`、`saveFileChunkAsync`（大文件分块追加保存，脚本产出 >4MB 时用）、`fetchHtmlAsync`、`fetchBinaryAsync`、`saveFile`、`fetchHtml`、`fetchBinary`、`toast`、`onTextSelected`、`onLinkCaptured`、`onVideoClicked`、`onInputLongPressed` |
| 划词浮条 | `browser/CalmWebViewContainer.kt` | 浮条 UI :139~193、`TEXT_SELECTION_HOOK_JS`(:811) |
| 自动填充注入 | `browser/CalmWebViewContainer.kt` | `INPUT_HOOK_JS`(:716)、`injectAutofill`(:1212)、自动填充弹窗 :383~473 |
| UA 切换（实时） | `browser/CalmWebViewContainer.kt` | :316~325（桌面/净化手机 UA） |
| 标签页管理 | `browser/BrowserTabManager.kt` | `BrowserTab`(:34)、`BrowserTabManager`(:66)、`newTab`/`closeTab`/`switchTo`/`currentTab`/`loadInTab`/`toggleDesktopMode`/`addSniffed`/`addConsole` |
| 标签切换面板 | `browser/TabSwitcherSheet.kt` | `TabSwitcherSheet()` |
| 书签 / 历史存储 | `browser/BookmarkHistoryStore.kt` | `isBookmarked`/`toggleBookmark`/`addBookmark`/`updateBookmark`/`addHistory`/`clearHistory`/`addQuickSite` |
| 书签 / 历史界面 | `browser/BookmarkHistoryScreens.kt` | `BookmarkScreen()`、`BookmarkEditorScreen()`、`HistoryScreen()` |
| 添加书签弹窗 | `MainActivity.kt` | `AddBookmarkDialog()`(:1325) |
| 身份 / Cookie 隔离 | `identity/IdentityManager.kt` | `BrowserIdentity`(:26)、`uaStringFor`、**`sanitizedDefaultUa`**(:115，去 `wv`)、`saveCookiePool`/`restoreCookiePool`/`clearAllCookies`/`performSwitch`、`defaultList`(:69) |
| 身份切换界面 | `identity/IdentitySwitcherSheet.kt` | `IdentitySwitcherSheet()`、`IdentityEditorDialog()` |
| 广告屏蔽引擎 | `plugins/AdBlockManager.kt` | `enabledFlow`/`addCustomRule`/`subscribeRules`/`parseRuleDomains`/`shouldBlock` |
| 广告规则弹窗 | `AdBlockRulesDialog.kt` | `AdBlockRulesDialog()` |
| 资源嗅探 | `browser/ResourceSnifferSheet.kt` | `ResourceSnifferSheet()`、`deepProbe()`、`scanPageLinks()`、`probeImageMeta()`。**入口**：浏览器右上 ⋮ 菜单 →「资源嗅探」（MainActivity `SubModule.MEDIA_SNIFFER`）。**按钮位置**：面板标题右侧「深度探测」；链接 Tab 操作条「重新扫描」；音/视频/文档 Tab「全选→下载所选(N)」批量下载 |
| 下载链接扫描 | `browser/DownloadLinkScanner.kt` | `probe()`、`probeOne()`、`classify()`、`DeepProbeState` |
| 油猴脚本管理 | `plugins/UserscriptManager.kt` | `parseScript()`(:67，稳定 id)、`matchUrl()`、`scriptsForUrl()`、`addScript`/`setEnabled`/`removeScript` |
| 油猴脚本面板 | `plugins/UserscriptSheet.kt` | `UserscriptSheet()` |
| **脚本市场** | `plugins/ScriptMarket.kt` | `fetchManifest()`（三级镜像回退）、`install()`（sha256 校验）、`installedFlow()` |
| 脚本市场 UI | `plugins/ScriptMarketDialog.kt` | `ScriptMarketDialog()` |
| 阅读模式 | `plugins/WebReaderModeSheet.kt` | `READER_EXTRACT_JS`(:29)、`WebReaderModeSheet()` |
| 漫画模式（网页） | `plugins/WebComicModeSheet.kt` | `WebComicModeSheet()`、`scan()`、`ZoomableComicImage()`(:220) |
| 网页翻译 | `plugins/WebPageTranslator.kt` | `translateTextToChinese()`、`buildInjectJs()`、`WebTranslateSheet()` |
| 批量抓图 | `plugins/BatchImageGrabberSheet.kt` | `IMAGE_SCAN_JS`(:49，含懒加载占位过滤)、`BatchImageGrabberSheet()`、`downloadAndPack()` |
| 视频小窗 | `media/FloatingVideoWindow.kt` | `FloatingVideo`(:56)、`popupForPage()`、`FloatingVideoOverlay()` |
| 强制内置播放器策略 | `browser/VideoPlayPolicy.kt` | `applyForceInternalPlayer()`、`forceInternalPlayer` |
| 网页调试 | `browser/WebDebugSheet.kt` | `WebDebugSheet()`、Console 捕获在 `CalmWebViewContainer.onConsoleMessage`(:653) |
| 链接清洗 | `browser/UrlCleaner.kt` | `clean()`、`isDirty()` |
| GitHub 加速 | `plugins/GithubDirect.kt` / `plugins/GitHubAccelScreen.kt` | `GithubProxyServer`(:79)、`GithubProxyManager.enable/disable/applyWebViewProxy`、`GithubDns`、`GithubIpPool`；界面 `GitHubAccelScreen()` |

---

## 2. 下载器

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| 任务入队 / 调度 | `downloader/DownloadManager.kt` | **全部非阻塞**（`ioScope` 单线程 IO 域）：`enqueueDownload()`、`createTask()`、`enqueueYouTubeDownload()`、`enqueueBilibiliDownload()`、`pauseDownload`/`resumeDownload`/`deleteDownload`/`prioritize`/`observeAll`/`persist`/`enqueueWork`。`enqueue*` 返回 `Unit`，**不要再改回返回 id**（调用方拿不到也不必拿） |
| 下载执行 | `downloader/CalmDownloadWorker.kt` | `doWork()`、`downloadNormal()`(:168)、`probeUrl()`、`downloadSegmented()`(:215)、`downloadSegmentToFile()`、`downloadSingleStream()`(:394)、`downloadM3u8()`(:632)、`createForegroundInfo()`、`notifyProgress/Done` |
| 分段规划 | `downloader/Segments.kt` | `Segment`、`SegmentCodec.planLayout/encode/decode` |
| m3u8 | `downloader/M3u8Downloader.kt` | `downloadTo()`(:49)、`downloadSegment()`、`parseSegments`、`parseKeyTag` |
| Metalink | `downloader/Metalink.kt` | `MetalinkParser.parse()`、`expandIfMetalink()` |
| YouTube 解析 | `downloader/YouTubeResolver.kt` | `isYouTubePage()`、`videoIdFrom()`（两者委托 `VideoUrl`）、`resolve()`、`init()` |
| B 站解析 | `downloader/BilibiliResolver.kt` | `isBilibiliPage()`、`bvidFrom()`（两者委托 `VideoUrl`）、`resolve()` |
| **URL 识别（共用）** | `downloader/VideoUrl.kt` | `host()`、`isHostOf()`（按主机名判定，避免伪装域名与大小写问题）、`isBilibili()`、`isYouTube()`、`bvid()`、`youtubeVideoId()` |
| 数据层 | `downloader/DownloadEntity.kt` / `DownloadDao.kt` / `DownloadDatabase.kt` | `DownloadEntity`、`DownloadDao`、`@Database(version=6)` + MIGRATION_3_4/4_5/5_6 |
| 下载中心界面 | `downloader/DownloadManagerScreen.kt` | `DownloadCenterScreen()`(:47)、`DownloadItemRow()`、`BatchDeleteDialog()`、`isPlayable()`、`openFileWithSystem()` |
| 保活检查 | `downloader/KeepAliveStatusSheet.kt` | `KeepAliveStatusSheet()`、`checkBattery()`、`checkAccessibility()` |

---

## 3. 文件管理

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| 文件管理器主界面 | `files/FileManagerScreen.kt` | `FileManagerScreen()`(:65)、`FileRow()`、`CategoryRow()`、`fileCategories()`、`scanCategory()` |
| 打开分发（类型判断） | `files/FileManagerScreen.kt` | **`dispatch()`(:106)** — PDF→`pdfView`；小说格式（含 epub/jar）→`onOpenNovel`；压缩包→免解压预览；音视频/图片 |
| 长按操作菜单 | `files/FileManagerScreen.kt` | **`FileActionSheet()`(:1439)**、`actionTarget`(:99)、`propRow()`、`mimeOf()`、`dirSize()`、`shareFile()` |
| 复制/移动 | `files/FileManagerScreen.kt` | `pasteFile()`（internal，可单测）、`ClipboardState`、`ConflictAction`(覆盖/跳过/重命名/全部覆盖/全部跳过)；**覆盖 = 先落临时名 `.calm-tmp`、复制成功后再替换**，同目录复制+覆盖直接视为完成；单测 `PasteConflictTest` |
| 目录列表滚动位置 | `files/FileManagerScreen.kt` | `dirListState` + `scrollToTopPending`：目录/搜索词变化后等新列表加载完再回顶（刷新不回顶） |
| 压缩包引擎 | `files/ArchiveHelper.kt` | `listEntries()`、`countImageEntries()`、`extractEntry()`、`readTextEntry()`、`extractAll()`、`zipFiles()`、`archiveExtensions`(:18) |
| 压缩包预览界面 | `files/FileManagerScreen.kt` | `ArchiveBrowserOverlay()`(:819)、`ArchiveImagePager()`(:982) |
| PDF 查看器 | `files/PdfViewerScreen.kt` | `PdfViewerOverlay()`(:54)、`ZoomablePdfPage()`(:145，`ContentScale.Fit`) |
| 图片预览 | `files/FileManagerScreen.kt` | `ImagePreviewOverlay()`(:1062) |
| 目录选择器 | `files/FilePickerScreen.kt` | `FilePickerDialog()` |

---

## 4. 阅读器

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| 格式解析总入口 | `reader/novel/BookParser.kt` | `novelExtensions`、`parse()`、`buildTxtIndex()`、`loadTxtChapter()`、`parseEpub()`(含 `parseEpubToc` NCX/nav 目录标题，支持嵌套 navPoint)、`parseUmd()`、`parseJarBook()`、`parseMobi()`、`parsePptx()`、`extractEpubForWebView()`(原版排版解包+按目录条目聚合为 `EpubViewChapter(title, files)`) |
| **docx 阅读（WebView 渲染）** | `reader/OfficeDocumentReader.kt` + `assets/docxviewer/viewer.html` | `OfficeDocumentReader()`；JS 侧 `window.calmRenderDocx(b64, opts)` |
| **pptx 阅读** | `assets/docxviewer/pptx-renderer.js` | `window.calmRenderPptx(b64, opts)`：`parseParagraph()` / `renderTextBox()` / `renderTable()` / `mediaPathFromRels()` |
| docx 渲染库 | `assets/docxviewer/docx-preview.min.js`、`jszip.min.js` | 离线打包，Apache-2.0 / MIT |
| 小说阅读界面 | `reader/NovelReaderScreen.kt` | `NovelReaderScreen()`(docx/pptx 分流 Office 阅读器;epub 顶栏「原版/纯文本」切换 EpubReaderScreen)、`loadChapter()`、`startTtsForChapter()`、`TtsSourcePanel()`。**入口按钮**:顶栏 目录/书签列表/原版;底栏 上一章·听书·书签·页码·下一章·听书设置;底栏上方段内进度 Slider。**布局**:顶/底浮动栏实测高度(`onSizeChanged`)→正文 `contentPadding`，保证章首章末可滚出栏外；切章 `scrollToItem(0)` 回顶；**点正文收起/弹出顶底栏**(`barsVisible` + `AnimatedVisibility`) |
| 正文渲染 / 排版面板 | `reader/UnifiedTextReaderView.kt` | `UnifiedTextReaderView()`(参数含 listState/markedParagraphs/onMark 书签回调/contentPadding 上下安全区)、长按段落浮条(翻译/AI解释/复制/书签;`ParagraphActionBar` 锚定在被按段落上方(上方放不下贴下方,受 contentPadding 约束);`onTap` 点正文回调;`LocalTextToolbar` 置空屏蔽系统复制气泡)、`ReaderStyleSheet()`、`rememberReaderTypeface()`、`ReaderTextActionDialog`；`resetScrollKey` 变化时回到顶部 |
| 排版模型 / 持久化 | `reader/ReaderStyle.kt` | `ReaderStyle`、`ReaderSkin`、`ReaderScene`(NOVEL/WEB/RSS)、`ReaderSettings.styleFlow/load/save` |
| 书架 / 进度 | `reader/BookshelfScreen.kt` | `BookshelfStore.addBook/removeBook/updateProgress`、**`touchBook(path, name)`**（打开书时按 path 或内容指纹对齐条目，改名/移动则原地更新路径；`MainActivity.openBookOnShelf` 统一调用，漫画/小说共用）、`BookshelfScreen()` 三 Tab(小说/漫画/文档,PDF 归文档);进度 存 lastChapter(章)/lastPosition(页)。**入架入口**：书架右上⋮ → 添加本地电子书/文档/漫画；从文件管理打开是临时阅读，不入架但书已在架上时进度照常续 |
| 漫画阅读 | `reader/comic/ComicReaderScreen.kt` | `ComicReaderScreen()`(:76)、`ComicPage`、`ComicMode`、`WebtoonPager()`、`PagedPager()`、`ComicPageImage()`、`renderPdfPageToCache()` |
| 进度云同步 | `reader/CloudSync.kt` | `CloudSync.push/pullAndMerge/configFlow`(WebDAV);入口:书架右上⋮→进度云同步 |
| EPUB 原版排版 | `reader/EpubReaderScreen.kt` | `EpubReaderScreen()`：WebView 按目录条目渲染章节（一章可含多个 spine 文件，续章在 `onPageFinished` 用 base64→UTF-8 插入）；章列表用 AtomicReference 避免重组；标题/页码与纯文本模式一致；插图失败占位；入口：小说阅读器顶栏「原版」 |
| 书签/划线存储 | `reader/ReaderMarks.kt` | `ReaderMarks.marksFlow/addMark/removeMark`(DataStore calm_reader_marks,路径 sha1 为 key);UI:小说阅读器顶栏书签列表按钮 |
| 听书（TTS） | `reader/tts/CalmTtsManager.kt` | `CalmTtsManager`(:62)、`speak()`、`seekToParagraph()`、`applySource()`、`setSleepTimer()`、`availableEngines()`、`prefetchNext()` |
| **触摸隔离（覆盖层防点击穿透）** | `ui/TouchIsolation.kt` | `Modifier.blockTouchPassthrough()`：空的 `pointerInput`，挂在整页覆盖层的根节点上（不消费事件，子节点手势照常）。已用于 `NovelReaderScreen` / `EpubReaderScreen` / `ComicReaderScreen` / `OfficeDocumentReader` 的根节点。**新增叠在内容区上面的整页覆盖层必须加**，否则没有 pointer-input 的区域（进度圈/文字/留白）点击会穿透到同 Box 里更靠后的兄弟节点（如浏览器 WebView） |
| 同步桥/脚本菜单 | `browser/CalmWebViewContainer.kt` | CalmBridge:`registerMenuCommand`(脚本菜单)、`onPasswordFormDetected`(密码表单探测);同步 fetch* 已 @Deprecated |
| 离线保存/整页截图 | `MainActivity.kt` | `savePageOffline`(MHTML)/`captureFullPage`(PNG);入口:浏览器右上⋮菜单 |
| 密码自动填充 | `vault/PasswordVaultRepository.kt` + `CalmWebViewContainer` | `matchEntries`(模糊域名)、`injectPasswordProbe`、`injectAutofill`;长按或表单自动探测触发 |
| rar/7z 引擎 | `files/ArchiveHelper.kt` | zip4j/junrar(RAR4)/SevenZFile 按扩展名分流;RAR5/加密包不支持 |
| 下载限速 | `downloader/DownloadSpeedLimit.kt` | `DownloadSpeedLimit.onBytes`(全局令牌桶)、`DownloadSettings.saveSpeedLimit/loadBlocking`;UI:下载中心顶栏限速按钮 |
| DLNA 投屏 | `media/DlnaCaster.kt` | `DlnaCaster.discover/cast/stop`(SSDP+SOAP);入口:视频播放器控制条投屏按钮 |
| 音量键翻页 | `reader/ReaderShortcuts.kt` | `ReaderShortcuts.emit/pageDelta`、`ReaderShortcutsActiveMarker()` |

---

## 5. RSS

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| RSS 订阅与阅读 | `plugins/RssReaderScreen.kt` | `RssReaderScreen()`(:152)、`RssSourceStore`(:66)、`RssHubConfig`(:105)、`fetchFeed()`、`fetchFeedWithFallback()`(:524)、`parseFeedXml()`、`detectCharset()` |
| RSSHub 路由库 | `plugins/RssHubRoutes.kt` | `RssHubRoutes.match()`、`buildPath()` |
| 订阅向导 | `plugins/RssHubWizardSheet.kt` | `RssHubWizardSheet()`、`doMatch()` |

---

## 6. AI 助手

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| AI 服务（OpenAI 兼容 / Ollama） | `plugins/ai/AiAssistantManager.kt` | `AiConfig`(含 provider)、`AiProvider`(OpenAI/DeepSeek/Ollama/自定义预设 + `applyTo`/`apiBase`/`ollamaAltHosts`)、`configFlow`、`loadConfig`、`saveConfig`、`listModels()`、`chatStream()`（SSE） |
| AI 设置 | `plugins/ai/AiSettingsSheet.kt` | `AiSettingsSheet()`：第一行服务商 FilterChip（自动填接口地址/默认模型，保留 Key 与系统提示词）；Ollama 预设 `127.0.0.1:11434`（不带 /v1，`AiProvider.apiBase` 自动补）+ 模型按地址自动检测（`ollamaAltHosts` 本机↔模拟器宿主互探）+ Key 可留空提示 +「关闭思考」Switch（`disableThinking`→请求体 `think:false`） |
| AI 对话 | `plugins/ai/AiChatSheet.kt` | `AiChatSheet()`、`send()` |
| 网页 AI 总结 | `plugins/ai/AiSummaryDialog.kt` | `AiSummaryDialog()`（由阅读模式调用） |

---

## 7. 其他

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| 密码库仓库 | `vault/PasswordVaultRepository.kt` | `setupMasterPassword`/`verifyMasterPassword`/`changeMasterPassword`/`matchEntries`/`exportVault`/`importVault` |
| 密码加密 | `vault/VaultCryptoManager.kt` | `getOrCreateKey`(AES-256-GCM)、`pbkdf2`(65536)、`deriveExportKey` |
| 密码界面 | `vault/PasswordVaultScreen.kt` | `PasswordVaultScreen()`、`SetupMasterPasswordScreen()`、`UnlockScreen()`、`showBiometricPrompt()` |
| 主题 / 护眼遮罩 | `core/ThemeManager.kt` | `AppThemeWrapper()`、`applyThemeColor`/`applyDarkModeMode`/`applyEyeShieldEnabled`、`AppThemeColor` |
| 设置页 | `core/SettingsScreen.kt` | `SettingsScreen()`(:56) |
| 操作日志 | `core/AppLog.kt` / `core/AppLogScreen.kt` | `LogStore.log/observeAll/clearAll`、`AppLogScreen()` |
| **崩溃上报** | `core/CrashReporter.kt` | `install()`（全局 handler）、`latestReport()`、`allReports()`、`clearAll()` |
| **外部输入防御** | 规则见 `ARCHITECTURE.md` #8.5（三条硬规则强制）；原 `core/SafeIO.kt` 已于 2026-12-01 删除，落地在各模块（下载 Worker 镜像轮换 / ScriptMarket 三级镜像 / RSS 实例容错） |
| **免责声明文案** | `core/Disclaimer.kt` | `DISCLAIMER_TEXT`（设置页 + 脚本市场共用） |
| **应用级远程配置** | `core/RemoteConfig.kt` | `initRemoteConfig()`（CalmApp 启动：先 `loadCached` 再后台 `refresh`）、`current()/currentOrDefault()`、`parse()`（单字段容错）；数据源 `calm-scripts/config.json`（字段说明见该仓库 README）；消费方：`GithubDirect`（镜像）、`RssReaderScreen`（RSSHub 实例）、`AdBlockRulesDialog`（订阅源）、`YouTubeResolver`/`BilibiliResolver`（`featureFlags`） |
| **Flow 订阅约定** | `core/RememberFlow.kt` | `rememberFlow(context, keys...) { Store.xxxFlow(it) }`：订阅「按 Context 创建的 Flow」一律走它，不要直接 `.collectAsState`（每次重组会重订阅并可能漏掉写入通知） |
| **网页翻译（双语离线）** | `plugins/WebPageTranslator.kt` + `assets/js/translate_collect.js` / `translate_restore.js` | 入口：网页右上⋮ → 页面工具 → 双语离线翻译；`WebTranslateSheet()`、`runTranslate()`（返回失败段数）、`BatchText.batch/aligned/split`、`buildInjectJs()`。**采集端给每个段落打 `data-calm-tid`，注入端按标记找节点**，两边必须用同一批节点；`translatedTabs` 记已翻译的标签页，供重开面板后「恢复原文」 |
| **主页快捷条** | `MainActivity.kt` | `HomePageContent(onOpenModule=...)` |
| **下载中心进入意图** | `downloader/DownloadManagerScreen.kt` | `DownloadCenterEntry.requestTab()/consumeInitialTab()` |
| 全屏播放器 | `media/CalmVideoPlayerScreen.kt` | `CalmVideoPlayerScreen()`(:80)、`parseVideoQualities()`、`applyVideoQuality()`、`onPlayerError`（诊断+降画质重试）、`preflightWarning` 预警条 |
| **播放故障诊断** | `media/PlaybackDiagnostics.kt` | `deviceSupport()`（编码能力探测）、`codecOf()`/`codecOfFile()`（片源编码）、`diagnose()`（错误分类→用户文案；内部分两层：公开版取设备能力，纯计算版 `diagnose(errorCode, name, support, codec)` 可单测）、`FailureKind.fromErrorCode()`、`preflightWarning()`（打开前预警）、`logFailure()`（结构化日志）。单测 `PlaybackDiagnosticsTest` |
| 后台播放服务 | `media/CalmPlaybackService.kt` | `CalmPlaybackService`、`setAudioOnlyMode` |
| 无障碍保活 | `service/CalmKeepAliveService.kt` | 空实现 |

---

## 8. 用户脚本（随 app 分发）

| 功能模块 | 核心文件 | 关键函数 |
|---|---|---|
| 小说/漫画下载（轻小说文库） | `calm-scripts/scripts/linovelib-downloader.user.js` | `parseCatalog()`、`fetchChapter()`、`fetchDoc()`（页面 fetch 优先）、`nextPageFromDoc()`（`ReadParams.url_next`）、`fetchBin()`（原生桥 + 重试）、`runPool()`、`buildEpub()`/`buildZip()`、`buildTxt()`、`saveFile()` |
| 脚本清单 | `calm-scripts/scripts.json` | `scripts[]`（id/name/file/sha256/url/mirrors） |

---

## 9. 测试与自动化

| 用途 | 文件 | 说明 |
|---|---|---|
| JVM 单元测试 | `app/src/test/java/com/example/calm/reader/novel/BookParserTest.kt` | TXT 编码/NUL/章节、EPUB spine、扩展名；`./gradlew :app:testDebugUnitTest` |
| JVM 单元测试（文件类型） | `app/src/test/java/com/example/calm/core/FileTypesTest.kt` | 扩展名判定、`mpd` 可分类不可播放、下载目录归类、`sanitizeName`、`naturalCompare` 与旧实现逐位等价 |
| 设备测试 | `app/src/androidTest/java/com/example/calm/reader/novel/OfficeParserTest.kt` | DOCX/PPTX 解析（需 Android XmlPullParser）；`./gradlew :app:connectedDebugAndroidTest`（**跑完会卸载 app**） |
| JVM 单元测试（粘贴冲突） | `app/src/test/java/com/example/calm/files/PasteConflictTest.kt` | 覆盖不丢文件：同目录覆盖保留原件 / 跨目录覆盖无临时残留 / 目录整树替换 / 重命名加序号 / 跳过 / 移动 / 源缺失时旧文件保留 |
| JVM 单元测试（翻译批次） | `app/src/test/java/com/example/calm/plugins/BatchTextTest.kt` | 分批合并、段数对齐判定 `aligned()`、注入脚本必须按 `data-calm-tid` 找节点 |
| JVM 单元测试（下载分段 / Metalink / URL / 限速） | `app/src/test/java/com/example/calm/downloader/` | `SegmentsTest`（布局与编解码）、`MetalinkParserTest`（优先级排序与容错）、`VideoUrlTest`（按主机名识别）、`DownloadSpeedLimitTest`（令牌桶纯计算 `plan()`） |
| JVM 单元测试（播放诊断 / 清晰度策略） | `app/src/test/java/com/example/calm/media/` | `PlaybackDiagnosticsTest`（五类错误归类与建议动作）、`VideoQualityPolicyTest`（设置键容错） |
| UI 操作原语 | `calm/scripts/adb-ui.sh` | `tap/long(motionevent)/swipe/text/key/dump/find/has/wait/shot/start/stop` |
| UI 回归 | `calm/scripts/ui-regress.sh` | 16 项断言；`--unit` 先跑单元测试，`--build` 先构建安装，`--all` 全量 |
