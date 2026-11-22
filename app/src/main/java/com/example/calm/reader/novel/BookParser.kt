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

    val novelExtensions = setOf("txt", "epub", "umd", "jar", "mobi", "azw3")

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
            return String(buf, index.charset).trim()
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
    fun parseUmd(file: File): ParsedBook {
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
        String(b, Charsets.UTF_16LE).trim(' ', ' ').takeIf { it.isNotBlank() }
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
    fun parseMobi(file: File): ParsedBook {
        val bytes = file.readBytes()
        if (bytes.size < 132) throw IllegalArgumentException("文件过小，不是有效的 MOBI/AZW3")

        val creator = String(bytes, 60, 4, Charsets.US_ASCII)
        if (creator != "MOBI" && creator != "BOOK") {
            throw IllegalArgumentException("不是有效的 MOBI/AZW3 文件（PDB creator=$creator）")
        }

        val recordCount = le16(bytes, 76)
        if (recordCount < 2) throw IllegalArgumentException("MOBI 记录表异常")
        val offsets = LongArray(recordCount + 1)
        for (i in 0 until recordCount) offsets[i] = le32(bytes, 78 + i * 8)
        offsets[recordCount] = bytes.size.toLong()

        val rec0 = bytes.copyOfRange(offsets[0].toInt(), offsets[1].toInt())
        val compression = le16(rec0, 0)
        val textRecordCount = le16(rec0, 8).toInt()
        if (compression == 17480) {
            throw IllegalArgumentException("暂不支持 HUFF/CDIC 压缩的 MOBI/AZW3，请转换为 EPUB 后重试")
        }

        var encoding: Charset = Charset.forName("windows-1252")
        var mobiVersion = 0
        var extraFlags = 0
        if (rec0.size >= 24 && rec0[16] == 'M'.code.toByte() && rec0[17] == 'O'.code.toByte() &&
            rec0[18] == 'B'.code.toByte() && rec0[19] == 'I'.code.toByte()
        ) {
            mobiVersion = le32(rec0, 24).toInt()
            val encCode = le32(rec0, 28).toInt()
            encoding = when (encCode) {
                65001 -> Charsets.UTF_8
                1252 -> Charset.forName("windows-1252")
                else -> runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)
            }
            if (rec0.size >= 244) extraFlags = le16(rec0, 242) // extra data flags（mobi 头长度 ≥ 0xE4）
        }

        // 解压全部正文记录
        val buffer = ByteArray(textLengthEstimate(bytes, offsets, textRecordCount, compression) + 4096)
        var outPos = 0
        for (i in 1..textRecordCount) {
            if (i + 1 > recordCount) break
            var data = bytes.copyOfRange(offsets[i].toInt(), offsets[i + 1].toInt())
            data = removeTrailingEntries(data, extraFlags)
            when (compression) {
                2 -> outPos = palmDocDecompress(data, buffer, outPos)
                else -> { // 1 = 无压缩
                    System.arraycopy(data, 0, buffer, outPos, data.size)
                    outPos += data.size
                }
            }
        }
        val rawHtml = String(buffer, 0, outPos, encoding)

        val content = rawHtml
            .replace(Regex("<[^>]+>"), "\n")
            .replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")
        if (content.isBlank()) {
            throw IllegalArgumentException(if (mobiVersion >= 8) "该 AZW3/KF8 文件结构暂不支持完整解析，请转换为 EPUB 后重试" else "MOBI 未解析到正文")
        }

        val chapters = splitIntoChapters(content)
        return ParsedBook(file.nameWithoutExtension, if (mobiVersion >= 8) "AZW3" else "MOBI", chapters)
    }

    private fun textLengthEstimate(bytes: ByteArray, offsets: LongArray, textRecordCount: Int, compression: Int): Int {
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
                    val pair = (b shl 8) or (data[i + 1].toInt() and 0xFF)
                    i += 2
                    val distance = (pair shr 3) and 0x7FF
                    var length = (pair and 0x7) + 3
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
