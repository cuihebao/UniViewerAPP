package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.SlideData
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.TableCell
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.zip.ZipFile

/**
 * PPTX（PresentationML）解析器：
 * - 按 presentation.xml 的幻灯片顺序读取每一页；
 * - 标题占位符作为页标题，正文占位符段落渲染为项目符号列表；
 * - 支持文本框、图片（PNG/JPEG/GIF/BMP/WebP）与表格；
 * - 不还原母版、主题配色、动画和精确坐标，采用“逐页重排”的阅读模式。
 */
object PptxParser {

    private const val MAX_SLIDES = 200
    private const val MAX_BLOCKS_PER_SLIDE = 400

    private data class PptPara(val text: String, val level: Int, val hasBullet: Boolean)
    private data class ParsedShape(val hasPlaceholder: Boolean, val placeholderType: String?, val paragraphs: List<PptPara>)

    fun parse(file: File, mediaDir: File): StructuredDoc {
        ZipFile(file).use { zip ->
            val pres = zip.getEntry("ppt/presentation.xml")
                ?: throw DocumentParseException("不是有效的 PPTX 文档：缺少 ppt/presentation.xml")
            val rels = Ooxml.readRelationships(zip, "ppt/_rels/presentation.xml.rels", "ppt")
            val slideTargets = ArrayList<String>()
            val p = XmlParsers.newParser()
            zip.getInputStream(pres).buffered().use { ins ->
                p.setInput(ins, null)
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.isStart("sldId")) {
                        val rid = p.attrLocal("id")
                        // 注意：p:sldId 同时有 id 与 r:id 两个属性，attrLocal("id") 可能取到无前缀的 id；
                        // 这里从全部属性中找命名空间为 relationships 的 id。
                        var target: String? = null
                        for (i in 0 until p.attributeCount) {
                            val ns = p.getAttributeNamespace(i) ?: ""
                            if (p.getAttributeName(i) == "id" && (ns.contains("relationships") || p.getAttributePrefix(i) == "r")) {
                                target = rels[p.getAttributeValue(i)]?.target
                                break
                            }
                        }
                        if (target == null && rid != null) target = rels[rid]?.target
                        if (target != null && zip.getEntry(target) != null) slideTargets.add(target)
                    }
                }
            }
            if (slideTargets.isEmpty()) {
                zip.entries().asSequence()
                    .map { it.name }
                    .filter { Regex("^ppt/slides/slide\\d+\\.xml$").matches(it) }
                    .sortedBy { Regex("(\\d+)\\.xml$").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
                    .forEach { slideTargets.add(it) }
            }
            if (slideTargets.isEmpty()) throw DocumentParseException("PPTX 中没有找到幻灯片")

            val media = MediaSink(mediaDir)
            val slides = ArrayList<SlideData>()
            for ((idx, target) in slideTargets.take(MAX_SLIDES).withIndex()) {
                val slideDir = target.substringBeforeLast('/', "")
                val relsName = "$slideDir/_rels/${target.substringAfterLast('/')}.rels"
                val slideRels = Ooxml.readRelationships(zip, relsName, slideDir)
                val parsed = parseSlide(zip, zip.getEntry(target), slideRels, media)
                slides.add(SlideData(number = idx + 1, title = parsed.first, blocks = parsed.second))
            }
            val core = Ooxml.readCoreProps(zip)
            val notice = if (slideTargets.size > MAX_SLIDES) "演示文稿共 ${slideTargets.size} 页，仅显示前 $MAX_SLIDES 页" else null
            // 版式渲染：同一份 zip 再按原始坐标抽一遍形状树，供画布绘制；失败时退回文字重排视图
            val canvas = PptxCanvas.parse(zip, slideTargets.take(MAX_SLIDES), media)
            return StructuredDoc(
                FileKind.PPTX,
                title = core.title,
                author = core.creator,
                slides = slides,
                canvasSlides = canvas,
                notice = notice
            )
        }
    }

    private fun parseSlide(
        zip: ZipFile,
        entry: java.util.zip.ZipEntry,
        rels: Map<String, Relationship>,
        media: MediaSink
    ): Pair<String?, List<DocBlock>> {
        val blocks = ArrayList<DocBlock>()
        var titleText: String? = null
        val p = XmlParsers.newParser()
        zip.getInputStream(entry).buffered().use { ins ->
            p.setInput(ins, null)
            // 找到 <p:sld>
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.isStart("sld", "presentationml")) break
            }
            val slideDepth = p.depth
            var guard = 0
            while (guard++ < 200_000) {
                val ev = p.next()
                if (ev == XmlPullParser.END_DOCUMENT) break
                if (ev == XmlPullParser.END_TAG && p.depth == slideDepth) break
                if (ev != XmlPullParser.START_TAG) continue
                when {
                    p.name == "sp" && p.nsContains("presentationml") -> {
                        val shape = parseShape(p)
                        val ph = shape.placeholderType
                        if (shape.hasPlaceholder && ph in setOf("ftr", "sldNum", "hdr", "dt")) continue
                        val isTitle = shape.hasPlaceholder && (ph == "title" || ph == "ctrTitle")
                        val isBodyPlaceholder = shape.hasPlaceholder && (ph == null || ph == "body" || ph == "obj" || ph == "subTitle" || ph == "tbl")
                        val subtitle = ph == "subTitle"
                        var titleTaken = false
                        for (para in shape.paragraphs) {
                            if (para.text.isBlank()) continue
                            if (isTitle && !titleTaken && titleText == null) {
                                titleText = para.text.replace('\n', ' ').trim()
                                titleTaken = true
                                continue
                            }
                            val style = when {
                                isTitle -> ParagraphStyle.NORMAL
                                subtitle -> ParagraphStyle.NORMAL
                                para.hasBullet || (isBodyPlaceholder && ph != "subTitle") -> ParagraphStyle.LIST_ITEM
                                else -> ParagraphStyle.NORMAL
                            }
                            blocks.add(
                                DocBlock.Paragraph(
                                    listOf(Span(para.text)),
                                    style = style,
                                    level = if (style == ParagraphStyle.LIST_ITEM) para.level.coerceIn(0, 5) else para.level.coerceIn(0, 5)
                                )
                            )
                            if (blocks.size >= MAX_BLOCKS_PER_SLIDE) break
                        }
                    }
                    p.name == "pic" && p.nsContains("presentationml") -> {
                        val (rid, caption) = parsePic(p)
                        if (rid != null) {
                            val rel = rels[rid]
                            if (rel != null && !rel.external) {
                                val saved = media.extract(zip, rel.target)
                                if (saved != null) blocks.add(DocBlock.Image(saved, caption = caption))
                            }
                        }
                    }
                    p.name == "tbl" && p.nsContains("drawingml") -> {
                        val table = parseTable(p)
                        if (table != null) blocks.add(table)
                    }
                    p.name == "Fallback" -> p.skipCurrentElement()
                }
                if (blocks.size >= MAX_BLOCKS_PER_SLIDE) break
            }
        }
        return titleText to blocks
    }

    /** 解析 <p:sp>：读取占位符类型与所有 <a:p> 段落；忽略几何、主题等样式节点。 */
    private fun parseShape(p: XmlPullParser): ParsedShape {
        val startDepth = p.depth
        var hasPh = false
        var phType: String? = null
        val paragraphs = ArrayList<PptPara>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return ParsedShape(hasPh, phType, paragraphs)
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return ParsedShape(hasPh, phType, paragraphs)
                XmlPullParser.START_TAG -> when {
                    p.name == "ph" -> {
                        hasPh = true
                        phType = p.attrLocal("type") ?: "body"
                    }
                    p.name == "txBody" -> paragraphs.addAll(parseTxBody(p))
                    p.name == "Fallback" -> p.skipCurrentElement()
                }
            }
        }
    }

    private fun parseTxBody(p: XmlPullParser): List<PptPara> {
        val startDepth = p.depth
        val out = ArrayList<PptPara>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return out
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return out
                XmlPullParser.START_TAG -> if (p.name == "p" && p.nsContains("drawingml")) {
                    parseTextParagraph(p)?.let { out.add(it) }
                }
            }
        }
    }

    private fun parseTextParagraph(p: XmlPullParser): PptPara? {
        val startDepth = p.depth
        val sb = StringBuilder()
        var level = 0
        var bullet = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> when (p.name) {
                    "pPr" -> {
                        level = (p.attrLocal("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 6)
                        // 检查 pPr 子节点是否有项目符号定义
                        val prDepth = p.depth
                        while (true) {
                            when (p.next()) {
                                XmlPullParser.END_DOCUMENT -> break
                                XmlPullParser.END_TAG -> if (p.depth == prDepth) break
                                XmlPullParser.START_TAG -> if (p.name == "buChar" || p.name == "buAutoNum" || p.name == "buBlip") bullet = true
                            }
                        }
                    }
                    "t" -> sb.append(p.readElementText())
                    "br" -> sb.append('\n')
                }
            }
        }
        val text = sb.toString().trim()
        return if (text.isEmpty()) null else PptPara(text, level, bullet)
    }

    private fun parsePic(p: XmlPullParser): Pair<String?, String?> {
        val startDepth = p.depth
        var rid: String? = null
        var caption: String? = null
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return rid to caption
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return rid to caption
                XmlPullParser.START_TAG -> when (p.name) {
                    "cNvPr" -> {
                        val d = p.attrLocal("descr")?.trim()
                        if (!d.isNullOrEmpty()) caption = d
                    }
                    "blip" -> if (rid == null) rid = p.attrLocal("embed") ?: p.attrLocal("link")
                    "Fallback" -> p.skipCurrentElement()
                }
            }
        }
    }

    private fun parseTable(p: XmlPullParser): DocBlock.Table? {
        val startDepth = p.depth
        val rows = ArrayList<List<TableCell>>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> if (p.name == "tr" && rows.size < 120) {
                    rows.add(parseTableRow(p))
                }
            }
        }
        val nonEmpty = rows.filter { r -> r.any { !it.isBlank } }.map { if (it.size > 12) it.take(12) else it }
        return if (nonEmpty.isEmpty()) null else DocBlock.Table(nonEmpty, headerRow = nonEmpty.size >= 2)
    }

    private fun parseTableRow(p: XmlPullParser): List<TableCell> {
        val startDepth = p.depth
        val cells = ArrayList<TableCell>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> return cells
                XmlPullParser.END_TAG -> if (p.depth == startDepth) return cells
                XmlPullParser.START_TAG -> if (p.name == "tc") {
                    if (cells.size < 16) cells.add(parseTableCell(p)) else p.skipCurrentElement()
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
                XmlPullParser.START_TAG -> if (p.name == "p" && p.nsContains("drawingml")) {
                    parseTextParagraph(p)?.let { paragraphs.add(it.text) }
                }
            }
        }
        val text = paragraphs.joinToString("\n")
        return TableCell(if (text.isEmpty()) emptyList() else listOf(Span(text)))
    }
}