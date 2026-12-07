package com.example.calm.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 粘贴冲突策略 pasteFile 的纯 JVM 单测（定版清单 #13 · F6）。
 *
 * 2026-12-08 回归发现：覆盖原先实现成「先删目标再复制」，同目录复制时源就是目标，
 * 一删把唯一一份文件删没了。这里锁住：任何覆盖路径下原内容都不会丢。
 */
class PasteConflictTest {

    private fun tmpDir(): File = File(System.getProperty("java.io.tmpdir"), "calm-paste-${System.nanoTime()}").also { it.mkdirs() }

    @Test
    fun copyOverwrite_sameDirectory_sameFile_keepsOriginal() {
        val dir = tmpDir()
        try {
            val file = File(dir, "a.txt").apply { writeText("唯一一份") }
            assertTrue(pasteFile(file, dir, PasteMode.COPY, ConflictAction.OVERWRITE))
            assertEquals("唯一一份", File(dir, "a.txt").readText())
            assertEquals(listOf("a.txt"), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun copyOverwrite_crossDirectory_replacesContentAndLeavesNoTemp() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(src, "a.txt").writeText("新内容")
            File(dst, "a.txt").writeText("旧内容")
            assertTrue(pasteFile(File(src, "a.txt"), dst, PasteMode.COPY, ConflictAction.OVERWRITE))
            assertEquals("新内容", File(dst, "a.txt").readText())
            assertEquals(listOf("a.txt"), dst.list()!!.toList())
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }

    @Test
    fun copyOverwrite_directory_replacesWholeTree() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(src, "d/new.txt").apply { parentFile!!.mkdirs(); writeText("n") }
            File(dst, "d/old-only.txt").apply { parentFile!!.mkdirs(); writeText("o") }
            assertTrue(pasteFile(File(src, "d"), dst, PasteMode.COPY, ConflictAction.OVERWRITE_ALL))
            assertEquals(listOf("new.txt"), File(dst, "d").list()!!.toList())
            assertEquals(listOf("d"), dst.list()!!.toList())
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }

    @Test
    fun copyRename_appendsSequenceAndKeepsOriginal() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(src, "a.txt").writeText("new")
            File(dst, "a.txt").writeText("old")
            assertTrue(pasteFile(File(src, "a.txt"), dst, PasteMode.COPY, ConflictAction.RENAME))
            assertEquals("old", File(dst, "a.txt").readText())
            assertEquals("new", File(dst, "a(1).txt").readText())
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }

    @Test
    fun copySkip_leavesTargetUntouched() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(src, "a.txt").writeText("new")
            File(dst, "a.txt").writeText("old")
            assertTrue(pasteFile(File(src, "a.txt"), dst, PasteMode.COPY, ConflictAction.SKIP))
            assertEquals("old", File(dst, "a.txt").readText())
            assertEquals(1, dst.list()!!.size)
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }

    @Test
    fun moveOverwrite_crossDirectory_movesAndRemovesSource() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(src, "a.txt").writeText("moved")
            File(dst, "a.txt").writeText("old")
            assertTrue(pasteFile(File(src, "a.txt"), dst, PasteMode.MOVE, ConflictAction.OVERWRITE))
            assertEquals("moved", File(dst, "a.txt").readText())
            assertFalse(File(src, "a.txt").exists())
            assertEquals(listOf("a.txt"), dst.list()!!.toList())
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }

    @Test
    fun copyOverwrite_missingSource_reportsFailureAndKeepsOldFile() {
        val src = tmpDir()
        val dst = tmpDir()
        try {
            File(dst, "a.txt").writeText("old")
            assertFalse(pasteFile(File(src, "a.txt"), dst, PasteMode.COPY, ConflictAction.OVERWRITE))
            assertEquals("old", File(dst, "a.txt").readText())
        } finally { src.deleteRecursively(); dst.deleteRecursively() }
    }
}
