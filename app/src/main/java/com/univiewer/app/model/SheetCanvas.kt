package com.univiewer.app.model

/** 表格单元格的水平对齐；AUTO 表示按内容判断（数字靠右、文本靠左） */
enum class GridHAlign { AUTO, LEFT, CENTER, RIGHT }

/** 表格单元格的垂直对齐 */
enum class GridVAlign { TOP, CENTER, BOTTOM }

/** 单元格边框位掩码：与 Word 表格单元格共用 */
object GridBorders {
    const val LEFT = 1
    const val TOP = 2
    const val RIGHT = 4
    const val BOTTOM = 8
    const val ALL = LEFT or TOP or RIGHT or BOTTOM
}

/**
 * 一个带样式的单元格（锚点格）。
 * 合并单元格只在左上角锚点格上出现，[rowSpan]/[colSpan] 描述跨度；
 * 画布单位 1 unit = 1dp @ 100%，即 96dpi 逻辑像素（字号 pt × 4/3 = unit）。
 */
data class GridCell(
    val row: Int,
    val col: Int,
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
    val text: String = "",
    val fillColor: Int? = null,
    val textColor: Int? = null,
    val fontSizePt: Float = 11f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val hAlign: GridHAlign = GridHAlign.AUTO,
    val vAlign: GridVAlign = GridVAlign.CENTER,
    val wrap: Boolean = false,
    val borderMask: Int = 0,
    val borderColor: Int = GRID_DEFAULT_LINE
)

/** 行号列宽 / 列标行高（unit = dp@100%） */
internal const val GRID_ROW_HEADER_W = 36f
internal const val GRID_COL_HEADER_H = 20f

/** 默认网格线颜色（浅灰，模拟 Excel 的屏幕网格线） */
internal const val GRID_DEFAULT_LINE = 0xFFD4D4D4.toInt()

/**
 * 一个工作表的原版式网格：列宽、行高（unit）、放置好的单元格（含合并与样式）。
 * 坐标原点为表格内容左上角；表头（列标/行号）由渲染层画在内容区域内，随内容一起滚动。
 */
class SheetGrid(
    val name: String,
    val colWidthPx: FloatArray,
    val rowHeightPx: FloatArray,
    val cells: List<GridCell>,
    /** 合并区域覆盖到的非锚点格 key，绘制网格线时跳过 */
    val covered: Set<Long> = emptySet(),
    val showGridLines: Boolean = true,
    val truncated: Boolean = false
) {
    val colCount: Int get() = colWidthPx.size
    val rowCount: Int get() = rowHeightPx.size

    private val colX = FloatArray(colWidthPx.size + 1).also { acc ->
        for (i in colWidthPx.indices) acc[i + 1] = acc[i] + colWidthPx[i]
    }
    private val rowY = FloatArray(rowHeightPx.size + 1).also { acc ->
        for (i in rowHeightPx.indices) acc[i + 1] = acc[i] + rowHeightPx[i]
    }

    /** 单元格内容区总宽（不含行号列） */
    val contentWidth: Float get() = colX[colWidthPx.size]
    /** 单元格内容区总高（不含列标行） */
    val contentHeight: Float get() = rowY[rowHeightPx.size]

    /** 含表头的整幅画布尺寸（unit） */
    val totalWidth: Float get() = GRID_ROW_HEADER_W + contentWidth
    val totalHeight: Float get() = GRID_COL_HEADER_H + contentHeight

    /** 第 col 列左边界相对内容区原点的 x（col 可以等于 colCount 取右边界） */
    fun colLeft(col: Int): Float = colX[col.coerceIn(0, colCount)]

    /** 第 row 行上边界相对内容区原点的 y（row 可以等于 rowCount 取下边界） */
    fun rowTop(row: Int): Float = rowY[row.coerceIn(0, rowCount)]

    /** 锚点格查找表：key = [key] */
    val cellMap: Map<Long, GridCell> = HashMap<Long, GridCell>(cells.size * 2).also { map ->
        for (c in cells) map[key(c.row, c.col)] = c
    }

    companion object {
        /** (row, col) → 唯一 Long key（支持到 2^20 行、2^12 列以内，这里远超上限 2000×80） */
        fun key(row: Int, col: Int): Long = (row.toLong() shl 20) or col.toLong()
    }
}