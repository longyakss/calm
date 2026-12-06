# Calm 交互体验审计报告（2026-12-06）

> 方法：6 个审计子代理并行静态扫描全部 UI 代码（只读，未改代码），本报告为合并去重结果。
> 结果概览：**P0 共 11 处**（3 无法交互 + 8 交互错误）、**P1 共 14 组**（4 缺确认 + 5 找不到 + 5 密度失衡）、**P2 约 30 处**细节。
> 每个 P0 均定位到「文件:行号」，可据此直接修。

---

## 零、一句话结论

最严重的不是"某个按钮坏了"，而是**两个系统性问题**：
1. **底部五键栏不感知全屏覆盖层**（阅读器/播放器打开时，Home/返回键作用于错误的层）
2. **清晰度选轨逻辑整个颠倒**（点"较低清晰度"实际切最高，4K 被判成最低）

这两处 + 密码库"切后台不自动锁定"（安全）是**最该先修的三件事**。

---

## 一、P0 无法交互（3 处）

| # | 位置 | 现象 | 根因 | 修法 |
|---|---|---|---|---|
| 1 | `MainActivity.kt:799-803` | 阅读器/视频全屏打开时，点底部「主页」**无反应** | Home 键只改 activeSubModule/isHomePage，不清理 openedComic/openedNovel/ExternalBook/playingMedia，覆盖层继续铺满 | 点 Home 同步清理 4 个覆盖层状态，或覆盖层打开时禁用底栏 |
| 2 | `FileManagerScreen.kt:323` | 下载中心「文件管理」标签里，点左上「返回」箭头**无反应** | 嵌入态 `onClose={}` 空 lambda，分类首页分支未像目录分支(:441)那样用 `embedded` 区分 | 嵌入态隐藏返回按钮，或回退到「下载中」标签 |
| 3 | `NovelReaderScreen.kt:274-279` | 小说阅读器「音量键翻章/翻页」**完全无效**，只调系统音量 | `ReaderShortcuts.pageDelta` 的 collect 是死代码：`active` 仅由漫画侧 `ReaderShortcutsActiveMarker()` 置 true，小说侧从未调用 | 在 NovelReaderScreen 组合内补一行 `ReaderShortcutsActiveMarker()` |

## 二、P0 交互错误（8 处）

| # | 位置 | 现象 | 根因 | 修法 |
|---|---|---|---|---|
| 1 | `MainActivity.kt:778-793` | 覆盖层打开时，底部「返回/前进」作用于**被覆盖的隐藏网页**，而非退出阅读器/播放器 | 底栏 IconButton 只改浏览器状态，覆盖层 BackHandler 管不到底栏按钮 | 覆盖层打开时底栏转发 onExit，或整体禁用底栏 |
| 2 | `CalmVideoPlayerScreen.kt:867` | 点「切换较低清晰度」实际切到**最高**轨 | 变量名 `lower` 却用 `firstOrNull{label != selected}`，qualityOptions 按分辨率降序，firstOrNull 取最高；与 :242 自动降级的 lastOrNull 相反 | 改为 `lastOrNull` |
| 3 | `CalmVideoPlayerScreen.kt:960-962` | 清晰度排序错乱：「4K」排到 720P/1080P 之后 | 排序 key 把 label 里所有数字拼成整数（含 bitrate），"4K (2160P)"→42160 被判最低，自动降级误把 4K 当最低 | 用真实 `format.height` 排序 |
| 4 | `DownloadManagerScreen.kt:295` | 点「已完成」里的 PDF 下载，打开的是**漫画阅读器**而非 PDF 查看器 | `ext=="pdf" -> onOpenComic(file,0)`，与文件管理入口走 PdfViewerScreen 不一致 | 改为复用 pdfView/PdfViewerScreen 分发路径 |
| 5 | `KeepAliveStatusSheet.kt:82-85` | 跳系统设置开启无障碍后返回，状态仍显示「未开启」 | onClick 只 startActivity 不调 refresh，无 ON_RESUME 刷新 | 补 refresh() 或 LifecycleResumeEffect 统一刷新 |
| 6 | `ComicReaderScreen.kt:362-383` | 漫画双指放大后，单指拖动图片**无法平移**，手势穿透成翻页/滚动 | offsetX/offsetY 只在 `zoomChange!=1f` 时累加，纯拖动时 scale==1f 整段跳过、不 consume | 平移从缩放分支拆出，scale>1f 时单独累加并 consume，仅 scale==1f 放行翻页 |
| 7 | `EpubReaderScreen.kt:35-39,75` | EPUB「原版」翻了几章后切回「纯文本」，落回旧章节，位置丢失 | 内部 chapter 是局部状态，无回调上报给 NovelReaderScreen | onExit 增加 `(chapter:Int)` 回传 |
| 8 | `PasswordVaultScreen.kt:51` | 切后台再回前台，密码库仍停留已解锁列表，**不自动锁定**（安全） | `remember{mutableStateOf(...unlocked)}` 一次性快照，未订阅仓库状态 | 改为 `val unlocked by PasswordVaultRepository.unlocked` 订阅 |

---

## 三、P1 二次确认（4 组，全是「反向：缺确认/默认值错」）

| # | 位置 | 问题 | 建议 |
|---|---|---|---|
| 1 | `PasswordVaultScreen.kt:351-357` | 删除密码条目无确认（不可逆） | 补确认弹窗 |
| 2 | `PasswordVaultScreen.kt:455-462` | 「覆盖密码库」导入无最终确认（会清空现有库） | overwrite=true 时补确认 |
| 3 | `UserscriptSheet.kt:136-145` + `BookmarkHistoryScreens.kt:534/193` | 删除脚本/单条书签/单条历史无确认，与「清空历史」有确认不一致 | 统一语义：轻量删除给 Snackbar 撤销，破坏性给弹窗 |
| 4 | `BookshelfScreen.kt:329` + `DownloadManagerScreen.kt:137` | 「同时删除本地文件」默认勾选，误删风险高 | **默认改为不勾选**（破坏项由用户主动勾） |

---

## 四、P1 找不到（5 处）

| # | 位置 | 问题 | 建议 |
|---|---|---|---|
| 1 | `SettingsScreen.kt:218-219` | 「备份与恢复」实际只导出，「恢复数据」才是导入，命名互相覆盖 | 改名「导出备份」/「导入备份」，或合并一条二级页 |
| 2 | 设置页 + `PasswordVaultScreen.kt:293-294` | 密码库导出两处入口（设置→密码库导出 vs 密码库内→导出加密备份） | 统一到密码库内，设置里留跳转 |
| 3 | `UserscriptSheet.kt:111,160-199` | 点已有脚本打开的是「粘贴导入」空框，无法查看/编辑已装脚本源码 | 为已有脚本提供预填的查看/编辑对话框 |
| 4 | `MainActivity.kt:1301-1309` | 「历史记录」无主页直达，书签却有 | 历史并列加入主页快捷条，或书签+历史合并 |
| 5 | `EpubReaderScreen.kt:89-91` | EPUB「原版」无对称「纯文本」切换按钮，只能点「返回」误切 | 原版顶栏加「纯文本」按钮，ArrowBack 保留给退出 |

---

## 五、P1 密度失衡（5 处，均为「同级入口 ≥6 无分组」）

| # | 位置 | 现状 | 提级 / 降级建议 |
|---|---|---|---|
| 1 | `MainActivity.kt:604-748` 三点菜单 | 16 固定项 + 动态脚本项，仅 3 条 divider | **提级**：资源嗅探提为网址栏常驻图标；复制/分享链接/阅读模式保留顶层。**降级收设置**：网页调试、GitHub辅助访问、桌面版网页。**降级收「更多工具」二级菜单**：漫画模式、双语翻译、保存离线、整页截图、批量抓图、油猴脚本。**合并**：广告屏蔽与「管理屏蔽规则」是同一对话框，并成一条（状态用 Switch 表达） |
| 2 | `MainActivity.kt:1034-1049` 底部更多抽屉 | 「功能」并列 7 项含「操作日志」 | **降级**：操作日志（调试）收进设置页，删抽屉重复入口；密码库可提级到主页快捷条 |
| 3 | `CalmVideoPlayerScreen.kt:686-754` 播放器底栏 | 7 个同级入口（播放/快退/快进/投屏/倍速/清晰度/全屏） | 快退快进与双击手势重复、倍速与长按2x重复 → 收进「⋯」；仅保留播放+全屏平铺 |
| 4 | `DownloadManagerScreen.kt:201-239` 多选操作栏 | 单行 6 个 TextButton + 关闭，窄屏末尾被挤出不可点 | 拆两行或加 horizontalScroll；反选/置顶收进「更多」 |
| 5 | `NovelReaderScreen.kt:421-476` 小说底栏 | 5 交互项 + 文本，TTS 拆两入口、书签多入口 | 提级：翻章下沉为正文左右缘点击；降级：听书设置与耳机开关合并、书签收进长按菜单，底栏只留目录/书签列表/听书/页码 |

---

## 六、P2 细节（约 30 处，按模块归并，择要）

### 主壳 / 导航
- 网址栏身份色点仅 10.dp，难点中（扩到 48dp 热区）
- 系统返回手势会关标签页、底部返回键回主页，语义不一致
- 剪贴板链接气泡仅主页搜索框获焦触发，网页态不触发，且回主页重复弹
- 进度条不可拖动（可接受）

### 浏览器
- 嗅探「全选」按钮实际只进入选择模式，标签与行为不符
- 嗅探批量选择条对图片 Tab 也显示，但图片行无法逐张勾选
- 深度探测 windowMs 最高 330s 但 TIMEOUT_MS 固定 20s，不匹配
- 关闭最后标签后内容区空白，无新建入口
- 标签页无滑动关闭、嗅探无长按多选

### 播放器 / 小窗
- 全屏进度条拖动时 thumb 每 500ms 被轮询覆盖回弹（isSeeking 屏蔽）
- 小窗调亮度改全局 window 不还原
- 小窗拖动区仅底部信息条，命中面积小
- 小窗「投屏」「解码模式」为占位空壳按钮（应置灰）
- embed 模式下 player=null，播放/暂停/进度/倍速空操作但仍显示
- 小窗无缩放手势

### RSS
- 刷新按钮只刷第一个源 feeds.first()
- 删除源无确认，24dp × 紧贴 chip 易误触

### 下载器 / 文件
- 批量反选/全选会丢弃另一标签页已选任务
- PDF 放大拖拽无边界钳制，可拖出屏幕
- FilePickerScreen 无搜索/排序/隐藏文件开关

### 阅读器
- 漫画无进度条/缩略图跳页（长漫画难定位）
- EPUB 原版无目录、无书签、无进度保存
- 顶栏/底栏收缩「机制存在但无显式按钮、无提示」（见 §七）

### AI / 插件
- WebComicModeSheet 底部 Slider 不跟随滚动
- AiSummaryDialog「朗读摘要」reading 永不复位
- WebPageTranslator 源语言默认 "en" 而非 "auto"
- 主密码两次输入不一致/过短无错误提示

---

## 七、已知坑回归（4 项）

| 坑 | 结果 |
|---|---|
| 阅读器加载中点击穿透到浏览器 | ✅ 未复发（4 个阅读器根节点都挂了 blockTouchPassthrough） |
| 文件分类页多选无反应 | ✅ 未复发（分类页已接共享 SelectionActionBar） |
| 多选态长按被吞 | ✅ 未复发 |
| **阅读器顶栏/底栏无法收缩** | ⚠️ **机制存在且代码可用，但无显式收缩按钮、无任何提示**——点正文才能收起、且用户不知道可以点。这是「无法收缩」反馈的最可能来源 |

> 关于你点名的「顶栏/底栏无法收缩」：代码层面收缩机制是好的（点正文翻转 barsVisible），
> 问题是**入口不可发现**——没有显式的全屏/收缩按钮，也没有"点正文可沉浸"的提示。
> 所以它从「P0 bug」降级为「P2 可发现性问题」，修法是加一个显式收缩按钮 + 首次提示。

---

## 八、修复优先级建议

### 🔴 第一批（安全 + 高频路径，定版前必须修）
1. `PasswordVaultScreen.kt:51` 切后台不自动锁定（**安全**）
2. `MainActivity.kt:799-803` 覆盖层打开时 Home 键失效（高频）
3. `MainActivity.kt:778-793` 覆盖层打开时返回键作用于错误层（高频）
4. `CalmVideoPlayerScreen.kt:867` + `:960-962` 清晰度选轨颠倒（核心功能错误）

### 🟠 第二批（数据风险 + 明显错误）
5. `DownloadManagerScreen.kt:295` PDF 走错查看器
6. `BookshelfScreen.kt:329` + `DownloadManagerScreen.kt:137` 删除默认勾选删文件
7. `PasswordVaultScreen.kt` 删除条目/覆盖导入缺确认
8. `NovelReaderScreen.kt:274` 音量键翻章死代码
9. `ComicReaderScreen.kt:362` 漫画放大后无法平移
10. `FileManagerScreen.kt:323` 嵌入态返回键空操作

### 🟡 第三批（信息架构 + 体验）
11. 三点菜单分组（密度失衡 #1，含合并广告屏蔽两条）
12. 播放器底栏 7 入口折叠
13. 下载多选栏溢出
14. 其余 P1 找不到 / P2 细节

---

*审计范围：全项目 UI 代码静态扫描。未做真机实测（本会话无模拟器），P0 均给出文件+行号可直接定位；建议对第一批 P0 用 MuMu 真机复现确认后再动手。*
