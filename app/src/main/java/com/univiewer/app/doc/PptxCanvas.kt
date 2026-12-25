package com.univiewer.app.doc

import com.univiewer.app.model.EmuRect
import com.univiewer.app.model.HorizontalAlign
import com.univiewer.app.model.PictureNode
import com.univiewer.app.model.ShapeKind
import com.univiewer.app.model.ShapeNode
import com.univiewer.app.model.SlideCanvas
import com.univiewer.app.model.SlideNode
import com.univiewer.app.model.TableCellNode
import com.univiewer.app.model.TableNode
import com.univiewer.app.model.TextBody
import com.univiewer.app.model.TextParagraph
import com.univiewer.app.model.TextRun
import com.univiewer.app.model.VerticalAnchor
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.util.zip.ZipFile

/**
 * PPTX 版式解析：把每页的形状树解析成带绝对 EMU 坐标的节点列表，供画布按原位置绘制。
 *
 * 处理要点：
 * - `<p:sp>` 的 `<a:xfrm>` 给出左上角与宽高；`<p:spPr/>` 为空时（占位符常态）按 ph 的 type/idx
 *   到 slideLayout、slideMaster 里找继承位置，否则形状会缩到左上角；
 * - `<p:grpSp>` 用 chOff/chExt → off/ext 把子坐标映射到外层，解析期就压平，渲染期不再处理组；
 * - 主题色 `schemeClr` 通过 theme1.xml 的 clrScheme + clrMap 解析成 ARGB，并支持 lumMod/lumOff/shade/tint；
 * - 文字保留字号（pt）、颜色、粗斜体下划线、段落对齐、缩进层级与垂直锚点；坐标与字号的比例是 1pt = 12700 EMU。
 */
object PptxCanvas {

    private const val EMU_PER_PT = 12700f
    private const val MAX_NODES_PER_SLIDE = 1500
    private const val MAX_DEPTH = 12

    private val EMPTY_PLACEHOLDERS: Map<String, EmuRect> = emptyMap()

    private data class CoordMap(val ox: Float, val oy: Float, val sx: Float, val sy: Float) {
        fun x(v: Float): Float = ox + v * sx
        fun y(v: Float): Float = oy + v * sy
        fun w(v: Float): Float = v * sx
        fun h(v: Float): Float = v * sy
        fun rect(r: EmuRect): EmuRect = EmuRect(x(r.left), y(r.top), x(r.right), y(r.bottom))

        companion object {
            val IDENTITY = CoordMap(0f, 0f, 1f, 1f)
        }
    }

    private data class SpProps(
        val rect: EmuRect?,
        val rotation: Float,
        val kind: ShapeKind,
        val fill: Int?,
        val stroke: Int?,
        val strokeWidth: Float
    )

    fun parse(zip: ZipFile, slideTargets: List<String>, media: MediaSink): List<SlideCanvas> {
        val (slideW, slideH) = readSlideSize(zip)
        val theme = ThemeColors.load(zip)
        val layoutCache = HashMap<String, Map<String, EmuRect>>()
        val out = ArrayList<SlideCanvas>()
        for ((index, target) in slideTargets.withIndex()) {
            val canvas = runCatching {
                parseSlide(zip, target, media, theme, slideW, slideH, layoutCache, index + 1)
            }.getOrNull() ?: continue
            out.add(canvas)
        }
        return out
    }

    private fun parseSlide(
        zip: ZipFile,
        target: String,
        media: MediaSink,
        theme: ThemeColors,
        slideW: Float,
        slideH: Float,
        layoutCache: MutableMap<String, Map<String, EmuRect>>,
        number: Int
    ): SlideCanvas {
        val dir = target.substringBeforeLast('/', "")
        val rels = Ooxml.readRelationships(zip, "$dir/_rels/${target.substringAfterLast('/')}.rels", dir)
        val layoutPath = rels.values.firstOrNull { it.type.contains("slideLayout") }?.target
        val placeholders = layoutPath?.let { path ->
            layoutCache.getOrPut(path) { placeholdersFor(zip, path) }
        } ?: EMPTY_PLACEHOLDERS

        val xml = ZipSupport.readEntryText(zip, target) ?: throw DocumentParseException("幻灯片 $target 无法读取")
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))

        var background: Int? = null
        val nodes = ArrayList<SlideNode>()

        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            when (p.name) {
                "bg" -> background = parseBackground(p, theme)
                "spTree" -> parseShapeTree(p, nodes, CoordMap.IDENTITY, placeholders, rels, zip, media, theme, 0)
                else -> {}
            }
            if (nodes.size >= MAX_NODES_PER_SLIDE) break
        }
        return SlideCanvas(
            number = number,
            widthEmu = slideW,
            heightEmu = slideH,
            background = background,
            nodes = nodes
        )
    }

    private fun parseShapeTree(
        p: XmlPullParser,
        out: MutableList<SlideNode>,
        map: CoordMap,
        placeholders: Map<String, EmuRect>,
        rels: Map<String, Relationship>,
        zip: ZipFile,
        media: MediaSink,
        theme: ThemeColors,
        depth: Int
    ) {
        val start = p.depth
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) return
            if (ev == XmlPullParser.END_TAG && p.depth == start) return
            if (ev != XmlPullParser.START_TAG) continue
            if (out.size >= MAX_NODES_PER_SLIDE) return
            when (p.name) {
                "sp" -> parseShape(p, map, placeholders, theme)?.let { out.add(it) }
                "pic" -> parsePicture(p, map, rels, zip, media)?.let { out.add(it) }
                "graphicFrame" -> parseGraphicFrame(p, map, theme)?.let { out.add(it) }
                "grpSp" -> if (depth < MAX_DEPTH) parseGroup(p, out, map, placeholders, rels, zip, media, theme, depth + 1)
                "cxnSp" -> parseConnector(p, map, theme)?.let { out.add(it) }
                else -> {}
            }
        }
    }

    /**
     * 连接线（cxnSp，多为分隔线）：不走通用形状绘制（直线没有面积），
     * 直接把 xfrm 的包围盒按描边色填成细长矩形；线宽超过盒子厚度时把盒子加厚到线宽。
     */
    private fun parseConnector(p: XmlPullParser, map: CoordMap, theme: ThemeColors): ShapeNode? {
        val start = p.depth
        var props: SpProps? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "spPr") props = parseSpPr(p, theme)
        }
        val rect = props?.rect ?: return null
        val color = props.stroke ?: props.fill ?: return null
        val mapped = map.rect(rect)
        if (!mapped.isValid) return null
        val sw = map.w(props.strokeWidth)
        var frame = mapped
        if (sw > 0f && frame.height < sw) {
            val dy = (sw - frame.height) / 2f
            frame = EmuRect(frame.left, frame.top - dy, frame.right, frame.bottom + dy)
        }
        return ShapeNode(
            frame = frame,
            rotation = props.rotation,
            kind = ShapeKind.RECT,
            fillColor = color,
            strokeColor = null,
            strokeWidthEmu = 0f,
            text = null
        )
    }

    private fun parseGroup(
        p: XmlPullParser,
        out: MutableList<SlideNode>,
        map: CoordMap,
        placeholders: Map<String, EmuRect>,
        rels: Map<String, Relationship>,
        zip: ZipFile,
        media: MediaSink,
        theme: ThemeColors,
        depth: Int
    ) {
        val start = p.depth
        var childMap = map
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) return
            if (ev == XmlPullParser.END_TAG && p.depth == start) return
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "grpSpPr" -> childMap = parseGroupTransform(p, map)
                "sp" -> parseShape(p, childMap, placeholders, theme)?.let { out.add(it) }
                "pic" -> parsePicture(p, childMap, rels, zip, media)?.let { out.add(it) }
                "graphicFrame" -> parseGraphicFrame(p, childMap, theme)?.let { out.add(it) }
                "grpSp" -> if (depth < MAX_DEPTH) parseGroup(p, out, childMap, placeholders, rels, zip, media, theme, depth + 1)
                "cxnSp" -> parseConnector(p, childMap, theme)?.let { out.add(it) }
                else -> {}
            }
        }
    }

    /** 组的坐标映射：子空间 chOff/chExt → 外层 off/ext。 */
    private fun parseGroupTransform(p: XmlPullParser, parent: CoordMap): CoordMap {
        val start = p.depth
        var offX = 0f
        var offY = 0f
        var extX = 0f
        var extY = 0f
        var chOffX = 0f
        var chOffY = 0f
        var chExtX = 0f
        var chExtY = 0f
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "off" -> {
                    offX = p.attrLocal("x")?.toFloatOrNull() ?: 0f
                    offY = p.attrLocal("y")?.toFloatOrNull() ?: 0f
                }
                "chOff" -> {
                    chOffX = p.attrLocal("x")?.toFloatOrNull() ?: 0f
                    chOffY = p.attrLocal("y")?.toFloatOrNull() ?: 0f
                }
                "ext" -> {
                    extX = p.attrLocal("cx")?.toFloatOrNull() ?: 0f
                    extY = p.attrLocal("cy")?.toFloatOrNull() ?: 0f
                }
                "chExt" -> {
                    chExtX = p.attrLocal("cx")?.toFloatOrNull() ?: 0f
                    chExtY = p.attrLocal("cy")?.toFloatOrNull() ?: 0f
                }
            }
        }
        if (extX <= 0f || extY <= 0f || chExtX <= 0f || chExtY <= 0f) return parent
        val ratioX = extX / chExtX
        val ratioY = extY / chExtY
        return CoordMap(
            ox = parent.x(offX) - chOffX * ratioX * parent.sx,
            oy = parent.y(offY) - chOffY * ratioY * parent.sy,
            sx = parent.sx * ratioX,
            sy = parent.sy * ratioY
        )
    }

    private fun parseShape(
        p: XmlPullParser,
        map: CoordMap,
        placeholders: Map<String, EmuRect>,
        theme: ThemeColors
    ): ShapeNode? {
        val start = p.depth
        var phType: String? = null
        var phIdx: Int? = null
        var props: SpProps? = null
        var text: TextBody? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "nvSpPr" -> {
                    val ph = readPlaceholder(p)
                    phType = ph?.first
                    phIdx = ph?.second
                }
                "spPr" -> props = parseSpPr(p, theme)
                "txBody" -> text = parseTextBody(p, defaultFontSize(phType), theme)
                "Fallback" -> p.skipCurrentElement()
            }
        }
        val rect = props?.rect ?: placeholderRect(placeholders, phType, phIdx) ?: return null
        val mapped = map.rect(rect)
        if (!mapped.isValid) return null
        val body = text
        val hasPaint = props?.fill != null || props?.stroke != null
        if (!hasPaint && body == null) return null
        return ShapeNode(
            frame = mapped,
            rotation = props?.rotation ?: 0f,
            kind = props?.kind ?: ShapeKind.RECT,
            fillColor = props?.fill,
            strokeColor = props?.stroke,
            strokeWidthEmu = map.w(props?.strokeWidth ?: 0f),
            text = body
        )
    }

    private fun defaultFontSize(phType: String?): Float = when (phType) {
        "title", "ctrTitle" -> 40f
        "subTitle" -> 20f
        "body", "obj" -> 18f
        else -> 16f
    }

    private fun parseSpPr(p: XmlPullParser, theme: ThemeColors): SpProps {
        val start = p.depth
        var rect: EmuRect? = null
        var rotation = 0f
        var kind = ShapeKind.RECT
        var fill: Int? = null
        var stroke: Int? = null
        var strokeWidth = 0f
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> {
                    val r = readXfrm(p)
                    rect = r.first
                    rotation = r.second
                }
                "prstGeom" -> kind = when (p.attrLocal("prst")) {
                    "ellipse", "donut" -> ShapeKind.ELLIPSE
                    "roundRect", "round2SameRect", "round2DiagRect" -> ShapeKind.ROUND_RECT
                    "rect" -> ShapeKind.RECT
                    else -> ShapeKind.OTHER
                }
                "custGeom" -> kind = ShapeKind.OTHER
                "solidFill" -> fill = parseFill(p, theme)
                "gradFill" -> if (fill == null) fill = parseFill(p, theme)
                "noFill" -> fill = null
                "ln" -> {
                    val ln = parseLine(p, theme)
                    stroke = ln.first
                    strokeWidth = ln.second
                }
            }
        }
        return SpProps(rect, rotation, kind, fill, stroke, strokeWidth)
    }

    private fun readXfrm(p: XmlPullParser): Pair<EmuRect?, Float> {
        val start = p.depth
        var rot = (p.attrLocal("rot")?.toFloatOrNull() ?: 0f) / 60000f
        var x = 0f
        var y = 0f
        var cx = 0f
        var cy = 0f
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "off" -> {
                    x = p.attrLocal("x")?.toFloatOrNull() ?: 0f
                    y = p.attrLocal("y")?.toFloatOrNull() ?: 0f
                }
                "ext" -> {
                    cx = p.attrLocal("cx")?.toFloatOrNull() ?: 0f
                    cy = p.attrLocal("cy")?.toFloatOrNull() ?: 0f
                }
            }
        }
        return if (cx > 0f && cy > 0f) EmuRect(x, y, x + cx, y + cy) to rot else null to rot
    }

    /** 读任意填充容器的第一个颜色（solidFill / gradFill / bg 都复用）。 */
    private fun parseFill(p: XmlPullParser, theme: ThemeColors): Int? {
        val start = p.depth
        var color: Int? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            if (color == null && p.name in COLOR_TAGS) color = parseColorElement(p, theme)
        }
        return color
    }

    private fun parseLine(p: XmlPullParser, theme: ThemeColors): Pair<Int?, Float> {
        val start = p.depth
        var color: Int? = null
        var width = p.attrLocal("w")?.toFloatOrNull() ?: 0f
        var noFill = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "noFill" -> noFill = true
                "solidFill", "gradFill" -> color = parseFill(p, theme)
            }
        }
        return (if (noFill) null else color) to width
    }

    /** 颜色元素：读 val / lastClr，再应用 lumMod/lumOff/shade/tint 子元素。 */
    private fun parseColorElement(p: XmlPullParser, theme: ThemeColors): Int? {
        val start = p.depth
        val base: Int = when (p.name) {
            "srgbClr" -> hexColor(p.attrLocal("val"))
            "sysClr" -> hexColor(p.attrLocal("lastClr")) ?: 0xFF000000.toInt()
            "prstClr" -> presetColor(p.attrLocal("val"))
            "schemeClr" -> p.attrLocal("val")?.let { theme.resolve(it) }
            else -> null
        } ?: return null
        val mods = ArrayList<Pair<String, Float>>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            val value = p.attrLocal("val")?.toFloatOrNull()
            if (value != null) mods.add(p.name to value / 100000f)
        }
        return applyColorMods(base, mods)
    }

    /**
     * 应用 DrawingML 颜色修饰：shade / tint / lumMod / lumOff / alpha / alphaMod。
     * 注意 lumOff 是亮度偏移量（val=40000 表示 +40%），不是乘数；alpha 小于 1 时保留为半透明色（如 7% 的水印底板）。
     */
    private fun applyColorMods(base: Int, mods: List<Pair<String, Float>>): Int {
        if (mods.isEmpty()) return base
        var r = (base shr 16) and 0xFF
        var g = (base shr 8) and 0xFF
        var b = base and 0xFF
        var a = ((base ushr 24) and 0xFF) / 255f
        for ((name, v) in mods) {
            when (name) {
                "shade" -> {
                    r = (r * v).toInt().coerceIn(0, 255)
                    g = (g * v).toInt().coerceIn(0, 255)
                    b = (b * v).toInt().coerceIn(0, 255)
                }
                "tint" -> {
                    r = (r + (255 - r) * (1f - v)).toInt().coerceIn(0, 255)
                    g = (g + (255 - g) * (1f - v)).toInt().coerceIn(0, 255)
                    b = (b + (255 - b) * (1f - v)).toInt().coerceIn(0, 255)
                }
                "lumMod", "lumOff" -> {
                    val hsv = rgbToHsv(r, g, b)
                    hsv[2] = if (name == "lumMod") hsv[2] * v else hsv[2] + v
                    val rgb = hsvToRgb(hsv[0], hsv[1], hsv[2].coerceIn(0f, 1f))
                    r = (rgb shr 16) and 0xFF
                    g = (rgb shr 8) and 0xFF
                    b = rgb and 0xFF
                }
                "alpha", "alphaMod" -> a *= v
            }
        }
        val alpha = (a.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return (alpha shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun rgbToHsv(r: Int, g: Int, b: Int): FloatArray {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val max = maxOf(rf, gf, bf)
        val min = minOf(rf, gf, bf)
        val delta = max - min
        var h = when {
            delta == 0f -> 0f
            max == rf -> 60f * (((gf - bf) / delta) % 6f)
            max == gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }
        if (h < 0f) h += 360f
        val s = if (max == 0f) 0f else delta / max
        return floatArrayOf(h, s, max)
    }

    private fun hsvToRgb(h: Float, s: Float, v: Float): Int {
        val c = v * s
        val x = c * (1f - kotlin.math.abs(((h / 60f) % 2f) - 1f))
        val m = v - c
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun parsePicture(
        p: XmlPullParser,
        map: CoordMap,
        rels: Map<String, Relationship>,
        zip: ZipFile,
        media: MediaSink
    ): PictureNode? {
        val start = p.depth
        var rect: EmuRect? = null
        var rotation = 0f
        var rid: String? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> {
                    val r = readXfrm(p)
                    rect = r.first
                    rotation = r.second
                }
                "blip" -> if (rid == null) rid = p.attrLocal("embed") ?: p.attrLocal("link")
                "Fallback" -> p.skipCurrentElement()
            }
        }
        val frame = rect ?: return null
        val rel = rid?.let { rels[it] } ?: return null
        if (rel.external) return null
        val path = media.extract(zip, rel.target) ?: return null
        val mapped = map.rect(frame)
        if (!mapped.isValid) return null
        return PictureNode(frame = mapped, rotation = rotation, path = path)
    }

    private fun parseGraphicFrame(p: XmlPullParser, map: CoordMap, theme: ThemeColors): TableNode? {
        val start = p.depth
        var rect: EmuRect? = null
        var rotation = 0f
        var table: TableNode? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "xfrm" -> {
                    val r = readXfrm(p)
                    rect = r.first
                    rotation = r.second
                }
                "tbl" -> table = parseTable(p, theme)
                "chart", "diagram" -> p.skipCurrentElement()
            }
        }
        val t = table ?: return null
        val frame = rect ?: return null
        val mapped = map.rect(frame)
        if (!mapped.isValid) return null
        return t.copy(
            frame = mapped,
            rotation = rotation,
            columnWidths = t.columnWidths.map { map.w(it) },
            rowHeights = t.rowHeights.map { map.h(it) }
        )
    }

    private fun parseTable(p: XmlPullParser, theme: ThemeColors): TableNode? {
        val start = p.depth
        val colWidths = ArrayList<Float>()
        val rowHeights = ArrayList<Float>()
        val cells = ArrayList<TableCellNode>()
        var row = -1
        var colCursor = 0
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "gridCol" -> colWidths.add(p.attrLocal("w")?.toFloatOrNull() ?: 0f)
                "tr" -> {
                    row++
                    colCursor = 0
                    rowHeights.add(p.attrLocal("h")?.toFloatOrNull() ?: 0f)
                }
                "tc" -> {
                    if (cells.size < 600) {
                        val cell = parseTableCell(p, row, colCursor, theme)
                        cells.add(cell)
                        colCursor += cell.colSpan
                    } else {
                        p.skipCurrentElement()
                    }
                }
            }
        }
        if (colWidths.isEmpty() || rowHeights.isEmpty()) return null
        return TableNode(
            frame = EmuRect(0f, 0f, colWidths.sum(), rowHeights.sum()),
            columnWidths = colWidths,
            rowHeights = rowHeights,
            cells = cells
        )
    }

    private fun parseTableCell(p: XmlPullParser, row: Int, col: Int, theme: ThemeColors): TableCellNode {
        val start = p.depth
        var fill: Int? = null
        var text: TextBody? = null
        val colSpan = (p.attrLocal("gridSpan")?.toIntOrNull() ?: 1).coerceIn(1, 20)
        val rowSpan = (p.attrLocal("rowSpan")?.toIntOrNull() ?: 1).coerceIn(1, 60)
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "tcPr" -> fill = parseFill(p, theme)
                "txBody" -> text = parseTextBody(p, 14f, theme)
            }
        }
        return TableCellNode(row, col, rowSpan, colSpan, fill, text)
    }

    private fun parseTextBody(p: XmlPullParser, baseSize: Float, theme: ThemeColors): TextBody? {
        val start = p.depth
        var anchor = VerticalAnchor.TOP
        var insetL = 91440f
        var insetR = 91440f
        var insetT = 45720f
        var insetB = 45720f
        var wrap = true
        // normAutofit：PowerPoint 溢出时自动缩小字号 / 压缩行距（fontScale、lnSpcReduction 均为千分比）
        var autoScale = 1f
        var autoReduce = 0f
        val paragraphs = ArrayList<TextParagraph>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "bodyPr" -> {
                    anchor = when (p.attrLocal("anchor")) {
                        "ctr" -> VerticalAnchor.MIDDLE
                        "b" -> VerticalAnchor.BOTTOM
                        else -> VerticalAnchor.TOP
                    }
                    p.attrLocal("lIns")?.toFloatOrNull()?.let { insetL = it }
                    p.attrLocal("rIns")?.toFloatOrNull()?.let { insetR = it }
                    p.attrLocal("tIns")?.toFloatOrNull()?.let { insetT = it }
                    p.attrLocal("bIns")?.toFloatOrNull()?.let { insetB = it }
                    wrap = p.attrLocal("wrap") != "none"
                }
                "normAutofit" -> {
                    p.attrLocal("fontScale")?.toFloatOrNull()?.let { autoScale = (it / 100000f).coerceIn(0.2f, 1f) }
                    p.attrLocal("lnSpcReduction")?.toFloatOrNull()?.let { autoReduce = (it / 100000f).coerceIn(0f, 0.5f) }
                }
                "p" -> parseParagraph(p, baseSize, theme, HorizontalAlign.LEFT)?.let { paragraphs.add(it) }
            }
        }
        if (paragraphs.isEmpty()) return null
        val finalParagraphs = if (autoScale < 0.999f || autoReduce > 0f) {
            val factor = 1f - autoReduce
            paragraphs.map { para ->
                para.copy(
                    runs = para.runs.map { run -> run.copy(sizePt = run.sizePt * autoScale) },
                    lineSpacing = (para.lineSpacing * factor).coerceIn(0.5f, 3f),
                    lineSpacingExactPt = para.lineSpacingExactPt * autoScale
                )
            }
        } else {
            paragraphs
        }
        return TextBody(finalParagraphs, anchor, HorizontalAlign.LEFT, insetL, insetR, insetT, insetB, wrap)
    }

    private fun parseParagraph(
        p: XmlPullParser,
        baseSize: Float,
        theme: ThemeColors,
        inheritedAlign: HorizontalAlign
    ): TextParagraph? {
        val start = p.depth
        var align = inheritedAlign
        var level = 0
        var bullet = false
        var spaceBefore = 0f
        var spaceAfter = 0f
        var lineSpacing = 1f
        var lineSpacingExactPt = 0f
        val runs = ArrayList<TextRun>()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "pPr" -> {
                    level = (p.attrLocal("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
                    align = when (p.attrLocal("algn")) {
                        "ctr" -> HorizontalAlign.CENTER
                        "r" -> HorizontalAlign.RIGHT
                        "just", "dist" -> HorizontalAlign.JUSTIFY
                        "l" -> HorizontalAlign.LEFT
                        else -> inheritedAlign
                    }
                }
                "buChar", "buAutoNum", "buBlip" -> bullet = true
                "buNone" -> bullet = false
                // 注意：具体数值在子元素里 —— <a:spcBef><a:spcPts val="600"/></a:spcBef>、<a:lnSpc><a:spcPct val="125000"/></a:lnSpc>
                "spcBef" -> readSpacing(p)?.let { (_, pts) -> if (pts != null && pts > 0f) spaceBefore = pts }
                "spcAft" -> readSpacing(p)?.let { (_, pts) -> if (pts != null && pts > 0f) spaceAfter = pts }
                "lnSpc" -> readSpacing(p)?.let { (pct, pts) ->
                    if (pts != null && pts > 0f) {
                        lineSpacingExactPt = pts.coerceIn(4f, 400f)
                    } else if (pct != null) {
                        lineSpacing = pct.coerceIn(0.5f, 3f)
                    }
                }
                "r", "fld" -> parseRun(p, baseSize, level, theme)?.let { runs.add(it) }
                "br" -> runs.add(TextRun("\n", baseSize * levelScale(level)))
            }
        }
        if (runs.isEmpty()) return null
        if (runs.joinToString("") { it.text }.isBlank()) return null
        return TextParagraph(runs, align, level, bullet, spaceBefore, lineSpacing, spaceAfter, lineSpacingExactPt)
    }

    /** 读 lnSpc / spcBef / spcAft 的子元素：spcPct 返回百分比小数（125000 → 1.25），spcPts 返回 pt（1200 → 12） */
    private fun readSpacing(p: XmlPullParser): Pair<Float?, Float?>? {
        val start = p.depth
        var pct: Float? = null
        var pts: Float? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            val v = p.attrLocal("val")?.toFloatOrNull() ?: continue
            when (p.name) {
                "spcPct" -> pct = v / 100000f
                "spcPts" -> pts = v / 100f
            }
        }
        return if (pct != null || pts != null) pct to pts else null
    }

    private fun parseRun(p: XmlPullParser, baseSize: Float, level: Int, theme: ThemeColors): TextRun? {
        val start = p.depth
        var size = baseSize * levelScale(level)
        var bold = false
        var italic = false
        var underline = false
        var color: Int? = null
        val sb = StringBuilder()
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "rPr" -> {
                    size = (p.attrLocal("sz")?.toFloatOrNull()?.div(100f)) ?: size
                    bold = p.attrLocal("b").let { it == "1" || it == "true" }
                    italic = p.attrLocal("i").let { it == "1" || it == "true" }
                    underline = (p.attrLocal("u") ?: "none") != "none"
                }
                "solidFill" -> color = parseFill(p, theme)
                "srgbClr", "schemeClr", "sysClr", "prstClr" -> if (color == null) color = parseColorElement(p, theme)
                "t" -> sb.append(p.readElementText())
            }
        }
        if (sb.isEmpty()) return null
        return TextRun(sb.toString(), size.coerceIn(6f, 96f), bold, italic, underline, color)
    }

    private fun levelScale(level: Int): Float = (1f - level * 0.08f).coerceAtLeast(0.6f)

    private fun readPlaceholder(p: XmlPullParser): Pair<String?, Int?>? {
        val start = p.depth
        var type: String? = null
        var idx: Int? = null
        var found = false
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            if (p.name == "ph") {
                found = true
                type = p.attrLocal("type") ?: "body"
                idx = p.attrLocal("idx")?.toIntOrNull()
            }
        }
        return if (found) type to idx else null
    }

    private fun placeholderRect(placeholders: Map<String, EmuRect>, type: String?, idx: Int?): EmuRect? {
        // 标题占位符在 slide 与 layout 里可能分别写成 title / ctrTitle，正文与副标题同理，需要互相兜一层
        val names = if (type == null) listOf("body") else PH_ALIASES[type] ?: listOf(type)
        for (name in names) placeholders["t:$name"]?.let { return it }
        if (idx != null) placeholders["i:$idx"]?.let { return it }
        return null
    }

    private val PH_ALIASES = mapOf(
        "title" to listOf("title", "ctrTitle"),
        "ctrTitle" to listOf("ctrTitle", "title"),
        "body" to listOf("body", "subTitle", "obj"),
        "obj" to listOf("obj", "body", "subTitle"),
        "subTitle" to listOf("subTitle", "body", "obj")
    )

    private fun parseBackground(p: XmlPullParser, theme: ThemeColors): Int? {
        val start = p.depth
        var color: Int? = null
        while (true) {
            val ev = p.next()
            if (ev == XmlPullParser.END_DOCUMENT) break
            if (ev == XmlPullParser.END_TAG && p.depth == start) break
            if (ev != XmlPullParser.START_TAG) continue
            when (p.name) {
                "solidFill", "gradFill" -> color = parseFill(p, theme)
            }
        }
        return color
    }

    /**
     * 占位符位置继承：slide 的 `<p:spPr/>` 常为空，位置写在 slideLayout；部分导出器（LibreOffice 等）
     * 连 layout 的 sp 也不写 xfrm，还要继续往 slideMaster 找。layout 的结果覆盖 master。
     */
    private fun placeholdersFor(zip: ZipFile, layoutPath: String): Map<String, EmuRect> {
        val fromLayout = collectPlaceholders(zip, layoutPath)
        val layoutDir = layoutPath.substringBeforeLast('/', "")
        val relsName = "$layoutDir/_rels/${layoutPath.substringAfterLast('/')}.rels"
        val masterPath = Ooxml.readRelationships(zip, relsName, layoutDir)
            .values.firstOrNull { it.type.contains("slideMaster") }?.target
            ?: return fromLayout
        val fromMaster = collectPlaceholders(zip, masterPath)
        if (fromMaster.isEmpty()) return fromLayout
        val merged = HashMap<String, EmuRect>(fromMaster)
        merged.putAll(fromLayout)
        return merged
    }

    /** 收集 slideLayout / slideMaster 中占位符的位置，供 slide 上没有 xfrm 的 ph 继承。 */
    private fun collectPlaceholders(zip: ZipFile, path: String): Map<String, EmuRect> {
        val xml = ZipSupport.readEntryText(zip, path) ?: return EMPTY_PLACEHOLDERS
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        val map = HashMap<String, EmuRect>()
        var pendingType: String? = null
        var pendingIdx: Int? = null
        var guard = 0
        while (p.next() != XmlPullParser.END_DOCUMENT && guard++ < 200_000) {
            if (p.eventType != XmlPullParser.START_TAG) continue
            when (p.name) {
                "ph" -> {
                    pendingType = p.attrLocal("type") ?: "body"
                    pendingIdx = p.attrLocal("idx")?.toIntOrNull()
                }
                "xfrm" -> {
                    val rect = readXfrm(p).first
                    if (rect != null) {
                        pendingType?.let { map.putIfAbsent("t:$it", rect) }
                        pendingIdx?.let { map.putIfAbsent("i:$it", rect) }
                    }
                    pendingType = null
                    pendingIdx = null
                }
            }
        }
        return map
    }

    private fun readSlideSize(zip: ZipFile): Pair<Float, Float> {
        val xml = ZipSupport.readEntryText(zip, "ppt/presentation.xml") ?: return 12192000f to 6858000f
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "sldSz") {
                val cx = p.attrLocal("cx")?.toFloatOrNull() ?: 0f
                val cy = p.attrLocal("cy")?.toFloatOrNull() ?: 0f
                if (cx > 0f && cy > 0f) return cx to cy
            }
        }
        return 12192000f to 6858000f
    }

    private fun hexColor(value: String?): Int? {
        if (value == null) return null
        val v = value.trim().removePrefix("#")
        val hex = when (v.length) {
            6 -> v
            8 -> v.substring(2)
            else -> return null
        }
        val rgb = hex.toLongOrNull(16) ?: return null
        return (0xFF shl 24) or rgb.toInt()
    }

    private fun presetColor(name: String?): Int? = when (name) {
        "black" -> 0xFF000000.toInt()
        "white" -> 0xFFFFFFFF.toInt()
        "red" -> 0xFFFF0000.toInt()
        "green" -> 0xFF008000.toInt()
        "blue" -> 0xFF0000FF.toInt()
        "yellow" -> 0xFFFFFF00.toInt()
        "gray", "grey" -> 0xFF808080.toInt()
        "ltGray" -> 0xFFD3D3D3.toInt()
        "dkGray" -> 0xFFA9A9A9.toInt()
        "orange" -> 0xFFFFA500.toInt()
        else -> null
    }

    private val COLOR_TAGS = setOf("srgbClr", "schemeClr", "sysClr", "prstClr")

    /** 主题配色：clrScheme + 默认 clrMap（tx1→dk1、bg1→lt1、tx2→dk2、bg2→lt2）。 */
    private class ThemeColors(private val colors: Map<String, Int>) {
        fun resolve(name: String): Int? = when (name) {
            "tx1" -> colors["dk1"]
            "bg1" -> colors["lt1"]
            "tx2" -> colors["dk2"]
            "bg2" -> colors["lt2"]
            else -> colors[name]
        } ?: colors[name] ?: colors["dk1"]

        companion object {
            fun load(zip: ZipFile): ThemeColors {
                val xml = ZipSupport.readEntryText(zip, "ppt/theme/theme1.xml") ?: return ThemeColors(emptyMap())
                val map = HashMap<String, Int>()
                val p = XmlParsers.newParser()
                p.setInput(StringReader(xml))
                var inScheme = false
                var schemeDepth = 0
                var current: String? = null
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    when (p.eventType) {
                        XmlPullParser.START_TAG -> when (p.name) {
                            "clrScheme" -> {
                                inScheme = true
                                schemeDepth = p.depth
                            }
                            "srgbClr" -> if (inScheme) current?.let { name ->
                                hexColor(p.attrLocal("val"))?.let { map.putIfAbsent(name, it) }
                            }
                            "sysClr" -> if (inScheme) current?.let { name ->
                                hexColor(p.attrLocal("lastClr"))?.let { map.putIfAbsent(name, it) }
                            }
                            else -> if (inScheme && p.depth == schemeDepth + 1) current = p.name
                        }
                        XmlPullParser.END_TAG -> {
                            if (inScheme && p.depth == schemeDepth) inScheme = false
                            if (inScheme && p.depth == schemeDepth + 1) current = null
                        }
                        else -> {}
                    }
                }
                return ThemeColors(map)
            }
        }
    }
}
