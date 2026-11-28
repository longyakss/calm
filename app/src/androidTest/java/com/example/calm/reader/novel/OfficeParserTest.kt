package com.example.calm.reader.novel

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * DOCX/PPTX 解析测试：依赖 Android 运行时的 XmlPullParser，必须在设备/模拟器上跑。
 * 运行：./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class OfficeParserTest {

    private fun zipFile(name: String, entries: Map<String, ByteArray>): File {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        val f = File(dir, "calm_test_$name")
        ZipOutputStream(f.outputStream().buffered()).use { zos ->
            entries.forEach { (path, data) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return f
    }

    private fun docxSample(): File = zipFile(
        "sample.docx",
        mapOf(
            "word/document.xml" to """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>第一章 标题</w:t></w:r></w:p>
                    <w:p><w:r><w:t>正文第一段</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>模块</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>章节</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>开篇</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>第一章</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                    <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>第二章 标题</w:t></w:r></w:p>
                    <w:p><w:r><w:t>第二章正文</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent().toByteArray()
        )
    )

    @Test
    fun docx_headingSplitAndContentPreserved() {
        val book = BookParser.parse(docxSample())
        assertEquals("DOCX", book.format)
        assertEquals(
            "应按 Heading1 切章，实际 ${book.chapters.map { it.title }}",
            2, book.chapters.size
        )
        assertEquals("第一章 标题", book.chapters[0].title)
        assertTrue(book.chapters[0].content.contains("正文第一段"))
        assertTrue(book.chapters[1].content.contains("第二章正文"))
    }

    @Test
    fun docx_tableRowKeepsCellsTogether() {
        val book = BookParser.parse(docxSample())
        val all = book.chapters.joinToString("\n") { it.content }
        val row = all.lines().firstOrNull { it.startsWith("{{tbl:") }
        assertTrue("应有表格行，实际内容：$all", row != null)
        assertTrue("表头两列应在同一行：$row", row!!.contains('\t'))
        assertTrue(row.contains("模块") && row.contains("章节"))
    }

    @Test
    fun docx_missingDocumentXml_throwsReadableError() {
        val bad = zipFile("bad.docx", mapOf("word/other.xml" to "<a/>".toByteArray()))
        val error = runCatching { BookParser.parse(bad) }.exceptionOrNull()
        assertTrue(
            "应抛出可读错误，实际 $error",
            error is IllegalArgumentException && error.message?.contains("document.xml") == true
        )
    }

    @Test
    fun pptx_textExtracted() {
        val ppt = zipFile(
            "sample.pptx",
            mapOf(
                "ppt/slides/slide1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <p:sld xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                           xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
                      <p:cSld><p:spTree>
                        <p:sp><p:txBody>
                          <a:p><a:r><a:t>幻灯片标题文字</a:t></a:r></a:p>
                          <a:p><a:r><a:t>要点一</a:t></a:r></a:p>
                        </p:txBody></p:sp>
                      </p:spTree></p:cSld>
                    </p:sld>
                """.trimIndent().toByteArray()
            )
        )
        val book = BookParser.parse(ppt)
        assertEquals("PPTX", book.format)
        val all = book.chapters.joinToString("\n") { it.content }
        assertTrue("应提取到幻灯片文字，实际：$all", all.contains("幻灯片标题文字"))
        assertTrue(all.contains("要点一"))
    }
}
