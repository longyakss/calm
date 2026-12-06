package com.example.calm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RemoteConfig 纯逻辑单测（parse / encode / decode 往返，不动网络与 DataStore）。
 *
 * 覆盖定版 #2 的容错契约：
 * - 字段缺失 → 回退该字段内置默认，不整体丢弃
 * - 非法 JSON → 整体失败（由上层三级换源）
 * - encode/decode 往返一致性
 * - notice 可空处理
 */
class RemoteConfigTest {

    private fun defaultConfig() = RemoteConfig.Config(
        githubMirrors = RemoteConfig.Defaults.githubMirrors,
        rsshubInstances = RemoteConfig.Defaults.rsshubInstances,
        adblockSources = RemoteConfig.Defaults.adblockSources,
        featureFlags = emptyMap(),
    )

    // ================= parse =================

    @Test
    fun parse_fullJson_picksAllRemoteValues() {
        val json = """
            {
              "githubMirrors": ["https://ghfast.top", "https://mirror.example"],
              "rsshubInstances": ["https://rsshub.a", "https://rsshub.b"],
              "adblockSources": ["https://a.net/domains.txt"],
              "featureFlags": {"youtubeDownload": false, "bilibiliDownload": true},
              "notice": {"level": "warn", "text": "今晚维护"}
            }
        """.trimIndent()
        val c = RemoteConfig.parse(json)
        assertEquals(listOf("https://ghfast.top", "https://mirror.example"), c.githubMirrors)
        assertEquals(listOf("https://rsshub.a", "https://rsshub.b"), c.rsshubInstances)
        assertEquals(listOf("https://a.net/domains.txt"), c.adblockSources)
        assertEquals(false, c.featureFlags["youtubeDownload"])
        assertEquals(true, c.featureFlags["bilibiliDownload"])
        assertEquals("warn", c.notice?.level)
        assertEquals("今晚维护", c.notice?.text)
    }

    @Test
    fun parse_missingFields_fallsBackToBuiltinPerField() {
        val json = """{"githubMirrors": ["https://only-mirror"]}"""
        val c = RemoteConfig.parse(json)
        // 有远程值的字段取远程
        assertEquals(listOf("https://only-mirror"), c.githubMirrors)
        // 缺失字段回退内置
        assertEquals(RemoteConfig.Defaults.rsshubInstances, c.rsshubInstances)
        assertEquals(RemoteConfig.Defaults.adblockSources, c.adblockSources)
        assertTrue(c.featureFlags.isEmpty())
        assertNull(c.notice)
    }

    @Test
    fun parse_emptyListField_fallsBackToBuiltin() {
        val json = """{"githubMirrors": [], "rsshubInstances": [""]}"""
        val c = RemoteConfig.parse(json)
        assertEquals(RemoteConfig.Defaults.githubMirrors, c.githubMirrors)
        assertEquals(RemoteConfig.Defaults.rsshubInstances, c.rsshubInstances)
    }

    @Test
    fun parse_invalidJson_throws() {
        // 不是合法 JSON → parse 抛，供上层换源
        val thrown = runCatching { RemoteConfig.parse("not-json{{") }
        assertTrue("非法 JSON 应抛异常", thrown.isFailure)
    }

    @Test
    fun parse_noticeBlankText_ignored() {
        val json = """{"notice": {"level": "info", "text": ""}}"""
        assertNull(RemoteConfig.parse(json).notice)
    }

    @Test
    fun parse_noticeMissingLevel_defaultsToInfo() {
        val json = """{"notice": {"text": "hello"}}"""
        assertEquals("info", RemoteConfig.parse(json).notice?.level)
    }

    // ================= encode / decode 往返 =================

    @Test
    fun encodeDecode_roundTrip_preservesContent() {
        val original = RemoteConfig.Config(
            githubMirrors = listOf("https://ghfast.top"),
            rsshubInstances = listOf("https://rsshub.a", "https://rsshub.app"),
            adblockSources = listOf("https://a.net/domains.txt"),
            featureFlags = mapOf("youtubeDownload" to false, "foo" to true),
            notice = RemoteConfig.Notice("warn", "维护中"),
        )
        val decoded = RemoteConfig.decode(RemoteConfig.encode(original))
        assertEquals(original.githubMirrors, decoded.githubMirrors)
        assertEquals(original.rsshubInstances, decoded.rsshubInstances)
        assertEquals(original.adblockSources, decoded.adblockSources)
        assertEquals(original.featureFlags, decoded.featureFlags)
        assertEquals(original.notice?.level, decoded.notice?.level)
        assertEquals(original.notice?.text, decoded.notice?.text)
    }

    @Test
    fun decode_invalidJson_returnsSafeDefault() {
        // decode 是「读缓存」路径：坏了不能崩，回退默认
        val c = RemoteConfig.decode("garbage")
        assertEquals(RemoteConfig.Defaults.githubMirrors, c.githubMirrors)
        assertTrue(c.featureFlags.isEmpty())
    }

    @Test
    fun defaultConfig_hasNonEmptyBuiltins() {
        val d = defaultConfig()
        assertTrue(d.githubMirrors.isNotEmpty())
        assertTrue(d.rsshubInstances.isNotEmpty())
        assertTrue(d.adblockSources.isNotEmpty())
    }

    @Test
    fun featureFlag_absentDefaultsToEnabled() {
        // featureFlags 缺某键 → 消费方按「缺省允许」处理（resolution 只拦截显式 false）
        val c = RemoteConfig.parse("""{"featureFlags": {"youtubeDownload": false}}""")
        assertFalse(c.featureFlags.containsKey("bilibiliDownload"))
        // 显式 false 会被拦截，缺省键不写 false
        assertEquals(false, c.featureFlags["youtubeDownload"])
    }
}
