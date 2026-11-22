package com.example.calm.media

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.calm.MainActivity
import com.example.calm.NetworkClient

/**
 * Calm 后台/熄屏保活媒体播放服务
 * 依托 MediaSessionService 实现通知栏控播与熄屏持续听音
 */
@OptIn(UnstableApi::class)
class CalmPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    lateinit var player: ExoPlayer
        private set
    lateinit var trackSelector: DefaultTrackSelector
        private set

    companion object {
        // 全局状态标记：是否允许在退到后台/熄屏时继续当纯音频播放
        @Volatile
        var isBackgroundAudioMode: Boolean = false
    }

    override fun onCreate() {
        super.onCreate()

        // 1. 初始化轨道选择器（支持 m3u8 多清晰度切换与纯音频模式禁用视频轨）
        trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSizeSd() // 初始保守策略，加载后会自动适配最高可用清晰度
                    .clearVideoSizeConstraints()
            )
        }

        // 2. 弱网缓冲策略优化：增大最大缓冲至 60 秒，起播仅需 1.5 秒
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 60_000,
                /* bufferForPlaybackMs = */ 1_500,
                /* bufferForPlaybackAfterRebufferMs = */ 3_000
            )
            .build()

        // 3. 绑定 Calm 抗弱网 OkHttp 工厂（兼容直链、HLS m3u8 与本地文件）
        val okHttpFactory = OkHttpDataSource.Factory(NetworkClient.okHttpClient)
            .setUserAgent("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/128.0.0.0 Mobile Safari/537.36")
        val dataSourceFactory = DefaultDataSource.Factory(this, okHttpFactory)

        // 4. 构建 ExoPlayer 实例
        player = ExoPlayer.Builder(this)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true) // 拔出耳机自动暂停
            .build()

        // 5. 构建点击通知栏返回应用的 PendingIntent
        val sessionIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // 6. 挂载 MediaSession
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(pendingIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    /**
     * 切换后台纯音频模式（禁用/恢复视频轨道下载与解码，大幅省流省电）
     */
    fun setAudioOnlyMode(audioOnly: Boolean) {
        isBackgroundAudioMode = audioOnly
        val paramsBuilder = trackSelector.buildUponParameters()
        if (audioOnly) {
            paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
        } else {
            paramsBuilder.setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
        }
        trackSelector.setParameters(paramsBuilder)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 如果未开启后台听音模式，划掉任务卡片时自动停止并释放服务
        if (!isBackgroundAudioMode || !player.playWhenReady) {
            player.stop()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
