package com.example.calm.browser

import com.example.calm.core.JsonListStore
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

    // 三组数据统一走 JsonListStore（原手写 encode/decode 已删除）
    private val bookmarks = JsonListStore(
        storeRef = { it.applicationContext.bhStore },
        key = { androidx.datastore.preferences.core.stringPreferencesKey("bookmarks_json") },
        encode = { b: BookmarkItem ->
            JSONObject()
                .put("url", b.url)
                .put("title", b.title)
                .put("addedAt", b.addedAt)
                .put("folder", b.folder)
        },
        decode = { o ->
            BookmarkItem(
                url = o.optString("url"),
                title = o.optString("title"),
                addedAt = o.optLong("addedAt", 0L),
                folder = o.optString("folder", "")
            )
        }
    )

    private val history = JsonListStore(
        storeRef = { it.applicationContext.bhStore },
        key = { androidx.datastore.preferences.core.stringPreferencesKey("history_json") },
        encode = { h: HistoryItem ->
            JSONObject()
                .put("url", h.url)
                .put("title", h.title)
                .put("visitedAt", h.visitedAt)
        },
        decode = { o ->
            HistoryItem(
                url = o.optString("url"),
                title = o.optString("title"),
                visitedAt = o.optLong("visitedAt", 0L)
            )
        }
    )
    private const val HISTORY_LIMIT = 500

    // ================= 书签 =================

    fun bookmarksFlow(context: Context): Flow<List<BookmarkItem>> = bookmarks.flow(context)

    suspend fun isBookmarked(context: Context, url: String): Boolean =
        bookmarks.current(context).any { it.url == url }

    /**
     * 收藏/取消收藏（返回切换后的状态）。
     * 原实现先在 edit 外读 isBookmarked、再进 edit 写，两步之间若有并发会读到旧状态；
     * 现在判定与写入都在同一个 DataStore 事务里完成。
     */
    suspend fun toggleBookmark(context: Context, url: String, title: String): Boolean {
        var nowBookmarked = false
        bookmarks.edit(context) { list ->
            val exists = list.any { it.url == url }
            nowBookmarked = !exists
            if (exists) list.filterNot { it.url == url }
            else listOf(BookmarkItem(url, title)) + list
        }
        return nowBookmarked
    }

    /** 新增/更新书签（同 URL 覆盖，新条目置顶） */
    suspend fun addBookmark(context: Context, item: BookmarkItem) {
        bookmarks.edit(context) { list -> listOf(item) + list.filterNot { it.url == item.url } }
    }

    suspend fun removeBookmark(context: Context, url: String) {
        bookmarks.edit(context) { list -> list.filterNot { it.url == url } }
    }

    /** 原子更新书签（旧 URL 删除 + 新条目写回同一事务，编辑不再出现瞬时消失） */
    suspend fun updateBookmark(context: Context, oldUrl: String, newItem: BookmarkItem) {
        bookmarks.edit(context) { list ->
            listOf(newItem) + list.filterNot { it.url == oldUrl || it.url == newItem.url }
        }
    }

    // ================= 历史记录 =================

    fun historyFlow(context: Context): Flow<List<HistoryItem>> = history.flow(context)

    /** 记录访问：与最新一条 URL 相同则仅刷新时间，避免同页反复记录 */
    suspend fun addHistory(context: Context, url: String, title: String) {
        history.edit(context) { list ->
            if (list.firstOrNull()?.url == url) {
                listOf(HistoryItem(url, title)) + list.drop(1)
            } else {
                (listOf(HistoryItem(url, title)) + list).take(HISTORY_LIMIT)
            }
        }
    }

    suspend fun removeHistory(context: Context, url: String) {
        history.edit(context) { list -> list.filterNot { it.url == url } }
    }

    suspend fun clearHistory(context: Context) {
        history.replaceAll(context, emptyList())
    }

    // ================= 主页常用网站（书签同步到主页） =================

    /** 主页快捷站点（用户从书签同步而来；空列表时主页显示内置站点） */
    data class QuickSite(val name: String, val url: String)

    private val quickSites = JsonListStore(
        storeRef = { it.applicationContext.bhStore },
        key = { androidx.datastore.preferences.core.stringPreferencesKey("quick_sites_json") },
        encode = { q: QuickSite -> JSONObject().put("name", q.name).put("url", q.url) },
        decode = { o -> QuickSite(o.optString("name"), o.optString("url")) }
    )

    fun quickSitesFlow(context: Context): Flow<List<QuickSite>> = quickSites.flow(context)

    suspend fun addQuickSite(context: Context, name: String, url: String) {
        quickSites.edit(context) { list -> listOf(QuickSite(name, url)) + list.filterNot { it.url == url } }
    }

    suspend fun removeQuickSite(context: Context, url: String) {
        quickSites.edit(context) { list -> list.filterNot { it.url == url } }
    }

    // ================= 备份恢复（合并导入） =================

    /** 合并导入书签：同 URL 远端覆盖，新增追加，按 addedAt 降序 */
    suspend fun mergeBookmarks(context: Context, incoming: List<BookmarkItem>) {
        bookmarks.edit(context) { list ->
            val byUrl = list.associateBy { it.url }.toMutableMap()
            incoming.forEach { byUrl[it.url] = it }
            byUrl.values.sortedByDescending { it.addedAt }
        }
    }

    /** 合并导入历史：同 URL 保留 visitedAt 较新者，整体按时间降序截断 500 */
    suspend fun mergeHistory(context: Context, incoming: List<HistoryItem>) {
        history.edit(context) { list ->
            val byUrl = list.associateBy { it.url }.toMutableMap()
            incoming.forEach { i ->
                val cur = byUrl[i.url]
                if (cur == null || i.visitedAt > cur.visitedAt) byUrl[i.url] = i
            }
            byUrl.values.sortedByDescending { it.visitedAt }.take(HISTORY_LIMIT)
        }
    }

    /** 合并导入常用站点：同 URL 远端覆盖，新增追加 */
    suspend fun mergeQuickSites(context: Context, incoming: List<QuickSite>) {
        quickSites.edit(context) { list ->
            val byUrl = list.associateBy { it.url }.toMutableMap()
            incoming.forEach { byUrl[it.url] = it }
            byUrl.values.toList()
        }
    }
}
