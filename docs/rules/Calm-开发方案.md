# Calm 安卓工具箱 · 开发方案

> **依据文档**：《Calm · 完整产品设计方案 v5.4》（`Calm-完整产品设计方案.html`）
> **发布流程依据**：《通用发布提示词》（`../ops/通用发布提示词.md`，Git → 构建 → 产物交付）
> **编制日期**：2026-11-16　**状态**：已评审锁定（决议记录见第十二章）
> **开发假设**：单人开发 + AI 辅助，全职投入；如多人参与，Phase 2/3/4 可并行压缩总周期。

---

## 一、文档目的与范围

产品设计方案（v5.4）已完整定义「做什么」；本方案解决「怎么做、按什么顺序做、做到什么程度算完成」：

1. 将 264 项功能裁剪为可交付的版本范围（v1.0 / v1.1 / 暂缓）；
2. 锁定技术方案基线与 12 项待评审技术决策（对应设计方案第十五章）；
3. 将 8 个阶段细化为带交付物与验收标准的工作包；
4. 定义工程规范、CI/发布流程（对齐通用发布提示词）与测试策略；
5. 建立风险清单与 Calm 项目档案（首次建档）。

---

## 二、版本范围划分

| 版本 | 范围 | 功能数（约） | 说明 |
|---|---|---|---|
| **v1.0 正式版** | 全部「高」优先级 + 与五大闭环直接相关的「中」优先级 | ~210（高150 + 中60） | 五大闭环完整可用，达到设计方案全部性能指标 |
| **v1.1** | 剩余「中」优先级（自定义主题色、生物识别、导出备份、投屏 PiP 细项等） | ~25 | 正式版后 4-6 周内迭代 |
| **v1.x 暂缓** | 全部「低」优先级 | ~29 | AI 接口、小说打包下载、网盘解析、RSS、漫画打包、GitHub 辅助、网页调试、投屏、截图/GIF、皮肤导入导出。**已确认（2026-11-16）：前几个版本（v1.0 / v1.1）均不做，后续版本再评估是否启动** |

**v1.0 明确不含（从设计方案 Phase 7 中移出，待确认）**：
`AI-001~005`、`NB-001~010`、`CP-001~003`、`RS(RSS)-001~003`、`BR-014/015/028/034`、`PL-018/019`、`TH-012`。
> 理由：均为「低」优先级，不影响五大闭环；小说打包与网盘解析还涉及持续的反爬维护成本，推迟到主体验稳定后再评估。

---

## 三、技术方案基线

### 3.1 技术栈（锁定，对应设计方案 7.3）

| 项 | 选型 | 版本 |
|---|---|---|
| 语言 / UI | Kotlin / Jetpack Compose | 1.9.x / 1.5.x |
| 架构 | MVVM + Clean Architecture（四层：Presentation / Domain / Data / Platform） | — |
| 构建 | Gradle 8.x + AGP 8.1+ + JDK 17，minSdk 24，targetSdk 34 | — |
| DI / 异步 | Hilt 2.48.x / Coroutines 1.7.x + Flow | — |
| 网络 | OkHttp 4.x + Retrofit | — |
| 存储 | Room 2.6.x + DataStore 1.0.x + SharedPreferences | — |
| 媒体 | Media3 ExoPlayer 1.2.x + FFmpeg 6.x 裁剪版（6 解码器 / 4 封装，见设计方案 7.4） | — |
| 图片 / HTML / 二维码 / 压缩 / PDF | Coil 2.5.x / Jsoup 1.17.x / ZXing 3.5.x / Commons Compress 1.25.x / PdfRenderer | — |
| 加密 | Android Keystore + AES-256-GCM（密码管理器） | — |

### 3.2 工程结构（对应设计方案 7.2，按 Phase 逐步启用）

```
app                       # 壳工程，Phase 1 创建
├── :core:common          # 通用工具/主题/组件库          Phase 1
├── :core:settings        # 设置中心/防杀/主题            Phase 1（骨架）
├── :library:webview      # WebView 封装/本地代理         Phase 2
├── :core:browser         # 浏览器/嗅探/脚本/广告拦截      Phase 2（广告拦截 Phase 7）
├── :core:downloader      # 下载引擎/队列/前台服务        Phase 3
├── :core:player          # 播放器/小窗/手势              Phase 4
├── :library:ffmpeg       # FFmpeg JNI 封装              Phase 4
├── :core:filemanager     # 文件浏览/查看器               Phase 5
├── :core:reader          # 书架/阅读器/规则/TTS          Phase 6
├── :core:translate       # 在线/本地翻译                 Phase 7
├── :core:privacy         # 隐私/密码管理器               Phase 7
├── :core:ai / :data:*    # 暂缓（v1.x）                  —
```
> 采用「按阶段落模块」策略：每个 Phase 开始时才创建对应模块，避免空壳模块拖慢增量构建。

### 3.3 数据存储（对应设计方案第六章）

- Room 表：`download_task`（字段见设计方案 6.6）、`reading_progress`、`bookmark`、`history`、`app_log`（24h 定时清理）、`password_entry`（AES-256-GCM 加密列）；
- SharedPreferences(JSON)：皮肤库 `skins`、阅读器排版 `reader_settings`、网页阅读模式 `reading_mode_settings`（**两者独立存储**）、主题色 `theme_config`；
- 缓存：DiskLruCache 三分（图片 / 网页 / 翻译），LruCache 内存层。

### 3.4 构建与体积

- ABI：v1.0 保留全架构（arm64-v8a / armeabi-v7a / x86 / x86_64），预估 200-250MB（180-220MB 基础 + yt-dlp 随主体 20-30MB，**已确认集成**）；
- 优化项常开：WebP 资源、R8 + shrinkResources、仅内置 zh-rCN + en；
- **预留开关**：`abi-split` 产物（按架构拆分 APK）、「FFmpeg 动态下发」（主体降至 80-100MB）、「yt-dlp 改按需下载」，Phase 8 按实测体积决定是否启用。

---

## 四、Phase 0 · 技术评审与预研（新增阶段，1-2 周，可与 Phase 1 并行）

设计方案第十五章 12 项待确认项，全部在此阶段闭环。每项给出建议默认方案，评审通过即锁定：

> **2026-11-16 评审结论：12 项全部锁定，无异议；其中 #2 调整为「集成 yt-dlp」。** 下表结论均已确认，剩余验证类任务（FFmpeg 编译测试、B 站探针、华为真机验证）在 Phase 1-3 窗口内执行。

| # | 评审项 | 建议默认方案 | 结论 |
|---|---|---|---|
| 1 | B 站 playurl 可用性 | 写独立探针 App 验证（含 referer/防盗链），接口层独立成 `BiliResolver` | ✅ |
| 2 | YouTube 是否集成 yt-dlp | **集成（已确认）**：随主体打包约 +20-30MB，处理 signatureCipher/n-sig，解析器支持更新；若 Phase 4 出包超 250MB 则改按需下载 | ✅ 调整 |
| 3 | 华为播控卡片兼容性 | 借真机（Mate 40 Pro / P50）先跑 MediaSession Demo 验证 | ✅ |
| 4 | 多标签是否进程隔离 | **不隔离**：池化(3-5) + 标签上限 10 + onTrimMemory 冻结 + 标签栈持久化恢复 | ✅ |
| 5 | 本地翻译库适配难度 | v1.0 仅做在线翻译 + 缓存；本地库（Argos 优先）推迟 v1.1 | ✅ |
| 6 | 密码管理器主密码策略 | 无找回（免责声明已声明）；强度校验 ≥8 位含大小写数字；5 次错误锁定 5 分钟 | ✅ |
| 7 | AI 服务商 | 暂缓（随 AI 模块推迟） | ✅ |
| 8 | 品牌跳转适配范围 | v1.0 覆盖华为/小米/OPPO/vivo/三星/一加 + 通用回退（设计方案 4.4 表） | ✅ |
| 9 | FFmpeg 裁剪版完整性 | 按设计方案 7.4 配置先行编译，用样例集（mp4/mkv/webm/mp3）跑转码/合并/截取 | ✅ |
| 10 | 小说打包反爬 | 随模块暂缓 | ✅ |
| 11 | HTTPS 嗅探方案 | **默认无证书降级**（HTTP 代理 + JS 注入 hook video/audio src）；CA 证书方案作为可选增强 | ✅ |
| 12 | 广告规则来源与更新 | AdGuard 规则子集内置 + 用户可导入；预编译为域名哈希 + 选择器树 | ✅ |

**Phase 0 交付物**：12 项结论表、FFmpeg 裁剪版 so 样例、B 站解析探针结论、华为真机 MediaSession 验证记录。

---

## 五、阶段开发计划（Phase 1-8）

> 每阶段列出：工作包 → 交付物 → 验收标准（DoD）。验收标准全部可操作验证。

### Phase 1 · 基础框架（2-3 周）→ M1

**工作包**
1. 仓库与 CI 建档：建私有仓库、GitHub Actions（push main 自动构建 release APK + artifact）、生成 `release.keystore` 并入档案；
2. 工程初始化：app + `:core:common` + `:core:settings` 模块、Hilt/Room/DataStore/Compose 基线、主题系统（8 预设色 + HSV 自定义 + 跟随系统/浅色/深色 + 实时预览）；
3. 导航框架：底部四 Tab（首页/下载/文件/书架）+ Fragment 路由；
4. 组件库：黑色( #000000 )线性图标体系（Material Symbols Outlined）、Toast/Snackbar/Dialog/BottomSheet/骨架屏/空状态/权限红黄绿指示点；
5. 设置页骨架 + DataStore 迁移层。

**验收**：主题切换/深色模式实时生效；四 Tab 可导航；Actions 构建产出可安装 APK；冷启动 ≤3s（空壳基线）。

### Phase 2 · 浏览器核心（5-7 周）→ M2

**工作包**
1. `:library:webview`：WebView 封装、本地代理（NanoHTTPD）、每标签独立 WebViewClient/WebChromeClient；
2. 多窗口：标签上限 10、WebViewPool(3-5)、onTrimMemory 冻结、崩溃恢复（URL+滚动位置持久化）；
3. 资源嗅探：请求拦截按 MIME 分类（图/音/视/链接四分类面板）、图片批量选择页、单图直下/多图询问压缩打包、JS 注入 hook `<video>/<audio>` src；
4. 搜索栏：剪贴板检测（点击时读、无权限静默跳过）、URL 正则识别（设计方案 8.5）、引擎栏横滑、10 预置引擎 + 自定义（含 {query} 校验）；
5. 书签/历史：Room 存储、HTML 导入导出、文件夹管理；
6. 主页定制、夜间模式（CSS 变量注入）、隐身模式、二维码扫码（ZXing）、操作日志（24h 清理）。

**验收**：10 标签连续浏览 30 分钟无 OOM 无崩溃；杀进程重启可恢复标签栈；嗅探面板正确分类 bilibili/知乎/图站样本页 ≥90%；隐身模式下历史/Cookie 零落盘（adb 检查）。

### Phase 3 · 下载管理器（3-4 周）→ M3

**工作包**
1. 下载引擎：HEAD 探测 → 分段 Range 并发（1-16 线程）→ RandomAccessFile 偏移写；进度节流 300ms；完成校验长度一致；
2. 稳定性：前台 Service + 常驻通知；网络切换暂停自动重试（上限 5 次转 paused + 通知）；不支持 Range 降级单线程；
3. 限速：令牌桶（全局/单任务，0=不限）；
4. 确认弹窗：重命名（禁特殊字符）、线程滑杆、复制链接、内置/系统下载器切换、点空白关闭；
5. 队列与分类：暂停/恢复/删除（询问是否删文件）、按类型入 `/Download/{Pictures,Videos,Music,Documents,Archives,Others}`。

**验收**：100MB 文件 16 线程下载中途断网 3 次最终完整（校验长度）；息屏 30 分钟下载不掉速（真机）；限速 500KB/s 误差 ≤10%；重启 App 断点续传成功率 >98%。

### Phase 4 · 播放器（3-4 周）→ M4

**工作包**
1. `:core:player`：Media3 ExoPlayer、清晰度切换、倍速 0.5-3x、进度记忆、字幕 srt/ass/vtt；
2. 小窗模式：默认弹出形态（宽=屏宽×0.6）、拖动/捏合缩放/全屏/下拉收缩；
3. 手势分区：左 1/3 亮度（不改系统）、右 1/3 音量、中间 1/3 进度；边缘指示器（4dp/屏高40%、2s 消失）；
4. `:library:ffmpeg`：JNI 封装，转码/合并/截取/音视频分离；
5. 网页视频接管：按域名替换网页播放器 + 禁用名单；B 站 playurl 解析（音视频轨 FFmpeg 合并）；**YouTube 走 yt-dlp（随主体集成）**；
6. 华为适配：MediaSession + MediaSessionService、foregroundServiceType="mediaPlayback"、熄屏后台播放、播控卡片（真机验证）。

**验收**：网页视频 → 小窗 → 熄屏后台播放 → 播控卡片操作全链路通过（华为真机）；B 站 1080P 下载+合并成功；亮度/音量/进度手势与指示器符合设计方案 5.14 规格。

### Phase 5 · 文件管理器（3-4 周）→ M5

**工作包**
1. 浏览：列表/网格、面包屑、排序、隐藏文件、搜索（名/类型/大小/时间）、常用目录书签、最近文件；SAF/分区存储兼容；
2. 查看器：图片（缩放/幻灯片/大图降采样）、视频/音频（调播放器）、文本（大文件分页）、PDF（PdfRenderer + 密码）、表格 xls/xlsx/csv、umd/jar 文本；
3. 压缩包：zip/rar/7z 预览 + 内部图片提取；
4. 文件操作：复制/移动/重命名/删除/分享（带进度）；
5. 媒体适配：视频当音频播、自动播放下一项（可开关）、MediaSession 播控。

**验收**：1000+ 文件目录首屏 ≤2s；复制 1GB 文件进度准确可取消；各查看器打开对应格式（附录 16.6 清单）无崩溃；华为播控可见音频播放。

### Phase 6 · 书架与阅读器（3-4 周）→ M6

**工作包**
1. 书架：封面网格/列表、进度、排序、书籍导入（文件管理/浏览器）；
2. 解析器：txt（编码识别+大文件分章）、epub（Zip+XML）、mobi/azw3、umd、jar、pdf；章节自动识别失败可手动分章；
3. 排版引擎：字号 12-32sp、行距 1.0-2.5、段距 0.5-2.0、首行缩进/行首对标、自定义字体导入；
4. 翻页：下滑 / 侧滑覆盖 / 仿真三模式 + 方向 + 速度；
5. 皮肤库：8 预置 + 自定义，阅读器与网页阅读模式**共用皮肤库、排版独立存储**；
6. 规则引擎：净化（仅显示层替换）/ 修改（落盘替换、进度不变，按设计方案 8.8：内存替换+偏移映射+.bak 回滚+局部刷新）、正则校验、净化转修改二次确认；
7. TTS：系统/第三方/网络 API 三类引擎、检测与引导、语速音调、后台听书（华为适配）。

**验收**：20MB txt 秒开；替换规则执行后阅读进度字偏移不跳变；异常退出进度不丢；熄屏听书 30 分钟不间断（华为真机）；7 种格式样本书全部可读。

### Phase 7 · 高级功能（4-6 周）→ M7 Alpha

**工作包**
1. 广告拦截：AdGuard 子集内置 + 导入、预编译匹配、CSS 注入隐藏 + 请求拦截、屏蔽效果预览、误杀一键恢复、同站规则合并展示；
2. 阅读模式：正文提取（Jsoup）+ 排版净化，失败手动选区；与阅读器共用皮肤库；
3. 翻译：Google/DeepL 在线 + 缓存离线查看 + 引擎选择 + API Key 管理（本地翻译推迟 v1.1）；
4. 密码管理器：主密码 + 强度校验 + 锁定、AES-256-GCM + Keystore、条目 CRUD/搜索/生成器、加密导出；
5. 防杀设置：权限红黄绿总览、电池/自启动/通知/无障碍检测引导（无障碍明确标注非必须）、品牌跳转、一键检测、复制诊断；
6. 定制功能：工具栏/菜单/长按菜单/主页定制；
7. Greasy Fork 脚本兼容（危险权限确认）、Cookie 导出、按域名禁用嗅探/弹窗/翻译、设默认浏览器。

**验收**：广告拦截规则页预览与恢复闭环；密码库文件 adb 导出后无明文（加密验证）；防杀页各品牌跳转路径实测（设计方案 4.4 表）；脚本可安装运行 Greasy Fork Top10 中 ≥8 个。

### Phase 8 · 优化收尾（2-3 周）→ M8 正式版

**工作包**
1. 性能达标：冷启动 ≤3s、空闲内存 ≤150MB、浏览内存 ≤350MB、滑动 ≥50fps、视频首帧 ≤2s、翻页 ≤100ms；
2. 稳定性：崩溃率 <0.5%、ANR <0.1%； Monkey 8 小时无致命崩溃；
3. 兼容矩阵实测：华为/小米/OPPO/vivo/三星/一加/Pixel + 折叠屏 + 平板 + 模拟器（设计方案 11.3）；
4. 体积优化：WebP/R8/shrinkResources；决定是否 abi-split 或 FFmpeg 动态下发；
5. 文档：用户手册、免责声明首次启动展示、项目档案「高频编译坑」汇总归档。

---

## 六、里程碑与排期

| 里程碑 | 目标 | 周（累计） | versionName |
|---|---|---|---|
| M1 | 可运行 Demo（主题+导航+设置） | 第 3 周 | 0.1.0 |
| M2 | 浏览器可用（浏览+嗅探+下载触发） | 第 10 周 | 0.2.0 |
| M3 | 下载管理器可用 | 第 13 周 | 0.3.0 |
| M4 | 播放器可用（FFmpeg+手势+华为） | 第 17 周 | 0.4.0 |
| M5 | 文件管理器可用 | 第 21 周 | 0.5.0 |
| M6 | 书架可用（阅读+皮肤+听书） | 第 25 周 | 0.6.0 |
| M7 | 全功能 Alpha（v1.0 范围） | 第 31 周 | 0.9.x |
| M8 | 正式版 | 第 35 周 | **1.0.0** |

- 紧排（各阶段取下限）≈ 26 周；正常 ≈ 30 周；含缓冲 35 周。
- **日历投影（已确认 2026-11-16 启动）**：26 周方案 M8 ≈ 2027-05-17；30 周 ≈ 2027-06-14；35 周方案 M8 ≈ 2027-07-19。
- 每里程碑出一个内测 APK（按第七章发布流程），固定周五出包。

---

## 七、工程规范与协作流程

### 7.1 仓库与分支

- 仓库：GitHub **私有**（名称待确认，建议 `calm`）；
- 分支：`main`（可发布）+ `feat/<模块>-<内容>` 短生命周期分支，合并即触发构建；
- 提交信息：`[模块] 摘要`，如 `[downloader] 多线程分段写入`。

### 7.2 版本与签名

- `versionCode` 每次出包 +1；`versionName` 按里程碑表递增（bug +0.0.1 / 功能 +0.1）；
- `release.keystore` 首次生成后**严禁删除/更换/改密码**（对齐通用发布提示词纪律），密码不入库则记录在项目档案。

### 7.3 发布流程（完全遵循《通用发布提示词》）

版本号 → 提交推送 → `gh run list` 取 run id → 45s 轮询 `gh run view` → 成功后 `gh run download` 到目标目录 → 按档案验证（file 类型 = Android package + Signing Block + 大小 180-220MB 预期）→ 报告。失败走 `--log-failed` 定位重推。
本机环境坑位（代理 7897、gh 全路径、EOF 重试等）以该文档为准，不在此重复。

### 7.4 代码质量

- ktlint 官方风格；核心引擎（下载/解析/规则/加密）必须带单元测试；
- 每阶段结束跑一次 LeakCanary + StrictMode 全量检查。

---

## 八、测试与质量保障

| 层级 | 对象 | 工具/方式 |
|---|---|---|
| 单元测试 | 下载分段/续传/限速、剪贴板 URL 正则、书籍解析器（7 格式样本）、规则替换偏移映射、广告规则编译、AES 加解密 | JUnit + Robolectric |
| UI/集成 | 下载弹窗全流程、多标签恢复、阅读进度保持、密码锁定 | Compose Test / Espresso |
| 真机手工 | 兼容矩阵（11.3 全表）、华为播控/熄屏、防杀品牌跳转 | 每里程碑一轮 |
| 性能 | 第六章指标逐条测量 | Profiler / GPU Rendering / Macrobenchmark（可选） |
| 稳定性 | Monkey 8h、弱网下载（断网/切网） | M7/M8 各一轮 |

---

## 九、风险管理（对应设计方案 12.1）

| 风险 | 触发信号 | 应对 |
|---|---|---|
| B 站接口变更 | Phase 4 解析失败 | 独立 `BiliResolver` 模块热修；规则配置化 |
| 多窗口 OOM | M2 压测内存 >350MB | 收紧标签上限至 8、池化降 3、提前冻结 |
| HTTPS 嗅探降级体验差 | 用户反馈嗅探缺失率高 | 启用可选 CA 证书方案（Phase 0 预研结论 #11） |
| FFmpeg 体积超标 | Phase 4 出包 >250MB（含 yt-dlp） | 先 yt-dlp 改按需下载，仍超则 abi-split → FFmpeg 动态下发（主体 80-100MB） |
| 后台保活失效 | 真机息屏下载中断 | 防杀引导前置到首次下载完成页提示 |
| 规则替换破坏进度 | M6 偏移映射用例失败 | .bak 回滚 + 仅内存替换降级（不做落盘） |
| 单人进度风险 | 里程碑滞后 >2 周 | 启动裁剪序：定制功能 → 翻译 → 脚本兼容 依次移入 v1.1 |

---

## 十、合规红线（不可变，对应设计方案 12.2）

下载/解析内容版权责任用户自担提示、广告拦截定位用户自主功能、网盘不内置接口、脚本风险自担、GitHub 辅助可关闭、不破解付费墙、不植入广告/不收集隐私。免责声明（设计方案第十三章全文）在首次启动弹窗展示并存档截图。

---

## 十一、Calm 项目档案（对齐《通用发布提示词》模板）

- **项目名**：Calm（安卓全能型混合工具箱）
- **本地代码**：`C:\Users\LY\Documents\Zcode\4. Calm\calm`
- **仓库**：`longyakss/calm`（**公开**，https://github.com/longyakss/calm，2026-11-16 由私有转公开）；构建：push main 自动（GitHub Actions "Build APK"）
- **构建产物**：artifact 名 `calm-apk` → 下载到 `C:\Users\LY\Downloads\Calm\`
- **版本号规则**：versionCode+1；versionName 语义递增（bug +0.0.1 / 功能 +0.1 / 里程碑见第六章表；当前 0.6.0 / code 3）
- **签名与密钥（公开仓库，密钥绝不能入库）**：`release.keystore`（PKCS12，alias `calm`，有效期 100 年）本地保存于 `C:\Users\LY\Documents\Zcode\4. Calm\calm\release.keystore` + 备份 `release.keystore.bak`；CI 经 Actions Secrets 注入（`CALM_KEYSTORE_BASE64` / `CALM_STORE_PASSWORD` / `CALM_KEY_ALIAS` / `CALM_KEY_PASSWORD`）；本地开发用 `keystore.properties`（gitignored）。**严禁删除/更换/改密码，严禁提交任何密钥文件**（历史已 filter-branch 清洗，2026-11-16）
- **产物验证方式**：`file` 类型 = Android package（APK）+ APK Signing Block 存在 + 大小预期 200-250MB（全架构，含 yt-dlp 后；当前 0.x 骨架包 1-3MB 量级）
- **高频编译坑**（随迭代补充，此为档案最有价值部分）：
  - **[CI] 不要用 `android-actions/setup-android@v3`**：2026-11 runner 上该 action 尝试安装已废弃的 `tools` 包，报 `Failed to find package 'tools'` 直接失败。GitHub ubuntu runner 已预装 Android SDK 且许可已接受，该 step 直接省略即可；
  - **Material3 1.1.x（BOM 2023.10.01）实验 API**：`FilterChip` / `ModalBottomSheet` 等需 opt-in，各模块 `kotlinOptions.freeCompilerArgs += "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api"` 一次性解决；
  - **OkHttp 4.x `Response.body` 可空**：直接 `.body.byteStream()` 编译错，须 `body!!`；
  - **Compose `mutableStateOf` 委托属性 vs 手写 setter 函数 JVM 签名冲突**：`var x by mutableStateOf()` 自动生成 `setX`，与 `fun setX()` 撞签名 → 用「私有 MutableState + 只读属性 + setter 函数」模式；
  - **非 inline lambda（如 LazyColumn items 的回调）内禁止 `return@label` 跨层返回**：改空安全 if 判断；
  - **`WindowManager.attributes` 不是 Kotlin 属性**：亮度调节走 `(context as Activity).window.attributes`；
  - **函数参数与同名属性 shadowing**：委托属性 var 的参数名相同会报 "Val cannot be reassigned"，参数改名即可；
  - **`Charsets.forName` 不存在**：用 `java.nio.charset.Charset.forName`；
  - **`.kts` 中 `java.util.X` 报 Unresolved**：`java` 被 Gradle 的 `java {}` 扩展访问器抢占 → 顶部 `import java.util.X`；
  - **Actions Secrets 不会自动成为环境变量**：step 上必须显式 `env: X: ${{ secrets.X }}`，否则签名密码为空，报 `keystore password was incorrect` / `Failed to read key`（alias 空）；
  - **公开仓库前必须清洗密钥**：`git filter-branch --index-filter "git rm --cached --ignore-unmatch <file>"` + reflog expire + gc + force push；密钥改 Actions Secrets 注入；`keytool -printcert -jarfile` 读不了 v2/v3 签名的 APK，密钥一致性靠「Secret 源文件 = 本地密钥」链路验证；
  - **`implementation` 依赖不传递**：模块内用到 OkHttp/Coil 等必须在本模块 build.gradle 声明，不能指望依赖链；
  - **带分隔符的路径不要走 Navigation 路由参数**（曾致点击文件崩溃）：用单例 Holder 中转 + 无参路由；
  - **FileProvider 打开任意文件**：file_paths 需加 `<root-path name="root" path="." />`，否则 Android/data 等路径 getUriForFile 抛异常；
  - **catch 块里引用 try 内局部变量编译错**：需回查 dao 或把变量提升到 try 外；
  - **shell 管道会掩盖退出码**：`if git push | tail` 恒真——push 重试判断必须直接测 git push 退出码；
  - **版本号纪律（用户决议）**：1.0 = 首个正式版；验证期从 0.2.x 重新计数（此前 0.5/0.6 内部编号已废弃），README 已声明。
  - **`kotlinx.coroutines.coroutineScope {…}` 本身挂起等待**，不要再 `.join()`；
  - **android.graphics.Color 与 Compose Color 同文件 import 冲突**：Compose UI 文件统一用 Compose Color，Android 侧用全限定名；
  - git 换行警告 LF→CRLF 无害（本机通用，已在发布提示词）。

---

## 十二、决议记录（2026-11-16 已全部确认）

| # | 事项 | 决议 |
|---|---|---|
| 1 | v1.0 裁剪 | **确认**：全部「低」优先级前几个版本（v1.0 / v1.1）暂不做 |
| 2 | 仓库与代码目录 | **确认建档**：仓库名 `calm`（私有），本地代码 `C:\Users\LY\Documents\Zcode\4. Calm\calm` |
| 3 | 启动日期 | **确认：2026-11-16 立即启动**（Phase 0 验证任务与 Phase 1 并行） |
| 4 | Phase 0 十二项默认方案 | **无异议**，全部锁定 |
| 5 | YouTube 策略 | **集成 yt-dlp**（随主体打包 +20-30MB，超标则改按需下载） |

### 开发进度实况（2026-11-16 当天）

- 五大模块主功能 + 广告拦截/阅读模式/防杀设置 绿色出包 ✅（内部编号 0.5.0/0.6.0，已废弃）
- 仓库由私有转公开（密钥已清洗出库，Secrets 注入）✅，Release v0.6.0 与 README/直链发布 ✅
- **v0.2.0（版本号重置后首个验证版）**：18 项用户反馈全部处理——文件打开崩溃修复/下载位置公共 Download/工具栏重做（后退·主页·网页名·标签页·菜单）/标签页一级入口不限数/日志系统（24h+复制+清空+崩溃捕获）/书签弹窗（目录+主页）/图片批量下载（点选+滑动批量+ZIP/文件夹问询）/GitHub 辅助（设置开关）/B站桌面UA/阅读模式缩进+配图/起始页 12 常用站 ✅ Release v0.2.0 已发布
- 夜间模式可调已按用户要求延后（路线图在列）
- 编译迭代约 13 轮，坑位全部归档至第十一章档案
