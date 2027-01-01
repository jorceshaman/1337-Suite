package com.danielsapps.suite1337.core.explorer.texteditor

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonArray
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonNull
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonPrimitive
import java.math.BigDecimal
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import kotlin.random.Random

enum class LineSortMode {
    LEXICOGRAPHICAL,
    NATURAL_INTEGER,
    DECIMAL_NUMERIC,
    LINE_LENGTH,
    RANDOM_SHUFFLE
}

enum class NotepadCaseMode {
    UPPERCASE,
    LOWERCASE,
    PROPER_CASE,
    SENTENCE_CASE,
    CAMEL_CASE,
    PASCAL_CASE,
    SNAKE_CASE,
    KEBAB_CASE,
    INVERT_CASE
}

data class JsonTreeNode(
    val key: String,
    val typeLabel: String,
    val preview: String,
    val children: List<JsonTreeNode> = emptyList()
)

data class XmlBalanceIssue(
    val line: Int,
    val message: String
)

data class XmlBalanceReport(
    val isBalanced: Boolean,
    val issues: List<XmlBalanceIssue>
)

/**
 * Pure-Kotlin Notepad++ Line, Blank, Sort, Indent, Comment, 9-Case Conversion, JSON/XML/SQL
 * formatter, JSONPath query, Base64/URL/HTML-Entity/Hex codec, and MD5/SHA-1/SHA-256 hash suite.
 */
object NotepadTextTransforms {

    // ---- Line Operations ----

    fun duplicateLineOrSelection(text: String, selected: Boolean): String =
        if (selected) text + text else "$text\n$text"

    fun moveLinesUp(lines: List<String>, startLine: Int, endLine: Int): Pair<List<String>, IntRange> {
        if (lines.isEmpty() || startLine <= 0 || startLine > endLine) return lines to (startLine..endLine)
        val mutable = lines.toMutableList()
        val above = mutable.removeAt(startLine - 1)
        mutable.add(endLine, above)
        return mutable to ((startLine - 1)..(endLine - 1))
    }

    fun moveLinesDown(lines: List<String>, startLine: Int, endLine: Int): Pair<List<String>, IntRange> {
        if (lines.isEmpty() || endLine >= lines.lastIndex || startLine > endLine) return lines to (startLine..endLine)
        val mutable = lines.toMutableList()
        val below = mutable.removeAt(endLine + 1)
        mutable.add(startLine, below)
        return mutable to ((startLine + 1)..(endLine + 1))
    }

    fun joinLines(text: String, separator: String = " "): String =
        splitLines(text).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(separator)

    fun splitLinesAtWidth(text: String, width: Int): String {
        val w = width.coerceAtLeast(8)
        return splitLines(text).flatMap { line ->
            if (line.length <= w) listOf(line)
            else {
                val out = ArrayList<String>()
                var remaining = line
                while (remaining.length > w) {
                    val splitAt = remaining.lastIndexOf(' ', w).takeIf { it > 0 } ?: w
                    out.add(remaining.substring(0, splitAt).trimEnd())
                    remaining = remaining.substring(splitAt).trimStart()
                }
                if (remaining.isNotEmpty()) out.add(remaining)
                out
            }
        }.joinToString("\n")
    }

    fun reverseLines(text: String): String = splitLines(text).reversed().joinToString("\n")

    fun sortLines(
        text: String,
        mode: LineSortMode,
        ascending: Boolean = true,
        caseSensitive: Boolean = false,
        random: Random = Random.Default
    ): String {
        val lines = splitLines(text)
        if (lines.size <= 1) return text
        if (mode == LineSortMode.RANDOM_SHUFFLE) return lines.shuffled(random).joinToString("\n")
        val comparator: Comparator<String> = when (mode) {
            LineSortMode.LEXICOGRAPHICAL -> Comparator { a, b ->
                a.compareTo(b, ignoreCase = !caseSensitive)
            }
            LineSortMode.NATURAL_INTEGER -> Comparator { a, b ->
                compareNaturalInteger(a, b, caseSensitive)
            }
            LineSortMode.DECIMAL_NUMERIC -> Comparator { a, b ->
                compareLeadingDecimal(a, b, caseSensitive)
            }
            LineSortMode.LINE_LENGTH -> compareBy<String> { it.length }
                .thenComparator { a, b -> a.compareTo(b, ignoreCase = !caseSensitive) }
            LineSortMode.RANDOM_SHUFFLE -> Comparator { _, _ -> 0 }
        }
        val sorted = if (ascending) lines.sortedWith(comparator) else lines.sortedWith(comparator.reversed())
        return sorted.joinToString("\n")
    }

    fun removeDuplicateLines(
        text: String,
        consecutiveOnly: Boolean,
        caseSensitive: Boolean = true
    ): String {
        val lines = splitLines(text)
        if (lines.size <= 1) return text
        val out = ArrayList<String>(lines.size)
        if (consecutiveOnly) {
            var prevKey: String? = null
            for (line in lines) {
                val key = if (caseSensitive) line else line.lowercase(Locale.ROOT)
                if (key != prevKey) {
                    out.add(line)
                    prevKey = key
                }
            }
        } else {
            val seen = HashSet<String>(lines.size)
            for (line in lines) {
                val key = if (caseSensitive) line else line.lowercase(Locale.ROOT)
                if (seen.add(key)) out.add(line)
            }
        }
        return out.joinToString("\n")
    }

    fun removeEmptyLines(text: String, includeBlankChars: Boolean): String =
        splitLines(text).filter { line ->
            if (includeBlankChars) line.isNotBlank() else line.isNotEmpty()
        }.joinToString("\n")

    // ---- Blank, Indent & Comment Operations ----

    fun indentLines(text: String, tabWidth: Int = 4, useTabs: Boolean = false): String {
        val pad = if (useTabs) "\t" else " ".repeat(tabWidth.coerceIn(1, 16))
        return splitLines(text).joinToString("\n") { pad + it }
    }

    fun unindentLines(text: String, tabWidth: Int = 4): String {
        val w = tabWidth.coerceIn(1, 16)
        return splitLines(text).joinToString("\n") { line ->
            when {
                line.startsWith('\t') -> line.substring(1)
                else -> {
                    var spaces = 0
                    while (spaces < w && spaces < line.length && line[spaces] == ' ') spaces++
                    line.substring(spaces)
                }
            }
        }
    }

    fun trimTrailingSpace(text: String): String =
        splitLines(text).joinToString("\n") { it.trimEnd(' ', '\t') }

    fun trimLeadingSpace(text: String): String =
        splitLines(text).joinToString("\n") { it.trimStart(' ', '\t') }

    fun trimBoth(text: String): String =
        splitLines(text).joinToString("\n") { it.trim(' ', '\t') }

    fun eolToSpace(text: String): String =
        NotepadEncodingEngine.normalizeToLf(text).replace('\n', ' ')

    fun removeUnnecessaryBlankAndEol(text: String): String =
        splitLines(text)
            .map { it.trim(' ', '\t').replace(Regex("[ \\t]+"), " ") }
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    fun tabsToSpaces(text: String, tabWidth: Int = 4): String {
        val spaces = " ".repeat(tabWidth.coerceIn(1, 16))
        return text.replace("\t", spaces)
    }

    fun spacesToTabs(text: String, tabWidth: Int = 4, leadingOnly: Boolean = true): String {
        val w = tabWidth.coerceIn(1, 16)
        val spaces = " ".repeat(w)
        return if (!leadingOnly) {
            text.replace(spaces, "\t")
        } else {
            splitLines(text).joinToString("\n") { line ->
                var idx = 0
                while (idx < line.length && line[idx] == ' ') idx++
                val tabCount = idx / w
                val remSpaces = idx % w
                "\t".repeat(tabCount) + " ".repeat(remSpaces) + line.substring(idx)
            }
        }
    }

    fun toggleLineComment(text: String, language: NotepadLanguage): String {
        val token = language.lineComment ?: return toggleBlockComment(text, language)
        val lines = splitLines(text)
        val nonBlank = lines.filter { it.isNotBlank() }
        val allCommented = nonBlank.isNotEmpty() && nonBlank.all { it.trimStart().startsWith(token) }
        return lines.joinToString("\n") { line ->
            if (line.isBlank()) {
                line
            } else if (allCommented) {
                val lead = line.indexOfFirst { !it.isWhitespace() }
                val after = line.substring(lead).removePrefix(token)
                val trimmed = if (after.startsWith(' ')) after.substring(1) else after
                line.substring(0, lead) + trimmed
            } else {
                val lead = line.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
                line.substring(0, lead) + token + (if (token.endsWith(' ')) "" else " ") + line.substring(lead)
            }
        }
    }

    fun toggleBlockComment(text: String, language: NotepadLanguage): String {
        val (open, close) = language.blockComment ?: ("/*" to "*/")
        val trimmed = text.trim()
        return if (trimmed.startsWith(open) && trimmed.endsWith(close) && trimmed.length >= open.length + close.length) {
            trimmed.removePrefix(open).removeSuffix(close).trim()
        } else {
            "$open $text $close"
        }
    }

    // ---- 9 Case Conversions ----

    fun convertCase(text: String, mode: NotepadCaseMode): String = when (mode) {
        NotepadCaseMode.UPPERCASE -> text.uppercase(Locale.ROOT)
        NotepadCaseMode.LOWERCASE -> text.lowercase(Locale.ROOT)
        NotepadCaseMode.PROPER_CASE -> toProperCase(text)
        NotepadCaseMode.SENTENCE_CASE -> toSentenceCase(text)
        NotepadCaseMode.CAMEL_CASE -> toCamelOrPascal(text, capitalizeFirst = false)
        NotepadCaseMode.PASCAL_CASE -> toCamelOrPascal(text, capitalizeFirst = true)
        NotepadCaseMode.SNAKE_CASE -> splitIdentifierWords(text).joinToString("_") { it.lowercase(Locale.ROOT) }
        NotepadCaseMode.KEBAB_CASE -> splitIdentifierWords(text).joinToString("-") { it.lowercase(Locale.ROOT) }
        NotepadCaseMode.INVERT_CASE -> buildString(text.length) {
            for (ch in text) {
                append(
                    when {
                        ch.isUpperCase() -> ch.lowercaseChar()
                        ch.isLowerCase() -> ch.uppercaseChar()
                        else -> ch
                    }
                )
            }
        }
    }

    // ---- JSON / XML / SQL / Codecs / Hashing ----

    fun prettyPrintJson(raw: String, indentSpaces: Int = 2): Result<String> = runCatching {
        val el = ImmichJson.parse(raw)
        formatJsonElement(el, indent = 0, step = indentSpaces.coerceIn(1, 8), sortKeys = false)
    }

    fun minifyJson(raw: String): Result<String> = runCatching {
        ImmichJson.stringify(ImmichJson.parse(raw))
    }

    fun sortJsonKeys(raw: String, indentSpaces: Int = 2): Result<String> = runCatching {
        val el = ImmichJson.parse(raw)
        formatJsonElement(el, indent = 0, step = indentSpaces.coerceIn(1, 8), sortKeys = true)
    }

    fun parseJsonTree(raw: String): Result<JsonTreeNode> = runCatching {
        buildJsonTree("$", ImmichJson.parse(raw))
    }

    fun queryJsonPath(raw: String, pathExpr: String): Result<List<String>> = runCatching {
        val root = ImmichJson.parse(raw)
        val tokens = parseJsonPathTokens(pathExpr.trim())
        var current = listOf(root)
        for (tok in tokens) {
            val next = ArrayList<ImmichJsonElement>()
            for (el in current) {
                when (tok) {
                    is PathToken.Key -> if (el is ImmichJsonObject) el[tok.name]?.let(next::add)
                    is PathToken.DeepKey -> collectDeepKeys(el, tok.name, next)
                    is PathToken.Index -> if (el is ImmichJsonArray) el.getOrNull(tok.idx)?.let(next::add)
                    PathToken.Wildcard -> when (el) {
                        is ImmichJsonArray -> next.addAll(el.elements)
                        is ImmichJsonObject -> next.addAll(el.fields.values)
                        else -> Unit
                    }
                }
            }
            current = next
        }
        current.map { formatJsonElement(it, 0, 2, sortKeys = false) }
    }

    fun prettyPrintXml(raw: String, indentSpaces: Int = 2): String {
        val step = " ".repeat(indentSpaces.coerceIn(1, 8))
        val tokens = Regex("(<[^>]+>|[^<]+)").findAll(raw).map { it.value }.toList()
        val out = StringBuilder(raw.length + 64)
        var depth = 0
        for (tok in tokens) {
            val trimmed = tok.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.startsWith("</")) {
                depth = (depth - 1).coerceAtLeast(0)
                out.append(step.repeat(depth)).append(trimmed).append('\n')
            } else if (trimmed.startsWith("<?") || trimmed.startsWith("<!") || trimmed.endsWith("/>")) {
                out.append(step.repeat(depth)).append(trimmed).append('\n')
            } else if (trimmed.startsWith("<")) {
                out.append(step.repeat(depth)).append(trimmed).append('\n')
                depth++
            } else {
                out.append(step.repeat(depth)).append(trimmed).append('\n')
            }
        }
        return out.toString().trimEnd('\n')
    }

    fun checkXmlTagBalance(raw: String): XmlBalanceReport {
        val voidHtml = setOf("br", "hr", "img", "input", "meta", "link", "area", "base", "col", "embed", "source", "track", "wbr")
        val stack = ArrayDeque<Pair<String, Int>>()
        val issues = ArrayList<XmlBalanceIssue>()
        val tagRegex = Regex("<!--.*?-->|<\\?.*?\\?>|<!.*?>|<(/?)([A-Za-z_:][A-Za-z0-9_.:-]*)[^<>]*?(/?)>", RegexOption.DOT_MATCHES_ALL)
        for (m in tagRegex.findAll(raw)) {
            val name = m.groupValues[2]
            if (name.isEmpty()) continue
            val isClose = m.groupValues[1] == "/"
            val selfClose = m.groupValues[3] == "/" || (!isClose && name.lowercase(Locale.US) in voidHtml)
            if (selfClose) continue
            val lineNum = raw.substring(0, m.range.first).count { it == '\n' } + 1
            if (!isClose) {
                stack.addLast(name to lineNum)
            } else {
                if (stack.isEmpty()) {
                    issues.add(XmlBalanceIssue(lineNum, "Unexpected closing tag </$name>"))
                } else if (stack.last().first == name) {
                    stack.removeLast()
                } else {
                    val expected = stack.last()
                    issues.add(XmlBalanceIssue(lineNum, "Mismatched </$name>, expected </${expected.first}> opened at line ${expected.second}"))
                    val matchIdx = stack.indexOfLast { it.first == name }
                    if (matchIdx >= 0) repeat(stack.size - matchIdx) { stack.removeLast() }
                }
            }
        }
        for ((unclosed, lineNum) in stack) {
            issues.add(XmlBalanceIssue(lineNum, "Unclosed tag <$unclosed>"))
        }
        return XmlBalanceReport(issues.isEmpty(), issues)
    }

    fun formatSql(raw: String): String {
        val breakKeywords = listOf(
            "LEFT OUTER JOIN", "RIGHT OUTER JOIN", "FULL OUTER JOIN", "INNER JOIN", "LEFT JOIN",
            "RIGHT JOIN", "CROSS JOIN", "GROUP BY", "ORDER BY", "UNION ALL", "INSERT INTO",
            "DELETE FROM", "SELECT", "FROM", "WHERE", "HAVING", "LIMIT", "OFFSET", "VALUES", "SET", "AND", "OR", "UNION", "JOIN"
        )
        var s = raw.replace(Regex("\\s+"), " ").trim()
        for (kw in breakKeywords) {
            val r = Regex("\\b${Regex.escape(kw)}\\b", RegexOption.IGNORE_CASE)
            s = r.replace(s) { "\n${kw.uppercase(Locale.US)}" }
        }
        return s.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    fun encodeBase64(text: String, urlSafe: Boolean = false): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return if (urlSafe) Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        else Base64.getEncoder().encodeToString(bytes)
    }

    fun decodeBase64(encoded: String, urlSafe: Boolean = false): Result<String> = runCatching {
        val clean = encoded.filterNot(Char::isWhitespace)
        val bytes = if (urlSafe) Base64.getUrlDecoder().decode(clean) else Base64.getDecoder().decode(clean)
        String(bytes, StandardCharsets.UTF_8)
    }

    fun encodeUrlPercent(text: String): String =
        URLEncoder.encode(text, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun decodeUrlPercent(encoded: String): Result<String> = runCatching {
        URLDecoder.decode(encoded, StandardCharsets.UTF_8.name())
    }

    fun encodeHtmlEntities(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    fun decodeHtmlEntities(text: String): String =
        Regex("&(#x[0-9a-fA-F]+|#\\d+|amp|lt|gt|quot|apos|nbsp);").replace(text) { m ->
            when (val ent = m.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                else -> when {
                    ent.startsWith("#x", ignoreCase = true) ->
                        ent.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
                    ent.startsWith("#") ->
                        ent.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
                    else -> m.value
                }
            }
        }

    fun asciiToHex(text: String, spaced: Boolean = true): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        return bytes.joinToString(if (spaced) " " else "") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    fun hexToAscii(hex: String): Result<String> = runCatching {
        val clean = hex.filterNot { it.isWhitespace() || it == ':' || it == '-' }
        require(clean.length % 2 == 0) { "Hex string must have an even number of digits." }
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        String(out, StandardCharsets.UTF_8)
    }

    fun computeHashHex(text: String, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        return md.digest(text.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { String.format(Locale.US, "%02x", it.toInt() and 0xFF) }
    }

    // ---- Helpers ----

    private fun splitLines(text: String): List<String> =
        NotepadEncodingEngine.normalizeToLf(text).split('\n')

    private val DECIMAL_PREFIX = Regex("^\\s*([-+]?\\d+(?:\\.\\d+)?)")
    private val NATURAL_TOKEN = Regex("(\\d+|\\D+)")

    private fun compareNaturalInteger(a: String, b: String, caseSensitive: Boolean): Int {
        val ta = NATURAL_TOKEN.findAll(a).map { it.value }.toList()
        val tb = NATURAL_TOKEN.findAll(b).map { it.value }.toList()
        val n = minOf(ta.size, tb.size)
        for (i in 0 until n) {
            val xa = ta[i]
            val xb = tb[i]
            val na = xa.toBigIntegerOrNull()
            val nb = xb.toBigIntegerOrNull()
            val cmp = if (na != null && nb != null) {
                na.compareTo(nb).let { if (it != 0) it else xa.length.compareTo(xb.length) }
            } else {
                xa.compareTo(xb, ignoreCase = !caseSensitive)
            }
            if (cmp != 0) return cmp
        }
        return ta.size.compareTo(tb.size)
    }

    private fun compareLeadingDecimal(a: String, b: String, caseSensitive: Boolean): Int {
        val da = DECIMAL_PREFIX.find(a)?.groupValues?.get(1)?.let { runCatching { BigDecimal(it) }.getOrNull() }
        val db = DECIMAL_PREFIX.find(b)?.groupValues?.get(1)?.let { runCatching { BigDecimal(it) }.getOrNull() }
        return when {
            da != null && db != null -> da.compareTo(db).let { if (it != 0) it else a.compareTo(b, ignoreCase = !caseSensitive) }
            da != null -> -1
            db != null -> 1
            else -> a.compareTo(b, ignoreCase = !caseSensitive)
        }
    }

    private fun toProperCase(text: String): String = buildString(text.length) {
        var newWord = true
        for (ch in text) {
            if (ch.isLetterOrDigit()) {
                append(if (newWord) ch.uppercaseChar() else ch.lowercaseChar())
                newWord = false
            } else {
                append(ch)
                newWord = true
            }
        }
    }

    private fun toSentenceCase(text: String): String = buildString(text.length) {
        var startOfSentence = true
        for (ch in text) {
            if (ch.isLetter()) {
                append(if (startOfSentence) ch.uppercaseChar() else ch.lowercaseChar())
                startOfSentence = false
            } else {
                append(ch)
                if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') startOfSentence = true
            }
        }
    }

    private fun splitIdentifierWords(text: String): List<String> =
        text.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .split(Regex("[\\s_\\-.]+"))
            .filter { it.isNotEmpty() }

    private fun toCamelOrPascal(text: String, capitalizeFirst: Boolean): String {
        val words = splitIdentifierWords(text)
        return words.mapIndexed { idx, w ->
            val lower = w.lowercase(Locale.ROOT)
            if (idx == 0 && !capitalizeFirst) lower
            else lower.replaceFirstChar { it.uppercaseChar() }
        }.joinToString("")
    }

    private fun formatJsonElement(el: ImmichJsonElement, indent: Int, step: Int, sortKeys: Boolean): String {
        val pad = " ".repeat(indent)
        val innerPad = " ".repeat(indent + step)
        return when (el) {
            is ImmichJsonNull -> "null"
            is ImmichJsonPrimitive -> if (el.isString) ImmichJson.stringify(el) else el.rawValue
            is ImmichJsonArray -> if (el.elements.isEmpty()) "[]" else {
                el.elements.joinToString(prefix = "[\n", postfix = "\n$pad]", separator = ",\n") {
                    innerPad + formatJsonElement(it, indent + step, step, sortKeys)
                }
            }
            is ImmichJsonObject -> if (el.fields.isEmpty()) "{}" else {
                val entries = if (sortKeys) el.fields.entries.sortedBy { it.key } else el.fields.entries
                entries.joinToString(prefix = "{\n", postfix = "\n$pad}", separator = ",\n") { (k, v) ->
                    "$innerPad${ImmichJson.stringify(ImmichJsonPrimitive(k, isString = true))}: ${formatJsonElement(v, indent + step, step, sortKeys)}"
                }
            }
        }
    }

    private fun buildJsonTree(key: String, el: ImmichJsonElement): JsonTreeNode = when (el) {
        is ImmichJsonNull -> JsonTreeNode(key, "null", "null")
        is ImmichJsonPrimitive -> JsonTreeNode(key, if (el.isString) "string" else "value", if (el.isString) "\"${el.rawValue}\"" else el.rawValue)
        is ImmichJsonArray -> JsonTreeNode(key, "array[${el.size}]", "${el.size} items", el.elements.mapIndexed { i, child -> buildJsonTree("[$i]", child) })
        is ImmichJsonObject -> JsonTreeNode(key, "object{${el.fields.size}}", "${el.fields.size} keys", el.fields.entries.map { (k, v) -> buildJsonTree(k, v) })
    }

    private sealed interface PathToken {
        data class Key(val name: String) : PathToken
        data class DeepKey(val name: String) : PathToken
        data class Index(val idx: Int) : PathToken
        data object Wildcard : PathToken
    }

    private fun parseJsonPathTokens(expr: String): List<PathToken> {
        val cleaned = expr.removePrefix("$")
        val tokens = ArrayList<PathToken>()
        val r = Regex("\\.\\.([A-Za-z0-9_$-]+)|\\.([A-Za-z0-9_$-]+)|\\[(\\d+|\\*|'[^']*'|\"[^\"]*\")\\]")
        for (m in r.findAll(cleaned)) {
            when {
                m.groupValues[1].isNotEmpty() -> tokens.add(PathToken.DeepKey(m.groupValues[1]))
                m.groupValues[2].isNotEmpty() -> tokens.add(PathToken.Key(m.groupValues[2]))
                m.groupValues[3] == "*" -> tokens.add(PathToken.Wildcard)
                m.groupValues[3].startsWith("'") || m.groupValues[3].startsWith("\"") ->
                    tokens.add(PathToken.Key(m.groupValues[3].drop(1).dropLast(1)))
                else -> m.groupValues[3].toIntOrNull()?.let { tokens.add(PathToken.Index(it)) }
            }
        }
        return tokens
    }

    private fun collectDeepKeys(el: ImmichJsonElement, key: String, out: MutableList<ImmichJsonElement>) {
        when (el) {
            is ImmichJsonObject -> {
                el[key]?.let(out::add)
                el.fields.values.forEach { collectDeepKeys(it, key, out) }
            }
            is ImmichJsonArray -> el.elements.forEach { collectDeepKeys(it, key, out) }
            else -> Unit
        }
    }
}
