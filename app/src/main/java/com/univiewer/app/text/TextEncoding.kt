package com.univiewer.app.text

import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 文本编码选项。AUTO 只作为“用户选择”，解析时始终落到一个具体编码。
 */
enum class TextEncoding(val key: String, val label: String, val hint: String) {
    AUTO("auto", "自动检测", "根据 BOM 与字节特征推断"),
    UTF8("utf8", "UTF-8", "Unicode · 通用"),
    UTF16LE("utf16le", "UTF-16 LE", "Unicode · 小端"),
    UTF16BE("utf16be", "UTF-16 BE", "Unicode · 大端"),
    UTF32LE("utf32le", "UTF-32 LE", "Unicode · 4 字节小端"),
    UTF32BE("utf32be", "UTF-32 BE", "Unicode · 4 字节大端"),
    GB18030("gb18030", "GB18030", "简体中文 · 兼容 GBK / GB2312"),
    BIG5("big5", "Big5", "繁体中文"),
    SHIFT_JIS("shift_jis", "Shift_JIS", "日文"),
    EUC_JP("euc_jp", "EUC-JP", "日文"),
    EUC_KR("euc_kr", "EUC-KR", "韩文"),
    WINDOWS_1252("cp1252", "Windows-1252", "西欧语言"),
    ISO_8859_1("latin1", "ISO-8859-1", "Latin-1 单字节"),
    WINDOWS_1251("cp1251", "Windows-1251", "西里尔字母（俄语等）");

    val isUtf32: Boolean get() = this == UTF32LE || this == UTF32BE
    val charsetName: String? get() = when (this) {
        UTF8 -> "UTF-8"
        UTF16LE -> "UTF-16LE"
        UTF16BE -> "UTF-16BE"
        GB18030 -> "GB18030"
        BIG5 -> "Big5"
        SHIFT_JIS -> "Shift_JIS"
        EUC_JP -> "EUC-JP"
        EUC_KR -> "EUC-KR"
        WINDOWS_1252 -> "windows-1252"
        ISO_8859_1 -> "ISO-8859-1"
        WINDOWS_1251 -> "windows-1251"
        AUTO, UTF32LE, UTF32BE -> null
    }
}

data class ResolvedEncoding(
    val encoding: TextEncoding,
    val bomLength: Int,
    val hasBom: Boolean,
    val source: String
) {
    val label: String get() = encoding.label
}

/**
 * 编码检测与字节级解码工具。全部为纯 JVM 代码，可在本地单元测试中直接运行。
 */
object EncodingCodec {
    const val SAMPLE_BYTES = 256 * 1024

    fun resolve(file: File, choice: TextEncoding): ResolvedEncoding {
        if (choice != TextEncoding.AUTO) {
            val bom = bomForChoice(readPrefix(file, 4), choice)
            return ResolvedEncoding(choice, bom, bom > 0, "手动选择")
        }
        return detect(readPrefix(file, SAMPLE_BYTES))
    }

    fun detect(sample: ByteArray): ResolvedEncoding {
        if (sample.isEmpty()) {
            return ResolvedEncoding(TextEncoding.UTF8, 0, false, "空文件，默认 UTF-8")
        }
        detectBom(sample)?.let { return it }

        if (sample.size >= 16) {
            detectUtf32WithoutBom(sample)?.let { return it }
            detectUtf16WithoutBom(sample)?.let { return it }
        }

        // 1) 严格 UTF-8：非法字节会立即报错，因此可信度最高
        val utf8 = decodeReport(sample, StandardCharsets.UTF_8)
        if (utf8.errors == 0) {
            val ascii = sample.all { it >= 0 }
            return ResolvedEncoding(
                TextEncoding.UTF8, 0, false,
                if (ascii) "纯 ASCII 文本（UTF-8 兼容）" else "合法的 UTF-8 多字节序列"
            )
        }

        // 2) 多字节东亚编码打分：常见字命中 + 片假名/谚文 + 错误惩罚
        data class Candidate(val enc: TextEncoding, val score: Double)
        val candidates = listOf(
            TextEncoding.GB18030, TextEncoding.BIG5, TextEncoding.SHIFT_JIS,
            TextEncoding.EUC_JP, TextEncoding.EUC_KR, TextEncoding.WINDOWS_1252
        )
        var best = Candidate(TextEncoding.WINDOWS_1252, -1e9)
        for (enc in candidates) {
            val charset = charsetOf(enc) ?: continue
            val res = decodeReport(sample, charset)
            var score = -4.0 * res.errors
            val text = res.text
            var controls = 0
            var cjk = 0
            var simplifiedHits = 0
            var traditionalHits = 0
            var kana = 0
            var hangul = 0
            for (ch in text) {
                val c = ch.code
                if (c < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') controls++
                if (c == 0xFFFD) controls += 2
                if (ch in '\u4E00'..'\u9FFF') {
                    cjk++
                    if (ch in SIMPLIFIED_COMMON) simplifiedHits++
                    if (ch in TRADITIONAL_COMMON) traditionalHits++
                } else if (ch in '\u3040'..'\u30FF') {
                    kana++
                } else if (ch in '\uAC00'..'\uD7A3') {
                    hangul++
                }
            }
            score -= controls * 1.5
            if (enc == TextEncoding.WINDOWS_1252) {
                // 西欧单字节文本：没有 CJK 奖励，只给一个稳定的可打印基线
                score += 0.30
            } else {
                score += 0.15 + simplifiedHits * 2.0 + traditionalHits * 2.0 +
                    cjk * 0.035 + kana * 1.2 + hangul * 1.0
                if (res.errors == 0) score += 0.05
            }
            if (score > best.score) best = Candidate(enc, score)
        }

        val source = when (best.enc) {
            TextEncoding.GB18030 -> "简体中文常见字与双字节结构匹配（GB18030）"
            TextEncoding.BIG5 -> "繁体中文常见字匹配（Big5）"
            TextEncoding.SHIFT_JIS -> "日文假名与字节结构匹配（Shift_JIS）"
            TextEncoding.EUC_JP -> "日文假名与字节结构匹配（EUC-JP）"
            TextEncoding.EUC_KR -> "韩文谚文与字节结构匹配（EUC-KR）"
            else -> "未发现多字节编码特征，按 Windows-1252 读取"
        }
        return ResolvedEncoding(best.enc, 0, false, source)
    }

    private fun detectBom(sample: ByteArray): ResolvedEncoding? {
        fun at(i: Int) = if (i < sample.size) sample[i].toInt() and 0xFF else -1
        if (at(0) == 0x00 && at(1) == 0x00 && at(2) == 0xFE && at(3) == 0xFF)
            return ResolvedEncoding(TextEncoding.UTF32BE, 4, true, "文件头 BOM：UTF-32 BE")
        if (at(0) == 0xFF && at(1) == 0xFE && at(2) == 0x00 && at(3) == 0x00)
            return ResolvedEncoding(TextEncoding.UTF32LE, 4, true, "文件头 BOM：UTF-32 LE")
        if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF)
            return ResolvedEncoding(TextEncoding.UTF8, 3, true, "文件头 BOM：UTF-8")
        if (at(0) == 0xFF && at(1) == 0xFE)
            return ResolvedEncoding(TextEncoding.UTF16LE, 2, true, "文件头 BOM：UTF-16 LE")
        if (at(0) == 0xFE && at(1) == 0xFF)
            return ResolvedEncoding(TextEncoding.UTF16BE, 2, true, "文件头 BOM：UTF-16 BE")
        return null
    }

    private fun bomForChoice(prefix: ByteArray, choice: TextEncoding): Int {
        fun at(i: Int) = if (i < prefix.size) prefix[i].toInt() and 0xFF else -1
        return when (choice) {
            TextEncoding.UTF8 ->
                if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) 3 else 0
            TextEncoding.UTF16LE -> if (at(0) == 0xFF && at(1) == 0xFE) 2 else 0
            TextEncoding.UTF16BE -> if (at(0) == 0xFE && at(1) == 0xFF) 2 else 0
            TextEncoding.UTF32LE ->
                if (at(0) == 0xFF && at(1) == 0xFE && at(2) == 0x00 && at(3) == 0x00) 4 else 0
            TextEncoding.UTF32BE ->
                if (at(0) == 0x00 && at(1) == 0x00 && at(2) == 0xFE && at(3) == 0xFF) 4 else 0
            else -> 0
        }
    }

    private fun detectUtf32WithoutBom(sample: ByteArray): ResolvedEncoding? {
        val n = minOf(sample.size, 4096)
        val units = n - (n % 4)
        if (units < 16) return null
        var z1 = 0; var z2 = 0; var z3 = 0; var z0 = 0
        for (i in 0 until units step 4) {
            if (sample[i + 1].toInt() == 0) z1++
            if (sample[i + 2].toInt() == 0) z2++
            if (sample[i + 3].toInt() == 0) z3++
            if (sample[i].toInt() == 0) z0++
        }
        val count = units / 4
        if (z1 > count * 0.7 && z2 > count * 0.7 && z3 > count * 0.7 && z0 < count * 0.6) {
            return ResolvedEncoding(TextEncoding.UTF32LE, 0, false, "零字节分布符合 UTF-32 LE（无 BOM）")
        }
        if (z1 > count * 0.7 && z2 > count * 0.7 && z0 > count * 0.7 && z3 < count * 0.6) {
            return ResolvedEncoding(TextEncoding.UTF32BE, 0, false, "零字节分布符合 UTF-32 BE（无 BOM）")
        }
        return null
    }

    private fun detectUtf16WithoutBom(sample: ByteArray): ResolvedEncoding? {
        if (sample.size >= 2 && sample[0].toInt() == 0x00 && sample[1].toInt() != 0x00) {
            // 例如 UTF-16 BE 的 "<html>" 以 00 3C 开头，很可能被上面的 BOM 分支漏掉
        }
        val n = minOf(sample.size, 4096)
        val pairs = n / 2
        if (pairs < 8) return null
        var evenZero = 0
        var oddZero = 0
        for (i in 0 until pairs * 2 step 2) {
            if (sample[i].toInt() == 0) evenZero++
            if (sample[i + 1].toInt() == 0) oddZero++
        }
        val evenRatio = evenZero.toDouble() / pairs
        val oddRatio = oddZero.toDouble() / pairs
        if (oddRatio > 0.45 && evenRatio < 0.08) {
            return ResolvedEncoding(TextEncoding.UTF16LE, 0, false, "零字节分布符合 UTF-16 LE（无 BOM）")
        }
        if (evenRatio > 0.45 && oddRatio < 0.08) {
            return ResolvedEncoding(TextEncoding.UTF16BE, 0, false, "零字节分布符合 UTF-16 BE（无 BOM）")
        }
        return null
    }

    fun charsetOf(enc: TextEncoding): Charset? {
        val name = enc.charsetName ?: return null
        return runCatching { Charset.forName(name) }.getOrNull()
    }

    fun decode(bytes: ByteArray, resolved: ResolvedEncoding): String {
        if (bytes.isEmpty()) return ""
        return when (resolved.encoding) {
            TextEncoding.UTF32LE -> decodeUtf32(bytes, littleEndian = true)
            TextEncoding.UTF32BE -> decodeUtf32(bytes, littleEndian = false)
            else -> {
                val cs = charsetOf(resolved.encoding) ?: StandardCharsets.ISO_8859_1
                String(bytes, cs)
            }
        }
    }

    private fun decodeUtf32(bytes: ByteArray, littleEndian: Boolean): String {
        val n = bytes.size - (bytes.size % 4)
        val sb = StringBuilder(n / 2 + 4)
        var i = 0
        while (i < n) {
            val cp = if (littleEndian) {
                (bytes[i].toInt() and 0xFF) or
                    ((bytes[i + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[i + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 3].toInt() and 0xFF) shl 24)
            } else {
                ((bytes[i].toInt() and 0xFF) shl 24) or
                    ((bytes[i + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[i + 2].toInt() and 0xFF) shl 8) or
                    (bytes[i + 3].toInt() and 0xFF)
            }
            if (cp in 0..0x10FFFF && cp !in 0xD800..0xDFFF) {
                if (cp > 0xFFFF) sb.appendCodePoint(cp) else sb.append(cp.toChar())
            } else {
                sb.append('\uFFFD')
            }
            i += 4
        }
        return sb.toString()
    }

    internal data class DecodeReport(val text: String, val errors: Int)

    /** 严格解码样本；末尾不完整的多字节序列按 underflow 处理，不计为错误。 */
    internal fun decodeReport(bytes: ByteArray, charset: Charset): DecodeReport {
        if (bytes.isEmpty()) return DecodeReport("", 0)
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes)
        val out = CharBuffer.allocate(bytes.size * 2 + 32)
        val sb = StringBuilder(bytes.size)
        var errors = 0
        var guard = 0
        while (guard++ < 2_000_000) {
            val r = decoder.decode(input, out, false)
            out.flip()
            sb.append(out)
            out.clear()
            when {
                r.isUnderflow -> break
                r.isOverflow -> continue
                r.isError -> {
                    errors++
                    val skip = r.length().coerceAtLeast(1)
                    input.position(minOf(input.limit(), input.position() + skip))
                    if (input.position() >= input.limit()) break
                }
                else -> break
            }
        }
        return DecodeReport(sb.toString(), errors)
    }

    private fun readPrefix(file: File, max: Int): ByteArray {
        val len = minOf(file.length(), max.toLong()).coerceAtLeast(0L).toInt()
        val buf = ByteArray(len)
        if (len == 0) return buf
        FileInputStream(file).use { ins ->
            var off = 0
            while (off < len) {
                val n = ins.read(buf, off, len - off)
                if (n < 0) break
                off += n
            }
            if (off < len) return buf.copyOf(off)
        }
        return buf
    }

    /**
     * 判断 raw 位置是否落在多字节字符中间；若是，则向后移动到下一个字符边界。
     * [knownSafeFrom] 必须是 raw 之前、已确认位于字符边界上的位置（用于双字节编码从已知边界顺序推进，
     * 避免用末尾几字节反推时出现 DBCS 同步歧义）。
     */
    fun safeBoundary(
        file: File,
        raw: Long,
        knownSafeFrom: Long,
        dataOffset: Long,
        end: Long,
        resolved: ResolvedEncoding
    ): Long {
        if (raw <= dataOffset || raw >= end) return raw.coerceIn(dataOffset, end)
        when (resolved.encoding) {
            TextEncoding.UTF16LE, TextEncoding.UTF16BE -> {
                var p = raw
                val mis = (p - dataOffset) % 2
                if (mis != 0L) p += 2 - mis
                return p.coerceAtMost(end)
            }
            TextEncoding.UTF32LE, TextEncoding.UTF32BE -> {
                var p = raw
                val mis = (p - dataOffset) % 4
                if (mis != 0L) p += 4 - mis
                return p.coerceAtMost(end)
            }
            TextEncoding.UTF8 -> {
                var p = raw
                while (p < end && (readByte(file, p) and 0xC0) == 0x80) p++
                return p
            }
            TextEncoding.GB18030 -> return dbcsBoundary(file, knownSafeFrom.coerceAtMost(raw), raw, end, DbcsKind.GB18030)
            TextEncoding.BIG5 -> return dbcsBoundary(file, knownSafeFrom.coerceAtMost(raw), raw, end, DbcsKind.BIG5)
            TextEncoding.SHIFT_JIS -> return dbcsBoundary(file, knownSafeFrom.coerceAtMost(raw), raw, end, DbcsKind.SHIFT_JIS)
            TextEncoding.EUC_JP -> return dbcsBoundary(file, knownSafeFrom.coerceAtMost(raw), raw, end, DbcsKind.EUC_JP)
            TextEncoding.EUC_KR -> return dbcsBoundary(file, knownSafeFrom.coerceAtMost(raw), raw, end, DbcsKind.EUC_KR)
            else -> return raw
        }
    }

    private enum class DbcsKind { GB18030, BIG5, SHIFT_JIS, EUC_JP, EUC_KR }

    /** 从已知字符边界顺序推进，返回第一个 >= raw 的字符边界。 */
    private fun dbcsBoundary(file: File, from: Long, raw: Long, end: Long, kind: DbcsKind): Long {
        val extra = 4
        val readEnd = minOf(end, raw + extra)
        val len = (readEnd - from).coerceAtLeast(0L).toInt()
        if (len <= 0) return raw.coerceAtMost(end)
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
        var i = 0
        while (i < len) {
            val abs = from + i
            if (abs >= raw) return abs.coerceAtMost(end)
            val step = dbcsCharLength(buf, i, len, kind)
            if (abs + step > raw) return (abs + step).coerceAtMost(end)
            i += step
        }
        return (from + len).coerceAtMost(end)
    }

    private fun dbcsCharLength(buf: ByteArray, i: Int, len: Int, kind: DbcsKind): Int {
        fun u(k: Int): Int = if (k < len) buf[k].toInt() and 0xFF else -1
        val b0 = u(i)
        return when (kind) {
            DbcsKind.GB18030 -> when {
                b0 < 0x80 -> 1
                b0 in 0x81..0xFE -> {
                    if (i + 3 < len && u(i + 1) in 0x30..0x39 && u(i + 2) in 0x30..0x39 && u(i + 3) in 0x30..0x39) 4
                    else if (i + 1 < len) 2 else 1
                }
                else -> 1
            }
            DbcsKind.BIG5 -> if (b0 in 0x81..0xFE && i + 1 < len) 2 else 1
            DbcsKind.SHIFT_JIS -> when {
                b0 in 0x81..0x9F || b0 in 0xE0..0xFC -> if (i + 1 < len) 2 else 1
                else -> 1
            }
            DbcsKind.EUC_JP -> when {
                b0 == 0x8F -> if (i + 2 < len) 3 else len - i
                b0 == 0x8E -> if (i + 1 < len) 2 else 1
                b0 in 0xA1..0xFE -> if (i + 1 < len) 2 else 1
                else -> 1
            }
            DbcsKind.EUC_KR -> if (b0 in 0x81..0xFE && i + 1 < len) 2 else 1
        }
    }

    private fun readByte(file: File, pos: Long): Int {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(pos)
            return raf.read()
        }
    }

    /** 统计字节块中换行符（0x0A 码元）数量；块起点必须与字符编码对齐。 */
    fun countNewlines(bytes: ByteArray, len: Int, enc: TextEncoding): Int {
        var count = 0
        when (enc) {
            TextEncoding.UTF16LE -> {
                var i = 0
                while (i + 1 < len) {
                    if (bytes[i].toInt() == 0x0A && bytes[i + 1].toInt() == 0) count++
                    i += 2
                }
            }
            TextEncoding.UTF16BE -> {
                var i = 0
                while (i + 1 < len) {
                    if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0x0A) count++
                    i += 2
                }
            }
            TextEncoding.UTF32LE -> {
                var i = 0
                while (i + 3 < len) {
                    if (bytes[i + 1].toInt() == 0 && bytes[i + 2].toInt() == 0 &&
                        bytes[i + 3].toInt() == 0 && bytes[i].toInt() == 0x0A
                    ) count++
                    i += 4
                }
            }
            TextEncoding.UTF32BE -> {
                var i = 0
                while (i + 3 < len) {
                    if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0 &&
                        bytes[i + 2].toInt() == 0 && bytes[i + 3].toInt() == 0x0A
                    ) count++
                    i += 4
                }
            }
            else -> {
                for (i in 0 until len) if (bytes[i].toInt() == 0x0A) count++
            }
        }
        return count
    }

    private val SIMPLIFIED_COMMON = (
        "的一是在不了有和人这中大为上个国我以要他时来用们生到作地于出就分对成会可主发年动同工也能下过子说产种面而方后多定行学法所民得经十三之进着等部度家电力里如水化高自二理起小物现实加量都两体制机当使点从业本去把性好应开它合还因由其些然前外天政四日那社义事平形相全表间样与关各重新线内数正心反你明看原又么利比或但质气第向道命此变条只没结解问意建月公无系军很情者最立代想已通并提直题党程展五果料象员革位入常文总次品式活设及管特件长求老头基资边流路级少图山统接知较将组见计别她手角期根论运农指几九区强放决西被干做必战先回则任取据处队南给色光门即保治北造百规热领七海口东导器压志世金增争济阶油思术极交受联什认六共权收证改清己美再采转更单风切打白教速花带安场身车例真务具万每目至达走积示议声报斗完类八离华名确才科张信马节话米整空元况今集温传土许步群广石记需段研界拉林律叫且究观越织装影算低持音众书布复容儿须际商非验连断深难近矿千周委素技备半办青省列习响约支般史感劳便团往酸历市克何除消构府称太准精值号率族维划选标写存候毛亲快效斯院查江型眼王按格养易置派层片始却专状育厂京识适属圆包火住调满县局照参红细引听该铁价严龙飞"
        ).toSet()

    private val TRADITIONAL_COMMON = (
        "的一是在不了有和人這中大為上個國我以要他時來用們生到作地於出就分對成會可主發年動同工也能下過子說產種面而方後多定行學法所民得經十三之進著等部度家電力裡如水化高自二理起小物現實加量都兩體製機當使點從業本去把性好應開它合還因由其些然前外天政四日那社義事平形相全表間樣與關各重新線內數正心反你明看原又麼利比或但質氣第向道命此變條只沒結解問意建月公無係軍很情者最立代想已通並提直題黨程展五果料象員革位入常文總次品式活設及管特件長求老頭基資邊流路級少圖山統接知較將組見計別她手角期根論運農指幾九區強放決西被幹做必戰先回則任取據處隊南給色光門即保治北造百規熱領七海口東導器壓志世金增爭濟階油思術極交受聯什認六共權收證改清己美再采轉更單風切打白教速花帶安場身車例真務具萬每目至達走積示議聲報鬥完類八離華名確才科張信馬節話米整空元況今集溫傳土許步群廣石記需段研界拉林律叫且究觀越織裝影算低持音眾書布復容兒須際商非驗連斷深難近礦千周委素技備半辦青省列習響約支般史感勞便團往酸歷市克何除消構府稱太準精值號率族維劃選標寫存候毛親快效斯院查江型眼王按格養易置派層片始卻專狀育廠京識適屬圓包火住調滿縣局照參紅細引聽該鐵價嚴龍飛"
        ).toSet()
}