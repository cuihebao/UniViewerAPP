package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Kindle / Mobipocket（.mobi / .azw / .azw3 / .prc / .pdb / .kindle）解析器：
 * - 解析 PalmDB 记录表、PalmDOC 头、MOBI 头与 EXTH 元数据；
 * - 支持无压缩（1）与 PalmDOC LZ77（2）文本记录；HUFF/CDIC（17480）压缩与 DRM 加密会给出明确错误；
 * - 混合 MOBI6 + KF8 的 AZW3 优先读取完整的 MOBI6 正文，仅 KF8 文件则直接读取 KF8 文本记录；
 * - 原始 HTML/XHTML 经 HtmlToBlocks 转为标题、段落、列表与引用，不做原版式还原（Kindle 重排阅读）。
 */
object MobiParser {

    private const val MAX_HTML_BYTES = 48 * 1024 * 1024
    private const val MAX_RECORD_BYTES = 24 * 1024 * 1024

    private data class SectionResult(
        val blocks: List<DocBlock>,
        val title: String?,
        val author: String?,
        val publisher: String?,
        val textRecords: Int,
        val kf8: Boolean
    )

    private data class ExthMeta(
        val authors: MutableList<String> = ArrayList(),
        val updatedTitle: String? = null,
        val publisher: String? = null,
        val description: String? = null,
        val subject: String? = null
    )

    fun parse(file: File): StructuredDoc {
        RandomAccessFile(file, "r").use { raf ->
            val palm = PalmDb(raf)
            if (palm.recordCount < 1) throw DocumentParseException("Kindle 文件为空：没有 PalmDB 记录")
            val rec0 = palm.record(0)
            if (palm.typeCreator != "BOOKMOBI" && palm.typeCreator != "TEXtREAd") {
                throw DocumentParseException("不是有效的 Kindle / MOBI 文件（PalmDB 类型为 \"${palm.typeCreator.trim()}\"，预期 BOOKMOBI 或 TEXtREAd）")
            }
            val hasMobi = rec0.size >= 0x50 && ascii(rec0, 16, 4) == "MOBI"
            if (!hasMobi) {
                // 纯 PalmDOC 文本；记录 0 头部偏移 0x0C 为加密类型
                val encryption = rec0.u16(0x0C)
                if (encryption != 0) {
                    throw DocumentParseException("这本 Kindle / PalmDOC 电子书带有 DRM 加密（加密类型 $encryption），无法解析正文；可在 HEX 模式查看原始数据")
                }
                val text = readPalmDocText(palm, 0, rec0)
                val blocks = DocBuilder.textToBlocks(cleanPalmDocText(text))
                if (blocks.isEmpty()) throw DocumentParseException("PalmDOC 文件中没有可显示的文本")
                return StructuredDoc(
                    FileKind.MOBI,
                    title = palm.name.takeIf { it.isNotBlank() },
                    blocks = blocks,
                    notice = "PalmDOC 纯文本，按 CP1252 解码"
                )
            }

            val version0 = rec0.u32(0x24).toInt()
            // 查找组合文件中的 BOUNDARY 记录（8 字节 "BOUNDARY"，随后是 KF8 头记录）
            var boundary = -1
            if (version0 < 8) {
                for (i in 1 until minOf(palm.recordCount, 4000)) {
                    val r = palm.record(i, maxBytes = 64)
                    if (r.size == 8 && ascii(r, 0, 8) == "BOUNDARY") { boundary = i; break }
                }
            }
            val starts = ArrayList<Int>()
            if (version0 >= 8) {
                starts.add(0)
                if (boundary >= 0 && boundary + 1 < palm.recordCount) starts.add(boundary + 1)
            } else {
                if (boundary >= 0 && boundary + 1 < palm.recordCount) starts.add(boundary + 1)
                starts.add(0)
            }

            var firstError: String? = null
            for (start in starts) {
                try {
                    val section = parseMobiSection(palm, start, kf8 = start != 0 || version0 >= 8)
                    if (section != null && section.blocks.isNotEmpty()) {
                        var notice: String? = null
                        if (section.kf8) notice = "KF8 重排文本（图片与精确版式未还原）"
                        else if (version0 < 8 && boundary >= 0) notice = "已从组合电子书的 MOBI6 部分提取正文（图片与精确版式未还原）"
                        else notice = "重排文本（图片与精确版式未还原）"
                        return StructuredDoc(
                            format = if (palm.typeCreator == "BOOKMOBI" && (version0 >= 8 || boundary >= 0)) FileKind.AZW3 else FileKind.MOBI,
                            title = section.title ?: palm.name.takeIf { it.isNotBlank() },
                            author = section.author,
                            blocks = section.blocks,
                            notice = notice
                        )
                    }
                } catch (e: DocumentParseException) {
                    if (firstError == null) firstError = e.message
                    // DRM / HUFF 等情况在另一个 section 上也无法解决，但组合文件里可能只有其中一部分能读，继续尝试
                } catch (e: Exception) {
                    if (firstError == null) firstError = e.message ?: "Kindle 解析失败"
                }
            }
            throw DocumentParseException(firstError ?: "未能从该 Kindle 文件中提取出可读正文（可能是仅含图片的连环画或使用了不支持的压缩方式）")
        }
    }

    // ------------------------------------------------------------------ MOBI section

    private fun parseMobiSection(palm: PalmDb, start: Int, kf8: Boolean): SectionResult? {
        val header = palm.record(start)
        if (header.size < 0x84 || ascii(header, 16, 4) != "MOBI") return null
        val compression = header.u16(0)
        val textLength = header.u32(4)
        val textRecords = header.u16(8)
        val encryption = header.u16(0x0C)
        if (encryption != 0) {
            throw DocumentParseException("这本 Kindle 电子书带有 DRM 加密（加密类型 $encryption），无法解析正文；可在 HEX 模式查看原始数据")
        }
        if (compression == 17480) {
            throw DocumentParseException("该 Kindle 文件使用 HUFF/CDIC 压缩（17480），当前版本仅支持无压缩与 PalmDOC 压缩")
        }
        if (compression != 1 && compression != 2) {
            throw DocumentParseException("不支持的 Kindle 压缩类型：$compression")
        }
        if (textRecords <= 0) return null

        val codePage = header.u32(0x1C).toInt()
        val charset: Charset = when (codePage) {
            65001 -> StandardCharsets.UTF_8
            1252 -> charsetOr("windows-1252")
            1251 -> charsetOr("windows-1251")
            1250 -> charsetOr("windows-1250")
            else -> StandardCharsets.UTF_8
        }

        // 标题：0x54 偏移 + 0x58 长度（相对记录 0 开头）
        var title: String? = null
        val titleOff = header.u32(0x54)
        val titleLen = header.u32(0x58)
        if (titleOff >= 0 && titleLen in 1..1024 && titleOff + titleLen <= header.size.toLong()) {
            title = String(header, titleOff.toInt(), titleLen.toInt(), charset).trim().trim('\u0000').ifBlank { null }
        }

        // EXTH 元数据：位于 16 + MOBI 头长度处
        val headerLen = header.u32(0x14)
        val exthFlags = header.u32(0x80)
        var exth = ExthMeta()
        if ((exthFlags and 0x40L) != 0L) {
            val exthOff = 16L + headerLen
            if (exthOff >= 0 && exthOff + 12 <= header.size) {
                exth = parseExth(header, exthOff.toInt(), charset)
            }
        }
        val finalTitle = exth.updatedTitle ?: title

        // 拼接并解压文本记录
        val out = ByteArrayOutputStream(minOf(textLength, 2 * 1024 * 1024L).toInt().coerceAtLeast(4096))
        var written = 0L
        for (i in 0 until textRecords) {
            if (written >= textLength || written >= MAX_HTML_BYTES) break
            val idx = start + 1 + i
            if (idx >= palm.recordCount) break
            val raw = palm.record(idx, MAX_RECORD_BYTES)
            if (raw.isEmpty()) continue
            val chunk = if (compression == 2) decompressPalmDoc(raw, maxOutput = (MAX_HTML_BYTES - written).toInt().coerceAtLeast(0)) else raw
            if (chunk.isEmpty()) continue
            val need = minOf((textLength - written).coerceAtLeast(0L), chunk.size.toLong()).toInt()
            out.write(chunk, 0, need)
            written += need
        }
        if (written <= 0L) return null
        val rawText = String(out.toByteArray(), charset)
        return buildSection(rawText, finalTitle, exth, textRecords, kf8)
    }

    private fun buildSection(
        rawText: String,
        title: String?,
        exth: ExthMeta,
        textRecords: Int,
        kf8: Boolean
    ): SectionResult? {
        val blocks = HtmlToBlocks.parse(rawText)
        if (blocks.isNotEmpty()) {
            return SectionResult(blocks, title, exth.authors.joinToString(" / ").ifBlank { null }, exth.publisher, textRecords, kf8)
        }
        // 有些 MOBI 的正文并非 HTML，而是带 \r 换行的纯文本
        val cleaned = rawText
            .replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace('\u0000', ' ')
            .replace('\r', '\n')
        val plain = HtmlToBlocks.decodeEntities(cleaned)
        val fallback = DocBuilder.textToBlocks(plain)
        return if (fallback.isEmpty()) null else SectionResult(fallback, title, exth.authors.joinToString(" / ").ifBlank { null }, exth.publisher, textRecords, kf8)
    }

    private fun parseExth(header: ByteArray, offset: Int, charset: Charset): ExthMeta {
        var authors: MutableList<String> = ArrayList()
        var updatedTitle: String? = null
        var publisher: String? = null
        var description: String? = null
        var subject: String? = null
        if (offset + 12 > header.size || ascii(header, offset, 4) != "EXTH") return ExthMeta()
        val count = header.u32(offset + 8).toInt().coerceIn(0, 500)
        var pos = offset + 12
        fun decode(start: Int, len: Int): String =
            String(header, start, len, charset).trim().trim('\u0000').replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ").trim()
        for (i in 0 until count) {
            if (pos + 8 > header.size) break
            val type = header.u32(pos).toInt()
            val len = header.u32(pos + 4).toInt()
            if (len < 8 || pos + len > header.size) break
            val dataStart = pos + 8
            val dataLen = len - 8
            when (type) {
                100 -> decode(dataStart, dataLen).takeIf { it.isNotEmpty() }?.let { authors.add(it) }
                101 -> if (publisher == null) publisher = decode(dataStart, dataLen).takeIf { it.isNotEmpty() }
                103 -> if (description == null) description = decode(dataStart, dataLen).takeIf { it.isNotEmpty() }
                105 -> if (subject == null) subject = decode(dataStart, dataLen).takeIf { it.isNotEmpty() }
                503 -> if (updatedTitle == null) updatedTitle = decode(dataStart, dataLen).takeIf { it.isNotEmpty() }
            }
            pos += len
        }
        return ExthMeta(authors, updatedTitle, publisher, description, subject)
    }

    // ------------------------------------------------------------------ PalmDoc

    private fun readPalmDocText(palm: PalmDb, start: Int, header: ByteArray): String {
        if (header.size < 16) throw DocumentParseException("PalmDOC 头不完整")
        val compression = header.u16(0)
        val textLength = header.u32(4)
        val textRecords = header.u16(8)
        val out = ByteArrayOutputStream()
        var written = 0L
        for (i in 0 until textRecords) {
            if (written >= textLength) break
            val idx = start + 1 + i
            if (idx >= palm.recordCount) break
            val raw = palm.record(idx, MAX_RECORD_BYTES)
            val chunk = when (compression) {
                1 -> raw
                2 -> decompressPalmDoc(raw, (MAX_HTML_BYTES - written).toInt().coerceAtLeast(0))
                else -> throw DocumentParseException("不支持的 PalmDOC 压缩类型：$compression")
            }
            val need = minOf((textLength - written).coerceAtLeast(0L), chunk.size.toLong()).toInt()
            out.write(chunk, 0, need)
            written += need
        }
        return String(out.toByteArray(), charsetOr("windows-1252"))
    }

    private fun cleanPalmDocText(text: String): String =
        text.replace('\u0000', ' ').replace(Regex("[\\u0001-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), " ")

    /** PalmDOC LZ77 解压：1..8 复制字面量、0x80..0xBF 双字节回溯、0xC0..0xFF 输出空格+字符。 */
    fun decompressPalmDoc(input: ByteArray, maxOutput: Int = MAX_HTML_BYTES): ByteArray {
        var arr = ByteArray(maxOf(1024, minOf(maxOutput, input.size * 2)))
        var size = 0
        fun ensure(extra: Int) {
            val need = size + extra
            if (need > arr.size) {
                val grown = maxOf(need, arr.size * 2)
                arr = arr.copyOf(minOf(grown, maxOf(maxOutput, need)))
            }
        }
        var i = 0
        val n = input.size
        while (i < n && size < maxOutput) {
            val c = input[i++].toInt() and 0xFF
            when {
                c in 1..8 -> {
                    val take = minOf(c, n - i, maxOutput - size)
                    if (take <= 0) break
                    ensure(take)
                    System.arraycopy(input, i, arr, size, take)
                    size += take
                    i += take
                }
                c < 0x80 -> {
                    ensure(1); arr[size++] = c.toByte()
                }
                c >= 0xC0 -> {
                    if (size + 2 > maxOutput) break
                    ensure(2); arr[size++] = ' '.code.toByte(); arr[size++] = (c xor 0x80).toByte()
                }
                else -> {
                    if (i >= n) break
                    val c2 = input[i++].toInt() and 0xFF
                    val pair = (c shl 8) or c2
                    val m = (pair shr 3) and 0x07FF
                    val count = (pair and 7) + 3
                    if (m <= 0 || m > size) continue
                    val allowed = minOf(count, maxOutput - size)
                    if (allowed <= 0) break
                    if (m > count) {
                        // 从历史窗口复制 count 字节；与 Python 切片 o[-m:n-m] 语义一致（n 字节）
                        val from = size - m
                        ensure(count)
                        for (k in 0 until count) {
                            arr[size + k] = arr[from + k]
                        }
                        size += count
                    } else {
                        val b = arr[size - m]
                        ensure(count)
                        for (k in 0 until allowed) arr[size + k] = b
                        size += allowed
                    }
                }
            }
        }
        return arr.copyOf(size)
    }

    private fun charsetOr(name: String): Charset = runCatching { Charset.forName(name) }.getOrDefault(StandardCharsets.ISO_8859_1)

    // ------------------------------------------------------------------ helpers

    private class PalmDb(private val raf: RandomAccessFile) : Closeable {
        val fileLength: Long = raf.length()
        val header: ByteArray = ByteArray(78)
        val name: String
        val typeCreator: String
        val recordCount: Int
        val offsets: LongArray

        init {
            if (fileLength < 78) throw DocumentParseException("文件过短，不是有效的 PalmDB / Kindle 文件")
            raf.seek(0)
            raf.readFully(header)
            name = String(header, 0, 32, StandardCharsets.ISO_8859_1).trim().trim('\u0000')
            typeCreator = String(header, 60, 8, StandardCharsets.ISO_8859_1)
            recordCount = header.u16(76)
            offsets = LongArray(recordCount + 1)
            val info = ByteArray(8)
            for (i in 0 until recordCount) {
                raf.seek(78L + i * 8L)
                raf.readFully(info)
                val off = info.u32(0)
                offsets[i] = off.coerceIn(78L, fileLength)
            }
            offsets[recordCount] = fileLength
            // 修正可能的非单调偏移，保证 record(i) 安全
            for (i in 1..recordCount) {
                if (offsets[i] < offsets[i - 1]) offsets[i] = offsets[i - 1]
            }
        }

        fun record(index: Int, maxBytes: Int = MAX_RECORD_BYTES): ByteArray {
            if (index < 0 || index >= recordCount) return ByteArray(0)
            val start = offsets[index]
            val end = offsets[index + 1]
            val len = (end - start).coerceIn(0L, maxBytes.toLong()).toInt()
            if (len <= 0) return ByteArray(0)
            val buf = ByteArray(len)
            raf.seek(start)
            var off = 0
            while (off < len) {
                val r = raf.read(buf, off, len - off)
                if (r < 0) break
                off += r
            }
            return if (off == len) buf else buf.copyOf(off)
        }

        override fun close() = raf.close()
    }

    private fun ByteArray.u16(off: Int): Int {
        if (off < 0 || off + 2 > size) return 0
        return ((this[off].toInt() and 0xFF) shl 8) or (this[off + 1].toInt() and 0xFF)
    }

    private fun ByteArray.u32(off: Int): Long {
        if (off < 0 || off + 4 > size) return 0L
        return ((this[off].toLong() and 0xFF) shl 24) or
            ((this[off + 1].toLong() and 0xFF) shl 16) or
            ((this[off + 2].toLong() and 0xFF) shl 8) or
            (this[off + 3].toLong() and 0xFF)
    }

    private fun ascii(data: ByteArray, off: Int, len: Int): String {
        if (off < 0 || off + len > data.size) return ""
        return String(data, off, len, StandardCharsets.ISO_8859_1)
    }
}