# Calm 重构执行计划

> **依据**：`C:\Users\LY\WorkBuddy\2026-12-04-22-22-16\Calm-深度CodeReview与重构方案.md`（下称「评审文档」）
> **核对**：2026-12-04 23:00（周四夜间，DeepSeek 空闲时段）
> **基线（2026-12-05 当时快照，此后已增长）**：`main` @ `d98e8f9`，91 个 Kotlin 文件 / 24,516 行；工作区仅 `scripts/` 下 3 个无关改动
> **本计划定位**：先核对事实、再定批次；每批独立可回滚、独立跑测试、独立提交

---

## 一、总体结论

评审文档的**主线判断成立**：项目里已有一批好抽象（`JsonListStore` / `Formatters` / `Assets` / `ThreadSafeDate`），但迁移只做了一部分，剩下的继续手写旧样板，且已经漂移出真实 Bug（`.mpd` 判定不一致、`imageMeta` 判据错误等）。

同样成立的是三条 P0：`runBlocking` 阻塞主线程、`FloatingVideoWindow` 双释放、`adBlockedCount` 跨线程写 Compose 状态。

**但不能照文档原样执行**，原因有三：

1. 文档里 6 处行号/数量与当前代码有偏差（已逐项核对，见 #二）；
2. 文档给的替换代码有 8 处与现有 API/行为不吻合（见 #四.0），直接粘贴会改坏行为或编译不过；
3. 文档把 P3（`CalmTopBar`、JS 迁 assets、拆 `CalmBrowserShell`）与 P0 混在一个方案里，实际风险量级差一个数量级，必须分期。

**建议执行范围**：P0 + P1（第 1~3 批）先做，P2 视第一批结果再定，P3 本期不做。

---

## 二、事实核对表（文档说法 vs 实际代码）

| # | 文档说法 | 实际核对结果 | 判定 |
|---|---|---|---|
| 1 | 91 个文件、约 19,000 行 | 91 个文件、**24,516 行** | 数字偏低，不影响结论 |
| 2 | `DownloadManager` 8 处 `runBlocking` | 8 处（:78/109/134/158/177/188/202/221） | ✅ 准确 |
| 3 | `MainActivity.kt:153` 冷启动 `runBlocking` | 存在（:153-155，`IdentityManager.load`） | ✅ 准确 |
| 4 | `CalmWebViewContainer.kt:951` JS 桥 `runBlocking` | 存在（:951） | ✅ 准确 |
| 5 | `enqueueDownload` 返回值无调用方使用 | 7 个调用点全部忽略返回值 | ✅ 准确（可安全改 fire-and-forget） |
| 6 | `BookParser` 4 个死函数，其中 `removeTrailingEntries` 与 `removeTrailingDataEntries` 逐字相同 | :538/:553/:563/:1209 四函数零调用；:1185 与 :1209 逐字相同 | ✅ 准确 |
| 7 | `CalmWebViewContainer` 重复 import 3 组 | :18-20 与 :23-25 完全重复 | ✅ 准确 |
| 8 | 11 个 `"javascript:(function(){"` 巨型常量 | 11 个 | ✅ 准确 |
| 9 | `JsonListStore` 只用了 3 处 | 3 处（BookmarkHistoryStore / UserscriptManager / ReaderMarks） | ✅ 准确 |
| 10 | `naturalCompare` 两份逐字相同 | FileManagerScreen:1252、ComicReaderScreen:437，逻辑一致（前者是 `String.` 扩展） | ✅ 准确 |
| 11 | 扩展名集合 4 份 | **实为 7 份**：ArchiveHelper:19-23、CalmWebViewContainer:1258、DownloadManager.typeFolder:282、FileManagerScreen（引用 ArchiveHelper）、DownloadManagerScreen.isPlayable:669、DownloadManagerScreen.EBOOK_EXTS:51、BookParser.novelExtensions:44 | 文档少算 3 份，合并范围要扩大 |
| 12 | `CalmDownloadWorker` 条件更新 8 次 | **6 次**是标准形态（:142/:266/:323/:430/:504/:613），:116 是无条件写，:142 是终态切换 | 数字不准，抽取时区分 `mutate` / `finish` |
| 13 | 顶部栏重复 16 处 | **23 个文件**用到 `Icons.*ArrowBack` | 少算 7 处 |
| 14 | `FloatingVideoWindow` 双 `DisposableEffect`（:205-213） | 存在，实际在 **:194-202**（第二个无 `runCatching`） | ✅ 问题真实，行号偏移 |
| 15 | `adBlockedCount` 在网络线程 ++ | `:627`，确实在 `shouldInterceptRequest` 里 | ✅ 准确 |
| 16 | `ExternalWeb` 依赖 `ExternalPlay`/`ExternalBook` 先解析 | `MainActivity.kt:99` 判据 + :156-158 / :168-170 两处固定顺序调用 | ✅ 准确 |
| 17 | `ScriptMarket` 同值分支 | :105-108 `if (id.isNotBlank()) saved else saved` | ✅ 准确 |
| 18 | `clickableNoRipple` 实际带水波纹 | FileManagerScreen:1248，实现就是 `clickable(onClick)` | ✅ 准确 |
| 19 | `IdentityManager` 的 5 个常量与 `BrowserIdentity` 重复 | **4 个**重复（INCOGNITO_ID/UA_MOBILE/UA_DESKTOP/UA_CUSTOM）；`DESKTOP_UA` 不重复，但全项目有 2 份同值 UA 串（IdentityManager:57、CalmWebViewContainer:80） | 修正为 4+1 |
| 20 | `ResourceSnifferSheet` 的 `imageMeta` 判据是 `size >` 比较 | :147 确认（`imageUrls.size > imageMeta.size`） | ✅ 准确 |
| 21 | `CalmWebViewContainer` 静态 `containerScope` + `parent != null` 判活 | :74 / :281 确认 | ✅ 准确 |
| 22 | `AppLog.kt:105` 的 `runBlocking` | 存在，属崩溃兜底，调用点明确为崩溃处理器 | 文档未列，建议**不改** |
| 23 | `DownloadSpeedLimit.loadBlocking` | 只在 `CalmDownloadWorker.kt:94`（Worker 线程）调用 | 不改 |

---

## 三、开工前需要拍板的 4 件事

**D1｜`.mpd` 怎么算？**
`app/build.gradle.kts` 只依赖 `media3-exoplayer` + `media3-exoplayer-hls`，**没有 `media3-exoplayer-dash`**。所以：
- 把 `mpd` 加进「视频」→ 文件管理器点开 → 播放器加载 DASH 清单失败；
- 不加 → 维持现状「未知类型 / 暂不支持打开」。

→ **建议**：`FileTypes.video` 收录 `mpd`（影响分类、图标、下载目录），但另设 `FileTypes.playable`（不含 `mpd`），`dispatch()` / `isPlayable()` 用 `playable`。这样「图标正确、打开仍提示不支持」，不制造新的播放失败。文档的「取并集直接修 Bug」在这点上会把一个 UI 缺陷换成一次播放崩溃。
→ **已拍板并落地（用户 2026-12-05 选择）**：记录在案，`.mpd` 列入 DASH 支持计划，见 #八「关于 .mpd 的支持计划」。

**D2｜执行到哪一批？**
建议：先第 1~2 批（纯删除 + 单一事实源），第 3 批（下载主链路）单独评审后做，P2 再做，P3 不做。
→ **用户 2026-12-05 决定**：规划任务，lead 与 30b 分工，**前三批做完**（已完成）；P2/P3 暂缓。

**D3｜构建/单测怎么跑？**
本会话 `workspace-write` 沙箱下 Gradle 无法写 `C:\Users\LY\.gradle\wrapper\dists\...lck`（已实测报「拒绝访问」）。
→ **已解决**：本会话改为完全访问（danger-full-access），Gradle 可正常跑；三批改动都已实跑测试。
→ 两个选项：① 每次构建命令申请一次 `danger-full-access` 授权；② 由用户在 ZCode 本机会话里跑 `./gradlew :app:testDebugUnitTest`。
**没有可跑测试就不动代码**（AGENTS.md 硬规则）。

**D4｜Git 节奏**
建议先打 `safe-2026-12-04` 标签，改动走 `refactor/code-review-1204` 分支还是直接在 `main` 上小步提交？按 AGENTS.md「每改完即自动提交」+「不 push」，我倾向**直接在 main 小步提交**，每批一个 commit，出问题按 tag 回退。

---

## 四、分批执行计划

### 0. 粘贴文档代码前必须修的 8 处（来自逐行比对）

| # | 文档代码 | 问题 | 处理 |
|---|---|---|---|
| 1 | `persist()` 里 `fileName = finalName` | 旧代码 YT/B 站用 `localFile.name`，带 `(1)` 后缀；改成 `finalName` 会让「下载中心显示名」与「磁盘文件名」不一致 | 用 `localFile.name` |
| 2 | `mutate()` 只在 `doWork` 作用域 | Worker 内 `persistPhase`（:504）是嵌套局部函数，`mutate` 必须是对可访问成员 | 放 `companion object` 或普通成员，逐点编译验证 |
| 3 | `withRetry(block: suspend (attempt:Int)->Unit)` | 三处循环的 `catch` 判据不同（分段看 `isStopped`，单流看 `e.message == PAUSE_REQUESTED`），需要统一成常量而非字面量 | 统一用 `PAUSE_REQUESTED` 常量并补注释 |
| 4 | `ProgressReporter` 用 `mutate` | 完成时（`finish`）不校验状态，但如果 reporter 内部用 `mutate`，m3u8 切片写 `totalSize` 会被状态闸门拦 | 明确：过程用 `mutate`，终态用 `finish` |
| 5 | `StorageDirs.hasFullAccess` API<30 走 `WRITE_EXTERNAL_STORAGE` | manifest 已声明（maxSdk 32）✅，但 API 29 需运行时授权，未授权时仍落专属目录（与现状一致） | 保持不变，注释写清 |
| 6 | `FileTypes.sanitizeName` 会剥离 `- YouTube` / `- bilibili` 后缀 | 旧代码有 5 处各自的正则，剥离规则不完全一致；统一后**已下载文件命名习惯会变** | 先只统一 `[/\\:*?"<>|\s]+`，站点后缀剥离另开一行改动并记录 |
| 7 | `HttpBridge.getBytes` 用 `URI(url).toURL()` | 含中文/空格/`[` 的 URL 会抛 `URISyntaxException`（原实现用 `URL(...)` 也不安全，但至少不会在构造阶段抛） | 先 `URL(url)`，失败再 `URI(...).toURL()`，并加单测用例 |
| 8 | `HttpBridge` 的 `maxBytes`（20MB / 10MB） | 需与现有 `fetchHtml` / `httpGetBase64` 的上限逐一对齐，不能凭文档 | 抄现有常量 |

> 结论：文档 #三 的代码可作为**设计参考**，落地时必须逐段对现有实现；不能整文件复制粘贴（`StorageDirs`/`FileTypes` 两个纯新增文件除外）。

---

### 第 1 批｜P0 纯修复（预计 40 分钟，1 个 commit）

| 动作 | 文件 | 位置 | 验收 |
|---|---|---|---|
| 合并双 `DisposableEffect`，统一 `runCatching` | `media/FloatingVideoWindow.kt` | :194-202 | 小窗视频播放/关闭/切源不崩 |
| `adBlockedCount++` 投递主线程 | `browser/CalmWebViewContainer.kt` | :626-627 | 广告拦截计数正常、无 Compose 线程异常 |
| 删 4 个死函数 | `reader/novel/BookParser.kt` | :538-551、:553-561、:563-571、:1209-1221 | grep 四名为空；`BookParserTest` 绿 |
| 删重复 import | `browser/CalmWebViewContainer.kt` | :23-25 | 编译 |
| 删同值分支 | `plugins/ScriptMarket.kt` | :105-108 | 脚本安装流程不变 |
| 删 4 个重复常量 | `identity/IdentityManager.kt` | :53-56 | 改引 `BrowserIdentity.*`；身份切换正常 |

**注意**：`adBlockedCount` 用 `Handler(Looper.getMainLooper())` 时应**复用同一个 Handler 实例**（放 `companion object` 或 container 级），不要在 `shouldInterceptRequest` 里每次 new——广告多的页面会每请求创建一个 Handler。
更稳的做法：`tab.adBlockedCount` 改由 `AtomicInteger` + `LaunchedEffect` 轮询，或对 `post` 做 100ms 合并；本批先用「复用 Handler + post」，广告风暴下主线程队列压力作为已知项记录。

### 第 2 批｜P1 单一事实源（预计 2 小时，2 个 commit）

**2a 新增 `core/StorageDirs.kt`**，替换 5 处：
`DownloadManager.downloadDir`、`CalmWebViewContainer.saveFile`（:918）、`MainActivity.offlineSaveDir`（:1481）、`BatchImageGrabberSheet`（:249）、`DataBackup`（:57）。
验收：5 处 `isExternalStorageManager()` 分支全部消失（grep 只剩 `StorageDirs` 一处）；下载/网页保存/离线保存/批量抓图/备份各存一次文件，落点符合预期。

**2b 新增 `core/FileTypes.kt`**，替换 7 处（含文档漏掉的 `isPlayable`、`EBOOK_EXTS`），并迁移 `naturalCompare`（2 份）。
新增 `FileTypesTest.kt`：
- `naturalCompare`：`1/2/10` 排序、纯数字、前缀相同、长度不等、空串；
- `extOf`：带 query、大写、无扩展名、`.` 结尾；
- `downloadFolderFor`：`.mpd`→Videos、`.jar`→Archives、`.epub`→Documents；
- `playable` 不含 `mpd`、含 `m4v`（锁定 D1 决策）。

验收：`FileManagerScreen` / `ComicReaderScreen` / `DownloadManagerScreen` 不再各自持有集合；`.mpd` 图标变化记录在 commit message；单测绿。
**风险**：`.jar` 从「Others」变「Archives」、`.md/.json` 从「未知」变「文档」属行为变化，需在 commit 里列出。

### 第 3 批｜P0 下载主链路非阻塞（预计 2.5 小时，2 个 commit）

**3a `DownloadManager` 重写**：8 处 `runBlocking` 清零，`enqueue*` 改 `Unit` + 内部 `ioScope`；`persist()` 收口三个 `enqueue*`。
**3b `MainActivity` 身份态异步**：`onCreate` 的 `runBlocking` 改为先读单个轻量 key（`active_id`）再异步载入完整列表，避免首帧 UA 用错身份。

验收（必须真机/模拟器手测，单测覆盖不到）：
1. 直链下载 + 暂停 + 继续 + 断网恢复；
2. `.m3u8` 切片下载；
3. YouTube 双流合并、B 站直链（需代理/Referer）；
4. `.metalink` 展开（弱网 10s 超时降级）；
5. 批量删除（含删除文件）；
6. 下载确认弹窗点击后 UI 不冻结（感知项）。

### 第 4 批｜P2 DRY 落地（预计 3 小时，3 个 commit，可延后）

| 动作 | 文件 | 验收 |
|---|---|---|
| `mutate`/`finish`/`withRetry`/`ProgressReporter`/`canNotify` 抽取 | `CalmDownloadWorker.kt` | 6 处条件更新收敛为 1 处；三条下载路径回归 |
| `HttpBridge` 合并 `fetchHtml`+`httpGetBase64` | 新增 `browser/HttpBridge.kt` | 油猴脚本 `fetchHtml`/`fetchBinary` 行为不变（保留 `"ERR:"` 兼容） |
| 3 个 Store 迁 `JsonListStore` | `BookshelfScreen.kt` / `RssReaderScreen.kt` / `ScriptMarket.kt` | 老数据可读（`JsonListStoreTest` 的格式兼容断言）；备份导入导出不变 |

### 第 5 批｜P3 本期不做

`CalmTopBar`（23 文件）、JS 迁 `assets/js`（6 文件 / 11 常量）、`CalmBrowserShell` 拆分（1656 行）。
理由：与 P0/P1 收益不同量级，且触碰面大、并行会话冲突概率高。等前三批稳定后再单独立项。

---

## 五、每批的完成定义（DoD）

1. `./gradlew :app:testDebugUnitTest` 全绿（新增测试先红后绿）；
2. `git status` 只包含本批文件，无 `keystore`/`properties`；
3. 行为变化写进 commit message（尤其第 2 批的 `.mpd`/`.jar`/`.md`）；
4. `../../DEV_LOG.md` 顶部追加一条；结构性改动回写 `../../CODE_MAP.md`（新增 `core/StorageDirs.kt`、`core/FileTypes.kt`、`browser/HttpBridge.kt`）；
5. 不 push；按需打 `safe-*` 标签。

## 六、回滚

- 每批一个 commit → `git revert <sha>` 即可；
- 批次前打 `safe-2026-12-04` 标签；
- 第 3 批（下载链路）单独 branch 亦可，回退粒度更细。

## 七、明确排除

- `vault/VaultCryptoManager.kt`、`downloader/DownloadDatabase.kt` 的 MIGRATION_*（禁区，未点名不动）；
- `AppLog.logBlocking` 的 `runBlocking`（崩溃兜底，合理）；
- `DownloadSpeedLimit.loadBlocking`（Worker 线程调用，合理）；
- `CalmWebViewContainer` 的 11 个 JS 常量迁移（P3）；
- 第二轮评审范围（`M3u8Downloader` / `EpubReaderScreen` / `PdfViewerScreen` / `vault`）。

---

*本计划由逐项代码核对生成；行号以 `d98e8f9` 为准。*

---

## 八、执行记录（2026-12-05 00:30 更新）

| 批次 | 状态 | commit | 内容 |
|---|---|---|---|
| 基线 | ✅ | 标签 `safe-2026-12-04` | `d98e8f9`，单测 63 例全绿 |
| 第 1 批（P0 纯修复） | ✅ 已提交 | `2ad3525` | 小窗双释放 / `adBlockedCount` 跨线程 / BookParser 4 死函数 / 重复 import / ScriptMarket 同值分支 / IdentityManager 重复常量 |
| 第 2 批（P1 单一事实源） | ✅ 已提交 | `098b402`、`596a3a9` | `core/StorageDirs.kt`（7 处目录）、`core/FileTypes.kt`（7 处扩展名 + naturalCompare）+ `FileTypesTest` 9 例 |
| 第 3 批（P0 去 runBlocking） | ✅ 已提交 | `3667295` | `DownloadManager` 8 处清零 + `ioScope` 单线程；冷启动身份态挪到 `CalmApp` 后台；`ExternalIntentRouter` |
| 第 4 批（P2 DRY） | ⬜ 未做 | — | Worker 的 `mutate/withRetry/ProgressReporter/canNotify`、`HttpBridge`、3 个 Store 迁 `JsonListStore` |
| 第 5 批（P3） | ⬜ 本期不做 | — | `CalmTopBar`、JS 迁 assets、`CalmBrowserShell` 拆分 |

**MuMu 回归结果（2026-12-05 04:00-04:25，127.0.0.1:16416）**：直链 / metalink / 外部 Intent 三分支 / 文件管理器 `.mpd` 全部通过；**暂停与 m3u8 两项发现真实缺陷并已修复**（commit `05550ec`、`71c3087`），修复后复测通过。详见 DEV_LOG 同日条目。真机回归待用户指令。

**当前验证状态**：`./gradlew :app:testDebugUnitTest` 8 个测试类 / 72 用例全绿；`:app:assembleDebug` 成功。
**待人工回归**（本机 Wi-Fi 下 30 分钟可完成）：

1. 直链下载 → 暂停 → 继续 → 杀进程 → 重开 → 继续；
2. `.m3u8` 切片下载（下载中心进度显示「切片 x/y」）；
3. YouTube 双流合并（需代理 reverse）、B 站直链（需 Referer）；
4. `.metalink` 文件：弱网下点下载，界面**不冻结**（10s 后仍能拿到任务）；
5. 批量删除 + 删除文件；嗅探面板批量下载；
6. 冷启动：从桌面图标冷启，首帧出现速度、身份胶囊显示的身份是否为上次选择；
7. 小窗视频：打开 → 展开全屏 → 返回 → 关闭，全程不崩；
8. 广告密集页（如任意资讯站）浏览时无 Compose 线程异常，拦截计数正常累加；
9. 文件管理器：`.mpd` 文件显示视频图标（点击提示不支持）、`.jar` 显示电子书图标且可进阅读器。

### 关于 .mpd（DASH）的支持计划

- 现状：`FileTypes.video` 收录 `mpd`（分类/图标/下载目录正确），`FileTypes.playable` 不含它，
  文件管理器点开给「暂不支持打开此类型文件」。原因：`app/build.gradle.kts` 只有 `media3-exoplayer-hls`。
- 后续要做：加 `implementation("androidx.media3:media3-exoplayer-dash:$media3Version")`，
  在 `CalmVideoPlayerScreen` / `FloatingVideoWindow` 的 `DefaultMediaSourceFactory` 里启用 `DashMediaSource.Factory`，
  再把 `mpd` 并入 `playable`，同时补 `FileTypesTest` 的断言。
- 先决条件：体积与混淆规则确认（新增一个 media3 模块，APK 约 +300KB）。

