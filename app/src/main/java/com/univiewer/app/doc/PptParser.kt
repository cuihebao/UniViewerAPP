package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.SlideData
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 旧版 PowerPoint 97-2003（.ppt）文本提取器。
 *
 * 幻灯片文字在文件里有两种存放方式，必须都覆盖，否则真实文档会整页空白：
 * 1. **内联**：Slide 容器 → PPDrawing → ClientTextbox 里直接是 TextHeaderAtom + TextCharsAtom/TextBytesAtom；
 * 2. **引用**：ClientTextbox 里只有一个 OutlineTextRefAtom（文本框在本文档大纲里的序号），真正的文字存在
 *    DocumentContainer → SlideListWithText（recType 0x0FF0、recInstance 0）中，按 SlidePersistAtom 逐页分段，
 *    段内同样是 TextHeaderAtom + TextCharsAtom/TextBytesAtom。
 *
 * PowerPoint 与 WPS 保存的 .ppt 默认用第 2 种，只有部分导出器（如 LibreOffice 另存为）写成第 1 种。
 * 因此这里先解析大纲文本表，再逐页按 OutlineTextRefAtom 的序号取回，没有引用的文本框才读内联原子。
 *
 * 标题占位符类型 0（Title）/4（Centred Title）/6（Vertical Title）/5（Subtitle）按此优先级取首个作为页面标题，
 * 标题文本框里除首行外的文字仍回到正文；正文占位符 1/4/5/6/7 渲染为项目符号。备注页（类型 2）不混入幻灯片。
 * 不还原主题、版式、图片、图表、表格与 SmartArt。
 */
object PptParser {
    private const val MAX_SLIDES = 200
    private const val MAX_RECORDS_PER_SLIDE = 100_000
    private const val MAX_DEPTH = 24
    private const val RT_SLIDE = 0x03EE
    private const val RT_TEXT_HEADER = 3999
    private const val RT_TEXT_CHARS = 4000
    private const val RT_TEXT_BYTES = 4008 // 0x0FA8：TextBytesAtom（4001 是 StyleTextPropAtom，不能当文本读）
    private const val RT_OUTLINE_REF = 3998 // 0x0F9E：OutlineTextRefAtom，正文在大纲表里的序号
    private const val RT_CLIENT_TEXTBOX = 0xF00D // OfficeArtClientTextbox，一个文本框
    private const val RT_SLIDE_LIST_WITH_TEXT = 0x0FF0 // SlideListWithText
    private const val RT_SLIDE_PERSIST = 0x03F3 // SlidePersistAtom，大纲表里一页的开始

    private data class Range(val start: Int, val end: Int)
    private data class Run(val textType: Int, val text: String)

    fun parse(file: File, mediaDir: File): StructuredDoc {
        val cfb = CfbReader(file.readBytes())
        val doc = cfb.readStream("PowerPoint Document")
            ?: throw DocumentParseException(
                if (cfb.hasStream("EncryptedSummary")) "该 PowerPoint 文档已加密，无法解析正文；可在 HEX 模式查看原始数据"
                else "不是有效的 PowerPoint 97-2003 文档：缺少 PowerPoint Document 流"
            )
        if (doc.size < 8) throw DocumentParseException("PowerPoint 文档流为空")

        // 收集幻灯片容器（物理记录顺序）
        val ranges = ArrayList<Range>()
        var scanCount = 0
        fun scan(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end && scanCount < 500_000) {
                val recVer = doc.u16le(pos) and 0x0F
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                scanCount++
                if (recVer == 0x0F) {
                    if (type == RT_SLIDE) ranges.add(Range(body, next))
                    else if (depth < MAX_DEPTH) scan(body, next, depth + 1)
                }
                if (next <= pos) break
                pos = next
            }
        }
        scan(0, doc.size, 0)
        if (ranges.isEmpty()) throw DocumentParseException("PowerPoint 文档中没有找到幻灯片")

        val outlinePages = readOutlinePages(doc)

        val slides = ArrayList<SlideData>()
        val limit = minOf(ranges.size, MAX_SLIDES)
        for (i in 0 until limit) {
            val outline = outlinePages.getOrElse(i) { emptyList() }
            val slide = extractSlide(doc, ranges[i], slides.size + 1, outline)
            if (slide != null) slides.add(slide)
        }
        val pictures = cfb.readStream("Pictures")
        val canvas = runCatching { PptCanvas.parse(doc, pictures, MediaSink(mediaDir)) }.getOrDefault(emptyList())
        val canvasSlides = if (canvas.any { it.nodes.isNotEmpty() }) canvas else emptyList()
        if (slides.isEmpty() && canvasSlides.isEmpty()) {
            throw DocumentParseException("PowerPoint 文档中没有可提取的文字（可能是纯图片幻灯片）")
        }
        val notice = when {
            ranges.size > MAX_SLIDES -> "演示文稿共 ${ranges.size} 页，仅解析前 $MAX_SLIDES 页"
            canvasSlides.isNotEmpty() -> "旧版 PPT 版式视图：按原始坐标还原文字与图片，形状填充色暂未还原"
            else -> "旧版 PPT 重排文本（版式、图片、图表与表格未还原）"
        }
        return StructuredDoc(FileKind.PPT, slides = slides, canvasSlides = canvasSlides, notice = notice)
    }

    /**
     * 解析 SlideListWithText（recInstance 0 表示幻灯片大纲）中的文本：
     * 每个 SlidePersistAtom 开启一页，其后成对的 TextHeaderAtom + TextCharsAtom/TextBytesAtom 属于该页。
     * 返回顺序与 Slide 容器在文档中的顺序一致（MS-PPT 规定两者按幻灯片序号对应）。
     */
    /** 供版式解析使用：每页的 (文字类型, 文本) 列表 */
    internal fun outlineTexts(doc: ByteArray): List<List<Pair<Int, String>>> =
        readOutlinePages(doc).map { page -> page.map { it.textType to it.text } }

    private fun readOutlinePages(doc: ByteArray): List<List<Run>> {
        var found: List<List<Run>>? = null
        var count = 0
        fun locate(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end && count < 500_000 && found == null) {
                val header = doc.u16le(pos)
                val recVer = header and 0x0F
                val recInstance = header shr 4
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                count++
                if (recVer == 0x0F) {
                    if (type == RT_SLIDE_LIST_WITH_TEXT && recInstance == 0) {
                        val pages = readOutlineEntries(doc, body, next)
                        if (pages.isNotEmpty()) found = pages
                    } else if (depth < MAX_DEPTH) {
                        locate(body, next, depth + 1)
                    }
                }
                if (next <= pos) break
                pos = next
            }
        }
        locate(0, doc.size, 0)
        return found ?: emptyList()
    }

    private fun readOutlineEntries(doc: ByteArray, start: Int, end: Int): List<List<Run>> {
        val pages = ArrayList<MutableList<Run>>()
        var curType = -1
        var count = 0
        var pos = start
        while (pos + 8 <= end && count < 100_000) {
            val recVer = doc.u16le(pos) and 0x0F
            val type = doc.u16le(pos + 2)
            val len = doc.i32le(pos + 4)
            if (len < 0) break
            val body = pos + 8
            val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
            count++
            if (recVer != 0x0F) when (type) {
                RT_SLIDE_PERSIST -> pages.add(ArrayList())
                RT_TEXT_HEADER -> if (len >= 4) curType = doc.i32le(body)
                RT_TEXT_CHARS -> {
                    if (len >= 2 && curType != 2) {
                        val text = sanitize(String(doc, body, len - (len % 2), StandardCharsets.UTF_16LE))
                        if (text.isNotEmpty()) pages.lastOrNull()?.add(Run(curType, text))
                    }
                    curType = -1
                }
                RT_TEXT_BYTES -> {
                    if (len > 0 && curType != 2) {
                        val text = sanitize(decodeLegacyBytes(doc, body, len))
                        if (text.isNotEmpty()) pages.lastOrNull()?.add(Run(curType, text))
                    }
                    curType = -1
                }
            }
            if (next <= pos) break
            pos = next
        }
        return pages.map { it.toList() }
    }

    private fun extractSlide(doc: ByteArray, range: Range, number: Int, outline: List<Run>): SlideData? {
        val runs = ArrayList<Run>()
        var curType = -1
        var outlineRef = -1
        var count = 0

        fun addRun(raw: String, type: Int) {
            if (type == 2) return // Notes 备注页
            val joined = sanitize(raw)
            if (joined.isNotEmpty()) runs.add(Run(type, joined))
        }

        fun walk(start: Int, end: Int, depth: Int) {
            var pos = start
            while (pos + 8 <= end && count < MAX_RECORDS_PER_SLIDE) {
                val recVer = doc.u16le(pos) and 0x0F
                val type = doc.u16le(pos + 2)
                val len = doc.i32le(pos + 4)
                if (len < 0) break
                val body = pos + 8
                val next = (body.toLong() + len).coerceAtMost(end.toLong()).toInt()
                count++
                if (recVer == 0x0F) {
                    if (type == RT_CLIENT_TEXTBOX) {
                        // 一个文本框：先读内联文字，若只有 OutlineTextRefAtom 则按序号取大纲表里的文字
                        val before = runs.size
                        val savedType = curType
                        val savedRef = outlineRef
                        curType = -1
                        outlineRef = -1
                        if (depth < MAX_DEPTH) walk(body, next, depth + 1)
                        if (runs.size == before && outlineRef >= 0 && outlineRef < outline.size) {
                            addRun(outline[outlineRef].text, outline[outlineRef].textType)
                        }
                        curType = savedType
                        outlineRef = savedRef
                    } else if (depth < MAX_DEPTH) {
                        walk(body, next, depth + 1)
                    }
                } else when (type) {
                    RT_TEXT_HEADER -> if (len >= 4) curType = doc.i32le(body)
                    RT_TEXT_CHARS -> {
                        val n = len - (len % 2)
                        if (n > 0) addRun(String(doc, body, n, StandardCharsets.UTF_16LE), curType)
                        curType = -1
                    }
                    RT_TEXT_BYTES -> {
                        if (len > 0) addRun(decodeLegacyBytes(doc, body, len), curType)
                        curType = -1
                    }
                    RT_OUTLINE_REF -> if (len >= 4) outlineRef = doc.i32le(body)
                }
                if (next <= pos) break
                pos = next
            }
        }
        walk(range.start, range.end, 0)

        // 早期格式里整页文字只存在大纲表中、Slide 里没有任何引用时，直接按页取用
        if (runs.isEmpty() && outline.isNotEmpty()) {
            for (run in outline) addRun(run.text, run.textType)
        }
        if (runs.isEmpty()) return null

        // 标题：按 Title / Centred Title / Vertical Title / Subtitle 的优先级取首个文本框，
        // 只取该文本框的首行，剩余行仍作为正文（导出器常把整页文字塞进同一个文本框）。
        var titleIndex = -1
        for (preferred in intArrayOf(0, 4, 6, 5)) {
            val idx = runs.indexOfFirst { it.textType == preferred }
            if (idx >= 0) {
                titleIndex = idx
                break
            }
        }
        val title = if (titleIndex >= 0) {
            runs[titleIndex].text.split('\n').firstOrNull { it.isNotBlank() }?.trim()
        } else null

        val blocks = ArrayList<DocBlock>()
        for ((i, run) in runs.withIndex()) {
            val lines = run.text.split('\n')
            val from = if (i == titleIndex) 1 else 0
            for (li in from until lines.size) {
                val t = lines[li].trim()
                if (t.isEmpty()) continue
                when (run.textType) {
                    1, 4, 5, 6, 7 -> blocks.add(DocBlock.Paragraph(listOf(Span(t)), ParagraphStyle.LIST_ITEM, level = 0))
                    else -> blocks.add(DocBlock.Paragraph(listOf(Span(t))))
                }
            }
        }
        if (title == null && blocks.isEmpty()) return null
        return SlideData(number, title, blocks)
    }

    /** 段落标记 \r、软回车 \u000B、分页 \u000C 统一成换行，去掉控制字符与空行。 */
    private fun sanitize(raw: String): String {
        val cleaned = raw.replace('\u000B', '\n').replace('\u000C', '\n').replace('\u0000', ' ')
        return cleaned.split('\r', '\n')
            .map { line -> line.replace(Regex("[\\u0000-\\u0008\\u000E-\\u001F]"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    /** TextBytesAtom 按旧代码页编码：ASCII 直接读，非 ASCII 依次尝试严格 UTF-8、GBK，最后回退 CP1252。 */
    private fun decodeLegacyBytes(doc: ByteArray, off: Int, len: Int): String {
        val b = doc.copyOfRange(off, off + len)
        val hasHigh = b.any { (it.toInt() and 0x80) != 0 }
        if (!hasHigh) return String(b, StandardCharsets.ISO_8859_1)
        strictDecode(b, StandardCharsets.UTF_8)?.let { if (it.any { ch -> ch.code > 0x7F }) return it }
        strictDecode(b, GBK)?.let { return it }
        return String(b, CP1252)
    }

    private fun strictDecode(bytes: ByteArray, charset: Charset): String? = runCatching {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }.getOrNull()

    private val GBK: Charset = runCatching { Charset.forName("GBK") }.getOrDefault(StandardCharsets.ISO_8859_1)
    private val CP1252: Charset = runCatching { Charset.forName("windows-1252") }.getOrDefault(StandardCharsets.ISO_8859_1)
}
