package com.example.calm.files

import net.lingala.zip4j.ZipFile
import java.io.File
import java.io.InputStream

/** 压缩包内条目 */
data class ArchiveEntry(val path: String, val size: Long, val isDirectory: Boolean)

/**
 * 基于.Zip4j 的压缩包引擎
 * - 免解压列出条目（fileHeaders）
 * - 免解压读流提取单条目（图片/文本预览）
 * - 一键解压全部 / 多选压缩为 ZIP
 */
object ArchiveHelper {

    val archiveExtensions = setOf("zip", "cbz", "jar", "epub")
    val imageExtensions = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
    val textExtensions = setOf("txt", "md", "json", "xml", "html", "htm", "log", "ini", "css", "js")
    val novelExtensions = setOf("txt", "epub", "umd", "jar")
    val videoExtensions = setOf("mp4", "mkv", "webm", "flv", "avi", "mov", "ts")
    val audioExtensions = setOf("mp3", "m4a", "aac", "wav", "ogg", "flac")

    fun isArchive(file: File): Boolean = file.extension.lowercase() in archiveExtensions

    /** 列出压缩包全部条目（免解压），失败返回空列表 */
    fun listEntries(archive: File): List<ArchiveEntry> = runCatching {
        ZipFile(archive).fileHeaders
            .filter { !it.fileName.startsWith("__MACOSX") }
            .map { ArchiveEntry(it.fileName, it.uncompressedSize, it.isDirectory) }
    }.getOrDefault(emptyList())

    /** 统计压缩包内图片条目数（判定是否为漫画包） */
    fun countImageEntries(entries: List<ArchiveEntry>): Int = entries.count { entry ->
        !entry.isDirectory && entry.path.substringAfterLast('.', "").lowercase() in imageExtensions
    }

    /** 统计文件夹内图片文件数（判定是否为漫画文件夹） */
    fun countImagesInDir(dir: File): Int = runCatching {
        dir.listFiles()?.count {
            it.isFile && it.extension.lowercase() in imageExtensions
        } ?: 0
    }.getOrDefault(0)

    /** 免解压提取单条目到目标文件（供图片预览/漫画单页读取） */
    fun extractEntry(archive: File, entryPath: String, destFile: File): Boolean = runCatching {
        val zip = ZipFile(archive)
        val header = zip.getFileHeader(entryPath) ?: return false
        destFile.parentFile?.mkdirs()
        zip.getInputStream(header).use { input ->
            destFile.outputStream().use { output -> input.copyTo(output) }
        }
        true
    }.getOrDefault(false)

    /** 免解压读文本条目前 N 字符（内部预览用，限制读取量防大文件） */
    fun readTextEntry(archive: File, entryPath: String, limitChars: Int = 20000): String? = runCatching {
        val zip = ZipFile(archive)
        val header = zip.getFileHeader(entryPath) ?: return null
        zip.getInputStream(header).use { input -> readUpTo(input, 64 * 1024) }
            .let { String(it, Charsets.UTF_8).take(limitChars) }
    }.getOrNull()

    /** 一键解压到目标目录 */
    fun extractAll(archive: File, destDir: File): Boolean = runCatching {
        destDir.mkdirs()
        ZipFile(archive).extractAll(destDir.absolutePath)
        true
    }.getOrDefault(false)

    /** 多选文件/文件夹压缩为 ZIP */
    fun zipFiles(files: List<File>, dest: File): Boolean = runCatching {
        dest.parentFile?.mkdirs()
        val zip = ZipFile(dest)
        files.forEach { file ->
            if (file.isDirectory) zip.addFolder(file) else zip.addFile(file)
        }
        true
    }.getOrDefault(false)

    private fun readUpTo(input: InputStream, maxBytes: Int): ByteArray {
        val buf = ByteArray(maxBytes)
        var offset = 0
        while (offset < maxBytes) {
            val n = input.read(buf, offset, maxBytes - offset)
            if (n <= 0) break
            offset += n
        }
        return buf.copyOf(offset)
    }
}
