package com.danielsapps.suite1337.core.conversion.engines

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichListItem
import com.danielsapps.suite1337.core.documents.rich.RichMathFormatter
import com.danielsapps.suite1337.core.documents.rich.RichTableAlignment
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin / PDFBox writers transforming `RichDocumentBook` ASTs into:
 * - Standards-compliant **EPUB 3** (uncompressed `mimetype` at entry 0, OPF 3.0 spine, `nav.xhtml`, `toc.ncx`, cover art, tables & inline spans)
 * - **`.docx`** OOXML packages (`[Content_Types].xml`, `word/document.xml`, `word/styles.xml`, media & tables)
 * - **Bookmarked `.pdf` / `PDF/A-2b`** via `PDFBox-Android`
 * - **`.md`**, self-contained **`.html`**, **`.txt`**, speaker-notes **`.md`**, and slide deck PNGs.
 */
object RichAstWritersEngine {

    fun writeEpub3(book: RichDocumentBook, out: OutputStream) {
        val bookUuid = "urn:uuid:${UUID.randomUUID()}"
        val modifiedIso = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'")
            .withZone(ZoneOffset.UTC)
            .format(Instant.now())
        val lang = book.language.ifBlank { "en" }
        val chapters = book.chapters.ifEmpty {
            listOf(RichDocumentChapter("ch_1", book.title.ifBlank { "Document" }, emptyList()))
        }

        val imageManifest = LinkedHashMap<String, Triple<String, String, ByteArray>>()
        var imgCounter = 1
        book.embeddedImages.forEach { (origKey, bytes) ->
            val ext = origKey.substringAfterLast('.', "png").lowercase(Locale.US)
                .takeIf { it in setOf("png", "jpg", "jpeg", "webp", "gif") } ?: "png"
            val epubPath = "images/img_${imgCounter}.$ext"
            imageManifest[origKey] = Triple("img_$imgCounter", epubPath, bytes)
            imgCounter++
        }
        val coverExt = book.coverImageBytes?.let { detectImageExt(it) }
        val coverPath = coverExt?.let { "images/cover.$it" }

        ZipOutputStream(out).use { zos ->
            // Entry 0 MUST be uncompressed `mimetype` with exact size and CRC-32 per EPUB 3 spec.
            val mimeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
                extra = null
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            putUtf8(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="EPUB/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"""
            )

            putUtf8(
                zos,
                "EPUB/styles/book.css",
                """body{font-family:serif;line-height:1.5;margin:1em;}
h1,h2,h3,h4{font-family:sans-serif;margin-top:1.2em;}
table{border-collapse:collapse;width:100%;margin:1em 0;}
th,td{border:1px solid #999;padding:4px 6px;vertical-align:top;}
pre,code{font-family:monospace;}
blockquote{border-left:3px solid #999;margin:0.8em 0;padding-left:0.8em;}
img{max-width:100%;height:auto;}"""
            )

            val manifestLines = StringBuilder()
            val spineLines = StringBuilder()
            val navItems = StringBuilder()
            val ncxItems = StringBuilder()

            manifestLines.append("    <item id=\"css\" href=\"styles/book.css\" media-type=\"text/css\"/>\n")
            manifestLines.append("    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n")
            manifestLines.append("    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n")

            if (coverPath != null && book.coverImageBytes != null) {
                val coverMime = mimeForImageExt(coverExt)
                manifestLines.append("    <item id=\"cover-img\" href=\"$coverPath\" media-type=\"$coverMime\" properties=\"cover-image\"/>\n")
                manifestLines.append("    <item id=\"cover\" href=\"cover.xhtml\" media-type=\"application/xhtml+xml\"/>\n")
                spineLines.append("    <itemref idref=\"cover\" linear=\"no\"/>\n")
                putBytes(zos, "EPUB/$coverPath", book.coverImageBytes)
                putUtf8(
                    zos,
                    "EPUB/cover.xhtml",
                    wrapXhtml(
                        book.title,
                        lang,
                        "<div style=\"text-align:center;\"><img src=\"$coverPath\" alt=\"Cover\"/></div>"
                    )
                )
            }

            imageManifest.values.forEach { (id, relPath, bytes) ->
                val mime = mimeForImageExt(relPath.substringAfterLast('.'))
                manifestLines.append("    <item id=\"$id\" href=\"$relPath\" media-type=\"$mime\"/>\n")
                putBytes(zos, "EPUB/$relPath", bytes)
            }

            chapters.forEachIndexed { idx, ch ->
                val chId = "ch_${(idx + 1).toString().padStart(3, '0')}"
                val chRel = "chapters/$chId.xhtml"
                val chTitle = ch.title.ifBlank { "Chapter ${idx + 1}" }
                manifestLines.append("    <item id=\"$chId\" href=\"$chRel\" media-type=\"application/xhtml+xml\"/>\n")
                spineLines.append("    <itemref idref=\"$chId\"/>\n")
                navItems.append("        <li><a href=\"$chRel\">${xmlEsc(chTitle)}</a></li>\n")
                ncxItems.append(
                    """    <navPoint id="np_${idx + 1}" playOrder="${idx + 1}">
      <navLabel><text>${xmlEsc(chTitle)}</text></navLabel>
      <content src="$chRel"/>
    </navPoint>
"""
                )
                val bodyHtml = renderChapterHtmlBody(ch, imageManifest)
                putUtf8(zos, "EPUB/$chRel", wrapXhtml(chTitle, lang, bodyHtml, cssHref = "../styles/book.css"))
            }

            putUtf8(
                zos,
                "EPUB/nav.xhtml",
                wrapXhtml(
                    "Table of Contents",
                    lang,
                    """<nav epub:type="toc" id="toc">
  <h1>Table of Contents</h1>
  <ol>
$navItems  </ol>
</nav>""",
                    includeEpubNs = true
                )
            )

            putUtf8(
                zos,
                "EPUB/toc.ncx",
                """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
  <head><meta name="dtb:uid" content="$bookUuid"/></head>
  <docTitle><text>${xmlEsc(book.title.ifBlank { "Book" })}</text></docTitle>
  <navMap>
$ncxItems  </navMap>
</ncx>"""
            )

            putUtf8(
                zos,
                "EPUB/content.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">$bookUuid</dc:identifier>
    <dc:title>${xmlEsc(book.title.ifBlank { "Document" })}</dc:title>
    <dc:creator>${xmlEsc(book.author.ifBlank { "1337 Suite" })}</dc:creator>
    <dc:language>${xmlEsc(lang)}</dc:language>
    <meta property="dcterms:modified">$modifiedIso</meta>
  </metadata>
  <manifest>
$manifestLines  </manifest>
  <spine toc="ncx">
$spineLines  </spine>
</package>"""
            )
            zos.finish()
        }
    }

    fun writeDocx(book: RichDocumentBook, out: OutputStream) {
        val mediaItems = mutableListOf<Triple<String, String, ByteArray>>()
        val relsByKey = LinkedHashMap<String, String>()
        var rIdCounter = 2
        book.embeddedImages.forEach { (key, bytes) ->
            val ext = key.substringAfterLast('.', "png").lowercase(Locale.US)
                .takeIf { it in setOf("png", "jpg", "jpeg", "gif") } ?: "png"
            val rId = "rId$rIdCounter"
            val mediaPath = "media/image${rIdCounter - 1}.$ext"
            relsByKey[key] = rId
            mediaItems += Triple(rId, mediaPath, bytes)
            rIdCounter++
        }

        val docBody = StringBuilder()
        book.chapters.forEachIndexed { idx, ch ->
            if (idx > 0) {
                docBody.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>\n")
            }
            val firstIsHeading = ch.blocks.firstOrNull() is RichDocumentBlock.Heading
            if (!firstIsHeading && ch.title.isNotBlank()) {
                docBody.append(docxParagraph(listOf(RichTextRun(ch.title)), styleId = "Heading1"))
            }
            ch.blocks.forEach { block ->
                appendDocxBlock(block, docBody, relsByKey)
            }
        }

        ZipOutputStream(out).use { zos ->
            putUtf8(
                zos,
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Default Extension="png" ContentType="image/png"/>
  <Default Extension="jpg" ContentType="image/jpeg"/>
  <Default Extension="jpeg" ContentType="image/jpeg"/>
  <Default Extension="gif" ContentType="image/gif"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
</Types>"""
            )
            putUtf8(
                zos,
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
</Relationships>"""
            )
            putUtf8(
                zos,
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <dc:title>${xmlEsc(book.title.ifBlank { "Document" })}</dc:title>
  <dc:creator>${xmlEsc(book.author.ifBlank { "1337 Suite" })}</dc:creator>
</cp:coreProperties>"""
            )
            val docRels = StringBuilder()
            docRels.append("""  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""" + "\n")
            mediaItems.forEach { (rId, mediaPath, bytes) ->
                docRels.append("""  <Relationship Id="$rId" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$mediaPath"/>""" + "\n")
                putBytes(zos, "word/$mediaPath", bytes)
            }
            putUtf8(
                zos,
                "word/_rels/document.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
$docRels</Relationships>"""
            )
            putUtf8(
                zos,
                "word/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:style w:type="paragraph" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
  <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="36"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="28"/></w:rPr></w:style>
  <w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style>
</w:styles>"""
            )
            putUtf8(
                zos,
                "word/document.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">
  <w:body>
$docBody    <w:sectPr/>
  </w:body>
</w:document>"""
            )
            zos.finish()
        }
    }

    fun writeBookmarkedPdf(
        context: Context?,
        book: RichDocumentBook,
        out: OutputStream,
        pdfA2b: Boolean = false
    ) {
        PdfBoxInitializer.ensureInitialized(context)
        val rawPdfBytes = ByteArrayOutputStream().use { bos ->
            PDDocument().use { doc ->
                val outline = PDDocumentOutline()
                doc.documentCatalog.documentOutline = outline

                val pageWidth = PDRectangle.LETTER.width
                val pageHeight = PDRectangle.LETTER.height
                val margin = 52f
                val maxLineWidth = pageWidth - margin * 2f

                var page = PDPage(PDRectangle.LETTER)
                doc.addPage(page)
                var cs = PDPageContentStream(doc, page)
                var cursorY = pageHeight - margin

                fun newPage() {
                    cs.close()
                    page = PDPage(PDRectangle.LETTER)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    cursorY = pageHeight - margin
                }

                fun ensureSpace(needed: Float) {
                    if (cursorY - needed < margin) newPage()
                }

                fun drawWrapped(text: String, font: PDType1Font, size: Float, indent: Float = 0f, extraAfter: Float = 6f) {
                    val safe = sanitizeWinAnsi(text)
                    val lines = wrapText(safe, font, size, (maxLineWidth - indent).coerceAtLeast(80f))
                    val leading = size * 1.35f
                    for (line in lines) {
                        ensureSpace(leading)
                        cs.beginText()
                        cs.setFont(font, size)
                        cs.newLineAtOffset(margin + indent, cursorY - size)
                        cs.showText(line)
                        cs.endText()
                        cursorY -= leading
                    }
                    cursorY -= extraAfter
                }

                try {
                    val chapters = book.chapters.ifEmpty {
                        listOf(RichDocumentChapter("ch_1", book.title, emptyList()))
                    }
                    chapters.forEachIndexed { chIdx, ch ->
                        if (chIdx > 0) newPage()
                        val bookmark = PDOutlineItem().apply {
                            title = ch.title.ifBlank { "Chapter ${chIdx + 1}" }
                            setDestination(page)
                        }
                        outline.addLast(bookmark)
                        if (ch.title.isNotBlank()) {
                            drawWrapped(ch.title, PDType1Font.HELVETICA_BOLD, 16f, extraAfter = 10f)
                        }
                        for (block in ch.blocks) {
                            when (block) {
                                is RichDocumentBlock.Heading -> {
                                    val sz = when (block.level.coerceIn(1, 6)) { 1 -> 15f; 2 -> 13f; else -> 11.5f }
                                    drawWrapped(block.runs.joinToString("") { it.text }, PDType1Font.HELVETICA_BOLD, sz, extraAfter = 6f)
                                }
                                is RichDocumentBlock.Paragraph ->
                                    drawWrapped(block.runs.joinToString("") { it.text }, PDType1Font.HELVETICA, 10.5f)
                                is RichDocumentBlock.CodeBlock ->
                                    block.code.split('\n').forEach { line ->
                                        drawWrapped(line, PDType1Font.COURIER, 9f, indent = 10f, extraAfter = 1f)
                                    }
                                is RichDocumentBlock.BlockQuote ->
                                    block.blocks.forEach { inner ->
                                        if (inner is RichDocumentBlock.Paragraph) {
                                            drawWrapped(inner.runs.joinToString("") { it.text }, PDType1Font.HELVETICA_OBLIQUE, 10f, indent = 14f)
                                        }
                                    }
                                is RichDocumentBlock.ListBlock -> {
                                    fun emit(items: List<RichListItem>, depth: Int) {
                                        items.forEachIndexed { i, item ->
                                            val prefix = if (block.ordered) "${block.startNumber + i}. " else "• "
                                            drawWrapped("$prefix${item.plainText}", PDType1Font.HELVETICA, 10f, indent = 12f + depth * 12f, extraAfter = 2f)
                                            emit(item.children, depth + 1)
                                        }
                                    }
                                    emit(block.items, 0)
                                }
                                is RichDocumentBlock.TableBlock -> {
                                    if (block.headers.isNotEmpty()) {
                                        drawWrapped(block.headers.joinToString(" | ") { it.plainText }, PDType1Font.HELVETICA_BOLD, 9.5f, extraAfter = 3f)
                                    }
                                    block.rows.forEach { row ->
                                        drawWrapped(row.joinToString(" | ") { it.plainText }, PDType1Font.HELVETICA, 9.5f, extraAfter = 2f)
                                    }
                                }
                                is RichDocumentBlock.ImageBlock -> {
                                    val imgBytes = block.inlineBytes ?: book.embeddedImages[block.imageRef]
                                    if (imgBytes != null) {
                                        runCatching {
                                            val img = PDImageXObject.createFromByteArray(doc, imgBytes, block.imageRef)
                                            val scale = minOf(maxLineWidth / img.width.coerceAtLeast(1), 260f / img.height.coerceAtLeast(1), 1f)
                                            val dw = img.width * scale
                                            val dh = img.height * scale
                                            ensureSpace(dh + 10f)
                                            cs.drawImage(img, margin, cursorY - dh, dw, dh)
                                            cursorY -= (dh + 10f)
                                        }
                                    }
                                }
                                is RichDocumentBlock.MathBlock ->
                                    drawWrapped(RichMathFormatter.format(block.expression, block.isMathMl), PDType1Font.COURIER, 10f, indent = 10f)
                                is RichDocumentBlock.CalloutBlock ->
                                    drawWrapped("[${block.title}]", PDType1Font.HELVETICA_BOLD, 10.5f, indent = 8f)
                                RichDocumentBlock.ThematicBreak -> {
                                    ensureSpace(14f)
                                    cs.moveTo(margin, cursorY - 6f)
                                    cs.lineTo(pageWidth - margin, cursorY - 6f)
                                    cs.stroke()
                                    cursorY -= 14f
                                }
                            }
                        }
                    }
                } finally {
                    cs.close()
                }
                doc.save(bos)
            }
            bos.toByteArray()
        }

        if (pdfA2b) {
            PdfBoxProEngine.exportPdfA2b(
                context = context,
                sourceBytes = rawPdfBytes,
                title = book.title.ifBlank { "Document" },
                author = book.author.ifBlank { "1337 Suite" },
                outputStream = out
            )
        } else {
            out.write(rawPdfBytes)
        }
    }

    fun writeMarkdown(book: RichDocumentBook): String = buildString {
        if (book.title.isNotBlank()) append("# ${book.title}\n\n")
        if (book.author.isNotBlank()) append("*${book.author}*\n\n")
        book.chapters.forEachIndexed { idx, ch ->
            if (idx > 0) append("\n---\n\n")
            if (ch.title.isNotBlank()) append("## ${ch.title}\n\n")
            ch.blocks.forEach { appendMarkdownBlock(it, this, 0) }
        }
    }.trim() + "\n"

    fun writeHtml(book: RichDocumentBook): String {
        val body = buildString {
            book.chapters.forEachIndexed { idx, ch ->
                if (idx > 0) append("<hr/>\n")
                append("<section>")
                if (ch.title.isNotBlank()) append("<h1>${xmlEsc(ch.title)}</h1>\n")
                append(renderChapterHtmlBody(ch, emptyMap()))
                append("</section>\n")
            }
        }
        return wrapXhtml(book.title.ifBlank { "Document" }, book.language.ifBlank { "en" }, body)
    }

    fun writePlainText(book: RichDocumentBook): String = buildString {
        if (book.title.isNotBlank()) append(book.title).append("\n\n")
        book.chapters.forEachIndexed { idx, ch ->
            if (idx > 0) append("\n--------------------\n\n")
            if (ch.title.isNotBlank()) append(ch.title).append("\n\n")
            append(ch.plainText()).append('\n')
        }
    }.trim() + "\n"

    fun writeSpeakerNotesMarkdown(title: String, slides: List<SlideDeckPage>): String = buildString {
        append("# $title — Speaker Notes\n\n")
        slides.forEach { slide ->
            append("## Slide ${slide.index}: ${slide.title}\n\n")
            if (slide.speakerNotes.isNotBlank()) {
                append(slide.speakerNotes).append("\n\n")
            } else {
                append("_No speaker notes._\n\n")
            }
        }
    }.trim() + "\n"

    fun renderSlideToPngBytes(slide: SlideDeckPage, widthPx: Int = 1280, heightPx: Int = 720): ByteArray {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1A1F2E")
                textSize = 44f
                isFakeBoldText = true
            }
            canvas.drawText(slide.title.take(56), 64f, 110f, paint)
            paint.textSize = 28f
            paint.isFakeBoldText = false
            paint.color = Color.parseColor("#333846")
            var y = 185f
            for (line in slide.lines.take(12)) {
                canvas.drawText("• ${line.take(78)}", 80f, y, paint)
                y += 42f
            }
            return ByteArrayOutputStream().use { bos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
                bos.toByteArray()
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun renderChapterHtmlBody(
        ch: RichDocumentChapter,
        imageManifest: Map<String, Triple<String, String, ByteArray>>
    ): String = buildString {
        ch.blocks.forEach { block ->
            when (block) {
                is RichDocumentBlock.Heading -> {
                    val lv = block.level.coerceIn(1, 6)
                    append("<h$lv>${renderRunsHtml(block.runs)}</h$lv>\n")
                }
                is RichDocumentBlock.Paragraph -> append("<p>${renderRunsHtml(block.runs)}</p>\n")
                is RichDocumentBlock.BlockQuote -> {
                    append("<blockquote>")
                    block.blocks.forEach { inner ->
                        if (inner is RichDocumentBlock.Paragraph) append("<p>${renderRunsHtml(inner.runs)}</p>")
                    }
                    append("</blockquote>\n")
                }
                is RichDocumentBlock.CodeBlock ->
                    append("<pre><code>${xmlEsc(block.code)}</code></pre>\n")
                is RichDocumentBlock.ListBlock -> {
                    val tag = if (block.ordered) "ol" else "ul"
                    append("<$tag>")
                    fun emit(items: List<RichListItem>) {
                        items.forEach { item ->
                            append("<li>${renderRunsHtml(item.runs)}")
                            if (item.children.isNotEmpty()) { append("<$tag>"); emit(item.children); append("</$tag>") }
                            append("</li>")
                        }
                    }
                    emit(block.items)
                    append("</$tag>\n")
                }
                is RichDocumentBlock.TableBlock -> {
                    append("<table>")
                    if (block.headers.isNotEmpty()) {
                        append("<thead><tr>")
                        block.headers.forEach { c ->
                            val align = when (c.alignment) {
                                RichTableAlignment.CENTER -> " style=\"text-align:center;\""
                                RichTableAlignment.END -> " style=\"text-align:right;\""
                                else -> ""
                            }
                            val csAttr = if (c.colSpan > 1) " colspan=\"${c.colSpan}\"" else ""
                            append("<th$csAttr$align>${renderRunsHtml(c.runs)}</th>")
                        }
                        append("</tr></thead>")
                    }
                    append("<tbody>")
                    block.rows.forEach { row ->
                        append("<tr>")
                        row.forEach { c ->
                            val csAttr = if (c.colSpan > 1) " colspan=\"${c.colSpan}\"" else ""
                            val rsAttr = if (c.rowSpan > 1) " rowspan=\"${c.rowSpan}\"" else ""
                            append("<td$csAttr$rsAttr>${renderRunsHtml(c.runs)}</td>")
                        }
                        append("</tr>")
                    }
                    append("</tbody></table>\n")
                }
                is RichDocumentBlock.ImageBlock -> {
                    val mapped = imageManifest[block.imageRef]?.second
                        ?: imageManifest.entries.firstOrNull { it.key.endsWith(block.imageRef.substringAfterLast('/'), true) }?.value?.second
                    if (mapped != null) {
                        append("<figure><img src=\"../$mapped\" alt=\"${xmlEsc(block.altText)}\"/></figure>\n")
                    } else if (block.altText.isNotBlank()) {
                        append("<p><em>[${xmlEsc(block.altText)}]</em></p>\n")
                    }
                }
                is RichDocumentBlock.MathBlock ->
                    append("<p><code>${xmlEsc(RichMathFormatter.format(block.expression, block.isMathMl))}</code></p>\n")
                is RichDocumentBlock.CalloutBlock ->
                    append("<blockquote><p><strong>${xmlEsc(block.title)}</strong></p></blockquote>\n")
                RichDocumentBlock.ThematicBreak -> append("<hr/>\n")
            }
        }
    }

    private fun renderRunsHtml(runs: List<RichTextRun>): String = buildString {
        for (run in runs) {
            var s = xmlEsc(run.text)
            if (run.style.code) s = "<code>$s</code>"
            if (run.style.superscript) s = "<sup>$s</sup>"
            if (run.style.subscript) s = "<sub>$s</sub>"
            if (run.style.strikethrough) s = "<s>$s</s>"
            if (run.style.underline) s = "<u>$s</u>"
            if (run.style.italic) s = "<em>$s</em>"
            if (run.style.bold) s = "<strong>$s</strong>"
            if (!run.href.isNullOrBlank()) s = "<a href=\"${xmlEsc(run.href)}\">$s</a>"
            append(s)
        }
    }

    private fun appendDocxBlock(block: RichDocumentBlock, out: StringBuilder, relsByKey: Map<String, String>) {
        when (block) {
            is RichDocumentBlock.Heading -> {
                val lv = block.level.coerceIn(1, 3)
                out.append(docxParagraph(block.runs, styleId = "Heading$lv"))
            }
            is RichDocumentBlock.Paragraph -> out.append(docxParagraph(block.runs))
            is RichDocumentBlock.BlockQuote ->
                block.blocks.forEach { if (it is RichDocumentBlock.Paragraph) out.append(docxParagraph(it.runs)) }
            is RichDocumentBlock.CodeBlock ->
                block.code.split('\n').forEach { out.append(docxParagraph(listOf(RichTextRun(it)))) }
            is RichDocumentBlock.ListBlock -> {
                block.items.forEachIndexed { i, item ->
                    val prefix = if (block.ordered) "${block.startNumber + i}. " else "• "
                    out.append(docxParagraph(listOf(RichTextRun(prefix)) + item.runs))
                }
            }
            is RichDocumentBlock.TableBlock -> {
                out.append("<w:tbl>")
                if (block.headers.isNotEmpty()) {
                    out.append("<w:tr>")
                    block.headers.forEach { c ->
                        val span = if (c.colSpan > 1) "<w:tcPr><w:gridSpan w:val=\"${c.colSpan}\"/></w:tcPr>" else ""
                        out.append("<w:tc>$span${docxParagraph(c.runs)}</w:tc>")
                    }
                    out.append("</w:tr>")
                }
                block.rows.forEach { row ->
                    out.append("<w:tr>")
                    row.forEach { c ->
                        val span = if (c.colSpan > 1) "<w:tcPr><w:gridSpan w:val=\"${c.colSpan}\"/></w:tcPr>" else ""
                        out.append("<w:tc>$span${docxParagraph(c.runs)}</w:tc>")
                    }
                    out.append("</w:tr>")
                }
                out.append("</w:tbl>\n")
            }
            is RichDocumentBlock.ImageBlock -> {
                val rId = relsByKey[block.imageRef]
                if (rId != null) {
                    out.append("<w:p><w:r><w:drawing><a:blip r:embed=\"$rId\"/></w:drawing></w:r></w:p>\n")
                }
            }
            is RichDocumentBlock.MathBlock -> out.append(docxParagraph(listOf(RichTextRun(RichMathFormatter.format(block.expression, block.isMathMl)))))
            is RichDocumentBlock.CalloutBlock -> out.append(docxParagraph(listOf(RichTextRun(block.title))))
            RichDocumentBlock.ThematicBreak -> out.append(docxParagraph(listOf(RichTextRun("---"))))
        }
    }

    private fun docxParagraph(runs: List<RichTextRun>, styleId: String? = null): String = buildString {
        append("<w:p>")
        if (styleId != null) append("<w:pPr><w:pStyle w:val=\"$styleId\"/></w:pPr>")
        runs.forEach { run ->
            val rPr = buildString {
                if (run.style.bold) append("<w:b/>")
                if (run.style.italic) append("<w:i/>")
                if (run.style.underline) append("<w:u w:val=\"single\"/>")
                if (run.style.strikethrough) append("<w:strike/>")
                if (run.style.superscript) append("<w:vertAlign w:val=\"superscript\"/>")
                if (run.style.subscript) append("<w:vertAlign w:val=\"subscript\"/>")
            }
            append("<w:r>")
            if (rPr.isNotEmpty()) append("<w:rPr>$rPr</w:rPr>")
            append("<w:t xml:space=\"preserve\">${xmlEsc(run.text)}</w:t></w:r>")
        }
        append("</w:p>\n")
    }

    private fun appendMarkdownBlock(block: RichDocumentBlock, out: StringBuilder, depth: Int) {
        when (block) {
            is RichDocumentBlock.Heading -> out.append("#".repeat(block.level.coerceIn(1, 6))).append(' ').append(block.runs.joinToString("") { it.text }).append("\n\n")
            is RichDocumentBlock.Paragraph -> out.append(renderRunsMd(block.runs)).append("\n\n")
            is RichDocumentBlock.CodeBlock -> out.append("```${block.language}\n${block.code}\n```\n\n")
            is RichDocumentBlock.BlockQuote -> {
                block.blocks.forEach { if (it is RichDocumentBlock.Paragraph) out.append("> ${renderRunsMd(it.runs)}\n") }
                out.append('\n')
            }
            is RichDocumentBlock.ListBlock -> {
                block.items.forEachIndexed { idx, item ->
                    val indent = "  ".repeat(depth)
                    val bullet = if (block.ordered) "${block.startNumber + idx}." else "-"
                    out.append("$indent$bullet ${renderRunsMd(item.runs)}\n")
                }
                out.append('\n')
            }
            is RichDocumentBlock.TableBlock -> {
                if (block.headers.isNotEmpty()) {
                    out.append("| ").append(block.headers.joinToString(" | ") { it.plainText }).append(" |\n")
                    out.append("| ").append(block.headers.joinToString(" | ") { "---" }).append(" |\n")
                }
                block.rows.forEach { row ->
                    out.append("| ").append(row.joinToString(" | ") { it.plainText }).append(" |\n")
                }
                out.append('\n')
            }
            is RichDocumentBlock.ImageBlock -> out.append("![${block.altText}](${block.imageRef})\n\n")
            is RichDocumentBlock.MathBlock -> out.append("$$\n${block.expression}\n$$\n\n")
            is RichDocumentBlock.CalloutBlock -> out.append("> **${block.title}**\n\n")
            RichDocumentBlock.ThematicBreak -> out.append("---\n\n")
        }
    }

    private fun renderRunsMd(runs: List<RichTextRun>): String = buildString {
        for (run in runs) {
            var s = run.text
            if (run.style.code) s = "`$s`"
            if (run.style.bold && run.style.italic) s = "***$s***"
            else if (run.style.bold) s = "**$s**"
            else if (run.style.italic) s = "*$s*"
            if (run.style.strikethrough) s = "~~$s~~"
            if (!run.href.isNullOrBlank()) s = "[$s](${run.href})"
            append(s)
        }
    }

    private fun wrapXhtml(title: String, lang: String, body: String, cssHref: String? = null, includeEpubNs: Boolean = false): String {
        val epubNs = if (includeEpubNs) " xmlns:epub=\"http://www.idpf.org/2007/ops\"" else ""
        val cssLink = if (cssHref != null) "\n  <link rel=\"stylesheet\" type=\"text/css\" href=\"$cssHref\"/>" else ""
        return """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"$epubNs xml:lang="${xmlEsc(lang)}" lang="${xmlEsc(lang)}">
<head>
  <meta charset="UTF-8"/>
  <title>${xmlEsc(title)}</title>$cssLink
</head>
<body>
$body
</body>
</html>"""
    }

    private fun putUtf8(zos: ZipOutputStream, entryName: String, content: String) =
        putBytes(zos, entryName, content.toByteArray(StandardCharsets.UTF_8))

    private fun putBytes(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val entry = ZipEntry(entryName)
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun wrapText(text: String, font: PDType1Font, size: Float, maxWidth: Float): List<String> {
        val result = mutableListOf<String>()
        for (rawLine in text.split('\n')) {
            val words = rawLine.split(' ').filter { it.isNotEmpty() }
            if (words.isEmpty()) { result += ""; continue }
            var current = words.first()
            for (word in words.drop(1)) {
                val trial = "$current $word"
                val w = runCatching { font.getStringWidth(trial) / 1000f * size }.getOrDefault(trial.length * size * 0.5f)
                if (w <= maxWidth) current = trial else { result += current; current = word }
            }
            result += current
        }
        return result
    }

    private fun sanitizeWinAnsi(raw: String): String =
        raw.replace('\t', ' ').map { if (it.code in 0x20..0x7E || it == '\n') it else ' ' }.joinToString("")

    private fun detectImageExt(bytes: ByteArray): String = when {
        bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
        else -> "png"
    }

    private fun mimeForImageExt(ext: String): String = when (ext.lowercase(Locale.US)) {
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "image/png"
    }

    private fun xmlEsc(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
