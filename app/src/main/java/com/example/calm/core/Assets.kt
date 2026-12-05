package com.example.calm.core

import android.content.Context

/**
 * 统一从 assets/js 读取脚本字符串（功能痛点 P6：消灭 Kotlin 里 JS 字符串的双层转义）。
 *
 * 迁移点：把 `private const val XXX_JS = "javascript:..."` 改成放 `app/src/main/assets/js/xxx.js`，
 * 用 `Assets.loadJs(context, "xxx.js")` 读取。收益：
 *  - 零转义（JS 里 \s \d 引号嵌套不再被 bash/Kotlin 吞）
 *  - 可用 node/编辑器单独 lint、格式化、运行验证
 *  - Kotlin 文件瘦身，脚本可独立于编译单测
 *
 * 注意：返回的是原始 JS 源码（不含 "javascript:" 前缀），调用方按需拼接前缀后 evaluateJavascript。
 */
object Assets {
    fun loadJs(context: Context, name: String): String =
        context.assets.open("js/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** 带缓存版本：同一进程内同名脚本只读一次（供轮询等高频调用） */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun loadJsCached(context: Context, name: String): String =
        cache.getOrPut(name) { loadJs(context, name) }
}
