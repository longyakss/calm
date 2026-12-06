package com.example.calm.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.calm.NetworkClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject

/**
 * 应用级远程配置（`calm-scripts` 仓库根的 `config.json`）。
 *
 * 目的（定版清单 #2）：把「镜像 / RSSHub 实例 / 广告订阅源 / 功能开关」从硬编码
 * 变成可远程更新，站点改版或实例挂掉时**不用发版**。
 *
 * 拉取与容错完全对齐 [com.example.calm.plugins.ScriptMarket] 的模式：
 * - 三级 URL 回退（GitHub Pages → jsDelivr → raw.githubusercontent），任一成功即解析返回
 * - 全失败返回 null，调用方**静默用内置值**（绝不弹错误打扰用户）
 * - 单字段缺失 / 格式错误 → 用内置默认补全，不整体丢弃
 * - 启动时先用 DataStore 缓存渲染，后台刷新（与 ScriptMarket 的清单缓存一致）
 */
object RemoteConfig {

    /** 应用级 Context（在 [com.example.calm.CalmApp.onCreate] 里注入，供无 Context 参数的消费方取配置）。 */
    @Volatile
    var appContext: Context? = null

    /** 内置默认值：全部消费方在「远程缺失 / 拉取失败」时回退到这里。 */
    object Defaults {
        val githubMirrors = listOf("https://ghfast.top")
        val rsshubInstances = listOf(
            "https://rsshub.rssforever.com",
            "https://rsshub.pseudoyu.com",
            "https://rsshub.app"
        )
        val adblockSources = listOf(
            "https://anti-ad.net/domains.txt",
            "https://cdn.jsdelivr.net/gh/privacy-protection-tools/anti-AD@master/anti-ad-domains.txt"
        )
    }

    /** 远程配置的内容态（所有字段都已用默认值补全，不会出现「关键字段缺失」）。 */
    data class Config(
        val githubMirrors: List<String>,
        val rsshubInstances: List<String>,
        val adblockSources: List<String>,
        val featureFlags: Map<String, Boolean>,
        val notice: Notice? = null,
    )

    data class Notice(val level: String, val text: String)

    /** 单例内存缓存（未刷新到远程前先给旧值，避免调用方读到冷默认）。 */
    @Volatile
    private var cached: Config? = null

    private val Context.configStore by preferencesDataStore(name = "calm_remote_config")
    private val keyJson = stringPreferencesKey("remote_config_json")

    /** 远程端清单的三级地址（Pages 挂掉时自动换）。 */
    private val CONFIG_URLS = listOf(
        "https://longyakss.github.io/calm-scripts/config.json",
        "https://cdn.jsdelivr.net/gh/longyakss/calm-scripts@main/config.json",
        "https://raw.githubusercontent.com/longyakss/calm-scripts/main/config.json"
    )

    // ================= 读取（供消费方调用） =================

    /**
     * 当前生效配置。优先级：后台刷新成功的最新值 > 启动时载入的缓存 > 纯默认。
     *
     * 注意：`cached` 由 [initRemoteConfig] 在 CalmApp.onCreate 时通过 [loadCached] 尽早填充，
     * 因此正常流程下此处命中内存态、零阻塞。极早的冷调用（缓存尚未载入）直接返回纯默认，
     * **不阻塞读 DataStore**——避免 `runBlocking` 卡到主线程。
     */
    fun current(context: Context): Config =
        cached ?: fallback()

    /** 无 Context 版本的 current()：依赖 [appContext]，未注入时回退纯默认。 */
    fun currentOrDefault(): Config {
        val ctx = appContext ?: return fallback()
        return current(ctx)
    }

    private fun fallback() = Config(
        Defaults.githubMirrors, Defaults.rsshubInstances, Defaults.adblockSources, emptyMap()
    )

    /** 启动时先读缓存进内存（不阻塞的首帧数据源）。 */
    suspend fun loadCached(context: Context) {
        cached = readFromStore(context)
    }

    /**
     * 后台刷新：拉远程 → 解析 → 写 DataStore + 内存。
     * 全失败时**静默**（保持旧值），符合「拉取失败不得打扰用户」的红线。
     */
    suspend fun refresh(context: Context) {
        val fetched = fetchConfig() ?: return
        cached = fetched
        context.configStore.edit { it[keyJson] = encode(fetched) }
    }

    // ================= 便捷取值 =================

    /** 拉取成功的 JSON 原始字符串缓存（供调试/诊断）。 */
    fun flow(context: Context): Flow<Config?> =
        context.configStore.data.map { it[keyJson]?.let(::decode) }

    // ================= 远程拉取与解析 =================

    /**
     * 三级回退拉取配置。返回 null = 全部失败（调用方静默用内置值）。
     */
    suspend fun fetchConfig(): Config? = withContext(Dispatchers.IO) {
        for (url in CONFIG_URLS) {
            val text = runCatching { httpGetText(url) }.getOrNull() ?: continue
            val parsed = runCatching { parse(text) }.getOrNull() ?: continue
            return@withContext parsed
        }
        null
    }

    /**
     * 解析远程 JSON：**单字段容错**——某个字段缺失或类型错时只回退该字段的内置默认，
     * 其它字段照常。只有整个文本不是合法 JSON 时才抛（由上层逐级换源）。
     */
    fun parse(text: String): Config {
        val root = JSONObject(text)
        return Config(
            githubMirrors = stringList(root, "githubMirrors", Defaults.githubMirrors),
            rsshubInstances = stringList(root, "rsshubInstances", Defaults.rsshubInstances),
            adblockSources = stringList(root, "adblockSources", Defaults.adblockSources),
            featureFlags = boolMap(root, "featureFlags"),
            notice = root.optJSONObject("notice")?.let { n ->
                Notice(
                    level = n.optString("level").ifBlank { "info" },
                    text = n.optString("text")
                ).takeIf { it.text.isNotBlank() }
            },
        )
    }

    // ================= 序列化（DataStore 缓存） =================

    fun encode(c: Config): String = JSONObject()
        .put("githubMirrors", org.json.JSONArray(c.githubMirrors))
        .put("rsshubInstances", org.json.JSONArray(c.rsshubInstances))
        .put("adblockSources", org.json.JSONArray(c.adblockSources))
        .put("featureFlags", org.json.JSONObject(c.featureFlags))
        .apply { c.notice?.let { put("notice", org.json.JSONObject().put("level", it.level).put("text", it.text)) } }
        .toString()

    fun decode(json: String): Config = runCatching { parse(json) }
        .getOrElse { fallback() }

    // ================= 内部实现 =================

    private fun readFromStore(context: Context): Config {
        val raw = runCatching {
            // 同步读 DataStore：只在启动初始化阶段（IO 线程）调用，不落主线程。
            kotlinx.coroutines.runBlocking { context.configStore.data.first()[keyJson] }
        }.getOrNull()
        return raw?.let(::decode) ?: fallback()
    }

    private fun stringList(root: JSONObject, key: String, fallback: List<String>): List<String> {
        val arr = root.optJSONArray(key) ?: return fallback
        val list = (0 until arr.length()).mapNotNull { i ->
            arr.optString(i).trim().takeIf { it.isNotBlank() }
        }
        return list.ifEmpty { fallback }
    }

    private fun boolMap(root: JSONObject, key: String): Map<String, Boolean> {
        val o = root.optJSONObject(key) ?: return emptyMap()
        val out = mutableMapOf<String, Boolean>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            out[k] = o.optBoolean(k)
        }
        return out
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
}

/** 供 [com.example.calm.CalmApp] 启动时调用：先载缓存，再后台刷新。 */
fun CoroutineScope.initRemoteConfig(context: Context) {
    launch(Dispatchers.IO) {
        runCatching { RemoteConfig.loadCached(context) }
        runCatching { RemoteConfig.refresh(context) }
    }
}
