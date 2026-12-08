package com.example.calm.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 解析器共用的 URL 识别 VideoUrl 单测（2026-12-08 补测：downloader 此前单测为 0）。
 *
 * 重点锁住「按主机名判定」而不是字符串包含：大小写、子域、伪装域名、非 http 协议、
 * 非法 URL 都要给出确定结果。
 */
class VideoUrlTest {

    @Test
    fun bilibili_recognizesVideoPagesAndShortLinks() {
        assertTrue(VideoUrl.isBilibili("https://www.bilibili.com/video/BV1GJ411x7h7"))
        assertTrue(VideoUrl.isBilibili("https://m.bilibili.com/video/BV1GJ411x7h7?p=2"))
        assertTrue(VideoUrl.isBilibili("https://b23.tv/AbCdEf"))
        assertTrue(VideoUrl.isBilibili("https://bilibili.com/video/BV1GJ411x7h7"))
    }

    @Test
    fun bilibili_ignoresCase() {
        assertTrue(VideoUrl.isBilibili("HTTPS://WWW.BILIBILI.COM/VIDEO/BV1GJ411x7h7"))
        assertTrue(VideoUrl.isBilibili("https://B23.TV/AbCdEf"))
    }

    @Test
    fun bilibili_rejectsLookalikeDomains() {
        assertFalse(VideoUrl.isBilibili("https://notbilibili.com/video/x"))
        assertFalse(VideoUrl.isBilibili("https://bilibili.com.evil.com/video/x"))
        assertFalse(VideoUrl.isBilibili("https://evil.com/?u=https://bilibili.com/video/BV1GJ411x7h7"))
        assertFalse(VideoUrl.isBilibili("https://b23.tv.evil.com/x"))
    }

    @Test
    fun bilibili_rejectsNonUrl() {
        assertFalse(VideoUrl.isBilibili(""))
        assertFalse(VideoUrl.isBilibili("not a url"))
        assertFalse(VideoUrl.isBilibili("file:///sdcard/bilibili.com/video/x"))
    }

    @Test
    fun bvid_extractsTwelveCharId() {
        assertEquals("BV1GJ411x7h7", VideoUrl.bvid("https://www.bilibili.com/video/BV1GJ411x7h7/?p=1"))
        assertEquals("BV1GJ411x7h7", VideoUrl.bvid("BV1GJ411x7h7"))
        assertNull(VideoUrl.bvid("https://www.bilibili.com/video/av170001"))
        assertNull(VideoUrl.bvid("BV1GJ411x7"))     // 少一位
        // 多一位时正则仍取前 12 位（可作为合法 BV 号前缀匹配），行为锁定为「取出前 12 位」
        assertEquals("BV1GJ411x7h7", VideoUrl.bvid("BV1GJ411x7h77"))
    }

    @Test
    fun youtube_recognizesCommonPageForms() {
        listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://YOUTUBE.COM/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://www.youtube-nocookie.com/embed/dQw4w9WgXcQ",
        ).forEach { assertTrue(it, VideoUrl.isYouTube(it)) }
    }

    @Test
    fun youtube_rejectsLookalikeDomains() {
        assertFalse(VideoUrl.isYouTube("https://notyoutube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(VideoUrl.isYouTube("https://youtube.com.evil.com/watch?v=x"))
        assertFalse(VideoUrl.isYouTube("https://youtu.be.evil.com/x"))
        assertFalse(VideoUrl.isYouTube(""))
    }

    @Test
    fun youtubeVideoId_supportsAllUrlShapes() {
        val id = "dQw4w9WgXcQ"
        listOf(
            "https://www.youtube.com/watch?v=$id",
            "https://www.youtube.com/watch?list=PL1&v=$id&t=30",
            "https://m.youtube.com/watch?app=desktop&v=$id",
            "https://www.youtube.com/shorts/$id",
            "https://www.youtube.com/embed/$id",
            "https://youtu.be/$id",
            "https://youtu.be/$id?t=10",
        ).forEach { assertEquals(it, id, VideoUrl.youtubeVideoId(it)) }
    }

    @Test
    fun youtubeVideoId_rejectsWrongLengthOrMissing() {
        assertNull(VideoUrl.youtubeVideoId("https://www.youtube.com/watch?v=short"))
        assertNull(VideoUrl.youtubeVideoId("https://www.youtube.com/"))
        assertNull(VideoUrl.youtubeVideoId(""))
        // 11 位里含非法字符（如 %）时不应误判
        assertNull(VideoUrl.youtubeVideoId("https://www.youtube.com/watch?v=abc%defghij"))
    }

    @Test
    fun resolversDelegateToVideoUrl() {
        // 两个解析器的公开入口与 VideoUrl 结论一致（防止以后改了一边忘了另一边）
        assertEquals(VideoUrl.isBilibili("https://b23.tv/x"), BilibiliResolver.isBilibiliPage("https://b23.tv/x"))
        assertEquals(VideoUrl.isYouTube("https://youtu.be/dQw4w9WgXcQ"), YouTubeResolver.isYouTubePage("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals(VideoUrl.bvid("https://www.bilibili.com/video/BV1GJ411x7h7"), BilibiliResolver.bvidFrom("https://www.bilibili.com/video/BV1GJ411x7h7"))
        assertEquals(VideoUrl.youtubeVideoId("https://youtu.be/dQw4w9WgXcQ"), YouTubeResolver.videoIdFrom("https://youtu.be/dQw4w9WgXcQ"))
    }
}
