package com.univiewer.app.doc

import com.univiewer.app.model.GridBorders
import com.univiewer.app.model.GridCell
import com.univiewer.app.model.GridHAlign
import com.univiewer.app.model.GridVAlign
import com.univiewer.app.model.SheetGrid
import org.xmlpull.v1.XmlPullParser
import java.text.DecimalFormat
import java.util.zip.ZipFile

/**
 * XLSX 原版式网格解析（与 [XlsxParser] 的文字重排并行）：
 * - styles.xml：字体（字号/粗斜体/下划线/颜色）、填充色、边框、对齐（水平/垂直/自动换行）、数字格式；
 * - 工作表：列宽（字符 → 像素）、行高（pt → 像素）、合并单元格、稀疏单元格（带样式但无文字也保留）；
 * - 坐标单位 1 = 1dp（96dpi 逻辑像素），字号 pt × 4/3；单表上限 2000 行 × 80 列、最多 6 万个单元格。
 * 解析失败不会抛异常影响主流程——返回空网格，界面自动退回文字表格视图。
 */
object XlsxCanvas {

    private const val MAX_GRID_ROWS = 2000
    private const val MAX_GRID_COLS = 80
    private const val MAX_GRID_CELLS = 60_000
    private const val DEFAULT_ROW_HEIGHT_PT = 15f
    private const val DEFAULT_COL_CHARS = 8.43f
    private const val PX_PER_PT = 96f / 72f
    private const val CHAR_WIDTH_PX = 7f
    private const val MAX_COL_PX = 900f
    private const val MAX_ROW_PX = 600f
    private const val DEFAULT_BORDER_ARGB = 0xFF808080.toInt()

    /** Office 默认主题的前 10 个颜色（dk1..accent6 之前的 lt1/dk1 顺序与主题索引 0..9 对应）；tint 忽略 */
    private val THEME_COLORS = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE7E6E6.toInt(), 0xFF44546A.toInt(), 0xFF4472C4.toInt(),
        0xFFED7D31.toInt(), 0xFFA5A5A5.toInt(), 0xFFFFC000.toInt(), 0xFF5B9BD5.toInt(), 0xFF70AD47.toInt()
    )

    private val BUILTIN_FORMATS: Map<Int, String> = mapOf(
        1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00",
        9 to "0%", 10 to "0.00%", 37 to "#,##0", 38 to "#,##0", 39 to "#,##0.00", 40 to "#,##0.00"
    )

    // ------------------------------------------------------------------ 样式模型

    data class FontInfo(
        val sizePt: Float = 11f,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val color: Int? = null
    )

    data class FillInfo(val color: Int? = null)

    data class BorderInfo(val mask: Int = 0, val color: Int = DEFAULT_BORDER_ARGB)

    data class XfInfo(
        val numFmtId: Int = 0,
        val fontId: Int = 0,
        val fillId: Int = 0,
        val borderId: Int = 0,
        val hAlign: GridHAlign = GridHAlign.AUTO,
        val vAlign: GridVAlign = GridVAlign.CENTER,
        val wrap: Boolean = false
    )

    class StyleCtx(
        val fonts: List<FontInfo>,
        val fills: List<FillInfo>,
        val borders: List<BorderInfo>,
        val xfs: List<XfInfo>,
        val customFormats: Map<Int, String>
    ) {
        val defaultXf = XfInfo()
        fun xf(index: Int): XfInfo = xfs.getOrNull(index) ?: defaultXf
        fun font(id: Int): FontInfo = fonts.getOrNull(id) ?: FontInfo()
        fun fill(id: Int): FillInfo = fills.getOrNull(id) ?: FillInfo()
        fun border(id: Int): BorderInfo = borders.getOrNull(id) ?: BorderInfo()
    }

    private val EMPTY_CTX = StyleCtx(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())

    // ------------------------------------------------------------------ 样式解析

    fun readStyles(zip: ZipFile): StyleCtx {
        val entry = zip.getEntry("xl/styles.xml") ?: return EMPTY_CTX
        val fonts = ArrayList<FontInfo>()
        val fills = ArrayList<FillInfo>()
        val borders = ArrayList<BorderInfo>()
        val xfs = ArrayList<XfInfo>()
        val customFormats = HashMap<Int, String>()
        try {
            val p = XmlParsers.newParser()
            zip.getInputStream(entry).buffered().use { ins ->
                p.setInput(ins, null)
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != XmlPullParser.START_TAG) continue
                    when (p.name) {
                        "numFmt" -> {
                            val id = p.attrLocal("numFmtId")?.toIntOrNull()
                            val code = p.attrLocal("formatCode")
                            if (id != null && code != null) customFormats[id] = code
                        }
                        "fonts" -> parseFonts(p, fonts)
                        "fills" -> parseFills(p, fills)
                        "borders" -> parseBorders(p, borders)
                        "cellXfs" -> parseCellXfs(p, xfs)
                    }
                }
            }
        } catch (_: Exception) {
            // 样式损坏时退回默认样式，不影响单元格文本显示
        }
        return StyleCtx(fonts, fills, borders, xfs, customFormats)
    }

    private fun parseFonts(p: XmlPullParser, out: MutableList<FontInfo>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> {
                    if (p.name != "font") continue
                    var size = 11f
                    var bold = false
                    var italic = false
                    var underline = false
                    var color: Int? = null
                    val fontDepth = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> return
                            XmlPullParser.END_TAG -> if (p.depth == fontDepth) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "sz" -> p.attrLocal("val")?.toFloatOrNull()?.let { size = it }
                                "b" -> bold = flagOn(p)
                                "i" -> italic = flagOn(p)
                                "u" -> underline = (p.attrLocal("val") ?: "single").let { it != "none" && it != "0" && it != "false" }
                                "color" -> color = readColor(p)
                                "rFont", "name", "family", "charset", "scheme" -> p.skipCurrentElement()
                            }
                        }
                    }
                    out.add(FontInfo(size, bold, italic, underline, color))
                }
            }
        }
    }

    private fun parseFills(p: XmlPullParser, out: MutableList<FillInfo>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> {
                    if (p.name != "fill") continue
                    var color: Int? = null
                    val fillDepth = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> return
                            XmlPullParser.END_TAG -> if (p.depth == fillDepth) break@loop
                            XmlPullParser.START_TAG -> if (p.name == "patternFill") {
                                val type = (p.attrLocal("patternType") ?: "none").lowercase()
                                val pfDepth = p.depth
                                while (true) {
                                    when (p.next()) {
                                        XmlPullParser.END_DOCUMENT -> return
                                        XmlPullParser.END_TAG -> if (p.depth == pfDepth) break
                                        XmlPullParser.START_TAG -> if (p.name == "fgColor" && type != "none" && type != "gray125") {
                                            color = readColor(p) ?: color
                                        } else if (p.name == "fgColor" || p.name == "bgColor") {
                                            // 纯色之外的模式（gray125 等）不当作填充色；bgColor 仅在无 fgColor 时兜底
                                            if (type != "none" && type != "gray125" && color == null && p.name == "bgColor") color = readColor(p)
                                            p.skipCurrentElement()
                                        }
                                    }
                                }
                            } else p.skipCurrentElement()
                        }
                    }
                    out.add(FillInfo(color))
                }
            }
        }
    }

    private fun parseBorders(p: XmlPullParser, out: MutableList<BorderInfo>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> {
                    if (p.name != "border") continue
                    var mask = 0
                    var color = DEFAULT_BORDER_ARGB
                    val borderDepth = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> return
                            XmlPullParser.END_TAG -> if (p.depth == borderDepth) break@loop
                            XmlPullParser.START_TAG -> {
                                val bit = when (p.name) {
                                    "left", "start" -> GridBorders.LEFT
                                    "top" -> GridBorders.TOP
                                    "right", "end" -> GridBorders.RIGHT
                                    "bottom" -> GridBorders.BOTTOM
                                    else -> 0
                                }
                                if (bit == 0) {
                                    p.skipCurrentElement()
                                    continue
                                }
                                val style = (p.attrLocal("style") ?: "none").lowercase()
                                if (style == "none" || style.isEmpty()) {
                                    p.skipCurrentElement()
                                    continue
                                }
                                mask = mask or bit
                                val sideDepth = p.depth
                                while (true) {
                                    when (p.next()) {
                                        XmlPullParser.END_DOCUMENT -> return
                                        XmlPullParser.END_TAG -> if (p.depth == sideDepth) break
                                        XmlPullParser.START_TAG -> if (p.name == "color") {
                                            readColor(p)?.let { color = it }
                                        } else p.skipCurrentElement()
                                    }
                                }
                            }
                        }
                    }
                    out.add(BorderInfo(mask, color))
                }
            }
        }
    }

    private fun parseCellXfs(p: XmlPullParser, out: MutableList<XfInfo>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> {
                    if (p.name != "xf") {
                        p.skipCurrentElement()
                        continue
                    }
                    val numFmtId = p.attrLocal("numFmtId")?.toIntOrNull() ?: 0
                    val fontId = p.attrLocal("fontId")?.toIntOrNull() ?: 0
                    val fillId = p.attrLocal("fillId")?.toIntOrNull() ?: 0
                    val borderId = p.attrLocal("borderId")?.toIntOrNull() ?: 0
                    var hAlign = GridHAlign.AUTO
                    var vAlign = GridVAlign.CENTER
                    var wrap = false
                    val xfDepth = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> return
                            XmlPullParser.END_TAG -> if (p.depth == xfDepth) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "alignment" -> {
                                    hAlign = when ((p.attrLocal("horizontal") ?: "").lowercase()) {
                                        "left", "justify", "distributed", "fill" -> GridHAlign.LEFT
                                        "center", "centercontinuous" -> GridHAlign.CENTER
                                        "right" -> GridHAlign.RIGHT
                                        else -> GridHAlign.AUTO
                                    }
                                    vAlign = when ((p.attrLocal("vertical") ?: "").lowercase()) {
                                        "top" -> GridVAlign.TOP
                                        "bottom" -> GridVAlign.BOTTOM
                                        else -> GridVAlign.CENTER
                                    }
                                    wrap = flagOn(p, "wrapText")
                                }
                                "protection", "extLst" -> p.skipCurrentElement()
                            }
                        }
                    }
                    out.add(XfInfo(numFmtId, fontId, fillId, borderId, hAlign, vAlign, wrap))
                }
            }
        }
    }

    private fun flagOn(p: XmlPullParser, name: String): Boolean {
        val v = (p.attrLocal(name) ?: "").lowercase()
        return v == "1" || v == "true" || v == "on"
    }

    private fun flagOn(p: XmlPullParser): Boolean {
        val v = (p.attrLocal("val") ?: "1").lowercase()
        return v == "1" || v == "true" || v == "on"
    }

    /** 读取当前 <color .../> 元素并返回不透明 ARGB；rgb 优先，其次 theme 查默认主题色 */
    private fun readColor(p: XmlPullParser): Int? {
        val rgb = p.attrLocal("rgb")
        if (rgb != null) {
            val hex = rgb.trim().removePrefix("#")
            val six = when (hex.length) {
                8 -> hex.substring(2)
                6 -> hex
                else -> return null
            }
            val value = six.toLongOrNull(16) ?: return null
            return (0xFF000000L or value).toInt()
        }
        val theme = p.attrLocal("theme")?.toIntOrNull()
        if (theme != null && theme in THEME_COLORS.indices) return THEME_COLORS[theme]
        return null
    }

    // ------------------------------------------------------------------ 工作表解析

    private class RawCell(var text: String, val style: Int)

    fun parseSheet(
        zip: ZipFile,
        entryName: String,
        name: String,
        ctx: StyleCtx,
        shared: List<String>,
        dateStyles: BooleanArray,
        date1904: Boolean
    ): SheetGrid {
        val entry = zip.getEntry(entryName) ?: return emptyGrid(name)
        return try {
            parseSheetInternal(zip, entry, name, ctx, shared, dateStyles, date1904)
        } catch (_: Exception) {
            emptyGrid(name)
        }
    }

    private fun emptyGrid(name: String) = SheetGrid(name, FloatArray(0), FloatArray(0), emptyList())

    private fun parseSheetInternal(
        zip: ZipFile,
        entry: java.util.zip.ZipEntry,
        name: String,
        ctx: StyleCtx,
        shared: List<String>,
        dateStyles: BooleanArray,
        date1904: Boolean
    ): SheetGrid {
        val raw = HashMap<Long, RawCell>()
        val rowHeights = HashMap<Int, Float>()   // px
        val colWidths = HashMap<Int, Float>()    // px
        val merges = ArrayList<IntArray>()
        var defaultRowHeightPx = DEFAULT_ROW_HEIGHT_PT * PX_PER_PT
        var defaultColChars = DEFAULT_COL_CHARS
        var truncated = false
        var maxRow = -1
        var maxCol = -1
        var rowCounter = -1
        var colCounter = -1
        var currentRow = -1

        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType != XmlPullParser.START_TAG) continue
                when (p.name) {
                    "sheetFormatPr" -> {
                        p.attrLocal("defaultRowHeight")?.toFloatOrNull()?.let {
                            if (it > 0f) defaultRowHeightPx = (it * PX_PER_PT).coerceIn(1f, MAX_ROW_PX)
                        }
                        p.attrLocal("defaultColWidth")?.toFloatOrNull()?.let { if (it > 0f) defaultColChars = it }
                        if (p.attrLocal("defaultColWidth") == null) {
                            p.attrLocal("baseColWidth")?.toFloatOrNull()?.let { if (it > 0f) defaultColChars = it }
                        }
                    }
                    "cols" -> parseCols(p, colWidths)
                    "row" -> {
                        currentRow = p.attrLocal("r")?.toIntOrNull()?.minus(1) ?: (rowCounter + 1)
                        rowCounter = currentRow
                        colCounter = -1
                        val hidden = flagOn(p, "hidden")
                        val ht = p.attrLocal("ht")?.toFloatOrNull()
                        if (currentRow in 0 until MAX_GRID_ROWS) {
                            if (hidden) rowHeights[currentRow] = 0f
                            else if (ht != null && ht > 0f) rowHeights[currentRow] = (ht * PX_PER_PT).coerceIn(1f, MAX_ROW_PX)
                            if (rowHeights.containsKey(currentRow) && currentRow > maxRow) maxRow = currentRow
                        }
                    }
                    "c" -> {
                        val cellType = p.attrLocal("t") ?: "n"
                        val style = p.attrLocal("s")?.toIntOrNull() ?: 0
                        val ref = p.attrLocal("r")
                        val col = if (ref != null) XlsxParser.columnIndex(ref) else colCounter + 1
                        colCounter = col.coerceAtLeast(0)
                        val row = if (ref != null) XlsxParser.rowIndex(ref).takeIf { it >= 0 } ?: currentRow else currentRow
                        val startDepth = p.depth
                        var value = ""
                        var formula = ""
                        var inlineText = ""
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
                                                    "rPh", "phoneticPr" -> p.skipCurrentElement()
                                                }
                                            }
                                        }
                                        inlineText = sb.toString()
                                    }
                                    "extLst" -> p.skipCurrentElement()
                                }
                            }
                        }
                        if (row < 0 || col < 0) continue
                        if (row >= MAX_GRID_ROWS || col >= MAX_GRID_COLS) {
                            if (resolveText(cellType, value, formula, inlineText, style, ctx, shared, dateStyles, date1904).isNotEmpty()) truncated = true
                            continue
                        }
                        if (raw.size >= MAX_GRID_CELLS) {
                            truncated = true
                            continue
                        }
                        val text = resolveText(cellType, value, formula, inlineText, style, ctx, shared, dateStyles, date1904)
                        // 无文字且无样式、也无公式的单元格不占内存（保留纯色/边框格、以及之后合并区域里的锚点）
                        if (text.isEmpty() && style == 0) continue
                        raw[SheetGrid.key(row, col)] = RawCell(text, style)
                        if (row > maxRow) maxRow = row
                        if (col > maxCol) maxCol = col
                    }
                    "mergeCell" -> {
                        val ref = p.attrLocal("ref") ?: ""
                        parseRange(ref)?.let { merges.add(it) }
                    }
                    "conditionalFormatting", "dataValidations", "hyperlinks", "drawing", "legacyDrawing",
                    "tableParts", "autoFilter", "extLst", "sheetProtection" -> p.skipCurrentElement()
                }
            }
        }

        if (maxRow < 0 && maxCol < 0) return emptyGrid(name)
        val rowCount = (maxRow + 1).coerceAtLeast(1)
        val colCount = (maxCol + 1).coerceAtLeast(1)

        // 列宽 / 行高
        val colWidthPx = FloatArray(colCount)
        for (c in 0 until colCount) colWidthPx[c] = (colWidths[c] ?: (defaultColChars * CHAR_WIDTH_PX + 5f)).coerceIn(0f, MAX_COL_PX)
        val rowHeightPx = FloatArray(rowCount)
        for (r in 0 until rowCount) rowHeightPx[r] = rowHeights[r] ?: defaultRowHeightPx

        // 合并单元格：锚点记跨度，其余格子记入 covered，并从 raw 中移除（不单独绘制）
        val spanByAnchor = HashMap<Long, IntArray>()  // key → [rowSpan, colSpan]
        val covered = HashSet<Long>()
        for (m in merges) {
            val r1 = m[0].coerceIn(0, rowCount - 1)
            val c1 = m[1].coerceIn(0, colCount - 1)
            val r2 = m[2].coerceIn(r1, rowCount - 1)
            val c2 = m[3].coerceIn(c1, colCount - 1)
            if (r1 == r2 && c1 == c2) continue
            val anchorKey = SheetGrid.key(r1, c1)
            spanByAnchor[anchorKey] = intArrayOf(r2 - r1 + 1, c2 - c1 + 1)
            if (!raw.containsKey(anchorKey)) raw[anchorKey] = RawCell("", 0)
            for (r in r1..r2) for (c in c1..c2) {
                val k = SheetGrid.key(r, c)
                if (k != anchorKey) {
                    covered.add(k)
                    raw.remove(k)
                }
            }
        }

        // 生成最终单元格
        val cells = ArrayList<GridCell>(raw.size)
        val keys = raw.keys.sortedWith(compareBy<Long>({ (it shr 20).toInt() }, { (it and 0xFFFFF).toInt() }))
        for (k in keys) {
            val rc = raw[k] ?: continue
            val row = (k shr 20).toInt()
            val col = (k and 0xFFFFF).toInt()
            val xf = ctx.xf(rc.style)
            val font = ctx.font(xf.fontId)
            val fill = ctx.fill(xf.fillId)
            val border = ctx.border(xf.borderId)
            val span = spanByAnchor[k]
            cells.add(
                GridCell(
                    row = row,
                    col = col,
                    rowSpan = span?.get(0) ?: 1,
                    colSpan = span?.get(1) ?: 1,
                    text = rc.text,
                    fillColor = fill.color,
                    textColor = font.color,
                    fontSizePt = font.sizePt,
                    bold = font.bold,
                    italic = font.italic,
                    underline = font.underline,
                    hAlign = xf.hAlign,
                    vAlign = xf.vAlign,
                    wrap = xf.wrap,
                    borderMask = border.mask,
                    borderColor = border.color
                )
            )
        }
        return SheetGrid(name, colWidthPx, rowHeightPx, cells, covered, showGridLines = true, truncated = truncated)
    }

    private fun parseCols(p: XmlPullParser, out: MutableMap<Int, Float>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> {
                    if (p.name != "col") continue
                    val min = (p.attrLocal("min")?.toIntOrNull() ?: 1) - 1
                    val max = (p.attrLocal("max")?.toIntOrNull() ?: (min + 1)) - 1
                    if (max < 0 || min >= MAX_GRID_COLS) continue
                    val hidden = flagOn(p, "hidden")
                    val custom = flagOn(p, "customWidth")
                    val widthChars = p.attrLocal("width")?.toFloatOrNull()
                    val px = when {
                        hidden -> 0f
                        custom && widthChars != null -> (widthChars * CHAR_WIDTH_PX + 5f).coerceIn(0f, MAX_COL_PX)
                        else -> continue
                    }
                    for (c in min.coerceAtLeast(0)..max.coerceAtMost(MAX_GRID_COLS - 1)) out[c] = px
                }
            }
        }
    }

    /** "A1:C3" → [r1, c1, r2, c2]（0 基） */
    private fun parseRange(ref: String): IntArray? {
        val parts = ref.split(':')
        if (parts.isEmpty()) return null
        val a = parts[0].trim()
        val b = parts.getOrNull(1)?.trim() ?: a
        val c1 = XlsxParser.columnIndex(a)
        val r1 = XlsxParser.rowIndex(a)
        val c2 = XlsxParser.columnIndex(b)
        val r2 = XlsxParser.rowIndex(b)
        if (c1 < 0 || r1 < 0 || c2 < 0 || r2 < 0) return null
        return intArrayOf(minOf(r1, r2), minOf(c1, c2), maxOf(r1, r2), maxOf(c1, c2))
    }

    // ------------------------------------------------------------------ 文本与数字格式

    private fun resolveText(
        cellType: String,
        value: String,
        formula: String,
        inlineText: String,
        style: Int,
        ctx: StyleCtx,
        shared: List<String>,
        dateStyles: BooleanArray,
        date1904: Boolean
    ): String = when (cellType) {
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
                num != null -> formatNumeric(num, ctx.xf(style), ctx.customFormats) ?: value.trim()
                value.isNotBlank() -> value.trim()
                formula.isNotBlank() -> "=" + formula.trim()
                else -> ""
            }
        }
    }

    /**
     * 基础数字格式：只处理纯数字模板（0 / 0.00 / #,##0 / 0.00% 等，含自定义同类模板）；
     * 货币符号、条件段等复杂格式返回 null，由调用方退回原始数值文本。
     */
    internal fun formatNumeric(value: Double, xf: XfInfo, custom: Map<Int, String>): String? {
        if (xf.numFmtId == 0 || value.isNaN() || value.isInfinite()) return null
        val code = custom[xf.numFmtId] ?: BUILTIN_FORMATS[xf.numFmtId] ?: return null
        val positive = code.substringBefore(';')
        val cleaned = positive
            .replace(Regex("\"[^\"]*\""), "")
            .replace(Regex("\\[[^\\]]*\\]"), "")
            .replace(Regex("_.|\\*."), "")
            .replace(Regex("\\\\."), "")
            .trim()
        if (cleaned.isEmpty() || cleaned.equals("General", ignoreCase = true) || cleaned == "@") return null
        if (!Regex("^[#0.,% ]+$").matches(cleaned)) return null
        val percent = cleaned.contains('%')
        val decimals = Regex("\\.([0#]+)").find(cleaned)?.groupValues?.get(1)?.length ?: 0
        val grouping = cleaned.contains("#,##")
        val fmt = DecimalFormat().apply {
            isGroupingUsed = grouping
            minimumFractionDigits = decimals
            maximumFractionDigits = decimals
        }
        val text = fmt.format(if (percent) value * 100.0 else value)
        return if (percent) "$text%" else text
    }

    /** 供测试：读取样张并生成网格列表的便捷入口（与 XlsxParser 内部走同一套逻辑） */
    fun parseAll(file: java.io.File): List<SheetGrid> {
        ZipFile(file).use { zip ->
            val shared = readSharedStrings(zip)
            val dateStyles = readDateStyles(zip)
            val ctx = readStyles(zip)
            val rels = Ooxml.readRelationships(zip, "xl/_rels/workbook.xml.rels", "xl")
            val refs = readSheetRefs(zip)
            val out = ArrayList<SheetGrid>()
            for ((idx, ref) in refs.withIndex()) {
                val target = rels[ref.second]?.takeIf { !it.external }?.target ?: "xl/worksheets/sheet${idx + 1}.xml"
                out.add(parseSheet(zip, target, ref.first, ctx, shared, dateStyles, false))
            }
            return out
        }
    }

    private fun readSharedStrings(zip: ZipFile): List<String> {
        val entry = zip.getEntry("xl/sharedStrings.xml") ?: return emptyList()
        val list = ArrayList<String>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT && list.size < 300_000) {
                if (p.isStart("si")) {
                    val d = p.depth
                    val sb = StringBuilder()
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == d) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "t" -> sb.append(p.readElementText())
                                "rPh", "phoneticPr" -> p.skipCurrentElement()
                            }
                        }
                    }
                    list.add(sb.toString())
                }
            }
        }
        return list
    }

    /** 与 XlsxParser 相同的日期格式判定（复用其自定义格式表；内置 14–22 / 45–47） */
    private fun readDateStyles(zip: ZipFile): BooleanArray {
        val entry = zip.getEntry("xl/styles.xml") ?: return BooleanArray(0)
        val custom = HashMap<Int, String>()
        val xfFormats = ArrayList<Int>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            var inCellXfs = false
            var xfsDepth = 0
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "numFmt" -> {
                            val id = p.attrLocal("numFmtId")?.toIntOrNull()
                            val code = p.attrLocal("formatCode")
                            if (id != null && code != null) custom[id] = code
                        }
                        "cellXfs" -> {
                            inCellXfs = true
                            xfsDepth = p.depth
                        }
                        "xf" -> if (inCellXfs) xfFormats.add(p.attrLocal("numFmtId")?.toIntOrNull() ?: 0)
                    }
                    XmlPullParser.END_TAG -> if (inCellXfs && p.depth == xfsDepth && p.name == "cellXfs") inCellXfs = false
                }
            }
        }
        return BooleanArray(xfFormats.size) { isDateFmt(xfFormats[it], custom) }
    }

    private fun isDateFmt(numFmtId: Int, custom: Map<Int, String>): Boolean {
        if (numFmtId in 14..22 || numFmtId in 45..47) return true
        val code = custom[numFmtId] ?: return false
        var s = code
        s = s.replace(Regex("\"[^\"]*\""), "")
        s = s.replace(Regex("\\\\."), "")
        s = s.replace(Regex("\\[[^\\]]*\\]"), "")
        s = s.replace(Regex("_.|\\*."), "")
        val lower = s.lowercase()
        if (Regex("[ydhs]").containsMatchIn(lower)) return true
        return lower.contains('m') && (lower.contains('/') || lower.contains('-') || lower.contains(':'))
    }

    private fun readSheetRefs(zip: ZipFile): List<Pair<String, String>> {
        val entry = zip.getEntry("xl/workbook.xml") ?: return emptyList()
        val refs = ArrayList<Pair<String, String>>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "sheet") {
                    val nm = p.attrLocal("name") ?: "Sheet${refs.size + 1}"
                    val rid = p.attrLocal("id") ?: p.attrLocal("sheetId") ?: ""
                    refs.add(nm to rid)
                }
            }
        }
        return refs
    }
}