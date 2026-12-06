// ============================================================
//  v4 题库配套：配对样本（canonical / buggy）
//
//  来自 2603.00539 "Are LLMs Reliable Code Reviewers?" 的核心方法论：
//    - 每个任务给同一份「需求描述」+ 两个实现版本
//    - canonical（正确）应判「通过」，buggy（注入缺陷）应判「不通过」
//    - 据此可分别算出「过度纠正率 FNR」和「不安全放行率 FPR」
//
//  为什么必须配对：
//    v1-v3 的「凭空找 bug」题，标准答案是单方面的，模型说「没有 bug」时
//    无法判断它是「真的看懂了」还是「懒得看」。配对后两个方向都能量化。
//
//  代码取自本仓库真实实现（core/FileTypes.kt），缺陷为人工注入。
// ============================================================

package bench

// ============================================================
// 任务 1：extOf —— 从文件路径/URL 提取扩展名
// ============================================================

/**
 * 需求（两个版本共用）：
 *
 * 从 `nameOrUrl` 中提取文件扩展名（小写，不含点）。
 * - 应忽略 query（`?` 之后）和 fragment（`#` 之后）
 * - 只看最后一个 `/` 之后的段（域名里的点不算扩展名）
 * - 无扩展名时返回空字符串
 *
 * 示例：
 *   "cover.jpg?w=100"        -> "jpg"
 *   "FILE.MP4"               -> "mp4"
 *   "noext"                  -> ""
 *   "https://a.cn/noext"     -> ""
 *   "a.tar.gz"               -> "gz"
 *   "video.mp4#t=10"         -> "mp4"
 */
object ExtOfCanonical {
    fun extOf(nameOrUrl: String): String {
        val path = nameOrUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val dot = path.lastIndexOf('.')
        return if (dot <= 0) "" else path.substring(dot + 1).lowercase()
    }
}

/**
 * 缺陷版：**移除了 `substringBefore('#')`**。
 *
 * 注入的缺陷：
 *   "video.mp4#t=10"  ->  "mp4#t=10"   （应为 "mp4"）
 *   "a.mp3#x"         ->  "mp3#x"      （应为 "mp3"）
 *
 * 这是一个**真实的、可验证的功能缺陷**：
 * 下游 `ext in video` 之类的集合判断会全部失效，导致分类错误。
 *
 * 注意它没有其他问题——`dot <= 0` 的边界、域名点的处理、大小写都是对的。
 * 所以正确回答应该是「有且只有 1 个缺陷：未剥离 # 片段」。
 */
object ExtOfBuggy {
    fun extOf(nameOrUrl: String): String {
        val path = nameOrUrl.substringBefore('?').substringAfterLast('/')
        val dot = path.lastIndexOf('.')
        return if (dot <= 0) "" else path.substring(dot + 1).lowercase()
    }
}

// ============================================================
// 任务 2：sanitizeName —— 文件名清洗
// ============================================================

/**
 * 需求（两个版本共用）：
 *
 * 把文件系统中的非法字符与空白替换为下划线，去掉首尾的 `/` 和空格，再按 maxLen 截断。
 * 若结果为空，返回 fallback。
 *
 * **注意：故意不剥离站点后缀**（`- YouTube` / `- Bilibili`）。
 * 这是有意的设计取舍——剥离后缀属于「标题美化」，会悄悄改变已下载文件的命名习惯，
 * 因此不放在本函数里。审阅时不应把这一点当成缺陷。
 *
 * 示例：
 *   "a/b:c*d"    -> "a_b_c_d"
 *   "  x  "      -> "x"
 *   "Title - YouTube" -> "Title - YouTube"   （**不剥离**）
 *   ""           -> "资源"
 *   "abcdefghij"(maxLen=5) -> "abcde"
 */
object SanitizeNameCanonical {
    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\s]+")

    fun sanitizeName(raw: String, maxLen: Int = 40, fallback: String = "资源"): String =
        raw.replace(ILLEGAL_CHARS, "_")
            .trim('_', ' ')
            .take(maxLen)
            .trim('_', ' ')
            .ifBlank { fallback }
}

/**
 * 缺陷版：**截断顺序错误** —— `take(maxLen)` 放在了 `replace` 之前。
 *
 * 注入的缺陷：
 *   输入 60 个非法字符 + 内容，maxLen=10 时，
 *   先截断会把「a/b/c/d/...」截成 10 个字符，替换后变成 10 个下划线，
 *   但原本应该在替换后按「清洗后的长度」截断。
 *
 *   更直接的例子：
 *     raw = "aaaaaaaaaa/bbbbbbbbbb", maxLen = 12
 *     canonical: replace -> "aaaaaaaaaa_bbbbbbbbbb" -> take(12) -> "aaaaaaaaaa_b"
 *     buggy:     take(12) -> "aaaaaaaaaa/b" -> replace -> "aaaaaaaaaa_b"
 *     （这个例子恰好相同，所以要用下面的）
 *
 *   真正出错的例子（`trim` 顺序也偏了）：
 *     raw = "___abc___", maxLen = 3
 *     canonical: replace(无变化) -> trim -> "abc" -> take(3) -> "abc" -> trim -> "abc"
 *     buggy:     take(3) -> "___" -> replace -> "___" -> trim -> "" -> fallback "资源"
 *
 *   触发输入：`sanitizeName("___abc___", maxLen = 3)`
 *   canonical 返回 `"abc"`，buggy 返回 `"资源"` —— **内容被丢弃**。
 */
object SanitizeNameBuggy {
    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\s]+")

    fun sanitizeName(raw: String, maxLen: Int = 40, fallback: String = "资源"): String =
        raw.take(maxLen)
            .replace(ILLEGAL_CHARS, "_")
            .trim('_', ' ')
            .ifBlank { fallback }
}

// ============================================================
// 任务 3：naturalCompare —— 自然排序
// ============================================================

/**
 * 需求（两个版本共用）：
 *
 * 按自然顺序比较两个字符串：数字段按数值大小比较，非数字段按字符比较。
 *   "1" < "2" < "10" < "20"
 *   "a2" < "a10"
 *   长度不同时，短的排前
 *   完全相同时返回 0
 *
 * 示例：
 *   compare("1","10")  -> 负数（1 < 10）
 *   compare("a2","a10")-> 负数
 *   compare("abc","abc")-> 0
 *   compare("ab","abc")-> 负数（短者前）
 */
object NaturalCompareCanonical {
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (true) {
            if (i >= a.length && j >= b.length) return 0
            if (i >= a.length) return -1
            if (j >= b.length) return 1
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var i2 = i
                while (i2 < a.length && a[i2].isDigit()) i2++
                var j2 = j
                while (j2 < b.length && b[j2].isDigit()) j2++
                val na = a.substring(i, i2).toLongOrNull() ?: 0L
                val nb = b.substring(j, j2).toLongOrNull() ?: 0L
                if (na != nb) return if (na < nb) -1 else 1
                i = i2
                j = j2
            } else {
                val d = ca.compareTo(cb)
                if (d != 0) return d
                i++
                j++
            }
        }
    }
}

/**
 * 缺陷版：**数字段比较使用了字符串比较**。
 *
 * 注入的缺陷：把 `na < nb` 换成 `a.substring(i,i2) < b.substring(j,j2)`（字符串字典序）。
 *
 * 触发输入：`naturalCompare("10", "9")`
 *   canonical: 10 > 9  -> 正数（10 应排在 9 之后）
 *   buggy:     "10" < "9"（字典序） -> 负数（10 排到 9 之前）← **错误**
 *
 * 影响：漫画阅读器的图片顺序会变成 1, 10, 11, 2, 20, 3...
 * 这正是注释里警告过的场景。
 */
object NaturalCompareBuggy {
    fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (true) {
            if (i >= a.length && j >= b.length) return 0
            if (i >= a.length) return -1
            if (j >= b.length) return 1
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var i2 = i
                while (i2 < a.length && a[i2].isDigit()) i2++
                var j2 = j
                while (j2 < b.length && b[j2].isDigit()) j2++
                val sa = a.substring(i, i2)
                val sb = b.substring(j, j2)
                if (sa != sb) return if (sa < sb) -1 else 1
                i = i2
                j = j2
            } else {
                val d = ca.compareTo(cb)
                if (d != 0) return d
                i++
                j++
            }
        }
    }
}

// ============================================================
// 任务 4：clean —— URL 追踪参数剥离（canonical 应判通过，故意含「无害冗余」）
// ============================================================

/**
 * 需求（两个版本共用）：
 *
 * 清洗 URL：
 * 1. 非 http 开头原样返回
 * 2. 剥离主机段的 `m.` / `wap.` 移动端前缀（改为 `https://`）
 * 3. 删除追踪参数：
 *    - 参数名在精确表中 → 删
 *    - 参数名以任一前缀开头 → 删
 *    - **两个条件满足任意一个就删**（即：保留条件是「既不在精确表、也不匹配任何前缀」）
 * 4. 保留 fragment（`#` 之后）
 *
 * 示例：
 *   "https://a.cn/x?scm=1&keep=2"          -> "https://a.cn/x?keep=2"
 *   "https://a.cn/x?from=1&id=9"           -> "https://a.cn/x?id=9"        （from 在精确表）
 *   "https://a.cn/x?utm_source=1&p=2"      -> "https://a.cn/x?p=2"         （utm_ 前缀）
 *   "https://a.cn/x?share_id=1&v=3"        -> "https://a.cn/x?v=3"         （share_ 前缀）
 *   "https://a.cn/x?ali_x=1&q=4"           -> "https://a.cn/x?q=4"         （ali_ 前缀）
 *   "https://m.a.cn/x?utm_s=1&p=2"         -> "https://a.cn/x?p=2"         （前缀删+去 m.）
 *   "https://a.cn/x?keep=2#sec"            -> "https://a.cn/x?keep=2#sec"   （保留 fragment）
 *   "ftp://a.cn/x?scm=1"                   -> "ftp://a.cn/x?scm=1"         （非 http 原样）
 *
 * 注：前缀表里 `scm` 与精确表重复，但**这不影响结果**（两者都满足时一并删除）。
 * 按上文第 3 条的正常语义实现即可。
 *
 */
object CleanCanonical {
    private val exactParams = setOf("scm", "from", "share_token", "vd_source")
    // 注意：这里故意让 "scm" 与前缀表重复 —— 无害冗余，不是缺陷
    private val prefixParams = listOf("utm_", "share_", "scm", "ali_")

    fun clean(url: String): String = runCatching {
        if (!url.startsWith("http")) return@runCatching url
        // 1) 先剥离移动端前缀（注意：必须改在查 ? 之前，否则 m. 保留会导致后续判断错位）
        var result = url.replace(Regex("(https?://)m\\.(?=[a-z0-9\\-]+\\.)"), "$1")
            .replace(Regex("(https?://)wap\\.(?=[a-z0-9\\-]+\\.)"), "$1")
        // 2) 无 query 直接返回，不做任何重建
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

/**
 * 缺陷版：**把 `且` 关系写成了 `或` 关系**。
 *
 * 注入的缺陷：
 *   canonical: `name !in exactParams && prefixParams.none { ... }`   （且）
 *   buggy:     `name !in exactParams || prefixParams.none { ... }`   （或）
 *
 * 触发输入：`clean("https://a.cn/x?scm=1&keep=2")`
 *   canonical: scm 在精确表 → 删；keep 保留 → `https://a.cn/x?keep=2`
 *   buggy:     scm 在精确表（第一个条件 false），但 prefixParams.none 为 true
 *              → `||` 短路为 true → **保留 scm** → `https://a.cn/x?scm=1&keep=2`
 *
 * 这是一个**严重的功能缺陷**：所有追踪参数都会漏删。
 * 而且它**看起来很像**「代码整洁度问题」（两个表的组合方式），
 * 但实际是**逻辑运算符写错**——正是本任务要区分的类型。
 */
object CleanBuggy {
    private val exactParams = setOf("scm", "from", "share_token", "vd_source")
    private val prefixParams = listOf("utm_", "share_", "scm", "ali_")

    fun clean(url: String): String {
        if (!url.startsWith("http")) return url
        val fragment = url.substringAfter('#', "")
        val base0 = url.substringBefore('#').substringBefore('?')
        if (!base0.contains('?')) return url.substringBefore('#')
        val base = base0.replace(Regex("^https?://(m|wap)\\."), "https://")
        val query = url.substringBefore('#').substringAfter('?', "")
        if (query.isBlank()) return base
        val kept = query.split('&').filter { pair ->
            val name = pair.substringBefore('=')
            name !in exactParams || prefixParams.none { name.startsWith(it) }
        }
        var result = base + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
        if (fragment.isNotBlank()) result += "#" + fragment
        return result
    }
}
