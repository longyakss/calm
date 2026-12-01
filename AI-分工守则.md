# AI 分工守则（模型分级与红线）

> 目的：用户不懂代码、无法逐行审查 AI 改动。本守则规定**不同等级模型能干什么、不能干什么**，防止轻量模型在 Calm 上跑偏。
> 适用范围：dsh 会话（含 dsh-workbuddy-connect 接入的模型）与 ZCode 会话**一体适用**——dsh 会自动加载仓库根的 `AGENTS.md`，本守则被其引用，对任何模型生效。

## 一、模型分级

| 等级 | 示例 | 定位 |
|---|---|---|
| **主力级** | GLM-5.4（high/max）、DeepSeek V4 Pro、满血 Hy4 等 | 真正的开发工作：改逻辑、修 bug、重构、新功能 |
| **flash 级（轻量）** | hy4 flash、GLM-5.3-Flash、DeepSeek Flash 等 | 只读问答 + 限定的微小改动，**不是开发主力** |

判据：如果你不确定当前模型属于哪一级，按 flash 级对待（更严的那档）。

## 二、flash 级模型允许做的

1. **纯只读任务**（零风险，随便用）：
   - 读代码回答问题（某功能在哪、某文件干什么）
   - 总结 `DEV_LOG.md` / 报错日志 / 崩溃堆栈，翻译成大白话
   - 查 `CODE_MAP.md` / `ARCHITECTURE.md` 定位文件
   - 解释某个 API、库、配置项的含义
2. **限定单文件的纯展示微调**（用户明确指定「只改这个文件」时）：
   - 按钮/标题等**文案文字**、颜色、间距、字号
   - 改完必须：跑 `./gradlew :app:testDebugUnitTest` 并汇报结果；用大白话说明「改了哪里、为什么」
3. **文档整理**：修错别字、补注释、整理 markdown 排版（不含架构结论的改动）。

## 三、flash 级模型禁止做的（写错发现不了，最容易跑偏）

- ❌ 改核心逻辑：下载器（`downloader/`）、WebView/JS 桥（`browser/CalmWebViewContainer.kt`）、密码库（`vault/`）、阅读器（`reader/`）、播放器（`media/`）、Room 数据库与迁移
- ❌ 任何重构（合并函数、改数据存储、改路由）、新增功能、跨文件改动
- ❌ `git commit` / `git push` / 打标签 / 回退历史
- ❌ 自动安装到 MuMu / 真机、执行删除文件、清数据、`rm`/`force-stop` 类命令
- ❌ 修改 `AGENTS.md` / 本守则 / `ARCHITECTURE.md` 中的规则与架构结论
- ❌ 触碰禁区（见 `AGENTS.md` 禁区节）

**遇到禁止项时**：停下，向用户说明「这活超出我的等级，建议换主力模型」，不要硬做。

## 四、主力模型流程（照 `AGENTS.md` 全流程走）

1. 先读 `AGENTS.md` → `ARCHITECTURE.md` → `CODE_MAP.md` 定位
2. 改代码 → 跑 `./gradlew :app:testDebugUnitTest`，**全绿才 commit**，失败停下报告
3. 结构性改动同步回写 `ARCHITECTURE.md` / `CODE_MAP.md`；大功能/大 bug 修完追加 `DEV_LOG.md`
4. push 等用户明确指令；禁止 force push；稳定点打 `safe-YYYY-MM-DD` 标签

## 五、所有模型共同红线

1. 不碰禁区：`../calm-旧版备份/`（含正式签名）、`../ClashHelper/`、`../archive/`、`release.keystore*`、`keystore.properties`、`local.properties`
2. 不 push、不 force push（除非用户明确说）
3. 密码库加密与 Room 迁移未点名不碰
4. 多层字符串修补（bash 套 Python 套 Kotlin/JS）一律走脚本文件，不要 `python -c` 内嵌——项目已为此踩坑 4 次
5. 报结果用人话：改了什么、验证过没有、风险是什么

## 六、工具链备忘（dsh-workbuddy-connect）

- 用途：把 WorkBuddy 桌面端登录的模型（含 hy4 flash）注册成 dsh 模型提供方，**免 API key**，复用桌面端登录态
- 安装形态：`dsh plugin add @venshell/dsh-workbuddy-connect@<版本>`（或 GitHub 源），前置 Node 22.19+ / 24+、pnpm 11+
- **版本必须与 dsh 内核匹配**（如 0.8.4 ↔ 0.2.1-rc.3，0.8.0 ↔ 0.2.1-rc.2），不匹配会导致 dsh 启动失败
- 风险：社区插件，依赖 WorkBuddy 网关接口，上游更新可能短期失效；登录态失效时重新登录桌面端
- hy4 flash 定位参考：适合日常效率/只读问答，**长链路软件工程、多文件改动交给主力模型**（与官方建议一致）

## 七、故障回退

- 代码被改坏：`git reset --hard safe-<最近的标签>`（标签见 `git tag`，首个 `safe-2026-12-01`）
- 文档被改坏：文档已在仓库内，`git diff` 可查、`git checkout -- <文件>` 可回退
- 不确定时：先问用户，再动手
