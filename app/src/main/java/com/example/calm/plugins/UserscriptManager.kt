package com.example.calm.plugins

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** 油猴脚本条目 */
data class Userscript(
    val id: String,
    val name: String,
    val code: String,
    val matchRules: List<String>,   // @match / @include 规则
    val runAt: String = "document-idle", // @run-at
    val enabled: Boolean = true
)

/**
 * 油猴脚本管理器（GreasyFork 风格）
 * - 解析 .user.js 头部元数据（@name/@match/@include/@run-at）
 * - 页面加载完成时自动匹配 URL 并注入启用的脚本
 */
object UserscriptManager {

    private val Context.userscriptStore by preferencesDataStore(name = "calm_userscripts")
    private val KEY_SCRIPTS = stringPreferencesKey("scripts_json")

    fun scriptsFlow(context: Context): Flow<List<Userscript>> =
        context.applicationContext.userscriptStore.data.map { prefs -> decode(prefs[KEY_SCRIPTS]) }

    suspend fun currentScripts(context: Context): List<Userscript> =
        scriptsFlow(context).first()

    /** 粘贴/导入脚本代码：解析头部元数据后入库 */
    suspend fun addScript(context: Context, code: String): Userscript? {
        if (code.isBlank()) return null
        val script = parseScript(code) ?: return null
        context.applicationContext.userscriptStore.edit { prefs ->
            val list = decode(prefs[KEY_SCRIPTS]).filterNot { it.id == script.id }
            prefs[KEY_SCRIPTS] = encode(list + script)
        }
        return script
    }

    suspend fun setEnabled(context: Context, id: String, enabled: Boolean) {
        context.applicationContext.userscriptStore.edit { prefs ->
            val updated = decode(prefs[KEY_SCRIPTS]).map {
                if (it.id == id) it.copy(enabled = enabled) else it
            }
            prefs[KEY_SCRIPTS] = encode(updated)
        }
    }

    suspend fun removeScript(context: Context, id: String) {
        context.applicationContext.userscriptStore.edit { prefs ->
            prefs[KEY_SCRIPTS] = encode(decode(prefs[KEY_SCRIPTS]).filterNot { it.id == id })
        }
    }

    /** 解析脚本头部元数据块 ==UserScript== ... ==/UserScript== */
    fun parseScript(code: String): Userscript? {
        if (code.isBlank()) return null
        val headerBlock = Regex("==UserScript==(.*?)==/UserScript==", RegexOption.DOT_MATCHES_ALL)
            .find(code)?.groupValues?.get(1) ?: ""
        val name = Regex("@name\\s+(.+)", RegexOption.IGNORE_CASE)
            .find(headerBlock)?.groupValues?.get(1)?.trim().orEmpty()
        val namespace = Regex("@namespace\\s+(.+)", RegexOption.IGNORE_CASE)
            .find(headerBlock)?.groupValues?.get(1)?.trim().orEmpty()
        val matchRules = Regex("@(?:match|include)\\s+(.+)", RegexOption.IGNORE_CASE)
            .findAll(headerBlock)
            .mapNotNull { it.groupValues.getOrNull(1)?.trim() }
            .toList()
        val runAt = Regex("@run-at\\s+(\\S+)", RegexOption.IGNORE_CASE)
            .find(headerBlock)?.groupValues?.get(1)?.trim() ?: "document-idle"
        val finalName = name.ifBlank { "未命名脚本 ${System.currentTimeMillis() % 100000}" }
        // 稳定 id：namespace + name（同一脚本再次导入 = 覆盖更新，不产生重复条目）
        val stableId = UUID.nameUUIDFromBytes(
            (namespace + "\u0000" + finalName).toByteArray(Charsets.UTF_8)
        ).toString()
        return Userscript(
            id = stableId,
            name = finalName,
            code = code,
            matchRules = matchRules.ifEmpty { listOf("*") },
            runAt = runAt
        )
    }

    /** URL 是否匹配脚本规则（通配符 * → 任意内容，全字符串匹配） */
    fun matchUrl(script: Userscript, url: String): Boolean {
        if (!script.enabled) return false
        return script.matchRules.any { rule -> wildcardToRegex(rule).matches(url) }
    }

    /** 页面加载完成后应注入的脚本列表 */
    fun scriptsForUrl(scripts: List<Userscript>, url: String): List<Userscript> =
        scripts.filter { matchUrl(it, url) }

    /** @match/@include 通配符模式 → 正则（* → 任意内容） */
    private fun wildcardToRegex(pattern: String): Regex {
        // 去掉协议锚点差异：http://* 与 *://* 等价化处理交给通配
        val escaped = pattern.trim()
            .replace(Regex("[\\\\.+?()\\[\\]{}|^$]")) { m -> "\\${m.value}" }
            .replace("*", "[\\s\\S]*")
        return Regex("^$escaped$", RegexOption.IGNORE_CASE)
    }

    private fun encode(scripts: List<Userscript>): String {
        val array = JSONArray()
        scripts.forEach { s ->
            val rules = JSONArray()
            s.matchRules.forEach { rules.put(it) }
            array.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("code", s.code)
                    .put("matchRules", rules)
                    .put("runAt", s.runAt)
                    .put("enabled", s.enabled)
            )
        }
        return array.toString()
    }

    private fun decode(json: String?): List<Userscript> = runCatching {
        val array = JSONArray(json ?: "[]")
        (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val rules = o.optJSONArray("matchRules")
            Userscript(
                id = o.optString("id", UUID.randomUUID().toString()),
                name = o.optString("name", "未命名脚本"),
                code = o.optString("code"),
                matchRules = (0 until (rules?.length() ?: 0)).mapNotNull { rules?.optString(it) },
                runAt = o.optString("runAt", "document-idle"),
                enabled = o.optBoolean("enabled", true)
            )
        }
    }.getOrDefault(emptyList())
}
