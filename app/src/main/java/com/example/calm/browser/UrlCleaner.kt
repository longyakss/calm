package com.example.calm.browser


/**
 * 网址链接自动清洗引擎
 * - 剥离常见追踪参数：utm_*、spm、from、isappinstalled、share_token、ved、fbclid、gclid、si、igshid 等
 * - 前缀规则覆盖 utm_/share_/spm/vd_/tt_/from_ 等系列衍生参数
 * - B站/淘宝/抖音/小红书等站点的分享冗余参数做定向清理（保留 p/id 等功能性参数）
 */
object UrlCleaner {

    /** 精确匹配删除的参数名 */
    private val exactParams = setOf(
        // 规范核心清单
        "from", "isappinstalled", "share_token", "ved", "fbclid", "gclid", "si", "igshid",
        // B 站
        "spm_id_from", "vd_source", "from_spmid", "bsource", "pop_up", "pop_up_id",
        "no_protect", "launch_id", "live_from", "mid", "builtin_rec", "broadcast_type",
        "is_room_feed", "session_id", "up_id", "share_medium", "share_source",
        "share_tag", "share_session_id", "share_impression_id", "share_from", "share_type",
        "share_id", "share_medium_id", "unique_id", "uniquename",
        // 抖音 / 头条
        "tt_from", "ttgroupid", "app_platform", "prev_page", "previous_page",
        "refer_flag", "adfrom", "ad_id", "zarsrc", "msclkid", "_dl_flag",
        // 淘宝 / 天猫
        "scm", "pvid", "app_pvid", "utkn", "tk", "ali_refid", "ali_trackid",
        // 通用
        "sc", "s_pvid", "x_link_preview", "share_pic", "share_url_id", "share_follow_type",
        "crit", "dt", "share_app_id", "share_link_id", "share_to", "share_plt",
        "miocis", "group_id", "enterfrom", "landingfrom", "h5share", "fr", "frs"
    )

    /** 前缀匹配删除（小写比较） */
    private val prefixParams = listOf(
        "utm_", "spm", "share_", "vd_", "tt_", "from_", "scm", "ali_", "_from",
        "gs_l", "sug_", "ad_", "track"
    )

    /** 清洗 URL：域名规范化（默认去掉 m./wap. 移动前缀）+ 剥离追踪参数。
     *  全程纯字符串处理：主机段替换、参数逐个过滤，路径/视频 ID 原样保留。 */
    fun clean(url: String): String {
        if (!url.startsWith("http")) return url
        return runCatching {
            // 1) 域名规范化：https://m.xxx.yyy → https://xxx.yyy（仅主机段，路径分毫不动）
            var result = url.replace(
                Regex("(https?://)m\\.(?=[a-z0-9\\-]+\\.)", RegexOption.IGNORE_CASE),
                "$1"
            ).replace(
                Regex("(https?://)wap\\.(?=[a-z0-9\\-]+\\.)", RegexOption.IGNORE_CASE),
                "$1"
            )

            // 2) 参数剥离：无 query 直接返回（不改写，避免任何重建副作用）
            val qIdx = result.indexOf('?')
            if (qIdx == -1) return@runCatching result
            val base = result.substring(0, qIdx)
            val fragment = result.substringAfter('#', "")
            val params = result.substring(qIdx + 1).substringBefore('#').split('&').filter { it.isNotBlank() }
            val kept = params.filter { p ->
                val name = p.substringBefore('=').lowercase()
                name !in exactParams && prefixParams.none { name.startsWith(it) }
            }
            result = base + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
            if (fragment.isNotBlank()) result += "#" + fragment
            result
        }.getOrDefault(url)
    }

    /** 是否存在可清洗的追踪参数 */
    fun isDirty(url: String): Boolean = clean(url) != url
}
