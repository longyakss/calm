# AI 操作防错规范（OPERATING_RULES.md）

> **适用对象**：任何在本仓库工作的 AI 会话（dsh / ZCode / 其它）。
> **触发原因**：2026-12-02 单轮会话中连续出现多次「读错文件位置 / 路径推断错误 / 文件被并行修改」问题，浪费大量时间。
> **核心原则**：**先验证，再操作；不凭记忆，不靠假设。**

---

## 零、开工时段限制（成本控制，最高优先级）

> **本地时间 14:00 之后触发的会话，不要开工。**

### 规则
- **触发时间 ≥ 14:00** → **立刻停止**，只回一句话说明，不做任何工具调用、不读文件、不改代码
- 回复示例：「现在是 XX:XX，已过下午两点开工时段。为避免高峰期成本，我先不动手。需要开工请明早或明天再说。」
- **例外**：用户**明确说**「现在就要做」「不管成本」时，才可开工
- 次日 14:00 前触发则正常开工

### 检查方式
开工前（第一次工具调用前）先确认：
```powershell
(Get-Date).ToString('yyyy-MM-dd HH:mm')
```
若小时数 ≥ 14，按上面规则停止。

### 原因
下午/晚间为高峰期，模型调用成本更高；批量开发任务放在上午更经济。

---

## 一、路径铁律（最高频错误源）

### 1.1 每次 shell 调用都是新进程
`pwsh` 工具**每次调用都是全新进程**，工作目录不保留。因此：

- ❌ 禁止依赖「上一条命令的 cwd」
- ✅ 每条路径用绝对路径，或显式传 `workdir`
- ✅ 脚本内用 `$PSScriptRoot` / `$MyInvocation.MyCommand.Path` 推导，**不用相对路径**

### 1.2 操作前必须确认存在
任何 `Copy` / `Move` / `Remove` / `Read` 之前：

```powershell
if (-not (Test-Path $path)) { throw "路径不存在: $path" }
```

**这个检查不算啰嗦，比事后排查省 10 倍时间。**

### 1.3 不确定就先列目录
想操作「某个目录下的某类文件」时，**先 `Get-ChildItem` 看实际内容**，再写具体路径。

真实教训：以为模型文件是 `DeepSeek-xxx.gguf`，实际是 `sha256-xxxx-partial`，
凭记忆写路径 → 报「文件不存在」→ 误以为下载失败 → 又重新下载一遍（浪费 8GB 流量）。

---

## 二、文件被并行修改（多会话冲突）

### 2.1 现状
本仓库可能同时有多个 AI 会话在改（dsh / ZCode / ICode 等）。
表现：`edit` 报 "file changed since it was read"。

### 2.2 规则
- **动手前先 `git status --short` 和 `git log --oneline -3`**，看有无他人改动
- 发现未提交改动 → 先判断是不是自己的 → 不是就先问用户
- `edit` 失败报「file changed」→ **必须重读文件**（不能跳过），再改
- 提交前 `git status` 确认只包含自己改的文件

### 2.3 提交礼仪
- 只 `git add` 自己改的文件，**不要 `git add -A`**
- commit message 写清范围，方便区分是谁的改动

---

## 三、编码问题

### 3.1 PowerShell 脚本必须带 UTF-8 BOM
Windows PowerShell 5 默认按 GBK 读无 BOM 文件，中文会乱码报语法错。

```powershell
$text = [System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)
[System.IO.File]::WriteAllText($path, $text, (New-Object System.Text.UTF8Encoding($true)))
```

**症状**：语法检查报奇怪的「意外的标记」，但代码看起来没问题 → 九成是编码问题。

### 3.2 读文件显式指定编码
`Get-Content` 在中文 Windows 上默认可能按 GBK 解 UTF-8：
```powershell
[System.IO.File]::ReadAllText($path, [System.Text.Encoding]::UTF8)   # 推荐
Get-Content $path -Raw -Encoding UTF8                                 # 也可以
```

### 3.3 here-string 陷阱
PowerShell 的 `@'...'@`（单引号）**不能包含单引号**，`@"..."@`（双引号）会**展开 `$变量` 和 `{大括号}`**。
Kotlin/JS 代码里有大量 `$`、`{}`、`'` → **必然出错**。

**解法**：代码片段**落成独立文件**，脚本只负责读文件，不内嵌代码。

---

## 四、进程与文件占用

- 大文件被进程占用时 `Get-FileHash` / `Remove-Item` 会失败
- 操作前确认进程状态：`Get-Process <name> | Stop-Process -Force`
- Ollama / aria2 这类下载进程会**改写文件名**（`-partial`、`.aria2`），
  检查时用 `Get-ChildItem | Where-Object { $_.Name -match 'xxx' }` 模糊匹配

---

## 五、网络与下载

- 本机弱网，**大文件一律 aria2**（见 `AGENTS.md`）
- 下载完**必须校验大小和哈希**，不能只看 aria2 报 OK
- 来源不稳定时换镜像（GitHub 慢→用镜像；HF 不通→`hf-mirror.com`）

---

## 六、自检清单（每次动手前过一遍）

- [ ] 路径是绝对的？或显式传了 `workdir`？
- [ ] 目标路径 `Test-Path` 确认过？
- [ ] 要改的文件，`git status` 看过没有他人改动？
- [ ] 脚本带 UTF-8 BOM 了？
- [ ] 代码片段是从独立文件读的，不是 here-string 内嵌？
- [ ] 大文件操作前停掉了占用进程？

---

## 七、出错了怎么办

1. **立刻停下**，不要在错误基础上继续叠加
2. 用 `Get-ChildItem` / `Test-Path` 确认**实际状态**
3. 向用户说明「我判断错了什么、真实情况是什么」
4. 把新教训补进本文档

> 宁可多花一次调用确认，也不要连续出错浪费十分钟。
