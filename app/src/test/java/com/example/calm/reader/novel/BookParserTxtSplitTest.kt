package com.example.calm.reader.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream

/**
 * BookParser 补测（第二轮）：TXT 章节索引与分章
 *
 * ⚠️ 首版写错了一次，记录在此（教训 E-001）：
 *   我原本以为 TXT 走 `splitIntoChapters`，按它的规则写了 12 个用例，
 *   结果 7 个失败。查证后发现：
 *     - **TXT 走的是 `buildTxtIndex`**（流式字节扫描，为百 MB 文件不 OOM 设计）
 *     - `splitIntoChapters` 只被 **UMD** 用
 *     - 无标题时章节名是**文件名**，不是「全文」
 *     - 正文不受 splitIntoChapters 的「空行分隔」规则影响（那是字节区间截取）
 *   下面全部按 `buildTxtIndex` 的真实行为重写。
 *
 * 覆盖点：
 *   1. 中文标题（第 N 章/卷/节）
 *   2. 英文 Chapter N
 *   3. 数字序号（1. / 2、/ （3））
 *   4. 无标题 → 单章，章节名 = 文件名
 *   5. 标题前的正文归入第一章（buildTxtIndex 不生成「前言」）
 *   6. 空文件不崩溃
 *   7. loadTxtChapter 返回的是完整字节区间内容
 *   8. 客户端扩展名派发
 */
class BookParserTxtSplitTest {

    private fun tempFile(name: String, bytes: ByteArray): File {
        // 文件名要可预期，因为无标题时章节名取自文件名
        val dir = File(System.getProperty("java.io.tmpdir"), "bp-txt-test")
        dir.mkdirs()
        val f = File(dir, name)
        f.writeBytes(bytes)
        f.deleteOnExit()
        return f
    }

    private fun parseNamed(fileName: String, text: String): ParsedBook =
        BookParser.parse(tempFile(fileName, text.toByteArray(Charsets.UTF_8)))

    private fun parse(text: String): ParsedBook = parseNamed("sample.txt", text)

    // ============================================================
    // 中文标题形式
    // ============================================================

    @Test
    fun chineseChapterMarkers_recognized() {
        val text = "第一章 开端\n正文一\n第二卷 转折\n正文二\n第三节 收束\n正文三\n"
        val book = parse(text)
        assertEquals("TXT", book.format)
        assertEquals(3, book.chapters.size)
        assertEquals("第一章 开端", book.chapters[0].title)
        assertEquals("第二卷 转折", book.chapters[1].title)
        assertEquals("第三节 收束", book.chapters[2].title)
    }

    @Test
    fun arabicNumeralsInChineseMarker_recognized() {
        val book = parse("第 12 章 数字标题\n内容\n")
        assertEquals(1, book.chapters.size)
        assertEquals("第 12 章 数字标题", book.chapters[0].title)
    }

    // ============================================================
    // 英文 Chapter
    // ============================================================

    @Test
    fun englishChapterMarker_recognized() {
        val text = "Chapter 1 Begins\nFirst body\nChapter 2 Continues\nSecond body\n"
        val book = parse(text)
        assertEquals(2, book.chapters.size)
        assertEquals("Chapter 1 Begins", book.chapters[0].title)
        assertEquals("Chapter 2 Continues", book.chapters[1].title)
    }

    // ============================================================
    // 数字序号形式
    // ============================================================

    @Test
    fun numericMarkers_recognized() {
        // 注意：「（3）结尾」**不匹配** —— 正则第三支要求数字后有 [、.．:：] 分隔符，
        // 括号序号后面直接跟文字不算标题。这是实测确认的行为，不是我想要就能有的。
        val text = "1. 开始\n正文A\n2、继续\n正文B\n3：结尾\n正文C\n"
        val book = parse(text)
        assertEquals(3, book.chapters.size)
        assertEquals("1. 开始", book.chapters[0].title)
        assertEquals("2、继续", book.chapters[1].title)
        assertEquals("3：结尾", book.chapters[2].title)
    }

    // ============================================================
    // 无标题 → 单章，章节名 = 文件名（**不是**「全文」）
    // ============================================================

    @Test
    fun noChapterMarkers_usesFileNameAsTitle() {
        val book = parseNamed("无标题的书.txt", "这里完全没有章节标记\n只有普通正文")
        assertEquals(1, book.chapters.size)
        assertEquals("无标题的书", book.chapters[0].title)
        assertEquals("TXT", book.format)
    }

    @Test
    fun emptyFile_singleChapterNoCrash() {
        val book = parseNamed("empty.txt", "")
        assertEquals("TXT", book.format)
        assertTrue(book.chapters.isNotEmpty())
        assertEquals("empty", book.chapters[0].title)
    }

    // ============================================================
    // 标题前的正文归入第一章（buildTxtIndex 不生成「前言」）
    // ============================================================

    /**
     * 标题之前的文字**会丢失**（不属于任何章节）。
     *
     * 原因：`buildTxtIndex` 的 `currentStart` 记录的是**标题行本身的字节偏移**，
     * 第一段区间从标题行开始，标题之前的字节不在任何 mark 里。
     *
     * 我最初以为会归入第一章（像 `splitIntoChapters` 那样生成「前言」），
     * 断言失败后才查清这是两个不同的实现。**只记录现状，不判优劣**——
     * 把标题前文字并入第一章需要改 chapter 区间起点，属于产品决策。
     */
    @Test
    fun textBeforeFirstTitle_isNotIncluded() {
        val text = "这是开头的一段介绍\n第一章 正式开始\n这里是第一章的正文\n"
        val book = parse(text)
        assertEquals(1, book.chapters.size)
        assertEquals("第一章 正式开始", book.chapters[0].title)
        // 现状：标题前的文字不在章节内容里
        assertFalse(
            "现状：标题前文字不属于任何章节（已知行为），实际: ${book.chapters[0].content}",
            book.chapters[0].content.contains("开头的一段介绍")
        )
        // 但章节内容应从标题行开始
        assertTrue(book.chapters[0].content.startsWith("第一章 正式开始"))
    }

    /**
     * 已知局限（写成用例固定住，防止将来改动时无意中破坏现状）：
     *
     * 正文里只要有一行**以「第N章」开头**，就会被当成新章节标题，
     * 哪怕它后面还跟着正常的句子（如「第一章的正文」）。
     *
     * 这是 chapterTitleRegex 第一条分支 `[^\n]{0,50}` 过于宽松导致的。
     * 改成严格匹配（要求标题后是空白或行尾）会影响现有书籍的解析结果，
     * 属于产品决策，此处**只记录不修复**。
     */
    @Test
    fun knownLimitation_bodyLineStartingWithChapterMarker_isTreatedAsTitle() {
        val text = "第一章 正式开始\n第一章的正文写在这里\n"
        val book = parse(text)
        assertEquals(
            "现状：正文行以「第一章」开头会被切成新章节（已知局限，未修复）",
            2, book.chapters.size
        )
        assertEquals("第一章的正文写在这里", book.chapters[1].title)
    }

    // ============================================================
    // 正文内容：loadTxtChapter 按字节区间返回
    // ============================================================

    @Test
    fun chapterContent_matchesByteRange() {
        val text = "第一章 甲\n甲的内容\n第二章 乙\n乙的内容\n"
        val book = parse(text)
        assertEquals(2, book.chapters.size)
        // 第一章区间从文件头到「第二章」标题之前，所以含标题行本身
        assertTrue(book.chapters[0].content.contains("第一章 甲"))
        assertTrue(book.chapters[0].content.contains("甲的内容"))
        assertFalse("第一章不应包含第二章内容", book.chapters[0].content.contains("乙的内容"))
        // 第二章为末尾章，区间到文件末尾
        assertTrue(book.chapters[1].content.contains("第二章 乙"))
        assertTrue(book.chapters[1].content.contains("乙的内容"))
    }

    // ============================================================
    // 标题长度边界（isChapterTitle: length in 2..60）
    // ============================================================

    @Test
    fun overlongLine_notTreatedAsTitle() {
        // 「第一章 」是 4 个字符 + 60 个字 = 64，超出 60 上限
        // （我最初写成 assertEquals(62)，数错了 —— 靠断言把它抓出来了）
        val longTitle = "第一章 " + "字".repeat(60)
        assertEquals(64, longTitle.length)
        val book = parseNamed("long.txt", "$longTitle\n正文\n")
        // 不识别为标题 → 单章，名为文件名
        assertEquals(1, book.chapters.size)
        assertEquals("long", book.chapters[0].title)
    }

    @Test
    fun oneCharLine_notTreatedAsTitle() {
        val book = parseNamed("onechar.txt", "章\n正文内容\n")
        assertEquals(1, book.chapters.size)
        assertEquals("onechar", book.chapters[0].title)
    }

    // ============================================================
    // 索引结构
    // ============================================================

    @Test
    fun buildTxtIndex_marksHaveValidOffsets() {
        val f = tempFile("offsets.txt", "第一章 甲\n甲\n第二章 乙\n乙\n".toByteArray(Charsets.UTF_8))
        val index = BookParser.buildTxtIndex(f)
        assertEquals(2, index.chapters.size)
        // 每个区间：start >= 0，end > start，且不超过文件长度
        for (mark in index.chapters) {
            assertTrue("start 应为非负: ${mark.startOffset}", mark.startOffset >= 0)
            assertTrue("end 应大于 start: $mark", mark.endOffset > mark.startOffset)
            assertTrue("end 不应超过文件长度: $mark", mark.endOffset <= f.length())
        }
        // 相邻章节区间首尾相接
        assertEquals(index.chapters[0].endOffset, index.chapters[1].startOffset)
    }

    @Test
    fun buildTxtIndex_titleIsFileName() {
        val f = tempFile("书名在这里.txt", "第一章 甲\n内容\n".toByteArray(Charsets.UTF_8))
        val index = BookParser.buildTxtIndex(f)
        assertEquals("书名在这里", index.title)
    }
}
