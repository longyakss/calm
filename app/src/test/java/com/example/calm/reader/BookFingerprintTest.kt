package com.example.calm.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 书内容指纹 BookFingerprint 单测（定版清单 #14 · R6）。
 * 核心契约：改名/移动 → 指纹不变；内容不同 → 指纹不同；目录/不存在 → 空串回退 path。
 */
class BookFingerprintTest {

    private fun tmpFile(name: String, content: ByteArray): File {
        val f = File(System.getProperty("java.io.tmpdir"), "calm-fp-$name-${System.nanoTime()}")
        f.writeBytes(content)
        return f
    }

    @Test
    fun sameContent_renamed_sameFingerprint() {
        val bytes = ByteArray(20_000) { (it % 251).toByte() }
        val a = tmpFile("a.txt", bytes)
        val b = tmpFile("b.txt", bytes) // 同名不同路径 = 模拟改名/拷贝
        try {
            val fa = BookFingerprint.of(a)
            val fb = BookFingerprint.of(b)
            assertTrue("指纹应非空", fa.isNotBlank())
            assertEquals(fa, fb)
        } finally {
            a.delete(); b.delete()
        }
    }

    @Test
    fun differentContent_differentFingerprint() {
        val a = tmpFile("x1.bin", ByteArray(20_000) { 1 })
        val b = tmpFile("x2.bin", ByteArray(20_000) { 2 })
        try {
            assertNotEquals(BookFingerprint.of(a), BookFingerprint.of(b))
        } finally {
            a.delete(); b.delete()
        }
    }

    @Test
    fun onlyHeadTailAndSizeMatter_notMiddle() {
        // 首尾 4KB + 大小参与哈希；中间差异若落在 (首4KB, 尾4KB) 之外且大小相同，指纹仍不同
        // —— 这里验证「大小不同」就足以区分，覆盖大小参与哈希这一契约。
        val small = tmpFile("small.bin", ByteArray(4096) { 7 })
        val big = tmpFile("big.bin", ByteArray(8192) { 7 })
        try {
            assertNotEquals(BookFingerprint.of(small), BookFingerprint.of(big))
        } finally {
            small.delete(); big.delete()
        }
    }

    @Test
    fun smallFile_wholeFileHashed() {
        // 小于 4KB 的文件：首 4KB 即全文，尾 4KB 因 size<=TAIL 不再重复读。应能正常出指纹。
        val f = tmpFile("tiny.txt", "hello".toByteArray())
        try {
            val fp = BookFingerprint.of(f)
            assertTrue(fp.isNotBlank())
            assertEquals(40, fp.length) // SHA-1 hex 长度
        } finally {
            f.delete()
        }
    }

    @Test
    fun nonexistentFile_emptyFingerprint() {
        val f = File(System.getProperty("java.io.tmpdir"), "calm-fp-nonexistent-${System.nanoTime()}.txt")
        assertEquals("", BookFingerprint.of(f))
    }

    @Test
    fun directory_emptyFingerprint() {
        val dir = File(System.getProperty("java.io.tmpdir"), "calm-fp-dir-${System.nanoTime()}").also { it.mkdirs() }
        try {
            assertEquals("", BookFingerprint.of(dir))
        } finally {
            dir.delete()
        }
    }

    @Test
    fun determinism_sameInputSameOutput() {
        val bytes = ByteArray(15_000) { (it % 113).toByte() }
        val f = tmpFile("det.bin", bytes)
        try {
            assertEquals(BookFingerprint.of(f), BookFingerprint.of(f))
        } finally {
            f.delete()
        }
    }
}
