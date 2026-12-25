package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * FictionBook 2（.fb2）解析器：按 XML 声明中的编码解码，提取书名、作者、章节标题与段落。
 * 图片（<binary>）不在此版本加载，保留纯文本阅读体验。
 */
object Fb2Parser {
    fun parse(file: File): StructuredDoc {
        val bytes = file.readBytes()
        val charset = detectCharset(bytes)
        val xml = String(bytes, charset).removePrefix("\uFEFF")
        val p = XmlParsers.newParser()
        p.setInput(StringReader(xml))

        var title: String? = null
        var author: String? = null
        var inTitleInfo = false
        var bodyDepthCounter = 0
        var sectionDepth = 0
        val blocks = ArrayList<DocBlock>()

        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "body" -> bodyDepthCounter++
                    "title-info" -> inTitleInfo = true
                    "book-title" -> {
                        val t = p.readElementText().trim()
                        if (title == null && t.isNotEmpty()) title = t
                    }
                    "author" -> {
                        if (inTitleInfo && author == null) {
                            val parts = ArrayList<String>()
                            val authorDepth = p.depth
                            while (true) {
                                when (p.next()) {
                                    XmlPullParser.END_DOCUMENT -> break
                                    XmlPullParser.END_TAG -> if (p.depth == authorDepth) break
                                    XmlPullParser.START_TAG -> if (p.name == "first-name" || p.name == "middle-name" || p.name == "last-name" || p.name == "nickname") {
                                        val s = p.readElementText().trim()
                                        if (s.isNotEmpty()) parts.add(s)
                                    }
                                }
                            }
                            if (parts.isNotEmpty()) author = parts.joinToString(" ")
                        } else {
                            p.skipCurrentElement()
                        }
                    }
                    "annotation" -> p.skipCurrentElement()
                    else -> if (bodyDepthCounter > 0) {
                        when (p.name) {
                            "section" -> sectionDepth++
                            "title" -> {
                                val text = readTitleText(p)
                                if (text.isNotEmpty()) {
                                    val level = (sectionDepth + 1).coerceIn(2, 5)
                                    blocks.add(DocBlock.Heading(level, listOf(Span(text))))
                                }
                            }
                            "subtitle" -> {
                                val t = p.readElementText().trim()
                                if (t.isNotEmpty()) blocks.add(DocBlock.Heading(3, listOf(Span(t))))
                            }
                            "p", "v" -> {
                                val t = p.readElementText().trim()
                                if (t.isNotEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span(t))))
                            }
                            "table", "image" -> p.skipCurrentElement()
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "body" -> bodyDepthCounter = (bodyDepthCounter - 1).coerceAtLeast(0)
                    "title-info" -> inTitleInfo = false
                    "section" -> sectionDepth = (sectionDepth - 1).coerceAtLeast(0)
                }
            }
        }
        if (blocks.isEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span("（FB2 文档没有可显示的文本内容）"))))
        return StructuredDoc(FileKind.FB2, title = title, author = author, blocks = blocks)
    }

    private fun readTitleText(p: XmlPullParser): String {
        val startDepth = p.depth
        val parts = ArrayList<String>()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.END_TAG -> if (p.depth == startDepth) break
                XmlPullParser.START_TAG -> if (p.name == "p") {
                    val t = p.readElementText().trim()
                    if (t.isNotEmpty()) parts.add(t)
                }
            }
        }
        return parts.joinToString(" ")
    }

    private fun detectCharset(bytes: ByteArray): Charset {
        val headLen = minOf(bytes.size, 256)
        val head = String(bytes, 0, headLen, StandardCharsets.ISO_8859_1)
        val enc = Regex("encoding\\s*=\\s*[\"']([A-Za-z0-9_\\-]+)[\"']").find(head)?.groupValues?.getOrNull(1)?.lowercase()
        val name = when (enc) {
            null, "utf-8", "utf8" -> "UTF-8"
            "windows-1251", "cp1251" -> "windows-1251"
            "koi8-r", "koi8r" -> "KOI8-R"
            "windows-1252", "cp1252" -> "windows-1252"
            "iso-8859-1", "latin1" -> "ISO-8859-1"
            "utf-16", "utf-16le", "utf-16be" -> enc.uppercase()
            else -> enc
        }
        return runCatching { Charset.forName(name) }.getOrDefault(StandardCharsets.UTF_8)
    }
}