package com.example.calm.plugins

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * 广告屏蔽引擎
 * - 内置常见广告/追踪域名黑名单与路径正则
 * - 用户可一键开关、添加自定义关键字规则（URL 包含即拦截）
 * - shouldInterceptRequest 命中时返回空响应
 */
object AdBlockManager {

    private val Context.adBlockStore by preferencesDataStore(name = "calm_adblock")
    private val KEY_ENABLED = booleanPreferencesKey("enabled")
    private val KEY_CUSTOM_RULES = stringSetPreferencesKey("custom_rules")
    private val KEY_SUB_DOMAINS = stringSetPreferencesKey("subscribed_domains")
    private val KEY_SUB_SOURCES = stringSetPreferencesKey("subscribed_sources")

    private val DEFAULT_EMPTY: Set<String> = emptySet()

    /** 屏蔽开关实时流 */
    fun enabledFlow(context: Context): Flow<Boolean> =
        context.applicationContext.adBlockStore.data.map { prefs -> prefs[KEY_ENABLED] ?: false }

    /** 自定义规则实时流 */
    fun customRulesFlow(context: Context): Flow<List<String>> =
        context.applicationContext.adBlockStore.data.map { prefs ->
            (prefs[KEY_CUSTOM_RULES] ?: DEFAULT_EMPTY).filter { it.isNotBlank() }
        }

    suspend fun setEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.adBlockStore.edit { prefs -> prefs[KEY_ENABLED] = enabled }
    }

    suspend fun addCustomRule(context: Context, rule: String) {
        val trimmed = rule.trim()
        if (trimmed.isEmpty()) return
        context.applicationContext.adBlockStore.edit { prefs ->
            prefs[KEY_CUSTOM_RULES] = (prefs[KEY_CUSTOM_RULES] ?: DEFAULT_EMPTY) + trimmed
        }
    }


    /** 订阅的域名黑名单实时流 */
    fun subscribedDomainsFlow(context: Context): Flow<Set<String>> =
        context.applicationContext.adBlockStore.data.map { prefs -> prefs[KEY_SUB_DOMAINS] ?: DEFAULT_EMPTY }

    fun subscribedSourcesFlow(context: Context): Flow<Set<String>> =
        context.applicationContext.adBlockStore.data.map { prefs -> prefs[KEY_SUB_SOURCES] ?: DEFAULT_EMPTY }

    /**
     * 订阅远程拦截规则：拉取文本并解析为域名集合（支持 EasyList `||domain^` 与 hosts 两种格式）。
     * @return (解析出的域名数, 错误信息；成功为 null)
     */
    suspend fun subscribeRules(context: Context, url: String): Pair<Int, String?> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val request = okhttp3.Request.Builder().url(url.trim()).build()
                okhttp3.OkHttpClient.Builder()
                    .connectTimeout(java.time.Duration.ofSeconds(15))
                    .readTimeout(java.time.Duration.ofSeconds(30))
                    .build()
                    .newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) throw java.io.IOException("HTTP " + resp.code)
                        val text = resp.body?.string() ?: throw java.io.IOException("空响应")
                        val domains = parseRuleDomains(text)
                        if (domains.isEmpty()) throw java.io.IOException("未解析到可用的域名规则")
                        context.applicationContext.adBlockStore.edit { prefs ->
                            prefs[KEY_SUB_DOMAINS] = (prefs[KEY_SUB_DOMAINS] ?: DEFAULT_EMPTY) + domains
                            prefs[KEY_SUB_SOURCES] = (prefs[KEY_SUB_SOURCES] ?: DEFAULT_EMPTY) + url.trim()
                        }
                        domains.size to null
                    }
            }.getOrElse { e -> 0 to (e.message ?: "订阅失败") }
        }

    suspend fun clearSubscriptions(context: Context) {
        context.applicationContext.adBlockStore.edit { prefs ->
            prefs[KEY_SUB_DOMAINS] = DEFAULT_EMPTY
            prefs[KEY_SUB_SOURCES] = DEFAULT_EMPTY
        }
    }

    /** 解析规则文本为域名集合：EasyList `||domain^` 与 hosts `0.0.0.0 domain` */
    fun parseRuleDomains(text: String): Set<String> {
        val out = mutableSetOf<String>()
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith("!") || line.startsWith("#") || line.startsWith("[") -> {}
                line.startsWith("@@") -> {} // 白名单跳过
                line.startsWith("||") -> {
                    val d = line.removePrefix("||").substringBefore('^').substringBefore('$')
                        .substringBefore('/').lowercase()
                    if (d.contains('.')) out.add(d)
                }
                else -> {
                    // hosts 行：取末段域名
                    val parts = line.split(Regex("\\s+")).filter { it.isNotBlank() }
                    val last = parts.lastOrNull() ?: continue
                    if (last.contains('.') && !last.startsWith("#")) out.add(last.lowercase())
                }
            }
        }
        return out
    }

    suspend fun removeCustomRule(context: Context, rule: String) {
        context.applicationContext.adBlockStore.edit { prefs ->
            prefs[KEY_CUSTOM_RULES] = (prefs[KEY_CUSTOM_RULES] ?: DEFAULT_EMPTY) - rule
        }
    }

    // 内置广告/追踪域名黑名单（域名后缀匹配）
    private val adDomains = setOf(
        "doubleclick.net", "googlesyndication.com", "googletagservices.com",
        "google-analytics.com", "googletagmanager.com", "adservice.google.com",
        "adnxs.com", "criteo.com", "criteo.net", "outbrain.com", "taboola.com",
        "scorecardresearch.com", "quantserve.com", "adcolony.com", "applovin.com",
        // 国内常见
        "cnzz.com", "umeng.com", "alog.umeng.com", "hm.baidu.com", "pos.baidu.com",
        "analytics.baidu.com", "tanx.com", "mediav.com", "miaozhen.com",
        "ipinyou.com", "adsame.com", "admaster.com.cn", "aldwx.com",
        "gdt.qq.com", "mi.gdt.qq.com", "win.aspiresharp.com", "dmp.xiaoman.com",
        "analytics.tiktok.com", "connect.facebook.net", "graph.facebook.com"
    )

    // 内置路径正则特征
    private val adPathPatterns = listOf(
        Regex("/ads?/", RegexOption.IGNORE_CASE),
        Regex("/adjs/", RegexOption.IGNORE_CASE),
        Regex("/adview/", RegexOption.IGNORE_CASE),
        Regex("/banner[_-]?ad", RegexOption.IGNORE_CASE),
        Regex("/interstitial", RegexOption.IGNORE_CASE),
        Regex("/tracking[._-]?(pixel|js|gif)", RegexOption.IGNORE_CASE),
        Regex("advert", RegexOption.IGNORE_CASE)
    )

    /** 是否命中屏蔽规则 */
    fun shouldBlock(url: String, customRules: List<String>, subscribedDomains: Set<String> = emptySet()): Boolean {
        if (url.isBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
        if (adDomains.any { host == it || host.endsWith(".$it") }) return true
        if (subscribedDomains.any { host == it || host.endsWith(".$it") }) return true
        if (adPathPatterns.any { it.containsMatchIn(url) }) return true
        // 自定义规则：URL 包含关键字即拦截
        if (customRules.any { it.isNotBlank() && url.contains(it, ignoreCase = true) }) return true
        return false
    }
}
