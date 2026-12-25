package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * 旧版 Word 97-2003（.doc）文本提取器：
 * 读取 WordDocument 流的 FIB，依据 1Table/0Table 中的 CLX 分片表（PlcPcd）拼出正文，
 * 支持压缩（CP1252 单字节）与未压缩（UTF-16LE）分片、域结果保留、表格单元格转制表符。
 * 不还原字体、字号、段落样式与内嵌图片/对象（可切 HEX 查看原始数据）。
 */
object DocParser {

    private const val MAX_TEXT_CHARS = 12_000_000

    private data class Piece(val cpStart: Int, val cpEnd: Int, val byteOffset: Int, val compressed: Boolean)

    fun parse(file: File): StructuredDoc {
        val bytes = file.readBytes()
        val cfb = CfbReader(bytes)
        val wd = cfb.readStream("WordDocument")
            ?: throw DocumentParseException("不是有效的 Word 97-2003 文档：缺少 WordDocument 流")
        if (wd.size < 0x1AA) throw DocumentParseException("Word 文档头不完整")
        val wIdent = wd.u16le(0)
        if (wIdent != 0xA5EC && wIdent != 0xA5DC) throw DocumentParseException("Word 文档标识异常（0x%04X）".format(wIdent))
        val flags = wd.u16le(0x0A)
        if ((flags and 0x0100) != 0) {
            throw DocumentParseException("该 Word 文档已加密（fEncrypted），无法解析正文；可在 HEX 模式查看原始数据")
        }
        val use1Table = (flags and 0x0200) != 0
        val tableBytes = cfb.readStream(if (use1Table) "1Table" else "0Table")
            ?: cfb.readStream(if (use1Table) "0Table" else "1Table")
            ?: throw DocumentParseException("Word 文档缺少表流（0Table/1Table）")
        val ccpText = wd.u32le(0x4C).toInt()
        if (ccpText <= 0) throw DocumentParseException("Word 文档不包含正文文本")
        val fcClx = wd.u32le(0x1A2).toInt()
        val lcbClx = wd.u32le(0x1A6).toInt()
        if (lcbClx <= 0 || fcClx < 0 || fcClx.toLong() + lcbClx > tableBytes.size) {
            throw DocumentParseException("Word 文档缺少有效的文本分片表（CLX）")
        }
        val pieces = parsePieces(tableBytes, fcClx, lcbClx)
        if (pieces.isEmpty()) throw DocumentParseException("Word 文档没有可读的文本分片")

        val raw = StringBuilder()
        val limit = minOf(ccpText, MAX_TEXT_CHARS)
        for (p in pieces) {
            if (p.cpStart >= limit) break
            val startCp = p.cpStart.coerceAtLeast(0)
            val endCp = minOf(p.cpEnd, limit)
            val chars = endCp - startCp
            if (chars <= 0) continue
            // 片段内裁剪（一般片段完整落在正文 CP 范围内）
            val pieceChars = (p.cpEnd - p.cpStart).coerceAtLeast(0)
            val skipChars = startCp - p.cpStart
            val takeChars = minOf(chars, pieceChars - skipChars)
            if (takeChars <= 0) continue
            if (p.compressed) {
                val off = p.byteOffset + skipChars
                if (off < 0 || off >= wd.size) continue
                val len = minOf(takeChars, wd.size - off)
                raw.append(String(wd, off, len, CP1252))
            } else {
                val off = p.byteOffset + skipChars * 2
                if (off < 0 || off + 1 >= wd.size) continue
                val len = minOf(takeChars * 2, wd.size - off)
                raw.append(String(wd, off, len, StandardCharsets.UTF_16LE))
            }
        }
        if (raw.isEmpty()) throw DocumentParseException("Word 文档正文为空")
        val text = cleanWordText(raw.toString())
        val blocks = ArrayList<DocBlock>()
        for (line in text.split('\n')) {
            val t = line.trim()
            if (t.isNotEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span(t))))
            if (blocks.size >= 80_000) break
        }
        if (blocks.isEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span("（文档没有可显示的文本）"))))
        return StructuredDoc(FileKind.DOC, blocks = blocks, notice = "旧版 Word 重排文本（样式、图片与版面未还原）")
    }

    private fun parsePieces(table: ByteArray, fcClx: Int, lcbClx: Int): List<Piece> {
        var pos = fcClx
        val end = minOf(fcClx + lcbClx, table.size)
        val pieces = ArrayList<Piece>()
        while (pos < end) {
            when (table[pos].toInt() and 0xFF) {
                0x01 -> {
                    // Prc：2 字节长度 + 数据
                    if (pos + 3 > end) break
                    val cb = table.u16le(pos + 1)
                    pos += 3 + cb
                }
                0x02 -> {
                    // Pcdt：4 字节长度 + PlcPcd
                    if (pos + 5 > end) break
                    val lcb = table.u32le(pos + 1).toInt()
                    val plc = pos + 5
                    if (lcb < 16 || plc + lcb > table.size) break
                    val n = (lcb - 4) / 12
                    if (n <= 0) break
                    val cps = IntArray(n + 1)
                    for (i in 0..n) cps[i] = table.u32le(plc + i * 4).toInt()
                    val pcdBase = plc + 4 * (n + 1)
                    for (i in 0 until n) {
                        val fcRaw = table.u32le(pcdBase + i * 8 + 2)
                        val compressed = (fcRaw and 0x40000000L) != 0L
                        val fcVal = (fcRaw and 0x3FFFFFFFL).toInt()
                        val offset = if (compressed) fcVal / 2 else fcVal
                        val cpStart = cps[i]
                        val cpEnd = cps[i + 1]
                        if (cpEnd > cpStart && cpStart >= 0) {
                            pieces.add(Piece(cpStart, cpEnd, offset, compressed))
                        }
                    }
                    return pieces
                }
                else -> break
            }
        }
        return pieces
    }

    /** 清理 Word 正文控制字符：域指令丢弃保留域结果、\r 与分页/换行符转换行、单元格标记 \u0007 转制表符。 */
    private fun cleanWordText(s: String): String {
        val out = StringBuilder(s.length)
        val fieldStack = ArrayDeque<Boolean>() // true = 正在读取域指令，false = 域结果部分
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when (c.code) {
                0x13 -> { fieldStack.addLast(true); i++; continue }
                0x14 -> { if (fieldStack.isNotEmpty()) fieldStack[fieldStack.size - 1] = false; i++; continue }
                0x15 -> { if (fieldStack.isNotEmpty()) fieldStack.removeLast(); i++; continue }
            }
            if (fieldStack.any { it }) { i++; continue }
            when (c) {
                '\r', '\u000C' -> out.append('\n')
                '\u000B' -> out.append('\n')
                '\u0007' -> {
                    if (out.isNotEmpty() && out[out.length - 1] == '\t') out.setCharAt(out.length - 1, '\n')
                    else out.append('\t')
                }
                '\t' -> out.append('\t')
                '\u001E' -> out.append('-')
                '\u001F' -> {}
                '\u00A0' -> out.append(' ')
                else -> {
                    when (c.code) {
                        0x01, 0x02, 0x05, 0x08 -> {}
                        else -> if (c.code >= 0x20) out.append(c)
                    }
                }
            }
            i++
        }
        return out.toString()
    }

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
}