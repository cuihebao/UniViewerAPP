package com.univiewer.app.text

import com.univiewer.app.model.SyntaxLanguage

enum class TokenType {
    KEYWORD, TYPE, STRING, COMMENT, NUMBER, PREPROCESSOR, FUNCTION, TAG, ATTRIBUTE
}

data class SyntaxToken(val start: Int, val end: Int, val type: TokenType)

class HighlightState {
    var inBlockComment: Boolean = false
    var inHtmlComment: Boolean = false
    var tripleQuote: String? = null
    var inCodeFence: Boolean = false
}

/**
 * 轻量、无依赖的逐行词法高亮器（EmEditor 风格）。
 * 仅产出非 PLAIN 的 token，颜色由 Compose 主题决定；多行注释、Python 三引号、HTML 注释会跨行保持状态。
 */
object CodeHighlighter {

    fun highlightPage(language: SyntaxLanguage, lines: List<String>): List<List<SyntaxToken>> {
        if (language == SyntaxLanguage.PLAIN) return List(lines.size) { emptyList() }
        val state = HighlightState()
        return lines.map { highlightLine(language, it, state) }
    }

    fun highlightLine(language: SyntaxLanguage, line: String, state: HighlightState): List<SyntaxToken> {
        if (line.isEmpty()) return emptyList()
        return when (language) {
            SyntaxLanguage.PLAIN -> emptyList()
            SyntaxLanguage.C -> cLike(line, state, C_KEYWORDS, C_TYPES, allowBacktick = false, cpp = false)
            SyntaxLanguage.CPP -> cLike(line, state, CPP_KEYWORDS, CPP_TYPES, allowBacktick = false, cpp = true)
            SyntaxLanguage.JAVA -> cLike(line, state, JAVA_KEYWORDS, JAVA_TYPES, allowBacktick = false, cpp = false)
            SyntaxLanguage.KOTLIN -> cLike(line, state, KOTLIN_KEYWORDS, KOTLIN_TYPES, allowBacktick = true, cpp = false)
            SyntaxLanguage.JAVASCRIPT -> js(line, state)
            SyntaxLanguage.PYTHON -> python(line, state)
            SyntaxLanguage.JSON -> json(line)
            SyntaxLanguage.XML, SyntaxLanguage.HTML -> markup(line, state)
            SyntaxLanguage.CSS -> css(line, state)
            SyntaxLanguage.SHELL -> shell(line)
            SyntaxLanguage.SQL -> sql(line, state)
            SyntaxLanguage.MARKDOWN -> markdown(line, state)
            SyntaxLanguage.INI -> ini(line)
            SyntaxLanguage.ASM -> asm(line)
            SyntaxLanguage.CMAKE -> cmake(line)
        }
    }

    // ------------------------------------------------------------------ C-like

    private fun cLike(
        line: String,
        state: HighlightState,
        keywords: Set<String>,
        types: Set<String>,
        allowBacktick: Boolean,
        cpp: Boolean
    ): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0

        if (state.inBlockComment) {
            val end = line.indexOf("*/")
            if (end < 0) {
                add(out, 0, len, TokenType.COMMENT)
                return out
            }
            add(out, 0, end + 2, TokenType.COMMENT)
            state.inBlockComment = false
            i = end + 2
        }

        val firstNonWs = line.indexOfFirst { !it.isWhitespace() }
        if (i == 0 && firstNonWs >= 0 && line[firstNonWs] == '#') {
            // 预处理指令整行高亮；行尾 // 注释单独切出
            val comment = line.indexOf("//", firstNonWs)
            if (comment > 0) {
                add(out, firstNonWs, comment, TokenType.PREPROCESSOR)
                add(out, comment, len, TokenType.COMMENT)
            } else {
                add(out, firstNonWs, len, TokenType.PREPROCESSOR)
            }
            return out
        }

        var ternaryDepth = 0
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) {
                i++
                continue
            }
            if (c == '/' && i + 1 < len && line[i + 1] == '/') {
                add(out, i, len, TokenType.COMMENT)
                break
            }
            if (c == '/' && i + 1 < len && line[i + 1] == '*') {
                val end = line.indexOf("*/", i + 2)
                if (end < 0) {
                    add(out, i, len, TokenType.COMMENT)
                    state.inBlockComment = true
                    break
                }
                add(out, i, end + 2, TokenType.COMMENT)
                i = end + 2
                continue
            }
            if (c == '"' || c == '\'' || (allowBacktick && c == '`')) {
                val j = scanQuoted(line, i, c, allowNewline = false)
                add(out, i, j, TokenType.STRING)
                i = j
                continue
            }
            if (c.isDigit() || (c == '.' && i + 1 < len && line[i + 1].isDigit())) {
                val j = scanNumber(line, i)
                add(out, i, j, TokenType.NUMBER)
                i = j
                continue
            }
            if (c.isLetter() || c == '_' || c == '$') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '$')) j++
                val word = line.substring(i, j)
                val next = nextNonWs(line, j)
                val tokenType = when {
                    word in keywords -> TokenType.KEYWORD
                    word in types -> TokenType.TYPE
                    cpp && (word.endsWith("_t") || word == "size_t") -> TokenType.TYPE
                    word == "true" || word == "false" || word == "null" || word == "nullptr" || word == "NULL" ->
                        TokenType.KEYWORD
                    next < len && line[next] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (tokenType != null) add(out, i, j, tokenType)
                i = j
                continue
            }
            if (c == '?') ternaryDepth++
            if (c == ':' && ternaryDepth > 0) ternaryDepth--
            i++
        }
        return out
    }

    private fun js(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        if (state.inBlockComment) {
            val end = line.indexOf("*/")
            if (end < 0) {
                add(out, 0, len, TokenType.COMMENT)
                return out
            }
            add(out, 0, end + 2, TokenType.COMMENT)
            state.inBlockComment = false
            i = end + 2
        }
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '/' && i + 1 < len && line[i + 1] == '/') { add(out, i, len, TokenType.COMMENT); break }
            if (c == '/' && i + 1 < len && line[i + 1] == '*') {
                val end = line.indexOf("*/", i + 2)
                if (end < 0) { add(out, i, len, TokenType.COMMENT); state.inBlockComment = true; break }
                add(out, i, end + 2, TokenType.COMMENT); i = end + 2; continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                val j = scanQuoted(line, i, c, allowNewline = c == '`')
                add(out, i, j, TokenType.STRING); i = j; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; continue }
            if (c.isLetter() || c == '_' || c == '$') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '$')) j++
                val word = line.substring(i, j)
                val next = nextNonWs(line, j)
                val t = when {
                    word in JS_KEYWORDS -> TokenType.KEYWORD
                    word in JS_TYPES -> TokenType.TYPE
                    word == "true" || word == "false" || word == "null" || word == "undefined" || word == "NaN" -> TokenType.KEYWORD
                    next < len && line[next] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(out, i, j, t)
                i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ Python

    private fun python(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        state.tripleQuote?.let { q ->
            val end = line.indexOf(q)
            if (end < 0) {
                add(out, 0, len, TokenType.STRING)
                return out
            }
            add(out, 0, end + 3, TokenType.STRING)
            state.tripleQuote = null
            i = end + 3
        }
        var expectDefName = false
        val trimmed = line.trimStart()
        if (trimmed.startsWith("@")) {
            val at = line.indexOf('@')
            var j = at + 1
            while (j < len && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '.')) j++
            add(out, at, j, TokenType.PREPROCESSOR)
            i = j
        }
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '#') { add(out, i, len, TokenType.COMMENT); break }
            if (line.startsWith("\"\"\"", i) || line.startsWith("'''", i)) {
                val q = line.substring(i, i + 3)
                val end = line.indexOf(q, i + 3)
                if (end < 0) {
                    add(out, i, len, TokenType.STRING)
                    state.tripleQuote = q
                    break
                }
                add(out, i, end + 3, TokenType.STRING); i = end + 3; continue
            }
            if (c == '"' || c == '\'') {
                val prefix = if (i > 0 && (line[i - 1] == 'f' || line[i - 1] == 'r' || line[i - 1] == 'b' || line[i - 1] == 'u')) 1 else 0
                val j = scanQuoted(line, i, c, allowNewline = false)
                add(out, i - prefix, j, TokenType.STRING); i = j; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; continue }
            if (c.isLetter() || c == '_') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                val word = line.substring(i, j)
                val next = nextNonWs(line, j)
                val t = when {
                    expectDefName -> { expectDefName = false; TokenType.FUNCTION }
                    word == "class" -> { expectDefName = true; TokenType.KEYWORD }
                    word == "def" -> { expectDefName = true; TokenType.KEYWORD }
                    word in PY_KEYWORDS -> TokenType.KEYWORD
                    word in PY_TYPES -> TokenType.TYPE
                    word == "True" || word == "False" || word == "None" || word == "self" -> TokenType.KEYWORD
                    next < len && line[next] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(out, i, j, t)
                i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ JSON

    private fun json(line: String): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        while (i < len) {
            val c = line[i]
            when {
                c == '"' -> {
                    val j = scanQuoted(line, i, '"', false)
                    val next = nextNonWs(line, j)
                    add(out, i, j, if (next < len && line[next] == ':') TokenType.ATTRIBUTE else TokenType.STRING)
                    i = j
                }
                c == '-' || c.isDigit() -> {
                    val j = scanNumber(line, i)
                    if (j > i + 0) add(out, i, j, TokenType.NUMBER)
                    i = if (j > i) j else i + 1
                }
                c.isLetter() -> {
                    var j = i + 1
                    while (j < len && line[j].isLetter()) j++
                    val w = line.substring(i, j)
                    if (w == "true" || w == "false" || w == "null") add(out, i, j, TokenType.KEYWORD)
                    i = j
                }
                c == '/' && i + 1 < len && line[i + 1] == '/' -> { add(out, i, len, TokenType.COMMENT); break }
                else -> i++
            }
        }
        return out
    }

    // ------------------------------------------------------------------ XML / HTML

    private fun markup(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        if (state.inHtmlComment) {
            val end = line.indexOf("-->")
            if (end < 0) { add(out, 0, len, TokenType.COMMENT); return out }
            add(out, 0, end + 3, TokenType.COMMENT); state.inHtmlComment = false; i = end + 3
        }
        while (i < len) {
            val lt = line.indexOf('<', i)
            if (lt < 0) {
                entities(line, i, len, out)
                break
            }
            entities(line, i, lt, out)
            if (line.startsWith("<!--", lt)) {
                val end = line.indexOf("-->", lt + 4)
                if (end < 0) { add(out, lt, len, TokenType.COMMENT); state.inHtmlComment = true; break }
                add(out, lt, end + 3, TokenType.COMMENT); i = end + 3; continue
            }
            // 找标签结束（跳过引号内的 >）
            var p = lt + 1
            var quote = 0.toChar()
            while (p < len) {
                val ch = line[p]
                if (quote != 0.toChar()) { if (ch == quote) quote = 0.toChar() }
                else if (ch == '"' || ch == '\'') quote = ch
                else if (ch == '>') break
                p++
            }
            val end = if (p < len) p + 1 else len
            if (lt + 1 < len && (line[lt + 1] == '!' || line[lt + 1] == '?')) {
                add(out, lt, end, TokenType.PREPROCESSOR)
                i = end; continue
            }
            var k = lt + 1
            if (k < len && line[k] == '/') k++
            val nameStart = k
            while (k < end && (line[k].isLetterOrDigit() || line[k] == ':' || line[k] == '-' || line[k] == '_' || line[k] == '.')) k++
            add(out, nameStart, k, TokenType.TAG)
            while (k < end) {
                val ch = line[k]
                if (ch.isWhitespace() || ch == '>' || ch == '/') { k++; continue }
                if (ch == '=') { k++; continue }
                if (ch == '"' || ch == '\'') {
                    val q = ch
                    var e = k + 1
                    while (e < end && line[e] != q) e++
                    if (e < end) e++
                    add(out, k, e, TokenType.STRING); k = e; continue
                }
                val aStart = k
                while (k < end && !line[k].isWhitespace() && line[k] != '=' && line[k] != '>' && line[k] != '/' && line[k] != '"' && line[k] != '\'') k++
                if (k == aStart) k++ else add(out, aStart, k, TokenType.ATTRIBUTE)
            }
            i = end
        }
        return out
    }

    private fun entities(line: String, from: Int, to: Int, out: MutableList<SyntaxToken>) {
        var i = from
        while (i < to) {
            if (line[i] == '&') {
                val semi = line.indexOf(';', i + 1)
                if (semi in (i + 2) until minOf(to, i + 12)) {
                    add(out, i, semi + 1, TokenType.PREPROCESSOR)
                    i = semi + 1
                    continue
                }
            }
            i++
        }
    }

    // ------------------------------------------------------------------ CSS

    private fun css(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        if (state.inBlockComment) {
            val end = line.indexOf("*/")
            if (end < 0) { add(out, 0, len, TokenType.COMMENT); return out }
            add(out, 0, end + 2, TokenType.COMMENT); state.inBlockComment = false; i = end + 2
        }
        var inBlock = line.lastIndexOf('{') > line.lastIndexOf('}')
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '/' && i + 1 < len && line[i + 1] == '*') {
                val end = line.indexOf("*/", i + 2)
                if (end < 0) { add(out, i, len, TokenType.COMMENT); state.inBlockComment = true; break }
                add(out, i, end + 2, TokenType.COMMENT); i = end + 2; continue
            }
            if (c == '"' || c == '\'') {
                val j = scanQuoted(line, i, c, false); add(out, i, j, TokenType.STRING); i = j; continue
            }
            if (c == '#' && i + 1 < len && line[i + 1].isLetterOrDigit()) {
                var j = i + 1
                while (j < len && line[j].isLetterOrDigit()) j++
                add(out, i, j, TokenType.NUMBER); i = j; continue
            }
            if (c.isDigit() || (c == '.' && i + 1 < len && line[i + 1].isDigit())) {
                var j = scanNumber(line, i)
                while (j < len && (line[j].isLetter() || line[j] == '%')) j++
                add(out, i, j, TokenType.NUMBER); i = j; continue
            }
            if (c == '@') {
                var j = i + 1
                while (j < len && (line[j].isLetter() || line[j] == '-')) j++
                add(out, i, j, TokenType.KEYWORD); i = j; continue
            }
            if (c.isLetter() || c == '-' || c == '_') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '-' || line[j] == '_')) j++
                val next = nextNonWs(line, j)
                if (next < len && line[next] == ':') add(out, i, j, TokenType.ATTRIBUTE)
                i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ Shell

    private fun shell(line: String): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        val firstNonWs = line.indexOfFirst { !it.isWhitespace() }
        var i = firstNonWs.coerceAtLeast(0)
        if (firstNonWs >= 0 && line[firstNonWs] == '#') { add(out, firstNonWs, len, TokenType.COMMENT); return out }
        var commandPosition = true
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '#' && (i == 0 || line[i - 1].isWhitespace())) { add(out, i, len, TokenType.COMMENT); break }
            if (c == '"' || c == '\'') {
                val j = scanQuoted(line, i, c, false); add(out, i, j, TokenType.STRING); i = j; commandPosition = false; continue
            }
            if (c == '$') {
                var j = i + 1
                if (j < len && line[j] == '{') {
                    val e = line.indexOf('}', j)
                    j = if (e < 0) len else e + 1
                } else {
                    while (j < len && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '?' || line[j] == '#' || line[j] == '@' || line[j] == '*')) j++
                    if (j == i + 1 && j < len) j++
                }
                add(out, i, j, TokenType.PREPROCESSOR); i = j; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; continue }
            if (c.isLetter() || c == '_' || c == '/' || c == '.') {
                var j = i + 1
                while (j < len && !line[j].isWhitespace() && line[j] !in ";|&()<>\"'#") j++
                val word = line.substring(i, j)
                val t = when {
                    word in SHELL_KEYWORDS -> TokenType.KEYWORD
                    commandPosition -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(out, i, j, t)
                i = j; commandPosition = false; continue
            }
            if (c == ';' || c == '|' || c == '&') { commandPosition = true; i++; continue }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ SQL

    private fun sql(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        if (state.inBlockComment) {
            val end = line.indexOf("*/")
            if (end < 0) { add(out, 0, len, TokenType.COMMENT); return out }
            add(out, 0, end + 2, TokenType.COMMENT); state.inBlockComment = false; i = end + 2
        }
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '-' && i + 1 < len && line[i + 1] == '-') { add(out, i, len, TokenType.COMMENT); break }
            if (c == '/' && i + 1 < len && line[i + 1] == '*') {
                val end = line.indexOf("*/", i + 2)
                if (end < 0) { add(out, i, len, TokenType.COMMENT); state.inBlockComment = true; break }
                add(out, i, end + 2, TokenType.COMMENT); i = end + 2; continue
            }
            if (c == '\'') {
                var j = i + 1
                while (j < len) {
                    if (line[j] == '\'') {
                        if (j + 1 < len && line[j + 1] == '\'') j += 2 else { j++; break }
                    } else j++
                }
                add(out, i, j, TokenType.STRING); i = j; continue
            }
            if (c == '"' || c == '`') {
                val j = scanQuoted(line, i, c, false); add(out, i, j, TokenType.ATTRIBUTE); i = j; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; continue }
            if (c.isLetter() || c == '_') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                val word = line.substring(i, j)
                val lower = word.lowercase()
                val next = nextNonWs(line, j)
                val t = when {
                    lower in SQL_KEYWORDS -> TokenType.KEYWORD
                    lower in SQL_TYPES -> TokenType.TYPE
                    next < len && line[next] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(out, i, j, t)
                i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ Markdown

    private fun markdown(line: String, state: HighlightState): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            add(out, 0, line.length, TokenType.KEYWORD)
            state.inCodeFence = !state.inCodeFence
            return out
        }
        if (state.inCodeFence) {
            add(out, 0, line.length, TokenType.COMMENT)
            return out
        }
        if (trimmed.startsWith("#")) {
            add(out, 0, line.length, TokenType.KEYWORD)
            return out
        }
        var i = 0
        val len = line.length
        val lead = line.indexOfFirst { !it.isWhitespace() }
        if (lead > 0) i = 0
        if (trimmed.startsWith(">")) {
            val at = line.indexOf('>')
            add(out, at, at + 1, TokenType.COMMENT)
            i = at + 1
        }
        if (lead >= 0) {
            val rest = line.substring(lead)
            val markerLen = when {
                rest.startsWith("- ") || rest.startsWith("* ") || rest.startsWith("+ ") -> 1
                rest.length >= 3 && rest[0].isDigit() -> {
                    var j = 0
                    while (j < rest.length && rest[j].isDigit()) j++
                    if (j < rest.length && (rest[j] == '.' || rest[j] == ')') && j + 1 < rest.length && rest[j + 1] == ' ') j + 1 else 0
                }
                else -> 0
            }
            if (markerLen > 0) {
                add(out, lead, lead + markerLen, TokenType.PREPROCESSOR)
                if (i < lead + markerLen) i = lead + markerLen
            }
        }
        while (i < len) {
            val c = line[i]
            if (c == '`') {
                val end = line.indexOf('`', i + 1)
                if (end > i) { add(out, i, end + 1, TokenType.STRING); i = end + 1; continue }
            }
            if ((c == '*' || c == '_') && i + 1 < len && line[i + 1] == c) {
                val marker = c.toString() + c
                val end = line.indexOf(marker, i + 2)
                if (end > i + 2) { add(out, i, end + 2, TokenType.KEYWORD); i = end + 2; continue }
            }
            if (c == '[') {
                val close = line.indexOf(']', i + 1)
                if (close > i && close + 1 < len && line[close + 1] == '(') {
                    val end = line.indexOf(')', close + 2)
                    if (end > close) {
                        add(out, i, close + 1, TokenType.STRING)
                        add(out, close + 2, end, TokenType.FUNCTION)
                        i = end + 1; continue
                    }
                }
            }
            if (c == 'h' && (line.startsWith("http://", i) || line.startsWith("https://", i))) {
                var j = i
                while (j < len && !line[j].isWhitespace() && line[j] != ')') j++
                add(out, i, j, TokenType.FUNCTION); i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ INI

    private fun ini(line: String): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        val first = line.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return out
        if (line[first] == ';' || line[first] == '#') { add(out, first, len, TokenType.COMMENT); return out }
        if (line[first] == '[') {
            val end = line.indexOf(']', first)
            add(out, first, if (end < 0) len else end + 1, TokenType.TYPE)
            return out
        }
        val eq = line.indexOf('=', first)
        if (eq < 0) {
            // 无等号：按值行着色
            valueTokens(line, first, len, out)
            return out
        }
        var keyEnd = eq
        while (keyEnd > first && line[keyEnd - 1].isWhitespace()) keyEnd--
        add(out, first, keyEnd, TokenType.ATTRIBUTE)
        var v = eq + 1
        while (v < len) {
            val c = line[v]
            if (c == ';' || c == '#') {
                if (v == eq + 1 || line[v - 1].isWhitespace()) { add(out, v, len, TokenType.COMMENT); break }
            }
            v++
        }
        valueTokens(line, eq + 1, v, out)
        return out
    }

    private fun valueTokens(line: String, from: Int, to: Int, out: MutableList<SyntaxToken>) {
        var i = from
        while (i < to) {
            val c = line[i]
            if (c == '"' || c == '\'') {
                val j = scanQuoted(line, i, c, false).coerceAtMost(to); add(out, i, j, TokenType.STRING); i = j; continue
            }
            if (c.isDigit() || (c == '-' && i + 1 < to && line[i + 1].isDigit())) {
                val j = scanNumber(line, i).coerceAtMost(to); add(out, i, j, TokenType.NUMBER); i = j; continue
            }
            if (c.isLetter() || c == '_') {
                var j = i + 1
                while (j < to && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '-')) j++
                val w = line.substring(i, j).lowercase()
                if (w in INI_BOOLS) add(out, i, j, TokenType.KEYWORD)
                i = j; continue
            }
            i++
        }
    }

    // ------------------------------------------------------------------ ASM

    private fun asm(line: String): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        val first = line.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return out
        if (line[first] == ';' || line[first] == '#' || line.startsWith("//", first)) {
            add(out, first, len, TokenType.COMMENT); return out
        }
        var i = first
        var firstToken = true
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == ';' || (c == '#')) { add(out, i, len, TokenType.COMMENT); break }
            if (c == '/' && i + 1 < len && line[i + 1] == '/') { add(out, i, len, TokenType.COMMENT); break }
            if (c == '"' || c == '\'') { val j = scanQuoted(line, i, c, false); add(out, i, j, TokenType.STRING); i = j; continue }
            if (c == '%') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                add(out, i, j, TokenType.TYPE); i = j; firstToken = false; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; firstToken = false; continue }
            if (c.isLetter() || c == '_' || c == '.') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_' || line[j] == '.')) j++
                if (j < len && line[j] == ':') { add(out, i, j + 1, TokenType.TYPE); i = j + 1; firstToken = false; continue }
                val w = line.substring(i, j).lowercase()
                if (firstToken || w in ASM_DIRECTIVES) add(out, i, j, TokenType.KEYWORD)
                else if (w in ASM_REGISTERS) add(out, i, j, TokenType.TYPE)
                i = j; firstToken = false; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ CMake

    private fun cmake(line: String): List<SyntaxToken> {
        val out = ArrayList<SyntaxToken>()
        val len = line.length
        var i = 0
        while (i < len) {
            val c = line[i]
            if (c.isWhitespace()) { i++; continue }
            if (c == '#') { add(out, i, len, TokenType.COMMENT); break }
            if (c == '"') { val j = scanQuoted(line, i, '"', false); add(out, i, j, TokenType.STRING); i = j; continue }
            if (c == '$' && i + 1 < len && line[i + 1] == '{') {
                val end = line.indexOf('}', i + 2)
                val j = if (end < 0) len else end + 1
                add(out, i, j, TokenType.TYPE); i = j; continue
            }
            if (c.isDigit()) { val j = scanNumber(line, i); add(out, i, j, TokenType.NUMBER); i = j; continue }
            if (c.isLetter() || c == '_') {
                var j = i + 1
                while (j < len && (line[j].isLetterOrDigit() || line[j] == '_')) j++
                val w = line.substring(i, j).lowercase()
                val next = nextNonWs(line, j)
                val t = when {
                    w in CMAKE_KEYWORDS -> TokenType.KEYWORD
                    next < len && line[next] == '(' -> TokenType.FUNCTION
                    else -> null
                }
                if (t != null) add(out, i, j, t)
                i = j; continue
            }
            i++
        }
        return out
    }

    // ------------------------------------------------------------------ helpers

    private fun add(out: MutableList<SyntaxToken>, start: Int, end: Int, type: TokenType) {
        if (end > start && start >= 0) out.add(SyntaxToken(start, end, type))
    }

    private fun scanQuoted(line: String, start: Int, quote: Char, allowNewline: Boolean): Int {
        var j = start + 1
        while (j < line.length) {
            val ch = line[j]
            if (ch == '\\' && j + 1 < line.length) { j += 2; continue }
            if (ch == quote) return j + 1
            j++
        }
        return line.length
    }

    private fun scanNumber(line: String, start: Int): Int {
        var j = start
        if (line[j] == '-' || line[j] == '+') j++
        if (line.startsWith("0x", j, ignoreCase = true) || line.startsWith("0b", j, ignoreCase = true)) {
            j += 2
            while (j < line.length && (line[j].isLetterOrDigit() || line[j] == '_')) j++
            return j
        }
        while (j < line.length && (line[j].isDigit() || line[j] == '_')) j++
        if (j < line.length && line[j] == '.' && j + 1 < line.length && line[j + 1].isDigit()) {
            j++
            while (j < line.length && (line[j].isDigit() || line[j] == '_')) j++
        }
        if (j < line.length && (line[j] == 'e' || line[j] == 'E')) {
            var k = j + 1
            if (k < line.length && (line[k] == '+' || line[k] == '-')) k++
            if (k < line.length && line[k].isDigit()) {
                j = k + 1
                while (j < line.length && line[j].isDigit()) j++
            }
        }
        // 常见数字后缀（f / L / u / ul / ll）
        while (j < line.length && line[j] in "uUlLfFdDhH") j++
        return j
    }

    private fun nextNonWs(line: String, from: Int): Int {
        var i = from
        while (i < line.length && line[i].isWhitespace()) i++
        return i
    }

    // ------------------------------------------------------------------ keyword tables

    private val C_KEYWORDS = setOf(
        "auto", "break", "case", "const", "continue", "default", "do", "else", "enum", "extern",
        "for", "goto", "if", "inline", "register", "restrict", "return", "sizeof", "static", "struct",
        "switch", "typedef", "union", "unsigned", "volatile", "while", "_Alignas", "_Alignof",
        "_Atomic", "_Bool", "_Complex", "_Generic", "_Imaginary", "_Noreturn", "_Static_assert",
        "_Thread_local", "NULL", "true", "false"
    )
    private val C_TYPES = setOf(
        "char", "double", "float", "int", "long", "short", "signed", "void", "size_t", "ssize_t",
        "ptrdiff_t", "intptr_t", "uintptr_t", "int8_t", "int16_t", "int32_t", "int64_t",
        "uint8_t", "uint16_t", "uint32_t", "uint64_t", "FILE", "bool"
    )
    private val CPP_KEYWORDS = C_KEYWORDS + setOf(
        "class", "namespace", "template", "typename", "public", "private", "protected", "virtual",
        "override", "final", "new", "delete", "this", "throw", "try", "catch", "using", "friend",
        "operator", "explicit", "constexpr", "consteval", "constinit", "noexcept", "nullptr",
        "static_cast", "dynamic_cast", "const_cast", "reinterpret_cast", "decltype", "mutable",
        "export", "co_await", "co_return", "co_yield", "concept", "requires", "alignas", "alignof",
        "thread_local", "typeid"
    )
    private val CPP_TYPES = C_TYPES + setOf(
        "bool", "wchar_t", "char8_t", "char16_t", "char32_t", "string", "wstring", "vector", "map",
        "set", "unordered_map", "unordered_set", "shared_ptr", "unique_ptr", "weak_ptr", "optional",
        "variant", "pair", "tuple", "array", "deque", "list", "queue", "stack", "atomic", "mutex"
    )
    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "break", "case", "catch", "class", "const", "continue", "default", "do",
        "else", "enum", "extends", "final", "finally", "for", "goto", "if", "implements", "import",
        "instanceof", "interface", "native", "new", "package", "private", "protected", "public",
        "return", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws",
        "transient", "try", "volatile", "while", "var", "record", "sealed", "permits", "yield", "true",
        "false", "null"
    )
    private val JAVA_TYPES = setOf(
        "boolean", "byte", "char", "double", "float", "int", "long", "short", "void", "String",
        "Object", "Integer", "Long", "Double", "Float", "Boolean", "Character", "Byte", "Short",
        "List", "Map", "Set", "ArrayList", "HashMap", "HashSet", "StringBuilder", "Exception",
        "RuntimeException", "Thread", "Runnable", "System", "Math", "Override"
    )
    private val KOTLIN_KEYWORDS = setOf(
        "package", "import", "class", "interface", "object", "fun", "val", "var", "if", "else", "when",
        "for", "while", "do", "return", "break", "continue", "try", "catch", "finally", "throw", "is",
        "in", "as", "by", "constructor", "init", "this", "super", "override", "open", "abstract",
        "sealed", "data", "enum", "annotation", "companion", "lateinit", "const", "suspend", "inline",
        "noinline", "crossinline", "reified", "tailrec", "operator", "infix", "vararg", "internal",
        "private", "protected", "public", "typealias", "where", "out", "true", "false", "null"
    )
    private val KOTLIN_TYPES = setOf(
        "Int", "Long", "Double", "Float", "Boolean", "String", "Char", "Unit", "Any", "Nothing",
        "List", "MutableList", "Map", "MutableMap", "Set", "MutableSet", "Array", "Byte", "Short",
        "Pair", "Triple", "Sequence", "Result", "Flow", "StateFlow", "Job", "Scope", "Throwable"
    )
    private val JS_KEYWORDS = setOf(
        "var", "let", "const", "function", "return", "if", "else", "for", "while", "do", "switch",
        "case", "break", "continue", "new", "delete", "typeof", "instanceof", "in", "of", "class",
        "extends", "super", "this", "import", "export", "from", "default", "async", "await", "yield",
        "try", "catch", "finally", "throw", "void", "static", "get", "set", "interface", "type",
        "enum", "implements", "public", "private", "protected", "readonly", "declare", "namespace",
        "as", "true", "false", "null", "undefined"
    )
    private val JS_TYPES = setOf(
        "Array", "Object", "String", "Number", "Boolean", "Promise", "Map", "Set", "Date", "RegExp",
        "Error", "Symbol", "BigInt", "JSON", "Math", "console", "window", "document"
    )
    private val PY_KEYWORDS = setOf(
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif",
        "else", "except", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda",
        "nonlocal", "not", "or", "pass", "raise", "return", "try", "while", "with", "yield", "match",
        "case", "True", "False", "None", "self"
    )
    private val PY_TYPES = setOf(
        "int", "str", "float", "bool", "list", "dict", "set", "tuple", "bytes", "object", "print",
        "range", "len", "open", "enumerate", "zip", "map", "filter", "sum", "min", "max", "abs",
        "sorted", "reversed", "isinstance", "issubclass", "Exception", "ValueError", "TypeError", "list"
    )
    private val SHELL_KEYWORDS = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "until", "do", "done", "case", "esac",
        "in", "function", "select", "time", "return", "exit", "export", "local", "readonly", "declare",
        "unset", "shift", "source", "alias", "unalias", "echo", "printf", "cd", "pwd", "read", "test",
        "set", "trap", "eval", "exec", "true", "false"
    )
    private val SQL_KEYWORDS = setOf(
        "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create",
        "table", "drop", "alter", "add", "column", "index", "view", "join", "inner", "left", "right",
        "full", "outer", "cross", "on", "group", "by", "order", "having", "limit", "offset", "union",
        "all", "distinct", "as", "and", "or", "not", "null", "is", "in", "between", "like", "exists",
        "case", "when", "then", "else", "end", "primary", "key", "foreign", "references", "default",
        "unique", "check", "constraint", "asc", "desc", "if", "replace", "truncate", "explain", "with"
    )
    private val SQL_TYPES = setOf(
        "int", "integer", "bigint", "smallint", "tinyint", "varchar", "char", "text", "longtext",
        "date", "datetime", "timestamp", "time", "decimal", "numeric", "float", "double", "boolean",
        "bool", "blob", "json"
    )
    private val INI_BOOLS = setOf("true", "false", "yes", "no", "on", "off", "null", "none")
    private val ASM_DIRECTIVES = setOf(
        ".globl", ".global", ".section", ".text", ".data", ".bss", ".align", ".type", ".size",
        ".asciz", ".ascii", ".byte", ".word", ".long", ".quad", ".equ", ".set", ".org", ".end",
        "section", "global", "extern", "bits", "org", "db", "dw", "dd", "dq", "resb", "resw", "resd",
        "equ", "macro", "endm", "proc", "endp", "segment", "ends"
    )
    private val ASM_REGISTERS = setOf(
        "rax", "rbx", "rcx", "rdx", "rsi", "rdi", "rbp", "rsp", "r8", "r9", "r10", "r11", "r12",
        "r13", "r14", "r15", "eax", "ebx", "ecx", "edx", "esi", "edi", "ebp", "esp", "ax", "bx",
        "cx", "dx", "al", "bl", "cl", "dl", "ah", "bh", "ch", "dh", "r0", "r1", "r2", "r3", "r4",
        "r5", "r6", "r7", "r8", "r9", "r10", "r11", "r12", "sp", "lr", "pc", "x0", "x1", "x2", "x3",
        "x4", "x5", "x6", "x7", "x8", "x9", "x29", "x30", "w0", "w1", "w2", "w3", "w4", "w5",
        "w6", "w7", "w8", "w9", "zero", "ra", "gp", "tp", "a0", "a1", "a2", "a3", "a4", "a5", "a6", "a7"
    )
    private val CMAKE_KEYWORDS = setOf(
        "cmake_minimum_required", "project", "set", "unset", "option", "if", "elseif", "else", "endif",
        "foreach", "endforeach", "while", "endwhile", "function", "endfunction", "macro", "endmacro",
        "include", "add_executable", "add_library", "add_subdirectory", "target_link_libraries",
        "target_include_directories", "target_compile_options", "target_compile_definitions",
        "target_sources", "find_package", "find_library", "find_path", "install", "message", "return",
        "file", "execute_process", "configure_file", "string", "list", "math", "enable_testing",
        "add_test", "set_target_properties", "set_property", "get_filename_component"
    )
}