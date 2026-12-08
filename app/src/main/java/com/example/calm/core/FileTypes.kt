package com.example.calm.core

/**
 * 全项目唯一的「文件类型 / 扩展名」事实源。
 *
 * 合并前有 7 份各自演化的扩展名集合（2026-12-04 深度 Code Review 问题 3b，原文档说 4 份，实测 7 份）：
 *  - `ArchiveHelper.{archive,image,text,video,audio}Extensions`
 *  - `CalmWebViewContainer.{video,audio,image,doc}Extensions`（嗅探用，含 m4v/mpd）
 *  - `DownloadManager.typeFolder()`（下载分类，含 m4v、无 mpd）
 *  - `DownloadManagerScreen.isPlayable()` 与 `EBOOK_EXTS`
 *  - `BookParser.novelExtensions`（电子书）
 *  - `FileManagerScreen.fileCategories()`（直接引用 ArchiveHelper）
 *
 * 已经漂移出的真实缺陷：`.mpd`（DASH 清单）在嗅探面板算「视频」，在文件管理器却是「未知类型」，
 * 点开得到「暂不支持打开此类型文件」——同一个文件两个入口两种结论。
 *
 * **取并集统一。** 这里刻意区分 `video` 与 `playable`：
 * 项目只依赖 `media3-exoplayer` + `media3-exoplayer-hls`，**没有 media3-exoplayer-dash**，
 * 所以 `.mpd` 可以被正确分类、显示正确图标、归入 Videos 目录，但不能交给播放器（否则必定加载失败）。
 * `.mpd` 的 DASH 播放支持已列入计划（见 docs/planning/Calm-重构执行计划.md）。
 */
object FileTypes {

    // ================= 扩展名集合（单一真源） =================

    /** 视频（含 DASH 清单 mpd、3gp、wmv） */
    val video: Set<String> = setOf(
        "mp4", "mkv", "webm", "flv", "avi", "mov", "ts", "m4v", "mpd", "3gp", "wmv"
    )

    /** 音频 */
    val audio: Set<String> = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac", "opus", "amr")

    /** 图片 */
    val image: Set<String> = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "avif", "svg")

    /** 压缩包（jar/epub 也是 zip 容器，但判定顺序必须「先书后包」，见 [ebook]） */
    val archive: Set<String> = setOf("zip", "rar", "7z", "gz", "tar", "bz2", "xz", "cbz", "jar", "epub")

    /** 纯文本 / 结构化文本 */
    val text: Set<String> = setOf(
        "txt", "md", "json", "xml", "html", "htm", "log", "ini", "css", "js", "csv"
    )

    /**
     * 电子书（阅读器可打开的格式）。
     * 原先 `DownloadManagerScreen.EBOOK_EXTS` 与 `BookParser.novelExtensions` 是两份逐字相同的 8 项集合。
     */
    val ebook: Set<String> = setOf("txt", "epub", "umd", "jar", "mobi", "azw3", "docx", "pptx")

    /** 归为「文档」下载目录的扩展名（下载中心分类用） */
    val document: Set<String> = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub", "csv"
    )

    /** 安装包 / 可执行文件 */
    val packageFile: Set<String> = setOf("apk", "apks", "xapk", "exe", "msi", "dmg", "ipa")

    /** 资源嗅探面板「文档」分类额外收录的杂项（torrent 等），只用于嗅探分层，不参与下载分类 */
    val sniffDocumentExtra: Set<String> = setOf("torrent")

    /** [video] 中真正能交给内置播放器的子集（[video] 减去需要 media3-dash 的 `mpd`） */
    val playable: Set<String> = video - setOf("mpd")

    // ================= 判定 =================

    /**
     * 从文件名或 URL 取扩展名（小写、去 query / fragment）。
     *
     * `cover.jpg?w=100` → `jpg`；`FILE.MP4` → `mp4`；`noext` → `""`；`a.tar.gz` → `gz`。
     *
     * 域名里的「点」不参与判定：只看最后一个 `/` 之后的段，否则 `https://a.cn/noext` 会被误判为扩展名 `cn/noext`，
     * 进而把 `ext in video` 之类判断全部弄错。
     */
    fun extOf(nameOrUrl: String): String {
        val path = nameOrUrl.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val dot = path.lastIndexOf('.')
        return if (dot <= 0) "" else path.substring(dot + 1).lowercase()
    }

    fun isVideo(nameOrUrl: String) = extOf(nameOrUrl) in video
    fun isAudio(nameOrUrl: String) = extOf(nameOrUrl) in audio
    fun isImage(nameOrUrl: String) = extOf(nameOrUrl) in image
    fun isEbook(nameOrUrl: String) = extOf(nameOrUrl) in ebook

    /** 下载分类子目录名（全英，避免在汉字系统上出现 `/Download/视频/` 与 `/Download/Videos/` 并存） */
    const val DOWNLOAD_DIR_VIDEO = "Videos"

    /** 能否用内置播放器打开（`mpd` 不算：缺 media3-dash 依赖） */
    fun isPlayable(nameOrUrl: String) = extOf(nameOrUrl) in playable

    /**
     * 下载分类子目录（合并自 `DownloadManager.typeFolder`）。
     *
     * 行为变化（有意为之）：`.mpd` 由 Others 变 Videos；`.jar/.cbz` 由 Others 变 Archives。
     *
     * 目录名一律全英：[DOWNLOAD_DIR_VIDEO] 等常量是唯一出处（2026-12-08 统一为 `Videos`，
     * 旧的 `Download/视频/` 不再写入；历史文件留在原处不动）。
     */
    fun downloadFolderFor(fileNameOrUrl: String): String = when (extOf(fileNameOrUrl)) {
        in video -> DOWNLOAD_DIR_VIDEO
        in audio -> "Music"
        in image -> "Pictures"
        in document -> "Documents"
        in archive -> "Archives"
        in packageFile -> "Apps"
        else -> "Others"
    }

    // ================= 文件名清洗 =================

    /** 文件系统非法字符 + 空白 → 下划线 */
    private val ILLEGAL_CHARS = Regex("[\\\\/:*?\"<>|\\s]+")

    /**
     * 文件名清洗：把路径分隔符 / 非法字符 / 空白统一替换为下划线，再截断。
     *
     * 合并前这段正则出现在 5 处（DownloadManager × 2、BatchImageGrabberSheet、BrowserTabManager、
     * CalmWebViewContainer），各自 `take(40)` 或 `take(60)` 不等。
     *
     * 截断默认按**字符数**（码点）而不是 UTF-16 单元：`take()` 数的是单元，
     * 遇到 emoji 可能切出半个代理对（生成乱码文件名），中文标题也因此少算一半长度。
     *
     * 注意：**故意不剥离站点后缀**（`- YouTube` / `- Bilibili`）。原实现里有几处顺手剥离，
     * 但那属于「标题美化」而不是「文件名安全」，统一进来会悄悄改变已下载文件的命名习惯，另行处理。
     */
    fun sanitizeName(raw: String, maxLen: Int = 40, fallback: String = "资源"): String =
        truncateSafely(raw.replace(ILLEGAL_CHARS, "_").trim('_', ' '), maxLen, fallback)

    /**
     * 按码点截断，且不破坏括号配对（2026-12-08 修 YouTube 文件名截断）：
     * 原 `take(n)` 按 UTF-16 单元切，且切点无视括号，`…(4K Remaster)` 被切成 `…(4K Remas`；
     * 标题后再接 `_144p` 就成了 `…_144p.mp4` 这种「少了一半括号」的怪名。
     *
     * 规则：字符数够短则原样返回；需要截断时先切到 maxLen，再回退到最近一个完整的
     * 「词边界」（`_` / 空格 / 连字符等），找不到就硬切，最后补齐未闭合的括号。
     */
    internal fun truncateSafely(cleaned: String, maxLen: Int, fallback: String = "资源"): String {
        val trimmed = cleaned.trim('_', ' ')
        if (trimmed.codePointCount(0, trimmed.length) <= maxLen) return trimmed.ifBlank { fallback }
        // 按码点取前 maxLen 个
        val cut = trimmed.offsetByCodePoints(0, maxLen)
        var head = trimmed.substring(0, cut)
        // 回退到最近的词边界（只在后半段内找，避免截得太短）
        val boundary = head.lastIndexOfAny(charArrayOf('_', ' ', '-', '.', ',', '，'))
        if (boundary >= maxLen / 2) head = head.substring(0, boundary)
        head = head.trim('_', ' ', '-', '.')
        // 补齐未闭合的括号：直接丢弃尾部不配对的左括号之后的部分，避免半截括号
        head = dropUnclosedBracketTail(head)
        return head.ifBlank { fallback }
    }

    /** 从左往右匹配 `(`/`[`/`（`/`【`，遇到不配对的左括号就截断到它之前 */
    private fun dropUnclosedBracketTail(s: String): String {
        val pairs = mapOf('(' to ')', '[' to ']', '（' to '）', '【' to '】')
        val closers = pairs.values.toSet()
        val stack = ArrayDeque<Int>()
        for ((i, ch) in s.withIndex()) {
            if (ch in pairs) stack.addLast(i)
            else if (ch in closers && stack.isNotEmpty()) stack.removeLast()
        }
        return if (stack.isEmpty()) s else s.substring(0, stack.first()).trim('_', ' ', '-', '.', ',', '，')
    }

    // ================= 自然排序 =================

    /**
     * 自然排序：数字段按数值比较（1, 2, 10 而非 1, 10, 2）。
     *
     * 原先 `FileManagerScreen` 与 `ComicReaderScreen` 各有一份**逐字相同**的 27 行实现。
     * 漫画阅读器的图片顺序完全依赖这个函数——两份一旦有一处被改动，
     * 文件管理器和漫画阅读器就会对同一批图片排出不同顺序。
     */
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

    /** 便捷比较器，供 `sortedWith` 直接使用 */
    val naturalOrder: Comparator<String> = Comparator { a, b -> naturalCompare(a, b) }
}
