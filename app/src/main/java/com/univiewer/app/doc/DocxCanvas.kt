package com.univiewer.app.doc

import com.univiewer.app.model.GridBorders
import com.univiewer.app.model.WordAlign
import com.univiewer.app.model.WordBlock
import com.univiewer.app.model.WordCanvas
import com.univiewer.app.model.WordParagraph
import com.univiewer.app.model.WordRun
import com.univiewer.app.model.WordTable
import com.univiewer.app.model.WordTableCell
import com.univiewer.app.model.WordTableRow
import com.univiewer.app.model.WordVAlign
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.zip.ZipFile

/**
 * DOCX 原版式解析（与 [DocxParser] 的文字重排并行，互不影响）：
 * - styles.xml：docDefaults、段落/字符/表格样式的 basedOn 继承链（对齐、缩进、段前后距、行距、字号/粗斜体/下划线/删除线/颜色/高亮）；
 * - numbering.xml：项目符号与编号列表（lvl 的 numFmt / lvlText / ind left+hanging）；
 * - document.xml：页面尺寸（pgSz）与页边距（pgMar）、段落（pStyle / jc / ind / spacing / numPr / pageBreakBefore / shd）、
 *   run（sz 半磅 / b / i / u / strike / color / highlight / shd）、分页符（br type=page）、分节符（pPr/sectPr）、
 *   表格（tblStyle 边框 / jc / tblGrid / trHeight / tblHeader / gridSpan / vMerge / tcBorders / shd / vAlign）、
 *   内嵌图片（wp:extent EMU → pt + a:blip r:embed，VML pict 的 style 尺寸兜底）。
 * 单位统一为 pt（twip = 1/20 pt，EMU = 1/12700 pt）；渲染层按页宽等比换算并逐页排版。
 */
object DocxCanvas {

    private const val TWIP_PER_PT = 20f
    private const val EMU_PER_PT = 12700f
    private const val MAX_BLOCKS = 20_000
    private const val MAX_TABLE_ROWS = 400
    private const val MAX_TABLE_COLS = 64
    private const val DEFAULT_BORDER_ARGB = 0xFF808080.toInt()

    private val HIGHLIGHT_COLORS = mapOf(
        "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
        "magenta" to 0xFFFF00FF.toInt(), "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(),
        "darkblue" to 0xFF000080.toInt(), "darkred" to 0xFF800000.toInt(), "darkgreen" to 0xFF008000.toInt(),
        "darkcyan" to 0xFF008080.toInt(), "darkmagenta" to 0xFF800080.toInt(), "darkyellow" to 0xFF808000.toInt(),
        "darkgray" to 0xFF808080.toInt(), "lightgray" to 0xFFC0C0C0.toInt(), "black" to 0xFF000000.toInt(),
        "white" to 0xFFFFFFFF.toInt()
    )

    // ------------------------------------------------------------------ 属性模型

    private data class LineSpec(val rule: String, val multiple: Float, val exactPt: Float)

    private data class RunProps(
        val sizePt: Float? = null,
        val bold: Boolean? = null,
        val italic: Boolean? = null,
        val underline: Boolean? = null,
        val strike: Boolean? = null,
        val color: Int? = null,
        val highlight: Int? = null,
        val hidden: Boolean? = null
    ) {
        fun over(base: RunProps) = RunProps(
            sizePt = sizePt ?: base.sizePt,
            bold = bold ?: base.bold,
            italic = italic ?: base.italic,
            underline = underline ?: base.underline,
            strike = strike ?: base.strike,
            color = color ?: base.color,
            highlight = highlight ?: base.highlight,
            hidden = hidden ?: base.hidden
        )
    }

    private data class ParaProps(
        val align: WordAlign? = null,
        val indentLeftPt: Float? = null,
        val indentRightPt: Float? = null,
        val firstLineIndentPt: Float? = null,
        val spaceBeforePt: Float? = null,
        val spaceAfterPt: Float? = null,
        val line: LineSpec? = null,
        val numId: Int? = null,
        val ilvl: Int? = null,
        val pageBreakBefore: Boolean? = null,
        val shading: Int? = null
    ) {
        fun over(base: ParaProps) = ParaProps(
            align = align ?: base.align,
            indentLeftPt = indentLeftPt ?: base.indentLeftPt,
            indentRightPt = indentRightPt ?: base.indentRightPt,
            firstLineIndentPt = firstLineIndentPt ?: base.firstLineIndentPt,
            spaceBeforePt = spaceBeforePt ?: base.spaceBeforePt,
            spaceAfterPt = spaceAfterPt ?: base.spaceAfterPt,
            line = line ?: base.line,
            numId = numId ?: base.numId,
            ilvl = ilvl ?: base.ilvl,
            pageBreakBefore = pageBreakBefore ?: base.pageBreakBefore,
            shading = shading ?: base.shading
        )
    }

    private data class StyleDef(
        val id: String,
        val name: String,
        val basedOn: String?,
        val type: String,
        val isDefault: Boolean,
        val pPr: ParaProps,
        val rPr: RunProps,
        val tblBorders: Int?,
        val tblBorderColor: Int?
    )

    private class StylesBundle(
        val styles: Map<String, StyleDef>,
        val defaultParaId: String?,
        val defaultPara: ParaProps,
        val defaultRun: RunProps
    )

    private class NumLevel(
        val format: String,
        val text: String,
        val start: Int,
        val indentLeftPt: Float?,
        val hangingPt: Float?
    )

    private class Ctx(
        val styles: Map<String, StyleDef>,
        val defaultParaId: String?,
        val defaultPara: ParaProps,
        val defaultRun: RunProps,
        val numToAbstract: Map<Int, Int>,
        val levels: Map<Int, Map<Int, NumLevel>>,
        val rels: Map<String, Relationship>,
        val media: MediaSink,
        val zip: ZipFile
    ) {
        /** (numId, ilvl) → 已分配到的编号 */
        val counters = HashMap<Long, Int>()
    }

    private data class BorderSet(val mask: Int, val color: Int)

    private class PPrFull(val styleId: String?, val props: ParaProps, val sectionBreak: Boolean)

    private data class RawCell(val colStart: Int, val cell: WordTableCell, val vMerge: Int)

    private class RawRow(val minHeightPt: Float, val header: Boolean, val cells: MutableList<RawCell>)

    // ------------------------------------------------------------------ 入口

    fun parse(zip: ZipFile, rels: Map<String, Relationship>, media: MediaSink): WordCanvas? {
        val entry = zip.getEntry("word/document.xml") ?: return null
        val styles = readStyles(zip)
        val numbering = readNumbering(zip)
        val ctx = Ctx(
            styles = styles.styles,
            defaultParaId = styles.defaultParaId,
            defaultPara = styles.defaultPara,
            defaultRun = styles.defaultRun,
            numToAbstract = numbering.first,
            levels = numbering.second,
            rels = rels,
            media = media,
            zip = zip
        )
        val blocks = ArrayList<WordBlock>()
        var pageW = WordCanvas.A4_WIDTH_PT
        var pageH = WordCanvas.A4_HEIGHT_PT
        var mL = WordCanvas.DEFAULT_MARGIN_PT
        var mR = WordCanvas.DEFAULT_MARGIN_PT
        var mT = WordCanvas.DEFAULT_MARGIN_PT
        var mB = WordCanvas.DEFAULT_MARGIN_PT

        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            while (true) {
                val ev = p.next()
                if (ev == XmlPullParser.END_DOCUMENT) return null
                if (ev == XmlPullParser.START_TAG && p.name == "body" && p.nsContains("wordprocessingml")) break
            }
            val bodyDepth = p.depth
            while (blocks.size < MAX_BLOCKS) {
                val ev = p.next()
                if (ev == XmlPullParser.END_DOCUMENT) break
                if (ev == XmlPullParser.END_TAG && p.depth < bodyDepth) break
                if (ev != XmlPullParser.START_TAG) continue
                when {
                    !p.nsContains("wordprocessingml") -> p.skipCurrentElement()
                    p.name == "p" -> parseParagraph(p, ctx, blocks, null)
                    p.name == "tbl" -> parseTable(p, ctx)?.let { blocks.add(WordBlock.Table(it)) }
                    p.name == "sectPr" -> readSectPr(p)?.let { s ->
                        pageW = s[0]; pageH = s[1]; mL = s[2]; mR = s[3]; mT = s[4]; mB = s[5]
                    }
                    p.name == "Fallback" -> p.skipCurrentElement()
                    else -> {}
                }
            }
        }
        if (blocks.isEmpty()) return null
        // 页面/边距极端值保护
        if (pageW < 144f) pageW = WordCanvas.A4_WIDTH_PT
        if (pageH < 144f) pageH = WordCanvas.A4_HEIGHT_PT
        if (pageW - mL - mR < 72f) {
            mL = 18f; mR = 18f
        }
        if (pageH - mT - mB < 72f) {
            mT = 18f; mB = 18f
        }
        return WordCanvas(
            pageWidthPt = pageW,
            pageHeightPt = pageH,
            marginLeftPt = mL,
            marginRightPt = mR,
            marginTopPt = mT,
            marginBottomPt = mB,
            blocks = blocks
        )
    }

    // ------------------------------------------------------------------ 样式

    private fun readStyles(zip: ZipFile): StylesBundle {
        val styles = HashMap<String, StyleDef>()
        var defaultPara = ParaProps()
        var defaultRun = RunProps()
        var defaultParaId: String? = null
        val xml = ZipSupport.readEntryText(zip, "word/styles.xml")
            ?: return StylesBundle(styles, null, defaultPara, defaultRun)
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            when {
                p.name == "docDefaults" -> {
                    val d = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == d) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "rPrDefault" -> readFirstRPr(p)?.let { defaultRun = it.over(defaultRun) }
                                "pPrDefault" -> readFirstPPr(p)?.let { defaultPara = it.over(defaultPara) }
                                else -> p.skipCurrentElement()
                            }
                        }
                    }
                }
                p.name == "style" -> parseStyle(p)?.let { def ->
                    styles[def.id] = def
                    if (def.isDefault && def.type == "paragraph") defaultParaId = def.id
                }
            }
        }
        return StylesBundle(styles, defaultParaId, defaultPara, defaultRun)
    }

    /** 读取 pPrDefault 里的第一个 pPr 并返回其属性（消费整个 pPrDefault 子树） */
    private fun readFirstPPr(p: XmlPullParser): ParaProps? {
        val start = p.depth
        var result: ParaProps? = null
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return result
                XmlPullParser.END_TAG -> if (p.depth == start) return result
                XmlPullParser.START_TAG -> if (p.name == "pPr") result = parsePPrFull(p).props
            }
        }
    }

    private fun readFirstRPr(p: XmlPullParser): RunProps? {
        val start = p.depth
        var result: RunProps? = null
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return result
                XmlPullParser.END_TAG -> if (p.depth == start) return result
                XmlPullParser.START_TAG -> if (p.name == "rPr") result = parseRPr(p)
            }
        }
    }

    private fun parseStyle(p: XmlPullParser): StyleDef? {
        val id = p.attrLocal("styleId")
        if (id == null) {
            p.skipCurrentElement()
            return null
        }
        val type = (p.attrLocal("type") ?: "paragraph").lowercase()
        val isDefault = flagString(p.attrLocal("default"))
        var name = ""
        var basedOn: String? = null
        var pPr = ParaProps()
        var rPr = RunProps()
        var tblBorders: Int? = null
        var tblBorderColor: Int? = null
        val startDepth = p.depth
        loop@ while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                XmlPullParser.START_TAG -> when {
                    !p.nsContains("wordprocessingml") -> p.skipCurrentElement()
                    p.name == "name" -> name = p.attrLocal("val") ?: ""
                    p.name == "basedOn" -> basedOn = p.attrLocal("val")
                    p.name == "pPr" -> pPr = parsePPrFull(p).props
                    p.name == "rPr" -> rPr = parseRPr(p)
                    p.name == "tblPr" -> {
                        val d = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break@loop
                                XmlPullParser.END_TAG -> if (p.depth == d) break
                                XmlPullParser.START_TAG -> when (p.name) {
                                    "tblBorders" -> {
                                        val b = parseBorderSet(p)
                                        if (b.mask != 0) {
                                            tblBorders = b.mask
                                            tblBorderColor = b.color
                                        }
                                    }
                                    else -> p.skipCurrentElement()
                                }
                            }
                        }
                    }
                    else -> p.skipCurrentElement()
                }
            }
        }
        return StyleDef(id, name, basedOn, type, isDefault, pPr, rPr, tblBorders, tblBorderColor)
    }

    /** 返回从最基础样式到 styleId 的继承链（根在前） */
    private fun styleChain(styles: Map<String, StyleDef>, styleId: String?): List<StyleDef> {
        if (styleId == null) return emptyList()
        val chain = ArrayList<StyleDef>()
        var cur = styles[styleId]
        var guard = 0
        while (cur != null && guard++ < 12) {
            chain.add(cur)
            cur = cur.basedOn?.let { styles[it] }
        }
        chain.reverse()
        return chain
    }

    // ------------------------------------------------------------------ pPr / rPr

    private fun parsePPrFull(p: XmlPullParser): PPrFull {
        val startDepth = p.depth
        var styleId: String? = null
        var align: WordAlign? = null
        var left: Float? = null
        var right: Float? = null
        var first: Float? = null
        var before: Float? = null
        var after: Float? = null
        var lineSpec: LineSpec? = null
        var numId: Int? = null
        var ilvl: Int? = null
        var pageBreakBefore: Boolean? = null
        var shading: Int? = null
        var sectionBreak = false
        loop@ while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                XmlPullParser.START_TAG -> {
                    if (!p.nsContains("wordprocessingml")) {
                        p.skipCurrentElement()
                        continue@loop
                    }
                    when (p.name) {
                        "pStyle" -> styleId = p.attrLocal("val")
                        "jc" -> align = parseJc(p.attrLocal("val"))
                        "spacing" -> {
                            p.attrLocal("before")?.toFloatOrNull()?.let { before = (it / TWIP_PER_PT).coerceAtLeast(0f) }
                            p.attrLocal("after")?.toFloatOrNull()?.let { after = (it / TWIP_PER_PT).coerceAtLeast(0f) }
                            p.attrLocal("line")?.toFloatOrNull()?.let { lineV ->
                                lineSpec = when ((p.attrLocal("lineRule") ?: "auto").lowercase()) {
                                    "exact" -> LineSpec("exact", 1f, lineV / TWIP_PER_PT)
                                    "atleast" -> LineSpec("atLeast", 1f, lineV / TWIP_PER_PT)
                                    else -> LineSpec("auto", (lineV / 240f).coerceIn(0.5f, 10f), 0f)
                                }
                            }
                        }
                        "ind" -> {
                            (p.attrLocal("left") ?: p.attrLocal("start"))?.toFloatOrNull()?.let { left = it / TWIP_PER_PT }
                            (p.attrLocal("right") ?: p.attrLocal("end"))?.toFloatOrNull()?.let { right = it / TWIP_PER_PT }
                            p.attrLocal("hanging")?.toFloatOrNull()?.let { first = -it / TWIP_PER_PT }
                            p.attrLocal("firstLine")?.toFloatOrNull()?.let { first = it / TWIP_PER_PT }
                        }
                        "numPr" -> {
                            val d = p.depth
                            while (true) {
                                when (p.next()) {
                                    XmlPullParser.END_DOCUMENT -> break@loop
                                    XmlPullParser.END_TAG -> if (p.depth == d) break
                                    XmlPullParser.START_TAG -> when (p.name) {
                                        "numId" -> numId = p.attrLocal("val")?.toIntOrNull()
                                        "ilvl" -> ilvl = p.attrLocal("val")?.toIntOrNull()?.coerceIn(0, 8)
                                        else -> p.skipCurrentElement()
                                    }
                                }
                            }
                        }
                        "pageBreakBefore" -> pageBreakBefore = isOn(p)
                        "shd" -> shading = parseFillHex(p.attrLocal("fill"))
                        "sectPr" -> {
                            val d = p.depth
                            var type = "nextPage"
                            while (true) {
                                when (p.next()) {
                                    XmlPullParser.END_DOCUMENT -> break@loop
                                    XmlPullParser.END_TAG -> if (p.depth == d) break
                                    XmlPullParser.START_TAG -> when (p.name) {
                                        "type" -> type = (p.attrLocal("val") ?: "nextPage").lowercase()
                                        else -> p.skipCurrentElement()
                                    }
                                }
                            }
                            sectionBreak = type != "continuous"
                        }
                        else -> p.skipCurrentElement()
                    }
                }
            }
        }
        return PPrFull(
            styleId,
            ParaProps(align, left, right, first, before, after, lineSpec, numId, ilvl, pageBreakBefore, shading),
            sectionBreak
        )
    }

    private fun parseRPr(p: XmlPullParser): RunProps {
        val start = p.depth
        var size: Float? = null
        var bold: Boolean? = null
        var italic: Boolean? = null
        var underline: Boolean? = null
        var strike: Boolean? = null
        var color: Int? = null
        var highlight: Int? = null
        var hidden: Boolean? = null
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == start) break
                XmlPullParser.START_TAG -> {
                    if (!p.nsContains("wordprocessingml")) {
                        p.skipCurrentElement()
                        continue
                    }
                    when (p.name) {
                        "sz" -> p.attrLocal("val")?.toFloatOrNull()?.let { if (it > 0f) size = (it / 2f).coerceIn(4f, 400f) }
                        "b" -> bold = isOn(p)
                        "i" -> italic = isOn(p)
                        "u" -> underline = isOn(p)
                        "strike", "dstrike" -> strike = isOn(p)
                        "color" -> parseColorHex(p.attrLocal("val"))?.let { color = it }
                        "highlight" -> HIGHLIGHT_COLORS[(p.attrLocal("val") ?: "").lowercase()]?.let { highlight = it }
                        "shd" -> if (highlight == null) highlight = parseFillHex(p.attrLocal("fill"))
                        "vanish" -> hidden = isOn(p)
                        else -> p.skipCurrentElement()
                    }
                }
            }
        }
        return RunProps(size, bold, italic, underline, strike, color, highlight, hidden)
    }

    private fun parseJc(v: String?): WordAlign? = when ((v ?: "").lowercase()) {
        "left", "start" -> WordAlign.LEFT
        "center" -> WordAlign.CENTER
        "right", "end" -> WordAlign.RIGHT
        "both", "distribute", "thaidistribute", "lowkashida", "mediumkashida", "highkashida" -> WordAlign.JUSTIFY
        else -> null
    }

    private fun isOn(p: XmlPullParser): Boolean {
        val v = p.attrLocal("val")?.lowercase()
        return v == null || (v != "0" && v != "false" && v != "off" && v != "none")
    }

    private fun flagString(v: String?): Boolean {
        val s = v?.lowercase() ?: return false
        return s == "1" || s == "true" || s == "on"
    }

    private fun parseColorHex(hex: String?): Int? {
        if (hex == null) return null
        val h = hex.trim().removePrefix("#")
        if (h.equals("auto", ignoreCase = true) || h.length != 6) return null
        val v = h.toLongOrNull(16) ?: return null
        return (0xFF000000L or v).toInt()
    }

    private fun parseFillHex(hex: String?): Int? {
        if (hex == null || hex.isBlank() || hex.equals("auto", ignoreCase = true)) return null
        return parseColorHex(hex)
    }

    /** 解析 tblBorders / tcBorders：返回位掩码与颜色（insideH/insideV 折算为单元格的上下/左右边） */
    private fun parseBorderSet(p: XmlPullParser): BorderSet {
        val start = p.depth
        var mask = 0
        var color = DEFAULT_BORDER_ARGB
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return BorderSet(mask, color)
                XmlPullParser.END_TAG -> if (p.depth == start) return BorderSet(mask, color)
                XmlPullParser.START_TAG -> {
                    val bit = when (p.name) {
                        "top" -> GridBorders.TOP
                        "bottom" -> GridBorders.BOTTOM
                        "left", "start" -> GridBorders.LEFT
                        "right", "end" -> GridBorders.RIGHT
                        "insideH" -> GridBorders.TOP or GridBorders.BOTTOM
                        "insideV" -> GridBorders.LEFT or GridBorders.RIGHT
                        else -> 0
                    }
                    if (bit == 0) {
                        p.skipCurrentElement()
                        continue
                    }
                    val v = (p.attrLocal("val") ?: "none").lowercase()
                    if (v != "none" && v != "nil" && v.isNotEmpty()) {
                        mask = mask or bit
                        parseColorHex(p.attrLocal("color"))?.let { color = it }
                    }
                    p.skipCurrentElement()
                }
            }
        }
    }

    // ------------------------------------------------------------------ 段落

    private fun parseParagraph(
        p: XmlPullParser,
        ctx: Ctx,
        out: MutableList<WordBlock>,
        baseOverride: ParaProps?
    ) {
        val startDepth = p.depth
        var styleId: String? = null
        var direct = ParaProps()
        var sectionBreak = false
        var runs = ArrayList<WordRun>()
        var styleRun: RunProps = ctx.defaultRun
        var effectivePara: ParaProps = ctx.defaultPara
        var currentRunProps: RunProps = ctx.defaultRun
        var resolvedOnce = false
        var addedAny = false

        fun resolve() {
            val chain = styleChain(ctx.styles, styleId ?: ctx.defaultParaId)
            var pp = ctx.defaultPara
            if (baseOverride != null) pp = baseOverride.over(pp)
            for (s in chain) pp = s.pPr.over(pp)
            pp = direct.over(pp)
            effectivePara = pp
            var rp = ctx.defaultRun
            for (s in chain) rp = s.rPr.over(rp)
            styleRun = rp
            resolvedOnce = true
        }

        fun flush(emitEmpty: Boolean) {
            if (!resolvedOnce) resolve()
            val cleaned = runs.filter { it.text.isNotEmpty() }
            if (cleaned.isEmpty() && !emitEmpty) {
                runs = ArrayList()
                return
            }
            out.add(WordBlock.Paragraph(buildParagraph(cleaned, effectivePara, ctx, styleRun)))
            addedAny = true
            runs = ArrayList()
        }

        loop@ while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break@loop
                XmlPullParser.START_TAG -> {
                    val w = p.nsContains("wordprocessingml")
                    when {
                        w && p.name == "pPr" -> {
                            val res = parsePPrFull(p)
                            if (res.styleId != null) styleId = res.styleId
                            direct = res.props.over(direct)
                            if (res.sectionBreak) sectionBreak = true
                            resolve()
                        }
                        w && p.name == "r" -> currentRunProps = styleRun
                        w && p.name == "rPr" -> currentRunProps = parseRPr(p).over(currentRunProps)
                        w && p.name == "t" -> {
                            val t = p.readElementText()
                            if (t.isNotEmpty() && currentRunProps.hidden != true) {
                                runs.add(toWordRun(t, currentRunProps, ctx))
                            }
                        }
                        w && p.name == "tab" -> if (currentRunProps.hidden != true) runs.add(toWordRun("\t", currentRunProps, ctx))
                        w && p.name == "br" -> {
                            val type = (p.attrLocal("type") ?: "textwrapping").lowercase()
                            if (type == "page" || type == "column") {
                                flush(emitEmpty = false)
                                out.add(WordBlock.PageBreak)
                                addedAny = true
                            } else if (currentRunProps.hidden != true) {
                                runs.add(toWordRun("\n", currentRunProps, ctx))
                            }
                        }
                        w && p.name == "cr" -> if (currentRunProps.hidden != true) runs.add(toWordRun("\n", currentRunProps, ctx))
                        w && (p.name == "drawing" || p.name == "pict") -> {
                            val img = parseDrawing(p, ctx, effectivePara.align ?: WordAlign.LEFT)
                            if (img != null) {
                                if (runs.isNotEmpty()) flush(emitEmpty = false)
                                out.add(img)
                                addedAny = true
                            }
                        }
                        w && (p.name == "instrText" || p.name == "delText" || p.name == "fldChar" || p.name == "footnoteReference" || p.name == "endnoteReference") ->
                            p.skipCurrentElement()
                        p.name == "Fallback" -> p.skipCurrentElement()
                        else -> {}
                    }
                }
            }
        }
        // 纯文字/真正空段落才在收尾时补一个段落；含图片或分页符的段落不再额外占一行
        flush(emitEmpty = !addedAny)
        if (sectionBreak) out.add(WordBlock.PageBreak)
    }

    private fun toWordRun(text: String, props: RunProps, ctx: Ctx): WordRun = WordRun(
        text = text,
        sizePt = props.sizePt ?: ctx.defaultRun.sizePt ?: 10.5f,
        bold = props.bold ?: ctx.defaultRun.bold ?: false,
        italic = props.italic ?: ctx.defaultRun.italic ?: false,
        underline = props.underline ?: ctx.defaultRun.underline ?: false,
        strike = props.strike ?: ctx.defaultRun.strike ?: false,
        color = props.color ?: ctx.defaultRun.color ?: 0xFF000000.toInt(),
        highlight = props.highlight ?: ctx.defaultRun.highlight
    )

    private fun buildParagraph(rawRuns: List<WordRun>, eff: ParaProps, ctx: Ctx, styleRun: RunProps): WordParagraph {
        val runs = if (rawRuns.isEmpty()) {
            listOf(toWordRun(" ", RunProps(), ctx))
        } else rawRuns
        var indentLeft = eff.indentLeftPt ?: 0f
        var firstLine = eff.firstLineIndentPt ?: 0f
        var list = false
        var marker: String? = null
        val ilvl = eff.ilvl ?: 0
        val numId = eff.numId
        if (numId != null && numId > 0) {
            list = true
            val abstractId = ctx.numToAbstract[numId]
            val lvl = abstractId?.let { ctx.levels[it]?.get(ilvl) }
            if (lvl != null) {
                if (eff.indentLeftPt == null) indentLeft = lvl.indentLeftPt ?: indentLeft
                if (eff.firstLineIndentPt == null && lvl.hangingPt != null) firstLine = -lvl.hangingPt
                marker = buildMarker(numId, ilvl, lvl, ctx)
            } else {
                marker = "•"
                if (eff.indentLeftPt == null) indentLeft = (ilvl + 1) * 18f
                if (eff.firstLineIndentPt == null) firstLine = -18f
            }
        }
        val line = eff.line
        val lineSpacing = if (line != null && line.rule == "auto") line.multiple else 1f
        val exactPt = if (line != null && line.rule != "auto") line.exactPt else null
        return WordParagraph(
            runs = runs,
            align = eff.align ?: WordAlign.LEFT,
            indentLeftPt = indentLeft.coerceAtLeast(0f),
            indentRightPt = (eff.indentRightPt ?: 0f).coerceAtLeast(0f),
            firstLineIndentPt = firstLine,
            spaceBeforePt = eff.spaceBeforePt ?: 0f,
            spaceAfterPt = eff.spaceAfterPt ?: 0f,
            lineSpacing = lineSpacing,
            lineSpacingExactPt = exactPt,
            lineSpacingAtLeast = line?.rule == "atLeast",
            bullet = list,
            listLevel = ilvl,
            listMarker = marker,
            pageBreakBefore = eff.pageBreakBefore == true,
            shadingColor = eff.shading
        )
    }

    private fun buildMarker(numId: Int, ilvl: Int, lvl: NumLevel, ctx: Ctx): String {
        val fmt = lvl.format.lowercase()
        if (fmt == "bullet" || fmt == "none") {
            val t = lvl.text.trim()
            val isPrivate = t.any { it.code < 0x20 || it.code in 0xE000..0xF8FF }
            return if (t.isEmpty() || isPrivate) "•" else t
        }
        val key = (numId.toLong() shl 16) or ilvl.toLong()
        val count = (ctx.counters[key] ?: (lvl.start - 1)) + 1
        ctx.counters[key] = count
        val numText = when (fmt) {
            "lowerletter" -> alphaNumber(count, upper = false)
            "upperletter" -> alphaNumber(count, upper = true)
            "lowerroman" -> romanNumber(count).lowercase()
            "upperroman" -> romanNumber(count)
            "decimalzero" -> count.toString().padStart(2, '0')
            else -> count.toString()
        }
        val template = lvl.text.ifEmpty { "%1." }
        return template.replace(Regex("%[1-9]"), numText)
    }

    private fun alphaNumber(n: Int, upper: Boolean): String {
        if (n <= 0) return if (upper) "A" else "a"
        val sb = StringBuilder()
        var v = n
        while (v > 0) {
            v--
            sb.append(('a' + (v % 26)))
            v /= 26
        }
        val s = sb.reverse().toString()
        return if (upper) s.uppercase() else s
    }

    private fun romanNumber(n: Int): String {
        if (n <= 0) return "I"
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        val sb = StringBuilder()
        var v = n
        for (i in values.indices) {
            while (v >= values[i]) {
                sb.append(symbols[i])
                v -= values[i]
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ 图片

    private fun parseDrawing(p: XmlPullParser, ctx: Ctx, fallbackAlign: WordAlign): WordBlock.Image? {
        val startDepth = p.depth
        val isPict = p.name == "pict"
        var cx = 0f
        var cy = 0f
        var wPt = 0f
        var hPt = 0f
        var embed: String? = null
        var align = fallbackAlign
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when (p.name) {
                    "extent" -> {
                        p.attrLocal("cx")?.toFloatOrNull()?.let { cx = it }
                        p.attrLocal("cy")?.toFloatOrNull()?.let { cy = it }
                    }
                    "blip" -> embed = p.attrLocal("embed") ?: p.attrLocal("link") ?: embed
                    "imagedata" -> embed = p.attrLocal("id") ?: embed
                    "positionH" -> when ((p.attrLocal("align") ?: "").lowercase()) {
                        "center" -> align = WordAlign.CENTER
                        "right" -> align = WordAlign.RIGHT
                        "left" -> align = WordAlign.LEFT
                    }
                    "shape" -> if (isPict) {
                        val style = p.attrLocal("style") ?: ""
                        Regex("width:\\s*([0-9.]+)\\s*(pt|in|cm|mm)").find(style)?.let { m ->
                            wPt = lengthToPt(m.groupValues[1].toFloatOrNull() ?: 0f, m.groupValues[2])
                        }
                        Regex("height:\\s*([0-9.]+)\\s*(pt|in|cm|mm)").find(style)?.let { m ->
                            hPt = lengthToPt(m.groupValues[1].toFloatOrNull() ?: 0f, m.groupValues[2])
                        }
                    }
                    "Fallback", "txbxContent", "wsp", "wgp" -> p.skipCurrentElement()
                    else -> {}
                }
            }
        }
        val id = embed ?: return null
        val rel = ctx.rels[id] ?: return null
        if (rel.external) return null
        val path = ctx.media.extract(ctx.zip, rel.target) ?: return null
        val widthPt = if (cx > 0f) cx / EMU_PER_PT else wPt.takeIf { it > 0f } ?: 120f
        val heightPt = if (cy > 0f) cy / EMU_PER_PT else hPt.takeIf { it > 0f } ?: 90f
        return WordBlock.Image(
            path = path,
            widthPt = widthPt.coerceIn(4f, 3000f),
            heightPt = heightPt.coerceIn(4f, 3000f),
            align = align
        )
    }

    private fun lengthToPt(value: Float, unit: String): Float = when (unit) {
        "in" -> value * 72f
        "cm" -> value * 28.3465f
        "mm" -> value * 2.83465f
        else -> value
    }

    // ------------------------------------------------------------------ 表格

    private fun parseTable(p: XmlPullParser, ctx: Ctx): WordTable? {
        val startDepth = p.depth
        val columns = ArrayList<Float>()
        val rawRows = ArrayList<RawRow>()
        var styleId = ""
        var jc: WordAlign? = null
        var explicitBorders: BorderSet? = null
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    !p.nsContains("wordprocessingml") -> p.skipCurrentElement()
                    p.name == "tblPr" -> {
                        val d = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break
                                XmlPullParser.END_TAG -> if (p.depth == d) break
                                XmlPullParser.START_TAG -> when (p.name) {
                                    "tblStyle" -> styleId = p.attrLocal("val") ?: ""
                                    "jc" -> jc = parseJc(p.attrLocal("val"))
                                    "tblBorders" -> explicitBorders = parseBorderSet(p)
                                    else -> p.skipCurrentElement()
                                }
                            }
                        }
                    }
                    p.name == "tblGrid" -> {
                        val d = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break
                                XmlPullParser.END_TAG -> if (p.depth == d) break
                                XmlPullParser.START_TAG -> when (p.name) {
                                    "gridCol" -> p.attrLocal("w")?.toFloatOrNull()?.let { columns.add((it / TWIP_PER_PT).coerceIn(6f, 2000f)) }
                                    else -> p.skipCurrentElement()
                                }
                            }
                        }
                    }
                    p.name == "tr" -> {
                        if (rawRows.size < MAX_TABLE_ROWS) rawRows.add(parseRow(p, ctx, tableStylePPr(ctx, styleId)))
                        else p.skipCurrentElement()
                    }
                    else -> p.skipCurrentElement()
                }
            }
        }
        if (rawRows.isEmpty()) return null

        val style = ctx.styles[styleId]
        val defaultBorders = explicitBorders?.mask ?: style?.tblBorders ?: 0
        val defaultBorderColor = explicitBorders?.color ?: style?.tblBorderColor ?: DEFAULT_BORDER_ARGB

        // 纵向合并：把续格合并到上方 owner 的 rowSpan，并从所属行移除
        val rowsNullable: List<MutableList<RawCell?>> = rawRows.map { row -> row.cells.mapTo(ArrayList<RawCell?>()) { it } }
        for (r in 1 until rawRows.size) {
            for (ci in rowsNullable[r].indices) {
                val rc = rowsNullable[r][ci] ?: continue
                if (rc.vMerge != 2) continue
                var pr = r - 1
                var ownerRow = -1
                var ownerIdx = -1
                while (pr >= 0) {
                    val hit = rawRows[pr].cells.indexOfFirst { it.colStart == rc.colStart }
                    if (hit < 0) break
                    val cand = rawRows[pr].cells[hit]
                    if (cand.vMerge == 2) {
                        pr--
                        continue
                    }
                    if (cand.vMerge == 1) {
                        ownerRow = pr
                        ownerIdx = hit
                    }
                    break
                }
                if (ownerRow >= 0) {
                    val owner = rawRows[ownerRow].cells[ownerIdx]
                    rawRows[ownerRow].cells[ownerIdx] = owner.copy(cell = owner.cell.copy(rowSpan = owner.cell.rowSpan + 1))
                    rowsNullable[r][ci] = null
                }
            }
        }
        // 注意：必须从 rawRows 取格子（上面的 rowSpan 自增写在 rawRows 上，rowsNullable 只负责标记被合并掉的续格）
        val rows = rawRows.mapIndexed { idx, row ->
            val alive = rowsNullable[idx]
            WordTableRow(
                cells = row.cells.filterIndexed { ci, _ -> alive.getOrNull(ci) != null }.map { it.cell.copy(colStart = it.colStart) },
                minHeightPt = row.minHeightPt,
                header = row.header
            )
        }
        val maxCol = rows.maxOfOrNull { r -> r.cells.maxOfOrNull { it.colStart + it.colSpan } ?: 0 } ?: 1
        val cols = ArrayList<Float>()
        if (columns.isNotEmpty()) {
            for (c in 0 until maxCol.coerceAtMost(MAX_TABLE_COLS)) {
                cols.add(columns.getOrNull(c) ?: columns.last())
            }
        } else {
            val n = maxCol.coerceIn(1, MAX_TABLE_COLS)
            for (c in 0 until n) cols.add(72f)
        }
        return WordTable(
            columnsPt = cols,
            rows = rows,
            align = jc ?: WordAlign.LEFT,
            defaultBorders = defaultBorders,
            defaultBorderColor = defaultBorderColor
        )
    }

    private fun tableStylePPr(ctx: Ctx, styleId: String): ParaProps? {
        val chain = styleChain(ctx.styles, styleId.ifEmpty { null })
        if (chain.isEmpty()) return null
        var pp: ParaProps? = null
        for (s in chain) pp = s.pPr.over(pp ?: ParaProps())
        return pp
    }

    private fun parseRow(p: XmlPullParser, ctx: Ctx, cellParaBase: ParaProps?): RawRow {
        val startDepth = p.depth
        var minHeight = 0f
        var header = false
        var gridBefore = 0
        val cells = ArrayList<RawCell>()
        var col = 0
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    !p.nsContains("wordprocessingml") -> p.skipCurrentElement()
                    p.name == "trPr" -> {
                        val d = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break
                                XmlPullParser.END_TAG -> if (p.depth == d) break
                                XmlPullParser.START_TAG -> when (p.name) {
                                    "trHeight" -> p.attrLocal("val")?.toFloatOrNull()?.let { minHeight = (it / TWIP_PER_PT).coerceIn(0f, 2000f) }
                                    "tblHeader" -> header = isOn(p)
                                    "gridBefore" -> gridBefore = (p.attrLocal("val")?.toIntOrNull() ?: 0).coerceIn(0, MAX_TABLE_COLS - 1)
                                    else -> p.skipCurrentElement()
                                }
                            }
                        }
                    }
                    p.name == "tc" -> {
                        val raw = parseCell(p, ctx, cellParaBase)
                        cells.add(RawCell(gridBefore + col, raw.first, raw.second))
                        col += raw.first.colSpan
                    }
                    else -> p.skipCurrentElement()
                }
            }
        }
        return RawRow(minHeight, header, cells)
    }

    /** 返回 (单元格, vMerge 标记：0 无 / 1 restart / 2 continue) */
    private fun parseCell(p: XmlPullParser, ctx: Ctx, cellParaBase: ParaProps?): Pair<WordTableCell, Int> {
        val startDepth = p.depth
        var span = 1
        var vMerge = 0
        var shading: Int? = null
        var vAlign = WordVAlign.TOP
        var borders = 0
        var borderColor: Int? = null
        val blocks = ArrayList<WordBlock>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when {
                    !p.nsContains("wordprocessingml") -> p.skipCurrentElement()
                    p.name == "tcPr" -> {
                        val d = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break
                                XmlPullParser.END_TAG -> if (p.depth == d) break
                                XmlPullParser.START_TAG -> when (p.name) {
                                    "gridSpan" -> span = (p.attrLocal("val")?.toIntOrNull() ?: 1).coerceIn(1, MAX_TABLE_COLS)
                                    "vMerge" -> vMerge = if ((p.attrLocal("val") ?: "continue").lowercase() == "restart") 1 else 2
                                    "shd" -> shading = parseFillHex(p.attrLocal("fill"))
                                    "vAlign" -> vAlign = when ((p.attrLocal("val") ?: "").lowercase()) {
                                        "center" -> WordVAlign.CENTER
                                        "bottom" -> WordVAlign.BOTTOM
                                        else -> WordVAlign.TOP
                                    }
                                    "tcBorders" -> {
                                        val b = parseBorderSet(p)
                                        if (b.mask != 0) {
                                            borders = b.mask
                                            borderColor = b.color
                                        }
                                    }
                                    else -> p.skipCurrentElement()
                                }
                            }
                        }
                    }
                    p.name == "p" -> parseParagraph(p, ctx, blocks, cellParaBase)
                    p.name == "tbl" -> {
                        // 嵌套表格：拍平成若干行文字放进单元格，避免整块内容丢失
                        val nested = parseTable(p, ctx)
                        if (nested != null) {
                            for (row in nested.rows) {
                                val text = row.cells.joinToString("  ") { c ->
                                    c.blocks.filterIsInstance<WordBlock.Paragraph>()
                                        .joinToString(" ") { b -> b.paragraph.runs.joinToString("") { it.text } }
                                }.trim()
                                if (text.isNotEmpty()) {
                                    blocks.add(WordBlock.Paragraph(WordParagraph(listOf(WordRun(text = text, sizePt = 9f)))))
                                }
                            }
                        }
                    }
                    p.name == "bookmarkStart" || p.name == "bookmarkEnd" || p.name == "tcPrChange" || p.name == "proofErr" ->
                        p.skipCurrentElement()
                    else -> {}
                }
            }
        }
        val cell = WordTableCell(
            blocks = blocks,
            colSpan = span,
            shading = shading,
            vAlign = vAlign,
            borders = borders,
            borderColor = borderColor ?: DEFAULT_BORDER_ARGB
        )
        return cell to vMerge
    }

    // ------------------------------------------------------------------ 页面设置

    /** 返回 [宽pt, 高pt, 左边距pt, 右边距pt, 上边距pt, 下边距pt]；没有读到任何属性返回 null */
    private fun readSectPr(p: XmlPullParser): FloatArray? {
        val start = p.depth
        val size = floatArrayOf(
            WordCanvas.A4_WIDTH_PT, WordCanvas.A4_HEIGHT_PT,
            WordCanvas.DEFAULT_MARGIN_PT, WordCanvas.DEFAULT_MARGIN_PT,
            WordCanvas.DEFAULT_MARGIN_PT, WordCanvas.DEFAULT_MARGIN_PT
        )
        var any = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == start) break
                XmlPullParser.START_TAG -> when (p.name) {
                    "pgSz" -> {
                        p.attrLocal("w")?.toFloatOrNull()?.let { if (it > 0f) { size[0] = it / TWIP_PER_PT; any = true } }
                        p.attrLocal("h")?.toFloatOrNull()?.let { if (it > 0f) { size[1] = it / TWIP_PER_PT; any = true } }
                    }
                    "pgMar" -> {
                        p.attrLocal("left")?.toFloatOrNull()?.let { size[2] = it.coerceAtLeast(0f) / TWIP_PER_PT; any = true }
                        p.attrLocal("right")?.toFloatOrNull()?.let { size[3] = it.coerceAtLeast(0f) / TWIP_PER_PT; any = true }
                        p.attrLocal("top")?.toFloatOrNull()?.let { size[4] = it.coerceAtLeast(0f) / TWIP_PER_PT; any = true }
                        p.attrLocal("bottom")?.toFloatOrNull()?.let { size[5] = it.coerceAtLeast(0f) / TWIP_PER_PT; any = true }
                    }
                    else -> p.skipCurrentElement()
                }
            }
        }
        return if (any) size else null
    }

    // ------------------------------------------------------------------ 编号定义

    private fun readNumbering(zip: ZipFile): Pair<Map<Int, Int>, Map<Int, Map<Int, NumLevel>>> {
        val numToAbstract = HashMap<Int, Int>()
        val levels = HashMap<Int, HashMap<Int, NumLevel>>()
        val xml = ZipSupport.readEntryText(zip, "word/numbering.xml")
            ?: return numToAbstract to levels
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            when (p.name) {
                "abstractNum" -> {
                    val id = p.attrLocal("abstractNumId")?.toIntOrNull() ?: run { p.skipCurrentElement(); -1 }
                    val map = HashMap<Int, NumLevel>()
                    val d = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == d) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "lvl" -> parseNumLvl(p)?.let { (ilvl, lvl) -> map[ilvl] = lvl }
                                "lvlOverride" -> p.skipCurrentElement()
                                "nsid", "multiLevelType", "tmpl", "name", "styleLink", "numStyleLink" -> p.skipCurrentElement()
                            }
                        }
                    }
                    levels[id] = map
                }
                "num" -> {
                    val numId = p.attrLocal("numId")?.toIntOrNull() ?: continue
                    val d = p.depth
                    loop@ while (true) {
                        when (p.next()) {
                            XmlPullParser.END_DOCUMENT -> break@loop
                            XmlPullParser.END_TAG -> if (p.depth == d) break@loop
                            XmlPullParser.START_TAG -> when (p.name) {
                                "abstractNumId" -> p.attrLocal("val")?.toIntOrNull()?.let { numToAbstract[numId] = it }
                                else -> p.skipCurrentElement()
                            }
                        }
                    }
                }
            }
        }
        return numToAbstract to levels
    }

    private fun parseNumLvl(p: XmlPullParser): Pair<Int, NumLevel>? {
        val ilvl = p.attrLocal("ilvl")?.toIntOrNull() ?: 0
        var format = "decimal"
        var text = ""
        var start = 1
        var left: Float? = null
        var hanging: Float? = null
        val d = p.depth
        loop@ while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.END_TAG -> if (p.depth == d) break@loop
                XmlPullParser.START_TAG -> when (p.name) {
                    "numFmt" -> format = (p.attrLocal("val") ?: "decimal").lowercase()
                    "lvlText" -> text = p.attrLocal("val") ?: ""
                    "start" -> start = p.attrLocal("val")?.toIntOrNull() ?: 1
                    "pPr" -> {
                        val pd = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break@loop
                                XmlPullParser.END_TAG -> if (p.depth == pd) break
                                XmlPullParser.START_TAG -> if (p.name == "ind") {
                                    (p.attrLocal("left") ?: p.attrLocal("start"))?.toFloatOrNull()?.let { left = it / TWIP_PER_PT }
                                    p.attrLocal("hanging")?.toFloatOrNull()?.let { hanging = it / TWIP_PER_PT }
                                    p.attrLocal("firstLine")?.toFloatOrNull()?.let { fl -> hanging = -fl / TWIP_PER_PT }
                                } else p.skipCurrentElement()
                            }
                        }
                    }
                    "rPr", "lvlJc", "suff", "lvlPicBulletId", "legacy", "isLgl", "pStyle", "tabs" -> p.skipCurrentElement()
                    else -> {}
                }
            }
        }
        return ilvl to NumLevel(format, text, start.coerceAtLeast(1), left, hanging)
    }
}