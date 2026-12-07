# 会话交接

> 2026-12-07 深夜重建（上一版 2026-12-06 16:00 已过期）。
> **先读这一节，再读别的。**

---

## 一、当前状态快照（2026-12-07 23:58）

| 项 | 值 |
|---|---|
| 仓库 | `C:\Users\LY\Documents\Zcode\4. Calm\calm`（单模块 `:app`） |
| HEAD | `219c70d`（DEV_LOG：MuMu 自动拉起 + PiP 验证） |
| 远端 | `origin/main` 停在 `6b8045b`，**本地领先 19 个提交，未推送** |
| 工作区 | 干净 |
| 单测 | **151 例全绿**（17 个测试类） |
| 构建 | `assembleDebug` 成功 |
| MuMu | 实例 1「MuMu安卓设备-1」装了 Calm；实例 0「雷索纳斯」是游戏实例**没装** |

### 未推送清单（19 个提交，本会话新增）

`7c066f0` 远程配置通道 → `145c596` 密码库加固 → `7620e3a` 文件管理 →
`9cae076` 回收站清理 → `6036452` 书标识指纹 → `966bd60` 全文搜索 →
`b1d3bfb` 解析器热更新 → `0f8625c` 网页翻译 → `1ce4b01`/`5be08e2`/`85ba321` 画中画 →
`79ebfef` mumu 脚本 → 各 DEV_LOG 文档提交。

> 推送前必跑 `scripts/verify-gate.ps1 -All`；推送后必须 `gh run list --limit 1` 查 CI。

---

## 二、本会话完成的事（定版清单 9 项中 7 项落地）

| 条目 | 内容 | 提交 |
|---|---|---|
| **#2** | 远程配置通道（三级回退 + DataStore 缓存 + 4 路消费方接线） | `7c066f0` |
| **#10** | 密码库零风险两件（M2 备份排除 + L1 尝试限制，未碰加密核心） | `145c596` |
| **#13** | 文件管理第 1 批（回收站 + 全盘搜索 + 冲突策略） | `7620e3a` |
| **#14** | 阅读器书标识改内容指纹（R6）+ 全文搜索（R1） | `6036452` / `966bd60` |
| **#15** | 下载器解析热更新化（App 侧：桥接 + 内置脚本，未接脚本市场清单） | `b1d3bfb` |
| **#11** | 网页翻译第一档（段落切分 + 批量合并 + 失败可见，不换引擎） | `0f8625c` |
| **#9** | 小窗系统画中画 + 网页视频悬浮播放图标（Alook 式） | `1ce4b01`/`5be08e2`/`85ba321` |

新增测试 6 个类：`RemoteConfigTest` / `MasterLockPolicyTest` / `FileSearchTest` /
`BookFingerprintTest` / `FullTextSearchTest` / `BatchTextTest`。

---

## 三、剩余任务

### 3.1 定版清单剩余（按优先级）

| 优先级 | 条目 | 说明 |
|---|---|---|
| **高** | **#8 软解 FFmpeg（LGPL 自建）** | 3~4 周，唯一未启动的大项。含 media3 1.4.1→1.7.x 升级、四组依赖升级、16KB 页对齐。**建议单独立项、有真机后再开** |
| 中 | #15 脚本市场分发 | `assets/js/youtube-resolver.user.js` / `bilibili-resolver.user.js` 尚未推到 `calm-scripts` 仓库的 `scripts.json` 清单（仓库外操作） |
| 中 | #9 RemoteAction 真机验证 | 播放/暂停/快退/快进三颗按钮在 MuMu 未渲染，**必须真机确认** |
| 中 | 全功能真机回归 | #13/#14/#15/#11/#2 都只过了编译+单测，**未上真机** |
| 低 | #1 密钥备份补两处 | 只导出到桌面一处，还差 2 份物理隔离介质（需用户手动） |
| 低 | #9 悬浮图标清理 | 切标签/关网页后图标不自动消失 |

### 3.2 真机回归清单（建议一条条过）

1. **#13 文件管理**：删除 → 回收站还原；深度搜索大目录不卡；粘贴同名弹五选
2. **#14 阅读器**：`小说.txt` 改名后进度/书签还在；大 TXT 全书搜索可中断
3. **#15 下载器**：脚本解析通道（YouTube 可能需 visitorData/cookie）
4. **#11 网页翻译**：含链接段落不再被跳过；长文全量；失败可见
5. **#9 画中画**：真机 PiP 小窗 RemoteAction 三键；点小窗展开回 App
6. **#2 远程配置**：改 `config.json` 后冷启动生效

### 3.3 已知问题（不阻塞）

- **B 站移动版强制跳 App**：站点反爬，网页里黑屏 + 引导下载 App。绕法：切桌面 UA 或走嗅探直链转统一播放器（直链路径已验证可用）
- `TASKS.md`（12-03 版）已过时，**以 `docs/planning/Calm-后续规划-2026-12-06.md` 章节十五为准**
- `docs/planning/Calm-统一架构方案-v2.md` 仍「待评审」，已两周无进展

---

## 四、环境状态

| 项 | 状态 |
|---|---|
| MuMu | 两实例：0「雷索纳斯」游戏、1「MuMu安卓设备-1」装 Calm。端口会漂移 |
| mumu 脚本 | `scripts/mumu-adb.ps1` **v3**：探测装了 Calm 的实例 → 探测不到自动拉起（记住实例索引 `scripts/.mumu-calm-instance`，已 gitignore） |
| MuMu PiP | 模拟器 PiP 与真机有差异：点小窗不展开、RemoteAction 不渲染 |
| ollama | 0.40.19；`deepseek-r1:14b` 已删（输出乱码） |
| 真机 dc513474 | 本会话未连接 |
| aria2 | 必须走 GUI 接口 `http://127.0.0.1:6801/api/add`，禁止直接调 exe |

---

## 五、本会话新增的坑（务必记住）

1. **MuMu 多实例，Calm 只在其中一个**：不要把实例 0 当默认；脚本必须按包名校验。
2. **`edit` 工具会丢 `.ps1` 的 UTF-8 BOM**：改完 PowerShell 中文乱码、语法崩；必须用 .NET `WriteAllText` + `UTF8Encoding($true)` 重写。
3. **Kotlin `when` 分支不能写 `if(...); expr`**：要块体 `{ }`（编译报 `Expecting an element`）。
4. **`HttpBridge.postJson` 表达式体里不能 `return`**：改块体。
5. **`remember { mutableStateOf(PiPState.inPip) }` 是错误快照**：Compose state 直接读才会订阅重组。
6. **`$ErrorActionPreference='Stop'` 会把 adb 的 stderr 当致命错误**：探测脚本用 `Continue` + `2>$null`。
7. **截图坐标不可靠**：WebView 内容 uiautomator 拿不到，只能用坐标点；adb `screencap` 用 `shell screencap -p /sdcard/x.png` + `pull`（PowerShell `>` 重定向会损坏 PNG）。

---

## 六、文档索引

| 文档 | 用途 |
|---|---|
| `AGENTS.md` | 项目规则总纲 |
| `ARCHITECTURE.md` | 架构与已知问题 |
| `CODE_MAP.md` | 功能 → 文件定位 |
| `DEV_LOG.md` | 开发日志（最新在顶部，本会话记录很全） |
| `docs/planning/Calm-后续规划-2026-12-06.md` | **当前有效的任务规划（章节十五是定版清单）** |
| `docs/rules/DeepSeek-工作守则.md` | DeepSeek 专册（错误日志 + 复盘） |
| `docs/rules/AI-协作防错守则.md` | 通用认知层防错 |
| `OPERATING_RULES.md` | 操作层：路径/编码/并行冲突 |

---

*交接时间：2026-12-07 23:58*
