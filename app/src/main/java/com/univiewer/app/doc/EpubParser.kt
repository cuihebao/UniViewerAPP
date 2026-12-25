package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.StructuredDoc
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

/**
 * EPUB 2/3 解析器：
 * 读取 META-INF/container.xml → OPF → spine 阅读顺序 → 每个 XHTML 经 HtmlToBlocks 转为文档块。
 * 采用纯文本重排，不还原原书 CSS 排版与内嵌图片（图片会以 alt 文本占位）。
 */
object EpubParser {

    private const val MAX_DOCS = 600
    private const val MAX_BLOCKS = 80_000

    private data class ManifestItem(val id: String, val path: String, val mediaType: String, val properties: String)

    fun parse(file: File): StructuredDoc {
        ZipFile(file).use { zip ->
            val container = ZipSupport.readEntryText(zip, "META-INF/container.xml")
                ?: throw DocumentParseException("不是有效的 EPUB：缺少 META-INF/container.xml")
            val opfPath = findRootfile(container)
                ?: zip.entries().asSequence().map { it.name }.firstOrNull { it.endsWith(".opf") }
                ?: throw DocumentParseException("EPUB 中缺少 OPF 包描述文件")
            val opfText = ZipSupport.readEntryText(zip, opfPath)?.removePrefix("\uFEFF")
                ?: throw DocumentParseException("无法读取 EPUB 的 OPF 文件：$opfPath")
            val opfDir = opfPath.substringBeforeLast('/', "")

            var title: String? = null
            var author: String? = null
            val creators = ArrayList<String>()
            val manifest = LinkedHashMap<String, ManifestItem>()
            val spineIds = ArrayList<String>()
            var inMetadata = false

            val p = XmlParsers.newParser()
            p.setInput(StringReader(opfText))
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                when (p.eventType) {
                    XmlPullParser.START_TAG -> when (p.name) {
                        "metadata" -> inMetadata = true
                        "title" -> if (inMetadata) {
                            val t = p.readElementText().trim()
                            if (title == null && t.isNotEmpty()) title = t
                        }
                        "creator" -> if (inMetadata) {
                            val t = p.readElementText().trim()
                            if (t.isNotEmpty() && creators.size < 6) creators.add(t)
                        }
                        "item" -> {
                            val id = p.attrLocal("id") ?: continue
                            val href = p.attrLocal("href") ?: continue
                            val mediaType = p.attrLocal("media-type") ?: ""
                            val props = p.attrLocal("properties") ?: ""
                            val path = ZipSupport.resolvePath(opfDir, href)
                            manifest[id] = ManifestItem(id, path, mediaType, props)
                        }
                        "itemref" -> {
                            val idref = p.attrLocal("idref") ?: continue
                            if ((p.attrLocal("linear") ?: "yes") != "no") spineIds.add(idref)
                        }
                    }
                    XmlPullParser.END_TAG -> if (p.name == "metadata") inMetadata = false
                }
            }
            if (creators.isNotEmpty()) author = creators.joinToString(" / ")

            val spineItems = ArrayList<ManifestItem>()
            for (id in spineIds) manifest[id]?.let { spineItems.add(it) }
            if (spineItems.isEmpty()) {
                // 没有 spine 时退化为按 manifest 顺序读取所有 (X)HTML
                spineItems.addAll(manifest.values.filter { it.mediaType.contains("html") || it.path.endsWith(".xhtml") || it.path.endsWith(".html") })
            }
            if (spineItems.isEmpty()) throw DocumentParseException("EPUB 的阅读顺序（spine）为空")

            val blocks = ArrayList<DocBlock>()
            var processed = 0
            var skipped = 0
            for (item in spineItems.take(MAX_DOCS)) {
                processed++
                val entry = zip.getEntry(item.path)
                if (entry == null) { skipped++; continue }
                val bytes = runCatching { ZipSupport.readEntryBytes(zip, entry, 32 * 1024 * 1024) }.getOrNull()
                if (bytes == null) { skipped++; continue }
                if (item.mediaType == "image/svg+xml") { skipped++; continue }
                val html = decodeXhtml(bytes)
                val parsed = HtmlToBlocks.parse(html)
                if (parsed.isEmpty()) { skipped++; continue }
                if (blocks.isNotEmpty()) blocks.add(DocBlock.Divider(pageBreak = true))
                blocks.addAll(parsed)
                if (blocks.size >= MAX_BLOCKS) break
            }
            if (blocks.isEmpty()) throw DocumentParseException("EPUB 中没有可提取的文本内容（可能是纯图片或图文混排漫画）")
            val notices = ArrayList<String>()
            if (spineItems.size > MAX_DOCS) notices.add("电子书共 ${spineItems.size} 个章节，仅解析前 $MAX_DOCS 个")
            if (blocks.size >= MAX_BLOCKS) notices.add("正文过长，已截断到 $MAX_BLOCKS 个段落")
            return StructuredDoc(FileKind.EPUB, title = title, author = author, blocks = blocks, notice = notices.firstOrNull())
        }
    }

    private fun findRootfile(containerXml: String): String? {
        val p = XmlParsers.newParser()
        p.setInput(StringReader(containerXml.removePrefix("\uFEFF")))
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            if (p.eventType == XmlPullParser.START_TAG && p.name == "rootfile") {
                val path = p.attrLocal("full-path")
                if (!path.isNullOrBlank()) return path
            }
        }
        return null
    }

    private fun decodeXhtml(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 3 && (bytes[0].toInt() and 0xFF) == 0xEF && (bytes[1].toInt() and 0xFF) == 0xBB && (bytes[2].toInt() and 0xFF) == 0xBF) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        return String(bytes, StandardCharsets.UTF_8)
    }
}