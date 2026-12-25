package com.univiewer.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.univiewer.app.model.GridBorders
import com.univiewer.app.model.GridCell
import com.univiewer.app.model.GridHAlign
import com.univiewer.app.model.GridVAlign
import com.univiewer.app.model.SheetGrid
import com.univiewer.app.model.GRID_COL_HEADER_H
import com.univiewer.app.model.GRID_DEFAULT_LINE
import com.univiewer.app.model.GRID_ROW_HEADER_W
import kotlin.math.roundToInt

private val SHEET_HEADER_BG = Color(0xFFF3F3F3)
private val SHEET_HEADER_TEXT = Color(0xFF5F6368)
private val SHEET_HEADER_LINE = Color(0xFFBDBDBD)
private val SHEET_TEXT_DEFAULT = 0xFF1A1A1A.toInt()

private val NUMERIC_TEXT = Regex("^[-+]?[0-9][0-9,]*(\\.[0-9]+)?%?$")

/**
 * Excel 原版式查看：按列宽 / 行高 / 样式 / 合并单元格在 Canvas 上绘制网格（白底，像工作表一样），
 * 用 [ZoomablePane] 支持双指缩放、双击放大、拖动；只绘制视口内可见的行列（裁剪剔除），
 * 字号随画布尺寸换算（字号 pt × 4/3 × 每单位像素），不随系统字体缩放变形，保证与原版式一致。
 */
@Composable
fun SheetGridView(grids: List<SheetGrid>) {
    if (grids.isEmpty()) return
    var selected by remember(grids) { mutableIntStateOf(0) }
    val index = selected.coerceIn(0, grids.lastIndex)
    val grid = grids[index]
    var zoom by remember(grid) { mutableStateOf(ZoomViewport()) }
    val density = LocalDensity.current.density
    val measurer = rememberTextMeasurer()
    // 文本布局缓存：内容像素尺寸固定，缩放走 graphicsLayer，同一 (文本|可用宽|字号|样式) 只排版一次
    val textCache = remember(grid) { HashMap<String, TextLayoutResult>() }
    val colors = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize()) {
        if (grids.size > 1) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                grids.forEachIndexed { i, g ->
                    FilterChip(
                        selected = i == index,
                        onClick = { selected = i },
                        label = { Text(g.name.ifBlank { "Sheet${i + 1}" }) }
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFEDEDED))) {
            if (grid.colCount == 0 || grid.rowCount == 0) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("这个工作表是空的", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                return@Box
            }
            var viewportPx by remember { mutableStateOf(IntSize.Zero) }
            ZoomablePane(
                state = zoom,
                onStateChange = { zoom = it },
                contentSize = { Size(grid.totalWidth * density, grid.totalHeight * density) },
                maxZoom = 5f,
                doubleTapZoom = 2f,
                modifier = Modifier.fillMaxSize().onSizeChanged { viewportPx = it }
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    drawSheetGrid(grid, zoom, Size(viewportPx.width.toFloat(), viewportPx.height.toFloat()), measurer, textCache)
                }
            }
            if (zoom.isZoomed) {
                Surface(
                    onClick = { zoom = ZoomViewport() },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 14.dp),
                    shape = RoundedCornerShape(50),
                    color = colors.surfaceContainerHighest.copy(alpha = 0.94f),
                    shadowElevation = 4.dp
                ) {
                    Text(
                        "${(zoom.zoom * 100).roundToInt()}% · 点此复位",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            } else {
                Text(
                    "双指缩放 · 双击放大 · 拖动查看",
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 10.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF6B6B6B)
                )
            }
        }
    }
}

/* --------------------------------- 绘制 --------------------------------- */

internal fun DrawScope.drawSheetGrid(
    grid: SheetGrid,
    zoom: ZoomViewport,
    viewportPx: Size,
    measurer: TextMeasurer,
    textCache: MutableMap<String, TextLayoutResult>
) {
    if (grid.totalWidth <= 0f || grid.totalHeight <= 0f) return
    val px = size.width / grid.totalWidth
    if (px <= 0f) return

    drawRect(Color.White, size = size)

    // 视口在内容坐标系（unit）中的可见范围
    val z = zoom.zoom.coerceAtLeast(0.01f)
    val visL = ((-zoom.offsetX / z) / px).coerceIn(0f, grid.totalWidth)
    val visR = (((viewportPx.width - zoom.offsetX) / z) / px).coerceIn(0f, grid.totalWidth)
    val visT = ((-zoom.offsetY / z) / px).coerceIn(0f, grid.totalHeight)
    val visB = (((viewportPx.height - zoom.offsetY) / z) / px).coerceIn(0f, grid.totalHeight)
    if (visR <= visL || visB <= visT) return

    val ox = GRID_ROW_HEADER_W * px
    val oy = GRID_COL_HEADER_H * px
    val firstCol = indexAt(grid, (visL - GRID_ROW_HEADER_W).coerceAtLeast(0f), isRow = false)
    val lastCol = indexAt(grid, (visR - GRID_ROW_HEADER_W).coerceAtLeast(0f), isRow = false)
    val firstRow = indexAt(grid, (visT - GRID_COL_HEADER_H).coerceAtLeast(0f), isRow = true)
    val lastRow = indexAt(grid, (visB - GRID_COL_HEADER_H).coerceAtLeast(0f), isRow = true)
    if (lastCol < firstCol || lastRow < firstRow) return

    val lineW = 0.75.dp.toPx().coerceAtLeast(1f)
    val gridLine = Color(GRID_DEFAULT_LINE)
    val borderW = 1.dp.toPx().coerceAtLeast(1f)

    // 1) 单元格底色
    for (r in firstRow..lastRow) {
        for (c in firstCol..lastCol) {
            val key = SheetGrid.key(r, c)
            if (key in grid.covered) continue
            val cell = grid.cellMap[key] ?: continue
            val fill = cell.fillColor ?: continue
            val rect = cellRect(grid, cell, ox, oy, px)
            drawRect(Color(fill), topLeft = rect.topLeft, size = rect.size)
        }
    }

    // 2) 默认网格线（合并区域内部的线跳过）
    if (grid.showGridLines) {
        for (r in firstRow..lastRow + 1) {
            val y = oy + grid.rowTop(r) * px
            for (c in firstCol..lastCol) {
                if (r < grid.rowCount && SheetGrid.key(r, c) in grid.covered) continue
                val x0 = ox + grid.colLeft(c) * px
                val x1 = ox + grid.colLeft(c + 1) * px
                drawLine(gridLine, Offset(x0, y), Offset(x1, y), strokeWidth = lineW)
            }
        }
        for (c in firstCol..lastCol + 1) {
            val x = ox + grid.colLeft(c) * px
            for (r in firstRow..lastRow) {
                if (c < grid.colCount && SheetGrid.key(r, c) in grid.covered) continue
                val y0 = oy + grid.rowTop(r) * px
                val y1 = oy + grid.rowTop(r + 1) * px
                drawLine(gridLine, Offset(x, y0), Offset(x, y1), strokeWidth = lineW)
            }
        }
    }

    // 3) 单元格显式边框（细/中/粗线统一按 1dp 近似）
    for (r in firstRow..lastRow) {
        for (c in firstCol..lastCol) {
            val cell = grid.cellMap[SheetGrid.key(r, c)] ?: continue
            val mask = cell.borderMask
            if (mask == 0) continue
            val rect = cellRect(grid, cell, ox, oy, px)
            val color = Color(cell.borderColor)
            if (mask and GridBorders.TOP != 0) drawLine(color, rect.topLeft, rect.topRight, strokeWidth = borderW)
            if (mask and GridBorders.BOTTOM != 0) drawLine(color, rect.bottomLeft, rect.bottomRight, strokeWidth = borderW)
            if (mask and GridBorders.LEFT != 0) drawLine(color, rect.topLeft, rect.bottomLeft, strokeWidth = borderW)
            if (mask and GridBorders.RIGHT != 0) drawLine(color, rect.topRight, rect.bottomRight, strokeWidth = borderW)
        }
    }

    // 4) 单元格文字
    for (r in firstRow..lastRow) {
        for (c in firstCol..lastCol) {
            val cell = grid.cellMap[SheetGrid.key(r, c)] ?: continue
            if (cell.text.isEmpty()) continue
            val rect = cellRect(grid, cell, ox, oy, px)
            drawGridCellText(cell, rect, px, measurer, textCache)
        }
    }

    // 5) 表头（列标 + 行号），随内容滚动（画在画布内，不固定吸顶）
    drawSheetHeaders(grid, firstRow, lastRow, firstCol, lastCol, ox, oy, px, visL, visR, visT, visB, measurer, textCache)
}

private fun cellRect(grid: SheetGrid, cell: GridCell, ox: Float, oy: Float, px: Float): Rect {
    val left = ox + grid.colLeft(cell.col) * px
    val top = oy + grid.rowTop(cell.row) * px
    val right = ox + grid.colLeft(cell.col + cell.colSpan) * px
    val bottom = oy + grid.rowTop(cell.row + cell.rowSpan) * px
    return Rect(left, top, right, bottom)
}

/** 内容区某坐标（相对内容原点，unit）落在哪一行/列；超出范围时钳到末行/末列 */
private fun indexAt(grid: SheetGrid, v: Float, isRow: Boolean): Int {
    val count = if (isRow) grid.rowCount else grid.colCount
    if (count <= 0) return 0
    var lo = 0
    var hi = count - 1
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        val next = if (isRow) grid.rowTop(mid + 1) else grid.colLeft(mid + 1)
        if (next > v) hi = mid else lo = mid + 1
    }
    return lo
}

private fun DrawScope.drawGridCellText(
    cell: GridCell,
    rect: Rect,
    px: Float,
    measurer: TextMeasurer,
    cache: MutableMap<String, TextLayoutResult>
) {
    val padX = 3f * px
    val padY = 1.5f * px
    val availW = (rect.width - padX * 2).coerceAtLeast(1f)
    val fontPx = (cell.fontSizePt * (4f / 3f) * px).coerceAtLeast(1f)
    val fontSp = canvasFontSp(fontPx, density, fontScale).sp
    val colorArgb = cell.textColor ?: SHEET_TEXT_DEFAULT

    fun layoutFor(text: String, widthConstraint: Int): TextLayoutResult {
        val key = "$text|$widthConstraint|${fontSp.value.toInt()}|${cell.bold}|${cell.italic}|${cell.underline}|$colorArgb"
        cache[key]?.let { return it }
        val style = TextStyle(
            color = Color(colorArgb),
            fontSize = fontSp,
            fontWeight = if (cell.bold) FontWeight.Bold else FontWeight.Normal,
            fontStyle = if (cell.italic) FontStyle.Italic else FontStyle.Normal,
            textDecoration = if (cell.underline) TextDecoration.Underline else null
        )
        val result = measurer.measure(
            text = text,
            style = style,
            overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
            softWrap = cell.wrap,
            maxLines = if (cell.wrap) 64 else 1,
            constraints = if (cell.wrap) Constraints(maxWidth = widthConstraint) else Constraints()
        )
        if (cache.size > 4096) cache.clear()
        cache[key] = result
        return result
    }

    val layout = layoutFor(cell.text, availW.toInt().coerceAtLeast(1))
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()

    val hAlign = when (cell.hAlign) {
        GridHAlign.LEFT -> GridHAlign.LEFT
        GridHAlign.CENTER -> GridHAlign.CENTER
        GridHAlign.RIGHT -> GridHAlign.RIGHT
        GridHAlign.AUTO -> if (NUMERIC_TEXT.matches(cell.text.trim())) GridHAlign.RIGHT else GridHAlign.LEFT
    }
    val x = when (hAlign) {
        GridHAlign.CENTER -> rect.center.x - w / 2f
        GridHAlign.RIGHT -> rect.right - padX - w
        else -> rect.left + padX
    }
    val y = when (cell.vAlign) {
        GridVAlign.TOP -> rect.top + padY
        GridVAlign.BOTTOM -> rect.bottom - padY - h
        else -> rect.center.y - h / 2f
    }
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        drawText(layout, topLeft = Offset(x, y))
    }
}

private fun DrawScope.drawSheetHeaders(
    grid: SheetGrid,
    firstRow: Int,
    lastRow: Int,
    firstCol: Int,
    lastCol: Int,
    ox: Float,
    oy: Float,
    px: Float,
    visL: Float,
    visR: Float,
    visT: Float,
    visB: Float,
    measurer: TextMeasurer,
    cache: MutableMap<String, TextLayoutResult>
) {
    val headerWpx = GRID_ROW_HEADER_W * px
    val headerHpx = GRID_COL_HEADER_H * px
    val border = 1f

    // 顶部列标条
    if (visT < GRID_COL_HEADER_H) {
        drawRect(SHEET_HEADER_BG, Offset(0f, 0f), Size(size.width, headerHpx))
        for (c in firstCol..lastCol + 1) {
            val x = ox + grid.colLeft(c) * px
            if (x < -px || x > size.width + px) continue
            drawLine(SHEET_HEADER_LINE, Offset(x, 0f), Offset(x, headerHpx), strokeWidth = 0.75.dp.toPx().coerceAtLeast(1f))
            if (c <= lastCol) {
                val x1 = ox + grid.colLeft(c + 1) * px
                headerLabel(grid.colName(c), Rect(x, 0f, x1, headerHpx), px, 10f, measurer, cache)
            }
        }
        drawLine(SHEET_HEADER_LINE, Offset(0f, headerHpx), Offset(size.width, headerHpx), strokeWidth = border)
    }

    // 左侧行号条
    if (visL < GRID_ROW_HEADER_W) {
        drawRect(SHEET_HEADER_BG, Offset(0f, 0f), Size(headerWpx, size.height))
        for (r in firstRow..lastRow + 1) {
            val y = oy + grid.rowTop(r) * px
            if (y < -px || y > size.height + px) continue
            drawLine(SHEET_HEADER_LINE, Offset(0f, y), Offset(headerWpx, y), strokeWidth = 0.75.dp.toPx().coerceAtLeast(1f))
            if (r <= lastRow) {
                val y1 = oy + grid.rowTop(r + 1) * px
                headerLabel((r + 1).toString(), Rect(0f, y, headerWpx, y1), px, 9.5f, measurer, cache)
            }
        }
        drawLine(SHEET_HEADER_LINE, Offset(headerWpx, 0f), Offset(headerWpx, size.height), strokeWidth = border)
    }

    // 左上角
    if (visT < GRID_COL_HEADER_H && visL < GRID_ROW_HEADER_W) {
        drawRect(SHEET_HEADER_BG, Offset(0f, 0f), Size(headerWpx, headerHpx))
        drawLine(SHEET_HEADER_LINE, Offset(0f, headerHpx), Offset(headerWpx, headerHpx), strokeWidth = border)
        drawLine(SHEET_HEADER_LINE, Offset(headerWpx, 0f), Offset(headerWpx, headerHpx), strokeWidth = border)
    }
}

private fun DrawScope.headerLabel(
    text: String,
    rect: Rect,
    px: Float,
    sizePt: Float,
    measurer: TextMeasurer,
    cache: MutableMap<String, TextLayoutResult>
) {
    val fontPx = (sizePt * (4f / 3f) * px).coerceAtLeast(1f)
    val fontSp = canvasFontSp(fontPx, density, fontScale).sp
    val key = "hdr|$text|${fontSp.value.toInt()}"
    val layout = cache.getOrPut(key) {
        measurer.measure(text, TextStyle(color = SHEET_HEADER_TEXT, fontSize = fontSp, fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
    }
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()
    clipRect(rect.left, rect.top, rect.right, rect.bottom) {
        drawText(layout, topLeft = Offset(rect.center.x - w / 2f, rect.center.y - h / 2f))
    }
}

/** 列序号 → Excel 列标（0→A，25→Z，26→AA） */
internal fun sheetColumnName(index: Int): String {
    var n = index + 1
    val sb = StringBuilder()
    while (n > 0) {
        val rem = (n - 1) % 26
        sb.append('A' + rem)
        n = (n - 1) / 26
    }
    return sb.reverse().toString()
}

private fun SheetGrid.colName(c: Int): String = sheetColumnName(c)