package com.danielsapps.suite1337.core.explorer.texteditor

import java.util.Locale

enum class FoldKind {
    NONE,
    BRACES,
    INDENT,
    XML_TAG,
    MARKDOWN_HEADING,
    INI_SECTION
}

enum class NotepadLanguage(
    val id: String,
    val displayName: String,
    val extensions: Set<String>,
    val lineComment: String? = null,
    val blockComment: Pair<String, String>? = null,
    val foldKind: FoldKind = FoldKind.BRACES,
    val isCodeMode: Boolean = true
) {
    PLAIN("plain", "Plain Text", setOf("txt", "text", "out"), isCodeMode = false, foldKind = FoldKind.NONE),
    KOTLIN("kotlin", "Kotlin", setOf("kt", "kts"), "//", "/*" to "*/"),
    JAVA("java", "Java", setOf("java"), "//", "/*" to "*/"),
    PYTHON("python", "Python", setOf("py", "pyw", "pyi"), "#", foldKind = FoldKind.INDENT),
    JAVASCRIPT("javascript", "JavaScript", setOf("js", "mjs", "cjs", "jsx"), "//", "/*" to "*/"),
    TYPESCRIPT("typescript", "TypeScript", setOf("ts", "mts", "cts", "tsx"), "//", "/*" to "*/"),
    RUST("rust", "Rust", setOf("rs"), "//", "/*" to "*/"),
    GO("go", "Go", setOf("go"), "//", "/*" to "*/"),
    C("c", "C", setOf("c", "h"), "//", "/*" to "*/"),
    CPP("cpp", "C++", setOf("cpp", "cc", "cxx", "hpp", "hh", "hxx"), "//", "/*" to "*/"),
    CSHARP("csharp", "C#", setOf("cs", "csx"), "//", "/*" to "*/"),
    SWIFT("swift", "Swift", setOf("swift"), "//", "/*" to "*/"),
    DART("dart", "Dart", setOf("dart"), "//", "/*" to "*/"),
    RUBY("ruby", "Ruby", setOf("rb", "rake", "gemspec"), "#", foldKind = FoldKind.INDENT),
    PHP("php", "PHP", setOf("php", "phtml"), "//", "/*" to "*/"),
    LUA("lua", "Lua", setOf("lua"), "--", "--[[" to "]]", foldKind = FoldKind.NONE),
    PERL("perl", "Perl", setOf("pl", "pm"), "#"),
    R_LANG("r", "R", setOf("r", "rmd"), "#"),
    SCALA("scala", "Scala", setOf("scala", "sc"), "//", "/*" to "*/"),
    GROOVY("groovy", "Groovy", setOf("groovy", "gvy"), "//", "/*" to "*/"),
    SHELL_BASH("shell", "Shell / Bash", setOf("sh", "bash", "zsh", "fish", "ksh"), "#", foldKind = FoldKind.NONE),
    POWERSHELL("powershell", "PowerShell", setOf("ps1", "psm1", "psd1"), "#", "<#" to "#>"),
    BATCH("batch", "Batch", setOf("bat", "cmd"), "REM ", foldKind = FoldKind.NONE),
    SQL("sql", "SQL", setOf("sql", "sqlite", "ddl", "dml"), "--", "/*" to "*/", foldKind = FoldKind.NONE),
    JSON("json", "JSON", setOf("json", "geojson", "har", "webmanifest"), foldKind = FoldKind.BRACES),
    JSON5("json5", "JSON5 / JSONC", setOf("json5", "jsonc"), "//", "/*" to "*/"),
    XML("xml", "XML", setOf("xml", "xsd", "xslt", "plist", "resx", "xaml", "pom"), blockComment = "<!--" to "-->", foldKind = FoldKind.XML_TAG),
    HTML("html", "HTML", setOf("html", "htm", "xhtml"), blockComment = "<!--" to "-->", foldKind = FoldKind.XML_TAG),
    SVG("svg", "SVG", setOf("svg"), blockComment = "<!--" to "-->", foldKind = FoldKind.XML_TAG),
    CSS("css", "CSS", setOf("css"), blockComment = "/*" to "*/"),
    SCSS("scss", "SCSS / Less", setOf("scss", "sass", "less"), "//", "/*" to "*/"),
    YAML("yaml", "YAML", setOf("yaml", "yml"), "#", foldKind = FoldKind.INDENT),
    TOML("toml", "TOML", setOf("toml"), "#", foldKind = FoldKind.INI_SECTION),
    INI_CONF("ini", "INI / Conf", setOf("ini", "conf", "cfg", "env", "editorconfig"), "#", foldKind = FoldKind.INI_SECTION),
    PROPERTIES("properties", "Properties", setOf("properties"), "#", foldKind = FoldKind.NONE),
    MARKDOWN("markdown", "Markdown", setOf("md", "markdown", "mdx"), blockComment = "<!--" to "-->", foldKind = FoldKind.MARKDOWN_HEADING, isCodeMode = false),
    DOCKERFILE("dockerfile", "Dockerfile", setOf("dockerfile"), "#", foldKind = FoldKind.NONE),
    MAKEFILE("makefile", "Makefile", setOf("mk", "mak", "makefile"), "#", foldKind = FoldKind.NONE),
    GRADLE("gradle", "Gradle", setOf("gradle"), "//", "/*" to "*/"),
    SMALI("smali", "Smali", setOf("smali"), "#", foldKind = FoldKind.NONE),
    DIFF_PATCH("diff", "Diff / Patch", setOf("diff", "patch"), foldKind = FoldKind.NONE),
    GCODE("gcode", "3D G-code", setOf("gcode", "gco", "g", "nc", "ngc"), ";", foldKind = FoldKind.NONE),
    SUBTITLES("subtitles", "Subtitles", setOf("srt", "vtt", "lrc", "ass", "ssa"), foldKind = FoldKind.NONE),
    LOG("log", "Log", setOf("log", "logcat"), foldKind = FoldKind.NONE),
    CSV("csv", "CSV (Rainbow)", setOf("csv"), foldKind = FoldKind.NONE),
    TSV("tsv", "TSV (Rainbow)", setOf("tsv", "tab"), foldKind = FoldKind.NONE);

    val isDelimitedTable: Boolean get() = this == CSV || this == TSV
    val delimiterChar: Char get() = if (this == TSV) '\t' else ','

    companion object {
        fun fromFileName(fileName: String): NotepadLanguage {
            val base = fileName.substringAfterLast('/').substringAfterLast('\\')
            val lower = base.lowercase(Locale.US)
            if (lower == "dockerfile" || lower.startsWith("dockerfile.")) return DOCKERFILE
            if (lower == "makefile" || lower == "gnumakefile") return MAKEFILE
            if (lower == "cmakelists.txt") return SHELL_BASH
            if (lower == "build.gradle" || lower == "settings.gradle") return GRADLE
            val ext = lower.substringAfterLast('.', "")
            if (ext.isEmpty()) return PLAIN
            return entries.firstOrNull { ext in it.extensions } ?: PLAIN
        }

        fun fromId(id: String?): NotepadLanguage =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) || it.name.equals(id?.trim(), ignoreCase = true) }
                ?: PLAIN
    }
}

enum class SyntaxTokenKind {
    KEYWORD,
    STRING,
    NUMBER,
    COMMENT,
    TYPE_OR_KEY,
    TAG_OR_ANNOTATION,
    ERROR,
    WARN,
    INFO,
    DEBUG,
    DIFF_ADD,
    DIFF_DEL,
    DIFF_HEADER,
    CSV_COL_0,
    CSV_COL_1,
    CSV_COL_2,
    CSV_COL_3,
    CSV_COL_4,
    CSV_COL_5,
    CSV_COL_6,
    CSV_COL_7
}

data class SyntaxTokenSpan(
    val start: Int,
    val endExclusive: Int,
    val kind: SyntaxTokenKind
)

data class VisibleWhitespaceLine(
    val text: String,
    val eolBadge: String?
)

data class PairMatchResult(
    val openOffset: Int,
    val openLength: Int,
    val closeOffset: Int,
    val closeLength: Int
)

data class FoldRegion(
    val startLine: Int,
    val endLine: Int,
    val level: Int
)

data class NotepadOutlineItem(
    val lineIndex: Int,
    val label: String,
    val kind: String,
    val depth: Int
)

/**
 * Pure-Kotlin 46-language fast viewport lexer, Rainbow CSV/TSV parser, whitespace glyph formatter,
 * brace/XML-tag matcher, gutter code folding engine, and function/heading outline extractor.
 */
object NotepadLexerAndFoldingEngine {

    private const val MAX_LEX_LINE_LEN = 4_096

    private val C_LIKE_KEYWORDS = Regex(
        "\\b(package|import|class|interface|object|data|sealed|enum|struct|trait|impl|fn|func|function|def|fun|val|var|let|const|mut|pub|override|private|public|protected|internal|static|final|open|abstract|async|await|suspend|inline|export|default|extends|implements|return|if|else|when|switch|case|match|for|while|do|loop|try|catch|finally|throw|throws|break|continue|in|is|as|new|true|false|null|nil|none|undefined|this|super|self|companion|by|init|where|typealias|namespace|using|void|int|long|float|double|bool|boolean|string|char|byte|short|auto)\\b"
    )
    private val PYTHON_KEYWORDS = Regex(
        "\\b(def|class|import|from|as|return|if|elif|else|for|while|break|continue|try|except|finally|raise|with|yield|lambda|pass|async|await|True|False|None|and|or|not|in|is|global|nonlocal|match|case)\\b"
    )
    private val SHELL_KEYWORDS = Regex(
        "\\b(if|then|else|elif|fi|for|do|done|while|until|case|esac|in|function|return|exit|export|local|readonly|set|unset|echo|printf|cd|mkdir|rm|cp|mv|grep|awk|sed|cat|chmod|chown|true|false|param|begin|process|end|foreach|try|catch|finally)\\b"
    )
    private val SQL_KEYWORDS = Regex(
        "\\b(SELECT|FROM|WHERE|JOIN|INNER|LEFT|RIGHT|FULL|OUTER|CROSS|ON|GROUP|BY|ORDER|ASC|DESC|HAVING|LIMIT|OFFSET|INSERT|INTO|VALUES|UPDATE|SET|DELETE|CREATE|ALTER|DROP|TABLE|INDEX|VIEW|PRIMARY|KEY|FOREIGN|REFERENCES|NOT|NULL|DEFAULT|UNIQUE|AND|OR|IN|IS|LIKE|BETWEEN|AS|DISTINCT|UNION|ALL|CASE|WHEN|THEN|ELSE|END|EXISTS|COUNT|SUM|AVG|MIN|MAX|BEGIN|COMMIT|ROLLBACK|PRAGMA|VACUUM)\\b",
        RegexOption.IGNORE_CASE
    )
    private val GCODE_CMD = Regex("\\b[GM]\\d{1,3}(?:\\.\\d+)?\\b")
    private val GCODE_AXIS = Regex("\\b[XYZEFSIJKRPT][-+]?\\d+(?:\\.\\d+)?")
    private val SUB_TIMESTAMP = Regex("\\d{1,2}:\\d{2}(?::\\d{2}[.,]\\d{2,3}|\\.\\d{2,3})?")
    private val STRING_REGEX = Regex("\"(\\\\.|[^\"\\\\])*\"|'(\\\\.|[^'\\\\])*'|`[^`]*`")
    private val NUMBER_REGEX = Regex("\\b-?(?:0x[0-9a-fA-F_]+|0b[01_]+|\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\b")
    private val JSON_KEY_REGEX = Regex("\"(\\\\.|[^\"\\\\])*\"\\s*(?=:)")
    private val JSON_BOOL_NULL = Regex("\\b(true|false|null)\\b")
    private val XML_TAG_REGEX = Regex("</?[A-Za-z_:][A-Za-z0-9_.:-]*|/?>")
    private val XML_ATTR_REGEX = Regex("\\b[A-Za-z_:][A-Za-z0-9_.:-]*(?=\\s*=)")
    private val ANNOTATION_REGEX = Regex("@[A-Za-z_][A-Za-z0-9_]*")
    private val VAR_REGEX = Regex("\\$\\{?[A-Za-z_][A-Za-z0-9_]*\\}?")
    private val LOG_ERROR = Regex("\\b(ERROR|FATAL|EXCEPTION|CRASH|CRITICAL|SEVERE|FAIL|FAILED)\\b|\\sE/")
    private val LOG_WARN = Regex("\\b(WARN|WARNING)\\b|\\sW/")
    private val LOG_INFO = Regex("\\b(INFO)\\b|\\sI/")
    private val LOG_DEBUG = Regex("\\b(DEBUG|TRACE|VERBOSE)\\b|\\s[DV]/")
    private val SMALI_DIRECTIVE = Regex("^\\s*\\.[a-z-]+")
    private val CSV_KINDS = arrayOf(
        SyntaxTokenKind.CSV_COL_0, SyntaxTokenKind.CSV_COL_1, SyntaxTokenKind.CSV_COL_2, SyntaxTokenKind.CSV_COL_3,
        SyntaxTokenKind.CSV_COL_4, SyntaxTokenKind.CSV_COL_5, SyntaxTokenKind.CSV_COL_6, SyntaxTokenKind.CSV_COL_7
    )

    fun tokenizeLine(line: String, language: NotepadLanguage): List<SyntaxTokenSpan> {
        if (line.isEmpty() || language == NotepadLanguage.PLAIN) return emptyList()
        val capped = if (line.length > MAX_LEX_LINE_LEN) line.substring(0, MAX_LEX_LINE_LEN) else line
        if (language.isDelimitedTable) return tokenizeDelimitedLine(capped, language.delimiterChar)

        val out = ArrayList<SyntaxTokenSpan>()
        fun emitAll(regex: Regex, kind: SyntaxTokenKind) {
            regex.findAll(capped).forEach { m ->
                out.add(SyntaxTokenSpan(m.range.first, m.range.last + 1, kind))
            }
        }

        when (language) {
            NotepadLanguage.JSON, NotepadLanguage.JSON5 -> {
                emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                emitAll(JSON_BOOL_NULL, SyntaxTokenKind.KEYWORD)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                emitAll(JSON_KEY_REGEX, SyntaxTokenKind.TYPE_OR_KEY)
                if (language == NotepadLanguage.JSON5) {
                    val cIdx = capped.indexOf("//")
                    if (cIdx >= 0) out.add(SyntaxTokenSpan(cIdx, capped.length, SyntaxTokenKind.COMMENT))
                }
            }
            NotepadLanguage.XML, NotepadLanguage.HTML, NotepadLanguage.SVG -> {
                val cIdx = capped.indexOf("<!--")
                if (cIdx >= 0) {
                    out.add(SyntaxTokenSpan(cIdx, capped.length, SyntaxTokenKind.COMMENT))
                } else {
                    emitAll(XML_TAG_REGEX, SyntaxTokenKind.KEYWORD)
                    emitAll(XML_ATTR_REGEX, SyntaxTokenKind.TYPE_OR_KEY)
                    emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                }
            }
            NotepadLanguage.MARKDOWN -> {
                val trimmed = capped.trimStart()
                when {
                    trimmed.startsWith("#") -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.KEYWORD))
                    trimmed.startsWith("```") || trimmed.startsWith(">") -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.COMMENT))
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> out.add(SyntaxTokenSpan(0, (capped.indexOf(trimmed.first()) + 2).coerceAtMost(capped.length), SyntaxTokenKind.TYPE_OR_KEY))
                }
                Regex("`[^`]+`").findAll(capped).forEach { out.add(SyntaxTokenSpan(it.range.first, it.range.last + 1, SyntaxTokenKind.STRING)) }
                Regex("\\[\\[[^\\]]+\\]\\]").findAll(capped).forEach { out.add(SyntaxTokenSpan(it.range.first, it.range.last + 1, SyntaxTokenKind.TAG_OR_ANNOTATION)) }
            }
            NotepadLanguage.GCODE -> {
                val semi = capped.indexOf(';')
                val codePart = if (semi >= 0) capped.substring(0, semi) else capped
                GCODE_CMD.findAll(codePart).forEach { out.add(SyntaxTokenSpan(it.range.first, it.range.last + 1, SyntaxTokenKind.KEYWORD)) }
                GCODE_AXIS.findAll(codePart).forEach { out.add(SyntaxTokenSpan(it.range.first, it.range.last + 1, SyntaxTokenKind.NUMBER)) }
                if (semi >= 0) out.add(SyntaxTokenSpan(semi, capped.length, SyntaxTokenKind.COMMENT))
            }
            NotepadLanguage.DIFF_PATCH -> {
                when {
                    capped.startsWith("+++") || capped.startsWith("---") || capped.startsWith("@@") || capped.startsWith("diff ") ->
                        out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.DIFF_HEADER))
                    capped.startsWith("+") -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.DIFF_ADD))
                    capped.startsWith("-") -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.DIFF_DEL))
                }
            }
            NotepadLanguage.SUBTITLES -> {
                emitAll(SUB_TIMESTAMP, SyntaxTokenKind.NUMBER)
                emitAll(XML_TAG_REGEX, SyntaxTokenKind.TAG_OR_ANNOTATION)
                if (capped.startsWith("[") && capped.contains("]")) {
                    out.add(SyntaxTokenSpan(0, capped.indexOf(']') + 1, SyntaxTokenKind.TYPE_OR_KEY))
                }
            }
            NotepadLanguage.LOG -> {
                when {
                    LOG_ERROR.containsMatchIn(capped) -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.ERROR))
                    LOG_WARN.containsMatchIn(capped) -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.WARN))
                    LOG_INFO.containsMatchIn(capped) -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.INFO))
                    LOG_DEBUG.containsMatchIn(capped) -> out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.DEBUG))
                    else -> emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                }
            }
            NotepadLanguage.SQL -> {
                emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                emitAll(SQL_KEYWORDS, SyntaxTokenKind.KEYWORD)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val dash = capped.indexOf("--")
                if (dash >= 0) out.add(SyntaxTokenSpan(dash, capped.length, SyntaxTokenKind.COMMENT))
            }
            NotepadLanguage.PYTHON, NotepadLanguage.RUBY, NotepadLanguage.PERL, NotepadLanguage.R_LANG -> {
                emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                emitAll(PYTHON_KEYWORDS, SyntaxTokenKind.KEYWORD)
                emitAll(ANNOTATION_REGEX, SyntaxTokenKind.TAG_OR_ANNOTATION)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val hash = capped.indexOf('#')
                if (hash >= 0) out.add(SyntaxTokenSpan(hash, capped.length, SyntaxTokenKind.COMMENT))
            }
            NotepadLanguage.SHELL_BASH, NotepadLanguage.POWERSHELL, NotepadLanguage.DOCKERFILE, NotepadLanguage.MAKEFILE -> {
                emitAll(SHELL_KEYWORDS, SyntaxTokenKind.KEYWORD)
                emitAll(VAR_REGEX, SyntaxTokenKind.TYPE_OR_KEY)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val hash = capped.indexOf('#')
                if (hash >= 0 && !capped.trimStart().startsWith("#!")) out.add(SyntaxTokenSpan(hash, capped.length, SyntaxTokenKind.COMMENT))
                else if (capped.trimStart().startsWith("#!")) out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.TAG_OR_ANNOTATION))
            }
            NotepadLanguage.INI_CONF, NotepadLanguage.YAML, NotepadLanguage.TOML, NotepadLanguage.PROPERTIES -> {
                val trimmed = capped.trimStart()
                when {
                    trimmed.startsWith("#") || trimmed.startsWith(";") ->
                        out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.COMMENT))
                    trimmed.startsWith("[") && trimmed.endsWith("]") ->
                        out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.KEYWORD))
                    else -> {
                        val sep = capped.indexOfFirst { it == '=' || it == ':' }
                        if (sep > 0) {
                            out.add(SyntaxTokenSpan(0, sep, SyntaxTokenKind.TYPE_OR_KEY))
                            out.add(SyntaxTokenSpan(sep + 1, capped.length, SyntaxTokenKind.STRING))
                        }
                    }
                }
            }
            NotepadLanguage.BATCH -> {
                val trimmed = capped.trimStart()
                if (trimmed.startsWith("REM ", ignoreCase = true) || trimmed.startsWith("::")) {
                    out.add(SyntaxTokenSpan(0, capped.length, SyntaxTokenKind.COMMENT))
                } else {
                    emitAll(Regex("%[A-Za-z0-9_]+%"), SyntaxTokenKind.TYPE_OR_KEY)
                    emitAll(SHELL_KEYWORDS, SyntaxTokenKind.KEYWORD)
                    emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                }
            }
            NotepadLanguage.SMALI -> {
                emitAll(SMALI_DIRECTIVE, SyntaxTokenKind.KEYWORD)
                emitAll(Regex("\\b[pv]\\d+\\b"), SyntaxTokenKind.NUMBER)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val hash = capped.indexOf('#')
                if (hash >= 0) out.add(SyntaxTokenSpan(hash, capped.length, SyntaxTokenKind.COMMENT))
            }
            NotepadLanguage.CSS, NotepadLanguage.SCSS -> {
                val sep = capped.indexOf(':')
                if (sep > 0 && capped.contains(';')) out.add(SyntaxTokenSpan(0, sep, SyntaxTokenKind.TYPE_OR_KEY))
                emitAll(Regex("#[0-9a-fA-F]{3,8}\\b"), SyntaxTokenKind.NUMBER)
                emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val cIdx = capped.indexOf("//")
                if (cIdx >= 0 && language == NotepadLanguage.SCSS) out.add(SyntaxTokenSpan(cIdx, capped.length, SyntaxTokenKind.COMMENT))
            }
            else -> {
                // C-like family: Kotlin, Java, JS, TS, Rust, Go, C, C++, C#, Swift, Dart, Scala, Groovy, PHP, Lua, Gradle
                emitAll(NUMBER_REGEX, SyntaxTokenKind.NUMBER)
                emitAll(C_LIKE_KEYWORDS, SyntaxTokenKind.KEYWORD)
                emitAll(ANNOTATION_REGEX, SyntaxTokenKind.TAG_OR_ANNOTATION)
                emitAll(STRING_REGEX, SyntaxTokenKind.STRING)
                val lc = language.lineComment
                if (!lc.isNullOrEmpty()) {
                    val cIdx = capped.indexOf(lc)
                    if (cIdx >= 0) out.add(SyntaxTokenSpan(cIdx, capped.length, SyntaxTokenKind.COMMENT))
                }
            }
        }
        return out
    }

    private fun tokenizeDelimitedLine(line: String, delimiter: Char): List<SyntaxTokenSpan> {
        val out = ArrayList<SyntaxTokenSpan>()
        var col = 0
        var start = 0
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '"') {
                if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                    i += 2
                    continue
                }
                inQuotes = !inQuotes
            } else if (c == delimiter && !inQuotes) {
                if (i > start) out.add(SyntaxTokenSpan(start, i, CSV_KINDS[col % CSV_KINDS.size]))
                col++
                start = i + 1
            }
            i++
        }
        if (line.length > start) {
            out.add(SyntaxTokenSpan(start, line.length, CSV_KINDS[col % CSV_KINDS.size]))
        }
        return out
    }

    fun parseDelimitedColumns(headerLine: String, delimiter: Char): List<String> {
        val cols = ArrayList<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < headerLine.length) {
            val c = headerLine[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < headerLine.length && headerLine[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == delimiter && !inQuotes -> {
                    cols.add(sb.toString().trim())
                    sb.setLength(0)
                }
                else -> sb.append(c)
            }
            i++
        }
        cols.add(sb.toString().trim())
        return cols
    }

    fun formatVisibleWhitespace(
        line: String,
        lineEnding: NotepadLineEnding,
        hasTrailingNewline: Boolean
    ): VisibleWhitespaceLine {
        val sb = StringBuilder(line.length)
        for (ch in line) {
            when (ch) {
                ' ' -> sb.append('·')
                '\t' -> sb.append('→')
                else -> sb.append(ch)
            }
        }
        return VisibleWhitespaceLine(
            text = sb.toString(),
            eolBadge = if (hasTrailingNewline) lineEnding.label else null
        )
    }

    fun findMatchingPair(
        buffer: PieceTableTextBuffer,
        caretOffset: Int,
        language: NotepadLanguage
    ): PairMatchResult? {
        val len = buffer.charLength
        if (len == 0) return null
        val text = buffer.exportAllText()
        val pos = caretOffset.coerceIn(0, text.lastIndex)
        val chAt = text[pos]
        val chPrev = if (pos > 0) text[pos - 1] else '\u0000'

        val openChars = "([{"
        val closeChars = ")]}"
        val checkPositions = listOf(pos to chAt, (pos - 1) to chPrev)
        for ((p, c) in checkPositions) {
            if (p < 0) continue
            val oi = openChars.indexOf(c)
            if (oi >= 0) {
                val closeChar = closeChars[oi]
                var depth = 0
                for (i in p until text.length) {
                    if (text[i] == c) depth++
                    else if (text[i] == closeChar) {
                        depth--
                        if (depth == 0) return PairMatchResult(p, 1, i, 1)
                    }
                }
            }
            val ci = closeChars.indexOf(c)
            if (ci >= 0) {
                val openChar = openChars[ci]
                var depth = 0
                for (i in p downTo 0) {
                    if (text[i] == c) depth++
                    else if (text[i] == openChar) {
                        depth--
                        if (depth == 0) return PairMatchResult(i, 1, p, 1)
                    }
                }
            }
        }
        if (language == NotepadLanguage.XML || language == NotepadLanguage.HTML || language == NotepadLanguage.SVG) {
            return findMatchingXmlTag(text, pos)
        }
        return null
    }

    private fun findMatchingXmlTag(text: String, pos: Int): PairMatchResult? {
        val tagRegex = Regex("<(/?)([A-Za-z_:][A-Za-z0-9_.:-]*)[^<>]*?(/?)>")
        val tags = tagRegex.findAll(text).toList()
        val activeIdx = tags.indexOfFirst { pos in it.range }.takeIf { it >= 0 } ?: return null
        val active = tags[activeIdx]
        val isClosing = active.groupValues[1] == "/"
        val isSelfClosing = active.groupValues[3] == "/"
        val tagName = active.groupValues[2]
        if (isSelfClosing) return null

        var depth = 0
        if (!isClosing) {
            for (i in activeIdx until tags.size) {
                val t = tags[i]
                if (t.groupValues[2] != tagName || t.groupValues[3] == "/") continue
                if (t.groupValues[1] == "/") depth-- else depth++
                if (depth == 0) {
                    return PairMatchResult(active.range.first, active.value.length, t.range.first, t.value.length)
                }
            }
        } else {
            for (i in activeIdx downTo 0) {
                val t = tags[i]
                if (t.groupValues[2] != tagName || t.groupValues[3] == "/") continue
                if (t.groupValues[1] == "/") depth++ else depth--
                if (depth == 0) {
                    return PairMatchResult(t.range.first, t.value.length, active.range.first, active.value.length)
                }
            }
        }
        return null
    }

    fun computeFoldRegions(buffer: PieceTableTextBuffer, language: NotepadLanguage): List<FoldRegion> {
        val count = buffer.lineCount.coerceAtMost(MAX_FOLD_SCAN_LINES)
        if (count < 2) return emptyList()
        return when (language.foldKind) {
            FoldKind.BRACES -> computeBraceFolds(buffer, count)
            FoldKind.INDENT -> computeIndentFolds(buffer, count)
            FoldKind.XML_TAG -> computeXmlFolds(buffer, count)
            FoldKind.MARKDOWN_HEADING -> computeMarkdownHeadingFolds(buffer, count)
            FoldKind.INI_SECTION -> computeIniSectionFolds(buffer, count)
            FoldKind.NONE -> emptyList()
        }
    }

    fun foldAll(regions: List<FoldRegion>): Set<Int> = regions.mapTo(LinkedHashSet()) { it.startLine }

    fun foldLevel(regions: List<FoldRegion>, level: Int): Set<Int> {
        val target = level.coerceIn(1, 5)
        return regions.filter { it.level >= target }.mapTo(LinkedHashSet()) { it.startLine }
    }

    fun computeVisibleLineMap(
        lineCount: Int,
        regions: List<FoldRegion>,
        foldedStartLines: Set<Int>
    ): IntArray {
        if (lineCount <= 0) return IntArray(0)
        if (foldedStartLines.isEmpty() || regions.isEmpty()) return IntArray(lineCount) { it }
        val activeRegions = regions.filter { it.startLine in foldedStartLines }.sortedBy { it.startLine }
        if (activeRegions.isEmpty()) return IntArray(lineCount) { it }
        val visible = ArrayList<Int>(lineCount)
        var line = 0
        var rIdx = 0
        while (line < lineCount) {
            visible.add(line)
            while (rIdx < activeRegions.size && activeRegions[rIdx].startLine < line) rIdx++
            if (rIdx < activeRegions.size && activeRegions[rIdx].startLine == line) {
                line = (activeRegions[rIdx].endLine + 1).coerceAtLeast(line + 1)
                rIdx++
            } else {
                line++
            }
        }
        return visible.toIntArray()
    }

    fun extractOutline(
        buffer: PieceTableTextBuffer,
        language: NotepadLanguage,
        maxItems: Int = 500
    ): List<NotepadOutlineItem> {
        val out = ArrayList<NotepadOutlineItem>()
        val count = buffer.lineCount.coerceAtMost(MAX_FOLD_SCAN_LINES)
        val fnRegex = Regex("^\\s*(?:(?:public|private|internal|protected|static|suspend|inline|export|async|pub|override|open|abstract)\\s+)*(fun|func|function|def|fn|class|interface|object|struct|enum|trait)\\s+([A-Za-z_][A-Za-z0-9_]*)")
        val mdHeading = Regex("^(#{1,6})\\s+(.+)$")
        val iniSection = Regex("^\\s*\\[([^\\]]+)\\]\\s*$")
        val sqlDdl = Regex("^\\s*CREATE\\s+(?:OR\\s+REPLACE\\s+)?(TABLE|VIEW|INDEX|TRIGGER|FUNCTION)\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?([A-Za-z0-9_.\"`]+)", RegexOption.IGNORE_CASE)
        val gcodeLayer = Regex("^\\s*;\\s*(LAYER[^\\r\\n]*)", RegexOption.IGNORE_CASE)
        val jsonTopKey = Regex("^\\s{0,2}\"([^\"]+)\"\\s*:")

        for (i in 0 until count) {
            if (out.size >= maxItems) break
            val line = buffer.getLine(i)
            when (language) {
                NotepadLanguage.MARKDOWN -> mdHeading.find(line)?.let {
                    out.add(NotepadOutlineItem(i, it.groupValues[2].trim(), "H${it.groupValues[1].length}", it.groupValues[1].length - 1))
                }
                NotepadLanguage.INI_CONF, NotepadLanguage.TOML -> iniSection.find(line)?.let {
                    out.add(NotepadOutlineItem(i, it.groupValues[1].trim(), "SECTION", 0))
                }
                NotepadLanguage.SQL -> sqlDdl.find(line)?.let {
                    out.add(NotepadOutlineItem(i, it.groupValues[2], it.groupValues[1].uppercase(Locale.US), 0))
                }
                NotepadLanguage.GCODE -> gcodeLayer.find(line)?.let {
                    out.add(NotepadOutlineItem(i, it.groupValues[1].trim(), "LAYER", 0))
                }
                NotepadLanguage.JSON, NotepadLanguage.JSON5 -> jsonTopKey.find(line)?.let {
                    out.add(NotepadOutlineItem(i, it.groupValues[1], "KEY", 0))
                }
                else -> fnRegex.find(line)?.let {
                    val indent = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0) / 4
                    out.add(NotepadOutlineItem(i, it.groupValues[2], it.groupValues[1].uppercase(Locale.US), indent.coerceAtMost(4)))
                }
            }
        }
        return out
    }

    private fun computeBraceFolds(buffer: PieceTableTextBuffer, count: Int): List<FoldRegion> {
        val stack = ArrayDeque<Pair<Int, Int>>()
        val regions = ArrayList<FoldRegion>()
        for (i in 0 until count) {
            val line = buffer.getLine(i)
            for (c in line) {
                if (c == '{') stack.addLast(i to (stack.size + 1))
                else if (c == '}' && stack.isNotEmpty()) {
                    val (start, level) = stack.removeLast()
                    if (i > start) regions.add(FoldRegion(start, i, level))
                }
            }
        }
        return regions.sortedBy { it.startLine }
    }

    private fun computeIndentFolds(buffer: PieceTableTextBuffer, count: Int): List<FoldRegion> {
        val regions = ArrayList<FoldRegion>()
        val stack = ArrayDeque<Pair<Int, Int>>() // line to indent
        for (i in 0 until count) {
            val line = buffer.getLine(i)
            if (line.isBlank()) continue
            val indent = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
            while (stack.isNotEmpty() && indent <= stack.last().second) {
                val (start, _) = stack.removeLast()
                var end = i - 1
                while (end > start && buffer.getLine(end).isBlank()) end--
                if (end > start) regions.add(FoldRegion(start, end, (stack.size + 1)))
            }
            if (line.trimEnd().endsWith(":")) stack.addLast(i to indent)
        }
        while (stack.isNotEmpty()) {
            val (start, _) = stack.removeLast()
            val end = count - 1
            if (end > start) regions.add(FoldRegion(start, end, (stack.size + 1)))
        }
        return regions.sortedBy { it.startLine }
    }

    private fun computeXmlFolds(buffer: PieceTableTextBuffer, count: Int): List<FoldRegion> {
        val stack = ArrayDeque<Triple<String, Int, Int>>()
        val regions = ArrayList<FoldRegion>()
        val tagRegex = Regex("<(/?)([A-Za-z_:][A-Za-z0-9_.:-]*)[^<>]*?(/?)>")
        for (i in 0 until count) {
            tagRegex.findAll(buffer.getLine(i)).forEach { m ->
                if (m.groupValues[3] == "/") return@forEach
                val name = m.groupValues[2]
                if (m.groupValues[1] != "/") {
                    stack.addLast(Triple(name, i, stack.size + 1))
                } else {
                    val idx = stack.indexOfLast { it.first == name }
                    if (idx >= 0) {
                        val (_, start, lvl) = stack.elementAt(idx)
                        repeat(stack.size - idx) { stack.removeLast() }
                        if (i > start) regions.add(FoldRegion(start, i, lvl))
                    }
                }
            }
        }
        return regions.sortedBy { it.startLine }
    }

    private fun computeMarkdownHeadingFolds(buffer: PieceTableTextBuffer, count: Int): List<FoldRegion> {
        val regex = Regex("^(#{1,6})\\s+")
        val stack = ArrayDeque<Pair<Int, Int>>() // startLine to heading level
        val regions = ArrayList<FoldRegion>()
        for (i in 0 until count) {
            val m = regex.find(buffer.getLine(i)) ?: continue
            val lvl = m.groupValues[1].length
            while (stack.isNotEmpty() && stack.last().second >= lvl) {
                val (start, sLvl) = stack.removeLast()
                if (i - 1 > start) regions.add(FoldRegion(start, i - 1, sLvl))
            }
            stack.addLast(i to lvl)
        }
        while (stack.isNotEmpty()) {
            val (start, sLvl) = stack.removeLast()
            if (count - 1 > start) regions.add(FoldRegion(start, count - 1, sLvl))
        }
        return regions.sortedBy { it.startLine }
    }

    private fun computeIniSectionFolds(buffer: PieceTableTextBuffer, count: Int): List<FoldRegion> {
        val secRegex = Regex("^\\s*\\[[^\\]]+\\]\\s*$")
        var start = -1
        val regions = ArrayList<FoldRegion>()
        for (i in 0 until count) {
            if (secRegex.matches(buffer.getLine(i))) {
                if (start >= 0 && i - 1 > start) regions.add(FoldRegion(start, i - 1, 1))
                start = i
            }
        }
        if (start >= 0 && count - 1 > start) regions.add(FoldRegion(start, count - 1, 1))
        return regions
    }

    private const val MAX_FOLD_SCAN_LINES = 20_000
}
