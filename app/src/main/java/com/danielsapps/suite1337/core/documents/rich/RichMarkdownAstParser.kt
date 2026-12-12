package com.danielsapps.suite1337.core.documents.rich

import java.util.Locale

/**
 * Pure-Kotlin GitHub-Flavored + Obsidian Markdown parser producing [RichDocumentChapter] AST
 * supporting YAML frontmatter skipping, ATX headings, fenced code blocks, `$$`/`$` math,
 * aligned pipe tables, nested lists with `[ ]`/`[x]` `sourceLineIndex`, callouts, footnotes,
 * and `[[Target|Alias]]` WikiLinks.
 */
object RichMarkdownAstParser {

    private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.*)$""")
    private val TASK_LIST_REGEX = Regex("""^(\s*)([-*+]|\d+[.)])\s+\[([ xX])]\s*(.*)$""")
    private val BULLET_LIST_REGEX = Regex("""^(\s*)([-*+]|\d+[.)])\s+(.*)$""")
    private val FOOTNOTE_DEF_REGEX = Regex("""^\[\^([^\]\s]+)]:\s*(.*)$""")
    private val CALLOUT_REGEX = Regex("""^>\s*\[!([A-Za-z0-9_-]+)]\s*(.*)$""")

    fun parseMarkdownToChapter(
        markdown: String,
        chapterId: String = "md",
        defaultTitle: String = "Document"
    ): RichDocumentChapter {
        val rawLines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var startLine = 0
        var fmTitle: String? = null
        // Skip optional leading YAML frontmatter while keeping exact 0-based line indices for task toggles.
        if (rawLines.isNotEmpty() && rawLines[0].trim() == "---") {
            val endFm = rawLines.drop(1).indexOfFirst { it.trim() == "---" || it.trim() == "..." }
            if (endFm >= 0) {
                for (l in 1..endFm) {
                    val kv = rawLines[l]
                    if (kv.startsWith("title:", ignoreCase = true)) {
                        fmTitle = kv.substringAfter(':').trim().trim('"', '\'')
                    }
                }
                startLine = endFm + 2
            }
        }

        val blocks = mutableListOf<RichDocumentBlock>()
        val footnotes = LinkedHashMap<String, RichFootnoteDef>()
        var i = startLine
        var firstHeading: String? = null

        while (i < rawLines.size) {
            val line = rawLines[i]
            val trimmed = line.trim()

            if (trimmed.isEmpty()) {
                i++
                continue
            }

            // Fenced code block
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                val fence = trimmed.take(3)
                val lang = trimmed.substring(3).trim()
                val codeLines = mutableListOf<String>()
                i++
                while (i < rawLines.size && !rawLines[i].trim().startsWith(fence)) {
                    codeLines += rawLines[i]
                    i++
                }
                if (i < rawLines.size) i++
                blocks += RichDocumentBlock.CodeBlock(code = codeLines.joinToString("\n"), language = lang)
                continue
            }

            // Display math $$ ... $$
            if (trimmed.startsWith("$$")) {
                if (trimmed.length > 4 && trimmed.endsWith("$$")) {
                    blocks += RichDocumentBlock.MathBlock(trimmed.removePrefix("$$").removeSuffix("$$").trim())
                    i++
                } else {
                    val expr = mutableListOf<String>()
                    val rest = trimmed.removePrefix("$$").trim()
                    if (rest.isNotEmpty()) expr += rest
                    i++
                    while (i < rawLines.size) {
                        val ml = rawLines[i]
                        if (ml.trim().endsWith("$$")) {
                            val tail = ml.trim().removeSuffix("$$").trim()
                            if (tail.isNotEmpty()) expr += tail
                            i++
                            break
                        }
                        expr += ml
                        i++
                    }
                    blocks += RichDocumentBlock.MathBlock(expr.joinToString("\n").trim())
                }
                continue
            }

            // Thematic break
            if (trimmed.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$"))) {
                blocks += RichDocumentBlock.ThematicBreak
                i++
                continue
            }

            // Footnote definition
            FOOTNOTE_DEF_REGEX.matchEntire(line)?.let { m ->
                val id = m.groupValues[1]
                footnotes[id] = RichFootnoteDef(
                    id = id,
                    label = id,
                    blocks = listOf(RichDocumentBlock.Paragraph(parseInline(m.groupValues[2])))
                )
                i++
                continue
            }

            // ATX Heading
            HEADING_REGEX.matchEntire(trimmed)?.let { m ->
                val level = m.groupValues[1].length
                val text = m.groupValues[2].trim().trimEnd('#').trim()
                if (firstHeading == null) firstHeading = text
                blocks += RichDocumentBlock.Heading(
                    level = level,
                    runs = parseInline(text),
                    anchorId = RichMathFormatter.normalizeAnchor(text)
                )
                i++
                continue
            }

            // GFM Pipe Table
            if (line.contains('|') && i + 1 < rawLines.size && isTableDelimiterRow(rawLines[i + 1])) {
                val alignments = parseTableAlignments(rawLines[i + 1])
                val headers = splitTableRow(line).mapIndexed { idx, cell ->
                    RichTableCell(
                        runs = parseInline(cell),
                        isHeader = true,
                        alignment = alignments.getOrElse(idx) { RichTableAlignment.START }
                    )
                }
                val rows = mutableListOf<List<RichTableCell>>()
                i += 2
                while (i < rawLines.size && rawLines[i].contains('|') && rawLines[i].trim().isNotEmpty()) {
                    val cols = splitTableRow(rawLines[i])
                    rows += cols.mapIndexed { idx, cell ->
                        RichTableCell(
                            runs = parseInline(cell),
                            alignment = alignments.getOrElse(idx) { RichTableAlignment.START }
                        )
                    }
                    i++
                }
                blocks += RichDocumentBlock.TableBlock(headers = headers, rows = rows, alignments = alignments)
                continue
            }

            // Obsidian Callout or Blockquote
            CALLOUT_REGEX.matchEntire(trimmed)?.let { m ->
                val kind = m.groupValues[1].uppercase(Locale.US)
                val title = m.groupValues[2].ifBlank { kind }
                val quoteLines = mutableListOf<String>()
                i++
                while (i < rawLines.size && rawLines[i].trimStart().startsWith('>')) {
                    quoteLines += rawLines[i].trimStart().removePrefix(">").removePrefix(" ")
                    i++
                }
                val inner = parseMarkdownToChapter(quoteLines.joinToString("\n"), chapterId, title)
                blocks += RichDocumentBlock.CalloutBlock(kind = kind, title = title, blocks = inner.blocks)
                continue
            }

            if (trimmed.startsWith('>')) {
                val quoteLines = mutableListOf<String>()
                while (i < rawLines.size && rawLines[i].trimStart().startsWith('>')) {
                    quoteLines += rawLines[i].trimStart().removePrefix(">").removePrefix(" ")
                    i++
                }
                val inner = parseMarkdownToChapter(quoteLines.joinToString("\n"), chapterId, defaultTitle)
                blocks += RichDocumentBlock.BlockQuote(inner.blocks)
                continue
            }

            // List (unordered, ordered, task checkboxes with nested indentation)
            if (TASK_LIST_REGEX.matches(line) || BULLET_LIST_REGEX.matches(line)) {
                val (listBlock, nextIdx) = parseMarkdownList(rawLines, i)
                blocks += listBlock
                i = nextIdx
                continue
            }

            // Standalone image line ![alt](src)
            Regex("""^!\[([^\]]*)]\(([^)]+)\)$""").matchEntire(trimmed)?.let { m ->
                blocks += RichDocumentBlock.ImageBlock(imageRef = m.groupValues[2].trim(), altText = m.groupValues[1].trim())
                i++
                continue
            }

            // Paragraph
            val paraLines = mutableListOf<String>()
            while (i < rawLines.size) {
                val pl = rawLines[i]
                val pt = pl.trim()
                if (pt.isEmpty() || pt.startsWith('#') || pt.startsWith("```") || pt.startsWith("~~~") ||
                    pt.startsWith("$$") || pt.startsWith('>') || TASK_LIST_REGEX.matches(pl) ||
                    BULLET_LIST_REGEX.matches(pl) || FOOTNOTE_DEF_REGEX.matches(pl) ||
                    (pl.contains('|') && i + 1 < rawLines.size && isTableDelimiterRow(rawLines[i + 1]))
                ) break
                paraLines += pt
                i++
            }
            if (paraLines.isNotEmpty()) {
                blocks += RichDocumentBlock.Paragraph(parseInline(paraLines.joinToString(" ")))
            }
        }

        return RichDocumentChapter(
            id = chapterId,
            title = fmTitle ?: firstHeading ?: defaultTitle,
            blocks = blocks,
            footnotes = footnotes
        )
    }

    private fun parseMarkdownList(lines: List<String>, startIdx: Int): Pair<RichDocumentBlock.ListBlock, Int> {
        data class FlatItem(val indent: Int, val ordered: Boolean, val startNum: Int, val checked: Boolean?, val lineIdx: Int, val text: String)

        val flat = mutableListOf<FlatItem>()
        var i = startIdx
        while (i < lines.size) {
            val l = lines[i]
            val tm = TASK_LIST_REGEX.matchEntire(l)
            if (tm != null) {
                val marker = tm.groupValues[2]
                val ordered = marker[0].isDigit()
                val startNum = if (ordered) marker.filter(Char::isDigit).toIntOrNull() ?: 1 else 1
                flat += FlatItem(
                    indent = tm.groupValues[1].replace("\t", "    ").length,
                    ordered = ordered,
                    startNum = startNum,
                    checked = tm.groupValues[3].equals("x", ignoreCase = true),
                    lineIdx = i,
                    text = tm.groupValues[4]
                )
                i++
                continue
            }
            val bm = BULLET_LIST_REGEX.matchEntire(l)
            if (bm != null) {
                val marker = bm.groupValues[2]
                val ordered = marker[0].isDigit()
                val startNum = if (ordered) marker.filter(Char::isDigit).toIntOrNull() ?: 1 else 1
                flat += FlatItem(
                    indent = bm.groupValues[1].replace("\t", "    ").length,
                    ordered = ordered,
                    startNum = startNum,
                    checked = null,
                    lineIdx = i,
                    text = bm.groupValues[3]
                )
                i++
                continue
            }
            break
        }

        var cursor = 0
        fun buildNested(minIndent: Int): List<RichListItem> {
            val out = mutableListOf<RichListItem>()
            while (cursor < flat.size) {
                val cur = flat[cursor]
                if (cur.indent < minIndent) break
                cursor++
                val children = if (cursor < flat.size && flat[cursor].indent > cur.indent) {
                    buildNested(flat[cursor].indent)
                } else emptyList()
                out += RichListItem(
                    runs = parseInline(cur.text),
                    children = children,
                    checked = cur.checked,
                    sourceLineIndex = cur.lineIdx
                )
            }
            return out
        }

        val first = flat.first()
        return RichDocumentBlock.ListBlock(
            ordered = first.ordered,
            startNumber = first.startNum,
            items = buildNested(first.indent)
        ) to i
    }

    fun parseInline(text: String, baseStyle: RichInlineStyle = RichInlineStyle()): List<RichTextRun> {
        val runs = mutableListOf<RichTextRun>()
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                runs += RichTextRun(buf.toString(), style = baseStyle)
                buf.setLength(0)
            }
        }

        var i = 0
        while (i < text.length) {
            // Escaped character
            if (text[i] == '\\' && i + 1 < text.length) {
                buf.append(text[i + 1])
                i += 2
                continue
            }
            // Inline code `...`
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    runs += RichTextRun(text.substring(i + 1, end), style = baseStyle.copy(code = true))
                    i = end + 1
                    continue
                }
            }
            // Inline math $...$
            if (text[i] == '$' && (i + 1 < text.length && text[i + 1] != ' ' && text[i + 1] != '$')) {
                val end = text.indexOf('$', i + 1)
                if (end > i + 1 && text[end - 1] != ' ' && text[end - 1] != '\\') {
                    flush()
                    val expr = text.substring(i + 1, end)
                    runs += RichTextRun(
                        text = RichMathFormatter.formatLatex(expr),
                        style = baseStyle,
                        inlineMath = expr
                    )
                    i = end + 1
                    continue
                }
            }
            // Obsidian [[WikiLink|Alias]]
            if (text.startsWith("[[", i)) {
                val end = text.indexOf("]]", i + 2)
                if (end > i + 2) {
                    flush()
                    val inner = text.substring(i + 2, end)
                    val target = inner.substringBefore('|').trim()
                    val alias = if (inner.contains('|')) inner.substringAfter('|').trim() else target
                    runs += RichTextRun(
                        text = alias.ifBlank { target },
                        style = baseStyle.copy(underline = true),
                        wikiTarget = target
                    )
                    i = end + 2
                    continue
                }
            }
            // Footnote ref [^id]
            if (text.startsWith("[^", i)) {
                val end = text.indexOf(']', i + 2)
                if (end > i + 2) {
                    flush()
                    val id = text.substring(i + 2, end).trim()
                    runs += RichTextRun(
                        text = "[$id]",
                        style = baseStyle.copy(superscript = true, underline = true),
                        footnoteId = id
                    )
                    i = end + 1
                    continue
                }
            }
            // Link [label](url)
            if (text[i] == '[') {
                val closeLabel = text.indexOf("](", i + 1)
                if (closeLabel > i) {
                    val closeUrl = text.indexOf(')', closeLabel + 2)
                    if (closeUrl > closeLabel) {
                        flush()
                        val label = text.substring(i + 1, closeLabel)
                        val url = text.substring(closeLabel + 2, closeUrl).trim()
                        runs += RichTextRun(
                            text = label,
                            style = baseStyle.copy(underline = true),
                            href = url
                        )
                        i = closeUrl + 1
                        continue
                    }
                }
            }
            // Strong **...** or __...__
            if (text.startsWith("**", i) || text.startsWith("__", i)) {
                val delim = text.substring(i, i + 2)
                val end = text.indexOf(delim, i + 2)
                if (end > i + 2) {
                    flush()
                    runs += parseInline(text.substring(i + 2, end), baseStyle.copy(bold = true))
                    i = end + 2
                    continue
                }
            }
            // Strikethrough ~~...~~
            if (text.startsWith("~~", i)) {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    flush()
                    runs += parseInline(text.substring(i + 2, end), baseStyle.copy(strikethrough = true))
                    i = end + 2
                    continue
                }
            }
            // Underline ++...++ or <u>...</u>
            if (text.startsWith("++", i)) {
                val end = text.indexOf("++", i + 2)
                if (end > i + 2) {
                    flush()
                    runs += parseInline(text.substring(i + 2, end), baseStyle.copy(underline = true))
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("<u>", i, ignoreCase = true)) {
                val end = text.indexOf("</u>", i + 3, ignoreCase = true)
                if (end > i + 3) {
                    flush()
                    runs += parseInline(text.substring(i + 3, end), baseStyle.copy(underline = true))
                    i = end + 4
                    continue
                }
            }
            // Italic *...* or _..._
            if (text[i] == '*' || text[i] == '_') {
                val delim = text[i]
                val end = text.indexOf(delim, i + 1)
                if (end > i + 1) {
                    flush()
                    runs += parseInline(text.substring(i + 1, end), baseStyle.copy(italic = true))
                    i = end + 1
                    continue
                }
            }
            buf.append(text[i])
            i++
        }
        flush()
        return runs
    }

    private fun isTableDelimiterRow(line: String): Boolean {
        val cells = splitTableRow(line)
        return cells.isNotEmpty() && cells.all { it.trim().matches(Regex("^:?-{3,}:?$")) }
    }

    private fun parseTableAlignments(line: String): List<RichTableAlignment> = splitTableRow(line).map { c ->
        val t = c.trim()
        when {
            t.startsWith(':') && t.endsWith(':') -> RichTableAlignment.CENTER
            t.endsWith(':') -> RichTableAlignment.END
            else -> RichTableAlignment.START
        }
    }

    private fun splitTableRow(line: String): List<String> =
        line.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }
}
