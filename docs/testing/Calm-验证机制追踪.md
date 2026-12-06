# 验证机制效果追踪

> 脚本：`scripts/verify-tracking.ps1`　数据：`scripts/verify-tracking/`
> 目的：**用数据判断这些机制有没有用**，而不是造完就完事。

---

## 一、为什么要追踪

2026-12-06 这一天，针对「验证过 = 真的验证过吗」造了 5 个机制。
但「造了工具」不等于「工具有效」——

> **一个从不失败的测试是未经验证的 oracle。**
> 同理，一个从不拦截的检查，是未经验证的检查。

所以需要证据：**它们到底拦到过什么？有没有误报？有没有该拦没拦？**

---

## 二、被追踪的 5 个机制

| 机制 | 脚本 | 防的错误 |
|---|---|---|
| **Verify Gate** | `verify-gate.ps1` + `.githooks/pre-commit` | 验证跑在最后一次修改之前（TOCTOU，E-013） |
| **写测试验证** | `bench-verify-tests.ps1` | 测试编译不过 / 跑不过 |
| **Red-Green** | `bench-redgreen.ps1` | 测试是空壳（改坏代码也不报） |
| **注入点覆盖** | `bench-coverage.ps1` | 测试有效但覆盖太少 |
| **行覆盖** | `jacoco-report.ps1` | 代码分支根本没执行 |

---

## 三、追踪方法

### 3.1 三类事件

| 事件 | 含义 | 用途 |
|---|---|---|
| `intercept` | 机制拦到/发现了真问题 | 算**有效拦截率**的分子 |
| `miss` | **该拦没拦** —— 机制漏了 | 算有效拦截率的**分母**，最重要 |
| `falsepositive` | 拦了但不该拦（误报） | 误报率高 → 机制会被忽略 |
| `skip` | 因条件不满足跳过 | 统计覆盖面 |

### 3.2 两个操作

```powershell
# 记事件
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-tracking.ps1 `
  -Event intercept -Mechanism verify-gate -Note "提交时拦下禁用符号"

# 打快照（记录单测数、行覆盖、钩子状态）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-tracking.ps1 -Snapshot

# 看报告
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-tracking.ps1 -Report
```

> ⚠️ **注意编码**：中文 Note 通过 `-File` 传参会经过 ANSI 解码。
> 需要用中文时，改为**直接编辑 `../../scripts/verify-tracking/events.md`**（UTF-8）或用 python 写入。
> 脚本本身已修正读写均为 UTF-8。

---

## 四、当前状态（2026-12-06 14:06 基线）

### 快照

| 时间 | commit | 单测 | 失败 | 行覆盖 | 覆盖率 | 钩子 | 机制在位 |
|---|---|---|---|---|---|---|---|
| 2026-12-06 14:06 | 7e32c54 | 105 | 0 | 608/12378 | 4.9% | 开 | 5/5 |

### 事件（8 条，全部来自**机制建立当天的真实使用**）

| 事件 | 机制 | 内容 |
|---|---|---|
| intercept | verify-gate | 端到端测试：故意注入禁用符号后 `git commit` 被钩子拒绝 |
| intercept | bench-verify-tests | 人眼给 30b 写测试 18/18，实跑只有 2/3 题通过 |
| intercept | bench-redgreen | 证明三个模型的测试都不是空壳，**纠正了「测试质量差」的误判** |
| intercept | bench-coverage | 发现 C3（Version/4.0）是三个模型共同盲区 |
| intercept | jacoco-report | 发现 UrlCleaner 行覆盖 100% 但注入点只捕 6/7，定位到测试输入太弱 |
| intercept | 补测实跑 | 28 个新测试首跑 11 个断言失败，抓出我 3 次错误假设 |
| falsepositive | verify-gate | 文档章节引用检查初版误报率 > 50%，已降级为仅提示 |
| skip | bench-coverage | 2-A 三道 SKIP：原本就失败，无 green 起点 |

**有效拦截率：6/(6+0) = 100%**（但 `miss` 为 0 是**因为观察期才第一天**，不代表机制完美）

---

## 五、评估标准（一两天后看什么）

> **观察期：2026-12-06 → 2026-12-08（约 2 天）**
> 复查点：下一次大规模改代码 / 用模型干活之后。

### 5.1 要看的三组数字

| 指标 | 好 | 中 | 差 | 说明 |
|---|---|---|---|---|
| **有效拦截率** | ≥ 80% | 50-80% | < 50% | intercept / (intercept + miss) |
| **误报率** | ≤ 10% | 10-30% | > 30% | falsepositive / 总事件 |
| **miss 数量** | 0 | 1-2 | ≥ 3 | **最关键的指标**，每个 miss 都要分析 |

### 5.2 重点观察的几个问题

1. **`miss` 出现了吗？**
   - 出现 = 这个机制有盲区，要具体分析漏在哪
   - **`miss` 为 0 且事件数也很少 = 机制没被真正使用**，不能算有效

2. **`verify-gate` 的 pre-commit 有没有被 `--no-verify` 绕过？**
   - 若有，记 `skip` 并写明原因
   - 绕过超过 3 次 → 说明规则太严或太慢，要调整

3. **`falsepositive` 有没有累积？**
   - 误报会让机制失去权威性
   - 超过 30% 必须重构检查项（参考 verify-gate 的文档章节引用：误报 50% 已降级）

4. **指标有没有变好？**
   - 单测数、行覆盖是否在涨
   - **但注意**：涨不一定是机制的功劳，也可能是正常开发

### 5.3 判定表（复查时填）

| 判定 | 条件 | 处置 |
|---|---|---|
| **有效，保留** | 拦截率 ≥ 80%，误报 ≤ 10%，有 ≥ 3 个真实 intercept | 维持 |
| **有效但太重** | 拦截率高但明显拖慢提交 | 精简检查项（如把 jacoco 移出 pre-commit） |
| **无效** | 观察期内 0 个 intercept 且代码有变更 | **删掉或降级**，占位不干活就是负担 |
| **误报过多** | 误报率 > 30% | 重构检查项，参照文档章节引用的降级先例 |
| **有盲区** | 出现 miss | **优先修这个**，比加新机制重要 |

---

## 六、已知的薄弱点（现在就能预见）

| # | 薄弱点 | 观察时注意 |
|---|---|---|
| W1 | **`miss` 很难被记录**——没人会主动承认"我没验证就提交了" | 只能靠事后发现（如 CI 挂了、review 时发现）。**必要时主动抽查：随机挑最近几个 commit，回放验证** |
| W2 | **pre-commit 只跑 `-Quick`**，不含 gradle 单测 | 代码改坏可能通过提交。靠 CI 或手动补 |
| W3 | **事件记录依赖自觉** | 不记 = 没数据。考虑在 DEV_LOG 流程里加一步 |
| W4 | **指标上涨不能归因于机制** | 别自我安慰，看具体拦截案例更实在 |
| W5 | **bench-* 系列只用于评测模型，日常开发不会跑** | 它们的 intercept 数不会自然增长 |

> W5 特别重要：`bench-*` 是**评测工具**，不是开发流程门禁。
> 它们的价值在「换模型时用一次」，不追求高频触发。
> 真正每天触发的是 `verify-gate`。

---

## 七、复查时怎么做

```
1. ./scripts/verify-tracking.ps1 -Snapshot      # 打新快照
2. ./scripts/verify-tracking.ps1 -Report        # 看累计统计
3. 打开 scripts/verify-tracking/events.md        # 逐条看最近事件
4. 填 #五.3 判定表
5. 按判定处置：
   - 有效的维持
   - 无效的删（按 DeepSeek-工作守则 #6.3.1 留档）
   - 有盲区的修
6. 把结论写进本文档的「复查记录」
```

### 7.1 定时提醒（已配置）

**2026-12-08 22:00 会自动弹窗提醒**，不依赖 DSH 会话是否打开。

| 项 | 值 |
|---|---|
| 计划任务名 | `Calm-验证机制复查` |
| 触发时间 | 2026-12-08 22:00（一次性） |
| 执行脚本 | `scripts/remind-verify-review.ps1` |
| 日志 | `build/reminders/verify-review.log` |

**管理命令**：

```powershell
# 查看任务
Get-ScheduledTask -TaskName 'Calm-验证机制复查'

# 立即测试（不等 12-08）
Start-ScheduledTask -TaskName 'Calm-验证机制复查'

# 改时间
powershell -File scripts\install-review-reminder.ps1 -Time '2026-12-10 22:00'

# 删除
powershell -File scripts\install-review-reminder.ps1 -Remove
```

**弹窗内容**（已实测）：
```
Calm 验证机制复查（12-08 到期）

2026-12-06 建立的 5 个验证机制，今天该评估效果了。

【当前数据】        ← 自动采集，非静态文本
  · 单测 105 个（失败 0）
  · 行覆盖 4.9%
  · 拦截 6 / 漏掉 0 / 误报 1

【要做的 4 件事】   ← 跑 Report / 读 events / 对照判定表 / 填表提交
【重点检查】        ← miss 不为 0 不等于没盲区等三条
【操作】            ← 直接给出 cd 命令和文档路径

[本次不再提醒] [打开追踪文档] [知道了（稍后处理）]
```

> **为什么用 Windows 计划任务而不是 DSH 的 schedule_create**：
> `schedule_create` 只在 DSH 会话里排队，DSH 没开就看不到；
> Windows 计划任务与 DSH 无关，开机就会执行。

> **为什么用 MessageBox 而不是 Toast**：
> Toast 几秒就消失，两天后回来很容易错过；这个弹窗会一直等到点击。

---

## 八、复查记录

| 日期 | 观察期事件数 | 拦截率 | 误报率 | miss | 判定 | 处置 |
|---|---|---|---|---|---|---|
| 2026-12-06 | 8（基线） | 100% | 12.5% | 0 | **基线，不做判定** | 待观察 |

---

## 附：机制之间的关系

```
                    ┌─ verify-gate ──── 防「验证跑在修改前」（时序）
                    │
「验证过」的四个漏洞 ┼─ bench-verify-tests ─ 防「根本没跑」
                    │
                    ├─ bench-redgreen ──── 防「跑了但没测东西」
                    │
                    ├─ bench-coverage ──── 防「测了但太少」
                    │
                    └─ jacoco-report ───── 防「代码没被执行」

每个漏洞对应一个机制。**任何一层缺失，结论都不可信。**
```
