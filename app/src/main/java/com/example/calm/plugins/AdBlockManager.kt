package com.example.calm.plugins

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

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
    fun shouldBlock(url: String, customRules: List<String>): Boolean {
        if (url.isBlank()) return false
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
        if (adDomains.any { host == it || host.endsWith(".$it") }) return true
        if (adPathPatterns.any { it.containsMatchIn(url) }) return true
        // 自定义规则：URL 包含关键字即拦截
        if (customRules.any { it.isNotBlank() && url.contains(it, ignoreCase = true) }) return true
        return false
    }
}
