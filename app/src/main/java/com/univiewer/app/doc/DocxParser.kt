package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.TableCell
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.util.zip.ZipFile

/**
 * DOCX（WordprocessingML）解析器：
 * - 保留标题层级（基于 pStyle / 样式名 / outlineLvl）、加粗/斜体/下划线/删除线/上下标；
 * - 支持列表项、引用、表格与内嵌图片（PNG/JPEG/GIF/BMP/WebP）；
 * - 不依赖 Apache POI，直接流式解析 word/document.xml。
 */
object DocxParser {

    private data class StyleInfo(val id: String, val name: String, val basedOn: String?, val outlineLevel: Int?)

    fun parse(file: File, mediaDir: File): StructuredDoc {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("word/document.xml")
                ?: throw DocumentParseException("不是有效的 DOCX 文档：缺少 word/document.xml")
            val rels = Ooxml.readRelationships(zip, "word/_rels/document.xml.rels", "word")
            val styles = readStyles(zip)
            val media = MediaSink(mediaDir)
            val blocks = ArrayList<DocBlock>()
            val parser = XmlParsers.newParser()
            zip.getInputStream(entry).buffered().use { ins ->
                parser.setInput(ins, null)
                // 定位 <w:body>
                while (true) {
                    val ev = parser.next()
                    if (ev == XmlPullParser.END_DOCUMENT) throw DocumentParseException("DOCX 正文为空或已损坏")
                    if (ev == XmlPullParser.START_TAG && parser.name == "body" && parser.nsContains("wordprocessingml")) break
                }
                val bodyDepth = parser.depth
                var guard = 0
                while (guard++ < 2_000_000) {
                    val ev = parser.next()
                    if (ev == XmlPullParser.END_DOCUMENT) break
                    if (ev == XmlPullParser.END_TAG && parser.depth < bodyDepth) break
                    if (ev == XmlPullParser.START_TAG) {
                        when {
                            parser.name == "p" && parser.nsContains("wordprocessingml") ->
                                parseParagraph(parser, rels, styles, media, zip, blocks)
                            parser.name == "tbl" && parser.nsContains("wordprocessingml") ->
                                parseTable(parser, blocks)
                            parser.name == "Fallback" || parser.name == "AlternateContent" -> {
                                // AlternateContent 的 Fallback 与 Choice 可能包含同一张图/同一个文本框，跳过 Fallback 避免重复
                                if (parser.name == "Fallback") parser.skipCurrentElement()
                            }
                        }
                    }
                    if (blocks.size > 40_000) break
                }
            }
            val core = Ooxml.readCoreProps(zip)
            if (blocks.isEmpty()) {
                blocks.add(DocBlock.Paragraph(listOf(Span("（文档正文为空）"))))
            }
            // 原版式模型与重排模型并行解析：失败时返回 null，界面自动退回文字重排视图
            val canvas = runCatching { DocxCanvas.parse(zip, rels, media) }.getOrNull()
            return StructuredDoc(
                FileKind.DOCX,
                title = core.title,
                author = core.creator,
                blocks = blocks,
                wordCanvas = canvas
            )
        }
    }

    // ------------------------------------------------------------------ styles

    private fun readStyles(zip: ZipFile): Map<String, StyleInfo> {
        val xml = ZipSupport.readEntryText(zip, "word/styles.xml") ?: return emptyMap()
        val map = HashMap<String, StyleInfo>()
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.isStart("style", "wordprocessingml")) {
                val id = p.attrLocal("styleId") ?: continue
                val startDepth = p.depth
                var name = ""
                var basedOn: String? = null
                var outline: Int? = null
                loop@ while (true) {
                    when (p.next()) {
                        XmlPullParser.END_DOCUMENT -> break@loop
                        XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                        XmlPullParser.START_TAG -> when {
                            p.name == "name" && p.nsContains("wordprocessingml") -> name = p.attrLocal("val") ?: ""
                            p.name == "basedOn" && p.nsContains("wordprocessingml") -> basedOn = p.attrLocal("val")
                            p.name == "outlineLvl" -> p.attrLocal("val")?.toIntOrNull()?.let { outline = it }
                        }
                    }
                }
                map[id] = StyleInfo(id, name, basedOn, outline)
            }
        }
        return map
    }

    private fun resolveHeadingLevel(styleId: String, directOutline: Int?, styles: Map<String, StyleInfo>): Int {
        if (directOutline != null) return if (directOutline in 0..5) directOutline + 1 else 0
        var cur = styles[styleId]
        var depth = 0
        while (cur != null && depth < 6) {
            val name = cur.name.trim().lowercase()
            Regex("^(?:heading|标题)\\s*([1-6])$").find(name)?.let { return it.groupValues[1].toInt() }
            if (cur.outlineLevel != null) return if (cur.outlineLevel in 0..5) cur.outlineLevel + 1 else 0
            if (name == "title" || name == "标题") return 1
            if (name == "subtitle" || name == "副标题") return 2
            cur = cur.basedOn?.let { styles[it] }
            depth++
        }
        Regex("(?i)^heading\\s*([1-6])$").find(styleId)?.let { return it.groupValues[1].toInt() }
        return 0
    }

    private fun isQuoteStyle(styleId: String, styles: Map<String, StyleInfo>): Boolean {
        var cur = styles[styleId]
        var depth = 0
        while (cur != null && depth < 4) {
            val n = (cur.name + " " + cur.id).lowercase()
            if (n.contains("quote") || n.contains("引用") || n.contains("blocktext")) return true
            cur = cur.basedOn?.let { styles[it] }
            depth++
        }
        return false
    }

    /** 部分文档（如 python-docx、WPS 导出的模板）只用段落样式表达列表，没有直接的 numPr。 */
    private fun isListStyle(styleId: String, styles: Map<String, StyleInfo>): Boolean {
        if (styleId.isBlank()) return false
        var cur = styles[styleId]
        var depth = 0
        while (cur != null && depth < 4) {
            val n = (cur.name + " " + cur.id).lowercase()
                .replace(Regex("[\\s_\\-]+"), " ")
                .trim()
            if (n.contains("list bullet") || n.contains("list number") || n.contains("listbullet") ||
                n.contains("listnumber") || n.contains("列表编号") || n.contains("列表项目") ||
                n.contains("项目符号") || n == "list paragraph" || n == "listparagraph" || n == "列表段落"
            ) return true
            cur = cur.basedOn?.let { styles[it] }
            depth++
        }
        val id = styleId.lowercase()
        return id.startsWith("listbullet") || id.startsWith("listnumber")
    }

    // ------------------------------------------------------------------ paragraph

    private fun isOn(p: XmlPullParser): Boolean {
        val v = p.attrLocal("val")?.lowercase()
        return v == null || (v != "0" && v != "false" && v != "off" && v != "none")
    }

    private fun parseParagraph(
        p: XmlPullParser,
        rels: Map<String, Relationship>,
        styles: Map<String, StyleInfo>,
        media: MediaSink,
        zip: ZipFile,
        blocks: MutableList<DocBlock>
    ) {
        val startDepth = p.depth
        var styleId = ""
        var isList = false
        var listLevel = 0
        var directOutline: Int? = null
        var pageBreak = false
        val spans = ArrayList<Span>()
        val imageIds = ArrayList<String>()

        // 当前 run 的字符格式
        var rBold = false
        var rItalic = false
        var rUnderline = false
        var rStrike = false
        var rVert: String? = null

        fun currentSpan(text: String): Span = Span(
            text = text,
            bold = rBold, italic = rItalic, underline = rUnderline, strike = rStrike,
            superscript = rVert == "superscript", subscript = rVert == "subscript"
        )

        overrideLoop@ while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == startDepth) break
            if (ev != XmlPullParser.START_TAG) continue
            val ns = p.namespace
            val isW = ns?.contains("wordprocessingml") == true
            when {
                isW && p.name == "pPr" -> {
                    val ppDepth = p.depth
                    while (true) {
                        val e = p.next()
                        if (e == XmlPullParser.END_DOCUMENT) break@overrideLoop
                        if (e == XmlPullParser.END_TAG && p.depth == ppDepth) break
                        if (e == XmlPullParser.START_TAG) {
                            when {
                                p.name == "pStyle" -> styleId = p.attrLocal("val") ?: ""
                                p.name == "outlineLvl" -> directOutline = p.attrLocal("val")?.toIntOrNull()
                                p.name == "numPr" -> {
                                    isList = true
                                    val numDepth = p.depth
                                    while (true) {
                                        val ne = p.next()
                                        if (ne == XmlPullParser.END_DOCUMENT) break@overrideLoop
                                        if (ne == XmlPullParser.END_TAG && p.depth == numDepth) break
                                        if (ne == XmlPullParser.START_TAG && p.name == "ilvl") {
                                            listLevel = (p.attrLocal("val")?.toIntOrNull() ?: 0).coerceIn(0, 6)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                isW && p.name == "r" -> {
                    rBold = false; rItalic = false; rUnderline = false; rStrike = false; rVert = null
                }
                isW && p.name == "rPr" -> {
                    val rpDepth = p.depth
                    while (true) {
                        val e = p.next()
                        if (e == XmlPullParser.END_DOCUMENT) break@overrideLoop
                        if (e == XmlPullParser.END_TAG && p.depth == rpDepth) break
                        if (e == XmlPullParser.START_TAG && p.nsContains("wordprocessingml")) {
                            when (p.name) {
                                "b" -> rBold = isOn(p)
                                "i" -> rItalic = isOn(p)
                                "u" -> rUnderline = isOn(p)
                                "strike", "dstrike" -> rStrike = isOn(p)
                                "vertAlign" -> rVert = p.attrLocal("val")?.lowercase()
                            }
                        }
                    }
                }
                isW && p.name == "t" -> {
                    val t = p.readElementText()
                    if (t.isNotEmpty()) spans.add(currentSpan(t))
                }
                isW && p.name == "tab" -> spans.add(currentSpan("\t"))
                isW && p.name == "br" -> {
                    if ((p.attrLocal("type") ?: "").lowercase() == "page") pageBreak = true
                    spans.add(currentSpan("\n"))
                }
                isW && p.name == "cr" -> spans.add(currentSpan("\n"))
                p.name == "drawing" -> collectDrawingImages(p, imageIds)
                p.name == "pict" -> collectDrawingImages(p, imageIds)
                // mc:AlternateContent 的 Choice 分支正常向下遍历；Fallback 里是兼容用的重复内容，直接跳过
                p.name == "Fallback" -> p.skipCurrentElement()
            }
        }

        val cleaned = DocBuilder.trimSpans(spans)
        if (cleaned.isNotEmpty()) {
            val headingLevel = resolveHeadingLevel(styleId, directOutline, styles)
            when {
                headingLevel > 0 -> DocBuilder.heading(headingLevel, cleaned)?.let { blocks.add(it) }
                isQuoteStyle(styleId, styles) -> DocBuilder.paragraph(cleaned, ParagraphStyle.QUOTE)?.let { blocks.add(it) }
                isList || isListStyle(styleId, styles) -> DocBuilder.paragraph(cleaned, ParagraphStyle.LIST_ITEM, listLevel)?.let { blocks.add(it) }
                else -> DocBuilder.paragraph(cleaned)?.let { blocks.add(it) }
            }
        }
        for (id in imageIds.distinct()) {
            val rel = rels[id] ?: continue
            if (rel.external) continue
            val saved = media.extract(zip, rel.target) ?: continue
            blocks.add(DocBlock.Image(saved))
        }
        if (pageBreak && cleaned.isEmpty() && imageIds.isEmpty() && blocks.isNotEmpty()) {
            blocks.add(DocBlock.Divider(pageBreak = true))
        }
    }

    /** 遍历 drawing / pict 子树，收集 a:blip 的 r:embed 与 v:imagedata 的 r:id；不进入 Fallback 分支。 */
    private fun collectDrawingImages(p: XmlPullParser, out: MutableList<String>) {
        val startDepth = p.depth
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return
                XmlPullParser.START_TAG -> when (p.name) {
                    "Fallback" -> p.skipCurrentElement()
                    "blip" -> {
                        val id = p.attrLocal("embed") ?: p.attrLocal("link")
                        if (id != null) out.add(id)
                    }
                    "imagedata" -> {
                        val id = p.attrLocal("id") ?: p.attrLocal("embed")
                        if (id != null) out.add(id)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ table

    private fun parseTable(p: XmlPullParser, blocks: MutableList<DocBlock>) {
        val startDepth = p.depth
        val rows = ArrayList<List<TableCell>>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> if (p.name == "tr" && p.nsContains("wordprocessingml")) {
                    if (rows.size < 400) rows.add(parseTableRow(p))
                }
            }
        }
        val nonEmpty = rows.filter { row -> row.any { !it.isBlank } }.map { row -> if (row.size > 20) row.take(20) else row }
        if (nonEmpty.isNotEmpty()) {
            blocks.add(DocBlock.Table(nonEmpty, headerRow = nonEmpty.size >= 2))
        }
    }

    private fun parseTableRow(p: XmlPullParser): List<TableCell> {
        val startDepth = p.depth
        val cells = ArrayList<TableCell>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return cells
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return cells
                XmlPullParser.START_TAG -> if (p.name == "tc" && p.nsContains("wordprocessingml")) {
                    cells.add(parseTableCell(p))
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
                    p.name == "p" && p.nsContains("wordprocessingml") -> {
                        val text = readCellParagraphText(p).trim()
                        if (text.isNotEmpty()) paragraphs.add(text)
                    }
                    p.name == "tbl" -> p.skipCurrentElement()
                }
            }
        }
        val text = paragraphs.joinToString("\n")
        return TableCell(if (text.isEmpty()) emptyList() else listOf(Span(text)))
    }

    private fun readCellParagraphText(p: XmlPullParser): String {
        val startDepth = p.depth
        val sb = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return sb.toString()
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return sb.toString()
                XmlPullParser.START_TAG -> when {
                    p.nsContains("wordprocessingml") && p.name == "t" -> sb.append(p.readElementText())
                    p.nsContains("wordprocessingml") && p.name == "tab" -> sb.append('\t')
                    p.nsContains("wordprocessingml") && (p.name == "br" || p.name == "cr") -> sb.append('\n')
                    p.name == "drawing" || p.name == "pict" || p.name == "Fallback" -> p.skipCurrentElement()
                }
            }
        }
    }
}