package com.danielsapps.suite1337.core.documents.rich

import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Pure-Kotlin readers for FictionBook (`.fb2`, `.fb2.zip`), Word OOXML (`.docx`),
 * and OpenDocument Text (`.odt`) producing unified [RichDocumentBook] AST models.
 * Every ZIP entry path is validated against Zip-Slip traversal before reading.
 */
object RichOfficeAndFb2Parsers {

    private const val MAX_ZIP_ENTRIES = 5_000
    private const val MAX_ENTRY_BYTES = 24 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 64 * 1024 * 1024
    private const val MAX_IMAGES = 128

    private val ATTR_REGEX = Regex("""([a-zA-Z_:][a-zA-Z0-9_.:-]*)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val XML_TAG_REGEX = Regex("""<[^>]+>|[^<]+""")

    // ---- FictionBook 2 (.fb2 / .fb2.zip) ----

    fun parseFb2Zip(input: InputStream, defaultTitle: String = "Book"): RichDocumentBook {
        val entries = readSafeZipEntries(input) { it.endsWith(".fb2", ignoreCase = true) }
        val fb2Bytes = entries.entries.firstOrNull { it.key.endsWith(".fb2", ignoreCase = true) }?.value
            ?: throw IllegalArgumentException("No .fb2 document found inside archive.")
        return parseFb2(fb2Bytes, defaultTitle)
    }

    fun parseFb2(bytes: ByteArray, defaultTitle: String = "Book"): RichDocumentBook {
        val charset = detectXmlCharset(bytes)
        val xml = String(bytes, charset)

        val titleMatch = Regex("""<book-title[^>]*>(.*?)</book-title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(xml)
        val title = titleMatch?.groupValues?.get(1)?.let { RichHtmlAstParser.decodeEntities(it.trim()) }
            ?.ifBlank { defaultTitle } ?: defaultTitle
        val firstName = Regex("""<first-name[^>]*>(.*?)</first-name>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val lastName = Regex("""<last-name[^>]*>(.*?)</last-name>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        val author = RichHtmlAstParser.decodeEntities(listOf(firstName, lastName).filter { it.isNotBlank() }.joinToString(" "))
        val lang = Regex("""<lang[^>]*>(.*?)</lang>""", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)?.trim().orEmpty()

        val images = LinkedHashMap<String, ByteArray>()
        Regex("""<binary\b([^>]*)>(.*?)</binary>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(xml)
            .take(MAX_IMAGES)
            .forEach { m ->
                val attrs = parseAttrs(m.groupValues[1])
                val id = attrs["id"] ?: return@forEach
                val rawB64 = m.groupValues[2].trim()
                if (rawB64.isNotEmpty() && rawB64.length <= 16_000_000) {
                    runCatching { Base64.getMimeDecoder().decode(rawB64) }.getOrNull()?.let { decoded ->
                        images[id] = decoded
                    }
                }
            }

        val footnotes = LinkedHashMap<String, RichFootnoteDef>()
        val notesBodyRegex = Regex("""<body\b[^>]*name\s*=\s*["']notes["'][^>]*>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        notesBodyRegex.find(xml)?.groupValues?.get(1)?.let { notesXml ->
            Regex("""<section\b([^>]*)>(.*?)</section>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .findAll(notesXml)
                .forEach { sec ->
                    val id = parseAttrs(sec.groupValues[1])["id"] ?: return@forEach
                    val html = fb2FragmentToHtml(sec.groupValues[2])
                    val parsed = RichHtmlAstParser.parseHtmlToChapter(html, id, id)
                    footnotes[id] = RichFootnoteDef(id = id, label = id.removePrefix("n_").removePrefix("note"), blocks = parsed.blocks)
                }
        }

        val coverId = Regex("""<coverpage[^>]*>.*?<image\b([^>]*)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.get(1)?.let { a ->
                val attrs = parseAttrs(a)
                (attrs["l:href"] ?: attrs["xlink:href"] ?: attrs["href"])?.removePrefix("#")
            }
        val coverBytes = coverId?.let { images[it] }

        val mainBody = Regex("""<body(?![^>]*name\s*=\s*["']notes["'])\b[^>]*>(.*?)</body>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(xml)?.groupValues?.get(1).orEmpty()

        val sections = Regex("""<section\b[^>]*>(.*?)</section>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(mainBody)
            .toList()

        val resolver: (String) -> ByteArray? = { ref -> images[ref.removePrefix("#")] }
        val chapters = if (sections.isEmpty()) {
            val html = fb2FragmentToHtml(mainBody)
            listOf(
                RichHtmlAstParser.parseHtmlToChapter(html, "fb2_0", title, resolver)
                    .copy(footnotes = footnotes)
            )
        } else {
            sections.mapIndexed { idx, m ->
                val raw = m.groupValues[1]
                val secTitle = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                    .find(raw)?.groupValues?.get(1)
                    ?.replace(Regex("<[^>]+>"), " ")
                    ?.let { RichHtmlAstParser.decodeEntities(it).replace(Regex("\\s+"), " ").trim() }
                    ?.ifBlank { "Chapter ${idx + 1}" } ?: "Chapter ${idx + 1}"
                val html = fb2FragmentToHtml(raw)
                val parsed = RichHtmlAstParser.parseHtmlToChapter(html, "fb2_$idx", secTitle, resolver)
                parsed.copy(title = secTitle, footnotes = if (idx == 0) footnotes else parsed.footnotes + footnotes)
            }
        }

        return RichDocumentBook(
            title = title,
            author = author,
            language = lang,
            chapters = chapters.ifEmpty { listOf(RichDocumentChapter("fb2_0", title, emptyList())) },
            embeddedImages = images,
            coverImageBytes = coverBytes,
            formatLabel = "FB2"
        )
    }

    private fun fb2FragmentToHtml(xml: String): String = xml
        .replace(Regex("<title[^>]*>", RegexOption.IGNORE_CASE), "<h2>")
        .replace(Regex("</title>", RegexOption.IGNORE_CASE), "</h2>")
        .replace(Regex("<subtitle[^>]*>", RegexOption.IGNORE_CASE), "<h3>")
        .replace(Regex("</subtitle>", RegexOption.IGNORE_CASE), "</h3>")
        .replace(Regex("<emphasis>", RegexOption.IGNORE_CASE), "<em>")
        .replace(Regex("</emphasis>", RegexOption.IGNORE_CASE), "</em>")
        .replace(Regex("<strikethrough>", RegexOption.IGNORE_CASE), "<s>")
        .replace(Regex("</strikethrough>", RegexOption.IGNORE_CASE), "</s>")
        .replace(Regex("<cite>", RegexOption.IGNORE_CASE), "<blockquote>")
        .replace(Regex("</cite>", RegexOption.IGNORE_CASE), "</blockquote>")
        .replace(Regex("<epigraph>", RegexOption.IGNORE_CASE), "<blockquote>")
        .replace(Regex("</epigraph>", RegexOption.IGNORE_CASE), "</blockquote>")
        .replace(Regex("<empty-line\\s*/>", RegexOption.IGNORE_CASE), "<hr/>")
        .replace(Regex("<a\\b([^>]*)type\\s*=\\s*[\"']note[\"']([^>]*)>", RegexOption.IGNORE_CASE)) { m ->
            val attrs = parseAttrs(m.groupValues[1] + " " + m.groupValues[2])
            val href = attrs["l:href"] ?: attrs["xlink:href"] ?: attrs["href"] ?: ""
            """<a href="$href" epub:type="noteref">"""
        }
        .replace(Regex("<image\\b([^>]*)/?>", RegexOption.IGNORE_CASE)) { m ->
            val attrs = parseAttrs(m.groupValues[1])
            val ref = (attrs["l:href"] ?: attrs["xlink:href"] ?: attrs["href"]).orEmpty().removePrefix("#")
            """<img src="$ref" alt="image"/>"""
        }

    // ---- Word OOXML (.docx) ----

    fun parseDocx(input: InputStream, defaultTitle: String = "Document"): RichDocumentBook {
        val entries = readSafeZipEntries(input) { name ->
            val lower = name.lowercase(Locale.US)
            lower == "word/document.xml" ||
                lower == "word/_rels/document.xml.rels" ||
                lower == "word/footnotes.xml" ||
                lower == "docprops/core.xml" ||
                lower.startsWith("word/media/")
        }

        val docXml = entries["word/document.xml"]?.toString(StandardCharsets.UTF_8)
            ?: throw IllegalArgumentException("Invalid .docx archive: missing word/document.xml")
        val coreXml = entries["docProps/core.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()
        val relsXml = entries["word/_rels/document.xml.rels"]?.toString(StandardCharsets.UTF_8).orEmpty()
        val footnotesXml = entries["word/footnotes.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()

        val title = Regex("""<dc:title[^>]*>(.*?)</dc:title>""", RegexOption.DOT_MATCHES_ALL)
            .find(coreXml)?.groupValues?.get(1)?.let { RichHtmlAstParser.decodeEntities(it.trim()) }
            ?.ifBlank { defaultTitle } ?: defaultTitle
        val author = Regex("""<dc:creator[^>]*>(.*?)</dc:creator>""", RegexOption.DOT_MATCHES_ALL)
            .find(coreXml)?.groupValues?.get(1)?.let { RichHtmlAstParser.decodeEntities(it.trim()) }.orEmpty()

        val relMap = LinkedHashMap<String, String>()
        Regex("""<Relationship\b([^>]*)/?>""").findAll(relsXml).forEach { m ->
            val attrs = parseAttrs(m.groupValues[1])
            val id = attrs["Id"] ?: return@forEach
            val target = attrs["Target"] ?: return@forEach
            relMap[id] = target
        }

        val images = LinkedHashMap<String, ByteArray>()
        entries.forEach { (k, v) ->
            if (k.lowercase(Locale.US).startsWith("word/media/") && images.size < MAX_IMAGES) {
                images[k] = v
            }
        }

        val footnotes = LinkedHashMap<String, RichFootnoteDef>()
        Regex("""<w:footnote\b([^>]*)>(.*?)</w:footnote>""", RegexOption.DOT_MATCHES_ALL).findAll(footnotesXml).forEach { m ->
            val id = parseAttrs(m.groupValues[1])["w:id"] ?: return@forEach
            if (id == "-1" || id == "0") return@forEach
            val blocks = parseDocxFlowBlocks(m.groupValues[2], relMap, images)
            if (blocks.isNotEmpty()) {
                footnotes["fn_$id"] = RichFootnoteDef(id = "fn_$id", label = id, blocks = blocks)
            }
        }

        val bodyMatch = Regex("""<w:body[^>]*>(.*)</w:body>""", RegexOption.DOT_MATCHES_ALL).find(docXml)
        val bodyXml = bodyMatch?.groupValues?.get(1) ?: docXml
        val blocks = parseDocxFlowBlocks(bodyXml, relMap, images)

        return RichDocumentBook(
            title = title,
            author = author,
            chapters = listOf(
                RichDocumentChapter(id = "docx_0", title = title, blocks = blocks, footnotes = footnotes)
            ),
            embeddedImages = images,
            formatLabel = "DOCX"
        )
    }

    private fun parseDocxFlowBlocks(
        xml: String,
        relMap: Map<String, String>,
        images: Map<String, ByteArray>
    ): List<RichDocumentBlock> {
        val blocks = mutableListOf<RichDocumentBlock>()
        val pendingList = mutableListOf<RichListItem>()
        fun flushList() {
            if (pendingList.isNotEmpty()) {
                blocks += RichDocumentBlock.ListBlock(ordered = false, items = pendingList.toList())
                pendingList.clear()
            }
        }

        // Top-level walk for <w:p>, <w:tbl>, <m:oMathPara>
        var pos = 0
        while (pos < xml.length) {
            val nextP = xml.indexOf("<w:p", pos).let { if (it >= 0 && (it + 4 >= xml.length || xml[it + 4] in " >/\t\n")) it else -1 }
            val nextTbl = xml.indexOf("<w:tbl", pos)
            val nextMath = xml.indexOf("<m:oMathPara", pos)
            val candidates = listOfNotNull(
                nextP.takeIf { it >= 0 }?.let { it to "p" },
                nextTbl.takeIf { it >= 0 }?.let { it to "tbl" },
                nextMath.takeIf { it >= 0 }?.let { it to "math" }
            )
            val earliest = candidates.minByOrNull { it.first } ?: break
            val (start, kind) = earliest

            when (kind) {
                "math" -> {
                    val end = xml.indexOf("</m:oMathPara>", start)
                    if (end < 0) break
                    flushList()
                    val mathXml = xml.substring(start, end + "</m:oMathPara>".length)
                    blocks += RichDocumentBlock.MathBlock(extractOmmlText(mathXml), isMathMl = false)
                    pos = end + "</m:oMathPara>".length
                }
                "tbl" -> {
                    val end = findMatchingClose(xml, start, "w:tbl")
                    if (end < 0) break
                    flushList()
                    val tblXml = xml.substring(start, end)
                    val rows = mutableListOf<List<RichTableCell>>()
                    Regex("""<w:tr\b[^>]*>(.*?)</w:tr>""", RegexOption.DOT_MATCHES_ALL).findAll(tblXml).forEach { rm ->
                        val cells = mutableListOf<RichTableCell>()
                        Regex("""<w:tc\b[^>]*>(.*?)</w:tc>""", RegexOption.DOT_MATCHES_ALL).findAll(rm.groupValues[1]).forEach { cm ->
                            val cellXml = cm.groupValues[1]
                            val colSpan = Regex("""<w:gridSpan\b[^>]*w:val="(\d+)"""").find(cellXml)
                                ?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 32) ?: 1
                            val runs = Regex("""<w:p\b[^>]*>(.*?)</w:p>""", RegexOption.DOT_MATCHES_ALL)
                                .findAll(cellXml)
                                .flatMap { pm -> parseDocxRuns(pm.groupValues[1], relMap) }
                                .toList()
                            cells += RichTableCell(runs = runs, colSpan = colSpan, isHeader = rows.isEmpty())
                        }
                        if (cells.isNotEmpty()) rows += cells
                    }
                    if (rows.isNotEmpty()) {
                        blocks += RichDocumentBlock.TableBlock(
                            headers = rows.first(),
                            rows = if (rows.size > 1) rows.drop(1) else emptyList()
                        )
                    }
                    pos = end
                }
                else -> {
                    val end = findMatchingClose(xml, start, "w:p")
                    if (end < 0) break
                    val pXml = xml.substring(start, end)
                    // Check inline image blip
                    Regex("""<a:blip\b[^>]*r:embed="([^"]+)"""").find(pXml)?.let { bm ->
                        val relTarget = relMap[bm.groupValues[1]].orEmpty().removePrefix("/")
                        val mediaPath = if (relTarget.startsWith("word/")) relTarget else "word/$relTarget"
                        val imgBytes = images.entries.firstOrNull { it.key.equals(mediaPath, ignoreCase = true) }?.value
                        if (imgBytes != null) {
                            flushList()
                            blocks += RichDocumentBlock.ImageBlock(imageRef = mediaPath, altText = mediaPath.substringAfterLast('/'), inlineBytes = imgBytes)
                        }
                    }
                    val styleVal = Regex("""<w:pStyle\b[^>]*w:val="([^"]+)"""").find(pXml)?.groupValues?.get(1).orEmpty()
                    val isListItem = pXml.contains("<w:numPr>")
                    val runs = parseDocxRuns(pXml, relMap)
                    val hasText = runs.any { it.text.isNotBlank() || it.inlineMath != null }
                    if (hasText) {
                        when {
                            styleVal.matches(Regex("Heading[1-6]|Title", RegexOption.IGNORE_CASE)) -> {
                                flushList()
                                val level = styleVal.filter(Char::isDigit).toIntOrNull()?.coerceIn(1, 6) ?: 1
                                blocks += RichDocumentBlock.Heading(level = level, runs = runs)
                            }
                            isListItem -> {
                                pendingList += RichListItem(runs = runs)
                            }
                            else -> {
                                flushList()
                                blocks += RichDocumentBlock.Paragraph(runs)
                            }
                        }
                    }
                    pos = end
                }
            }
        }
        flushList()
        return blocks
    }

    private fun parseDocxRuns(pXml: String, relMap: Map<String, String>): List<RichTextRun> {
        val runs = mutableListOf<RichTextRun>()
        var currentHref: String? = null
        val tokens = XML_TAG_REGEX.findAll(pXml).map { it.value }.toList()
        var i = 0
        while (i < tokens.size) {
            val tok = tokens[i]
            if (tok.startsWith("<w:hyperlink")) {
                val rId = parseAttrs(tok)["r:id"]
                currentHref = rId?.let { relMap[it] }
                i++; continue
            }
            if (tok.startsWith("</w:hyperlink")) {
                currentHref = null
                i++; continue
            }
            if (tok.startsWith("<m:oMath")) {
                val buf = StringBuilder(tok)
                i++
                while (i < tokens.size && !tokens[i].startsWith("</m:oMath")) {
                    buf.append(tokens[i]); i++
                }
                if (i < tokens.size) { buf.append(tokens[i]); i++ }
                val expr = extractOmmlText(buf.toString())
                if (expr.isNotBlank()) runs += RichTextRun(text = expr, inlineMath = expr)
                continue
            }
            if (tok.startsWith("<w:r") && (tok.length <= 5 || tok[4] in " >")) {
                val rBuf = StringBuilder()
                i++
                while (i < tokens.size && !tokens[i].startsWith("</w:r>")) {
                    rBuf.append(tokens[i]); i++
                }
                i++
                val rXml = rBuf.toString()
                Regex("""<w:footnoteReference\b[^>]*w:id="(\d+)"""").find(rXml)?.let { fn ->
                    val id = fn.groupValues[1]
                    runs += RichTextRun(
                        text = "[$id]",
                        style = RichInlineStyle(superscript = true, underline = true),
                        footnoteId = "fn_$id"
                    )
                }
                val bold = Regex("""<w:b\b(?![^>]*w:val="(?:0|false)")""").containsMatchIn(rXml)
                val italic = Regex("""<w:i\b(?![^>]*w:val="(?:0|false)")""").containsMatchIn(rXml)
                val underline = Regex("""<w:u\b(?![^>]*w:val="none")""").containsMatchIn(rXml)
                val strike = Regex("""<w:strike\b(?![^>]*w:val="(?:0|false)")""").containsMatchIn(rXml)
                val sup = rXml.contains("""w:val="superscript"""")
                val sub = rXml.contains("""w:val="subscript"""")
                val mono = Regex("""Consolas|Courier|Menlo|Mono""", RegexOption.IGNORE_CASE).containsMatchIn(rXml)
                val style = RichInlineStyle(bold, italic, underline, strike, mono, sup, sub)
                val text = buildString {
                    Regex("""<w:t\b[^>]*>(.*?)</w:t>""", RegexOption.DOT_MATCHES_ALL).findAll(rXml).forEach { tm ->
                        append(RichHtmlAstParser.decodeEntities(tm.groupValues[1]))
                    }
                    if (rXml.contains("<w:tab")) append('\t')
                    if (rXml.contains("<w:br")) append('\n')
                }
                if (text.isNotEmpty()) runs += RichTextRun(text = text, style = style, href = currentHref)
                continue
            }
            i++
        }
        return runs
    }

    private fun extractOmmlText(omml: String): String =
        RichHtmlAstParser.decodeEntities(
            Regex("""<m:t[^>]*>(.*?)</m:t>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(omml)
                .joinToString("") { it.groupValues[1] }
        ).trim()

    // ---- OpenDocument Text (.odt) ----

    fun parseOdt(input: InputStream, defaultTitle: String = "Document"): RichDocumentBook {
        val entries = readSafeZipEntries(input) { name ->
            val lower = name.lowercase(Locale.US)
            lower == "content.xml" || lower == "meta.xml" || lower == "styles.xml" || lower.startsWith("pictures/")
        }
        val contentXml = entries["content.xml"]?.toString(StandardCharsets.UTF_8)
            ?: throw IllegalArgumentException("Invalid .odt archive: missing content.xml")
        val metaXml = entries["meta.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()
        val stylesXml = entries["styles.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()

        val title = Regex("""<dc:title[^>]*>(.*?)</dc:title>""", RegexOption.DOT_MATCHES_ALL)
            .find(metaXml)?.groupValues?.get(1)?.let { RichHtmlAstParser.decodeEntities(it.trim()) }
            ?.ifBlank { defaultTitle } ?: defaultTitle
        val author = Regex("""<(?:dc:creator|meta:initial-creator)[^>]*>(.*?)</(?:dc:creator|meta:initial-creator)>""", RegexOption.DOT_MATCHES_ALL)
            .find(metaXml)?.groupValues?.get(1)?.let { RichHtmlAstParser.decodeEntities(it.trim()) }.orEmpty()

        val styleMap = parseOdtTextStyles(stylesXml + "\n" + contentXml)
        val images = LinkedHashMap<String, ByteArray>()
        entries.forEach { (k, v) ->
            if (k.lowercase(Locale.US).startsWith("pictures/") && images.size < MAX_IMAGES) {
                images[k] = v
            }
        }

        val footnotes = LinkedHashMap<String, RichFootnoteDef>()
        val html = convertOdtBodyToHtml(contentXml, styleMap, footnotes)
        val chapter = RichHtmlAstParser.parseHtmlToChapter(
            html = html,
            chapterId = "odt_0",
            defaultTitle = title,
            imageResolver = { ref -> images[ref] ?: images.entries.firstOrNull { it.key.equals(ref, ignoreCase = true) }?.value }
        )
        return RichDocumentBook(
            title = title,
            author = author,
            chapters = listOf(chapter.copy(title = title, footnotes = chapter.footnotes + footnotes)),
            embeddedImages = images,
            formatLabel = "ODT"
        )
    }

    private fun parseOdtTextStyles(xml: String): Map<String, RichInlineStyle> {
        val map = LinkedHashMap<String, RichInlineStyle>()
        Regex("""<style:style\b([^>]*)>(.*?)</style:style>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            val name = parseAttrs(m.groupValues[1])["style:name"] ?: return@forEach
            val body = m.groupValues[2]
            val textProps = Regex("""<style:text-properties\b([^>]*)/?>""").find(body)?.groupValues?.get(1).orEmpty()
            if (textProps.isEmpty()) return@forEach
            val attrs = parseAttrs(textProps)
            map[name] = RichInlineStyle(
                bold = attrs["fo:font-weight"] == "bold",
                italic = attrs["fo:font-style"] == "italic",
                underline = attrs["style:text-underline-style"].let { !it.isNullOrBlank() && it != "none" },
                strikethrough = attrs["style:text-line-through-style"].let { !it.isNullOrBlank() && it != "none" },
                code = attrs["style:font-name"]?.contains("mono", ignoreCase = true) == true ||
                    attrs["fo:font-family"]?.contains("courier", ignoreCase = true) == true
            )
        }
        return map
    }

    private fun convertOdtBodyToHtml(
        contentXml: String,
        styles: Map<String, RichInlineStyle>,
        footnotes: MutableMap<String, RichFootnoteDef>
    ): String {
        val body = Regex("""<office:text[^>]*>(.*)</office:text>""", RegexOption.DOT_MATCHES_ALL)
            .find(contentXml)?.groupValues?.get(1) ?: contentXml

        var work = Regex("""<text:note\b([^>]*)>(.*?)</text:note>""", RegexOption.DOT_MATCHES_ALL).replace(body) { m ->
            val id = parseAttrs(m.groupValues[1])["text:id"] ?: "fn_${footnotes.size + 1}"
            val citation = Regex("""<text:note-citation[^>]*>(.*?)</text:note-citation>""").find(m.groupValues[2])?.groupValues?.get(1)?.trim() ?: id
            val noteBody = Regex("""<text:note-body[^>]*>(.*?)</text:note-body>""", RegexOption.DOT_MATCHES_ALL)
                .find(m.groupValues[2])?.groupValues?.get(1).orEmpty()
            val plain = RichHtmlAstParser.decodeEntities(noteBody.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()
            footnotes[id] = RichFootnoteDef(id, citation, listOf(RichDocumentBlock.Paragraph(listOf(RichTextRun(plain)))))
            """<a href="#$id" epub:type="noteref">[$citation]</a>"""
        }

        work = Regex("""<text:h\b([^>]*)>(.*?)</text:h>""", RegexOption.DOT_MATCHES_ALL).replace(work) { m ->
            val lvl = parseAttrs(m.groupValues[1])["text:outline-level"]?.toIntOrNull()?.coerceIn(1, 6) ?: 2
            "<h$lvl>${m.groupValues[2]}</h$lvl>"
        }
        work = Regex("""<text:span\b([^>]*)>(.*?)</text:span>""", RegexOption.DOT_MATCHES_ALL).replace(work) { m ->
            val s = styles[parseAttrs(m.groupValues[1])["text:style-name"]]
            var inner = m.groupValues[2]
            if (s != null) {
                if (s.code) inner = "<code>$inner</code>"
                if (s.bold) inner = "<strong>$inner</strong>"
                if (s.italic) inner = "<em>$inner</em>"
                if (s.underline) inner = "<u>$inner</u>"
                if (s.strikethrough) inner = "<s>$inner</s>"
            }
            inner
        }
        return work
            .replace(Regex("<text:p\\b[^>]*>"), "<p>")
            .replace("</text:p>", "</p>")
            .replace(Regex("<text:list\\b[^>]*>"), "<ul>")
            .replace("</text:list>", "</ul>")
            .replace(Regex("<text:list-item\\b[^>]*>"), "<li>")
            .replace("</text:list-item>", "</li>")
            .replace(Regex("<table:table\\b[^>]*>"), "<table>")
            .replace("</table:table>", "</table>")
            .replace(Regex("<table:table-row\\b[^>]*>"), "<tr>")
            .replace("</table:table-row>", "</tr>")
            .replace(Regex("<table:table-cell\\b([^>]*)>")) { m ->
                val cs = parseAttrs(m.groupValues[1])["table:number-columns-spanned"]
                if (cs != null) """<td colspan="$cs">""" else "<td>"
            }
            .replace("</table:table-cell>", "</td>")
            .replace(Regex("<text:a\\b([^>]*)>")) { m ->
                val href = parseAttrs(m.groupValues[1])["xlink:href"].orEmpty()
                """<a href="$href">"""
            }
            .replace("</text:a>", "</a>")
            .replace(Regex("<draw:image\\b([^>]*)/?>")) { m ->
                val href = parseAttrs(m.groupValues[1])["xlink:href"].orEmpty()
                """<img src="$href" alt="image"/>"""
            }
            .replace("<text:line-break/>", "<br/>")
            .replace("<text:s/>", " ")
    }

    // ---- Helpers ----

    private fun readSafeZipEntries(
        input: InputStream,
        keepPredicate: (String) -> Boolean
    ): LinkedHashMap<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        var total = 0
        var count = 0
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                count++
                if (count > MAX_ZIP_ENTRIES) break
                val cleanPath = ArchiveSecurityValidator.sanitizeEntryPath(entry.name).joinToString("/")
                if (!entry.isDirectory && keepPredicate(cleanPath)) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        if (out.size() + n > MAX_ENTRY_BYTES || total + n > MAX_TOTAL_BYTES) {
                            throw IllegalArgumentException("Document archive entry exceeds safe memory limit.")
                        }
                        out.write(buf, 0, n)
                        total += n
                    }
                    result[cleanPath] = out.toByteArray()
                }
                zis.closeEntry()
            }
        }
        return result
    }

    private fun detectXmlCharset(bytes: ByteArray): Charset {
        val probe = String(bytes, 0, bytes.size.coerceAtMost(256), StandardCharsets.ISO_8859_1)
        val enc = Regex("""encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(probe)?.groupValues?.get(1)?.trim()
        return if (!enc.isNullOrBlank()) {
            runCatching { Charset.forName(enc) }.getOrDefault(StandardCharsets.UTF_8)
        } else {
            StandardCharsets.UTF_8
        }
    }

    private fun parseAttrs(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        ATTR_REGEX.findAll(raw).forEach { m ->
            map[m.groupValues[1]] = m.groupValues[2].ifEmpty { m.groupValues[3] }
        }
        return map
    }

    private fun findMatchingClose(xml: String, openStart: Int, tagName: String): Int {
        val openPat = "<$tagName"
        val closePat = "</$tagName>"
        var depth = 0
        var i = openStart
        while (i < xml.length) {
            val nextOpen = xml.indexOf(openPat, i)
            val nextClose = xml.indexOf(closePat, i)
            if (nextClose < 0) return -1
            if (nextOpen in 0 until nextClose) {
                val afterChar = xml.getOrNull(nextOpen + openPat.length)
                if (afterChar == null || afterChar in " >/\t\r\n") {
                    val tagEnd = xml.indexOf('>', nextOpen)
                    if (tagEnd > 0 && xml[tagEnd - 1] == '/') {
                        if (depth == 0) return tagEnd + 1
                        i = tagEnd + 1
                        continue
                    }
                    depth++
                }
                i = nextOpen + openPat.length
            } else {
                depth--
                i = nextClose + closePat.length
                if (depth <= 0) return i
            }
        }
        return -1
    }
}
