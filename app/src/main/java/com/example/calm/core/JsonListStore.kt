package com.example.calm.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/**
 * DataStore 里「JSON 数组 ↔ List<T>」的通用读写。
 *
 * 合并前，项目里存在约 12 处几乎逐字相同的样板：
 * ```
 * fun xxxFlow(ctx) = ctx.store.data.map { decode(it[KEY]) }
 * private fun decode(json: String?) = runCatching {
 *     val arr = JSONArray(json ?: "[]")
 *     (0 until arr.length()).map { JSONObject -> T }
 * }.getOrDefault(emptyList())
 * private fun encode(list) = JSONArray().apply { list.forEach { put(JSONObject ...) } }.toString()
 * ```
 * 这里把这三段抽出来，各模块只提供 `encode(T): JSONObject` / `decode(JSONObject): T`。
 *
 * 设计取舍：
 * - **不做统一上限**。各模块语义不同（历史 500、脚本命令 20、书签无限制），
 *   上限由调用方在 `edit` 里自行处理，不在这里偷偷截断。
 * - **key 支持动态**。`ReaderMarks` 用「书路径 sha1」当 key，所以 [keyFactory]
 *   接收 Context 返回 Preferences.Key。
 * - 用 org.json（项目既有依赖），不引入 kotlinx.serialization，保持包体不变。
 *
 * **格式兼容性注意**：`org.json` 的 `JSONObject` 内部按字母序重排键，写出的 JSON 字符串里
 * 字段顺序与 put 顺序不一定一致（如 `{"addedAt":..,"folder":..,"title":..,"url":..}`）。
 * 读回不受影响（解码按字段名取值），但**不要用字符串相等断言「格式未变」**，
 * 应比较「键集合 + 值」（见 JsonListStoreTest 里的 assertJsonEquals）。
 */
class JsonListStore<T>(
    private val storeRef: (Context) -> DataStore<Preferences>,
    private val key: (Context) -> Preferences.Key<String>,
    private val encode: (T) -> JSONObject,
    private val decode: (JSONObject) -> T
) {
    /** 读取为 Flow（读失败返回空列表，不抛异常打断 UI） */
    fun flow(context: Context): Flow<List<T>> =
        storeRef(context).data.map { decodeArray(it[key(context)]) }

    /** 一次性读取当前值 */
    suspend fun current(context: Context): List<T> = flow(context).first()

    /**
     * 原子地修改列表：读 → 变换 → 写，全部在同一个 [edit] 事务内。
     * 调用方在这里实现「新增置顶 / 去重 / 截断上限」等各自语义。
     */
    suspend fun edit(context: Context, transform: (List<T>) -> List<T>) {
        storeRef(context).edit { prefs ->
            val k = key(context)
            val current = decodeArray(prefs[k])
            prefs[k] = encodeArray(transform(current))
        }
    }

    /** 整体替换（云端恢复等场景） */
    suspend fun replaceAll(context: Context, list: List<T>) = edit(context) { list }

    // ---------- 序列化 ----------

    fun decodeArray(json: String?): List<T> = runCatching {
        val arr = JSONArray(json ?: "[]")
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { runCatching { decode(it) }.getOrNull() }
        }
    }.getOrDefault(emptyList())

    fun encodeArray(list: List<T>): String {
        val arr = JSONArray()
        list.forEach { arr.put(encode(it)) }
        return arr.toString()
    }

    /** 单条编解码（供按 key 拆分/组合的场景，如 ReaderMarks 按书路径分 key） */
    fun encodeOne(item: T): JSONObject = encode(item)

    fun decodeOne(o: JSONObject): T = decode(o)

    companion object {
        /** 常用：固定 key 的便捷构造 */
        fun <T> fixed(
            storeRef: (android.content.Context) -> DataStore<Preferences>,
            keyName: String,
            encode: (T) -> JSONObject,
            decode: (JSONObject) -> T
        ) = JsonListStore<T>(storeRef, { stringPreferencesKey(keyName) }, encode, decode)
    }
}
