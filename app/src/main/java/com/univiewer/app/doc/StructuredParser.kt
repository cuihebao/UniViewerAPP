package com.univiewer.app.doc

import com.univiewer.app.model.FileKind
import com.univiewer.app.model.StructuredDoc
import java.io.File

/**
 * 结构化文档解析统一入口：按 FileKind 分发到对应解析器。
 * 所有解析器只读取缓存文件，并可选地把内嵌图片写入 mediaDir；失败统一抛出 DocumentParseException。
 */
object StructuredParser {

    fun supports(kind: FileKind): Boolean = kind in SUPPORTED

    private val SUPPORTED = setOf(
        FileKind.DOCX, FileKind.DOC, FileKind.RTF, FileKind.ODT,
        FileKind.XLSX, FileKind.XLS, FileKind.ODS,
        FileKind.PPTX, FileKind.PPT, FileKind.ODP,
        FileKind.MOBI, FileKind.AZW3, FileKind.EPUB, FileKind.FB2
    )

    fun parse(file: File, kind: FileKind, mediaDir: File): StructuredDoc = when (kind) {
        FileKind.DOCX -> DocxParser.parse(file, mediaDir)
        FileKind.XLSX -> XlsxParser.parse(file, mediaDir)
        FileKind.PPTX -> PptxParser.parse(file, mediaDir)
        FileKind.ODT, FileKind.ODS, FileKind.ODP -> OdfParser.parse(file, kind, mediaDir)
        FileKind.DOC -> DocParser.parse(file)
        FileKind.XLS -> XlsParser.parse(file)
        FileKind.PPT -> PptParser.parse(file, mediaDir)
        FileKind.RTF -> RtfParser.parse(file)
        FileKind.MOBI, FileKind.AZW3 -> MobiParser.parse(file)
        FileKind.EPUB -> EpubParser.parse(file)
        FileKind.FB2 -> Fb2Parser.parse(file)
        else -> throw DocumentParseException("该类型（${kind.label}）不支持文档重排解析")
    }
}