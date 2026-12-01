package com.example.calm.reader

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.NetworkClient
import com.example.calm.core.DataBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private val Context.cloudSyncStore by preferencesDataStore("calm_cloud_sync")

/** WebDAV 配置（功能清单 #4） */
data class WebDavConfig(
    val url: String = "",        // 例:https://dav.example.com/remote.php/dav/files/user/
    val user: String = "",
    val pass: String = "",
    val dir: String = "calm"     // 服务器上存放的目录名
) {
    val enabled: Boolean get() = url.startsWith("http") && user.isNotBlank()
}

/**
 * 阅读进度云同步（功能清单 #4）：把书架列表 + 书签/划线 + 阅读器排版配置
 * 打包成一个 JSON 上传到 WebDAV，或从 WebDAV 拉回合并。
 * 防御性：单次请求超时 20s，失败抛出可读异常由 UI 展示，不无限重试。
 */
object CloudSync {

    private val KEY_URL = stringPreferencesKey("dav_url")
    private val KEY_USER = stringPreferencesKey("dav_user")
    private val KEY_PASS = stringPreferencesKey("dav_pass")
    private val KEY_DIR = stringPreferencesKey("dav_dir")
    private val KEY_LAST = stringPreferencesKey("last_sync_desc")

    private const val MANIFEST = "calm_progress.json"

    fun configFlow(context: Context) = context.cloudSyncStore.data.map { p ->
        WebDavConfig(
            url = p[KEY_URL] ?: "",
            user = p[KEY_USER] ?: "",
            pass = p[KEY_PASS] ?: "",
            dir = p[KEY_DIR]?.takeIf { it.isNotBlank() } ?: "calm"
        )
    }

    fun lastSyncFlow(context: Context) = context.cloudSyncStore.data.map { it[KEY_LAST] ?: "" }

    suspend fun saveConfig(context: Context, cfg: WebDavConfig) {
        context.cloudSyncStore.edit {
            it[KEY_URL] = cfg.url.trim()
            it[KEY_USER] = cfg.user
            it[KEY_PASS] = cfg.pass
            it[KEY_DIR] = cfg.dir.trim().ifBlank { "calm" }
        }
    }

    private fun baseUrl(cfg: WebDavConfig): String =
        cfg.url.trim().trimEnd('/') + "/" + cfg.dir.trim().trim('/') + "/"

    private fun authHeader(cfg: WebDavConfig): String =
        "Basic " + android.util.Base64.encodeToString(
            "${cfg.user}:${cfg.pass}".toByteArray(), android.util.Base64.NO_WRAP
        )

    // ================= 打包 / 合并 =================

    /** 收集本地全量数据（书签/历史/设置/阅读进度）→ JSON 字符串 */
    suspend fun buildPayload(context: Context): String = DataBackup.buildFullJson(context)

    /** 拉取云端 → 合并到本地（全量数据，降级合并不清空本地），返回描述 */
    suspend fun pullAndMerge(context: Context, cfg: WebDavConfig): String = withContext(Dispatchers.IO) {
        val text = davGet(context, cfg) ?: throw IllegalStateException("云端没有同步数据($MANIFEST 不存在)")
        val result = DataBackup.import(context, text)
        val desc = "拉取完成:" + result.message.removePrefix("导入完成：")
        context.cloudSyncStore.edit { it[KEY_LAST] = desc + " · " + nowText() }
        desc
    }

    /** 本地上传 → WebDAV（先 PUT 目录(MKCOL,已存在则忽略)再 PUT 文件） */
    suspend fun push(context: Context, cfg: WebDavConfig): String = withContext(Dispatchers.IO) {
        if (!cfg.enabled) throw IllegalStateException("未配置 WebDAV 地址/账号")
        davMkcol(context, cfg)
        val body = buildPayload(context)
        val req = Request.Builder()
            .url(baseUrl(cfg) + MANIFEST)
            .header("Authorization", authHeader(cfg))
            .put(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        NetworkClient.okHttpClient.newBuilder()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
            .newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("上传失败:HTTP ${resp.code}")
            }
        val desc = "上传完成:${body.length / 1024}KB · " + nowText()
        context.cloudSyncStore.edit { it[KEY_LAST] = desc }
        desc
    }

    private fun davMkcol(context: Context, cfg: WebDavConfig) {
        val req = Request.Builder()
            .url(baseUrl(cfg))
            .header("Authorization", authHeader(cfg))
            .method("MKCOL", null)
            .build()
        runCatching {
            NetworkClient.okHttpClient.newCall(req).execute().use { /* 201 或 405(已存在)都算成功 */ }
        }
    }

    private fun davGet(context: Context, cfg: WebDavConfig): String? {
        if (!cfg.enabled) throw IllegalStateException("未配置 WebDAV 地址/账号")
        val req = Request.Builder()
            .url(baseUrl(cfg) + MANIFEST)
            .header("Authorization", authHeader(cfg))
            .get()
            .build()
        return NetworkClient.okHttpClient.newBuilder()
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .build()
            .newCall(req).execute().use { resp ->
                when {
                    resp.code == 404 -> null
                    !resp.isSuccessful -> throw IllegalStateException("下载失败:HTTP ${resp.code}")
                    else -> resp.body?.string()
                }
            }
    }

    private fun nowText(): String =
        java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date())
}
