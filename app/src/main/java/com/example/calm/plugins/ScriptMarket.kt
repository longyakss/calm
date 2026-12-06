package com.example.calm.plugins

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.NetworkClient
import com.example.calm.core.JsonListStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** 远程脚本市场里的一条脚本 */
data class RemoteScript(
    val id: String,
    val name: String,
    val version: String,
    val file: String,
    val sha256: String,
    val description: String,
    val changelog: String,
    val updatedAt: String,
    val url: String,
    val mirrors: List<String>,
    val homepage: String
)

/** 市场状态：已安装到本地的版本（用于显示"可更新"） */
data class InstalledInfo(val id: String, val version: String)

/**
 * 脚本市场（calm-scripts 仓库的 scripts.json 清单）
 * - 拉取清单：GitHub Pages → jsDelivr → raw.githubusercontent 三级回退
 * - 下载脚本：同样多镜像回退，并**校验 sha256**（清单里声明了就必须一致）
 * - 安装 = 写进 UserscriptManager（稳定 id，重复安装即覆盖升级）
 * - 记录每个脚本已安装的版本，用于「可更新」提示
 */
object ScriptMarket {

    const val MARKET_ID = "https://longyakss.github.io/calm-scripts/scripts.json"

    /** 清单的三级镜像（Pages 挂掉时自动换） */
    private val MANIFEST_URLS = listOf(
        "https://longyakss.github.io/calm-scripts/scripts.json",
        "https://cdn.jsdelivr.net/gh/longyakss/calm-scripts@main/scripts.json",
        "https://raw.githubusercontent.com/longyakss/calm-scripts/main/scripts.json"
    )

    private val Context.marketStore by preferencesDataStore(name = "calm_script_market")

    /** 已安装记录：id + version 的扁平结构。2026-12-05 迁移到 JsonListStore。 */
    private val installedStore: JsonListStore<Map<String, String>> =
        JsonListStore.fixed(
            storeRef = { it.marketStore },
            keyName = "installed_json",
            encode = { m ->
                JSONObject()
                    .put("id", m["id"] ?: "")
                    .put("version", m["version"] ?: "")
            },
            decode = { o ->
                mapOf(
                    "id" to o.optString("id"),
                    "version" to o.optString("version")
                )
            }
        )

    /**
     * 已安装脚本的「id → 版本」记录。
     *
     * 与迁移前的差异（有意为之）：原来用 `getString("id")`，缺字段会抛异常 →
     * 外层 runCatching 吞掉 → **整份记录变空**；JsonListStore 是**单条容错**（坏一条跳过）。
     */
    fun installedFlow(context: Context): Flow<Map<String, String>> =
        installedStore.flow(context).map { list ->
            list.mapNotNull { m ->
                val id = m["id"]?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                id to (m["version"] ?: "")
            }.toMap()
        }

    /**
     * 拉取远程清单。返回 (脚本列表, 错误信息)：成功时错误为 null。
     */
    suspend fun fetchManifest(): Pair<List<RemoteScript>, String?> = withContext(Dispatchers.IO) {
        var lastError = "未知错误"
        for (url in MANIFEST_URLS) {
            val text = runCatching { httpGetText(url) }.getOrElse { e ->
                lastError = "${url.substringAfter("//").substringBefore('/')}: ${e.message}"
                null
            } ?: continue
            val parsed = runCatching { parseManifest(text) }.getOrElse { e ->
                lastError = "清单格式错误：${e.message}"
                null
            } ?: continue
            return@withContext parsed to null
        }
        emptyList<RemoteScript>() to lastError
    }

    /** 下载并安装/更新脚本。返回 Pair(成功?, 提示信息) */
    suspend fun install(context: Context, script: RemoteScript): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val urls = listOf(script.url) + script.mirrors
            var lastError = "无可用下载地址"
            for (u in urls) {
                if (u.isBlank()) continue
                val code = runCatching { httpGetText(u) }.getOrElse { e ->
                    lastError = e.message ?: "下载失败"
                    null
                } ?: continue
                if (code.isBlank()) { lastError = "下载内容为空"; continue }
                // sha256 校验（清单里有声明才校验）
                if (script.sha256.isNotBlank()) {
                    val actual = sha256(code)
                    if (!actual.equals(script.sha256, ignoreCase = true)) {
                        lastError = "校验失败（预期 ${script.sha256.take(8)}… 实际 ${actual.take(8)}…）"
                        continue
                    }
                }
                val saved = UserscriptManager.addScript(context, code)
                    ?: return@withContext false to "脚本头解析失败（缺少 @name）"
                // 原实现是 `if (script.id.isNotBlank()) saved else saved`——两个分支同值，纯噪声。
                // 真正的作用在下行 markInstalled：市场 id 优先，避免脚本改名后重复安装。
                markInstalled(context, script.id.ifBlank { saved.id }, script.version, saved.id)
                return@withContext true to "已安装 ${saved.name} v${script.version}"
            }
            false to lastError
        }

    private suspend fun markInstalled(context: Context, id: String, version: String, userscriptId: String) {
        installedStore.edit(context) { list ->
            list.filterNot { it["id"] == id } +
                mapOf("id" to id, "version" to version, "userscriptId" to userscriptId)
        }
    }

    /** 从市场卸载：删除对应的用户脚本并清掉已安装标记 */
    suspend fun uninstall(context: Context, script: RemoteScript): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val list = installedStore.flow(context).first()
            val entry = list.firstOrNull { it["id"] == script.id }
            val storedUserScriptId = entry?.get("userscriptId").orEmpty()
            // 优先用安装时记录的脚本 id；老数据没有该字段时按名字兜底
            val targetId = storedUserScriptId.ifBlank {
                UserscriptManager.currentScripts(context)
                    .firstOrNull { it.name == script.name }?.id.orEmpty()
            }
            if (targetId.isNotBlank()) UserscriptManager.removeScript(context, targetId)
            installedStore.edit(context) { l ->
                l.filterNot { it["id"] == script.id || it["userscriptId"] == targetId }
            }
            true to "已卸载 ${script.name}"
        }

    /** 已安装版本（同步读取，用于 UI 首次渲染） */
    suspend fun installed(context: Context): Map<String, String> = installedFlow(context).first()

    // ================= 内部实现 =================

    private fun parseManifest(text: String): List<RemoteScript> {
        val root = JSONObject(text)
        val arr = root.optJSONArray("scripts") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.optString("url")
            val file = o.optString("file")
            if (url.isBlank() && file.isBlank()) return@mapNotNull null
            val mirrors = o.optJSONArray("mirrors")?.let { m ->
                (0 until m.length()).mapNotNull { k -> m.optString(k).takeIf { it.isNotBlank() } }
            } ?: emptyList()
            RemoteScript(
                id = o.optString("id"),
                name = o.optString("name").ifBlank { file.substringAfterLast('/').removeSuffix(".user.js") },
                version = o.optString("version"),
                file = file,
                sha256 = o.optString("sha256"),
                description = o.optString("description"),
                changelog = o.optString("changelog"),
                updatedAt = o.optString("updatedAt"),
                url = url.ifBlank {
                    "https://raw.githubusercontent.com/longyakss/calm-scripts/main/$file"
                },
                mirrors = mirrors,
                homepage = o.optString("homepage")
            )
        }
    }

    private fun httpGetText(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .build()
        NetworkClient.okHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
