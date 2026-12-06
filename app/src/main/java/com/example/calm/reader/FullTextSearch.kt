package com.example.calm.reader

import com.example.calm.reader.novel.BookChapter

/**
 * 全书全文搜索核心（定版清单 #14 · R1），纯 JVM 可测。
 *
 * 只在**已解析的章节文本**上做匹配，不做 IO——IO（TXT 逐章加载）由调用方在协程里
 * 按 [TxtChapterProvider] 惰性提供，保证「可取消」（调用方协程取消即中断逐章读盘）。
 */
object FullTextSearch {

    /** 一次命中：章节序号 + 章节标题 + 段落序号 + 上下文片段。 */
    data class Hit(
        val chapter: Int,
        val chapterTitle: String,
        val para: Int,
        val context: String,   // 命中段落的截断片段（含 query 前后若干字）
    )

    /** 惰性取章正文：TXT 大文件走流式按需读，不一次全载入内存。 */
    fun interface ChapterProvider {
        fun content(chapterIndex: Int): String?
    }

    /** 由内存中的全量章节列表构造 provider（EPUB/UMD/JAR 全量解析场景）。 */
    fun providerOf(chapters: List<BookChapter>): ChapterProvider = ChapterProvider { i ->
        chapters.getOrNull(i)?.content
    }

    /**
     * 全书搜索：逐章取正文 → 按行切段 → 大小写不敏感匹配 query。
     * 返回前 [maxHits] 条命中（默认 200，防大书一次性塞爆结果）。
     *
     * 可取消性由调用方保证：本函数是同步的，调用方把它放在可取消协程里，
     * 且 [provider] 每次 IO 前会检查协程是否已取消（kotlinx.coroutines.ensureActive）。
     */
    fun searchAll(
        chapterCount: Int,
        chapterTitle: (Int) -> String,
        provider: ChapterProvider,
        query: String,
        maxHits: Int = 200
    ): List<Hit> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        val lowered = term.lowercase()
        val out = mutableListOf<Hit>()
        for (ci in 0 until chapterCount) {
            if (out.size >= maxHits) break
            val content = provider.content(ci) ?: continue
            val paras = splitParagraphs(content)
            paras.forEachIndexed { pi, p ->
                if (out.size >= maxHits) return@forEachIndexed
                val idx = p.lowercase().indexOf(lowered)
                if (idx >= 0) {
                    out.add(
                        Hit(
                            chapter = ci,
                            chapterTitle = chapterTitle(ci),
                            para = pi,
                            context = snippet(p, idx, term.length)
                        )
                    )
                }
            }
        }
        return out
    }

    /** 当前章节内搜索：返回命中段落序号（由调用方 scrollToItem）。 */
    fun searchInChapter(paragraphs: List<String>, query: String): List<Int> {
        val term = query.trim()
        if (term.isEmpty()) return emptyList()
        val lowered = term.lowercase()
        return paragraphs.mapIndexedNotNull { i, p ->
            if (p.lowercase().contains(lowered)) i else null
        }
    }

    /** 段落切分：与 NovelReaderScreen 的 splitLongParagraphs 前的原始语义一致（按行）。 */
    fun splitParagraphs(content: String): List<String> =
        content.lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** 命中上下文片段：截取 query 前后若干字符，避免整段过长发不出。 */
    private fun snippet(para: String, idx: Int, queryLen: Int): String {
        val context = 24
        val start = (idx - context).coerceAtLeast(0)
        val end = (idx + queryLen + context).coerceAtMost(para.length)
        val head = if (start > 0) "…" else ""
        val tail = if (end < para.length) "…" else ""
        return head + para.substring(start, end) + tail
    }
}
