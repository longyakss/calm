package com.example.calm.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import java.io.File

/**
 * 播放故障诊断：**探测能力 → 分类错误 → 给用户可读提示 → 写结构化日志**。
 *
 * 目的（方案 C，见 ARCHITECTURE #8.3）：
 * 1. 用户不再只看到黑屏（失败可见）
 * 2. 给出可操作出口（切画质 / 换应用 / 重试）
 * 3. 沉淀结构化日志，后续统计「H265 播不了的占比」决定是否值得上软解
 *
 * 注意：本模块**不做软解**，只做探测与提示。
 */
object PlaybackDiagnostics {

    private const val TAG = "CalmPlayback"
    private const val LOG_TAG = "播放"

    // ================= 1. 设备解码能力 =================

    /** 设备编码器能力（懒加载 + 缓存，查询解码器列表有开销） */
    data class CodecSupport(
        val hevc: Boolean,
        val hevcMain10: Boolean,
        val av1: Boolean,
        val vp9: Boolean,
        val avc: Boolean
    )

    @Volatile
    private var cachedSupport: CodecSupport? = null

    fun deviceSupport(): CodecSupport = cachedSupport ?: synchronized(this) {
        cachedSupport ?: queryCodecSupport().also { cachedSupport = it }
    }

    private fun queryCodecSupport(): CodecSupport {
        var hevc = false
        var hevcMain10 = false
        var av1 = false
        var vp9 = false
        var avc = false
        runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (info in list.codecInfos) {
                if (info.isEncoder) continue
                for (type in info.supportedTypes) {
                    when (type.lowercase()) {
                        "video/hevc" -> {
                            hevc = true
                            // Main10 需要看 profile 支持情况
                            runCatching {
                                info.getCapabilitiesForType(type).profileLevels?.forEach { pl ->
                                    if (pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                                        pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                                        pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                                    ) hevcMain10 = true
                                }
                            }
                        }
                        "video/av01" -> av1 = true
                        "video/x-vnd.on2.vp9" -> vp9 = true
                        "video/avc" -> avc = true
                    }
                }
            }
        }
        return CodecSupport(hevc, hevcMain10, av1, vp9, avc)
    }

    // ================= 2. 片源编码识别 =================

    /** 视频轨编码（从 ExoPlayer 的 Format 判断；未知返回 null） */
    @OptIn(UnstableApi::class)
    fun codecOf(format: Format?): VideoCodec? {
        val mime = format?.sampleMimeType ?: return null
        return when {
            MimeTypes.VIDEO_H265.equals(mime, ignoreCase = true) -> VideoCodec.HEVC
            MimeTypes.VIDEO_AV1.equals(mime, ignoreCase = true) -> VideoCodec.AV1
            MimeTypes.VIDEO_VP9.equals(mime, ignoreCase = true) -> VideoCodec.VP9
            MimeTypes.VIDEO_H264.equals(mime, ignoreCase = true) -> VideoCodec.AVC
            else -> null
        }
    }

    /** 从本地文件识别视频编码（用于「打开前预警」，Extractor 可读 hvc1/hev1 等） */
    fun codecOfFile(file: File): VideoCodec? = runCatching {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("video/")) continue
                return@runCatching when {
                    mime.contains("hevc", true) -> VideoCodec.HEVC
                    mime.contains("av01", true) -> VideoCodec.AV1
                    mime.contains("vp9", true) -> VideoCodec.VP9
                    mime.contains("avc", true) -> VideoCodec.AVC
                    else -> null
                }
            }
            null
        } finally {
            runCatching { extractor.release() }
        }
    }.getOrNull()

    /** 从 URL 猜（m3u8 里看不到，只能看扩展名；命中少，主要用于 DASH 的 codecs 参数） */
    fun codecOfUrl(url: String): VideoCodec? {
        val u = url.lowercase()
        return when {
            u.contains("hvc1") || u.contains("hev1") || u.contains("hevc") -> VideoCodec.HEVC
            u.contains("av01") -> VideoCodec.AV1
            u.contains("vp09") -> VideoCodec.VP9
            u.contains("avc1") -> VideoCodec.AVC
            else -> null
        }
    }

    /** 读取本地文件分辨率（用于提示"4K 软解很吃力"） */
    fun heightOfFile(file: File): Int = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        } finally {
            runCatching { r.release() }
        }
    }.getOrDefault(0)

    // ================= 3. 错误分类 =================

    /** 播放错误类别（决定给用户什么提示、是否需要降画质） */
    enum class FailureKind {
        /** 系统硬解不支持该编码（HEVC/AV1 常见）→ 建议切画质或换应用 */
        CODEC_UNSUPPORTED,

        /** 解码器初始化/渲染失败（可能半路崩）→ 建议重试或换应用 */
        DECODER_INIT_FAILED,

        /** 网络/数据源问题 → 建议检查网络重试 */
        SOURCE_ERROR,

        /** 容器/格式解析失败 → 文件损坏或不支持 */
        CONTAINER_ERROR,

        /** 未知 */
        UNKNOWN;

        companion object {
            /** ExoPlayer 错误码 → 类别。依赖设备是否支持当前编码：解码类错误在不支持时才算「编码不支持」 */
            internal fun fromErrorCode(errorCode: Int, codecSupported: Boolean): FailureKind =
                when (errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FAILED ->
                        if (codecSupported) DECODER_INIT_FAILED else CODEC_UNSUPPORTED

                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ->
                        DECODER_INIT_FAILED

                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                    PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                        SOURCE_ERROR

                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                        CONTAINER_ERROR

                    else -> UNKNOWN
                }
        }
    }

    data class Diagnosis(
        val kind: FailureKind,
        val codec: VideoCodec?,
        val deviceSupportsCodec: Boolean,
        /** 给用户看的标题 */
        val title: String,
        /** 给用户看的原因+建议 */
        val detail: String,
        /** 是否值得自动降画质重试（m3u8 多码率时才有效） */
        val suggestLowerQuality: Boolean,
        /** 建议改用外部播放器 */
        val suggestExternal: Boolean
    )

    /**
     * 把 ExoPlayer 的 PlaybackException 翻译成用户能懂的话。
     * @param currentCodec 当前播放轨的编码（可从 player.currentTracks 取，未知传 null）
     */
    fun diagnose(
        error: PlaybackException,
        currentCodec: VideoCodec? = null
    ): Diagnosis = diagnose(error.errorCode, error.errorCodeName, deviceSupport(), currentCodec)

    /**
     * 纯计算版：只依赖错误码 + 设备能力 + 当前编码，不碰 Android 解码器查询，可直接单测。
     * [diagnose] 用它把 ExoPlayer 的 PlaybackException 翻译成用户能懂的话。
     */
    internal fun diagnose(
        errorCode: Int,
        errorCodeName: String,
        support: CodecSupport,
        currentCodec: VideoCodec?
    ): Diagnosis {
        val codecSupported = when (currentCodec) {
            VideoCodec.HEVC -> support.hevc
            VideoCodec.AV1 -> support.av1
            VideoCodec.VP9 -> support.vp9
            VideoCodec.AVC -> support.avc
            null -> true
        }
        val codecName = currentCodec?.displayName ?: "视频"

        val kind = FailureKind.fromErrorCode(errorCode, codecSupported)

        val (title, detail) = when {
            kind == FailureKind.CODEC_UNSUPPORTED -> {
                "本机无法解码 $codecName" to
                    if (currentCodec == VideoCodec.HEVC)
                        "当前设备没有 ${codecName} 硬解码器，本应用暂未内置软解码。可以尝试切换到较低清晰度（通常是 H.264），或用其他播放器打开。"
                    else
                        "当前设备不支持 ${codecName} 解码。可以尝试切换到较低清晰度，或用其他播放器打开。"
            }
            kind == FailureKind.DECODER_INIT_FAILED && currentCodec == VideoCodec.HEVC && !support.hevcMain10 ->
                "HEVC 10bit 解码失败" to
                    "该视频可能是 HEVC Main10（10bit）编码，本机解码器不支持。建议切换较低清晰度或用其他播放器打开。"
            kind == FailureKind.DECODER_INIT_FAILED ->
                "解码器启动失败" to "视频解码器初始化异常。可以先重试；若反复失败，建议用其他播放器打开。"
            kind == FailureKind.SOURCE_ERROR ->
                "视频加载失败" to "可能是网络问题或链接已失效。请检查网络后重试。"
            kind == FailureKind.CONTAINER_ERROR ->
                "视频格式不受支持" to "文件可能已损坏，或使用了不常见的封装格式。建议用其他应用打开。"
            else -> "播放出错" to "发生了未预期的错误（$errorCodeName）。可以重试，或用其他播放器打开。"
        }

        return Diagnosis(
            kind = kind,
            codec = currentCodec,
            deviceSupportsCodec = codecSupported,
            title = title,
            detail = detail,
            suggestLowerQuality = kind == FailureKind.CODEC_UNSUPPORTED ||
                (kind == FailureKind.DECODER_INIT_FAILED && currentCodec != null),
            suggestExternal = kind == FailureKind.CODEC_UNSUPPORTED ||
                kind == FailureKind.CONTAINER_ERROR ||
                kind == FailureKind.DECODER_INIT_FAILED
        )
    }

    // ================= 4. 结构化日志（供后续统计） =================

    /**
     * 记录一次播放失败。字段刻意压成一行「键=值」，方便以后用脚本统计：
     * 例如想知道「H265 播不了占比」，grep `codec=HEVC` 与 `support=false` 即可。
     */
    fun logFailure(
        error: PlaybackException?,
        diagnosis: Diagnosis,
        url: String,
        height: Int = 0,
        extra: String? = null
    ) {
        val support = deviceSupport()
        val msg = buildString {
            append("kind=").append(diagnosis.kind.name)
            append(" codec=").append(diagnosis.codec?.name ?: "unknown")
            append(" support=").append(diagnosis.deviceSupportsCodec)
            if (height > 0) append(" height=").append(height)
            append(" code=").append(error?.errorCodeName ?: "-")
            append(" sdk=").append(Build.VERSION.SDK_INT)
            append(" dev=").append(Build.MANUFACTURER).append('_').append(Build.MODEL)
            append(" hevc=").append(support.hevc).append('/').append(support.hevcMain10)
            append(" url=").append(url.substringBefore('?').take(120))
            if (!extra.isNullOrBlank()) append(" note=").append(extra)
        }
        android.util.Log.i(TAG, msg)
        com.example.calm.core.LogStore.log(LOG_TAG, msg)
    }

    /** 打开前的预警：编码设备不支持时返回提示文案（不支持的才返回非 null） */
    fun preflightWarning(codec: VideoCodec?, height: Int = 0): String? {
        if (codec == null) return null
        val support = deviceSupport()
        val ok = when (codec) {
            VideoCodec.HEVC -> support.hevc
            VideoCodec.AV1 -> support.av1
            VideoCodec.VP9 -> support.vp9
            VideoCodec.AVC -> support.avc
        }
        if (ok) return null
        val sizeHint = if (height >= 2160) "（4K 片源对软件解码压力很大）" else ""
        return "本机不支持 ${codec.displayName} 硬解码，可能黑屏或有声无画$sizeHint。建议切换较低清晰度，或用其他播放器打开。"
    }
}

/** 视频编码类型 */
enum class VideoCodec(val displayName: String) {
    AVC("H.264"),
    HEVC("H.265 / HEVC"),
    VP9("VP9"),
    AV1("AV1")
}
