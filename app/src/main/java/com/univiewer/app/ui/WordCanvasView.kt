package com.univiewer.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.univiewer.app.model.GridBorders
import com.univiewer.app.model.WordAlign
import com.univiewer.app.model.WordBlock
import com.univiewer.app.model.WordCanvas
import com.univiewer.app.model.WordParagraph
import com.univiewer.app.model.WordVAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** 单元格内边距（pt，对齐 Word 默认左右 0.08in ≈ 5.4pt / 上下 0） */
private const val CELL_PAD_X_PT = 5.4f
private const val CELL_PAD_Y_PT = 1.6f

/** 分页后的页面：尺寸与全部绘制项均以「页宽 = pageWidthPx」的像素坐标表示 */
internal data class WordLayoutPage(
    val number: Int,
    val widthPx: Float,
    val heightPx: Float,
    val items: List<WordPageItem>
)

internal sealed interface WordPageItem {
    /** 整段或按行分页后的文字带：[bandTop]..[bandBottom] 是 layout 中落在本页的行区间 */
    data class Text(
        val layout: TextLayoutResult,
        val x: Float,
        val y: Float,
        val bandTop: Float,
        val bandBottom: Float,
        val clipX: Float,
        val clipWidth: Float
    ) : WordPageItem

    /** 表格单元格的底色 / 边框（圆角矩形近似为四边线） */
    data class RectItem(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val fill: Int? = null,
        val borderMask: Int = 0,
        val borderColor: Int = 0xFF808080.toInt(),
        val borderWidth: Float = 1f
    ) : WordPageItem

    data class ImageItem(val path: String, val x: Float, val y: Float, val w: Float, val h: Float) : WordPageItem
}

private class MeasuredCell(
    val paragraphs: List<Pair<TextLayoutResult, WordParagraph>>,
    val height: Float
)

/**
 * Word 原版式排版引擎：给定页宽（像素），把 [WordCanvas] 的块流排成若干页。
 * - 页边距按 pgMar 等比换算；内容宽 = 页宽 − 左右边距；
 * - 段落按 runs 生成 AnnotatedString（字号/粗斜体/下划线/删除线/颜色/高亮/项目符号），
 *   TextIndent 处理首行缩进与悬挂缩进，行高按 lineSpacing / exact / atLeast 换算；
 * - 分页：整段放不下时按行带切到下一页（bandTop/bandBottom 记录本页显示的行区间）；
 * - 表格按列宽/行高逐行排版，支持列合并（colSpan）与行合并（rowSpan），单元格内边距与垂直对齐；
 * - 图片按 wp:extent 尺寸排版，超宽等比缩小，按对齐方式居中/靠右。
 */
internal fun layoutWordPages(
    doc: WordCanvas,
    pageWidthPx: Float,
    measurer: TextMeasurer,
    density: Float,
    fontScale: Float
): List<WordLayoutPage> {
    if (doc.pageWidthPt <= 0f || doc.pageHeightPt <= 0f || pageWidthPx <= 0f) return emptyList()
    val pxPerPt = pageWidthPx / doc.pageWidthPt
    val pageW = pageWidthPx
    val pageH = pageWidthPx * doc.pageHeightPt / doc.pageWidthPt
    val marginL = doc.marginLeftPt * pxPerPt
    val marginT = doc.marginTopPt * pxPerPt
    val contentW = (doc.contentWidthPt * pxPerPt).coerceAtLeast(24f)
    val contentBottom = pageH - doc.marginBottomPt * pxPerPt
    val pages = ArrayList<WordLayoutPage>()
    var items = ArrayList<WordPageItem>()
    var y = marginT

    fun sp(px: Float): TextUnit = TextUnit(canvasFontSp(px, density, fontScale), TextUnitType.Sp)

    fun newPage() {
        pages.add(WordLayoutPage(pages.size + 1, pageW, pageH, items))
        items = ArrayList()
        y = marginT
    }

    fun buildParagraph(p: WordParagraph, availW: Float): TextLayoutResult {
        val annotated = buildAnnotatedString {
            val marker = p.listMarker
            if (!marker.isNullOrEmpty()) {
                val base = p.runs.firstOrNull()
                withStyle(
                    SpanStyle(
                        color = Color(base?.color ?: 0xFF000000.toInt()),
                        fontSize = sp((base?.sizePt ?: 10.5f) * pxPerPt),
                        fontWeight = if (base?.bold == true) FontWeight.Bold else FontWeight.Normal
                    )
                ) {
                    append(marker)
                    append('\u00A0')
                }
            }
            for (run in p.runs) {
                val deco = when {
                    run.underline && run.strike -> TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                    run.underline -> TextDecoration.Underline
                    run.strike -> TextDecoration.LineThrough
                    else -> null
                }
                withStyle(
                    SpanStyle(
                        color = Color(run.color),
                        fontSize = sp(run.sizePt * pxPerPt),
                        fontWeight = if (run.bold) FontWeight.Bold else FontWeight.Normal,
                        fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                        textDecoration = deco,
                        background = run.highlight?.let { Color(it) } ?: Color.Unspecified
                    )
                ) { append(run.text) }
            }
        }
        val maxFontPx = (p.runs.maxOfOrNull { it.sizePt } ?: 10.5f) * pxPerPt
        val baseLinePx = maxFontPx * 1.22f
        val exact = p.lineSpacingExactPt
        val linePx = when {
            exact == null -> baseLinePx * p.lineSpacing
            p.lineSpacingAtLeast -> maxOf(baseLinePx * p.lineSpacing, exact * pxPerPt)
            else -> exact * pxPerPt
        }
        val style = TextStyle(
            textAlign = when (p.align) {
                WordAlign.CENTER -> TextAlign.Center
                WordAlign.RIGHT -> TextAlign.End
                WordAlign.JUSTIFY -> TextAlign.Justify
                else -> TextAlign.Start
            },
            textIndent = TextIndent(sp(p.firstLineIndentPt * pxPerPt), 0.sp),
            lineHeight = sp(linePx.coerceAtLeast(1f)),
            lineHeightStyle = LineHeightStyle(alignment = LineHeightStyle.Alignment.Center, trim = LineHeightStyle.Trim.None)
        )
        return measurer.measure(annotated, style, constraints = Constraints(maxWidth = availW.roundToInt().coerceAtLeast(8)))
    }

    var guard = 0
    for (block in doc.blocks) {
        if (pages.size >= 60 || guard++ > 30_000) {
            break
        }
        when (block) {
            WordBlock.PageBreak -> if (items.isNotEmpty()) newPage()

            is WordBlock.Paragraph -> {
                val p = block.paragraph
                if (p.pageBreakBefore && items.isNotEmpty()) newPage()
                val indentL = p.indentLeftPt * pxPerPt
                val indentR = p.indentRightPt * pxPerPt
                val availW = (contentW - indentL - indentR).coerceAtLeast(24f)
                val layout = buildParagraph(p, availW)
                val totalH = layout.size.height.toFloat()
                val x = marginL + indentL
                val atTop = y <= marginT + 0.5f
                var before = if (atTop) 0f else p.spaceBeforePt * pxPerPt
                val firstLineH = if (layout.lineCount > 0) layout.getLineBottom(0) else totalH
                if (y + before + firstLineH > contentBottom + 0.5f && y > marginT + 0.5f) {
                    newPage()
                    before = 0f
                }
                y += before
                if (y + totalH <= contentBottom + 0.5f) {
                    items.add(WordPageItem.Text(layout, x, y, bandTop = 0f, bandBottom = totalH, clipX = marginL, clipWidth = contentW))
                    y += totalH
                } else {
                    // 超长段落（或整段高度超过一页）按行带切页
                    var lineStart = 0
                    val lineCount = layout.lineCount
                    var placedAny = false
                    while (lineStart < lineCount) {
                        val avail = contentBottom - y
                        var lineEnd = lineStart
                        while (lineEnd < lineCount && layout.getLineBottom(lineEnd) - layout.getLineTop(lineStart) <= avail + 0.5f) lineEnd++
                        if (lineEnd == lineStart) {
                            if (!placedAny && y <= marginT + 0.5f) {
                                // 单行比整页还高（极端字号）：强行放一行，避免死循环
                                lineEnd = lineStart + 1
                            } else {
                                newPage()
                                placedAny = false
                                continue
                            }
                        }
                        val bandTop = layout.getLineTop(lineStart)
                        val bandBottom = layout.getLineBottom(lineEnd - 1)
                        items.add(WordPageItem.Text(layout, x, y, bandTop = bandTop, bandBottom = bandBottom, clipX = marginL, clipWidth = contentW))
                        y += bandBottom - bandTop
                        lineStart = lineEnd
                        placedAny = true
                        if (lineStart < lineCount) {
                            newPage()
                            placedAny = false
                        }
                    }
                }
                y += p.spaceAfterPt * pxPerPt
            }

            is WordBlock.Image -> {
                val w0 = block.widthPt * pxPerPt
                val h0 = block.heightPt * pxPerPt
                if (w0 <= 0f || h0 <= 0f) continue
                val fit = if (w0 > contentW) contentW / w0 else 1f
                val w = w0 * fit
                val h = h0 * fit
                if (y + h > contentBottom + 0.5f && y > marginT + 0.5f) newPage()
                val x = when (block.align) {
                    WordAlign.CENTER -> marginL + (contentW - w) / 2f
                    WordAlign.RIGHT -> marginL + contentW - w
                    else -> marginL
                }
                items.add(WordPageItem.ImageItem(block.path, x, y, w, h))
                y += h
            }

            is WordBlock.Table -> {
                val t = block.table
                if (t.columnsPt.isEmpty() || t.rows.isEmpty()) continue
                val totalPt = t.columnsPt.sum().takeIf { it > 0f } ?: continue
                val fit = if (totalPt > doc.contentWidthPt) doc.contentWidthPt / totalPt else 1f
                val widths = FloatArray(t.columnsPt.size) { t.columnsPt[it] * fit * pxPerPt }
                val tableW = widths.sum()
                val tableX = when (t.align) {
                    WordAlign.CENTER -> marginL + (contentW - tableW) / 2f
                    WordAlign.RIGHT -> marginL + contentW - tableW
                    else -> marginL
                }
                val padX = CELL_PAD_X_PT * pxPerPt
                val padY = CELL_PAD_Y_PT * pxPerPt
                val borderW = (0.75f * pxPerPt).coerceAtLeast(1f)

                // 1) 测量每个单元格（只处理段落；单元格内图片暂不绘制）
                val measured: Array<Array<MeasuredCell>> = Array(t.rows.size) { r ->
                    val row = t.rows[r]
                    Array(row.cells.size) { ci ->
                        val cell = row.cells[ci]
                        val colStart = cell.colStart.coerceIn(0, widths.size - 1)
                        val endCol = (colStart + cell.colSpan).coerceAtMost(widths.size)
                        var cw = 0f
                        for (k in colStart until endCol) cw += widths[k]
                        val innerW = (cw - padX * 2).coerceAtLeast(16f)
                        val list = ArrayList<Pair<TextLayoutResult, WordParagraph>>()
                        var h = padY * 2
                        for (b in cell.blocks) {
                            if (b is WordBlock.Paragraph) {
                                val para = b.paragraph
                                val avail = (innerW - (para.indentLeftPt + para.indentRightPt) * pxPerPt).coerceAtLeast(16f)
                                val layout = buildParagraph(para, avail)
                                list.add(layout to para)
                                h += layout.size.height
                            }
                        }
                        MeasuredCell(list, h)
                    }
                }

                // 2) 行高：取本行非跨行单元格的最大高度；纵向合并格内容更高时补到最后一行
                val rowHeights = FloatArray(t.rows.size)
                val defaultLineH = 13.5f * pxPerPt
                for (r in t.rows.indices) {
                    var h = (t.rows[r].minHeightPt * pxPerPt).coerceAtLeast(0f)
                    for ((ci, cell) in t.rows[r].cells.withIndex()) {
                        if (cell.rowSpan > 1) continue
                        h = maxOf(h, measured[r][ci].height)
                    }
                    rowHeights[r] = if (h <= 0f) defaultLineH else h
                }
                for (r in t.rows.indices) {
                    for ((ci, cell) in t.rows[r].cells.withIndex()) {
                        if (cell.rowSpan <= 1) continue
                        val end = (r + cell.rowSpan).coerceAtMost(t.rows.size)
                        var span = 0f
                        for (k in r until end) span += rowHeights[k]
                        val need = measured[r][ci].height
                        if (need > span) rowHeights[end - 1] += need - span
                    }
                }

                // 3) 逐行落页（行放不下时整行换页）
                for (r in t.rows.indices) {
                    val rowH = rowHeights[r]
                    if (y + rowH > contentBottom + 0.5f && y > marginT + 0.5f) newPage()
                    for ((ci, cell) in t.rows[r].cells.withIndex()) {
                        val colStart = cell.colStart.coerceIn(0, widths.size - 1)
                        val endCol = (colStart + cell.colSpan).coerceAtMost(widths.size)
                        var cx = tableX
                        for (k in 0 until colStart) cx += widths[k]
                        var cw = 0f
                        for (k in colStart until endCol) cw += widths[k]
                        // 跨行单元格总高（不超出本页底部）
                        val endRow = (r + cell.rowSpan).coerceAtMost(t.rows.size)
                        var ch = 0f
                        for (k in r until endRow) ch += rowHeights[k]
                        val visibleH = minOf(ch, (contentBottom - y).coerceAtLeast(rowH))

                        val fill = cell.shading
                        val mask = if (cell.borders != 0) cell.borders else t.defaultBorders
                        val bColor = if (cell.borders != 0) cell.borderColor else t.defaultBorderColor
                        if (fill != null || mask != 0) {
                            items.add(
                                WordPageItem.RectItem(
                                    x = cx, y = y, w = cw, h = visibleH,
                                    fill = fill,
                                    borderMask = if (ch <= visibleH + 0.5f) mask else (mask and GridBorders.TOP.inv()),
                                    borderColor = bColor,
                                    borderWidth = borderW
                                )
                            )
                        }
                        val mc = measured[r][ci]
                        if (mc.paragraphs.isNotEmpty()) {
                            val vOff = when (cell.vAlign) {
                                WordVAlign.CENTER -> ((ch - mc.height) / 2f).coerceAtLeast(0f)
                                WordVAlign.BOTTOM -> (ch - mc.height).coerceAtLeast(0f)
                                else -> 0f
                            }
                            var ty = y + vOff + padY
                            for ((layout, para) in mc.paragraphs) {
                                val lh = layout.size.height.toFloat()
                                items.add(
                                    WordPageItem.Text(
                                        layout = layout,
                                        x = cx + padX + para.indentLeftPt * pxPerPt,
                                        y = ty,
                                        bandTop = 0f,
                                        bandBottom = lh,
                                        clipX = cx,
                                        clipWidth = cw
                                    )
                                )
                                ty += lh
                            }
                        }
                    }
                    y += rowH
                }
            }
        }
    }
    if (items.isNotEmpty() || pages.isEmpty()) {
        pages.add(WordLayoutPage(pages.size + 1, pageW, pageH, items))
    }
    return pages
}

/* --------------------------------- 绘制 --------------------------------- */

@Composable
private fun WordPageCanvas(
    page: WordLayoutPage,
    images: Map<String, ImageBitmap>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier.background(Color.White)) {
        if (page.widthPx <= 0f || page.heightPx <= 0f) return@Canvas
        val k = size.width / page.widthPx
        drawRect(Color.White, size = Size(page.widthPx * k, page.heightPx * k))
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            clipRect(0f, 0f, page.widthPx, page.heightPx) {
                for (item in page.items) drawWordItem(item, images)
            }
        }
    }
}

private fun DrawScope.drawWordItem(item: WordPageItem, images: Map<String, ImageBitmap>) {
    when (item) {
        is WordPageItem.Text -> {
            val bandH = (item.bandBottom - item.bandTop).coerceAtLeast(1f)
            clipRect(item.clipX, item.y, item.clipX + item.clipWidth, item.y + bandH) {
                drawText(item.layout, topLeft = Offset(item.x, item.y - item.bandTop))
            }
        }
        is WordPageItem.RectItem -> {
            if (item.fill != null) drawRect(Color(item.fill), Offset(item.x, item.y), Size(item.w, item.h))
            if (item.borderMask != 0) {
                val c = Color(item.borderColor)
                val sw = item.borderWidth
                val l = item.x
                val t = item.y
                val r = item.x + item.w
                val b = item.y + item.h
                if (item.borderMask and GridBorders.TOP != 0) drawLine(c, Offset(l, t), Offset(r, t), strokeWidth = sw)
                if (item.borderMask and GridBorders.BOTTOM != 0) drawLine(c, Offset(l, b), Offset(r, b), strokeWidth = sw)
                if (item.borderMask and GridBorders.LEFT != 0) drawLine(c, Offset(l, t), Offset(l, b), strokeWidth = sw)
                if (item.borderMask and GridBorders.RIGHT != 0) drawLine(c, Offset(r, t), Offset(r, b), strokeWidth = sw)
            }
        }
        is WordPageItem.ImageItem -> {
            val bmp = images[item.path]
            if (bmp != null) {
                drawImage(
                    image = bmp,
                    dstOffset = IntOffset(item.x.roundToInt(), item.y.roundToInt()),
                    dstSize = IntSize(item.w.roundToInt().coerceAtLeast(1), item.h.roundToInt().coerceAtLeast(1))
                )
            } else {
                drawRect(Color(0xFFEFEFEF), Offset(item.x, item.y), Size(item.w, item.h))
            }
        }
    }
}

/** 收集页面模型里引用的全部图片路径（正文 + 表格单元格内） */
private fun collectWordImagePaths(blocks: List<WordBlock>, out: MutableSet<String>) {
    for (b in blocks) {
        when (b) {
            is WordBlock.Image -> out.add(b.path)
            is WordBlock.Table -> for (row in b.table.rows) for (c in row.cells) collectWordImagePaths(c.blocks, out)
            else -> {}
        }
    }
}

@Composable
private fun rememberWordCanvasImages(doc: WordCanvas): Map<String, ImageBitmap> {
    val state = remember(doc) { mutableStateMapOf<String, ImageBitmap>() }
    LaunchedEffect(doc) {
        val paths = HashSet<String>()
        collectWordImagePaths(doc.blocks, paths)
        if (paths.isEmpty()) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            paths.mapNotNull { path -> decodeScaled(path)?.let { path to it } }
        }
        for ((path, bitmap) in decoded) state[path] = bitmap
    }
    return state
}

/* --------------------------------- 列表与全屏 --------------------------------- */

/**
 * Word 原版式查看：每页一张白纸（按页面纵横比），逐页上下滚动；
 * 点按任意页进入全屏，全屏内双指缩放 / 双击放大 / 拖动 / 翻页（复用 ZoomablePane 与 PDF 相同的交互）。
 */
@Composable
fun WordPagesView(doc: WordCanvas) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    var fullscreen by remember(doc) { mutableStateOf<Int?>(null) }
    val images = rememberWordCanvasImages(doc)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val hPad = 10.dp
        val pageWidthPx = with(density) { (maxWidth - hPad * 2).toPx() }.coerceAtLeast(120f)
        val pages = remember(doc, pageWidthPx, density.density, density.fontScale) {
            layoutWordPages(doc, pageWidthPx, measurer, density.density, density.fontScale)
        }
        val aspect = if (doc.pageWidthPt > 0f && doc.pageHeightPt > 0f) doc.pageWidthPt / doc.pageHeightPt else 1f / 1.414f
        if (pages.isEmpty()) {
            // 空白文档：给一张空页，避免白屏
            Surface(Modifier.fillMaxSize().padding(16.dp), color = colors.surfaceContainerLow) {
                Box(contentAlignment = Alignment.Center) {
                    Text("文档没有可显示的内容", color = colors.onSurfaceVariant)
                }
            }
            return@BoxWithConstraints
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().background(colors.surfaceContainerLow),
            contentPadding = PaddingValues(horizontal = hPad, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(pages.size, key = { pages[it].number }) { idx ->
                val page = pages[idx]
                Column(Modifier.fillMaxWidth()) {
                    Text(
                        "第 ${page.number} 页 · 共 ${pages.size} 页 · 点按全屏缩放",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .pointerInput(page.number) { detectTapGestures(onTap = { fullscreen = idx }) },
                        shape = RoundedCornerShape(3.dp),
                        color = Color.White,
                        shadowElevation = 2.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.5f))
                    ) {
                        WordPageCanvas(page, images, Modifier.fillMaxSize())
                    }
                }
            }
        }
        val open = fullscreen
        if (open != null) {
            val page = pages.getOrNull(open.coerceIn(0, pages.lastIndex))
            if (page != null) {
                WordPageFullscreen(
                    page = page,
                    pageIndex = open.coerceIn(0, pages.lastIndex),
                    pageCount = pages.size,
                    aspect = aspect,
                    images = images,
                    onPrev = { fullscreen = (open - 1).coerceAtLeast(0) },
                    onNext = { fullscreen = (open + 1).coerceAtMost(pages.lastIndex) },
                    onDismiss = { fullscreen = null }
                )
            }
        }
    }
}

@Composable
private fun WordPageFullscreen(
    page: WordLayoutPage,
    pageIndex: Int,
    pageCount: Int,
    aspect: Float,
    images: Map<String, ImageBitmap>,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DialogImmersiveEffect()
        var zoom by remember { mutableStateOf(ZoomViewport()) }
        // 翻页后重置缩放，新页从「适应宽度」开始看
        LaunchedEffect(page.number) { zoom = ZoomViewport() }
        Box(Modifier.fillMaxSize().background(Color(0xFF141414))) {
            ZoomablePane(
                state = zoom,
                onStateChange = { zoom = it },
                contentSize = { vp -> fitWidthContentSize(vp, aspect) },
                maxZoom = 6f,
                modifier = Modifier.fillMaxSize()
            ) {
                WordPageCanvas(page, images, Modifier.fillMaxSize())
            }
            Surface(
                modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.45f)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                }
            }
            if (zoom.isZoomed) {
                Text(
                    "${(zoom.zoom * 100).roundToInt()}%",
                    modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 16.dp, top = 18.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.8f)
                )
            }
            Surface(
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
                shape = RoundedCornerShape(50),
                color = Color.Black.copy(alpha = 0.55f)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onPrev, enabled = pageIndex > 0) {
                        Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一页", tint = if (pageIndex > 0) Color.White else Color.White.copy(alpha = 0.3f))
                    }
                    Text(
                        "第 ${pageIndex + 1} / $pageCount 页 · 双指缩放",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White
                    )
                    IconButton(onClick = onNext, enabled = pageIndex < pageCount - 1) {
                        Icon(Icons.Rounded.ChevronRight, contentDescription = "下一页", tint = if (pageIndex < pageCount - 1) Color.White else Color.White.copy(alpha = 0.3f))
                    }
                }
            }
        }
    }
}