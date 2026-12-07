package com.example.calm.media

import com.example.calm.ui.icons.CalmIcons
import com.example.calm.core.Formatters

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import androidx.media3.common.C
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.TextButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.PaddingValues


import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.ui.graphics.Brush
import android.widget.Toast
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf


import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable

/**
 * 网页视频小窗状态（全局）：JS 钩子捕获到网页视频点击后填充，覆盖层自动浮现。
 * 独立 ExoPlayer 实例（不走 CalmPlaybackService），避免与全屏播放器的媒体会话互相干扰。
 */
object FloatingVideo {
    var url by mutableStateOf<String?>(null)
    var title by mutableStateOf("")
    /** YouTube 等无法直链播放的站点：小窗内嵌 WebView（embed 播放器或移动 watch 页） */
    var embedUrl by mutableStateOf<String?>(null)

    /**
     * 来源：true = 从网页（嗅探/点击视频）打开，可提供「下载」按钮；
     * false = 外部 Intent（文件/其他应用分享）打开，无需下载。
     */
    var fromWebPage by mutableStateOf(false)

    /** 音频模式：关闭视频轨道渲染，仅播放声音（省电、可后台听） */
    var audioOnly by mutableStateOf(false)

    /** blob:/data: 播放待接管标志：置位后本标签页一旦嗅探到视频直链立即弹小窗 */
    var awaitingBlob by mutableStateOf(false)

    fun reset() {
        url = null
        embedUrl = null
        fromWebPage = false
        audioOnly = false
    }

    /**
     * 统一弹窗入口：页面 URL 能提取 YouTube videoId → 小窗用官方 embed 播放器
     * （SABR 流 ExoPlayer 解析不了）；否则用嗅探/轮询到的直链。
     */
    fun popupForPage(tabUrl: String, candidateUrl: String, title: String) {
        fromWebPage = true
        val videoId = Regex("[?&]v=([A-Za-z0-9_-]{11})").find(tabUrl)?.groupValues?.get(1)
            ?: Regex("/shorts/([A-Za-z0-9_-]{11})").find(tabUrl)?.groupValues?.get(1)
        if (videoId != null) {
            // YouTube embed 被 YT 封（错误 153），小窗直接加载移动 watch 页播放
            embedUrl = "https://m.youtube.com/watch?v=$videoId"
            url = tabUrl
        } else {
            embedUrl = null
            url = candidateUrl
        }
        title.let { title0 -> this.title = title0 }
    }
}

/**
 * 网页视频小窗播放覆盖层：
 * - 可拖动悬浮窗（320dp 宽，16:9），拖动钳制在屏幕范围内
 * - 视频区手势：单击切控制条 / 双击左右快退快进 / 左半屏上下滑亮度 / 右半屏上下滑音量（与全屏播放器一致）
 * - 展开全屏（转交 CalmVideoPlayerScreen，小窗销毁）
 */
@OptIn(UnstableApi::class)
@Composable
fun FloatingVideoOverlay(
    onExpandFullscreen: (String, String) -> Unit
) {
    val url = FloatingVideo.url ?: return
    val context = LocalContext.current
    val activity = context as? android.app.Activity
    // 系统画中画控件接收器（定版 #9）：与小窗生命周期配对，播放/暂停/快进退由 PiP 小窗按钮触发
    DisposableEffect(context) {
        val receiver = PiPControls.registerReceiver(context)
        onDispose { PiPControls.unregisterReceiver(context, receiver) }
    }
    // 播放失败信息（小窗内可见，title to detail）
    var lastError by remember(url) { mutableStateOf<Pair<String, String>?>(null) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var isPlayingNow by remember { mutableStateOf(true) }
    var speed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    // 解码模式：本轮只做展示（软解未接入，见 ARCHITECTURE #8.3.1）
    var decoderLabel by remember { mutableStateOf("系统解码") }

    // 独立播放器实例：url 变化即重建，关闭即释放
    // embed 模式（YouTube 官方播放器）不需要 ExoPlayer，避免拿页面 URL 当媒体解析
    val player = remember(url) {
        if (FloatingVideo.embedUrl != null) null else ExoPlayer.Builder(context).build().apply {
            addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    // 小窗无法弹复杂 UI：记录结构化日志 + 记录一个可见错误，
                    // 用户可从小窗底部状态看到原因（详见 PlaybackDiagnostics）
                    val codec = runCatching {
                        currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.let { g ->
                            (0 until g.length).firstOrNull { g.isTrackSelected(it) }
                                ?.let { PlaybackDiagnostics.codecOf(g.getTrackFormat(it)) }
                        }
                    }.getOrNull()
                    val diag = PlaybackDiagnostics.diagnose(error, codec)
                    PlaybackDiagnostics.logFailure(error, diag, url, extra = "ui=floating")
                    lastError = diag.title to diag.detail
                }
                override fun onPlaybackStateChanged(state: Int) {
                    android.util.Log.i("CalmVid", "floating state=$state")
                    durationMs = duration.coerceAtLeast(0L)
                    isPlayingNow = isPlaying
                    // 播完自动重播（小窗是"划走继续看"的辅助视图，停下无意义）
                    if (state == androidx.media3.common.Player.STATE_ENDED) {
                        seekTo(0)
                        play()
                    }
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlayingNow = playing
                    // PiP 态下同步播放/暂停 RemoteAction 图标
                    PiPControls.refreshActions(activity, this@apply)
                }

                override fun onPositionDiscontinuity(
                    oldPosition: androidx.media3.common.Player.PositionInfo,
                    newPosition: androidx.media3.common.Player.PositionInfo,
                    reason: Int
                ) {
                    positionMs = newPosition.positionMs.coerceAtLeast(0L)
                }
            })
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
        }
    }
    // 播放器释放：只保留一个 DisposableEffect，key 同时覆盖 url 与 embedUrl。
    // 原实现有两个 DisposableEffect 各自 dispose，都会释放同一个 player——第二次 stop()
    // 在已 release 的实例上可能抛 IllegalStateException，且第二个 effect 没有 runCatching，
    // 是实打实的崩溃路径（2026-12-04 Code Review 问题 5d）。
    // 用 rememberUpdatedState 拿最新 player：effect 不必以 player 为 key（player 是 remember 的，非 State，
    // 不能直接作 key），但 dispose 时一定要释放当次真正活跃的那个实例。
    // 窗口原始亮度（-1f 表示跟随系统；null=本次小窗还没调过亮度）
    var originalBrightness by remember { mutableStateOf<Float?>(null) }

    val currentPlayer by rememberUpdatedState(player)
    DisposableEffect(url, FloatingVideo.embedUrl) {
        onDispose {
            runCatching {
                currentPlayer?.stop()
                currentPlayer?.release()
            }
            // 还原小窗调过的窗口亮度，避免退出后整机亮度停在用户在小窗里调的值
            val saved = originalBrightness
            if (saved != null) {
                runCatching {
                    activity?.window?.let { w ->
                        val attrs = w.attributes
                        attrs.screenBrightness = saved
                        w.attributes = attrs
                    }
                }
            }
        }
    }

    // 小窗拖动偏移（钳制在屏幕内）
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }

    val screenW = context.resources.displayMetrics.widthPixels.toFloat()
    val screenH = context.resources.displayMetrics.heightPixels.toFloat()
    val density = context.resources.displayMetrics.density
    val windowW = 320 * density
    val windowH = windowW * 9f / 16f + 36 * density // 16:9 画面 + 底部信息条

    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }

    // 手势 HUD
    var hudBrightness by remember { mutableStateOf<Float?>(null) }
    var hudVolume by remember { mutableStateOf<Float?>(null) }
    var seekHint by remember { mutableStateOf<String?>(null) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    var controlsVisible by remember { mutableStateOf(false) }
    // 自定义控制条状态（参考图样式：进度/时长/倍速/解码模式）

    // 播放中每 500ms 刷新进度（Player listener 只在跳转时触发）
    LaunchedEffect(player, isPlayingNow) {
        while (true) {
            val p = player ?: break
            runCatching {
                positionMs = p.currentPosition.coerceAtLeast(0L)
                durationMs = p.duration.coerceAtLeast(0L)
                bufferedMs = p.bufferedPosition.coerceAtLeast(0L)
            }
            kotlinx.coroutines.delay(500)
        }
    }
    // 控制条 3 秒无操作自动隐藏
    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            kotlinx.coroutines.delay(3000)
            controlsVisible = false
            showSpeedMenu = false
        }
    }

    // 音频模式下的图标直径（56dp）；视频模式为 320dp 窗口
    val iconSize = 56 * density

    /** 水平钳制：iconMode 时按图标尺寸算，否则按窗口宽度 */
    fun clampX(x: Float, iconMode: Boolean = false): Float {
        val w = if (iconMode) iconSize else windowW
        return x.coerceIn(-(screenW - w - 10 * density), 0f)
    }

    /** 垂直钳制：iconMode 时图标可拖到更低位置 */
    fun clampY(y: Float, iconMode: Boolean = false): Float {
        val h = if (iconMode) iconSize else windowH
        return y.coerceIn(0f, (screenH - h - 60 * density).coerceAtLeast(0f))
    }

    fun adjustBrightness(deltaRatio: Float) {
        val win = activity?.window ?: return
        // 首次调亮度时记住原值，小窗关闭/切走时还原，避免把窗口亮度永久改掉
        if (originalBrightness == null) {
            originalBrightness = win.attributes.screenBrightness
        }
        val attrs = win.attributes
        val current = if (attrs.screenBrightness in 0.01f..1f) attrs.screenBrightness else 0.5f
        val target = (current + deltaRatio).coerceIn(0.05f, 1f)
        attrs.screenBrightness = target
        runCatching { win.attributes = attrs }
        hudBrightness = target
    }

    fun adjustVolume(deltaRatio: Float) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val target = (cur + (deltaRatio * max).toInt()).coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        hudVolume = target.toFloat() / max
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 56.dp, end = 10.dp)
    ) {
        // 音频模式：整个播放器缩成一个耳机圆形图标，点击图标恢复视频
        if (FloatingVideo.audioOnly) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .graphicsLayer {
                        translationX = offsetX
                        translationY = offsetY
                    }
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0xEE1E1E22))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.8f), CircleShape)
                    .clickable {
                        // 恢复视频播放模式
                        FloatingVideo.audioOnly = false
                        runCatching {
                            val p = player ?: return@clickable
                            val params = p.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                                .build()
                            p.trackSelectionParameters = params
                            p.play()
                        }
                        Toast.makeText(context, "已恢复视频", Toast.LENGTH_SHORT).show()
                    }
                    .pointerInput(Unit) {
                        detectDragGestures { change, dragAmount ->
                            change.consume()
                            offsetX = clampX(offsetX + dragAmount.x, iconMode = true)
                            offsetY = clampY(offsetY + dragAmount.y, iconMode = true)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    CalmIcons.Headphones,
                    contentDescription = "恢复视频播放",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(26.dp)
                )
            }
        } else {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .graphicsLayer {
                    translationX = offsetX
                    translationY = offsetY
                }
                .width(320.dp)
                .background(Color.Black, RoundedCornerShape(12.dp))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    RoundedCornerShape(12.dp)
                )
        ) {
            Column {
                // 视频画面（16:9）：手势层（单击控制条 / 双击快进退 / 上下滑亮度音量）
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                ) {
                    if (FloatingVideo.embedUrl != null) {
                        // YouTube 官方 embed 播放器（blob/SABR 流无法直链播放时的降级方案）
                        AndroidView(
                            factory = { ctx ->
                                android.webkit.WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.mediaPlaybackRequiresUserGesture = false
                                        loadUrl(FloatingVideo.embedUrl!!)
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                this.player = player
                                // 完全自定义控制条（参考图样式），关闭内置控制
                                useController = false
                                playerViewRef = this
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    }
                    // 音频模式：遮住画面（轨道虽已禁用，PlayerView 会残留最后一帧）
                    if (FloatingVideo.audioOnly) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    CalmIcons.Headphones,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.8f),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("音频播放中", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                            }
                        }
                    }
                    // 播放失败提示（方案 C：小窗内可见，附「用其他播放器打开」出口）
                    lastError?.let { (title, detail) ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.85f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    detail, color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp,
                                    textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TextButton(onClick = {
                                        lastError = null
                                        runCatching { player?.apply { prepare(); play() } }
                                    }) { Text("重试", color = Color(0xFF80CBC4), fontSize = 12.sp) }
                                    TextButton(onClick = {
                                        runCatching {
                                            context.startActivity(
                                                android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                                                    setDataAndType(android.net.Uri.parse(url), "video/*")
                                                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                                }
                                            )
                                        }
                                    }) { Text("外部播放", color = Color(0xFF80CBC4), fontSize = 12.sp) }
                                }
                            }
                        }
                    }
                    // 手势层（叠加在画面上）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = { _ -> controlsVisible = !controlsVisible },
                                    onDoubleTap = { pos ->
                                        val w = size.width
                                        when {
                                            pos.x < w / 3 -> {
                                                player?.seekTo((player?.currentPosition ?: 0L) - 10_000L)
                                                seekHint = "⏪ 快退 10s"
                                            }
                                            pos.x > w * 2 / 3 -> {
                                                player?.seekTo((player?.currentPosition ?: 0L) + 10_000L)
                                                seekHint = "⏩ 快进 10s"
                                            }
                                            else -> {
                                                if (player?.isPlaying == true) player?.pause() else player?.play()
                                                seekHint = if (player?.isPlaying == true) "▶ 播放" else "⏸ 暂停"
                                            }
                                        }
                                    }
                                )
                            }
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val startX = down.position.x
                                    var totalDy = 0f
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull() ?: break
                                        if (!change.pressed) break
                                        val dy = change.positionChange().y
                                        totalDy += dy
                                        change.consume()
                                        val side = if (startX < size.width / 2) -1 else 1
                                        if (abs(totalDy) > 20f) {
                                            if (side < 0) adjustBrightness(-totalDy / (size.height * 2f))
                                            else adjustVolume(-totalDy / (size.height * 1.5f))
                                        }
                                    }
                                }
                            }
                    )
                    // ================= 自定义控制条（参考图样式） =================
                    // 用 androidx.compose.animation.AnimatedVisibility 显式调用，避免被 ColumnScope 重载劫持
                    androidx.compose.animation.AnimatedVisibility(
                        visible = controlsVisible,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            // 顶部渐变：投屏 / 解码模式 / 倍速
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent)
                                        )
                                    )
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Spacer(Modifier.weight(1f))
                                // 投屏（暂未实现，置灰保留位）
                                IconButton(
                                    onClick = { Toast.makeText(context, "投屏功能开发中", Toast.LENGTH_SHORT).show() },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        CalmIcons.Cast, contentDescription = "投屏",
                                        tint = Color.White.copy(alpha = 0.45f), modifier = Modifier.size(16.dp)
                                    )
                                }
                                // 下载（仅网页来源显示：网页视频才有"下载到本地"的意义）
                                if (FloatingVideo.fromWebPage) {
                                    IconButton(
                                        onClick = {
                                            runCatching {
                                                com.example.calm.downloader.DownloadManager.enqueueDownload(
                                                    url = url,
                                                    fileName = null
                                                )
                                            }
                                            Toast.makeText(context, "已加入下载队列", Toast.LENGTH_SHORT).show()
                                        },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            CalmIcons.Download,
                                            contentDescription = "下载",
                                            tint = Color.White,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                // 解码模式（软解未接入，仅展示当前为系统解码）
                                TextButton(
                                    onClick = {
                                        Toast.makeText(context, "当前使用系统硬解；本机不支持时会提示切换画质", Toast.LENGTH_SHORT).show()
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(24.dp)
                                ) {
                                    Text(decoderLabel, color = Color.White, fontSize = 10.sp)
                                }
                                // 倍速菜单
                                Box {
                                    TextButton(
                                        onClick = { showSpeedMenu = !showSpeedMenu },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(24.dp)
                                    ) {
                                        Text(speed.toString() + "×", color = Color.White, fontSize = 10.sp)
                                    }
                                    DropdownMenu(
                                        expanded = showSpeedMenu,
                                        onDismissRequest = { showSpeedMenu = false }
                                    ) {
                                        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { sp ->
                                            DropdownMenuItem(
                                                text = { Text(sp.toString() + "×", fontSize = 13.sp) },
                                                onClick = {
                                                    speed = sp
                                                    player?.setPlaybackSpeed(sp)
                                                    showSpeedMenu = false
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            // 底部：暂停 / 进度时间 / 进度条 / 全屏
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f))
                                        )
                                    )
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                IconButton(
                                    onClick = {
                                        val p = player
                                        if (p != null) {
                                            if (p.isPlaying) p.pause() else p.play()
                                        }
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        if (isPlayingNow) CalmIcons.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "播放/暂停",
                                        tint = Color.White, modifier = Modifier.size(18.dp)
                                    )
                                }
                                Text(Formatters.duration(positionMs, padHour = false), color = Color.White, fontSize = 10.sp)
                                Slider(
                                    value = if (durationMs > 0) positionMs.toFloat() / durationMs else 0f,
                                    onValueChange = { v ->
                                        val p = player
                                        if (p != null && durationMs > 0) p.seekTo((v * durationMs).toLong())
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 4.dp)
                                        .height(20.dp),
                                    colors = SliderDefaults.colors(
                                        thumbColor = Color.White,
                                        activeTrackColor = Color.White,
                                        inactiveTrackColor = Color.White.copy(alpha = 0.35f)
                                    )
                                )
                                Text(Formatters.duration(durationMs, padHour = false), color = Color.White, fontSize = 10.sp)
                            }
                        }
                    }

                    // 手势 HUD
                    hudBrightness?.let { b ->
                        Text(
                            "亮度 ${(b * 100).toInt()}%",
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                    hudVolume?.let { v ->
                        Text(
                            "音量 ${(v * 100).toInt()}%",
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                    seekHint?.let { hint ->
                        Text(
                            hint,
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                    // HUD 自动消失
                    LaunchedEffect(hudBrightness, hudVolume, seekHint) {
                        if (hudBrightness != null || hudVolume != null || seekHint != null) {
                            kotlinx.coroutines.delay(900)
                            hudBrightness = null
                            hudVolume = null
                            seekHint = null
                        }
                    }
                }

                // 底部信息条：拖动窗口 + 全屏 + 关闭
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xEE101010))
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                offsetX = clampX(offsetX + dragAmount.x)
                                offsetY = clampY(offsetY + dragAmount.y)
                            }
                        }
                ) {
                    Text(
                        text = FloatingVideo.title.ifBlank { "视频小窗" },
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 6.dp)
                    )
                    // 耳机：切换音频模式（关闭视频轨道渲染，仅播放声音）
                    if (FloatingVideo.embedUrl == null) {
                        IconButton(
                            onClick = {
                                val p = player ?: return@IconButton
                                val toAudioOnly = !FloatingVideo.audioOnly
                                FloatingVideo.audioOnly = toAudioOnly
                                val params = p.trackSelectionParameters.buildUpon()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, toAudioOnly)
                                    .build()
                                p.trackSelectionParameters = params
                                Toast.makeText(
                                    context,
                                    if (toAudioOnly) "已切换为音频播放" else "已恢复视频画面",
                                    Toast.LENGTH_SHORT
                                ).show()
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                CalmIcons.Headphones,
                                contentDescription = if (FloatingVideo.audioOnly) "恢复视频" else "音频播放",
                                tint = if (FloatingVideo.audioOnly) MaterialTheme.colorScheme.primary else Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    if (FloatingVideo.embedUrl == null) IconButton(
                        onClick = { onExpandFullscreen(url, FloatingVideo.title) },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            CalmIcons.Fullscreen,
                            contentDescription = "全屏",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    // 进入系统画中画（方案 A · 定版 #9）：与全屏播放器共用 PiPControls（同套 RemoteAction + 长宽比）
                    if (FloatingVideo.embedUrl == null) {
                        IconButton(
                            onClick = {
                                val p = player
                                val vs = p?.videoSize
                                if (activity != null && p != null) {
                                    PiPControls.enter(
                                        activity, p,
                                        vs?.width?.takeIf { it > 0 } ?: 16,
                                        vs?.height?.takeIf { it > 0 } ?: 9
                                    )
                                }
                            },
                            modifier = Modifier.size(32.dp),
                            enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ) {
                            Icon(
                                CalmIcons.PictureInPicture,
                                contentDescription = "画中画",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(onClick = { FloatingVideo.reset() }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "关闭小窗",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        } // 播放器 Box
        } // else（视频模式）
    }
}


