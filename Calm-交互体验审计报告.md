# Calm 交互体验审计报告（2026-12-06，两轮合并版）

> 方法：两轮 6 子代理并行静态扫描全部 UI 代码（只读，未改代码）。
> 第一轮覆盖 P0/P1/P2 基础维度；第二轮用更新后的提示词重点补扫「操作闭环不完整」维度。
> 结果概览：**P0 共 13 处**（3 无法交互 + 10 交互错误）、**P1 操作闭环不完整 24 处**（本轮重点新增）、**P1 其他 14 组**（二次确认/找不到/密度失衡）、**P2 约 35 处**。
> 每个 P0 均定位到「文件:行号」，可据此直接修。

---

## 零、一句话结论

第一轮抓到两个系统性问题（底部五键栏不感知覆盖层、清晰度选轨颠倒）；
第二轮新增维度抓到**第三个系统性问题**：**「配置/数据/连续操作」普遍缺闭环**——
有增无删、配置改了看不到、成功只有一闪而过的 Toast、读完一章要手动点下一章。

最该先修的四件事（安全 + 高频 + 核心错误）：
1. 密码库切后台不自动锁定（安全）
2. AI 首次配置后对话面板仍判定「未配置」，必须重开面板才生效
3. 底部五键栏不感知全屏覆盖层（Home 失效 + 返回键作用错层）
4. 清晰度选轨颠倒（点「较低」切最高，4K 被判最低）

---

## 一、P0 无法交互（3 处）

| # | 位置 | 现象 | 根因 | 修法 |
|---|---|---|---|---|
| 1 | `MainActivity.kt:799-803` | 阅读器/视频全屏打开时，点底部「主页」**无反应** | Home 键只改 activeSubModule/isHomePage，不清理 openedComic/openedNovel/ExternalBook/playingMedia | 点 Home 同步清理 4 个覆盖层状态，或覆盖层打开时禁用底栏 |
| 2 | `FileManagerScreen.kt:323` | 下载中心「文件管理」标签里，点左上「返回」**无反应** | 嵌入态 `onClose={}` 空 lambda，分类首页分支未像目录分支(:441)那样用 `embedded` 区分 | 嵌入态隐藏返回按钮，或回退「下载中」标签 |
| 3 | `NovelReaderScreen.kt:274-279` | 小说「音量键翻章」**完全无效** | `ReaderShortcuts.pageDelta` 的 collect 是死代码：`active` 仅由漫画侧 `ReaderShortcutsActiveMarker()` 置 true，小说侧从未调用 | 补一行 `ReaderShortcutsActiveMarker()` |

## 二、P0 交互错误（10 处）

| # | 位置 | 现象 | 根因 | 修法 |
|---|---|---|---|---|
| 1 | `MainActivity.kt:778-793` | 覆盖层打开时底部「返回/前进」作用于**被覆盖的隐藏网页** | 底栏 IconButton 只改浏览器状态，覆盖层 BackHandler 管不到底栏 | 覆盖层打开时底栏转发 onExit，或禁用底栏 |
| 2 | `CalmVideoPlayerScreen.kt:867` | 点「切换较低清晰度」实际切到**最高**轨 | `lower` 却用 `firstOrNull{label != selected}`，qualityOptions 降序，firstOrNull 取最高 | 改 `lastOrNull` |
| 3 | `CalmVideoPlayerScreen.kt:960-962` | 清晰度排序错乱：「4K」排到 720P/1080P 后 | 排序 key 把 label 所有数字拼成整数（含 bitrate），"4K (2160P)"→42160 被判最低 | 用真实 `format.height` 排序 |
| 4 | `DownloadManagerScreen.kt:295` | 点「已完成」里 PDF 下载，打开**漫画阅读器**而非 PDF 查看器 | `ext=="pdf" -> onOpenComic`，与文件管理走 PdfViewerScreen 不一致 | 复用 pdfView/PdfViewerScreen 分发 |
| 5 | `KeepAliveStatusSheet.kt:82-85` | 跳系统设置开无障碍后返回，状态仍「未开启」 | onClick 只 startActivity 不 refresh，无 ON_RESUME | 补 refresh 或 LifecycleResumeEffect |
| 6 | `ComicReaderScreen.kt:362-383` | 漫画双指放大后单指拖动**无法平移**，穿透成翻页 | offsetX/offsetY 只在 `zoomChange!=1f` 累加，纯拖动 scale==1f 整段跳过不 consume | 平移从缩放分支拆出，scale>1f 单独累加并 consume |
| 7 | `EpubReaderScreen.kt:35-39,75` | EPUB「原版」翻几章后切回「纯文本」落回旧章节 | 内部 chapter 局部状态，无回调上报 NovelReaderScreen | onExit 增加 `(chapter:Int)` 回传 |
| 8 | `PasswordVaultScreen.kt:51` | 切后台回前台密码库仍已解锁，**不自动锁定**（安全） | `remember{mutableStateOf(...)}` 一次性快照未订阅仓库 | 改 `val unlocked by PasswordVaultRepository.unlocked` |
| 9 | `AiChatSheet.kt:41`（+`:95,:180-182`） | **首次配置 AI 后对话面板仍判定「未配置」，无法发送，必须重开面板** | config 只 LaunchedEffect(Unit) 加载一次；设置页保存后 onDismiss 只 showSettings=false，父面板 config 仍是初始 AiConfig() | 保存后回传/刷新父面板 config，或父面板订阅 configFlow |
| 10 | `RssReaderScreen.kt:245` | 「刷新」按钮恒 `refresh(feeds.first())` 刷第一个源，用户点第 2 个源再点刷新会跳回第 1 个源 | 无「当前选中源」状态 | 引入当前选中源高亮，刷新刷当前源 |

---

## 三、P1 操作闭环不完整（24 处，本轮重点新增）

> 这是本轮用新提示词「四问句」扫出的核心成果。四类信号：增删不对等 / 状态不可见 / 成功无持久反馈 / 连续操作缺自动衔接。

### 3.1 增删不对等（9 处）

| # | 位置 | 现象 | 建议 |
|---|---|---|---|
| 1 | `AiSettingsSheet.kt:216-222` | AI 配置只有「保存」，**无「清除/重置」**，保存后 isConfigured 恒 true 无法回未配置 | 加「清除配置」按钮（二次确认） |
| 2 | `BackupDialog.kt:44-136,157-228` | 导出产生 .json 备份，导入列表**无「删除备份文件」**，反复导出无限积压 | 加备份文件删除入口 |
| 3 | `ScriptMarketDialog.kt:153-171` | 市场内可「安装/更新/重装」，**同视图无「卸载」**，卸载要退回 UserscriptSheet | 市场内加卸载入口 |
| 4 | `RssReaderScreen.kt:397-446` | RSSHub 实例配置只有「保存/取消」，**无「重置为默认」**，改错只能手敲 | 加「重置为默认实例」 |
| 5 | `RssReaderScreen.kt:338-350` | accessKey 添加时烘焙进订阅 URL，之后**无法单独清除/修改**，只能删整条源 | 支持单独改 key |
| 6 | `NovelReaderScreen.kt:75-85,739-790` | TTS 网络源「能保存不能清除」，配置过无法回「未配置接口」 | 加「删除配置」 |
| 7 | `MainActivity.kt:581-583` | 书签星标**只有增无删**，已收藏时点击仍弹「添加」而非「移除」 | 已收藏时改为「移除书签」 |
| 8 | `BookmarkHistoryScreens.kt:171-182` | 书签「同步到主页」**无取消同步**入口 | 加取消同步 |
| 9 | `NovelReaderScreen.kt:485,516,341,451` | 「划线」**能删不能建**（addMark 恒为 bookmark，无入口创建 note） | 补划线创建入口 |

### 3.2 状态不可见（6 处）

| # | 位置 | 现象 | 建议 |
|---|---|---|---|
| 1 | `AiChatSheet.kt:95-111` | 对话界面只在**未配置**时显示提示，配好后**不显示当前模型/服务商** | 顶部常驻「当前：服务商 / 模型」小字 |
| 2 | `RssReaderScreen.kt:200-216` | 主界面**不显示当前 RSSHub 实例**，只在添加订阅对话框里显示 | 顶部或设置处显示当前实例 |
| 3 | `NovelReaderScreen.kt:438-444` | 听书态**看不到在用哪个 TTS 源**（系统/第三方/网络同图标） | 图标加角标/文字区分 |
| 4 | `DownloadManagerScreen.kt:165-167,388-421` | 限速档位**离开弹窗后主界面不可见** | 顶栏显示当前限速值 |
| 5 | `KeepAliveStatusSheet.kt:78-85` | 无障碍跳转返回后状态不刷新（同 P0#5 根因） | ON_RESUME 刷新 |
| 6 | `CalmWebViewContainer.kt:130-138,348-357` | 桌面/手机 UA 模式**无可见标识** | 补当前模式标识 |

### 3.3 成功无持久反馈（5 处）

| # | 位置 | 现象 | 建议 |
|---|---|---|---|
| 1 | `AiSettingsSheet.kt:216-221` | 保存 AI 只 `toast("已保存")` 就关面板，无长期状态，叠加状态不刷新=零可见确认 | 保存后给持久状态 + 顶部显示当前模型 |
| 2 | `RssReaderScreen.kt:367-375` | 「直接链接」添加源确认后**无任何 Toast**，与智能向导（有"订阅已添加"）不一致 | 统一加反馈 |
| 3 | `RssReaderScreen.kt:436-441` | 保存实例后**无成功提示**，保存与取消都只关对话框 | 加成功提示 |
| 4 | `GitHubAccelScreen.kt:97` | 「保存模板」**无任何 toast/状态反馈**，点完界面无变化 | 加反馈 |
| 5 | `ResourceSnifferSheet.kt:167/276/333/573` | 下载入队仅 Toast 一闪，**无队列数量/进度可见状态** | 显示「已入队 N」角标或跳下载中心 |

### 3.4 连续操作缺自动衔接（4 处）

| # | 位置 | 现象 | 建议 |
|---|---|---|---|
| 1 | `NovelReaderScreen.kt:280-292,463-472` | **阅读模式（非 TTS）读完一章要手动点「下一章」**，沉浸态还要先唤出底栏；自动连播被 `listening` 门控，仅 TTS 有 | 阅读模式支持滚动到底自动续章（给开关） |
| 2 | `RssReaderScreen.kt:367-375` | 添加源成功后**不自动拉取文章**，需手动点新 chip | 添加后自动刷新 |
| 3 | `AiSettingsSheet.kt:216-222` | 保存后**不自动测试连接**，需重开面板点测试 | 保存后自动测试或提供一步到位 |
| 4 | `DownloadManagerScreen.kt:84-95` | 下载→书架「一键入架」**shelfCandidates 计算了但渲染树从未渲染**（grep 仅定义行出现），提示从未出现 | 补渲染「一键加入书架」提示 |

---

## 四、P1 二次确认（缺不可逆确认 / 默认值错）

| # | 位置 | 问题 | 建议 |
|---|---|---|---|
| 1 | `PasswordVaultScreen.kt:351-357` | 删除密码条目无确认 | 补确认 |
| 2 | `PasswordVaultScreen.kt:455-462` | 覆盖密码库导入无最终确认 | overwrite 时补确认 |
| 3 | `UserscriptSheet.kt:136-145` | 删除脚本无确认 | 补确认或撤销 |
| 4 | `AppLogScreen.kt:69-73` | 清空日志无确认 | 补确认 |
| 5 | `BookmarkHistoryScreens.kt:193-200` | 书签删除无确认（与历史清空有确认不一致） | 统一语义 |
| 6 | `RssReaderScreen.kt:237-241` | 删除源无确认，24dp × 易误触 | 补确认或长按删除 |
| 7 | `BookshelfScreen.kt:329` + `DownloadManagerScreen.kt:137` | 「同时删除本地文件」**默认勾选**，误删风险 | 默认不勾选 |

## 五、P1 找不到

| # | 位置 | 问题 | 建议 |
|---|---|---|---|
| 1 | `SettingsScreen.kt:218-219` | 「备份与恢复」只导出、「恢复数据」才是导入，命名互相覆盖 | 改名导出/导入备份 |
| 2 | 设置页 + `PasswordVaultScreen.kt:293-294` | 密码库导出两处入口 | 统一到密码库内 |
| 3 | `UserscriptSheet.kt:111,160-199` | 点已有脚本打开「粘贴导入」空框，无法查看/编辑源码 | 预填查看/编辑对话框 |
| 4 | `MainActivity.kt:1301-1309` | 「历史记录」无主页直达，书签却有 | 并列加入或合并 |
| 5 | `EpubReaderScreen.kt:89-91` | EPUB「原版」无对称「纯文本」切换按钮 | 补对称按钮 |
| 6 | `ScriptMarketDialog.kt:153-171` | 市场内无卸载入口 | 加卸载 |
| 7 | `AiChatSheet.kt:90-92` | AI 配置入口仅 ⚙ 图标无文字 | 加文字按钮 |
| 8 | `FileManagerScreen.kt:920-935` | 解压入口只在预览 overlay，长按菜单无，需两跳 | 长按菜单加解压 |
| 9 | `NovelReaderScreen.kt:485,516` | 划线无创建入口 | 补创建 |

## 六、P1 密度失衡

| # | 位置 | 现状 | 建议 |
|---|---|---|---|
| 1 | `MainActivity.kt:604-748` 三点菜单 | 16+ 项无分组 | 页面工具分组/降级进设置；合并广告屏蔽与「管理规则」两条（同对话框） |
| 2 | `MainActivity.kt:1025-1049` 底部抽屉 | 功能区 7 项含「操作日志」 | 日志降级进设置，删重复入口 |
| 3 | `CalmVideoPlayerScreen.kt:686-754` | 底栏 7 同级入口 | 快退快进/倍速收进「⋯」 |
| 4 | `DownloadManagerScreen.kt:199-242` | 批量操作栏 7 控件溢出 | 拆两行/横向滚动 |
| 5 | `FileManagerScreen.kt:254-306` | SelectionActionBar 6 控件溢出 | 同上 |
| 6 | `NovelReaderScreen.kt:421-476` | 底栏 5 项 + TTS 拆两入口 + 书签多入口 | 翻章下沉手势、合并 TTS 入口 |

---

## 七、P2 细节（约 35 处，按模块归并择要）

**主壳/导航**：身份色点 10dp 难点中；系统返回手势关标签页 vs 底部返回回主页语义不一致；剪贴板气泡仅主页触发；进度条不可拖；shieldOn 等 4 变量死代码；when 里 PASSWORD_VAULT/RSS 分支不可达；AddBookmarkDialog 无去重。

**浏览器**：嗅探「全选」只进选择模式；图片 Tab 无逐张勾选；深度探测 20s 超时与 330s 窗口不匹配（结束 Toast 丢失）；关闭最后标签空白；标签无滑动关闭；外部唤起静默失败；书签编辑无空值校验；自动填充无密码框静默返回；嗅探「跳转即清空」无提示。

**播放器/小窗**：进度条拖动被 500ms 轮询回弹；小窗调亮度不还原；小窗拖动区仅底部条；投屏/解码占位空壳按钮；embed 模式控制条空操作；小窗无缩放；倍速无跨会话记忆。

**下载器/文件**：新建文件夹自动进入新空目录；已完成标签也显示「+」；已完成标签渲染「开始/暂停」无意义；FilePicker 无搜索排序。

**阅读器**：漫画无进度条跳页；EPUB 原版无目录书签；添加书签标记首个可见段落而非实际阅读段。

**AI/插件**：AiSummaryDialog 朗读 reading 不复位；WebComic Slider 不跟随滚动；翻译默认 "en" 非 "auto"；主密码错误无提示；清空会话无确认；VaultExport 默认不含 JSON；BackupDialog 导入无显式导入按钮。

---

## 八、已知坑回归（6 项全过）

| 坑 | 结果 |
|---|---|
| 阅读器点击穿透 | ✅ 未复发（4 阅读器挂 blockTouchPassthrough） |
| 分类页多选无反应 | ✅ 未复发 |
| 多选态长按被吞 | ✅ 未复发 |
| 顶栏底栏无法收缩 | ✅ 已修（ZCode 修，未写日志） |
| EPUB 单章看不全 | ✅ 已修 |
| UA 漏删 wv | ✅ 已修 |

---

## 九、修复优先级建议

### 🔴 第一批（安全 + 高频核心错误，定版前必须）
1. `PasswordVaultScreen.kt:51` 密码库切后台不锁定（安全）
2. `AiChatSheet.kt:41` AI 首次配置后仍判未配置，必须重开面板（新，高频阻断）
3. `MainActivity.kt:799-803` + `:778-793` 底部栏不感知覆盖层（2 处，高频）
4. `CalmVideoPlayerScreen.kt:867` + `:960-962` 清晰度选轨颠倒（核心功能错误）

### 🟠 第二批（数据风险 + 明显错误）
5. `DownloadManagerScreen.kt:295` PDF 走错查看器
6. `BookshelfScreen.kt:329` + `DownloadManagerScreen.kt:137` 删除默认勾选删文件
7. 密码库删除条目/覆盖导入缺确认
8. `NovelReaderScreen.kt:274` 音量键翻章死代码
9. `ComicReaderScreen.kt:362` 漫画放大后无法平移
10. `RssReaderScreen.kt:245` 刷新按钮恒刷第一个源
11. `FileManagerScreen.kt:323` 嵌入态返回键空操作

### 🟡 第三批（操作闭环 + 信息架构）
12. 操作闭环 24 处（#三）：优先修「增删不对等」里涉及用户数据的（AI 清除、密码库、TTS 源），再修「状态不可见」和「无持久反馈」，最后「连续操作衔接」
13. 三点菜单分组、播放器底栏折叠、下载/文件多选栏溢出

### 🟢 补充批（用户点名的两个高频痛点，已并入操作闭环）
14. AI 配置反馈 + 长期提示 + 删除项（#三 3.1#1 / 3.2#1 / 3.3#1）
15. 阅读器滚动到底自动续章（#三 3.4#1）

---

*审计范围：全项目 UI 代码两轮静态扫描。未做真机实测；P0 均给出文件+行号。建议对第一批 P0 用 MuMu 真机复现确认后再动手。*
