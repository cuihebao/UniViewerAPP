package com.univiewer.app.model

/** Word 段落 / 图片的水平对齐 */
enum class WordAlign { LEFT, CENTER, RIGHT, JUSTIFY }

/** Word 表格单元格的垂直对齐（默认靠上） */
enum class WordVAlign { TOP, CENTER, BOTTOM }

/** 一段连续同格式文字（WordprocessingML 的 run）。字号单位为 pt。 */
data class WordRun(
    val text: String,
    val sizePt: Float = 10.5f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int = 0xFF000000.toInt(),
    val highlight: Int? = null
)

/**
 * 一个 Word 段落（含全部排版属性，单位均为 pt / 倍数 / 色值）。
 * 分页由排版引擎按页面可打印区域高度逐行切分。
 */
data class WordParagraph(
    val runs: List<WordRun>,
    val align: WordAlign = WordAlign.LEFT,
    val indentLeftPt: Float = 0f,
    val indentRightPt: Float = 0f,
    /** 首行缩进；悬挂缩进为负值 */
    val firstLineIndentPt: Float = 0f,
    val spaceBeforePt: Float = 0f,
    val spaceAfterPt: Float = 0f,
    /** 自动行距倍数（w:line=240 → 1.0，1.5 倍 → 1.5） */
    val lineSpacing: Float = 1f,
    /** 固定行距（lineRule=exact / atLeast 时的 w:line，单位 pt） */
    val lineSpacingExactPt: Float? = null,
    /** true = atLeast（至少该高度），false = exact（固定高度） */
    val lineSpacingAtLeast: Boolean = false,
    val bullet: Boolean = false,
    val listLevel: Int = 0,
    /** 列表标记文字（"•" 或 "1." 等）；为空时不额外绘制 */
    val listMarker: String? = null,
    val pageBreakBefore: Boolean = false,
    val shadingColor: Int? = null
)

data class WordTableCell(
    val blocks: List<WordBlock>,
    /** 在所属行中的起始列（0 基，按 tblGrid 列计） */
    val colStart: Int = 0,
    val colSpan: Int = 1,
    /** 纵向合并（vMerge）跨越的行数，1 表示不合并 */
    val rowSpan: Int = 1,
    val shading: Int? = null,
    val vAlign: WordVAlign = WordVAlign.TOP,
    /** 单元格自己的边框位掩码（见 [GridBorders]）；0 表示沿用表格默认边框 */
    val borders: Int = 0,
    val borderColor: Int = 0xFF808080.toInt()
)

data class WordTableRow(
    val cells: List<WordTableCell>,
    val minHeightPt: Float = 0f,
    val header: Boolean = false
)

data class WordTable(
    val columnsPt: List<Float>,
    val rows: List<WordTableRow>,
    val align: WordAlign = WordAlign.LEFT,
    /** 表格默认边框掩码（如 Table Grid 四边 + 内线 = [GridBorders.ALL]；无边框时为 0） */
    val defaultBorders: Int = GridBorders.ALL,
    val defaultBorderColor: Int = 0xFF808080.toInt()
)

/** Word 版式块：与重排模型 DocBlock 平行，但保留原版式所需的全部度量信息 */
sealed interface WordBlock {
    data class Paragraph(val paragraph: WordParagraph) : WordBlock
    data class Table(val table: WordTable) : WordBlock
    data class Image(
        val path: String,
        val widthPt: Float,
        val heightPt: Float,
        val align: WordAlign = WordAlign.LEFT
    ) : WordBlock

    data object PageBreak : WordBlock
}

/**
 * DOCX 原版式模型：页面尺寸、页边距（pt）与按文档顺序排列的块。
 * 渲染时按「页宽 = 视口可用宽度」等比换算，逐页排版分页，效果对齐 Word 的打印版式。
 */
data class WordCanvas(
    val pageWidthPt: Float,
    val pageHeightPt: Float,
    val marginLeftPt: Float,
    val marginRightPt: Float,
    val marginTopPt: Float,
    val marginBottomPt: Float,
    val blocks: List<WordBlock>
) {
    val contentWidthPt: Float get() = (pageWidthPt - marginLeftPt - marginRightPt).coerceAtLeast(72f)
    val contentHeightPt: Float get() = (pageHeightPt - marginTopPt - marginBottomPt).coerceAtLeast(72f)

    companion object {
        /** A4：210 × 297 mm（twip 11906 × 16838 → pt / 20） */
        const val A4_WIDTH_PT = 595.3f
        const val A4_HEIGHT_PT = 841.9f
        /** 默认页边距 1 英寸 = 72pt（1440 twip） */
        const val DEFAULT_MARGIN_PT = 72f
    }
}