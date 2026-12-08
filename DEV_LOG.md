# Calm 开发日志（DEV_LOG.md）

> 记录约定：每完成一个大功能、或修复一个大 bug，就在**顶部**追加一条（新→旧）。
> 每条包含：日期 / 做了什么 / 改了哪些文件 / 遇到什么问题与怎么解决。
>
> **归档规则**：超过 **30 条**时，把当季之外的条目移到 `docs/dev-log-archive/<年>-Q<季>.md`，
> 本文件只保留最近一个季度。当前 50 条（均为 2026-11/12，本季度内），暂不归档。
>
> **写什么**：为什么这样改（决策依据）、踩到的坑与解法、影响到的其他模块。
> **不写**：逐行 diff（git 里有）、纯状态同步。

## 2026-12-08｜统一视频下载目录为 `Download/Videos/`

用户确认用全英 `Videos`。设备回归时看到 B 站与 YouTube 的落盘目录不一致
（`Download/视频/` vs `Download/Videos/`），其中 `视频/` 里的是 11-22 留下的旧文件。

- 分类目录的唯一出处是 `FileTypes.downloadFolderFor()`，本来就把视频判为 `Videos`；
  现在把目录名收进常量 `FileTypes.DOWNLOAD_DIR_VIDEO`，避免以后再有人手写字符串分叉。
- 旧 `Download/视频/` 不再写入，**历史文件留在原处不动**（不擅自搬用户文件）。
- 测试：`FileTypesTest` 新增 1 例，覆盖各视频扩展名（含大写、带 query 的 URL）都进 `Videos`、
  其他分类保持全英、目录名不含非 ASCII 字符；顺带锁定 `m3u8` 本身归 Others
  （`DownloadManager` 入库前会先改名成 `.mp4`）。
- 设备实测：本地 HTTP 视频经嗅探面板下载，落盘 `Download/Videos/《10.0.2.2_5000_clip.mp4》.mp4`，
  `Download/视频/` 与 Download 根均无新增。
- 写这条测试时踩了两次自己的断言错误：`dir.all { it.code < 128 }` 里的 `all` 被 Kotlin 解析成
  接收者隐式参数，以及把 `m3u8` 错当成视频分类扩展名。两次都是先确认「断言错还是实现错」再改。

## 2026-12-08｜media 第一批补测：播放失败诊断可测化 + 清晰度策略（+19 例）

架构复审发现 `media`（2970 行）单测为 0。播放失败时给用户的说明全部来自
`PlaybackDiagnostics.diagnose()`——错了会把人引向错误的处理方式（不支持 HEVC 却叫去查网络）。

- **拆分 `diagnose()`**：原实现内部调 `deviceSupport()` 查解码器列表，JVM 上跑不了。拆成两层：
  - `diagnose(error, codec)`：公开入口，行为不变，取设备能力后委托下层；
  - `diagnose(errorCode, errorCodeName, support, currentCodec)`：纯计算，不碰 Android API；
  - 错误码 → 类别的映射抽成 `FailureKind.fromErrorCode()`（编码是否受支持会影响归类）。
- 测试 `PlaybackDiagnosticsTest` 15 例：五类错误的归类、建议动作（降画质 / 换播放器）、
  HEVC 无 Main10 的专门提示、非 HEVC 不提软解码、网络错误不再与编码混淆、未知码兜底。
- 测试 `VideoQualityPolicyTest` 4 例：每个 key 能读回、未知值 / null / 大小写不匹配都回 AUTO、key 唯一、文案非空。
- red-green 自证：去掉「不支持编码 → CODEC_UNSUPPORTED」分支、去掉「未知编码不建议降画质」条件，
  分别有 3 例 / 1 例变红。
- 单测 213 → **232**。

> 踩的坑：写这段 DEV_LOG 时用 `python -c "..."` 包在双引号里，反引号被 shell 当命令替换执行，
> 写进去的是空串。**含反引号的长文本一律用 Write/Edit 工具写，别走 shell 字符串。**

## 2026-12-08｜downloader 第三批：URL 识别按主机名 + 限速令牌桶抽出纯计算（+21 例）

- **URL 识别改为按主机名判定**（新增 `downloader/VideoUrl.kt`，`BilibiliResolver` / `YouTubeResolver`
  的 `isXxxPage` / `idFrom` 都委托它）。原来的 `url.contains("bilibili.com/video")` 有三个毛病：
  大小写敏感（`WWW.BILIBILI.COM` 识别不到）、不认主机边界（`evil.com/?u=https://bilibili.com/video`
  会被当成 B 站页面）、`file://` 路径里含站点名时反而会中。现在解析出 host 后按 `域名` / `子域` 匹配，
  解析失败一律视为不是目标站点。顺带支持了 `/embed/` 形式的 YouTube 链接。
- **限速令牌桶抽出纯计算 `DownloadSpeedLimit.plan()`**：原来 `onBytes()` 里时钟读取、桶运算、
  `Thread.sleep` 混在一起，只能靠真实等待验证。现在按「耗时 / 桶余量 → 该睡多久」拆成纯函数，
  单测能直接验证：按时间补额度、读超了就按比例睡、睡眠向上取整到毫秒、**封顶 2 秒**
  （防止限速太低时一次睡太久触发 OkHttp 读超时）、桶上限 1 秒、时钟回拨不倒扣。
  `onBytes()` 的对外行为不变（只在睡眠后把时间基准推到当下，与原来一致）。
- 测试：`VideoUrlTest` 10 例、`DownloadSpeedLimitTest` 11 例。red-green 自证：
  把主机判定改回 `contains`、把睡眠封顶去掉，分别有 5 例 / 1 例变红。
- 写测试时自己也踩了两次：用例里「整批写完整」的字节数写成了 0（不限速分支直接返回 0），
  以及 BV 号多一位时正则仍会取出前 12 位——**先确认是断言错还是实现错再改**，两次都是断言错。
- 单测 192 → **213**。

## 2026-12-08｜修下载文件名半截括号（`FileTypes.sanitizeName` 改为按码点安全截断）

补测 downloader 时顺着已知问题 #11 查到根因，不在解析器而在通用的文件名清洗函数。

- 原实现 `replace(非法字符).take(maxLen)`：`take()` 按 UTF-16 单元切（emoji 会切出半个代理对，
  中文只算一半长度），且切点无视括号 —— `…(4K Remaster)` 被切成 `…(4K Remas`，
  再接 `_144p` 就是实测看到的 `…(O_144p.mp4`。
- 新增 `truncateSafely`：按码点截断 → 回退到最近词边界（只在后半个窗口内找，避免截得过短）
  → 丢弃未配对括号之后的部分（`()` `[]` `（）` `【】` 都认）。`sanitizeName` 改走它，
  5 个调用方（YouTube / B 站 / 网页另存 / 抓图打包 / WebView 下载）一并受益。
- 代价：括号里的内容整体丢弃（宁可不写，也不写半截）。
- 测试：`FileTypesTest` +7 例（半截括号 / 词边界 / 中文码点 / emoji / 短串原样 / 方括号与全角 / sanitizeName）。
- 设备实测（YouTube 144p，同一视频）：修前 `…_(O_144p.mp4` → 修后 `…_144p.mp4`，字节数与轨道一致。
- 单测 185 → **192**。

> MuMu 实例被关停过，重新 `MuMuManager control -v 1 launch` 拉起，**adb 端口变为 16416**（仍未恢复）。

## 2026-12-08｜downloader 第一批补测（+24 例）+ 修分段布局的非正长度边界

架构复审的结论是「下载器与播放器单测为零」最该先解决，这是第一步。按 `docs/testing/Calm-补测记录-BookParser.md`
的筛法（收益 × 可测 × 稳定）只挑不依赖 Android 的纯逻辑，不动业务结构。

- 新增 `SegmentsTest`（12 例）：布局无缝无重叠且拼回等于文件长度、余数给前几段、
  `encode`/`decode` 往返与排序、坏 JSON 返回 null、段数策略（每段 ≥2MB / 上限 8 / 至少 1 / 非正数给 1）。
- 新增 `MetalinkParserTest`（12 例）：镜像按 priority 升序（缺省视为最低）、size / sha-256 可选、
  只收 http(s)、无 URL 的文件丢弃、重复 URL 去重、坏 XML / 空 XML / 缺 name 返回 null、URL 两端空白去除。
- **修：`SegmentCodec.planLayout` 在 `count > total` 时会切出长度 ≤ 0 的分段**
  （`len=0` 时 `end = start - 1`）。`segmentCountFor()` 正常不会给出这种组合，
  但这是数据相关的隐含前提。改为把段数收敛到 `1..total`；测试先红后绿。
- red-green 自证：把段数上限 8→9、镜像排序改成降序，对应用例分别变红（临时改动已还原）。
- 单测 161 → **185**，测试类 18 → 20，整套本地约 6 秒。记录见 `docs/testing/Calm-补测记录-downloader-2026-12-08.md`。

> **下一批**：media 分支要先做可测性重构（`SharedPreferences` / `Context` 抽成参数）；
> downloader 第二批做 YouTube/B 站解析器的清晰度筛选与文件名生成（顺手修已知问题 #11 文件名截断）。

## 2026-12-08｜架构现状度量（为复审《统一架构方案 v2》）+ 修文件列表清除搜索后停在中段

用户要求对搁置两周的 `docs/planning/Calm-统一架构方案-v2.md`「重新检查现状再评审」。
先量了现状，全部是脚本/设备实测数据，评审结论待用户确认（见本条末尾的「数据」）。

- **修：文件管理清除搜索词后列表停在中段**（`FileManagerScreen.kt`）。
  LazyColumn 条目带 key，搜索词清空后条目从 1 个变回全部，它会「保持原可见条目还在原位」，
  于是列表跳到那个文件所在的位置而不是回到顶部（实测：搜 `linovelib` 再清除，首行是该文件）。
  - 加 `dirListState` + 「待回顶」标记：目录/搜索词变化时置位，**等新列表加载完**再滚到顶部。
  - 第一版直接在 `LaunchedEffect(currentDir, query)` 里滚，无效——那一刻 `entries` 还是旧的
    过滤结果，只有 1 项，滚到 0 等于没滚。必须挂在 `entries` 变化上。
  - 删除/粘贴引起的刷新（`refreshTick`）不回顶，避免删一项列表就跳走。

### 现状数据（2026-12-08 实测）

**规模**：主代码 103 个文件 / 30,422 行。最大文件：`FileManagerScreen.kt` 2006、
`MainActivity.kt` 1817、`BookParser.kt` 1528、`CalmWebViewContainer.kt` 1357。

**构建**：增量 1~2 秒，带缓存的全量 26 秒。构建时间不是痛点。

**包依赖**（按 import 统计）：顶层包之间有 5 对双向依赖——
`browser↔core`、`browser↔identity`、`browser↔plugins`、`core↔plugins`、`core↔reader`。
来源很集中：
- `core/DataBackup.kt` 反向依赖 browser / reader / plugins（备份要读各处的数据）
- `core/BackupSync.kt` → `reader.CloudSync`，而 `reader/CloudSync.kt` → `core.DataBackup`
- 5 个 plugins 面板依赖 `browser.BrowserTabManager`；`CalmWebViewContainer` 依赖 plugins 的
  广告拦截 / 用户脚本
- `BrowserTabManager` ↔ `IdentityManager` 互引
- 15 个文件直接 import 顶层的 `NetworkClient`；`downloader/CalmDownloadWorker`、
  `media/CalmPlaybackService` 反向 import `MainActivity`

**状态管理**：0 个 ViewModel、0 处 StateFlow。420 处 `mutableStateOf`（45 个文件），
`MainActivity` 一个文件里 35 处状态 + 19 个导航/弹层开关变量。
63 个 `object` 单例，5 处静态 `appContext` 持有。3 处 `runBlocking`。

**存储**：DataStore 14 个文件（已基本收口到 `JsonListStore`），SharedPreferences 仍有 16 处（9 个文件）。

**测试**：单测 18 个类。按包看——`core` 652 行、`reader/novel` 751 行，而
`downloader`（3322 行）、`media`（2970 行）**单测为 0**，`plugins` 4645 行只有 107 行测试。
设备测试 3 个文件。CI = 单测 + Lint（硬门禁）+ 发布构建；没有 ktlint / detekt。

**方案回归清单里两条可量化的验收线，现在的代码已达标**（MuMu 实例 1）：

| 验收项（方案原文） | 实测 |
|---|---|
| 20MB txt 秒开 | 20 MB / 641 章 / 12.8 万段，冷启动后点开 ≤2 秒显示正文；进程常驻 180~200 MB |
| 1000+ 文件目录 ≤2s | 1500 个文件的目录，点击后首次抓屏（约 2 秒，含抓屏耗时）列表已显示 |
| （附带）20MB 全书搜索 | 约 3 秒出结果，命中上限 200 处 |

## 2026-12-08｜下载器解析通道回归（MuMu 实测，无代码改动）

定版清单 #15 上设备回归，两条通道端到端通过：

- **B 站**：移动版页面会强制唤起 App（Calm 弹「是否允许外部应用跳转」确认，点取消即可），
  在该页面 URL 上开「资源嗅探」→ 解析出标题 + `720p (MP4) · 49.6 MB` → 下载 → 落盘
  `Download/视频/`，51,973,319 字节，文件头 `ftyp isom`。
- **YouTube**（需宿主机代理：`adb reverse tcp:7897` + `settings put global http_proxy 127.0.0.1:7897`）：
  解析出 8 档清晰度（144p ~ 2160p），本次未要求 visitorData / cookie；选 144p 下载，
  音视频流自动合并成功，落盘 5,493,822 字节，文件内同时含 `avc1`（视频）与 `mp4a`（音频）轨道。

观察到但不阻塞、未处理的两个小问题：

1. 落盘目录不统一：B 站进 `Download/视频/`，YouTube 进 `Download/Videos/`。
2. YouTube 文件名截断不对劲：标题 `…(Official Video) (4K Remaster)` 被截成 `…(O_144p.mp4`。

## 2026-12-08｜网页翻译回归（MuMu 实测）+ 修译文错位 / 恢复原文不可用 / 远程配置缺文件

定版清单 #11、#2 上设备回归。#11 实测发现功能自 `0f8625c` 起是坏的（译文整体错位），
查出四个问题全部修掉；#2 查出远程文件一直不存在。

- **修：译文错位（最严重）**。#11 那次只改了采集端 `translate_collect.js`，注入端
  `buildInjectJs` 没动，两边用的根本不是同一批节点：

  | | 采集（#11 新写） | 注入（旧代码） |
  |---|---|---|
  | 选择器 | `p,h1-6,li,blockquote,td,th,figcaption,dd,dt` | `p,h1-6,li,span` |
  | 取哪个 | 块级元素整体（`innerText`） | 无子元素的叶子节点（`textContent`） |
  | 过滤 | 可见、排除导航页眉、去重 | 仅长度 < 500 |

  译文按采集顺序排好，却按叶子节点顺序塞进去——实测「Cat」标题下插的是「Mammalia」，
  「Download PDF」后面跟着「Carnivora」，正文段落反而没有译文。
  - 采集时给每个段落打 `data-calm-tid=<序号>`，注入端**按标记找节点**，不再数下标。
  - 嵌套块（li 里套 p）只取最里层，避免同一段文字翻两遍。
  - `td/th/li/dd/dt/figcaption` 的译文追加到元素**内部**（在单元格后面插兄弟节点会被浏览器
    挪到表格外）；其余插在原文后面。
  - 译文等于原文（该段翻译失败回落）不插，避免出现重复的原文行。
- **修：合并分批的分隔符在真实模型上不成立**。原设计用 `\n%%\n` 把多段拼成一批再拆回，
  但 ML Kit 会把 `%%` 前后的换行吃掉，只认字面量的话**一批都拆不回来**；原先 `split()`
  不管这些硬按下标对位，是错位的第二个来源。
  - 分隔符识别放宽（容忍换行丢失、全角 `%`、多一个 `%`）。
  - 每批先校验段数是否与原文一致：一致才用整批结果；不一致**逐段兜底翻译**，绝不下标错位。
  - 实测 Dog 词条：551 段 / 32 批，27 批首次对齐，5 批自动走逐段，0 段失败，0 重复插入。
- **修：「恢复原文」实际不可用**。翻译成功后面板自动关闭，而 `translated` 是面板内的
  `remember`，重开恒为 false → 恢复按钮永远禁用。改为按标签页 id 记在面板外
  （`translatedTabs`），重开面板仍可恢复；`translate_restore.js` 同时清掉段落标记。
- **修：部分失败提示没人看得到**。失败只写进面板 `status`，紧接着面板就关了。
  `runTranslate` 改为返回失败段数，用 Toast 提示「N 段失败已保留原文」。
- `buildInjectJs` 改用 `java.util.Base64`（`android.util.Base64` 在 JVM 单测里没打桩），
  并补 3 个单测：段数对齐判定 ×2、注入脚本必须按标记找节点。
- **#2 远程配置：`calm-scripts` 仓库根目录从来没有 `config.json`**（本地没有，Pages /
  jsDelivr / raw 三个地址全 404）。App 侧三级回退每次都失败、静默用内置默认，通道等于空转。
  已在 calm-scripts 补上该文件（内容与 App 内置默认一致）并写进 README，**待 push 后线上才生效**。
  App 侧已验的部分：手工往 DataStore 写入带标记地址的配置缓存 → 冷启动 → RSSHub 实例列表
  第一项就是标记地址（启动载入缓存 → 消费方读到，这条路通）。

### 实测结论（MuMu 实例 1，经宿主机代理）

| 项 | 结果 |
|---|---|
| 语言包下载 | ✓ 首次约 3 分钟（走 `adb reverse` + 系统 http_proxy） |
| 译文位置 | ✗→✓ 在对应段落下方，含内联链接的正文段落也翻 |
| 页面工具栏不再被塞译文 | ✓ |
| 批次段数对齐 | ✓ 27/32 首次对齐，其余逐段兜底 |
| 重开面板「恢复原文」可用 | ✗→✓ 恢复后译文块 0、标记 0 |
| 部分失败提示 | 代码路径已改，未构造出失败场景实测 |
| #2 缓存 → 冷启动生效 | ✓（注入缓存验证） |
| #2 远程拉取 | 待 `config.json` push 后才能实测 |

### 踩的坑（记录）

1. **改采集端必须同步看注入端**：凡是「A 处收集、B 处按顺序消费」的设计，顺序就是隐式契约。
   稳妥做法是收集时就给对方留标记（id / 属性），消费端按标记找，不靠两边各数一遍。
2. **合并分批要假设分隔符会被模型改写**：必须校验拆回的段数，并准备逐条兜底。
3. **用 Python 脚本往 Kotlin/JS 里写 `\n` 转义会被吃掉**（又踩一次，记忆里已有记录）：
   这类改动用 Edit 工具，或在测试里用 `BatchText.SEP` 常量拼接代替字面量。
4. **`uiautomator dump` 的 `enabled` 属性对 Material 按钮不可靠**（禁用按钮也报 true），
   判断启用状态看截图里的灰显。
5. **轮询别用会出现在页面正文里的词当条件**（我用「正在」判断翻译是否结束，匹配到了译文内容，
   白等 8 分钟）。用界面节点的完整文案，或用 CDP 查页面状态。
6. **「更多」抽屉在横屏下滚不动不是 bug**：「密码管理器」之后没有更多条目了。
   （我先当成 bug 加了高度上限，核实后已撤回——先确认「有没有东西可滚」再改。）

## 2026-12-08｜阅读器回归（MuMu 实测）+ 修改名后进度丢失 + 修列表不随存储刷新

定版清单 #14 上设备回归。全文搜索通过；「改名后进度还在」实测**不成立**，查出两处结构性问题并修掉。

- **修：文件改名后章节进度必丢**（`MainActivity.kt` `openNovel` / `openComic`、
  `BookshelfScreen.kt` 新增 `BookshelfStore.touchBook`）。
  内容指纹本身没问题，问题在打开流程把它绕开了：
  - 「入书架」分支每次打开都用 `lastChapter = 入参` 的**新条目替换**同书旧条目
    （`addBook` 是「删旧加新」），章内位置清零、`addedAt` 重排；
  - 「临时阅读」分支（文件管理打开）完全不看书架，既不恢复也不回写。
  改名后书架条目的旧路径已失效，只能从文件管理打开——正好走上不看书架的那条，
  于是指纹形同虚设。
  - 改为：打开前统一按 path / 指纹对齐书架条目（`touchBook`）。已在书架上 → 续它的进度、
    不替换条目，文件改了名/挪了位置就把条目 path/name **原地**改过来（保持排序）；
    不在书架上 → 入书架分支才新增，临时阅读从 0 开始。
  - 实测：读到第 6 章 → 改名 → 从文件管理打开直接回到第 6 章；书架条目同步变成新文件名，
    从书架再开也是第 6 章；更早加的书签（按指纹存）仍在。
- **修：书架删除条目后界面不更新（约 1/3 概率）**——这是通用问题，不只书架。
  `Store.xxxFlow(context)` 每次调用返回**新的 Flow 对象**，而 `collectAsState` 以 Flow 实例
  为 key，所以 `Store.xxxFlow(context).collectAsState()` 等于「每次重组都取消订阅再重订阅」。
  加日志实测：每次重组都有一次 `collect done / collect start`。危险在于重订阅的窗口——
  旧订阅已取消、新订阅刚读完初值，这时落地的写入通知谁也收不到，界面永远停在旧值
  （存储早已是空的，切一下页签触发重组才消失）。
  - 新增 `core/RememberFlow.kt`：`rememberFlow(context, keys...) { Store.xxxFlow(it) }`，
    把 Flow 实例 `remember` 住，订阅长驻。
  - 全项目 16 处同写法一并替换（书架 / 书签历史 / 主页快捷站点 / 下载中心 / 设置 / RSS /
    油猴脚本 / 阅读器划线）。
  - 实测修复后 8 轮「加书 → 删除」全部即时生效，全程零次重订阅，16 次发射正好对应 16 次写入。
  - **以后订阅「按 Context 创建的 Flow」一律走 `rememberFlow`**，别再直接 `.collectAsState`。
- **改文案**：书架空态原写「从文件管理打开后会自动加入书架」，与实际（临时阅读不入架）相反，
  改为「点右上角⋮添加本地电子书、文档或漫画」。

### 实测结论（MuMu 实例 1）

| 项 | 结果 |
|---|---|
| 阅读器打开 / 翻章 / 添加书签 | ✓ |
| 书籍文件改名后进度 | ✗→✓ 文件管理、书架两条路径都回到原章节 |
| 改名后书签 | ✓ 保留 |
| 书架重复打开不清章内位置 | ✓（原先会清零） |
| 全文搜索 → 点命中跳转 | ✓ 搜到第 33 章并跳过去 |
| 书架删除条目即时消失 | ✗→✓ |
| 大 TXT 全书搜索可中断 | 未测（模拟器无大文件场景，需真机） |

### 踩的坑（记录）

1. **调试运算符要加在 `remember` 里面**：第一次验证时把 `onEach` 链在 `rememberFlow(...)`
   外面，又造出「每次重组新 Flow」，6 轮全过其实是运气。日志里只要还出现
   `collect done` 就说明订阅仍在重启。
2. **`uiautomator dump` 偶尔返回空/旧树**：弹窗打开瞬间抓取可能拿不到节点，隔 1 秒重抓即可。
3. **判断「数据没删掉」还是「界面没刷新」**：直接看存储
   （`run-as com.example.calm cat files/datastore/xxx.preferences_pb`），别只信界面。

## 2026-12-08｜文件管理回归（MuMu 实测）+ 修覆盖粘贴丢文件

定版清单 #13 首次上设备回归（此前只过编译 + 单测）。回收站删除/还原、深度搜索、
同名冲突弹窗均通过；回归中查出两个问题并修掉。

- **修：覆盖粘贴会删掉唯一一份文件**（`FileManagerScreen.kt` `pasteFile`）。
  原实现「先 `deleteRecursively()` 目标、再复制」。实测同目录复制 → 粘贴 → 选「覆盖」，
  源和目标是同一个文件，一删就把原件删没了，复制随之失败（界面只提示「部分文件粘贴失败」）。
  跨目录同样不安全：目标删掉后复制一旦失败（空间不足/IO 错误），原有文件直接丢。
  - 改为：先落到临时名（`.calm-tmp`），复制成功后再替换目标；复制抛异常则清掉临时文件。
  - 移动优先 `renameTo`（文件系统层原子替换），失败才走复制。
  - 同目录复制 + 覆盖 = 无事可做，直接按完成返回。
  - 新增 `PasteConflictTest` 7 例（同目录覆盖保留原件 / 跨目录覆盖无临时残留 /
    目录整树替换 / 重命名加序号 / 跳过 / 移动 / 源缺失时旧文件保留）。
  - `PasteMode` / `ConflictAction` / `pasteFile` 由 `private` 改 `internal` 以便单测。
- **修：搜索无结果被误报成「未授权」**。目录页空列表原先只渲染「无法读取该目录
  （可能未授予全盘存储权限）+ 去授权」，搜索词没命中时也引导用户去授权。
  有搜索词时改提示「当前目录 / 子目录中没有匹配的文件」。

### 实测结论（MuMu 实例 1）

| 项 | 结果 |
|---|---|
| 删除 → 回收站（默认不彻底删）→ 还原 | ✓ 文件回原位、内容完好、回收站计数归零 |
| 深度搜索（根目录递归） | ✓ 命中子目录内文件，500 条上限 |
| 同名粘贴冲突弹窗 | ✓ 取消/覆盖/跳过/重命名/全部覆盖/全部跳过 |
| 「重命名」 | ✓ 生成 `x(1).txt`，原件不动 |
| 「覆盖」同目录 | ✗→✓ 修复后原件保留，无 `.calm-tmp` 残留 |
| 大目录深度搜索不卡 | 未测（模拟器数据量小，需真机） |

### 踩的坑（记录）

1. **别对 MuMu 用 `adb reboot`**：Guest 起来了，但宿主侧输入桥没恢复
   （`nemuinput: VAddressStream constructor fail`），`input tap` 时有时无。
   要重启用 `MuMuManager.exe control -v <idx> restart`。
2. **实例 adb 端口会变，以 `MuMuManager.exe info -v <idx>` 的 `adb_port` 为准**
   （本次实例 1 = `16417`）。`adb devices` 里残留的旧端口连接是僵尸：命令能回，
   但注入的触摸会导致 MainActivity 被反复 relaunch（配置在 `finger`/`-touch` 间翻转）、
   界面退回主页。
3. **「深度」开关本体在文字标签下方**：标签 bounds `[1837,316]`、开关实际在 y≈400，
   uiautomator dump 拿不到开关节点，点标签不会切换。
4. **长按坐标别落在搜索框**：搜索框横向占满（y 330~427），过滤后首行在 y≈500；
   落在搜索框上会弹出文本选择菜单。
5. **已知未修**：`WebDebugBridge` 的 receiver 在 Activity 重建时报
  `IntentReceiverLeaked`（仅 debug 构建启用，`WebDebugBridge.kt:44` 注册后未注销）。

> **未做/待办**：#13 粘贴同名「移动」分支的设备验证；大目录深度搜索性能。

## 2026-12-07（深夜）｜MuMu 脚本自动拉起装 Calm 的实例 + PiP 真机验证

用户要求：`mumu-adb.ps1` 先探测，测不到就把「装了 Calm 的实例」拉起。

- **`scripts/mumu-adb.ps1` v3**：
  - 先探测（只认「装了 Calm 的实例」）：已连接设备 → 校验 `pm list packages` 含
    `com.example.calm`；进程端口 → 同样校验，不匹配则断开继续找。
  - 探测不到 → `mumu-cli control --vmindex <idx> launch`，逐个实例拉起并校验包，
    没装 Calm 的 **shutdown 掉再试下一个**，避免拉起游戏实例白占资源。
  - 记住上次成功的实例索引（`scripts/.mumu-calm-instance`，已 gitignore），下次优先；
    实测关闭实例后自动拉起实例 1（装 Calm）并连上 `127.0.0.1:5557`。
  - 修坑：`$ErrorActionPreference='Stop'` 会把 adb 的 `device not found`（stderr）
    当致命错误抛出，改为 `Continue` + `2>$null`。
- **PiP 真机验证（MuMu）**：网页播放 Big Buck Bunny → 浮出播放图标（bounds
  确认）→ 点图标拉起统一播放器（含下载键）→ 点画中画 → 退桌面 PiP 小窗继续播。
  补：PiP 态隐藏播放器自身控制栏，小窗只留视频画面（实测纯画面无 UI）。

### 踩的坑（记录）

1. **MuMu 多实例，Calm 只装在其中一个**：实例 0「雷索纳斯」是游戏实例，
   实例 1「MuMu安卓设备-1」才装了 Calm。脚本按默认索引 0 拉起会白等，
   必须**按包名校验**目标实例。
2. **`edit` 工具会丢 UTF-8 BOM**：改 `.ps1` 后 BOM 变成无 BOM，PowerShell 按 ANSI
   读中文乱码、语法爆掉。**改完必须用 .NET 重新写 UTF8 BOM**。
3. **MuMu 是模拟器，PiP 行为与真机有差异**：点 PiP 小窗不展开回 App；
   RemoteAction（播放/暂停/快退/快进）在模拟器没渲染出来，**需真机验证**。

> **未做/待办**：RemoteAction 控件真机验证；B 站移动版强制跳 App（站点反爬，
> 需桌面 UA 或嗅探直链绕过）；悬浮图标切标签后不自动清理。

## 2026-12-07（晚）｜定版 #9 小窗系统画中画（方案 A）

用户指示「#9」。按规划已选方案 A（`1ce4b01`）。

- **Manifest**：MainActivity 加 `supportsPictureInPicture` + configChanges 增补
  `smallestScreenSize`（PiP 态不重建 Activity、不丢状态）。
- **PiP 状态桥接**：新增 `PiPState`（进程级 Compose state `inPip`），MainActivity 在
  `onPictureInPictureModeChanged` 写回、退 PiP 清回调；CalmBrowserShell 直接读它触发重组。
- **小窗入口**：`FloatingVideoWindow` 底部加「画中画」按钮（仅 ExoPlayer 直链、Android 8+，
  embed 网页播放器不支持），`enterPictureInPicture` 用 PictureInPictureParams + runCatching 兜底。
  新增 `CalmIcons.PictureInPicture` 图标。
- **隐藏浏览器 chrome**：CalmBrowserShell 的 topBar/bottomBar 在 PiP 态不组合，只留内容区视频画面。

### 踩的坑（记录）

1. **`remember { mutableStateOf(PiPState.inPip) }` 是错的快照**：第一次这么写会让 PiP 状态
   只在首次组合时取一次、之后变化不触发重组。PiPState.inPip 本身已是 `mutableStateOf`，
   **直接读它**（不要用 remember 包）Compose 才会订阅并重组。删掉 remember 后正确。
2. **RemoteAction 播放暂停需要 BroadcastReceiver + MediaSession**：最初想挂 PiP 小窗的播放/暂停按钮，
   但 FloatingVideo 是「独立 ExoPlayer、刻意不走 CalmPlaybackService」，RemoteAction 只能靠
   BroadcastReceiver 转发，且要系统 drawable 资源——复杂度超出本批范围。**先交付核心
   「进入 PiP + 画面继续播 + 回来恢复」，RemoteAction 留待后续**（已在 commit + 代码注释写明）。

> **未做/待办**：#9 未真机回归（PiP 是系统级行为，必须真机验证「进入 PiP 画面继续播、
> 退 PiP 恢复浏览器、低版本不崩」三点）；PlaybackControls 的 RemoteAction 播放/暂停未接；
> 方案 B（WebView 回落）未做（规划里列为兜底备选，可后续补）。

## 2026-12-06（深夜）｜定版 #11 网页翻译第一档工程改进

用户指示「7」。按调研结论「不换引擎、只修工程」，落地第一档（`0f8625c`）。

- **P2 段落切碎**：重写 `translate_collect.js`——按逻辑段落收集块级元素（p/h1-h6/li/blockquote/td/th），
  用 `innerText` 取代 `childElementCount===0`（含 `<a>`/`<b>` 的段落不再被整段跳过）；排除
  nav/header/footer/aside/form/script/code 等噪音；去重（页头页脚重复文本）。
- **P1 逐条无上下文**：新增纯函数 `BatchText`，多段用 `\n%%\n` 罕见分隔符拼批、一次 translate 再拆回，
  前后段落互为上下文（沉浸式翻译同款）。
- **P3 硬上限**：150 段 → 2000 段；超长自动分批（每批 ≤4000 字符）。
- **P6 失败静默**：某批 translate 失败回落原文 + 状态栏「部分段落翻译失败 N 批」提示。
- 引擎不变（ML Kit 离线），不换依赖、不增体积。新增 `BatchTextTest` 覆盖批/拆/兜底。

### 踩的坑（记录）

1. **批内段数与原文对齐**：最初想在 `runTranslate` 里事后按 `batch.split(SEP)` 反推段数回填原文，
   但空段/拆分后空段会导致计数错位。改成 `Batch` 结构**在 batch() 时同时记录 sources**，拆回精确对齐。
   教训：批量合并类逻辑，元数据（段数/原文）要在「打包时」一起存，不要在「拆包时」反推。

> **未做/待办**：#11 未真机回归（段落切分与批量翻译是 WebView + ML Kit 真机行为，
> 需实测「含链接段落不再被跳过」「长文全量翻译」「失败可见」）；第二档（标题摘要注入/术语表/
> 流式注入/展示形态切换）留待后续。

## 2026-12-06（深夜）｜定版 #15 下载器解析热更新化（App 侧）

用户指示「15」。核心：让 YouTube/B站解析逻辑可热更新，站点改版不靠发版。

- **下载通道**：`DownloadManager.enqueueWithMeta`（透传 referer，脚本拿直链后原生下载、
  不经 base64）；`enqueueDownload` 委托它；`createTask` 加 referer 参数透传到 `persist`。
- **桥接**：`CalmBridge.enqueueDownloadAsync`（按 URL 入队）+ `fetchJsonAsync`（POST JSON，
  供 innertube）；`HttpBridge.postJson`（POST + 自定义 UA/Referer + Cookie + 大小上限）。
- **失败可见**：`ResourceSnifferSheet` YouTube/B站解析失败提示改「解析规则可能过期，去脚本
  市场检查更新」，并补了 B 站失败显示（原来 biliError 赋值但从不显示，静默）。
- **内置脚本**：`assets/js/youtube-resolver.user.js`（innertube VISIONOS）/ `bilibili-resolver.user.js`
  （view+playurl），公开 `__calmResolveYouTube/Bilibili` 与 `__calmResolveAndEnqueue*` 供 App 复用；
  Kotlin 解析器保留为回退路径。

### 踩的坑（记录）

1. **`HttpBridge.postJson` 表达式体 + `return` 冲突**：`fun f(...): X = try { ... return ... }`
   里 `return` 报「Returns are prohibited for functions with an expression body」，要改块体 `{ ... }`。
   与前面 when 分支、import 误删是同一类「Kotlin 语法细节」错误，已累计三次，说明我对 Kotlin 的
   「表达式体 vs 块体」「when 分支多语句」这类边界要更谨慎。

> **未做/待办**：
> 1. 脚本只在 `assets/js/` 本地内置，**尚未推到 `calm-scripts` 仓库的 scripts.json 清单**（仓库外操作），
>    脚本市场「热更新分发」的闭环还差这一环（发版时需把两个 .user.js 上传 + 更新清单）。
> 2. `fetchJsonAsync`/`enqueueDownloadAsync` 桥接是真机网络，**未真机回归**（YouTube innertube 可能
>    仍需 visitorData/cookie 才能过 bot 校验，脚本与内置解析器共用这套复杂度）。
> 3. 规划里的「设置开关：优先脚本解析」未做——当前是「脚本可选、内置解析器为主」，需要时再加开关。

## 2026-12-06（深夜）｜定版 #14 第 1 批：书标识改内容指纹 + 全文搜索

用户指示「补完超期清理后开始阅读器」。先补 #13 超期清理接线（`9cae076`），再 #14（`6036452` R6 / `966bd60` R1）。

### R6 书标识从路径改为内容指纹（`6036452`）

- 新增 `reader/BookFingerprint.kt`：`SHA-1(文件大小 8B 大端 + 首 4KB + 尾 4KB)`，
  改名/移动/拷贝不丢进度与书签；目录（漫画）无法哈希返回空串、回退 path。纯 JVM 可测。
- `ShelfBook` 加 `bookId` 字段（encode/decode 用 `optString` 向后兼容老数据零迁移）。
- `BookshelfStore` 四个写入口（addBook/removeBook/updateProgress/replaceAll）改为
  「同一本书」匹配：bookId 命中优先、任一为空回退 path；addBook/replaceAll 惰性回填指纹。
- `ReaderMarks.keyOfPath`：书签 key 从路径 sha1 改为内容指纹 sha1（keyOf 保留，语义收敛）；
  `DataBackup` 导出/导入、`NovelReaderScreen` 恢复段内位置同步改用 bookId 匹配。
- `CloudSync` 无需单独改（它走 DataBackup 同一套 JSON + `replaceAll` 合并，已继承 bookId 语义）。

### R1 阅读器全文搜索（`966bd60`）

- 新增 `reader/FullTextSearch.kt`：全书搜索（逐章取正文按行切段、大小写不敏感、上限 200 可配、
  snippet 前后各 24 字截断）+ 当前章节搜索。TXT 大文件走 `ChapterProvider` 惰性 `loadTxtChapter`。
- 可取消：搜索放 `LaunchedEffect(query)` 里，改词/关面板自动取消；TXT 逐章读在 `withContext(IO)` 内。
- `NovelReaderScreen` 顶部栏加搜索按钮 + `SearchPanel`（当前章节跳段 + 全书命中列表点击跳章定位）。

### 踩的坑（记录）

1. **`ensureActive()` 的 receiver 问题**：`kotlinx.coroutines.ensureActive` 是 `CoroutineContext` /
   `CoroutineScope` 的扩展，裸调 `ensureActive()` 报 `Unresolved reference`；加 receiver 后又因
   `ChapterProvider.content` 是**非 suspend** 接口而无法调 suspend 的 `currentCoroutineContext()`。
   最终结论：**同步 IO 的取消靠外层 `withContext` + `LaunchedEffect` 保证**（改词即取消整段 withContext），
   不需要也不应该逐章 `ensureActive`——`loadTxtChapter` 本身是同步函数，单章很快。
2. **编辑大文件又误删相邻行**：改 `showSettings` 那处时把 `ReaderStyleSheet(` 一行带掉，编译报错才回看。
   与 #13 时「删 import 连带删 Color」是同一类错误——**改动后通读上下文**。

> **未做/待办**：#14 的 UI 未真机回归（搜索面板 / 改名后进度不丢需真机验证）；
> R7（书签 charOffset）、R9（200 上限）属第 2 批，未做。

## 2026-12-06（深夜）｜定版清单 #10 + #13 落地（密码库零风险两件 + 文件管理第 1 批）

用户指示「做 13-10」，按安全优先顺序先 #10 后 #13，共三个 commit（`145c596` / `7620e3a`）。

### #10 密码库零风险两件（`145c596`）

- **M2 备份排除**：`backup_rules.xml` / `data_extraction_rules.xml` 原是 Android Studio 的**空模板占位**
  （只有注释、无规则），且 manifest 根本没挂 `fullBackupContent` / `dataExtractionRules` 两个属性。
  本次填了真实排除规则（`calm_vault.enc` + `calm_vault_prefs.xml`）+ manifest 接线。
  → 修复「换机恢复后 Keystore 密钥不存在、库永久打不开」的隐患。
- **L1 尝试限制**：新增纯函数 `vault/MasterLockPolicy.kt`（第 5/10/20 次失败分别冻结 1s/5s/30s，封顶）。
  `verifyMasterPassword` 在冻结期内直接拒绝比对哈希、成功清零；解锁失败提示剩余秒数。
  **不碰 AGENTS.md 禁区 `VaultCryptoManager.kt`**（加密核心零改动）。
- 新增 `MasterLockPolicyTest` 覆盖阈值 + 取整。

### #13 文件管理第 1 批（`7620e3a`）

- **回收站 F2**：新增 `files/TrashStore.kt`，删除从 `deleteRecursively` 永久删除改为**软删除**
  （移到 `filesDir/.trash/<id>_<原名>` + DataStore 索引）。跨文件系统走「复制+删除」降级（回收站在内部存储、
  源在外部存储，rename 不可靠）；还原原路径被占用时自动 `uniqueChild` 改名；保留 30 天可配、
  `purgeExpired` 超期清理。删除确认框加「彻底删除（不进回收站）」勾选；「更多」菜单加回收站入口
  （还原/彻底删除/清空/占用统计）。
- **全盘搜索 F1**：搜索框加「深度」开关，开启后递归扫当前目录及子目录；`LaunchedEffect` 键变更
  自动取消上一次扫描（可取消，满足「退出即停」）；500 条上限 + 截断提示；跳过 `.trash` 等点开头目录。
  `deepSearch` 抽成 internal 供单测。
- **冲突策略 F6**：粘贴遇同名改弹五选（覆盖/跳过/重命名/全部覆盖/全部跳过），不再静默改名；
  `pasteFile` 加 `conflict` 参数（默认 `RENAME` 向后兼容），SKIP 返回 true 表示「主动跳过≠失败」。
- 新增 `FileSearchTest` 覆盖递归/忽略大小写/跳点目录/上限截断。

### 踩的坑（记下来避免重犯）

1. **when 分支里 `if(...); expr` 不合法**：Kotlin 的 when 分支要写多语句用块体 `{ }`，不能写
   `if (x) f(); y` 这种分号串联——`Expecting an element` 编译错误。需改 `{ if (x) f(); y }`。
2. **编辑大文件时误删相邻 import**：改 import 区时把 `androidx.compose.ui.graphics.Color` 连带给删了，
   编译前用 read 复查 import 区才发现。教训：改动 import 块后回看有没有把相邻行一起带走。
3. **`@Composable` 里「无意义 no-op」是自己的插入噪声**：写 TrashScreen 时误留 `busy = false // no-op`，
   `busy` 根本不在该作用域。写完要通读一遍找这种残留。

> **未做/待办**：#13 的 UI 未真机回归（MuMu 本会话未上线）；TrashStore 的 `purgeExpired`
> 尚未接入启动清理（需在 CalmApp.onCreate 挂一次）；#13 第 2 批（SAF 回退栈 / 分类扫描加深+缓存 /
> 多标签）留待后续。

## 2026-12-06（晚）｜远程配置通道落地（定版 #2）

`docs/planning/Calm-后续规划-2026-12-06.md` 章节十五「必须做」第 4 项，由 V4 Pro 执行。

- **新增 `core/RemoteConfig.kt`**：拉 `calm-scripts` 仓库根的 `config.json`，三级 URL 回退
  （GitHub Pages → jsDelivr → raw.githubusercontent，复用 ScriptMarket 的镜像主机模式）；
  DataStore 缓存（key `remote_config_json`），启动先载缓存、后台刷新；解析**单字段容错**
  （某字段缺失/类型错只回退该字段内置默认，不整体丢弃；只有整段不是 JSON 才抛、逐级换源）；
  全失败返回 null，消费方静默用内置值（红线：拉取失败不弹错误）。
- **四路消费方接线**：
  1. `GithubDirect`：`mirrorTemplate` 改为「用户手填 > 远程首镜像 > 内置 `ghfast.top`」，
     getter 空值语义变化；`init(context)` 注入 `appContext` 并把**生效**模板推给 `NetworkClient`。
  2. `RssHubConfig`：新增 `effectiveInstances(context)`（远程优先 + 内置兜底去重），
     替换 3 处 `PUBLIC_INSTANCES` 展示 + `fetchFeedWithFallback` 的容错重试列表。
  3. `AdBlockRulesDialog`：`presetSources` 追加远程 `adblockSources` 候选（URL 去重）。
  4. `YouTubeResolver`/`BilibiliResolver`：入口读 `featureFlags["youtubeDownload"/"bilibiliDownload"]`，
     显式 false 才拦截（缺省允许），抛「该功能暂不可用（服务调整中）」。
- **单测 `RemoteConfigTest`**：覆盖 parse 容错 / 空列表回退 / 非法 JSON 抛 / encode-decode 往返 / notice 可空。verify-gate -All 通过。
- **踩坑**：① 一开始 `current()` 冷路径用 `runBlocking{ first() }` 读 DataStore，有卡主线程风险——
  改成 `cached == null` 直接回退纯默认（`initRemoteConfig` 在 CalmApp.onCreate 已尽早填充 `cached`，正常流程零阻塞）。
  ② 扩展函数 `CoroutineScope.initRemoteConfig(context)` 被我误当两参数函数调成 `initRemoteConfig(appScope, this)`，编译报 unresolved——
  应为 `appScope.initRemoteConfig(this)` 并补 import。③ 多消费方无 Context 时怎么取配置的取舍：给 `RemoteConfig` 加 `appContext` 单例注入 + `currentOrDefault()`。

> **未做**：远程端 `config.json` 尚未在 calm-scripts 仓库落地（B3 部分）——本仓库只改客户端；
> 发版时才需要把远程文件推到 GitHub Pages/jsDelivr/raw，属仓库外操作。featureFlags 关闭提示文案
> 目前是「服务调整中」通用话术，未细分 bilibili/YouTube。

## 2026-12-06（傍晚）｜脚本大文件分块保存：`CalmBridge.saveFileChunkAsync`

背景：给「小说/漫画下载」脚本加 ArtSee 设定集（artsee.cc）整本下载（ZIP/PDF，427 页 ≈95MB）。PC 浏览器验证通过后，MuMu 端到端一点「开始下载」**必崩**——
`CalmBridge.saveFile` 里 `Base64.decode` 一次性申请 127MB（base64 字符串 + 解码数组约 3 倍体积），在 201MB 堆上限上 OOM，崩在 `calm-bridge-io` 线程直接杀进程。
PC 测不出来（桌面走 Blob 下载兜底，不过桥），**这正是必须过一遍 MuMu 的原因**。

- **改法**：`CalmWebViewContainer.kt` 的 `CalmBridge` 新增 `saveFileChunkAsync(callbackId, filename, mimeType, base64, chunkIndex, isLast)`：
  `chunkIndex=0` 覆盖建文件，之后 `RandomAccessFile` 追加；`isLast` 时才做媒体库扫描 + 下载中心登记（与 `saveFile` 一致）。旧 `saveFile(Async)` 不动。
- **脚本侧**（calm-scripts `linovelib-downloader.user.js` v0.9.0）：base64 >4MB 时自动切 8MB/块（4 字符对齐，padding 只可能出现在末块）串行逐块传；小文件仍走 `saveFileAsync`。
- **验证**：MuMu 上 ZIP 427/427 成功，sha256 与 PC 产物完全一致；PDF 427 页结构有效（仅 2 页 canvas 转码页因设备编码器不同而字节不同）；全程无新增崩溃。
- **测试中踩的坑**：① 脚本公共目录是 `Download/Documents`（不是中文「文档」），grep 错目录一度以为没落盘；② Git Bash 下 `adb pull /sdcard/...` 路径会被 MSYS 改写成 `C:/Program Files/Git/sdcard/...`，要加 `MSYS_NO_PATHCONV=1`。

**顺带发现、未修**：同一轮测试里出现一次与下载无关的主线程崩溃 `IllegalStateException: The specified child already has a parent`（`CalmWebViewContainer.kt:330` `container.addView(web, …)`），触发场景是从带面板的页面返回/重建容器。属既有的 WebView 复用竞态，待单独处理。

## 2026-12-06（晚）｜交互审计收尾：四段清完剩余项

用户要求「剩下的再分几个段，逐步做完」，按 A/B/C/D 四段推进，每段独立编译+单测+commit：
`255f991`（A）/ `59b0d2d`（B）/ `8fb338a`（C）/ `528306d`（D），全程单测全绿。

- **A 段·增删不对等**：AI 配置新增「清除」（`AiAssistantManager.clearConfig`）；备份文件可删；TTS 网络源可删（正在用则退回系统默认）；RSSHub 实例可「恢复默认」；书签星标已收藏时点击改为移除；书签「同步到主页」可取消（`removeQuickSite`）。
- **B 段·状态不可见**：AI 面板常驻「当前：服务商/模型」；RSS 顶栏常驻当前实例；听书图标下标注当前朗读源（系统/第三方/网络）；桌面版 UA 模式在网址胶囊上显示「桌面」角标。
- **C 段·反馈与衔接**：RSS 两条添加路径补提示并**自动拉取**；GitHub「保存模板」补 Toast；资源嗅探标题栏常驻「已入队 N」；AI 保存后**自动测连通性**。
- **D 段·漫画跳页**：控制栏内加底部进度条，条漫/页漫都支持直接跳页（`jumpTarget` 驱动 LazyList.scrollToItem / Pager.scrollToPage）。

**未做（有意保留）**：RSS accessKey 单独可改（需改订阅源数据模型，收益低风险高，留待后续）；报告 #七 里仍属空壳或需产品决策的项（标签滑动关闭、PDF 渲染倍率、embed 控制条、小窗缩放等）。

**同一坑复发一次**：`BackupDialog` 里用 `androidx.compose.material.icons.Icons.Default.Delete` 全限定引用编译不过（该包只认导入的 `Icons`），改为顶部 `import androidx.compose.material.icons.Icons` + `import ...filled.Delete`。

## 2026-12-06（下午）｜交互审计后续批次：二次确认 / 找不到 / 密度失衡 / P2 择要

承接同日上午的 P0 与数据风险批次。用户按「每类做完就停下汇报」推进，四个 commit（`dc633e1` / `b9d7609` + `5464707` / `200e438` / `48cd3c5`），单测全程全绿。

- **P1 二次确认（`dc633e1`）**：油猴脚本删除、操作日志清空、书签删除、RSS 删源（那个 24dp 的 × 太易误触）全部补确认框。至此报告 #四 的 7 处二次确认 7/7 完成。
- **P1 找不到（`b9d7609`）**：设置页「备份与恢复/恢复数据」正名为「导出备份/导入备份」；油猴脚本点击改为预填源码的编辑框（新增 `UserscriptManager.updateScript`，改名也能替换掉旧条目）；主页快捷条加「历史」；EPUB 原版顶栏补对称「纯文本」按钮；脚本市场已安装项加卸载（安装时记录 `userscriptId`，老数据按名字兜底）；AI 入口由纯图标改图标+文字；文件长按菜单对压缩包直接给解压；书签面板加「添加划线」。
  - **一处偏离报告建议**：报告说「密码库导出两处入口→统一到密码库内」。但设置页那个入口还带 JSON/CSV 明文导出，直接删会丢能力，故**先把它移进密码库菜单再删设置页入口**（`5464707`）。入口统一了，功能没缩水。
- **P1 密度失衡（`200e438`）**：网页三点菜单从 16+ 项平铺分成「页面工具/脚本与拦截」两组，广告屏蔽与规则管理合并（本就是同一个对话框）；底部抽屉去掉与设置页重复的「操作日志」；播放器底栏把快退/快进/倍速/投屏收进「⋯」；下载中心与文件管理多选栏各拆两行；小说底栏把听书开关与设置合并为单击/长按。
  - `combinedClickable` 需 `ExperimentalFoundationApi`，已补 `@OptIn`，否则编译报错。
- **P2 择要（`48cd3c5`）**：进度条拖动期间暂停 500ms 轮询回写（原来拖到一半被旧位置顶回）；小窗销毁还原窗口亮度（原来会把整机亮度永久改掉）；关掉最后一个标签自动补空白页（原来 `currentTab=null` 后底栏全灰、只能靠主页键绕出）；重复加书签提示「已更新」；**补渲染下载→书架的一键入架提示**（`shelfCandidates` 原实现只计算不渲染，提示从未出现过）；顶栏显示当前限速档位；清掉底部抽屉 4 个未使用变量。

**踩的坑**：给 `FloatingVideoWindow` 加亮度还原时，把 `originalBrightness` 声明放在了引用的 DisposableEffect 之后，且移动代码时连带复制了 `offsetX/offsetY` 造成重复声明——两次编译失败。教训：Compose 里局部 `var` 的声明顺序就是作用域，DisposableEffect 引用它必须先声明；大段移动要复核有没有把手边的相邻变量一起带走。

**未做**：真机回归（MuMu 会话内始终未上线）；报告 #七 P2 里剩余的低价值项（投屏/解码空壳按钮、embed 控制条、小窗无缩放、FilePicker 搜索排序、PDF 渲染倍率、嗅探全选语义、标签滑动关闭等）仍保持待办，未在本次动。

## 2026-12-06｜交互体验审计修复（P0 13 处 + 数据风险 + 自动续章 + P2 选做）

依据 `docs/audit/Calm-交互体验审计报告.md`（两轮静态扫描）。用户决策：范围 = P0 全部 + 第二批数据风险 + 自动续章 + 少量 P2；密码库延迟 1 分钟锁定；自动续章给开关默认开；关键 P0 先复现再修；P2 顺带低风险。执行计划见 `docs/audit/Calm-交互审计-修复执行计划-2026-12-06.md`。

三个 commit，`./gradlew :app:testDebugUnitTest` 全程全绿：

- **第一批（安全/核心）**：密码库切后台延迟 60s 锁定（改用仓库 Compose 状态触发重组——原 `remember` 快照导致 `ON_STOP` 重置后 UI 仍不锁）；AI 设置保存后回灌父面板 `config`（修首次配置后仍判未配置）；底部五键栏覆盖层打开时 Home/返回优先关覆盖层、前进禁用（不再作用到底下隐藏网页）；清晰度按真实 `format.height` 排序 + `lowerQualityThan` 取真实较低一档（原 `firstOrNull` 恒取最高、排序把 bitrate 拼进数字把 4K 判最低）。
- **第二批（数据/明显错误）**：PDF 改走 `PdfViewerOverlay`；删除书架/下载记录默认不勾选删本地文件；密码库删除条目/覆盖导入补二次确认；小说音量键补挂 `ReaderShortcutsActiveMarker`（原 collect 是死代码）；漫画放大后单指平移从缩放分支拆出并消费手势；RSS 刷新当前选中源并高亮；文件管理嵌入态隐藏无效返回键；保活面板 `ON_RESUME` 刷新无障碍/电池状态；EPUB 原版退出回传章节号；阅读模式滚动到底自动续章（排版设置内开关，默认开）。
- **P2 选做**：翻译默认改 `auto`；下载中心「已完成」标签隐藏「+」；AI 清空对话加确认。
- **追加（同日，用户点名）**：设置 → 播放 新增「清晰度优先」策略——`自动 / 清晰度优先 / 省流优先 / 流畅度优先`，持久化后播放器解析出多码率时按策略默认选轨（`pickQualityByPolicy` 用真实 `height`+`bitrate`），播放器内仍可临时手动切换「自动/具体档位」；备份导出/恢复包含该设置。保留「自动」为默认，避免突然改变原有 ABR 自适应行为。

**踩的坑**：`./gradlew` 在 workspace 沙箱下写 `~/.gradle` 锁文件被拒（`FileNotFoundException: 拒绝访问`），需提权到 danger-full-access。本会话 MuMu 未在线，真机回归待补；P0 以逐行读源码复现，13 处根因全部与报告一致、无误报。

## 2026-12-05｜P0 多选真机验证 + 批次 2/3 执行（Store 迁移 / JS 迁 assets）

承接 HANDOFF 第二节。三个 commit，单测 77 例全程全绿。

### `ac46ccd` · 分类页删除/移动后列表不刷新（验证 P0 时发现的新缺陷）

P0 多选修复（`ef00486`）本次在真机 `dc513474`（Xiaomi 23127PN0CC / Android 16）验证通过：
分类页长按→「多选」→ 操作栏与勾选正常，点第二项变「已选 2 项」，删除确认框标题「删除 2 项」，
磁盘上文件确实消失，目录浏览分支回归也正常。

**但验证删除时暴露出连带缺陷**：文件已从磁盘删除，列表仍显示「0 B · 1970-01-01」的幽灵条目，
分类计数不减。根因是两套刷新信号不通：`refreshTick++` 只驱动目录分支的
`LaunchedEffect(currentDir, sortMode, query, refreshTick)` 重读 `entries`，
而分类页的 `categoryFiles` 只在 `openCategory()` 被点击时扫一次。

改法：`openCategory()` 只负责切 `browseMode`；新增
`LaunchedEffect(browseMode, refreshTick)` 在分类模式下重扫，与目录分支共用同一套刷新信号；
重扫后把 `selected` 收敛到仍存在的文件，避免残留已删除路径。

**这印证了 HANDOFF #七第 2 条**（「`selected` 赋值成功 ≠ UI 会变」）的推广版本：
**刷新信号成功 ≠ 当前分支会重绘**。`ef00486` 修的是「操作栏没接到分类分支」，
这次是「刷新信号没接到分类分支」，同一类缺陷的第二次实例。

**踩的坑（记下来避免重犯）**：用 `adb shell input tap` 复测时，我按截图的**显示比例**
算坐标（900×2000），而实际屏幕是 **1200×2670**，导致连续七八次点到错误位置
（误进「音频」分类、误触「视频不支持」对话框、误点到 `.bd` 私有目录）。
**先 `wm size` 拿真实分辨率，或用 `uiautomator dump` 的 bounds，不要凭截图目测。**
另：长按必须用 `input swipe x y x y 1200`（起止同点 + 长时长），
`input tap` 不会触发 `combinedClickable` 的 onLongClick。

**验证数据**：删除前 137 项 → 删除 2 个 → 135 项，无幽灵行，操作栏自动收起。
测试用的两个 mp4 删后已从 `/data/local/tmp` 备份恢复（该目录在扫描范围外，
避免备份本身被分类扫描计入——第一次验证就是因为把备份放在 `/sdcard/Calm/_p0bak`
导致计数从 137 变 139，误判成还没修好）。

### `bbb3266` · 批次 2：剩 3 处手写 JSON 列表迁到 `JsonListStore`

按 `specs/SPEC-1-store-migration.md`，主体由 `hy4flash-free`（0.00×）执行，我复核 diff。

- `plugins/RssReaderScreen.kt` `RssSourceStore` —— 元素是裸 URL 字符串，用单字段 Map
  包一层 `{"url":...}`（`JsonListStore` 的 encode 必须返回 JSONObject）。
- `plugins/ScriptMarket.kt` `installedStore` —— **顺带修正一处既有缺陷**：
  原 `installedFlow` 用 `getString("id")`，缺字段抛异常被外层 `runCatching` 吞掉，
  结果是**整份记录变空**；`JsonListStore.decodeArray` 是单条容错，坏一条只跳过该条。
  这是行为改进，已在代码注释里写明，别当成 bug 回滚。
- `reader/BookshelfScreen.kt` `BookshelfStore` —— 最麻烦的一处：
  `encode`/`decode` 必须保持 public 且签名不变（`core/DataBackup.kt:188-189` 依赖），
  `replaceAll` 的进度合并比较式 `lastChapter*100000 + lastPosition` 一字未改，
  `ShelfBook` 6 个字段名与默认值未变。

三个 `KEY_*` 常量已删，未新增任何依赖。

### `a950c7d` · 批次 3：12 个 JS 常量迁到 `assets/js/`

按 `specs/SPEC-2-js-assets-migration.md`，同样由 `hy4flash-free` 执行。

- `core/Assets.kt` 纯新增 `loadJsCached` + `ConcurrentHashMap` 缓存，原 `loadJs` 未动。
  **缓存是必须的**：`video_poll.js` 每 2 秒执行一次，不缓存等于每 2 秒一次磁盘 IO。
- 12 个 JS 从 `specs/_jsgen/` 原样复制，SHA256 逐个比对一致，
  未手改任何转义（含 `link_capture_hook.js` 里的 `\$`）。
- 删 13 个 Kotlin 常量声明（含 `WebComicModeSheet` 的 `COMIC_SCAN_JS` 别名），
  7 个文件共 12 处调用点改为 `Assets.loadJsCached(...)`。
- **前缀规则**：只有 `injectInputHook` 走 `loadUrl`，需要 `"javascript:" +` 前缀；
  其余 12 处走 `evaluateJavascript`，一律不加。

**两处与 spec 原文的偏差（我确认可接受）**：
1. spec #3.5 期望 12 处调用，实际 13 处 —— 因为 #2.4 和 #2.5 都要求读 `image_scan.js`
   （抓图与漫画扫图共用同一脚本）。按逐文件指令执行是对的，是 spec 自身的计数算错了。
2. `ResourceSnifferSheet.kt` / `WebReaderModeSheet.kt` 原为 `w/mixed` 行尾，
   被 edit 工具规范化为 `w/crlf` 与 `w/lf`。已核对 diff 仅 2 增 20 删 / 2 增 19 删，
   无全文件重写，内容正确。

### 子代理策略：配置这次生效了

HANDOFF #三 记的 `subagent-model-selection-settings` 本会话验证有效：
`list_subagent_models(provider="workbuddy")` 返回 `hy4flash-free` 与 `deepseek-v4.1-flash`，
派子代理时指定 `model="hy4flash-free"` 成功执行，未报 `not allowed for this Session`。
**确认了「策略在 `agent/created` 时写入会话、不追溯已存在会话」的判断是对的。**

两个子代理并行跑，**文件集合完全不相交**（Store 3 个文件 vs JS 7 个文件），
所以没有用 worktree 隔离也没冲突。告诉了它们各自的文件边界、以及
「gradlew 打印 Waiting to acquire exclusive lock 要等，不要杀」。
两个都正确遵守了「不许 git 操作」。

---

## 2026-12-05｜缺陷登记：文件管理器内多选文件失败（用户实测，待复现定位）

**提出**：用户真机（Xiaomi 23127PN0CC / Android 16）实测反馈「文件管理器内多选文件失败」。
采集告警时真机已断开 USB（`adb: device 'dc513474' not found`），**尚未复现**，先按代码静态分析登记。

**当前多选机制**（`files/FileManagerScreen.kt`）：

| 环节 | 代码 | 说明 |
|---|---|---|
| 状态 | `selected: Set<String>`（:84） | 以绝对路径为键 |
| 进入多选 | 长按文件 → 操作菜单「多选」（:1502）→ `selected = setOf(target)`（:676） | **只能从长按菜单进** |
| 点击分流 | `if (selected.isNotEmpty())` 切换勾选，否则 `dispatch()`（:547） | |
| 长按分流 | `if (selected.isEmpty()) actionTarget = file`（:557） | **多选态下长按被吞** |
| 操作栏 | 已选 N 项 / 全选 / 复制 / 移动 / 删除 / 压缩 / 取消（:458-513） | |

**静态阅读发现的可疑点**（按可能性排序，待真机验证）：

1. **多选态下长按无响应**：:557 的判断让长按只在「没选中任何东西」时生效。
   如果用户习惯是「长按进入多选」然后再长按追加，第二次长按不会有任何反应，观感就是「多选失败」。
2. **`selectedFiles()` 的兜底分支**（:106）：
   `selected.mapNotNull { entries.firstOrNull {...} ?: File(path) }` —— 若 `entries` 因刷新/搜索过滤变化，
   会构造出 `File(path)` 对象；批量动作（删除/压缩/复制）拿到的是**不存在的路径**时，各自 `runCatching` 里静默失败。
3. **全选只覆盖当前列表**（:474）：分类聚合列表与目录浏览的 `entries` 语义不同，全选后计数可能对不上。

**下一步**：真机重连后按以下步骤复现，拿到具体失败点再改：
1. 长按文件 A → 菜单「多选」→ 顶部应出现「已选 1 项」
2. 点文件 B → 应变「已选 2 项」且 B 有勾选图标
3. 分别试「复制 / 移动 / 删除 / 压缩」，看哪一步失败、toast 是什么

已写入 `TASKS.md #二·五 B1`。**本次未改任何代码**。
## 2026-12-05｜重构批次 5/6：HttpBridge 合并、容器协程域结构化、重试循环合并

承接同日的 Code Review 重构（前 4 批见下方条目）。三个 commit。

### `10563a1` · `browser/HttpBridge.kt`（方案 E）+ 容器协程域（问题 5b）

**HttpBridge**：`CalmWebViewContainer` 里 `fetchHtml` 与 `httpGetBase64` 是两份几乎逐行的 `HttpURLConnection` 实现，
差别只有四项（Cookie / UA / 上限 10MB vs 20MB / 超时 30s vs 60s + 关 keep-alive）。合并后两个入口各 3 行。
**错误通道保持 `"ERR:" + reason`**——评审文档建议改 `Result`，但那会破坏已发布油猴脚本对 `"ERR:"` 前缀的判断，
不采纳；内部用 `BridgeOutcome` 传递。新增 `HttpBridgeTest`（5 例，覆盖非法地址/非 http/超长/不抛异常/UA 常量）。

**容器协程域**：视频轮询原先是自己 `containerScope.launch { while (pollWeb.parent != null) }`，
靠 UI 树状态推断协程该不该活（漏一次 `removeView` 就永久 2 秒醒一次）。改为 `LaunchedEffect`，随 composition 取消；
`containerScope` 由不可变 `val` 改为组合期指向 `rememberCoroutineScope()` 的可替换槽位。

### `9a86574` · 三处重试循环合并（方案 G）+ 分段收尾加固

`downloadSegmentToFile`(20 次) / `downloadSingleStream`(10) / `downloadSingleFileTo`(10) 三段
while+catch+delay 除上限与标签外逐字相同 → 一个 `withRetry(maxAttempts, label)`，block 收到尝试序号
（分段用它做镜像轮换）。

**排查中发现的三个真实缺陷**（都是这次才暴露，不是重构引入的）：

1. **分段池把残文件当完成**：分段用 `launch + join()`，而 `join()` 只等待、**不重抛子协程异常**。
   子协程抛 `PAUSE_REQUESTED` 或重试耗尽后，流程照样走到「全部分段完成」分支，把暂停中/没下满的任务标成 COMPLETED。
   现在 join 后做两道检查：有暂停信号 → 抛 PAUSE_REQUESTED；没暂停但 `downloadedSum < total` → 抛 IOException。
2. **暂停后心跳把状态覆盖回下载中**：进度 flusher 每 600ms 读实体再 `@Update` 全字段写回，暂停信号到达后它仍在跑。
   现在 flusher 每轮先看 `isPauseRequested`，命中即退出；并新增 `DownloadDao.updateStatus(id, status)` 定向 SQL 做终态保底。
3. **Worker 自行清除暂停意图**：`doWork` 开头无条件 `clearPause(id)`，用户点暂停后 Worker 若因重试重启，
   会清掉信号继续下完并 SUCCESS。现在暂停意图只在「新建任务」与「点继续」两处清除。

### 我踩的坑（重要）

排查"暂停不落库"时，我反复在数据库上验证，读了十几次 — **实际是我把 `STATUS_PAUSED = 2` 当成"下载中"了**
（`DownloadEntity` 里 `WAITING=0 / DOWNLOADING=1 / PAUSED=2 / FAILED=3 / COMPLETED=4`）。
**读状态字段前先看常量表**，别凭数字印象判断。另外 `adb exec-out` 拉 Room 库要同时拉 `-wal`/`-shm`，
否则读到的是旧快照。

**验证**：77 单测全绿 + assembleDebug 成功；MuMu 复测直链下载 / 暂停（DB 落 `PAUSED` 且进度保留）/
继续 / m3u8 / metalink 全部正常。

## 2026-12-05｜MuMu 回归：发现并修复 2 个下载真实缺陷（暂停失效 / m3u8 必然失败）

**背景**：前三批重构只过了单测与编译，未在设备上跑过。按要求先在 MuMu（`127.0.0.1:16416`）回归，
真机等指令。搭了本地 HTTP 测试服务（`server.py`：Range 续传、20KB/s 慢速流、m3u8、metalink、HTML 页面），
装 debug 包后用 `uiautomator dump` + 截图逐项验证。

### 回归结果

| 项 | 结果 |
|---|---|
| 冷启动、主页、下载中心 | ✅ 正常 |
| 直链下载 → 落 `Download/Videos/` → 「已完成」 | ✅ 154916 字节一致 |
| **暂停 / 继续** | ❌→✅ **发现缺陷并修复** |
| **m3u8 下载** | ❌→✅ **发现缺陷并修复** |
| metalink 展开（2 镜像） | ✅ 文件名取自 metalink，大小一致 |
| 外部 Intent：video / web / ebook | ✅ 三条分支各自命中（播放器 / 浏览器 / 阅读器） |
| 文件管理器 `.mpd` | ✅ 归「视频」分类 + 视频图标，点击给「暂不支持打开」 |

### 缺陷 1：暂停后 UI 卡「下载中」且无法继续（`05550ec`）

**现象**：点「暂停」后字节确实不再增长（WorkManager 日志 `was cancelled`），但下载中心仍显示
「13% · 下载中」，按钮还是「暂停」，点不到「继续」。重装后读 DB 确认 `status=2(DOWNLOADING)`。

**根因（两个叠加）**
1. `pauseDownload` 用 `cancelUniqueWork` 取消 Worker。协程取消会在挂起点抛 `CancellationException`，
   而 `doWork` 只 `catch (e: Exception)`，**状态回落那段根本不执行**；
2. 被取消的 Worker 在 WorkManager 里是「失败」语义，`ExistingWorkPolicy.KEEP` 重新入队会被忽略。
   另外读循环用的是基类 `ListenableWorker.isStopped`，它只反映「被 WorkManager 停掉」，
   看不到「用户点了暂停」。

**修复**：新增进程内暂停信号 `CalmDownloadWorker.requestPause/clearPause`；
`isPauseRequested = pauseRequested || pauseSignals.contains(id) || isStopped`；
读循环/重试/并发闸全部改用它；暂停不再 cancel Worker（信号到达 → 抛 `PAUSE_REQUESTED` → 正常收尾落 PAUSED）；
暂停/失败改为 `paused ? Result.success() : Result.failure()`；排队中被暂停也落 PAUSED。

### 缺陷 2：单层 m3u8 必然失败（`71c3087`）

**现象**：`失败：stream.m3u8.mp4 — Expected URL scheme 'http' or 'https' but no scheme was found for #EXTM3...`

**根因**：`downloadTo()` 把 `resolveMediaPlaylist()` 的**返回值（清单文本）**当 **URL** 用。
清单含 `#EXT-X-STREAM-INF` 时递归返回的恰好是子列表 URL，所以碰巧能用；
普通单层清单（绝大多数）直接返回文本 → 切片相对 URI 无从解析 → 必然失败。
顺带修了两个状态问题：worker 完成 m3u8 后没写 `liveProgress`（UI 显示 `0B/0B · 下载中`）；
下载中心无条件用 worker 内存表覆盖，残留项会把「已完成」盖回「下载中」。

### 环境坑（记下来）

- MuMu 实例 1 的 adb 端口是 **16416**（不是文档里的 16384）；`MuMuManager.exe control -v 1 launch` 启动。
- 模拟器访问宿主机 HTTP 服务用 **`10.0.2.2`**。
- 仓库源码**行尾不统一**（`CalmDownloadWorker.kt` 是 CRLF，`M3u8Downloader.kt`/`FileTypes.kt` 是 LF），
  脚本按行/按子串改之前先 `git ls-files --eol`，并带锚点与替换计数断言。
- `adb shell screencap -p` 重定向到文件会被 CRLF 污染导致 PNG 损坏；改用 `screencap` 落盘再 `pull`。
- 读设备 Room 库要用 `adb exec-out run-as ... cat` 拉**主库 + -wal + -shm** 三个文件，否则读到旧数据。

## 2026-12-05｜重构补充：KDoc 反引号 + CalmDownloadWorker 三处去重（第 4 批）

承接同日的前三批（见下一条）。两个 commit：

1. `91c352e` **FileTypes.kt KDoc 反引号**
   `[video]` / `[playable]` 是 dokka 会当「未解析链接」处理的**交叉引用**，不是 Markdown 链接。改成 `` `video` `` 后不再被判为坏链接。
   这一处由本地 **qwen3-coder:30b** 改的，人工逐字比对后才落盘（30b 会把缩进弄丢、把反引号加成双份，第一遍校验 FAIL，加了「必须以 ` * ` 开头 / 只能用单反引号 / 其余字符不得变」才通过）。

2. `b05d28b` **CalmDownloadWorker 去重（只挑可人工验证的三项）**
   评审文档要求把整个 Worker「8 处条件更新 + 4 个工具」重写，我**没照做**——那会一次性改动下载主循环。只取了三个零风险项：
   - `canNotify()`：`notifyProgress` / `notifyDone` 各写一遍的 5 行通知权限闸门
   - `contentIntent`：`notifyDone` / `buildNotification` 各构造一次**完全相同**的 Intent + PendingIntent（同 requestCode 0、同 flags），改为一个 `lazy`
   - `isHtmlResponse()`：`downloadSegmentToFile` / `downloadSingleStream` / `downloadSingleFileTo` 三处 `Content-Type` 判 `text/html`
   剩下 6 处「仅当 status==DOWNLOADING 才更新」与 3 处重试循环**留到后面**，因为它们属于下载主循环，必须和真机回归一起做。

**踩到的坑（重要）**：`CalmDownloadWorker.kt` 工作区是 **CRLF**（`git ls-files --eol` 显示 `i/lf w/crlf`），而同期改的 `FileTypes.kt` 是 LF。我按 LF 切片处理 Worker 时匹配全部失败，反复试了 5 次才发现，中途还把文件头写坏过一次（`package` 行以上的内容被插到文件开头），靠 `git checkout --` 还原后重做。
**结论**：本仓库源码**行尾不统一**，任何按行/按子串的脚本改动前，先 `git ls-files --eol <file>` 确认，并按实际分隔符处理；脚本里必须带「锚点断言 + 替换计数断言」，不要盲改。

**验证**：`:app:testDebugUnitTest` 72 用例全绿 × `:app:assembleDebug` 成功。

## 2026-12-05｜重构：按深度 Code Review 落地前三批（P0 修复 + 单一事实源 + 下载链路去 runBlocking）

**背景**：外部评审文档《Calm 深度 Code Review 与重构方案》（WorkBuddy 会话产出）给了 6 大类问题与逐行方案。核对后发现主线判断成立，但有 3 类偏差：行号/数量不准（如扩展名集合实测 7 份、条件更新实测 6 次、顶部栏实测 23 个文件）、给出的替换代码有 8 处与现有 API/行为不符（如 `persist()` 用 `finalName` 作显示名会与磁盘名不一致）、P3 与 P0 风险量级混在一起。处理方案见仓库根的 `docs/planning/Calm-重构执行计划.md`（含核对表、可拍板事项、每批验收）。

**共 4 个 commit（每批独立可回退，`safe-2026-12-04` 标签为基线）**

1. `2ad3525` 批次1 P0 纯修复
   - `FloatingVideoWindow`：两个 `DisposableEffect` 重复释放同一个 ExoPlayer，第二个 `stop()` 在已释放实例上可能抛 `IllegalStateException` 且没 `runCatching`（真实崩溃路径）。合并为一个 effect，key 覆盖 `url` + `embedUrl`，用 `rememberUpdatedState` 取最新 player。
   - `CalmWebViewContainer`：`tab.adBlockedCount++` 写在 WebView 网络线程的 `shouldInterceptRequest` 里，而它是 Compose `mutableIntStateOf`——**和紧邻下方「投递主线程」的注释自相矛盾**。改投主线程；顺带把 12 处「每次 new 一个 Handler」收敛成单例 `mainHandler`。删除重复的 `Column/Row/Spacer` import；`DESKTOP_UA` 改引用 `IdentityManager.DESKTOP_UA`。
   - `BookParser`：删 4 个零调用函数（`removeTrailingEntries` 与 `removeTrailingDataEntries` 逐字相同、`inflateRaw`、`bestUnicodeLegacy`、`parseUmdHeaderTitle`），`bestUnicode` 两段相同评分循环抽成局部函数。
   - `ScriptMarket`：删 `if (id.isNotBlank()) saved else saved` 同值分支；`IdentityManager` 4 个常量改为 `BrowserIdentity.companion` 别名。

2. `098b402` 批次2a：新增 `core/StorageDirs.kt`
   - 「有全盘权限 → 公共 Download / 否则应用专属目录」这个权限模型原先有 7 份各自实现：`DownloadManager.downloadDir`、`CalmWebViewContainer.saveFile`、`MainActivity.offlineSaveDir`、`BatchImageGrabberSheet`、`DataBackup.exportDir`、`MainActivity.checkStoragePermission` + `FileManagerScreen` 权限自检、截图保存目录。全部收敛。
   - 补上 API ≤ 29 的 `WRITE_EXTERNAL_STORAGE` 分支（原 4 份只判 API 30+，低版本恒走专属目录）。
   - `getExternalStoragePublicDirectory` 的 `@Suppress` 从散落各处收敛到一处。

3. `596a3a9` 批次2b：新增 `core/FileTypes.kt` + `FileTypesTest`
   - 扩展名集合实测 7 份且已漂移出真 bug：`.mpd` 在嗅探面板算视频、在文件管理器算「未知类型」。
   - **关键取舍**：`video` 收录 `mpd`（分类/图标/目录正确），但另设 `playable = video - {mpd}`——项目只有 `media3-exoplayer-hls`，**没有 `media3-exoplayer-dash`**，把 mpd 交给播放器必然失败。宁可「图标对、点了提示不支持」，不制造播放崩溃。DASH 播放支持列入后续计划。
   - `naturalCompare` 合并两份逐字相同实现（漫画图片顺序完全依赖它），测试里用旧实现做逐位等价断言。
   - 顺带：`clickableNoRipple` 真的关掉水波纹了（`indication = null`），名字不再撒谎。
   - **行为变化（有意为之）**：`.mpd/.m4v` 在文件管理器从「未知类型」变「视频」；`.jar/.cbz` 下载归 Archives（原 Others）；`.md/.json` 归文本类。

4. `3667295` 批次3：下载链路与冷启动去 `runBlocking`
   - `DownloadManager` 8 处 `runBlocking` 清零，`ioScope` 改成**单线程** IO 域（读改写序列串行，避免暂停/续传互相覆盖）。`enqueueDownload` 内那段最长 10 秒的 metalink 探测现在只影响后台任务；7 个调用点全在 UI 事件里，原本弱网点一次下载就冻结界面。
   - `enqueue*` 返回值 `Long → Unit`（二次核实无调用方使用返回值）。
   - 冷启动：`MainActivity.onCreate` 的 `runBlocking { IdentityManager.load() }` 挪到 `CalmApp.onCreate` 的后台协程。
   - 外部 Intent：三个 `object.resolve()` 靠调用顺序 + 互读状态决定优先级（隐式契约）→ `ExternalIntentRouter.route()` 显式匹配 视频/音频 → 电子书 → 网页。

**遇到的问题**
- 改 `ComicReaderScreen` 时手写行号偏移，误把 `} else if (comic.isDirectory) {` 覆盖掉了——编译报 `Unresolved reference` 才发现。教训：**行号切片前先用 `Read` 核对锚点内容，改完立刻 `git diff` 复核**，不要连着做两步切片。
- 本会话沙箱一开始禁止 Gradle 写 `~/.gradle` 锁文件，只好先申请提权；后来会话策略改为完全访问。
- `androidx.lifecycle.lifecycleScope` 在本工程解析不到（`FragmentActivity` 下未引入该扩展），改为 Application 级作用域，反而更合适（身份态是进程级的）。

**验证**：`./gradlew :app:testDebugUnitTest` 全绿（8 个测试类 / 72 用例，新增 `FileTypesTest` 9 例）+ `:app:assembleDebug` 成功。**下载链路（直链续传 / m3u8 / YouTube 双流 / B 站 / 断网恢复）仍需真机或 MuMu 手测**，清单见 `docs/planning/Calm-重构执行计划.md` #四 第 3 批。

## 2026-12-03｜修复：阅读器加载中点屏幕触发浏览器打开网页（触摸穿透）

**现象**（用户真机截图）：浏览器开着 B 站标签页，从文件管理打开 EPUB，解析转圈时点屏幕，底下被盖住的网页被点到、跳了页。

**根因**：两层叠加
1. **阅读器不是独立页面，是叠在浏览器内容区上面的覆盖层**（`MainActivity` 的 `openedNovel`）。`openNovel` 会把 `activeSubModule` 置回 `NONE`，于是底下那个 `when` 分支重新组合出 `CalmWebViewContainer`——网页活着、可交互，只是被盖住（主页同理：快捷站点都在下面）。
2. **Compose 命中测试只认「带 pointer-input 且指针在其边界内」的节点**（已核对 1.6.8 源码：`NodeCoordinator.hit` 只给这类节点记命中，`InnerNodeCoordinator.hitTestChild` 里前面的兄弟没命中就继续测后面的）。阅读器根 `Box` 只有 `background`，加载态整块内容区只有一圈 `CircularProgressIndicator`，没有任何 pointer-input → 整层被跳过，点击直接落到 WebView 上。

正文渲染完成后之所以一直没漏，是因为 `SelectionContainer` 自带的 `pointerInput`（foundation 1.6.8 `SelectionContainer.kt:133`）碰巧铺满了内容区——属于侥幸，不是设计。

**受影响范围**：小说阅读器加载中 / 解析出错 / 切章瞬间；EPUB 原版阅读器解包中 / 出错；漫画阅读器加载中 / 无图片；各阅读器顶栏的文字与留白处（Office 阅读器顶栏不在自家 WebView 范围内）。PDF 查看器与各网页插件面板走 `Dialog` / `ModalBottomSheet`（独立窗口），全屏播放器根节点已有 `pointerInput`，均不受影响。

**改了什么**
- 新增 `ui/TouchIsolation.kt`：`Modifier.blockTouchPassthrough()`，一个空的 `pointerInput`。节点被命中后父容器不再向后测试，但事件不消费，子节点手势照常。挂到 `NovelReaderScreen` / `EpubReaderScreen` / `ComicReaderScreen` / `OfficeDocumentReader` 根节点（放在 padding 类修饰符之前，才盖得住留白）。
- `MainActivity`：`readerOverlayOpen`（小说/漫画/外部电子书覆盖层打开期间）时内容区只放 `Spacer`，不再把浏览器页/主页组合在底下。
- 新增设备测试 `app/src/androidTest/.../ui/TouchIsolationTest.kt`（3 例：无隔离时确实穿透 / 有隔离不穿透 / 不影响覆盖层内子节点点击），为此加了 `androidTestImplementation("androidx.compose.ui:ui-test-junit4")`（仅测试依赖，不进 APK）。
- 文档：`ARCHITECTURE.md` #2.4 / #7 约束 6 / 已知问题 #9，`CODE_MAP.md`。

**验证**（calm_api35 模拟器；探针：本地 dufs 起一个整屏都是链接的网页 A → B，顶部网址胶囊标题 `PAGE-A`↔`CLICKED-B` 发生翻转即判定穿透）
- **修复前**：打开书 0.4s 后点内容区中心 → 胶囊 `PAGE-A → CLICKED-B`，复现。
- **只加根节点隔离**（临时摘掉 MainActivity 改动单独构建，网页仍在阅读器底下）：同样操作胶囊保持 `PAGE-A`；Office 阅读器顶栏文件名连点、主页场景连点 3 处，均不穿透。
- **完整修复包**：点正文收起/弹出顶底栏、滚动、长按操作条、下一章、原版排版打开/滑动/返回、漫画阅读器（条漫/页漫/控制栏）均正常；退出阅读器后网页原样恢复（不重载）。
- **最终包在冷重启后的模拟器上复跑**：冷启动 2.1s（`am start -W`）；浏览器场景、主页场景、Office 阅读器顶栏连点全部通过；设备测试 `TouchIsolationTest` `OK (3 tests)`。

**踩坑**
- `adb-ui.sh` 的 `has` **不支持** `=` 精确匹配前缀（`find` / `tap_text` 才支持），`has "=xxx"` 永远不命中。
- `jseval` 走 `am broadcast --es js`，JS 里的 `; & ( ) '` 会被设备端 shell 吃掉，要 base64 包一层：`eval(atob('…'))`。
- 直接调 adb 时路径会被 Git Bash 改写（`/sdcard/...` → `C:/Program Files/Git/sdcard/...`），必须 `export MSYS_NO_PATHCONV=1`（`adb-ui.sh` 内部已处理）。
- **模拟器连续跑重活后会退化**：`adb install -r` 重装 87MB 的 debug 包后 `artd`（dex2oat）在后台跑 5 分钟，期间 Calm 冷启动全程在做运行时类校验，1～2 分钟才出界面并报「failed to complete startup」ANR。ANR 堆栈显示主线程停在 `MainActivity.onCreate` 的 `runBlocking(IdentityManager.load)`（既有问题，12-01 审查已记），等的是 DataStore 初始化时的类校验——与本次改动无关，冷重启模拟器（`-no-snapshot-load`）后恢复。**用 `adb install` 之后别立刻做时序敏感的验证。**

**遗留观察（未改，待定）**：阅读器嵌在浏览器外壳的 Scaffold 内容区里，自己的顶/底栏又各加了一次 `statusBarsPadding` / `navigationBarsPadding`，上下各多出一条系统栏高度的空白（真机截图里网址栏和阅读器顶栏之间的那段）；是否改成全屏阅读器属于产品决定。

## 2026-12-02｜修复 UA 净化漏删末尾 wv（真实 bug）+ 本地模型 qwen3-coder:30b 能力实测

**① 修复 UA 净化 bug**（`identity/IdentityManager.kt`）
- **现象**：`sanitizedDefaultUa` 只做 `.replace("; wv", "")`，但 Android 10+ 主流 WebView UA 末尾是 `"... Safari/537.36 wv"`（**空格**分隔），wv 标记未被剥离 → 站点仍识别为 WebView 并降级（踩坑经验 #2 的「轻小说文库正文只显示 104 字符」即此因）。实测 4 种真实 UA 形态，仅「末尾空格 wv」这一种失效。
- **修法**：抽出纯函数 `sanitizeUa(raw)`（可 JVM 单测），同时处理 `; wv` / ` wv` 两种形态 + 兜底删 `Version/4.0` + 连续空白折叠 + trim。
- **验证**：新增 `UaSanitizeTest`（8 个用例，覆盖末尾空格/分号/括号内三种 wv 位置 + 干净 UA 不变 + 空串不崩）；全量单测 + assembleDebug + lint 全绿。

**② qwen3-coder:30b 四级难度实测**（结论已写入 `docs/rules/AI-分工守则.md`）
| 难度 | 任务 | 结果 |
|---|---|---|
| 1 | 按 checklist 写单测（UrlCleaner） | ✅ 10/10 全过 |
| 2 | 需上下文 + 可测性设计（UA 解析） | ⚠️ 写出与生产签名不符的测试跑不了，**但引导发现了上面这个真 bug** |
| 3 | 不提示主动找 bug（文件名生成） | ❌ **0 真 4 假**，且分析中途自我否定 |
| 4 | 改生产代码 | 跳过（难度 3 已证明判断力不可靠） |

**结论**：该模型只适合「执行明确指令」，**不能承担判断力工作**（找 bug / 设计 / 风险评估 / 改生产代码）；其「我发现一个 bug」的断言误报率高，必须人工逐条核对。

## 2026-12-03｜阅读器：点正文收起/弹出顶底栏 + 操作条不越界

**做了什么**
- `NovelReaderScreen` 新增 `barsVisible`：点正文（段落或上下留白）切换顶部栏与底部栏（含进度条）显隐，`AnimatedVisibility` 淡入淡出 + 纵向展开。收起动画中不改实测栏高，正文 `contentPadding` 保持不变、不跳动。
- `UnifiedTextReaderView` 新增 `onTap` 回调：段落用 `combinedClickable.onClick`，空白处用 `detectTapGestures`；有操作浮条时单击先关浮条。RSS / 网页阅读模式未传 `onTap`，行为不变。
- 修操作条定位：`LazyListItemInfo.offset` 相对内容区起点、不含 `beforeContentPadding`，原公式漏加正文顶部留白，导致长按首屏第一段时浮条落到顶栏底下。现按「上方放不下 → 贴下方」处理，并以 `contentPadding` 上下界约束浮条不越界。

**踩坑**：长按首屏段落时浮条被顶栏盖住（用户真机截图）。日志显示 `top=63` 而真实位置应为 293——`offset` 不含顶部留白。另：一次性 heredoc 脚本过长会被 shell 截断且整段不执行，改动要拆小步。

**验证**：calm_api35 模拟器——点正文收起/弹出正常；首屏第一段长按浮条在其下方，中间段落长按浮条在其上方。

## 2026-12-03｜阅读器长按：去掉系统「复制」气泡 + 操作条锚定到段落

**背景**：用户真机实测（2026-12-03）——长按段落后，安卓系统自带的「复制」气泡和 Calm 的操作条同时出现；且 Calm 的操作条固定在底部，被进度条/功能栏压住看不清。

**做了什么**
- `UnifiedTextReaderView` 的 `SelectionContainer` 外包一层 `CompositionLocalProvider(LocalTextToolbar provides NoOpTextToolbar)`：系统文本工具栏换成空实现，「复制/全选」气泡不再弹出；拖拽选区与手柄保留。（当前 compose 1.6.8，接口方法名是 `showMenu`，`Rect` 为 `androidx.compose.ui.geometry.Rect`。）
- 新增 `BoxScope.ParagraphActionBar`：长按时从 `listState.layoutInfo.visibleItemsInfo` 取被按段落的上下边界（加回外层 24dp padding），操作条优先贴段落上方、放不下贴下方、再不行居中于段落；取不到位置时退回旧的底部位置。小说/网页阅读模式/RSS 三个场景共用，均不再被底部栏遮挡。

**改动文件**：`reader/UnifiedTextReaderView.kt`

**验证**：calm_api35 模拟器 e2e——《反惰性》目录章长按，操作条出现在该段正上方，无系统气泡；临时日志确认 `showMenu` 落到空实现。真机 dc513474 当时锁屏，未能复测。

**已知取舍**：操作条作用于整段（翻译/AI 解释/复制/书签均取段落全文），拖拽选中的局部文字不会改变作用对象——系统气泡去掉后，局部选择没有对应的操作入口，后续如需可把操作条改为对选区生效。

## 2026-12-02｜AI 配置：第一行加服务商选择（OpenAI/DeepSeek/Ollama/自定义）

**做了什么**
- `AiSettingsSheet` 表单第一行新增「服务商」FilterChip：OpenAI / DeepSeek / Ollama / 自定义。
- `AiAssistantManager` 新增 `AiProvider` 预设（地址 + 默认模型 + 提示文案）：OpenAI→`api.openai.com/v1`/`gpt-4o-mini`；DeepSeek→`api.deepseek.com/v1`/`deepseek-chat`；Ollama→`127.0.0.1:11434`（**不带 /v1**，模型不预置、按地址自动检测）；自定义不覆盖用户已填地址/模型；自定义不覆盖用户已填地址/模型。
- 选择预设只覆盖地址与模型，**保留 API Key 与系统提示词**；Ollama 时 Key 标签提示可留空。
- **Ollama 地址去 /v1 + 模型自动检测**（用户要求）：`AiProvider.apiBase()` 统一规范化根地址，Ollama 请求时自动补 `/v1`（已带不重复）；选中 Ollama 且模型为空时自动拉 `/v1/models` 填入第一个模型，本机 `127.0.0.1` 与模拟器宿主 `10.0.2.2` 互为备选（`ollamaAltHosts`），连不上换另一个再试，仍失败给可见错误；`chatStream` 对空模型报错而非发空请求。
- **「关闭思考」开关**（仅 Ollama 显示，持久化 `disableThinking`）：请求体加顶层 `"think": false`（`extraBodyParams` 纯函数，其他服务商不附加）。
  **实测该开关对手机 Ollama 0.32.2-termux + qwen3:4b 无加速效果**：① OpenAI 兼容端点不认 `think:false`（reasoning 照出）；② 原生 `/api/chat` 的 `think:false` 被 Ollama 执行（thinking 字段为空），但模型把推理当正文直接输出（4B 混合模型，`/no_think` 属软开关不保证）；③ 当时手机内存吃紧（空闲 82MB、swap 已用 6.4GB），推理仅约 7 tok/s。要真正快需换非思考模型（如 qwen3 instruct-2507 系）或减负，开关保留给支持的服务商/模型。
- `AiConfig` 新增持久化字段 `provider`；旧配置无该字段时按地址推断（openai/deepseek/11434→ollama/其余→自定义），避免把中转站显示成 OpenAI。

**改动文件**
- `plugins/ai/AiAssistantManager.kt`、`plugins/ai/AiSettingsSheet.kt`、`app/src/test/.../AiProviderTest.kt`（新增）

**验证**
- `AiProviderTest` 覆盖预设地址/模型、applyTo 覆盖与保留规则、未知 id 回落；`testDebugUnitTest`、`lintDebug`、`assembleDebug` 通过。
- MuMu 实例 1 实测：四个 Chip 可切换；OpenAI→DeepSeek→Ollama 地址/模型/提示语实时切换；Ollama 保存后重开面板仍选中 Ollama；点「测试连接」→「连接成功」（host Ollama qwen3-coder:30b，10.0.2.2:11434）。
- 真机 dc513474（本机 Ollama，`qwen3:4b` Q4_K_M）：选中 Ollama 后自动填 `http://127.0.0.1:11434` + `qwen3:4b`，保存后重开仍在；App 内「测试连接」→「连接成功」（qwen3 默认思考模式，一次测试约 1 分钟）。该版本流式 delta 的思考内容在独立 `reasoning` 字段、`content` 干净，不会把 `<think>` 显示到对话里。

## 2026-12-02｜EPUB 阅读器：章末被底栏遮挡 + 嵌套目录 + 原版拆章聚合

**背景**：用户实测「阅读器打开 epub 还是卡着无法完全看到单章」。排查发现设备上装的是 13:24 的旧包（不含 17:58 的拆章修复），但截图本身也暴露了真实 UI bug：章末最后一行被底部浮动栏/进度条永久盖住，短章内容不足以滚动，表现为「卡着」。

**做了什么**
- 章末不可见：`NovelReaderScreen` 用 `onSizeChanged` 实测顶/底浮动栏高度（含状态栏/导航栏 inset），传给 `UnifiedTextReaderView` 新的 `contentPadding`；底栏进度 Slider 改为锚定底栏高度。正文因此多出可滚动安全区，章首/章末都能滚出栏外。
- 切章回到顶部：共享 `LazyListState` 不随章重置，下一章会停在中段/末尾（新章更短时直接卡在末尾）。`NovelReaderScreen` 记录上一章，切章时 `scrollToItem(0)`；`UnifiedTextReaderView` 内部对 `resetScrollKey` 变化同样回顶（RSS/网页阅读切文章受益，首次组合不重置以免覆盖进度恢复）。
- 嵌套 NCX：`parseEpubToc` 原用 `<navPoint>…</navPoint>` 非贪婪整段匹配，父节点会吞掉第一个子节点——《反惰性》50 条目录只解析出 42 条，子节被误判为「拆章」并错位合并。改为按 `navPoint` 起始位置切片，父节点自己的 label/content 必在首个子节点之前。
- 原版排版聚合（架构已知问题 #7）：`extractEpubForWebView` 改为返回 `EpubViewChapter(title, files)`，按目录条目聚合章节（一个目录条目 = 一章，其 href 到下一个条目之间的文件为续章），空正文封面/壳页跳过；`EpubReaderScreen` 在 `onPageFinished` 把续章正文插入当前页。两模式章节数/标题/序号从此一致（原版曾 51 章对齐错位）。
- 换书状态泄漏：MainActivity 两处 `NovelReaderScreen` 用 `key(book.absolutePath)` 包裹，避免同一调用位复用 remember 把上一本的章号/原版模式带到新书。

**改动文件**
- `reader/UnifiedTextReaderView.kt`、`reader/NovelReaderScreen.kt`、`reader/EpubReaderScreen.kt`、`reader/novel/BookParser.kt`、`MainActivity.kt`
- `app/src/test/.../BookParserTest.kt`：新增嵌套 NCX 用例 + 原版/纯文本章节划分一致性用例

**踩坑**
1. `atob()` 返回字节串，直接 `innerHTML` 会把 UTF-8 中文按 Latin-1 显示成乱码；必须 `Uint8Array` + `TextDecoder('utf-8')` 再插入。
2. `key(resetScrollKey)` 只重建 LazyColumn 组合，`listState` 在 key 之外 remember，滚动位置不会重置——必须显式 `scrollToItem(0)`。
3. 浮动栏是 overlay 不参与布局，`Modifier.padding(bottom=24.dp)` 救不了章末；要用 `LazyColumn(contentPadding=...)` 产生可滚动留白。

**验证**
- `:app:testDebugUnitTest`（含新增 2 用例）、`:app:lintDebug`、`:app:assembleDebug` 全绿。
- calm_api35（API35 AVD）+ MuMu 实例 1（Android 12，adb 16416，与用户截图同环境）双端 e2e：《反惰性》纯文本 50 章标题全对、章末「电话：（010）83670070」可完整滚出、切章回顶部；原版 50 章与纯文本对齐；自造「一节拆两文件」样书原版续章正确拼接（中文无乱码）。

## 2026-12-02｜阅读器体验改进：性能 + 长段落 + 进度 + EPUB 拆章修复

**做了什么**
- 性能：`UnifiedTextReaderView` 每段一个 `SelectionContainer` → 整列共享一个（段落多时选择机制开销大）
- 长段落：`NovelReaderScreen` 加载章节时对 >800 字段落按句读边界预切分，避免单个超大 Text 卡顿
- 进度精确化：阅读器保存段内位置（`lastPosition`）+ 恢复滚动；进度回调改为 (章节, 段落) 双参
- EPUB 拆章：`BookParser.parseEpub` 修两处——① 目录标题按「文件名」匹配（原用完整相对路径，永远匹配不上）；② 有目录时，无独立目录条目的续章（如 part0004_split_001）合并进上一章

**踩坑**：拆章合并第一版太激进——无目录的 EPUB（如单测样本）会把所有文件并成 1 章，导致 `epub_spineOrderRespected` 单测失败。加 `hasToc` 守卫后：有目录才合并续章，无目录保持「一文件一章」。

**验证**：`:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 全绿（21 测试全过）。拆章用真实样本「反惰性」（51 个 spine 文件、含 `_split_NNN` 拆章）核对结构。

**待办**：翻页式分页（技术方案已落档 #8.2.3）；EPUB「原版排版」WebView 模式的拆章聚合（纯文本模式已修）。

## 2026-12-02｜数据备份与恢复：阶段 A 本地导出

**背景**：用户确认的备份需求（`ARCHITECTURE.md #8.2.1`）。本阶段先落地「常规数据本地导出」。

**做了什么**
- `core/DataBackup.kt`（新）：导出核心。书签/历史/设置/阅读进度 → JSON（全量恢复）+ 书签 HTML（Chrome/Edge/Firefox 可导入）+ CSV（书签/历史，Excel 可看）；落盘 `Download/Documents/`（全盘权限）或应用专属目录。
- `core/BackupDialog.kt`（新）：导出面板。勾选（默认全选，可取消全选）+ 导出 + 结果提示 + FileProvider 分享。
- `core/SettingsScreen.kt`：「数据」区新增「备份与恢复」入口。
- 配套（前一 commit `edf1870`）：下载分类子文件夹中文化→英文化（Videos/Music/Pictures/Documents/Archives/Apps/Others），仅物理目录名，下载中心/文件管理的中文显示标签不变。

**设置导出的范围**：主题（深色/主题色/护眼遮罩）、阅读排版 ×3 场景、强制内置播放器、GitHub 加速、TTS 源（原样导出持久化 JSON）。**不含** AI apiKey 与多身份 Cookie（这两项作为可选勾选，留待后续小步）。

**验证**：`:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 全绿。端到端导出需在 MuMu/真机跑（本会话无设备，逻辑已过编译+lint）。

**下一步**：阶段 B 本地导入（合并策略）→ 阶段 C 密码库导出 → 阶段 D WebDAV 同步。

## 2026-12-02｜数据备份：阶段 B/C/D 完成

**阶段 B 本地导入（合并）**：`DataBackup.import`（JSON → 合并到本地，不清空）；`BookmarkHistoryStore` 新增 `mergeBookmarks/mergeHistory/mergeQuickSites`（同 URL 覆盖、历史按 visitedAt 取新、上限 500）；`BackupImportDialog` 列出备份文件点选即导。

**阶段 C 密码库导出**：`DataBackup.exportVault`（JSON 明文 / CSV 明文可导入 Bitwarden 等 / `.calmbackup` 加密，复用现有 `PasswordVaultRepository.exportVault`）；`VaultExportDialog` 顶部明文风险提示 + 格式勾选 + `.calmbackup` 导出密码。

**阶段 D WebDAV 全量同步**：`CloudSync` 改为全量（`buildPayload`→`DataBackup.buildFullJson`；`pullAndMerge`→`DataBackup.import` 合并）；新增 `core/BackupSync.kt`（间隔天数 DataStore + WorkManager 周期 Worker，1/3/7/15/30 天）；同步面板改「数据云同步」，坚果云占位提示 + 自动备份频率 FilterChip。

**验证**：`:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 全绿。云同步端到端需真实 WebDAV 账号验证。

## 2026-12-02｜7 个存量 lint 错误清零 + CI 转硬门禁

**背景**：2026-12-01 遗留的 7 个 lint 错误一直让 CI 只能 continue-on-error。本轮（用户「开始第 0、1 步」）全部修掉并把 CI 转为硬门禁。

**修了什么**（逐项）
- `AndroidManifest.xml:44` AppLinkUrlError —— 视频/音频 VIEW 过滤器含 http/https scheme（用于「用其他应用打开」候选，非 App Link），加 `tools:ignore="AppLinkUrlError"` 并注释说明。
- `core/WebDebugBridge.kt:47` UnspecifiedRegisterReceiverFlag —— `<33` 分支的 2 参 registerReceiver 改 `ContextCompat.registerReceiver(..., RECEIVER_EXPORTED)`，删掉 SDK 分支（ContextCompat 内部处理）。
- `MainActivity.kt` RestrictedApi ×3 —— 覆盖 `ComponentActivity.dispatchKeyEvent`（音量键翻页是有意覆盖），加 `@SuppressLint("RestrictedApi")`。
- `media/FloatingVideoWindow.kt:139` UnsafeOptInUsageError —— 缺 `import androidx.annotation.OptIn`，导致 `@OptIn` 落到 kotlin.OptIn 不生效（正是踩坑经验 #1.3 的坑）；补 import。
- `media/PlaybackDiagnostics.kt:89` UnsafeOptInUsageError —— `codecOf` 用 `MimeTypes.VIDEO_VP9`（UnstableApi）无 opt-in；补 `@OptIn(UnstableApi::class)`。

**验证**：`:app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 一次全绿（BUILD SUCCESSFUL）。

**同时**：数据备份与恢复需求已写入 `ARCHITECTURE.md #8.2.1`（用户确认的完整规格，待实施）。

## 2026-12-01｜安全护栏改造 + dsh 迁移准备（无业务代码改动）

**背景**：用户不懂代码；主力开发后续转移到本机 dsh CLI（标准模式），hy4 flash 经 dsh-workbuddy-connect 接入只做边缘工作。审计发现文档过期（引用已删的 SafeIO.kt）、自动 commit 无门禁、CI 无静态检查、toml 版本陷阱等隐患，本次全部堵上。

**做了什么**
- 收尾第 4 批重构遗留：`ReaderMarks` 迁到 `JsonListStore` 动态 key 工厂（commit `bb94ee1`），testDebugUnitTest 全绿后提交，打首个安全标签 `safe-2026-12-01`
- 项目文档从工作区根目录迁入仓库根（commit `2b42f30`）：dsh 按 .git 定位自动加载仓库根 AGENTS.md；文档从此有 git 版本，改错可回退
- `AGENTS.md` 重写：① commit 门禁改为「单测全绿才 commit，失败停下报告」② 新增禁区节（`../calm-旧版备份/`、`../ClashHelper/`、`../archive/`、keystore 一律只读）③ 新增会话环境分工表（dsh 接触不到 MuMu/签名，验证以编译+单测为准）④ 修正 SafeIO 引用、文件数 86
- 新增 `docs/rules/AI-分工守则.md`：flash 级模型允许/禁止清单、主力模型流程、共同红线、workbuddy-connect 版本匹配备忘、故障回退（`git reset --hard safe-<标签>`）
- `ARCHITECTURE.md` 过期校正：代码规模 86 文件/25.4k 行、删 QR_CODE 行、修正 #3.1「fallbackToDestructiveMigration」前后矛盾（实际已移除）、#8.5 SafeIO 落地方式改为各模块实现；`CODE_MAP.md` 删二维码两行、SafeIO 行改写、SubModule 行号 192→194
- `libs.versions.toml` 顶部加警告（[libraries] 未接入 build.gradle.kts）并把版本同步为实际值，消除弱模型照 catalog 改版本的陷阱
- 修复 `docs/rules/Calm-踩坑经验.md` 里的真实 NUL 字节（正是本文件自己记载的「heredoc 把 \0 写成真 NUL」坑的真实再现），还原为字面 `\0`，原文件备份 `.bak`
- 根目录 4 个一次性 patch_*.py 移入 `archive/`
- CI 加 `lintDebug` 步骤（暂 continue-on-error 只出报告）

**踩坑**：本地 lintDebug 有 **7 个存量错误**未清理（Manifest AppLinkUrlError ×1、WebDebugBridge 广播未声明 RECEIVER_NOT_EXPORTED ×1、MainActivity dispatchKeyEvent RestrictedApi ×3、media3 UnstableApi @OptIn 缺失 ×2），故 CI 先只出报告不挂构建。**存量清零后把 continue-on-error 去掉升级为硬门禁**（可列为第 4 批后续项）。

**验证**：testDebugUnitTest 强制重跑全绿；git status 干净；提交序列 `bb94ee1` → `2b42f30` → 文档修订 → toml 同步 → CI lint。

## 2026-11-30｜剩余计划项 #4 云同步、#8 投屏 + EPUB 原版排版修复

**做了什么**
- **#4 阅读进度云同步**（8733e0a）：`CloudSync` 把书架(含进度)+书签/划线(路径 sha1 映射)+三场景阅读排版打包为单 JSON，PUT 到 WebDAV（MKCOL 建目录）；拉取为降级合并（进度大者胜、书签去重追加）。UI：书架 ⋮ → 「进度云同步(WebDAV)」。20s 超时，失败可读红字
- **#8 DLNA 投屏**（88da54e）：`DlnaCaster` SSDP M-SEARCH 发现 MediaRenderer + description 解析 + AVTransport SOAP（SetAVTransportURI→Play/Stop），持 WiFi 多播锁；播放器控制条投屏按钮 → 设备选择面板
- **EPUB 原版排版修复**（3f42fdb）——用户报告「单章全文看不到、插图看不到」

**EPUB 问题排查（真实书实测，墨菲定律/反惰性/测试样本）**
- 先用 Python 逐本体检 spine：章节文件其实完整（1500+ 字），CSS/图片都在 → 不是解析问题
- 加 logcat 定位：页面 `pageFinished` 正常但**点「下一章」后无任何新 load**——根因是 `spine` 用 Compose 状态持有，`update{}` 读状态导致 AndroidView 反复重组、loadUrl 被吞；改为 `AtomicReference` + `LaunchedEffect(chapter)` 统一驱动
- 插图：SVG `<image>`（封面）本来就正常；普通 `<img>` 在正文里也正常。新增 `EPUB_IMAGE_FALLBACK_JS` 兜底——损坏/缺失的图片替换成「[插图加载失败]: 文件名」虚线占位
- 壳页兜底：章文件正文 <400 字（封面/版权页）时拼接后续章节，相对资源路径改写成 file:// 绝对路径

**实测**：墨菲定律第 5 章 1499 字 + 原版 CSS 完整；反惰性第 9 章正文 2557 字 + 散点图与图注完整；测试样本缺失图显示占位 ✅

**未端到端**：DLNA 投屏（MuMu 视频解码器不可用，需真机+局域网电视）；WebDAV 云同步（需真实账号）

**踩坑**：又是「bash 双引号套 Python 套 Kotlin」三连坑，JS 里的 `\s` 被吞成非法转义——本轮第 4 次了，已固化规矩：涉及正则/JS 字符串的补丁一律 Write 脚本文件。

## 2026-11-30｜功能清单 #2/#5/#6/#7/#8/#9/#10 七项实施

**做了什么**（逐项独立 commit）
- **#7 同步桥异步化收尾**（8d3c378）：fetchBinary/fetchHtml 同步版 @Deprecated + 进程级一次性 Log.w；Async 版为标准。调查确认异步版早已就绪、无 Kotlin 内部调用同步版残留
- **#6 脚本菜单 API**（a96cdb9）：`BrowserTab.scriptMenuCommands` + `CalmBridge.registerMenuCommand`；注入前自动挂 GM_MENU_SHIM_JS，脚本用 `GM_registerMenuCommand(label, fn)` 即可；⋮ 菜单动态渲染「脚本·xxx」条目，点击触发回调；页面重注入时清空旧命令
- **#9 保存离线 + #5 整页截图**（eed51c0）：⋮ 菜单两项。MHTML 用 `WebView.saveWebArchive`（全资源归档）；截图临时切软件渲染整页画 PNG（20000px 上限，完事恢复硬件加速）。均存 Download/离线保存 + MediaScanner + LogStore
- **#10 密码填充增强**（eafe316）：`injectPasswordProbe` 页面加载探测可见密码框 + focusin 监听 SPA 表单 → `matchEntries` 模糊域名命中才走既有授权链路（生物识别/主密码）→ 注入;`autofillPrompting` 同页防重、新页面重置
- **#8 视频倍速/投屏**（无代码）：调查确认**播放器倍速早已实现**（主播放器倍速面板+长按2x 临时加速，小窗有倍速菜单），无需改动；**DLNA/Cast 投屏未实施**，工作量大待立项
- **#2 rar/7z**（fade436）：新依赖 junrar 7.5.5(RAR4)+commons-compress 1.26.2(7z)；`ArchiveHelper` 按扩展名分流统一 listEntries/extractEntry/readTextEntry/extractAll；RAR5/加密包解析失败可见空态；解包防路径穿越；漫画模式/下载预览白名单加 rar/7z

**MuMu 验证**：⋮ 菜单两项新入口渲染 ✅；整页截图 e2e（生成 1920×478 PNG,内容完整非黑屏）✅；保存离线 e2e（百度首页 .mht 落盘）✅。脚本菜单需装测试油猴脚本验证（shim 逻辑简单,已过编译）；rar/7z 需样本包验证（junrar/compress 为成熟库）。

**踩坑**：bash 双引号嵌 Python 的转义吞噬第三次踩（Regex 字符串被拆烂）——已形成肌肉记忆：正则类补丁一律 Write 工具写脚本文件执行。

## 2026-11-30｜功能清单 #11/#12/#13/#14/#16 五项实施

**做了什么**（#8.2 剩余可实施项一次跑完，逐项独立 commit）
- **#16 下载限速**（003b855）：`DownloadSpeedLimit` 全局令牌桶 + `DownloadSettings` DataStore；三个读循环（分段/单流/多镜像直传）按实际读字节调用 `onBytes`，超速同步休眠；下载中心顶栏限速按钮（不限/128KB/s~4MB/s），Worker 启动时恢复。单任务限速未做（全局限速已覆盖主要诉求）
- **#13 目录跳转**（5926a20）：`parseEpubToc` 解析 NCX 2.0 + EPUB3 nav 得到真实目录标题（替代「章节N」/\<title\>）；目录弹层打开时 scrollToItem 定位当前章。docx/pptx 是 WebView 整文档渲染无章节结构，不适用
- **#12 进度/书签/划线**（a1d22d8）：`ReaderMarks` 每书 DataStore（路径 sha1 为 key）；UnifiedTextReaderView 支持外部 listState / markedParagraphs 划线高亮 / 长按浮条「书签」；NovelReaderScreen 底栏上方段内进度 Slider（拖动跳段、滚动跟随）、底栏书签按钮、顶栏书签列表弹窗（跳章节+段落/删除）
- **#14 统一书架**（56ad4b0）：三 Tab 小说/漫画/文档；新增 TYPE_DOC，PDF 归文档类（页码进度统一 lastPosition）；「添加本地文档(PDF)」菜单
- **#11 EPUB 原版排版**（d4632f6）：`extractEpubForWebView` 整包解包到私有目录（防路径穿越/超大条目）；`EpubReaderScreen` WebView 渲染 spine 章节，CSS/内嵌字体/图片相对路径直接加载；禁 JS + 拦截 http(s) 防外网；顶栏「原版/纯文本」双模式切换，进入时定位当前章

**MuMu 验证**：限速弹窗（当前值/单选/持久化）✅、书架三 Tab ✅、阅读器进度条+书签按钮+书签列表弹窗（添加/显示/删除）✅。EPUB 原版排版与目录标题需真书验证（无样本 epub，逻辑已过编译+单测+与 docx 同构）。

**踩坑**
- bash 双引号里嵌 Python 再嵌 Kotlin 转义，三层吞反斜杠：`\b` 被 bash 吃成 0x08 退格符写进了文件、`\s` 变单反斜杠触发 Kotlin 编译错——而 `parseEpubToc(` 第一次出现在 parseEpub 调用处导致修复脚本误伤 KF8/attr 区域。教训：**多层字符串修补一律走脚本文件（Write 工具），不要 python -c 内嵌**；修完先 git diff 确认改动范围再编译
- commit 后才发现编译失败的补救：`git commit --amend` 把修复并进原 commit，保持每项一个干净 commit

## 2026-12-01｜Code Review 第3批：修两个必现 OOM

**背景**：commit `cf600f0`，修的是**真实用户可触发的崩溃**，不是理论隐患。

**① 整页截图（86MB 位图 → 分段 + PixelCopy）**

原实现 `Bitmap.createBitmap(width, contentHeight)`，在 1080×20000 长页上是 **86MB 单张位图**，加 WebView 自身占用必 OOM；`draw()` 和 PNG 编码还都在主线程。

**这里踩了一个有价值的坑**：我先按「软件图层 + 逐屏 `scrollTo` + `draw(canvas)`」改，编译通过、文件也生成了 5 段——但把图拉下来一看，**5 张 md5 完全相同、mean=255（纯白）**。原因是 **WebView 在 `LAYER_TYPE_SOFTWARE` 下 `draw()` 拿不到内容**。

最终方案：**`PixelCopy`** 从 Window 的 Surface 拷贝真实像素。串行推进每屏：

```
scrollTo → 等重排 200ms → PixelCopy(request(window, srcRect, bmp, cb, handler))
  → 回调里交后台单线程编码 PNG → recycle → 下一屏
```

内存里同时只有 1 张视口高位图（约 10MB）。

**实测验证**：百度搜索结果页 5 段 → 5 张 md5 **全不同**、mean 241~249，肉眼看第 2 段是真实正文（含正文与广告位）。改前同样的页面截出 5 张完全相同的白图。

**② PDF 查看器（全量 8MB/页 → 按需 + 磁盘缓存）**

原实现一次性把**所有页**渲染成 Bitmap 存进列表（A4 2x ≈ 8MB/页，几十页即 OOM），且没有任何 `recycle()`。

改为：只记录页数 → 每页按需渲染到磁盘缓存 JPEG（**直接复用项目里已存在的正确实现** `ComicReaderScreen.renderPdfPageToCache` 的思路，渲染后立即 recycle）→ UI 用 `AsyncImage` 加载，内存里只有当前页解码后的位图，由 Coil 自己回收。渲染中显示进度，失败给可见提示。

**遗留**：`PdfViewerOverlay` 只用于「外部用 Calm 打开 PDF」，本次**未做端到端验证**（环境无测试 PDF），已过编译 + 类型检查，双设备回归无崩溃。

**③ 顺带修 `ui-regress.sh` 一个误报**：第 4 步找长按目标文件时只 dump 可见区、不滚动，文件在列表下方时误报「没找到文件」。改为先看可见区，找不到再按扩展名逐个 `scroll_to`。

**验证**：编译 + 单元测试通过；整页截图实测内容正确；MuMu 16416 与 AVD emulator-5558 双设备 16/16 全绿。

**下一批（第 4 批，中高风险，结构性）**：`readInto` 合并下载读循环、`JsonListStore<T>` 合并 12 处 DataStore 样板、`DownloadManager` 11 处主线程 `runBlocking`。

## 2026-12-01｜Code Review 第2批：Compose 重组收窄

**背景**：第 1 批（`a40ccfc`）之后做性能项，commit `e74e4ac`，纯性能优化不改业务逻辑。

**做了什么**
- **`DownloadCenterScreen` 去掉顶层 `speedTick` 计数器**。原实现每秒 `speedTick++`，而它在顶层 composable 被读取，导致整页（`groupByType`、两次 `filter`、`shelfPaths.map`、`liveTasks.map`）每秒全量重算。改为 `SnapshotStateMap`「id → 网速」，由行内读取——**只有正在下载的行会重组**
- **`liveTasks` 改 `derivedStateOf`**：原来每次重组都为每个任务 `t.copy(...)` 产生新对象，`LazyColumn` 的 `itemContent` 因引用变化而全量重组；现在只有合并结果真变化才产生新 List
- `shelfSet`/`shelfCandidates` 用 `remember` 缓存；`EBOOK_EXTS` 提为文件级常量
- **`ResourceSnifferSheet` 去 O(n²)**：链接 Tab 的嵌套 `none{}` 判重（O(scanned × (captured + candidates))）改为先建 URL `HashSet` 再单次过滤，降为 O(n+m)
- **`ThemeManager` 的 ColorScheme 加 `remember(dark, themeColor)`**：否则护眼蒙层 alpha 滑动等任何重组都会 `new` 一份 ColorScheme，让整棵 `MaterialTheme` 内容判定变化

**一个重要的「不可做」判断**：初次想把 `resources` 列表整体 `remember` 缓存，但 `BrowserTab.sniffed`/`downloadCandidates` 是 `mutableStateListOf`（**快照状态列表，读取 size/迭代即自动订阅变更**）。用 `remember(...)` 缓存会**阻断状态订阅、导致嗅探列表不再刷新**。因此只做算法优化，不动缓存结构。这类「看起来能优化但会破坏 Compose 响应式」的点，重构时必须先确认数据源是不是快照状态。

**验证**：编译 + 单元测试通过；MuMu 16416 与 AVD emulator-5558 双设备 16/16 全绿。

**下一批（第 3 批，中风险，必现崩溃）**：整页截图 `Bitmap(width, 20000)` = 86MB OOM/主线程 ANR；`PdfViewerOverlay` 全量渲染且不 recycle（8MB/页）。

## 2026-12-01｜Code Review 第1批：删死代码 + 合并格式化 + 线程安全

**背景**：对 85 个 Kotlin 文件做了系统性审查（DRY / YAGNI / 内存与性能三个维度），按风险递增分四批修复。本次是第 1 批（风险最低），commit `a40ccfc`，净 **-153 行**。

**做了什么**
- **删死代码**：`core/SafeIO.kt` 整文件（82 行零引用，是最讽刺的一项——文档里写着「防御性设计强制要求」，但全项目零调用；其职责已由 `CalmDownloadWorker` 镜像轮换 / `ScriptMarket` 三级镜像 / `RssReaderScreen` 实例容错各自更好地实现）；`ArchiveHelper.novelExtensions`（与 `BookParser` 重复且更旧）、`countImagesInDir`；`CrashReporter.allReports/clearAll`；`EpubReaderScreen` 未用的 `rememberCoroutineScope`
- **合并格式化**：新增 `core/Formatters.kt`，4 份 `formatBytes/formatSize` + 2 份时长格式化合为 2 个函数（19 处调用）。**修复了真实漂移**：两处只到 GB、两处到 TB，>1024GB 会显示 "1024.0 GB"；`zero`/`padHour` 参数保留各处 UI 文案差异（`""` / `"—"` / `"0 B"`）
- **线程安全（P0）**：新增 `ThreadSafeDate`（ThreadLocal 包 SimpleDateFormat）。`BrowserTabManager.now()` 被主线程 `onConsoleMessage` 与 WebView JS 桥线程并发调用，共享实例可能抛 `ArrayIndexOutOfBoundsException` 崩溃
- **安全**：`WebView.setWebContentsDebuggingEnabled` 加 `BuildConfig.DEBUG` 门控（2 处）——release 包此前可被 `chrome://inspect` 读取网页 Cookie/密码
- **清恒假分支**：`KeepAliveStatusSheet` 的 `SDK < M`（minSdk 26）；`RssHubRoutes` 的 `Uri.parse` 无效 runCatching + Elvis 死代码；`EpubReaderScreen` 的 `if (i < 0)`

**验证**：编译 + 单元测试通过；**MuMu 16416 与 AVD emulator-5558 双设备回归 16/16 全绿**。

**遗留待做（第 2–4 批）**
- 第 2 批（低风险，性能）：`DownloadManagerScreen` 每秒全页重组（`speedTick` 顶层读取 + `liveTasks` 每秒 copy）、`ResourceSnifferSheet` O(n²) 过滤、`ThemeManager` 每次重组新建 ColorScheme
- 第 3 批（中风险，必现崩溃）：整页截图 `Bitmap(width, 20000)` = 86MB OOM；`PdfViewerOverlay` 全量渲染且不 recycle（8MB/页）——正确做法已存在于 `ComicReaderScreen.renderPdfPageToCache`
- 第 4 批（中高风险，结构性）：`readInto` 合并下载读循环、`JsonListStore<T>` 合并 12 处 DataStore 样板、`DownloadManager` 11 处主线程 `runBlocking`

## 2026-12-01｜深度探测音频直链 + 嗅探全选批量下载（MuMu 实测驱动）

**做了什么**（用户以 wiki.biligame.com 申鹤语音页为测试目标，发现深度探测对该类页面捕获 0 条音频）
- **根因**：bwiki(bikit) 播放器把 mp3 放在 `<audio src preload="none">` / `.bikit-audio[data-src]` div 里，旧深度探测只对 `<video>/<audio>` 派发**合成 play 事件**（页面上根本没有 audio 元素时无效），且刻意不点播放按钮——而嗅探记录靠 `shouldInterceptRequest` 拦真实网络请求，所以必须让页面真实发起请求。
- **修复**：`DEEP_CLICK_JS` 加音频探测段——先静音化 `HTMLMediaElement.prototype.play`（volume=0/muted，防误响），对每个 `<audio>` 调 `load()`（preload=none 也发元数据请求），无 audio 子元素的 `[data-src]` 播放器 div 派发 `click`；`setInterval` 3 条/400ms 限速，防弱网挤爆连接池。Kotlin 侧解析返回值 `{dl,audio}`，按 `20s + 140ms/条` 动态延长探测窗口（上限 330s），旧版固定 12s 远不够。
- **嗅探面板全选**：音/视频/文档 Tab 增加「全选」操作条——选择模式下条目带勾选框、可整卡点选，「下载所选(N)」批量入队（每条 URL 独立取 Cookie，文件名走 defaultName 规则）。

**改动文件**：`browser/DownloadLinkScanner.kt`、`browser/ResourceSnifferSheet.kt`

**实测结果（MuMu 16416）**
- 深度探测：音频嗅探 0 → **194 条**（页面 188 条语音全覆盖，多语言分轨计入），弱网下约 3 分钟跑完
- 全选：选择模式/取消全选/下载所选(194) 计数正确；单条「离线下载」弹文件名确认 → 下载中心「已完成」显示 mp3、622.9 KB（与嗅探 HEAD 大小一致）✅

**踩坑**
- 宿主浏览器先验证假设省了大弯路：`.bikit-audio` 在播放器初始化后**类名变成** `.bikited-audio`（首次程序化 click 找不到元素就是它），且 `performance.getEntriesByType('resource')` **不含**媒体请求——验证媒体加载要看 `audio.networkState`
- 懒加载页面语音区按滚动增量渲染，DOM 里 audio 数量会随滚动增长；探测跑完一轮后继续滚动再探测，嗅探按 URL 去重自动累加

## 2026-11-29｜图标子集化 -8MB + 五条功能闭环

**做了什么**
- **图标子集化**：移除 `material-icons-extended`（7000+ 图标），换 `material-icons-core` + 本地 `ui/icons/CalmIcons.kt`（58 个缺失图标，path 数据从 google/material-design-icons 官方仓库 Apache-2.0 抓取，脚本自动生成）。20 个文件 105 处 `Icons.Default/Filled/AutoMirrored.Filled.X` → `CalmIcons.X`。**release APK 85MB → 76.9MB**。以后缺图标：把名字加进生成脚本重跑即可（camel→snake_case + Replay10/Forward10 特例）。
- **五条功能闭环**（详见 ARCHITECTURE #8.4 表格）：
  1. 下载→书架：已完成电子书未入架时下载中心顶部横幅一键加入
  2. 阅读→划词：段落长按浮出翻译/AI解释/复制条，翻译失败回落 AI 翻译
  3. RSS→AI 总结：详情顶栏按钮复用 AiSummaryDialog
  4. 脚本产出→下载中心：saveFile 成功后写 LogStore + 已完成 DownloadEntity（url=`calm-script://saveFile`）
  5. 历史→稍后读：条目书签按钮存入「稍后读」分组

**改动文件**：`app/build.gradle.kts`、`gradle/libs.versions.toml`、`ui/icons/CalmIcons.kt`(新)、20 个 UI 文件、`downloader/DownloadManagerScreen.kt`、`reader/UnifiedTextReaderView.kt`、`plugins/RssReaderScreen.kt`、`browser/CalmWebViewContainer.kt`、`browser/BookmarkHistoryScreens.kt`

**踩坑**
- material-icons-core 只有 ~49 个基础图标，比预想少得多——编译器逐个报缺是最佳清单来源
- GitHub raw 批量抓取会限流，并发抓取时每次缺的图标都不同；重试 3 次 + 降并发才稳定
- CRLF/LF 混合仓库里用 Python 做"锚点替换"时 `replace(...,'\n')` 不带 `\r` 会**静默失败**（连 assert 都帮不上，因为 replace 本身不 assert）——多次 import 补丁因此丢掉，第二次才补上。教训：锚点替换后必须 grep 验证目标存在

**遗留**：RSS「AI总结」与阅读器划词条未做端到端点击验证（需订阅源/AI 配置）；下载→书架横幅需真实下载后触发，逻辑同源已过编译与空态检查。

**装机回归（MuMu 16416）**
- 图标子集化首装发现部分图标渲染成**实心方块**：material SVG 常带 `d="M0 0h24v24H0z" fill="none"` 画布占位路径，生成器强制填黑所致。修正为跳过 `fill="none"` 路径后全部正常（commit e535c7d）。
- 已验证：主页/底栏图标渲染 ✅、下载中心四 tab ✅、书架空态 ✅、历史→稍后读（Toast + 书签「稍后读」分组出现）✅。

## 2026-11-29｜清理 ARCHITECTURE #7 已知问题（#2/#3/#4/#7）

**做了什么**
- `NetworkClient.rewriteUrl`：原来 `startsWith` 判 github.com + 一行重复的 githubusercontent.com（还漏 raw/gist 子域）。改成按 host 精确匹配 `github.com` + 全部 `*.githubusercontent.com` 子域，无效 URL 不改写。
- `DownloadDatabase`：移除 `fallbackToDestructiveMigration`——它会让缺迁移时静默清空下载任务表，覆盖掉已有 Migration 的保护意义。后续加列必须配 Migration，缺了就崩（大声暴露）。
- 删除 `BookParser.parseDocx` 全链路死代码（parseDocx/extractDocxBlocks/assembleDocxChapters/DOCX_* 常量/DocxBlock），及 `UnifiedTextReaderView` 的 `{{tbl:}}` 渲染分支与 `ReaderTable`——docx 已全部路由到 OfficeDocumentReader（docx-preview），纯文本表格方案无生产者。
- `RssReaderScreen` 注释 `ReaderScene.RSS_READER` → `RSS`。
- ARCHITECTURE.md #7 已知问题清到只剩 rar/7z（= 功能清单 #2）；#6/#8 已被 pptx-renderer 与 ScriptMarket 覆盖，一并移除。

**改动文件**：`NetworkClient.kt`、`downloader/DownloadDatabase.kt`、`plugins/RssReaderScreen.kt`、`reader/UnifiedTextReaderView.kt`、`reader/novel/BookParser.kt`（-286 行）

**踩坑**
- 用 Python 脚本批量删代码时两次误删括号（找函数收尾 `}` 用了 `strip()` 会命中函数体内的缩进 `}`；CRLF 文件按裸 `'}'` 比较永远失配），编译错误后从 git 恢复重做。教训：**批量删代码先 git 干净、脚本定位收尾括号必须精确匹配列 0 + rstrip('\r')，删完立刻编译**。

## 2026-11-29｜小窗播放器 UI 改为参考图样式

**做了什么**
- 用户提供参考图，要求小窗 UI 照此改造，**标题部分维持现方案**。
- 完全自定义控制条，关闭 PlayerView 内置控制（`useController = false`）。
- 顶部渐变工具栏：投屏（置灰占位）· 解码模式 · 倍速菜单（0.5~2.0×）。
- 底部渐变控制条：播放/暂停 · 当前时间 · 可拖动进度条 · 总时长 · 全屏。
- 控制条 3 秒无操作自动隐藏；进度每 500ms 轮询。
- 标题底栏（文件名 + 全屏 + 关闭）保持原样，拖动窗口仍走底栏。
- 手势全部保留：单击切控制条 / 双击左右快退快进 / 左右半屏上下滑亮度音量。

**改动文件**
- `media/FloatingVideoWindow.kt`

**遇到的问题**
1. 控制状态（positionMs/durationMs 等）原先声明在 `player = remember{}` 之后，
   而 listener 内部引用它们 → 编译报 unresolved。把状态声明整体移到 player 之前。
2. 控制条里的 `AnimatedVisibility` 被 `ColumnScope` 重载劫持 → 改用全限定名显式调用。
3. heredoc 写含三引号的 Kotlin 会冲突 → 改为先写临时文件再插入。

**验证**
本机起了 dufs（`dufs.exe -b 0.0.0.0 -p 5000`）提供测试视频，模拟器经 `10.0.2.2:5000` 访问：
播放正常，控制条布局与参考图一致（截图确认：投屏/系统解码/1.0× + 00:30/进度条/全屏）。

---

## 2026-11-29｜播放器 H265 方案 C：故障诊断 + 失败可见 + 降画质重试

**做了什么**
- 调研了 4 个 H265 软解方案（写入 ARCHITECTURE #8.3.1），结论：先做零体积的「探测+提示」，软解按日志统计决定。
- 新增 `PlaybackDiagnostics`：设备编码能力探测、片源编码识别（Format/文件/URL）、ExoPlayer 错误分类、用户可读文案、结构化日志。
- 全屏播放器：**首次有了错误处理**（此前完全空白，黑屏无提示），错误弹窗含「重试 / 切换低画质 / 外部播放器」。
- 小窗播放器：错误以浮层显示，同样带重试与外部播放出口。
- 自动降画质重试：多码率源首次失败自动切最低码率重试一次。
- 打开前预警：拿到真实编码后若设备不支持，顶部横幅提示（非阻断）。

**改动文件**
- 新增 `media/PlaybackDiagnostics.kt`（约 330 行：探测/分类/文案/日志/预警）
- 修改 `media/CalmVideoPlayerScreen.kt`（onPlayerError、失败弹窗、预警条、降画质重试）
- 修改 `media/FloatingVideoWindow.kt`（小窗错误浮层）

**结构化日志格式**（为后续统计软解需求准备的）
```
kind=SOURCE_ERROR codec=unknown support=true code=ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
sdk=32 dev=Xiaomi_24031PN0DC hevc=true/false url=... note=ui=floating
```
以后想判断「H265 播不了占多少」，统计 `codec=HEVC` 且 `support=false` 即可。

**验证**
- 无效地址触发 → 小窗显示「视频加载失败 / 可能是网络问题…」+ 重试/外部播放按钮（截图确认）
- logcat + 操作日志页均出现结构化记录
- MuMu（API 32）设备能力：HEVC 硬解 ✓、HEVC Main10 ✗（`hevc=true/false` 已如实记录）

**遇到的问题**
- 全屏播放器此前**没有任何玩家错误监听**，用户遇到不支持的编码只能看到黑屏。这轮补上后，同类问题都会进入日志。

---

## 2026-11-29｜防御性设计写入长期规范（用户要求）

**做了什么**
- 用户明确要求：**后续新增小功能时也要考虑防御性设计**，并写入规划。
- 在 `ARCHITECTURE.md` 新增 **#8.5 防御性设计规范（长期约束 · 新功能必须遵守）**：
  - 三条硬规则表（失败可见 / 降级路径 / 重试上限），每条都配了本项目真实反例
  - `core/SafeIO.kt` 的使用示例
  - **7 条新功能自检清单**（网络请求、文件解析、第三方库、长耗时、降级、落盘、异常边界）
  - 待补项：WebView 白屏兜底、逐步迁移到 `SafeIO.attempt`
- `AGENTS.md` 新增「防御性设计(新增功能强制)」章节——每次会话自动加载，不会被遗忘。

**改动文件**
- `ARCHITECTURE.md`（#8.3 计划表加一行 + 新增 #8.5，原 #8.5 顺延为 #8.6）
- `AGENTS.md`（新增强制章节）

---

## 2026-11-29｜精简扫码 + 崩溃上报 + 防御性设计 + 可发现性 + 免责声明

**做了什么**
- **精简**：移除扫码/生成二维码（用不上），连带去掉 zxing + CameraX 四个模块与 CAMERA 权限，release 体积 85.9 → **80.9MB**。
- **崩溃上报**：新增 `CrashReporter`（全局捕获 → 文件 + LogStore），日志页顶栏一键复制报告。
- **防御性设计**：新增 `SafeIO`（失败可见/降级/重试上限三规则）；Office 阅读器渲染超时 15 秒给出「重试/返回」。
- **可发现性**：主页搜索栏下加「下载/文件/书签/RSS/设置」快捷条。
- **免责声明**：设置页「关于」+ 脚本市场，文案统一在 `core/Disclaimer.kt`；新增 README。
- **DEV_LOG 规则**：补归档规则（>30 条移入 `docs/dev-log-archive/`）与「写什么/不写什么」。

**改动文件**
- 删除：`browser/QrScannerScreen.kt`、`browser/QrCodeDialog.kt`
- 新增：`core/CrashReporter.kt`、`core/SafeIO.kt`、`core/Disclaimer.kt`、`README.md`
- 修改：`MainActivity.kt`（快捷条、移除扫码）、`CalmApp.kt`（安装崩溃捕获）、
  `SettingsScreen.kt`（免责声明）、`AppLogScreen.kt`（崩溃报告按钮）、
  `ScriptMarketDialog.kt`（免责声明）、`OfficeDocumentReader.kt`（超时+完成信号）、
  `DownloadManagerScreen.kt`（DownloadCenterEntry）、`build.gradle.kts`、`AndroidManifest.xml`

**验证**
- 崩溃捕获：自造崩溃 → `files/crashes/crash_*.txt` 字段完整（时间/线程/Android 12/机型/版本/堆栈）
- 主页快捷条显示正常，「文件」直达文件管理 Tab
- 设置页免责声明 5 条完整显示
- 单元测试 8/8 通过

**遇到的问题**
1. 用 Python 写 Kotlin 字符串时 `
` 被写成真实换行，**第三次踩同一个坑**（之前两次是 JS 和 Kotlin）。
   教训：多行文案一律用三引号常量或编辑工具，禁止用脚本拼接带转义的字符串。
2. DEV_LOG 头部被脚本误改截断，已重建。
3. `BuildConfig` 未启用，调试崩溃按钮方案放弃，改用临时 combinedClickable 验证后删除。

---

## 2026-11-29｜分叉体检 + 本地提交 + CI/发布/测试文档 + TimedDns

**做了什么**
- **分叉体检**：确认本地 `main` 与远端 `origin/main` 是**两套独立代码**
  （本地单模块 `com.example.calm` 83 个 kt；远端多模块 `com.calm.core.*` 41 个 kt，v0.1.0~v0.3.0）。
- **远端归档**：远端历史保留在 `remote-legacy` 分支（指向 `0aa86db`），不再开发。
- **本地提交**：把压了一周的 38 个文件按功能拆成 12 个 commit。
- **补 CI**：`.github/workflows/build.yml`（此前仓库无 workflows，AGENTS 里「push 自动构建」实际不成立）。
- **接回签名**：`signingConfigs` 读 `keystore.properties` → 环境变量，缺签名时打未签名包不中断。
- **补文档**：`RELEASE.md`（发版清单）、`TESTING.md`（三层测试 + 6 条坑）。
- **修 TimedDns**：DNS 解析加 5 秒超时。

**改动文件**
- `calm/.github/workflows/build.yml`（新增）
- `calm/app/build.gradle.kts`（signingConfigs）
- `calm/app/src/main/java/com/example/calm/NetworkClient.kt`（TimedDns 接入）
- 工作区：`RELEASE.md`、`TESTING.md`（新增）、`AGENTS.md`（Git 节奏 + 分支说明）

**遇到的问题与解决**
1. 本地与远端文件路径几乎不重合（`com/example/calm` vs `com/calm/core`）→ 确认是两套实现，非普通落后。
2. 远端 CI 写死 `gradle-version: 8.4`，本地 wrapper 是 9.5 → 新工作流改用仓库自带 `./gradlew`。
3. `secrets` 不能用在 step 级 `if:` 条件 → 改为 step 内用 `env` 判断，没有密钥就构建未签名包。
4. APK 85MB 偏大（未压缩资源），待后续处理。

---
个大 bug，就在**顶部**追加一条（新→旧）。
---

## 2026-11-29｜单元测试框架 + BookParser 测试（任务 17）

**做了什么**
- 项目此前**从未真正跑过测试**：`ExampleUnitTest` 缺 JUnit 依赖，`connectedAndroidTest` 缺 runner 配置。
- 补齐测试基础设施，并写了第一套解析回归测试。
- **顺带修掉一个真实 bug**：TXT 正文中间的 `\u0000` 未被清理（原 `trim` 只清首尾）。

**改动文件**
- `app/build.gradle.kts`：新增 `testImplementation junit / kotlinx-coroutines-test`、
  `androidTestImplementation androidx.test.ext:junit / runner / espresso`，并补
  `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`
- 新增 `app/src/test/java/com/example/calm/reader/novel/BookParserTest.kt`（8 个 JVM 用例）
- 新增 `app/src/androidTest/java/com/example/calm/reader/novel/OfficeParserTest.kt`（5 个设备用例）
- `reader/novel/BookParser.kt`：`loadTxtChapter` 清理 `\u0000`
- `scripts/ui-regress.sh`：支持 `--unit` / `--all`，并修复若干稳定性问题

**测试覆盖**
| 层 | 用例 | 结果 |
|---|---|---|
| JVM | TXT UTF-8 / GBK / UTF-16+BOM 解码、NUL 清理、章节切分、EPUB spine 顺序、空文件、扩展名识别 | **8/8 通过** |
| 设备 | DOCX 标题切章、表格行单元格、缺 document.xml 报错、PPTX 文本提取 | **5/5 通过** |
| UI | 长按菜单九项 + 打开方式 + 属性 + docx 阅读器 | **16/16 通过** |

**遇到的问题与解决**
1. `Unresolved reference 'junit'` → 项目从未声明测试依赖，补上。
2. DOCX 在 JVM 测试里报「DOCX 解析失败」→ `XmlPullParser` 是 Android 运行时实现，纯 JVM 无实现 → DOCX/PPTX 用例移到 `androidTest`。
3. `ClassNotFoundException: android.test.InstrumentationTestRunner` → 补 `testInstrumentationRunner`。
4. `connectedDebugAndroidTest` 跑完会**卸载 app** → 回归脚本需先重装。
5. 新装 app 首次进文件管理有「请授予全盘存储权限」弹窗挡住 UI → 回归前用 `cmd appops set ... MANAGE_EXTERNAL_STORAGE allow` 预授权。
6. 更多抽屉默认只露上半部分 → 定位文本前先上滑一次。
7. 回归末尾未退出阅读器，导致下次运行停在旧页面 → 结尾补返回键。

---

**做了什么**
- app 内新增「脚本市场」：拉取 calm-scripts 仓库的 `scripts.json`，列表展示并可一键安装/更新脚本。
- 清单三级镜像回退（GitHub Pages → jsDelivr → raw.githubusercontent）。
- 下载后**校验 sha256**（清单声明了才校验），不匹配自动换镜像重试。
- 记录每个脚本已安装的版本，界面区分「未安装 / 已安装 vX / 可更新」。
- 本地 `scripts.json` 补入「小说/漫画下载」条目（v0.8.0 + sha256）。

**改动文件**
- 新增 `plugins/ScriptMarket.kt`（清单拉取、镜像回退、sha256 校验、安装、版本记录）
- 新增 `plugins/ScriptMarketDialog.kt`（市场 UI）
- 改 `plugins/UserscriptSheet.kt`（顶栏加「市场」入口）
- 改 `calm-scripts/scripts.json`（新增 linovelib-downloader 条目）

**实测**：面板 →「市场」→ 拉到远程清单 → 点「安装」→ sha256 校验通过 → 状态变为「已安装 v1.0.0」、按钮变「重装」→ 关闭后本地脚本数 0 → 1。

**待办**：`calm-scripts` 本地 `scripts.json` 与脚本需 push 后才对线上生效（当前线上仍是旧清单，只有示例脚本）。

---

**做了什么**
- 新增离线 PPTX 渲染器：直接用 JSZip 解 OOXML，按 slide 顺序还原**标题/正文文本框（含项目符号、加粗、字号、颜色、对齐）、表格（含单元格底色）、图片**，按原始页面比例缩放铺满屏宽。
- `OfficeDocumentReader` 按扩展名分流 `calmRenderDocx` / `calmRenderPptx`。
- 顺带修复了 docx/pptx 阅读器偶发「停在正在渲染」的**注入时序竞态**。

**改动文件**
- 新增 `app/src/main/assets/docxviewer/pptx-renderer.js`
- 改 `assets/docxviewer/viewer.html`（引入渲染器 + PPT 样式）
- 改 `reader/OfficeDocumentReader.kt`（pptx 分流、`onPageFinished` 内直接注入 + 兜底补发、调试开关）

**实测**：3 页样张（标题页 / 列表+表格页 / 图片页）全部正确渲染。

**遇到的问题与解决**
1. `zip is not defined`：第二个 `.then(function(ctx))` 在 `JSZip.loadAsync().then(function(zip))` 作用域之外 → 用 `zipRef` 提升。
2. `SyntaxError: Invalid or unexpected token`：Python 写文件时 `'\n'` 被写成真实换行，**整个 JS 文件不执行**（与之前 Kotlin 同款坑）→ 改用编辑工具，并写脚本检查未闭合字符串。
3. `r:id` 属性在 XML DOM 里 `getAttribute('r:id')` 返回 null → 改用 `getAttributeNS(NS_R, 'id')`，并加两级兜底（rels 顺序 → 文件名排序）。
4. 页面停在「正在渲染…」：注入发生在 `LaunchedEffect` 里依赖 `webView` 状态，存在时序竞态 → 改到 `onPageFinished` 中直接注入，另加「页面就绪但未渲染」时补发。
5. 表头白字配白底看不见 → 解析 `tcPr > solidFill` 输出单元格底色。

---

## 2026-11-29｜pptx 渲染支持（任务 1）

**做了什么**
- 新增离线 PPTX 渲染器：用 JSZip 解 OOXML，按 slide 顺序还原**标题/正文文本框（含项目符号、加粗、字号、颜色、对齐）、表格（含单元格底色）、图片**，按原始页面比例缩放铺满屏宽。
- `OfficeDocumentReader` 按扩展名分流 `calmRenderDocx` / `calmRenderPptx`。
- 顺带修复 docx/pptx 阅读器偶发「停在正在渲染」的注入时序竞态。

**改动文件**
- 新增 `app/src/main/assets/docxviewer/pptx-renderer.js`
- 改 `assets/docxviewer/viewer.html`（引入渲染器 + PPT 样式）
- 改 `reader/OfficeDocumentReader.kt`（pptx 分流、`onPageFinished` 内直接注入 + 兜底补发、调试开关）

**实测**：3 页样张（标题页 / 列表+表格页 / 图片页）全部正确渲染。

**遇到的问题与解决**
1. `zip is not defined`：第二个 `.then(function(ctx))` 在 `JSZip.loadAsync().then(function(zip))` 作用域之外 → 用 `zipRef` 提升。
2. `SyntaxError: Invalid or unexpected token`：写文件时 `'\n'` 被写成真实换行，**整个 JS 文件不执行**（与 Kotlin 同款坑）→ 改用编辑工具，并加未闭合字符串检查脚本。
3. `r:id` 在 XML DOM 里 `getAttribute('r:id')` 返回 null → 改 `getAttributeNS(NS_R, 'id')`，并加两级兜底（rels 顺序 → 文件名排序）。
4. 页面停在「正在渲染…」：注入写在 `LaunchedEffect` 里依赖 `webView` 状态，存在时序竞态 → 改为 `onPageFinished` 内直接注入 +「就绪但未渲染」时补发。
5. 表头白字配白底看不见 → 解析 `tcPr > solidFill` 输出单元格底色。

---

## 2026-11-29｜UI 自动化脚本（任务 18）

**做了什么**
- 新增两个可复用脚本，把此前手动 adb 流程固化成回归测试：
  - `calm/scripts/adb-ui.sh`：UI 操作原语（tap / **long（motionevent 长按）** / swipe / text / key / dump / find / has / wait / shot / start / stop）。
  - `calm/scripts/ui-regress.sh`：一键回归，7 组 16 项断言（主页、下载中心、文件管理、长按九项菜单、打开方式子菜单、属性对话框、docx 阅读器）。`--build` 可先构建安装。

**结果**：`./ui-regress.sh` → **16/16 通过**

**遇到的问题与解决**
1. **MuMu 无独立触摸设备，`input swipe` 同点长按不触发** → 改用 `input motionevent DOWN x y; sleep; UP x y`，稳定可用。
2. `find "下载"` 会匹配到「下载中」Tab → `find` 增加 `=` 前缀精确匹配。
3. `$("$UI" find ...)` 展开成两个参数、空值时触发 `unbound variable` → 统一 `read -r c1 c2 <<< "$C"` 再 tap。
4. 子菜单展开后菜单项整体下移，`属性` 按旧坐标点不中 → 先收起子菜单再重新定位。
5. Python 批量改 shell 脚本时 `\t` 转义多层丢弃导致 patch 没生效 → 关键改动改用编辑工具直接改。

---

## 2026-11-29｜docx 改用 docx-preview 忠实渲染

**做了什么**
- 弃用「纯文本提取 + `{{tbl:}}` 标记」方案，改为在 WebView 中用 **docx-preview + JSZip** 渲染 docx，忠实还原：标题层级、真表格（行列/边框/表头底色）、有序列表、代码行、图片、加粗。
- 新增 Office 文档阅读器界面；`NovelReaderScreen` 的 docx/pptx 入口分流到它。
- 深色模式适配；手机流式排版（去掉 A4 定宽分页）。

**改动文件**
- 新增 `calm/app/src/main/assets/docxviewer/{docx-preview.min.js, jszip.min.js, viewer.html}`（离线打包，Apache-2.0 / MIT）
- 新增 `reader/OfficeDocumentReader.kt`
- 改 `reader/NovelReaderScreen.kt`（入口分流）
- 改 `reader/novel/BookParser.kt`（表格行改为 Tab 分隔的 `{{tbl:}}` 编码，保留备查；含表格且无标题样式的文档整本单章输出）
- 改 `reader/UnifiedTextReaderView.kt`（新增 `ReaderTable()`，旧方案渲染用）

**遇到的问题与解决**
1. 纯文本方案根本无法表达表格：17 个表格的单元格被拍成独立段落，行列关系全丢 → 改用成熟渲染库。
2. 表库选型：docx4j-android 体积大/手机上解析 30s+；Apache POI 在 Android 兼容差；mammoth.js 只保留语义不保样式 → **选 docx-preview**（最贴近 Word 原貌，库共约 170KB）。
3. 深色模式用 `*{color:white}` 一刀切，表格斑马纹底与白字叠加后变成「黑字压灰底」看不见 → 只改文本元素颜色并清空 `td/th` 背景色。
4. 表格被压窄、右侧裁切 → `section.docx{width:100%;padding:16px 14px;box-sizing:border-box}` + `table{width:100%;table-layout:auto;word-break:break-word}` + `col{width:auto!important}`。
5. Python 脚本批量改 Kotlin 时，`'\n'` 转义被写成真实换行导致编译失败 → 改用 Edit 工具或 `Regex("[\\r\\n]+")`。

**已知**：pptx 也走该阅读器，但 docx-preview 只支持 Word 格式，pptx 会失败（待单独接入）。

---

## 2026-11-29｜文件管理：长按操作菜单

**做了什么**
- 长按文件/文件夹弹出底部操作表：**打开方式（含「以漫画模式打开」）/ 复制 / 移动 / 重命名 / 多选 / 删除 / 压缩为 ZIP / 属性 / 分享**。
- 「打开方式」按文件类型给出可用项：阅读器 / 播放器 / 图片查看器 / 免解压预览 / 漫画模式。
- 属性对话框：名称、位置、类型、大小（目录递归，后台计算）、文件数、修改时间。
- 分享走 FileProvider；压缩用 `ArchiveHelper.zipFiles`。

**改动文件**
- `files/FileManagerScreen.kt`：新增 `FileActionSheet()`、`FileProps`、`propRow()`、`dirSize()`、`mimeOf()`、`shareFile()`；`actionTarget` / `propertyFile` 状态；目录浏览与分类列表两处长按均接入。

**遇到的问题与解决**
1. 原「长按压缩包直接进漫画模式」与需求冲突 → 移入「打开方式」子菜单。
2. 分类聚合列表的长按原是空实现 `{ }` → 一并接入。
3. MuMu 无独立触摸设备，`input swipe` 同点长按不触发 → 改用 **`input motionevent DOWN x y; sleep 1.2; input motionevent UP x y`** 可稳定注入长按。

---

## 2026-11-28｜文件管理打开文档：进阅读器、不入书架 + epub 被当压缩包

**做了什么**
- 文件管理打开的小说/漫画**不再自动加入书架**（只做临时阅读）。
- 修复 epub/jar 点击打开「免解压预览」而不是阅读器的问题。

**改动文件**
- `MainActivity.kt`：`openNovel/openComic` 增加 `addToShelf` 参数；新增文件管理专用回调。
- `downloader/DownloadManagerScreen.kt`：新增 `onOpenFile(file, asComic)`，文件管理 Tab 改走它。
- `files/FileManagerScreen.kt`：`dispatch()` 中小说格式判断提到压缩包判断之前；文件图标判断同样调整并用 `BookParser.novelExtensions` 全集。

**遇到的问题与解决**
- `ArchiveHelper.isArchive` 包含 `zip/cbz/jar/epub`，且判断在小说格式之前 → epub 一律走压缩包预览。

---

## 2026-11-28｜网页漫画模式：双指缩放 + 双击 + 拖动

**做了什么**
- 条漫单图支持双指捏合 1–5x、双击放大 2.5x / 复位、放大后单指拖动平移（按容器尺寸做边界 clamp）。
- 未放大时手势不消费，LazyColumn 正常滚动；放大态拖动不会误翻页。

**改动文件**
- `plugins/WebComicModeSheet.kt`：新增 `ZoomableComicImage()`。

---

## 2026-11-28｜PDF 横屏看不到整页 + 修「批量抓图/漫画模式扫不到图」

**做了什么**
- PDF 阅读器横屏无法看到完整页面 → 改用 `ContentScale.Fit`。
- 漫画模式扫到的都是懒加载占位图 → 扫描 JS 优先取 `data-original/data-src` 并过滤占位符。

**改动文件**
- `files/PdfViewerScreen.kt`：`ZoomablePdfPage` 的 `FillWidth` → `Fit` + `fillMaxSize`。
- `plugins/BatchImageGrabberSheet.kt`：`IMAGE_SCAN_JS` 增加懒加载/占位过滤。
- `CalmApp.kt`（新增）+ `NetworkClient.kt`：图片防盗链 Referer 拦截器（图床 `readpai.com` 无 Referer 403）。

**遇到的问题与解决**
- 原来按 `currentSrc||src||data-src` 取值，懒加载图 `src` 是 `sloading.svg`，导致 34 张图里 33 张是占位符。

---

## 2026-11-28｜浏览器适配轻小说文库（UA 带 wv 导致正文缺失）

**做了什么**
- 默认 UA 剥离 `; wv` 与 `Version/4.0`，站点不再返回「浏览器不受支持」占位页/截断正文。

**改动文件**
- `identity/IdentityManager.kt`：新增 `sanitizedDefaultUa()`。
- `browser/CalmWebViewContainer.kt`：UA 切换处改用净化 UA；`CalmBridge` 新增 `saveFile/saveFileAsync/fetchHtml/fetchHtmlAsync/fetchBinary/fetchBinaryAsync/toast`；脚本注入改 `evaluateJavascript`；`userScripts` 改传 getter。

**遇到的问题与解决**
1. 章节页只显示标题、正文 104 字符 → UA 含 `wv` 被识别为 WebView。
2. 脚本导入后不生效 → `createWebView` 捕获了 `userScripts` 快照，改为 getter。
3. 重复导入同一脚本产生多条 → `parseScript` 的 id 改为 `namespace+name` 的稳定 UUID。
4. **同步 JS 桥把渲染进程卡死（页面假死、CDP 无响应）** → 新增 Async 版桥方法 + 4 线程池 + `window.__calmBridgeCb` 回调。

---

## 2026-11-27～28｜油猴脚本：小说/漫画下载（轻小说文库）

**做了什么**
- 新增用户脚本 `小说/漫画下载`：轻小说文库（linovelib/bilinovel）整卷/整本打包 **EPUB（含插图）或 TXT**，保存到 `Download/文档`。

**改动文件**
- `calm-scripts/scripts/linovelib-downloader.user.js`（v0.8.0）
- 平台侧：见上一条（CalmBridge 三个异步接口 + 注入修复）

**遇到的问题与解决**
1. 站点对非浏览器请求返回占位页 / 正文截断到 ~500 字 → 只有**页面内 `fetch`** 能拿全文；桥抓只做兜底。
2. 移动站分页器是 JS 生成，HTML 里没有「下一页」链接 → 从 `ReadParams.url_next` 解析，同章 `_id_2.html` 才算分页。
3. 图床 `img3.readpai.com` 无 Referer 返回 403 → 走原生桥并带 Referer。
4. **整本下载 162 张插图失败** → 排查结论：不是断网，是图床 200 但传输 stall（124KB 要 28s，换代理同样）→ 脚本改为**限并发 3 + 单图重试 3 次 + 失败再补一轮 + 面板显示进度**；桥侧 readTimeout 提到 60s、加 `Connection: close`、`Accept-Encoding: identity`。第 4 卷实测 23 张图 23 成功 / 0 失败。
5. 章节偶发 5xx 丢章 → 任意错误都退避重试 3 次。
6. 实测第 4 卷 EPUB：正文 61,832 字 + 24 张图（桌面版同卷 64,526 字，差异为站点目录装饰文本）。

---
