package com.example.calm.media

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Rational
import androidx.annotation.RequiresApi
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.Player

/**
 * 系统画中画控制（定版 #9 · 方案 A，全屏播放器与网页小窗共用一份）。
 *
 * 分层原则（与 Alook 一致）：
 * - app 内：完整自定义播放器 UI（进度条/倍速/解码器/全屏），本模块不涉及
 * - 系统 PiP 小窗：只有系统画的窗口外壳 + 本模块挂的 RemoteAction 控件（播放/暂停、快退、快进）
 *   —— 系统 PiP 的窗口外观不受 App 控制，只能挂 action，这是平台硬限制
 *
 * 跨 App：PiP 态下播放器继续渲染，切到任意 App 都能看。
 * 保持长宽比：PiP 窗口用视频真实宽高比（width:height），避免拉伸变形。
 */
object PiPControls {

    const val ACTION_TOGGLE = "com.example.calm.PIP_TOGGLE"
    const val ACTION_REWIND = "com.example.calm.PIP_REWIND"
    const val ACTION_FORWARD = "com.example.calm.PIP_FORWARD"

    /** 当前绑定到 PiP 的播放器（进 PiP 前设置，退出后清空）。 */
    @Volatile
    var boundPlayer: Player? = null
        private set

    /** 快退/快进的步长（毫秒）。 */
    private const val SEEK_STEP_MS = 10_000L

    fun bind(player: Player?) {
        boundPlayer = player
    }

    /**
     * 进入系统画中画。Android 8.0+ 才可用；调用方应已做版本判断。
     *
     * @param aspectW/aspectH 视频真实宽高（用于保持长宽比）；未知时传 16:9
     * @param showControls  是否挂 RemoteAction 播放控件（系统 PiP 有数量上限，一般 2~3 个）
     */
    @RequiresApi(Build.VERSION_CODES.O)
    fun enter(
        activity: Activity,
        player: Player,
        aspectW: Int,
        aspectH: Int,
        showControls: Boolean = true
    ) {
        bind(player)
        val safeW = if (aspectW > 0) aspectW else 16
        val safeH = if (aspectH > 0) aspectH else 9
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(safeW, safeH))
            .apply {
                if (showControls) {
                    setActions(buildActions(activity, player))
                }
            }
            .build()
        runCatching { activity.enterPictureInPictureMode(params) }
    }

    /** 播放器状态变化时刷新 PiP 控件（播放/暂停图标要跟着切），仅在已在 PiP 中时有效。 */
    fun refreshActions(activity: Activity?, player: Player?) {
        if (activity == null || player == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!activity.isInPictureInPictureMode) return
        runCatching {
            activity.setPictureInPictureParams(
                PictureInPictureParams.Builder()
                    .setActions(buildActions(activity, player))
                    .build()
            )
        }
    }

    private fun buildActions(activity: Activity, player: Player): List<RemoteAction> {
        val isPlaying = player.isPlaying
        val toggleIcon = systemIcon(
            activity,
            if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        val rewindIcon = systemIcon(activity, android.R.drawable.ic_media_previous)
        val forwardIcon = systemIcon(activity, android.R.drawable.ic_media_next)
        return listOf(
            RemoteAction(
                toggleIcon,
                if (isPlaying) "暂停" else "播放",
                if (isPlaying) "暂停" else "播放",
                broadcastPi(activity, ACTION_TOGGLE, 0)
            ),
            RemoteAction(
                rewindIcon, "快退10秒", "快退10秒",
                broadcastPi(activity, ACTION_REWIND, 1)
            ),
            RemoteAction(
                forwardIcon, "快进10秒", "快进10秒",
                broadcastPi(activity, ACTION_FORWARD, 2)
            )
        )
    }

    /** RemoteAction 的构造函数要 android.graphics.drawable.Icon（API 26+），IconCompat.toIcon 转过去。 */
    private fun systemIcon(activity: Activity, resId: Int): android.graphics.drawable.Icon =
        IconCompat.createWithResource(activity, resId).toIcon()

    private fun broadcastPi(activity: Activity, action: String, code: Int): PendingIntent {
        val intent = Intent(action).setPackage(activity.packageName)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(activity, code, intent, flags)
    }

    /** 注册 PiP 控件广播接收器（在播放器 Composable 的 DisposableEffect 里配对注册/注销）。 */
    fun registerReceiver(context: Context): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val p = boundPlayer ?: return
                when (intent?.action) {
                    ACTION_TOGGLE -> if (p.isPlaying) p.pause() else p.play()
                    ACTION_REWIND -> p.seekTo((p.currentPosition - SEEK_STEP_MS).coerceAtLeast(0L))
                    ACTION_FORWARD -> p.seekTo(p.currentPosition + SEEK_STEP_MS)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(ACTION_TOGGLE)
            addAction(ACTION_REWIND)
            addAction(ACTION_FORWARD)
        }
        androidx.core.content.ContextCompat.registerReceiver(
            context, receiver, filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        return receiver
    }

    fun unregisterReceiver(context: Context, receiver: BroadcastReceiver) {
        runCatching { context.unregisterReceiver(receiver) }
        boundPlayer = null
    }
}
