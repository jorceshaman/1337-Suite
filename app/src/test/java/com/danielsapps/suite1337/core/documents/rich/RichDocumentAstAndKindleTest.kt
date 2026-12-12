package com.danielsapps.suite1337.core.documents.rich

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.documents.kindle.HuffCdicDecompressor
import com.danielsapps.suite1337.core.documents.kindle.KindleDrmProtectedException
import com.danielsapps.suite1337.core.documents.kindle.KindleUnpackerEngine
import com.danielsapps.suite1337.core.documents.kindle.PalmDocLz77Decompressor
import com.danielsapps.suite1337.core.documents.kindle.StreamingUtf8RecordDecoder
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RichDocumentAstAndKindleTest {

    @Test
    fun `html parser extracts inline spans tables nested lists footnotes and mathml`() {
        val html = """
            <html><body>
              <h1>Title</h1>
              <p>Text with <b>bold</b>, <i>italic</i>, <u>under</u>, <s>strike</s>, <code>fn()</code>,
                 and <a href="https://example.org">link</a><a href="#fn1" epub:type="noteref">1</a>.</p>
              <ul>
                <li>Parent<ol><li>Nested One</li></ol></li>
              </ul>
              <table>
                <thead><tr><th align="left">Col A</th><th align="right">Col B</th></tr></thead>
                <tbody><tr><td colspan="2">Merged</td></tr></tbody>
              </table>
              <math><mfrac><mrow><mi>a</mi></mrow><mrow><mi>b</mi></mrow></mfrac></math>
              <aside id="fn1" epub:type="footnote">Footnote explanation.</aside>
            </body></html>
        """.trimIndent()

        val ch = RichHtmlAstParser.parseHtmlToChapter(html, "ch1", "Default")
        val para = ch.blocks.filterIsInstance<RichDocumentBlock.Paragraph>().first()
        assertTrue(para.runs.any { it.style.bold && it.text.contains("bold") })
        assertTrue(para.runs.any { it.style.italic && it.text.contains("italic") })
        assertTrue(para.runs.any { it.style.underline && it.text.contains("under") })
        assertTrue(para.runs.any { it.style.strikethrough && it.text.contains("strike") })
        assertTrue(para.runs.any { it.style.code && it.text.contains("fn()") })
        assertTrue(para.runs.any { it.href == "https://example.org" })
        assertTrue(para.runs.any { it.footnoteId == "fn1" })

        val list = ch.blocks.filterIsInstance<RichDocumentBlock.ListBlock>().first()
        assertEquals(1, list.items.first().children.size)

        val table = ch.blocks.filterIsInstance<RichDocumentBlock.TableBlock>().first()
        assertEquals(2, table.headers.size)
        assertEquals(RichTableAlignment.END, table.headers[1].alignment)
        assertEquals(2, table.rows.first().first().colSpan)

        assertTrue(ch.footnotes.containsKey("fn1"))
        val math = ch.blocks.filterIsInstance<RichDocumentBlock.MathBlock>().first()
        assertTrue(RichMathFormatter.format(math.expression, math.isMathMl).contains("(a)/(b)"))
    }

    @Test
    fun `markdown parser handles gfm tables task checkboxes latex math wikilinks and footnotes`() {
        val md = """
            ---
            title: Spec Note
            ---
            # Heading
            Inline **bold** *em* ~~del~~ `code` [[Other Note|Alias]] [^n1] and ${'$'}x^2 + \alpha${'$'}.

            | Left | Center | Right |
            | :--- | :---: | ---: |
            | 1 | 2 | 3 |

            - [ ] Task A
              - [x] Subtask B

            ${'$'}${'$'}
            \frac{1}{\sqrt{2}}
            ${'$'}${'$'}

            [^n1]: Footnote body.
        """.trimIndent()

        val ch = RichMarkdownAstParser.parseMarkdownToChapter(md)
        assertEquals("Spec Note", ch.title)
        val para = ch.blocks.filterIsInstance<RichDocumentBlock.Paragraph>().first()
        assertTrue(para.runs.any { it.wikiTarget == "Other Note" && it.text == "Alias" })
        assertTrue(para.runs.any { it.footnoteId == "n1" })
        assertTrue(para.runs.any { it.inlineMath != null && it.text.contains("α") && it.text.contains("x²") })

        val table = ch.blocks.filterIsInstance<RichDocumentBlock.TableBlock>().first()
        assertEquals(
            listOf(RichTableAlignment.START, RichTableAlignment.CENTER, RichTableAlignment.END),
            table.alignments
        )

        val list = ch.blocks.filterIsInstance<RichDocumentBlock.ListBlock>().first()
        assertEquals(false, list.items.first().checked)
        assertNotNull(list.items.first().sourceLineIndex)
        assertEquals(true, list.items.first().children.first().checked)

        val mathBlock = ch.blocks.filterIsInstance<RichDocumentBlock.MathBlock>().first()
        assertTrue(RichMathFormatter.formatLatex(mathBlock.expression).contains("(1)/(√(2))"))
        assertTrue(ch.footnotes.containsKey("n1"))
    }

    @Test
    fun `parses synthetic fb2 docx and odt archives safely`() {
        val fb2Xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
              <description><title-info><book-title>FB2 Book</book-title><author><first-name>Ada</first-name><last-name>Lovelace</last-name></author></title-info></description>
              <body><section><title><p>One</p></title><p>Hello <strong>world</strong><a l:href="#n1" type="note">[1]</a>.</p></section></body>
              <body name="notes"><section id="n1"><p>Sample note.</p></section></body>
            </FictionBook>
        """.trimIndent()
        val fb2Book = RichOfficeAndFb2Parsers.parseFb2(fb2Xml.toByteArray(StandardCharsets.UTF_8))
        assertEquals("FB2 Book", fb2Book.title)
        assertEquals("Ada Lovelace", fb2Book.author)
        assertTrue(fb2Book.chapters.first().footnotes.containsKey("n1"))

        val docxBytes = buildZip(
            mapOf(
                "docProps/core.xml" to """<cp:coreProperties><dc:title>DOCX Title</dc:title></cp:coreProperties>""",
                "word/document.xml" to """<w:document><w:body><w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Bold Run</w:t></w:r></w:p></w:body></w:document>"""
            )
        )
        val docxBook = RichOfficeAndFb2Parsers.parseDocx(ByteArrayInputStream(docxBytes))
        assertEquals("DOCX Title", docxBook.title)
        assertTrue(docxBook.chapters.first().plainText().contains("Bold Run"))

        val odtBytes = buildZip(
            mapOf(
                "meta.xml" to """<office:document-meta><office:meta><dc:title>ODT Title</dc:title></office:meta></office:document-meta>""",
                "content.xml" to """<office:document-content><office:body><office:text><text:h text:outline-level="1">ODT Heading</text:h><text:p>ODT Body</text:p></office:text></office:body></office:document-content>"""
            )
        )
        val odtBook = RichOfficeAndFb2Parsers.parseOdt(ByteArrayInputStream(odtBytes))
        assertEquals("ODT Title", odtBook.title)
        assertTrue(odtBook.chapters.first().plainText().contains("ODT Body"))

        // Zip-Slip check on DOCX
        val evilDocx = buildZip(mapOf("../evil.xml" to "<x/>"))
        try {
            RichOfficeAndFb2Parsers.parseDocx(ByteArrayInputStream(evilDocx))
            fail("Expected Zip-Slip rejection")
        } catch (_: Exception) {
            // Expected
        }
    }

    @Test
    fun `palmdoc lz77 and streaming utf8 decoder preserve multibyte chars across 4096 byte record split`() {
        // Construct a 4,096-byte UTF-8 record splitting a 3-byte CJK char ('漢') and a 4-byte emoji ('😀').
        val prefix = "A".repeat(4094).toByteArray(StandardCharsets.UTF_8)
        val cjk = "漢".toByteArray(StandardCharsets.UTF_8) // E6 BC A2
        val emoji = "\uD83D\uDE00".toByteArray(StandardCharsets.UTF_8) // F0 9F 98 80
        val streamBytes = prefix + cjk + emoji + "Z".toByteArray(StandardCharsets.UTF_8)

        val rec1 = streamBytes.copyOfRange(0, 4096) // splits '漢' after E6 BC
        val rec2 = streamBytes.copyOfRange(4096, streamBytes.size)

        val decoder = StreamingUtf8RecordDecoder(StandardCharsets.UTF_8)
        val out1 = decoder.appendRecordBytes(rec1)
        val out2 = decoder.appendRecordBytes(rec2)
        val combined = out1 + out2 + decoder.flush()
        assertFalse("Must not emit U+FFFD replacement char", combined.contains('\uFFFD'))
        assertTrue(combined.endsWith("漢\uD83D\uDE00Z"))

        // PalmDOC LZ77 back-reference & 0xC0 space+xor test
        // Literals: "abc " + back-ref distance=4 length=3 ("abc") + 0xC0^'x' (" x")
        val compressed = byteArrayOf(
            'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), ' '.code.toByte(),
            0x80.toByte(), 0x20.toByte(), // combined=0x8020 -> dist=(0x8020>>3)&0x7FF=4, len=3
            (0xC0 or 'x'.code).toByte()
        )
        val decoded = PalmDocLz77Decompressor.decompress(compressed).toString(StandardCharsets.UTF_8)
        assertEquals("abc abc x", decoded)
    }

    @Test
    fun `kindle unpacker detects drm maps friendly error and parses mobi6 and kf8 containers`() {
        // DRM-protected MOBI (encryptionType = 2)
        val drmMobi = buildSyntheticMobi(
            title = "Locked Book",
            author = "DRM Author",
            htmlRecords = listOf("<p>Encrypted</p>"),
            encryptionType = 2,
            fileVersion = 6
        )
        try {
            KindleUnpackerEngine.unpackFromBytes(drmMobi)
            fail("Expected KindleDrmProtectedException")
        } catch (ex: KindleDrmProtectedException) {
            assertEquals(2, ex.encryptionType)
            val mapped = UserFriendlyErrorMapper.map(ex)
            assertEquals(UiText.StringResource(R.string.error_kindle_drm_protected), mapped)
        }

        // DRM-free MOBI 6 with <mbp:pagebreak/> chapters and EXTH metadata
        val mobi6 = buildSyntheticMobi(
            title = "Open MOBI",
            author = "Jane Doe",
            htmlRecords = listOf("<html><body><h1>Ch 1</h1><p>First part</p><mbp:pagebreak/><h1>Ch 2</h1><p>Second part</p></body></html>"),
            encryptionType = 0,
            fileVersion = 6
        )
        val book6 = KindleUnpackerEngine.unpackFromBytes(mobi6)
        assertEquals("Open MOBI", book6.title)
        assertEquals("Jane Doe", book6.author)
        assertEquals("MOBI", book6.formatLabel)
        assertEquals(2, book6.chapters.size)
        assertTrue(book6.chapters[1].plainText().contains("Second part"))

        // Combo MOBI6 + KF8 (BOUNDARY + FDST flow table)
        val kf8Html = "<html><body><h1>KF8 Chapter</h1><p>Crisp KF8 body</p></body></html>"
        val kf8Bytes = kf8Html.toByteArray(StandardCharsets.UTF_8)
        val kf8Fdst = ByteBuffer.allocate(20).apply {
            put("FDST".toByteArray(StandardCharsets.US_ASCII))
            putInt(12)
            putInt(1)
            putInt(0)
            putInt(kf8Bytes.size)
        }.array()
        val kf8Rec0 = buildRecord0(
            title = "KF8 Title",
            author = "KF8 Author",
            encryptionType = 0,
            compression = 1,
            textLength = kf8Bytes.size,
            textRecordCount = 1,
            fileVersion = 8,
            fdstRecordIdx = 2
        )
        val mobiCombo = buildPdbContainer(
            name = "ComboBook",
            records = listOf(
                buildRecord0("Fallback6", "Author6", 0, 1, 10, 1, fileVersion = 6, kf8Boundary = 2),
                "<p>Old 6</p>".toByteArray(StandardCharsets.UTF_8),
                "BOUNDARY".toByteArray(StandardCharsets.US_ASCII),
                kf8Rec0,
                kf8Bytes,
                kf8Fdst
            )
        )
        val book8 = KindleUnpackerEngine.unpackFromBytes(mobiCombo)
        assertEquals("AZW3/KF8", book8.formatLabel)
        assertEquals("KF8 Title", book8.title)
        assertTrue(book8.chapters.first().plainText().contains("Crisp KF8 body"))
    }

    @Test
    fun `huff cdic enforces strict bounds safety and rejects corrupt recursion`() {
        // Build valid minimal HUFF + CDIC where code 0x00 (len=1 bit, term=1) maps to literal slice "OK"
        val huff = ByteBuffer.allocate(16 + 8 + 256 * 4 + 64 * 4).apply {
            put("HUFF".toByteArray(StandardCharsets.US_ASCII))
            putInt(24) // header len
            putInt(0); putInt(0)
            putInt(24) // offset1 -> dict1
            putInt(24 + 256 * 4) // offset2 -> dict2
            for (i in 0 until 256) {
                // term=0x80 | len=1 | (maxCode=0 << 8) => sliceIndex = 0 - 0 = 0
                putInt(0x81)
            }
            for (i in 0 until 64) putInt(0)
        }.array()

        val cdicValid = ByteBuffer.allocate(16 + 2 + 2 + 2).apply {
            put("CDIC".toByteArray(StandardCharsets.US_ASCII))
            putInt(16)
            putInt(1) // numPhrases
            putInt(1) // codeLen
            putShort(2) // rel offset after 2-byte offset table -> 16+2=18
            putShort((0x8000 or 2).toShort()) // uncompressed, len=2
            put("OK".toByteArray(StandardCharsets.US_ASCII))
        }.array()
        val decomp = HuffCdicDecompressor(huff, listOf(cdicValid))
        val out = decomp.decompress(byteArrayOf(0x00))
        assertEquals("OK".repeat(8), out.toString(StandardCharsets.UTF_8))

        // Self-referential compressed slice -> must throw IOException (MAX_HUFF_RECURSION_DEPTH)
        val cdicLoop = ByteBuffer.allocate(16 + 2 + 2 + 1).apply {
            put("CDIC".toByteArray(StandardCharsets.US_ASCII))
            putInt(16)
            putInt(1)
            putInt(1)
            putShort(2)
            putShort(1) // compressed (high bit 0), len=1
            put(0x00)
        }.array()
        val loopDecomp = HuffCdicDecompressor(huff, listOf(cdicLoop))
        try {
            loopDecomp.decompress(byteArrayOf(0x00))
            fail("Expected IOException for recursive HUFF/CDIC loop")
        } catch (_: IOException) {
            // Safe failure confirmed
        }
    }

    private fun buildZip(files: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            files.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun buildSyntheticMobi(
        title: String,
        author: String,
        htmlRecords: List<String>,
        encryptionType: Int,
        fileVersion: Int
    ): ByteArray {
        val textRecs = htmlRecords.map { it.toByteArray(StandardCharsets.UTF_8) }
        val totalLen = textRecs.sumOf { it.size }
        val rec0 = buildRecord0(title, author, encryptionType, 1, totalLen, textRecs.size, fileVersion)
        return buildPdbContainer(title, listOf(rec0) + textRecs)
    }

    private fun buildRecord0(
        title: String,
        author: String,
        encryptionType: Int,
        compression: Int,
        textLength: Int,
        textRecordCount: Int,
        fileVersion: Int,
        fdstRecordIdx: Int = -1,
        kf8Boundary: Int? = null
    ): ByteArray {
        val titleBytes = title.toByteArray(StandardCharsets.UTF_8)
        val authorBytes = author.toByteArray(StandardCharsets.UTF_8)
        val exthEntries = mutableListOf<Pair<Int, ByteArray>>()
        exthEntries += 100 to authorBytes
        if (kf8Boundary != null) {
            exthEntries += 121 to ByteBuffer.allocate(4).putInt(kf8Boundary).array()
        }
        val exthBody = ByteArrayOutputStream()
        for ((t, d) in exthEntries) {
            exthBody.write(ByteBuffer.allocate(8).putInt(t).putInt(8 + d.size).array())
            exthBody.write(d)
        }
        val exthBytes = exthBody.toByteArray()
        val exthHeader = ByteBuffer.allocate(12 + exthBytes.size).apply {
            put("EXTH".toByteArray(StandardCharsets.US_ASCII))
            putInt(12 + exthBytes.size)
            putInt(exthEntries.size)
            put(exthBytes)
        }.array()

        val mobiHeaderLen = 232
        val fullNameOffset = 16 + mobiHeaderLen + exthHeader.size
        val rec0 = ByteArray(fullNameOffset + titleBytes.size)
        val bb = ByteBuffer.wrap(rec0)
        // PalmDOC 16 bytes
        bb.putShort(compression.toShort())
        bb.putShort(0)
        bb.putInt(textLength)
        bb.putShort(textRecordCount.toShort())
        bb.putShort(4096.toShort())
        bb.putShort(encryptionType.toShort())
        bb.putShort(0)
        // MOBI header (at offset 16)
        bb.position(16); bb.put("MOBI".toByteArray(StandardCharsets.US_ASCII))
        bb.putInt(mobiHeaderLen)
        bb.putInt(2) // mobiType = book
        bb.putInt(65001) // UTF-8
        bb.position(36); bb.putInt(fileVersion)
        bb.position(84); bb.putInt(fullNameOffset); bb.putInt(titleBytes.size)
        bb.position(108); bb.putInt(0xFFFFFFFF.toInt()) // no images
        bb.position(128); bb.putInt(0x40) // EXTH present
        if (fileVersion >= 8 && fdstRecordIdx >= 0) {
            bb.position(192); bb.putInt(fdstRecordIdx); bb.putInt(1)
        } else {
            bb.position(192); bb.putShort(1); bb.putShort(textRecordCount.toShort())
        }
        bb.position(242); bb.putShort(0) // extraRecordDataFlags
        bb.position(244); bb.putInt(-1) // ncx
        bb.position(248); bb.putInt(-1) // frag
        bb.position(252); bb.putInt(-1) // skel
        System.arraycopy(exthHeader, 0, rec0, 16 + mobiHeaderLen, exthHeader.size)
        System.arraycopy(titleBytes, 0, rec0, fullNameOffset, titleBytes.size)
        return rec0
    }

    private fun buildPdbContainer(name: String, records: List<ByteArray>): ByteArray {
        val tableSize = records.size * 8
        var cursor = 78 + tableSize
        val totalSize = cursor + records.sumOf { it.size }
        val out = ByteArray(totalSize)
        val bb = ByteBuffer.wrap(out)
        val nameBytes = name.toByteArray(StandardCharsets.ISO_8859_1)
        bb.put(nameBytes, 0, minOf(nameBytes.size, 31))
        bb.position(60); bb.put("BOOKMOBI".toByteArray(StandardCharsets.US_ASCII))
        bb.position(76); bb.putShort(records.size.toShort())
        for (rec in records) {
            bb.putInt(cursor)
            bb.putInt(0)
            cursor += rec.size
        }
        for (rec in records) {
            bb.put(rec)
        }
        return out
    }
}
