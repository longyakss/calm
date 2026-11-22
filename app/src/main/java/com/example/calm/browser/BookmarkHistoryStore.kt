package com.example.calm.browser

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/** 书签条目（folder：书签文件夹名，空 = 未分组） */
data class BookmarkItem(
    val url: String,
    val title: String,
    val addedAt: Long = System.currentTimeMillis(),
    val folder: String = ""
)

/** 历史条目 */
data class HistoryItem(val url: String, val title: String, val visitedAt: Long = System.currentTimeMillis())

/**
 * 书签与历史记录持久化（DataStore + org.json）
 * - 书签：增删查、星标切换
 * - 历史：访问自动记录（上限 500 条）、单条删除、一键清空；连续同一页面只刷新时间不重复记录
 */
object BookmarkHistoryStore {

    private val Context.bhStore by preferencesDataStore(name = "calm_bookmarks_history")
    private val KEY_BOOKMARKS = stringPreferencesKey("bookmarks_json")
    private val KEY_HISTORY = stringPreferencesKey("history_json")
    private const val HISTORY_LIMIT = 500

    // ================= 书签 =================

    fun bookmarksFlow(context: Context): Flow<List<BookmarkItem>> =
        context.applicationContext.bhStore.data.map { prefs -> decodeBookmarks(prefs[KEY_BOOKMARKS]) }

    suspend fun isBookmarked(context: Context, url: String): Boolean =
        bookmarksFlow(context).first().any { it.url == url }

    /** 收藏/取消收藏（返回切换后的状态） */
    suspend fun toggleBookmark(context: Context, url: String, title: String): Boolean {
        val current = isBookmarked(context, url)
        context.applicationContext.bhStore.edit { prefs ->
            val list = decodeBookmarks(prefs[KEY_BOOKMARKS])
            prefs[KEY_BOOKMARKS] = if (current) {
                encodeBookmarks(list.filterNot { it.url == url })
            } else {
                encodeBookmarks(listOf(BookmarkItem(url, title)) + list)
            }
        }
        return !current
    }

    /** 新增/更新书签（同 URL 覆盖，新条目置顶） */
    suspend fun addBookmark(context: Context, item: BookmarkItem) {
        context.applicationContext.bhStore.edit { prefs ->
            val list = decodeBookmarks(prefs[KEY_BOOKMARKS]).filterNot { it.url == item.url }
            prefs[KEY_BOOKMARKS] = encodeBookmarks(listOf(item) + list)
        }
    }

    suspend fun removeBookmark(context: Context, url: String) {
        context.applicationContext.bhStore.edit { prefs ->
            prefs[KEY_BOOKMARKS] = encodeBookmarks(decodeBookmarks(prefs[KEY_BOOKMARKS]).filterNot { it.url == url })
        }
    }

    /** 原子更新书签（旧 URL 删除 + 新条目写回同一事务，编辑不再出现瞬时消失） */
    suspend fun updateBookmark(context: Context, oldUrl: String, newItem: BookmarkItem) {
        context.applicationContext.bhStore.edit { prefs ->
            val list = decodeBookmarks(prefs[KEY_BOOKMARKS]).filterNot { it.url == oldUrl || it.url == newItem.url }
            prefs[KEY_BOOKMARKS] = encodeBookmarks(listOf(newItem) + list)
        }
    }

    // ================= 历史记录 =================

    fun historyFlow(context: Context): Flow<List<HistoryItem>> =
        context.applicationContext.bhStore.data.map { prefs -> decodeHistory(prefs[KEY_HISTORY]) }

    /** 记录访问：与最新一条 URL 相同则仅刷新时间，避免同页反复记录 */
    suspend fun addHistory(context: Context, url: String, title: String) {
        context.applicationContext.bhStore.edit { prefs ->
            val list = decodeHistory(prefs[KEY_HISTORY])
            prefs[KEY_HISTORY] = if (list.firstOrNull()?.url == url) {
                encodeHistory(listOf(HistoryItem(url, title)) + list.drop(1))
            } else {
                encodeHistory((listOf(HistoryItem(url, title)) + list).take(HISTORY_LIMIT))
            }
        }
    }

    suspend fun removeHistory(context: Context, url: String) {
        context.applicationContext.bhStore.edit { prefs ->
            prefs[KEY_HISTORY] = encodeHistory(decodeHistory(prefs[KEY_HISTORY]).filterNot { it.url == url })
        }
    }

    suspend fun clearHistory(context: Context) {
        context.applicationContext.bhStore.edit { prefs ->
            prefs[KEY_HISTORY] = "[]"
        }
    }

    // ================= 主页常用网站（书签同步到主页） =================

    /** 主页快捷站点（用户从书签同步而来；空列表时主页显示内置站点） */
    data class QuickSite(val name: String, val url: String)

    private val KEY_QUICK_SITES = stringPreferencesKey("quick_sites_json")

    fun quickSitesFlow(context: Context): Flow<List<QuickSite>> =
        context.applicationContext.bhStore.data.map { prefs -> decodeQuick(prefs[KEY_QUICK_SITES]) }

    suspend fun addQuickSite(context: Context, name: String, url: String) {
        context.applicationContext.bhStore.edit { prefs ->
            val list = decodeQuick(prefs[KEY_QUICK_SITES]).filterNot { it.url == url }
            prefs[KEY_QUICK_SITES] = encodeQuick(listOf(QuickSite(name, url)) + list)
        }
    }

    suspend fun removeQuickSite(context: Context, url: String) {
        context.applicationContext.bhStore.edit { prefs ->
            prefs[KEY_QUICK_SITES] = encodeQuick(decodeQuick(prefs[KEY_QUICK_SITES]).filterNot { it.url == url })
        }
    }

    private fun decodeQuick(json: String?): List<QuickSite> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            QuickSite(o.optString("name"), o.optString("url"))
        }
    }.getOrDefault(emptyList())

    private fun encodeQuick(list: List<QuickSite>): String {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("name", it.name).put("url", it.url)) }
        return array.toString()
    }

    // ================= 编解码 =================

    private fun encodeBookmarks(list: List<BookmarkItem>): String {
        val array = JSONArray()
        list.forEach {
            array.put(
                JSONObject()
                    .put("url", it.url)
                    .put("title", it.title)
                    .put("addedAt", it.addedAt)
                    .put("folder", it.folder)
            )
        }
        return array.toString()
    }

    private fun decodeBookmarks(json: String?): List<BookmarkItem> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            BookmarkItem(
                url = o.optString("url"),
                title = o.optString("title"),
                addedAt = o.optLong("addedAt"),
                folder = o.optString("folder")
            )
        }
    }.getOrDefault(emptyList())

    private fun encodeHistory(list: List<HistoryItem>): String {
        val array = JSONArray()
        list.forEach { array.put(JSONObject().put("url", it.url).put("title", it.title).put("visitedAt", it.visitedAt)) }
        return array.toString()
    }

    private fun decodeHistory(json: String?): List<HistoryItem> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            HistoryItem(o.optString("url"), o.optString("title"), o.optLong("visitedAt"))
        }
    }.getOrDefault(emptyList())
}
