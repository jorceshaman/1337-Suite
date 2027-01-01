package com.danielsapps.suite1337.ui.explorer.viewers

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLanguage
import com.danielsapps.suite1337.core.explorer.texteditor.NotepadLexerAndFoldingEngine
import com.danielsapps.suite1337.core.explorer.texteditor.StyleMark
import com.danielsapps.suite1337.core.explorer.texteditor.SyntaxTokenKind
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

    fun toNotepadLanguage(): NotepadLanguage = when (this) {
        PLAIN -> NotepadLanguage.PLAIN
        LOG -> NotepadLanguage.LOG
        JSON -> NotepadLanguage.JSON
        XML_HTML -> NotepadLanguage.XML
        MARKDOWN -> NotepadLanguage.MARKDOWN
        KOTLIN_JAVA -> NotepadLanguage.KOTLIN
        PYTHON -> NotepadLanguage.PYTHON
        SHELL -> NotepadLanguage.SHELL_BASH
        INI_YAML -> NotepadLanguage.INI_CONF
    }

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
    val infoHighlight: Color,
    val debugHighlight: Color,
    val diffAddHighlight: Color,
    val diffDelHighlight: Color,
    val diffHeaderHighlight: Color,
    val matchBackground: Color,
    val activeMatchBackground: Color,
    val braceMatchBackground: Color,
    val rainbowCsvColors: List<Color>,
    val styleMarkColors: List<Color>
) {
    fun colorForStyleMarkSlot(slot: Int): Color =
        styleMarkColors.getOrElse((slot - 1).coerceIn(0, styleMarkColors.lastIndex)) { matchBackground }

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
                infoHighlight = Color(0xFF6AAB73),
                debugHighlight = Color(0xFF9E9E9E),
                diffAddHighlight = Color(0xFF5EC269),
                diffDelHighlight = Color(0xFFF75464),
                diffHeaderHighlight = Color(0xFF56A8F5),
                matchBackground = Color(0x55F2C94C),
                activeMatchBackground = Color(0xAAF2994A),
                braceMatchBackground = Color(0x664FC3F7),
                rainbowCsvColors = listOf(
                    Color(0xFF81D4FA), Color(0xFFA5D6A7), Color(0xFFFFE082), Color(0xFFCE93D8),
                    Color(0xFFFFAB91), Color(0xFF80CBC4), Color(0xFFF48FB1), Color(0xFFC5E1A5)
                ),
                styleMarkColors = listOf(
                    Color(0x66FFEB3B), Color(0x6600E5FF), Color(0x6676FF03),
                    Color(0x66FF80AB), Color(0x66FF9100)
                )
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
                infoHighlight = Color(0xFF2E7D32),
                debugHighlight = Color(0xFF616161),
                diffAddHighlight = Color(0xFF1B5E20),
                diffDelHighlight = Color(0xFFB71C1C),
                diffHeaderHighlight = Color(0xFF0D47A1),
                matchBackground = Color(0x66FFE082),
                activeMatchBackground = Color(0xCCFFB74D),
                braceMatchBackground = Color(0x5529B6F6),
                rainbowCsvColors = listOf(
                    Color(0xFF0277BD), Color(0xFF2E7D32), Color(0xFFE65100), Color(0xFF6A1B9A),
                    Color(0xFFD84315), Color(0xFF00695C), Color(0xFFAD1457), Color(0xFF558B2F)
                ),
                styleMarkColors = listOf(
                    Color(0x88FFF59D), Color(0x8880DEEA), Color(0x88CCFF90),
                    Color(0x88F8BBD0), Color(0x88FFCC80)
                )
            )
        }
    }
}

/**
 * Viewport line-level syntax highlighter backed by the 46-language [NotepadLexerAndFoldingEngine],
 * Rainbow CSV/TSV columns, 5-color Style Marking, search hit highlights, and brace/tag pairs.
 */
object SyntaxHighlighter {

    fun highlightLine(
        line: String,
        language: CodeLanguage,
        palette: SyntaxPalette,
        highlightMatches: List<IntRange> = emptyList(),
        activeMatchRange: IntRange? = null
    ): AnnotatedString = highlightNotepadLine(
        line = line,
        language = language.toNotepadLanguage(),
        palette = palette,
        lineStartOffset = 0,
        highlightMatches = highlightMatches,
        activeMatchRange = activeMatchRange,
        styleMarks = emptyList(),
        braceHighlightRanges = emptyList()
    )

    fun highlightNotepadLine(
        line: String,
        language: NotepadLanguage,
        palette: SyntaxPalette,
        lineStartOffset: Int = 0,
        highlightMatches: List<IntRange> = emptyList(),
        activeMatchRange: IntRange? = null,
        styleMarks: List<StyleMark> = emptyList(),
        braceHighlightRanges: List<IntRange> = emptyList()
    ): AnnotatedString {
        if (line.isEmpty()) return AnnotatedString("")
        val capped = if (line.length > 4096) line.substring(0, 4096) else line
        val tokens = NotepadLexerAndFoldingEngine.tokenizeLine(capped, language)

        return buildAnnotatedString {
            append(capped)
            addStyle(SpanStyle(color = palette.defaultText), 0, capped.length)

            for (tok in tokens) {
                val s = tok.start.coerceIn(0, capped.length)
                val e = tok.endExclusive.coerceIn(s, capped.length)
                if (e <= s) continue
                val style = when (tok.kind) {
                    SyntaxTokenKind.KEYWORD -> SpanStyle(color = palette.keyword, fontWeight = FontWeight.Medium)
                    SyntaxTokenKind.STRING -> SpanStyle(color = palette.stringLiteral)
                    SyntaxTokenKind.NUMBER -> SpanStyle(color = palette.numberLiteral)
                    SyntaxTokenKind.COMMENT -> SpanStyle(color = palette.comment, fontStyle = FontStyle.Italic)
                    SyntaxTokenKind.TYPE_OR_KEY -> SpanStyle(color = palette.typeOrKey, fontWeight = FontWeight.Medium)
                    SyntaxTokenKind.TAG_OR_ANNOTATION -> SpanStyle(color = palette.punctuationOrTag, fontWeight = FontWeight.SemiBold)
                    SyntaxTokenKind.ERROR -> SpanStyle(color = palette.errorHighlight, fontWeight = FontWeight.Medium)
                    SyntaxTokenKind.WARN -> SpanStyle(color = palette.warnHighlight)
                    SyntaxTokenKind.INFO -> SpanStyle(color = palette.infoHighlight)
                    SyntaxTokenKind.DEBUG -> SpanStyle(color = palette.debugHighlight)
                    SyntaxTokenKind.DIFF_ADD -> SpanStyle(color = palette.diffAddHighlight)
                    SyntaxTokenKind.DIFF_DEL -> SpanStyle(color = palette.diffDelHighlight)
                    SyntaxTokenKind.DIFF_HEADER -> SpanStyle(color = palette.diffHeaderHighlight, fontWeight = FontWeight.SemiBold)
                    SyntaxTokenKind.CSV_COL_0 -> SpanStyle(color = palette.rainbowCsvColors[0])
                    SyntaxTokenKind.CSV_COL_1 -> SpanStyle(color = palette.rainbowCsvColors[1])
                    SyntaxTokenKind.CSV_COL_2 -> SpanStyle(color = palette.rainbowCsvColors[2])
                    SyntaxTokenKind.CSV_COL_3 -> SpanStyle(color = palette.rainbowCsvColors[3])
                    SyntaxTokenKind.CSV_COL_4 -> SpanStyle(color = palette.rainbowCsvColors[4])
                    SyntaxTokenKind.CSV_COL_5 -> SpanStyle(color = palette.rainbowCsvColors[5])
                    SyntaxTokenKind.CSV_COL_6 -> SpanStyle(color = palette.rainbowCsvColors[6])
                    SyntaxTokenKind.CSV_COL_7 -> SpanStyle(color = palette.rainbowCsvColors[7])
                }
                addStyle(style, s, e)
            }

            for (mark in styleMarks) {
                val relS = (mark.startOffset - lineStartOffset).coerceIn(0, capped.length)
                val relE = (mark.endOffset - lineStartOffset).coerceIn(relS, capped.length)
                if (relE > relS) {
                    addStyle(SpanStyle(background = palette.colorForStyleMarkSlot(mark.slot)), relS, relE)
                }
            }

            for (br in braceHighlightRanges) {
                val s = br.first.coerceIn(0, capped.length)
                val e = (br.last + 1).coerceIn(s, capped.length)
                if (e > s) {
                    addStyle(SpanStyle(background = palette.braceMatchBackground, fontWeight = FontWeight.Bold), s, e)
                }
            }

            for (range in highlightMatches) {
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
