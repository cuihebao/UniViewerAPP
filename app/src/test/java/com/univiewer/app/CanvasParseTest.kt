package com.univiewer.app

import com.univiewer.app.data.FileTypeDetector
import com.univiewer.app.doc.StructuredParser
import com.univiewer.app.doc.XlsxCanvas
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.GridBorders
import com.univiewer.app.model.GridHAlign
import com.univiewer.app.model.GridVAlign
import com.univiewer.app.model.RenderMode
import com.univiewer.app.model.SheetGrid
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.WordAlign
import com.univiewer.app.model.WordBlock
import com.univiewer.app.model.WordParagraph
import com.univiewer.app.model.WordVAlign
import com.univiewer.app.ui.sheetColumnName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Word / Excel「原版式」解析测试（样张由 tools/make_layout_samples.py 生成）：
 * - layout-sample.docx：A4 + 自定义边距、22pt 居中标题、混排 run（加粗/红字/下划线斜体）、1.5 倍行距、首行缩进、
 *   List Bullet 项目符号、3 列 4 行表格（首行横向合并 + 表头底色 + 边框 + 单元格段落零间距）、12cm 图片、分页符、第二页右对齐段落；
 * - merge-sample.docx：纵向合并（vMerge restart/continue）+ List Number 编号列表；
 * - layout-sample.xlsx：列宽/行高、合并单元格、字体/填充/边框/对齐/换行、双工作表。
 */
class CanvasParseTest {

    private val dir: File = run {
        val override = System.getProperty("univiewer.samplesDir") ?: System.getenv("UNIVIEWER_SAMPLES")
        val candidates = listOfNotNull(
            override?.let(::File),
            File("src/test/resources/samples"),
            File("app/src/test/resources/samples")
        )
        candidates.firstOrNull { it.isDirectory } ?: candidates.first()
    }

    @Before
    fun requireSamples() {
        assumeTrue("未找到样张目录 ${dir.absolutePath}，跳过原版式解析测试", dir.isDirectory)
    }

    private fun media(): File =
        File(System.getProperty("java.io.tmpdir") ?: ".", "univiewer_canvas_test_media").apply {
            deleteRecursively()
            mkdirs()
        }

    private fun parse(name: String, kind: FileKind): StructuredDoc =
        StructuredParser.parse(File(dir, name), kind, media())

    private fun paras(blocks: List<WordBlock>): List<WordParagraph> =
        blocks.filterIsInstance<WordBlock.Paragraph>().map { it.paragraph }

    // ------------------------------------------------------------------ DOCX 原版式

    @Test
    fun docxCanvasPageSetupAndParagraphs() {
        val doc = parse("layout-sample.docx", FileKind.DOCX)
        val wc = doc.wordCanvas
        assertNotNull("docx 应产出原版式模型", wc)
        wc!!

        // 页面 A4 595.3 × 841.9 pt；左右边距 1134 twip = 56.7pt（2cm），上下 1417 twip = 70.85pt（2.5cm）
        assertEquals(595.3f, wc.pageWidthPt, 0.5f)
        assertEquals(841.9f, wc.pageHeightPt, 0.5f)
        assertEquals(56.7f, wc.marginLeftPt, 0.2f)
        assertEquals(56.7f, wc.marginRightPt, 0.2f)
        assertEquals(70.85f, wc.marginTopPt, 0.2f)
        assertEquals(70.85f, wc.marginBottomPt, 0.2f)

        val ps = paras(wc.blocks)
        // 标题：22pt 加粗居中、段后 12pt、深蓝 1F3A5F
        val title = ps.first()
        assertEquals(WordAlign.CENTER, title.align)
        assertEquals(12f, title.spaceAfterPt, 0.05f)
        val tr = title.runs.first()
        assertEquals(22f, tr.sizePt, 0.01f)
        assertTrue(tr.bold)
        assertFalse(tr.italic)
        assertEquals(0xFF1F3A5F.toInt(), tr.color)

        // 混排正文：首行缩进 21pt、1.5 倍行距；加粗 / 红字加粗 / 下划线斜体各就各位
        val body = ps.first { p -> p.runs.any { it.text.contains("重点结论") } }
        assertEquals(21f, body.firstLineIndentPt, 0.05f)
        assertEquals(1.5f, body.lineSpacing, 0.01f)
        assertNull(body.lineSpacingExactPt)
        assertEquals(6f, body.spaceAfterPt, 0.05f)
        val boldRun = body.runs.first { it.text.contains("重点结论") }
        assertTrue(boldRun.bold)
        assertEquals(11f, boldRun.sizePt, 0.01f) // docDefaults sz=22 半磅 → 11pt
        val redRun = body.runs.first { it.text.contains("3 台设备离线") }
        assertTrue(redRun.bold)
        assertEquals(0xFFC00000.toInt(), redRun.color)
        val decoRun = body.runs.first { it.text.contains("已通知运维处理") }
        assertTrue(decoRun.underline)
        assertTrue(decoRun.italic)
        assertFalse(decoRun.bold)

        // Heading 1 样式继承：14pt 加粗、颜色 365F91、段前 24pt（480 twip）
        val h1 = ps.first { p -> p.runs.any { it.text.contains("一、巡检概况") } }
        val hr = h1.runs.first()
        assertEquals(14f, hr.sizePt, 0.01f)
        assertTrue(hr.bold)
        assertEquals(0xFF365F91.toInt(), hr.color)
        assertEquals(24f, h1.spaceBeforePt, 0.1f)
        assertEquals(0f, h1.spaceAfterPt, 0.05f)

        // List Bullet：项目符号来自 numbering.xml，左缩进 18pt、悬挂 18pt
        val bullets = ps.filter { it.bullet }
        assertEquals(3, bullets.size)
        assertTrue(bullets.all { it.listMarker == "•" })
        assertTrue(bullets.all { it.listLevel == 0 })
        assertEquals(18f, bullets[0].indentLeftPt, 0.05f)
        assertEquals(-18f, bullets[0].firstLineIndentPt, 0.05f)
        assertTrue(bullets[0].runs.first().text.contains("一号产线"))
        assertTrue(bullets[2].runs.first().text.contains("三号产线"))
    }

    @Test
    fun docxCanvasTableImageAndPageBreak() {
        val doc = parse("layout-sample.docx", FileKind.DOCX)
        val wc = doc.wordCanvas!!
        val tableBlock = wc.blocks.filterIsInstance<WordBlock.Table>().first()
        val table = tableBlock.table

        // tblGrid 3 列 × 3213 twip = 160.65pt；表格居中；TableGrid 样式四边+内线边框
        assertEquals(3, table.columnsPt.size)
        assertEquals(160.65f, table.columnsPt[0], 0.1f)
        assertEquals(WordAlign.CENTER, table.align)
        assertEquals(GridBorders.ALL, table.defaultBorders)
        assertEquals(0xFF808080.toInt(), table.defaultBorderColor)
        assertEquals(4, table.rows.size)

        // 首行：前两列横向合并 + 表头底色 D9E2F3 + 文字居中加粗
        val head = table.rows[0]
        assertEquals(2, head.cells.size)
        assertEquals(0, head.cells[0].colStart)
        assertEquals(2, head.cells[0].colSpan)
        assertEquals(0xFFD9E2F3.toInt(), head.cells[0].shading)
        val headPara = head.cells[0].blocks.first() as WordBlock.Paragraph
        assertEquals(WordAlign.CENTER, headPara.paragraph.align)
        assertTrue(headPara.paragraph.runs.first().bold)
        assertEquals("基础信息", headPara.paragraph.runs.first().text)
        assertEquals(2, head.cells[1].colStart)
        assertEquals("状态", (head.cells[1].blocks.first() as WordBlock.Paragraph).paragraph.runs.first().text)

        // 数据格：tcBorders 四边 808080；单元格内段落继承了 TableGrid 样式的「段后 0 / 单倍行距」
        val dataCell = table.rows[1].cells[1]
        assertEquals(1, dataCell.colStart)
        assertEquals(1, dataCell.colSpan)
        assertEquals(GridBorders.ALL, dataCell.borders)
        assertEquals(0xFF808080.toInt(), dataCell.borderColor)
        val cellPara = dataCell.blocks.first() as WordBlock.Paragraph
        assertEquals("贴片机 SMT-01", cellPara.paragraph.runs.first().text)
        assertEquals(0f, cellPara.paragraph.spaceAfterPt, 0.01f)
        assertEquals(1f, cellPara.paragraph.lineSpacing, 0.01f)
        assertEquals("三号产线", (table.rows[3].cells[0].blocks.first() as WordBlock.Paragraph).paragraph.runs.first().text)

        // 图片：12cm × 6cm = 340.16 × 170.08pt，居中，文件已提取
        val img = wc.blocks.filterIsInstance<WordBlock.Image>().first()
        assertEquals(340.16f, img.widthPt, 0.3f)
        assertEquals(170.08f, img.heightPt, 0.3f)
        assertEquals(WordAlign.CENTER, img.align)
        assertTrue("提取的图片文件应存在", File(img.path).isFile)

        // 分页符之后是第二页内容：Heading2（13pt/4F81BD）+ 右对齐段落
        val pb = wc.blocks.indexOfFirst { it == WordBlock.PageBreak }
        assertTrue("应包含分页符", pb > 0)
        val after = paras(wc.blocks.drop(pb + 1))
        val h2 = after.first { p -> p.runs.any { it.text.contains("二、处理建议") } }
        assertEquals(13f, h2.runs.first().sizePt, 0.01f)
        assertTrue(h2.runs.first().bold)
        assertEquals(0xFF4F81BD.toInt(), h2.runs.first().color)
        val rightPara = after.first { it.align == WordAlign.RIGHT }
        assertTrue(rightPara.runs.first().text.contains("24 小时内复查"))

        // 含图片 / 分页符的段落不再额外产生空段落（图片前是一个空段落：图片段之后直接分页）
        val imgIdx = wc.blocks.indexOfFirst { it is WordBlock.Image }
        assertTrue("图片后应紧跟分页符", wc.blocks[imgIdx + 1] == WordBlock.PageBreak)
    }

    @Test
    fun docxCanvasVerticalMergeAndNumbering() {
        val doc = parse("merge-sample.docx", FileKind.DOCX)
        val wc = doc.wordCanvas
        assertNotNull(wc)
        val ps = paras(wc!!.blocks)
        // List Number：编号来自 numbering.xml 计数器（1. 2. 3.）
        val numbered = ps.filter { it.bullet && it.listMarker?.endsWith(".") == true }
        assertEquals(3, numbered.size)
        assertEquals(listOf("1.", "2.", "3."), numbered.map { it.listMarker })
        assertTrue(numbered[0].runs.first().text.contains("第一项"))

        val table = wc.blocks.filterIsInstance<WordBlock.Table>().first().table
        assertEquals(4, table.rows.size)
        // 第一列第 2、3 行纵向合并：row1 的格子 rowSpan=2；row2 只剩第 2、3 列两个格子
        val rows = table.rows
        val groupCell = rows[1].cells[0]
        assertEquals(0, groupCell.colStart)
        assertEquals(2, groupCell.rowSpan)
        assertEquals(WordVAlign.CENTER, groupCell.vAlign)
        assertEquals("第一组", (groupCell.blocks.first() as WordBlock.Paragraph).paragraph.runs.first().text)
        assertEquals(2, rows[2].cells.size)
        assertEquals(1, rows[2].cells[0].colStart)
        assertEquals("项目乙", (rows[2].cells[0].blocks.first() as WordBlock.Paragraph).paragraph.runs.first().text)
        assertEquals(2, rows[2].cells[1].colStart)
        // 第三行未合并
        assertEquals(3, rows[3].cells.size)
        assertEquals(1, rows[3].cells[0].rowSpan)
        assertEquals("第二组", (rows[3].cells[0].blocks.first() as WordBlock.Paragraph).paragraph.runs.first().text)
    }

    // ------------------------------------------------------------------ XLSX 原版式

    @Test
    fun xlsxCanvasGridSample() {
        val doc = parse("layout-sample.xlsx", FileKind.XLSX)
        assertEquals(2, doc.sheetGrids.size)
        val g = doc.sheetGrids[0]

        assertEquals("巡检台账", g.name)
        assertEquals(6, g.colCount)
        assertEquals(6, g.rowCount)
        // 列宽（字符 × 7 + 5）：6→47、16→117、12→89、9→68、13→96、26→187
        assertEquals(47f, g.colWidthPx[0], 0.01f)
        assertEquals(117f, g.colWidthPx[1], 0.01f)
        assertEquals(89f, g.colWidthPx[2], 0.01f)
        assertEquals(187f, g.colWidthPx[5], 0.01f)
        // 行高（pt × 4/3）：30→40、22→29.33、20→26.67
        assertEquals(40f, g.rowHeightPx[0], 0.01f)
        assertEquals(29.33f, g.rowHeightPx[1], 0.05f)
        assertEquals(26.67f, g.rowHeightPx[2], 0.05f)
        // 画布总尺寸含行号列（36）与列标行（20）
        assertEquals(36f + 47 + 117 + 89 + 68 + 96 + 187, g.totalWidth, 0.01f)
        assertEquals(20f + 40 + 29.33f + 26.67f * 4, g.totalHeight, 0.1f)

        // 标题：A1:F1 合并，深蓝底白字 16pt 加粗居中
        val title = g.cellMap[SheetGrid.key(0, 0)]!!
        assertEquals(6, title.colSpan)
        assertEquals(1, title.rowSpan)
        assertEquals("2026 年度设备巡检台账", title.text)
        assertEquals(0xFF1F4E79.toInt(), title.fillColor)
        assertEquals(0xFFFFFFFF.toInt(), title.textColor)
        assertEquals(16f, title.fontSizePt, 0.01f)
        assertTrue(title.bold)
        assertEquals(GridHAlign.CENTER, title.hAlign)
        assertEquals(GridVAlign.CENTER, title.vAlign)
        // 合并区域内部 5 个格子被标记覆盖且不再单独存在
        assertEquals(5, g.covered.size)
        for (c in 1..5) {
            assertTrue(SheetGrid.key(0, c) in g.covered)
            assertNull("合并区域内的从属格不应单独成格", g.cellMap[SheetGrid.key(0, c)])
        }

        // 表头行：D9E2F3 底色、加粗、居中、四边边框
        val hdr = g.cellMap[SheetGrid.key(1, 3)]!!
        assertEquals("状态", hdr.text)
        assertEquals(0xFFD9E2F3.toInt(), hdr.fillColor)
        assertTrue(hdr.bold)
        assertEquals(GridHAlign.CENTER, hdr.hAlign)
        assertEquals(GridBorders.ALL, hdr.borderMask)
        assertEquals(0xFF2E7D32.toInt(), g.cellMap[SheetGrid.key(2, 3)]!!.textColor)

        // 数据格：离线 → 浅橙底 + 深红加粗字 + 808080 四边边框
        val offline = g.cellMap[SheetGrid.key(3, 3)]!!
        assertEquals("离线", offline.text)
        assertEquals(0xFFFCE4D6.toInt(), offline.fillColor)
        assertEquals(0xFFC00000.toInt(), offline.textColor)
        assertTrue(offline.bold)
        assertEquals(GridBorders.ALL, offline.borderMask)
        assertEquals(0xFF808080.toInt(), offline.borderColor)
        // 备注列开了自动换行
        assertTrue(g.cellMap[SheetGrid.key(3, 5)]!!.wrap)
        assertFalse(g.cellMap[SheetGrid.key(3, 4)]!!.wrap)
        // 数值格未显式对齐 → AUTO（渲染层按数字靠右处理）
        assertEquals(GridHAlign.AUTO, g.cellMap[SheetGrid.key(2, 0)]!!.hAlign)
        assertEquals("1", g.cellMap[SheetGrid.key(2, 0)]!!.text)

        // 第二个工作表：合并标题 + 数字
        val g2 = doc.sheetGrids[1]
        assertEquals("汇总", g2.name)
        assertEquals(2, g2.cellMap[SheetGrid.key(0, 0)]!!.colSpan)
        assertEquals("状态统计", g2.cellMap[SheetGrid.key(0, 0)]!!.text)
        assertEquals("3", g2.cellMap[SheetGrid.key(1, 1)]!!.text)
        assertEquals(12f * 7 + 5f, g2.colWidthPx[0], 0.01f)
    }

    @Test
    fun xlsxNumericFormats() {
        val plain = XlsxCanvas.XfInfo(numFmtId = 0)
        val twoDecimals = XlsxCanvas.XfInfo(numFmtId = 2)
        val grouped = XlsxCanvas.XfInfo(numFmtId = 4)
        val percent = XlsxCanvas.XfInfo(numFmtId = 10)
        val customPercent = XlsxCanvas.XfInfo(numFmtId = 164)
        assertNull("General 保持原值", XlsxCanvas.formatNumeric(12.0, plain, emptyMap()))
        assertEquals("12.50", XlsxCanvas.formatNumeric(12.5, twoDecimals, emptyMap()))
        assertEquals("1,234.50", XlsxCanvas.formatNumeric(1234.5, grouped, emptyMap()))
        assertEquals("12.34%", XlsxCanvas.formatNumeric(0.1234, percent, emptyMap()))
        assertEquals("12.5%", XlsxCanvas.formatNumeric(0.125, customPercent, mapOf(164 to "0.0%")))
        // 带货币符号等复杂格式不猜，退回原始数值文本
        assertNull(XlsxCanvas.formatNumeric(12.5, XlsxCanvas.XfInfo(numFmtId = 165), mapOf(165 to "¥#,##0.00")))
    }

    @Test
    fun xlsxCanvasColLetters() {
        assertEquals("A", sheetColumnName(0))
        assertEquals("Z", sheetColumnName(25))
        assertEquals("AA", sheetColumnName(26))
        assertEquals("AZ", sheetColumnName(51))
        assertEquals("ZZ", sheetColumnName(701))
        assertEquals("AAA", sheetColumnName(702))
    }

    // ------------------------------------------------------------------ HEX 入口调整

    @Test
    fun textAndOfficeModesNoLongerContainHex() {
        val tmp = media()
        val cpp = File(tmp, "main.cpp").apply { writeText("int main() { return 0; }\n") }
        val dts = File(tmp, "board.dts").apply { writeText("/dts-v1/;\n/ {\n compatible = \"x\";\n};\n") }
        assertEquals(listOf(RenderMode.TEXT), FileTypeDetector.detect(cpp, cpp.name).modes)
        assertEquals(listOf(RenderMode.TEXT), FileTypeDetector.detect(dts, dts.name).modes)
        assertEquals(RenderMode.TEXT, FileTypeDetector.detect(dts, dts.name).defaultMode)

        // Office / PDF 只剩主模式，HEX 由顶栏菜单进入，不再当页签
        val docx = File(dir, "layout-sample.docx")
        val xlsx = File(dir, "layout-sample.xlsx")
        assertEquals(listOf(RenderMode.DOCUMENT), FileTypeDetector.detect(docx, docx.name).modes)
        assertEquals(listOf(RenderMode.DOCUMENT), FileTypeDetector.detect(xlsx, xlsx.name).modes)

        // 纯二进制文件仍然只以 HEX 打开（不属于「页签」）
        val bin = File(tmp, "data.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3, 0, 0, 7, 8)) }
        val detectedBin = FileTypeDetector.detect(bin, bin.name)
        assertEquals(listOf(RenderMode.HEX), detectedBin.modes)
        assertEquals(RenderMode.HEX, detectedBin.defaultMode)
    }

    // ------------------------------------------------------------------ 其他格式仍走重排

    @Test
    fun legacyFormatsKeepReflowOnly() {
        // .doc/.xls/.odt 没有原版式模型：wordCanvas / sheetGrids 为空，界面仍显示重排视图
        val doc = parse("sample.doc", FileKind.DOC)
        assertNull(doc.wordCanvas)
        assertTrue(doc.sheetGrids.isEmpty())
        val xls = parse("sample.xls", FileKind.XLS)
        assertTrue(xls.sheetGrids.isEmpty())
        val odt = parse("sample.odt", FileKind.ODT)
        assertNull(odt.wordCanvas)
        // 旧 DOCX 样张同样会产出原版式模型
        val sampleDocx = parse("sample.docx", FileKind.DOCX)
        assertNotNull(sampleDocx.wordCanvas)
        val sampleXlsx = parse("sample.xlsx", FileKind.XLSX)
        assertEquals(sampleXlsx.sheets.size, sampleXlsx.sheetGrids.size)
    }
}