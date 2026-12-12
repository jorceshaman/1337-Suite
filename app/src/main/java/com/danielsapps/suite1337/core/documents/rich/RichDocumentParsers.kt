package com.danielsapps.suite1337.core.documents.rich

import java.util.Locale

/**
 * Pure-Kotlin HTML/XHTML parser producing a structured [RichDocumentChapter] AST
 * with styled inline runs, nested lists, multi-column tables (`colspan`/`rowspan`),
 * footnotes, MathML/LaTeX math blocks, and inline images. Zero WebView usage.
 */
object RichHtmlAstParser {

    private val DROP_TAG_REGEX = Regex(
        """<(script|style|head|noscript|iframe|object|embed|form)\b[^>]*>.*?</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val COMMENT_REGEX = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private val TOKEN_REGEX = Regex("""<[^>]+>|[^<]+""")
    private val ATTR_REGEX = Regex("""([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val MATH_BLOCK_REGEX = Regex("""<(?:\w+:)?math\b[^>]*>.*?</(?:\w+:)?math>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val NUMERIC_ENTITY_REGEX = Regex("""&#(x?)([0-9a-fA-F]+);""")

    fun parseHtmlToChapter(
        html: String,
        chapterId: String = "chapter",
        defaultTitle: String = "Document",
        imageResolver: ((String) -> ByteArray?)? = null
    ): RichDocumentChapter {
        var cleaned = html
            .replace(COMMENT_REGEX, "")
            .replace(DROP_TAG_REGEX, "")
        // Extract raw <math> elements via placeholders so nested MathML tags stay intact.
        val mathStore = LinkedHashMap<String, String>()
        cleaned = MATH_BLOCK_REGEX.replace(cleaned) { m ->
            val key = "\uE000MATH${mathStore.size}\uE001"
            mathStore[key] = m.value
            key
        }

        val blocks = mutableListOf<RichDocumentBlock>()
        val footnotes = LinkedHashMap<String, RichFootnoteDef>()
        var detectedTitle: String? = null

        val tokens = TOKEN_REGEX.findAll(cleaned).map { it.value }.toList()
        var idx = 0

        fun collectUntilClose(tagName: String, startAfterOpen: Int): Pair<List<String>, Int> {
            val inner = mutableListOf<String>()
            var depth = 1
            var i = startAfterOpen
            while (i < tokens.size) {
                val t = tokens[i]
                if (t.startsWith('<')) {
                    val info = parseTag(t)
                    if (info != null && info.name == tagName) {
                        if (info.isClosing) {
                            depth--
                            if (depth == 0) return inner to (i + 1)
                        } else if (!info.isSelfClosing) {
                            depth++
                        }
                    }
                }
                inner += t
                i++
            }
            return inner to i
        }

        fun parseInlineTokens(inlineTokens: List<String>, baseStyle: RichInlineStyle = RichInlineStyle()): List<RichTextRun> {
            val runs = mutableListOf<RichTextRun>()
            val styleStack = ArrayDeque<RichInlineStyle>()
            styleStack.addLast(baseStyle)
            var currentHref: String? = null
            var currentFootnoteId: String? = null

            fun pushText(rawText: String) {
                if (rawText.isEmpty()) return
                // Split out preserved MathML placeholders
                var pos = 0
                while (pos < rawText.length) {
                    val mStart = rawText.indexOf('\uE000', pos)
                    if (mStart < 0) {
                        val decoded = decodeEntities(rawText.substring(pos))
                        if (decoded.isNotEmpty()) {
                            runs += RichTextRun(
                                text = decoded,
                                style = styleStack.last(),
                                href = currentHref,
                                footnoteId = currentFootnoteId
                            )
                        }
                        break
                    }
                    if (mStart > pos) {
                        val decoded = decodeEntities(rawText.substring(pos, mStart))
                        if (decoded.isNotEmpty()) {
                            runs += RichTextRun(
                                text = decoded,
                                style = styleStack.last(),
                                href = currentHref,
                                footnoteId = currentFootnoteId
                            )
                        }
                    }
                    val mEnd = rawText.indexOf('\uE001', mStart)
                    if (mEnd > mStart) {
                        val key = rawText.substring(mStart, mEnd + 1)
                        val mathXml = mathStore[key]
                        if (mathXml != null) {
                            runs += RichTextRun(
                                text = RichMathFormatter.formatMathMl(mathXml),
                                style = styleStack.last(),
                                inlineMath = mathXml
                            )
                        }
                        pos = mEnd + 1
                    } else {
                        break
                    }
                }
            }

            var j = 0
            while (j < inlineTokens.size) {
                val tok = inlineTokens[j]
                if (!tok.startsWith('<')) {
                    pushText(tok)
                    j++
                    continue
                }
                val info = parseTag(tok) ?: run { j++; continue }
                val s = styleStack.last()
                when {
                    info.name == "br" -> pushText("\n")
                    info.name == "img" || info.name == "image" -> {
                        val alt = decodeEntities(info.attrs["alt"].orEmpty()).ifBlank { "" }
                        if (alt.isNotBlank()) pushText("[$alt]")
                    }
                    info.name == "input" && info.attrs["type"].equals("checkbox", ignoreCase = true) -> {
                        pushText(if ("checked" in info.attrs) "☑ " else "☐ ")
                    }
                    !info.isClosing && !info.isSelfClosing -> when (info.name) {
                        "b", "strong" -> styleStack.addLast(s.copy(bold = true))
                        "i", "em", "cite", "dfn" -> styleStack.addLast(s.copy(italic = true))
                        "u", "ins" -> styleStack.addLast(s.copy(underline = true))
                        "s", "strike", "del" -> styleStack.addLast(s.copy(strikethrough = true))
                        "code", "tt", "kbd", "samp" -> styleStack.addLast(s.copy(code = true))
                        "sup" -> styleStack.addLast(s.copy(superscript = true))
                        "sub" -> styleStack.addLast(s.copy(subscript = true))
                        "a" -> {
                            val href = info.attrs["href"] ?: info.attrs["xlink:href"] ?: info.attrs["l:href"]
                            val epubType = info.attrs["epub:type"].orEmpty()
                            val isFootnote = epubType.contains("noteref", ignoreCase = true) ||
                                (href != null && (href.startsWith("#fn") || href.startsWith("#note") || href.startsWith("#ftn")))
                            currentHref = href
                            currentFootnoteId = if (isFootnote) href?.removePrefix("#")?.takeIf { it.isNotBlank() } else null
                            styleStack.addLast(if (isFootnote) s.copy(superscript = true, underline = true) else s.copy(underline = true))
                        }
                        else -> styleStack.addLast(s)
                    }
                    info.isClosing -> {
                        if (styleStack.size > 1) styleStack.removeLast()
                        if (info.name == "a") {
                            currentHref = null
                            currentFootnoteId = null
                        }
                    }
                }
                j++
            }
            return collapseRunsWhitespace(runs)
        }

        fun parseList(listTokens: List<String>, ordered: Boolean, startNum: Int): RichDocumentBlock.ListBlock {
            val items = mutableListOf<RichListItem>()
            var k = 0
            while (k < listTokens.size) {
                val t = listTokens[k]
                if (!t.startsWith('<')) { k++; continue }
                val tag = parseTag(t) ?: run { k++; continue }
                if (tag.name == "li" && !tag.isClosing) {
                    val liInner = mutableListOf<String>()
                    var depth = 1
                    k++
                    while (k < listTokens.size) {
                        val lt = listTokens[k]
                        val lInfo = if (lt.startsWith('<')) parseTag(lt) else null
                        if (lInfo?.name == "li") {
                            if (lInfo.isClosing) {
                                depth--
                                if (depth == 0) { k++; break }
                            } else if (!lInfo.isSelfClosing) {
                                depth++
                            }
                        }
                        liInner += lt
                        k++
                    }
                    val inlinePart = mutableListOf<String>()
                    val children = mutableListOf<RichListItem>()
                    var m = 0
                    while (m < liInner.size) {
                        val lt = liInner[m]
                        val lInfo = if (lt.startsWith('<')) parseTag(lt) else null
                        if (lInfo != null && (lInfo.name == "ul" || lInfo.name == "ol") && !lInfo.isClosing) {
                            val subTokens = mutableListOf<String>()
                            var d = 1
                            m++
                            while (m < liInner.size) {
                                val st = liInner[m]
                                val sInfo = if (st.startsWith('<')) parseTag(st) else null
                                if (sInfo?.name == lInfo.name) {
                                    if (sInfo.isClosing) { d--; if (d == 0) { m++; break } }
                                    else if (!sInfo.isSelfClosing) d++
                                }
                                subTokens += st
                                m++
                            }
                            children += parseList(subTokens, ordered = lInfo.name == "ol", startNum = 1).items
                        } else {
                            inlinePart += lt
                            m++
                        }
                    }
                    val runs = parseInlineTokens(inlinePart)
                    val firstText = runs.firstOrNull()?.text.orEmpty()
                    val checked = when {
                        firstText.startsWith("☑ ") -> true
                        firstText.startsWith("☐ ") -> false
                        else -> null
                    }
                    val cleanedRuns = if (checked != null && runs.isNotEmpty()) {
                        listOf(runs[0].copy(text = runs[0].text.drop(2))) + runs.drop(1)
                    } else runs
                    items += RichListItem(runs = cleanedRuns, children = children, checked = checked)
                } else {
                    k++
                }
            }
            return RichDocumentBlock.ListBlock(ordered = ordered, startNumber = startNum, items = items)
        }

        fun parseTable(tableTokens: List<String>): RichDocumentBlock.TableBlock {
            val headerRows = mutableListOf<List<RichTableCell>>()
            val bodyRows = mutableListOf<List<RichTableCell>>()
            var caption: String? = null
            var inHead = false
            var k = 0
            while (k < tableTokens.size) {
                val t = tableTokens[k]
                val tag = if (t.startsWith('<')) parseTag(t) else null
                if (tag == null) { k++; continue }
                when {
                    tag.name == "thead" -> {
                        inHead = !tag.isClosing
                        k++
                    }
                    tag.name == "caption" && !tag.isClosing -> {
                        val cap = mutableListOf<String>()
                        k++
                        while (k < tableTokens.size) {
                            val ct = tableTokens[k]
                            if (ct.startsWith('<') && parseTag(ct)?.let { it.name == "caption" && it.isClosing } == true) {
                                k++; break
                            }
                            cap += ct
                            k++
                        }
                        caption = parseInlineTokens(cap).joinToString("") { it.text }.trim().ifBlank { null }
                    }
                    tag.name == "tr" && !tag.isClosing -> {
                        val rowCells = mutableListOf<RichTableCell>()
                        k++
                        while (k < tableTokens.size) {
                            val rt = tableTokens[k]
                            val rInfo = if (rt.startsWith('<')) parseTag(rt) else null
                            if (rInfo?.name == "tr" && rInfo.isClosing) { k++; break }
                            if (rInfo != null && (rInfo.name == "th" || rInfo.name == "td") && !rInfo.isClosing) {
                                val cellTokens = mutableListOf<String>()
                                k++
                                while (k < tableTokens.size) {
                                    val ct = tableTokens[k]
                                    val cInfo = if (ct.startsWith('<')) parseTag(ct) else null
                                    if (cInfo?.name == rInfo.name && cInfo.isClosing) { k++; break }
                                    cellTokens += ct
                                    k++
                                }
                                val alignAttr = rInfo.attrs["align"] ?: extractStyleAlign(rInfo.attrs["style"])
                                val alignment = when (alignAttr?.lowercase(Locale.US)) {
                                    "center" -> RichTableAlignment.CENTER
                                    "right", "end" -> RichTableAlignment.END
                                    else -> RichTableAlignment.START
                                }
                                rowCells += RichTableCell(
                                    runs = parseInlineTokens(cellTokens),
                                    rowSpan = rInfo.attrs["rowspan"]?.toIntOrNull()?.coerceIn(1, 32) ?: 1,
                                    colSpan = rInfo.attrs["colspan"]?.toIntOrNull()?.coerceIn(1, 32) ?: 1,
                                    isHeader = rInfo.name == "th" || inHead,
                                    alignment = alignment
                                )
                            } else {
                                k++
                            }
                        }
                        if (rowCells.isNotEmpty()) {
                            if (inHead || (headerRows.isEmpty() && bodyRows.isEmpty() && rowCells.all { it.isHeader })) {
                                headerRows += rowCells
                            } else {
                                bodyRows += rowCells
                            }
                        }
                    }
                    else -> k++
                }
            }
            val headers = headerRows.firstOrNull().orEmpty()
            val extraHeaders = if (headerRows.size > 1) headerRows.drop(1) else emptyList()
            val allBody = extraHeaders + bodyRows
            val alignments = headers.map { it.alignment }
            return RichDocumentBlock.TableBlock(
                headers = headers,
                rows = allBody,
                alignments = alignments,
                caption = caption
            )
        }

        val pendingInline = mutableListOf<String>()
        fun flushPendingInline() {
            if (pendingInline.isEmpty()) return
            val runs = parseInlineTokens(pendingInline)
            pendingInline.clear()
            if (runs.any { it.text.isNotBlank() || it.inlineMath != null }) {
                blocks += RichDocumentBlock.Paragraph(runs)
            }
        }

        while (idx < tokens.size) {
            val tok = tokens[idx]
            if (!tok.startsWith('<')) {
                if (tok.contains('\uE000')) {
                    val trimmed = tok.trim()
                    if (trimmed.startsWith('\uE000') && trimmed.endsWith('\uE001') && mathStore.containsKey(trimmed)) {
                        flushPendingInline()
                        blocks += RichDocumentBlock.MathBlock(mathStore.getValue(trimmed), isMathMl = true)
                        idx++
                        continue
                    }
                }
                pendingInline += tok
                idx++
                continue
            }

            val tag = parseTag(tok) ?: run { idx++; continue }
            when {
                tag.name == "aside" && !tag.isClosing &&
                    tag.attrs["epub:type"].orEmpty().contains("footnote", ignoreCase = true) -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("aside", idx + 1)
                    val id = tag.attrs["id"] ?: "fn_${footnotes.size + 1}"
                    val fnRuns = parseInlineTokens(inner)
                    footnotes[id] = RichFootnoteDef(
                        id = id,
                        label = id.removePrefix("fn").removePrefix("note").ifBlank { "${footnotes.size + 1}" },
                        blocks = listOf(RichDocumentBlock.Paragraph(fnRuns))
                    )
                    idx = nextIdx
                }
                tag.name in setOf("h1", "h2", "h3", "h4", "h5", "h6") && !tag.isClosing -> {
                    flushPendingInline()
                    val level = tag.name[1].digitToInt()
                    val (inner, nextIdx) = collectUntilClose(tag.name, idx + 1)
                    val runs = parseInlineTokens(inner)
                    if (runs.any { it.text.isNotBlank() }) {
                        if (detectedTitle == null && level <= 2) {
                            detectedTitle = runs.joinToString("") { it.text }.trim()
                        }
                        blocks += RichDocumentBlock.Heading(level = level, runs = runs, anchorId = tag.attrs["id"])
                    }
                    idx = nextIdx
                }
                tag.name == "p" && !tag.isClosing -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("p", idx + 1)
                    val runs = parseInlineTokens(inner)
                    val rawJoined = runs.joinToString("") { it.text }.trim()
                    if (rawJoined.startsWith("\\[") && rawJoined.endsWith("\\]")) {
                        blocks += RichDocumentBlock.MathBlock(rawJoined.removePrefix("\\[").removeSuffix("\\]").trim(), isMathMl = false)
                    } else if (runs.any { it.text.isNotBlank() || it.inlineMath != null }) {
                        blocks += RichDocumentBlock.Paragraph(runs)
                    }
                    idx = nextIdx
                }
                tag.name == "pre" && !tag.isClosing -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("pre", idx + 1)
                    val code = decodeEntities(inner.filter { !it.startsWith('<') }.joinToString(""))
                    if (code.isNotBlank()) blocks += RichDocumentBlock.CodeBlock(code = code.trimEnd('\n'))
                    idx = nextIdx
                }
                tag.name == "blockquote" && !tag.isClosing -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("blockquote", idx + 1)
                    val subChapter = parseHtmlToChapter(inner.joinToString(""), chapterId, defaultTitle, imageResolver)
                    if (subChapter.blocks.isNotEmpty()) {
                        blocks += RichDocumentBlock.BlockQuote(subChapter.blocks)
                    }
                    idx = nextIdx
                }
                (tag.name == "ul" || tag.name == "ol") && !tag.isClosing -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose(tag.name, idx + 1)
                    val startNum = tag.attrs["start"]?.toIntOrNull() ?: 1
                    val listBlock = parseList(inner, ordered = tag.name == "ol", startNum = startNum)
                    if (listBlock.items.isNotEmpty()) blocks += listBlock
                    idx = nextIdx
                }
                tag.name == "table" && !tag.isClosing -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("table", idx + 1)
                    val tableBlock = parseTable(inner)
                    if (tableBlock.headers.isNotEmpty() || tableBlock.rows.isNotEmpty()) blocks += tableBlock
                    idx = nextIdx
                }
                (tag.name == "img" || tag.name == "image") && !tag.isClosing -> {
                    flushPendingInline()
                    val src = tag.attrs["src"] ?: tag.attrs["xlink:href"] ?: tag.attrs["href"]
                        ?: tag.attrs["recindex"]?.let { "kindle:recindex:$it" } ?: ""
                    val alt = decodeEntities(tag.attrs["alt"].orEmpty())
                    val bytes = if (src.isNotBlank()) imageResolver?.invoke(src) else null
                    if (src.isNotBlank() || bytes != null) {
                        blocks += RichDocumentBlock.ImageBlock(imageRef = src, altText = alt, inlineBytes = bytes)
                    }
                    idx++
                }
                tag.name == "hr" -> {
                    flushPendingInline()
                    blocks += RichDocumentBlock.ThematicBreak
                    idx++
                }
                tag.name == "div" && !tag.isClosing && tag.attrs["class"].orEmpty().contains("footnote", ignoreCase = true) -> {
                    flushPendingInline()
                    val (inner, nextIdx) = collectUntilClose("div", idx + 1)
                    val id = tag.attrs["id"] ?: "fn_${footnotes.size + 1}"
                    val fnRuns = parseInlineTokens(inner)
                    if (fnRuns.any { it.text.isNotBlank() }) {
                        footnotes[id] = RichFootnoteDef(id, id.removePrefix("fn"), listOf(RichDocumentBlock.Paragraph(fnRuns)))
                    }
                    idx = nextIdx
                }
                tag.name == "div" || tag.name == "section" || tag.name == "article" ||
                    tag.name == "body" || tag.name == "html" || tag.name == "main" ||
                    tag.name == "header" || tag.name == "footer" || tag.name == "mbp:pagebreak" -> {
                    flushPendingInline()
                    idx++
                }
                else -> {
                    pendingInline += tok
                    idx++
                }
            }
        }
        flushPendingInline()

        return RichDocumentChapter(
            id = chapterId,
            title = detectedTitle ?: defaultTitle,
            blocks = blocks,
            footnotes = footnotes
        )
    }

    private data class HtmlTagInfo(
        val name: String,
        val isClosing: Boolean,
        val isSelfClosing: Boolean,
        val attrs: Map<String, String>
    )

    private fun parseTag(token: String): HtmlTagInfo? {
        if (token.length < 3 || token[0] != '<' || token.last() != '>') return null
        val inner = token.substring(1, token.length - 1).trim()
        if (inner.isEmpty() || inner.startsWith('!') || inner.startsWith('?')) return null
        val closing = inner.startsWith('/')
        val selfClosing = !closing && inner.endsWith('/')
        val body = inner.removePrefix("/").removeSuffix("/").trim()
        val nameEnd = body.indexOfFirst { it.isWhitespace() }.let { if (it < 0) body.length else it }
        if (nameEnd <= 0) return null
        val name = body.substring(0, nameEnd).lowercase(Locale.US)
        val attrs = LinkedHashMap<String, String>()
        if (!closing && nameEnd < body.length) {
            ATTR_REGEX.findAll(body.substring(nameEnd)).forEach { m ->
                val k = m.groupValues[1].lowercase(Locale.US)
                val v = m.groupValues[2].ifEmpty { m.groupValues[3] }.ifEmpty { m.groupValues[4] }
                attrs[k] = v
            }
        }
        return HtmlTagInfo(name, closing, selfClosing, attrs)
    }

    private fun extractStyleAlign(style: String?): String? {
        if (style.isNullOrBlank()) return null
        return Regex("""text-align\s*:\s*(left|center|right|start|end)""", RegexOption.IGNORE_CASE)
            .find(style)?.groupValues?.getOrNull(1)
    }

    private fun collapseRunsWhitespace(runs: List<RichTextRun>): List<RichTextRun> {
        val out = mutableListOf<RichTextRun>()
        for (r in runs) {
            val normalized = if (r.style.code) {
                r.text
            } else {
                r.text.replace(Regex("[\\t\\r ]+"), " ").replace(Regex(" *\n *"), "\n")
            }
            if (normalized.isEmpty()) continue
            val prev = out.lastOrNull()
            if (prev != null && prev.style == r.style && prev.href == r.href &&
                prev.footnoteId == r.footnoteId && prev.wikiTarget == r.wikiTarget &&
                prev.inlineMath == null && r.inlineMath == null
            ) {
                out[out.lastIndex] = prev.copy(text = prev.text + normalized)
            } else {
                out += r.copy(text = normalized)
            }
        }
        if (out.isNotEmpty() && !out[0].style.code) {
            out[0] = out[0].copy(text = out[0].text.trimStart())
        }
        if (out.isNotEmpty() && !out.last().style.code) {
            out[out.lastIndex] = out.last().copy(text = out.last().text.trimEnd())
        }
        return out.filter { it.text.isNotEmpty() || it.inlineMath != null }
    }

    fun decodeEntities(input: String): String {
        if (!input.contains('&')) return input
        val named = input
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "…")
            .replace("&lsquo;", "‘")
            .replace("&rsquo;", "’")
            .replace("&ldquo;", "“")
            .replace("&rdquo;", "”")
            .replace("&copy;", "©")
            .replace("&trade;", "™")
            .replace("&reg;", "®")
        return NUMERIC_ENTITY_REGEX.replace(named) { m ->
            val isHex = m.groupValues[1].equals("x", ignoreCase = true)
            val cp = m.groupValues[2].toIntOrNull(if (isHex) 16 else 10) ?: return@replace m.value
            if (cp in 0..0x10FFFF && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else ""
        }
    }
}
