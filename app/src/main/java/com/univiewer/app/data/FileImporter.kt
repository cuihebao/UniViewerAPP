package com.univiewer.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.univiewer.app.model.ReaderPrefs
import com.univiewer.app.model.RecentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * 把用户通过 SAF 选择的文件流式复制到应用私有缓存，后续解析、分页与随机读取都针对本地文件，
 * 这样 HEX 跳转、ZIP 解析和编码切换都不依赖 ContentProvider 是否支持随机读取。
 */
class FileImporter(private val context: Context) {

    data class Imported(val file: File, val name: String, val size: Long, val extension: String)

    fun import(uri: Uri): Imported {
        val resolver = context.contentResolver
        var displayName: String? = null
        var reportedSize = -1L
        try {
            resolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) displayName = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) reportedSize = cursor.getLong(sizeIdx)
                }
            }
        } catch (_: Exception) {
            // 部分 ContentProvider 不支持查询列，退回 URI 最后一段作为文件名
        }

        val rawName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "未命名文件"
        val name = sanitizeName(rawName)

        val root = rootDir(context)
        if (root.exists()) root.deleteRecursively()
        val importDir = File(root, "current").apply { mkdirs() }
        File(root, "media").mkdirs()
        val target = File(importDir, "document.bin")

        val input = resolver.openInputStream(uri) ?: throw IOException("无法打开文件流，可能没有读取权限")
        input.use { ins ->
            target.outputStream().use { out ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                out.flush()
            }
        }
        // reportedSize 只用于展示；实际大小以复制后的文件为准
        if (reportedSize > 0 && target.length() == 0L) {
            throw IOException("文件内容为空或复制失败")
        }
        return Imported(
            file = target,
            name = name,
            size = target.length(),
            extension = FileTypeDetector.extensionOf(name)
        )
    }

    private fun sanitizeName(raw: String): String {
        var s = raw.substringAfterLast('/').substringAfterLast('\\')
        s = s.filter { it.code >= 0x20 && it != '\u007F' && it != '/' && it != '\\' }.trim()
        if (s.isEmpty()) s = "未命名文件"
        if (s.length > 160) {
            val ext = s.substringAfterLast('.', "")
            s = if (ext.isNotEmpty() && ext.length <= 10) s.take(140) + "." + ext else s.take(160)
        }
        return s
    }

    companion object {
        fun rootDir(context: Context): File = File(context.cacheDir, "documents")
        fun mediaDir(context: Context): File = File(File(context.cacheDir, "documents"), "media")
        fun clearCache(context: Context) {
            val root = rootDir(context)
            if (root.exists()) root.deleteRecursively()
        }
    }
}

class RecentStore(context: Context) {
    private val prefs = context.getSharedPreferences("univiewer_recent", Context.MODE_PRIVATE)

    fun load(): List<RecentFile> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val uri = o.optString("uri")
                    val name = o.optString("name")
                    if (uri.isBlank() || name.isBlank()) continue
                    add(
                        RecentFile(
                            uri = uri,
                            name = name,
                            size = o.optLong("size", 0L),
                            lastOpened = o.optLong("lastOpened", 0L),
                            extension = o.optString("ext", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun save(items: List<RecentFile>) {
        val arr = JSONArray()
        for (item in items.take(MAX_ITEMS)) {
            arr.put(
                JSONObject()
                    .put("uri", item.uri)
                    .put("name", item.name)
                    .put("size", item.size)
                    .put("lastOpened", item.lastOpened)
                    .put("ext", item.extension)
            )
        }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        const val MAX_ITEMS = 30
        private const val KEY = "items"
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("univiewer_settings", Context.MODE_PRIVATE)

    fun loadPrefs(): ReaderPrefs = ReaderPrefs(
        fontSize = prefs.getInt("font_size", 14).coerceIn(9, 26),
        wrapLines = prefs.getBoolean("wrap_lines", false),
        showLineNumbers = prefs.getBoolean("line_numbers", true)
    )

    fun savePrefs(p: ReaderPrefs) {
        prefs.edit()
            .putInt("font_size", p.fontSize.coerceIn(9, 26))
            .putBoolean("wrap_lines", p.wrapLines)
            .putBoolean("line_numbers", p.showLineNumbers)
            .apply()
    }
}