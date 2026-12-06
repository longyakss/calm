package com.example.calm.reader

import com.example.calm.reader.novel.BookChapter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全文搜索核心 FullTextSearch 单测（定版清单 #14 · R1）。
 * 覆盖：全书命中（多章）、大小写不敏感、命中上限截断、当前章节搜索、空查询。
 */
class FullTextSearchTest {

    private fun chapters(vararg pairs: Pair<String, String>): List<BookChapter> =
        pairs.map { BookChapter(it.first, it.second) }

    @Test
    fun searchAll_findsAcrossChapters() {
        val chs = chapters(
            "一" to "这是第一章。\n主角名字叫 赵云。\n继续。",
            "二" to "第二章。\n赵云 再次出现。",
            "三" to "第三章无关键词。"
        )
        val hits = FullTextSearch.searchAll(
            chapterCount = chs.size,
            chapterTitle = { chs[it].title },
            provider = FullTextSearch.providerOf(chs),
            query = "赵云"
        )
        assertEquals(2, hits.size)
        assertEquals(listOf(0, 1), hits.map { it.chapter })
        assertTrue(hits.all { it.context.contains("赵云") })
    }

    @Test
    fun searchAll_caseInsensitive() {
        val chs = chapters("一" to "Hello World\nlowercase here")
        val hits = FullTextSearch.searchAll(
            chs.size, { "一" }, FullTextSearch.providerOf(chs), "hello"
        )
        assertEquals(1, hits.size)
        assertEquals(0, hits[0].para)
    }

    @Test
    fun searchAll_capsAtMaxHits() {
        val chs = chapters("一" to (0 until 100).joinToString("\n") { "命中$it" })
        val hits = FullTextSearch.searchAll(
            chs.size, { "一" }, FullTextSearch.providerOf(chs), "命中", maxHits = 10
        )
        assertEquals(10, hits.size)
    }

    @Test
    fun searchAll_emptyQuery_returnsEmpty() {
        val chs = chapters("一" to "abc")
        val hits = FullTextSearch.searchAll(chs.size, { "一" }, FullTextSearch.providerOf(chs), "   ")
        assertTrue(hits.isEmpty())
    }

    @Test
    fun searchInChapter_returnsParagraphIndices() {
        val paras = listOf("第一章开头", "中间有赵云", "结尾", "又出现赵云一次")
        assertEquals(listOf(1, 3), FullTextSearch.searchInChapter(paras, "赵云"))
    }

    @Test
    fun searchInChapter_caseInsensitive() {
        val paras = listOf("ABC", "abc 小写")
        assertEquals(listOf(0, 1), FullTextSearch.searchInChapter(paras, "abc"))
    }

    @Test
    fun searchInChapter_emptyQuery_empty() {
        assertEquals(emptyList<Int>(), FullTextSearch.searchInChapter(listOf("a", "b"), ""))
    }

    @Test
    fun snippet_truncatesLongContext() {
        // 通过 searchAll 的 context 字段间接验证 snippet 截断 + 省略号
        val long = "前前后后若干字" + "目标词" + "后后若干字若干字若干字若干字若干字若干字若干字若干字若干字若干字"
        val chs = chapters("一" to long)
        val hits = FullTextSearch.searchAll(chs.size, { "一" }, FullTextSearch.providerOf(chs), "目标词")
        assertEquals(1, hits.size)
        val ctx = hits[0].context
        assertTrue(ctx.contains("目标词"))
        assertTrue("应含省略号截断", ctx.contains("…") || ctx.length < long.length)
    }
}
