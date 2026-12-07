package com.example.calm.media

import com.example.calm.ui.icons.CalmIcons
import com.example.calm.core.Formatters
import com.example.calm.PiPState

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.widget.Toast
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.content.Intent
import android.net.Uri
import androidx.media3.common.PlaybackException

/**
 * 清晰度轨道数据模型
 */
data class VideoQualityOption(
    val label: String,          // 例如 "1080P", "720P", "自动"
    val groupIndex: Int,
    val trackIndex: Int,
    val height: Int = 0,        // 真实分辨率高度，用于排序与「较低一档」判断
    val bitrate: Int = 0,       // 码率，用于省流优先
    val isAuto: Boolean = false
)

/**
 * 按用户在设置里选的清晰度策略挑默认轨：
 * - 自动：不强制（保持 ABR 自适应）
 * - 清晰度优先：最高分辨率（同高度比码率）
 * - 省流优先：最低分辨率 + 最低码率
 * - 流畅度优先：优先 720P 以内的最高档（减少解码/带宽压力），没有则取最低档
 */
private fun pickQualityByPolicy(
    options: List<VideoQualityOption>,
    mode: VideoQualityPolicy.Mode
): VideoQualityOption? {
    val tracks = options.filter { !it.isAuto }
    if (tracks.isEmpty()) return null
    return when (mode) {
        VideoQualityPolicy.Mode.AUTO -> null
        VideoQualityPolicy.Mode.QUALITY ->
            tracks.maxWithOrNull(compareBy({ it.height }, { it.bitrate }))
        VideoQualityPolicy.Mode.SAVE_DATA ->
            tracks.minWithOrNull(compareBy({ it.height }, { it.bitrate }))
        VideoQualityPolicy.Mode.FLUENCY -> {
            val smooth = tracks.filter { it.height in 1..720 }
            smooth.maxWithOrNull(compareBy({ it.height }))
                ?: tracks.minByOrNull { it.height }
        }
    }
}

/**
 * 从降序清晰度列表中取比当前更低的下一档：
 * - 当前是「自动」或未知 → 取最低的显式轨（最稳的兜底）
 * - 当前是明确某档 → 取比它低的最高一档
 */
private fun List<VideoQualityOption>.lowerQualityThan(label: String): VideoQualityOption? {
    val current = firstOrNull { it.label == label }
    val candidates = filter { !it.isAuto }
    return if (current == null || current.isAuto) {
        candidates.minByOrNull { it.height }
    } else {
        candidates.filter { it.height < current.height }.maxByOrNull { it.height }
    }
}

/**
 * Calm 独立全能视频播放器界面
 * 支持：m3u8 多清晰度切换、手势长按 2x 倍速、常规倍速菜单、横竖屏切换、后台/熄屏纯音频听音
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalmVideoPlayerScreen(
    videoUrl: String,
    videoTitle: String = "在线视频播放",
    onBack: () -> Unit,
    /**
     * 网页来源时传入原始直链：多显示一个「下载」键（定版 #9 · 画中画与文件模式 UI
     * 除下载键外完全一致）。本地文件/外部 Intent 播放传 null。
     */
    downloadUrl: String? = null
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current

    // MediaController 与 Player 状态
    var mediaController by remember { mutableStateOf<MediaController?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosition by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var bufferedPosition by remember { mutableLongStateOf(0L) }
    var isBuffering by remember { mutableStateOf(true) }

    // 交互控制栏与菜单状态
    var showControls by remember { mutableStateOf(true) }
    var isLandscape by remember { mutableStateOf(false) }
    // 视频真实宽高（用于 PiP 保持长宽比；拿不到时按 16:9 兜底）
    var videoAspectW by remember { mutableIntStateOf(16) }
    var videoAspectH by remember { mutableIntStateOf(9) }
    var currentSpeed by remember { mutableFloatStateOf(1.0f) }
    var isLongPressSpeeding by remember { mutableStateOf(false) }

    // 手势调节：左半屏上下滑=亮度，右半屏=音量；双击左右=快退/快进
    var dragSide by remember { mutableStateOf(0) }                 // -1 亮度 1 音量 0 无
    var brightnessLevel by remember { mutableFloatStateOf(1f) }    // 0.05~1
    var hudBrightness by remember { mutableStateOf<Float?>(null) } // ≥0 显示
    var hudVolume by remember { mutableFloatStateOf(-1f) }         // ≥0 显示
    var seekHintText by remember { mutableStateOf<String?>(null) }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    // 亮度仅本页面生效：记录进入前亮度，离开时恢复系统原值
    DisposableEffect(activity) {
        val win = activity?.window
        val originalBrightness = win?.attributes?.screenBrightness ?: -1f
        onDispose {
            win?.let { w ->
                val attrs = w.attributes
                attrs.screenBrightness = originalBrightness
                w.attributes = attrs
            }
        }
    }
    val scope = rememberCoroutineScope()
    var audioOnlyBgMode by remember { mutableStateOf(CalmPlaybackService.isBackgroundAudioMode) }

    // 弹窗状态
    var showSpeedSheet by remember { mutableStateOf(false) }
    // 投屏（功能清单 #8 DLNA）
    var showCastSheet by remember { mutableStateOf(false) }
    var castingDevice by remember { mutableStateOf<DlnaDevice?>(null) }
    var showQualitySheet by remember { mutableStateOf(false) }
    // 底栏「⋯」更多播放操作（快退/快进/倍速/投屏收进来，底栏只留高频）
    var showMoreMenu by remember { mutableStateOf(false) }
    // 进度条拖动中：暂停 500ms 轮询回写，避免拖到一半被旧位置顶回去
    var isSeeking by remember { mutableStateOf(false) }

    // 清晰度列表与当前选中项
    var qualityOptions by remember { mutableStateOf<List<VideoQualityOption>>(emptyList()) }
    var selectedQualityLabel by remember { mutableStateOf("自动") }
    // 用户手动选过清晰度后，不再被设置里的默认策略覆盖
    var qualityUserOverridden by remember { mutableStateOf(false) }
    // 本次播放是否已应用过默认策略（避免 onTracksChanged 反复触发）
    var policyApplied by remember { mutableStateOf(false) }

    // 换片源时重置清晰度状态，否则复用同一 Composable 时会沿用上一部的选轨/策略标记
    LaunchedEffect(videoUrl) {
        policyApplied = false
        qualityUserOverridden = false
        selectedQualityLabel = "自动"
        qualityOptions = emptyList()
    }

    // 播放故障诊断（方案 C）：错误可见 + 降画质重试 + 结构化日志
    var failure by remember { mutableStateOf<PlaybackDiagnostics.Diagnosis?>(null) }
    var currentCodec by remember { mutableStateOf<VideoCodec?>(null) }
    var triedLowerQuality by remember { mutableStateOf(false) }
    var preflightShown by remember { mutableStateOf(false) }
    var preflightWarning by remember { mutableStateOf<String?>(null) }

    // 1. 绑定 CalmPlaybackService
    DisposableEffect(context) {
        val sessionToken = SessionToken(
            context,
            ComponentName(context, CalmPlaybackService::class.java)
        )
        val controllerFuture: ListenableFuture<MediaController> =
            MediaController.Builder(context, sessionToken).buildAsync()

        controllerFuture.addListener({
            val controller = controllerFuture.get()
            mediaController = controller

            // 加载媒体资源（如果当前未播放此链接）
            val currentUri = controller.currentMediaItem?.localConfiguration?.uri?.toString()
            if (currentUri != videoUrl) {
                val mediaItem = MediaItem.Builder()
                    .setUri(videoUrl)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(videoTitle)
                            .build()
                    )
                    .build()
                controller.setMediaItem(mediaItem)
                controller.prepare()
                controller.playWhenReady = true
            } else {
                isPlaying = controller.isPlaying
                duration = controller.duration.coerceAtLeast(0L)
            }

            // 监听播放器状态与轨道变化（解析 m3u8 清晰度）
            controller.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                    // PiP 态下同步播放/暂停 RemoteAction 图标
                    PiPControls.refreshActions(activity, controller)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    isBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        duration = controller.duration.coerceAtLeast(0L)
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    qualityOptions = parseVideoQualities(tracks)
                    // 记录视频真实宽高（PiP 保持长宽比用）
                    runCatching {
                        tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.let { g ->
                            (0 until g.length).firstOrNull { g.isTrackSupported(it) }
                                ?.let { g.getTrackFormat(it) }
                        }
                    }.getOrNull()?.let { vf ->
                        if (vf.width > 0) videoAspectW = vf.width
                        if (vf.height > 0) videoAspectH = vf.height
                    }
                    // 按设置里的清晰度策略选默认轨（用户手动选过后不再覆盖）
                    if (!qualityUserOverridden && !policyApplied) {
                        val preferred = pickQualityByPolicy(qualityOptions, VideoQualityPolicy.mode)
                        if (preferred != null) {
                            policyApplied = true
                            selectedQualityLabel = preferred.label
                            applyVideoQuality(controller, preferred)
                        }
                    }
                    // 打开前预警：拿到真实编码后检查设备能力（每首片源只提示一次）
                    if (!preflightShown) {
                        val fmt = runCatching {
                            tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.let { g ->
                                (0 until g.length).firstOrNull { g.isTrackSupported(it) }?.let { g.getTrackFormat(it) }
                            }
                        }.getOrNull()
                        val codec = PlaybackDiagnostics.codecOf(fmt)
                        val warn = PlaybackDiagnostics.preflightWarning(codec, fmt?.height ?: 0)
                        if (warn != null) {
                            preflightShown = true
                            preflightWarning = warn
                            PlaybackDiagnostics.logFailure(
                                null,
                                PlaybackDiagnostics.diagnose(
                                    PlaybackException("preflight", null,
                                        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED),
                                    codec
                                ),
                                videoUrl, fmt?.height ?: 0, extra = "preflight"
                            )
                        }
                    }
                    // 记录当前实际选中的视频编码（用于错误诊断）
                    currentCodec = runCatching {
                        tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }
                            ?.let { g ->
                                for (i in 0 until g.length) {
                                    if (g.isTrackSelected(i)) return@let PlaybackDiagnostics.codecOf(g.getTrackFormat(i))
                                }
                                // 没有选中（如后台纯音频模式）时取第一个可用轨
                                (0 until g.length).firstOrNull { g.isTrackSupported(it) }
                                    ?.let { PlaybackDiagnostics.codecOf(g.getTrackFormat(it)) }
                            }
                    }.getOrNull()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val diag = PlaybackDiagnostics.diagnose(error, currentCodec)
                    PlaybackDiagnostics.logFailure(error, diag, videoUrl)
                    failure = diag

                    // 自动降画质重试：多码率源才有效，且只试一次
                    if (diag.suggestLowerQuality && !triedLowerQuality) {
                        val lower = qualityOptions.lowerQualityThan(selectedQualityLabel)
                        if (lower != null) {
                            triedLowerQuality = true
                            selectedQualityLabel = lower.label
                            applyVideoQuality(controller, lower)
                            PlaybackDiagnostics.logFailure(
                                error, diag, videoUrl,
                                extra = "autoRetry -> ${lower.label}"
                            )
                            controller.prepare()
                            controller.play()
                            failure = null // 重试期间不弹窗
                        }
                    }
                }
            })
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            MediaController.releaseFuture(controllerFuture)
        }
    }

    // 2. 生命周期监听：退到后台/熄屏时，决定暂停还是继续纯音频播放
    DisposableEffect(lifecycleOwner, mediaController, audioOnlyBgMode) {
        val observer = LifecycleEventObserver { _, event ->
            val player = mediaController ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (audioOnlyBgMode) {
                        // 开启后台听音：关闭视频轨道解码省流省电，继续放音频
                        val params = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                            .build()
                        player.trackSelectionParameters = params
                    } else {
                        // 未开启后台听音：退后台自动暂停
                        player.pause()
                    }
                }
                Lifecycle.Event.ON_START -> {
                    // 回到前台：恢复视频轨道渲染
                    val params = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                        .build()
                    player.trackSelectionParameters = params
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // 3. 定时刷新播放进度条与自动隐藏控制栏
    LaunchedEffect(mediaController, isPlaying) {
        while (true) {
            // 拖动进度条期间不要用轮询值覆盖 UI，否则松手前画面会来回弹（P2 拖动回弹）
            if (!isSeeking) {
                mediaController?.let {
                    currentPosition = it.currentPosition.coerceAtLeast(0L)
                    bufferedPosition = it.bufferedPosition.coerceAtLeast(0L)
                    if (it.duration > 0) duration = it.duration
                }
            }
            delay(500L)
        }
    }

    LaunchedEffect(showControls, isPlaying) {
        if (showControls && isPlaying) {
            delay(4500L)
            showControls = false
        }
    }

    // 4. 全屏沉浸式系统栏与屏幕方向控制
    fun toggleOrientation() {
        activity?.let { act ->
            val targetLandscape = !isLandscape
            isLandscape = targetLandscape
            act.requestedOrientation = if (targetLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            val insetsController = WindowCompat.getInsetsController(act.window, act.window.decorView)
            if (targetLandscape) {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
                insetsController.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // 返回键处理：横屏先退回竖屏，非后台听音模式下退出时释放播放
    fun handleExit() {
        if (isLandscape) {
            toggleOrientation()
            return
        }
        if (!audioOnlyBgMode) {
            mediaController?.stop()
        }
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onBack()
    }

    BackHandler { handleExit() }

    // 系统画中画控件接收器（定版 #9）：播放/暂停、快退/快进由 PiP 小窗 RemoteAction 触发，
    // 与 Composable 生命周期配对注册/注销，退出播放器即解绑。
    DisposableEffect(activity, context) {
        val receiver = PiPControls.registerReceiver(context)
        onDispose { PiPControls.unregisterReceiver(context, receiver) }
    }

    // ================= 主界面布局 =================
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { showControls = !showControls },
                    onDoubleTap = { offset ->
                        // 双击左右两侧：快退/快进 10 秒；双击中间：播放/暂停
                        mediaController?.let { mc ->
                            val w = size.width.toFloat()
                            when {
                                offset.x < w / 3 -> {
                                    mc.seekTo((mc.currentPosition - 10_000L).coerceAtLeast(0L))
                                    seekHintText = "⏪ 快退 10 秒"
                                }
                                offset.x > w * 2 / 3 -> {
                                    mc.seekTo(mc.currentPosition + 10_000L)
                                    seekHintText = "⏩ 快进 10 秒"
                                }
                                else -> if (mc.isPlaying) mc.pause() else mc.play()
                            }
                        }
                    },
                    onLongPress = {
                        // 长按触发 2.0x 临时倍速
                        mediaController?.let {
                            isLongPressSpeeding = true
                            it.setPlaybackSpeed(2.0f)
                        }
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (isLongPressSpeeding) {
                            isLongPressSpeeding = false
                            mediaController?.setPlaybackSpeed(currentSpeed)
                        }
                    }
                )
            }
            .pointerInput(Unit) {
                // 左半屏上下滑=亮度，右半屏=音量
                detectVerticalDragGestures(
                    onDragStart = { startOffset ->
                        dragSide = if (startOffset.x < size.width / 2f) -1 else 1
                    },
                    onVerticalDrag = { change, dragAmount ->
                        when (dragSide) {
                            -1 -> {
                                brightnessLevel = (brightnessLevel - dragAmount / size.height * 1.5f)
                                    .coerceIn(0.05f, 1f)
                                activity?.window?.let { w ->
                                    val attrs = w.attributes
                                    attrs.screenBrightness = brightnessLevel
                                    w.attributes = attrs
                                }
                                hudBrightness = brightnessLevel
                            }
                            1 -> {
                                val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                val step = (dragAmount / size.height * max * 1.5f).toInt()
                                val nv = (cur - step).coerceIn(0, max)
                                if (nv != cur) audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, nv, 0)
                                hudVolume = nv.toFloat() / max
                            }
                        }
                    },
                    onDragEnd = {
                        dragSide = 0
                        scope.launch {
                            kotlinx.coroutines.delay(700)
                            hudBrightness = null
                            hudVolume = -1f
                        }
                    }
                )
            }
    ) {
        // 1. Media3 视频画面容器
        mediaController?.let { controller ->
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false // 禁用原生控制栏，使用 Calm 定制 Compose UI
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        player = controller
                    }
                },
                update = { view ->
                    if (view.player != controller) {
                        view.player = controller
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // 2. 缓冲转圈指示器
        if (isBuffering) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 手势 HUD：亮度（左）/ 音量（右）/ 快进快退提示（中央）
        hudBrightness?.let { b ->
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 32.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text("☀", color = Color.White, fontSize = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("${(b * 100).toInt()}%", color = Color.White, fontSize = 12.sp)
                }
            }
        }
        if (hudVolume >= 0f) {
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 32.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text("🔊", color = Color.White, fontSize = 16.sp)
                    Spacer(Modifier.height(4.dp))
                    Text("${(hudVolume * 100).toInt()}%", color = Color.White, fontSize = 12.sp)
                }
            }
        }
        seekHintText?.let { hint ->
            LaunchedEffect(hint) {
                kotlinx.coroutines.delay(700)
                seekHintText = null
            }
            Surface(
                color = Color.Black.copy(alpha = 0.7f),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.Center)
            ) {
                Text(
                    text = hint,
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        }

        // 3. 长按 2.0x 倍速提示胶囊
        if (isLongPressSpeeding) {
            Surface(
                color = Color.Black.copy(alpha = 0.75f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 48.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Icon(
                        CalmIcons.FastForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "2.0x 快进播放中",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // 4. 顶部与底部交互控制浮层
        AnimatedVisibility(
            // PiP 态隐藏播放器自身控制栏：系统小窗只显示视频画面（定版 #9）
            visible = showControls && !PiPState.inPip,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // 顶部栏：返回按钮 + 标题 + 后台听音开关
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Black.copy(alpha = 0.8f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    IconButton(onClick = { handleExit() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = Color.White
                        )
                    }
                    Text(
                        text = videoTitle,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    // 后台/熄屏纯音频播放切换按钮
                    FilterChip(
                        selected = audioOnlyBgMode,
                        onClick = {
                            audioOnlyBgMode = !audioOnlyBgMode
                            CalmPlaybackService.isBackgroundAudioMode = audioOnlyBgMode
                        },
                        label = {
                            Text(
                                text = if (audioOnlyBgMode) "后台听音:开" else "后台听音",
                                fontSize = 12.sp
                            )
                        },
                        leadingIcon = {
                            Icon(
                                CalmIcons.Headphones,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = Color.White.copy(alpha = 0.15f),
                            labelColor = Color.White,
                            iconColor = Color.White,
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                    // 下载键：仅网页来源显示（定版 #9 · 画中画与文件模式 UI 除下载键外完全一致）
                    if (downloadUrl != null) {
                        IconButton(onClick = {
                            com.example.calm.downloader.DownloadManager.enqueueDownload(
                                url = downloadUrl,
                                fileName = null
                            )
                            Toast.makeText(context, "已加入下载队列", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(
                                CalmIcons.Download,
                                contentDescription = "下载",
                                tint = Color.White
                            )
                        }
                    }
                    // 画中画：进入系统 PiP，跨 App 继续播放，保持视频长宽比（Android 8+）
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        IconButton(onClick = {
                            val act = activity
                            val mc = mediaController
                            if (act != null && mc != null) {
                                PiPControls.enter(act, mc, videoAspectW, videoAspectH)
                            }
                        }) {
                            Icon(
                                CalmIcons.PictureInPicture,
                                contentDescription = "画中画",
                                tint = Color.White
                            )
                        }
                    }
                }

                // 底部控制栏：进度条 + 播放/暂停 + 快退快进 + 倍速 + 清晰度 + 全屏
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    // 进度时间与滑块（行内任意位置左右滑动也可调进度，带预览提示）
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        isSeeking = false
                                        scope.launch {
                                            kotlinx.coroutines.delay(800)
                                            seekHintText = null
                                        }
                                    },
                                    onDragCancel = {
                                        isSeeking = false
                                        seekHintText = null
                                    }
                                ) { change, dragAmount ->
                                    change.consume()
                                    if (duration > 0) {
                                        isSeeking = true
                                        val usable = (size.width - 60.dp.toPx()).coerceAtLeast(1f)
                                        val deltaMs = (dragAmount / usable * duration).toLong()
                                        val target = (currentPosition + deltaMs).coerceIn(0L, duration)
                                        currentPosition = target
                                        mediaController?.seekTo(target)
                                        seekHintText =
                                            "${Formatters.duration(target)} / ${Formatters.duration(duration)}"
                                    }
                                }
                            }
                    ) {
                        Text(
                            text = Formatters.duration(currentPosition),
                            color = Color.White,
                            fontSize = 12.sp
                        )
                        Slider(
                            value = if (duration > 0) (currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                            onValueChange = { fraction ->
                                isSeeking = true
                                val targetMs = (fraction * duration).toLong()
                                currentPosition = targetMs
                                mediaController?.seekTo(targetMs)
                            },
                            onValueChangeFinished = { isSeeking = false },
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )
                        Text(
                            text = Formatters.duration(duration),
                            color = Color.White.copy(alpha = 0.8f),
                            fontSize = 12.sp
                        )
                    }

                    // 底部功能按键行
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 播放/暂停
                            IconButton(onClick = {
                                mediaController?.let { if (it.isPlaying) it.pause() else it.play() }
                            }) {
                                Icon(
                                    imageVector = if (isPlaying) CalmIcons.Pause else Icons.Default.PlayArrow,
                                    contentDescription = "播放或暂停",
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 清晰度按钮（仅当解析出 m3u8 多轨道时显示）
                            if (qualityOptions.size > 1) {
                                TextButton(onClick = { showQualitySheet = true }) {
                                    Text(
                                        text = selectedQualityLabel,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                            // 次级操作收进「⋯」：快退/快进/倍速/投屏，避免底栏 7 个同级入口挤满
                            Box {
                                IconButton(onClick = { showMoreMenu = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "更多播放操作", tint = Color.White)
                                }
                                DropdownMenu(
                                    expanded = showMoreMenu,
                                    onDismissRequest = { showMoreMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("快退 10 秒") },
                                        leadingIcon = { Icon(CalmIcons.Replay10, contentDescription = null) },
                                        onClick = {
                                            showMoreMenu = false
                                            mediaController?.let {
                                                it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L))
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("快进 10 秒") },
                                        leadingIcon = { Icon(CalmIcons.Forward10, contentDescription = null) },
                                        onClick = {
                                            showMoreMenu = false
                                            mediaController?.let { it.seekTo(it.currentPosition + 10_000L) }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (currentSpeed == 1.0f) "播放倍速" else "播放倍速（${currentSpeed}x）") },
                                        leadingIcon = { Icon(CalmIcons.Speed, contentDescription = null) },
                                        onClick = {
                                            showMoreMenu = false
                                            showSpeedSheet = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (castingDevice != null) "投屏（已连接）" else "投屏") },
                                        leadingIcon = { Icon(CalmIcons.Cast, contentDescription = null) },
                                        onClick = {
                                            showMoreMenu = false
                                            showCastSheet = true
                                        }
                                    )
                                }
                            }
                            // 横竖屏全屏切换
                            IconButton(onClick = { toggleOrientation() }) {
                                Icon(
                                    imageVector = if (isLandscape) CalmIcons.FullscreenExit else CalmIcons.Fullscreen,
                                    contentDescription = "全屏切换",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ================= 弹窗 1：倍速选择底部面板 =================
    if (showCastSheet) {
        DlnaCastSheet(
            context = context,
            mediaUrl = videoUrl,
            current = castingDevice,
            onCastingChanged = { castingDevice = it },
            onDismiss = { showCastSheet = false }
        )
    }
    if (showSpeedSheet) {
        val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 2.5f, 3.0f)
        ModalBottomSheet(onDismissRequest = { showSpeedSheet = false }) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "选择播放倍速（长按屏幕可临时 2.0x）",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                speeds.forEach { speed ->
                    ListItem(
                        headlineContent = { Text("${speed}x ${if (speed == 1.0f) "(正常)" else ""}") },
                        trailingContent = {
                            if (currentSpeed == speed) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                currentSpeed = speed
                                mediaController?.setPlaybackSpeed(speed)
                                showSpeedSheet = false
                            }
                    )
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // ================= 打开前预警（编码设备不支持 → 非阻断提示，可手动关闭） =================
    preflightWarning?.let { warn ->
        Box(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 64.dp, start = 16.dp, end = 16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                ) {
                    Text(
                        warn,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { preflightWarning = null }) {
                        Text("知道了", fontSize = 12.sp)
                    }
                }
            }
        }
    }

    // ================= 播放失败提示（方案 C：失败可见 + 可操作出口） =================
    failure?.let { diag ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { failure = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.padding(24.dp)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(diag.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        diag.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    // 编码/设备能力摘要，方便用户反馈问题时一眼看清
                    Spacer(Modifier.height(10.dp))
                    val support = PlaybackDiagnostics.deviceSupport()
                    Text(
                        "片源：${diag.codec?.displayName ?: "未知"} · " +
                            "本机硬解：H.264 ${yn(support.avc)} / H.265 ${yn(support.hevc)} / " +
                            "HEVC10bit ${yn(support.hevcMain10)} / AV1 ${yn(support.av1)}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.outline
                    )
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // 重试
                        OutlinedButton(onClick = {
                            failure = null
                            mediaController?.apply { prepare(); play() }
                        }) { Text("重试") }

                        // 切到较低清晰度（有多码率才显示）
                        val lower = qualityOptions.lowerQualityThan(selectedQualityLabel)
                        if (lower != null) {
                            OutlinedButton(onClick = {
                                failure = null
                                qualityUserOverridden = true
                                selectedQualityLabel = lower.label
                                applyVideoQuality(mediaController, lower)
                                mediaController?.apply { prepare(); play() }
                            }) { Text("切换 ${lower.label}") }
                        }

                        // 用其他应用打开（仅本地/直链可用）
                        if (diag.suggestExternal && videoUrl.startsWith("http")) {
                            Button(onClick = {
                                failure = null
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW).apply {
                                            setDataAndType(Uri.parse(videoUrl), "video/*")
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        }
                                    )
                                }
                            }) { Text("外部播放器") }
                        }
                    }
                }
            }
        }
    }

    // ================= 弹窗 2：m3u8 清晰度切换面板 =================
    if (showQualitySheet) {
        ModalBottomSheet(onDismissRequest = { showQualitySheet = false }) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "切换视频清晰度",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
                Text(
                    text = "默认策略：${VideoQualityPolicy.mode.label}（设置 → 播放 可改）",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                LazyColumn {
                    items(qualityOptions) { option ->
                        ListItem(
                            headlineContent = { Text(option.label) },
                            trailingContent = {
                                if (selectedQualityLabel == option.label) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                }
                            },
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    qualityUserOverridden = true
                                    selectedQualityLabel = option.label
                                    applyVideoQuality(mediaController, option)
                                    showQualitySheet = false
                                }
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

/**
 * 解析当前媒体中的 m3u8 / DASH 多分辨率视频轨道
 */
@OptIn(UnstableApi::class)
private fun parseVideoQualities(tracks: Tracks): List<VideoQualityOption> {
    val result = mutableListOf(
        VideoQualityOption(label = "自动", groupIndex = -1, trackIndex = -1, isAuto = true)
    )
    tracks.groups.forEachIndexed { groupIdx, group ->
        if (group.type == C.TRACK_TYPE_VIDEO) {
            for (trackIdx in 0 until group.length) {
                if (group.isTrackSupported(trackIdx)) {
                    val format = group.getTrackFormat(trackIdx)
                    val height = format.height
                    val bitrateKbps = if (format.bitrate > 0) "${format.bitrate / 1000}kbps" else ""
                    val label = when {
                        height >= 2160 -> "4K (${height}P)"
                        height > 0 -> "${height}P $bitrateKbps".trim()
                        bitrateKbps.isNotEmpty() -> bitrateKbps
                        else -> "清晰度 ${trackIdx + 1}"
                    }
                    if (result.none { it.label == label }) {
                        result.add(VideoQualityOption(label, groupIdx, trackIdx, height, bitrate = format.bitrate, isAuto = false))
                    }
                }
            }
        }
    }
    // 按真实分辨率高度排序（自动轨置顶），不再拼接 label 里的数字（会把 4K 的 2160 拼进 bitrate 判错）
    return result.sortedByDescending {
        if (it.isAuto) Int.MAX_VALUE else it.height
    }
}

/**
 * 应用选中的视频清晰度轨道
 */
@OptIn(UnstableApi::class)
private fun applyVideoQuality(controller: MediaController?, option: VideoQualityOption) {
    val player = controller ?: return
    val paramsBuilder = player.trackSelectionParameters.buildUpon()
    if (option.isAuto) {
        paramsBuilder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
    } else {
        val tracks = player.currentTracks
        val targetGroup = tracks.groups.getOrNull(option.groupIndex)?.mediaTrackGroup
        if (targetGroup != null) {
            paramsBuilder.setOverrideForType(
                TrackSelectionOverride(targetGroup, option.trackIndex)
            )
        }
    }
    player.trackSelectionParameters = paramsBuilder.build()
}



/** 布尔 → 「支持/不支持」的简写，用于错误弹窗里的能力摘要 */
private fun yn(v: Boolean): String = if (v) "✓" else "✗"

/**
 * DLNA 投屏面板（功能清单 #8）：自动发现局域网 MediaRenderer，
 * 选择后把当前视频直链推送到设备播放；已投屏时显示「停止投屏」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
private fun DlnaCastSheet(
    context: android.content.Context,
    mediaUrl: String,
    current: DlnaDevice?,
    onCastingChanged: (DlnaDevice?) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var devices by remember { mutableStateOf<List<DlnaDevice>?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    fun scan() {
        scanning = true; status = null; devices = null
        scope.launch {
            devices = DlnaCaster.discover(context)
            scanning = false
            if (devices?.isEmpty() == true) status = "未发现设备：确认手机与电视/盒子在同一 WiFi 且已开启投屏"
        }
    }

    LaunchedEffect(Unit) { if (current == null) scan() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("投屏到设备", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "DLNA 推流：把视频地址直接交给电视盒子播放（手机可后台）",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
            )
            current?.let { dev ->
                Button(onClick = {
                    scope.launch {
                        DlnaCaster.stop(dev)
                        onCastingChanged(null)
                        status = null
                        devices = null
                    }
                }) { Text("停止投屏(${dev.friendlyName})") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                TextButton(onClick = { scan() }, enabled = !scanning) {
                    Text(if (scanning) "搜索中…" else "重新搜索")
                }
                status?.let {
                    Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
            devices?.forEach { dev ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                status = "正在投屏到 ${dev.friendlyName}…"
                                val err = DlnaCaster.cast(dev, mediaUrl, dev.friendlyName)
                                if (err == null) {
                                    onCastingChanged(dev)
                                    status = "已投屏到 ${dev.friendlyName}，可在电视上播放"
                                } else {
                                    status = err
                                }
                            }
                        }
                        .padding(vertical = 14.dp)
                ) {
                    Icon(CalmIcons.Cast, contentDescription = null, Modifier.size(18.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(dev.friendlyName, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
