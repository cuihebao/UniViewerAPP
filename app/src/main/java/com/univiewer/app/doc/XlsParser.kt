package com.univiewer.app.doc

import com.univiewer.app.model.FileKind
import com.univiewer.app.model.SheetData
import com.univiewer.app.model.StructuredDoc
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * 旧版 Excel 97-2003（.xls，BIFF8；兼容 BIFF5/7 常见记录）解析器：
 * - 解析 BOUNDSHEET / SST（含 CONTINUE 跨记录字符串）/ XF+FORMAT 日期判断；
 * - 单元格支持 LABELSST、LABEL、RSTRING、NUMBER、RK、MULRK、FORMULA（缓存值/字符串/布尔/错误）、BOOLERR；
 * - 每个工作表最多 2000 行 × 80 列、最多 24 个工作表，超出会标记截断；
 * - 不读取图表、图片、批注与宏。
 */
object XlsParser {
    private const val MAX_SHEETS = 24
    private const val MAX_ROWS = 2000
    private const val MAX_COLS = 80
    private const val MAX_CELL_CHARS = 32_000

    private data class Rec(val id: Int, val data: ByteArray)
    private data class BoundSheet(val name: String, val bofOffset: Int)
    private data class ParsedSheet(val rows: List<List<String>>, val colCount: Int, val truncated: Boolean)

    fun parse(file: File): StructuredDoc {
        val cfb = CfbReader(file.readBytes())
        var biff8 = true
        var stream = cfb.readStream("Workbook")
        if (stream == null) {
            stream = cfb.readStream("Book")
            if (stream != null) biff8 = false
        }
        if (stream == null) throw DocumentParseException("不是有效的 Excel 97-2003 工作簿：缺少 Workbook / Book 流")
        if (stream.size < 8) throw DocumentParseException("Excel 工作簿流为空")

        val bounds = ArrayList<BoundSheet>()
        val sst = ArrayList<String>()
        val xfNumFmts = ArrayList<Int>()
        val customFormats = HashMap<Int, String>()
        var biff5Charset: Charset = CP1252
        var sstChunks: ArrayList<ByteArray>? = null
        val cursor = RecordCursor(stream, 0)
        var globalEnded = false
        while (!globalEnded) {
            val rec = cursor.next() ?: break
            if (sstChunks != null) {
                if (rec.id == 0x003C) { sstChunks.add(rec.data); continue }
                sst.addAll(parseSst(sstChunks))
                sstChunks = null
            }
            when (rec.id) {
                0x00FC -> { sstChunks = ArrayList(); sstChunks.add(rec.data) }
                0x0085 -> parseBoundSheet(rec.data, biff8, biff5Charset)?.let { bounds.add(it) }
                0x0042 -> if (rec.data.size >= 2) biff5Charset = charsetForCodePage(rec.data.u16le(0))
                0x00E0 -> if (rec.data.size >= 4) xfNumFmts.add(rec.data.u16le(2))
                0x041E -> if (rec.data.size >= 4) {
                    val id = rec.data.u16le(0)
                    customFormats[id] = readBiffString(rec.data, 2, biff8, biff5Charset)
                }
                0x000A -> globalEnded = true
            }
        }
        if (sstChunks != null) sst.addAll(parseSst(sstChunks))
        if (bounds.isEmpty()) throw DocumentParseException("Excel 工作簿中没有工作表")

        fun isDateXf(xf: Int): Boolean {
            if (xf < 0 || xf >= xfNumFmts.size) return false
            val id = xfNumFmts[xf]
            return isDateFormat(id, customFormats[id])
        }

        val sheets = ArrayList<SheetData>()
        var notice: String? = null
        for ((index, bs) in bounds.withIndex()) {
            if (index >= MAX_SHEETS) {
                notice = "工作簿共 ${bounds.size} 个工作表，仅解析前 $MAX_SHEETS 个"
                break
            }
            val parsed = parseSheet(stream, bs.bofOffset, sst, biff8, biff5Charset, ::isDateXf)
            sheets.add(SheetData(bs.name.ifBlank { "Sheet${index + 1}" }, parsed.rows, parsed.colCount, parsed.truncated))
        }
        if (sheets.all { it.rows.isEmpty() }) throw DocumentParseException("工作簿中没有可显示的数据")
        return StructuredDoc(FileKind.XLS, sheets = sheets, notice = notice ?: "旧版 Excel 重排表格（图表、图片与样式未还原）")
    }

    // ------------------------------------------------------------------ records

    private class RecordCursor(private val data: ByteArray, start: Int) {
        private var pos = start
        fun next(): Rec? {
            if (pos + 4 > data.size) return null
            val id = data.u16le(pos)
            val len = data.u16le(pos + 2)
            val bodyStart = pos + 4
            if (bodyStart + len > data.size) return null
            val body = data.copyOfRange(bodyStart, bodyStart + len)
            pos = bodyStart + len
            return Rec(id, body)
        }
    }

    private fun parseBoundSheet(data: ByteArray, biff8: Boolean, legacy: Charset): BoundSheet? {
        if (data.size < 8) return null
        val offset = data.u32le(0).toInt()
        var name = ""
        if (biff8) {
            val cch = data[6].toInt() and 0xFF
            val flags = data[7].toInt() and 0xFF
            val high = (flags and 0x01) != 0
            val start = 8
            val bytes = if (high) cch * 2 else cch
            val avail = minOf(bytes, data.size - start).coerceAtLeast(0)
            name = if (high) String(data, start, avail - (avail % 2), StandardCharsets.UTF_16LE)
            else String(data, start, avail, StandardCharsets.ISO_8859_1)
        } else {
            val cch = data[6].toInt() and 0xFF
            val avail = minOf(cch, data.size - 7).coerceAtLeast(0)
            name = String(data, 7, avail, legacy)
        }
        return BoundSheet(name.trim(), offset)
    }

    private fun parseSheet(
        stream: ByteArray,
        bofOffset: Int,
        sst: List<String>,
        biff8: Boolean,
        legacy: Charset,
        isDateXf: (Int) -> Boolean
    ): ParsedSheet {
        val cells = TreeMap<Int, TreeMap<Int, String>>()
        var minRow = Int.MAX_VALUE
        var maxRow = -1
        var minCol = Int.MAX_VALUE
        var maxCol = -1
        var truncated = false

        fun put(row: Int, col: Int, value: String) {
            if (value.isEmpty() || row < 0 || col < 0) return
            if (row >= MAX_ROWS || col >= MAX_COLS) { truncated = true; return }
            cells.getOrPut(row) { TreeMap() }[col] = value
            if (row < minRow) minRow = row
            if (row > maxRow) maxRow = row
            if (col < minCol) minCol = col
            if (col > maxCol) maxCol = col
        }

        if (bofOffset <= 0 || bofOffset + 4 > stream.size) return ParsedSheet(emptyList(), 0, false)
        val cur = RecordCursor(stream, bofOffset)
        var depth = 0
        var sawBof = false
        var pendingRow = -1
        var pendingCol = -1
        while (true) {
            val rec = cur.next() ?: break
            val d = rec.data
            when (rec.id) {
                0x0809 -> { depth++; sawBof = true } // BOF
                0x000A -> { // EOF
                    depth--
                    if (!sawBof || depth <= 0) break
                }
                0x00FD -> { // LABELSST
                    if (d.size >= 10) {
                        val row = d.u16le(0); val col = d.u16le(2)
                        val idx = d.u32le(6).toInt()
                        val s = sst.getOrNull(idx) ?: ""
                        put(row, col, s)
                    }
                }
                0x0204 -> { // LABEL
                    if (d.size >= 8) {
                        val s = readBiffString(d, 6, biff8, legacy)
                        put(d.u16le(0), d.u16le(2), s)
                    }
                }
                0x00D6 -> { // RSTRING
                    if (d.size >= 9) {
                        val s = readBiffString(d, 6, biff8, legacy)
                        put(d.u16le(0), d.u16le(2), s)
                    }
                }
                0x0203 -> { // NUMBER
                    if (d.size >= 14) {
                        val row = d.u16le(0); val col = d.u16le(2); val xf = d.u16le(4)
                        put(row, col, formatNumber(d.f64le(6), xf, isDateXf))
                    }
                }
                0x027E -> { // RK
                    if (d.size >= 10) {
                        val row = d.u16le(0); val col = d.u16le(2); val xf = d.u16le(4)
                        put(row, col, formatNumber(rkToDouble(d.u32le(6)), xf, isDateXf))
                    }
                }
                0x00BD -> { // MULRK
                    if (d.size >= 12) {
                        val row = d.u16le(0); val colFirst = d.u16le(2)
                        val count = ((d.size - 6) / 6).coerceAtLeast(0)
                        for (k in 0 until count) {
                            val base = 4 + k * 6
                            if (base + 6 > d.size - 2) break
                            val xf = d.u16le(base)
                            val rk = d.u32le(base + 2)
                            put(row, colFirst + k, formatNumber(rkToDouble(rk), xf, isDateXf))
                        }
                    }
                }
                0x0006 -> { // FORMULA（使用缓存结果）
                    pendingRow = -1; pendingCol = -1
                    if (d.size >= 14) {
                        val row = d.u16le(0); val col = d.u16le(2); val xf = d.u16le(4)
                        val special = (d[12].toInt() and 0xFF) == 0xFF && (d[13].toInt() and 0xFF) == 0xFF
                        if (special) {
                            when (d[6].toInt() and 0xFF) {
                                0 -> { pendingRow = row; pendingCol = col } // 字符串在随后的 STRING 记录
                                1 -> put(row, col, if ((d[8].toInt() and 0xFF) != 0) "TRUE" else "FALSE")
                                2 -> put(row, col, errorText(d[8].toInt() and 0xFF))
                                else -> {}
                            }
                        } else {
                            put(row, col, formatNumber(d.f64le(6), xf, isDateXf))
                        }
                    }
                }
                0x0207 -> { // STRING（公式字符串结果）
                    if (pendingRow >= 0 && d.size >= 3) {
                        put(pendingRow, pendingCol, readBiffString(d, 0, biff8, legacy))
                        pendingRow = -1; pendingCol = -1
                    }
                }
                0x0205 -> { // BOOLERR
                    if (d.size >= 8) {
                        val row = d.u16le(0); val col = d.u16le(2)
                        val isError = (d[7].toInt() and 0xFF) != 0
                        put(row, col, if (isError) errorText(d[6].toInt() and 0xFF) else if ((d[6].toInt() and 0xFF) != 0) "TRUE" else "FALSE")
                    }
                }
            }
        }

        if (maxRow < 0) return ParsedSheet(emptyList(), 0, truncated)
        val colCount = maxCol - minCol + 1
        val rows = ArrayList<List<String>>(maxRow - minRow + 1)
        for (r in minRow..maxRow) {
            val rowCells = cells[r]
            val row = ArrayList<String>(colCount)
            for (c in minCol..maxCol) row.add(rowCells?.get(c) ?: "")
            rows.add(row)
        }
        return ParsedSheet(rows, colCount, truncated)
    }

    private fun errorText(code: Int): String = when (code) {
        0x00 -> "#NULL!"
        0x07 -> "#DIV/0!"
        0x0F -> "#VALUE!"
        0x17 -> "#REF!"
        0x1D -> "#NAME?"
        0x24 -> "#NUM!"
        0x2A -> "#N/A"
        else -> "#ERR($code)"
    }

    private fun formatNumber(v: Double, xf: Int, isDateXf: (Int) -> Boolean): String {
        if (v.isNaN() || v.isInfinite()) return v.toString()
        if (isDateXf(xf) && v >= 0.0 && v < 2_958_466.0) return ExcelDates.format(v, false)
        return formatGeneral(v)
    }

    private fun formatGeneral(v: Double): String {
        if (v == 0.0) return "0"
        if (abs(v) < 1e15 && v == floor(v)) return v.roundToLong().toString()
        val s = v.toString()
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }

    /** BIFF8: cch(2) + flags(1) + chars；BIFF5: cch(2) + 旧代码页字节。 */
    private fun readBiffString(d: ByteArray, pos: Int, biff8: Boolean, legacy: Charset): String {
        if (biff8) {
            if (pos + 3 > d.size) return ""
            val cch = d.u16le(pos).coerceIn(0, MAX_CELL_CHARS)
            val flags = d[pos + 2].toInt() and 0xFF
            val high = (flags and 0x01) != 0
            val start = pos + 3
            val bytes = if (high) cch * 2 else cch
            val avail = minOf(bytes, d.size - start).coerceAtLeast(0)
            return if (high) String(d, start, avail - (avail % 2), StandardCharsets.UTF_16LE)
            else String(d, start, avail, StandardCharsets.ISO_8859_1)
        }
        if (pos + 2 > d.size) return ""
        val cch = d.u16le(pos).coerceIn(0, MAX_CELL_CHARS)
        val start = pos + 2
        val avail = minOf(cch, d.size - start).coerceAtLeast(0)
        return String(d, start, avail, legacy)
    }

    private fun rkToDouble(rk32: Long): Double {
        val rk = rk32.toInt()
        val fX100 = (rk and 0x01) != 0
        val fInt = (rk and 0x02) != 0
        val value = if (fInt) (rk shr 2).toDouble()
        else Double.fromBits(((rk32 and 0xFFFFFFFCL) shl 32))
        return if (fX100) value / 100.0 else value
    }

    // ------------------------------------------------------------------ SST

    private class SstStream(private val chunks: List<ByteArray>) {
        private var ci = 0
        private var pos = 0

        private fun advanceEmpty() {
            while (ci < chunks.size && pos >= chunks[ci].size) { ci++; pos = 0 }
        }

        fun u8(): Int {
            advanceEmpty()
            if (ci >= chunks.size) return 0
            return chunks[ci][pos++].toInt() and 0xFF
        }

        fun u16(): Int = u8() or (u8() shl 8)
        fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)

        fun skip(n: Int) {
            var rem = n
            while (rem > 0 && ci < chunks.size) {
                val avail = chunks[ci].size - pos
                if (avail <= 0) { ci++; pos = 0; continue }
                val take = minOf(rem, avail)
                pos += take
                rem -= take
            }
        }

        /**
         * 读取字符数据。若一条 SST 字符串跨越 CONTINUE 记录，新记录的首字节是新的编码标志（0=压缩字节，1=UTF-16LE）。
         */
        fun readChars(cch: Int, initialHigh: Boolean): String {
            val sb = StringBuilder(minOf(cch, 4096))
            var rem = cch
            var high = initialHigh
            while (rem > 0) {
                if (ci >= chunks.size) break
                val chunk = chunks[ci]
                if (pos >= chunk.size) {
                    ci++
                    while (ci < chunks.size && chunks[ci].isEmpty()) ci++
                    if (ci >= chunks.size) break
                    high = (chunks[ci][0].toInt() and 0x01) != 0
                    pos = 1
                    continue
                }
                if (high) {
                    if (pos + 2 <= chunk.size) {
                        val ch = (chunk[pos].toInt() and 0xFF) or ((chunk[pos + 1].toInt() and 0xFF) shl 8)
                        sb.append(ch.toChar())
                        pos += 2
                        rem--
                    } else {
                        // 字符的低字节在记录尾部，下一条记录首字节为编码标志，随后是高字节
                        val lo = chunk[pos].toInt() and 0xFF
                        ci++
                        while (ci < chunks.size && chunks[ci].isEmpty()) ci++
                        if (ci >= chunks.size) { sb.append(lo.toChar()); rem--; break }
                        val next = chunks[ci]
                        if (next.size > 1) {
                            sb.append((lo or ((next[1].toInt() and 0xFF) shl 8)).toChar())
                            pos = 2
                            rem--
                        } else {
                            pos = 1
                            sb.append(lo.toChar())
                            rem--
                        }
                    }
                } else {
                    val avail = minOf(rem, chunk.size - pos)
                    for (k in 0 until avail) sb.append((chunk[pos + k].toInt() and 0xFF).toChar())
                    pos += avail
                    rem -= avail
                }
            }
            return sb.toString()
        }
    }

    private fun parseSst(chunks: List<ByteArray>): List<String> {
        if (chunks.isEmpty()) return emptyList()
        val s = SstStream(chunks)
        s.u32()
        val unique = s.u32().toInt().coerceIn(0, 400_000)
        val out = ArrayList<String>(minOf(unique, 65_536))
        for (i in 0 until unique) {
            val cch = s.u16().coerceAtMost(MAX_CELL_CHARS)
            val flags = s.u8()
            val high = (flags and 0x01) != 0
            val rich = (flags and 0x08) != 0
            val ext = (flags and 0x04) != 0
            val cRun = if (rich) s.u16() else 0
            val cbExt = if (ext) s.u32() else 0L
            val str = s.readChars(cch, high)
            if (rich && cRun > 0) s.skip(cRun * 4)
            if (ext && cbExt in 1L..16_000_000L) s.skip(cbExt.toInt())
            out.add(str)
        }
        return out
    }

    // ------------------------------------------------------------------ formats

    private val BUILTIN_DATE_IDS: Set<Int> = buildSet {
        addAll(14..22)
        addAll(27..36)
        addAll(45..47)
        addAll(50..58)
        addAll(71..81)
    }

    private fun isDateFormat(numFmtId: Int, custom: String?): Boolean {
        if (numFmtId in BUILTIN_DATE_IDS) return true
        if (custom.isNullOrBlank()) return false
        // 去掉引号文本、转义字符与方括号（颜色/区域/条件）后判断格式符
        val sb = StringBuilder()
        var i = 0
        var inQuote = false
        while (i < custom.length) {
            val c = custom[i]
            when {
                c == '"' -> { inQuote = !inQuote; i++ }
                inQuote -> i++
                c == '\\' -> i += 2
                c == '[' -> { val close = custom.indexOf(']', i + 1); i = if (close > i) close + 1 else i + 1 }
                c == '_' || c == '*' -> i += 2
                else -> { sb.append(c.lowercaseChar()); i++ }
            }
        }
        val fmt = sb.toString()
        if (fmt.contains("general")) return false
        val hasDate = fmt.any { it == 'y' || it == 'd' }
        val hasMonth = fmt.contains('m')
        val hasTime = fmt.any { it == 'h' || it == 's' } || fmt.contains("am/pm") || fmt.contains("a/p")
        if (hasDate || hasTime) return true
        return hasMonth && (fmt.contains(':') || fmt.contains('0'))
    }

    private fun charsetForCodePage(codePage: Int): Charset {
        val name = when (codePage) {
            936 -> "GBK"
            950 -> "Big5"
            932 -> "Shift_JIS"
            949 -> "EUC-KR"
            65001 -> "UTF-8"
            1200 -> "UTF-16LE"
            1250 -> "windows-1250"
            1251 -> "windows-1251"
            1252 -> "windows-1252"
            1253 -> "windows-1253"
            1254 -> "windows-1254"
            1255 -> "windows-1255"
            1256 -> "windows-1256"
            1257 -> "windows-1257"
            1258 -> "windows-1258"
            else -> "windows-1252"
        }
        return runCatching { Charset.forName(name) }.getOrDefault(CP1252)
    }

    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
}