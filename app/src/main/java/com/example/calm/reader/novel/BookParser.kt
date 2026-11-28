package com.example.calm.reader.novel

import net.lingala.zip4j.ZipFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import android.util.Log
import java.util.zip.Inflater

/** 一章：标题 + 正文 */
data class BookChapter(val title: String, val content: String)

/** 解析完成的整本书（EPUB/UMD/JAR 全量；TXT 中小文件全量，大文件请用 [TxtBookIndex] 流式） */
data class ParsedBook(val title: String, val format: String, val chapters: List<BookChapter>)

/** TXT 章节标记：字节偏移区间（按需加载不 OOM） */
data class TxtChapterMark(val title: String, val startOffset: Long, val endOffset: Long)

/** TXT 流式索引：编码 + 章节字节区间 */
class TxtBookIndex(
    val file: File,
    val charset: Charset,
    val title: String,
    val chapters: List<TxtChapterMark>
)

internal class DetectedCharset(val charset: Charset, val bomLength: Int)

/**
 * 小说多格式解析内核：TXT / EPUB / UMD / JAR
 * - TXT：编码探测（UTF-8/GBK/GB18030/UTF-16）+ 章节正则 + 字节偏移流式索引
 * - EPUB：container.xml → OPF spine 顺序 → XHTML 纯正文提取
 * - UMD：魔数 0x899B9ADE + 块结构（0x84 正文 Zlib/UTF-16LE、0x83 章节偏移、0x86 章节标题）
 * - JAR：J2ME 电子书索引文件（catalog/index.txt）+ 分章文本条目（UTF-8/UTF-16BE/GBK 自动识别）
 */
object BookParser {

    val novelExtensions = setOf("txt", "epub", "umd", "jar", "mobi", "azw3", "docx", "pptx")

    fun isNovel(file: File): Boolean = file.extension.lowercase() in novelExtensions

    /** 统一解析入口（全量模式；TXT 大文件建议用 [buildTxtIndex] + [loadTxtChapter]） */
    fun parse(file: File): ParsedBook = when (file.extension.lowercase()) {
        "txt" -> {
            val index = buildTxtIndex(file)
            val chapters = index.chapters.mapIndexed { i, mark ->
                BookChapter(mark.title, loadTxtChapter(file, index, i))
            }
            ParsedBook(index.title, "TXT", chapters)
        }
        "epub" -> parseEpub(file)
        "umd" -> parseUmd(file)
        "jar" -> parseJarBook(file)
        "docx" -> parseDocx(file)
        "pptx" -> parsePptx(file)
        "mobi", "azw3" -> parseMobi(file)
        else -> throw IllegalArgumentException("不支持的格式：${file.extension}")
    }

    // ============================================================
    // TXT：编码探测 + 流式章节索引
    // ============================================================

    /** 章节标题行判定（第X章 / Chapter X / 数字、标题） */
    private val chapterTitleRegex = Regex(
        "^(第\\s*[0-9０-９零一二三四五六七八九十百千万两]{1,12}\\s*[章节卷回部集篇][^\\n]{0,50}" +
            "|[Cc]hapter\\s+\\d+[^\\n]{0,60}" +
            "|[（(]?\\d{1,4}[）)]?[、.．:：][^\\n]{1,40})\\s*$"
    )

    private fun isChapterTitle(line: String): Boolean =
        line.length in 2..60 && chapterTitleRegex.matches(line)

    /**
     * 流式扫描 TXT 构建章节索引：仅扫描字节流并记录章节标题的字节偏移，
     * 不持有全文内存，百 MB 级文件不会 OOM。
     */
    fun buildTxtIndex(file: File): TxtBookIndex {
        val head = readHeadBytes(file, 64 * 1024)
        val detected = detectCharset(head)
        val charset = detected.charset
        val utf16 = charset == Charsets.UTF_16LE || charset == Charsets.UTF_16BE

        val marks = mutableListOf<TxtChapterMark>()
        var currentTitle: String? = null
        var currentStart = -1L
        var lastChapterStart = 0L

        fun handleLine(line: String, lineStart: Long) {
            if (isChapterTitle(line)) {
                val openTitle = currentTitle
                if (openTitle != null && currentStart >= 0) {
                    marks.add(TxtChapterMark(openTitle, currentStart, lineStart))
                }
                currentTitle = line
                currentStart = lineStart
            }
        }

        RandomAccessFile(file, "r").use { raf ->
            var blockStart = detected.bomLength.toLong()
            raf.seek(blockStart)
            val chunk = ByteArray(256 * 1024)
            var lineBuf = ByteArray(0)
            var lineStart = blockStart

            while (true) {
                val n = raf.read(chunk)
                if (n <= 0) break
                var i = 0
                var lastLineEnd = 0
                while (i < n) {
                    val isNewLine = if (utf16) {
                        if (charset == Charsets.UTF_16LE) {
                            chunk[i] == 0x0A.toByte() && i + 1 < n && chunk[i + 1] == 0x00.toByte()
                        } else {
                            chunk[i] == 0x00.toByte() && i + 1 < n && chunk[i + 1] == 0x0A.toByte()
                        }
                    } else {
                        chunk[i] == '\n'.code.toByte()
                    }
                    if (isNewLine) {
                        val lineBytes = lineBuf + chunk.copyOfRange(lastLineEnd, i)
                        handleLine(String(lineBytes, charset).trim('\r', ' ', '\t'), lineStart)
                        lineBuf = ByteArray(0)
                        lastLineEnd = i + (if (utf16) 2 else 1)
                        i = lastLineEnd
                        lineStart = blockStart + lastLineEnd
                    } else {
                        i++
                    }
                }
                lineBuf += chunk.copyOfRange(lastLineEnd, n)
                blockStart += n
            }
            if (lineBuf.isNotEmpty()) {
                handleLine(String(lineBuf, charset).trim('\r', ' ', '\t'), lineStart)
            }
            lastChapterStart = currentStart
        }

        val chapters = if (currentTitle != null && currentStart >= 0) {
            val closingTitle = currentTitle!!
            marks + TxtChapterMark(closingTitle, currentStart, file.length())
        } else {
            // 未识别到任何章节标题：整本作为单章
            listOf(TxtChapterMark(file.nameWithoutExtension, detected.bomLength.toLong(), file.length()))
        }
        return TxtBookIndex(file, charset, file.nameWithoutExtension, chapters)
    }

    /** 按索引加载 TXT 单章正文（仅读取章节字节区间） */
    fun loadTxtChapter(file: File, index: TxtBookIndex, position: Int): String {
        val mark = index.chapters[position]
        val len = (mark.endOffset - mark.startOffset).toInt()
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(mark.startOffset)
            val buf = ByteArray(len)
            raf.readFully(buf)
            // UTF-16 文件正文中可能夹带 \u0000（原 trim 只清首尾），这里全局去除
            return String(buf, index.charset).replace("\u0000", "").trim()
        }
    }

    // ============================================================
    // EPUB：container.xml → OPF spine → XHTML 正文
    // ============================================================

    fun parseEpub(file: File): ParsedBook {
        val zip = ZipFile(file)
        val container = readZipEntry(zip, "META-INF/container.xml")
            ?: throw IllegalArgumentException("无效 EPUB：缺少 container.xml")
        val opfPath = Regex("full-path\\s*=\\s*\"([^\"]+)\"")
            .find(String(container, Charsets.UTF_8))?.groupValues?.get(1)
            ?: throw IllegalArgumentException("无效 EPUB：container.xml 中未找到 OPF 路径")

        val opfBytes = readZipEntry(zip, opfPath)
            ?: throw IllegalArgumentException("无效 EPUB：缺少 $opfPath")
        val opfText = String(opfBytes, detectCharset(opfBytes).charset)
        val opfBase = opfPath.substringBeforeLast('/', "")

        val bookTitle = Regex("<dc:title[^>]*>([\\s\\S]*?)</dc:title>", RegexOption.IGNORE_CASE)
            .find(opfText)?.groupValues?.get(1)?.trim().takeUnless { it.isNullOrEmpty() }
            ?: file.nameWithoutExtension

        // manifest: id → href
        val manifest = Regex("<item\\b[^>]*/?>", RegexOption.IGNORE_CASE).findAll(opfText)
            .mapNotNull { tag ->
                val id = attr(tag.value, "id") ?: return@mapNotNull null
                val href = attr(tag.value, "href") ?: return@mapNotNull null
                id to href
            }
            .toMap()
        // spine 阅读顺序
        val spineIds = Regex("<itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opfText)
            .mapNotNull { attr(it.value, "idref") }
            .toList()

        val chapters = mutableListOf<BookChapter>()
        val hrefs = if (spineIds.isNotEmpty()) spineIds.mapNotNull { manifest[it] } else manifest.values
        for (href in hrefs) {
            val entryPath = resolveZipPath(opfBase, href.substringBefore('#'))
            val bytes = readZipEntry(zip, entryPath) ?: continue
            val (title, content) = extractHtml(bytes)
            if (content.isNotBlank()) {
                chapters.add(BookChapter(title.ifBlank { "章节 ${chapters.size + 1}" }, content))
            }
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("EPUB 未解析到章节内容")
        return ParsedBook(bookTitle, "EPUB", chapters)
    }

    // ============================================================
    // UMD：二进制块结构 + Zlib 解压
    // ============================================================

    /**
     * UMD v2 解析（按真实格式还原，参照开源 UMDReader）：
     * 帧结构 [0x23/0x24][2B 类型 LE][长度][数据]；0x23=元数据(1B 长度)、0x24=大块(4B 长度)。
     * 类型：0x0083 章节字节长度表；0x0084/0x00f1/0x000a zlib 正文块；0x0081 正文结束→裁剪章节。
     * 文本 UTF-16 双端序自适应（LE/BE 取汉字占比高者）。
     */
    /**
     * 统一 UMD 入口：先按标准块结构解析（0x23 块 + 裸 0x24 文本块方言），失败回退旧版扫描。
     */
    fun parseUmd(file: File): ParsedBook = runCatching { parseUmdStandard(file) }
        .getOrElse { parseUmdLegacy(file) }

    /** 标准 UMD 块结构解析：支持 0x86 正文块与裸 0x24 zlib 块两种方言 */
    private fun parseUmdStandard(file: File): ParsedBook {
        val bytes = file.readBytes()
        val magicOk = bytes.size > 9 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x9B.toByte() &&
            bytes[2] == 0x9A.toByte() && bytes[3] == 0xDE.toByte()
        if (!magicOk) throw IllegalArgumentException("不是有效的 UMD 文件（魔数不符）")

        var title = file.nameWithoutExtension
        val offsets = mutableListOf<Int>()
        val chapterTitles = mutableListOf<String>()
        val textChunks = mutableListOf<ByteArray>()

        var pos = 4
        while (pos < bytes.size - 2) {
            val bt = bytes[pos].toInt() and 0xFF
            if (bt == 0x23) {
                if (pos + 5 > bytes.size) break
                val dataType = le16(bytes, pos + 1)
                if (pos + 18 <= bytes.size &&
                    bytes[pos + 3].toInt() == 0x01 && bytes[pos + 9].toInt() == 0x24
                ) {
                    // len 字段语义 = 数据长度 + 9（块总长 = 18 字节头 + 数据）
                    val blockLen = le32(bytes, pos + 14).toInt()
                    val dataEnd = pos + 18 + blockLen - 9
                    if (blockLen < 9 || dataEnd > bytes.size) {
                        pos += 1
                        continue
                    }
                    val data = bytes.copyOfRange(pos + 18, dataEnd)
                    when (dataType) {
                        0x0083 -> {
                            offsets.clear()
                            var k = 0
                            while (k + 4 <= data.size) {
                                offsets.add(le32(data, k).toInt())
                                k += 4
                            }
                        }
                        0x0084 -> {
                            var q = 0
                            val ts = mutableListOf<String>()
                            val cap = if (offsets.isNotEmpty()) offsets.size else Int.MAX_VALUE
                            while (q < data.size && ts.size < cap) {
                                val tl = data[q].toInt() and 0xFF
                                q += 1
                                if (q + tl > data.size) break
                                ts.add(String(data, q, tl, Charsets.UTF_16LE).trim())
                                q += tl
                            }
                            if (ts.size > chapterTitles.size) chapterTitles.addAll(ts)
                        }
                        0x0086 -> textChunks.add(data)
                    }
                    pos = dataEnd
                } else if (dataType == 0x00F1) {
                    pos += 21
                } else if (dataType == 0x000C) {
                    // 文件结束标记
                    break
                } else if (dataType == 0x000A || dataType == 0x000B) {
                    // 内容结束/内容长度/文件尾/文件头：9 字节定长小块
                    pos += 9
                } else {
                    // 元数据块：23 type(2) 00 len(1) data(len-5)
                    val chunkLen = bytes[pos + 4].toInt() and 0xFF
                    if (chunkLen < 5 || pos + chunkLen > bytes.size) {
                        pos += 1
                        continue
                    }
                    if (dataType == 0x0002) {
                        val s = String(bytes, pos + 5, chunkLen - 5, Charsets.UTF_16LE).trim()
                        if (s.isNotBlank()) title = s
                    }
                    pos += chunkLen
                }
            } else if (bt == 0x24) {
                if (pos + 9 > bytes.size) break
                val chunkLen = le32(bytes, pos + 5).toInt()
                if (chunkLen < 9 || pos + chunkLen > bytes.size) break
                // 裸 0x24 正文块（部分制作工具不带 23 86 块头）；非 zlib 内容按块跳过
                val bare = bytes.copyOfRange(pos + 9, pos + chunkLen)
                if (inflateZlibFlexible(bare) != null) textChunks.add(bare)
                pos += chunkLen
            } else {
                pos += 1
            }
        }

        if (textChunks.isEmpty()) throw IllegalArgumentException("标准块结构未解析到正文")

        // 逐块 Zlib 解压（0x86 块可能带 1 字节校验头，裸块直接是 zlib 流）
        val articleBytes = ByteArrayOutputStream()
        for (chunk in textChunks) {
            val inflated = inflateZlibFlexible(chunk) ?: continue
            articleBytes.write(inflated)
        }
        val text = String(articleBytes.toByteArray(), Charsets.UTF_16LE)

        // 章节边界：0x83 偏移表（0 起始=绝对字节偏移；否则按累计长度切）
        val chapters = mutableListOf<BookChapter>()
        val sorted = offsets.filter { it >= 0 && it % 2 == 0 && it / 2 <= text.length }.distinct().sorted()
        if (sorted.size >= 2 && sorted.first() == 0) {
            for (i in sorted.indices) {
                val s = sorted[i] / 2
                val e = if (i + 1 < sorted.size) sorted[i + 1] / 2 else text.length
                val body = text.substring(s, e).trim()
                if (body.isEmpty()) continue
                val t = chapterTitles.getOrNull(chapters.size) ?: "第${chapters.size + 1}章"
                chapters.add(BookChapter(t, body))
            }
        }
        if (chapters.isEmpty() && offsets.size >= 2) {
            var start = 0
            for ((i, len) in offsets.withIndex()) {
                val end = minOf(start + len, text.length)
                if (end > start) {
                    chapters.add(
                        BookChapter(
                            chapterTitles.getOrNull(chapters.size) ?: "第${chapters.size + 1}章",
                            text.substring(start, end).trim()
                        )
                    )
                }
                start = end
                if (start >= text.length) break
            }
        }
        if (chapters.isEmpty()) {
            val byRegex = splitIntoChapters(text)
            if (byRegex.size >= 2) return ParsedBook(title, "UMD", byRegex)
            if (text.isNotBlank()) chapters.add(BookChapter(title, text.trim()))
        }
        if (chapters.isEmpty()) throw IllegalArgumentException("UMD 未解析到正文内容")
        return ParsedBook(title, "UMD", chapters)
    }

    /** Zlib 解压：兼容带 1 字节校验头的 0x86 块与裸 zlib 流 */
    private fun inflateZlibFlexible(data: ByteArray): ByteArray? {
        if (data.size <= 1) return null
        for (skip in 0..1) {
            val out = runCatching {
                val inflater = Inflater()
                inflater.setInput(data, skip, data.size - skip)
                val output = ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (!inflater.finished()) {
                    val n = inflater.inflate(buf)
                    if (n == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    } else {
                        output.write(buf, 0, n)
                    }
                }
                inflater.end()
                output.toByteArray()
            }.getOrNull()
            if (out != null && out.isNotEmpty()) return out
        }
        return null
    }

    /** 旧版逐字节扫描：兼容早期自制样本格式 */
    private fun parseUmdLegacy(file: File): ParsedBook {
        val bytes = file.readBytes()
        val magicOk = bytes.size > 9 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x9B.toByte() &&
            bytes[2] == 0x9A.toByte() && bytes[3] == 0xDE.toByte()
        if (!magicOk) throw IllegalArgumentException("不是有效的 UMD 文件（魔数不符）")

        var title = file.nameWithoutExtension
        val article = ByteArrayOutputStream()
        val chapterLens = mutableListOf<Int>()
        var chapterCount = 0
        var titlesRead = false
        val unknown24Types = mutableSetOf<Int>()
        val chapterTitles = mutableListOf<String>()

        var pos = 4
        while (pos < bytes.size) {
            val bt = bytes[pos].toInt() and 0xFF
            if (bt == 0x23) {
                if (pos + 5 > bytes.size) break
                val dataType = le16(bytes, pos + 1)
                val dataLen = bytes[pos + 4].toInt() and 0xFF
                val data = if (dataLen > 0 && pos + 5 + dataLen <= bytes.size)
                    bytes.copyOfRange(pos + 5, pos + 5 + dataLen) else ByteArray(0)
                when (dataType) {
                    0x0002 -> title = bestUnicode(data).takeIf { it.isNotBlank() } ?: title
                    0x0081 -> { /* 正文结束标记：章节在循环外统一裁剪 */ }
                }
                if (dataLen <= 0) pos += 1 else pos += dataLen
            } else if (bt == 0x24) {
                if (pos + 9 > bytes.size) break
                val dataType = le16(bytes, pos + 1)
                val dataLen = le32(bytes, pos + 5).toInt()
                if (dataLen <= 9 || pos + dataLen > bytes.size) break
                val chunk = bytes.copyOfRange(pos + 9, pos + dataLen)
                when (dataType) {
                    0x0083 -> {
                        // 章节字节长度表
                        chapterLens.clear()
                        var i = 0
                        while (i + 4 <= chunk.size) {
                            chapterLens.add(le32(chunk, i).toInt())
                            i += 4
                        }
                    }
                    0x0084, 0x00f1, 0x000a -> {
                        if (!titlesRead) {
                            // 章节标题：[1B 长度][UTF-16 标题] × chapterCount
                            var p = 0
                            var ok = true
                            val ts = mutableListOf<String>()
                            for (i in 0 until chapterCount) {
                                if (p + 1 > chunk.size) { ok = false; break }
                                val tl = chunk[p].toInt() and 0xFF; p += 1
                                if (p + tl * 2 > chunk.size) { ok = false; break }
                                ts.add(bestUnicode(chunk.copyOfRange(p, p + tl * 2))); p += tl * 2
                            }
                            if (ok && ts.isNotEmpty()) {
                                chapterTitles.addAll(ts)
                                titlesRead = true
                            }
                        } else {
                            unknown24Types.add(dataType)
                        }
                    }
                }
                if (dataLen <= 0) pos += 1 else pos += dataLen
            } else {
                pos += 1
            }
        }

        // 裁剪章节：article 按 chapterLens 切片，UTF-16 双端序自适应解码
        val articleBytes = article.toByteArray()
        val chapters = mutableListOf<BookChapter>()
        if (chapterLens.isNotEmpty() && articleBytes.isNotEmpty()) {
            var start = 0
            var idx = 0
            for (len in chapterLens) {
                val end = minOf(start + len, articleBytes.size)
                if (end > start) {
                    val text = bestUnicode(articleBytes.copyOfRange(start, end)).trim()
                    if (text.isNotEmpty()) {
                        val t = chapterTitles.getOrNull(idx) ?: "第${idx + 1}章"
                        chapters.add(BookChapter(t, text))
                        idx++
                    }
                }
                start = end
                if (start >= articleBytes.size) break
            }
        }
        if (chapters.isEmpty() && articleBytes.isNotEmpty()) {
            chapters.add(BookChapter(title, bestUnicode(articleBytes).trim()))
        }
        if (chapters.isEmpty()) {
            if (unknown24Types.isNotEmpty() && chapterLens.isEmpty()) {
                val hex = unknown24Types.joinToString("/") { "0x%04x".format(it) }
throw IllegalArgumentException("该 UMD 为加密变体（未知块类型 $hex），暂不支持正文解密")
            }
            throw IllegalArgumentException("UMD 未解析到正文内容")
        }
        return ParsedBook(title, "UMD", chapters)
    }

    /** UTF-16 双端序自适应解码：取中文/可读字符占比高的端序 */
    private fun bestUnicode(b: ByteArray): String {
        if (b.size < 2) return ""
        var leScore = 0
        var beScore = 0
        val le = runCatching { String(b, Charsets.UTF_16LE) }.getOrDefault("")
        val be = runCatching { String(b, Charsets.UTF_16BE) }.getOrDefault("")
        for (ch in le) {
            val c = ch.code
            if (c in 0x4E00..0x9FFF || c in 0x0020..0x007E || c in 0x3000..0x303F || c in 0xFF00..0xFFEF) leScore++
        }
        for (ch in be) {
            val c = ch.code
            if (c in 0x4E00..0x9FFF || c in 0x0020..0x007E || c in 0x3000..0x303F || c in 0xFF00..0xFFEF) beScore++
        }
        return if (beScore > leScore) be else le
    }

    /** zlib 解压（标准 zlib 流） */
    private fun inflateRaw(zdata: ByteArray): ByteArray {
        val inflater = java.util.zip.Inflater()
        inflater.setInput(zdata)
        val output = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else output.write(buf, 0, n)
        }
        inflater.end()
        return output.toByteArray()
    }

    private fun bestUnicodeLegacy(b: ByteArray): String? = runCatching {
        if (b.size >= 2) {
            val len = le16(b, 0)
            if (len in 1..64 && b.size >= 2 + len * 2) {
                return String(b, 2, len * 2, Charsets.UTF_16LE).trim()
            }
        }
        String(b, Charsets.UTF_16LE).trim('\u0000', ' ').takeIf { it.isNotBlank() }
    }.getOrNull()

    private fun parseUmdHeaderTitle(data: ByteArray): String? = runCatching {
        if (data.size >= 2) {
            val len = le16(data, 0)
            if (len in 1..64 && data.size >= 2 + len * 2) {
                return String(data, 2, len * 2, Charsets.UTF_16LE).trim()
            }
        }
        String(data, Charsets.UTF_16LE).trim('\u0000', ' ').takeIf { it.isNotBlank() }
    }.getOrNull()

    /** 0x83：章节偏移数组（兼容带/不带数量头两种变体） */
    private fun parseUmdOffsets(data: ByteArray): List<Long> {
        var start = 0
        if (data.size >= 4) {
            val count = le32(data, 0)
            if (count > 0 && 4 + count * 4 <= data.size) start = 4
        }
        val offsets = mutableListOf<Long>()
        var i = start
        while (i + 4 <= data.size) {
            offsets.add(le32(data, i))
            i += 4
        }
        return offsets
    }

    /** 0x86：[数量 4B][N×4B 文件绝对偏移]，每偏移处 [长度 2B][标题 UTF-16LE] */
    private fun parseUmdTitles(bookBytes: ByteArray, data: ByteArray): List<String> {
        if (data.size < 8) return emptyList()
        val count = le32(data, 0).toInt()
        if (count <= 0 || 4 + count * 4 > data.size) return emptyList()
        val titles = mutableListOf<String>()
        for (i in 0 until count) {
            val off = le32(data, 4 + i * 4).toInt()
            if (off < 0 || off + 2 > bookBytes.size) continue
            val len = le16(bookBytes, off)
            if (len <= 0 || off + 2 + len * 2 > bookBytes.size) continue
            titles.add(String(bookBytes, off + 2, len * 2, Charsets.UTF_16LE))
        }
        return titles
    }

    /** 0x84 正文块：首字节为校验字节，其余为 Zlib 压缩的 UTF-16LE 文本 */
    private fun inflateUmdBlock(data: ByteArray): ByteArray? = runCatching {
        if (data.size <= 1) return null
        val inflater = Inflater()
        inflater.setInput(data, 1, data.size - 1)
        val output = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                output.write(buf, 0, n)
            }
        }
        inflater.end()
        output.toByteArray()
    }.getOrNull()

    // ============================================================
    // JAR（J2ME 电子书）：索引文件 + 分章文本条目
    // ============================================================

    /**
     * DOCX：zip 解包 word/document.xml，按文档体顺序结构化提取。
     * - 段落：文本 + tab/br；标题（pStyle Heading/标题 N、outlineLvl）记录层级
     * - 列表（numPr）→「• 」前缀；表格（w:tbl）→按行「A ｜ B ｜ C」渲染，保住行列关系
     * - 章节切分：优先用 Heading1/2，无标题样式时回落标题正则
     * （旧纯文本提取把表格单元格拍平成散段，速查类文档排版全毁、短行误判章节标题）
     */
    fun parseDocx(file: File): ParsedBook {
        val zip = net.lingala.zip4j.ZipFile(file)
        val header = zip.getFileHeader("word/document.xml")
            ?: throw IllegalArgumentException("无效 DOCX：缺少 word/document.xml")
        val blocks = runCatching {
            zip.getInputStream(header).use { ins -> extractDocxBlocks(ins) }
        }.getOrNull().also { zip.close() } ?: throw IllegalArgumentException("DOCX 解析失败")
        if (blocks.isEmpty() || blocks.all { it.text.isBlank() }) {
            throw IllegalArgumentException("DOCX 未解析到文本内容")
        }
        return assembleDocxChapters(file.nameWithoutExtension, blocks)
    }

    /** DOCX 内容块类型 */
    private const val DOCX_PARA = 0
    private const val DOCX_LIST = 1
    private const val DOCX_H1 = 2
    private const val DOCX_H2 = 3
    private const val DOCX_H3 = 4
    private const val DOCX_TABLE = 5

    private class DocxBlock(val text: String, val kind: Int)

    /**
     * 结构化提取 document.xml：单遍 XmlPullParser，维护表格嵌套深度。
     * 表格内段落文本汇入单元格，行内单元格以「｜」连接，每行一个块。
     */
    private fun extractDocxBlocks(input: java.io.InputStream): List<DocxBlock> {
        val parser = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(java.io.InputStreamReader(input, Charsets.UTF_8))

        val blocks = mutableListOf<DocxBlock>()
        val cur = StringBuilder()          // 顶层段落文本
        var curStyle = ""
        var curOutline = -1
        var curList = false

        var tableDepth = 0
        val rowBuf = StringBuilder()       // 当前行已完成的单元格
        val cellAcc = StringBuilder()      // 当前单元格已完成段落（空格分隔）
        val cellBuf = StringBuilder()      // 当前单元格正在累积的段落文本
        var inText = false

        fun sink(): StringBuilder = if (tableDepth > 0) cellBuf else cur

        fun attrVal(name: String): String? {
            // 属性可能是 w:val 或 val（取决于解析器命名空间处理）
            val v = parser.getAttributeValue(null, "w:$name")
            return v ?: parser.getAttributeValue(null, name)
        }

        fun headingLevel(): Int {
            val m = Regex("(?i)(?:heading|标题)\\s*([1-9])").find(curStyle)
            if (m != null) return m.groupValues[1].toInt()
            if (curStyle.equals("Title", true) || curStyle == "标题") return 1
            if (curOutline in 0..8) return curOutline + 1
            return 0
        }

        fun flushParagraph() {
            val s = cur.toString().trim()
            val level = headingLevel()
            val isList = curList
            cur.setLength(0)
            curStyle = ""
            curOutline = -1
            curList = false
            if (s.isEmpty()) return
            val kind = when {
                level == 1 -> DOCX_H1
                level == 2 -> DOCX_H2
                level >= 3 -> DOCX_H3
                isList -> DOCX_LIST
                else -> DOCX_PARA
            }
            blocks.add(DocxBlock(s, kind))
        }

        fun flushRow() {
            val r = rowBuf.toString().trimEnd('｜', ' ')
            rowBuf.setLength(0)
            // 表格行编码为 {{tbl:单元格1\t单元格2\t...}}，阅读器渲染成真正的表格
            // （原先拍平成 "A ｜ B ｜ C" 纯文本，多列内容断行后完全看不出行列关系）
            if (r.isNotBlank()) blocks.add(DocxBlock("{{tbl:$r}}", DOCX_TABLE))
        }

        var ev = parser.eventType
        while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (ev) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name.substringAfterLast(':')) {
                    "tbl" -> {
                        if (tableDepth == 0) flushParagraph()
                        tableDepth++
                    }
                    "tr" -> if (tableDepth > 0) rowBuf.setLength(0)
                    "tc" -> if (tableDepth > 0) {
                        cellAcc.setLength(0)
                        cellBuf.setLength(0)
                    }
                    "p" -> if (tableDepth == 0) flushParagraph()
                    "pStyle" -> curStyle = attrVal("val") ?: ""
                    "outlineLvl" -> curOutline = attrVal("val")?.toIntOrNull() ?: -1
                    "numPr" -> curList = true
                    "t" -> inText = true
                    "tab" -> sink().append('\t')
                    "br" -> sink().append('\n')
                }
                org.xmlpull.v1.XmlPullParser.TEXT -> if (inText) sink().append(parser.text)
                org.xmlpull.v1.XmlPullParser.END_TAG -> when (parser.name.substringAfterLast(':')) {
                    "t" -> inText = false
                    "p" -> if (tableDepth > 0) {
                        // 表格内段落：完成段落文本汇入单元格累积器，段间空格分隔
                        val s = cellBuf.toString().trim()
                        cellBuf.setLength(0)
                        if (s.isNotEmpty()) {
                            if (cellAcc.isNotEmpty()) cellAcc.append(' ')
                            cellAcc.append(s)
                        }
                    } else {
                        flushParagraph()
                    }
                    "tc" -> if (tableDepth > 0) {
                        // 兜底:标签不成对/无结束段时,把在途文本也收进累积器
                        val tail = cellBuf.toString().trim()
                        if (tail.isNotEmpty()) {
                            if (cellAcc.isNotEmpty()) cellAcc.append(' ')
                            cellAcc.append(tail)
                            cellBuf.setLength(0)
                        }
                        // Tab 分隔单元格；单元格内部换行压成空格（避免破坏行编码）
                        rowBuf.append(cellAcc.toString().replace(Regex("[\\r\\n]+"), " ")).append('\t')
                        cellAcc.setLength(0)
                    }
                    "tr" -> if (tableDepth > 0) flushRow()
                    "tbl" -> {
                        tableDepth--
                        if (tableDepth == 0) blocks.add(DocxBlock("", DOCX_TABLE)) // 表后空行分隔
                    }
                }
            }
            ev = parser.next()
        }
        flushParagraph()
        return blocks
    }

    /** 块序列 → 章节：有 Heading1/2 时按标题切分并加层级前缀，否则整本单章/回落正则 */
    private fun assembleDocxChapters(title: String, blocks: List<DocxBlock>): ParsedBook {
        val hasH1 = blocks.any { it.kind == DOCX_H1 }
        val hasH2 = blocks.any { it.kind == DOCX_H2 }
        if (!hasH1 && !hasH2) {
            val hasTable = blocks.any { it.kind == DOCX_TABLE && it.text.isNotBlank() }
            if (hasTable) {
                // 含表格:整本单章输出,避免标题正则把表格行拆成"章节"
                val sb = StringBuilder()
                for (b in blocks) {
                    if (b.text.isBlank()) continue
                    if (b.kind == DOCX_TABLE) sb.append(b.text).append('\n')
                    else sb.append(b.text).append("\n\n")
                }
                return ParsedBook(title, "DOCX", listOf(BookChapter(title, sb.toString().trim())))
            }
            val text = blocks.filter { it.text.isNotBlank() }
                .joinToString("\n\n") { it.text }
            val chapters = splitIntoChapters(text)
            return ParsedBook(
                title, "DOCX",
                if (chapters.isNotEmpty()) chapters else listOf(BookChapter(title, text))
            )
        }
        val splitKind = if (hasH1) DOCX_H1 else DOCX_H2
        val chapters = mutableListOf<BookChapter>()
        var curTitle: String? = null
        val body = StringBuilder()
        fun pushChapter() {
            if (curTitle != null) {
                chapters.add(BookChapter(curTitle!!, body.toString().trim()))
                body.setLength(0)
            }
        }
        for (b in blocks) {
            when (b.kind) {
                DOCX_H1, DOCX_H2 -> if (b.kind == splitKind) {
                    pushChapter()
                    curTitle = b.text
                } else {
                    body.append("■ ").append(b.text).append("\n\n")
                }
                DOCX_H3 -> body.append("▪ ").append(b.text).append("\n\n")
                DOCX_LIST -> body.append("• ").append(b.text).append("\n\n")
                // 表格行必须紧邻成行(阅读器按连续 {{tbl:}} 合并成一张表),不加空行
                DOCX_TABLE -> if (b.text.isNotBlank()) body.append(b.text).append('\n')
                else -> body.append(b.text).append("\n\n")
            }
        }
        pushChapter()
        if (body.isNotBlank()) {
            if (chapters.isEmpty()) chapters.add(BookChapter(title, body.toString().trim()))
            else chapters.add(BookChapter(title + "（续）", body.toString().trim()))
        }
        val cleaned = chapters.filter { it.content.isNotBlank() || chapters.size == 1 }
        return ParsedBook(title, "DOCX", cleaned.ifEmpty { listOf(BookChapter(title, "（空文档）")) })
    }

    /**
     * PPTX：zip 解包 ppt/slides/slideN.xml（按编号排序），每张幻灯片一章（a:t 文本）。
     */
    fun parsePptx(file: File): ParsedBook {
        val zip = net.lingala.zip4j.ZipFile(file)
        val slideRe = Regex("ppt/slides/slide\\d+\\.xml")
        val slides = zip.fileHeaders
            .map { it.fileName }
            .filter { slideRe.matches(it) }
            .sortedBy { it.substringAfterLast("slide").substringBefore('.').toIntOrNull() ?: 0 }
        if (slides.isEmpty()) throw IllegalArgumentException("无效 PPTX：缺少幻灯片内容")
        val chapters = mutableListOf<BookChapter>()
        for (name in slides) {
            val num = name.substringAfterLast("slide").substringBefore('.').toIntOrNull() ?: 0
            val header = zip.getFileHeader(name) ?: continue
            val body = runCatching {
                zip.getInputStream(header).use { ins -> extractOfficeXmlText(ins, paragraphTag = "p", textTag = "t") }
            }.getOrNull() ?: ""
            if (body.isNotBlank()) chapters.add(BookChapter("第 $num 页", body))
        }
        zip.close()
        if (chapters.isEmpty()) throw IllegalArgumentException("PPTX 未解析到文本内容")
        return ParsedBook(file.nameWithoutExtension, "PPTX", chapters)
    }

    /**
     * Office Open XML 通用文本提取：收集 <textTag> 文本，按 <paraTag> 分段。
     * 兼容命名空间前缀（w:t / a:t 等用 localName 匹配）。
     */
    private fun extractOfficeXmlText(input: java.io.InputStream, paragraphTag: String, textTag: String): String {
        val parser = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(java.io.InputStreamReader(input, Charsets.UTF_8))
        val paras = mutableListOf<StringBuilder>()
        var cur = StringBuilder()
        var inText = false
        var ev = parser.eventType
        while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            when (ev) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> when (parser.name.substringAfterLast(':')) {
                    paragraphTag -> cur = StringBuilder()
                    textTag -> inText = true
                    "tab" -> cur.append('\t')
                    "br" -> cur.append('\n')
                }
                org.xmlpull.v1.XmlPullParser.TEXT -> if (inText) cur.append(parser.text)
                org.xmlpull.v1.XmlPullParser.END_TAG -> when (parser.name.substringAfterLast(':')) {
                    textTag -> inText = false
                    paragraphTag -> {
                        val s = cur.toString().trim()
                        if (s.isNotEmpty()) paras.add(cur)
                    }
                }
            }
            ev = parser.next()
        }
        return paras.joinToString("\n\n") { it.toString().trim() }
    }

    fun parseJarBook(file: File): ParsedBook {
        val zip = ZipFile(file)
        val entries = zip.fileHeaders.filter { !it.isDirectory }.map { it.fileName }
        val chapters = mutableListOf<BookChapter>()

        // 1) 探测索引文件：catalog / index.txt / index / *.dat（小体积）
        val indexName = entries.firstOrNull { e ->
            val n = e.substringAfterLast('/').lowercase()
            n == "catalog" || n == "catalog.txt" || n == "index.txt" || n == "index"
        } ?: entries.filter {
            it.substringAfterLast('.').lowercase() == "dat" && !it.startsWith("META-INF")
        }.minByOrNull { entrySize(zip, it) ?: Long.MAX_VALUE }

        val contentFiles = entries.filter { e ->
            !e.startsWith("META-INF") &&
                e.substringAfterLast('.').lowercase() in setOf("txt", "dat")
        }

        if (indexName != null) {
            readZipEntry(zip, indexName, 512 * 1024)?.let { raw ->
                val text = String(raw, detectCharset(raw).charset)
                for (line in text.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val parts = trimmed.split("|", "|", "\\|")
                    val title = parts.getOrNull(0)?.trim().orEmpty()
                    val path = parts.getOrNull(1)?.trim().orEmpty()
                    if (title.isEmpty()) continue
                    val entryPath = when {
                        path.isEmpty() -> null
                        path.all { it.isDigit() } -> contentFiles.firstOrNull { f ->
                            f.substringAfterLast('/').substringBeforeLast('.') == path
                        }
                        else -> contentFiles.firstOrNull { f ->
                            f.equals(path, true) || f.endsWith("/$path", true)
                        }
                    } ?: continue
                    readZipEntry(zip, entryPath)?.let { bytes ->
                        chapters.add(
                            BookChapter(title, String(bytes, detectCharset(bytes).charset).trim())
                        )
                    }
                }
            }
        }

        // 2) 无索引 / 索引解析失败：按数字命名的 txt 条目顺序成章
        if (chapters.isEmpty()) {
            entries.filter { e ->
                !e.startsWith("META-INF") && e.substringAfterLast('.').lowercase() == "txt"
            }.sortedWith(
                compareBy<String> { nameOf(it).toIntOrNull() ?: Int.MAX_VALUE }.thenBy { nameOf(it) }
            ).forEach { entry ->
                readZipEntry(zip, entry)?.let { bytes ->
                    chapters.add(
                        BookChapter(
                            nameOf(entry),
                            String(bytes, detectCharset(bytes).charset).trim()
                        )
                    )
                }
            }
        }

        if (chapters.isEmpty()) throw IllegalArgumentException("JAR 中未找到可读取的章节文本")
        // 加密电子书检测：正文二进制比例高（MIDlet 内嵌加密章节）
        val allText = chapters.joinToString("") { it.content }
        val printable = allText.count { ch -> ch.code in 0x20..0x7E || ch.code in 0x4E00..0x9FFF || ch.code in 0x3000..0x303F || ch.code in 0xFF00..0xFFEF || ch == 10.toChar() }
        if (allText.isNotEmpty() && printable.toFloat() / allText.length < 0.5f) {
            throw IllegalArgumentException("该 JAR 为加密电子书（MIDlet 内嵌加密章节），暂不支持")
        }
return ParsedBook(file.nameWithoutExtension, "JAR", chapters)
    }

    private fun nameOf(entry: String): String = entry.substringAfterLast('/').substringBeforeLast('.')

    private fun entrySize(zip: ZipFile, entry: String): Long? = runCatching {
        zip.getFileHeader(entry)?.uncompressedSize ?: -1L
    }.getOrNull()?.takeIf { it >= 0 }

    // ============================================================
    // MOBI / AZW3（PalmDOC + MOBI 头解析）
    // ============================================================

    /**
     * 解析未加密 MOBI / AZW3：
     * - PDB 记录偏移表 → record0（PalmDOC 头 + MOBI 头：压缩方式/编码/extraFlags）
     * - 正文记录：无压缩(1) 或 PalmDOC LZ77(2) 解压（HUFF/CDIC 17480 不支持）
     * - 去除每条记录尾部 extra entries，UTF-16LE/UTF-8/cp1252 编码还原
     * - 正文按章节标题正则切分；AZW3/KF8 为尽力拼接（碎片表未完整重组）
     */
    /**
     * MOBI / AZW3 解析（PalmDB 大端结构）：
     * - MOBI6（ver<8）：正文记录 Palmdoc LZ77/无压缩 → 纯文本按章节正则切分
     * - KF8/AZW3（ver==8）：FDST → SKEL/FRAG INDX 重组原始 XHTML 文件（参考 KindleUnpack k8proc）
     * - 组合文件（MOBI6+KF8）：EXTH 121 定位 KF8 半区，优先按 KF8 解析
     * - 不支持：HUFF/CDIC 压缩（17480）、DRM 加密
     */
    fun parseMobi(file: File): ParsedBook {
        val bytes = file.readBytes()
        if (bytes.size < 132) throw IllegalArgumentException("文件过小，不是有效的 MOBI/AZW3")

        val creator = String(bytes, 60, 4, Charsets.US_ASCII)
        if (creator != "MOBI" && creator != "BOOK") {
            throw IllegalArgumentException("不是有效的 MOBI/AZW3 文件（PDB creator=$creator）")
        }

        val recordCount = be16(bytes, 76)
        if (recordCount < 2) throw IllegalArgumentException("MOBI 记录表异常")
        val offsets = IntArray(recordCount + 1)
        for (i in 0 until recordCount) offsets[i] = be32(bytes, 78 + i * 8)
        offsets[recordCount] = bytes.size

        val rec0 = bytes.copyOfRange(offsets[0], offsets[1])
        val compression = be16(rec0, 0)
        val textRecordCount = be16(rec0, 8)
        val cryptoType = be16(rec0, 12)
        if (compression == 17480) {
            throw IllegalArgumentException("暂不支持 HUFF/CDIC 压缩的 MOBI/AZW3，请转换为 EPUB 后重试")
        }
        if (cryptoType != 0) {
            throw IllegalArgumentException("该 MOBI/AZW3 带 DRM 加密，暂不支持")
        }

        var mobiVersion = 0
        var encoding: Charset = Charset.forName("windows-1252")
        var extraFlags = 0
        if (rec0.size >= 24 && rec0[16] == 'M'.code.toByte() && rec0[17] == 'O'.code.toByte() &&
            rec0[18] == 'B'.code.toByte() && rec0[19] == 'I'.code.toByte()
        ) {
            mobiVersion = be32(rec0, 24)
            val encCode = be32(rec0, 28)
            encoding = when (encCode) {
                65001 -> Charsets.UTF_8
                1252 -> Charset.forName("windows-1252")
                else -> runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)
            }
            if (rec0.size >= 244) extraFlags = be16(rec0, 0xF2) // extra data flags（mobi 头长度 ≥ 0xE4）
        }

        // 组合文件：EXTH 121（KF8 边界）→ 存在 KF8 半区则优先按 KF8 解析
        val k8Boundary = readExth121(rec0)
        if (mobiVersion >= 8) {
            return parseKf8(file.nameWithoutExtension, bytes, offsets, 0, encoding, compression, extraFlags, textRecordCount)
        }
        if (k8Boundary != null && k8Boundary in 1 until recordCount) {
            val k8rec0 = bytes.copyOfRange(offsets[k8Boundary], offsets[k8Boundary + 1])
            if (k8rec0.size > 32 && k8rec0[16] == 'M'.code.toByte() && k8rec0[17] == 'O'.code.toByte() &&
                k8rec0[18] == 'M'.code.toByte() && k8rec0[19] == 'I'.code.toByte() && be32(k8rec0, 24) == 8
            ) {
                return runCatching {
                    parseKf8(file.nameWithoutExtension, bytes, offsets, k8Boundary, Charsets.UTF_8, compression, extraFlags, textRecordCount)
                }.getOrElse { parseMobi6(file, bytes, offsets, encoding, compression, extraFlags, textRecordCount) }
            }
        }
        android.util.Log.d("CalmMobi", "ver=$mobiVersion enc=$encoding extraFlags=$extraFlags comp=$compression textRecs=$textRecordCount rec0sz=${rec0.size}")
        val raw = runCatching { decompressMobiText(bytes, offsets, compression, extraFlags, textRecordCount) }
            .onFailure { android.util.Log.e("CalmMobi", "decompress failed", it) }
            .getOrThrow()
        android.util.Log.d("CalmMobi", "raw=${raw.size} head=" + String(raw, 0, 60, encoding))
        return parseMobi6(file, bytes, offsets, encoding, compression, extraFlags, textRecordCount)
    }

    /** EXTH 记录表解析：返回 (type → data)。EXTH 位于 MOBI 头之后（长度按 4 字节对齐）。 */
    private fun readExthRecords(rec0: ByteArray): Map<Int, ByteArray> {
        val out = mutableMapOf<Int, ByteArray>()
        if (rec0.size < 0x84) return out
        val exthFlags = be32(rec0, 0x80)
        if (exthFlags and 0x40 == 0) return out
        val mobiHeaderLen = be32(rec0, 20)
        val exthOff = 16 + mobiHeaderLen
        if (exthOff + 12 > rec0.size) return out
        if (String(rec0, exthOff, 4, Charsets.US_ASCII) != "EXTH") return out
        var pos = exthOff + 12
        val end = exthOff + (((be32(rec0, exthOff + 4) + 3) shr 2) shl 2)
        while (pos + 8 <= end && pos + 8 <= rec0.size) {
            val type = be32(rec0, pos)
            val size = be32(rec0, pos + 4)
            if (size < 8 || pos + size > end) break
            out[type] = rec0.copyOfRange(pos + 8, pos + size)
            pos += size
        }
        return out
    }

    /** EXTH 121：KF8 边界（组合文件中 KF8 部分的起始记录号） */
    private fun readExth121(rec0: ByteArray): Int? {
        val rec = readExthRecords(rec0)[121] ?: return null
        if (rec.size < 4) return null
        return be32(rec, 0)
    }

    /** MOBI6 路径：解压正文 → 去标签 → 章节正则切分 */
    private fun parseMobi6(
        file: File, bytes: ByteArray, offsets: IntArray,
        encoding: Charset, compression: Int, extraFlags: Int, textRecordCount: Int
    ): ParsedBook {
        val rawHtml = String(decompressMobiText(bytes, offsets, compression, extraFlags, textRecordCount), encoding)
        val content = rawHtml
            .replace(Regex("<[^>]+>"), "\n")
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
        if (content.isBlank()) throw IllegalArgumentException("MOBI 未解析到正文")
        val chapters = splitIntoChapters(content)
        return ParsedBook(file.nameWithoutExtension, "MOBI", chapters)
    }

    /** 解压全部正文记录（去记录尾 extra entries + Palmdoc LZ77/无压缩） */
    private fun decompressMobiText(
        bytes: ByteArray, offsets: IntArray, compression: Int, extraFlags: Int, textRecordCount: Int
    ): ByteArray {
        val buffer = ByteArray(textLengthEstimate(bytes, offsets, textRecordCount, compression) + 4096)
        var outPos = 0
        for (i in 1..textRecordCount) {
            if (i + 1 > offsets.size - 1) break
            var data = bytes.copyOfRange(offsets[i], offsets[i + 1])
            data = removeTrailingDataEntries(data, extraFlags)
            when (compression) {
                2 -> outPos = palmDocDecompress(data, buffer, outPos)
                else -> { // 1 = 无压缩
                    System.arraycopy(data, 0, buffer, outPos, data.size)
                    outPos += data.size
                }
            }
        }
        return buffer.copyOf(outPos)
    }

    /**
     * KF8/AZW3（mobiVersion==8）路径：rawML 按 FDST 分流 → SKEL/FRAG 索引重组原始 XHTML 文件。
     * 每个 skeleton ≈ 原始 EPUB 的一个内容文件（天然章节单元）。
     */
    private fun parseKf8(
        bookTitle: String, bytes: ByteArray, offsets: IntArray, startIdx: Int,
        encoding: Charset, compression: Int, extraFlags: Int, textRecordCount: Int
    ): ParsedBook {
        val rec0 = bytes.copyOfRange(offsets[startIdx], offsets[startIdx + 1])
        val headerLen = be32(rec0, 20)
        if (headerLen + 16 < 0x108) throw IllegalArgumentException("KF8 头过短，无法解析索引")
        val ncxIdx = be32(rec0, 0xF4)
        val fragIdx = be32(rec0, 0xF8)
        val skelIdx = be32(rec0, 0xFC)
        val guideIdx = be32(rec0, 0x104)
        var fdst = be32(rec0, 0xC0)
        val fdstCnt = be32(rec0, 0xC4)
        if (fdstCnt <= 1) fdst = -1
        if (skelIdx == -1 || fragIdx == -1) throw IllegalArgumentException("KF8 缺少 SKEL/FRAG 索引，无法重组正文")

        val rawML = decompressMobiText(bytes, offsets, compression, extraFlags, textRecordCount)

        // FDST：分流表（flow0 = 正文，其余为 css/svg 等）
        val fdstTbl = mutableListOf<Int>()
        if (fdst != -1) {
            val sec = bytes.copyOfRange(offsets[startIdx + fdst], offsets[startIdx + fdst + 1])
            if (sec.size >= 12 && String(sec, 0, 4, Charsets.US_ASCII) == "FDST") {
                val num = be32(sec, 8)
                for (k in 0 until num) {
                    if (12 + k * 8 + 4 > sec.size) break
                    fdstTbl.add(be32(sec, 12 + k * 8))
                }
            }
        }
        fdstTbl.add(0, 0)
        fdstTbl.add(rawML.size)
        val flows = mutableListOf<ByteArray>()
        for (k in 0 until fdstTbl.size - 1) {
            val s = fdstTbl[k].coerceIn(0, rawML.size)
            val e = fdstTbl[k + 1].coerceIn(0, rawML.size)
            if (e > s) flows.add(rawML.copyOfRange(s, e))
        }
        val text = if (flows.isNotEmpty()) flows[0] else rawML

        val skelOut = parseIndx(bytes, offsets, startIdx + skelIdx)
        val fragOut = parseIndx(bytes, offsets, startIdx + fragIdx)
        if (skelOut.first.isEmpty() || fragOut.first.isEmpty()) {
            throw IllegalArgumentException("KF8 SKEL/FRAG 索引为空，无法重组正文")
        }

        // skel 表：[fragcnt, skelpos, skellen]；frag 表：[insertpos, ctocOff, startpos, length]
        data class Skel(val fragcnt: Int, val skelpos: Int, val skellen: Int)
        data class Frag(val insertpos: Int, val startpos: Int, val length: Int)
        val skelTbl = skelOut.first.map { Skel(it.tags(1), it.tags(6), it.tags2(6)) }
        val fragTbl = fragOut.first.map { Frag(it.tags(2), it.tags(6), it.tags2(6)) }
        val ctoc = fragOut.second

        // 重组：skeleton 骨架 + fragment 片段按 insertpos 插回
        val parts = mutableListOf<String>()
        var fragPtr = 0
        var basePtr = 0
        for (skel in skelTbl) {
            basePtr = skel.skelpos + skel.skellen
            if (basePtr > text.size || skel.skelpos < 0) break
            var skeleton = text.copyOfRange(skel.skelpos, basePtr)
            for (i in 0 until skel.fragcnt) {
                if (fragPtr >= fragTbl.size) break
                val frag = fragTbl[fragPtr]
                val ins = frag.insertpos - skel.skelpos
                val end = (basePtr + frag.length).coerceAtMost(text.size)
                if (ins < 0 || ins > skeleton.size || basePtr >= end) { fragPtr++; continue }
                val slice = text.copyOfRange(basePtr, end)
                val head = skeleton.copyOfRange(0, ins.coerceAtMost(skeleton.size))
                val tail = skeleton.copyOfRange(ins.coerceAtMost(skeleton.size), skeleton.size)
                skeleton = head + slice + tail
                basePtr += frag.length
                fragPtr++
            }
            parts.add(String(skeleton, encoding))
        }
        val html = parts.joinToString("")
        val content = html
            .replace(Regex("<(script|style)[^>]*>[\\s\\S]*?</(script|style)>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<[^>]+>"), "\n")
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
        if (content.isBlank()) throw IllegalArgumentException("KF8 未解析到正文")

        // 章节 = skeleton 文件；标题取第一个标题标签，退化为 第N章
        val chapters = mutableListOf<BookChapter>()
        val headingRe = Regex("<h[1-6][^>]*>([\\s\\S]*?)</h[1-6]>", RegexOption.IGNORE_CASE)
        for ((idx, part) in parts.withIndex()) {
            val body = part
                .replace(Regex("<(script|style)[^>]*>[\\s\\S]*?</(script|style)>", RegexOption.IGNORE_CASE), "")
                .replace(Regex("<[^>]+>"), "\n")
                .replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
                .trim()
            if (body.isEmpty()) continue
            val m = headingRe.find(part)
            val heading = m?.groupValues?.get(1)
                ?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }
            val t = heading ?: "第${chapters.size + 1}章"
            chapters.add(BookChapter(t, body))
        }
        if (chapters.isEmpty()) chapters.add(BookChapter(bookTitle, content))
        val name = readExthRecords(rec0)[503]?.toString(Charsets.UTF_8)?.trim().takeIf { !it.isNullOrBlank() } ?: bookTitle
        return ParsedBook(name, "AZW3", chapters)
    }

    /** INDX 索引解析：返回 [(条目名, tagMap)] 与 CTOC 文本表（参考 KindleUnpack mobi_index） */
    private fun parseIndx(
        bytes: ByteArray, offsets: IntArray, idxSec: Int
    ): Pair<List<MobiIndxEntry>, Map<Int, String>> {
        if (idxSec < 0 || idxSec + 1 > offsets.size - 1) throw IllegalArgumentException("INDX 索引号越界")
        val data = bytes.copyOfRange(offsets[idxSec], offsets[idxSec + 1])
        if (data.size < 56 || String(data, 0, 4, Charsets.US_ASCII) != "INDX") {
            throw IllegalArgumentException("INDX 头不符")
        }
        val headerLen = be32(data, 4)
        val indexCount = be32(data, 24)
        val idxtPos = be32(data, 20)
        val nCtoc = be32(data, 52)

        // CTOC 文本块：主 INDX 之后 nctoc 个记录（每块 0x10000 偏移空间）
        val ctocText = mutableMapOf<Int, String>()
        if (nCtoc > 0) {
            for (blk in 0 until nCtoc) {
                val secNo = idxSec + indexCount + 1 + blk
                if (secNo + 1 > offsets.size - 1) break
                val cd = bytes.copyOfRange(offsets[secNo], offsets[secNo + 1])
                var off = 0
                while (off < cd.size && cd[off].toInt() != 0) {
                    val (consumed, ilen) = readVariableWidthValue(cd, off)
                    off += consumed
                    if (off + ilen > cd.size) break
                    ctocText[blk * 0x10000 + off] = String(cd, off, ilen, Charsets.UTF_8)
                    off += ilen
                }
            }
        }

        // TAGX 表
        var controlByteCount = 0
        val tagTable = mutableListOf<List<Int>>()
        if (data.size >= headerLen + 12 && String(data, headerLen, 4, Charsets.US_ASCII) == "TAGX") {
            val firstEntryOffset = be32(data, headerLen + 4)
            controlByteCount = be32(data, headerLen + 8)
            var i = headerLen + 12
            while (i + 4 <= headerLen + firstEntryOffset && i + 4 <= data.size) {
                tagTable.add(listOf(
                    data[i].toInt() and 0xFF, data[i + 1].toInt() and 0xFF,
                    data[i + 2].toInt() and 0xFF, data[i + 3].toInt() and 0xFF
                ))
                i += 4
            }
        }

        val entries = mutableListOf<MobiIndxEntry>()
        for (r in 1..indexCount) {
            val secNo = idxSec + r
            if (secNo + 1 > offsets.size - 1) break
            val ed = bytes.copyOfRange(offsets[secNo], offsets[secNo + 1])
            if (ed.size < 28 || String(ed, 0, 4, Charsets.US_ASCII) != "INDX") continue
            val eIdxtPos = be32(ed, 20)
            val eCount = be32(ed, 24)
            val idxPositions = mutableListOf<Int>()
            for (j in 0 until eCount) {
                if (eIdxtPos + 4 + j * 2 + 2 <= ed.size) idxPositions.add(be16(ed, eIdxtPos + 4 + j * 2))
            }
            idxPositions.add(eIdxtPos)
            for (j in 0 until eCount) {
                val startPos = idxPositions[j]
                val endPos = idxPositions[j + 1]
                if (startPos >= ed.size || endPos > ed.size || startPos >= endPos) continue
                val textLen = ed[startPos].toInt() and 0xFF
                if (startPos + 1 + textLen > ed.size) continue
                val text = ed.copyOfRange(startPos + 1, startPos + 1 + textLen)
                val tags = readTagMap(controlByteCount, tagTable, ed, startPos + 1 + textLen, endPos)
                entries.add(MobiIndxEntry(text, tags))
            }
        }
        return Pair(entries, ctocText)
    }

    /** 变宽整数值（7 位分组，高位续传） */
    private fun readVariableWidthValue(data: ByteArray, offset: Int): Pair<Int, Int> {
        var value = 0
        var consumed = 0
        while (offset + consumed < data.size) {
            val v = data[offset + consumed].toInt() and 0xFF
            consumed++
            value = (value shl 7) or (v and 0x7F)
            if (v and 0x80 != 0) break
        }
        return Pair(consumed, value)
    }

    /** TAGX tagMap：control bytes + 变宽值序列（参考 KindleUnpack getTagMap） */
    private fun readTagMap(
        controlByteCount: Int, tagTable: List<List<Int>>, data: ByteArray, startPos: Int, endPos: Int
    ): Map<Int, List<Long>> {
        val pending = mutableListOf<Quadruple<Int, Int?, Int?, Int>>()
        var controlByteIndex = 0
        var dataStart = startPos + controlByteCount
        for ((tag, valuesPerEntry, mask0, endFlag) in tagTable) {
            if (endFlag == 1) { controlByteIndex++; continue }
            if (startPos + controlByteIndex >= data.size) break
            val cbyte = data[startPos + controlByteIndex].toInt() and 0xFF
            var mask = mask0
            var value = cbyte and mask
            if (value != 0) {
                if (value == mask) {
                    if (java.lang.Integer.bitCount(mask) > 1) {
                        val (consumed, v) = readVariableWidthValue(data, dataStart)
                        dataStart += consumed
                        pending.add(Quadruple(tag, null as Int?, v, valuesPerEntry))
                    } else {
                        pending.add(Quadruple(tag, 1 as Int?, null as Int?, valuesPerEntry))
                    }
                } else {
                    while (mask and 1 == 0) { mask = mask shr 1; value = value shr 1 }
                    pending.add(Quadruple(tag, value, null as Int?, valuesPerEntry))
                }
            }
        }
        val out = mutableMapOf<Int, List<Long>>()
        for ((tag, valueCount, valueBytes, valuesPerEntry) in pending) {
            val values = mutableListOf<Long>()
            if (valueCount != null) {
                repeat(valueCount) {
                    repeat(valuesPerEntry) {
                        if (dataStart < data.size) {
                            val (consumed, v) = readVariableWidthValue(data, dataStart)
                            dataStart += consumed
                            values.add(v.toLong())
                        }
                    }
                }
            } else if (valueBytes != null) {
                var totalConsumed = 0
                while (totalConsumed < valueBytes && dataStart < data.size) {
                    val (consumed, v) = readVariableWidthValue(data, dataStart)
                    dataStart += consumed
                    totalConsumed += consumed
                    values.add(v.toLong())
                }
            }
            out[tag] = values
        }
        return out
    }

    private fun be16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun be32(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 24) or ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or (b[off + 3].toInt() and 0xFF)

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private class MobiIndxEntry(val text: ByteArray, val tags: Map<Int, List<Long>>) {
        fun tags(idx: Int): Int = tags[idx]?.getOrNull(0)?.toInt() ?: 0
        fun tags2(idx: Int): Int = tags[idx]?.getOrNull(1)?.toInt() ?: 0
    }

    /** 去除记录尾 extra entries（依据 extraFlags 位标记） */
    private fun removeTrailingDataEntries(data: ByteArray, flags: Int): ByteArray {
        if (flags == 0) return data
        var end = data.size
        for (bit in 15 downTo 1) {
            if ((flags and (1 shl bit)) != 0 && end > 0) {
                end -= trailingEntrySize(data, end)
            }
        }
        if ((flags and 1) != 0 && end > 0) {
            end -= (data[end - 1].toInt() and 0x3) + 1
        }
        return if (end < 0) data else data.copyOf(end.coerceAtMost(data.size))
    }

    private fun textLengthEstimate(bytes: ByteArray, offsets: IntArray, textRecordCount: Int, compression: Int): Int {
        var size = 0
        for (i in 1..textRecordCount) {
            if (i + 1 > offsets.size - 1) break
            size += (offsets[i + 1] - offsets[i]).toInt() * (if (compression == 2) 8 else 1) + 4096
        }
        return size.coerceAtLeast(4096)
    }

    /** 去除记录尾部 extra entries（依据 extraFlags 位标记） */
    private fun removeTrailingEntries(data: ByteArray, flags: Int): ByteArray {
        if (flags == 0) return data
        var end = data.size
        for (bit in 15 downTo 1) {
            if ((flags and (1 shl bit)) != 0 && end > 0) {
                end -= trailingEntrySize(data, end)
            }
        }
        if ((flags and 1) != 0 && end > 0) {
            end -= (data[end - 1].toInt() and 0x3) + 1
        }
        return if (end < 0) data else data.copyOf(end.coerceAtMost(data.size))
    }

    private fun trailingEntrySize(data: ByteArray, size: Int): Int {
        if (size <= 0) return 0
        var pos = size - 1
        var v = data[pos].toInt() and 0xFF
        if ((v and 0x80) != 0) {
            while (pos > 0 && (data[pos].toInt() and 0x80) != 0) pos--
        }
        return size - pos
    }

    /** PalmDOC LZ77 解压到缓冲，返回新的写位置 */
    private fun palmDocDecompress(data: ByteArray, buffer: ByteArray, start: Int): Int {
        var outPos = start
        var i = 0
        while (i < data.size && outPos < buffer.size) {
            val b = data[i].toInt() and 0xFF
            when {
                b == 0 -> { i++ }
                b <= 8 -> {
                    val n = b.coerceAtMost(data.size - i - 1)
                    System.arraycopy(data, i + 1, buffer, outPos, n)
                    outPos += n; i += 1 + b
                }
                b <= 0x7F -> { buffer[outPos] = b.toByte(); outPos++; i++ }
                b >= 0xC0 -> {
                    buffer[outPos] = ' '.code.toByte(); outPos++
                    buffer[outPos] = (b and 0x7F).toByte(); outPos++
                    i++
                }
                else -> {
                    if (i + 1 >= data.size) break
                    val pair = (b shl 8) or (data[i + 1].toInt() and 0xFF)
                    i += 2
                    val distance = (pair shr 3) and 0x7FF
                    val length = (pair and 0x7) + 3
                    if (distance > outPos) break
                    repeat(length) {
                        if (outPos >= buffer.size) return outPos
                        buffer[outPos] = buffer[outPos - distance]
                        outPos++
                    }
                }
            }
        }
        return outPos
    }

    /** 纯文本按章节标题正则切分（MOBI 等无结构化目录格式复用 TXT 规则） */
    private fun splitIntoChapters(text: String): List<BookChapter> {
        val chapters = mutableListOf<BookChapter>()
        var title: String? = null
        val body = StringBuilder()
        for (line in text.lines()) {
            val trimmed = line.trim()
            if (isChapterTitle(trimmed)) {
                if (title != null) {
                    chapters.add(BookChapter(title, body.toString().trim()))
                    body.clear()
                } else if (body.isNotBlank()) {
                    chapters.add(BookChapter("前言", body.toString().trim()))
                    body.clear()
                }
                title = trimmed
            } else if (trimmed.isNotEmpty()) {
                body.append(trimmed).append("\n\n")
            }
        }
        if (title != null) {
            chapters.add(BookChapter(title, body.toString().trim()))
        }
        if (chapters.isEmpty() || (chapters.size == 1 && chapters[0].title == text.take(12))) {
            return listOf(BookChapter("全文", text))
        }
        return chapters
    }

    // ============================================================
    // 通用工具：编码探测 / ZIP 读取 / HTML 提取 / LE 整数
    // ============================================================

    /** 编码探测：BOM → UTF-16BE 启发 → UTF-8 严格校验 → GB18030（兼容 GBK） */
    internal fun detectCharset(bytes: ByteArray): DetectedCharset {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return DetectedCharset(Charsets.UTF_8, 3)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return DetectedCharset(Charsets.UTF_16LE, 2)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return DetectedCharset(Charsets.UTF_16BE, 2)
        }
        // 无 BOM 的 UTF-16BE 启发：偶数长度且奇数位大量 0x00
        if (bytes.size >= 16 && bytes.size % 2 == 0) {
            val pairs = bytes.size.coerceAtMost(4096) / 2
            var zeroOdd = 0
            var zeroEven = 0
            for (i in 0 until pairs) {
                if (bytes[i * 2 + 1] == 0.toByte()) zeroOdd++
                if (bytes[i * 2] == 0.toByte()) zeroEven++
            }
            if (zeroOdd > pairs * 0.3 && zeroEven < pairs * 0.05) {
                return DetectedCharset(Charsets.UTF_16BE, 0)
            }
        }
        // UTF-8 严格解码校验
        val sample = bytes.size.coerceAtMost(64 * 1024)
        val strictUtf8 = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 0, sample))
            true
        }.getOrDefault(false)
        return if (strictUtf8) {
            DetectedCharset(Charsets.UTF_8, 0)
        } else {
            DetectedCharset(charsetOrNull("GB18030") ?: charsetOrNull("GBK") ?: Charsets.UTF_8, 0)
        }
    }

    private fun charsetOrNull(name: String): Charset? = runCatching { Charset.forName(name) }.getOrNull()

    private fun readHeadBytes(file: File, count: Int): ByteArray {
        FileInputStream(file).use { input ->
            val buf = ByteArray(count)
            var off = 0
            while (off < count) {
                val n = input.read(buf, off, count - off)
                if (n <= 0) break
                off += n
            }
            return buf.copyOf(off)
        }
    }

    /** 读取 ZIP 条目（大小写不敏感回退），限制读取量防超大条目 */
    private fun readZipEntry(zip: ZipFile, path: String, limitBytes: Int = 8 * 1024 * 1024): ByteArray? = runCatching {
        val header = zip.getFileHeader(path)
            ?: zip.fileHeaders.firstOrNull { it.fileName.equals(path, ignoreCase = true) }
            ?: return null
        zip.getInputStream(header).use { input ->
            val buf = ByteArray(limitBytes)
            var off = 0
            while (off < limitBytes) {
                val n = input.read(buf, off, limitBytes - off)
                if (n <= 0) break
                off += n
            }
            buf.copyOf(off)
        }
    }.getOrNull()

    private fun resolveZipPath(base: String, href: String): String {
        val decoded = runCatching { URLDecoder.decode(href, "UTF-8") }.getOrDefault(href)
        val trimmed = decoded.trimStart('/', '.')
        return if (base.isEmpty()) trimmed else "$base/$trimmed"
    }

    /** 从 XML 标签字符串提取属性值 */
    private fun attr(tag: String, name: String): String? =
        Regex("$name\\s*=\\s*\"([^\"]*)\"").find(tag)?.groupValues?.get(1)
            ?: Regex("$name\\s*=\\s*'([^']*)'").find(tag)?.groupValues?.get(1)

    /** XHTML/HTML → (标题, 纯正文) */
    private fun extractHtml(bytes: ByteArray): Pair<String, String> {
        var raw = String(bytes, detectCharset(bytes).charset).trimStart('\uFEFF')
        val title = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(raw)?.groupValues?.get(1)?.trim().orEmpty()

        val body = raw
            .replace(Regex("<head[\\s\\S]*?</head>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<style[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("</(p|div|h[1-6]|li|blockquote|tr)>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), "")
        val text = unescapeHtml(body)
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
        raw = text
        return title to raw
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: ""
        }

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, off: Int): Long =
        (b[off].toLong() and 0xFF) or
            ((b[off + 1].toLong() and 0xFF) shl 8) or
            ((b[off + 2].toLong() and 0xFF) shl 16) or
            ((b[off + 3].toLong() and 0xFF) shl 24)
}
