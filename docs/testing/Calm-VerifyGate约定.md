# Verify Gate：把「验证」从纪律变成门

> 脚本：`scripts/verify-gate.ps1`　钩子：`.githooks/pre-commit`
> 解决：E-013（验证过，但跑在最后一次修改之前）
> 理论基础见 #四

---

## 一、要解决的问题

E-013 的现象：批量替换后跑检查，报「0 残留，干净」；但紧接着我又编辑了一个文件，
在里面引入了同样的符号。最终扫描才发现残留。

**每一步单独看都没错**：检查确实做了、确实报了干净。问题是它对应的不是最终状态。

> 「验证过」这三个字是真的，**结论却是假的**。

---

## 二、这个问题的正式名称（搜索结果）

| 领域 | 名称 | 说明 |
|---|---|---|
| 系统安全 | **TOCTOU**（Time-of-Check to Time-of-Use），[CWE-367](https://safeguard.sh/resources/blog/cwe-367-toctou-race-condition) | 检查与使用之间资源被改动，使检查结论失效 |
| 分布式系统 | 陈旧读 / 失效（stale read, invalidation） | 读到的状态已过期 |
| 供应链安全 | provenance / attestation（SLSA） | 验证必须绑定**具体产物**，不是「那个目录」 |
| LLM Agent | **progress mirage**（进度幻觉） | 见下 |

我们是 TOCTOU 的**单线程版本**——不是并发问题，是**时序**问题。

### 最贴近的实证研究

[When Do Agent Loops Mistake Stagnation for Progress?](https://zenodo.org/records/21594736)（Zenodo 2026-07）：

> Agent 在 **54 个循环里全部声称自己「改进了」**，但 **56% 的循环实测增量为零或负**。
> 自我报告是「无信息信号」，信任它的自评门退化成**全通过**。

> 最强 judge 仍接受 44% 实际退化的循环、拒绝 38% 真实改进——
> **但换成「成功信号能从产物本身验证」的任务时，同一个 judge 的幻觉降到 0。**

**最后一句是关键**：判据必须来自**产物**，不能来自**关于产物的描述**。

---

## 三、解法：内容指纹绑定

核心一句话：

> 验证结论不能挂在「文件」上，必须挂在「**这个哈希**」上。

### 工作方式

```
1. 记录当前工作区指纹
2. 跑全部检查
3. 再算一次指纹
4. 不一致 → 说明检查期间被改过 → 结果作废，拒绝通过
```

### 用法

**方式 A：一把梭**（检查跑得快时）

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-gate.ps1 -All
```

**方式 B：分两段**（gradle 这种要跑几分钟的）

```powershell
$h = powershell -NoProfile -File scripts\verify-gate.ps1 -Baseline -Quiet
./gradlew :app:testDebugUnitTest
powershell -NoProfile -File scripts\verify-gate.ps1 -ExpectHash -Hash $h
# 期间若动过文件，这里会失败并提示"结果作废"
```

**方式 C：自动**（推荐）——已挂进 pre-commit：

```powershell
git config core.hooksPath .githooks     # 一次性
# 之后每次 git commit 都会自动跑 -Quick
```

---

## 四、检查项说明

| 检查 | 内容 | 阻塞 |
|---|---|---|
| 禁用符号扫描 | 全仓库搜 U+00A7 | ✅ 阻塞 |
| 文档章节引用 | `#X` 是否指向存在章节 | ⚠️ **仅提示** |
| PS 脚本 BOM | 含中文的 `.ps1` 必须有 BOM | ✅ 阻塞 |
| 敏感文件 | 暂存区无 keystore / local.properties | ✅ 阻塞 |
| 临时文件残留 | 无 `_modelgen` / `_p0verify` | ✅ 阻塞 |
| 指纹一致性 | 检查期间工作区未变 | ✅ 阻塞 |
| **Android Lint** | `lintDebug`（仅 `-All`，约 2 分钟） | ✅ 阻塞 |

### 为什么加 Android Lint（2026-12-06）

推送到 GitHub 后发现 **CI 连续失败**，查证是 `lintDebug` 报
`CalmDownloadWorker.kt:783 MissingPermission`。而这个问题 **12-05 就已经存在**，
两次 CI 都以同样原因失败，只是当时没人查。

**根因是本地和 CI 的验收标准不一致**：
- 本地规矩：「单测全绿才 commit」
- CI 实际跑的：`testDebugUnitTest` **和** `lintDebug` 两步

所以「单测全绿」推上去照样挂，只能等 CI 跑完 4 分钟才发现。

**为什么只放 `-All`**：lint 冷启动约 2 分钟，放 pre-commit（`-Quick`）会让
每次提交都变慢，最终结果是大家开始习惯性 `--no-verify`，门就废了。

**用法**：

```powershell
# 提交前（pre-commit 自动跑，3 秒）
verify-gate.ps1 -Quick

# 推送前（手动，含单测 + lint）
verify-gate.ps1 -All
```

> **推荐：推送前跑一次 `-All`**，这样本地和 CI 标准一致。

### 为什么「文档章节引用」只提示不阻塞

第一版做成了阻塞，实测**误报率超过 50%**：

- OPERATING_RULES.md 的 L149 引用 `#8.5.3` —— 实际是指 `../../ARCHITECTURE.md` 的章节，省略了文件名
- `../planning/Calm-一年一更架构评审.md:L128` 引用 `#8.5` —— 同上

判定「某个 `#X` 属于哪个文件」只能靠启发式（看有没有提到别的文档名），
而中文文档里跨文件引用经常省略后缀。**启发式必然误报。**

> **一个经常误报的门，人会开始习惯性忽略它——门就废了。**
> 宁可漏报，不可误报。

---

## 五、自测记录（写验证工具必须先验证工具）

这是 E-007 的教训：验证脚本自身两个误判曾导致两次错误的评分。

| 测试 | 内容 | 结果 |
|---|---|---|
| T1 | 语法可解析 | ✅ |
| T2 | `-Baseline` 能算出指纹 | ✅ 380 个文件 |
| T3 | 不改文件 → `-ExpectHash` 通过 | ✅ exit 0 |
| **T4** | **改已跟踪文件 → 必须拦住** | ✅ exit 1 |
| T5 | 还原后 → 重新通过 | ✅ exit 0 |
| **T6** | **改被 gitignore 排除的非重型文件 → 必须拦住** | ✅ exit 1 |
| T7 | 改 `build/` 下文件 → 应忽略（性能） | ✅ exit 0 |
| T8 | 端到端：pre-commit 拒绝坏提交 | ✅ 被拒 |
| T9 | 全流程 `-All -Quick` | ✅ GATE PASSED |

### 自测发现并修复的三个真问题

1. **T4 第一次失败**：探针文件放在 `build/` 下，被 gitignore 排除，指纹根本没覆盖它。
   → 补上「被忽略但非重型的文件」（排除 `build/`、`.git/`、`node_modules/` 等）

2. **含中文路径报 `Illegal characters in path`**：`git ls-files` 会把中文路径输出成
   `"\344\270\255..."` 的转义形式。
   → 必须加 `-c core.quotepath=false`

3. **heavy 目录正则报错**：`'\build\'` 结尾单个反斜杠是非法正则。
   → 改用 `/` 归一化 + `Contains()`

---

## 六、局限（必须知道）

| # | 局限 | 影响 |
|---|---|---|
| L1 | **只防「检查后又改」，不防「改的地方没被检查覆盖」** | 若检查项本身有漏，门照样放行 |
| L2 | **`-Quick` 不含 gradle 单测** | 代码改动可能绕过单测；需要时手动 `-All` |
| L3 | **`--no-verify` 可绕过** | 故意绕过时要在报告中说明原因 |
| L4 | **指纹计算要读全仓库文件** | 380 个文件约 1-2 秒；文件数上万会变慢 |
| L5 | **不解决「验证器本身错了」** | 若检查逻辑写错，门会坚定地放行错误内容。只能靠自测（#五） |

> **L5 是最重要的**：本门能防 E-013 那类「时序错误」，
> 但**不能防**「检查项本身写错」。后者只能靠**对验证工具本身做自测**。

---

## 七、与已有规则的关系

| 规则 | 关系 |
|---|---|
| `DeepSeek-工作守则` R-13 | R-13 是**人的纪律**（"验证必须是最后一次修改之后"），本门是它的**机器实现** |
| `DeepSeek-工作守则` R-07 | R-07 要求「验证工具先用已知答案自测」，本门的 #五 就是执行它 |
| `OPERATING_RULES` #3.1 | BOM 检查项就是这条的自动化 |
| `OPERATING_RULES` #3.4 | 禁用符号扫描就是这条的自动化 |

> **凡是能自动化的规则，都应该自动化**——人的纪律会失效，这正是 E-013 的教训。
