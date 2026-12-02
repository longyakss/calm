# AI 分工守则（模型分级与红线）

> 目的：用户不懂代码、无法逐行审查 AI 改动。本守则规定**不同等级模型能干什么、不能干什么**，防止低等级模型在 Calm 上跑偏。
> 适用范围：dsh 会话（含 dsh-workbuddy-connect 接入的模型）与 ZCode 会话**一体适用**——dsh 会自动加载仓库根的 `AGENTS.md`，本守则被其引用，对任何模型生效。

## 一、模型分级（四级）

> 判据：不确定当前模型属于哪一级时，**按更低的那档对待**（更严）。

| 等级 | 示例 | 定位 |
|---|---|---|
| **旗舰级** | DeepSeek V4 Pro、GLM-5.4 max、满血最强模型 | 核心逻辑 + 架构 + 跨文件重构 + 新功能，**唯一的「全权」开发主力** |
| **标准级** | GLM-5.4 high、DeepSeek V3、Claude/GPT 中档 | 常规开发主力：修 bug、单文件功能、UI 改动、普通业务逻辑 |
| **轻量级** | hy4 flash、GLM-5.3-Flash、DeepSeek Flash | 只读问答 + 限定单文件微调 + 文档整理 |
| **边缘级** | mini / 极小模型 | 纯查询：定位、翻译、总结，**零改动** |

### 实测样本：qwen3-coder:30b = 标准级（但仅限「执行明确指令」）

2026-12-02 用四级难度任务实测（本地 Ollama，18.5GB Q4_K_M，32K 上下文）：

| 难度 | 任务 | 结果 |
|---|---|---|
| 1 | 按明确 checklist 写单元测试（`UrlCleaner`） | ✅ 10/10 全过，零错误 |
| 2 | 有上下文、需可测性设计（UA 解析） | ⚠️ 方案不落地（写出与生产签名不符的 API），但**其提问引出真实 bug** |
| 3 | 不提示、主动找 bug（文件名生成逻辑） | ❌ **0 真 4 假**——编造合理但不存在的问题，且分析中途自我否定 |

**结论与用法**：
- ✅ **只给它「执行明确指令」的活**：prompt 里逐条列清要求 → 它照着做，质量可用
- ❌ **不要让它承担判断力工作**：找 bug、做设计、评估风险、改生产代码
- ⚠️ 它输出必须**人工逐条核对**——尤其「我发现了一个 bug」这类断言，误报率高
- 典型缺陷：会用专业术语包装幻觉，同一段分析里可能前后矛盾

## 二、各级权限边界

### 旗舰级（全权，受「共同红线」约束）
- ✅ 核心逻辑：下载器 / WebView / 阅读器 / 播放器 / 密码库（加密与 Room 迁移仍属红线，见 §五）
- ✅ 跨文件重构、架构改动、新增模块、改主路由（`SubModule`/`when` 分支）
- ✅ `git commit`（push 仍等用户明确指令）

### 标准级（常规开发，不碰架构与核心禁区）
- ✅ 修 bug、单文件功能、UI 改动、普通业务逻辑（含 downloader/reader/player 的**单文件**改动）
- ✅ 跑 `./gradlew :app:testDebugUnitTest` 并汇报结果
- ✅ 结构性改动同步回写 `ARCHITECTURE.md` / `CODE_MAP.md`；大功能/大 bug 追加 `DEV_LOG.md`
- ❌ 跨文件重构、架构改动、改主路由、新增模块
- ❌ 修改 `AGENTS.md` / 本守则 / `ARCHITECTURE.md` 中的规则与架构结论
- ❌ `git commit` / `git push` / 打标签 / 回退历史（要旗舰级，或用户明确授权）

### 轻量级（只读 + 限定微调）
1. **纯只读**：读代码回答问题、总结 `DEV_LOG.md`/崩溃日志、查 `CODE_MAP.md`/`ARCHITECTURE.md` 定位、解释 API
2. **限定单文件微调**（用户明确指定「只改这个文件」）：文案/颜色/间距/字号；改完必须跑测试并用人话说明
3. **文档整理**：错别字、注释、markdown 排版（不含架构结论）
- ❌ 改核心逻辑、任何重构、跨文件改动、新增功能、`git`、安装/删除文件

### 边缘级（纯查询，零改动）
- ✅ 查 `CODE_MAP.md`/`ARCHITECTURE.md` 定位、解释 API/库、翻译日志与报错、总结
- ❌ 任何代码或文档改动

**遇到禁止项时**：停下，向用户说明「这活超出我的等级，建议换更高等级模型」，不要硬做。

## 三、开发流程（旗舰级 / 标准级，照 `AGENTS.md` 全流程）

1. 先读 `AGENTS.md` → `ARCHITECTURE.md` → `CODE_MAP.md` 定位
2. 改代码 → 跑 `./gradlew :app:testDebugUnitTest`，**全绿才 commit**，失败停下报告
3. 结构性改动同步回写 `ARCHITECTURE.md` / `CODE_MAP.md`；大功能/大 bug 修完追加 `DEV_LOG.md`
4. push 等用户明确指令；禁止 force push；稳定点打 `safe-YYYY-MM-DD` 标签

## 四、所有模型共同红线

1. 不碰禁区：`../calm-旧版备份/`（含正式签名）、`../ClashHelper/`、`../archive/`、`release.keystore*`、`keystore.properties`、`local.properties`
2. 不 push、不 force push（除非用户明确说）
3. 密码库加密（`vault/VaultCryptoManager.kt`）与 Room 迁移（`downloader/DownloadDatabase.kt` 的 `MIGRATION_*`）**未点名任何等级都不碰**——写错会让老用户数据丢失或启动崩溃
4. 多层字符串修补（bash 套 Python 套 Kotlin/JS）一律走脚本文件，不要 `python -c` 内嵌——项目已为此踩坑 4 次
5. 报结果用人话：改了什么、验证过没有、风险是什么

## 五、工具链备忘（dsh-workbuddy-connect）

- 用途：把 WorkBuddy 桌面端登录的模型（含 hy4 flash）注册成 dsh 模型提供方，**免 API key**，复用桌面端登录态
- 安装形态：`dsh plugin add @venshell/dsh-workbuddy-connect@<版本>`（或 GitHub 源），前置 Node 22.19+ / 24+、pnpm 11+
- **版本必须与 dsh 内核匹配**（如 0.8.4 ↔ 0.2.1-rc.3，0.8.0 ↔ 0.2.1-rc.2），不匹配会导致 dsh 启动失败
- 风险：社区插件，依赖 WorkBuddy 网关接口，上游更新可能短期失效；登录态失效时重新登录桌面端
- hy4 flash 定位参考：适合日常效率/只读问答，**长链路软件工程、多文件改动交给标准级/旗舰级**（与官方建议一致）

## 六、故障回退

- 代码被改坏：`git reset --hard safe-<最近的标签>`（标签见 `git tag`，首个 `safe-2026-12-01`）
- 文档被改坏：文档已在仓库内，`git diff` 可查、`git checkout -- <文件>` 可回退
- 不确定时：先问用户，再动手
