package com.univiewer.app

import com.univiewer.app.data.FileTypeDetector
import com.univiewer.app.doc.DocumentParseException
import com.univiewer.app.doc.HtmlToBlocks
import com.univiewer.app.doc.MobiParser
import com.univiewer.app.doc.StructuredParser
import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.PictureNode
import com.univiewer.app.model.RenderMode
import com.univiewer.app.model.ShapeNode
import com.univiewer.app.model.StructuredDoc
import com.univiewer.app.model.SyntaxLanguage
import com.univiewer.app.ui.canvasFontSp
import com.univiewer.app.ui.canvasLineHeightPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 使用真实样张（LibreOffice / python-docx / python-pptx 生成、libmobi 开源样本）验证各结构化解析器。
 * 样张默认随工程放在 app/src/test/resources/samples；也可用 -Duniviewer.samplesDir=... 或环境变量
 * UNIVIEWER_SAMPLES 指向外部目录。目录不存在时整类跳过，保证只拷贝部分源码也能跑通其余单元测试。
 */
class ParserSampleTest {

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
        assumeTrue("未找到样张目录 ${dir.absolutePath}，跳过真实文档解析测试", dir.isDirectory)
    }

    private fun media(): File =
        File(System.getProperty("java.io.tmpdir") ?: ".", "univiewer_test_media").apply {
            deleteRecursively()
            mkdirs()
        }

    private fun parse(name: String, kind: FileKind): StructuredDoc =
        StructuredParser.parse(File(dir, name), kind, media())

    private fun blockText(b: DocBlock): String = when (b) {
        is DocBlock.Heading -> "#".repeat(b.level) + " " + b.spans.joinToString("") { it.text }
        is DocBlock.Paragraph -> "[" + b.style.name + (if (b.level > 0) ":${b.level}" else "") + "] " + b.spans.joinToString("") { it.text }
        is DocBlock.Table -> "TABLE " + b.rows.take(4).joinToString(" | ") { row -> row.joinToString(" ¦ ") { c -> c.spans.joinToString("") { it.text } } }
        is DocBlock.Image -> "IMAGE " + b.path.substringAfterLast('/')
        is DocBlock.Divider -> if (b.pageBreak) "--- pagebreak ---" else "--- divider ---"
    }

    private fun allText(doc: StructuredDoc): String = buildString {
        fun add(b: DocBlock) {
            when (b) {
                is DocBlock.Heading -> append(b.spans.joinToString("") { it.text }).append('\n')
                is DocBlock.Paragraph -> append(b.spans.joinToString("") { it.text }).append('\n')
                is DocBlock.Table -> b.rows.forEach { row -> row.forEach { c -> append(c.spans.joinToString("") { it.text }).append('\t') }; append('\n') }
                else -> {}
            }
        }
        doc.blocks.forEach(::add)
        doc.sheets.forEach { s -> s.rows.forEach { r -> append(r.joinToString("\t")).append('\n') } }
        doc.slides.forEach { s -> s.title?.let { append(it).append('\n') }; s.blocks.forEach(::add) }
    }

    @Test
    fun docxSample() {
        val doc = parse("sample.docx", FileKind.DOCX)
        assertTrue(doc.blocks.any { it is DocBlock.Heading && blockText(it).contains("第一章 概述") })
        val para = doc.blocks.filterIsInstance<DocBlock.Paragraph>().first { blockText(it).contains("加粗") }
        assertTrue(para.spans.any { it.text.contains("加粗") && it.bold })
        assertTrue(para.spans.any { it.text.contains("斜体") && it.italic })
        assertTrue(doc.blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.LIST_ITEM && blockText(it).contains("编码自动检测") })
        val table = doc.blocks.filterIsInstance<DocBlock.Table>().first()
        assertEquals("格式", table.rows[0][0].spans.joinToString("") { it.text })
        assertEquals("Excel", table.rows[2][0].spans.joinToString("") { it.text })
        val images = doc.blocks.filterIsInstance<DocBlock.Image>()
        assertTrue("docx 内嵌图片应被提取", images.isNotEmpty() && File(images[0].path).exists())
    }

    @Test
    fun xlsxSample() {
        val doc = parse("sample.xlsx", FileKind.XLSX)
        assertEquals(2, doc.sheets.size)
        val s = doc.sheets[0]
        assertEquals("销售数据", s.name)
        assertTrue(s.rows[1].contains("键盘"))
        assertTrue("日期应格式化", s.rows[1].any { it.startsWith("2026-01-15") })
        assertTrue("无缓存公式应显示公式", s.rows[1].any { it == "=C2*D2" })
        assertTrue(s.rows[1].contains("TRUE"))
        val s2 = doc.sheets[1]
        assertEquals("稀疏表", s2.name)
        assertTrue(s2.rows.any { it.contains("左上偏移") })
    }

    @Test
    fun pptxSample() {
        val doc = parse("sample.pptx", FileKind.PPTX)
        assertEquals(2, doc.slides.size)
        assertEquals("万能文档查看器", doc.slides[0].title)
        assertTrue(doc.slides[0].blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.LIST_ITEM && blockText(it).contains("HEX") })
        assertEquals("图片与表格", doc.slides[1].title)
        val slideBlocks = doc.slides.flatMap { it.blocks }
        assertTrue(slideBlocks.any { it is DocBlock.Image && File(it.path).exists() })
        assertTrue(slideBlocks.any { it is DocBlock.Table })
    }

    @Test
    fun odtSample() {
        val doc = parse("sample.odt", FileKind.ODT)
        assertTrue(allText(doc).contains("第一章 概述"))
        assertTrue(allText(doc).contains("加粗"))
        assertTrue(doc.blocks.any { it is DocBlock.Heading })
        assertTrue(doc.blocks.any { it is DocBlock.Image && File(it.path).exists() })
    }

    @Test
    fun odsSample() {
        val doc = parse("sample.ods", FileKind.ODS)
        assertTrue(doc.sheets.isNotEmpty())
        assertTrue(doc.sheets[0].rows.any { it.contains("键盘") })
    }

    @Test
    fun odpSample() {
        val doc = parse("sample.odp", FileKind.ODP)
        assertTrue(doc.slides.size >= 2)
        assertTrue(doc.slides.any { s -> s.title?.contains("万能文档查看器") == true || s.blocks.any { blockText(it).contains("万能文档查看器") } })
    }

    @Test
    fun legacyDocSample() {
        val doc = parse("sample.doc", FileKind.DOC)
        val t = allText(doc)
        assertTrue("doc 应包含标题: $t", t.contains("第一章 概述"))
        assertTrue(t.contains("加粗"))
        assertTrue(t.contains("English"))
        assertTrue(t.contains("结尾段落"))
    }

    @Test
    fun legacyXlsSample() {
        val doc = parse("sample.xls", FileKind.XLS)
        assertEquals(2, doc.sheets.size)
        val s = doc.sheets[0]
        assertEquals("销售数据", s.name)
        val t = allText(doc)
        assertTrue("xls 应包含产品: $t", t.contains("键盘"))
        assertTrue("xls 应包含日期: $t", t.contains("2026-01-15") || t.contains("2026/1/15") || t.contains("2026-1-15"))
        assertTrue("xls 应包含布尔", t.contains("TRUE"))
        assertTrue("xls 应包含浮点", t.contains("3.14"))
    }

    @Test
    fun legacyPptSample() {
        val doc = parse("sample.ppt", FileKind.PPT)
        assertEquals(2, doc.slides.size)
        assertEquals("万能文档查看器", doc.slides[0].title)
        assertTrue(
            "第一页列表项应包含 HEX：${doc.slides[0].blocks}",
            doc.slides[0].blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.LIST_ITEM && blockText(it).contains("HEX") }
        )
        assertEquals("图片与表格", doc.slides[1].title)
        val second = doc.slides[1].blocks.filterIsInstance<DocBlock.Paragraph>().map { blockText(it) }
        assertTrue("第二页应提取表格文字：$second", second.any { it.contains("格式") } && second.any { it.contains("PPTX") } && second.any { it.contains("已支持") })
    }

    @Test
    fun pptPictureSlides() {
        // WPS 导出的图片型 PPT：每页只有一张全屏图片，没有文字，也没有 ClientAnchor
        val doc = parse("powerpoint-picture.ppt", FileKind.PPT)
        assertEquals("应解析出 6 页", 6, doc.canvasSlides.size)
        val page = doc.canvasSlides[0]
        assertEquals(9144000f, page.widthEmu, 2f)
        assertEquals(6858000f, page.heightEmu, 2f)
        assertTrue("每页应至少有一个节点：${page.nodes}", page.nodes.isNotEmpty())
        val pics = page.nodes.filterIsInstance<PictureNode>()
        assertTrue("应还原出图片节点", pics.isNotEmpty())
        assertTrue("图片应铺满整页", pics.any { it.frame.width > page.widthEmu * 0.9f })
        val files = pics.map { it.path }
        assertTrue("图片应落盘：$files", files.isNotEmpty())
        files.forEach { path ->
            val f = File(path)
            assertTrue("图片文件应存在：$path", f.exists() && f.length() > 1000)
            // 这个样本里 BLIP 记录标成 PNG，实际内容是 GIF，只要能被图库识别即可
            val head = ByteArray(4).also { buf -> f.inputStream().use { it.read(buf) } }
            val sig = head.joinToString("") { "%02X".format(it) }
            assertTrue(
                "图片头应是 PNG/JPEG/GIF/BMP：$sig",
                sig.startsWith("89504E47") || sig.startsWith("FFD8FF") ||
                    sig.startsWith("47494638") || sig.startsWith("424D")
            )
        }
    }

    @Test
    fun dtsDetection() {
        val tmp = File(System.getProperty("java.io.tmpdir") ?: ".", "univiewer_dts_test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val dtsText = "/dts-v1/;\n/ {\n  model = \"Demo\";\n  compatible = \"vendor,board\";\n};\n"
            // .dts 按扩展名走设备树源码，使用 C 系语法高亮
            val named = File(tmp, "board.dts").apply { writeText(dtsText) }
            val byName = FileTypeDetector.detect(named, named.name)
            assertEquals(FileKind.SOURCE, byName.kind)
            assertEquals(SyntaxLanguage.C, byName.language)
            assertEquals("设备树源文件", byName.label)
            assertTrue(byName.modes.contains(RenderMode.TEXT))

            // 微信转存可能丢掉扩展名：没有扩展名时按内容认出设备树，仍进文本/源码模式而不是 HEX
            val noExt = File(tmp, "wx_tmp_12345").apply { writeText(dtsText) }
            val byContent = FileTypeDetector.detect(noExt, noExt.name)
            assertEquals(FileKind.SOURCE, byContent.kind)
            assertEquals(SyntaxLanguage.C, byContent.language)
            assertTrue(byContent.label.contains("设备树"))
            assertTrue(byContent.modes.contains(RenderMode.TEXT))

            // 普通无扩展名文本不应被误判成设备树
            val plain = File(tmp, "wx_tmp_67890").apply { writeText("hello world\njust some notes\n") }
            val plainType = FileTypeDetector.detect(plain, plain.name)
            assertEquals(FileKind.TEXT, plainType.kind)
            assertEquals(SyntaxLanguage.PLAIN, plainType.language)
            assertTrue(plainType.modes.contains(RenderMode.TEXT))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun pptLayoutCanvas() {
        // 旧版 ppt 的几何在 OfficeArtClientAnchor，单位是 1/576 英寸（页面 5760x4320）
        val inline = parse("powerpoint-inline.ppt", FileKind.PPT)
        assertTrue("旧版 PPT 应产出画布页", inline.canvasSlides.isNotEmpty())
        val page = inline.canvasSlides[0]
        assertEquals(9144000f, page.widthEmu, 2f)
        assertEquals(6858000f, page.heightEmu, 2f)
        val shapes = page.nodes.filterIsInstance<ShapeNode>()
        assertTrue("应至少还原两个文本框：${shapes.size}", shapes.size >= 2)
        assertTrue("文本框必须落在页面内：${shapes.map { it.frame }}", shapes.all { it.frame.isValid })
        assertTrue(
            "标题应位于页面上半部：${shapes.map { it.frame }}",
            shapes.any { it.frame.top < page.heightEmu * 0.5f && it.frame.width > page.widthEmu * 0.4f }
        )
        val texts = shapes.flatMap { node -> node.text?.paragraphs?.map { it.text } ?: emptyList() }
        assertTrue("应保留幻灯片文字：$texts", texts.any { it.contains("Title of the first slide") })

        // 大纲表存文字的文件也要能定位
        val outline = parse("powerpoint-outline.ppt", FileKind.PPT)
        assertTrue("大纲表文字应能进入画布", outline.canvasSlides.any { c -> c.nodes.isNotEmpty() })
    }

    fun pptxLayoutCanvas() {
        // 版式渲染：slide 里占位符的 <p:spPr/> 是空的，位置必须从 slideLayout 继承，否则会堆在左上角
        val doc = parse("sample.pptx", FileKind.PPTX)
        assertEquals(2, doc.canvasSlides.size)
        val first = doc.canvasSlides[0]
        assertEquals(9144000f, first.widthEmu, 1f)
        assertEquals(6858000f, first.heightEmu, 1f)
        assertTrue("每页应有版式节点", first.nodes.isNotEmpty())
        val shapes = first.nodes.filterIsInstance<ShapeNode>()
        assertTrue("应至少继承到两个占位符位置：${shapes.map { it.frame }}", shapes.size >= 2)
        assertTrue("标题不能落在左上角原点：${shapes.map { it.frame }}", shapes.any { it.frame.top > 1_000_000f })
        assertTrue("宽高必须为正：${shapes.map { it.frame }}", shapes.all { it.frame.isValid })
        val texts = shapes.flatMap { node -> node.text?.paragraphs?.map { it.text } ?: emptyList() }
        assertTrue("应保留幻灯片文字：$texts", texts.any { it.contains("万能文档查看器") })
    }

    @Test
    fun workReportPptxLayout() {
        // 真实办公 PPTX（16:9，6 页）：回归三处版式问题 —— 字号换算漏除 density 导致「字都挤压了」、
        // lnSpc 的 spcPct 子元素没读到导致行距恒为 1、cxnSp 分隔线被整段跳过
        val doc = parse("work-report.pptx", FileKind.PPTX)
        assertEquals(6, doc.canvasSlides.size)
        val first = doc.canvasSlides[0]
        assertEquals(12192000f, first.widthEmu, 1f)
        assertEquals(6858000f, first.heightEmu, 1f)
        val shapes = first.nodes.filterIsInstance<ShapeNode>()
        val title = shapes.firstOrNull { node ->
            node.text?.paragraphs?.any { it.text.contains("五条产品线完成核心功能开发与版本迭代") } == true
        }
        assertNotNull("应解析到 28pt 标题文本框", title)
        val paragraphs = title!!.text!!.paragraphs
        val run = paragraphs.flatMap { it.runs }.first { it.text.contains("五条产品线") }
        assertEquals(28f, run.sizePt, 0.01f)
        assertTrue("应解析出 125% 行距：${paragraphs.map { it.lineSpacing }}", paragraphs.all { kotlin.math.abs(it.lineSpacing - 1.25f) < 0.01f })
        assertTrue("文本框尺寸应远大于文字宽度的一半以上：${title.frame}", title.frame.width > 8_000_000f)
        assertTrue("cxnSp 分隔线应画成色块", shapes.any { it.text == null && it.fillColor == 0xFFE4E7EB.toInt() })
        // 颜色修饰：slide2 的 <a:alpha val="7000"/>（7% 青色圆角底板）必须保留为半透明，不能画成不透明大色块
        val second = doc.canvasSlides[1]
        val alphaFill = second.nodes.filterIsInstance<ShapeNode>().mapNotNull { it.fillColor }
            .firstOrNull { ((it ushr 24) and 0xFF) in 1..254 }
        assertNotNull("第 2 页应有半透明填充（alpha 7000）", alphaFill)
        assertEquals(0x0E5A6B, alphaFill!! and 0xFFFFFF)
        assertEquals(17, (alphaFill ushr 24) and 0xFF)
        // 项目符号（<a:buChar char="•"/>）：段落要带上 bullet 标记，渲染时会补 "• "
        val bulletParagraphs = doc.canvasSlides.flatMap { slide ->
            slide.nodes.filterIsInstance<ShapeNode>().flatMap { it.text?.paragraphs ?: emptyList() }
        }.filter { it.bullet }
        assertTrue("应解析到项目符号段落", bulletParagraphs.isNotEmpty())
        // 画布字号换算：sp = px / (density × fontScale)，除错就会按设备密度放大 2~4 倍
        assertEquals(100f, canvasFontSp(300f, 3f, 1f), 0.001f)
        assertEquals(100f, canvasFontSp(345f, 3f, 1.15f), 0.01f)
        // 单倍行距 ≈ 1.2 × 字号，125% 即 1.5 × 字号
        assertEquals(15f, canvasLineHeightPx(10f, 1.25f), 0.001f)
    }

    @Test
    fun powerpointOutlineTextSample() {
        // PowerPoint／WPS 保存的 .ppt 默认把文字放在 SlideListWithText，Slide 里只留 OutlineTextRefAtom
        val doc = parse("powerpoint-outline.ppt", FileKind.PPT)
        assertTrue("应有幻灯片：${doc.slides.size}", doc.slides.isNotEmpty())
        assertEquals("This is a test title", doc.slides[0].title)
        val first = doc.slides[0].blocks.filterIsInstance<DocBlock.Paragraph>().map { blockText(it) }
        assertTrue("第一页正文应取回大纲文字：$first", first.any { it.contains("This is a test subtitle") })
        assertTrue("第一页正文应取回第二行：$first", first.any { it.contains("This is on page 1") })
    }

    @Test
    fun powerpointInlineTextSample() {
        val doc = parse("powerpoint-inline.ppt", FileKind.PPT)
        assertEquals(2, doc.slides.size)
        assertEquals("Title of the first slide", doc.slides[0].title)
        assertEquals("This is the second slide", doc.slides[1].title)
        val second = doc.slides[1].blocks.filterIsInstance<DocBlock.Paragraph>().map { blockText(it) }
        assertTrue("第二页应有项目符号正文：$second", second.any { it.contains("bullet points") })
    }

    @Test
    fun rtfSample() {
        val doc = parse("sample.rtf", FileKind.RTF)
        val t = allText(doc)
        assertTrue("RTF 应解码 GBK 字节: $t", t.contains("中文"))
        assertTrue(t.contains("测试"))
        assertTrue(t.contains("Hello RTF"))
        assertTrue("RTF \\uN 应解码", t.contains("你好"))
        assertTrue("同段内分组不应拆行: $t", t.contains("Bold run"))
    }

    @Test
    fun libreOfficeRtfSample() {
        val doc = parse("lo_sample.rtf", FileKind.RTF)
        val t = allText(doc)
        assertTrue("LibreOffice RTF 应包含中文: ${t.take(400)}", t.contains("第一章 概述"))
        assertTrue(t.contains("English"))
    }

    @Test
    fun epubSample() {
        val doc = parse("sample.epub", FileKind.EPUB)
        assertEquals("测试电子书 EPUB", doc.title)
        assertEquals("李四", doc.author)
        val t = allText(doc)
        assertTrue(t.contains("第一章 编码"))
        assertTrue("实体应解码: $t", t.contains("与实体 & <标签>"))
        assertTrue(doc.blocks.any { it is DocBlock.Divider && it.pageBreak })
        assertTrue(doc.blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.LIST_ITEM })
        assertTrue(doc.blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.QUOTE })
    }

    @Test
    fun libreOfficeEpubSample() {
        val doc = parse("lo_sample.epub", FileKind.EPUB)
        val t = allText(doc)
        assertTrue("LibreOffice EPUB 应包含标题: ${t.take(600)}", t.contains("第一章 概述"))
        assertTrue(t.contains("English"))
    }

    @Test
    fun fb2Samples() {
        val doc = parse("sample_utf8.fb2", FileKind.FB2)
        assertEquals("测试小说", doc.title)
        assertEquals("张 三", doc.author)
        val t = allText(doc)
        assertTrue(t.contains("第一卷 开端"))
        assertTrue(t.contains("这是第一段正文，带有强调。"))
        assertTrue(t.contains("小节标题"))
        assertTrue(t.contains("第一行诗"))

        val ru = parse("sample_cp1251.fb2", FileKind.FB2)
        assertEquals("Тестовая книга", ru.title)
        assertTrue(allText(ru).contains("Привет, мир!"))
    }

    @Test
    fun mobiSamples() {
        val cp = parse("sample-cp1252.mobi", FileKind.MOBI)
        assertTrue("cp1252 MOBI 应有正文块", cp.blocks.isNotEmpty())
        val cpText = allText(cp)
        assertTrue("cp1252 MOBI 文本过短: ${cpText.take(200)}", cpText.length > 200)

        val un = parse("sample-unicode-uncompressed.mobi", FileKind.MOBI)
        assertTrue("Unicode MOBI 应有正文块", un.blocks.isNotEmpty())

        val tr = parse("sample-textread.mobi", FileKind.MOBI)
        assertTrue("PalmDOC 应有正文块", tr.blocks.isNotEmpty())
    }

    @Test
    fun mobiHuffDicGivesClearError() {
        try {
            parse("sample-unicode-huffdic.mobi", FileKind.MOBI)
            fail("HUFF/CDIC 应抛出明确错误")
        } catch (e: DocumentParseException) {
            assertTrue(e.message?.contains("HUFF") == true)
        }
    }

    @Test
    fun mobiDrmGivesClearError() {
        try {
            parse("sample-drm-v1.mobi", FileKind.MOBI)
            fail("DRM 应抛出明确错误")
        } catch (e: DocumentParseException) {
            assertTrue(e.message?.contains("DRM") == true || e.message?.contains("加密") == true)
        }
    }

    @Test
    fun htmlHelperBasic() {
        val blocks = HtmlToBlocks.parse("<h1>Title</h1><p>A &amp; B <b>bold</b></p><ul><li>one</li><li>two</li></ul>")
        assertTrue(blocks.size >= 4)
        assertNotNull(blocks.firstOrNull { it is DocBlock.Heading })
        assertTrue(blocks.any { it is DocBlock.Paragraph && it.style == ParagraphStyle.LIST_ITEM })
    }

    @Test
    fun palmDocDecompressEdgeCases() {
        // 'a' 字面量 + 0xC1（空格+'A'） + 回溯引用 pair=0x0018（距离 3、长度 3，指向开头的 'a'）
        val input = byteArrayOf('a'.code.toByte(), 0xC1.toByte(), 0x80.toByte(), 0x18)
        val out = PalmDocDecompressCall(input)
        assertEquals("a Aaaa", String(out))
    }

    private fun PalmDocDecompressCall(input: ByteArray): ByteArray = MobiParser.decompressPalmDoc(input)
}