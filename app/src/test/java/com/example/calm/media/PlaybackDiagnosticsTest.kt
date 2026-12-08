package com.example.calm.media

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放失败诊断 PlaybackDiagnostics.diagnose（纯计算版）单测（2026-12-08 补测：media 此前单测为 0）。
 *
 * 这是播放失败时**给用户的唯一解释**，错了会把人引向错误的处理方式
 * （明明是不支持 HEVC 却让人去查网络，或反过来）。这里只看错误码 + 设备能力 + 当前编码，
 * 不碰解码器查询，因此可以纯 JVM 跑。
 */
class PlaybackDiagnosticsTest {

    private val allSupported = PlaybackDiagnostics.CodecSupport(
        hevc = true, hevcMain10 = true, av1 = true, vp9 = true, avc = true
    )
    private val avcOnly = PlaybackDiagnostics.CodecSupport(
        hevc = false, hevcMain10 = false, av1 = false, vp9 = false, avc = true
    )

    private fun diag(code: Int, codec: VideoCodec?, support: PlaybackDiagnostics.CodecSupport = allSupported) =
        PlaybackDiagnostics.diagnose(code, "ERR", support, codec)

    // ---------- 错误码 → 类别 ----------

    @Test
    fun decoderErrors_withUnsupportedCodec_becomeCodecUnsupported() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        ).forEach { code ->
            val d = diag(code, VideoCodec.HEVC, avcOnly)
            assertEquals("code=$code", PlaybackDiagnostics.FailureKind.CODEC_UNSUPPORTED, d.kind)
            assertFalse(d.deviceSupportsCodec)
            assertTrue(d.title.contains("H.265"))
        }
    }

    @Test
    fun decoderErrors_withSupportedCodec_becomeDecoderInitFailed() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
        ).forEach { code ->
            val d = diag(code, VideoCodec.AVC, allSupported)
            assertEquals("code=$code", PlaybackDiagnostics.FailureKind.DECODER_INIT_FAILED, d.kind)
            assertTrue(d.deviceSupportsCodec)
        }
    }

    @Test
    fun decoderQueryAndAudioInit_becomeDecoderInitFailed() {
        listOf(
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        ).forEach { code ->
            assertEquals(PlaybackDiagnostics.FailureKind.DECODER_INIT_FAILED, diag(code, null).kind)
        }
    }

    @Test
    fun ioErrors_becomeSourceError() {
        listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        ).forEach { code ->
            val d = diag(code, VideoCodec.HEVC)
            assertEquals("code=$code", PlaybackDiagnostics.FailureKind.SOURCE_ERROR, d.kind)
            // 网络问题与编码无关：即使设备不支持 HEVC 也不应说成「无法解码」
            assertFalse(d.suggestExternal)
            assertFalse(d.suggestLowerQuality)
        }
    }

    @Test
    fun parsingErrors_becomeContainerError() {
        listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        ).forEach { code ->
            val d = diag(code, null)
            assertEquals("code=$code", PlaybackDiagnostics.FailureKind.CONTAINER_ERROR, d.kind)
            assertTrue(d.suggestExternal)
        }
    }

    @Test
    fun unknownCode_isUnknown() {
        val d = diag(Int.MIN_VALUE, null)
        assertEquals(PlaybackDiagnostics.FailureKind.UNKNOWN, d.kind)
        assertTrue(d.detail.contains("ERR"))
        assertFalse(d.suggestExternal)
    }

    // ---------- 建议动作 ----------

    @Test
    fun codecUnsupported_suggestsLowerQualityAndExternal() {
        val d = diag(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, VideoCodec.HEVC, avcOnly)
        assertTrue(d.suggestLowerQuality)
        assertTrue(d.suggestExternal)
    }

    @Test
    fun decoderInitFailedWithKnownCodec_suggestsLowerQuality() {
        val d = diag(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, VideoCodec.AVC, allSupported)
        assertTrue(d.suggestLowerQuality)
        assertTrue(d.suggestExternal)
    }

    @Test
    fun decoderInitFailedWithoutCodec_doesNotSuggestLowerQuality() {
        // 连编码都不知道，降画质没有针对性
        val d = diag(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null)
        assertEquals(PlaybackDiagnostics.FailureKind.DECODER_INIT_FAILED, d.kind)
        assertFalse(d.suggestLowerQuality)
        assertTrue(d.suggestExternal)
    }

    // ---------- 文案分支 ----------

    @Test
    fun hevcWithoutMain10_getsSpecificHint() {
        val noMain10 = allSupported.copy(hevcMain10 = false)
        val d = diag(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, VideoCodec.HEVC, noMain10)
        assertEquals("HEVC 10bit 解码失败", d.title)
        assertTrue(d.detail.contains("10bit"))
    }

    @Test
    fun hevcWithMain10_getsGenericDecoderHint() {
        val d = diag(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, VideoCodec.HEVC, allSupported)
        assertEquals("解码器启动失败", d.title)
    }

    @Test
    fun unsupportedHevc_mentionSoftDecodeAbsent() {
        val d = diag(PlaybackException.ERROR_CODE_DECODING_FAILED, VideoCodec.HEVC, avcOnly)
        assertTrue(d.detail.contains("软解码"))
    }

    @Test
    fun unsupportedNonHevc_doesNotMentionSoftDecode() {
        val d = diag(PlaybackException.ERROR_CODE_DECODING_FAILED, VideoCodec.AV1, avcOnly)
        assertEquals("本机无法解码 AV1", d.title)
        assertFalse(d.detail.contains("软解码"))
    }

    @Test
    fun networkError_mentionsNetworkInDetail() {
        val d = diag(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null)
        assertEquals("视频加载失败", d.title)
        assertTrue(d.detail.contains("网络"))
    }

    @Test
    fun diagnosisCarriesCodecThrough() {
        val d = diag(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, VideoCodec.VP9)
        assertEquals(VideoCodec.VP9, d.codec)
    }
}
