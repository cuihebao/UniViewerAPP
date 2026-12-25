package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.ParagraphStyle
import com.univiewer.app.model.Span
import com.univiewer.app.model.normalizeSpans
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class DocumentParseException(message: String) : Exception(message)

object XmlParsers {
    fun newParser(): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newPullParser()
    }
}

/** KXmlParser / Android Expat 都能正确返回局部名；这里再做一次前缀剥离兜底。 */
fun XmlPullParser.attrLocal(name: String): String? {
    for (i in 0 until attributeCount) {
        val n = getAttributeName(i)
        if (n == name || n.substringAfter(':') == name) return getAttributeValue(i)
    }
    return null
}

fun XmlPullParser.attrLocalAt(index: Int): String? = getAttributeValue(index)

fun XmlPullParser.nsContains(part: String): Boolean = namespace?.contains(part) == true

fun XmlPullParser.isStart(local: String, nsPart: String? = null): Boolean =
    eventType == XmlPullParser.START_TAG && name == local && (nsPart == null || nsContains(nsPart))

/** 跳过当前 START_TAG 对应的整棵子树，返回时位于它的 END_TAG。 */
fun XmlPullParser.skipCurrentElement() {
    if (eventType != XmlPullParser.START_TAG) return
    var depth = 1
    while (depth > 0) {
        when (next()) {
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> return
            else -> {}
        }
    }
}

/** 读取当前文本元素（如 <w:t>）的全部文本；返回时位于对应 END_TAG。调用前必须处于 START_TAG。 */
fun XmlPullParser.readElementText(): String {
    if (eventType != XmlPullParser.START_TAG) return ""
    val sb = StringBuilder()
    var depth = 1
    while (depth > 0) {
        when (next()) {
            XmlPullParser.TEXT, XmlPullParser.CDSECT -> sb.append(text ?: "")
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> return sb.toString()
            else -> {}
        }
    }
    return sb.toString()
}

object ZipSupport {
    const val MAX_ENTRY_BYTES = 64 * 1024 * 1024

    fun readEntryText(zip: ZipFile, name: String, maxBytes: Int = MAX_ENTRY_BYTES): String? {
        val bytes = readEntryBytes(zip, name, maxBytes) ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun readEntryBytes(zip: ZipFile, name: String, maxBytes: Int = MAX_ENTRY_BYTES): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        return readEntryBytes(zip, entry, maxBytes)
    }

    fun readEntryBytes(zip: ZipFile, entry: ZipEntry, maxBytes: Int = MAX_ENTRY_BYTES): ByteArray? {
        if (entry.isDirectory) return null
        zip.getInputStream(entry).use { ins ->
            return readLimited(ins, maxBytes)
        }
    }

    fun readLimited(ins: InputStream, maxBytes: Int = MAX_ENTRY_BYTES): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        while (true) {
            val n = ins.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw DocumentParseException("文档内部数据过大，已停止解析（上限 ${maxBytes / 1024 / 1024} MB）")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** 把相对路径（如 media/image1.png、../media/x.png）解析成 ZIP 内的绝对条目名。 */
    fun resolvePath(baseDir: String, target: String): String {
        val decoded = runCatching { java.net.URLDecoder.decode(target, "UTF-8") }.getOrDefault(target)
        val raw = if (decoded.startsWith("/")) decoded.trimStart('/') else {
            if (baseDir.isBlank() || baseDir == ".") decoded else "$baseDir/$decoded"
        }
        val parts = ArrayList<String>()
        for (part in raw.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/")
    }
}

/**
 * 把 ZIP 内的图片条目（docx/pptx/odp/epub 的 media）提取到应用缓存目录，供 Compose 显示。
 * BitmapFactory 不支持的 SVG / EMF / WMF 会被跳过，避免产生空白图片块。
 */
class MediaSink(private val dir: File, private val maxFiles: Int = 80, private val maxBytes: Int = 24 * 1024 * 1024) {
    private var counter = 0
    private val supported = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")

    init {
        if (!dir.exists()) dir.mkdirs()
    }

    private val cache = HashMap<String, String?>()

    /** 直接落盘一段图片字节（旧版 Office 的图片不在 zip 里，而在 Pictures 流中） */
    fun saveBytes(key: String, bytes: ByteArray, extHint: String): String? {
        if (cache.containsKey(key)) return cache[key]
        val ext = extHint.lowercase(Locale.ROOT)
        if (bytes.isEmpty() || bytes.size > maxBytes || counter >= maxFiles || ext !in supported) {
            cache[key] = null
            return null
        }
        counter++
        val out = File(dir, "img_${counter}_${key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)}.$ext")
        val path = try {
            out.writeBytes(bytes)
            out.absolutePath
        } catch (_: Exception) {
            null
        }
        cache[key] = path
        return path
    }

    fun extract(zip: ZipFile, entryName: String): String? {
        if (cache.containsKey(entryName)) return cache[entryName]
        val result = doExtract(zip, entryName)
        cache[entryName] = result
        return result
    }

    private fun doExtract(zip: ZipFile, entryName: String): String? {
        if (counter >= maxFiles) return null
        val ext = entryName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext !in supported) return null
        val entry = zip.getEntry(entryName) ?: return null
        val bytes = runCatching { ZipSupport.readEntryBytes(zip, entry, maxBytes) }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null
        counter++
        val safeName = "img_${counter}_" + entryName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
        val out = File(dir, safeName)
        return try {
            out.writeBytes(bytes)
            out.absolutePath
        } catch (_: Exception) {
            null
        }
    }
}

object DocBuilder {

    fun trimSpans(spans: List<Span>): List<Span> {
        val list = ArrayList<Span>()
        for (s in spans) if (s.text.isNotEmpty()) list.add(s)
        while (list.isNotEmpty() && list.first().text.isBlank()) list.removeAt(0)
        while (list.isNotEmpty() && list.last().text.isBlank()) list.removeAt(list.lastIndex)
        if (list.isEmpty()) return emptyList()
        list[0] = list[0].copy(text = list[0].text.trimStart())
        list[list.lastIndex] = list[list.lastIndex].copy(text = list[list.lastIndex].text.trimEnd())
        return normalizeSpans(list)
    }

    fun plainSpan(text: String) = Span(text)

    fun heading(level: Int, spans: List<Span>): DocBlock.Heading? {
        val s = trimSpans(spans)
        if (s.isEmpty()) return null
        return DocBlock.Heading(level.coerceIn(1, 6), s)
    }

    fun heading(level: Int, text: String): DocBlock.Heading? = heading(level, listOf(Span(text)))

    fun paragraph(spans: List<Span>, style: ParagraphStyle = ParagraphStyle.NORMAL, level: Int = 0): DocBlock.Paragraph? {
        val s = trimSpans(spans)
        if (s.isEmpty()) return null
        return DocBlock.Paragraph(s, style, level.coerceIn(0, 6))
    }

    fun paragraph(text: String, style: ParagraphStyle = ParagraphStyle.NORMAL, level: Int = 0): DocBlock.Paragraph? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return DocBlock.Paragraph(listOf(Span(t)), style, level.coerceIn(0, 6))
    }

    /** 把纯文本按空行分段；连续的非空行合并为同一段，保留段内换行。 */
    fun textToBlocks(text: String): List<DocBlock> {
        val blocks = ArrayList<DocBlock>()
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val chunks = normalized.split(Regex("\\n\\s*\\n+"))
        for (chunk in chunks) {
            val t = chunk.trim()
            if (t.isNotEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span(t))))
        }
        if (blocks.isEmpty() && normalized.isNotBlank()) {
            blocks.add(DocBlock.Paragraph(listOf(Span(normalized.trim()))))
        }
        return blocks
    }
}

/** HTML / XHTML 转文档块，供 MOBI、AZW3、EPUB、FB2(HTML) 共用。 */
object HtmlToBlocks {

    private val BLOCK_TAGS = setOf(
        "p", "div", "section", "article", "aside", "header", "footer", "main", "nav",
        "blockquote", "pre", "li", "ul", "ol", "dl", "dt", "dd", "figure", "figcaption",
        "table", "tr", "td", "th", "center", "address", "hgroup"
    )
    private val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
    private val SKIP_CONTENT_TAGS = setOf("head", "style", "script", "svg", "noscript", "template", "rt", "rp")

    fun parse(html: String, titleHint: String? = null): List<DocBlock> {
        val blocks = ArrayList<DocBlock>()
        var spans = ArrayList<Span>()
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var headingLevel = 0
        var listLevel = 0
        var inListItem = false
        var inQuote = false
        var inPre = 0
        var skipDepth = 0
        var skipTag = ""
        var i = 0
        val n = html.length

        fun flush() {
            val cleaned = DocBuilder.trimSpans(spans)
            if (cleaned.isNotEmpty()) {
                if (headingLevel > 0) {
                    DocBuilder.heading(headingLevel, cleaned)?.let { blocks.add(it) }
                } else {
                    val style = when {
                        inQuote -> ParagraphStyle.QUOTE
                        inListItem -> ParagraphStyle.LIST_ITEM
                        else -> ParagraphStyle.NORMAL
                    }
                    blocks.add(DocBlock.Paragraph(cleaned, style, if (inListItem) listLevel else 0))
                }
            }
            spans = ArrayList()
        }

        fun appendText(raw: String) {
            if (raw.isEmpty()) return
            val text = if (inPre > 0) raw else raw.replace(Regex("[\\s\\u00A0]+"), " ")
            if (text.isEmpty()) return
            // 普通文本折叠首尾空格：段首空白丢弃，连续空白保留一个
            var t = text
            if (inPre == 0) {
                val currentEndsBlank = spans.isEmpty() || spans.last().text.endsWith(" ")
                if (t.startsWith(" ") && currentEndsBlank) t = t.trimStart()
                if (t.isEmpty()) return
            }
            spans.add(Span(t, bold = bold, italic = italic, underline = underline, strike = strike))
        }

        while (i < n) {
            val c = html[i]
            if (c != '<') {
                val next = html.indexOf('<', i).let { if (it < 0) n else it }
                if (skipDepth == 0) appendText(decodeEntities(html.substring(i, next)))
                i = next
                continue
            }
            if (html.startsWith("<!--", i)) {
                val end = html.indexOf("-->", i + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            if (html.startsWith("<![CDATA[", i)) {
                val end = html.indexOf("]]>", i + 9)
                val raw = if (end < 0) html.substring(i + 9) else html.substring(i + 9, end)
                if (skipDepth == 0) appendText(raw)
                i = if (end < 0) n else end + 3
                continue
            }
            if (html.startsWith("<!", i) || html.startsWith("<?", i)) {
                val end = html.indexOf('>', i)
                i = if (end < 0) n else end + 1
                continue
            }
            // 找到标签结束；属性值中的 > 不结束标签
            var j = i + 1
            var quote = 0.toChar()
            while (j < n) {
                val ch = html[j]
                if (quote != 0.toChar()) {
                    if (ch == quote) quote = 0.toChar()
                } else if (ch == '"' || ch == '\'') quote = ch
                else if (ch == '>') break
                j++
            }
            if (j >= n) break
            var inner = html.substring(i + 1, j).trim()
            i = j + 1
            val closing = inner.startsWith("/")
            if (closing) inner = inner.substring(1).trimStart()
            val selfClosing = inner.endsWith("/")
            if (selfClosing) inner = inner.dropLast(1).trimEnd()
            val tag = inner.takeWhile { it.isLetterOrDigit() || it == ':' || it == '-' || it == '_' }.lowercase()
            val tagLocal = tag.substringAfter(':')
            val attrs = inner.substring(tag.length)

            if (skipDepth > 0) {
                if (!closing && tagLocal == skipTag && !selfClosing) skipDepth++
                if (closing && tagLocal == skipTag) skipDepth--
                continue
            }

            if (!closing && tagLocal in SKIP_CONTENT_TAGS) {
                if (!selfClosing) { skipTag = tagLocal; skipDepth = 1 }
                continue
            }

            if (tagLocal == "br") {
                appendText("\n")
                continue
            }
            if (tagLocal == "hr") {
                flush()
                blocks.add(DocBlock.Divider())
                continue
            }
            if (tagLocal == "img") {
                // 纯文本重排模式不加载 Kindle/EPUB 图片，只保留 alt 文本（如果有）
                val alt = Regex("alt\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.getOrNull(1)
                if (!alt.isNullOrBlank()) appendText(" ［图片：${decodeEntities(alt)}］ ")
                continue
            }

            if (tagLocal in HEADING_TAGS) {
                if (!closing) {
                    flush()
                    headingLevel = tagLocal[1].digitToInt()
                } else if (headingLevel > 0) {
                    flush()
                    headingLevel = 0
                }
                continue
            }
            if (tagLocal == "blockquote") {
                flush()
                inQuote = !closing
                continue
            }
            if (tagLocal == "ul" || tagLocal == "ol") {
                flush()
                if (!closing) listLevel = (listLevel + 1).coerceAtMost(4) else listLevel = (listLevel - 1).coerceAtLeast(0)
                continue
            }
            if (tagLocal == "li") {
                flush()
                inListItem = !closing
                continue
            }
            if (tagLocal == "pre") {
                flush()
                inPre = if (closing) (inPre - 1).coerceAtLeast(0) else inPre + 1
                continue
            }
            if (tagLocal in setOf("b", "strong")) { bold = !closing; continue }
            if (tagLocal in setOf("i", "em", "cite", "var")) { italic = !closing; continue }
            if (tagLocal == "u" || tagLocal == "ins") { underline = !closing; continue }
            if (tagLocal in setOf("s", "strike", "del")) { strike = !closing; continue }
            if (tagLocal == "code" || tagLocal == "tt") { /* 行内代码样式未在高亮模型中使用，按普通文本处理 */ }
            if (tagLocal == "td" || tagLocal == "th") {
                if (!closing) appendText(" ") else { appendText("  "); }
                continue
            }
            if (tagLocal in BLOCK_TAGS) {
                if (!closing) flush() else flush()
                // 嵌套 li 结束不重置列表层级，但取消 list item 标记
                if (closing && tagLocal == "li") inListItem = false
                if (!closing) {
                    if (tagLocal == "p" || tagLocal == "div" || tagLocal == "section") { /* 保持上面的列表/引用状态 */ }
                }
                continue
            }
            if (!closing && (tagLocal == "pagebreak" || tagLocal == "mbp:pagebreak")) {
                flush()
            }
        }
        flush()
        // 去掉首尾 / 连续重复的 Divider
        val cleaned = ArrayList<DocBlock>(blocks.size)
        for (b in blocks) {
            if (b is DocBlock.Divider && (cleaned.isEmpty() || cleaned.last() is DocBlock.Divider)) continue
            cleaned.add(b)
        }
        while (cleaned.isNotEmpty() && cleaned.last() is DocBlock.Divider) cleaned.removeAt(cleaned.lastIndex)
        return cleaned
    }

    fun decodeEntities(text: String): String {
        if ('&' !in text) return text
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '&') {
                val semi = text.indexOf(';', i + 1)
                if (semi in (i + 2) until minOf(text.length, i + 14)) {
                    val ent = text.substring(i + 1, semi)
                    val decoded = when {
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { cpToString(it) }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { cpToString(it) }
                        else -> when (ent.lowercase()) {
                            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
                            "nbsp" -> " "; "mdash" -> "—"; "ndash" -> "–"; "hellip" -> "…"
                            "ldquo" -> "“"; "rdquo" -> "”"; "lsquo" -> "‘"; "rsquo" -> "’"
                            "copy" -> "©"; "reg" -> "®"; "trade" -> "™"; "middot" -> "·"
                            "bull" -> "•"; "laquo" -> "«"; "raquo" -> "»"; "times" -> "×"
                            "divide" -> "÷"; "deg" -> "°"; "plusmn" -> "±"; "ensp" -> " "; "emsp" -> " "; "thinsp" -> " "
                            else -> null
                        }
                    }
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun cpToString(cp: Int): String? = when {
        cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF -> String(Character.toChars(cp))
        else -> null
    }

    /** 取 HTML 中第一个 <title> 的内容（用于无 OPF 标题的 EPUB / FB2）。 */
    fun extractTitle(html: String): String? {
        val m = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html) ?: return null
        return decodeEntities(m.groupValues[1]).replace(Regex("\\s+"), " ").trim().takeIf { it.isNotEmpty() }
    }
}