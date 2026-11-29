package com.example.calm.reader

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.readerMarksStore by preferencesDataStore("calm_reader_marks")

/**
 * 阅读器书签/划线（功能清单 #12）：
 * - 每本书一个 key（路径 sha1），值是 JSON 数组
 * - type: "bookmark" = 章节书签；"note" = 划线（保存原文片段）
 * - 定位 = (chapter, para)：para 是该章段落序号（UnifiedTextReaderView 的列表序）
 */
data class ReaderMark(
    val type: String,        // "bookmark" | "note"
    val chapter: Int,
    val para: Int,
    val label: String,       // 书签备注 / 划线原文（截断）
    val ts: Long
)

object ReaderMarks {

    private fun keyOf(bookPath: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
            .digest(bookPath.toByteArray()).joinToString("") { "%02x".format(it) }
        return "marks_$digest"
    }

    fun marksFlow(context: Context, bookPath: String): Flow<List<ReaderMark>> =
        context.readerMarksStore.data.map { prefs ->
            parse(prefs[stringPreferencesKey(keyOf(bookPath))])
        }

    suspend fun addMark(context: Context, bookPath: String, mark: ReaderMark) {
        context.readerMarksStore.edit { prefs ->
            val list = parse(prefs[stringPreferencesKey(keyOf(bookPath))])
                .filterNot { it.chapter == mark.chapter && it.para == mark.para && it.type == mark.type }
                .toMutableList()
            list.add(0, mark) // 新的在前
            prefs[stringPreferencesKey(keyOf(bookPath))] = encode(list)
        }
    }

    suspend fun removeMark(context: Context, bookPath: String, mark: ReaderMark) {
        context.readerMarksStore.edit { prefs ->
            val list = parse(prefs[stringPreferencesKey(keyOf(bookPath))])
                .filterNot { it.ts == mark.ts }
            prefs[stringPreferencesKey(keyOf(bookPath))] = encode(list)
        }
    }

    private fun parse(json: String?): List<ReaderMark> = runCatching {
        val arr = JSONArray(json ?: "[]")
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            ReaderMark(
                type = o.optString("type", "bookmark"),
                chapter = o.optInt("chapter", 0),
                para = o.optInt("para", 0),
                label = o.optString("label", ""),
                ts = o.optLong("ts", 0L)
            )
        }
    }.getOrDefault(emptyList())

    private fun encode(list: List<ReaderMark>): String {
        val arr = JSONArray()
        list.take(200).forEach { m ->
            arr.put(JSONObject().apply {
                put("type", m.type)
                put("chapter", m.chapter)
                put("para", m.para)
                put("label", m.label.take(120))
                put("ts", m.ts)
            })
        }
        return arr.toString()
    }
}
