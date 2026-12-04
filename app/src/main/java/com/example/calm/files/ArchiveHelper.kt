package com.example.calm.files

import net.lingala.zip4j.ZipFile
import java.io.File
import java.io.InputStream

/** 压缩包内条目 */
data class ArchiveEntry(val path: String, val size: Long, val isDirectory: Boolean)

/**
 * 压缩包引擎（功能清单 #2：rar/7z 免解压）
 * - zip 系（zip/cbz/jar/epub）:zip4j
 * - rar（仅 RAR4,RAR5 暂不支持）:junrar
 * - 7z:commons-compress SevenZFile
 * - 免解压列出条目 / 读流提取单条目（图片/文本预览）/ 一键解压全部 / 多选压缩为 ZIP
 */
object ArchiveHelper {

    // 扩展名集合的单一真源在 core/FileTypes，这里只做别名，避免 7 份集合各自漂移
    // （2026-12-04 Code Review 问题 3b：ArchiveHelper 的 video 缺 m4v/mpd、audio/image 也各少几项）
    val archiveExtensions: Set<String> get() = com.example.calm.core.FileTypes.archive
    val imageExtensions: Set<String> get() = com.example.calm.core.FileTypes.image
    val textExtensions: Set<String> get() = com.example.calm.core.FileTypes.text
    val videoExtensions: Set<String> get() = com.example.calm.core.FileTypes.video
    val audioExtensions: Set<String> get() = com.example.calm.core.FileTypes.audio

    /** 删除时实际以压缩包方式处理的格式（gz/tar/bz2/xz 在 [archiveExtensions] 里但引擎暂未支持） */
    private val engineArchiveExtensions = setOf("zip", "cbz", "jar", "epub", "rar", "7z")

    private val rarExtensions = setOf("rar")
    private val sevenZExtensions = setOf("7z")

    /**
     * 是否交给压缩包引擎处理。
     * 与 [archiveExtensions] 的差别：gz/tar/bz2/xz 在分类上算压缩包，但本引擎（zip4j/junrar/SevenZFile）
     * 目前不支持它们，直接 open 会抛异常——所以这里只认引擎真正支持的 6 种。
     */
    fun isArchive(file: File): Boolean = file.extension.lowercase() in engineArchiveExtensions

    /** 列出压缩包全部条目（免解压），失败返回空列表（RAR5/加密包会失败，调用方应有空态提示） */
    fun listEntries(archive: File): List<ArchiveEntry> {
        val ext = archive.extension.lowercase()
        return when {
            ext in rarExtensions -> listRar(archive)
            ext in sevenZExtensions -> list7z(archive)
            else -> runCatching {
                ZipFile(archive).fileHeaders
                    .filter { !it.fileName.startsWith("__MACOSX") }
                    .map { ArchiveEntry(it.fileName, it.uncompressedSize, it.isDirectory) }
            }.getOrDefault(emptyList())
        }
    }

    private fun listRar(archive: File): List<ArchiveEntry> = runCatching {
        com.github.junrar.Archive(archive).use { rar ->
            rar.fileHeaders
                .filter { !it.fileName.startsWith("__MACOSX") }
                .map {
                    ArchiveEntry(
                        it.fileName,
                        it.fullUnpackSize.takeIf { s -> s >= 0 } ?: 0L,
                        it.isDirectory
                    )
                }
        }
    }.getOrDefault(emptyList())

    private fun list7z(archive: File): List<ArchiveEntry> = runCatching {
        org.apache.commons.compress.archivers.sevenz.SevenZFile(archive).use { sz ->
            sz.entries.map { ArchiveEntry(it.name, it.size, it.isDirectory) }
        }
    }.getOrDefault(emptyList())

    /** 统计压缩包内图片条目数（判定是否为漫画包） */
    fun countImageEntries(entries: List<ArchiveEntry>): Int = entries.count { entry ->
        !entry.isDirectory && entry.path.substringAfterLast('.', "").lowercase() in imageExtensions
    }

    /** 免解压提取单条目到目标文件（供图片预览/漫画单页读取） */
    fun extractEntry(archive: File, entryPath: String, destFile: File): Boolean = runCatching {
        destFile.parentFile?.mkdirs()
        openEntry(archive, entryPath)?.use { input ->
            destFile.outputStream().use { output -> input.copyTo(output) }
            true
        } ?: false
    }.getOrDefault(false)

    /** 免解压读文本条目前 N 字符（内部预览用，限制读取量防大文件） */
    fun readTextEntry(archive: File, entryPath: String, limitChars: Int = 20000): String? = runCatching {
        openEntry(archive, entryPath)?.use { input ->
            String(readUpTo(input, 64 * 1024), Charsets.UTF_8).take(limitChars)
        }
    }.getOrNull()

    /** 按扩展名打开条目流（找不到返回 null） */
    private fun openEntry(archive: File, entryPath: String): InputStream? {
        val ext = archive.extension.lowercase()
        return when {
            ext in rarExtensions -> openRarEntry(archive, entryPath)
            ext in sevenZExtensions -> open7zEntry(archive, entryPath)
            else -> runCatching {
                val zip = ZipFile(archive)
                val header = zip.getFileHeader(entryPath) ?: return null
                zip.getInputStream(header)
            }.getOrNull()
        }
    }

    private fun openRarEntry(archive: File, entryPath: String): InputStream? = runCatching {
        val rar = com.github.junrar.Archive(archive)
        val header = rar.fileHeaders.firstOrNull {
            it.fileName == entryPath || it.fileName.replace('\\', '/') == entryPath
        }
        if (header == null) {
            rar.close()
            null
        } else {
            rar.getInputStream(header) // 流随 Archive 生命周期,调用方 use 时一并关闭 Archive
        }
    }.getOrNull()

    private fun open7zEntry(archive: File, entryPath: String): InputStream? = runCatching {
        val sz = org.apache.commons.compress.archivers.sevenz.SevenZFile(archive)
        val entry = sz.entries.firstOrNull {
            it.name == entryPath || it.name.replace('\\', '/') == entryPath
        }
        if (entry == null) {
            sz.close()
            null
        } else {
            sz.getInputStream(entry)
        }
    }.getOrNull()

    /** 一键解压到目标目录 */
    fun extractAll(archive: File, destDir: File): Boolean {
        val ext = archive.extension.lowercase()
        destDir.mkdirs()
        return when {
            ext in rarExtensions -> extractRarAll(archive, destDir)
            ext in sevenZExtensions -> extract7zAll(archive, destDir)
            else -> runCatching {
                ZipFile(archive).extractAll(destDir.absolutePath)
                true
            }.getOrDefault(false)
        }
    }

    private fun safeTarget(destDir: File, name: String): File? {
        if (name.contains("..")) return null
        val f = File(destDir, name)
        return if (f.canonicalPath.startsWith(destDir.canonicalPath)) f else null
    }

    private fun extractRarAll(archive: File, destDir: File): Boolean = runCatching {
        com.github.junrar.Archive(archive).use { rar ->
            for (header in rar.fileHeaders) {
                if (header.isDirectory) continue
                val target = safeTarget(destDir, header.fileName) ?: continue
                target.parentFile?.mkdirs()
                rar.getInputStream(header).use { ins -> target.outputStream().use { ins.copyTo(it) } }
            }
            true
        }
    }.getOrDefault(false)

    private fun extract7zAll(archive: File, destDir: File): Boolean = runCatching {
        org.apache.commons.compress.archivers.sevenz.SevenZFile(archive).use { sz ->
            for (entry in sz.entries) {
                if (entry.isDirectory) continue
                val target = safeTarget(destDir, entry.name) ?: continue
                target.parentFile?.mkdirs()
                sz.getInputStream(entry).use { ins -> target.outputStream().use { ins.copyTo(it) } }
            }
            true
        }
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
