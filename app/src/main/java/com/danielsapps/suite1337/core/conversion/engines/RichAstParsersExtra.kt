package com.danielsapps.suite1337.core.conversion.engines

import android.content.Context
import com.danielsapps.suite1337.core.documents.kindle.KindleUnpackerEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfOutlineParser
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichHtmlAstParser
import com.danielsapps.suite1337.core.documents.rich.RichInlineStyle
import com.danielsapps.suite1337.core.documents.rich.RichMarkdownAstParser
import com.danielsapps.suite1337.core.documents.rich.RichOfficeAndFb2Parsers
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubEntrySource
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubParserEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.mozilla.universalchardet.UniversalDetector
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipInputStream

data class ExtractedAttachment(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray
)

data class SlideDeckPage(
    val index: Int,
    val title: String,
    val lines: List<String>,
    val speakerNotes: String = ""
)

data class RichParsedBundle(
    val book: RichDocumentBook,
    val attachments: List<ExtractedAttachment> = emptyList(),
    val slides: List<SlideDeckPage> = emptyList(),
    val iWorkPreviewPdfBytes: ByteArray? = null
)

/**
 * Extends existing `KindleUnpackerEngine`, `RichOfficeAndFb2Parsers`, `RichHtmlAstParser`,
 * `RichMarkdownAstParser`, and `EpubParserEngine` with EPUB 3, RTF, TXT, digital PDF,
 * `.eml`/`.mbox` (with attachments), `.pptx`/`.odp`/`.oxps`/`.xps`, and Apple iWork unpackers.
 */
object RichAstParsersExtra {

    private const val MAX_ZIP_ENTRY_BYTES = 64 * 1024 * 1024

    fun parseToBundle(
        context: Context?,
        sourceExt: String,
        displayName: String,
        bytes: ByteArray
    ): RichParsedBundle {
        val defaultTitle = displayName.substringBeforeLast('.').ifBlank { "Document" }
        val ext = sourceExt.lowercase(Locale.US)
        return when (ext) {
            "mobi", "azw", "azw3", "kf8" -> RichParsedBundle(
                book = KindleUnpackerEngine.unpackFromBytes(bytes, defaultTitle)
            )
            "fb2" -> RichParsedBundle(
                book = RichOfficeAndFb2Parsers.parseFb2(bytes, defaultTitle)
            )
            "fb2.zip" -> RichParsedBundle(
                book = ByteArrayInputStream(bytes).use {
                    RichOfficeAndFb2Parsers.parseFb2Zip(it, defaultTitle)
                }
            )
            "epub" -> RichParsedBundle(book = parseEpubToBook(bytes, defaultTitle))
            "docx" -> RichParsedBundle(
                book = ByteArrayInputStream(bytes).use {
                    RichOfficeAndFb2Parsers.parseDocx(it, defaultTitle)
                }
            )
            "odt" -> RichParsedBundle(
                book = ByteArrayInputStream(bytes).use {
                    RichOfficeAndFb2Parsers.parseOdt(it, defaultTitle)
                }
            )
            "rtf" -> RichParsedBundle(book = parseRtfToBook(bytes, defaultTitle))
            "html", "xhtml", "htm" -> {
                val html = decodeTextWithCharset(bytes)
                val ch = RichHtmlAstParser.parseHtmlToChapter(html, "ch_001", defaultTitle)
                RichParsedBundle(book = RichDocumentBook(title = ch.title.ifBlank { defaultTitle }, chapters = listOf(ch), formatLabel = "HTML"))
            }
            "md", "markdown" -> {
                val md = decodeTextWithCharset(bytes)
                val ch = RichMarkdownAstParser.parseMarkdownToChapter(md, "ch_001", defaultTitle)
                RichParsedBundle(book = RichDocumentBook(title = ch.title.ifBlank { defaultTitle }, chapters = listOf(ch), formatLabel = "Markdown"))
            }
            "txt" -> RichParsedBundle(book = parsePlainTextToBook(bytes, defaultTitle))
            "pdf" -> RichParsedBundle(book = parseDigitalPdfToBook(context, bytes, defaultTitle))
            "eml" -> parseEmlToBundle(bytes, defaultTitle)
            "mbox" -> parseMboxToBundle(bytes, defaultTitle)
            "pptx" -> parsePptxToBundle(bytes, defaultTitle)
            "odp" -> parseOdpToBundle(bytes, defaultTitle)
            "oxps", "xps" -> parseXpsToBundle(bytes, defaultTitle)
            "pages", "numbers", "key" -> unpackIWorkBundle(bytes, defaultTitle, ext)
            else -> RichParsedBundle(book = parsePlainTextToBook(bytes, defaultTitle))
        }
    }

    fun parseEpubToBook(bytes: ByteArray, defaultTitle: String): RichDocumentBook {
        val entries = readZipEntries(bytes)
        val source = object : EpubEntrySource {
            override fun listPaths(): List<String> = entries.keys.toList()
            override fun readBytes(entryPath: String): ByteArray? {
                val clean = entryPath.trimStart('/')
                return entries[clean] ?: entries.entries.firstOrNull { it.key.equals(clean, true) }?.value
            }
            override fun close() = Unit
        }
        val pkg = EpubParserEngine.parsePackage(source)
        val embeddedImages = LinkedHashMap<String, ByteArray>()
        entries.forEach { (k, v) ->
            val lower = k.lowercase(Locale.US)
            if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".webp") || lower.endsWith(".gif")
            ) {
                embeddedImages[k] = v
            }
        }
        val coverBytes = pkg.metadata.coverResolvedPath?.let { path ->
            source.readBytes(path) ?: embeddedImages[path]
        }
        val tocTitleBySpine = pkg.toc.associate { it.spineIndex to it.title }
        val chapters = pkg.spine.mapIndexedNotNull { idx, spineItem ->
            val raw = source.readBytes(spineItem.resolvedPath) ?: return@mapIndexedNotNull null
            val html = raw.toString(StandardCharsets.UTF_8)
            val fallbackTitle = tocTitleBySpine[idx] ?: "Chapter ${idx + 1}"
            val ch = RichHtmlAstParser.parseHtmlToChapter(
                html = html,
                chapterId = "ch_${idx + 1}",
                defaultTitle = fallbackTitle,
                imageResolver = { ref ->
                    val resolved = resolveRelative(spineItem.resolvedPath, ref)
                    embeddedImages[resolved] ?: embeddedImages.entries.firstOrNull { it.key.endsWith(ref.substringAfterLast('/'), true) }?.value
                }
            )
            val isCoverWrapper = coverBytes != null && (
                !spineItem.linear ||
                    spineItem.idRef.equals("cover", ignoreCase = true) ||
                    spineItem.resolvedPath.substringAfterLast('/').equals("cover.xhtml", ignoreCase = true)
                )
            if (isCoverWrapper && ch.blocks.all { it is RichDocumentBlock.ImageBlock }) return@mapIndexedNotNull null
            ch.copy(title = tocTitleBySpine[idx]?.takeIf { it.isNotBlank() } ?: ch.title)
        }.ifEmpty {
            listOf(RichDocumentChapter("ch_1", defaultTitle, emptyList()))
        }
        return RichDocumentBook(
            title = pkg.metadata.title.ifBlank { defaultTitle },
            author = pkg.metadata.author,
            language = pkg.metadata.language,
            chapters = chapters,
            embeddedImages = embeddedImages,
            coverImageBytes = coverBytes,
            formatLabel = "EPUB"
        )
    }

    fun parseRtfToBook(bytes: ByteArray, defaultTitle: String): RichDocumentBook {
        val raw = String(bytes, StandardCharsets.ISO_8859_1)
        val blocks = mutableListOf<RichDocumentBlock>()
        val runs = mutableListOf<RichTextRun>()
        val textBuf = StringBuilder()

        data class RtfState(
            val style: RichInlineStyle = RichInlineStyle(),
            val skipGroup: Boolean = false
        )

        val stack = ArrayDeque<RtfState>().apply { addLast(RtfState()) }
        var cur = RtfState()
        val skippedDestinations = setOf(
            "fonttbl", "colortbl", "stylesheet", "info", "pict", "object",
            "header", "footer", "listtable", "listoverridetable", "xmlnstbl", "rsidtbl"
        )

        fun flushRun() {
            if (textBuf.isNotEmpty()) {
                runs += RichTextRun(text = textBuf.toString(), style = cur.style)
                textBuf.setLength(0)
            }
        }

        fun flushParagraph() {
            flushRun()
            if (runs.isNotEmpty()) {
                val combined = runs.joinToString("") { it.text }.trim()
                if (combined.isNotEmpty()) {
                    blocks += RichDocumentBlock.Paragraph(runs.toList())
                }
                runs.clear()
            }
        }

        var i = 0
        val n = raw.length
        while (i < n) {
            when (val ch = raw[i]) {
                '{' -> {
                    flushRun()
                    stack.addLast(cur)
                    i++
                }
                '}' -> {
                    flushRun()
                    if (stack.size > 1) {
                        cur = stack.removeLast()
                    }
                    i++
                }
                '\\' -> {
                    if (i + 1 >= n) break
                    val next = raw[i + 1]
                    when (next) {
                        '\\', '{', '}' -> {
                            if (!cur.skipGroup) textBuf.append(next)
                            i += 2
                        }
                        '\'' -> {
                            if (i + 3 < n) {
                                val hex = raw.substring(i + 2, i + 4).toIntOrNull(16)
                                if (!cur.skipGroup && hex != null) textBuf.append(hex.toChar())
                                i += 4
                            } else i += 2
                        }
                        '*' -> {
                            cur = cur.copy(skipGroup = true)
                            i += 2
                        }
                        '\n', '\r' -> {
                            if (!cur.skipGroup) flushParagraph()
                            i += 2
                        }
                        '~' -> {
                            if (!cur.skipGroup) textBuf.append(' ')
                            i += 2
                        }
                        else -> {
                            var j = i + 1
                            while (j < n && raw[j].isLetter()) j++
                            val word = raw.substring(i + 1, j).lowercase(Locale.US)
                            var k = j
                            var neg = false
                            if (k < n && raw[k] == '-') { neg = true; k++ }
                            val numStart = k
                            while (k < n && raw[k].isDigit()) k++
                            val param = if (k > numStart) {
                                raw.substring(numStart, k).toIntOrNull()?.let { if (neg) -it else it }
                            } else null
                            if (k < n && raw[k] == ' ') k++

                            if (word in skippedDestinations) {
                                cur = cur.copy(skipGroup = true)
                            } else if (!cur.skipGroup) {
                                when (word) {
                                    "b" -> { flushRun(); cur = cur.copy(style = cur.style.copy(bold = param != 0)) }
                                    "i" -> { flushRun(); cur = cur.copy(style = cur.style.copy(italic = param != 0)) }
                                    "ul" -> { flushRun(); cur = cur.copy(style = cur.style.copy(underline = param != 0)) }
                                    "ulnone" -> { flushRun(); cur = cur.copy(style = cur.style.copy(underline = false)) }
                                    "strike" -> { flushRun(); cur = cur.copy(style = cur.style.copy(strikethrough = param != 0)) }
                                    "super" -> { flushRun(); cur = cur.copy(style = cur.style.copy(superscript = true, subscript = false)) }
                                    "sub" -> { flushRun(); cur = cur.copy(style = cur.style.copy(subscript = true, superscript = false)) }
                                    "nosupersub" -> { flushRun(); cur = cur.copy(style = cur.style.copy(superscript = false, subscript = false)) }
                                    "plain" -> { flushRun(); cur = cur.copy(style = RichInlineStyle()) }
                                    "par", "line", "row" -> flushParagraph()
                                    "tab", "cell" -> textBuf.append("  ")
                                    "u" -> {
                                        if (param != null) {
                                            val code = if (param < 0) param + 65536 else param
                                            textBuf.append(code.toChar())
                                            if (k < n && raw[k] == '?') k++
                                        }
                                    }
                                    "emdash" -> textBuf.append('—')
                                    "endash" -> textBuf.append('–')
                                    "lquote" -> textBuf.append('‘')
                                    "rquote" -> textBuf.append('’')
                                    "ldblquote" -> textBuf.append('“')
                                    "rdblquote" -> textBuf.append('”')
                                }
                            }
                            i = k
                        }
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (!cur.skipGroup) textBuf.append(ch)
                    i++
                }
            }
        }
        flushParagraph()
        return RichDocumentBook(
            title = defaultTitle,
            chapters = listOf(RichDocumentChapter("ch_1", defaultTitle, blocks)),
            formatLabel = "RTF"
        )
    }

    fun parsePlainTextToBook(bytes: ByteArray, defaultTitle: String): RichDocumentBook {
        val text = decodeTextWithCharset(bytes).replace("\r\n", "\n").replace('\r', '\n')
        val paragraphs = text.split(Regex("\n{2,}"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { p -> RichDocumentBlock.Paragraph(listOf(RichTextRun(p))) }
        return RichDocumentBook(
            title = defaultTitle,
            chapters = listOf(RichDocumentChapter("ch_1", defaultTitle, paragraphs)),
            formatLabel = "TXT"
        )
    }

    fun parseDigitalPdfToBook(
        context: Context?,
        bytes: ByteArray,
        defaultTitle: String
    ): RichDocumentBook {
        PdfBoxInitializer.ensureInitialized(context)
        val outline = runCatching { PdfOutlineParser.parseFromBytes(bytes) }.getOrDefault(emptyList())
        val extractedImages = runCatching { PdfBoxProEngine.extractEmbeddedImages(context, bytes) }
            .getOrDefault(emptyList())
        val embeddedMap = LinkedHashMap<String, ByteArray>()
        extractedImages.take(24).forEachIndexed { idx, img ->
            val name = "pdf_img_${idx + 1}.${img.format.ifBlank { "png" }.lowercase(Locale.US)}"
            embeddedMap[name] = img.bytes
        }

        val chapters = mutableListOf<RichDocumentChapter>()
        PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            val totalPages = doc.numberOfPages.coerceAtLeast(0)
            val stripper = PDFTextStripper()
            val bookmarks = outline.filter { it.pageIndex in 0 until totalPages }
                .sortedBy { it.pageIndex }
                .distinctBy { it.pageIndex }
            if (bookmarks.isNotEmpty()) {
                bookmarks.forEachIndexed { idx, bm ->
                    val startPage = bm.pageIndex + 1
                    val endPage = if (idx + 1 < bookmarks.size) bookmarks[idx + 1].pageIndex else totalPages
                    stripper.startPage = startPage
                    stripper.endPage = endPage.coerceAtLeast(startPage)
                    val txt = stripper.getText(doc).orEmpty()
                    val blocks = textToParagraphBlocks(txt)
                    chapters += RichDocumentChapter("ch_${idx + 1}", bm.title.ifBlank { "Section ${idx + 1}" }, blocks)
                }
            } else {
                val txt = stripper.getText(doc).orEmpty()
                chapters += RichDocumentChapter("ch_1", defaultTitle, textToParagraphBlocks(txt))
            }
        }
        return RichDocumentBook(
            title = defaultTitle,
            chapters = chapters.ifEmpty { listOf(RichDocumentChapter("ch_1", defaultTitle, emptyList())) },
            embeddedImages = embeddedMap,
            formatLabel = "PDF"
        )
    }

    fun parseEmlToBundle(bytes: ByteArray, defaultTitle: String): RichParsedBundle {
        val raw = String(bytes, StandardCharsets.ISO_8859_1)
        val (chapter, attachments, subject) = parseSingleMimeMessage(raw, "msg_1", defaultTitle)
        return RichParsedBundle(
            book = RichDocumentBook(
                title = subject.ifBlank { defaultTitle },
                chapters = listOf(chapter),
                formatLabel = "EML"
            ),
            attachments = attachments
        )
    }

    fun parseMboxToBundle(bytes: ByteArray, defaultTitle: String): RichParsedBundle {
        val raw = String(bytes, StandardCharsets.ISO_8859_1).replace("\r\n", "\n")
        val parts = raw.split(Regex("(?m)^From \\S+.*$"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val chapters = mutableListOf<RichDocumentChapter>()
        val allAttachments = mutableListOf<ExtractedAttachment>()
        parts.forEachIndexed { idx, msg ->
            val (ch, atts) = parseSingleMimeMessage(msg, "msg_${idx + 1}", "Message ${idx + 1}")
            chapters += ch
            allAttachments += atts
        }
        return RichParsedBundle(
            book = RichDocumentBook(
                title = defaultTitle,
                chapters = chapters.ifEmpty { listOf(RichDocumentChapter("msg_1", defaultTitle, emptyList())) },
                formatLabel = "MBOX"
            ),
            attachments = allAttachments
        )
    }

    private fun parseSingleMimeMessage(
        rawMsg: String,
        chapterId: String,
        fallbackTitle: String
    ): Triple<RichDocumentChapter, List<ExtractedAttachment>, String> {
        val normalized = rawMsg.replace("\r\n", "\n")
        val splitIdx = normalized.indexOf("\n\n")
        val headerBlock = if (splitIdx >= 0) normalized.substring(0, splitIdx) else normalized
        val bodyBlock = if (splitIdx >= 0) normalized.substring(splitIdx + 2) else ""
        val headers = parseRfc5322Headers(headerBlock)

        val subject = decodeRfc2047(headers["subject"].orEmpty()).ifBlank { fallbackTitle }
        val from = decodeRfc2047(headers["from"].orEmpty())
        val to = decodeRfc2047(headers["to"].orEmpty())
        val date = headers["date"].orEmpty()

        val htmlParts = mutableListOf<String>()
        val textParts = mutableListOf<String>()
        val attachments = mutableListOf<ExtractedAttachment>()

        collectMimeParts(headers, bodyBlock, htmlParts, textParts, attachments)

        val blocks = mutableListOf<RichDocumentBlock>()
        blocks += RichDocumentBlock.Heading(1, listOf(RichTextRun(subject)))
        val metaLines = buildList {
            if (from.isNotBlank()) add("From: $from")
            if (to.isNotBlank()) add("To: $to")
            if (date.isNotBlank()) add("Date: $date")
        }
        if (metaLines.isNotEmpty()) {
            blocks += RichDocumentBlock.BlockQuote(
                metaLines.map { RichDocumentBlock.Paragraph(listOf(RichTextRun(it))) }
            )
        }
        if (htmlParts.isNotEmpty()) {
            val ch = RichHtmlAstParser.parseHtmlToChapter(htmlParts.joinToString("\n"), chapterId, subject)
            blocks += ch.blocks
        } else if (textParts.isNotEmpty()) {
            blocks += textToParagraphBlocks(textParts.joinToString("\n\n"))
        }
        if (attachments.isNotEmpty()) {
            blocks += RichDocumentBlock.ThematicBreak
            blocks += RichDocumentBlock.Paragraph(
                listOf(RichTextRun("Attachments: " + attachments.joinToString(", ") { it.fileName }, RichInlineStyle(italic = true)))
            )
        }
        return Triple(RichDocumentChapter(chapterId, subject, blocks), attachments, subject)
    }

    private fun collectMimeParts(
        headers: Map<String, String>,
        body: String,
        htmlParts: MutableList<String>,
        textParts: MutableList<String>,
        attachments: MutableList<ExtractedAttachment>
    ) {
        val contentType = headers["content-type"].orEmpty()
        val ctLower = contentType.lowercase(Locale.US)
        val encoding = headers["content-transfer-encoding"].orEmpty().trim().lowercase(Locale.US)
        val disposition = headers["content-disposition"].orEmpty()

        val boundary = extractParam(contentType, "boundary")
        if (ctLower.startsWith("multipart/") && !boundary.isNullOrBlank()) {
            val delim = "--$boundary"
            val rawParts = body.split(delim)
            for (part in rawParts.drop(1)) {
                val trimmed = part.trimStart('\r', '\n')
                if (trimmed.startsWith("--")) break
                val sIdx = trimmed.indexOf("\n\n")
                if (sIdx < 0) continue
                val subHeaders = parseRfc5322Headers(trimmed.substring(0, sIdx))
                val subBody = trimmed.substring(sIdx + 2).trimEnd('\r', '\n')
                collectMimeParts(subHeaders, subBody, htmlParts, textParts, attachments)
            }
            return
        }

        val decodedBytes = when (encoding) {
            "base64" -> runCatching {
                Base64.getMimeDecoder().decode(body.trim())
            }.getOrDefault(body.toByteArray(StandardCharsets.UTF_8))
            "quoted-printable" -> decodeQuotedPrintable(body)
            else -> body.toByteArray(StandardCharsets.UTF_8)
        }
        val filename = extractParam(disposition, "filename") ?: extractParam(contentType, "name")
        val isAttachment = disposition.lowercase(Locale.US).startsWith("attachment") || !filename.isNullOrBlank()
        val mime = contentType.substringBefore(';').trim().lowercase(Locale.US).ifBlank { "text/plain" }

        if (isAttachment && !filename.isNullOrBlank() && !mime.startsWith("text/html")) {
            val safeName = ArchiveSecurityValidator.sanitizeEntryPathOrNull(decodeRfc2047(filename))
                ?.substringAfterLast('/')
                ?: "attachment_${attachments.size + 1}.bin"
            attachments += ExtractedAttachment(safeName, mime, decodedBytes)
        } else if (mime.contains("html")) {
            htmlParts += decodeTextWithCharset(decodedBytes)
        } else if (mime.startsWith("text/")) {
            textParts += decodeTextWithCharset(decodedBytes)
        } else {
            val ext = mime.substringAfter('/', "bin").take(8)
            val name = filename?.let { decodeRfc2047(it) } ?: "part_${attachments.size + 1}.$ext"
            attachments += ExtractedAttachment(name, mime, decodedBytes)
        }
    }

    fun parsePptxToBundle(bytes: ByteArray, defaultTitle: String): RichParsedBundle {
        val entries = readZipEntries(bytes)
        val slideRegex = Regex("""^ppt/slides/slide(\d+)\.xml$""", RegexOption.IGNORE_CASE)
        val slideEntries = entries.keys.mapNotNull { k ->
            slideRegex.matchEntire(k)?.let { m -> m.groupValues[1].toInt() to k }
        }.sortedBy { it.first }
        val slides = slideEntries.map { (num, path) ->
            val xml = entries[path]?.toString(StandardCharsets.UTF_8).orEmpty()
            val paras = extractXmlParagraphs(xml, "a:p", "a:t")
            val notesXml = entries["ppt/notesSlides/notesSlide$num.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()
            val notes = extractXmlParagraphs(notesXml, "a:p", "a:t").joinToString("\n").trim()
            SlideDeckPage(
                index = num,
                title = paras.firstOrNull()?.take(80) ?: "Slide $num",
                lines = if (paras.size > 1) paras.drop(1) else paras,
                speakerNotes = notes
            )
        }
        val chapters = slides.map { s ->
            val blocks = buildList {
                add(RichDocumentBlock.Heading(2, listOf(RichTextRun(s.title))))
                s.lines.forEach { add(RichDocumentBlock.Paragraph(listOf(RichTextRun(it)))) }
                if (s.speakerNotes.isNotBlank()) {
                    add(RichDocumentBlock.BlockQuote(listOf(RichDocumentBlock.Paragraph(listOf(RichTextRun("Notes: ${s.speakerNotes}"))))))
                }
            }
            RichDocumentChapter("slide_${s.index}", s.title, blocks)
        }.ifEmpty { listOf(RichDocumentChapter("slide_1", defaultTitle, emptyList())) }
        return RichParsedBundle(
            book = RichDocumentBook(title = defaultTitle, chapters = chapters, formatLabel = "PPTX"),
            slides = slides
        )
    }

    fun parseOdpToBundle(bytes: ByteArray, defaultTitle: String): RichParsedBundle {
        val entries = readZipEntries(bytes)
        val contentXml = entries["content.xml"]?.toString(StandardCharsets.UTF_8).orEmpty()
        val pageMatches = Regex("""<draw:page\b[^>]*>(.*?)</draw:page>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(contentXml).toList()
        val slides = pageMatches.mapIndexed { idx, m ->
            val body = m.groupValues[1]
            val notesMatch = Regex("""<presentation:notes\b[^>]*>(.*?)</presentation:notes>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(body)
            val mainBody = notesMatch?.let { body.removeRange(it.range) } ?: body
            val paras = Regex("""<text:p\b[^>]*>(.*?)</text:p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .findAll(mainBody)
                .map { stripXmlTags(it.groupValues[1]).trim() }
                .filter { it.isNotEmpty() }
                .toList()
            val notes = notesMatch?.let {
                Regex("""<text:p\b[^>]*>(.*?)</text:p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .findAll(it.groupValues[1])
                    .map { p -> stripXmlTags(p.groupValues[1]).trim() }
                    .filter { t -> t.isNotEmpty() }
                    .joinToString("\n")
            }.orEmpty()
            SlideDeckPage(idx + 1, paras.firstOrNull()?.take(80) ?: "Slide ${idx + 1}", if (paras.size > 1) paras.drop(1) else paras, notes)
        }
        val chapters = slides.map { s ->
            RichDocumentChapter(
                "slide_${s.index}",
                s.title,
                buildList {
                    add(RichDocumentBlock.Heading(2, listOf(RichTextRun(s.title))))
                    s.lines.forEach { add(RichDocumentBlock.Paragraph(listOf(RichTextRun(it)))) }
                }
            )
        }.ifEmpty { listOf(RichDocumentChapter("slide_1", defaultTitle, emptyList())) }
        return RichParsedBundle(RichDocumentBook(title = defaultTitle, chapters = chapters, formatLabel = "ODP"), slides = slides)
    }

    fun parseXpsToBundle(bytes: ByteArray, defaultTitle: String): RichParsedBundle {
        val entries = readZipEntries(bytes)
        val fpageRegex = Regex("""(?:^|/)(\d+)\.fpage$""", RegexOption.IGNORE_CASE)
        val pages = entries.keys.mapNotNull { k ->
            fpageRegex.find(k)?.let { it.groupValues[1].toInt() to k }
        }.sortedBy { it.first }
        val slides = pages.map { (num, path) ->
            val xml = entries[path]?.toString(StandardCharsets.UTF_8).orEmpty()
            val texts = Regex("""UnicodeString="([^"]*)"""")
                .findAll(xml)
                .map { decodeBasicEntities(it.groupValues[1]).trim() }
                .filter { it.isNotEmpty() }
                .toList()
            SlideDeckPage(num, "Page $num", texts)
        }
        val chapters = slides.map { s ->
            RichDocumentChapter("page_${s.index}", s.title, s.lines.map { RichDocumentBlock.Paragraph(listOf(RichTextRun(it))) })
        }.ifEmpty { listOf(RichDocumentChapter("page_1", defaultTitle, emptyList())) }
        return RichParsedBundle(RichDocumentBook(title = defaultTitle, chapters = chapters, formatLabel = "XPS"), slides = slides)
    }

    fun unpackIWorkBundle(bytes: ByteArray, defaultTitle: String, ext: String): RichParsedBundle {
        val entries = readZipEntries(bytes)
        val previewPdf = entries.entries.firstOrNull {
            it.key.equals("QuickLook/Preview.pdf", ignoreCase = true) ||
                it.key.endsWith("/QuickLook/Preview.pdf", ignoreCase = true)
        }?.value
        val attachments = mutableListOf<ExtractedAttachment>()
        entries.forEach { (k, v) ->
            val lower = k.lowercase(Locale.US)
            if (lower == "quicklook/preview.pdf" || lower.endsWith("/quicklook/preview.pdf")) {
                attachments += ExtractedAttachment("Preview.pdf", "application/pdf", v)
            } else if (lower.startsWith("data/") || lower.contains("/data/") || lower.startsWith("quicklook/thumbnail")) {
                val cleanName = k.substringAfterLast('/')
                if (cleanName.isNotBlank()) {
                    attachments += ExtractedAttachment(cleanName, guessMediaMime(cleanName), v)
                }
            }
        }
        val cover = entries.entries.firstOrNull {
            it.key.endsWith("QuickLook/Thumbnail.jpg", true) || it.key.endsWith("QuickLook/Thumbnail.png", true)
        }?.value
        val label = ext.uppercase(Locale.US)
        val blocks = buildList {
            add(RichDocumentBlock.Heading(1, listOf(RichTextRun("$defaultTitle ($label)"))))
            add(RichDocumentBlock.Paragraph(listOf(RichTextRun("Extracted ${attachments.size} embedded asset(s) from Apple iWork archive."))))
        }
        return RichParsedBundle(
            book = RichDocumentBook(title = defaultTitle, chapters = listOf(RichDocumentChapter("iwork_1", defaultTitle, blocks)), coverImageBytes = cover, formatLabel = label),
            attachments = attachments,
            iWorkPreviewPdfBytes = previewPdf
        )
    }

    internal fun readZipEntries(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val map = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val safe = ArchiveSecurityValidator.sanitizeEntryPathOrNull(entry.name)
                    if (safe != null) {
                        val bos = ByteArrayOutputStream()
                        val buf = ByteArray(16 * 1024)
                        var total = 0
                        while (true) {
                            val r = zis.read(buf)
                            if (r <= 0) break
                            total += r
                            if (total > MAX_ZIP_ENTRY_BYTES) break
                            bos.write(buf, 0, r)
                        }
                        if (total <= MAX_ZIP_ENTRY_BYTES) {
                            map[safe] = bos.toByteArray()
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return map
    }

    private fun decodeTextWithCharset(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        val detector = UniversalDetector(null)
        detector.handleData(bytes, 0, bytes.size.coerceAtMost(64 * 1024))
        detector.dataEnd()
        val charset = detector.detectedCharset?.let { runCatching { Charset.forName(it) }.getOrNull() }
            ?: StandardCharsets.UTF_8
        return String(bytes, charset)
    }

    private fun textToParagraphBlocks(text: String): List<RichDocumentBlock> =
        text.replace("\r\n", "\n")
            .split(Regex("\n{2,}"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { RichDocumentBlock.Paragraph(listOf(RichTextRun(it))) }

    private fun parseRfc5322Headers(block: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var lastKey: String? = null
        for (line in block.split('\n')) {
            if ((line.startsWith(' ') || line.startsWith('\t')) && lastKey != null) {
                map[lastKey] = "${map[lastKey]} ${line.trim()}"
            } else {
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    map[key] = line.substring(colon + 1).trim()
                    lastKey = key
                }
            }
        }
        return map
    }

    private fun decodeRfc2047(raw: String): String =
        Regex("""=\?([^?]+)\?([BbQq])\?([^?]+)\?=""").replace(raw) { m ->
            val cs = runCatching { Charset.forName(m.groupValues[1]) }.getOrDefault(StandardCharsets.UTF_8)
            val enc = m.groupValues[2].uppercase(Locale.US)
            val data = m.groupValues[3]
            val bytes = if (enc == "B") {
                runCatching { Base64.getDecoder().decode(data) }.getOrDefault(data.toByteArray(StandardCharsets.ISO_8859_1))
            } else {
                decodeQuotedPrintable(data.replace('_', ' '))
            }
            String(bytes, cs)
        }

    private fun decodeQuotedPrintable(raw: String): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '=') {
                if (i + 1 < raw.length && raw[i + 1] == '\n') { i += 2; continue }
                if (i + 2 < raw.length && raw[i + 1] == '\r' && raw[i + 2] == '\n') { i += 3; continue }
                if (i + 2 < raw.length) {
                    val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                    if (hex != null) { out.write(hex); i += 3; continue }
                }
            }
            out.write(ch.code and 0xFF)
            i++
        }
        return out.toByteArray()
    }

    private fun extractParam(headerValue: String, param: String): String? {
        val regex = Regex("""\b${Regex.escape(param)}\s*=\s*(?:"([^"]*)"|([^;\s]+))""", RegexOption.IGNORE_CASE)
        val m = regex.find(headerValue) ?: return null
        return m.groupValues[1].ifBlank { m.groupValues[2] }.takeIf { it.isNotBlank() }
    }

    private fun extractXmlParagraphs(xml: String, pTag: String, tTag: String): List<String> =
        Regex("""<$pTag\b[^>]*>(.*?)</$pTag>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(xml)
            .map { pm ->
                Regex("""<$tTag\b[^>]*>(.*?)</$tTag>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .findAll(pm.groupValues[1])
                    .joinToString("") { decodeBasicEntities(it.groupValues[1]) }
                    .trim()
            }
            .filter { it.isNotEmpty() }
            .toList()

    private fun stripXmlTags(raw: String): String =
        decodeBasicEntities(raw.replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " "))

    private fun decodeBasicEntities(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    private fun resolveRelative(basePath: String, rel: String): String {
        val dir = basePath.substringBeforeLast('/', "")
        val joined = if (dir.isEmpty()) rel else "$dir/$rel"
        return ArchiveSecurityValidator.sanitizeEntryPathOrNull(joined) ?: rel.trimStart('/')
    }

    private fun guessMediaMime(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "m4a" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        else -> "application/octet-stream"
    }
}
