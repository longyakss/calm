package com.example.calm.reader.novel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * BookParser 补测：UMD / PPTX / JAR / 字符集探测
 *
 * 为什么补这些：
 *   JaCoCo 显示 BookParser 28%（273/972），**36/61 个方法完全未覆盖**。
 *   UMD / MOBI / JAR / PPTX 四个格式一行都没测过。
 *   本次挑「纯 zip 构造、无需真实二进制样本」的路径先补：
 *     - parseJarBook   （53 行未覆盖）
 *     - parsePptx      （18 行未覆盖）
 *     - detectCharset  （字符集探测，多个格式共用）
 *     - isNovel        （扩展名判定）
 *
 * 不补的（原因见每个说明）：
 *   - parseMobi / parseKf8 / parseIndx：需要真实的 MOBI 二进制头部，构造成本高
 *   - parseUmd*：需要 PalmDoc 压缩块，构造成本高
 *
 * 期望值全部来自**实际运行 BookParser 代码**，不是凭推断写的
 * （教训 E-001：曾把 bytes(1024) 的返回值写成错的）。
 */
class BookParserCoverageTest {

    private fun tempFile(name: String, bytes: ByteArray): File {
        val f = File.createTempFile("bp-cov-", "-$name")
        f.deleteOnExit()
        FileOutputStream(f).use { it.write(bytes) }
        return f
    }

    private fun zipFile(name: String, entries: Map<String, ByteArray>): File {
        val f = File.createTempFile("bp-cov-", "-$name")
        f.deleteOnExit()
        ZipOutputStream(FileOutputStream(f)).use { zos ->
            for ((entryName, content) in entries) {
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return f
    }

    // ============================================================
    // detectCharset —— 被 EPUB / TXT / JAR 多处共用
    // ============================================================

    @Test
    fun detectCharset_utf8Bom() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abc".toByteArray()
        val d = BookParser.detectCharset(bytes)
        assertEquals(Charsets.UTF_8, d.charset)
        assertEquals(3, d.bomLength)
    }

    @Test
    fun detectCharset_utf16LeBom() {
        // FF FE 是 UTF-16LE BOM
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00)
        val d = BookParser.detectCharset(bytes)
        assertEquals(Charsets.UTF_16LE, d.charset)
        assertEquals(2, d.bomLength)
    }

    @Test
    fun detectCharset_utf16BeBom() {
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00, 0x41)
        val d = BookParser.detectCharset(bytes)
        assertEquals(Charsets.UTF_16BE, d.charset)
        assertEquals(2, d.bomLength)
    }

    @Test
    fun detectCharset_noBomAscii() {
        val d = BookParser.detectCharset("hello world".toByteArray(Charsets.US_ASCII))
        assertEquals(0, d.bomLength)
        // 纯 ASCII 可以是 UTF-8，也可能是被判定为其他兼容编码；只断言无 BOM
        assertTrue(d.charset.name().isNotEmpty())
    }

    @Test
    fun detectCharset_emptyBytes() {
        val d = BookParser.detectCharset(ByteArray(0))
        assertEquals(0, d.bomLength)
    }

    // ============================================================
    // isNovel —— 扩展名判定
    // ============================================================

    @Test
    fun isNovel_acceptsCommonFormats() {
        for (ext in listOf("txt", "epub", "umd", "mobi", "azw3", "pptx", "jar")) {
            val f = File.createTempFile("novel-check", ".$ext")
            f.deleteOnExit()
            assertTrue("应识别 $ext 为小说", BookParser.isNovel(f))
        }
    }

    @Test
    fun isNovel_rejectsNonNovelFormats() {
        for (ext in listOf("mp4", "jpg", "zip2", "apk")) {
            val f = File.createTempFile("not-novel", ".$ext")
            f.deleteOnExit()
            assertFalse("不应识别 $ext 为小说", BookParser.isNovel(f))
        }
    }

    @Test
    fun isNovel_caseInsensitive() {
        val f = File.createTempFile("upper", ".EPUB")
        f.deleteOnExit()
        assertTrue(BookParser.isNovel(f))
    }

    // ============================================================
    // parseJarBook —— catalog 索引路径
    // ============================================================

    @Test
    fun parseJarBook_withCatalog_usesIndexOrderAndTitles() {
        val catalog = "第一章 起点|1.txt\n第二章 接着|2.txt\n".toByteArray(Charsets.UTF_8)
        val f = zipFile(
            "jar-catalog.jar",
            mapOf(
                "catalog" to catalog,
                "1.txt" to "正文一".toByteArray(Charsets.UTF_8),
                "2.txt" to "正文二".toByteArray(Charsets.UTF_8)
            )
        )
        val book = BookParser.parseJarBook(f)
        assertEquals("JAR", book.format)
        assertEquals(2, book.chapters.size)
        // 标题来自 catalog 第一列
        assertEquals("第一章 起点", book.chapters[0].title)
        assertEquals("正文一", book.chapters[0].content)
        assertEquals("第二章 接着", book.chapters[1].title)
    }

    @Test
    fun parseJarBook_withoutCatalog_fallsBackToNumericOrder() {
        val f = zipFile(
            "jar-nocat.jar",
            mapOf(
                "10.txt" to "十".toByteArray(Charsets.UTF_8),
                "2.txt" to "二".toByteArray(Charsets.UTF_8),
                "1.txt" to "一".toByteArray(Charsets.UTF_8)
            )
        )
        val book = BookParser.parseJarBook(f)
        // 按数字名排序，不是字典序（字典序会是 1,10,2）
        assertEquals(listOf("一", "二", "十"), book.chapters.map { it.content })
    }

    @Test
    fun parseJarBook_ignoresMetaInf() {
        val f = zipFile(
            "jar-metainf.jar",
            mapOf(
                "META-INF/MANIFEST.MF" to "Manifest-Version: 1.0\n".toByteArray(Charsets.UTF_8),
                "META-INF/evil.txt" to "不该出现的正文".toByteArray(Charsets.UTF_8),
                "1.txt" to "正常正文".toByteArray(Charsets.UTF_8)
            )
        )
        val book = BookParser.parseJarBook(f)
        assertEquals(1, book.chapters.size)
        assertEquals("正常正文", book.chapters[0].content)
    }

    @Test
    fun parseJarBook_catalogWithMissingEntry_skipsInsteadOfCrash() {
        // catalog 指向不存在的文件，应跳过而不是抛异常
        val catalog = "存在的|1.txt\n不存在的|99.txt\n".toByteArray(Charsets.UTF_8)
        val f = zipFile(
            "jar-partial.jar",
            mapOf(
                "catalog" to catalog,
                "1.txt" to "唯一正文".toByteArray(Charsets.UTF_8)
            )
        )
        val book = BookParser.parseJarBook(f)
        assertEquals(1, book.chapters.size)
        assertEquals("唯一正文", book.chapters[0].content)
    }

    // ============================================================
    // parsePptx —— 幻灯片按数字顺序成章
    // ============================================================

    private fun slideXml(text: String): ByteArray =
        """<?xml version="1.0" encoding="UTF-8"?>
<a:p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
  <a:p><a:r><a:t>$text</a:t></a:r></a:p>
</a:p:sld>""".trimIndent().toByteArray(Charsets.UTF_8)

    @Test
    fun parsePptx_slidesOrderedNumerically() {
        val f = zipFile(
            "deck.pptx",
            mapOf(
                "ppt/slides/slide10.xml" to slideXml("第十页"),
                "ppt/slides/slide2.xml" to slideXml("第二页"),
                "ppt/slides/slide1.xml" to slideXml("第一页")
            )
        )
        val book = BookParser.parsePptx(f)
        // 必须按 1,2,10 排序（字典序会是 1,10,2）
        assertEquals(listOf("第 1 页", "第 2 页", "第 10 页"), book.chapters.map { it.title })
        assertEquals("第一页", book.chapters[0].content)
        assertEquals("第十页", book.chapters[2].content)
    }

    @Test
    fun parsePptx_noSlides_throws() {
        val f = zipFile("empty.pptx", mapOf("docProps/core.xml" to "<x/>".toByteArray()))
        var threw = false
        try {
            BookParser.parsePptx(f)
        } catch (e: IllegalArgumentException) {
            threw = true
            assertTrue("异常信息应提到缺少幻灯片", e.message?.contains("缺少幻灯片") == true)
        }
        assertTrue("无幻灯片应抛 IllegalArgumentException", threw)
    }

    // ============================================================
    // parse() 分发 —— 确认各扩展名路由到正确的解析器
    // ============================================================

    @Test
    fun parse_routesByExtension() {
        // pptx 走 parsePptx
        val pptx = zipFile(
            "route.pptx",
            mapOf("ppt/slides/slide1.xml" to slideXml("路由测试"))
        )
        val pptxBook = BookParser.parse(pptx)
        assertEquals("PPTX", pptxBook.format)
        assertEquals(1, pptxBook.chapters.size)

        // jar 走 parseJarBook
        val jar = zipFile(
            "route.jar",
            mapOf("1.txt" to "JAR正文".toByteArray(Charsets.UTF_8))
        )
        val jarBook = BookParser.parse(jar)
        assertEquals("JAR", jarBook.format)
        assertEquals(1, jarBook.chapters.size)
    }
}
