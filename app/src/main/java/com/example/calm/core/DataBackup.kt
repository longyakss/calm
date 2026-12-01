package com.example.calm.core

import android.content.Context
import android.os.Build
import android.os.Environment
import com.example.calm.browser.BookmarkHistoryStore
import com.example.calm.reader.BookshelfStore
import com.example.calm.reader.ReaderMarks
import com.example.calm.reader.ReaderScene
import com.example.calm.reader.ReaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 数据备份与恢复（阶段 A：本地导出）。
 *
 * 导出内容（用户勾选）：
 * - 书签 / 历史 / 设置（通用设置，不含 AI apiKey 与身份 Cookie）/ 阅读进度
 * 格式：
 * - JSON：全量备份 + 一键恢复（必备）
 * - HTML：仅书签，兼容 Chrome/Edge/Firefox 导入
 * - CSV：书签 / 历史，Excel 可打开查看
 * 落盘：Download/Documents/（全盘权限）或应用专属目录（无权限）。
 *
 * 防御性（§8.5）：写文件失败抛可读异常，由 UI 展示；不静默吞错。
 */
object DataBackup {

    enum class DataType(val label: String) {
        BOOKMARKS("书签"),
        HISTORY("历史"),
        SETTINGS("设置"),
        PROGRESS("阅读进度")
    }

    data class ExportResult(val files: List<File>, val message: String)

    private const val JSON_VERSION = 1

    /** 导出目录：全盘权限 → Download/Documents/；否则应用专属下载目录（无需权限，保证可用） */
    fun exportDir(context: Context): File {
        val hasFullAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                Environment.isExternalStorageManager()
        val dir = if (hasFullAccess) {
            @Suppress("DEPRECATION")
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Documents")
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "Documents")
        }
        return dir.also { it.mkdirs() }
    }

    /** 导出选中数据 → 写文件，返回结果；失败抛可读异常 */
    suspend fun export(context: Context, selected: Set<DataType>): ExportResult =
        withContext(Dispatchers.IO) {
            val ctx = context.applicationContext
            val dir = exportDir(ctx)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val written = mutableListOf<File>()
            try {
                if (selected.isNotEmpty()) {
                    val f = File(dir, "Calm_backup_$stamp.json")
                    f.writeText(buildJson(ctx, selected), Charsets.UTF_8)
                    written += f
                }
                if (DataType.BOOKMARKS in selected) {
                    val h = File(dir, "Calm_bookmarks_$stamp.html")
                    h.writeText(buildBookmarkHtml(ctx), Charsets.UTF_8)
                    written += h
                    val c = File(dir, "Calm_bookmarks_$stamp.csv")
                    c.writeText(buildBookmarkCsv(ctx), Charsets.UTF_8)
                    written += c
                }
                if (DataType.HISTORY in selected) {
                    val c = File(dir, "Calm_history_$stamp.csv")
                    c.writeText(buildHistoryCsv(ctx), Charsets.UTF_8)
                    written += c
                }
                ExportResult(written, "已导出 ${written.size} 个文件到 ${dir.absolutePath}")
            } catch (e: Exception) {
                throw IllegalStateException("导出失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

    // ================= JSON（全量） =================

    private suspend fun buildJson(context: Context, selected: Set<DataType>): String {
        val root = JSONObject()
            .put("version", JSON_VERSION)
            .put("ts", System.currentTimeMillis())
        if (DataType.BOOKMARKS in selected) {
            val bm = BookmarkHistoryStore.bookmarksFlow(context).first()
            root.put("bookmarks", JSONArray().apply {
                bm.forEach {
                    put(JSONObject().put("url", it.url).put("title", it.title)
                        .put("addedAt", it.addedAt).put("folder", it.folder))
                }
            })
            val qs = BookmarkHistoryStore.quickSitesFlow(context).first()
            root.put("quickSites", JSONArray().apply {
                qs.forEach { put(JSONObject().put("name", it.name).put("url", it.url)) }
            })
        }
        if (DataType.HISTORY in selected) {
            val h = BookmarkHistoryStore.historyFlow(context).first()
            root.put("history", JSONArray().apply {
                h.forEach {
                    put(JSONObject().put("url", it.url).put("title", it.title).put("visitedAt", it.visitedAt))
                }
            })
        }
        if (DataType.SETTINGS in selected) {
            root.put("settings", buildSettingsJson(context))
        }
        if (DataType.PROGRESS in selected) {
            root.put("progress", buildProgressJson(context))
        }
        return root.toString()
    }

    private suspend fun buildSettingsJson(context: Context): JSONObject {
        val o = JSONObject()
        // 主题
        val theme = context.getSharedPreferences("calm_theme_prefs", Context.MODE_PRIVATE)
        o.put("theme", JSONObject()
            .put("darkModeMode", theme.getString("darkModeMode", "system") ?: "system")
            .put("themeColor", theme.getString("themeColor", "BLUE") ?: "BLUE")
            .put("eyeShieldEnabled", theme.getBoolean("eyeShieldEnabled", false))
            .put("eyeShieldAlpha", theme.getFloat("eyeShieldAlpha", 0.25f).toDouble())
        )
        // 阅读排版 ×3 场景
        val styleObj = JSONObject()
        ReaderScene.entries.forEach { scene ->
            val s = ReaderSettings.load(context, scene)
            styleObj.put(scene.key, JSONObject()
                .put("fontSize", s.fontSize)
                .put("lineSpacing", s.lineSpacing.toDouble())
                .put("paragraphSpacing", s.paragraphSpacing)
                .put("hPadding", s.horizontalPadding)
                .put("skin", s.skin.name)
                .put("customFontPath", s.customFontPath ?: "")
                .put("firstIndent", s.firstLineIndent)
            )
        }
        o.put("readerStyle", styleObj)
        // 强制内置播放器
        val video = context.getSharedPreferences("calm_settings_prefs", Context.MODE_PRIVATE)
        o.put("forceInternalPlayer", video.getBoolean("forceInternalPlayer", true))
        // GitHub 加速
        val gh = context.getSharedPreferences("calm_github_prefs", Context.MODE_PRIVATE)
        o.put("github", JSONObject()
            .put("ghDirect", gh.getBoolean("ghDirect", false))
            .put("ghMirrorEnabled", gh.getBoolean("ghMirrorEnabled", false))
            .put("ghMirrorTemplate", gh.getString("ghMirrorTemplate", "https://ghfast.top/") ?: "")
        )
        // TTS 朗读源（原样导出持久化 JSON，恢复时直接写回）
        val tts = context.getSharedPreferences("calm_tts_settings", Context.MODE_PRIVATE)
        o.put("ttsSource", tts.getString("source", null) ?: "")
        return o
    }

    private suspend fun buildProgressJson(context: Context): JSONObject {
        val books = BookshelfStore.currentBooks(context)
        val marksObj = JSONObject()
        books.forEach { b ->
            val marks = ReaderMarks.marksFlow(context, b.path).first()
            if (marks.isNotEmpty()) {
                marksObj.put(ReaderMarks.keyOf(b.path), JSONArray(ReaderMarks.encode(marks)))
            }
        }
        return JSONObject()
            .put("books", JSONArray(BookshelfStore.encode(books)))
            .put("marks", marksObj)
    }

    // ================= HTML（书签，Netscape 格式） =================

    private suspend fun buildBookmarkHtml(context: Context): String {
        val bm = BookmarkHistoryStore.bookmarksFlow(context).first()
        val sb = StringBuilder()
        sb.append("<!DOCTYPE NETSCAPE-Bookmark-file-1>\n")
        sb.append("<!-- This is an automatically generated file.\n")
        sb.append("     It will be read and overwritten.\n     DO NOT EDIT! -->\n")
        sb.append("<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n")
        sb.append("<TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n<DL><p>\n")
        bm.forEach { b ->
            val folder = b.folder.trim()
            if (folder.isNotEmpty()) {
                sb.append("    <DT><H3>").append(escapeHtml(folder)).append("</H3>\n    <DL><p>\n")
            }
            sb.append("        <DT><A HREF=\"").append(escapeHtml(b.url))
                .append("\" ADD_DATE=\"").append(b.addedAt / 1000).append("\">")
                .append(escapeHtml(b.title)).append("</A>\n")
            if (folder.isNotEmpty()) {
                sb.append("    </DL><p>\n")
            }
        }
        sb.append("</DL><p>\n")
        return sb.toString()
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // ================= CSV =================

    private suspend fun buildBookmarkCsv(context: Context): String {
        val bm = BookmarkHistoryStore.bookmarksFlow(context).first()
        val sb = StringBuilder("url,title,addedAt,folder\r\n")
        bm.forEach { b ->
            sb.append(csvField(b.url)).append(',').append(csvField(b.title)).append(',')
                .append(b.addedAt).append(',').append(csvField(b.folder)).append("\r\n")
        }
        return sb.toString()
    }

    private suspend fun buildHistoryCsv(context: Context): String {
        val h = BookmarkHistoryStore.historyFlow(context).first()
        val sb = StringBuilder("url,title,visitedAt\r\n")
        h.forEach { it ->
            sb.append(csvField(it.url)).append(',').append(csvField(it.title)).append(',')
                .append(it.visitedAt).append("\r\n")
        }
        return sb.toString()
    }

    private fun csvField(s: String): String {
        val needsQuote = s.contains(',') || s.contains('"') || s.contains('\n') || s.contains('\r')
        val escaped = s.replace("\"", "\"\"")
        return if (needsQuote) "\"$escaped\"" else escaped
    }
}
