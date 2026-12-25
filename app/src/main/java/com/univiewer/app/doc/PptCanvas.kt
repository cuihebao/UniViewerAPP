package com.univiewer.app.doc

import com.univiewer.app.model.EmuRect
import com.univiewer.app.model.HorizontalAlign
import com.univiewer.app.model.PictureNode
import com.univiewer.app.model.ShapeNode
import com.univiewer.app.model.SlideCanvas
import com.univiewer.app.model.SlideNode
import com.univiewer.app.model.TextBody
import com.univiewer.app.model.TextParagraph
import com.univiewer.app.model.TextRun
import com.univiewer.app.model.VerticalAnchor

/**
 * 旧版 PowerPoint 97-2003（.ppt）版式解析。
 *
 * 几何来自 OfficeArt 记录：每个形状是一个 `OfficeArtSpContainer`（0xF004），里面的
 * `OfficeArtClientAnchor`（0xF010）是 8 字节的 top / left / right / bottom 四个有符号 16 位整数，
 * 单位是 master unit（1/576 英寸）；页面尺寸取自 `DocumentAtom`（0x03E9）的 slideSize，同样是 master unit。
 * 因此 1 master unit = 914400 / 576 = 1587.5 EMU。
 *
 * 文字：`OfficeArtClientTextbox`（0xF00D）里可能是内联的 `TextCharsAtom`/`TextBytesAtom`，
 * 也可能只有一个 `OutlineTextRefAtom`（3998）指向 `SlideListWithText` 的大纲表。
 *
 * 只输出文本框（有文字的形状），装饰性图形/图片/表格的着色与裁剪暂不还原。
 */
object PptCanvas {

    private const val EMU_PER_MASTER_UNIT = 1587.5f
    private const val MAX_SHAPES = 400
    private const val MAX_DEPTH = 8

    private const val RT_DOCUMENT_ATOM = 0x03E9
    private const val RT_SLIDE = 0x03EE
    private const val RT_SP_CONTAINER = 0xF004
    private const val RT_CLIENT_ANCHOR = 0xF010
    private const val RT_CLIENT_TEXTBOX = 0xF00D
    private const val RT_TEXT_HEADER = 3999
    private const val RT_TEXT_CHARS = 4000
    private const val RT_TEXT_BYTES = 4008
    private const val RT_OUTLINE_REF = 3998
    private const val RT_B_STORE = 0xF001
    private const val RT_B_SE = 0xF007
    private const val RT_F_OPT = 0xF00B
    private const val PROP_FILL_BLIP = 0x0186

    private data class Range(val start: Int, val end: Int)

    fun parse(doc: ByteArray, pictures: ByteArray?, media: MediaSink?): List<SlideCanvas> {
        val (widthUnits, heightUnits) = readSlideSize(doc)
        val widthEmu = widthUnits * EMU_PER_MASTER_UNIT
        val heightEmu = heightUnits * EMU_PER_MASTER_UNIT
        val outline = PptParser.outlineTexts(doc)
        val ranges = findSlides(doc)
        val blips = if (pictures != null && pictures.isNotEmpty()) readBlips(doc) else emptyList()
        val out = ArrayList<SlideCanvas>(ranges.size)
        for ((index, range) in ranges.withIndex()) {
            out.add(
                buildSlide(
                    doc = doc,
                    range = range,
                    outline = outline.getOrElse(index) { emptyList() },
                    number = index + 1,
                    widthEmu = widthEmu,
                    heightEmu = heightEmu,
                    blips = blips,
                    pictures = pictures,
                    media = media
                )
            )
        }
        return out
    }

    private fun readSlideSize(doc: ByteArray): Pair<Float, Float> {
        var pos = 0
        var depth = 0
        // DocumentAtom 在文档最前面几层，按记录长度线性扫描即可
        while (pos + 8 <= doc.size && depth < 4) {
            val type = doc.u16le(pos + 2)
            val len = doc.i32le(pos + 4)
            if (len < 0) break
            if (type == RT_DOCUMENT_ATOM && len >= 8) {
                val width = doc.i32le(pos + 8).toFloat()
                val height = doc.i32le(pos + 12).toFloat()
                if (width > 0f && height > 0f) return width to height
            }
            pos += 8 + len
            depth++
        }
        return 5760f to 4320f
    }

    private fun findSlides(doc: ByteArray): List<Range> {
        val out = ArrayList<Range>()
        fun scan(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end) {
                val recVer = doc.u16le(pos) and 0x0F
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                if (recVer == 0x0F) {
                    if (type == RT_SLIDE) out.add(Range(body, next))
                    else if (depth < MAX_DEPTH) scan(body, next, depth + 1)
                }
                if (next <= pos) break
                pos = next
            }
        }
        scan(0, doc.size, 0)
        return out
    }

    private fun buildSlide(
        doc: ByteArray,
        range: Range,
        outline: List<Pair<Int, String>>,
        number: Int,
        widthEmu: Float,
        heightEmu: Float,
        blips: List<Blip>,
        pictures: ByteArray?,
        media: MediaSink?
    ): SlideCanvas {
        val nodes = ArrayList<SlideNode>()
        fun walk(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end && nodes.size < MAX_SHAPES) {
                val recVer = doc.u16le(pos) and 0x0F
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                if (recVer == 0x0F) {
                    if (type == RT_SP_CONTAINER) {
                        parseShape(doc, body, next, outline, blips, pictures, media, widthEmu, heightEmu)?.let { nodes.addAll(it) }
                    } else if (depth < MAX_DEPTH) {
                        walk(body, next, depth + 1)
                    }
                }
                if (next <= pos) break
                pos = next
            }
        }
        walk(range.start, range.end, 0)
        return SlideCanvas(
            number = number,
            widthEmu = widthEmu,
            heightEmu = heightEmu,
            nodes = nodes
        )
    }

    private fun parseShape(
        doc: ByteArray,
        start: Int,
        end: Int,
        outline: List<Pair<Int, String>>,
        blips: List<Blip>,
        pictures: ByteArray?,
        media: MediaSink?,
        widthEmu: Float,
        heightEmu: Float
    ): List<SlideNode>? {
        var top = 0
        var left = 0
        var right = 0
        var bottom = 0
        var hasAnchor = false
        var textType = -1
        var outlineRef = -1
        var blipIndex = -1
        val inline = StringBuilder()
        var pos = start
        while (pos + 8 <= end) {
            val type = doc.u16le(pos + 2)
            val len = doc.i32le(pos + 4)
            if (len < 0) break
            val body = pos + 8
            val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
            when {
                type == RT_CLIENT_ANCHOR && len >= 8 && !hasAnchor -> {
                    top = doc.i16le(body)
                    left = doc.i16le(body + 2)
                    right = doc.i16le(body + 4)
                    bottom = doc.i16le(body + 6)
                    hasAnchor = true
                }
                type == RT_F_OPT && len >= 6 -> {
                    val index = readFillBlip(doc, body, next)
                    if (index > 0) blipIndex = index
                }
                type == RT_CLIENT_TEXTBOX -> readTextbox(doc, body, next, inline, 0) { type2, ref ->
                    if (type2 >= 0) textType = type2
                    if (ref >= 0) outlineRef = ref
                }
            }
            if (next <= pos) break
            pos = next
        }

        val hasBox = hasAnchor && right > left && bottom > top
        val frame = when {
            hasBox -> EmuRect(
                left * EMU_PER_MASTER_UNIT,
                top * EMU_PER_MASTER_UNIT,
                right * EMU_PER_MASTER_UNIT,
                bottom * EMU_PER_MASTER_UNIT
            )
            // 图片幻灯片（WPS 导出的“每页一张图”）没有 ClientAnchor，按整页铺满
            blipIndex > 0 -> EmuRect(0f, 0f, widthEmu, heightEmu)
            else -> null
        } ?: return null

        val nodes = ArrayList<SlideNode>(2)

        if (blipIndex > 0 && pictures != null && media != null) {
            val blip = blips.getOrNull(blipIndex - 1)
            if (blip != null) {
                extractPicture(pictures, blip, "ppt_blip_$blipIndex", media)?.let { path ->
                    nodes.add(PictureNode(frame = frame, path = path))
                }
            }
        }

        val lines: List<String> = when {
            inline.isNotEmpty() -> sanitize(inline.toString())
            outlineRef in outline.indices -> {
                textType = outline[outlineRef].first
                outline[outlineRef].second.split('\n')
            }
            else -> emptyList()
        }
        if (lines.isNotEmpty()) {
            val size = fontSize(textType)
            val align = if (textType == 0 || textType == 4 || textType == 5 || textType == 6) HorizontalAlign.CENTER else HorizontalAlign.LEFT
            val paragraphs = lines.map { line ->
                TextParagraph(listOf(TextRun(line, size, bold = textType == 0 || textType == 4)), align = align)
            }
            nodes.add(ShapeNode(frame = frame, text = TextBody(paragraphs, VerticalAnchor.MIDDLE, align)))
        }
        return nodes.ifEmpty { null }
    }

    private data class Blip(val offset: Int, val size: Int)

    /** BStoreContainer(0xF001) 里的 BSE(0xF007) 给出图片在 Pictures 流中的偏移与长度 */
    private fun readBlips(doc: ByteArray): List<Blip> {
        val out = ArrayList<Blip>()
        var count = 0
        fun walk(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end && count < 200_000) {
                val recVer = doc.u16le(pos) and 0x0F
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                count++
                if (type == RT_B_STORE && len >= 36) {
                    var p = body
                    while (p + 8 <= next) {
                        val t = doc.u16le(p + 2)
                        val l = doc.i32le(p + 4)
                        if (l < 36) break
                        if (t == RT_B_SE) {
                            val size = doc.i32le(p + 8 + 20)
                            val offset = doc.i32le(p + 8 + 28)
                            if (size > 0 && offset >= 0) out.add(Blip(offset, size))
                        }
                        p += 8 + l
                    }
                } else if (recVer == 0x0F && depth < MAX_DEPTH) {
                    walk(body, next, depth + 1)
                }
                if (next <= pos) break
                pos = next
            }
        }
        walk(0, doc.size, 0)
        return out
    }

    /** 从 Pictures 流的 BLIP 记录里切出真正的图片字节（跳过 16 字节 UID 与可选的 metafile 头） */
    private fun extractPicture(pictures: ByteArray, blip: Blip, key: String, media: MediaSink): String? {
        val start = blip.offset + 8
        val end = minOf(start + blip.size, pictures.size)
        if (start <= 0 || start + 24 >= end) return null
        val limit = minOf(start + 64, end - 1)
        for (i in start..limit) {
            if (i + 3 >= end) break
            val b0 = pictures[i].toInt() and 0xFF
            val b1 = pictures[i + 1].toInt() and 0xFF
            if (b0 == 0x89 && b1 == 0x50) return media.saveBytes(key, pictures.copyOfRange(i, end), "png")
            if (b0 == 0xFF && b1 == 0xD8) return media.saveBytes(key, pictures.copyOfRange(i, end), "jpg")
            if (b0 == 0x47 && b1 == 0x49) return media.saveBytes(key, pictures.copyOfRange(i, end), "gif")
            if (b0 == 0x42 && b1 == 0x4D) return media.saveBytes(key, pictures.copyOfRange(i, end), "bmp")
        }
        return null
    }

    /** 从 FOPT 属性表里取 fillBlip：值是 1 起的 BStore 序号 */
    private fun readFillBlip(doc: ByteArray, start: Int, end: Int): Int {
        var pos = start
        while (pos + 6 <= end) {
            val opId = doc.u16le(pos)
            val value = doc.i32le(pos + 2)
            if ((opId and 0x3FFF) == PROP_FILL_BLIP && value > 0) return value and 0xFFFF
            pos += 6
        }
        return -1
    }

    private fun readTextbox(
        doc: ByteArray,
        start: Int,
        end: Int,
        sink: StringBuilder,
        depth: Int,
        onMeta: (type: Int, outlineRef: Int) -> Unit
    ) {
        if (depth > 4) return
        var curType = -1
        var pos = start
        while (pos + 8 <= end) {
            val recVer = doc.u16le(pos) and 0x0F
            val type = doc.u16le(pos + 2)
            val len = doc.i32le(pos + 4)
            if (len < 0) break
            val body = pos + 8
            val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
            when {
                recVer == 0x0F -> readTextbox(doc, body, next, sink, depth + 1, onMeta)
                type == RT_TEXT_HEADER && len >= 4 -> curType = doc.i32le(body)
                type == RT_TEXT_CHARS -> {
                    if (len >= 2) sink.append(String(doc, body, len - (len % 2), Charsets.UTF_16LE))
                    onMeta(curType, -1)
                    curType = -1
                }
                type == RT_TEXT_BYTES -> {
                    if (len > 0) sink.append(String(doc, body, len, Charsets.ISO_8859_1))
                    onMeta(curType, -1)
                    curType = -1
                }
                type == RT_OUTLINE_REF && len >= 4 -> onMeta(-1, doc.i32le(body))
            }
            if (next <= pos) break
            pos = next
        }
    }

    private fun sanitize(raw: String): List<String> {
        val cleaned = raw.replace('\u000B', '\n').replace('\u000C', '\n').replace('\u0000', ' ')
        return cleaned.split('\r', '\n')
            .map { line -> line.replace(Regex("[\\u0000-\\u0008\\u000E-\\u001F]"), " ").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun fontSize(textType: Int): Float = when (textType) {
        0, 4, 6 -> 40f
        5 -> 24f
        1 -> 22f
        else -> 18f
    }
}
