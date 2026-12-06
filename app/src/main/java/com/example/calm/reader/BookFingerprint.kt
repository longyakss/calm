package com.example.calm.reader

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 书内容指纹（定版清单 #14 · R6）。
 *
 * 用「文件大小 + 首 4KB + 尾 4KB」做 SHA-1 指纹，作为书在书架/书签里的稳定身份：
 * - 改名 / 移动目录 → 指纹不变 → 进度与书签不丢
 * - 同一本书两份拷贝（内容相同）→ 指纹相同 → 进度可对上
 * - 两个同名但内容不同的文件 → 指纹不同 → 不会串进度
 *
 * 纯 JVM，只依赖 java.io（可单测）。读文件失败（文件不存在/无权限）返回空串，
 * 让调用方回退到 path 匹配（兼容期）。
 */
object BookFingerprint {

    const val HEAD_BYTES = 4096L
    const val TAIL_BYTES = 4096L

    /**
     * 计算文件内容指纹，返回 40 位小写 hex（SHA-1），失败返回空串。
     * 目录（漫画文件夹）不可直接哈希，返回空串（漫画进度仍按 path 匹配）。
     */
    fun of(file: File): String = runCatching {
        if (!file.isFile) return ""
        val digest = MessageDigest.getInstance("SHA-1")
        // 文件大小（8 字节大端）
        digest.update(longToBytes(file.length()))
        // 首 4KB
        readRange(file, 0, HEAD_BYTES)?.let { digest.update(it) }
        // 尾 4KB
        val size = file.length()
        if (size > TAIL_BYTES) {
            readRange(file, size - TAIL_BYTES, TAIL_BYTES)?.let { digest.update(it) }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault("")

    /** 便捷：按绝对路径算指纹。 */
    fun ofPath(path: String): String = of(File(path))

    private fun readRange(file: File, offset: Long, len: Long): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val buf = ByteArray(len.toInt())
            val read = raf.read(buf)
            if (read <= 0) return null
            if (read == buf.size) buf else buf.copyOf(read)
        }
    }.getOrNull()

    private fun longToBytes(v: Long): ByteArray = ByteArray(8) { i ->
        (v shr (8 * (7 - i))).toByte()
    }
}
