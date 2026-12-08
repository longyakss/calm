# Calm 架构说明（ARCHITECTURE.md）

> 维护约定：**每次修改代码前先读本文件**；结构性改动（新增模块/改数据存储/改路由）完成后同步更新。
> 配套文档：`CODE_MAP.md`（功能 → 代码位置索引）、`DEV_LOG.md`（改动日志）、`docs/rules/Calm-开发方案.md`（编译坑清单）、`docs/rules/Calm-踩坑经验.md`（踩坑总集）。

---

## 0. 一句话概况

安卓全能工具箱：**浏览器 + 下载器 + 文件管理 + 阅读器 + 播放器 + RSS + AI**。
单模块 Gradle 工程（`:app`），Kotlin + Jetpack Compose，**单 Activity 无 Navigation 图**，全部页面靠 `when` 分支 + 状态变量切换。

| 项 | 值 |
|---|---|
| applicationId / 包名 | `com.example.calm` |
| minSdk / targetSdk / compileSdk | 26 / 35 / 35 |
| JVM | 17（Temurin） |
| 入口 Activity | `MainActivity`（singleTask） |
| Application | `CalmApp`（注册 Coil ImageLoader） |
| 代码规模 | 91 个 .kt 文件，约 26,750 行（2026-12-03 实测） |

---

## 1. 工程结构

```
4. Calm/
├── calm/                          # ★本仓库 = 主工程（单模块 :app）
│   ├── AGENTS.md                  # 项目工作约定（dsh 自动加载）
│   ├── docs/rules/AI-分工守则.md             # 模型分级与红线（轻量模型护栏）
│   ├── ARCHITECTURE.md / CODE_MAP.md / DEV_LOG.md
│   ├── TESTING.md / RELEASE.md / docs/rules/Calm-开发方案.md / docs/rules/Calm-踩坑经验.md / docs/ops/通用发布提示词.md 等
│   ├── app/src/main/java/com/example/calm/
│   │   ├── MainActivity.kt         # 唯一 Activity + 全部路由/弹层
│   │   ├── CalmApp.kt              # Application + 图片 Referer 拦截器
│   │   ├── NetworkClient.kt        # 全局 OkHttp 单例
│   │   ├── AdBlockRulesDialog.kt   # 广告规则管理弹窗
│   │   ├── browser/                # 浏览器核心（12 文件）
│   │   ├── core/                   # 主题、设置、操作日志（4 文件）
│   │   ├── downloader/             # 下载器（12 文件）
│   │   ├── files/                  # 文件管理 + PDF/压缩包（4 文件）
│   │   ├── identity/               # 多身份 Cookie 隔离（2 文件）
│   │   ├── media/                  # 播放器/小窗/后台播放（3 文件）
│   │   ├── plugins/                # 网页增强插件（12 文件）+ ai/（4 文件）
│   │   ├── reader/                 # 阅读器（含 comic/ novel/ tts/）
│   │   ├── service/                # 无障碍保活服务
│   │   ├── ui/theme/               # 模板主题（未实际使用）
│   │   └── vault/                  # 密码管理器（3 文件）
│   ├── app/src/main/assets/docxviewer/   # docx 离线渲染（jszip + docx-preview + viewer.html）
│   └── scripts/run-mumu.bat        # 构建→安装→启动→logcat 一键迭代
├── calm-scripts/                   # 油猴脚本仓库（对应 GitHub longyakss/calm-scripts）
│   ├── scripts.json                # 远程清单
│   └── scripts/*.user.js           # 脚本本体
├── ClashHelper/                    # 独立小工程
├── calm-旧版备份/                   # 旧版参考实现 + 正式签名文件（release.keystore）★只读
└── archive/                        # 历史一次性补丁脚本 ★只读
```

---

## 2. 应用启动与主路由

### 2.1 启动流程（`MainActivity.onCreate`）

```
DownloadManager.init → ThemeManager.init → GithubProxyManager.init → LogStore.init
→ VideoPlayPolicy.init → IdentityManager.load(runBlocking) → 解析外部 Intent
→ setContent { ThemeManager.AppThemeWrapper { CalmBrowserShell() } }
```

`dispatchKeyEvent` 拦截音量键，在 `ReaderShortcuts.active` 时供阅读器翻页。

### 2.2 路由变量

| 变量 | 含义 |
|---|---|
| `isHomePage: Boolean` | 页面内是「主页」还是「网页 WebView」 |
| `activeSubModule: SubModule` | 当前激活的子模块整页 |

### 2.3 SubModule 枚举（`MainActivity.kt:192`）

| 枚举 | 标题 | needsPage | 入口 |
|---|---|---|---|
| NONE | 浏览器 | – | – |
| DOWNLOADS | 下载中心 | false | 底部更多 |
| BOOKMARKS | 书签 | false | 底部更多 |
| HISTORY | 历史记录 | false | 底部更多 |
| RSS | RSS 阅读器 | false | 底部更多 |
| PASSWORD_VAULT | 密码管理器 | false | 底部更多 |
| APP_LOGS | 操作日志 | false | 底部更多 + 设置页 |
| SETTINGS | 设置 | false | 底部更多 |
| MEDIA_SNIFFER | 资源嗅探 | **true** | 网页 ⋮ 菜单（弹 Sheet） |
| WEB_DEBUG | 网页调试 | **true** | 网页 ⋮ 菜单（弹 Sheet） |
| GITHUB_ACCEL | GitHub 辅助访问 | **true** | 设置页 / 整页路由 |

规则：`needsPage=false` → 底部「更多」抽屉，整页跳转；`needsPage=true` → 网页内 ⋮ 菜单，弹出面板（GITHUB_ACCEL 例外，走整页）。

### 2.4 主路由 switch（`MainActivity.kt:803~931`，按优先级）

```
阅读器覆盖层打开 → 内容区留空 Spacer（openedNovel / openedComic / 外部打开的电子书；PDF 走 Dialog 不算）
DOWNLOADS      → DownloadCenterScreen(onOpenNovel, onOpenComic, onOpenFile)
BOOKMARKS      → BookmarkScreen
HISTORY        → HistoryScreen
PASSWORD_VAULT → PasswordVaultScreen
RSS            → RssReaderScreen
GITHUB_ACCEL   → GitHubAccelScreen
APP_LOGS       → AppLogScreen
SETTINGS       → SettingsScreen
其他非 NONE     → SubModulePlaceholder（占位）
isHomePage     → HomePageContent + 剪贴板链接提示
else           → CalmWebViewContainer(manager)
```

其上再无条件叠加覆盖层：`openedComic`（漫画阅读器）、`openedNovel`（小说阅读器）、`playingMedia`（全屏播放器）、`FloatingVideoOverlay`（小窗）、AI 面板等。

**阅读器覆盖层与浏览器的隔离**（2026-12-03）：小说/漫画阅读器是叠在内容区上面的整页层，不是独立页面。两层保证它们不干扰底下的网页——① 覆盖层打开期间内容区只放 `Spacer`，不组合浏览器页/主页（`readerOverlayOpen`）；② 阅读器根节点带 `Modifier.blockTouchPassthrough()`（`ui/TouchIsolation.kt`），没有 pointer-input 的区域（加载进度圈 / 提示文字 / 顶栏文字）不会把点击漏给同一 Box 里更靠后的兄弟节点。

**返回键优先级**（`BackHandler`）：关闭子模块 → WebView `goBack` → 关闭当前标签 → 回主页。
**底部五键栏**：返回 / 前进 / 更多（底部抽屉）/ 主页 / 标签页。

### 2.5 外部 Intent 入口

| object | 处理 |
|---|---|
| `ExternalWeb.pendingUrl` | 外部网页 → 新标签 |
| `ExternalPlay.url/isAudio` | 外部音视频 → 播放器 |
| `ExternalBook.file` | 外部电子书 → `openNovel` / `openComic` |

---

## 3. 核心数据存储

### 3.1 Room 数据库（2 个）

#### ① `calm_downloads.db` — 下载任务表（version 6）

表 `downloads`（`DownloadEntity`）：

| 列 | 类型 | 说明 |
|---|---|---|
| id | Long PK 自增 | 任务 id |
| url | String | 主下载链接（直链 / .m3u8） |
| fileName | String | 文件名 |
| localPath | String | 本地绝对路径（默认 `Download/Calm/`） |
| isM3u8 | Boolean | 是否 m3u8 任务 |
| downloadedBytes | Long | 已下载字节（m3u8 进行中=已完成切片数） |
| totalSize | Long | 总大小（m3u8 进行中=总切片数） |
| status | Int | 0 等待 / 1 下载中 / 2 暂停 / 3 失败 / 4 完成 |
| supportResume | Boolean | 服务器是否支持 Range |
| cookie | String? | 网页下载携带的 Cookie |
| priority | Int | 1=置顶 / 0=普通 |
| mirrorUrls | String | 备用镜像（换行分隔） |
| segmentState | String | 分段进度 JSON（或 YouTube 音频流元数据） |
| isYtMerge | Boolean | YouTube 双流合并任务标记 |
| httpReferer | String | 下载 Referer |

迁移：MIGRATION_3_4 / 4_5 / 5_6；**无** `fallbackToDestructiveMigration`（2026-11-29 已移除：缺迁移宁可崩溃也不清数据，后续加列必须配 Migration）。

#### ② `calm_app_log.db` — 操作日志表（version 1）

表 `app_log`（`AppLogEntity`）：`id`(Long PK)、`time`(Long)、`tag`(String)、`message`(String)。启动时清理 24h 前记录。

### 3.2 DataStore（Preferences，共 11 个）

| DataStore 名 | 键 | 内容 | 定义 |
|---|---|---|---|
| `calm_bookmarks_history` | `bookmarks_json` / `history_json` / `quick_sites_json` | 书签、历史（上限 500）、主页常用站点 | `browser/BookmarkHistoryStore.kt` |
| `calm_identities` | `identities_json` / `active_id` | 身份列表、当前激活身份 | `identity/IdentityManager.kt` |
| `calm_identity_cookies` | `cookie_pool_<identityId>` | 每个身份的 Cookie 池 | `identity/IdentityManager.kt` |
| `calm_userscripts` | `scripts_json` | 油猴脚本列表 | `plugins/UserscriptManager.kt` |
| `calm_adblock` | `enabled` / `custom_rules` / `subscribed_domains` / `subscribed_sources` | 广告屏蔽 | `plugins/AdBlockManager.kt` |
| `calm_rss_feeds` | `feeds_json` | RSS 源列表 | `plugins/RssReaderScreen.kt` |
| `calm_rsshub_instance` | `instance` | RSSHub 实例地址 | `plugins/RssReaderScreen.kt` |
| `calm_ai` | `config_json` | AI 配置（baseUrl/apiKey/model/systemPrompt） | `plugins/ai/AiAssistantManager.kt` |
| `calm_bookshelf` | `books_json` | 书架条目（含进度） | `reader/BookshelfScreen.kt` |
| `calm_reader_settings` | `<scene>.<field>` | 排版配置（scene = novel/web/rss） | `reader/ReaderStyle.kt` |
| `calm_tts_source` | `network_json` | 自定义网络 TTS 配置 | `reader/NovelReaderScreen.kt` |

### 3.3 SharedPreferences（6 组）

| SP 名 | 键 | 用途 | 定义 |
|---|---|---|---|
| `calm_theme_prefs` | `darkModeMode` / `themeColor` / `eyeShieldEnabled` / `eyeShieldAlpha` | 主题与护眼遮罩 | `core/ThemeManager.kt` |
| `calm_settings_prefs` | `forceInternalPlayer` | 强制内置播放器 | `browser/VideoPlayPolicy.kt` |
| `calm_github_prefs` | `ghDirect` / `ghMirrorEnabled` / `ghMirrorTemplate` | GitHub 加速 | `plugins/GithubDirect.kt` |
| `calm_yt_resolver` | `visitorData` | YouTube 访客令牌缓存 | `downloader/YouTubeResolver.kt` |
| `calm_tts_settings` | `source`(JSON) | TTS 朗读源 | `reader/tts/CalmTtsManager.kt` |
| `calm_vault_prefs` | `master_salt` / `master_hash` / `biometric` | 密码库校验与生物识别 | `vault/PasswordVaultRepository.kt` |

### 3.4 文件系统

- `context.filesDir/calm_vault.enc`：密码条目（AndroidKeyStore AES-256-GCM 加密）；导出 `.calmbackup`。
- `Download/<类型子目录>/`：下载文件；`Download/Calm/` 默认下载目录。
- `cacheDir/comic_pages/`：漫画 ZIP 内条目按需解出。
- 内存：`CalmDownloadWorker` 的 `speedMap / liveProgress / liveStatus`（ConcurrentHashMap，避开 Room 流延迟）。

---

## 4. 后台任务与服务

| 类型 | 名称 | 位置 | 说明 |
|---|---|---|---|
| WorkManager Worker | `CalmDownloadWorker` | `downloader/CalmDownloadWorker.kt` | 唯一下载 Worker；前台通知；Range 续传 / m3u8 / 镜像 / 分段；全局 `Semaphore(3)` 限 3 路并发；暂停靠 `IOException("PAUSE_REQUESTED")` |
| Worker 派发 | `enqueueUniqueWork("calm_download_$id", KEEP)` | `downloader/DownloadManager.kt` | 网络约束 CONNECTED + 指数退避 10s + tag `calm_download`；无 PeriodicWork |
| 前台服务 | `CalmPlaybackService : MediaSessionService` | `media/CalmPlaybackService.kt` | 通知栏控播、熄屏听音；`foregroundServiceType="mediaPlayback"` |
| 前台服务（隐式） | `SystemForegroundService` | Manifest 合并 | `dataSync`，支撑下载 Worker 通知 |
| 无障碍服务 | `CalmKeepAliveService` | `service/CalmKeepAliveService.kt` | 空实现，纯保活 |
| 本地代理线程 | `GithubProxyServer` | `plugins/GithubDirect.kt` | 回环 HTTP CONNECT 代理，接管 WebView `ProxyController` |

Manifest 权限：INTERNET、ACCESS_NETWORK_STATE、CAMERA、MANAGE_EXTERNAL_STORAGE、FOREGROUND_SERVICE(_DATA_SYNC/_MEDIA_PLAYBACK)、WAKE_LOCK、POST_NOTIFICATIONS、REQUEST_IGNORE_BATTERY_OPTIMIZATIONS。

---

## 5. 网络层

**唯一单例**：`NetworkClient.okHttpClient`（`by lazy`）

```kotlin
OkHttpClient.Builder()
    .connectTimeout(60s).readTimeout(60s).writeTimeout(60s)
    .retryOnConnectionFailure(true)
    .dns(GithubDns())                      // GitHub 优选 IP
    .addInterceptor(GithubMirrorInterceptor())   // GitHub URL → 镜像前缀
    .addInterceptor(ImageRefererInterceptor)     // 图床防盗链 Referer
    .build()
```

- **WebView 流量不走 OkHttp**：GitHub 直连时由 `GithubProxyServer`（本地 CONNECT 隧道）经 `androidx.webkit.ProxyController` 全局接管。
- **Coil**：`CalmApp.onCreate` 替换全局 ImageLoader，挂同一 Referer 拦截器，关闭 crossfade。
- **使用者**：下载 Worker、M3u8、YouTube/B站解析、Metalink、链接扫描、嗅探、`CalmBridge.fetch*`、RSS、批量抓图、AI（SSE）、网络 TTS、Media3 `OkHttpDataSource`。
- **Cleartext**：`usesCleartextTraffic="true"`。

### CalmBridge（注入给用户脚本的 JS 接口）

| 方法 | 作用 |
|---|---|
| `saveFileAsync(cbId, name, mime, base64)` | 保存到 `Download/文档`（有全盘权限时）；回调 `window.__calmBridgeCb(id, "ok")` |
| `fetchHtmlAsync(cbId, url, referer)` | 原生 GET 抓网页（带 WebView Cookie + 手机 UA），绕开反爬/CORS |
| `fetchBinaryAsync(cbId, url, referer)` | 原生 GET 抓二进制（图片带 Referer 防盗链） |
| `toast(msg)` | 系统 Toast |
| 同步版 `saveFile/fetchHtml/fetchBinary` | **会阻塞页面 JS，脚本请用 Async 版** |
| `onTextSelected / onLinkCaptured / onVideoClicked / onInputLongPressed` | app 自身钩子 |

---

## 6. 已有功能全清单

### 6.1 浏览器

| 功能 | 说明 |
|---|---|
| 多标签 | 每标签独立 WebView 实例，切换不丢状态；卡片式切换面板 |
| 书签 | 文件夹分组、编辑、星标快速添加 |
| 历史记录 | 上限 500 条；无痕身份不记录 |
| 多身份 Profile | Cookie 独立隔离（备份/清空/恢复）、无痕身份、自定义 UA |
| UA 切换 | 桌面/手机（默认 UA 已剥离 `; wv` 与 `Version/4.0`，兼容识别 WebView 就降级的站点） |
| 广告屏蔽 | 内置黑名单 + 自定义关键字 + 远程规则订阅（域名后缀匹配），在 `shouldInterceptRequest` 拦截 |
| 资源嗅探 | 视频/音频/图片/文档/链接五分类；深度探测；图片尺寸与大小预览 |
| 下载候选扫描 | 页面加载后自动扫描下载链接，HEAD 探测分类；点击直链拦截捕获 |
| 油猴脚本 | 粘贴/`.user.js` 导入、启停删除；`@name/@match/@run-at` 解析；**稳定 id，重复导入=覆盖** |
| 阅读模式 | 提取网页正文 → 复用阅读器排版；可内嵌 AI 总结 |
| 漫画模式 | 扫描网页图片 → 条漫连续阅读；双指缩放 1–5x、双击放大、放大后拖动（带边界） |
| 双语离线翻译 | ML Kit 离线，注入 JS 替换文本，可还原 |
| 批量抓图打包 | 扫描图片 → 勾选 → 并发下载 → 打 ZIP |
| 划词浮条 | 选中文字 → 翻译 / AI 解释 |
| 视频小窗 | 网页视频转内置小窗（ExoPlayer；YouTube 用 embed）；音频保留全屏 |
| 网页调试 | 源码查看 + Console 日志 + 执行 JS + 复制 Cookie |
| 链接清洗 | 去除 utm_/spm/fbclid/gclid 等追踪参数 |
| 外部跳转确认 | 非 http(s) scheme 二次确认 |
| ~~二维码~~ | **已移除**（2026-11-29，用不上，同时去掉 zxing + CameraX 依赖与 CAMERA 权限） |
| GitHub 加速 | 本地 CONNECT 代理 + 优选 IP DNS / 镜像前缀改写 |

### 6.2 下载器

| 功能 | 说明 |
|---|---|
| 直链下载 | Range 断点续传、指数退避重试、HEAD 预探测 |
| 多连接分段（仿 aria2） | ≥8MB 且支持 Range 时分段并发下载 |
| m3u8 | 主列表选择、AES-128 解密、4 并发切片、断点、合并 |
| Metalink | 多镜像解析 |
| YouTube | VISIONOS innertube 解析，视频+音频双流下载后 mp4parser 合并 |
| B 站 | view API + playurl，单文件 mp4 |
| 队列管理 | 3 路并发闸、置顶优先级、暂停/继续/删除、批量操作 |
| 通知 | 前台通知进度、完成通知 |
| 保活提示 | 电池优化/自启动/无障碍状态检查 |

### 6.3 文件管理

| 功能 | 说明 |
|---|---|
| 分类首页 | 全部文件/视频/音频/图片/文档/压缩包/电子书聚合 |
| 目录浏览 | 面包屑、排序、搜索 |
| 多选批量 | 全选、复制、移动、删除、压缩 ZIP |
| 长按菜单 | **打开方式**（含以漫画模式打开）/复制/移动/重命名/多选/删除/压缩/属性/分享 |
| 属性 | 名称、位置、类型、大小（目录递归）、文件数、修改时间 |
| 分享 | FileProvider 系统分享 |
| 压缩包免解压预览 | zip/cbz/jar/epub：列条目、图片左右滑动、文本预览、一键解压 |
| 智能分发 | PDF→内置查看器；电子书→阅读器；音视频→播放器；图片→左右滑动预览 |
| 文件打开默认不入书架 | 文件管理打开的文件只做临时阅读 |

### 6.4 阅读器

| 功能 | 说明 |
|---|---|
| 小说格式 | TXT（编码探测 + 字节偏移流式索引）、EPUB、UMD（双方言）、JAR、MOBI/AZW3（大端 + KF8）、DOCX/PPTX |
| Office 文档渲染 | **WebView + docx-preview**，忠实还原标题层级/真表格/列表/图片/加粗（离线打包） |
| 阅读排版 | 5 种皮肤、字号、行距、段距、页边距、首行缩进、**自定义字体导入**（ttf/otf），按场景保存 |
| TTS 听书 | 系统引擎 / 自定义网络 API / 网络音频流三种源；句子切分、预加载、睡眠定时、段落高亮跟随、章末连播 |
| 章节进度 | 书架记录书名/章节/位置，打开续读 |
| 漫画阅读 | 本地图片/ZIP 条目/PDF 页；条漫与分页两种模式；双指缩放、双击、左右反转 |
| PDF 阅读 | PdfRenderer 双倍分辨率渲染，HorizontalPager 翻页，整页 Fit 适配（横屏完整可见），双击放大 |
| 音量键翻页 | `ReaderShortcuts` 信号总线 |

### 6.5 RSS

订阅源管理、RSSHub 实例可配（公共实例自动回退）、URL 智能订阅向导（路由匹配 + 参数提取）、RSS 2.0/Atom 解析、复用阅读器排版、原文跳浏览器。

### 6.6 AI 助手

OpenAI 兼容接口（Ollama 同此路径）：配置 baseUrl/apiKey/model/系统提示词、`/models` 拉取模型列表、SSE 流式对话、网页阅读模式总结、划词解释。

### 6.7 其他

| 功能 | 说明 |
|---|---|
| 密码管理器 | AndroidKeyStore AES-256-GCM + PBKDF2(65536)；主密码 + 生物识别解锁；导出/导入 `.calmbackup`；按域名匹配 |
| 自动填充 | 长按输入框 → 匹配密码库 → 验证后注入 |
| 主题 | 8 套主题色、深色模式（跟随系统/亮/暗）、防蓝光护眼遮罩 |
| 操作日志 | Room 记录，保留 24h，设置页可查看 |
| **崩溃上报** | `CrashReporter` 全局捕获未处理异常 → 写 `filesDir/crashes/`（堆栈+设备+版本）+ LogStore；日志页可一键复制完整报告 |
| **防御性设计** | 三条硬规则（失败可见 / 降级路径 / 重试上限）强制，落地在各模块（下载 Worker 镜像轮换 / ScriptMarket 三级镜像 / RSS 实例容错）；Office 阅读器渲染 15 秒超时给「重试/返回」 |
| **免责声明** | 设置页「关于」+ 脚本市场（`core/Disclaimer.kt` 统一文案） |
| 外部打开 | `用 Calm 打开` 网页/音视频/电子书 |
| 油猴脚本分发 | `calm-scripts` 仓库（GitHub Pages + jsDelivr），含清单 `scripts.json`；**app 侧尚未接入远程清单拉取** |

### 6.8 随 app 分发的用户脚本

| 脚本 | 作用 | 位置 |
|---|---|---|
| `小说/漫画下载`（linovelib-downloader.user.js） | 轻小说文库（linovelib/bilinovel）整本打包 EPUB（含插图）/TXT，存 `Download/文档` | `calm-scripts/scripts/` |

---

## 7. 架构约束与已知问题

**约束（改代码时注意）**
1. 无 Navigation 图，新增页面 = 新增 `SubModule` + `when` 分支；`navigation-compose` 虽在依赖中但未使用。
2. 主题实际由 `core/ThemeManager.AppThemeWrapper` 接管，`ui/theme/CalmTheme()` 是模板残留，不要照它改样式。
3. WebView 创建时 `userScripts` 必须传 getter（`{ userScripts }`），传快照会导致导入脚本不生效。
4. 用户脚本注入用 `evaluateJavascript`，**不要用** `loadUrl("javascript:")`（`%`/`#` 会被截断）。
5. 编译坑先查 `docs/rules/Calm-开发方案.md` 与 `docs/rules/Calm-踩坑经验.md`。
6. **叠在内容区上面的整页覆盖层，根节点必须带 pointer-input**：统一用 `Modifier.blockTouchPassthrough()`（`ui/TouchIsolation.kt`）。Compose 命中测试会跳过没有 pointer-input 的布局，覆盖层里只有进度圈 / 文字的区域会被点击穿透到同一 Box 后面的兄弟节点（2026-12-03「加载中点屏幕触发浏览器打开网页」即此因）。
7. **订阅「按 Context 创建的 Flow」必须用 `rememberFlow`**（`core/RememberFlow.kt`）：`rememberFlow(context, 其他入参) { Store.xxxFlow(it) }.collectAsStateWithLifecycle(初值)`。`Store.xxxFlow(context)` 每次调用返回新对象，直接 `.collectAsState` 等于每次重组都取消并重订阅，重订阅窗口里落地的写入会丢通知、界面停在旧值（2026-12-08 实测：书架删除条目约 1/3 概率不消失）。给流加调试运算符也要放在 `rememberFlow { }` 里面。
8. **网页翻译的采集端与注入端是同一批节点**：`translate_collect.js` 给每个段落打 `data-calm-tid=<序号>`，`buildInjectJs()` 按标记找节点。改其中一端必须同步看另一端——凡是「A 处收集、B 处按顺序消费」，顺序就是隐式契约，靠标记对齐而不是两边各数一遍。另外合并分批的分隔符 `%%` 会被离线模型改写（吃掉换行等），每批必须先 `BatchText.aligned()` 校验段数，不一致逐段兜底。
9. **打开书一律走 `openNovel` / `openComic`**（内部 `openBookOnShelf` → `BookshelfStore.touchBook`）：已在书架上的书续它的进度，文件改名/移动时条目路径原地更新。不要在别处直接 `addBook`——它是「删旧加新」，会清掉进度。从文件管理打开是临时阅读：不新增条目，但书已在架上时进度照常续并回写。

**已知问题 / 待清理**
5. 压缩包支持仅 zip 系（zip/cbz/jar/epub）与 PDF 页，**不支持 rar/7z 免解压**（即功能清单 #2）。
6. **PDF 清晰度低于 WPS**（2026-12-01 用户实测）：Calm 用 `PdfRenderer` 以 **2x 固定倍率**渲染 + JPEG 90 存盘，低倍率下文字发糊；WPS 按屏幕 DPI 与缩放级别动态渲染（分辨率随缩放提升、用 LCD 子像素渲染）。候选改进：按 `displayMetrics.density` 计算倍率（通常需 2.5~3.5x）、改 `RENDER_MODE_FOR_PRINT`/`LCD`、提高 JPEG 质量或改 PNG、缩放时按当前倍率重渲。涉及 `files/PdfViewerScreen.kt:renderPdfPageToCacheFile` 与 `reader/comic/ComicReaderScreen.kt:renderPdfPageToCache`（**两处需同步改**）。
7. **EPUB 单章仍无法完整查看** ✅ 已修复（2026-12-02）：`EpubReaderScreen` 原先按 spine 单文件加载，一章拆多个 xhtml 时只见片段。现改为按 NCX/nav 目录条目聚合：一个目录条目 = 一章，其 href 到下一个目录条目之间的全部文件合并渲染（`BookParser.extractEpubForWebView` 返回 `EpubViewChapter(title, files)`），章节数/标题/序号与纯文本模式一致；顺带修了嵌套 navPoint 解析（父节点吞第一个子节点，曾丢 8 条目录）。
8. **UA 净化漏删末尾 `wv` 标记**（2026-12-02 发现）：`identity/IdentityManager.kt:sanitizedDefaultUa` 只做 `.replace("; wv", "")`，但 Android 10+ 主流 WebView UA 形态是 `... Safari/537.36 wv`（**空格**分隔，非分号），导致 `wv` 标记在相当一部分设备上**未被剥离**——而该功能的用途正是避免站点识别 WebView 后降级（踩坑经验 #2 记录轻小说文库正文只显示 104 字符即此因）。✅ 已修复（2026-12-02，`IdentityManager.sanitizeUa` 同时处理 `" wv"` 与 `"; wv"`；本条状态 2026-12-08 补正）。
9. **阅读器加载中点击穿透到浏览器** ✅ 已修复（2026-12-03）：阅读器是叠在浏览器内容区上面的覆盖层，`openNovel` 把子模块置回 `NONE` 后底下重新组合出网页 WebView；加载态的阅读器内容区只有一圈进度指示器、没有 pointer-input，Compose 命中测试直接跳过它，点击落到网页上（表现为「加载中点屏幕，浏览器打开网页」）。修法：`Modifier.blockTouchPassthrough()` 挂到四个阅读器根节点 + 覆盖层打开期间内容区留空（见 #2.4、#7 约束 6）。正文渲染完成后原本没漏，只是因为 `SelectionContainer` 自带的 pointerInput 碰巧盖住了。
10. **视频下载落盘目录** ✅ 已统一为 `Download/Videos/`（2026-12-08，用户确认）：分类目录名统一收进 `FileTypes.downloadFolderFor()`，视频一律走 `FileTypes.DOWNLOAD_DIR_VIDEO`（全英，避免汉字系统上出现 `/Download/视频/` 与 `/Download/Videos/` 并存）。旧的 `Download/视频/` 不再写入，历史文件留在原处不动；设备实测新下载落在 `Download/Videos/`。
11. **YouTube 下载文件名截断不对劲** ✅ 已修复（2026-12-08）：`FileTypes.sanitizeName` 原用 `take(n)` 按 UTF-16 单元硬切、无视括号，`…(Official Video) (4K Remaster)` 被切成 `…(O`。现改为 `truncateSafely`：按码点截断（不会切坏 emoji）、先回退到词边界、再丢弃未配对括号之后的部分。实测旧 `…_(O_144p.mp4` → 新 `…_144p.mp4`。
12. **`WebDebugBridge` receiver 泄漏**（2026-12-08 实测）：Activity 重建时系统报 `IntentReceiverLeaked`，`core/WebDebugBridge.kt:44` 注册后未注销。仅 debug 构建启用，release 不受影响。
13. **网页翻译会翻到页面自身的 UI 文字**（如维基的「Article / Talk」页签，它们不在 `nav/header` 里）。可接受，暂不处理。

> 已清理（2026-11-29）：#2 `rewriteUrl` 改按 host 匹配 `github.com` + 全部 `*.githubusercontent.com` 子域；#3 移除 `fallbackToDestructiveMigration`（缺迁移宁可崩溃也不清数据，后续加列必须配 Migration）；#4 RSS 注释改准；#7 删除 `parseDocx`/`extractDocxBlocks`/`assembleDocxChapters` 死代码及 `UnifiedTextReaderView` 的 `{{tbl:}}` 渲染分支与 `ReaderTable`（Office 文档全走 OfficeDocumentReader）。#6/#8 已被 pptx-renderer 与 ScriptMarket 覆盖，不再列为问题。

---

## 8. 功能规划（已确认）

> 由用户确认立项的路线图。**未确认的需求不写入本节。**

### 8.1 执行顺序

用户指定顺序：**18 → 1 → 3 → 17**，其余按需穿插。

### 8.2 清单

| # | 功能 | 目标 | 涉及改动 |
|---|---|---|---|
| 18 | **UI 自动化脚本** ✅已完成 | 把现有手动 adb 流程固化成可复用脚本，每次改完跑一遍回归 | `calm/scripts/adb-ui.sh`（UI 原语）+ `calm/scripts/ui-regress.sh`（16 项断言）；`--unit` / `--build` / `--all` |
| 1 | **pptx 渲染** ✅已完成 | 修复 pptx 打开即失败 | `assets/docxviewer/pptx-renderer.js`（JSZip 解 OOXML → 文本框/表格/图片），`OfficeDocumentReader` 按扩展名分流 |
| 3 | **calm-scripts 远程脚本市场** ✅已完成 | app 内浏览/一键安装/检测更新脚本 | `plugins/ScriptMarket.kt`（三级镜像 + sha256 校验 + 版本记录）、`plugins/ScriptMarketDialog.kt`；入口在油猴面板「市场」 |
| 2 | **rar/7z 免解压** ✅已完成 | junrar(RAR4)+commons-compress(7z) 接入 `ArchiveHelper` 统一 API;RAR5/加密包不支持(可见空态) | `files/ArchiveHelper.kt` |
| 4 | **阅读进度云同步/备份** ✅已完成 | WebDAV:上传/拉取合并 书架+书签/划线+阅读排版;下拉合并进度更新优先 | `reader/CloudSync.kt`;入口:书架「更多」→进度云同步 |
| 5 | **整页截图** ✅已完成 | ⋮ 菜单「整页截图」:软件渲染整页画成 PNG(上限 20000px),存 Download/离线保存 | `MainActivity.captureFullPage` |
| 6 | **脚本菜单 API** ✅已完成 | `GM_registerMenuCommand` shim 自动注入;`CalmBridge.registerMenuCommand`;⋮ 菜单动态「脚本·xxx」条目点击触发回调 | `CalmWebViewContainer`、`BrowserTab.scriptMenuCommands`、`MainActivity` |
| 7 | **同步桥异步化收尾** ✅已完成 | fetchBinary/fetchHtml 同步版标记 @Deprecated + 一次性日志;Async 版为标准;saveFile 同步版保留为 Async 内部实现 | `CalmWebViewContainer` |
| 8 | **网页视频倍速 / 投屏** ✅已完成 | 倍速(面板+长按2x);DLNA 投屏(SSDP 发现+AVTransport 推送);**Cast(Google) 未做**,DLNA 已覆盖国内电视/盒子场景 | `media/DlnaCaster.kt`、`CalmVideoPlayerScreen` |
| 9 | **网页保存离线** ✅已完成(MHTML) | ⋮ 菜单「保存离线(MHTML)":saveWebArchive 全资源归档;重新打开即看 | `MainActivity.savePageOffline` |
| 10 | **密码自动填充增强** ✅已完成 | 密码表单自动探测(加载后+focusin);`matchEntries` 命中才触发既有授权链路;autofillPrompting 防重 | `CalmWebViewContainer`、`BrowserTab` |
| 11 | **EPUB 内嵌 CSS / 字体尊重** ✅已完成 | EpubReaderScreen(新):WebView 渲染 spine 章节,相对 CSS/字体/图片从解包目录加载;NovelReaderScreen 顶栏「原版/纯文本」双模式切换 | `reader/EpubReaderScreen.kt`、`BookParser.extractEpubForWebView` |
| 12 | **阅读进度/书签/划线** ✅已完成 | 段内进度 Slider、书签(底栏按钮+长按段落浮条)、划线段落高亮、书签列表弹窗(跳转/删除);`ReaderMarks` 每书 DataStore | `reader/ReaderMarks.kt`、`UnifiedTextReaderView`、`NovelReaderScreen` |
| 13 | **目录可点击跳转** ✅已完成 | 章节条目本就可点击跳章;补 NCX/nav 目录标题解析(替代「章节N」)+ 目录打开定位到当前章 | `BookParser.parseEpubToc`、`NovelReaderScreen` TOC 弹层 |
| 14 | **跨格式统一书架** ✅已完成 | 三 Tab 小说/漫画/文档;PDF 归文档类(页码进度统一存 lastPosition);存量 comic 型 PDF 仍可用 | `BookshelfScreen` |
| 16 | **下载限速** ✅已完成(全局限速) | 全局令牌桶,三个读循环插桩;下载中心顶栏限速按钮(不限/128KB/s~4MB/s);单任务限速未做 | `downloader/DownloadSpeedLimit.kt`、`CalmDownloadWorker` |

### 8.2.1 数据备份与恢复（2026-12-02 立项，待实施）

> 用户确认的完整需求。实现前先过 #8.5 防御性设计三条硬规则；UI 遵循「无感」原则——平时不打扰、操作简单。

**① 常规数据导出**（书签 / 历史 / 设置 / 阅读进度；**不含下载记录**）

- 导出时弹勾选面板，带「全选」按钮，可自由勾选导出哪些数据
- 「设置」默认只含通用设置（主题 / 阅读排版 / 强制内置播放器 / GitHub 加速 / TTS）；面板里另给两个**可选**勾选（默认关，**待实施**）：AI 配置（含 apiKey）、多身份 Cookie
- 格式：
  - **JSON**：全量备份 + 一键恢复（必备）
  - **HTML**：仅书签，兼容 Chrome/Edge/Firefox 导入（跨浏览器搬迁）
  - **CSV**：书签 / 历史，Excel 可打开查看；设置 / 阅读进度仅 JSON
- 导出位置：`Download/Documents/`（下载分类文件夹已英文化，见下）

**② 密码库**（单独导出，不与常规数据混合）

- 格式：**JSON** + **CSV**（明文，兼容 Bitwarden/1Password/KeePass，导出前弹风险提示）+ **`.calmbackup`**（现有 AES-256-GCM 加密）

**③ 本地导入**：从备份 JSON 恢复，**合并策略**（书签去重追加、历史按时间合并、重复跳过），不清空本地。

**④ 网盘同步（WebDAV）**

- 默认支持坚果云，填账号信息即用
- 默认手动触发；可选自动：每 1 天 / 3 天 / 1 周 / 15 天 / 1 个月

**⑤ 无感原则**：手动备份只出现一次面板；自动同步后台静默，成功/失败用通知栏轻提示，不弹窗打断。

**⑥ 配套：下载分类文件夹英文化**（2026-12-02）：下载器按扩展名落盘的子目录由中文改为英文
`视频→Videos / 音频→Music / 图片→Pictures / 文档→Documents / 压缩包→Archives / 安装包→Apps / 其他→Others`；
仅改物理目录名，下载中心/文件管理的**中文显示标签不变**；存量中文目录不自动迁移。

### 8.2.2 阅读增强：阅读器改进 + 净化替换 + 网页书源（2026-12-02 立项，待实施）

> 三条线：① 阅读器体验改进（先做）→ ② 净化替换 → ③ 网页书源。阅读器是「内容无关」的（只吃章节→段落），②③ 复用同一渲染层与净化管道，与①基本正交；唯一耦合点是「进度标识」——从「文件路径」改为「书标识（路径或网址）」，兼容书源。

**① 阅读器体验改进（先做）**
- 翻页式分页（对齐起点/番茄：StaticLayout 分页 + 翻页动画 + 页码进度）——大改、产品决策，**待定**
- 性能：`UnifiedTextReaderView` 每段一个 `SelectionContainer` → 整列共享选择上下文
- 长段落：超长段预切分（避免单个超大 Text 滑动/划词卡顿）
- 进度精确化：段序号 → 字符偏移（跨章精确定位；标识改「书标识」兼容书源）
- EPUB「原版排版」单章拆多文件看不全 ✅ 已修复（2026-12-02，按目录条目聚合，见 #7 已知问题 #7）

**② 净化替换（正则规则，阶段 1）**
- 规则：`ReplaceRule{ name, pattern, replacement(空=删除), enabled, scope }`；scope = 全局 + 每本书叠加；DataStore 持久化
- **兼容导入开源阅读（Legado）规则 JSON**
- 显示净化：解析→渲染之间套规则，内存替换**不动文件**
- 实际修改：**默认另存** TXT（`书名_净化.txt`），可勾选覆盖；EPUB 另存列入计划；其他格式不考虑

**③ 网页书源（阶段 2，后续大工程）**
- 书架粘贴目录页网址 → 启发式识别书名/作者/封面/目录 → 建「在线书」
- 点章节 → fetch 章节页 → 提取正文 → 套净化规则 → 显示（复用 `UnifiedTextReaderView`）
- 追更：打开/下拉刷新 → 重新 fetch 目录 → diff 标记新章节
- 抓取规则分级：先通用启发式，后每站点规则（类似开源阅读书源）
- 复用 `NetworkClient`（UA/Cookie/Referer/超时）+ `BookParser` 编码探测；合规沿用免责声明

**依赖**：②是③的前置；①与②③正交。

### 8.2.3 翻页式分页技术方案（用户倾向做，待动工）

> 目标：把小说阅读从「滚动式」升级为「翻页式」（对齐起点/番茄/微信读书）。渲染核心重写，工期最大，需重测。

**核心原理**：用文字测量（`StaticLayout` 或 Compose `TextMeasurer`）算出一屏能容纳多少字，把整章切成固定「页」，左右翻页（带动画），进度=页码。

**关键决策**
- 分页引擎：推荐 Compose `TextMeasurer` + `TextLayoutResult`（与 `UnifiedTextReaderView` 技术栈一致，避免 View/Compose 混用）
- 分页输出：`List<Page>`，每页=字符偏移区间 `[startOffset, endOffset)`（只存偏移不存全文，内存友好）
- 分页时机：章节加载时后台线程分页 + 缓存；字号/行距/边距变化重分页；超大章节增量分页
- 翻页交互：`HorizontalPager` 承载页，左右滑动；可选点击左右 1/3 翻页；动画样式（覆盖/平移/仿真）后续加
- 页码进度：顶栏「第 X/Y 页」+ 进度条 + 百分比；底层存**字符偏移**（换字号仍能定位）

**与现有功能兼容（最难）**
- TTS 高亮：段落级 → 映射「页→页内位置」，读到页尾自动翻页
- 书签/划线：段落级 → 「页 + 页内偏移」
- 图片 `{{img:}}`：独占一页
- 长按划词：页内选择（跨页暂不支持）

**实施步骤**：① 分页引擎 + 单测 → ② HorizontalPager 渲染 + 翻页 → ③ 页码进度 + 跳转 + 字符偏移持久化 → ④ TTS/书签/图片兼容 → ⑤ 设置变化重分页 + 动画

**风险**：Compose TextMeasurer 大章节分页性能；TTS 跨页高亮复杂度；滚动式与翻页式并存（建议网页/RSS 保留滚动式）

### 8.3 后续改进计划（2026-11-29 用户确认，暂不动手）

| 项 | 说明 | 备注 |
|---|---|---|
| **视频 H265/HEVC** | ✅ **方案 C 已实施**（2026-11-29）：设备编码能力探测 + 片源编码识别 + 错误分类 + 可读提示 + 自动降画质重试 + 结构化日志。**仍无软解**：设备不支持时只能提示用户切画质/换播放器。 | 软解方案见 #8.3.1；是否上线取决于日志统计的失败占比 |
| **防御性设计（持续要求）** | 凡是「解析外部文件 / 抓外部网页 / 加载外部媒体」的入口，都必须具备：① 失败可见（用户能看到原因）② 降级路径 ③ 重试上限。**新增任何功能都要先过这一关**，详见 8.6。 | `SafeIO.kt` 已于 2026-12-01 删除，规则落地在各模块（见 #8.5.2） |
| **包体积优化** | ✅ 图标子集化已完成（2026-11-29）：移除 material-icons-extended，换 core + 本地 `ui/icons/CalmIcons.kt`（58 个官方 path 数据，生成脚本抓取），**release APK 85MB → 76.9MB**。剩余大头：ML Kit ~30MB（必须保留）、Media3 ~10MB | **⚠️ 2026-12-06 用户决定：体积优化降为最低优先级**，R8 / shrinkResources / 图标清理 / abi-split 全部暂停；仅当软解 FFmpeg 让包体超 ~120MB 时被动重评。见 `docs/planning/Calm-后续规划-2026-12-06.md #四` |
| **material-icons-extended 图标** | 尚未决定是清理还是保留。清理收益 5-8MB，代价是每个新图标要单独引入 | 暂缓，等功能稳定后再定 |
| **单元测试扩充** | 现有 8 JVM + 5 设备用例，仅覆盖 `BookParser`。未覆盖的高风险区：`CalmDownloadWorker` 断点续传、`M3u8Downloader` 解密合并、`ArchiveHelper` 解压、`AiAssistantManager` SSE 流 | 建议只在「出过 bug 的地方」补回归测试，不追求覆盖率 |
| **UI 精修** | 主题 token 统一、清除散落硬编码色 | 等功能完善后再做 |
| **功能闭环**（见 8.4） | 各模块目前是并列孤岛，需打通链路 | |

### 8.3.1 H265 软解方案对比（调研于 2026-11-29，未实施）

| 方案 | 能播 H265 | 包体增量 | 工作量 | 许可 | 需升 media3 | 评价 |
|---|---|---|---|---|---|---|
| **A. NextLib**（FFmpeg 软解） | ✅ | ⚠️ +25~40MB | 1 天 | ⚠️ GPL-3.0 | ⚠️ 需升到 1.7+ | 最省事、支持最全（H264/HEVC/VP8/VP9/AV1 + 音频 + 字幕），但 GPL 对闭源分发有风险 |
| **B. 自建 HEVC 软解**（libhevc / ffmpegkit-maintained 精简编译） | ✅ | ✅ +5~8MB | 1~2 周 | ✅ Apache-2.0 | 否 | 包体可控、许可干净，需 NDK 编译 + Media3 Decoder 封装 |
| **C. 探测 + 提示** | ❌ | ✅ 0 | 半天 | ✅ 无 | 否 | **已实施**，解决「不知道为什么黑屏」 |
| **D. 外部播放器** | ✅（依赖外部App） | ✅ 0 | 几小时 | ✅ 无 | 否 | 已作为 C 的兜底出口内置 |

**注意**：`com.arthenica:ffmpeg-kit-*` 已于 **2025-01-06 停止维护、2025-04-01 从 Maven Central 撤包**，不要直接依赖。替代：`dev.ffmpegkit-maintained`（groupId 替换，API 兼容）或 `io.github.maitrungduc1410`（LGPL）。

**决策依据**：`CalmPlaybackService` 当前 media3 **1.4.1**，而 nextlib 在 Maven Central 最早只发布到 `1.7.1-*`，无 1.4.x 版本。

**⚠️ 2026-12-06 用户决定：软解走「最保底方案」，不考虑体积（+25~40MB）**——内置 FFmpeg 全量软解，三层兜底：外部播放器（已内置）→ 实时软解（NextLib/自建 FFmpeg decoder，硬解失败自动切换）→ 转码缓存（FFmpeg 转 H.264/AAC，与 media3 零耦合）。完整方案（选型/16KB 对齐/验收样本/工作量）见 `docs/planning/Calm-后续规划-2026-12-06.md #二`。**状态：暂不做**（2026-12-06 列为后续规划）。

### 8.4 功能闭环（✅ 5 条已全部实施，2026-11-29）

| 闭环 | 实现 | 位置 |
|---|---|---|
| **下载 → 书架** ✅ | 下载中心检测已完成电子书未入架 → 顶部横幅「一键加入/忽略」 | `DownloadManagerScreen.kt` |
| **阅读 → 划词 AI** ✅ | 段落长按浮出「翻译/AI解释/复制」条；翻译失败回落 AI 翻译；Text 已包 SelectionContainer | `UnifiedTextReaderView.kt`（ReaderTextActionDialog） |
| **RSS → AI 总结** ✅ | 详情顶栏「AI总结」按钮 → `AiSummaryDialog`（过滤图片段） | `RssReaderScreen.kt` |
| **脚本下载 → 通知** ✅ | `CalmBridge.saveFile` 成功后写 `LogStore` + 插入已完成 `DownloadEntity`（url=calm-script://saveFile），下载中心「已完成」可见可点开 | `CalmWebViewContainer.kt` |
| **浏览历史 → 稍后读** ✅ | 历史条目书签按钮 → 存入书签「稍后读」分组（复用文件夹机制） | `BookmarkHistoryScreens.kt` |

### 8.5 防御性设计规范（长期约束 · 新功能必须遵守）

> 用户明确要求：**后面新增小功能时也要考虑防御性设计**。以下为强制检查项。

#### 8.5.1 三条硬规则

| 规则 | 要求 | 反例（本项目真实踩过） |
|---|---|---|
| **① 失败可见** | 失败必须给用户看得到的提示（Toast/Dialog/内联错误），禁止静默返回 null、禁止无限「加载中」 | pptx 渲染失败时页面永远停在「正在渲染…」，用户不知道发生了什么 |
| **② 降级路径** | 主路径失败要有备选：docx→纯文本、页面 fetch→原生桥、原图→缩略图、UA→无 wv 的 UA | 站点识别 WebView 返占位页时，没有任何兜底，正文直接空白 |
| **③ 重试上限** | 网络/解析重试必须有次数上限 + 退避，禁止 `while(true)` 或无限递归 | 图片抓取无并发限制、无重试上限，整本 162 张失败 |

#### 8.5.2 落地工具

> **2026-12-01 更新**：原统一工具 `core/SafeIO.kt`（attempt / userMessage / looksLikeBlockedPage）已于第 1 批 Code Review 删除——全项目零引用死代码。三条规则的落地方式是各模块自己的实现：
> - **重试上限 + 退避**：下载 Worker 镜像轮换（`CalmDownloadWorker`）、`ScriptMarket` 三级镜像回退
> - **失败可见**：各解析/网络入口的用户可读错误提示（`RssReaderScreen` 实例容错等）
> - **反爬/占位页识别**：各抓取入口内联判断
>
> 新增功能按 #8.5.3 自检清单逐条落实，**不要引用已删除的 `SafeIO.kt`**。

崩溃类问题的兜底见 `core/CrashReporter.kt`（全局捕获 → 文件 + 日志页一键导出）。

#### 8.5.3 新功能自检清单

新增任何涉及外部输入的功能，提交前逐条确认：

- [ ] **网络请求**：有超时？有重试上限？失败时用户能看到原因？
- [ ] **文件解析**：格式不符合预期时会抛可读异常，而不是白屏/崩溃？
- [ ] **第三方库调用**：库不支持的输入（如 pptx 走 docx-preview）有前置判断？
- [ ] **长耗时操作**：超过 5 秒的操作有进度或超时提示？（参考 Office 阅读器 15 秒超时）
- [ ] **降级路径**：主方案失败时有备选？（至少给用户「重试 / 返回」两个出口）
- [ ] **数据落盘**：写文件前检查权限；失败有提示，不吞异常？
- [ ] **异常边界**：对外部回调（JS 桥、WebView 回调、Worker）包 `runCatching`，避免崩溃扩散到进程？

#### 8.5.4 待补的部分

- [ ] WebView 页面加载失败（白屏）时显示内联错误 + 重试按钮
- [ ] 现有抓图/下载路径逐步补上重试上限（参考下载 Worker 镜像轮换的做法）
- [ ] 读图/读文档解码失败时给「用其他应用打开」出口

### 8.6 明确不做

| 项 | 原因 |
|---|---|
| BT / 磁力链接下载 | 用户明确排除（合规风险与工作量） |

---

## 9. 说明

功能规划见第 8 节，**只收录用户确认过的条目**；新增需求需先经用户确认再补入。

