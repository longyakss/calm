package com.example.calm.reader

import com.example.calm.core.JsonListStore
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

    fun keyOf(bookPath: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
            .digest(bookPath.toByteArray()).joinToString("") { "%02x".format(it) }
        return "marks_$digest"
    }

    /**
     * 每本书一个 key（路径 sha1），故用动态 keyFactory。
     * 上限 200 条与 label 截断 120 字的原有语义保留在 encode 里。
     */
    private fun storeFor(bookPath: String) = JsonListStore(
        storeRef = { it.applicationContext.readerMarksStore },
        key = { androidx.datastore.preferences.core.stringPreferencesKey(keyOf(bookPath)) },
        encode = codec::encodeOne,
        decode = codec::decodeOne
    )

    fun marksFlow(context: Context, bookPath: String): Flow<List<ReaderMark>> =
        storeFor(bookPath).flow(context)

    suspend fun addMark(context: Context, bookPath: String, mark: ReaderMark) {
        storeFor(bookPath).edit(context) { list ->
            // 同章节/段落/类型去重，新条目置顶，整体上限 200 条（与旧实现一致）
            (listOf(mark) + list.filterNot {
                it.chapter == mark.chapter && it.para == mark.para && it.type == mark.type
            }).take(200)
        }
    }

    suspend fun removeMark(context: Context, bookPath: String, mark: ReaderMark) {
        storeFor(bookPath).edit(context) { list -> list.filterNot { it.ts == mark.ts } }
    }

    /** 公开（CloudSync 云端合并要用）：复用同一套编解码，避免两处格式漂移 */
    fun parse(json: String?): List<ReaderMark> = codec.decodeArray(json)

    /** 公开：写盘与云端上传共用；保留 200 条上限与 label 截断 */
    fun encode(list: List<ReaderMark>): String = codec.encodeArray(list.take(200))

    /** 与 Key 无关的编解码器（storeFor 按书路径给 key，这里只要格式） */
    private val codec = JsonListStore<ReaderMark>(
        storeRef = { error("codec 不访问 DataStore") },
        key = { error("codec 不使用 key") },
        encode = { m ->
            JSONObject()
                .put("type", m.type)
                .put("chapter", m.chapter)
                .put("para", m.para)
                .put("label", m.label.take(120))
                .put("ts", m.ts)
        },
        decode = { o ->
            ReaderMark(
                type = o.optString("type", "bookmark"),
                chapter = o.optInt("chapter", 0),
                para = o.optInt("para", 0),
                label = o.optString("label", ""),
                ts = o.optLong("ts", 0L)
            )
        }
    )
}
