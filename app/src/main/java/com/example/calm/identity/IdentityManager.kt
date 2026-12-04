package com.example.calm.identity

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.browser.BrowserTabManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 浏览器身份（Profile 隔离容器）
 * uaMode: UA_MOBILE / UA_DESKTOP / UA_CUSTOM（customUa 生效）
 * isIncognito: 隐私无痕身份（退出自动销毁 Cookie 数据）
 */
data class BrowserIdentity(
    val id: String,
    val name: String,
    val iconColor: Long,
    val uaMode: String = UA_MOBILE,
    val customUa: String = "",
    val isIncognito: Boolean = false
) {
    companion object {
        const val UA_MOBILE = "mobile"
        const val UA_DESKTOP = "desktop"
        const val UA_CUSTOM = "custom"
        const val INCOGNITO_ID = "incognito"
        const val DEFAULT_ID = "default"
    }
}

/**
 * 多身份管理器
 * - 身份列表 DataStore 持久化（内置 默认/小号/隐私无痕 三个身份）
 * - Cookie 物理隔离：切换身份时备份当前 CookieManager 映射到对应身份池，再恢复目标身份池
 *   （大号/小号同站登录态互不串号，切换回来时自动恢复各自登录态）
 * - 每身份绑定独立 UA 伪装策略
 * - 无痕身份：切出时自动清空该身份产生的全部 Cookie
 */
object IdentityManager {

    // UA 模式与无痕 id 的常量只保留一份：BrowserIdentity.companion（2026-12-04 Code Review 问题 4）。
    // 原来这里又抄了一遍 INCOGNITO_ID / UA_MOBILE / UA_DESKTOP / UA_CUSTOM，同一文件内两处定义，
    // 改一处漏一处只是时间问题。外部代码引用 `IdentityManager.INCOGNITO_ID` 等仍然有效（别名）。
    const val INCOGNITO_ID = BrowserIdentity.INCOGNITO_ID
    const val UA_MOBILE = BrowserIdentity.UA_MOBILE
    const val UA_DESKTOP = BrowserIdentity.UA_DESKTOP
    const val UA_CUSTOM = BrowserIdentity.UA_CUSTOM

    /** 桌面版 UA 串（全项目唯一真源；CalmWebViewContainer 曾另抄一份同值字符串） */
    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val Context.identityStore by preferencesDataStore(name = "calm_identities")
    private val Context.cookiePoolStore by preferencesDataStore(name = "calm_identity_cookies")
    private val KEY_IDENTITIES = stringPreferencesKey("identities_json")
    private val KEY_ACTIVE = stringPreferencesKey("active_id")

    /** 内存缓存（同步读取用，写入时同步更新，Compose 可直接观察） */
    var identitiesCached by mutableStateOf(defaultList())
    var activeIdCached by mutableStateOf(BrowserIdentity.DEFAULT_ID)

    private fun defaultList() = listOf(
        BrowserIdentity("default", "默认身份", 0xFF1976D2),
        BrowserIdentity("work", "小号 / 工作分身", 0xFFE53935, UA_DESKTOP),
        BrowserIdentity(
            BrowserIdentity.INCOGNITO_ID, "隐私无痕", 0xFF616161,
            UA_MOBILE, isIncognito = true
        )
    )

    // ================= 加载与持久化 =================

    /** 在 Activity 创建期调用（幂等） */
    suspend fun load(context: Context) {
        val prefs = context.applicationContext.identityStore.data.first()
        identitiesCached = decodeIdentities(prefs[KEY_IDENTITIES]) ?: defaultList()
        activeIdCached = prefs[KEY_ACTIVE] ?: BrowserIdentity.DEFAULT_ID
        if (prefs[KEY_IDENTITIES] == null) {
            context.applicationContext.identityStore.edit {
                it[KEY_IDENTITIES] = encodeIdentities(identitiesCached)
            }
        }
    }

    fun identitiesFlow(context: Context): Flow<List<BrowserIdentity>> =
        context.applicationContext.identityStore.data.map { prefs ->
            decodeIdentities(prefs[KEY_IDENTITIES]) ?: defaultList()
        }

    fun identityById(id: String): BrowserIdentity =
        identitiesCached.firstOrNull { it.id == id } ?: identitiesCached.first()

    /** 解析身份对应的 UA 字符串 */
    fun uaStringFor(context: Context, identityId: String): String {
        val identity = identityById(identityId)
        return when (identity.uaMode) {
            UA_DESKTOP -> DESKTOP_UA
            UA_CUSTOM -> identity.customUa.ifBlank { sanitizedDefaultUa(context) }
            else -> sanitizedDefaultUa(context)
        }
    }

    /**
     * 净化 Android WebView 默认 UA：去掉 `wv`（WebView 标记）与 `Version/4.0`。
     * 不少站点（如轻小说文库 bilinovel）识别到 wv 会直接返回「浏览器不受支持」占位页，
     * 剥离后等价于普通 Chrome 手机浏览器，正文正常渲染。
     *
     * 2026-12-02 修复：原先只删 `"; wv"`，但 Android 10+ 主流 WebView UA 末尾是
     * `"... Safari/537.36 wv"`（**空格分隔**），导致 wv 未被剥离、功能失效。
     * 现同时处理 `; wv` / ` wv` 两种形态，并兜底删除行尾孤立的 `wv`。
     */
    fun sanitizedDefaultUa(context: Context): String =
        sanitizeUa(android.webkit.WebSettings.getDefaultUserAgent(context))

    /** 纯函数版本（可 JVM 单测）：剥离 WebView 标记与 Version/4.0 */
    internal fun sanitizeUa(raw: String): String = raw
        .replace("; wv", "")
        .replace(" wv", "")
        .replace("Version/4.0 ", "")
        .replace("Version/4.0", "")
        .replace(Regex("\\s{2,}"), " ")
        .trim()

    private suspend fun persistIdentities(context: Context, list: List<BrowserIdentity>) {
        identitiesCached = list
        context.applicationContext.identityStore.edit {
            it[KEY_IDENTITIES] = encodeIdentities(list)
        }
    }

    suspend fun addIdentity(context: Context, identity: BrowserIdentity) {
        if (identitiesCached.any { it.id == identity.id }) return
        persistIdentities(context, identitiesCached + identity)
    }

    suspend fun updateIdentity(context: Context, identity: BrowserIdentity) {
        persistIdentities(context, identitiesCached.map { if (it.id == identity.id) identity else it })
    }

    /** 删除身份（不可删除当前激活与最后一个身份）；Cookie 池一并清除 */
    suspend fun removeIdentity(context: Context, id: String) {
        if (id == activeIdCached || identitiesCached.size <= 1) return
        persistIdentities(context, identitiesCached.filterNot { it.id == id })
        context.applicationContext.cookiePoolStore.edit { prefs ->
            prefs.remove(stringPreferencesKey("cookie_pool_" + id))
        }
    }

    suspend fun setActive(context: Context, id: String) {
        activeIdCached = id
        context.applicationContext.identityStore.edit {
            it[KEY_ACTIVE] = id
        }
    }

    // ================= Cookie 池备份 / 恢复 =================

    private fun poolKey(identityId: String) = stringPreferencesKey("cookie_pool_" + identityId)

    /** 备份指定身份的全部 Cookie（按其标签页访问过的主域逐一读取） */
    suspend fun saveCookiePool(context: Context, identityId: String, hosts: List<String>) =
        withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            val pool = JSONObject()
            hosts.distinct().forEach { host ->
                runCatching { cm.getCookie("https://$host/") }.getOrNull()?.let { pool.put(host, it) }
            }
            context.applicationContext.cookiePoolStore.edit {
                it[poolKey(identityId)] = pool.toString()
            }
        }

    /** 恢复指定身份的 Cookie 池到 CookieManager */
    suspend fun restoreCookiePool(context: Context, identityId: String) =
        withContext(Dispatchers.Main) {
            val cm = CookieManager.getInstance()
            val poolJson = context.applicationContext.cookiePoolStore.data
                .first()[poolKey(identityId)] ?: "{}"
            val pool = JSONObject(poolJson)
            val keys = pool.keys()
            while (keys.hasNext()) {
                val host = keys.next()
                runCatching { cm.setCookie("https://$host/", pool.optString(host)) }
            }
            cm.flush()
        }

    /** 清空全部 Cookie（无痕身份切出 / 无痕标签全部关闭时调用） */
    fun clearAllCookies() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    // ================= 身份切换流程 =================

    /**
     * 切换到目标身份：
     * 备份当前身份 Cookie 池 → 清空（含无痕销毁）→ 恢复目标池 → 应用各标签页 UA → 刷新当前页
     */
    suspend fun performSwitch(
        context: Context,
        manager: BrowserTabManager,
        targetId: String
    ): Boolean = withContext(Dispatchers.Main) {
        val currentId = activeIdCached
        if (currentId == targetId) return@withContext false

        // 1. 备份当前身份 Cookie（按其标签页访问过的主域）
        saveCookiePool(context, currentId, manager.hostsOfIdentity(currentId))

        // 2. 无痕身份切出：销毁其 Cookie
        if (identityById(currentId).isIncognito) clearAllCookies()

        // 3. 恢复目标身份 Cookie（无痕目标：从空开始）
        if (identityById(targetId).isIncognito) clearAllCookies()
        else restoreCookiePool(context, targetId)

        // 4. 按各标签页身份应用 UA
        Handler(Looper.getMainLooper()).post {
            manager.tabs.forEach { tab ->
                runCatching {
                    tab.webView?.settings?.userAgentString = uaStringFor(context, tab.identityId)
                }
            }
        }

        // 5. 刷新当前页以应用新身份 Cookie
        manager.currentTab()?.webView?.reload()

        // 6. 激活目标身份
        setActive(context, targetId)
        true
    }

    // ================= 编解码 =================

    private fun encodeIdentities(list: List<BrowserIdentity>): String {
        val array = org.json.JSONArray()
        list.forEach { i ->
            array.put(
                JSONObject()
                    .put("id", i.id)
                    .put("name", i.name)
                    .put("iconColor", i.iconColor)
                    .put("uaMode", i.uaMode)
                    .put("customUa", i.customUa)
                    .put("isIncognito", i.isIncognito)
            )
        }
        return array.toString()
    }

    private fun decodeIdentities(json: String?): List<BrowserIdentity>? = runCatching {
        val array = org.json.JSONArray(json ?: return null)
        (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            BrowserIdentity(
                id = o.optString("id"),
                name = o.optString("name"),
                iconColor = o.optLong("iconColor", 0xFF1976D2),
                uaMode = o.optString("uaMode", UA_MOBILE),
                customUa = o.optString("customUa"),
                isIncognito = o.optBoolean("isIncognito", false)
            )
        }
    }.getOrNull()
}
