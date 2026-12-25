package com.univiewer.app

import com.univiewer.app.hex.HexLoader
import com.univiewer.app.hex.buildHexRows
import com.univiewer.app.model.SyntaxLanguage
import com.univiewer.app.text.CodeHighlighter
import com.univiewer.app.text.EncodingCodec
import com.univiewer.app.text.HighlightState
import com.univiewer.app.text.TextEncoding
import com.univiewer.app.text.TextSearcher
import com.univiewer.app.text.TokenType
import com.univiewer.app.text.PagedTextDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class CoreTextTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun bytesOf(text: String, charset: Charset, bom: ByteArray = ByteArray(0)): ByteArray =
        bom + text.toByteArray(charset)

    @Test fun detectsUtf8BomAndDecodesWithoutBomChar() {
        val f = tmp.newFile("bom.txt")
        f.writeBytes(bytesOf("你好，UniViewer\n第二行", StandardCharsets.UTF_8, byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())))
        val doc = PagedTextDocument.open(f, TextEncoding.AUTO)
        assertEquals(TextEncoding.UTF8, doc.resolved.encoding)
        assertTrue(doc.resolved.hasBom)
        val page = doc.loadPage(0)
        assertEquals("你好，UniViewer", page.lines[0])
        assertEquals(2, page.lineCount)
    }

    @Test fun detectsGbkChineseText() {
        val text = "这是一个简体中文文本，用于测试编码自动识别。\n第二行：中文内容不能乱码。\n"
        val f = tmp.newFile("gbk.txt")
        f.writeBytes(bytesOf(text, Charset.forName("GBK")))
        val doc = PagedTextDocument.open(f, TextEncoding.AUTO)
        assertEquals(TextEncoding.GB18030, doc.resolved.encoding)
        assertTrue(doc.loadPage(0).lines[0].startsWith("这是一个简体中文文本"))
    }

    @Test fun manualEncodingSwitchRepairsText() {
        val text = "手动切换编码测试：中文不乱码。"
        val f = tmp.newFile("manual.txt")
        f.writeBytes(bytesOf(text, Charset.forName("GBK")))
        val wrong = PagedTextDocument.open(f, TextEncoding.UTF8)
        assertFalse(wrong.loadPage(0).lines[0].contains("手动切换编码测试"))
        val right = PagedTextDocument.open(f, TextEncoding.GB18030)
        assertEquals(text, right.loadPage(0).lines[0])
    }

    @Test fun detectsUtf16LeAndBe() {
        val text = "Hello UTF-16 世界\nline 2"
        val le = tmp.newFile("le.txt").apply { writeBytes(bytesOf(text, StandardCharsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte()))) }
        val be = tmp.newFile("be.txt").apply { writeBytes(bytesOf(text, StandardCharsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte()))) }
        assertEquals(TextEncoding.UTF16LE, PagedTextDocument.open(le, TextEncoding.AUTO).resolved.encoding)
        assertEquals(TextEncoding.UTF16BE, PagedTextDocument.open(be, TextEncoding.AUTO).resolved.encoding)
        assertEquals("Hello UTF-16 世界", PagedTextDocument.open(le, TextEncoding.AUTO).loadPage(0).lines[0])
        assertEquals("Hello UTF-16 世界", PagedTextDocument.open(be, TextEncoding.AUTO).loadPage(0).lines[0])
    }

    @Test fun utf16WithoutBomDetectedByZeroPattern() {
        val text = "Plain ASCII text in UTF-16 without BOM, enough length to detect the zero byte pattern."
        val f = tmp.newFile("nobom.txt").apply { writeBytes(text.toByteArray(StandardCharsets.UTF_16LE)) }
        assertEquals(TextEncoding.UTF16LE, PagedTextDocument.open(f, TextEncoding.AUTO).resolved.encoding)
    }

    @Test fun utf32LeAndBeDecode() {
        val text = "UTF-32 码点测试 😀"
        val le = tmp.newFile("u32le.txt").apply { writeBytes(bytesOf(text, Charset.forName("UTF-32LE"), byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0))) }
        val be = tmp.newFile("u32be.txt").apply { writeBytes(bytesOf(text, Charset.forName("UTF-32BE"), byteArrayOf(0, 0, 0xFE.toByte(), 0xFF.toByte()))) }
        val dle = PagedTextDocument.open(le, TextEncoding.AUTO)
        val dbe = PagedTextDocument.open(be, TextEncoding.AUTO)
        assertEquals(TextEncoding.UTF32LE, dle.resolved.encoding)
        assertEquals(TextEncoding.UTF32BE, dbe.resolved.encoding)
        assertEquals(text, dle.loadPage(0).lines[0])
        assertEquals(text, dbe.loadPage(0).lines[0])
    }

    @Test fun hugeUtf8FilePaginatesAndKeepsLineNumbers() {
        val f = tmp.newFile("big.c")
        val sb = StringBuilder()
        repeat(12000) { sb.append("int value_").append(it).append(" = ").append(it).append("; // 中文注释填充字节\n") }
        f.writeBytes(sb.toString().toByteArray(StandardCharsets.UTF_8))
        val doc = PagedTextDocument(f, TextEncoding.UTF8.let { EncodingCodec.resolve(f, it) }, pageBytes = 16 * 1024)
        assertTrue(doc.pageCount > 10)
        val p0 = doc.loadPage(0)
        assertEquals(1L, p0.firstLine)
        val p1 = doc.loadPage(1)
        assertTrue(p1.startByte == p0.endByte)
        assertEquals(p0.lineCount.toLong() + 1, p1.firstLine)
        val last = doc.loadPage(doc.pageCount - 1)
        assertEquals(12000L, last.firstLine + last.lineCount - 1)
        // 保证每页首尾都不是替换字符
        assertFalse(p1.lines.first().contains('\uFFFD'))
    }

    @Test fun gbkPaginationDoesNotSplitMultibyteChar() {
        val f = tmp.newFile("gbk_big.txt")
        val line = "中文行内容测试，用来跨过字节边界并验证分页不截断汉字。\n"
        val sb = StringBuilder()
        repeat(6000) { sb.append(it).append(line) }
        f.writeBytes(sb.toString().toByteArray(Charset.forName("GBK")))
        val doc = PagedTextDocument(f, EncodingCodec.resolve(f, TextEncoding.GB18030), pageBytes = 8 * 1024)
        assertTrue(doc.pageCount > 3)
        var total = 0
        for (p in 0 until doc.pageCount) {
            val page = doc.loadPage(p)
            total += page.lineCount
            assertFalse("page $p has replacement char at start", page.lines.first().contains('\uFFFD'))
            assertFalse("page $p has replacement char at end", page.lines.last().contains('\uFFFD'))
        }
        // 末尾换行不产生额外空行
        assertEquals(6000, total)
    }

    @Test fun globalSearchFindsAcrossPages() {
        val f = tmp.newFile("search.txt")
        val sb = StringBuilder()
        repeat(3000) { sb.append("line ").append(it).append(if (it == 2750 || it == 50) " needle here\n" else " ordinary\n") }
        f.writeBytes(sb.toString().toByteArray(StandardCharsets.UTF_8))
        val doc = PagedTextDocument(f, EncodingCodec.resolve(f, TextEncoding.UTF8), pageBytes = 4096)
        val res = TextSearcher.search(doc, "NEEDLE")
        assertEquals(2, res.hits.size)
        assertEquals(51L, res.hits[0].globalLine)
        assertEquals(2751L, res.hits[1].globalLine)
        assertFalse(res.truncated)
    }

    @Test fun syntaxHighlighterClassifiesCAndKeepsBlockCommentState() {
        val lines = listOf(
            "#include <stdio.h>",
            "/* multi",
            "   line comment */ int main(void) {",
            "  const char *msg = \"hello\"; // 注释",
            "  return 0;",
            "}"
        )
        val res = CodeHighlighter.highlightPage(SyntaxLanguage.C, lines)
        assertEquals(TokenType.PREPROCESSOR, res[0].first().type)
        assertTrue(res[1].all { it.type == TokenType.COMMENT })
        assertTrue(res[2].any { it.type == TokenType.COMMENT })
        assertTrue(res[2].any { it.type == TokenType.TYPE && lines[2].substring(it.start, it.end) == "int" })
        assertTrue(res[2].any { it.type == TokenType.FUNCTION && lines[2].substring(it.start, it.end) == "main" })
        assertTrue(res[3].any { it.type == TokenType.KEYWORD && lines[3].substring(it.start, it.end) == "const" })
        assertTrue(res[3].any { it.type == TokenType.STRING })
        assertTrue(res[3].any { it.type == TokenType.COMMENT })
    }

    @Test fun pythonTripleQuoteAndHtmlComment() {
        val py = CodeHighlighter.highlightPage(SyntaxLanguage.PYTHON, listOf("s = \"\"\"abc", "def not_keyword", "end\"\"\"", "def real(): pass"))
        assertTrue(py[1].all { it.type == TokenType.STRING })
        assertTrue(py[3].any { it.type == TokenType.KEYWORD })
        val html = CodeHighlighter.highlightPage(SyntaxLanguage.HTML, listOf("<!-- start", "still comment", "end --><div class=\"x\">ok</div>"))
        assertTrue(html[1].all { it.type == TokenType.COMMENT })
        assertTrue(html[2].any { it.type == TokenType.TAG })
        assertTrue(html[2].any { it.type == TokenType.ATTRIBUTE })
    }

    @Test fun hexPagesAndRows() {
        val f = tmp.newFile("bin.dat")
        val data = ByteArray(HexLoader.BYTES_PER_PAGE + 20) { (it % 256).toByte() }
        f.writeBytes(data)
        val p0 = HexLoader.load(f, 0)
        val p1 = HexLoader.load(f, 1)
        assertEquals(2, p0.pageCount)
        assertEquals(HexLoader.BYTES_PER_PAGE, p0.bytes.size)
        assertEquals(20, p1.bytes.size)
        assertEquals(HexLoader.BYTES_PER_PAGE.toLong(), p1.startOffset)
        val rows = buildHexRows(p1)
        assertEquals(2, rows.size)
        assertEquals("00", rows[0].hex[0])
        assertEquals(HexLoader.BYTES_PER_PAGE + 16L, rows[1].offset)
        assertEquals(4, rows[1].hex.size)
    }

    @Test fun emptyFileIsSingleEmptyPage() {
        val f = tmp.newFile("empty.txt")
        val doc = PagedTextDocument.open(f, TextEncoding.AUTO)
        assertEquals(1, doc.pageCount)
        assertEquals(listOf(""), doc.loadPage(0).lines)
        val hex = HexLoader.load(f, 0)
        assertEquals(0, hex.bytes.size)
        assertTrue(buildHexRows(hex).isEmpty())
    }
}