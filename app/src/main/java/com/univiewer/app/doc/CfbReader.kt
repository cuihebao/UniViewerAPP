package com.univiewer.app.doc

import java.nio.charset.StandardCharsets

/**
 * 最小 OLE2 / Compound File Binary（CFB）只读解析器：
 * 读取 FAT / DIFAT / MiniFAT / 目录项，并按流名称读取数据。
 * 旧版 Office（.doc / .xls / .ppt）与部分旧文件都基于此容器。
 */
class CfbReader(private val data: ByteArray) {

    private val sectorSize: Int
    private val miniSectorSize: Int
    private val miniCutoff: Int
    private val majorVersion: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries: List<DirEntry>
    private val miniStream: ByteArray

    data class DirEntry(
        val name: String,
        val type: Int,
        val startSector: Int,
        val size: Long
    )

    init {
        if (data.size < 512 || !isCfb(data)) {
            throw DocumentParseException("不是有效的 OLE 复合文档（旧版 Office 文件）")
        }
        majorVersion = data.u16le(26)
        sectorSize = 1 shl data.u16le(30)
        miniSectorSize = 1 shl data.u16le(32)
        if (sectorSize !in 512..65536 || miniSectorSize <= 0) throw DocumentParseException("OLE 复合文档扇区大小异常")
        miniCutoff = data.u32le(56).toInt()
        val numFatSectors = data.u32le(44).toInt()
        val firstDirSector = data.u32le(48).toInt()
        val firstMiniFatSector = data.u32le(60).toInt()
        val numMiniFatSectors = data.u32le(64).toInt()
        val firstDifatSector = data.u32le(68).toInt()
        val numDifatSectors = data.u32le(72).toInt()

        // DIFAT：头内 109 项 + 额外 DIFAT 扇区链
        val fatSectorIds = ArrayList<Int>()
        for (i in 0 until 109) {
            val sid = data.u32le(76 + i * 4).toInt()
            if (sid >= 0) fatSectorIds.add(sid)
        }
        var difat = firstDifatSector
        val perSector = sectorSize / 4
        var guard = 0
        val visitedDifat = HashSet<Int>()
        while (difat >= 0 && difat != ENDOFCHAIN && difat != FREESECT && guard++ < 10000 && visitedDifat.add(difat)) {
            val off = sectorOffset(difat)
            if (off < 0 || off + sectorSize > data.size) break
            for (i in 0 until perSector - 1) {
                val sid = data.u32le(off + i * 4).toInt()
                if (sid >= 0) fatSectorIds.add(sid)
            }
            difat = data.u32le(off + (perSector - 1) * 4).toInt()
        }
        val fatList = ArrayList<Int>()
        val maxFatEntries = numFatSectors.coerceAtMost(fatSectorIds.size).coerceAtLeast(0)
        for (fi in 0 until minOf(fatSectorIds.size, if (maxFatEntries > 0) maxFatEntries else fatSectorIds.size)) {
            val off = sectorOffset(fatSectorIds[fi])
            if (off < 0 || off + sectorSize > data.size) continue
            for (i in 0 until perSector) {
                fatList.add(data.u32le(off + i * 4).toInt())
            }
        }
        fat = fatList.toIntArray()

        // 目录流
        val dirBytes = readChain(firstDirSector, maxBytes = 64 * 1024 * 1024)
        val entryCount = dirBytes.size / 128
        val list = ArrayList<DirEntry>(entryCount)
        for (i in 0 until entryCount) {
            val base = i * 128
            val nameLen = dirBytes.u16le(base + 64)
            val type = dirBytes[base + 66].toInt() and 0xFF
            if (type == 0) {
                list.add(DirEntry("", 0, -1, 0))
                continue
            }
            val safeLen = nameLen.coerceIn(0, 64)
            val rawName = String(dirBytes, base, safeLen, StandardCharsets.UTF_16LE).trim('\u0000')
            val start = dirBytes.u32le(base + 116).toInt()
            var size = dirBytes.u32le(base + 120)
            if (majorVersion == 3) size = size and 0xFFFFFFFFL
            list.add(DirEntry(rawName, type, start, size))
        }
        entries = list
        if (entries.isEmpty() || entries[0].type != 5) throw DocumentParseException("OLE 复合文档缺少根目录项")

        // MiniFAT
        val mf = ArrayList<Int>()
        if (firstMiniFatSector >= 0 && firstMiniFatSector != ENDOFCHAIN && numMiniFatSectors > 0) {
            var sid = firstMiniFatSector
            var g = 0
            val seen = HashSet<Int>()
            while (sid >= 0 && sid != ENDOFCHAIN && sid != FREESECT && g++ < 100000 && seen.add(sid)) {
                val off = sectorOffset(sid)
                if (off < 0 || off + sectorSize > data.size) break
                for (i in 0 until perSector) mf.add(data.u32le(off + i * 4).toInt())
                sid = nextSector(sid)
            }
        }
        miniFat = mf.toIntArray()
        val root = entries[0]
        miniStream = if (root.size > 0) readChain(root.startSector, minOf(root.size, 256L * 1024 * 1024)) else ByteArray(0)
    }

    fun listStreams(): List<String> = entries.filter { it.type == 2 && it.name.isNotEmpty() }.map { it.name }

    fun hasStream(name: String): Boolean = findStream(name) != null

    fun readStream(name: String): ByteArray? {
        val e = findStream(name) ?: return null
        return readEntry(e)
    }

    private fun findStream(name: String): DirEntry? {
        val exact = entries.firstOrNull { it.type == 2 && it.name == name }
        if (exact != null) return exact
        // 部分文件 SummaryInformation 流名带前导 0x05 控制字符
        val stripped = entries.firstOrNull { it.type == 2 && it.name.trimStart('\u0005', '\u0001') == name }
        return stripped
    }

    private fun readEntry(e: DirEntry): ByteArray {
        if (e.size <= 0) return ByteArray(0)
        return if (e.size < miniCutoff && miniSectorSize > 0) {
            val out = ByteArray(minOf(e.size, 256L * 1024 * 1024).toInt())
            var sid = e.startSector
            var written = 0
            var guard = 0
            val seen = HashSet<Int>()
            while (sid >= 0 && sid != ENDOFCHAIN && sid != FREESECT && written < out.size && guard++ < 2_000_000 && seen.add(sid)) {
                val miniOff = sid * miniSectorSize
                if (miniOff < 0 || miniOff >= miniStream.size) break
                val take = minOf(miniSectorSize, miniStream.size - miniOff, out.size - written)
                System.arraycopy(miniStream, miniOff, out, written, take)
                written += take
                sid = if (sid < miniFat.size) miniFat[sid] else ENDOFCHAIN
            }
            if (written == out.size) out else out.copyOf(written)
        } else {
            readChain(e.startSector, e.size)
        }
    }

    private fun readChain(startSector: Int, maxBytes: Long): ByteArray {
        val limit = minOf(maxBytes, 256L * 1024 * 1024).toInt().coerceAtLeast(0)
        if (startSector < 0 || startSector == ENDOFCHAIN || startSector == FREESECT) return ByteArray(0)
        val out = java.io.ByteArrayOutputStream(minOf(limit, 1024 * 1024))
        var sid = startSector
        var total = 0
        val seen = HashSet<Int>()
        while (sid >= 0 && sid != ENDOFCHAIN && sid != FREESECT && total < limit && seen.add(sid)) {
            val off = sectorOffset(sid)
            if (off < 0 || off >= data.size) break
            val take = minOf(sectorSize, data.size - off, limit - total)
            out.write(data, off, take)
            total += take
            sid = nextSector(sid)
        }
        return out.toByteArray()
    }

    private fun sectorOffset(sid: Int): Int {
        val off = (sid.toLong() + 1L) * sectorSize
        return if (off < 0 || off > Int.MAX_VALUE) -1 else off.toInt()
    }

    private fun nextSector(sid: Int): Int {
        if (sid < 0 || sid >= fat.size) return ENDOFCHAIN
        val n = fat[sid]
        return if (n == FREESECT || n == FATSECT || n == DIFSECT) ENDOFCHAIN else n
    }

    companion object {
        private const val ENDOFCHAIN = -2
        private const val FREESECT = -1
        private const val FATSECT = -3
        private const val DIFSECT = -4

        private val CFB_MAGIC = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()
        )

        fun isCfb(data: ByteArray): Boolean {
            if (data.size < 8) return false
            for (i in CFB_MAGIC.indices) if (data[i] != CFB_MAGIC[i]) return false
            return true
        }
    }
}

internal fun ByteArray.u16(off: Int): Int {
    if (off < 0 || off + 2 > size) return 0
    return ((this[off].toInt() and 0xFF) shl 8) or (this[off + 1].toInt() and 0xFF)
}

internal fun ByteArray.u16le(off: Int): Int {
    if (off < 0 || off + 2 > size) return 0
    return (this[off].toInt() and 0xFF) or ((this[off + 1].toInt() and 0xFF) shl 8)
}

internal fun ByteArray.u32(off: Int): Long {
    if (off < 0 || off + 4 > size) return 0
    return ((this[off].toLong() and 0xFF) shl 24) or
        ((this[off + 1].toLong() and 0xFF) shl 16) or
        ((this[off + 2].toLong() and 0xFF) shl 8) or
        (this[off + 3].toLong() and 0xFF)
}

internal fun ByteArray.u32le(off: Int): Long {
    if (off < 0 || off + 4 > size) return 0
    return (this[off].toLong() and 0xFF) or
        ((this[off + 1].toLong() and 0xFF) shl 8) or
        ((this[off + 2].toLong() and 0xFF) shl 16) or
        ((this[off + 3].toLong() and 0xFF) shl 24)
}

internal fun ByteArray.i32le(off: Int): Int = u32le(off).toInt()

internal fun ByteArray.i16le(off: Int): Int = u16le(off).toShort().toInt()

internal fun ByteArray.f64le(off: Int): Double {
    if (off < 0 || off + 8 > size) return 0.0
    var bits = 0L
    for (i in 0 until 8) bits = bits or ((this[off + i].toLong() and 0xFF) shl (8 * i))
    return Double.fromBits(bits)
}