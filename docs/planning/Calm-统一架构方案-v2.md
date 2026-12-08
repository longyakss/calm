# Calm v2 统一架构方案

> 🔍 **状态：已复审（2026-12-08），复审结论：不建议按本文原文动工。**
>
> 复审依据是对现有代码的实测度量（行数、包依赖、状态写法、测试分布、构建耗时、两条可量化验收线），
> 完整结论、数据与逐章意见见
> [`docs/audit/Calm-设备回归与架构复审报告-2026-12-08.md`](../audit/Calm-设备回归与架构复审报告-2026-12-08.md) 第四节。
>
> 摘要（详见报告，此处不重复论证）：
> - **第一节 7 个问题**：5 个是多模块工程才有的，单模块下不存在；剩两个（状态写法、错误处理）靠约定即可治。
> - **第二、三节**（模块划分 / 类型安全导航）：现阶段不需要；真要拆，先解 5 对循环依赖即可，不必重写界面。
> - **第四节**（状态与数据流）：本文最值得保留的部分；已落地「Flow 订阅统一走 `rememberFlow`」，新界面沿用即可，不必引入 ViewModel / Hilt。
> - **第五节**（构建与质量门）：大部分已是现状（Kotlin 2.0、AGP 8.13、版本目录、CI 单测 + Lint）；缺的只有 ktlint。
> - **第六节 回归清单**：7 项里只有 2 项能脱离设备量化，**现已达标**（20MB txt 冷启动点开 ≤2 秒；1500 文件目录 ≤2 秒）。
> - **第七、八节**（里程碑 / 决策点）：决策 1 已是现状；决策 2 的前提（重写）不成立；决策 3 引用的提交 `e91a964` 在仓库中不存在。
> - **复审认为真正的风险**：`downloader` 与 `media` 共 6000 行单测为 0（第一批补测已于 2026-12-08 完成）、
>   `MainActivity` 一个文件 19 个导航开关。
>
> **本文正文未改动**，保留原貌供以后参考；处置（彻底归档 / 按上面摘要改写）仍待用户决定。
> 复审给出的后续顺序：① 补测（进行中）② 收拢 `MainActivity` 开关 ③ 加 ktlint ④ 解循环依赖（可选）⑤ 多模块 / Hilt / NavHost / 全量重写 —— 不做。

> ⏸️ **历史状态：搁置（2026-12-06 核）**
> 最后一次更新是 2026-11-17，标注「待用户评审」，**至今两周无进展**。
> 期间项目已按单模块方向继续演进（见 `../../ARCHITECTURE.md`）。
> 若不再推进此方案，可考虑归档到 `docs/`；**需要用户决定**。



> **依据**：《Calm 完整产品设计方案 v5.4》+ v1 开发 18 条踩坑档案 + 18 项用户反馈
> **目标**：统一架构先行，杜绝 v1「边堆功能边打补丁」的结构性问题
> **状态**：待用户评审——确认后才动工
> **版本纪律**：1.0 = 首个正式版；重构期开发版本从 0.4.0 起步（衔接已发布的 v0.2.0/v0.3.0）

---

## 一、v1 的结构性问题（重构必须解决）

| # | 问题 | 根因 | v2 对策 |
|---|---|---|---|
| 1 | 点击文件崩溃 | 带 `/` 的路径塞进 Navigation 字符串路由 | **类型安全路由**（kotlinx.serialization @Serializable route），对象传递不拼字符串 |
| 2 | 依赖不传递编译错 | 模块靠依赖链"恰好能用" | **Convention Plugin** 集中管依赖，模块显式声明，编译期强制 |
| 3 | 状态持有模式不一 | 有的用委托属性、有的手写 setter，JVM 冲突两次 | **统一 UiState 模式**写进代码规范，代码评审/CI 检查 |
| 4 | 实验_API opt-in 打补丁 | 各模块独立配置编译参数 | Convention Plugin 统一注入 |
| 5 | 导航/设置/主题分散在 app 与 core:settings | UI 与装配耦合 | app 只做壳（装配+导航），页面全部进 feature 模块 |
| 6 | ViewModel 互相感知不清晰 | Singleton Holder 中转路径（临时方案转正） | 跨页数据一律 NavArgs（类型安全）或作用域明确的共享 VM |
| 7 | 错误处理各自为政 | 无统一错误模型 | 统一 `AppError` + 全局崩溃捕获 + 日志（v1 的 LogStore 模式保留） |

---

## 二、分层与模块划分

```
calm/
├── build-logic/                  # Convention Plugins（Gradle 构建逻辑，集中统一）
│   ├── calm.android.application  # 应用模块约定
│   ├── calm.android.library      # 库模块约定（编译参数/opt-in/ lint 统一）
│   ├── calm.android.compose      # Compose 约定（BOM/编译器版本）
│   └── calm.hilt                 # DI 约定
├── app/                          # 壳：MainActivity + NavHost + DI 装配 + 崩溃处理器（不含业务 UI）
├── core/
│   ├── designsystem/             # 设计系统：主题(8色/深浅)、CalmScaffold、统一工具栏、图标规范(#000线性)、
│   │                             #   组件库(BottomSheet/Dialog/Chip/空状态/错误态/骨架屏/权限红黄绿点)
│   ├── common/                   # 工具：时间/文件/编码/MIME、AppError、Result 扩展
│   ├── logging/                  # LogStore（Room，24h 保留，启动清理，崩溃捕获）——v1 已验证，原样保留思想
│   ├── database/                 # Room：download/bookmark/history/book/log + DAO + Migration 规范
│   ├── datastore/                # DataStore：设置项类型安全存取（告别散落的 SharedPreferences）
│   ├── network/                  # OkHttp 单例配置（DNS 纠偏挂载点、UA 策略、超时）
│   ├── webview/                  # WebView 池 + 客户端工厂 + 嗅探桥 + 广告拦截钩子（能力层，无 UI）
│   ├── downloader/               # 下载引擎（多线程/续传/分类/前台服务）+ GithubDns —— v1 引擎验证过，保留重入库
│   └── githubaccel/              # GitHub 加速：镜像改写 + 本地透明代理（GithubDns/IP 池从 downloader 迁入）
├── feature/
│   ├── home/                     # 浏览器（主页/工具栏/标签页/嗅探面板/图片批量/书签弹窗/阅读模式）
│   ├── downloads/                # 下载管理
│   ├── files/                    # 文件管理 + 查看器（图片/文本/PDF）
│   ├── player/                   # 播放器 + PlaybackService
│   ├── reader/                   # 书架 + 阅读器 + TTS + 规则
│   └── settings/                 # 设置中心（主题/防杀/日志/GitHub 加速/阅读设置）
└── data/                         # Repository 层：跨模块数据编排（bookmarks+history+files 协作）
```

**依赖规则（编译期强制）**：
- `feature:*` → `core:*` + `data`，**禁止 feature 互相依赖**；跨页跳转全部走路由
- `core:*` 之间单向：designsystem/common/logging 被所有层依赖，但不反向
- `app` → 全部 feature（仅装配）
- 不允许 `api` 传递业务依赖（v1 的坑），全部 `implementation`

## 三、导航：类型安全 + 单向流

```kotlin
// 所有路由 = @Serializable 对象，杜绝字符串拼接与裸路径参数
@Serializable data object HomeRoute
@Serializable data object DownloadsRoute
@Serializable data object FilesRoute
@Serializable data object BookshelfRoute
@Serializable data object SettingsRoute
@Serializable data object LogsRoute
@Serializable data class ReaderRoute(val bookId: Long)
@Serializable data object ImageViewerRoute      // 路径经 ViewerPathsHolder 中转（文件路径含 / ，
@Serializable data object TextViewerRoute       //   不进路由参数；Holder 仅在 core/common，单一职责）
@Serializable data object PdfViewerRoute
```

- 单 Activity + NavHost；底部四 Tab 用 `saveState/restoreState`（v1 已验证的模式）
- 返回键统一 `BackHandler` 优先级链：子面板 → WebView 后退 → 路由回退
- **ViewerPathsHolder 进 `core:common`**，由 open 动作写入、查看器页面读取，生命周期 = 一次跳转（v1 临时方案转正并收口）

## 四、状态与数据流（写进代码规范）

```
UI(Composable) ──事件──▶ ViewModel ──▶ Repository ──▶ DataSource(Room/DataStore/Network)
      ◀──StateFlow<UiState>──────────────┘
```

- 每页一个 `UiState`（`Loading / Content(data) / Error(AppError) / Empty`），单数据类不可变
- 状态暴露一律 `val state: StateFlow<XxxUiState>`；**禁止 `var x by mutableStateOf` 与 `fun setX()` 同名共存**（v1 两次 JVM 冲突的教训）
- 一次性事件（Toast/导航）走 `Channel<UiEvent>` 收集，不用 StateFlow 粘性重放
- DataStore 按 feature 分文件（`browser_settings`、`reader_settings`、`github_settings`…），键集中定义，禁止散落字符串

## 五、构建与质量门

- **build-logic Convention Plugins**：compileSdk/minSdk/java17/opt-in(Material3 Experimental)/ktlint 全在一处
- AGP 8.2+ / Kotlin 2.0 + Compose Compiler Gradle plugin（摆脱 compilerExtensionVersion 手动对齐）
- CI：build + ktlint + 单元测试（下载分段/编码识别/规则替换/路由），**警告不阻断但错误即失败**
- 版本目录（libs.versions.toml）统一依赖版本

## 六、功能回归清单（重构完成 = 清单全绿）

| 闭环 | 验收项（从 v1 验收标准继承） |
|---|---|
| 浏览 | 10+ 标签浏览无 OOM；杀进程恢复标签栈；嗅探四分类；B 站桌面 UA |
| 下载 | 16 线程断网 3 次最终完整；默认存 `/Download/<分类>`；息屏不掉速 |
| 文件 | 1000+ 文件目录 ≤2s；任意文件打开不崩溃（v1 崩溃场景入回归测试） |
| 播放 | 小窗/熄屏/播控卡片；手势分区与指示器 |
| 阅读 | 20MB txt 秒开；进度不跳变；TTS 章节续读 |
| 加速 | GitHub 直连开关生效可恢复；镜像改写仅限静态资源 |
| 系统 | 日志 24h 清理；防杀检测红黄绿；主题 8 色实时切换 |

## 七、里程碑（动工后）

| 阶段 | 内容 | 产出 |
|---|---|---|
| M0 架构骨架 | build-logic + 全部空模块 + 类型安全导航 + 设计系统基础 + 日志/崩溃 | 可安装空壳 App（五 Tab + 设置页可导航） |
| M1 数据层 | database/datastore/repository 全量迁移 | 单测通过 |
| M2 浏览器 | 浏览器全功能回迁 | 回归清单·浏览 ✅ |
| M3 下载 | 引擎回迁 + 下载页 | 回归清单·下载 ✅ |
| M4 文件+播放 | 文件管理/查看器/播放器/后台服务 | 回归清单 ✅ |
| M5 阅读 | 书架/阅读器/TTS/规则 | 回归清单 ✅ |
| M6 加速与拦截 | GitHub 双通道 + 广告拦截 | 回归清单 ✅ |
| M7 打磨 | 性能指标 + 兼容矩阵 + README | **1.0 正式版** |

每阶段产出可安装包供真机验证（按推送节奏规则：您说完成改版才推送发版）。

## 八、待您确认的 3 个决策点

1. **Kotlin 2.0 + AGP 8.2**：比 v1 的 1.9.x 新一档，Compose 编译器随 Kotlin 走（少一个手对齐项），风险低收益明确——是否采用？
2. **WebView 池/下载引擎/GithubDns 代码回迁**：这三块 v1 已真机验证过，按「重入库 + 补测试」处理而非逐行重写——是否同意？（其余 UI/导航/状态层全部重写）
3. **旧代码已在本地清空（提交 e91a964 未推送）**：架构确认后，动工 = 新代码陆续就位 + 一次推送上线。推送时机仍按「完成改版」指令执行——是否同意？
