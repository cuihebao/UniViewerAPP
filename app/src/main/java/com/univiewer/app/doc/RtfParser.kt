package com.univiewer.app.doc

import com.univiewer.app.model.DocBlock
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.Span
import com.univiewer.app.model.StructuredDoc
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * 轻量 RTF 文本提取器：
 * - 跳过字体表、颜色表、样式表、图片、页眉页脚、域指令等不可见目标组；
 * - 支持 \'hh 十六进制字节（按 \ansicpgN 解码，如 936=GBK）、\uN Unicode 字符与代理对、\ucN 回退字符数；
 * - \par/\line → 换行，\tab → 制表符，\cell → 制表符，\row → 换行，\emdash 等符号转普通字符；
 * - 不还原字体、字号、颜色与表格边框，只做干净的分段文本重排。
 */
object RtfParser {

    private val SKIP_DESTINATIONS = setOf(
        "fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "listtable", "listoverridetable",
        "generator", "xmlnstbl", "themedata", "colorschememapping", "latentstyles", "datastore",
        "header", "headerl", "headerr", "headerf", "footer", "footerl", "footerr", "footerf",
        "footnote", "annotation", "fldinst", "filetbl", "revtbl", "rsidtbl", "mmathPr", "pgdsctbl",
        "shppict", "nonshppict", "bkmkstart", "bkmkend", "template", "private", "atnid", "atnauthor",
        "atnref", "atntime", "atnicn", "buptim", "creatim", "printim", "revtim", "doccomm", "company",
        "operator", "title", "subject", "keywords", "author", "comment", "version", "vern", "edmins"
    )

    fun parse(file: File): StructuredDoc {
        val raw = String(file.readBytes(), StandardCharsets.ISO_8859_1)
        var charset = Charset.forName("windows-1252")
        var ucSkip = 1
        var skip = false
        val stack = ArrayDeque<Boolean>()
        val out = StringBuilder()
        val pending = ByteArrayOutputStream()
        var i = 0
        val n = raw.length

        fun flushBytes() {
            if (pending.size() > 0) {
                out.append(String(pending.toByteArray(), charset))
                pending.reset()
            }
        }

        while (i < n) {
            val c = raw[i]
            when {
                c == '{' -> {
                    stack.addLast(skip)
                    if (!skip) flushBytes()
                    i++
                }
                c == '}' -> {
                    if (!skip) flushBytes()
                    skip = if (stack.isNotEmpty()) stack.removeLast() else false
                    i++
                }
                c == '\\' -> {
                    if (i + 1 >= n) { i++; continue }
                    val next = raw[i + 1]
                    when {
                        next == '\'' -> {
                            if (i + 3 < n) {
                                val hex = raw.substring(i + 2, i + 4)
                                val v = hex.toIntOrNull(16) ?: 0
                                if (!skip) pending.write(v)
                                i += 4
                            } else i = n
                        }
                        next == '*' -> {
                            skip = true
                            i += 2
                        }
                        next == '\\' || next == '{' || next == '}' -> {
                            if (!skip) { flushBytes(); out.append(next) }
                            i += 2
                        }
                        next == '~' -> { if (!skip) { flushBytes(); out.append(' ') }; i += 2 }
                        next == '_' -> { if (!skip) { flushBytes(); out.append('-') }; i += 2 }
                        next == '-' -> i += 2
                        next == '\n' || next == '\r' -> i += 2
                        next.isLetter() -> {
                            var k = i + 1
                            val sb = StringBuilder()
                            while (k < n && raw[k].isLetter()) { sb.append(raw[k]); k++ }
                            val word = sb.toString()
                            var sign = 1
                            if (k < n && raw[k] == '-') { sign = -1; k++ }
                            var num = 0
                            var hasNum = false
                            while (k < n && raw[k].isDigit()) { num = num * 10 + (raw[k] - '0'); hasNum = true; k++ }
                            if (k < n && raw[k] == ' ') k++
                            val param = if (hasNum) sign * num else 0
                            i = k
                            when {
                                word in SKIP_DESTINATIONS -> skip = true
                                word == "uc" -> ucSkip = param.coerceIn(0, 10)
                                else -> if (!skip) {
                                    when (word) {
                                        "par", "line", "sect", "page" -> { flushBytes(); out.append('\n') }
                                        "row" -> { flushBytes(); out.append('\n') }
                                        "cell" -> { flushBytes(); out.append('\t') }
                                        "tab" -> { flushBytes(); out.append('\t') }
                                        "emdash" -> { flushBytes(); out.append('—') }
                                        "endash" -> { flushBytes(); out.append('–') }
                                        "bullet" -> { flushBytes(); out.append('•') }
                                        "lquote" -> { flushBytes(); out.append('‘') }
                                        "rquote" -> { flushBytes(); out.append('’') }
                                        "ldblquote" -> { flushBytes(); out.append('“') }
                                        "rdblquote" -> { flushBytes(); out.append('”') }
                                        "u" -> {
                                            flushBytes()
                                            var cp = if (param < 0) param + 65536 else param
                                            if (cp in 0xD800..0xDBFF && i + 6 <= n) {
                                                // 代理对：紧随其后的 \uXXXX 低代理
                                                val save = i
                                                if (raw.getOrNull(i) == '\\' && raw.getOrNull(i + 1) == 'u') {
                                                    var q = i + 2
                                                    var s2 = 1
                                                    if (q < n && raw[q] == '-') { s2 = -1; q++ }
                                                    var low = 0
                                                    while (q < n && raw[q].isDigit()) { low = low * 10 + (raw[q] - '0'); q++ }
                                                    if (q < n && raw[q] == ' ') q++
                                                    val lowCp = if (s2 < 0) -low + 65536 else low
                                                    if (lowCp in 0xDC00..0xDFFF) {
                                                        val combined = 0x10000 + ((cp - 0xD800) shl 10) + (lowCp - 0xDC00)
                                                        out.appendCodePoint(combined)
                                                        i = q
                                                        // 跳过两个 \u 的回退字符
                                                        repeat(ucSkip) { i = skipFallback(raw, i) }
                                                        repeat(ucSkip) { i = skipFallback(raw, i) }
                                                        cp = -1
                                                    } else i = save
                                                }
                                            }
                                            if (cp > 0) {
                                                out.append(cp.toChar())
                                                repeat(ucSkip) { i = skipFallback(raw, i) }
                                            }
                                        }
                                        "ansicpg" -> {
                                            flushBytes()
                                            charset = charsetForCodePage(param)
                                        }
                                        "bin" -> i = (i + param.coerceAtLeast(0)).coerceAtMost(n)
                                    }
                                }
                            }
                        }
                        next == ':' -> i += 2
                        else -> i += 2
                    }
                }
                c == '\r' || c == '\n' -> i++ // RTF 原始换行只是格式，不是内容
                else -> {
                    if (!skip) {
                        flushBytes()
                        out.append(c)
                    }
                    i++
                }
            }
        }
        flushBytes()

        val blocks = ArrayList<DocBlock>()
        val normalized = out.toString().replace("\r\n", "\n").replace('\r', '\n')
        for (para in normalized.split('\n')) {
            val t = para.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
                .replace(Regex("[ \\t]+\\n"), "\n").trim()
            if (t.isNotEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span(t))))
        }
        if (blocks.isEmpty()) blocks.add(DocBlock.Paragraph(listOf(Span("（RTF 文档没有可显示的文本内容）"))))
        return StructuredDoc(FileKind.RTF, blocks = blocks)
    }

    /** 跳过 \uN 后的 ucSkip 个回退字符：支持普通字符、\'hh 与控制符号。 */
    private fun skipFallback(raw: String, start: Int): Int {
        var i = start
        val n = raw.length
        if (i >= n) return i
        val c = raw[i]
        return when {
            c == '\\' && i + 1 < n && raw[i + 1] == '\'' -> (i + 4).coerceAtMost(n)
            c == '\\' && i + 1 < n -> {
                i += 2
                while (i < n && raw[i].isLetter()) i++
                if (i < n && raw[i] == '-') i++
                while (i < n && raw[i].isDigit()) i++
                if (i < n && raw[i] == ' ') i++
                i
            }
            c == '{' || c == '}' -> i // 不吞掉组括号
            c == '\r' || c == '\n' -> i // 换行不算回退字符
            else -> i + 1
        }
    }

    private fun charsetForCodePage(codePage: Int): Charset {
        val name = when (codePage) {
            936 -> "GBK"
            950 -> "Big5"
            932 -> "Shift_JIS"
            949 -> "EUC-KR"
            65001 -> "UTF-8"
            1250 -> "windows-1250"
            1251 -> "windows-1251"
            1253 -> "windows-1253"
            1254 -> "windows-1254"
            1255 -> "windows-1255"
            1256 -> "windows-1256"
            1257 -> "windows-1257"
            1258 -> "windows-1258"
            else -> "windows-1252"
        }
        return runCatching { Charset.forName(name) }.getOrDefault(Charset.forName("windows-1252"))
    }
}