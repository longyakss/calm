package com.example.calm.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 全盘搜索底层实现 deepSearch 的纯 JVM 单测（定版清单 #13 · F1）。
 * 用 JVM 临时目录造文件树，验证：递归命中 / 忽略大小写 / 跳过点目录 / 上限截断。
 */
class FileSearchTest {

    private fun tmpDir(): File = File(System.getProperty("java.io.tmpdir"), "calm-search-${System.nanoTime()}").also { it.mkdirs() }

    @Test
    fun deepSearch_matchesNameAcrossSubdirectories() {
        val root = tmpDir()
        try {
            File(root, "a.txt").writeText("x")
            File(root, "sub").mkdirs()
            File(root, "sub/b.txt").writeText("x")
            File(root, "sub/deep").mkdirs()
            File(root, "sub/deep/report-匹配.docx").writeText("x")

            val out = mutableListOf<File>()
            deepSearch(root, "report", out, 500)
            assertEquals(listOf("report-匹配.docx"), out.map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deepSearch_ignoresCase() {
        val root = tmpDir()
        try {
            File(root, "README.md").writeText("x")
            File(root, "sub").mkdirs()
            File(root, "sub/readme.TXT").writeText("x")

            val out = mutableListOf<File>()
            deepSearch(root, "readme", out, 500)
            assertEquals(setOf("README.md", "readme.TXT"), out.map { it.name }.toSet())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deepSearch_skipsDotDirectories() {
        val root = tmpDir()
        try {
            File(root, ".trash").mkdirs()
            File(root, ".trash/secret.txt").writeText("x")
            File(root, "visible.txt").writeText("x")

            val out = mutableListOf<File>()
            deepSearch(root, "secret", out, 500)
            assertTrue("点目录内的文件不应命中", out.isEmpty())

            val out2 = mutableListOf<File>()
            deepSearch(root, "visible", out2, 500)
            assertEquals(listOf("visible.txt"), out2.map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deepSearch_capsResultsAtMax() {
        val root = tmpDir()
        try {
            repeat(10) { i -> File(root, "match-$i.txt").writeText("x") }

            val out = mutableListOf<File>()
            deepSearch(root, "match", out, 3)
            assertEquals(3, out.size)
            // 截断后不再追加（第 4 个不进入）
            assertEquals(3, out.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deepSearch_matchesDirectoriesByOtherFilesOnly() {
        // 目录本身不进入结果（只匹配文件），仅作为递归路径
        val root = tmpDir()
        try {
            File(root, "match-dir").mkdirs()
            File(root, "match-dir/inside.txt").writeText("x")

            val out = mutableListOf<File>()
            deepSearch(root, "inside", out, 500)
            assertEquals(listOf("inside.txt"), out.map { it.name })
        } finally {
            root.deleteRecursively()
        }
    }
}
