# 会话交接

> 上一版（2026-12-05 晚）已全面过期，2026-12-06 重建。
> **先读这一节，再读别的。**

---

## 一、当前状态快照（2026-12-06 16:00）

| 项 | 值 |
|---|---|
| 仓库 | `C:\Users\LY\Documents\Zcode\4. Calm\calm`（单模块 `:app`） |
| HEAD | `3f88b57`（saveFileChunkAsync 分块保存） |
| 远端 | `origin/main` 停在 `6b8045b`，**本地领先 72 个提交，未推送** |
| 工作区 | 有未提交改动（文档整理中） |
| 单测 | **105 例全绿**（2026-12-06 补测后，原 77 例） |
| 代码规模 | 95 个 Kotlin 文件 / 25687 行 |
| 构建 | `assembleDebug` 成功 |

### ⚠️ 待推送（两个仓库要一起发）

| 仓库 | HEAD | 远端 | 领先 |
|---|---|---|---|
| `calm` | `3f88b57` | `6b8045b` | **72 个提交** |
| `../calm-scripts` | `ed01718` | `be32dda` | **2 个提交** |

**顺序：先 calm 后 calm-scripts。**
理由：`calm-scripts` 的 `ed01718` 调用了 `saveFileChunkAsync` 桥方法，
这个能力由 `calm` 的 `3f88b57` 提供。先推脚本会让用户拉到"调用了不存在方法"的版本。

---

## 二、这一天做完的事（2026-12-06）

### 2.1 修 bug

| 提交 | 内容 |
|---|---|
| `ac46ccd` | 分类页删除/移动后列表不刷新（验证 P0 多选时发现的新缺陷） |
| `3f88b57` | `saveFileChunkAsync` 分块追加保存，修复脚本大文件整包解码 OOM |

### 2.2 重构（批次 2/3）

| 提交 | 内容 |
|---|---|
| `bbb3266` | 3 处手写 JSON 列表迁到 `JsonListStore` |
| `a950c7d` | 12 个 JS 常量迁到 `assets/js/`，运行时读取 |

### 2.3 模型评测体系（v1 → v5）

从"人眼评审"进化到"可执行验证"，单测从 77 涨到 105。

详见：
- `model-bench-results/2026-12-06-*.md`（五份报告）
- `scripts/model-bench-suite-quality-issues.md`（题库自身缺陷 Q1-Q16）

### 2.4 验证机制（今天重点）

针对"验证过 ≠ 真的验证过"造了 5 个机制：

| 机制 | 防什么 |
|---|---|
| `verify-gate.ps1` + `.githooks/pre-commit` | 验证跑在最后一次修改之前（TOCTOU） |
| `bench-verify-tests.ps1` | 测试编译不过/跑不过 |
| `bench-redgreen.ps1` | 测试是空壳 |
| `bench-coverage.ps1` | 测试有效但覆盖太少 |
| `jacoco-report.ps1` | 代码分支没执行 |

配套：
- `docs/testing/Calm-验证机制追踪.md` —— 效果追踪与判定表
- `scripts/verify-tracking/` —— 事件日志与快照
- `scripts/remind-verify-review.ps1` + Windows 计划任务 `Calm-验证机制复查`（12-08 22:00 弹窗）

### 2.5 守则类文档（新建 3 份）

- `docs/rules/AI-协作防错守则.md` —— 通用认知层，30+ 实际错误分六类
- `docs/rules/DeepSeek-工作守则.md` —— DeepSeek 专册，含错误日志 E-01~E-13 与复盘机制
- `docs/ops/Calm-aria2-GUI对接约定.md` —— aria2 统一走 GUI 接口

---

## 三、重要结论（避免重复调研）

### 3.1 本地模型：找 bug 全部不可信

配对判定（v4）结果：

| 模型 | 过度纠正率 FNR | 不安全放行率 FPR |
|---|---|---|
| qwen3-coder:30b | **75%** | 0% |
| phi4:14b | 25% | **75%** |
| qwen3:14b | **100%** | 0% |

**结论：找 bug / 代码评审 / 风险评估一律只交旗舰级。**
三个本地模型方向各不相同但都不可靠。qwen3 的 FPR 0% 是假象（它一律说"不通过"）。

### 3.2 测试写了不等于写对

人眼评审给 30b「写测试 18/18 满分」，真编译运行只有 2/3 题通过，
一篇里 11 条断言错 8 条（它假设 `Formatters.duration()` 永远返回 `HH:MM:SS`）。

**铁律：模型写的测试必须立刻跑一遍，不通过就是没交付。**

### 3.3 代码行覆盖率 ≠ 行为覆盖率

`UrlCleaner` JaCoCo 行覆盖 **100%**，但注入点只捕获 6/7（非 http 守卫失效）。
原因：测试用了 `"not-a-url"`，它没有 query，守卫失效也表现不出来。

### 3.4 模型能力数据会因题库质量剧烈变化

同一模型：v1 是 65%，v3 是 93%，v4 又变成"75% 误判"。
**分数变化主要来自题库修正，不是模型进步。**

---

## 四、环境状态

| 项 | 状态 |
|---|---|
| ollama | 0.40.19，三个模型合并进 `C:\AI\zibiancheng\qwen3-coder30b` |
| 开机自启 | `start-ollama-calm-autostart.bat` 已进启动目录，日志 `C:\AI\zibiancheng\ollama-autostart.log` |
| 真机 dc513474 | 本会话未连接 |
| MuMu | 端口会漂移，用 `scripts/mumu-adb.ps1` 自动发现 |
| aria2 | **必须走 GUI 接口** `http://127.0.0.1:6801/api/add`，禁止直接调 exe |
| 计划任务 | `Calm-验证机制复查`，2026-12-08 22:00 |

---

## 五、待办与风险

| 优先级 | 事项 | 状态 |
|---|---|---|
| **高** | 推送两个仓库（calm 72 个 + calm-scripts 2 个，先 App 后脚本） | 等用户指令 |
| 中 | `BookParser` 剩余 350 行未覆盖（UMD/MOBI/KF8，需真实二进制样本） | 未做 |
| 中 | `M3u8Downloader` 6 个纯函数全是 private，要测需改可见性 | 未做，需评估 |
| 低 | 12-08 复查验证机制效果 | 已设提醒 |
| 低 | `docs/planning/Calm-统一架构方案-v2.md` 状态「待用户评审」已两周无进展 | 待用户决定 |

### 已知的坑（本会话新增）

- `-Only 3-A,3-B` / `-Class A,B` 经 `-File` 传参会变成单字符串，脚本要自己 `-split ','` 且 0 结果必须报错
- `.md` 由 `Out-File -Encoding utf8` 写出**带 BOM**，提取代码前必须 `TrimStart([char]0xFEFF)`
- `edit` 工具写 `.ps1` 会丢 UTF-8 BOM，改完必须查头三字节
- `git ls-files` 输出中文路径要加 `-c core.quotepath=false`
- JaCoCo XML 的 counter 是**嵌套的**，抓类级 LINE 必须先移除 `<method>` 块
- Kotlin `internal` 函数编译后改名（`sanitizeUa` → `sanitizeUa$app_debug`）

---

## 六、文档索引

### 必读

| 文档 | 用途 |
|---|---|
| `AGENTS.md` | 项目规则总纲 |
| `ARCHITECTURE.md` | 架构与已知问题 |
| `CODE_MAP.md` | 功能 → 文件定位 |
| `DEV_LOG.md` | 开发日志（最新在顶部） |
| `TASKS.md` | 任务清单 |

### 守则（今天新建/大改）

| 文档 | 用途 |
|---|---|
| `OPERATING_RULES.md` | 操作层：路径/编码/并行冲突 |
| `docs/rules/AI-协作防错守则.md` | 认知层：验证/判断/归因/测量 |
| `docs/rules/DeepSeek-工作守则.md` | DeepSeek 专册 + 错误日志 |
| `docs/rules/AI-分工守则.md` | 权限等级 + 能力画像 |

### 验证机制

| 文档 | 用途 |
|---|---|
| `docs/testing/Calm-VerifyGate约定.md` | 内容指纹绑定 |
| `docs/testing/Calm-RedGreen自证约定.md` | 证明测试不是空壳 |
| `docs/testing/Calm-测试覆盖率约定.md` | 多注入点覆盖率 |
| `docs/testing/Calm-JaCoCo覆盖率约定.md` | 行覆盖率 |
| `docs/testing/Calm-验证机制追踪.md` | 效果追踪与判定 |

### 评测

| 路径 | 用途 |
|---|---|
| `scripts/model-bench-suite.md` | 题库 v3 |
| `scripts/model-bench-suite-quality-issues.md` | 题库缺陷记录 |
| `scripts/bench-suite-v4.json` | 配对判定题库 |
| `model-bench-results/` | 各版本报告与原始答案 |

---

*交接时间：2026-12-06 16:00*
