package com.example.calm.files

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.core.JsonListStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * 回收站（定版清单 #13 · F2）。
 *
 * 删除不再是 `deleteRecursively` 永久删除，而是**软删除**：
 * 文件移到应用私有目录 `filesDir/.trash/<id>_<原名>`，原路径记录在 DataStore 索引里。
 *
 * 与 `FileManagerScreen` 的解耦约定：
 * - 本类不依赖 UI，所有操作挂 `Dispatchers.IO`；
 * - 跨文件系统移动走「复制 + 删除」降级（回收站在内部存储，源在外部存储，rename 不可靠），
 *   与既有 `pasteFile` 的降级策略一致；
 * - 还原若原路径被占用，自动 `uniqueChild` 加序号，避免覆盖既有文件。
 */
object TrashStore {

    /** 回收站目录名（filesDir 下，点开头避免被媒体库扫描）。 */
    const val TRASH_DIR_NAME = ".trash"

    /** 默认保留天数（可配，见 setupRetentionDays）。 */
    const val DEFAULT_RETENTION_DAYS = 30

    private val Context.trashStore by preferencesDataStore(name = "calm_trash_index")

    private data class TrashEntry(
        val id: String,          // 时间戳纳秒，也是落盘文件名的前缀
        val originalPath: String,
        val name: String,
        val trashedAt: Long,     // epoch ms
        val size: Long,
        val isDir: Boolean,
    )

    /** 对外暴露的回收站条目（UI 展示用）。 */
    data class TrashItem(
        val id: String,
        val name: String,
        val originalPath: String,
        val trashedAt: Long,
        val size: Long,
        val isDir: Boolean,
    )

    /** 还原结果。 */
    enum class RestoreResult { OK, SOURCE_MISSING, COLLISION_RENAMED, FAILED }

    private val store: JsonListStore<TrashEntry> = JsonListStore.fixed(
        storeRef = { it.trashStore },
        keyName = "trash_json",
        encode = { e ->
            JSONObject()
                .put("id", e.id)
                .put("originalPath", e.originalPath)
                .put("name", e.name)
                .put("trashedAt", e.trashedAt)
                .put("size", e.size)
                .put("isDir", e.isDir)
        },
        decode = { o ->
            TrashEntry(
                id = o.optString("id"),
                originalPath = o.optString("originalPath"),
                name = o.optString("name"),
                trashedAt = o.optLong("trashedAt"),
                size = o.optLong("size"),
                isDir = o.optBoolean("isDir"),
            )
        }
    )

    fun trashDir(context: Context): File = File(context.filesDir, TRASH_DIR_NAME)

    // ================= 读 =================

    /** 回收站条目列表（按删除时间倒序）。 */
    suspend fun list(context: Context): List<TrashItem> = withContext(Dispatchers.IO) {
        store.flow(context).first()
            .sortedByDescending { it.trashedAt }
            .map { TrashItem(it.id, it.name, it.originalPath, it.trashedAt, it.size, it.isDir) }
    }

    /** 回收站占用字节数（含已残留但索引丢失的文件，逐文件 length）。 */
    suspend fun totalSize(context: Context): Long = withContext(Dispatchers.IO) {
        trashDir(context).walkTopDown().onFail { _, _ -> }.sumOf { f ->
            if (f.isFile) runCatching { f.length() }.getOrDefault(0L) else 0L
        }
    }

    // ================= 写 =================

    /**
     * 把一组文件移入回收站。返回成功移入的数量。
     * 移动失败（跨卷 rename 失败 → 复制+删除失败）则该文件保持原样不动，不算入成功数。
     */
    suspend fun moveToTrash(context: Context, files: List<File>): Int = withContext(Dispatchers.IO) {
        val dir = trashDir(context).also { it.mkdirs() }
        var moved = 0
        val entries = mutableListOf<TrashEntry>()
        for (f in files) {
            if (!f.exists()) continue
            val id = System.nanoTime().toString()
            val target = File(dir, "${id}_${f.name}")
            val size = if (f.isDirectory) dirSize(f) else f.length()
            val ok = if (f.renameTo(target)) {
                true
            } else {
                // 跨文件系统：复制 + 删除（与 pasteFile 降级一致）
                runCatching {
                    if (f.isDirectory) f.copyRecursively(target, overwrite = false)
                    else f.copyTo(target, overwrite = false)
                    if (f.isDirectory) f.deleteRecursively() else f.delete()
                }.getOrDefault(false)
            }
            if (ok) {
                entries.add(
                    TrashEntry(
                        id = id,
                        originalPath = f.absolutePath,
                        name = f.name,
                        trashedAt = System.currentTimeMillis(),
                        size = size,
                        isDir = f.isDirectory,
                    )
                )
                moved++
            }
        }
        if (entries.isNotEmpty()) {
            store.edit(context) { it + entries }
        }
        moved
    }

    /** 还原单个条目到原路径（原路径被占用则自动改名）。 */
    suspend fun restore(context: Context, id: String): RestoreResult = withContext(Dispatchers.IO) {
        val entry = store.flow(context).first().firstOrNull { it.id == id }
            ?: return@withContext RestoreResult.FAILED
        val src = File(trashDir(context), "${id}_${entry.name}")
        if (!src.exists()) return@withContext RestoreResult.SOURCE_MISSING

        val origParent = File(entry.originalPath).parentFile ?: return@withContext RestoreResult.FAILED
        origParent.mkdirs()
        // 原路径空闲 → 直接还原到原名；被占用 → 自动加序号（不覆盖既有文件）
        val destRaw = File(origParent, entry.name)
        val collision = destRaw.exists()
        val dest = if (collision) uniqueChild(origParent, entry.name) else destRaw

        val ok = if (src.renameTo(dest)) {
            true
        } else {
            runCatching {
                if (src.isDirectory) src.copyRecursively(dest, overwrite = false)
                else src.copyTo(dest, overwrite = false)
                src.deleteRecursively()
            }.getOrDefault(false)
        }
        if (!ok) return@withContext RestoreResult.FAILED
        store.edit(context) { it.filterNot { e -> e.id == id } }
        return@withContext if (collision) RestoreResult.COLLISION_RENAMED else RestoreResult.OK
    }

    /** 彻底删除单个条目（不可逆，用于「彻底删除」）。 */
    suspend fun permanentDelete(context: Context, id: String): Boolean = withContext(Dispatchers.IO) {
        val entry = store.flow(context).first().firstOrNull { it.id == id }
        if (entry != null) {
            File(trashDir(context), "${id}_${entry.name}").deleteRecursively()
        }
        store.edit(context) { it.filterNot { e -> e.id == id } }
        true
    }

    /** 清空回收站全部条目。 */
    suspend fun clearAll(context: Context): Boolean = withContext(Dispatchers.IO) {
        trashDir(context).listFiles()?.forEach { it.deleteRecursively() }
        store.edit(context) { emptyList() }
        true
    }

    /** 清理超过保留期的条目，返回清理数量。 */
    suspend fun purgeExpired(context: Context): Int = withContext(Dispatchers.IO) {
        val keepDays = retentionDays(context)
        val cutoff = System.currentTimeMillis() - keepDays * 24L * 3600_000L
        val expired = store.flow(context).first().filter { it.trashedAt < cutoff }
        for (e in expired) {
            File(trashDir(context), "${e.id}_${e.name}").deleteRecursively()
        }
        if (expired.isNotEmpty()) {
            store.edit(context) { list -> list.filterNot { e -> e.trashedAt < cutoff } }
        }
        expired.size
    }

    // ================= 设置 =================

    /** 保存保留天数（7 / 30 可选，其它值夹到二者内）。 */
    suspend fun setRetentionDays(context: Context, days: Int) {
        context.getSharedPreferences("calm_trash_prefs", Context.MODE_PRIVATE)
            .edit().putInt("retention_days", days.coerceIn(7, 30)).apply()
    }

    fun retentionDays(context: Context): Int =
        context.getSharedPreferences("calm_trash_prefs", Context.MODE_PRIVATE)
            .getInt("retention_days", DEFAULT_RETENTION_DAYS)

    // ================= 内部 =================

    private fun dirSize(dir: File): Long {
        var total = 0L
        dir.walkTopDown().onFail { _, _ -> }.forEach { f ->
            if (f.isFile) total += runCatching { f.length() }.getOrDefault(0L)
        }
        return total
    }

    /** 目标目录内生成不重名子项（与 FileManagerScreen 的 uniqueChild 同语义）。 */
    private fun uniqueChild(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base($i)$ext")
            i++
        }
        return candidate
    }
}
