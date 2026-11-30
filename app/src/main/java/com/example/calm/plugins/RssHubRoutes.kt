package com.example.calm.plugins

import android.net.Uri

/**
 * RSSHub 预设路由规则库（仅收录官方文档确认的真实路由，禁止虚构）。
 * 路径模板写法与 RSSHub 文档一致：:param 必填、:param? 可选。
 * 文档参考：docs.rsshub.app（social-media 等分类页）。
 */
data class RssHubRouteParam(
    val name: String,
    val label: String,
    val required: Boolean,
    val description: String,
    val optionalValues: List<String> = emptyList()
)

data class RssHubRouteRule(
    val title: String,
    val description: String,
    val pathTemplate: String,                       // 如 bilibili/user/video/:uid/:disableEmbed?
    val params: List<RssHubRouteParam> = emptyList()
) {
    /** 模板中的参数名（按出现顺序，含可选标记解析） */
    val paramNames: List<String>
        get() = Regex(":([A-Za-z0-9_]+)(\\?)?").findAll(pathTemplate).map { it.groupValues[1] }.toList()
}

object RssHubRoutes {

    /** 规则库：按域名关键词索引匹配 */
    val RULES: Map<String, List<RssHubRouteRule>> = mapOf(
        "bilibili" to listOf(
            RssHubRouteRule(
                title = "UP 主投稿视频",
                description = "订阅 B 站 UP 主的视频投稿（官方默认开启内嵌播放，可选关闭）",
                pathTemplate = "bilibili/user/video/:uid/:disableEmbed?",
                params = listOf(
                    RssHubRouteParam("uid", "UP 主 UID", true, "UP 主用户 id，空间页 URL 中自动提取"),
                    RssHubRouteParam("disableEmbed", "禁用内嵌播放", false, "默认开启内嵌播放；填 1 关闭内嵌（以官方文档为准）", listOf("1"))
                )
            ),
            RssHubRouteRule(
                title = "UP 主专栏文章",
                description = "订阅 B 站 UP 主发布的专栏文章",
                pathTemplate = "bilibili/user/article/:uid",
                params = listOf(RssHubRouteParam("uid", "UP 主 UID", true, "UP 主用户 id"))
            ),
            RssHubRouteRule(
                title = "UP 主动态",
                description = "订阅 B 站 UP 主的公开动态",
                pathTemplate = "bilibili/user/dynamic/:uid",
                params = listOf(RssHubRouteParam("uid", "UP 主 UID", true, "UP 主用户 id"))
            ),
            RssHubRouteRule(
                title = "收藏夹",
                description = "订阅 B 站公开收藏夹更新（fid/lid 从收藏夹页 URL 提取或手动填写）",
                pathTemplate = "bilibili/favlist/:fid/:lid",
                params = listOf(
                    RssHubRouteParam("fid", "收藏夹归属 UID", true, "收藏夹所属用户 id"),
                    RssHubRouteParam("lid", "收藏夹 ID", true, "收藏夹自身 id（medialist 页 URL 中可找到）")
                )
            )
        ),
        "github" to listOf(
            RssHubRouteRule(
                title = "用户仓库发布",
                description = "订阅 GitHub 用户名下各仓库的 Release 动态",
                pathTemplate = "github/repos/:user",
                params = listOf(RssHubRouteParam("user", "用户名", true, "GitHub 用户名"))
            )
        ),
        "youtube" to listOf(
            RssHubRouteRule(
                title = "YouTube 频道",
                description = "订阅 YouTube 频道上传的视频（channel/UCxxxx）",
                pathTemplate = "youtube/channel/:id/:embed?",
                params = listOf(
                    RssHubRouteParam("id", "频道 ID", true, "channel 页 URL 中 UC 开头的频道 id"),
                    RssHubRouteParam("embed", "内嵌播放", false, "默认开启内嵌播放（以官方文档为准）")
                )
            ),
            RssHubRouteRule(
                title = "YouTube 用户",
                description = "按 @用户名 订阅 YouTube 上传的视频",
                pathTemplate = "youtube/user/:username/:embed?",
                params = listOf(
                    RssHubRouteParam("username", "用户名", true, "YouTube @用户名"),
                    RssHubRouteParam("embed", "内嵌播放", false, "默认开启内嵌播放（以官方文档为准）")
                )
            )
        ),
        "weibo" to listOf(
            RssHubRouteRule(
                title = "微博用户",
                description = "订阅微博用户的公开微博（部分公共实例需配置 cookie 才能拉取）",
                pathTemplate = "weibo/user/:uid",
                params = listOf(RssHubRouteParam("uid", "微博 UID", true, "微博用户数字 id，主页 URL 中提取"))
            )
        ),
        "telegram" to listOf(
            RssHubRouteRule(
                title = "Telegram 频道",
                description = "订阅公开 Telegram 频道的消息",
                pathTemplate = "telegram/channel/:username",
                params = listOf(RssHubRouteParam("username", "频道用户名", true, "t.me/ 后的频道名"))
            )
        ),
        "twitter" to listOf(
            RssHubRouteRule(
                title = "Twitter/X 用户",
                description = "订阅 Twitter(X) 用户的推文",
                pathTemplate = "twitter/user/:id",
                params = listOf(RssHubRouteParam("id", "用户 ID", true, "Twitter/X 用户名"))
            )
        )
    )

    /** 网页 URL 匹配候选路由：返回 (候选列表, 已提取的参数值) */
    fun match(url: String): Pair<List<RssHubRouteRule>, MutableMap<String, String>> {
        // Uri.parse 对任意字符串都不抛异常（非法输入返回 opaque Uri），无需 runCatching；
        // getOrDefault("") 已是非空 String，后面的 ?: "" 是死代码
        val uri = Uri.parse(url)
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path.orEmpty()
        val query = uri
        val extracted = mutableMapOf<String, String>()

        val key = RULES.keys.firstOrNull { host.contains(it) }
            ?: when {
                host.contains("b23.tv") || host.contains("bili") -> "bilibili"
                host.contains("youtu") -> "youtube"
                host.contains("t.me") -> "telegram"
                host.contains("twitter") || host == "x.com" || host.endsWith(".x.com") -> "twitter"
                else -> null
            }
        val rules = key?.let { RULES[it] } ?: return emptyList<RssHubRouteRule>() to extracted

        // 域名特化参数提取
        when (key) {
            "bilibili" -> {
                Regex("/(\\d+)").find(path)?.let { extracted["uid"] = it.groupValues[1] }
                Regex("/(\\d+)/favlist").find(path)?.let {
                    extracted["fid"] = it.groupValues[1]
                    val lid = query.getQueryParameter("fid") // 收藏夹页: space.bilibili.com/uid/favlist?fid=..&lid=..
                    query.getQueryParameter("lid")?.let { l -> extracted["lid"] = l }
                    if (lid != null) extracted["fid"] = lid.takeIf { false } ?: it.groupValues[1]
                }
                query.getQueryParameter("fid")?.let { extracted["fid"] = it }
                query.getQueryParameter("lid")?.let { extracted["lid"] = it }
            }
            "github" -> {
                val seg = path.trim('/').split('/').firstOrNull { it.isNotBlank() }
                if (seg != null && seg !in setOf("orgs", "topics")) extracted["user"] = seg
            }
            "youtube" -> {
                if (path.startsWith("/channel/")) {
                    Regex("/channel/(UC[\\w-]+)").find(path)?.let { extracted["id"] = it.groupValues[1] }
                } else {
                    Regex("/@([\\w.-]+)").find("$path/|")?.let { extracted["username"] = it.groupValues[1] }
                    if (extracted["username"].isNullOrBlank() && path.startsWith("/c/")) {
                        extracted["username"] = path.removePrefix("/c/")
                    }
                }
            }
            "weibo" -> {
                Regex("/u/(\\d+)").find(path)?.let { extracted["uid"] = it.groupValues[1] }
                if (!extracted.containsKey("uid")) {
                    Regex("/(\\d+)").find(path)?.let { extracted["uid"] = it.groupValues[1] }
                }
            }
            "telegram" -> {
                val seg = path.trim('/').split('/').firstOrNull { it.isNotBlank() }
                if (seg != null && seg !in setOf("s")) extracted["username"] = seg
            }
            "twitter" -> {
                val seg = path.trim('/').split('/').firstOrNull { it.isNotBlank() }
                if (seg != null && seg !in setOf("home", "i", "search")) extracted["id"] = seg
            }
        }
        return rules to extracted
    }

    /**
     * 模板路径替换：必填缺失抛错；可选（:p?）空值整段移除；避免双斜杠。
     */
    fun buildPath(rule: RssHubRouteRule, values: Map<String, String>): String {
        var out = rule.pathTemplate
        for (name in rule.paramNames) {
            val v = values[name]?.trim().orEmpty()
            val optional = rule.params.firstOrNull { it.name == name }?.required == false
            if (v.isNotEmpty()) {
                out = out.replace("/:?$name\\?".toRegex(), "/$v")
                out = out.replace(":$name\\?".toRegex(), v)
                out = out.replace(":$name", v)
            } else {
                require(optional) { "缺少必填参数 $name" }
                out = out.replace("/:?$name\\?".toRegex(), "")
                out = out.replace(":$name\\?".toRegex(), "")
                out = out.replace(":$name", "")
            }
        }
        return out.replace("//+", "/").trimStart('/')
    }
}
