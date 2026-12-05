# media3 升级回归清单（1.4.1 → 1.7+）

> 用途：软解条目（后续规划条目 8）的四组依赖升级里，media3 是**唯一有行为变更风险**的一组。
> 本文件把代码里**实际用到的 media3 API** 逐条列出，标注升级风险与验证方法。
> 依据：静态代码审查（2026-12-06），**未做升级验证**（本会话沙箱不可构建）。
> 状态：只记录，暂不做。

---

## 零、总览：四个入口分别碰哪些 API

| 入口 | 文件 | 用的 media3 模块 | 风险等级 |
|---|---|---|---|
| **后台播放 / 全屏播放器** | `media/CalmPlaybackService.kt` + `media/CalmVideoPlayerScreen.kt` | exoplayer, session, ui, datasource-okhttp | **高**（API 面最广） |
| **网页视频小窗** | `media/FloatingVideoWindow.kt` | exoplayer, ui | 中 |
| **TTS（网络源）** | `reader/tts/CalmTtsManager.kt` | exoplayer | **低**（只用了 3 个 API） |
| **网页视频（WebView 内）** | `browser/CalmWebViewContainer.kt` + assets JS | **不含 media3** | **无影响** |

> ⚠️ 先纠正一个常见误解：**「网页视频」和「视频小窗」是两个不同的东西**。
> - 网页里的 `<video>` 是 **WebView 自己播放**，用系统 WebView 的解码器，**完全不经过 media3**
> - 小窗（`FloatingVideoWindow`）才是用 ExoPlayer 独立实例播的
> 所以 media3 升级对「网页内视频播放」**零影响**，对小窗才有影响。

---

## 一、后台播放（含全屏播放器）—— 风险最高

**架构**：`CalmVideoPlayerScreen`（UI）→ `MediaController` 连服务 → `CalmPlaybackService`（`MediaSessionService`）持 `ExoPlayer`。

### 1.1 用到的 API 清单

| API | 位置 | 升级风险 | 说明 |
|---|---|---|---|
| `MediaSessionService` | `CalmPlaybackService:25` | 中 | 1.5+ 对后台启动、`onTaskRemoved`、通知行为有调整 |
| `MediaSession.Builder` | `:93` | 中 | 自定义命令/会话 ID 行为有变（1.5 引入 `getSessionCompatToken` 相关调整） |
| `MediaController.Builder(...).buildAsync()` | `CalmVideoPlayerScreen:156` | **高** | 连接时序、`MediaController.releaseFuture` 语义在多版本有过变化 |
| `SessionToken` | `:151` | 低 | 稳定 |
| `MediaMetadata.Builder().setTitle()` | `:168` | 低 | 稳定 |
| `DefaultTrackSelector.setMaxVideoSizeSd()` | `CalmPlaybackService:46` | 中 | 轨道选择器参数构建方式在 1.5+ 有调整 |
| `buildUponParameters().setTrackTypeDisabled()` | `:107-113` | 中 | 同上；`setTrackTypeDisabled` 部分版本有重载变化 |
| `DefaultLoadControl.Builder.setBufferDurationsMs()` | `:52` | 低 | 稳定 |
| `OkHttpDataSource.Factory` | `:62` | **高** | 1.5+ 对 `DataSource` 接口有改动（`open` 返回类型等），需确认兼容 |
| `DefaultDataSource.Factory` | `:64` | 中 | 稳定但内部委托链有变化 |
| `DefaultMediaSourceFactory` | `:70` | **高** | 1.5+ 行为变化：未注册的容器类型会抛异常；若 DASH 未注册而传入 mpd 会失败（与规划条目 3 相关） |
| `trackSelectionParameters` / `TrackSelectionOverride` / `clearOverridesOfType` | `CalmVideoPlayerScreen:971-983` | **高** | `TrackGroup` → `Tracks.Group.mediaTrackGroup` 的映射在版本间有调整 |
| `tracks.groups[].isTrackSupported()` | `:200` | 中 | 语义从「能力支持」改为「是否被选择支持」有过变化 |
| `AspectRatioFrameLayout.RESIZE_MODE_FIT` | `:439` | 低 | 稳定 |
| `PlayerView` | `:437` | 中 | 1.5+ 推荐 `setShowBuffering` 等，旧属性有弃用 |

### 1.2 升级后必须验证的行为

1. **通知栏控播**：播放/暂停/上一集/下一集按钮仍可用，封面与标题正常
2. **锁屏控播**：锁屏媒体控件能操作
3. **蓝牙/耳机断开自动暂停**（`setHandleAudioBecomingNoisy`）
4. **音频焦点**：来电/其他 app 播放时正确暂停与恢复
5. **后台纯音频模式**：`setAudioOnlyMode(true)` 后视频轨真的不再下载、不再解码（用电量/流量观察）
6. **划掉任务卡片**：非后台听音模式下正确停止并释放服务（`onTaskRemoved`）
7. **全屏播放器连接时序**：进页面能连上服务，退出不泄漏（`MediaController.releaseFuture`）
8. **m3u8 多清晰度切换**：`applyVideoQuality` 仍能正确切轨，切「自动」能恢复
9. **弱网缓冲**：1.5 秒起播、60 秒最大缓冲的策略仍生效
10. **OkHttp 数据源**：带 Referer/UA 的直链仍能拉流（这条最容易在升级后坏）

---

## 二、TTS（网络源）—— 风险最低

**架构**：OkHttp 单独把每句音频下载成**本地文件** → ExoPlayer 只播本地文件。

### 2.1 用到的 API 清单

只有 3 个：

| API | 位置 |
|---|---|
| `ExoPlayer.Builder(context).build()` | `CalmTtsManager:379` |
| `MediaItem.fromUri(Uri.fromFile(...))` | `:373` |
| `Player.Listener.onPlaybackStateChanged` → `STATE_ENDED` | `:380-385` |

### 2.2 为什么风险低

- **不联网**：网络由 OkHttp 自己处理，ExoPlayer 只读本地文件，不碰 `DataSource`
- **不碰会话**：不建 `MediaSession`，不走通知栏
- **不碰轨道**：默认轨道选择，无自定义

### 2.3 升级后必须验证的行为

1. 网络 TTS 朗读能正常出声，句与句之间**无明显停顿**（依赖 `STATE_ENDED` 回调触发下一句）
2. 暂停/继续正常
3. 停止后资源释放（`player?.release()`）
4. **注意一个隐患**：`STATE_ENDED` 在极短音频（<1 秒的空句）上是否仍触发——升级后如果出现「读到某句卡住不动」，检查这里

> 顺带建议：这一处是三个入口里最容易顺手加 `setEnableDecoderFallback(true)` 的，
> 虽然 TTS 音频（mp3/aac）几乎所有设备都硬解支持，加了也无害。

---

## 三、网页视频 —— 分两种，影响完全不同

### 3.1 网页内播放（WebView）—— **零影响**

网页里的 `<video>` 元素由 **Android System WebView 自己解码播放**，与 app 的 media3 没有任何关系。
media3 升级**不会**影响：网页内视频画面、网页全屏、网页音量、网页倍速。

唯一沾边的是 `video_hook.js`：它在 `play` 事件里把视频**暂停**并交给小窗（见下节），
这个钩子本身是纯 JS，也不受影响。

### 3.2 小窗（`FloatingVideoWindow`）—— 中等风险

**架构**：独立 `ExoPlayer` 实例（不走后台服务），用 `PlayerView` 渲染，**没有 MediaSession**。

| API | 位置 | 升级风险 |
|---|---|---|
| `ExoPlayer.Builder(context).build()` | `:163` | 低 |
| `PlayerView(ctx)` | `:382` | 中（1.5+ 属性/行为调整） |
| `Player.Listener`（`onPlayerError` / `onPlaybackStateChanged` / `onPositionDiscontinuity`） | `:164-200` | 中（回调签名在版本间有小改） |
| `onPositionDiscontinuity(oldPosition, newPosition)` 两参版本 | `:194-195` | **高**：新版引入了带原因的重载，旧两参版本可能被弃用 |
| `currentTracks.groups[].getTrackFormat()` | `:169-172` | 中 |

**小窗特有验证点**：
1. 拖动、缩放、双击全屏按钮正常
2. 音频模式下画面遮罩仍生效（`PlayerView` 残留最后一帧问题，见 `:392` 注释）
3. YouTube `embedUrl` 分支（WebView 播放）**不受影响**，但要确认没被新逻辑误伤
4. `onPositionDiscontinuity` 的两参回调若被移除，进度显示会异常

---

## 四、升级顺序建议（把风险摊开）

media3 升级不要和其他三组依赖一起提交，否则出问题无法二分。

```
第 1 步：media3 1.4.1 → 1.7.x 单独升，只修编译错误，不改进功能
        ↓ 编译通过 + 单测绿
第 2 步：提交（独立 commit，便于回退）
        ↓
第 3 步：真机回归四条路径（按本文件一、二、三节清单）
        ↓ 全绿
第 4 步：再升 compose-bom / room / androidx 基础组
        ↓
第 5 步：最后接 NextLib
```

**关键**：media3 是**唯一必须单独升**的，因为它内部各模块必须版本一致
（`media3-exoplayer` / `media3-session` / `media3-ui` / `media3-datasource-okhttp` / `media3-exoplayer-hls` 必须同版本），
混版本会直接崩。

---

## 五、升级时最可能踩的五个坑（预判）

| # | 坑 | 表现 | 预防 |
|---|---|---|---|
| 1 | `OkHttpDataSource` 接口变更 | 编译报错或运行时不拉流 | 优先确认这一处；必要时改用 `OkHttpDataSource.Factory().setCache()` 新签名 |
| 2 | `DefaultMediaSourceFactory` 未注册容器 | 打开 mp4/m3u8 直接报错 | 显式注册 HLS（DASH 随规划条目 3 一起加） |
| 3 | `MediaController` 连接时序 | 全屏播放器黑屏、控制栏点了没反应 | 检查 `ListenableFuture` 回调里的空判断 |
| 4 | `onPositionDiscontinuity` 签名 | 小窗进度条卡住 | 改用带 `@DiscontinuityReason` 的新签名 |
| 5 | `TrackGroup` 映射变化 | m3u8 清晰度切换无效或选错轨 | `applyVideoQuality` 重点测 |

---

## 六、一句话总结

| 入口 | 影响 |
|---|---|
| **后台播放 / 全屏播放器** | 影响**最大**，API 面最广（15 个点），必须逐条回归 |
| **TTS** | 影响**最小**，只碰 3 个 API，且只读本地文件 |
| **网页内视频** | **零影响**（不走 media3） |
| **小窗** | 中等，重点看 `PlayerView` 与 `onPositionDiscontinuity` |
