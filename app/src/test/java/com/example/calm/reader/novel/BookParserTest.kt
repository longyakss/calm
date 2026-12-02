package com.example.calm.reader.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BookParser 解析回归测试（纯 JVM，样本在测试里动态生成，不依赖外部文件）。
 *
 * 覆盖：TXT 编码探测与章节切分、EPUB spine 顺序、扩展名识别，
 *       以及历史上踩过坑的边界（NUL 残留、空文件）。
 * DOCX/PPTX 依赖 Android 的 XmlPullParser，测试在 androidTest（OfficeParserTest）。
 */
class BookParserTest {

    private fun tempFile(name: String, bytes: ByteArray): File =
        File.createTempFile("calm_test_", "_$name").apply {
            writeBytes(bytes)
            deleteOnExit()
        }

    private fun zipFile(name: String, entries: Map<String, ByteArray>): File {
        val f = File.createTempFile("calm_test_", "_$name")
        ZipOutputStream(f.outputStream().buffered()).use { zos ->
            entries.forEach { (path, data) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        f.deleteOnExit()
        return f
    }

    private fun epubSample(): File = zipFile(
        "sample.epub",
        mapOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>测试书名</dc:title>
                  </metadata>
                  <manifest>
                    <item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/text/ch1.xhtml" to
                "<html><body><h1>第一章</h1><p>第一章正文内容</p></body></html>".toByteArray(),
            "OEBPS/text/ch2.xhtml" to
                "<html><body><h1>第二章</h1><p>第二章正文内容</p></body></html>".toByteArray()
        )
    )

    // ================= 扩展名识别 =================

    @Test
    fun novelExtensions_coverAllSupportedFormats() {
        listOf("txt", "epub", "umd", "jar", "mobi", "azw3", "docx", "pptx").forEach { ext ->
            assertTrue("应识别 $ext", BookParser.isNovel(File("a.$ext")))
        }
        assertFalse("pdf 不是小说格式", BookParser.isNovel(File("a.pdf")))
        assertFalse("大写扩展名也要识别", !BookParser.isNovel(File("a.EPUB")))
    }

    // ================= TXT =================

    @Test
    fun txt_utf8_chaptersDetected() {
        val text = buildString {
            append("第一章 开始\n正文一\n")
            append("第二章 继续\n正文二\n")
        }
        val book = BookParser.parse(tempFile("utf8.txt", text.toByteArray(Charsets.UTF_8)))
        assertEquals("TXT", book.format)
        assertTrue("应切出两章，实际 ${book.chapters.map { it.title }}", book.chapters.size >= 2)
        assertTrue(book.chapters.any { it.content.contains("正文一") })
        assertTrue(book.chapters.any { it.content.contains("正文二") })
    }

    @Test
    fun txt_gbk_charsetDetected() {
        val text = "第一章 开始\n这是 GBK 编码的正文\n"
        val bytes = text.toByteArray(charset("GBK"))
        val book = BookParser.parse(tempFile("gbk.txt", bytes))
        assertTrue("GBK 正文应被正确解码", book.chapters.any { it.content.contains("这是 GBK 编码的正文") })
    }

    @Test
    fun txt_utf16le_withBom_decoded() {
        val text = "第一章 开始\nUTF16 正文内容\n"
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + text.toByteArray(Charsets.UTF_16LE)
        val book = BookParser.parse(tempFile("utf16.txt", bytes))
        assertTrue("UTF-16 正文应被正确解码", book.chapters.any { it.content.contains("UTF16 正文内容") })
    }

    @Test
    fun txt_doesNotContainNulChars() {
        // 历史 bug：UTF-16 尾部 NUL 未清理导致正文带 \u0000
        val bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val bytes = bom + "第一章\n正文\u0000".toByteArray(Charsets.UTF_16LE)
        val book = BookParser.parse(tempFile("nul.txt", bytes))
        assertFalse("正文不应含 NUL 字符",
            book.chapters.any { it.content.contains('\u0000') || it.title.contains('\u0000') })
    }

    // ================= EPUB =================

    /** 嵌套 NCX：章 navPoint 下再挂节 navPoint（真实书《反惰性》的结构） */
    private fun epubNestedTocSample(): File = zipFile(
        "nested.epub",
        mapOf(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
            """.trimIndent().toByteArray(),
            "OEBPS/content.opf" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>嵌套目录</dc:title>
                  </metadata>
                  <manifest>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c2" href="text/ch1_part1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c3" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="c4" href="text/ch1_part2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="c1"/>
                    <itemref idref="c2"/>
                    <itemref idref="c4"/>
                    <itemref idref="c3"/>
                  </spine>
                </package>
            """.trimIndent().toByteArray(),
            "OEBPS/toc.ncx" to """
                <?xml version='1.0' encoding='utf-8'?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <navMap>
                    <navPoint id="n1" playOrder="1">
                      <navLabel><text>第一章</text></navLabel>
                      <content src="text/ch1.xhtml"/>
                      <navPoint id="n2" playOrder="2">
                        <navLabel><text>第一节</text></navLabel>
                        <content src="text/ch1_part1.xhtml"/>
                      </navPoint>
                      <navPoint id="n3" playOrder="3">
                        <navLabel><text>第二节</text></navLabel>
                        <content src="text/ch2.xhtml"/>
                      </navPoint>
                    </navPoint>
                  </navMap>
                </ncx>
            """.trimIndent().toByteArray(),
            "OEBPS/text/ch1.xhtml" to
                "<html><body><h1>第一章</h1><p>第一章开头</p></body></html>".toByteArray(),
            "OEBPS/text/ch1_part1.xhtml" to
                "<html><body><h2>第一节</h2><p>第一章续</p></body></html>".toByteArray(),
            "OEBPS/text/ch2.xhtml" to
                "<html><body><h2>第二节</h2><p>第二章正文</p></body></html>".toByteArray(),
            "OEBPS/text/ch1_part2.xhtml" to
                "<html><body><p>第一节续（无目录条目）</p></body></html>".toByteArray()
        )
    )

    @Test
    fun epub_nestedNcx_keepsFirstChildSection() {
        // 历史 bug：非贪婪正则整段匹配 navPoint，父节点会吞掉第一个子节点，
        // 导致该子节点无目录标题被误判为「拆章」并入上一章（反惰性丢 8 条目录）。
        val book = BookParser.parse(epubNestedTocSample())
        assertEquals("嵌套 navPoint 应全部保留为独立章节", 3, book.chapters.size)
        assertEquals(
            listOf("第一章", "第一节", "第二节"),
            book.chapters.map { it.title }
        )
        assertTrue(book.chapters[1].content.contains("第一章续"))
    }

    @Test
    fun epubViewChapters_aggregateSplitFilesAndMatchTextSplit() {
        // 原版排版与纯文本必须用同一套章节划分：一个目录条目 = 一章，
        // 无目录条目的续章文件并入上一章（否则两模式章号/标题错位）。
        val file = epubNestedTocSample()
        val outDir = File.createTempFile("calm_epub_view_", "").apply {
            delete()
            mkdirs()
        }
        val viewChapters = BookParser.extractEpubForWebView(file, outDir)
        val textChapters = BookParser.parse(file).chapters
        assertEquals(textChapters.map { it.title }, viewChapters.map { it.title })
        assertEquals(3, viewChapters.size)
        assertEquals("第一节", viewChapters[1].title)
        assertEquals("续章文件应并入上一章", 2, viewChapters[1].files.size)
        outDir.deleteRecursively()
    }

    @Test
    fun epub_spineOrderRespected() {
        val book = BookParser.parse(epubSample())
        assertEquals("EPUB", book.format)
        assertEquals("测试书名", book.title)
        assertEquals(2, book.chapters.size)
        // manifest 里 c2 在 c1 之前，但 spine 是 c1 → c2
        assertTrue("第一章应在前面", book.chapters[0].content.contains("第一章正文内容"))
        assertTrue("第二章应在后面", book.chapters[1].content.contains("第二章正文内容"))
    }

    // ================= DOCX =================

    // ================= 章节标题识别 =================

    @Test
    fun chapterTitle_recognizesCommonPatterns() {
        // 通过 TXT 切分间接验证正则
        val text = "第一章 风起\n内容A\n第十二卷 终章\n内容B\n"
        val book = BookParser.parse(tempFile("titles.txt", text.toByteArray()))
        assertTrue(book.chapters.size >= 2)
    }

    @Test
    fun emptyTxt_returnsSingleChapterWithoutCrash() {
        val book = BookParser.parse(tempFile("empty.txt", ByteArray(0)))
        assertEquals("TXT", book.format)
        assertTrue(book.chapters.isNotEmpty())
    }
}
