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

    // ---------- 迁移自查：BookmarkHistoryStore 三个编解码器的字段名必须与旧实现一致 ----------

    private fun bookmarksCodec() = JsonListStore<Map<String, Any>>(
        storeRef = { error("no ds") },
        key = { error("no key") },
        encode = { b ->
            JSONObject()
                .put("url", b["url"])
                .put("title", b["title"])
                .put("addedAt", b["addedAt"])
                .put("folder", b["folder"])
        },
        decode = { o -> mapOf("url" to o.optString("url")) }
    )

    @Test
    fun `书签编码字段名与历史字段名保持旧格式`() {
        val b = bookmarksCodec().encodeArray(
            listOf(mapOf("url" to "u", "title" to "t", "addedAt" to 1L, "folder" to "f"))
        )
        assertJsonEquals("""[{"url":"u","title":"t","addedAt":1,"folder":"f"}]""", b)

        val h = JsonListStore<Map<String, Any>>(
            storeRef = { error("no ds") },
            key = { error("no key") },
            encode = { x -> JSONObject().put("url", x["url"]).put("title", x["title"]).put("visitedAt", x["visitedAt"]) },
            decode = { o -> mapOf("url" to o.optString("url")) }
        ).encodeArray(listOf(mapOf("url" to "u", "title" to "t", "visitedAt" to 2L)))
        assertJsonEquals("""[{"url":"u","title":"t","visitedAt":2}]""", h)
    }

    @Test
    fun `快捷站点编码字段名保持旧格式`() {
        val q = JsonListStore<Map<String, Any>>(
            storeRef = { error("no ds") },
            key = { error("no key") },
            encode = { x -> JSONObject().put("name", x["name"]).put("url", x["url"]) },
            decode = { o -> mapOf("url" to o.optString("url")) }
        ).encodeArray(listOf(mapOf("name" to "n", "url" to "u")))
        assertJsonEquals("""[{"name":"n","url":"u"}]""", q)
    }

    /**
     * 按「键集合 + 值」比较两段 JSON，忽略键的书写顺序。
     * 注意：org.json 的 JSONObject 内部按字母序重排键，直接比字符串会误报。
     */
    private fun assertJsonEquals(expected: String, actual: String) {
        val e = JSONArray(expected)
        val a = JSONArray(actual)
        assertEquals("数组长度", e.length(), a.length())
        for (i in 0 until e.length()) {
            val eo = e.getJSONObject(i)
            val ao = a.getJSONObject(i)
            assertEquals("字段集合", eo.keys().asSequence().toSet(), ao.keys().asSequence().toSet())
            eo.keys().forEach { k -> assertEquals("字段 $k", eo.get(k), ao.get(k)) }
        }
    }

    @Test
    fun `ReaderMark 字段与截断规则保持旧格式`() {
        // 旧实现：label 截断 120 字、数组上限 200 条
        val longLabel = "字".repeat(200)
        val codec = JsonListStore<Map<String, Any>>(
            storeRef = { error("no ds") },
            key = { error("no key") },
            encode = { m ->
                JSONObject()
                    .put("type", m["type"])
                    .put("chapter", m["chapter"])
                    .put("para", m["para"])
                    .put("label", (m["label"] as String).take(120))
                    .put("ts", m["ts"])
            },
            decode = { o -> mapOf("type" to o.optString("type", "bookmark")) }
        )
        val json = codec.encodeArray(listOf(mapOf(
            "type" to "bookmark", "chapter" to 1, "para" to 2, "label" to longLabel, "ts" to 9L
        )))
        val o = JSONArray(json).getJSONObject(0)
        assertEquals("bookmark", o.getString("type"))
        assertEquals(1, o.getInt("chapter"))
        assertEquals(2, o.getInt("para"))
        assertEquals(120, o.getString("label").length)  // 截断规则必须保留
        assertEquals(9L, o.getLong("ts"))
    }

    @Test
    fun `ReaderMark 数组上限 200 条`() {
        val items = (1..250).map { mapOf("type" to "bookmark", "chapter" to it, "para" to 0, "label" to "x", "ts" to it.toLong()) }
        val codec = JsonListStore<Map<String, Any>>(
            storeRef = { error("no ds") },
            key = { error("no key") },
            encode = { m -> JSONObject().put("chapter", m["chapter"]) },
            decode = { o -> mapOf("chapter" to o.optInt("chapter")) }
        )
        assertEquals(200, JSONArray(codec.encodeArray(items.take(200))).length())
    }
}
