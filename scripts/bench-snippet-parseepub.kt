    fun parseEpub(file: File): ParsedBook {
        val zip = ZipFile(file)
        val container = readZipEntry(zip, "META-INF/container.xml")
            ?: throw IllegalArgumentException("无效 EPUB：缺少 container.xml")
        val opfPath = Regex("full-path\\s*=\\s*\"([^\"]+)\"")
            .find(String(container, Charsets.UTF_8))?.groupValues?.get(1)
            ?: throw IllegalArgumentException("无效 EPUB：container.xml 中未找到 OPF 路径")

        val opfBytes = readZipEntry(zip, opfPath)
            ?: throw IllegalArgumentException("无效 EPUB：缺少 $opfPath")
        val opfText = String(opfBytes, detectCharset(opfBytes).charset)
        val opfBase = opfPath.substringBeforeLast('/', "")

        val bookTitle = Regex("<dc:title[^>]*>([\\s\\S]*?)</dc:title>", RegexOption.IGNORE_CASE)
            .find(opfText)?.groupValues?.get(1)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: file.nameWithoutExtension

        // manifest: id → href
        val manifest = Regex("<item\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(opfText)
            .mapNotNull { tag ->
                val id = attr(tag.value, "id") ?: return@mapNotNull null
                val href = attr(tag.value, "href") ?: return@mapNotNull null
                id to href
            }
            .toMap()
        // spine 阅读顺序
        val spineIds = Regex("<itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opfText)
            .mapNotNull { attr(it.value, "idref") }
            .toList()

        val chapters = mutableListOf<BookChapter>()
        val hrefs = if (spineIds.isNotEmpty()) spineIds.mapNotNull { manifest[it] } else manifest.values
        // NCX/nav 目录：href(去片段) → 目录标题（比 <title> 更友好，如「第一章 xxx」）
        val tocTitles = parseEpubToc(zip, opfBase, opfText, manifest)
        val hasToc = tocTitles.isNotEmpty()
        for (href in hrefs) {
            val plainHref = href.substringBefore('#')
            val entryPath = resolveZipPath(opfBase, plainHref)
            val bytes = readZipEntry(zip, entryPath) ?: continue
            val (title, content) = extractHtml(bytes)
            if (content.isBlank()) continue
            // 目录标题按「文件名」匹配（parseEpubToc 的 key 是 basename，非完整相对路径）
            val tocTitle = tocTitles[plainHref.substringAfterLast('/')]?.takeIf { it.isNotBlank() }
            if (hasToc && tocTitle == null) {
                // 有目录时，无独立目录条目的续章（如 part0004_split_001）合并进上一章
                val last = chapters.lastOrNull()
                if (last != null) {
                    chapters[chapters.size - 1] = last.copy(content = last.content + "\n" + content)
                    continue
                }
            }
            val name = tocTitle
                ?: title.takeIf { it.isNotBlank() && it != bookTitle }
                ?: "章节 ${chapters.size + 1}"
            chapters.add(BookChapter(name, content))
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("EPUB 未解析到章节内容")
        return ParsedBook(bookTitle, "EPUB", chapters)
    }