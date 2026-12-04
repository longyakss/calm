package com.example.calm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FileTypes 单元测试。
 *
 * 重点守住三件事（2026-12-04 Code Review 问题 3b）：
 * 1. `.mpd` 归「视频」但**不可播放**（项目无 media3-dash）——防止有人把 playable 直接改回 video；
 * 2. `downloadFolderFor` 与旧 `DownloadManager.typeFolder` 的差异点（mpd→Videos、jar/cbz→Archives）；
 * 3. `naturalCompare` 与旧实现逐位等价（漫画阅读器图片顺序完全依赖它）。
 */
class FileTypesTest {

    @Test
    fun `extOf 去 query 与 fragment 并转小写`() {
        assertEquals("jpg", FileTypes.extOf("https://a.cn/c.jpg?w=100&h=20"))
        assertEquals("mp4", FileTypes.extOf("HTTPS://A.CN/V.MP4"))
        assertEquals("png", FileTypes.extOf("https://a.cn/i.png#frag"))
        assertEquals("", FileTypes.extOf("https://a.cn/noext"))
        assertEquals("", FileTypes.extOf(""))
        // 多级扩展名取最后一级（与旧实现 substringAfterLast('.') 一致）
        assertEquals("gz", FileTypes.extOf("book.tar.gz"))
    }

    @Test
    fun `mpd 属于视频但不可播放`() {
        assertTrue("mpd 应被分类为视频（图标/分类/目录）", FileTypes.isVideo("http://a.cn/stream.mpd"))
        assertFalse("mpd 不能交给播放器：缺 media3-dash", FileTypes.isPlayable("http://a.cn/stream.mpd"))
        assertTrue("m4v 既可分类也可播放", FileTypes.isPlayable("movie.m4v"))
        assertTrue(FileTypes.isVideo("movie.m4v"))
        assertFalse("mpd 不在 playable 里", "mpd" in FileTypes.playable)
    }

    @Test
    fun `playable 是 video 去掉 mpd 的子集`() {
        assertEquals(FileTypes.video - setOf("mpd"), FileTypes.playable)
        assertTrue(FileTypes.playable.all { it in FileTypes.video })
    }

    @Test
    fun `downloadFolderFor 分类与行为变化点`() {
        assertEquals("Videos", FileTypes.downloadFolderFor("a.mp4"))
        // 行为变化（有意为之）：旧 typeFolder 把 mpd / jar / cbz 归到 Others
        assertEquals("Videos", FileTypes.downloadFolderFor("a.mpd"))
        assertEquals("Archives", FileTypes.downloadFolderFor("a.jar"))
        assertEquals("Archives", FileTypes.downloadFolderFor("a.cbz"))
        assertEquals("Music", FileTypes.downloadFolderFor("a.flac"))
        assertEquals("Pictures", FileTypes.downloadFolderFor("a.webp"))
        assertEquals("Documents", FileTypes.downloadFolderFor("a.epub"))
        assertEquals("Apps", FileTypes.downloadFolderFor("a.apk"))
        assertEquals("Others", FileTypes.downloadFolderFor("a.unknownext"))
        assertEquals("Others", FileTypes.downloadFolderFor("noext"))
    }

    @Test
    fun `ebook 单一真源覆盖 BookParser 与下载中心的旧集合`() {
        val legacy = setOf("txt", "epub", "umd", "jar", "mobi", "azw3", "docx", "pptx")
        assertEquals(legacy, FileTypes.ebook)
        assertTrue(FileTypes.isEbook("book.EPUB"))
        assertFalse(FileTypes.isEbook("book.azw"))
    }

    @Test
    fun `sanitizeName 替换非法字符并截断`() {
        assertEquals("a_b_c", FileTypes.sanitizeName("a/b:c"))
        assertEquals("资源", FileTypes.sanitizeName("   "))
        assertEquals("资源", FileTypes.sanitizeName(""))
        assertEquals("abc", FileTypes.sanitizeName("abc", maxLen = 40))
        assertEquals(5, FileTypes.sanitizeName("abcdefghij", maxLen = 5).length)
        // 站点后缀故意不剥离：属于标题美化，不混进文件名安全（中间的空格仍会被替换成下划线）
        assertEquals("歌_-_YouTube", FileTypes.sanitizeName("歌 - YouTube"))
    }

    @Test
    fun `naturalCompare 数字段按数值比较`() {
        val src = listOf("10.png", "2.png", "1.png", "001.png")
        // 数值相等（1 与 001）时比较器返回 0，保持原有相对顺序（稳定排序），不额外细化
        assertEquals(listOf("1.png", "001.png", "2.png", "10.png"), src.sortedWith(FileTypes.naturalOrder))
        val chapter = listOf("ch10/x", "ch9/x", "ch100/x", "ch2/x")
        assertEquals(listOf("ch2/x", "ch9/x", "ch10/x", "ch100/x"), chapter.sortedWith(FileTypes.naturalOrder))
    }

    @Test
    fun `naturalCompare 相等_前缀_与长度差异`() {
        assertEquals(0, FileTypes.naturalCompare("abc", "abc"))
        assertEquals(0, FileTypes.naturalCompare("", ""))
        // 相等数值不同补零写法：旧实现相等时返回 0（保持稳定排序语义）
        assertEquals(0, FileTypes.naturalCompare("01", "1"))
        assertTrue(FileTypes.naturalCompare("a", "a1") < 0)
        assertTrue(FileTypes.naturalCompare("a1", "a") > 0)
        assertTrue(FileTypes.naturalCompare("a1", "a2") < 0)
        assertTrue(FileTypes.naturalCompare("a2", "a10") < 0)
        // 非数字前缀按字符比较
        assertTrue(FileTypes.naturalCompare("A", "a") < 0)
    }

    @Test
    fun `naturalCompare 与旧 String 扩展实现逐位等价`() {
        // 旧实现（FileManagerScreen / ComicReaderScreen 各一份，逐字相同）
        fun legacy(a: String, b: String): Int {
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
        val samples = listOf(
            "1.png", "02.png", "10.png", "010.png", "a1b2.png", "a1b10.png", "a1b10c.png",
            "第1话.jpg", "第12话.jpg", "第100话.jpg", "x", "xy", "", "123", "0012", "9a", "09a"
        )
        for (a in samples) for (b in samples) {
            assertEquals("compare($a,$b)", legacy(a, b), FileTypes.naturalCompare(a, b))
        }
    }
}
