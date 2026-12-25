package com.univiewer.app.model

/** 渲染模式：同一个文件可在文本 / 结构化文档 / HEX / PDF 之间切换。 */
enum class RenderMode(val label: String) {
    TEXT("文本"),
    DOCUMENT("文档"),
    HEX("HEX"),
    PDF("PDF")
}

/** 用于首页图标、配色与文案的粗分类。 */
enum class DocCategory {
    CODE, TEXT, WORD, SHEET, SLIDES, PDF, KINDLE, EBOOK, BINARY
}

/** 支持的文件种类。 */
enum class FileKind(val label: String, val category: DocCategory) {
    SOURCE("源代码", DocCategory.CODE),
    TEXT("纯文本", DocCategory.TEXT),
    DOCX("Word 文档", DocCategory.WORD),
    DOC("Word 97–2003", DocCategory.WORD),
    RTF("RTF 文档", DocCategory.WORD),
    ODT("OpenDocument 文本", DocCategory.WORD),
    XLSX("Excel 工作簿", DocCategory.SHEET),
    XLS("Excel 97–2003", DocCategory.SHEET),
    ODS("OpenDocument 表格", DocCategory.SHEET),
    PPTX("PowerPoint 演示文稿", DocCategory.SLIDES),
    PPT("PowerPoint 97–2003", DocCategory.SLIDES),
    ODP("OpenDocument 演示", DocCategory.SLIDES),
    PDF("PDF 文档", DocCategory.PDF),
    MOBI("Kindle 电子书", DocCategory.KINDLE),
    AZW3("Kindle AZW3", DocCategory.KINDLE),
    EPUB("EPUB 电子书", DocCategory.EBOOK),
    FB2("FictionBook", DocCategory.EBOOK),
    BINARY("二进制文件", DocCategory.BINARY)
}

/** 轻量语法高亮使用的语言分类。 */
enum class SyntaxLanguage {
    PLAIN, C, CPP, JAVA, KOTLIN, PYTHON, JAVASCRIPT, JSON, XML, HTML, CSS, SHELL, SQL, MARKDOWN, INI, ASM, CMAKE
}

data class FileInfo(
    val name: String,
    val size: Long,
    val extension: String,
    val kind: FileKind,
    val formatLabel: String,
    val language: SyntaxLanguage,
    val modes: List<RenderMode>,
    val cachePath: String
)

// ---------------------------------------------------------------------------
// 结构化文档模型（Office / Kindle / EPUB 共用）
// ---------------------------------------------------------------------------

data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val superscript: Boolean = false,
    val subscript: Boolean = false
)

enum class ParagraphStyle { NORMAL, LIST_ITEM, QUOTE }

data class TableCell(val spans: List<Span>) {
    val text: String get() = spans.joinToString("") { it.text }
    val isBlank: Boolean get() = text.isBlank()
}

sealed interface DocBlock {
    data class Heading(val level: Int, val spans: List<Span>) : DocBlock
    data class Paragraph(
        val spans: List<Span>,
        val style: ParagraphStyle = ParagraphStyle.NORMAL,
        val level: Int = 0
    ) : DocBlock

    data class Table(val rows: List<List<TableCell>>, val headerRow: Boolean = true) : DocBlock
    data class Image(val path: String, val caption: String? = null) : DocBlock
    data class Divider(val pageBreak: Boolean = false) : DocBlock
}

data class SheetData(
    val name: String,
    val rows: List<List<String>>,
    val colCount: Int,
    val truncated: Boolean = false
)

data class SlideData(
    val number: Int,
    val title: String?,
    val blocks: List<DocBlock>
)

data class StructuredDoc(
    val format: FileKind,
    val title: String? = null,
    val author: String? = null,
    val blocks: List<DocBlock> = emptyList(),
    val sheets: List<SheetData> = emptyList(),
    val slides: List<SlideData> = emptyList(),
    val canvasSlides: List<SlideCanvas> = emptyList(),
    /** DOCX 原版式模型（页面尺寸 / 边距 / 段落 / 表格 / 图片）；其他格式为 null，退回重排视图 */
    val wordCanvas: WordCanvas? = null,
    /** XLSX 原版式网格（样式 / 列宽行高 / 合并单元格）；其他格式为空，退回重排表格视图 */
    val sheetGrids: List<SheetGrid> = emptyList(),
    val notice: String? = null
)

// ---------------------------------------------------------------------------
// 文本 / HEX 视图状态
// ---------------------------------------------------------------------------

data class TextPage(
    val index: Int,
    val pageCount: Int,
    val startByte: Long,
    val endByte: Long,
    val firstLine: Long,
    val lines: List<String>
) {
    val text: String get() = lines.joinToString("\n")
    val lineCount: Int get() = lines.size
}

data class ReaderPrefs(
    val fontSize: Int = 14,
    val wrapLines: Boolean = false,
    val showLineNumbers: Boolean = true
)

data class RecentFile(
    val uri: String,
    val name: String,
    val size: Long,
    val lastOpened: Long,
    val extension: String
)

fun List<Span>.plainText(): String = joinToString("") { it.text }

fun normalizeSpans(spans: List<Span>): List<Span> {
    val merged = ArrayList<Span>(spans.size)
    for (span in spans) {
        if (span.text.isEmpty()) continue
        val last = merged.lastOrNull()
        if (last != null && last.copy(text = "") == span.copy(text = "")) {
            merged[merged.lastIndex] = last.copy(text = last.text + span.text)
        } else {
            merged.add(span)
        }
    }
    return merged
}