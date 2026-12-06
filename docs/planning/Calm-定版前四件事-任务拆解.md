# Calm 定版前四件事 —— 任务拆解（2026-12-05）

> **⚠️ 2026-12-06 状态更新：本文件四项已并入 `Calm-后续规划-2026-12-06.md`，状态 = 暂不做（只留拆解备查，勿照此开工）。**
>
> 范围：用户 2026-12-05 指定立项，**只计划、不实施**。本文件是交接文档，供后续会话（V4 Pro 判断 + 本地模型执行）照单执行。
> 关联：`Calm-一年一更架构评审.md`（#七 定版前清单 0/1/3/8 项）。
> 标记约定沿用 `../../TASKS.md`：`S`=本地模型可做 / `M`=需审查 / `L`=仅旗舰；`本地`=qwen3-coder:30b / `V4Pro`=旗舰模型。

---

## A. 签名密钥三地备份（0 号任务 · 纯操作无代码）

**难度**：S ｜ **执行者**：本地/人工 ｜ **预计**：10 分钟 ｜ **不做代码**

**现状事实核查**：
- 正式签名文件在 `../calm-旧版备份/release.keystore`（仓库禁区，只读参考）
- 工作区根另有一份 `release.keystore.bak`（`C:\Users\LY\Documents\Zcode\4. Calm\release.keystore.bak`）
- 密码/别名在 `../calm-旧版备份/keystore.properties` 与仓库内（不入库的）`keystore.properties`
- CI 走 GitHub Actions Secrets 注入同名环境变量

**要求（给人工/本地模型的三地清单）**：
1. 确认三份文件都在：`release.keystore` + `keystore.properties`（storePassword/keyAlias/keyPassword 三值齐全）
2. 复制到**至少两个离线介质**（U 盘 / 网盘加密压缩包 / 打印纸条），介质与这台电脑物理隔离
3. 压缩包建议 `zip -P` 加密，密码单独记（不要和 keystore 密码相同）
4. 记录介质位置到本文件末尾「密钥备份记录」小节（日期 / 介质 / 存放点），**不要把密码写进任何会入库的文档**

**验证**：三个介质上都能重新解开 `release.keystore` 并用 `keytool -list` 读出口径（别名/有效期）一致。

**红线**：密钥/密码文本**永不入库**（`.gitignore` 已覆盖，勿改动其内容）。

---

## B. 远程配置通道（评审文档 #四 · 定版前 #1）

**难度**：M ｜ **执行者**：V4Pro 拆解 + 本地执行 ｜ **预计**：1 天

**目标**：新增一个 app 级远程配置 `config.json`，复用 `ScriptMarket` 的「三级回退 + 失败静默」模式，让「镜像/实例/订阅源/功能开关」可远程更新，不必发版。

### B1. 新增 `core/RemoteConfig.kt`（纯逻辑，可 JVM 单测）

- 数据结构（DataStore 缓存 + 内存态）：
  ```kotlin
  data class RemoteConfig(
      val githubMirrors: List<String>,     // 优先给 GithubDirect 用（见下）
      val rsshubInstances: List<String>,   // RssHubConfig.PUBLIC_INSTANCES 的远程覆盖
      val adblockSources: List<String>,    // 广告订阅默认源
      val featureFlags: Map<String, Boolean>, // 例 "youtubeDownload" / "bilibiliDownload"
      val notice: RemoteNotice?,           // 可空：level(info/warn) + text
  )
  data class RemoteNotice(val level: String, val text: String)
  ```
- 拉取：`fetchConfig(): RemoteConfig?`，三级 URL 回退（复用 `ScriptMarket` 的三级镜像主机模式，指向 `calm-scripts` 仓库的 `config.json`），任一成功即解析返回；全失败返回 `null`（**调用方静默用内置值**）。
- 缓存：成功结果写 DataStore（key `remote_config_json`），启动时先用缓存渲染、后台刷新（与 `ScriptMarket` 的清单缓存一致）。
- 容错：单字段缺失/格式错 → 用内置默认补全，不整体丢弃（参考 `ScriptMarket.parseManifest` 的 `optString` 容错风格）。

### B2. 接线（消费方改造，逐点最小改动）

| 消费点 | 现状 | 改造 |
|---|---|---|
| `GithubDirect.kt:218` `mirrorTemplate`（默认 `ghfast.top`） | 只读用户 SharedPreferences 单一模板 | 保留用户手填为最高优先；空则取 `RemoteConfig.githubMirrors` 首个；再空才回退内置 |
| `RssReaderScreen.kt:111` `PUBLIC_INSTANCES`（3 个硬编码） | 常量写死 | 改为「远程实例 + 内置兜底」合并列表，去重；远程优先 |
| `AdBlockRulesDialog.kt:43` 订阅源 URL | 硬编码两个源 | 远程 `adblockSources` 作为可追加候选，内置保留 |
| `YouTubeResolver` / `BilibiliResolver` 入口 | 无开关 | 读 `featureFlags["youtubeDownload"]` / `["bilibiliDownload"]`，默认 true；关时解析前直接抛「该功能暂不可用（服务调整中）」 |

### B3. 远程端 `config.json`（放 calm-scripts 仓库根）

- 格式示例（首版就按此发）：
  ```json
  {
    "githubMirrors":   ["https://ghfast.top"],
    "rsshubInstances": ["https://rsshub.rssforever.com", "https://rsshub.pseudoyu.com", "https://rsshub.app"],
    "adblockSources":  ["https://anti-ad.net/domains.txt"],
    "featureFlags":    {"youtubeDownload": true, "bilibiliDownload": true},
    "notice":          null
  }
  ```
- 三级访问：GitHub Pages → jsDelivr → raw.githubusercontent（主机名复用 `ScriptMarket.MANIFEST_URLS` 的拼接方式）。

### B4. 验证

- JVM 单测：`RemoteConfigTest` 覆盖——三级回退（前两级 404 第三级命中）、字段缺失补默认、全失败返回 null、featureFlags 缺失默认 true。
- 真机：断网启动不崩；改 config.json 后冷启动能看到新镜像/新实例生效。
- 红线：拉取失败**不得**弹错误打扰用户（静默降级）。

---

## C. 解码兜底一行 + DASH 容器（评审文档 #七 #3）

**难度**：S ｜ **执行者**：本地 ｜ **预计**：半天

### C1. 软解回退（3 个构造点，非 HANDOFF 旧文里的「2 个」）

| 构造点 | 位置 | 改动 |
|---|---|---|
| 后台播放服务 | `CalmPlaybackService.kt:67` | `ExoPlayer.Builder(this).setRenderersFactory(DefaultRenderersFactory(this).setEnableDecoderFallback(true))` |
| 网页小窗 | `FloatingVideoWindow.kt:163` | 同上（注意这里 `context` 变量） |
| 网络 TTS | `CalmTtsManager.kt:379` | 同上（音频场景，顺手统一） |

- 说明：`setEnableDecoderFallback(true)` 让 ExoPlayer 在硬解失败后自动尝试系统软解器（OMX.google.* / c2.android.*），零体积、改动一行，真机覆盖率需验证。
- 已从 media3 1.4.1 源码确认此 API 存在且生效（见 HANDOFF #四）。

### C2. DASH 容器支持

1. `app/build.gradle.kts` 依赖加 `implementation("androidx.media3:media3-exoplayer-dash:$media3Version")`（APK +约 300KB）
2. `CalmPlaybackService` / `FloatingVideoWindow` 的 `DefaultMediaSourceFactory` 注册 `DashMediaSource.Factory`（需确认 `DefaultMediaSourceFactory` 默认已含 DASH，若无则显式注册）
3. `core/FileTypes.kt`：`mpd` 并入 `playable`
4. `FileTypesTest` 补断言

### C3. 验证

- 单测：`FileTypesTest` 绿。
- 真机样本（素材注意 `-profile:v baseline -pix_fmt yuv420p`）：H.264 Baseline / H.264 High 4:4:4 / HEVC / `.mpd` 各一条，记录 `PlaybackDiagnostics` 结果与是否成功救回。

**注意**：这一步**不含 FFmpeg**。FFmpeg 软解（评审 #六）单独立项、看 C3 真机数据再决定，且须在定版前以 arm64 + 16KB 对齐一次做对。

---

## D. 应用内「检查更新」入口（评审文档 #七 #8）

**难度**：S~M ｜ **执行者**：本地（需审查） ｜ **预计**：半天

### D1. 现状

- `SettingsScreen.kt`「关于」区（:224-235）**未显示版本号**，也无任何更新入口。
- 分发走 GitHub Releases（`longyakss/calm/releases`），可用 GitHub API 免费查询 `releases/latest`。
- `BuildConfig` 已开启（`buildConfig = true`），可取 `BuildConfig.VERSION_NAME`。

### D2. 改动

1. `core/SettingsScreen.kt`「关于」区：
   - 显示当前版本号（`BuildConfig.VERSION_NAME`）
   - 加一行「检查更新」按钮 → 后台请求 `https://api.github.com/repos/longyakss/calm/releases/latest`（经 `NetworkClient.okHttpClient`）
   - 有更新：弹提示「发现新版本 vX.Y.Z → 去下载」（跳浏览器打开 release 页）；无更新：「已是最新版本」
2. 网络失败静默（弱网常见），提示「检查失败，请稍后重试」即可，不重试循环。
3. **遵守防御性设计**：只读操作、失败可见、无重试风暴、不弹干扰。

### D3. 验证

- 真机：点「检查更新」在弱网/断网下不崩、提示合理；有新版时能打开 release 页。

---

## E. 执行顺序与依赖

```
A 密钥备份（0 号，随时可做，无依赖）
  → B 远程配置通道（1 天，最优先，其余三件可并行）
  → C 解码兜底 + DASH（半天，独立）
  → D 检查更新（半天，独立）
```

- B、C、D 相互独立，可并行派发。
- 全部完成后：更新 `../../ARCHITECTURE.md`（远程配置通道入 #5 网络层；DASH/软解回退入 #6.2）与 `../../CODE_MAP.md`、`../../DEV_LOG.md`。

---

## F. 密钥备份记录（人工填写，密码不在此写）

| 日期 | 介质 | 存放位置 | 验证通过 |
|---|---|---|---|
| 2026-12-05 | （待填） | （待填） | ☐ |
| 2026-12-05 | （待填） | （待填） | ☐ |
