package com.danielsapps.suite1337.ui.explorer.viewers

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.danielsapps.suite1337.R
import java.util.Locale

enum class CodeLanguage(
    val label: String,
    @param:StringRes @get:StringRes val labelRes: Int
) {
    PLAIN("Plain Text", R.string.doc_lang_plain),
    LOG("Log", R.string.doc_lang_log),
    JSON("JSON", R.string.doc_lang_json),
    XML_HTML("XML / HTML", R.string.doc_lang_xml_html),
    MARKDOWN("Markdown", R.string.doc_lang_markdown),
    KOTLIN_JAVA("Kotlin / Java", R.string.doc_lang_kotlin_java),
    PYTHON("Python", R.string.doc_lang_python),
    SHELL("Shell", R.string.doc_lang_shell),
    INI_YAML("INI / Config", R.string.doc_lang_ini_yaml);

    val isCodeMode: Boolean
        get() = this != PLAIN && this != MARKDOWN

    companion object {
        fun fromFileName(fileName: String): CodeLanguage {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            return when (ext) {
                "json", "geojson" -> JSON
                "xml", "html", "htm", "svg", "xhtml" -> XML_HTML
                "md", "markdown" -> MARKDOWN
                "kt", "kts", "java", "gradle" -> KOTLIN_JAVA
                "py", "pyw" -> PYTHON
                "sh", "bash", "zsh", "bat", "cmd" -> SHELL
                "ini", "conf", "cfg", "properties", "yaml", "yml", "toml", "env" -> INI_YAML
                "log" -> LOG
                else -> PLAIN
            }
        }
    }
}

data class SyntaxPalette(
    val defaultText: Color,
    val keyword: Color,
    val stringLiteral: Color,
    val numberLiteral: Color,
    val comment: Color,
    val typeOrKey: Color,
    val punctuationOrTag: Color,
    val errorHighlight: Color,
    val warnHighlight: Color,
    val matchBackground: Color,
    val activeMatchBackground: Color
) {
    companion object {
        fun forDarkTheme(isDark: Boolean, defaultText: Color): SyntaxPalette = if (isDark) {
            SyntaxPalette(
                defaultText = defaultText,
                keyword = Color(0xFFCF8E6D),
                stringLiteral = Color(0xFF6AAB73),
                numberLiteral = Color(0xFF2AACB8),
                comment = Color(0xFF7A7E85),
                typeOrKey = Color(0xFF56A8F5),
                punctuationOrTag = Color(0xFFD5B778),
                errorHighlight = Color(0xFFF75464),
                warnHighlight = Color(0xFFE0BB65),
                matchBackground = Color(0x55F2C94C),
                activeMatchBackground = Color(0xAAF2994A)
            )
        } else {
            SyntaxPalette(
                defaultText = defaultText,
                keyword = Color(0xFF0033B3),
                stringLiteral = Color(0xFF067D17),
                numberLiteral = Color(0xFF1750EB),
                comment = Color(0xFF8C8C8C),
                typeOrKey = Color(0xFF871094),
                punctuationOrTag = Color(0xFF9E5A00),
                errorHighlight = Color(0xFFC62828),
                warnHighlight = Color(0xFFEF6C00),
                matchBackground = Color(0x66FFE082),
                activeMatchBackground = Color(0xCCFFB74D)
            )
        }
    }
}

/**
 * Lightweight, zero-allocation-per-file line-level syntax highlighter designed strictly
 * for visible rows in [TextCodeEditorScreen].
 */
object SyntaxHighlighter {

    private val KOTLIN_KEYWORDS = Regex(
        "\\b(package|import|class|interface|object|data|sealed|enum|fun|val|var|override|private|public|protected|internal|open|abstract|suspend|inline|return|if|else|when|for|while|do|try|catch|finally|throw|break|continue|in|is|as|true|false|null|this|super|companion|by|init|where|typealias)\\b"
    )
    private val PYTHON_KEYWORDS = Regex(
        "\\b(def|class|import|from|as|return|if|elif|else|for|while|break|continue|try|except|finally|raise|with|yield|lambda|pass|async|await|True|False|None|and|or|not|in|is|global|nonlocal)\\b"
    )
    private val SHELL_KEYWORDS = Regex(
        "\\b(if|then|else|elif|fi|for|do|done|while|until|case|esac|in|function|return|exit|export|local|readonly|set|unset|echo|printf|cd|mkdir|rm|cp|mv|grep|awk|sed|cat|chmod|chown|true|false)\\b"
    )

    private val JSON_KEY_REGEX = Regex("\"(\\\\.|[^\"\\\\])*\"\\s*(?=:)")
    private val STRING_REGEX = Regex("\"(\\\\.|[^\"\\\\])*\"|'(\\\\.|[^'\\\\])*'")
    private val NUMBER_REGEX = Regex("\\b-?(?:0x[0-9a-fA-F]+|\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?)\\b")
    private val JSON_BOOL_NULL_REGEX = Regex("\\b(true|false|null)\\b")
    private val XML_TAG_REGEX = Regex("</?[A-Za-z_:][A-Za-z0-9_.:-]*|/?>")
    private val XML_ATTR_REGEX = Regex("\\b[A-Za-z_:][A-Za-z0-9_.:-]*(?=\\s*=)")
    private val LOG_ERROR_REGEX = Regex("\\b(ERROR|FATAL|EXCEPTION|CRASH|FAIL|FAILED|CRITICAL)\\b|\\sE/")
    private val LOG_WARN_REGEX = Regex("\\b(WARN|WARNING)\\b|\\sW/")

    fun highlightLine(
        line: String,
        language: CodeLanguage,
        palette: SyntaxPalette,
        highlightMatches: List<IntRange> = emptyList(),
        activeMatchRange: IntRange? = null
    ): AnnotatedString {
        if (line.isEmpty()) return AnnotatedString("")
        // Bound highlighting length per line segment for responsiveness on huge lines
        val capped = if (line.length > 4096) line.substring(0, 4096) else line

        return buildAnnotatedString {
            append(capped)
            addStyle(SpanStyle(color = palette.defaultText), 0, capped.length)

            when (language) {
                CodeLanguage.JSON -> {
                    NUMBER_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.numberLiteral), it.range.first, it.range.last + 1)
                    }
                    JSON_BOOL_NULL_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold), it.range.first, it.range.last + 1)
                    }
                    STRING_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                    }
                    JSON_KEY_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.typeOrKey, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                }

                CodeLanguage.XML_HTML -> {
                    val commentIdx = capped.indexOf("<!--")
                    if (commentIdx >= 0) {
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), commentIdx, capped.length)
                    } else {
                        XML_TAG_REGEX.findAll(capped).forEach {
                            addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold), it.range.first, it.range.last + 1)
                        }
                        XML_ATTR_REGEX.findAll(capped).forEach {
                            addStyle(SpanStyle(color = palette.typeOrKey), it.range.first, it.range.last + 1)
                        }
                        STRING_REGEX.findAll(capped).forEach {
                            addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                        }
                    }
                }

                CodeLanguage.MARKDOWN -> {
                    val trimmed = capped.trimStart()
                    when {
                        trimmed.startsWith("#") ->
                            addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Bold), 0, capped.length)
                        trimmed.startsWith("```") || trimmed.startsWith(">") ->
                            addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), 0, capped.length)
                        trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                            addStyle(SpanStyle(color = palette.typeOrKey), 0, (capped.indexOf(trimmed.first()) + 2).coerceAtMost(capped.length))
                    }
                    Regex("`[^`]+`").findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                    }
                }

                CodeLanguage.KOTLIN_JAVA -> {
                    NUMBER_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.numberLiteral), it.range.first, it.range.last + 1)
                    }
                    KOTLIN_KEYWORDS.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                    Regex("@[A-Za-z_][A-Za-z0-9_]*").findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.punctuationOrTag), it.range.first, it.range.last + 1)
                    }
                    STRING_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                    }
                    val lineComment = capped.indexOf("//")
                    if (lineComment >= 0) {
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), lineComment, capped.length)
                    }
                }

                CodeLanguage.PYTHON -> {
                    NUMBER_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.numberLiteral), it.range.first, it.range.last + 1)
                    }
                    PYTHON_KEYWORDS.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                    STRING_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                    }
                    val hashIdx = capped.indexOf('#')
                    if (hashIdx >= 0) {
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), hashIdx, capped.length)
                    }
                }

                CodeLanguage.SHELL -> {
                    SHELL_KEYWORDS.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium), it.range.first, it.range.last + 1)
                    }
                    Regex("\\$\\{?[A-Za-z_][A-Za-z0-9_]*\\}?").findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.typeOrKey), it.range.first, it.range.last + 1)
                    }
                    STRING_REGEX.findAll(capped).forEach {
                        addStyle(SpanStyle(color = palette.stringLiteral), it.range.first, it.range.last + 1)
                    }
                    val hashIdx = capped.indexOf('#')
                    if (hashIdx >= 0 && !capped.trimStart().startsWith("#!")) {
                        addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), hashIdx, capped.length)
                    } else if (capped.trimStart().startsWith("#!")) {
                        addStyle(SpanStyle(color = palette.punctuationOrTag, fontWeight = FontWeight.SemiBold), 0, capped.length)
                    }
                }

                CodeLanguage.INI_YAML -> {
                    val trimmed = capped.trimStart()
                    when {
                        trimmed.startsWith("#") || trimmed.startsWith(";") ->
                            addStyle(SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic), 0, capped.length)
                        trimmed.startsWith("[") && trimmed.endsWith("]") ->
                            addStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.Bold), 0, capped.length)
                        else -> {
                            val sep = capped.indexOfFirst { it == '=' || it == ':' }
                            if (sep > 0) {
                                addStyle(SpanStyle(color = palette.typeOrKey, fontWeight = FontWeight.Medium), 0, sep)
                                addStyle(SpanStyle(color = palette.stringLiteral), sep + 1, capped.length)
                            }
                        }
                    }
                }

                CodeLanguage.LOG -> {
                    when {
                        LOG_ERROR_REGEX.containsMatchIn(capped) ->
                            addStyle(SpanStyle(color = palette.errorHighlight, fontWeight = FontWeight.Medium), 0, capped.length)
                        LOG_WARN_REGEX.containsMatchIn(capped) ->
                            addStyle(SpanStyle(color = palette.warnHighlight), 0, capped.length)
                        else -> {
                            NUMBER_REGEX.findAll(capped).forEach {
                                addStyle(SpanStyle(color = palette.numberLiteral), it.range.first, it.range.last + 1)
                            }
                        }
                    }
                }

                CodeLanguage.PLAIN -> Unit
            }

            highlightMatches.forEach { range ->
                val s = range.first.coerceIn(0, capped.length)
                val e = (range.last + 1).coerceIn(s, capped.length)
                if (e > s) {
                    val bg = if (activeMatchRange == range) palette.activeMatchBackground else palette.matchBackground
                    addStyle(SpanStyle(background = bg), s, e)
                }
            }
        }
    }
}
