package com.univiewer.app.model

/**
 * 幻灯片版式模型：保留原始坐标（EMU，1 英寸 = 914400 EMU），
 * 供画布渲染使用。解析阶段已经把组坐标压平、把占位符继承的位置补齐，
 * 渲染阶段只需要按比例缩放并用绝对坐标绘制，不再做任何重排。
 */
data class EmuRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isValid: Boolean get() = width > 0f && height > 0f
}

data class SlideCanvas(
    val number: Int,
    val widthEmu: Float,
    val heightEmu: Float,
    val background: Int? = null,
    val nodes: List<SlideNode> = emptyList(),
    val title: String? = null
) {
    val aspectRatio: Float get() = if (heightEmu > 0f) widthEmu / heightEmu else 16f / 9f
    val isEmpty: Boolean get() = nodes.isEmpty()
}

sealed interface SlideNode {
    val frame: EmuRect
    val rotation: Float
}

enum class ShapeKind { RECT, ROUND_RECT, ELLIPSE, OTHER }

data class ShapeNode(
    override val frame: EmuRect,
    override val rotation: Float = 0f,
    val kind: ShapeKind = ShapeKind.RECT,
    val fillColor: Int? = null,
    val strokeColor: Int? = null,
    val strokeWidthEmu: Float = 0f,
    val text: TextBody? = null
) : SlideNode

data class PictureNode(
    override val frame: EmuRect,
    override val rotation: Float = 0f,
    val path: String
) : SlideNode

data class TableNode(
    override val frame: EmuRect,
    override val rotation: Float = 0f,
    val columnWidths: List<Float>,
    val rowHeights: List<Float>,
    val cells: List<TableCellNode>
) : SlideNode

data class TableCellNode(
    val row: Int,
    val col: Int,
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
    val fillColor: Int? = null,
    val text: TextBody? = null
)

enum class VerticalAnchor { TOP, MIDDLE, BOTTOM }

enum class HorizontalAlign { LEFT, CENTER, RIGHT, JUSTIFY }

data class TextBody(
    val paragraphs: List<TextParagraph>,
    val anchor: VerticalAnchor = VerticalAnchor.TOP,
    val align: HorizontalAlign = HorizontalAlign.LEFT,
    val insetLeft: Float = 91440f,
    val insetRight: Float = 91440f,
    val insetTop: Float = 45720f,
    val insetBottom: Float = 45720f,
    /** bodyPr 的 wrap：false 对应 wrap="none"，表示不自动折行、允许文字溢出文本框 */
    val wrap: Boolean = true
)

data class TextParagraph(
    val runs: List<TextRun>,
    val align: HorizontalAlign = HorizontalAlign.LEFT,
    val level: Int = 0,
    val bullet: Boolean = false,
    val spaceBeforePt: Float = 0f,
    /** lnSpc 百分比（spcPct），1.25 表示 125% 行距；PowerPoint 基准的单倍行距约为 1.2 × 字号 */
    val lineSpacing: Float = 1f,
    val spaceAfterPt: Float = 0f,
    /** lnSpc 绝对值（spcPts，单位 pt）；大于 0 时优先于 [lineSpacing] 百分比 */
    val lineSpacingExactPt: Float = 0f
) {
    val text: String get() = runs.joinToString("") { it.text }
}

data class TextRun(
    val text: String,
    val sizePt: Float,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val color: Int? = null
)
