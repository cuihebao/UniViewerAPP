package com.univiewer.app.data

import com.univiewer.app.hex.MagicDetector
import com.univiewer.app.hex.MagicKind
import com.univiewer.app.model.DocCategory
import com.univiewer.app.model.FileKind
import com.univiewer.app.model.RenderMode
import com.univiewer.app.model.SyntaxLanguage
import java.io.File
import java.io.RandomAccessFile

data class DetectedType(
    val kind: FileKind,
    val language: SyntaxLanguage,
    val label: String,
    val modes: List<RenderMode>,
    val defaultMode: RenderMode
)

/**
 * 按扩展名 + 文件头进行类型识别。
 * 扩展名只决定“优先尝试哪种解析器”；HEX 十六进制视图不再占用顶部模式页签，
 * 统一由查看页顶栏菜单进入（纯二进制文件仍然默认/仅以 HEX 打开）。
 */
object FileTypeDetector {

    private val TEXT_MODES = listOf(RenderMode.TEXT)
    private val DOC_MODES = listOf(RenderMode.DOCUMENT)

    private val CODE_MAP: Map<String, Pair<SyntaxLanguage, String>> = buildMap {
        listOf("c").forEach { put(it, SyntaxLanguage.C to "C 源代码") }
        listOf("h").forEach { put(it, SyntaxLanguage.C to "C 头文件") }
        listOf("cpp", "cc", "cxx", "c++", "ino", "ipp", "tcc").forEach { put(it, SyntaxLanguage.CPP to "C++ 源代码") }
        listOf("hpp", "hh", "hxx", "h++").forEach { put(it, SyntaxLanguage.CPP to "C++ 头文件") }
        listOf("java", "scala", "groovy", "gradle").forEach { put(it, SyntaxLanguage.JAVA to "Java / JVM 源代码") }
        listOf("kt", "kts").forEach { put(it, SyntaxLanguage.KOTLIN to "Kotlin 源代码") }
        listOf("py", "pyw", "pyi").forEach { put(it, SyntaxLanguage.PYTHON to "Python 脚本") }
        listOf("js", "mjs", "cjs", "jsx", "ts", "tsx").forEach { put(it, SyntaxLanguage.JAVASCRIPT to "JavaScript / TypeScript") }
        listOf("json", "jsonc", "json5", "geojson", "ipynb", "webmanifest").forEach { put(it, SyntaxLanguage.JSON to "JSON 数据") }
        listOf("xml", "xsd", "xsl", "xslt", "svg", "plist", "csproj", "vbproj", "fsproj", "vcxproj", "props", "targets", "xaml", "pom").forEach {
            put(it, SyntaxLanguage.XML to "XML 文档")
        }
        listOf("html", "htm", "xhtml", "vue", "svelte").forEach { put(it, SyntaxLanguage.HTML to "HTML 页面") }
        listOf("css", "scss", "sass", "less").forEach { put(it, SyntaxLanguage.CSS to "样式表") }
        listOf("sh", "bash", "zsh", "ksh", "fish", "ps1", "psm1", "bat", "cmd").forEach { put(it, SyntaxLanguage.SHELL to "Shell / 脚本") }
        listOf("sql", "mysql", "pgsql", "sqlite").forEach { put(it, SyntaxLanguage.SQL to "SQL 脚本") }
        listOf("md", "markdown", "mdx").forEach { put(it, SyntaxLanguage.MARKDOWN to "Markdown 文档") }
        listOf("ini", "cfg", "conf", "toml", "properties", "env", "gitconfig", "editorconfig", "yaml", "yml", "reg", "kconfig").forEach {
            put(it, SyntaxLanguage.INI to "配置文件")
        }
        listOf("asm", "s", "inc", "ld", "lds", "nas").forEach { put(it, SyntaxLanguage.ASM to "汇编 / 链接脚本") }
        listOf("cmake", "mk", "mak").forEach { put(it, SyntaxLanguage.CMAKE to "构建脚本") }
        listOf("dts", "dtsi").forEach { put(it, SyntaxLanguage.C to "设备树源文件") }
        // Flat ODF 是单文件 XML（不是 ZIP 容器），按带高亮的实体文本打开
        put("fodt", SyntaxLanguage.XML to "OpenDocument 平面文本 (.fodt)")
        put("fods", SyntaxLanguage.XML to "OpenDocument 平面表格 (.fods)")
        put("fodp", SyntaxLanguage.XML to "OpenDocument 平面演示 (.fodp)")
    }

    private val PLAIN_EXTENSIONS = setOf(
        "txt", "text", "log", "csv", "tsv", "rst", "tex", "srt", "vtt", "ass", "ssa", "nfo",
        "license", "diff", "patch", "hex", "lst", "map", "strings", "asc"
    )

    fun detect(file: File, name: String): DetectedType {
        val lower = name.lowercase()
        val ext = extensionOf(name)
        val sample = readSample(file, 4096)

        // 名称优先的特殊文件（没有扩展名或扩展名是 .txt）
        when (lower) {
            "makefile", "gnumakefile", "cmakelists.txt" ->
                return DetectedType(FileKind.SOURCE, SyntaxLanguage.CMAKE, "CMake / Makefile", TEXT_MODES, RenderMode.TEXT)
            "dockerfile", "containerfile" ->
                return DetectedType(FileKind.SOURCE, SyntaxLanguage.SHELL, "Dockerfile", TEXT_MODES, RenderMode.TEXT)
            "kconfig", ".gitconfig", ".editorconfig", ".gitignore", ".gitattributes", ".env", ".npmrc" ->
                return DetectedType(FileKind.TEXT, SyntaxLanguage.INI, "配置文件", TEXT_MODES, RenderMode.TEXT)
            "license", "licence", "readme", "notice", "authors", "changelog" ->
                return DetectedType(FileKind.TEXT, SyntaxLanguage.PLAIN, "纯文本", TEXT_MODES, RenderMode.TEXT)
        }

        when (ext) {
            "docx", "docm", "dotx", "dotm" -> return DetectedType(FileKind.DOCX, SyntaxLanguage.PLAIN, "Word 文档 (.docx)", DOC_MODES, RenderMode.DOCUMENT)
            "doc", "dot" -> return DetectedType(FileKind.DOC, SyntaxLanguage.PLAIN, "Word 97–2003 文档 (.doc)", DOC_MODES, RenderMode.DOCUMENT)
            "rtf" -> return DetectedType(FileKind.RTF, SyntaxLanguage.PLAIN, "RTF 文档", DOC_MODES, RenderMode.DOCUMENT)
            "odt", "ott" -> return DetectedType(FileKind.ODT, SyntaxLanguage.PLAIN, "OpenDocument 文本 (.odt)", DOC_MODES, RenderMode.DOCUMENT)

            "xlsx", "xlsm", "xltx", "xltm" -> return DetectedType(FileKind.XLSX, SyntaxLanguage.PLAIN, "Excel 工作簿 (.xlsx)", DOC_MODES, RenderMode.DOCUMENT)
            "xls", "xlt" -> return DetectedType(FileKind.XLS, SyntaxLanguage.PLAIN, "Excel 97–2003 工作簿 (.xls)", DOC_MODES, RenderMode.DOCUMENT)
            "ods", "ots" -> return DetectedType(FileKind.ODS, SyntaxLanguage.PLAIN, "OpenDocument 表格 (.ods)", DOC_MODES, RenderMode.DOCUMENT)

            "pptx", "pptm", "potx", "ppsx", "ppsm" -> return DetectedType(FileKind.PPTX, SyntaxLanguage.PLAIN, "PowerPoint 演示文稿 (.pptx)", DOC_MODES, RenderMode.DOCUMENT)
            "ppt", "pot", "pps" -> return DetectedType(FileKind.PPT, SyntaxLanguage.PLAIN, "PowerPoint 97–2003 演示文稿 (.ppt)", DOC_MODES, RenderMode.DOCUMENT)
            "odp", "otp" -> return DetectedType(FileKind.ODP, SyntaxLanguage.PLAIN, "OpenDocument 演示 (.odp)", DOC_MODES, RenderMode.DOCUMENT)

            "pdf" -> return DetectedType(FileKind.PDF, SyntaxLanguage.PLAIN, "PDF 文档", listOf(RenderMode.PDF), RenderMode.PDF)

            "mobi", "prc", "pdb", "azw", "kindle", "kf8" ->
                return DetectedType(FileKind.MOBI, SyntaxLanguage.PLAIN, "Kindle / MOBI 电子书", DOC_MODES, RenderMode.DOCUMENT)
            "azw3", "azw4" ->
                return DetectedType(FileKind.AZW3, SyntaxLanguage.PLAIN, "Kindle AZW3 电子书", DOC_MODES, RenderMode.DOCUMENT)
            "epub" -> return DetectedType(FileKind.EPUB, SyntaxLanguage.PLAIN, "EPUB 电子书", DOC_MODES, RenderMode.DOCUMENT)
            "fb2" -> return DetectedType(FileKind.FB2, SyntaxLanguage.PLAIN, "FictionBook (.fb2)", DOC_MODES, RenderMode.DOCUMENT)
        }

        CODE_MAP[ext]?.let { (lang, label) ->
            return DetectedType(FileKind.SOURCE, lang, label, TEXT_MODES, RenderMode.TEXT)
        }
        if (ext in PLAIN_EXTENSIONS) {
            return DetectedType(FileKind.TEXT, SyntaxLanguage.PLAIN, "纯文本", TEXT_MODES, RenderMode.TEXT)
        }

        // 未知扩展名或没有扩展名：看文件头 / 字节特征
        val magic = MagicDetector.detect(file, name)
        when (magic.kindHint) {
            MagicKind.ZIP -> {
                // 有可能是被改名的 OOXML / EPUB，直接交给 HEX，避免误判为文本
                return DetectedType(FileKind.BINARY, SyntaxLanguage.PLAIN, "ZIP 容器 / 二进制", listOf(RenderMode.HEX), RenderMode.HEX)
            }
            MagicKind.OLE -> return DetectedType(FileKind.BINARY, SyntaxLanguage.PLAIN, "OLE 复合文档", listOf(RenderMode.HEX), RenderMode.HEX)
            MagicKind.PDF -> return DetectedType(FileKind.PDF, SyntaxLanguage.PLAIN, "PDF 文档", listOf(RenderMode.PDF), RenderMode.PDF)
            MagicKind.MOBI -> return DetectedType(FileKind.MOBI, SyntaxLanguage.PLAIN, "Kindle / MOBI 电子书", DOC_MODES, RenderMode.DOCUMENT)
            MagicKind.TEXT_BOM -> return DetectedType(FileKind.TEXT, SyntaxLanguage.PLAIN, "纯文本", TEXT_MODES, RenderMode.TEXT)
            MagicKind.BINARY, MagicKind.IMAGE, MagicKind.AUDIO_VIDEO, MagicKind.EXECUTABLE, MagicKind.ARCHIVE ->
                return DetectedType(FileKind.BINARY, SyntaxLanguage.PLAIN, "二进制文件", listOf(RenderMode.HEX), RenderMode.HEX)
            MagicKind.UNKNOWN -> {
                if (looksLikeText(sample)) {
                    // 微信等应用转存后可能丢掉文件名/扩展名，按内容认出设备树源码，保留语法高亮
                    if (looksLikeDts(sample)) {
                        return DetectedType(FileKind.SOURCE, SyntaxLanguage.C, "设备树源文件（按内容识别）", TEXT_MODES, RenderMode.TEXT)
                    }
                    return DetectedType(FileKind.TEXT, SyntaxLanguage.PLAIN, "纯文本（未识别扩展名）", TEXT_MODES, RenderMode.TEXT)
                }
                return DetectedType(FileKind.BINARY, SyntaxLanguage.PLAIN, "二进制文件", listOf(RenderMode.HEX), RenderMode.HEX)
            }
        }
    }

    fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

    /** 设备树源码的轻量特征：/dts-v1/ 声明，或含 compatible/reg 赋值与 { ... }; 块 */
    private fun looksLikeDts(sample: ByteArray): Boolean {
        val text = String(sample, Charsets.ISO_8859_1)
        if (text.contains("/dts-v1/")) return true
        return (text.contains("compatible") || text.contains("reg =") || text.contains("#address-cells")) &&
            text.contains('{') && text.contains("};")
    }

    fun looksLikeText(sample: ByteArray): Boolean {
        if (sample.isEmpty()) return true
        var control = 0
        for (b in sample) {
            val v = b.toInt() and 0xFF
            if (v == 0) return false
            if (v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D && v != 0x0C && v != 0x08 && v != 0x1B) control++
        }
        return control.toDouble() / sample.size < 0.03
    }

    private fun readSample(file: File, max: Int): ByteArray {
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

    fun categoryColorGroup(category: DocCategory): String = category.name
}