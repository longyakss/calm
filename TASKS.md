# Calm 待执行任务清单（TASKS.md）

> 用途：**V4 Pro（我）负责判断与拆解，本地模型负责执行**。本清单是交接文档。
> 更新时间：2026-12-03
> 项目规模：95 个 Kotlin 文件 / 25,687 行（2026-12-06 实测）

---

## 〇、使用说明

每个任务标注：

| 标记 | 含义 |
|---|---|
| **难度** | `S`=简单（本地模型可独立完成）· `M`=中等（需审查）· `L`=复杂（仅旗舰级） |
| **执行者** | `本地`=qwen3-coder:30b 可做 · `V4Pro`=必须我或更强模型 |
| **验证** | 怎么证明做对了 |

**本地模型执行流程**：
1. 读任务对应的「上下文」文件
2. 按「要求」修改
3. 跑 `./gradlew :app:testDebugUnitTest`
4. 报告结果；测试不过就停下，不要硬改

---

## 一、立即可做（本地模型适配，S 级）

### T1. 清理未使用的脚本文件

- **难度**：S ｜ **执行者**：本地 ｜ **预计**：5 分钟
- **上下文**：`calm/scripts/`
- **现状**：`model-bench.ps1`（早期版本）已被 `bench-run.ps1` 取代，是死文件
- **要求**：
  1. 确认 `model-bench.ps1` 无任何地方引用（`grep -r "model-bench.ps1"`）
  2. 删除该文件
  3. 不删除 `bench-run.ps1` / `bench-suite.json` / `bench-snippet*.kt`
- **验证**：`git status` 只显示该文件被删

### T2. 修正 AGENTS.md 中的过期数字

- **难度**：S ｜ **执行者**：本地 ｜ **预计**：5 分钟
- **上下文**：`calm/AGENTS.md`、`calm/ARCHITECTURE.md`
- **状态**：✅ **已完成（2026-12-06）** —— AGENTS.md 已更新为「95 个 Kotlin 文件 / 25687 行；单测 105 例」
- **历史**：原写「86 个」，中间查到 91 个，2026-12-06 补测后又涨到 95 个
- **教训**：这类数字每次大改后都会漂移。**别把易变数字写死进文档**，
  或至少标注「XX 日期实测」方便判断是否过期

### T3. 补充 `.gitignore` 遗漏项

- **难度**：S ｜ **执行者**：本地 ｜ **预计**：5 分钟
- **上下文**：`calm/.gitignore`
- **要求**：
  1. 检查是否有 `*.gguf`、`*.aria2`、`model-backup*` 等大文件模式
  2. 如无则补充（防止误提交模型文件）
  3. 不要删除现有条目
- **验证**：`git status` 干净

### T4. 给 Formatters 补充单元测试（数量）

- **难度**：S ｜ **执行者**：本地 ｜ **预计**：15 分钟
- **上下文**：`calm/app/src/main/java/com/example/calm/core/Formatters.kt`
- **现状**：已有 `FormattersTest.kt`（我写的），可再补几个边界
- **要求**：
  1. 补测 `bytes()` 在 1023B / 1024B / 1025B 的精确输出
  2. 补测 `duration()` 在 3599999ms / 3600000ms 的边界
  3. 必须实际跑 `./gradlew :app:testDebugUnitTest` 验证通过
- **验证**：测试全绿
- ⚠️ **注意**：先看现有测试，别重复写同样的用例

---

## 二、需审查（M 级，本地做我审）

### T5. 统一日志标签常量

- **难度**：M ｜ **执行者**：本地（需审查）｜ **预计**：30 分钟
- **上下文**：全项目 `android.util.Log` 调用
- **现状**：各文件硬编码 tag 字符串（如 `"CalmParse"`、`"CalmVid"`、`"CalmDebug"`）
- **要求**：
  1. 先 `grep -rn 'Log\.[diew](' --include=*.kt` 列出所有调用
  2. **只做统计报告**，先不改代码
  3. 输出：每个 tag 出现次数、所在文件
- **验证**：报告准确性（我抽查）
- ⚠️ **风险**：这可能牵涉 20+ 文件，**先报告不要动手**

### T6. 找出所有 `runBlocking` 调用并评估风险

- **难度**：M ｜ **执行者**：本地 ｜ **预计**：20 分钟
- **上下文**：`calm/app/src/main/java/`
- **现状**：已知 `DownloadManager.kt` 有 9 处，`MainActivity.kt` 有 1 处
- **要求**：
  1. 全项目搜索 `runBlocking`
  2. 逐个标注：在哪个函数、是否在主线程、可能阻塞多久
  3. **输出分析报告，不改代码**
- **验证**：完整性与准确性

### T7. 补充 `core/` 包的 KDoc 注释

- **难度**：M ｜ **执行者**：本地 ｜ **预计**：40 分钟
- **上下文**：`calm/app/src/main/java/com/example/calm/core/`
- **要求**：
  1. 找缺少 KDoc 的 public 函数
  2. 补 `/** 功能说明 */`（中文，参考同文件已有风格）
  3. **不改任何逻辑代码**
- **验证**：`git diff` 只增加注释行；编译通过

---

## 二·五、已定位缺陷（用户实测提出）

### B1. 文件管理器内多选文件失败 —— ✅ 已修复并在真机验证通过（`ef00486` + `ac46ccd`）

- **提出**：2026-12-05，用户真机实测
- **现象（用户原话）**：「长按文件，点击多选，点击文件，无实际交互反应」
- **根因**：**分类聚合列表分支完全没有接多选。**

  `FileManagerScreen.kt:297-307`（`browseMode.startsWith("category:")` 分支）：

  ```kotlin
  FileRow(
      file = file,
      isSelected = false,              // ← 硬编码，永不显示勾选
      onClick = { dispatch(file) },    // ← 永远直接打开，不进多选
      onLongClick = { actionTarget = file }
  )
  ```

  对照 `else ->`（目录浏览）分支 `:543-559`：那有 `isSelected = file.absolutePath in selected`、
  `onClick` 按 `selected` 分流、`onLongClick` 受 `selected.isEmpty()` 保护。

  用户路径：文件管理器首页 → 点「视频/下载/文档」分类 → 进 `category:xxx` 列表 → 长按 → 菜单「多选」→
  `selected` 赋值成功 → **但该分支没多选操作栏、行也不显示勾选** → 看起来完全没反应。

- **定位证据**：
  - 日志 `CalmSel: after set selected=[/storage/emulated/0/s3.xml]` —— 赋值成功
  - 操作栏前的日志 `render bar check` **一次都没打印** —— 走的是 category 分支，不是 else 分支
  - 界面标题「下载（158）」= `categoryFiles.size` 格式，佐证在分类列表

- **实际做法（`ef00486`）**：
  1. 多选操作栏抽成局部 `@Composable fun SelectionActionBar()`，category / dir 两分支都调用
  2. 行交互抽成 `onRowClick` / `onRowLongClick`，两分支共用
     （长按在多选态也切换勾选，修掉原来 `if (selected.isEmpty())` 吞掉长按的问题）
  3. `selectedFiles()` 改为从「当前可见列表」查找，去掉 `?: File(path)` 兜底
  4. 全选改为 `currentList()`
  5. `onRowClick`/`onRowLongClick` 放在 `dispatch` 之后（Kotlin 局部函数需先声明）

- **验证状态**：✅ 2026-12-05 23:00 在真机 `dc513474`（Xiaomi 23127PN0CC / Android 16）验证通过
  - 分类页：长按 → 「多选」→ 出现「已选 1 项」+ 全选/压缩ZIP/复制/移动/删除/取消，首项打勾 ✅
  - 点第二个文件 → 「已选 2 项」且两项都打勾 ✅
  - 删除 → 确认框标题「删除 2 项」，磁盘上两个文件确实消失 ✅
  - 目录浏览分支回归：同样正常进入多选、两行都打勾 ✅

- **⚠️ 验证过程中发现的连带缺陷（已修，`ac46ccd`）**：分类页删除后列表**不刷新**。
  文件已从磁盘删除，但列表仍显示「0 B · 1970-01-01」的幽灵条目、分类计数不减。
  根因：`refreshTick++` 只驱动目录分支的 `LaunchedEffect` 重读 `entries`，
  而分类页的 `categoryFiles` 只在 `openCategory()` 被点击时扫一次。
  改法：`openCategory()` 只负责切 `browseMode`；新增 `LaunchedEffect(browseMode, refreshTick)`
  在分类模式下重扫，与目录分支共用同一套刷新信号，并把 `selected` 收敛到仍存在的文件。
  修复后复测：137 → 135，条目正确消失，无幽灵行。

- **原待验证步骤（已全部执行）**：
  1. 文件管理器 → 点「视频」分类 → 长按文件 → 菜单「多选」
  2. 应出现「已选 1 项」+ 全选/压缩ZIP/复制/移动/删除/取消
  3. 点第二个文件 → 应「已选 2 项」且两个都有勾选图标
  4. 试「删除」，确认删的是选中的
  5. 目录浏览分支回归一遍

- **优先级**：P0 ｜ **难度**：M（纯 UI 重构，不碰数据层）

---

## 三、仅旗舰级（L 级，本地勿碰）

### T8. 净化替换功能（阶段 1）

- **难度**：L ｜ **执行者**：V4 Pro ｜ **状态**：已立项
- **内容**：规则管理（增删改查+开关+分组）+ 开源阅读规则导入 + 显示时净化
- **上下文**：`ARCHITECTURE.md #8.2.2`、`reader/UnifiedTextReaderView.kt`、`core/JsonListStore.kt`
- **为什么本地不行**：涉及新增模块、数据模型设计、跨文件改动

### T9. 翻页式分页

- **难度**：L ｜ **执行者**：V4 Pro ｜ **状态**：方案已落档
- **内容**：TextMeasurer 分页引擎 + HorizontalPager + 页码进度 + TTS/书签兼容
- **上下文**：`ARCHITECTURE.md #8.2.3`
- **为什么本地不行**：渲染核心重写，需大量设计判断

### T10. 网页书源

- **难度**：L ｜ **执行者**：V4 Pro ｜ **状态**：待净化替换完成
- **内容**：粘贴网址 → 抓目录 → 在线阅读 → 追更
- **依赖**：T8 先完成

### T11. AI 配置 + 身份 Cookie 可选导出

- **难度**：M→L ｜ **执行者**：V4 Pro ｜ **状态**：已立项
- **内容**：数据备份面板增加两个可选勾选
- **上下文**：`core/DataBackup.kt`、`core/BackupDialog.kt`

### T12. PDF 清晰度优化

- **难度**：M ｜ **执行者**：V4 Pro ｜ **状态**：已知问题 #6
- **内容**：按屏幕 DPI 动态计算渲染倍率（2x → 2.5~3.5x）
- **上下文**：`files/PdfViewerScreen.kt`、`reader/comic/ComicReaderScreen.kt`（**两处需同步改**）

---

## 四、已完成（参考）

- ✅ UA 净化漏删 wv（2026-12-03，见 ARCHITECTURE #7 #8）
- ✅ 数据备份与恢复（阶段 A/B/C/D）
- ✅ 阅读器性能改进（SelectionContainer、长段落、进度精确化）
- ✅ EPUB 单章拆多文件
- ✅ AI Ollama 兼容修复
- ✅ 文件管理器多选失效 + 分类页删除后不刷新（2026-12-05，`ef00486` + `ac46ccd`，真机验证通过，见 #二·五 B1）
- ✅ 批次 2：剩 3 处手写 JSON 列表迁到 `JsonListStore`（2026-12-05，`bbb3266`
  —— `RssSourceStore` / `ScriptMarket.installedStore` / `BookshelfStore`）
- ✅ 批次 3：12 个 JS 常量迁到 `assets/js/` 运行时读取（2026-12-05，`a950c7d`
  —— 新增 `Assets.loadJsCached`，删 13 个常量、7 个文件 12 处调用点）

---

## 五、执行建议

### 本地模型适合的（先做这批）
**T1 → T2 → T3 → T4**（都是 S 级，零风险，能建立信心）

### 然后是报告类
**T5 → T6**（只输出分析，不改代码，风险可控）

### 最后是注释类
**T7**（改动大但安全，只加注释）

### V4 Pro 才碰
**T8-T12**

---

## 六、给本地模型的通用提示词模板

```
你是 Calm 项目的开发者。任务如下：

【任务】T1 - 清理未使用的脚本文件
【上下文】calm/scripts/ 目录
【要求】
  1. 先确认 model-bench.ps1 无引用
  2. 删除该文件
【验证】git status 只显示该文件被删
【纪律】
  - 只做要求的事，不要顺手改别的
  - 完成后报告：改了什么、怎么验证的
  - 遇到不确定的，停下提问，不要猜

开始前先读：OPERATING_RULES.md（操作规范）
```

---

*本清单由 V4 Pro 拆解生成，本地模型执行后由人工审查。*
