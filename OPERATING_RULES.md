# AI 操作防错规范（OPERATING_RULES.md）

> **适用对象**：任何在本仓库工作的 AI 会话（dsh / ZCode / 其它）。
> **触发原因**：2026-12-02 单轮会话中连续出现多次「读错文件位置 / 路径推断错误 / 文件被并行修改」问题，浪费大量时间。
> **核心原则**：**先验证，再操作；不凭记忆，不靠假设。**

---

## 零、DeepSeek 价格时段与开工纪律（成本控制，最高优先级）

### 0.1 官方时段规则

| 时段 | 北京时间 | 价格 |
|---|---|---|
| **高峰** | 周一至周五 **9:00–12:00** 与 **14:00–18:00**（不含中国法定节假日） | 全额 |
| **空闲** | 其余全部时段（含 **12:00–14:00**、**18:00–次日 9:00**、周末、法定节假日全天） | **半价** |

判定要点：
- **12:00–14:00 是空闲时段（半价）**，可以开工
- 工作日 9:00–12:00、14:00–18:00 才是高峰期，**最贵**
- 周末与法定节假日全天半价

### 0.2 会话开工纪律

**① 高峰期提问时，先提醒**
- 用户若在**高峰时段**（工作日 9–12 / 14–18）提问或下令 → **先提醒一句**：
  「现在是高峰时段（XX:XX），价格是全额。要现在做，还是等空闲时段（半价）再做？」
- 提醒**只占一句话**，不要长篇大论；用户说「现在做」就照做，不再重复提醒

**② 长任务跨入高峰期时，暂停**
- 任务若预计/实际会**跨过高峰边界**（如 08:5x 开工、或 13:5x 开工），
  到达边界时刻（09:00 / 14:00）**主动暂停**，说明原因并给出续接点
- 示例：「已到 14:00 高峰边界，任务暂停。已完成 X（未提交/已提交），**下次从 Y 继续**。」
- 暂停时**必须留下明确的续接信息**（改了哪些文件、下一步做什么），便于低峰续跑
- 用户可在暂停点明确说「继续跑」强制跨越（成本自担）

**③ 开工前主动判断时段**
```powershell
$now = Get-Date
$isWeekday = $now.DayOfWeek -notin @('Saturday','Sunday')
$h = $now.Hour
$isPeak = $isWeekday -and (($h -ge 9 -and $h -lt 12) -or ($h -ge 14 -and $h -lt 18))
```
- `isPeak = true` → 按 0.2① 提醒
- 法定节假日需人工确认（脚本无法判断），用户告知节假日时按空闲处理

### 0.3 与旧规则的协调

旧版「14:00 后不开工」是粗略近似，**现已由上面的精确时段表取代**：
- 12:00–14:00 空闲 → **可以开工**（旧规则误判为停工）
- 18:00–次日 9:00 空闲 → **可以开工区**
- 只有工作日 9–12 / 14–18 需要提醒或暂停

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

## 四·五、真机 UI 自动化（adb 点按）

### 4.5.1 坐标必须来自真实分辨率，不能目测截图

截图在聊天里显示时会缩放，`read_image` 返回的预览尺寸**不等于**设备实际像素。
按预览比例换算坐标会连续点错位置（2026-12-05 复测多选时错了七八次，
误进「音频」分类、误触对话框、误入 `.bd` 私有目录）。

**正确做法**（任选其一）：

```powershell
adb -s <serial> shell wm size          # 先拿真实分辨率，如 1200x2670
adb -s <serial> shell uiautomator dump /sdcard/ui.xml   # 拿精确 bounds
```

`uiautomator dump` 的 `bounds="[x1,y1][x2,y2]"` 是可靠来源，中心点 `((x1+x2)/2, (y1+y2)/2)`。

### 4.5.2 长按必须用「同点 + 长时长」的 swipe

`input tap` **不会**触发 Compose 的 `combinedClickable(onLongClick=...)`。正确写法：

```powershell
adb -s <serial> shell input swipe 480 700 481 701 1200   # 起止同点，1200ms
```

`input motionevent DOWN/UP` 中间加 sleep 在部分 ROM 上不可靠，优先用 swipe。

### 4.5.3 屏幕上的临时文件会污染 App 自己的扫描

验证「分类页删除」这类功能时，**不要把备份放在被扫描的范围内**。
2026-12-05 把备份放在 `/sdcard/Calm/_p0bak`，结果被分类扫描计入，
计数从 137 变 139，一度误判成「刷新缺陷没修好」。

放 `/data/local/tmp/`（App 的 MediaStore/文件扫描看不到）。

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
- [ ] 真机点按坐标来自 `wm size` / `uiautomator dump`，不是目测截图？
- [ ] 屏幕临时文件放在 `/data/local/tmp/`，不在被扫描范围内？

---

## 七、出错了怎么办

1. **立刻停下**，不要在错误基础上继续叠加
2. 用 `Get-ChildItem` / `Test-Path` 确认**实际状态**
3. 向用户说明「我判断错了什么、真实情况是什么」
4. 把新教训补进本文档

> 宁可多花一次调用确认，也不要连续出错浪费十分钟。
