package com.univiewer.app.doc

import com.univiewer.app.model.FileKind
import com.univiewer.app.model.SheetData
import com.univiewer.app.model.SheetGrid
import com.univiewer.app.model.StructuredDoc
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.time.LocalDateTime
import java.util.TreeMap
import java.util.zip.ZipFile
import kotlin.math.roundToLong

/**
 * XLSX（SpreadsheetML）解析器：
 * - 支持多工作表、共享字符串（含富文本 run）、内联字符串、布尔值、公式缓存值与错误值；
 * - 识别常见日期数字格式（内置 14–22 / 45–47 及自定义 yyyy-mm-dd、h:mm 等）并转为可读日期；
 * - 公式没有缓存值时直接显示 "=公式"；
 * - 单表最多展示 2000 行 × 80 列，超出部分标记为已截断，避免恶意/超大表格拖垮界面。
 */
object XlsxParser {

    private const val MAX_ROWS = 2000
    private const val MAX_COLS = 80
    private const val MAX_SHEETS = 24
    private const val MAX_SHARED = 300_000

    fun parse(file: File, mediaDir: File): StructuredDoc {
        ZipFile(file).use { zip ->
            val workbook = zip.getEntry("xl/workbook.xml")
                ?: throw DocumentParseException("不是有效的 XLSX 文档：缺少 xl/workbook.xml")
            val shared = readSharedStrings(zip)
            val dateStyles = readDateStyles(zip)
            val rels = Ooxml.readRelationships(zip, "xl/_rels/workbook.xml.rels", "xl")

            var date1904 = false
            val sheetRefs = ArrayList<Pair<String, String>>() // (name, rId)
            val p = XmlParsers.newParser()
            zip.getInputStream(workbook).buffered().use { ins ->
                p.setInput(ins, null)
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType == XmlPullParser.START_TAG) {
                        when (p.name) {
                            "workbookPr" -> date1904 = (p.attrLocal("date1904") ?: "").let { it == "1" || it.equals("true", true) }
                            "sheet" -> {
                                val name = p.attrLocal("name") ?: "Sheet${sheetRefs.size + 1}"
                                val rid = p.attrLocal("id") ?: p.attrLocal("sheetId") ?: ""
                                sheetRefs.add(name to rid)
                            }
                        }
                    }
                }
            }

            val sheets = ArrayList<SheetData>()
            val grids = ArrayList<SheetGrid>()
            var notice: String? = null
            val canvasCtx = XlsxCanvas.readStyles(zip)
            if (sheetRefs.isEmpty()) {
                sheets.add(SheetData("Sheet1", emptyList(), 0))
            }
            for ((idx, ref) in sheetRefs.take(MAX_SHEETS).withIndex()) {
                val target = rels[ref.second]?.takeIf { !it.external }?.target
                    ?: "xl/worksheets/sheet${idx + 1}.xml"
                if (zip.getEntry(target) == null) {
                    sheets.add(SheetData(ref.first, emptyList(), 0))
                    continue
                }
                val parsed = parseSheet(zip, target, shared, dateStyles, date1904)
                sheets.add(SheetData(ref.first, parsed.rows, parsed.colCount, parsed.truncated))
                // 原版式网格：样式 / 列宽行高 / 合并单元格（解析失败返回空网格，界面自动退回文字表格）
                grids.add(XlsxCanvas.parseSheet(zip, target, ref.first, canvasCtx, shared, dateStyles, date1904))
            }
            if (sheetRefs.size > MAX_SHEETS) notice = "工作簿共 ${sheetRefs.size} 个工作表，仅显示前 $MAX_SHEETS 个"
            val core = Ooxml.readCoreProps(zip)
            return StructuredDoc(
                FileKind.XLSX,
                title = core.title,
                author = core.creator,
                sheets = sheets,
                sheetGrids = grids,
                notice = notice
            )
        }
    }

    // ------------------------------------------------------------------ shared strings

    private fun readSharedStrings(zip: ZipFile): List<String> {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyList()
        val list = ArrayList<String>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT && list.size < MAX_SHARED) {
                if (p.isStart("si")) {
                    val startDepth = p.depth
                    val sb = StringBuilder()
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                            XmlPullParser.START_TAG -> when {
                                p.name == "t" -> sb.append(p.readElementText())
                                p.name == "rPh" || p.name == "phoneticPr" -> p.skipCurrentElement()
                            }
                        }
                    }
                    list.add(sb.toString())
                }
            }
        }
        return list
    }

    // ------------------------------------------------------------------ date styles

    private fun readDateStyles(zip: ZipFile): BooleanArray {
        val entry = zip.getEntry("xl/styles.xml") ?: return BooleanArray(0)
        val customFormats = HashMap<Int, String>()
        val xfFormats = ArrayList<Int>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            var inCellXfs = false
            var cellXfsDepth = 0
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "numFmt" -> {
                            val id = p.attrLocal("numFmtId")?.toIntOrNull()
                            val code = p.attrLocal("formatCode")
                            if (id != null && code != null) customFormats[id] = code
                        }
                        "cellXfs" -> {
                            inCellXfs = true
                            cellXfsDepth = p.depth
                        }
                        "xf" -> if (inCellXfs) {
                            xfFormats.add(p.attrLocal("numFmtId")?.toIntOrNull() ?: 0)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (inCellXfs && p.depth == cellXfsDepth && p.name == "cellXfs") inCellXfs = false
                    }
                }
            }
        }
        return BooleanArray(xfFormats.size) { isDateFormat(xfFormats[it], customFormats) }
    }

    private fun isDateFormat(numFmtId: Int, custom: Map<Int, String>): Boolean {
        if (numFmtId in 14..22 || numFmtId in 45..47) return true
        val code = custom[numFmtId] ?: return false
        // 去掉引号字面量、反斜杠转义与 [Red]/[$-409] 等方括号段，再判断是否有日期时间占位符
        var s = code
        s = s.replace(Regex("\"[^\"]*\""), "")
        s = s.replace(Regex("\\\\."), "")
        s = s.replace(Regex("\\[[^\\]]*\\]"), "")
        s = s.replace(Regex("_.|\\*."), "")
        val lower = s.lowercase()
        if (Regex("[ydhs]").containsMatchIn(lower)) return true
        return lower.contains('m') && (lower.contains('/') || lower.contains('-') || lower.contains(':'))
    }

    // ------------------------------------------------------------------ worksheet

    private data class ParsedSheet(val rows: List<List<String>>, val colCount: Int, val truncated: Boolean)

    private fun parseSheet(
        zip: ZipFile,
        entryName: String,
        shared: List<String>,
        dateStyles: BooleanArray,
        date1904: Boolean
    ): ParsedSheet {
        val entry = zip.getEntry(entryName) ?: return ParsedSheet(emptyList(), 0, false)
        val cells = TreeMap<Int, TreeMap<Int, String>>()
        var truncated = false
        var minRow = Int.MAX_VALUE
        var maxRow = -1
        var minCol = Int.MAX_VALUE
        var maxCol = -1
        var rowCounter = -1
        var colCounter = -1

        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "row") {
                    rowCounter = p.attrLocal("r")?.toIntOrNull()?.minus(1) ?: (rowCounter + 1)
                    colCounter = -1
                } else if (p.eventType == XmlPullParser.START_TAG && p.name == "c") {
                    val cellType = p.attrLocal("t") ?: "n"
                    val style = p.attrLocal("s")?.toIntOrNull() ?: 0
                    val ref = p.attrLocal("r")
                    val col = if (ref != null) columnIndex(ref) else colCounter + 1
                    colCounter = col.coerceAtLeast(0)
                    val row = if (ref != null) rowIndex(ref).takeIf { it >= 0 } ?: rowCounter else rowCounter
                    val startDepth = p.depth
                    var value = ""
                    var formula = ""
                    var inlineText = ""
                    var inIs = false

                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "v" -> value = p.readElementText()
                                "f" -> formula = p.readElementText()
                                "is" -> {
                                    val isDepth = p.depth
                                    val sb = StringBuilder()
                                    while (true) {
                                        when (p.next()) {
                                            XmlPullParser.END_DOCUMENT -> break@loop
                                            XmlPullParser.END_TAG -> if (p.depth == isDepth) break
                                            XmlPullParser.START_TAG -> when (p.name) {
                                                "t" -> sb.append(p.readElementText())
                                                "rPh" -> p.skipCurrentElement()
                                            }
                                        }
                                    }
                                    inlineText = sb.toString()
                                }
                                "extLst" -> p.skipCurrentElement()
                            }
                        }
                    }

                    val text = when (cellType) {
                        "s" -> value.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                        "inlineStr" -> inlineText
                        "str" -> value
                        "b" -> if (value.trim() == "1") "TRUE" else "FALSE"
                        "e" -> value.ifBlank { "#ERROR" }
                        "d" -> value.replace('T', ' ').trimEnd('Z')
                        else -> {
                            val num = value.trim().toDoubleOrNull()
                            val isDate = style in dateStyles.indices && dateStyles[style]
                            when {
                                num != null && isDate -> ExcelDates.format(num, date1904)
                                value.isNotBlank() -> value.trim()
                                formula.isNotBlank() -> "=" + formula.trim()
                                else -> ""
                            }
                        }
                    }
                    if (text.isNotEmpty()) {
                        if (row < 0 || col < 0 || row >= MAX_ROWS || col >= MAX_COLS) {
                            truncated = true
                        } else {
                            cells.getOrPut(row) { TreeMap() }[col] = text
                            if (row < minRow) minRow = row
                            if (row > maxRow) maxRow = row
                            if (col < minCol) minCol = col
                            if (col > maxCol) maxCol = col
                        }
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

    fun columnIndex(cellRef: String): Int {
        var col = 0
        var any = false
        for (ch in cellRef) {
            if (ch in 'A'..'Z' || ch in 'a'..'z') {
                any = true
                col = col * 26 + (ch.uppercaseChar() - 'A' + 1)
            } else break
        }
        return if (any) col - 1 else -1
    }

    fun rowIndex(cellRef: String): Int {
        val digits = cellRef.dropWhile { !it.isDigit() }.takeWhile { it.isDigit() }
        return digits.toIntOrNull()?.minus(1) ?: -1
    }
}

object ExcelDates {
    private val EPOCH_1900_HIGH = LocalDateTime.of(1899, 12, 30, 0, 0)
    private val EPOCH_1900_LOW = LocalDateTime.of(1899, 12, 31, 0, 0)
    private val EPOCH_1904 = LocalDateTime.of(1904, 1, 1, 0, 0)

    fun format(serial: Double, date1904: Boolean = false): String {
        if (serial.isNaN() || serial.isInfinite()) return serial.toString()
        if (serial < 0) return serial.toString()
        val totalSeconds = (serial * 86400.0).roundToLong()
        if (totalSeconds < 0) return serial.toString()
        val base = when {
            date1904 -> EPOCH_1904
            serial < 60.0 -> EPOCH_1900_LOW
            else -> EPOCH_1900_HIGH
        }
        val dt = base.plusSeconds(totalSeconds)
        val timeOnly = serial < 1.0
        val hasDate = !timeOnly
        val hasTime = totalSeconds % 86400L != 0L
        val sec = dt.second
        val datePart = "${dt.year.toString().padStart(4, '0')}-${dt.monthValue.toString().padStart(2, '0')}-${dt.dayOfMonth.toString().padStart(2, '0')}"
        val timePart = if (sec != 0) {
            "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}:${sec.toString().padStart(2, '0')}"
        } else {
            "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
        }
        return when {
            hasDate && hasTime -> "$datePart $timePart"
            hasDate -> datePart
            else -> timePart
        }
    }
}