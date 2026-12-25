package com.univiewer.app.text

import com.univiewer.app.model.TextPage
import java.io.File
import java.io.RandomAccessFile
import java.util.TreeMap

/**
 * 面向大文件的按块读取文本视图：
 * - 页边界优先落在换行之后，因此一页包含完整的多行文本，行号不会重复；
 * - 极长的无换行文本（例如压缩后的 JS）按原始字节数硬切，并保证切口位于字符边界；
 * - 每页最多约 [pageBytes] 原始字节（默认 128 KiB，行尾最多多看 64 KiB）；
 * - 不一次性把整个文件读入内存，切换编码只重建本对象并重新读取当前页。
 */
class PagedTextDocument(
    val file: File,
    val resolved: ResolvedEncoding,
    val pageBytes: Int = DEFAULT_PAGE_BYTES
) {
    private val dataOffset: Long = resolved.bomLength.toLong().coerceIn(0L, file.length())
    private val endOffset: Long = file.length()
    val payloadSize: Long = (endOffset - dataOffset).coerceAtLeast(0L)
    private val boundaries: LongArray = buildBoundaries()
    val pageCount: Int = (boundaries.size - 1).coerceAtLeast(1)

    /** 已计算过的页起始行号（1 基）；只缓存已访问页，跳页时从最近缓存页累加。 */
    private val pageStartLines = TreeMap<Int, Long>().apply { put(0, 1L) }

    private fun buildBoundaries(): LongArray {
        val starts = ArrayList<Long>()
        starts.add(dataOffset)
        if (endOffset <= dataOffset) {
            starts.add(endOffset)
            return starts.toLongArray()
        }
        val unit = unitSize(resolved.encoding)
        val lookAhead = 64L * 1024
        var pos = dataOffset
        while (pos < endOffset) {
            val raw = pos + pageBytes
            if (raw >= endOffset) {
                starts.add(endOffset)
                break
            }
            val searchStart = EncodingCodec.safeBoundary(file, raw, pos, dataOffset, endOffset, resolved)
            val searchEnd = minOf(endOffset, searchStart + lookAhead)
            val afterNewline = findNextLineStart(file, searchStart, searchEnd, resolved.encoding, unit)
            val next = afterNewline ?: searchStart
            val safeNext = if (next <= pos) minOf(endOffset, pos + 1) else minOf(next, endOffset)
            if (safeNext >= endOffset) {
                starts.add(endOffset)
                break
            }
            starts.add(safeNext)
            pos = safeNext
        }
        if (starts.last() != endOffset) starts.add(endOffset)
        return starts.toLongArray()
    }

    private fun unitSize(enc: TextEncoding): Int = when (enc) {
        TextEncoding.UTF16LE, TextEncoding.UTF16BE -> 2
        TextEncoding.UTF32LE, TextEncoding.UTF32BE -> 4
        else -> 1
    }

    /** 在 [from, limit) 中寻找换行码元，返回换行之后的字符起始偏移；找不到返回 null。 */
    private fun findNextLineStart(file: File, from: Long, limit: Long, enc: TextEncoding, unit: Int): Long? {
        val len = (limit - from).coerceAtLeast(0L).toInt()
        if (len < unit) return null
        val buf = ByteArray(len)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(from)
            var off = 0
            while (off < len) {
                val n = raf.read(buf, off, len - off)
                if (n < 0) break
                off += n
            }
        }
        when (enc) {
            TextEncoding.UTF16LE -> {
                var i = 0
                while (i + 1 < len) {
                    if (buf[i].toInt() == 0x0A && buf[i + 1].toInt() == 0) return minOf(endOffset, from + i + 2)
                    i += 2
                }
            }
            TextEncoding.UTF16BE -> {
                var i = 0
                while (i + 1 < len) {
                    if (buf[i].toInt() == 0 && buf[i + 1].toInt() == 0x0A) return minOf(endOffset, from + i + 2)
                    i += 2
                }
            }
            TextEncoding.UTF32LE -> {
                var i = 0
                while (i + 3 < len) {
                    if (buf[i].toInt() == 0x0A && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 0 && buf[i + 3].toInt() == 0) {
                        return minOf(endOffset, from + i + 4)
                    }
                    i += 4
                }
            }
            TextEncoding.UTF32BE -> {
                var i = 0
                while (i + 3 < len) {
                    if (buf[i].toInt() == 0 && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 0 && buf[i + 3].toInt() == 0x0A) {
                        return minOf(endOffset, from + i + 4)
                    }
                    i += 4
                }
            }
            else -> {
                for (i in 0 until len) {
                    if (buf[i].toInt() == 0x0A) return minOf(endOffset, from + i + 1)
                }
            }
        }
        return null
    }

    fun pageStart(index: Int): Long {
        val i = index.coerceIn(0, pageCount - 1)
        return boundaries[i]
    }

    fun pageEnd(index: Int): Long {
        val i = index.coerceIn(0, pageCount - 1)
        return boundaries[i + 1]
    }

    @Synchronized
    fun loadPage(index: Int): TextPage {
        val idx = index.coerceIn(0, pageCount - 1)
        val start = pageStart(idx)
        val end = pageEnd(idx).coerceAtLeast(start)
        val bytes = readRange(file, start, (end - start).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        val text = EncodingCodec.decode(bytes, resolved)
        val lines = splitLines(text)
        val firstLine = lineNumberAt(idx)
        return TextPage(
            index = idx,
            pageCount = pageCount,
            startByte = start,
            endByte = end,
            firstLine = firstLine,
            lines = lines
        )
    }

    /** 返回第 [index] 页第一行对应的全局行号（1 基）。 */
    @Synchronized
    fun lineNumberAt(index: Int): Long {
        val target = index.coerceIn(0, pageCount - 1)
        pageStartLines[target]?.let { return it }
        val floor = pageStartLines.floorEntry(target)!!
        var line = floor.value
        var cursor = floor.key
        while (cursor < target) {
            line += countNewlines(file, pageStart(cursor), pageStart(cursor + 1), resolved.encoding)
            cursor++
            pageStartLines[cursor] = line
        }
        return line
    }

    companion object {
        const val DEFAULT_PAGE_BYTES = 128 * 1024

        fun open(file: File, choice: TextEncoding): PagedTextDocument {
            val resolved = EncodingCodec.resolve(file, choice)
            return PagedTextDocument(file, resolved)
        }

        internal fun splitLines(text: String): List<String> {
            if (text.isEmpty()) return listOf("")
            val raw = text.split('\n')
            val out = ArrayList<String>(raw.size)
            for (i in raw.indices) {
                var line = raw[i]
                if (line.endsWith('\r')) line = line.dropLast(1)
                if (i == raw.lastIndex && line.isEmpty() && text.endsWith('\n')) continue
                out.add(line)
            }
            if (out.isEmpty()) out.add("")
            return out
        }

        private fun readRange(file: File, start: Long, length: Int): ByteArray {
            if (length <= 0 || start >= file.length()) return ByteArray(0)
            val actual = minOf(length.toLong(), file.length() - start).toInt()
            val buf = ByteArray(actual)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                var off = 0
                while (off < actual) {
                    val n = raf.read(buf, off, actual - off)
                    if (n < 0) break
                    off += n
                }
                if (off < actual) return buf.copyOf(off)
            }
            return buf
        }

        private fun countNewlines(file: File, from: Long, to: Long, enc: TextEncoding): Long {
            if (to <= from) return 0L
            var total = 0L
            val buf = ByteArray(1024 * 1024) // 4 的倍数，保证 UTF-16 / UTF-32 对齐
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(from)
                var pos = from
                while (pos < to) {
                    val remaining = (to - pos).coerceAtMost(buf.size.toLong()).toInt()
                    val n = raf.read(buf, 0, remaining)
                    if (n <= 0) break
                    total += EncodingCodec.countNewlines(buf, n, enc)
                    pos += n
                }
            }
            return total
        }
    }
}

data class SearchHit(
    val page: Int,
    val lineInPage: Int,
    val globalLine: Long,
    val column: Int,
    val length: Int,
    val preview: String
)

data class SearchResult(
    val query: String,
    val hits: List<SearchHit>,
    val truncated: Boolean,
    val scannedPages: Int
)

object TextSearcher {
    const val MAX_HITS = 500
    const val MAX_PAGES = 512

    fun search(doc: PagedTextDocument, rawQuery: String): SearchResult {
        val query = rawQuery.trim()
        if (query.isEmpty()) return SearchResult(query, emptyList(), false, 0)
        val hits = ArrayList<SearchHit>()
        var truncated = false
        var scanned = 0
        val pages = minOf(doc.pageCount, MAX_PAGES)
        if (doc.pageCount > MAX_PAGES) truncated = true
        outer@ for (p in 0 until pages) {
            val page = doc.loadPage(p)
            scanned++
            for ((lineIndex, line) in page.lines.withIndex()) {
                var from = 0
                while (true) {
                    val at = line.indexOf(query, from, ignoreCase = true)
                    if (at < 0) break
                    hits.add(
                        SearchHit(
                            page = p,
                            lineInPage = lineIndex,
                            globalLine = page.firstLine + lineIndex,
                            column = at + 1,
                            length = query.length,
                            preview = line.trim().take(100)
                        )
                    )
                    if (hits.size >= MAX_HITS) {
                        truncated = true
                        break@outer
                    }
                    from = at + query.length.coerceAtLeast(1)
                }
            }
        }
        return SearchResult(query, hits, truncated, scanned)
    }
}