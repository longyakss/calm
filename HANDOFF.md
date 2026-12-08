# 会话交接

> 2026-12-08 重建（上一版 2026-12-07 23:58 已过期）。
> **先读这一节，再读别的。**

---

## 一、当前状态快照（2026-12-08 会话结束时）

> **完整报告**：`docs/audit/Calm-设备回归与架构复审报告-2026-12-08.md`（结论、逐项数据、没验到的、架构复审、提交清单）。
> 本文件只留「下次接手要知道什么」。

| 项 | 值 |
|---|---|
| 仓库 | `C:\Users\LY\Documents\Zcode\4. Calm\calm`（单模块 `:app`） |
| HEAD | 最新一条是文档提交（报告 + ARCHITECTURE/CODE_MAP 同步 + 本交接）；最后一个代码提交 `41f4dfa` |
| 远端 | `origin/main` 停在 `6b8045b`，**本地领先 26 个提交，未推送** |
| calm-scripts | `d3505a5`（新增 `config.json`），**领先远端 1 个提交，未推送** |
| 工作区 | 两个仓库都干净 |
| 单测 | **161 例全绿**（18 个测试类） |
| 构建 | `assembleDebug` 成功；`scripts/verify-gate.ps1 -All` 通过 |
| MuMu | 实例 1「MuMu安卓设备-1」装 Calm（当前 debug 包 = 最后一个代码提交）；实例 0「雷索纳斯」是游戏实例**没装** |

### 本次会话的代码提交

| 提交 | 内容 |
|---|---|
| `2d879a2` | 文件管理：覆盖粘贴会删掉唯一一份文件 + 搜索空结果误报未授权 |
| `247ada2` | 阅读器/书架：改名后进度续上 + 列表订阅不再每次重组重启（全项目 16 处） |
| `6b9943a` | 网页翻译：译文错位 / 恢复原文不可用 / 失败提示不可见 |
| `41f4dfa` | 文件管理：清除搜索词后列表回到顶部 + DEV_LOG 记录架构现状度量 |

> **推送前必跑** `scripts/verify-gate.ps1 -All`；推送后必须 `gh run list --limit 1` 查 CI。
> calm 与 calm-scripts 两个仓库要一起推：`config.json` 上线后 #2 远程配置才真正生效。

---

## 二、本会话做了什么（设备回归为主）

定版清单里「只过了编译 + 单测、未上设备」的条目逐个上 MuMu 实测，**每一项都查出了单测查不到的问题**：

| 条目 | 设备回归结论 | 修了什么 |
|---|---|---|
| **#13 文件管理** | 回收站删除/还原 ✓、深度搜索 ✓、同名冲突弹窗 ✓ | 覆盖粘贴「先删目标再复制」会丢文件（同目录覆盖直接删掉唯一一份）；搜索无结果被误报成「未授权」；清除搜索词后列表停在中段 |
| **#14 阅读器** | 全文搜索 ✓、改名后书签 ✓ | 改名后**章节进度必丢**（打开流程绕开了指纹）；书架删除条目后界面约 1/3 概率不刷新（Compose 订阅问题，全项目 16 处） |
| **#11 网页翻译** | 语言包下载 ✓ | 功能自 `0f8625c` 起是坏的：**译文整体错位**到页面工具栏；合并分批的分隔符在真实模型上不成立；「恢复原文」永远禁用；部分失败提示没人看得到 |
| **#2 远程配置** | 缓存 → 冷启动生效 ✓ | **线上从来没有 `config.json`**（三个地址全 404），通道一直空转；已在 calm-scripts 补上 |
| **#15 下载器** | B 站 ✓ 端到端；YouTube ✓ 端到端（含音视频合并） | 无代码改动；两个小问题见下 |
| **架构复审** | 20MB txt 冷启动点开 ≤2 秒；1500 文件目录 ≤2 秒 | 不建议按 v2 原文重写；真正风险是测试空白与 `MainActivity` 状态集中 |

---

## 三、剩余任务

### 3.1 需要你决定 / 动手

| 优先级 | 事项 | 说明 |
|---|---|---|
| **高** | **推送两个仓库** | calm 26 个提交 + calm-scripts 1 个提交。推完 `config.json` 才上线 |
| **高** | **#2 远程拉取实测** | push 后冷启动两次：第一次应生成 `files/datastore/calm_remote_config.preferences_pb`；改线上 `config.json` 再冷启动应生效 |
| **高** | **《统一架构方案 v2》怎么处置** | 复审已做完（见完整报告第四节）：三个决策点的前提已不成立，不建议按原文重写；方案文档**未改动**，等用户定归档 / 保留 / 开工。复审给出的后续建议顺序：① 给 downloader 与 media 补单测（这两块 6000 行目前单测为 0）② 把 `MainActivity` 的 19 个开关收成一个状态对象 ③ 加 ktlint ④ 解 5 对循环依赖（可选）。这三步都不依赖方案怎么处置 |
| 中 | **#15 脚本市场分发** | `assets/js/youtube-resolver.user.js` / `bilibili-resolver.user.js` 要不要进 `calm-scripts` 的 `scripts.json`？进了就会出现在公开站点首页的脚本列表里（对外可见），**这个要你拿主意**，我没动 |
| 中 | **#9 RemoteAction 真机验证** | 播放/暂停/快退/快进三颗按钮在 MuMu 未渲染，**必须真机确认** |
| 中 | **#8 软解 FFmpeg（LGPL 自建）** | 3~4 周，唯一未启动的大项。建议单独立项、有真机后再开 |

### 3.2 没测 / 没验到的（如实列出）

- **#13 粘贴同名「移动」分支**：单测覆盖，设备上没点过
- **#13 / #14 大数据量性能**：大目录深度搜索不卡、大 TXT 全书搜索可中断——模拟器没有对应数据量
- **#11 部分失败提示**：代码路径已改（Toast），没构造出真实失败场景
- **#11 日/韩/法/德等非英语源**：只测了英→中
- **#9 画中画**：本次没测（模拟器与真机有差异，见上一版记录）
- **#10 密码库**：本次没测

### 3.3 已知问题（不阻塞）

- **下载落盘目录不统一**：B 站进 `Download/视频/`，YouTube 进 `Download/Videos/`
- **YouTube 文件名截断**：`…(Official Video) (4K Remaster)` 被截成 `…(O_144p.mp4`
- **`WebDebugBridge` receiver 泄漏**：Activity 重建时报 `IntentReceiverLeaked`（仅 debug 构建，`WebDebugBridge.kt:44` 注册后未注销）
- **网页翻译会翻到页面 UI 文字**：如维基的「Article / Talk」页签（它们不在 `nav/header` 里），可接受
- **B 站移动版强制跳 App**：Calm 会弹确认，点取消后在当前 URL 开「资源嗅探」即可下载
- `docs/planning/Calm-统一架构方案-v2.md` 仍「待评审」，已两周无进展

---

## 四、环境状态

| 项 | 状态 |
|---|---|
| MuMu 实例 1 adb 端口 | 当前 **16416**（会变）。**每次先 `MuMuManager.exe info -v 1` 看 `adb_port`**；实例被关停过就用 `control -v 1 launch` 拉起 |
| MuMuManager | `C:\Game\mumu\MuMuPlayer\nx_main\MuMuManager.exe`（`info` / `control -v 1 restart`） |
| 设备上的代理 | 已清除（`http_proxy :0`、reverse 已删）。测外网时要重新挂：`adb reverse tcp:7897 tcp:7897` + `settings put global http_proxy 127.0.0.1:7897` |
| ML Kit 语言包 | 英→中模型已下载到实例 1，以后翻译不用再等 |
| 设备上留下的测试数据 | 下载中心「已完成」里多两条（B 站 MV 49.6 MB、YouTube 144p 5.2 MB），对应文件在 `Download/视频/`、`Download/Videos/`；另有空目录 `Download/perf_test`（系统占用删不掉，无害） |
| ollama / 真机 dc513474 | 本次未用 |

---

## 五、本会话新增的坑（务必记住）

### 环境
1. **不要对 MuMu 用 `adb reboot`**：Guest 起来了，但宿主输入桥不恢复。重启用 `MuMuManager.exe control -v <idx> restart`。
2. **`adb devices` 里的旧端口是僵尸连接**：命令有回，但注入触摸会让 MainActivity 反复 relaunch、界面退回主页。先核对端口。
3. 手搓 adb 每条命令都要 `export MSYS_NO_PATHCONV=1`；`grep "/40"` 这种以 `/` 开头的模式也会被 MSYS 改写。
4. Git Bash 下 `grep` 的输出含中文时走管道会乱码/报错，过滤用 python。

### 定位方法
5. **「数据变了界面没变」先看存储再看界面**：`run-as com.example.calm cat files/datastore/xxx.preferences_pb`。本次书架「删除不生效」其实是界面没刷新。
6. **给流加调试运算符要放在 `remember` 里面**，链在外面等于又造出新 Flow，验证结果是假的。
7. **`uiautomator dump` 的 `enabled` 对 Material 按钮不可靠**（禁用也报 true），看截图灰显。
8. **轮询条件别用会出现在页面正文里的词**（用「正在」判断翻译结束，匹配到了译文内容）。
9. **改采集端必须同步看注入端**：凡是「A 处收集、B 处按顺序消费」，顺序就是隐式契约；让收集端给节点打标记，消费端按标记找。
10. **`python -I` 会忽略 `PYTHONIOENCODING`**，脚本里要 `sys.stdout.reconfigure(encoding='utf-8')`。
11. **用 Python 脚本往 Kotlin/JS 里写 `\n` 转义会被吃掉**（记忆里已有，又踩一次）：用 Edit 工具。

---

## 六、文档索引

| 文档 | 用途 |
|---|---|
| `AGENTS.md` | 项目规则总纲 |
| `ARCHITECTURE.md` | 架构与已知问题 |
| `CODE_MAP.md` | 功能 → 文件定位 |
| `DEV_LOG.md` | 开发日志（最新在顶部，本会话 4 条记录很全） |
| `docs/planning/Calm-后续规划-2026-12-06.md` | 当前有效的任务规划（章节十五是定版清单） |
| `docs/rules/DeepSeek-工作守则.md` | DeepSeek 专册 |
| `docs/rules/AI-协作防错守则.md` | 通用认知层防错 |
| `OPERATING_RULES.md` | 操作层：路径/编码/并行冲突 |
| `../calm-scripts/README.md` | 脚本分发站 + `config.json` 字段说明（本会话新增） |
| `docs/audit/Calm-设备回归与架构复审报告-2026-12-08.md` | **本会话完整报告**（结论、逐项数据、没验到的、架构复审、提交清单） |

---

*交接时间：2026-12-08（会话结束）*
