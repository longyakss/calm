# Calm 与 aria2 GUI 对接约定（2026-12-06 实测验证）

> 背景：用户用另一个会话做了 **aria2 GUI**（`C:\Users\LY\Tools\aria2-gui\`），要求以后 AI 调用 aria2 下载时，**GUI 必须能看到任务**。
> 本文件记录实测结论、正确调用方式、以及踩过的坑，供后续所有会话遵守。

---

## 一、结论先行

| 问题 | 答案 |
|---|---|
| GUI 能看到什么任务？ | **只要进入同一个 aria2 实例**就一定看得到，GUI 每 1.5 秒拉一次快照，最多 2 秒后显示 |
| 正确调用方式 | `POST http://127.0.0.1:6801/api/add`（**不是**直接起 `aria2c.exe`） |
| 唯一看不到的情况 | AI 自己另起 `aria2c.exe` 命令行进程 → 属另一个实例，GUI 不显示，且会和 6800 端口冲突 |
| 需要管 token 吗？ | `/api/add` **不需要**；直接打 6800 RPC 才需要 `token:aria2gui` |

---

## 二、架构事实（实测确认）

```
┌─────────────────────────────────────────────┐
│  aria2 GUI (pythonw, pid 25076)              │
│  监听 127.0.0.1:6801  ← /api/add 入口        │
└──────────────┬──────────────────────────────┘
               │ 内部转发
               ▼
┌─────────────────────────────────────────────┐
│  aria2c.exe (v1.37.0, pid 变动)              │
│  C:\Users\LY\Tools\aria2\aria2c.exe          │
│  监听 127.0.0.1:6800  ← JSON-RPC             │
│  --rpc-secret=aria2gui                       │
│  --dir=C:\Users\LY\Downloads (默认)          │
│  --split=5 --max-connection-per-server=5     │
│  --min-split-size=20M                        │
│  --save-session=C:\Users\LY\Tools\aria2-gui\aria2.session │
└─────────────────────────────────────────────┘
```

**关键点**：6800 与 6801 是**同一个 aria2 实例**的两张脸（RPC 口 / GUI 口），任务列表共享。

**⚠️ 不要碰的无关进程**：
```
C:\Game\mumu\MuMuPlayer\nx_device\12.0\shell\aria2.exe
  --rpc-listen-port=64852 --rpc-secret=00007FF62412A0981796482405
```
这是 MuMu 模拟器自带的下载器，与 Calm 的下载无关。

---

## 三、正确调用方式

### 3.1 发起下载（唯一入口）

```powershell
curl -X POST http://127.0.0.1:6801/api/add `
  -H "Content-Type: application/json" `
  -d '{"urls":"<下载链接>","dir":"D:\\下载","conn":8,"split":8,"min_split":"20M"}'
```

响应：
```json
{"gids": ["e7a8fe33ec6f2c15"], "count": 1}
```

**参数说明**：

| 参数 | 含义 | 可省略 |
|---|---|---|
| `urls` | 下载链接（必填） | ❌ |
| `dir` | 保存目录 | ✅ 省略则用 GUI 设置页默认值 |
| `out` | 文件名 | ✅ |
| `conn` | 连接到同一服务器的最大连接数 | ✅ |
| `split` | 分片数 | ✅ |
| `min_split` | 最小分片大小 | ✅ |

### 3.2 查任务状态（只读）

**推荐用 Python**（PowerShell 的 `ConvertTo-Json` 处理数组参数有坑，见 §五）：

```python
import json, urllib.request as u

def rpc(method, params=None):
    payload = {"jsonrpc":"2.0","id":"q","method":method,
               "params":["token:aria2gui"] + (params or [])}
    req = u.Request("http://127.0.0.1:6800/jsonrpc",
                    data=json.dumps(payload).encode(),
                    headers={"Content-Type":"application/json"})
    with u.urlopen(req, timeout=10) as r:
        return json.loads(r.read().decode())

# 全局统计
print(rpc("aria2.getGlobalStat"))
# 已完成/已停止的任务（常用）
print(rpc("aria2.tellStopped", [0, 20]))
# 正在下载的任务
print(rpc("aria2.tellActive"))
# 查单个任务
print(rpc("aria2.tellStatus", ["<gid>"]))
# 从列表移除已完成任务（清理）
print(rpc("aria2.removeDownloadResult", ["<gid>"]))
```

### 3.3 常用文件的默认保存位置

`C:\Users\LY\Downloads`（GUI 设置页的 `--dir`）

---

## 四、本次实测记录（2026-12-06 12:37-12:40）

| 步骤 | 操作 | 结果 |
|---|---|---|
| 1 | 检查端口 | 6801 由 pythonw(25076) 监听；6800 由 aria2c(22612) 监听 ✅ |
| 2 | `POST /api/add` 用不存在的 URL 探测 | HTTP 200，返回 `{"gids":["bc1771a6a205bd1d"],"count":1}` ✅ |
| 3 | `POST /api/add` 用真实小文件 | HTTP 200，返回 gid `e7a8fe33ec6f2c15` ✅ |
| 4 | 等待 3 秒后查 RPC | 文件已落盘（README.rst, 22434 字节）✅ |
| 5 | `aria2.tellStopped` 查任务 | `gid=e7a8fe33ec6f2c15 status=complete path=...\README.rst` ✅ **GUI 可见** |
| 6 | 查另一条探测任务 | `gid=bc1771a6a205bd1d status=error err=Network problem...`（预期，URL 不存在）✅ |
| 7 | 清理 | `removeDownloadResult` 两条均返回 OK；临时文件已删 ✅ |

**结论：端到端打通，GUI 能读到 AI 发起的任务。**

---

## 五、踩坑记录

| # | 坑 | 现象 | 解决 |
|---|---|---|---|
| 1 | **PowerShell `Invoke-WebRequest` 传 JSON 数组参数失败** | `aria2.tellStopped` 恒返回空，但 `getVersion` 正常 | `ConvertTo-Json` 对 `@('token:x', 0, 20)` 会因 PowerShell 数组展开产生畸形 JSON。**改用 Python 的 `json.dumps`** |
| 2 | 中文响应乱码 | `Invoke-WebRequest` 读响应时按 latin-1 解码，得到一串数字 | 传字节时用 `[Text.Encoding]::UTF8.GetBytes()`，读时用 Python 或显式指定编码 |
| 3 | 端口归属易混 | 有 3 个 aria 相关进程 | 认准：**6800=aria2c（RPC）、6801=pythonw（GUI）、64852=MuMu（无关）** |
| 4 | 不存在的 URL 会在列表留 error 记录 | 探测时留下的 | 用 `aria2.removeDownloadResult` 清理 |

---

## 六、对 AI 会话的硬性要求

1. **禁止** `Start-Process aria2c.exe` / `& aria2c.exe ...` 直接下载
2. **禁止** 自行拼 RPC 去 `aria2.addUri`（虽然能下，但绕过了 GUI 的入队逻辑，且易与 GUI 状态不同步）
3. **统一走** `POST http://127.0.0.1:6801/api/add`
4. 下载后如需确认，用 Python 查 `tellStopped`，**不要**用 PowerShell 拼 JSON
5. 探测/测试留下的错误任务，用 `removeDownloadResult` 清掉，不要把垃圾留在 GUI 里

---

## 七、与 Calm App 自身下载器的关系（重要区分）

| | Calm App 下载器 | aria2 GUI |
|---|---|---|
| 位置 | 手机 App 内 | PC 桌面工具 |
| 用途 | 用户在手机上用 | **AI 在开发/测试时下大文件**（模型权重、SDK、依赖包） |
| 实现 | 自研 Worker + 分段下载 | aria2c + GUI |

**两者无关**，AI 开发时下大文件走 aria2 GUI，不要与 App 内的下载器混淆。
