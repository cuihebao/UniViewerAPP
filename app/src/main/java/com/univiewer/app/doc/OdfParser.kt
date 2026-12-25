package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.SheetData
import com.univiewer.app.model.SlideData
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.TableCell
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile

/**
 * OpenDocument 解析器（ODT / ODS / ODP，均为 ZIP + content.xml）：
 * - ODT：标题、段落、列表、引用、表格与图片；
 * - ODS：多工作表、重复行列、字符串/数值/日期/布尔/公式；
 * - ODP：逐页提取文本、列表、图片与表格。
 */
object OdfParser {

    private const val MAX_ROWS = 2000
    private const val MAX_COLS = 80
    private const val MAX_SHEETS = 24
    private const val MAX_SLIDES = 200

    fun parse(file: File, kind: FileKind, mediaDir: File): StructuredDoc {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("content.xml")
                ?: throw DocumentParseException("不是有效的 OpenDocument 文件：缺少 content.xml（若为模板/平铺 XML 格式暂不支持）")
            val meta = readMeta(zip)
            val media = MediaSink(mediaDir)
            val doc = when (kind) {
                FileKind.ODT -> parseText(zip, entry, media)
                FileKind.ODS -> parseSpreadsheet(zip, entry)
                FileKind.ODP -> parsePresentation(zip, entry, media)
                else -> throw DocumentParseException("不支持的 OpenDocument 类型")
            }
            return doc.copy(title = meta.first, author = meta.second)
        }
    }

    private fun readMeta(zip: ZipFile): Pair<String?, String?> {
        val xml = ZipSupport.readEntryText(zip, "meta.xml") ?: return null to null
        var title: String? = null
        var creator: String? = null
        val p = XmlParsers.newParser()
        p.setInput(java.io.StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG) {
                when (p.name) {
                    "title" -> if (title == null) title = p.readElementText().trim().takeIf { it.isNotEmpty() }
                    "creator" -> if (creator == null) creator = p.readElementText().trim().takeIf { it.isNotEmpty() }
                }
            }
        }
        return title to creator
    }

    // ------------------------------------------------------------------ ODT

    private fun parseText(zip: ZipFile, entry: java.util.zip.ZipEntry, media: MediaSink): StructuredDoc {
        val blocks = ArrayList<DocBlock>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.name == "text" && p.nsContains("office")) break
            }
            val bodyDepth = p.depth
            var listDepth = 0
            var inListItem = false
            while (true) {
                val ev = p.next()
                if (ev == XmlPullParser.END_DOCUMENT) break
                if (ev == XmlPullParser.END_TAG && p.depth == bodyDepth) break
                if (ev == XmlPullParser.START_TAG) {
                    if (p.nsContains("text")) {
                        when (p.name) {
                            "list" -> listDepth = (listDepth + 1).coerceAtMost(5)
                            "list-item" -> inListItem = true
                            "h" -> {
                                val level = p.attrLocal("outline-level")?.toIntOrNull() ?: 1
                                val text = readFormattedText(p)
                                DocBuilder.heading(level, listOf(Span(text)))?.let { blocks.add(it) }
                            }
                            "p" -> {
                                val hrefs = ArrayList<String>()
                                val text = readFormattedText(p, hrefs)
                                val style = if (inListItem) ParagraphStyle.LIST_ITEM else ParagraphStyle.NORMAL
                                DocBuilder.paragraph(listOf(Span(text)), style, if (inListItem) (listDepth - 1).coerceAtLeast(0) else 0)?.let { blocks.add(it) }
                                for (href in hrefs.distinct()) {
                                    val path = ZipSupport.resolvePath("", href)
                                    media.extract(zip, path)?.let { blocks.add(DocBlock.Image(it)) }
                                }
                            }
                        }
                    } else if (p.nsContains("table") && p.name == "table") {
                        val table = parseTable(p) ?: continue
                        blocks.add(table)
                    } else if (p.name == "image") {
                        val href = p.attrLocal("href")
                        if (!href.isNullOrBlank()) {
                            val path = ZipSupport.resolvePath("", href)
                            media.extract(zip, path)?.let { blocks.add(DocBlock.Image(it)) }
                        }
                    } else if (p.name == "tracked-changes" || p.name == "sequence-decls" || p.name == "forms") {
                        p.skipCurrentElement()
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    if (p.nsContains("text")) {
                        when (p.name) {
                            "list" -> listDepth = (listDepth - 1).coerceAtLeast(0)
                            "list-item" -> inListItem = false
                        }
                    }
                }
                if (blocks.size > 40_000) break
            }
        }
        if (blocks.isEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span("（文档正文为空）"))))
        return StructuredDoc(FileKind.ODT, blocks = blocks)
    }

    /** 读取当前 text:p / text:h 元素内的文本与常见空白元素；返回时位于对应 END_TAG。图片 href 收集到 imageHrefs。 */
    private fun readFormattedText(p: XmlPullParser, imageHrefs: MutableList<String>? = null): String {
        val startDepth = p.depth
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return sb.toString()
                XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(p.text ?: "")
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return sb.toString()
                XmlPullParser.START_TAG -> {
                    if (p.nsContains("text")) {
                        when (p.name) {
                            "s" -> {
                                val c = (p.attrLocal("c")?.toIntOrNull() ?: 1).coerceIn(1, 100)
                                repeat(c) { sb.append(' ') }
                            }
                            "tab" -> sb.append('\t')
                            "line-break" -> sb.append('\n')
                        }
                    } else if (p.name == "annotation") {
                        p.skipCurrentElement()
                    } else if (p.name == "image") {
                        val href = p.attrLocal("href")
                        if (!href.isNullOrBlank()) imageHrefs?.add(href)
                    }
                }
            }
        }
    }

    /** 解析 ODF 表格；调用时位于 <table:table> 的 START_TAG，返回时位于其 END_TAG。 */
    private fun parseTable(p: XmlPullParser): DocBlock.Table? {
        val startDepth = p.depth
        val rows = ArrayList<List<TableCell>>()
        var truncated = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    p.nsContains("table") && p.name == "table-row" -> {
                        val repeat = parseRepeat(p.attrLocal("number-rows-repeated"))
                        val row = parseTableRow(p, truncated)
                        val allBlank = row.all { cell -> cell.spans.joinToString("") { it.text }.isBlank() }
                        val times = minOf(repeat, MAX_ROWS - rows.size)
                        if (!allBlank && repeat > 0) {
                            if (rows.size + repeat > MAX_ROWS) truncated = true
                            repeat(times.coerceAtLeast(0)) { rows.add(row) }
                        }
                    }
                    p.name == "table-header-rows" -> { /* 容器，继续向下读取行 */ }
                    p.nsContains("table") && (p.name == "table-rows" || p.name == "table-row-group" || p.name == "table-header-rows") -> {}
                }
            }
        }
        val nonEmpty = rows.filter { row -> row.any { cell -> cell.spans.joinToString("") { it.text }.isNotBlank() } }.map { if (it.size > 20) it.take(20) else it }
        return if (nonEmpty.isEmpty()) null else DocBlock.Table(nonEmpty.take(300), headerRow = nonEmpty.size >= 2)
    }

    private fun parseTableRow(p: XmlPullParser, truncatedFlag: Boolean): List<TableCell> {
        val startDepth = p.depth
        val cells = ArrayList<TableCell>()
        var truncated = truncatedFlag
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return cells
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return cells
                XmlPullParser.START_TAG -> if (p.nsContains("table") && (p.name == "table-cell" || p.name == "covered-table-cell")) {
                    val repeat = parseRepeat(p.attrLocal("number-columns-repeated"))
                    val cell = parseTableCell(p)
                    val times = minOf(repeat, (20 - cells.size).coerceAtLeast(0))
                    repeat(times) { cells.add(cell) }
                }
            }
        }
    }

    private fun parseTableCell(p: XmlPullParser): TableCell {
        val startDepth = p.depth
        val paragraphs = ArrayList<String>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    p.nsContains("text") && (p.name == "p" || p.name == "h") -> {
                        val t = readFormattedText(p).trim()
                        if (t.isNotEmpty()) paragraphs.add(t)
                    }
                    p.name == "annotation" -> p.skipCurrentElement()
                    p.nsContains("table") && p.name == "table" -> p.skipCurrentElement()
                }
            }
        }
        val text = paragraphs.joinToString("\n")
        return TableCell(if (text.isEmpty()) emptyList() else listOf(Span(text)))
    }

    // ------------------------------------------------------------------ ODS

    private fun parseSpreadsheet(zip: ZipFile, entry: java.util.zip.ZipEntry): StructuredDoc {
        val sheets = ArrayList<SheetData>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG && p.nsContains("table") && p.name == "table") {
                    val sheet = parseSheet(p)
                    if (sheets.size < MAX_SHEETS) sheets.add(sheet) else break
                }
            }
        }
        if (sheets.isEmpty()) sheets.add(SheetData("Sheet1", emptyList(), 0))
        return StructuredDoc(FileKind.ODS, sheets = sheets)
    }

    private fun parseSheet(p: XmlPullParser): SheetData {
        val startDepth = p.depth
        val name = (p.attrLocal("name") ?: "Sheet").trim().ifEmpty { "Sheet" }
        val rawRows = ArrayList<List<String>>()
        var truncated = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> if (p.nsContains("table") && p.name == "table-row") {
                    val repeat = parseRepeat(p.attrLocal("number-rows-repeated"))
                    val row = parseSheetRow(p, MAX_COLS).first
                    if (row.any { it.isNotEmpty() }) {
                        val canAdd = (MAX_ROWS - rawRows.size).coerceAtLeast(0)
                        if (repeat > canAdd) truncated = true
                        repeat(minOf(repeat, canAdd).coerceAtLeast(0)) { rawRows.add(row) }
                    }
                }
            }
        }
        var minCol = Int.MAX_VALUE
        var maxCol = -1
        for (row in rawRows) {
            for (c in row.indices) {
                if (row[c].isNotEmpty()) {
                    if (c < minCol) minCol = c
                    if (c > maxCol) maxCol = c
                }
            }
        }
        if (maxCol < 0) return SheetData(name, emptyList(), 0, truncated)
        val colCount = maxCol - minCol + 1
        val rows = rawRows.map { row ->
            ArrayList<String>(colCount).apply {
                for (c in minCol..maxCol) add(row.getOrElse(c) { "" })
            }
        }
        return SheetData(name, rows, colCount, truncated)
    }

    private fun parseSheetRow(p: XmlPullParser, maxCols: Int): Pair<List<String>, Boolean> {
        val startDepth = p.depth
        val out = ArrayList<String>()
        var truncated = false
        var pendingEmpty = 0
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return out to truncated
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return out to truncated
                XmlPullParser.START_TAG -> if (p.nsContains("table") && (p.name == "table-cell" || p.name == "covered-table-cell")) {
                    val repeat = parseRepeat(p.attrLocal("number-columns-repeated"))
                    val text = parseSheetCell(p)
                    val room = (maxCols - out.size).coerceAtLeast(0)
                    if (text.isNotEmpty()) {
                        val empties = minOf(pendingEmpty, room)
                        repeat(empties) { out.add("") }
                        pendingEmpty = 0
                        val canAdd = (maxCols - out.size).coerceAtLeast(0)
                        if (repeat > canAdd) truncated = true
                        repeat(minOf(repeat, canAdd).coerceAtLeast(0)) { out.add(text) }
                    } else {
                        // 行首/中间的空单元格先挂起，只有后面还有非空单元格时才补进结果，避免整行空单元格撑大内存
                        if (pendingEmpty + repeat > room) truncated = true
                        pendingEmpty = minOf(room, pendingEmpty + repeat)
                    }
                }
            }
        }
    }

    private fun parseSheetCell(p: XmlPullParser): String {
        val startDepth = p.depth
        val valueType = p.attrLocal("value-type") ?: ""
        val rawValue = p.attrLocal("value") ?: p.attrLocal("date-value") ?: p.attrLocal("boolean-value") ?: p.attrLocal("string-value")
        val formula = p.attrLocal("formula")
        val paragraphs = ArrayList<String>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    p.nsContains("text") && p.name == "p" -> readFormattedText(p).trim().takeIf { it.isNotEmpty() }?.let { paragraphs.add(it) }
                    p.name == "annotation" -> p.skipCurrentElement()
                    p.nsContains("table") && p.name == "table" -> p.skipCurrentElement()
                }
            }
        }
        if (paragraphs.isNotEmpty()) return paragraphs.joinToString("\n")
        val f = formula?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            val eq = raw.indexOf(":=")
            "=" + if (eq >= 0) raw.substring(eq + 2) else raw.removePrefix("=")
        }
        return when {
            valueType == "boolean" -> if (rawValue == "true") "TRUE" else "FALSE"
            !rawValue.isNullOrBlank() -> rawValue
            f != null -> f
            else -> ""
        }
    }

    // ------------------------------------------------------------------ ODP

    private fun parsePresentation(zip: ZipFile, entry: java.util.zip.ZipEntry, media: MediaSink): StructuredDoc {
        val slides = ArrayList<SlideData>()
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.isStart("page", "drawing")) {
                    if (slides.size >= MAX_SLIDES) break
                    slides.add(parsePage(p, zip, media, slides.size + 1))
                }
            }
        }
        if (slides.isEmpty()) throw DocumentParseException("ODP 中没有找到幻灯片")
        return StructuredDoc(FileKind.ODP, slides = slides)
    }

    private fun parsePage(p: XmlPullParser, zip: ZipFile, media: MediaSink, number: Int): SlideData {
        val startDepth = p.depth
        val pageName = p.attrLocal("name")?.trim().takeIf { !it.isNullOrEmpty() }
        val blocks = ArrayList<DocBlock>()
        var listDepth = 0
        var inListItem = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == startDepth) break
            if (ev == XmlPullParser.START_TAG) {
                when {
                    p.nsContains("text") && p.name == "list" -> listDepth = (listDepth + 1).coerceAtMost(5)
                    p.nsContains("text") && p.name == "list-item" -> inListItem = true
                    p.nsContains("text") && p.name == "h" -> {
                        val level = p.attrLocal("outline-level")?.toIntOrNull() ?: 1
                        val t = readFormattedText(p)
                        // 页面上的大标题通常是 h，保留为 Heading
                        DocBuilder.heading(level.coerceIn(1, 3), listOf(Span(t)))?.let { blocks.add(it) }
                    }
                    p.nsContains("text") && p.name == "p" -> {
                        val text = readFormattedText(p)
                        val style = if (inListItem) ParagraphStyle.LIST_ITEM else ParagraphStyle.NORMAL
                        DocBuilder.paragraph(listOf(Span(text)), style, if (inListItem) (listDepth - 1).coerceAtLeast(0) else 0)?.let { blocks.add(it) }
                    }
                    p.nsContains("table") && p.name == "table" -> parseTable(p)?.let { blocks.add(it) }
                    p.name == "image" -> {
                        val href = p.attrLocal("href")
                        if (!href.isNullOrBlank()) {
                            val path = ZipSupport.resolvePath("", href)
                            media.extract(zip, path)?.let { blocks.add(DocBlock.Image(it)) }
                        }
                    }
                    p.name == "notes" -> p.skipCurrentElement()
                }
            } else if (ev == XmlPullParser.END_TAG && p.nsContains("text")) {
                when (p.name) {
                    "list" -> listDepth = (listDepth - 1).coerceAtLeast(0)
                    "list-item" -> inListItem = false
                }
            }
            if (blocks.size > 500) break
        }
        // 标题：优先第一个 Heading；否则第一个普通段落；都没有时用页面名
        val heading = blocks.firstOrNull { it is DocBlock.Heading } as? DocBlock.Heading
        var title: String? = heading?.spans?.joinToString("") { it.text }?.takeIf { it.isNotBlank() }
        if (title != null) {
            // 从正文中移除作为标题的 Heading，避免在卡片中重复显示
            if (heading != null) blocks.remove(heading)
        } else {
            val firstPara = blocks.firstOrNull { it is DocBlock.Paragraph && it.style == ParagraphStyle.NORMAL } as? DocBlock.Paragraph
            if (firstPara != null) {
                val t = firstPara.spans.joinToString("") { it.text }
                if (t.length <= 80) {
                    title = t.replace('\n', ' ').trim()
                    blocks.remove(firstPara)
                }
            }
        }
        if (title == null) title = pageName
        return SlideData(number, title, blocks)
    }

    private fun parseRepeat(raw: String?): Int {
        val v = raw?.toIntOrNull() ?: return 1
        return v.coerceIn(0, 100_000)
    }
}