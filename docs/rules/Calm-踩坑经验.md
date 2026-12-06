# Calm 安卓全能浏览器 — 踩坑经验总结

> 项目：Calm（Compose + Kotlin 全能浏览器/下载器/播放器/阅读器）
> 周期：2026-11-14 ~ 2026-11-22（0.2.x 功能验证阶段）
> 每条坑按「现象 → 原因 → 解法」记录。配套文档：《Calm-开发方案.md》《视频下载器踩坑经验.md》（姊妹篇，yt-dlp 桌面端经验）

---

## 一、工程与构建

### 1.1 版本铁律
- **Gradle 9.5.0 only**（9.6 会崩：AGP 8.13.2 依赖的内部 API 被移除）；腾讯镜像 + 120s 超时；JDK 17 本地（foojay 下载被墙）。三条都是一次性环境坑，但每次换机器/换目录都会再踩。

### 1.2 Compose 1.7 的包迁移
- **现象**：`import androidx.compose.ui.draw.graphicsLayer` 报 Unresolved。
- **原因**：新 Compose 把 `graphicsLayer` 稳定化后挪到 `androidx.compose.ui.graphics`。
- **解法**：import 改 `androidx.compose.ui.graphics.graphicsLayer`。升级 BOM 后这类"包搬家"会成批出现，先 grep 项目里旧 import。

### 1.3 顶层 import 遮蔽 kotlin.OptIn
- 顶层 `import androidx.annotation.OptIn` 会遮蔽 `kotlin.OptIn`，media3 的 `@OptIn(UnstableApi::class)` 全部失效。**禁顶层该 import**；media3 用 `@OptIn(UnstableApi::class)`、Material3 单独 `@kotlin.OptIn(ExperimentalMaterial3Api::class)`。

### 1.4 Kotlin 扩展函数不能全限定调用
- **现象**：`androidx.compose.ui.input.key.onPreviewKeyEvent(modifier){}` 报错。
- **原因**：Kotlin 扩展函数只能以 receiver 语法调用，不能 FQN。
- **解法**：正常 import + `Modifier.onPreviewKeyEvent {}`。**用脚本批量改代码时要格外小心这类语法**。

### 1.5 FlowRow / ExperimentalLayoutApi
- `FlowRow` 需要 `@OptIn(ExperimentalLayoutApi::class)`；放在 Composable 所在函数的 OptIn 里。

### 1.6 webkit 1.12 API 变更
- 旧版 `ProxyController.clearProxyOverride(Runnable)` → 1.12.1 变成 `clearProxyOverride(Executor, Runnable)`。第三方库小版本升级也会破坏 API，**用 javap 直接验证 jar 里的真实签名最快**。

### 1.7 mp4parser (isoparser 1.1.22) 的真实包名与方法
- 包名：`com.googlecode.mp4parser.authoring.Movie` / `.container.mp4.MovieCreator` / `.authoring.builder.DefaultMp4Builder`（不是 org.mp4parser）。
- 合并输出用 `container.writeContainer(channel)`（**不是 writeTo**）。
- **MovieCreator.build(String) 打开的文件句柄会留在 Track 里**——mp4 关闭后删不掉临时文件。解法：`merged.tracks.forEach { it.close() }`，且子流临时文件放**应用 cache 目录**（FUSE 公共存储上带句柄的文件 unlink 会失败）。
- 排查第三方 jar 真实 API 的最短路径：unzip + javap，别猜。

---

## 二、WebView / 浏览器

### 2.1 网络线程调 WebView 方法直接崩溃
- **现象**：打开任意网站即崩，`A WebView method was called on thread 'ThreadPoolForeg'`。
- **原因**：`shouldInterceptRequest`（WebView 网络线程）里调了 `view.url`。
- **解法**：**网络线程严禁调用任何 WebView 方法**；页面地址用 tab.url 状态值（onPageStarted 时已更新）。这是加嗅探 pageUrl 归属功能时引入的崩溃，教训：往 WebViewClient 回调里加代码先想线程。

### 2.2 SPA（YouTube/B站）的 tab.url 滞后
- **现象**：blob 播放时提取 videoId 拿到的是旧页面 URL。
- **原因**：m.youtube/bilibili 是软导航，`tab.url`（onPageStarted 更新）在播放瞬间还停留在上一页。
- **解法**：关键决策前 `evaluateJavascript("location.href")` 读页面**实时**地址。所有依赖"当前页面 URL"的功能（嗅探归属、解析器、小窗）都要走这条路。

### 2.3 YouTube 播放器的 media 事件不冒泡
- **现象**：document 上 capture 监听 `play` 事件在 YouTube 上收不到。
- **原因**：YouTube 播放器封装内 media 事件非 composed，不穿越封装边界。
- **解法**：**轮询替代事件**——每 2 秒 evaluateJavascript 读所有 `<video>` 的 `paused/currentTime/src`。轮询不依赖事件模型，对任何封装方式都有效。

### 2.4 iframe 页面的扫描盲区
- npmmirror 等"binary.html"用 iframe 渲染列表，主文档扫描抓不到。
- 解法：扫描 JS 用 `eachDoc`（主文档 + 同源 iframe 的 contentDocument 都遍历）。

---

## 三、YouTube / B站 解析（对抗性目标）

### 3.1 YouTube SABR：嗅探到的直链已不可下载
- **现象**：ExoPlayer 播放嗅探到的 videoplayback 报 `ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED`。
- **原因**：YouTube 网页播放已切 **SABR 私有分块协议**（URL 特征：`sabr=1&rqh=1`，无 mime/itag/clen），直链 GET 拿到的是私有格式。
- **结论**：嗅探到的 YouTube 流**只能用于识别，不能下载**。想拿文件必须走 player API 解析。

### 3.2 VISIONOS 客户端 = 当前免 PO Token 的口子
- **现象**：innertube player API 用 ANDROID/IOS/TV 客户端全部 `FAILED_PRECONDITION`（需 PO Token）。
- **解法**：复刻 yt-dlp 的 **VISIONOS** 客户端（clientName=101, clientVersion=1.02, deviceModel=RealityDevice17,1, Safari UA），POST youtubei/v1/player → 27 条 adaptive 直链、无加密、带 contentLength。
- **教训**：这类客户端口子**随时会封**，解析器要独立成类（YouTubeResolver），过期只换一个类；客户端定义直接读 yt-dlp 源码（`extractor/youtube/_base.py` 的 INNERTUBE_CLIENTS）。

### 3.3 YouTube 音视频分离（DASH）
- adaptive 流全部是**纯视频/纯音频**（avc1+mp4a 才能被 mp4parser 合并；webm/opus 不行）。下载=双流+合成，选流时：视频 mime 必须 `video/mp4`（avc1 加分），音频 `mp4a`；纯音频流弹窗会黑屏。

### 3.4 YouTube embed 在 WebView 被封
- 小窗想用官方 embed 播放器 → 报错误 153（consent Cookie 也救不了）。
- **最终方案**：小窗 WebView 直接加载 `m.youtube.com/watch?v=ID` 移动页——主页面能播它就能播，代价是小窗内要自己点一下播放键。

### 3.5 B 站反而是最容易的
- `view?bvid=` 拿 cid/标题 → `playurl?platform=html5&high_quality=1` 拿**单文件完整 mp4 直链**（免登录 720p 上限，durl 数组）。
- **CDN 强校验 Referer**：下载请求必须带 `Referer: https://m.bilibili.com/`，否则 403。下载器为此加了 Referer 列（DB v6）。

---

## 四、下载器引擎

### 4.1 allDone 标志过早置位：进度冻结的元凶
- **现象**：下载中进度条/网速冻结、完成后半天才跳状态。
- **原因**：`repeat(N) { launch { ... } }` **立即返回**，紧接着的 `allDone.set(true)` 让进度 flusher 协程只跑一轮就退出；而 `coroutineScope` 还在等分段协程——文件在偷偷写，UI 全冻结。
- **解法**：`segJobs.forEach { it.join() }` 之后再置标志。
- **教训**：`launch` 永远立即返回；「启动完」≠「执行完」，所有完成标志都要显式 join。

### 4.2 UI 状态依赖 Room 流太脆
- 高频写库（600ms）→ 失效跟踪 → 流发射 → 重组，任何一环卡顿=UI 冻结。
- **解法**：**worker 内存实时通道**（`liveProgress`/`liveStatus`/`speedMap` 三张 ConcurrentHashMap），UI 每秒重组直读内存；Room 只做持久化与重进恢复。同时 `observeAll()` 缓存单例 Flow（否则每次重组生成新 Flow 实例导致反复取消重订阅）。

### 4.3 通知调用可阻塞
- `NotificationManagerCompat.notify` 是同步 binder，系统服务挂起（模拟器出现过）会拖死 flusher。
- **解法**：所有通知走**独立 daemon 线程池** fire-and-forget + catch Throwable。

### 4.4 DNS 无超时
- `InetAddress.getByName` 会无限阻塞（模拟器 DNS 异常实测）。OkHttp 挂自定义 Dns 时包一层 5 秒 FutureTask 超时兜底。

### 4.5 下载请求三件套
- UA（浏览器标准 UA，okhttp 默认 UA 被 YouTube/CDN 拒）+ Cookie（页面登录态透传）+ Referer（B 站）。统一 `buildRequest` 收口，禁止散装拼 Request。

### 4.6 「几十 B 文件」假下载
- 服务端返回错误页（HTML）被当文件存下来。
- **解法**：响应 Content-Type 是 `text/html` 一律判失败（"链接已过期或需登录"）；失败原因写操作日志。

---

## 五、Compose / 架构

### 5.1 Dialog 关闭会取消其 rememberCoroutineScope
- **现象**：书签编辑「完成」不生效。
- **原因**：保存协程跑在编辑器的 `rememberCoroutineScope` 里，`editorTarget=null` 销毁编辑器时作用域取消，协程没执行。
- **解法**：**跨页面副作用放到外层存活作用域**；编辑器只收集输入回调。

### 5.2 DataStore 双事务竞态 = 瞬时消失
- 「删旧+加新」拆成两个 edit 且执行两遍（按钮 + onSaved 回调），中间态被 UI 收到 → 条目消失。解法：`updateBookmark` 单事务原子更新，只保存一次。

### 5.3 LazyColumn key 必须全列表唯一
- 历史记录用 URL 当 key，同 URL 两次访问直接崩溃（`Key was already used`）。复合 key（url+时间戳）。

### 5.4 高频列表刷新的资源开销
- 每条 URL 属性缓存/`remember(key)` 控制粒度；重查询（HEAD 探测）并发限 4。

---

## 六、调试与测试

### 6.1 MuMu 模拟器 = 最划算的测试基建
- `adb connect 127.0.0.1:7555`；**input tap/swipe/text、uiautomator dump 全可用**（真机禁 INJECT_EVENTS）；截图 screencap→pull→PIL 缩小可直读。
- 代理：Clash 只绑 127.0.0.1 时用 `adb reverse tcp:7897 tcp:7897` + `settings put global http_proxy 127.0.0.1:7897`，YouTube/B站全可测。
- 限制：真机级登录态没有；bilibili 唤 App 弹窗要手动取消；tuna 拒网段。

### 6.2 无界面 e2e 的姿势
- uiautomator dump → 正则找 text/bounds → input tap，循环驱动；**dump 坐标系直接当 tap 坐标用**。
- 网络类取证：run-as 拉数据库（**必须连 -wal 一起**，WAL 模式主文件是空的）/ ls 下载目录文件大小 / dumpsys notification。
- UI 驱动卡住时退回「埋点日志 + logcat」：LogStore（Room 日志，24h 保留）+ android.util.Log 临时 tag。
- adb logcat 大输出会挂起 bash，**一律 timeout 包裹 + tail**。

### 6.3 崩溃排查链
- `logcat -b crash -d` → 定位异常栈 → 修复 → 重装 → 复测。WebView 跨线程、LazyColumn key、SQLite 迁移失败三类占了大头。

---

## 七、一句话复盘

1. **往 WebView 回调里加代码，先问线程**；SPA 页面 URL 必须实时读页面。
2. **YouTube 是对抗性平台**：SABR 让嗅探直链不可下载、embed 封 WebView、innertube 要 PO Token——只有 yt-dlp 维护的客户端形态（VISIONOS）是活的，且随时会变，解析器必须独立成类。
3. **「launch 完 ≠ 执行完」**：完成标志必须显式 join；UI 不要依赖数据库流做实时反馈，worker 内存直供。
4. **子进程/子流的收尾**（关句柄、删临时文件）和主流程一样重要，FUSE 存储上句柄未关删不掉文件。
5. **模拟器 + uiautomator + 本地 http.server 测试页**是安卓 UI 功能验证最高性价比的投入；真机只留给最终验收。
6. 第三方 jar 的真实 API 用 unzip+javap 五分钟看清，比搜索/猜测快。

---

## 八、阅读器格式测试与 UMD/JAR 加密变体（2026-11-23）

### 8.1 格式支持实测结论
| 格式 | 结果 | 说明 |
|---|---|---|
| TXT | ✅ | 738KB 真实 Gutenberg 文本渲染正常 |
| EPUB | ✅ | container.xml→OPF→spine→xhtml 链路验证 |
| PDF | ✅ | PdfRenderer 查看器（VIEW intent 可从系统打开） |
| UMD/JAR | ⚠️ | 阅读器框架正常打开，**DRM 加密变体正文无法解出**（见 8.2） |

### 8.2 真实 UMD/JAR 是加密变体
- **现象**：beatless.umd 打开后正文乱码；beatless.jar（MIDlet）内嵌 .class + 加密 .dat。
- **逆向发现**（宿主 Python 对照开源 UMDReader.m 还原）：
  - 真实 UMD 帧结构与旧假设完全不同：`[0x23/0x24][2B 类型 LE][长度][数据]`；0x23=元数据（1B 长度）、0x24=大块（4B 长度，数据 = pos+9 .. pos+dataLen）。
  - beatless.umd 的块类型 0x45bf/0x331f 均为非标（DIY_GENERATED 水印）——**DRM 加密变体**，正文需 RID⊕0x95 → DES-ECB 解密（0x01 块存 RID）。
  - 开源参考：linpinger/umd2txt、yjh4866/UMDReader（完整解析不含 DRM）、算法描述见 CSDN 老博客。
- **解法**：阅读器对加密变体**明确报错**（"该 UMD 为加密变体（未知块类型 0x…）"、"该 JAR 为加密电子书"），不显示乱码。完整支持需实现 UMD DES 解密（独立任务）。
- **教训**：解析器按真实格式重写（v2）后，**必须给"解析失败"与"TXT 回退"加互斥**——加密文件走 TXT 回退会显示整页乱码。

### 8.3 阅读器测试基建
- **ACTION_VIEW intent-filter 加书籍格式**（txt/epub/umd/jar/mobi/azw3/pdf）后，`am start -a VIEW -d file://... -t mime` 即可确定性打开任意书——比驱动文件管理 UI 稳定百倍，也是真实用户功能。
- MuMu 上 `adb push` 中文文件名必须 `MSYS_NO_PATHCONV=1` + Windows 风格本地路径。
- git-bash heredoc 写 python 会把 `\0` 变成真实 NUL 写进源文件——含字节字面量的脚本用 Write 工具落盘。
