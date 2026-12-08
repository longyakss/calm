package com.example.calm.media

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 清晰度优先策略的键值解析 VideoQualityPolicy.modeOf（2026-12-08 补测）。
 * 设置里存的是字符串 key，读回时要能容错：未知值、旧值、null 都必须回到 AUTO，
 * 否则用户会看到「空白选中项」或播放器按错误策略选轨。
 */
class VideoQualityPolicyTest {

    @Test
    fun modeOf_recognizesEveryModeKey() {
        VideoQualityPolicy.Mode.values().forEach { mode ->
            assertEquals(mode, VideoQualityPolicy.modeOf(mode.key))
        }
    }

    @Test
    fun modeOf_unknownOrNull_fallsBackToAuto() {
        assertEquals(VideoQualityPolicy.Mode.AUTO, VideoQualityPolicy.modeOf(null))
        assertEquals(VideoQualityPolicy.Mode.AUTO, VideoQualityPolicy.modeOf(""))
        assertEquals(VideoQualityPolicy.Mode.AUTO, VideoQualityPolicy.modeOf("unknown"))
        assertEquals(VideoQualityPolicy.Mode.AUTO, VideoQualityPolicy.modeOf("QUALITY")) // 大小写敏感
    }

    @Test
    fun modeKeysAreUnique() {
        val keys = VideoQualityPolicy.Mode.values().map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun labelsAreNonBlank() {
        // 设置页直接展示这些文案
        VideoQualityPolicy.Mode.values().forEach {
            assertEquals(true, it.label.isNotBlank())
            assertEquals(true, it.desc.isNotBlank())
        }
        assertEquals("auto", VideoQualityPolicy.Mode.AUTO.key)
    }
}
