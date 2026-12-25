package com.univiewer.app.hex

import java.io.File
import java.io.RandomAccessFile
import java.util.Locale

enum class MagicKind {
    ZIP, OLE, PDF, MOBI, TEXT_BOM, IMAGE, AUDIO_VIDEO, EXECUTABLE, ARCHIVE, BINARY, UNKNOWN
}

data class FileSignature(
    val kindHint: MagicKind,
    val name: String,
    val detail: String,
    val headerHex: String
)

/**
 * 通过文件头识别常见格式，用于 HEX 页顶部的“文件指纹”和未知扩展名的类型判断。
 */
object MagicDetector {

    fun detect(file: File, fileName: String = file.name): FileSignature {
        val header = readHeader(file, 512)
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val headerHex = header.take(8).joinToString(" ") { (it.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0') }
            .ifEmpty { "—" }

        fun sig(kind: MagicKind, name: String, detail: String) = FileSignature(kind, name, detail, headerHex)

        if (header.size >= 68 && ascii(header, 60, 8) == "BOOKMOBI") {
            val ver = if (header.size >= 40) be32(header, 0x24) else 0
            return sig(
                MagicKind.MOBI, "Kindle / MOBI 电子书",
                "PalmDB 容器，记录 0 标识 BOOKMOBI（MOBI 版本 $ver）"
            )
        }
        if (header.size >= 68 && ascii(header, 60, 8) == "TEXtREAd") {
            return sig(MagicKind.MOBI, "PalmDOC 文本", "PalmDB 容器，记录 0 标识 TEXtREAd")
        }
        if (startsWith(header, 0x50, 0x4B, 0x03, 0x04) || startsWith(header, 0x50, 0x4B, 0x05, 0x06) ||
            startsWith(header, 0x50, 0x4B, 0x07, 0x08)
        ) {
            val detail = when (ext) {
                "docx", "docm", "xlsx", "xlsm", "pptx", "pptm" -> "OOXML 办公文档（ZIP 容器）"
                "odt", "ods", "odp" -> "OpenDocument 文档（ZIP 容器）"
                "epub" -> "EPUB 电子书（ZIP 容器）"
                "apk" -> "Android 应用安装包"
                "jar" -> "Java 归档"
                else -> "ZIP 归档（也可能是 Office / EPUB / APK 等 ZIP 容器）"
            }
            return sig(MagicKind.ZIP, "ZIP 容器", detail)
        }
        if (startsWith(header, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)) {
            val detail = when (ext) {
                "doc", "dot" -> "Word 97–2003 二进制文档"
                "xls", "xlt" -> "Excel 97–2003 二进制工作簿"
                "ppt", "pot", "pps" -> "PowerPoint 97–2003 二进制演示文稿"
                else -> "OLE 复合文档（旧版 Office / WPS 等）"
            }
            return sig(MagicKind.OLE, "OLE 复合文档", detail)
        }
        if (ascii(header, 0, 5) == "%PDF-") {
            val version = ascii(header, 5, 3)
            return sig(MagicKind.PDF, "PDF 文档", "PDF 版本 $version")
        }
        if (startsWith(header, 0xEF, 0xBB, 0xBF)) return sig(MagicKind.TEXT_BOM, "UTF-8 文本（BOM）", "以 EF BB BF 开头，可能是带 BOM 的源代码或文本")
        if (startsWith(header, 0x00, 0x00, 0xFE, 0xFF)) return sig(MagicKind.TEXT_BOM, "UTF-32 BE 文本", "Unicode UTF-32 大端字节序标记")
        if (startsWith(header, 0xFF, 0xFE, 0x00, 0x00)) return sig(MagicKind.TEXT_BOM, "UTF-32 LE 文本", "Unicode UTF-32 小端字节序标记")
        if (startsWith(header, 0xFF, 0xFE)) return sig(MagicKind.TEXT_BOM, "UTF-16 LE 文本", "Unicode UTF-16 小端字节序标记")
        if (startsWith(header, 0xFE, 0xFF)) return sig(MagicKind.TEXT_BOM, "UTF-16 BE 文本", "Unicode UTF-16 大端字节序标记")

        if (startsWith(header, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return sig(MagicKind.IMAGE, "PNG 图像", "8 字节 PNG 签名")
        if (startsWith(header, 0xFF, 0xD8, 0xFF)) return sig(MagicKind.IMAGE, "JPEG 图像", "JPEG SOI 标记 FF D8 FF")
        if (ascii(header, 0, 6) == "GIF87a" || ascii(header, 0, 6) == "GIF89a") return sig(MagicKind.IMAGE, "GIF 图像", "GIF 文件头")
        if (ascii(header, 0, 4) == "RIFF" && ascii(header, 8, 4) == "WEBP") return sig(MagicKind.IMAGE, "WebP 图像", "RIFF…WEBP 容器")
        if (startsWith(header, 0x42, 0x4D)) return sig(MagicKind.IMAGE, "BMP 图像", "BM 文件头")
        if (startsWith(header, 0x49, 0x49, 0x2A, 0x00) || startsWith(header, 0x4D, 0x4D, 0x00, 0x2A)) return sig(MagicKind.IMAGE, "TIFF 图像", "TIFF 文件头")
        if (ascii(header, 0, 4) == "RIFF" && ascii(header, 8, 4) == "WAVE") return sig(MagicKind.AUDIO_VIDEO, "WAV 音频", "RIFF…WAVE 容器")
        if (header.size >= 12 && ascii(header, 4, 4) == "ftyp") return sig(MagicKind.AUDIO_VIDEO, "MP4 / ISO BMFF 媒体", "ftyp 品牌：${ascii(header, 8, 4)}")
        if (ascii(header, 0, 4) == "OggS") return sig(MagicKind.AUDIO_VIDEO, "Ogg 媒体", "OggS 容器")
        if (startsWith(header, 0x1A, 0x45, 0xDF, 0xA3)) return sig(MagicKind.AUDIO_VIDEO, "Matroska / WebM 媒体", "EBML 文件头")
        if (ascii(header, 0, 3) == "ID3" || startsWith(header, 0xFF, 0xFB) || startsWith(header, 0xFF, 0xF3) || startsWith(header, 0xFF, 0xF2)) {
            return sig(MagicKind.AUDIO_VIDEO, "MP3 音频", "ID3 / MPEG 音频帧同步")
        }

        if (startsWith(header, 0x7F, 0x45, 0x4C, 0x46)) return sig(MagicKind.EXECUTABLE, "ELF 可执行文件", "Linux / Android 原生 ELF")
        if (startsWith(header, 0x4D, 0x5A)) return sig(MagicKind.EXECUTABLE, "Windows PE / DOS 可执行文件", "MZ 文件头")
        if (startsWith(header, 0xFE, 0xED, 0xFA, 0xCE) || startsWith(header, 0xCE, 0xFA, 0xED, 0xFE) ||
            startsWith(header, 0xFE, 0xED, 0xFA, 0xCF) || startsWith(header, 0xCF, 0xFA, 0xED, 0xFE)
        ) return sig(MagicKind.EXECUTABLE, "Mach-O 可执行文件", "macOS / iOS Mach-O")
        if (startsWith(header, 0x64, 0x65, 0x78, 0x0A) && ascii(header, 4, 3) == "035") return sig(MagicKind.EXECUTABLE, "Android DEX 字节码", "dex\\n035")
        if (startsWith(header, 0xCA, 0xFE, 0xBA, 0xBE)) return sig(MagicKind.EXECUTABLE, "Java Class 字节码", "CAFEBABE 魔数")
        if (startsWith(header, 0x00, 0x61, 0x73, 0x6D)) return sig(MagicKind.EXECUTABLE, "WebAssembly 模块", "\\0asm 魔数")

        if (ascii(header, 0, 15) == "SQLite format 3") return sig(MagicKind.BINARY, "SQLite 数据库", "SQLite format 3 文件头")
        if (startsWith(header, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return sig(MagicKind.ARCHIVE, "7-Zip 归档", "7z 文件签名")
        if (startsWith(header, 0x52, 0x61, 0x72, 0x21, 0x1A, 0x07)) return sig(MagicKind.ARCHIVE, "RAR 归档", "Rar! 文件签名")
        if (startsWith(header, 0x1F, 0x8B)) return sig(MagicKind.ARCHIVE, "Gzip 压缩数据", "1F 8B 文件头")
        if (startsWith(header, 0x42, 0x5A, 0x68)) return sig(MagicKind.ARCHIVE, "Bzip2 压缩数据", "BZh 文件头")
        if (startsWith(header, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) return sig(MagicKind.ARCHIVE, "XZ 压缩数据", "FD 37 7A 58 5A 00 文件头")
        if (startsWith(header, 0x04, 0x22, 0x4D, 0x18)) return sig(MagicKind.ARCHIVE, "LZ4 压缩数据", "LZ4 帧魔数")
        if (startsWith(header, 0x28, 0xB5, 0x2F, 0xFD)) return sig(MagicKind.ARCHIVE, "Zstandard 压缩数据", "Zstd 帧魔数")

        return FileSignature(
            MagicKind.UNKNOWN, "未识别到常见文件头",
            "可能是纯文本、源码或自定义格式；可在文本模式手动选择编码，或在 HEX 中查看原始字节",
            headerHex
        )
    }

    private fun readHeader(file: File, max: Int): ByteArray {
        val len = minOf(file.length(), max.toLong()).toInt()
        if (len <= 0) return ByteArray(0)
        val buf = ByteArray(len)
        RandomAccessFile(file, "r").use { raf ->
            var off = 0
            while (off < len) {
                val n = raf.read(buf, off, len - off)
                if (n < 0) break
                off += n
            }
        }
        return buf
    }

    private fun startsWith(data: ByteArray, vararg bytes: Int): Boolean {
        if (data.size < bytes.size) return false
        for (i in bytes.indices) if ((data[i].toInt() and 0xFF) != bytes[i]) return false
        return true
    }

    private fun ascii(data: ByteArray, offset: Int, length: Int): String {
        if (offset + length > data.size) return ""
        val sb = StringBuilder(length)
        for (i in offset until offset + length) {
            val v = data[i].toInt() and 0xFF
            if (v in 32..126) sb.append(v.toChar()) else return ""
        }
        return sb.toString()
    }

    private fun be32(data: ByteArray, offset: Int): Int {
        if (offset + 4 > data.size) return 0
        return ((data[offset].toInt() and 0xFF) shl 24) or ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
    }
}

// ---------------------------------------------------------------------------
// HEX 分页
// ---------------------------------------------------------------------------

data class HexPage(
    val index: Int,
    val pageCount: Int,
    val startOffset: Long,
    val bytes: ByteArray,
    val totalSize: Long
) {
    val endOffset: Long get() = startOffset + bytes.size
}

object HexLoader {
    const val BYTES_PER_PAGE = 16 * 1024
    const val ROW_BYTES = 16

    fun pageCount(size: Long): Int {
        if (size <= 0L) return 1
        return ((size + BYTES_PER_PAGE - 1) / BYTES_PER_PAGE).toInt().coerceAtLeast(1)
    }

    fun load(file: File, pageIndex: Int): HexPage {
        val size = file.length()
        val count = pageCount(size)
        val idx = pageIndex.coerceIn(0, count - 1)
        val start = idx.toLong() * BYTES_PER_PAGE
        val len = (size - start).coerceIn(0L, BYTES_PER_PAGE.toLong()).toInt()
        val bytes = ByteArray(len)
        if (len > 0) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                var off = 0
                while (off < len) {
                    val n = raf.read(bytes, off, len - off)
                    if (n < 0) break
                    off += n
                }
            }
        }
        return HexPage(idx, count, start, bytes, size)
    }
}

data class HexRow(val offset: Long, val hex: List<String>, val ascii: String)

fun buildHexRows(page: HexPage): List<HexRow> {
    val bytes = page.bytes
    if (bytes.isEmpty()) return emptyList()
    val rows = ArrayList<HexRow>((bytes.size + HexLoader.ROW_BYTES - 1) / HexLoader.ROW_BYTES)
    var i = 0
    while (i < bytes.size) {
        val n = minOf(HexLoader.ROW_BYTES, bytes.size - i)
        val hex = ArrayList<String>(n)
        val sb = StringBuilder(n)
        for (j in 0 until n) {
            val v = bytes[i + j].toInt() and 0xFF
            hex.add(v.toString(16).uppercase().padStart(2, '0'))
            sb.append(if (v in 32..126) v.toChar() else '.')
        }
        rows.add(HexRow(page.startOffset + i, hex, sb.toString()))
        i += HexLoader.ROW_BYTES
    }
    return rows
}

fun formatHexOffset(offset: Long): String = "0x" + offset.toString(16).uppercase().padStart(8, '0')

fun formatByteCount(size: Long): String = when {
    size < 1024 -> "$size B"
    size < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", size / 1024.0)
    size < 1024L * 1024 * 1024 -> String.format(Locale.ROOT, "%.2f MB", size / (1024.0 * 1024))
    else -> String.format(Locale.ROOT, "%.2f GB", size / (1024.0 * 1024 * 1024))
}

/** 解析十六进制（0x 前缀）或十进制偏移；非法或越界返回 null。 */
fun parseHexOffsetInput(raw: String, totalSize: Long): Long? {
    var s = raw.trim().replace("_", "").replace(",", "")
    if (s.isEmpty()) return null
    val hex = s.startsWith("0x", ignoreCase = true) || s.endsWith("h", ignoreCase = true)
    if (s.startsWith("0x", ignoreCase = true)) s = s.substring(2)
    else if (s.endsWith("h", ignoreCase = true)) s = s.dropLast(1)
    val value = if (hex) s.toLongOrNull(16) else s.toLongOrNull(10)
    if (value == null || value < 0) return null
    if (totalSize <= 0L) return if (value == 0L) 0L else null
    return if (value <= totalSize - 1) value else null
}