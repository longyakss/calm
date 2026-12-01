package com.example.calm.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JsonListStore 的编解码语义测试（第4批重构新增）。
 *
 * 重点验证「迁移前后数据格式完全一致」——这是把 6 个模块手写 encode/decode
 * 换成 JsonListStore 时最大的风险点：key 或字段名一旦不同，用户已有数据就读不出来了。
 */
class JsonListStoreTest {

    private data class Item(val id: String, val name: String, val tags: List<String>, val enabled: Boolean)

    /** 与 UserscriptManager 迁移前的原实现逐字一致的 decode，用来对比 */
    private fun legacyDecode(json: String?): List<Item> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val rules = o.optJSONArray("tags")
            Item(
                id = o.optString("id", "fallback"),
                name = o.optString("name", "未命名"),
                tags = (0 until (rules?.length() ?: 0)).mapNotNull { rules?.optString(it) },
                enabled = o.optBoolean("enabled", true)
            )
        }
    }.getOrDefault(emptyList())

    private fun legacyEncode(items: List<Item>): String {
        val array = JSONArray()
        items.forEach { s ->
            array.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("tags", JSONArray().apply { s.tags.forEach { put(it) } })
                    .put("enabled", s.enabled)
            )
        }
        return array.toString()
    }

    /** 构造一个不落盘的 JsonListStore 只测编解码 */
    private fun codec() = JsonListStore<Item>(
        storeRef = { error("不应在编解码测试里访问 DataStore") },
        key = { error("不应在编解码测试里访问 key") },
        encode = { s ->
            JSONObject()
                .put("id", s.id)
                .put("name", s.name)
                .put("tags", JSONArray().apply { s.tags.forEach { put(it) } })
                .put("enabled", s.enabled)
        },
        decode = { o ->
            val rules = o.optJSONArray("tags")
            Item(
                id = o.optString("id", "fallback"),
                name = o.optString("name", "未命名"),
                tags = (0 until (rules?.length() ?: 0)).mapNotNull { rules?.optString(it) },
                enabled = o.optBoolean("enabled", true)
            )
        }
    )

    private val sample = listOf(
        Item("a1", "脚本甲", listOf("*://a.com/*", "*://b.com/*"), true),
        Item("b2", "脚本乙", emptyList(), false)
    )

    @Test
    fun `新实现编码结果与旧实现完全一致`() {
        val legacy = legacyEncode(sample)
        val fresh = codec().encodeArray(sample)
        assertEquals("JSON 字符串必须逐字相同，否则旧数据格式会漂移", legacy, fresh)
    }

    @Test
    fun `新实现能解码旧实现产生的数据`() {
        val legacyJson = legacyEncode(sample)
        val decoded = codec().decodeArray(legacyJson)
        assertEquals(sample, decoded)
    }

    @Test
    fun `旧实现能解码新实现产生的数据`() {
        val freshJson = codec().encodeArray(sample)
        val decoded = legacyDecode(freshJson)
        assertEquals(sample, decoded)
    }

    @Test
    fun `往返编解码保持不变`() {
        val s = codec()
        assertEquals(sample, s.decodeArray(s.encodeArray(sample)))
    }

    @Test
    fun `空值 null 与空串都解出空列表`() {
        val s = codec()
        assertTrue(s.decodeArray(null).isEmpty())
        assertTrue(s.decodeArray("").isEmpty())
        assertTrue(s.decodeArray("[]").isEmpty())
    }

    @Test
    fun `损坏的 JSON 不抛异常而是返回空列表`() {
        val s = codec()
        assertTrue(s.decodeArray("{不是数组}").isEmpty())
        assertTrue(s.decodeArray("[[[").isEmpty())
    }

    @Test
    fun `数组中混入非对象元素时跳过而不是整体失败`() {
        val json = """[{"id":"x","name":"好","tags":[],"enabled":true}, 123, null]"""
        val decoded = codec().decodeArray(json)
        assertEquals(1, decoded.size)
        assertEquals("x", decoded[0].id)
    }

    @Test
    fun `缺失字段使用各自的默认值`() {
        val decoded = codec().decodeArray("""[{"id":"only"}]""")
        assertEquals(1, decoded.size)
        assertEquals("only", decoded[0].id)
        assertEquals("未命名", decoded[0].name)
        assertTrue(decoded[0].enabled)     // 默认 true，与旧实现一致
        assertTrue(decoded[0].tags.isEmpty())
    }
}
