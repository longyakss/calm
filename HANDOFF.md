# 会话交接（2026-12-05 晚）

> 上一会话上下文已满，新会话从这里接。**先读这一节，再读别的。**

---

## 一、当前状态快照

| 项 | 值 |
|---|---|
| 仓库 | `C:\Users\LY\Documents\Zcode\4. Calm\calm`（单模块 `:app`） |
| HEAD | `22a61fc`，已与 `origin/main` 同步 |
| 工作区 | 干净（只有 `scripts/model-bench-results.md` 修改 + 2 个未跟踪 ps1，都是用户原有的） |
| 单测基线 | **77 个用例全绿** |
| 构建 | `assembleDebug` 成功 |

### 最近提交（本会话产出）

```
22a61fc docs(specs): 批次 2/3 执行 spec + 已生成的 12 个 JS assets
ef00486 fix(files): 修复文件管理器分类页多选完全无反应
1567c16 docs(plan): P0-P2 省钱执行方案（模型倍率 + 分批 + 免费模型分工）
4c8fd5d docs(model): 新增 MiniMax M4 分级判定 = 旗舰级
490307a docs(plan): 多选缺陷定位 + 后续计划按用户指示重排
968be3a docs: 登记缺陷「文件管理器内多选失败」
1ab3937 chore(qa): 补真机兼容的测试视频 + very-slow 限速端点
```

更早的重构批次（1/2a/2b/3/4/4a/5/6）见 `Calm-后续计划-2026-12-05.md` 的「已完成」表。

---

## 二、立即要做的事（按顺序）

### 1. P0 多选修复 —— **代码已改完，但没在设备上验证**

`ef00486` 修了「分类页多选无反应」。根因是分类聚合列表分支从没接过 `selected`。
**编译和单测过了，但当时真机和模拟器都断开，没做设备验证。**

**验证步骤**（接上设备后）：
1. 文件管理器首页 → 点「视频」分类
2. 长按任一文件 → 菜单「多选」
3. 顶部应出现「已选 1 项」+ 全选/压缩ZIP/复制/移动/删除/取消
4. 点第二个文件 → 应变「已选 2 项」且两个都有勾选图标
5. 试「删除」，确认删的是选中的那些
6. 目录浏览分支也走一遍（回归）

**如果失败**：把「哪一步、界面什么样、logcat 有无异常」记下来。

### 2. 批次 2/3 spec 已就绪，等免费模型执行

两份 spec 已推送到仓库：
- `specs/SPEC-1-store-migration.md`
- `specs/SPEC-2-js-assets-migration.md`

**执行方式**：新开一个会话，模型选 `hy4flash-free`（0.00×），发：

```
读 C:\Users\LY\Documents\Zcode\4. Calm\calm\specs\SPEC-1-store-migration.md
按里面的要求执行。完成后按文档末尾的「报告格式」输出，不要加别的内容。
```

**一次只给一份。** 两份加起来改 7 个文件 + 13 个新 assets，免费模型扛不住。

**我已为批次 3 预生成 12 个 JS 文件**在 `specs/_jsgen/`，执行者只需 `Copy-Item` 到 `app/src/main/assets/js/`，
不要自己搬转义。

---

## 三、子代理策略：配置已写，**但本会话没生效**

`C:\Users\LY\.dsh\profiles\desktop\cordis.patch.yml` 已加：

```yaml
- id: subagent-model-selection-settings
  name: "@deepseek-ai/dsh-tool-subagent/model-selection-settings"
  config:
    enabled: true
    allowedModels:
      - provider: workbuddy
        model: hy4flash-free
      - provider: workbuddy
        model: deepseek-v4.1-flash
```

**为什么本会话派不了**：查了 `dsh-tool-subagent/lib/model-selection-settings.js` 的实现，
策略在 `agent/created` 时写入会话，**不追溯已存在的会话**。

新会话应该能生效。**验证方法**：`list_subagent_models(provider="workbuddy")` 应返回多个模型；
派一个子代理并指定 `model="hy4flash-free"`，若报 `not allowed for this Session` 说明策略没生效。

**若仍不生效**：可能需要在 `Settings → Subagent` 里用 UI 勾选一次（`ui-settings-subagent` 插件已加载）。

---

## 四、软解方案的评估结论（重要，避免重复调研）

用户提供了外部方案（分三层：量准 / 一行代码 / 真做软解）。我核对后**确认了三处事实错误**，
新会话不要照那个方案执行：

| 方案的判断 | 实际情况 |
|---|---|
| 系统自带 `c2.android.hevc.decoder`（Main/MainStill 5.2，无 Main10） | ✅ **对，这是最有价值的信息** |
| `setEnableDecoderFallback(true)` 能让硬解失败后回退到软解 | ✅ **对，已从 media3 1.4.1 源码确认** |
| 有 2 个 ExoPlayer 构造点 | ❌ 实际 **3 个**（`CalmPlaybackService:67` / `FloatingVideoWindow:163` / `CalmTtsManager:379`） |
| `media3-decoder-ffmpeg` 只有音频 | ⚠️ 结论对、**依据错**：该包在 Maven 上**不存在**（官方只有 `media3-decoder` 抽象层） |
| `:library:ffmpeg` 模块可复用 FFmpeg so | ❌ **该模块不存在**，`settings.gradle.kts` 只有 `include(":app")`，全项目无 native 代码 |
| `abiFilters` 能省 8MB | ❌ 现在**没有任何 `.so`**（zip4j/junrar/commons-compress/isoparser 都是纯 Java），省 **0** |
| 跑两周统计 `ONLY_FFMPEG_SAVES` 占比 | ❌ **分母拿不到**：`logFailure` 只在 `onPlayerError` 里调，没有成功样本 |

**我建议的替代方案**（未实施）：把「跑两周统计」改成**静态判定**，
新增 `softwareSupport()` 探测 `c2.android.*`，用 `verdictFor(codec, isMain10, height)` 直接出结论，
接进 `preflightWarning`。不用等两周，且对单个片源就能判断。

**执行顺序建议**：
```
1. 第 1 层：setEnableDecoderFallback + CalmPlayerFactory（3 个点）
2. softwareSupport() + verdictFor() 静态判定
3. 真机手测一批 HEVC Main 片源，验证第 1 层是否真救回来
4. 只有第 3 步证明「Main 8bit 仍大量失败」才考虑第 2 层（libmpv 窄场景）
```

**关键前提**：第 2 层（自建软解）要「2-3 周 + 每次 media3 升级都要回归」
（`VideoDecoderOutputBuffer` 的字段是 `@UnstableApi` 且跨版本会变）。
在没有数据证明值得之前不要动。

**未开工**：用户明确说「不开工」。上面的第 1 层一行代码也**还没写**。

---

## 五、环境状态

| 项 | 状态 | 备注 |
|---|---|---|
| ollama | **运行中**，端口 11434，`qwen3-coder:30b` 可用 | 已配开机自启 `C:\AI\zibiancheng\start-ollama-calm-autostart.bat`（纯 ASCII + 端口探测幂等），已复制到启动目录 |
| ollama 模型目录 | `C:\AI\zibiancheng\qwen3-coder30b` | ⚠️ 旧的 `start-qwen3-30b.bat` 写的是 `qwen3-30b`（错误路径），别用那个 |
| 真机 dc513474 | **未连接** | 需要验证时插 USB |
| MuMu | 曾用 `emulator-5556`，当前状态未知 | `adb devices` 确认 |

### 备注的坑

- **MuMu 实例 1 的 adb 端口是 16416**（不是文档里的 16384）
- 真机连不上宿主机 LAN IP（防火墙），用 **`adb reverse tcp:8712 tcp:8712`** + 手机访问 `127.0.0.1:8712`
- **ffmpeg 默认参数生成的 mp4 是 `yuv444p`**，手机硬解普遍不支持 → 会误判为 App 缺陷。
  测试素材必须 `-profile:v baseline -pix_fmt yuv420p`（已记进 `scripts/qa-http-server.py` 注释）
- `adb shell screencap -p > file` 会把 PNG 弄坏（CRLF 污染），要 `screencap` 落盘再 `pull`
- 读设备 Room 库要用 `adb exec-out run-as ... cat` 拉**主库 + `-wal` + `-shm`** 三个文件
- **仓库源码行尾不统一**：`CalmDownloadWorker.kt` 是 CRLF，`M3u8Downloader.kt`/`FileTypes.kt` 是 LF。
  脚本按行改之前先 `git ls-files --eol`

---

## 六、任务优先级（全部未完成项）

| 优先级 | 任务 | 状态 |
|---|---|---|
| **P0** | 多选修复的**设备验证** | 代码已改（`ef00486`），待验证 |
| **P1** | 批次 2：Store 迁 `JsonListStore` | spec 已就绪，待免费模型执行 |
| **P1** | 批次 3：12 个 JS 迁 assets | spec 已就绪 + JS 已生成，待执行 |
| **P2-a** | DASH 容器（加 `media3-exoplayer-dash` + 注册工厂 + `playable` 含 mpd） | 未开始 |
| **P2-b** | 软解第 1 层（`setEnableDecoderFallback` + 工厂） | 未开始，**用户说不开工** |
| **P3** | `CalmTopBar` / `CalmBrowserShell` 拆分 / Worker 剩余 6 处条件更新 | 暂缓 |

---

## 七、这个会话学到的东西（避免重复踩）

1. **`STATUS_PAUSED = 2`，`STATUS_DOWNLOADING = 1`**。我曾把 DB 里的 `2` 当成「下载中」，
   浪费大半小时排查一个不存在的 bug。**读状态字段前先看常量表**。

2. **`selected` 赋值成功 ≠ UI 会变**。多选那次的教训：日志证明赋值成功，
   但操作栏的渲染日志一次没打印 → 说明走的不是我以为的那个分支。**用渲染日志确认分支，别用赋值日志**。

3. **改 Kotlin 文件前先 `git ls-files --eol`**。本仓库 CRLF/LF 混用，
   按 LF 切 CRLF 文件会匹配失败，中途把文件写坏过 3 次。

4. **`adb shell "cmd"` 的中文引号会被 PowerShell 当字符串终止符**。要么全用单引号，
   要么把脚本落成 `.ps1`/`.py` 文件再执行（项目 `OPERATING_RULES.md` #3.3 也这么要求）。

5. **commit message 里不能有裸 `\`**（git 会当路径解析），要用 `-F msgfile`。

---

## 八、关键文档索引

| 文档 | 用途 |
|---|---|
| `AGENTS.md` | 项目规则总纲（构建/测试/git 节奏/禁区） |
| `OPERATING_RULES.md` | 操作防错（路径/编码/并行冲突） |
| `AI-分工守则.md` | 模型四级分级 + 各级权限边界（M4 判定已加在里面） |
| `ARCHITECTURE.md` | 架构与已知问题（#8.3.1 是软解方案对比） |
| `CODE_MAP.md` | 功能 → 文件定位 |
| `DEV_LOG.md` | 开发日志（最新在顶部） |
| `TASKS.md` | 任务清单（#二·五 B1 是已定位的多选缺陷） |
| `Calm-后续计划-2026-12-05.md` | 重构后续计划 + 已完成批次表 |
| `Calm-省钱执行方案.md` | 模型倍率 + 分批执行 + 免费模型分工 |
| `specs/SPEC-1-store-migration.md` | 批次 2 执行 spec |
| `specs/SPEC-2-js-assets-migration.md` | 批次 3 执行 spec |
| `specs/_jsgen/*.js` | 已生成的 12 个 JS，待复制到 assets |

---

*交接时间：2026-12-05 22:30*
