package com.example.calm.core

import android.content.Context
import android.os.Build
import android.os.Environment
import com.example.calm.browser.BookmarkHistoryStore
import com.example.calm.browser.BookmarkItem
import com.example.calm.browser.HistoryItem
import com.example.calm.browser.VideoPlayPolicy
import com.example.calm.plugins.GithubProxyManager
import com.example.calm.reader.BookshelfStore
import com.example.calm.reader.ReaderMarks
import com.example.calm.reader.ReaderScene
import com.example.calm.reader.ReaderSettings
import com.example.calm.reader.ReaderSkin
import com.example.calm.vault.PasswordVaultRepository
import com.example.calm.vault.VaultEntry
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

    /** 全量 JSON（所有数据类型）；供 WebDAV 云同步复用 */
    suspend fun buildFullJson(context: Context): String =
        buildJson(context.applicationContext, DataType.entries.toSet())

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

    // ================= 导入（阶段 B：合并恢复） =================

    data class ImportResult(val message: String)

    /** 从备份 JSON 合并导入；不清空本地，同 URL/同路径去重合并。失败抛可读异常 */
    suspend fun import(context: Context, jsonText: String): ImportResult = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        try {
            val root = JSONObject(jsonText)
            val parts = mutableListOf<String>()

            root.optJSONArray("bookmarks")?.let { arr ->
                val items = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        BookmarkItem(
                            url = it.optString("url"),
                            title = it.optString("title"),
                            addedAt = it.optLong("addedAt", 0L),
                            folder = it.optString("folder", "")
                        )
                    }
                }.filter { it.url.isNotBlank() }
                if (items.isNotEmpty()) {
                    BookmarkHistoryStore.mergeBookmarks(ctx, items)
                    parts += "书签 ${items.size} 条"
                }
            }
            root.optJSONArray("quickSites")?.let { arr ->
                val items = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        BookmarkHistoryStore.QuickSite(it.optString("name"), it.optString("url"))
                    }
                }.filter { it.url.isNotBlank() }
                if (items.isNotEmpty()) {
                    BookmarkHistoryStore.mergeQuickSites(ctx, items)
                    parts += "常用站点 ${items.size} 个"
                }
            }
            root.optJSONArray("history")?.let { arr ->
                val items = (0 until arr.length()).mapNotNull { i ->
                    arr.optJSONObject(i)?.let {
                        HistoryItem(it.optString("url"), it.optString("title"), it.optLong("visitedAt", 0L))
                    }
                }.filter { it.url.isNotBlank() }
                if (items.isNotEmpty()) {
                    BookmarkHistoryStore.mergeHistory(ctx, items)
                    parts += "历史 ${items.size} 条"
                }
            }
            root.optJSONObject("settings")?.let { restoreSettings(ctx, it); parts += "设置" }
            root.optJSONObject("progress")?.let {
                val n = restoreProgress(ctx, it)
                if (n > 0) parts += "阅读进度 $n 本"
            }

            ImportResult(
                if (parts.isEmpty()) "备份文件中没有可导入的数据"
                else "导入完成：${parts.joinToString("、")}"
            )
        } catch (e: Exception) {
            throw IllegalStateException("导入失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private suspend fun restoreSettings(context: Context, s: JSONObject) {
        s.optJSONObject("theme")?.let { t ->
            ThemeManager.applyDarkModeMode(t.optString("darkModeMode", ThemeManager.MODE_SYSTEM))
            ThemeManager.AppThemeColor.entries.firstOrNull { it.name == t.optString("themeColor") }
                ?.let { ThemeManager.applyThemeColor(it) }
            ThemeManager.applyEyeShieldEnabled(t.optBoolean("eyeShieldEnabled", false))
            ThemeManager.applyEyeShieldAlpha(t.optDouble("eyeShieldAlpha", 0.25).toFloat())
        }
        s.optJSONObject("readerStyle")?.let { styles ->
            ReaderScene.entries.forEach { scene ->
                styles.optJSONObject(scene.key)?.let { o ->
                    val cur = ReaderSettings.load(context, scene)
                    ReaderSettings.save(context, scene, cur.copy(
                        fontSize = o.optInt("fontSize", cur.fontSize),
                        lineSpacing = o.optDouble("lineSpacing", cur.lineSpacing.toDouble()).toFloat(),
                        paragraphSpacing = o.optInt("paragraphSpacing", cur.paragraphSpacing),
                        horizontalPadding = o.optInt("hPadding", cur.horizontalPadding),
                        skin = runCatching { ReaderSkin.valueOf(o.optString("skin", cur.skin.name)) }
                            .getOrDefault(cur.skin),
                        customFontPath = o.optString("customFontPath", "").ifBlank { null },
                        firstLineIndent = o.optBoolean("firstIndent", cur.firstLineIndent)
                    ))
                }
            }
        }
        if (s.has("forceInternalPlayer")) {
            VideoPlayPolicy.applyForceInternalPlayer(s.getBoolean("forceInternalPlayer"))
        }
        s.optJSONObject("github")?.let { gh ->
            if (gh.has("ghDirect")) {
                context.getSharedPreferences("calm_github_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("ghDirect", gh.getBoolean("ghDirect")).apply()
            }
            if (gh.has("ghMirrorEnabled")) GithubProxyManager.mirrorEnabled = gh.getBoolean("ghMirrorEnabled")
            if (gh.has("ghMirrorTemplate")) GithubProxyManager.mirrorTemplate = gh.getString("ghMirrorTemplate")
        }
        if (s.has("ttsSource")) {
            val v = s.optString("ttsSource", "")
            if (v.isNotBlank()) {
                context.getSharedPreferences("calm_tts_settings", Context.MODE_PRIVATE)
                    .edit().putString("source", v).apply()
            }
        }
    }

    private suspend fun restoreProgress(context: Context, p: JSONObject): Int {
        val books = BookshelfStore.decode(p.optJSONArray("books")?.toString() ?: "[]")
        if (books.isNotEmpty()) BookshelfStore.replaceAll(context, books)
        val marksObj = p.optJSONObject("marks")
        if (marksObj != null) {
            val entryMap = BookshelfStore.currentBooks(context)
                .associate { ReaderMarks.keyOf(it.path) to it.path }
            marksObj.keys().forEach { key ->
                val localPath = entryMap[key] ?: return@forEach
                val list = ReaderMarks.parse(marksObj.optJSONArray(key)?.toString())
                list.forEach { ReaderMarks.addMark(context, localPath, it) }
            }
        }
        return books.size
    }

    // ================= 密码库导出（阶段 C） =================

    enum class VaultFormat(val label: String) {
        JSON("JSON（明文）"),
        CSV("CSV（明文，可导入 Bitwarden/1Password/KeePass）"),
        CALMBACKUP("加密 .calmbackup")
    }

    /** 导出密码库（单独，不与常规数据混合）。JSON/CSV 为明文，.calmbackup 用导出密码加密 */
    suspend fun exportVault(
        context: Context,
        formats: Set<VaultFormat>,
        exportPassword: String?
    ): ExportResult = withContext(Dispatchers.IO) {
        val ctx = context.applicationContext
        if (!PasswordVaultRepository.isInitialized(ctx)) {
            throw IllegalStateException("尚未设置密码库")
        }
        val entries = PasswordVaultRepository.loadEntries(ctx)
        val dir = exportDir(ctx)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val written = mutableListOf<File>()
        try {
            if (VaultFormat.JSON in formats) {
                val f = File(dir, "Calm_vault_$stamp.json")
                f.writeText(buildVaultJson(entries), Charsets.UTF_8)
                written += f
            }
            if (VaultFormat.CSV in formats) {
                val f = File(dir, "Calm_vault_$stamp.csv")
                f.writeText(buildVaultCsv(entries), Charsets.UTF_8)
                written += f
            }
            if (VaultFormat.CALMBACKUP in formats) {
                if (exportPassword.isNullOrBlank()) throw IllegalStateException("导出 .calmbackup 需要设置导出密码")
                val f = File(dir, "Calm_vault_$stamp.calmbackup")
                if (!PasswordVaultRepository.exportVault(ctx, exportPassword, f)) {
                    throw IllegalStateException(".calmbackup 导出失败")
                }
                written += f
            }
            ExportResult(written, "已导出 ${written.size} 个文件到 ${dir.absolutePath}")
        } catch (e: Exception) {
            throw IllegalStateException("密码库导出失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun buildVaultJson(entries: List<VaultEntry>): String {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("domain", e.domain)
                    .put("username", e.username)
                    .put("password", e.password)
                    .put("note", e.note)
            )
        }
        return arr.toString(2)
    }

    private fun buildVaultCsv(entries: List<VaultEntry>): String {
        val sb = StringBuilder("name,url,username,password,notes\r\n")
        entries.forEach { e ->
            sb.append(csvField(e.domain)).append(',').append(csvField(e.domain)).append(',')
                .append(csvField(e.username)).append(',').append(csvField(e.password)).append(',')
                .append(csvField(e.note)).append("\r\n")
        }
        return sb.toString()
    }
}
