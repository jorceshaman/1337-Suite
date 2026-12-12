package com.danielsapps.suite1337.core.documents.rich

import java.util.Locale

data class RichInlineStyle(
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
    val code: Boolean = false,
    val superscript: Boolean = false,
    val subscript: Boolean = false
)

data class RichTextRun(
    val text: String,
    val style: RichInlineStyle = RichInlineStyle(),
    val href: String? = null,
    val wikiTarget: String? = null,
    val footnoteId: String? = null,
    val inlineMath: String? = null
)

enum class RichTableAlignment {
    START,
    CENTER,
    END
}

data class RichTableCell(
    val runs: List<RichTextRun>,
    val rowSpan: Int = 1,
    val colSpan: Int = 1,
    val isHeader: Boolean = false,
    val alignment: RichTableAlignment = RichTableAlignment.START
) {
    val plainText: String get() = runs.joinToString("") { it.text }
}

data class RichListItem(
    val runs: List<RichTextRun>,
    val children: List<RichListItem> = emptyList(),
    val checked: Boolean? = null,
    val sourceLineIndex: Int? = null
) {
    val plainText: String get() = runs.joinToString("") { it.text }
}

data class RichFootnoteDef(
    val id: String,
    val label: String,
    val blocks: List<RichDocumentBlock>
)

sealed interface RichDocumentBlock {
    data class Heading(
        val level: Int,
        val runs: List<RichTextRun>,
        val anchorId: String? = null
    ) : RichDocumentBlock

    data class Paragraph(
        val runs: List<RichTextRun>
    ) : RichDocumentBlock

    data class BlockQuote(
        val blocks: List<RichDocumentBlock>
    ) : RichDocumentBlock

    data class CodeBlock(
        val code: String,
        val language: String = ""
    ) : RichDocumentBlock

    data class ListBlock(
        val ordered: Boolean,
        val startNumber: Int = 1,
        val items: List<RichListItem>
    ) : RichDocumentBlock

    data class TableBlock(
        val headers: List<RichTableCell> = emptyList(),
        val rows: List<List<RichTableCell>> = emptyList(),
        val alignments: List<RichTableAlignment> = emptyList(),
        val caption: String? = null
    ) : RichDocumentBlock

    data class ImageBlock(
        val imageRef: String,
        val altText: String = "",
        val caption: String? = null,
        val inlineBytes: ByteArray? = null
    ) : RichDocumentBlock {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageBlock) return false
            return imageRef == other.imageRef &&
                altText == other.altText &&
                caption == other.caption &&
                ((inlineBytes == null && other.inlineBytes == null) ||
                    (inlineBytes != null && other.inlineBytes != null && inlineBytes.contentEquals(other.inlineBytes)))
        }

        override fun hashCode(): Int {
            var result = imageRef.hashCode()
            result = 31 * result + altText.hashCode()
            result = 31 * result + (caption?.hashCode() ?: 0)
            result = 31 * result + (inlineBytes?.contentHashCode() ?: 0)
            return result
        }
    }

    data class MathBlock(
        val expression: String,
        val isMathMl: Boolean = false
    ) : RichDocumentBlock

    data object ThematicBreak : RichDocumentBlock

    data class CalloutBlock(
        val kind: String,
        val title: String,
        val blocks: List<RichDocumentBlock>
    ) : RichDocumentBlock
}

data class RichDocumentChapter(
    val id: String,
    val title: String,
    val blocks: List<RichDocumentBlock>,
    val footnotes: Map<String, RichFootnoteDef> = emptyMap()
) {
    fun plainText(): String = buildString {
        blocks.forEach { appendBlockText(it, this) }
    }.trim()

    private fun appendBlockText(block: RichDocumentBlock, out: StringBuilder) {
        when (block) {
            is RichDocumentBlock.Heading -> out.append(block.runs.joinToString("") { it.text }).append('\n')
            is RichDocumentBlock.Paragraph -> out.append(block.runs.joinToString("") { it.text }).append('\n')
            is RichDocumentBlock.CodeBlock -> out.append(block.code).append('\n')
            is RichDocumentBlock.MathBlock -> out.append(RichMathFormatter.format(block.expression, block.isMathMl)).append('\n')
            is RichDocumentBlock.BlockQuote -> block.blocks.forEach { appendBlockText(it, out) }
            is RichDocumentBlock.CalloutBlock -> {
                out.append(block.title).append('\n')
                block.blocks.forEach { appendBlockText(it, out) }
            }
            is RichDocumentBlock.ListBlock -> {
                fun walk(items: List<RichListItem>) {
                    items.forEach {
                        out.append(it.plainText).append('\n')
                        walk(it.children)
                    }
                }
                walk(block.items)
            }
            is RichDocumentBlock.TableBlock -> {
                if (block.headers.isNotEmpty()) {
                    out.append(block.headers.joinToString(" | ") { it.plainText }).append('\n')
                }
                block.rows.forEach { row ->
                    out.append(row.joinToString(" | ") { it.plainText }).append('\n')
                }
            }
            is RichDocumentBlock.ImageBlock -> {
                if (block.altText.isNotBlank()) out.append(block.altText).append('\n')
                if (!block.caption.isNullOrBlank()) out.append(block.caption).append('\n')
            }
            RichDocumentBlock.ThematicBreak -> out.append("---\n")
        }
    }
}

data class RichDocumentBook(
    val title: String,
    val author: String = "",
    val language: String = "",
    val chapters: List<RichDocumentChapter>,
    val embeddedImages: Map<String, ByteArray> = emptyMap(),
    val coverImageBytes: ByteArray? = null,
    val formatLabel: String = "EPUB"
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RichDocumentBook) return false
        return title == other.title &&
            author == other.author &&
            language == other.language &&
            chapters == other.chapters &&
            formatLabel == other.formatLabel
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + author.hashCode()
        result = 31 * result + language.hashCode()
        result = 31 * result + chapters.hashCode()
        result = 31 * result + formatLabel.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin readable LaTeX and MathML formatter converting common mathematical constructs
 * (`\frac`, `\sqrt`, `^{...}`, `_{...}`, Greek symbols, operators, `<mfrac>`, `<msup>`,
 * `<msub>`, `<msqrt>`) into crisp Unicode mathematical notation rendered in LTR.
 */
object RichMathFormatter {

    private val SUPERSCRIPT_MAP = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'y' to 'ʸ', 'a' to 'ᵃ',
        'b' to 'ᵇ', 'c' to 'ᶜ', 'd' to 'ᵈ', 'k' to 'ᵏ', 'm' to 'ᵐ'
    )

    private val SUBSCRIPT_MAP = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ',
        'k' to 'ₖ', 'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ',
        'p' to 'ₚ', 'r' to 'ᵣ', 's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ',
        'v' to 'ᵥ', 'x' to 'ₓ'
    )

    private val LATEX_COMMANDS = linkedMapOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
        "\\theta" to "θ", "\\vartheta" to "ϑ", "\\iota" to "ι", "\\kappa" to "κ",
        "\\lambda" to "λ", "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ",
        "\\pi" to "π", "\\rho" to "ρ", "\\sigma" to "σ", "\\tau" to "τ",
        "\\upsilon" to "υ", "\\phi" to "φ", "\\varphi" to "ϕ", "\\chi" to "χ",
        "\\psi" to "ψ", "\\omega" to "ω",
        "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
        "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Phi" to "Φ",
        "\\Psi" to "Ψ", "\\Omega" to "Ω",
        "\\sum" to "∑", "\\prod" to "∏", "\\int" to "∫", "\\oint" to "∮",
        "\\partial" to "∂", "\\nabla" to "∇", "\\infty" to "∞",
        "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
        "\\neq" to "≠", "\\ne" to "≠", "\\approx" to "≈", "\\equiv" to "≡",
        "\\sim" to "∼", "\\propto" to "∝",
        "\\pm" to "±", "\\mp" to "∓", "\\times" to "×", "\\cdot" to "·", "\\div" to "÷",
        "\\rightarrow" to "→", "\\to" to "→", "\\leftarrow" to "←",
        "\\leftrightarrow" to "↔", "\\Rightarrow" to "⇒", "\\Leftrightarrow" to "⇔",
        "\\in" to "∈", "\\notin" to "∉", "\\subset" to "⊂", "\\subseteq" to "⊆",
        "\\cup" to "∪", "\\cap" to "∩", "\\forall" to "∀", "\\exists" to "∃",
        "\\emptyset" to "∅", "\\degree" to "°", "\\dots" to "…", "\\ldots" to "…",
        "\\cdots" to "⋯", "\\quad" to "  ", "\\qquad" to "    ",
        "\\left" to "", "\\right" to "", "\\," to " ", "\\;" to " ", "\\!" to ""
    )

    fun format(expression: String, isMathMl: Boolean = false): String {
        val trimmed = expression.trim()
        if (trimmed.isEmpty()) return ""
        return if (isMathMl || trimmed.contains("<m:") || trimmed.contains("<math") ||
            trimmed.contains("<mfrac") || trimmed.contains("<msup") || trimmed.contains("<msub")
        ) {
            formatMathMl(trimmed)
        } else {
            formatLatex(trimmed)
        }
    }

    fun formatLatex(raw: String): String {
        var s = raw.trim()
        // Expand \frac{num}{den} and \sqrt{x} iteratively (depth-bounded)
        repeat(8) {
            val replacedFrac = replaceBinaryCommand(s, "\\frac") { a, b -> "($a)/($b)" }
            val replacedSqrt = replaceUnaryCommand(replacedFrac, "\\sqrt") { a -> "√($a)" }
            val replacedText = replaceUnaryCommand(replacedSqrt, "\\text") { a -> a }
            val replacedRm = replaceUnaryCommand(replacedText, "\\mathrm") { a -> a }
            if (replacedRm == s) return@repeat
            s = replacedRm
        }
        // Replace commands (longer keys first to avoid \le eating \leftarrow)
        for ((cmd, sym) in LATEX_COMMANDS.entries.sortedByDescending { it.key.length }) {
            s = s.replace(cmd, sym)
        }
        // Convert ^{...} and _{...} and single-char ^x / _x
        s = replaceScript(s, '^', SUPERSCRIPT_MAP)
        s = replaceScript(s, '_', SUBSCRIPT_MAP)
        // Strip remaining formatting braces
        s = s.replace("{", "").replace("}", "")
        return s.replace(Regex("\\s+"), " ").trim()
    }

    fun formatMathMl(raw: String): String {
        var s = raw
            .replace(Regex("</?m:", RegexOption.IGNORE_CASE), "<")
            .replace(Regex("</?math[^>]*>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<annotation[^>]*>.*?</annotation>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), "")
        // Handle simple nested structures iteratively
        val fracRx = Regex("<mfrac>\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*</mfrac>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val supRx = Regex("<msup>\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*</msup>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val subRx = Regex("<msub>\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*(?:<mrow>(.*?)</mrow>|<[^>]+>(.*?)</[^>]+>)\\s*</msub>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val sqrtRx = Regex("<msqrt>(.*?)</msqrt>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        repeat(6) {
            val prev = s
            s = fracRx.replace(s) { m ->
                val num = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
                val den = (m.groupValues[3].ifEmpty { m.groupValues[4] }).trim()
                "($num)/($den)"
            }
            s = supRx.replace(s) { m ->
                val base = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
                val exp = stripTags(m.groupValues[3].ifEmpty { m.groupValues[4] }).trim()
                "$base${toScript(exp, SUPERSCRIPT_MAP, "^")}"
            }
            s = subRx.replace(s) { m ->
                val base = (m.groupValues[1].ifEmpty { m.groupValues[2] }).trim()
                val sub = stripTags(m.groupValues[3].ifEmpty { m.groupValues[4] }).trim()
                "$base${toScript(sub, SUBSCRIPT_MAP, "_")}"
            }
            s = sqrtRx.replace(s) { m -> "√(${stripTags(m.groupValues[1]).trim()})" }
            if (s == prev) return@repeat
        }
        return decodeSimpleEntities(stripTags(s)).replace(Regex("\\s+"), " ").trim()
    }

    private fun stripTags(s: String): String = s.replace(Regex("<[^>]+>"), "")

    private fun decodeSimpleEntities(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#x2212;", "−")
        .replace("&minus;", "−")
        .replace("&times;", "×")
        .replace("&pi;", "π")
        .replace("&nbsp;", " ")

    private fun replaceUnaryCommand(input: String, command: String, transform: (String) -> String): String {
        val idx = input.indexOf(command)
        if (idx < 0) return input
        var cursor = idx + command.length
        while (cursor < input.length && input[cursor].isWhitespace()) cursor++
        if (cursor >= input.length || input[cursor] != '{') return input
        val (arg, next) = readBalancedBraces(input, cursor) ?: return input
        return input.substring(0, idx) + transform(arg) + input.substring(next)
    }

    private fun replaceBinaryCommand(input: String, command: String, transform: (String, String) -> String): String {
        val idx = input.indexOf(command)
        if (idx < 0) return input
        var cursor = idx + command.length
        while (cursor < input.length && input[cursor].isWhitespace()) cursor++
        if (cursor >= input.length || input[cursor] != '{') return input
        val (first, afterFirst) = readBalancedBraces(input, cursor) ?: return input
        var c2 = afterFirst
        while (c2 < input.length && input[c2].isWhitespace()) c2++
        if (c2 >= input.length || input[c2] != '{') return input
        val (second, afterSecond) = readBalancedBraces(input, c2) ?: return input
        return input.substring(0, idx) + transform(first, second) + input.substring(afterSecond)
    }

    private fun readBalancedBraces(input: String, openIdx: Int): Pair<String, Int>? {
        var depth = 0
        for (i in openIdx until input.length) {
            when (input[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return input.substring(openIdx + 1, i) to (i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun replaceScript(input: String, marker: Char, map: Map<Char, Char>): String {
        val out = StringBuilder(input.length)
        var i = 0
        val prefix = if (marker == '^') "^" else "_"
        while (i < input.length) {
            if (input[i] == marker && i + 1 < input.length) {
                if (input[i + 1] == '{') {
                    val pair = readBalancedBraces(input, i + 1)
                    if (pair != null) {
                        out.append(toScript(pair.first.trim(), map, prefix))
                        i = pair.second
                        continue
                    }
                } else {
                    val ch = input[i + 1]
                    val mapped = map[ch]
                    if (mapped != null) {
                        out.append(mapped)
                        i += 2
                        continue
                    }
                }
            }
            out.append(input[i])
            i++
        }
        return out.toString()
    }

    private fun toScript(content: String, map: Map<Char, Char>, fallbackPrefix: String): String {
        if (content.isEmpty()) return ""
        val allMapped = content.all { it in map }
        return if (allMapped) {
            buildString(content.length) { content.forEach { append(map.getValue(it)) } }
        } else {
            "$fallbackPrefix($content)"
        }
    }

    fun normalizeAnchor(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9\\s_-]"), "").replace(Regex("\\s+"), "-")
}
