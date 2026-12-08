package com.example.calm.downloader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Metalink4 解析器的纯 JVM 单测（2026-12-08 补测：downloader 此前单测为 0）。
 *
 * 解析器只依赖 xmlpull 的 StringReader 入口，不需要 Android。
 * 锁住的行为：优先级排序与去重、只收 http(s) 链接、size/hash 可选、无链接的文件丢弃、
 * 坏 XML 返回 null（调用方据此走普通直链）。
 */
class MetalinkParserTest {

    @Test
    fun parse_sortsUrlsByPriorityAscending() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="a.iso">
                <url priority="3">https://mirror3.example.com/a.iso</url>
                <url priority="1">https://mirror1.example.com/a.iso</url>
                <url priority="2">https://mirror2.example.com/a.iso</url>
              </file>
            </metalink>
        """.trimIndent()
        val files = MetalinkParser.parse(xml)!!
        assertEquals(1, files.size)
        assertEquals(
            listOf(
                "https://mirror1.example.com/a.iso",
                "https://mirror2.example.com/a.iso",
                "https://mirror3.example.com/a.iso",
            ),
            files[0].urls
        )
    }

    @Test
    fun parse_missingPriority_treatedAsLowest() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="a.iso">
                <url>https://no-priority.example.com/a.iso</url>
                <url priority="5">https://p5.example.com/a.iso</url>
              </file>
            </metalink>
        """.trimIndent()
        val urls = MetalinkParser.parse(xml)!![0].urls
        assertEquals(listOf("https://p5.example.com/a.iso", "https://no-priority.example.com/a.iso"), urls)
    }

    @Test
    fun parse_keepsSizeAndSha256() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="b.iso">
                <size>12345</size>
                <hash type="sha-256">abc123</hash>
                <url priority="1">https://x.example.com/b.iso</url>
              </file>
            </metalink>
        """.trimIndent()
        val f = MetalinkParser.parse(xml)!![0]
        assertEquals(12345L, f.size)
        assertEquals("abc123", f.hashSha256)
        assertEquals("b.iso", f.fileName)
    }

    @Test
    fun parse_missingSizeAndHash_defaults() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="c.iso"><url priority="1">http://x.example.com/c.iso</url></file>
            </metalink>
        """.trimIndent()
        val f = MetalinkParser.parse(xml)!![0]
        assertEquals(0L, f.size)
        assertNull(f.hashSha256)
    }

    @Test
    fun parse_skipsNonHttpUrls() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="d.iso">
                <url priority="1">ftp://x.example.com/d.iso</url>
                <url priority="2">https://ok.example.com/d.iso</url>
              </file>
            </metalink>
        """.trimIndent()
        assertEquals(listOf("https://ok.example.com/d.iso"), MetalinkParser.parse(xml)!![0].urls)
    }

    @Test
    fun parse_fileWithoutUrls_dropped() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="no-url.iso"><size>1</size></file>
              <file name="ok.iso"><url priority="1">https://x.example.com/ok.iso</url></file>
            </metalink>
        """.trimIndent()
        assertEquals(listOf("ok.iso"), MetalinkParser.parse(xml)!!.map { it.fileName })
    }

    @Test
    fun parse_duplicateUrls_deduped() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="e.iso">
                <url priority="2">https://same.example.com/e.iso</url>
                <url priority="1">https://same.example.com/e.iso</url>
              </file>
            </metalink>
        """.trimIndent()
        assertEquals(1, MetalinkParser.parse(xml)!![0].urls.size)
    }

    @Test
    fun parse_multipleFiles_preservedInOrder() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="1.iso"><url priority="1">https://x.example.com/1</url></file>
              <file name="2.iso"><url priority="1">https://x.example.com/2</url></file>
              <file name="3.iso"><url priority="1">https://x.example.com/3</url></file>
            </metalink>
        """.trimIndent()
        assertEquals(listOf("1.iso", "2.iso", "3.iso"), MetalinkParser.parse(xml)!!.map { it.fileName })
    }

    @Test
    fun parse_brokenXml_returnsNull() {
        assertNull(MetalinkParser.parse("<metalink><file name='a'>"))
        assertNull(MetalinkParser.parse(""))
        assertNull(MetalinkParser.parse("not xml at all"))
    }

    @Test
    fun parse_validButEmpty_returnsNull() {
        // 有 XML 结构但一个可用文件都没有 → null（调用方回退普通直链）
        assertNull(MetalinkParser.parse("<metalink xmlns='urn:ietf:params:xml:ns:metalink'></metalink>"))
    }

    @Test
    fun parse_fileWithoutName_returnsNull() {
        // 缺 name 的文件无法落盘，整份视为不可用
        val xml = "<metalink><file><url>https://x.example.com/a</url></file></metalink>"
        assertNull(MetalinkParser.parse(xml))
    }

    @Test
    fun parse_trimsWhitespaceAroundUrls() {
        val xml = """
            <metalink xmlns="urn:ietf:params:xml:ns:metalink">
              <file name="f.iso">
                <url priority="1">
                   https://trim.example.com/f.iso
                </url>
              </file>
            </metalink>
        """.trimIndent()
        assertTrue(MetalinkParser.parse(xml)!![0].urls.single() == "https://trim.example.com/f.iso")
    }
}
