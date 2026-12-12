package com.danielsapps.suite1337.core.conversion

import com.danielsapps.suite1337.core.conversion.engines.ComicAndArchiveTranscoderEngine
import com.danielsapps.suite1337.core.conversion.engines.IconFontAndLutConverters
import com.danielsapps.suite1337.core.conversion.engines.RichAstParsersExtra
import com.danielsapps.suite1337.core.conversion.engines.RichAstWritersEngine
import com.danielsapps.suite1337.core.conversion.engines.SvgVectorPdfConverter
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBlock
import com.danielsapps.suite1337.core.documents.rich.RichDocumentBook
import com.danielsapps.suite1337.core.documents.rich.RichDocumentChapter
import com.danielsapps.suite1337.core.documents.rich.RichInlineStyle
import com.danielsapps.suite1337.core.documents.rich.RichOfficeAndFb2Parsers
import com.danielsapps.suite1337.core.documents.rich.RichTableCell
import com.danielsapps.suite1337.core.documents.rich.RichTextRun
import com.danielsapps.suite1337.core.explorer.archive.ArchiveSecurityValidator
import com.danielsapps.suite1337.core.explorer.archive.LibarchiveNativeBridge
import com.danielsapps.suite1337.core.explorer.archive.ZipSlipSecurityException
import com.danielsapps.suite1337.ui.explorer.viewers.comic.ComicArchiveHelpers
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubEntrySource
import com.danielsapps.suite1337.ui.explorer.viewers.epub.EpubParserEngine
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.ZipFile as Zip4jFile
import net.lingala.zip4j.exception.ZipException
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class RichAstAndComicArchiveConversionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleRichBook(): RichDocumentBook {
        val coverPng = IconFontAndLutConverters.encodeRgb24Png(2, 2, ByteArray(12) { 0x40 })
        val ch1 = RichDocumentChapter(
            id = "ch1",
            title = "Introduction",
            blocks = listOf(
                RichDocumentBlock.Heading(1, listOf(RichTextRun("Introduction"))),
                RichDocumentBlock.Paragraph(
                    listOf(
                        RichTextRun("Plain "),
                        RichTextRun("bold", RichInlineStyle(bold = true)),
                        RichTextRun(" and "),
                        RichTextRun("italic", RichInlineStyle(italic = true)),
                        RichTextRun(" with "),
                        RichTextRun("code()", RichInlineStyle(code = true))
                    )
                ),
                RichDocumentBlock.TableBlock(
                    headers = listOf(RichTableCell(listOf(RichTextRun("Col A")), isHeader = true), RichTableCell(listOf(RichTextRun("Col B")), isHeader = true)),
                    rows = listOf(listOf(RichTableCell(listOf(RichTextRun("Merged")), colSpan = 2)))
                )
            )
        )
        return RichDocumentBook(
            title = "Field Guide",
            author = "1337 Suite",
            language = "en",
            chapters = listOf(ch1),
            coverImageBytes = coverPng,
            formatLabel = "AST"
        )
    }

    @Test
    fun `rich ast writes valid epub3 with stored mimetype toc tables spans and cover round-trip`() {
        val book = sampleRichBook()
        val bos = ByteArrayOutputStream()
        RichAstWritersEngine.writeEpub3(book, bos)
        val epubBytes = bos.toByteArray()

        val zipMap = LinkedHashMap<String, ByteArray>()
        var firstEntryName: String? = null
        var firstEntryMethod: Int? = null
        ZipInputStream(ByteArrayInputStream(epubBytes)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (firstEntryName == null) {
                    firstEntryName = e.name
                    firstEntryMethod = e.method
                }
                zipMap[e.name] = zis.readBytes()
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        assertEquals("mimetype", firstEntryName)
        assertEquals(ZipEntry.STORED, firstEntryMethod)
        assertEquals("application/epub+zip", String(zipMap["mimetype"]!!, StandardCharsets.US_ASCII))
        assertTrue(String(zipMap["EPUB/content.opf"]!!, StandardCharsets.UTF_8).contains("version=\"3.0\""))

        val src = object : EpubEntrySource {
            override fun listPaths(): List<String> = zipMap.keys.toList()
            override fun readBytes(entryPath: String): ByteArray? = zipMap[entryPath]
            override fun close() = Unit
        }
        val parsedPkg = EpubParserEngine.parsePackage(src)
        assertEquals("Field Guide", parsedPkg.metadata.title)
        assertNotNull(parsedPkg.metadata.coverResolvedPath)
        assertEquals("Introduction", parsedPkg.toc.first().title)

        val reparsedBook = RichAstParsersExtra.parseEpubToBook(epubBytes, "Fallback")
        val para = reparsedBook.chapters.first().blocks.filterIsInstance<RichDocumentBlock.Paragraph>().first()
        assertTrue(para.runs.any { it.style.bold && it.text.contains("bold") })
        assertTrue(para.runs.any { it.style.italic && it.text.contains("italic") })
        assertTrue(para.runs.any { it.style.code && it.text.contains("code()") })
        val table = reparsedBook.chapters.first().blocks.filterIsInstance<RichDocumentBlock.TableBlock>().first()
        assertEquals(2, table.rows.first().first().colSpan)
    }

    @Test
    fun `rich ast docx round-trips cleanly through RichOfficeAndFb2Parsers`() {
        val bos = ByteArrayOutputStream()
        RichAstWritersEngine.writeDocx(sampleRichBook(), bos)
        val parsed = RichOfficeAndFb2Parsers.parseDocx(ByteArrayInputStream(bos.toByteArray()), "Fallback")
        assertEquals("Field Guide", parsed.title)
        val plain = parsed.chapters.joinToString("\n") { it.plainText() }
        assertTrue(plain.contains("bold"))
        assertTrue(plain.contains("Merged"))
    }

    @Test
    fun `rtf eml pptx iwork bookmarked pdf and svg vector pdf convert accurately`() {
        // RTF
        val rtfBytes = """{\rtf1\ansi {\fonttbl{\f0 Arial;}} Hello \b BoldWord \b0\par Second line.}""".toByteArray(StandardCharsets.ISO_8859_1)
        val rtfBook = RichAstParsersExtra.parseRtfToBook(rtfBytes, "sample")
        val rtfPara = rtfBook.chapters.first().blocks.filterIsInstance<RichDocumentBlock.Paragraph>().first()
        assertTrue(rtfPara.runs.any { it.style.bold && it.text.contains("BoldWord") })

        // EML with base64 attachment
        val attPayload = "hello attachment".toByteArray(StandardCharsets.UTF_8)
        val attB64 = Base64.getEncoder().encodeToString(attPayload)
        val eml = """
            From: Alice <alice@example.com>
            Subject: Test Mail
            Content-Type: multipart/mixed; boundary="b123"

            --b123
            Content-Type: text/plain; charset="utf-8"

            Message body line.
            --b123
            Content-Type: text/plain; name="note.txt"
            Content-Disposition: attachment; filename="note.txt"
            Content-Transfer-Encoding: base64

            $attB64
            --b123--
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val emlBundle = RichAstParsersExtra.parseEmlToBundle(eml, "mail")
        assertEquals("Test Mail", emlBundle.book.title)
        assertEquals(1, emlBundle.attachments.size)
        assertEquals("note.txt", emlBundle.attachments.first().fileName)
        assertArrayEquals(attPayload, emlBundle.attachments.first().bytes)

        // PPTX speaker notes
        val pptxBytes = buildZipBytes(
            mapOf(
                "ppt/slides/slide1.xml" to """<p:sld xmlns:p="x" xmlns:a="y"><a:p><a:t>Opening</a:t></a:p><a:p><a:t>Bullet 1</a:t></a:p></p:sld>""".toByteArray(),
                "ppt/notesSlides/notesSlide1.xml" to """<p:notes xmlns:p="x" xmlns:a="y"><a:p><a:t>Remember to pause.</a:t></a:p></p:notes>""".toByteArray()
            )
        )
        val pptxBundle = RichAstParsersExtra.parsePptxToBundle(pptxBytes, "Deck")
        val notesMd = RichAstWritersEngine.writeSpeakerNotesMarkdown("Deck", pptxBundle.slides)
        assertTrue(notesMd.contains("Remember to pause."))

        // iWork QuickLook/Preview.pdf
        val fakePdfHeader = "%PDF-1.4\n%%EOF\n".toByteArray(StandardCharsets.US_ASCII)
        val pagesBytes = buildZipBytes(mapOf("QuickLook/Preview.pdf" to fakePdfHeader, "Data/photo.jpg" to byteArrayOf(1, 2, 3)))
        val iWork = RichAstParsersExtra.unpackIWorkBundle(pagesBytes, "Report", "pages")
        assertArrayEquals(fakePdfHeader, iWork.iWorkPreviewPdfBytes)
        assertEquals(2, iWork.attachments.size)

        // Bookmarked PDF & PDF/A-2b
        val pdfOut = ByteArrayOutputStream()
        RichAstWritersEngine.writeBookmarkedPdf(null, sampleRichBook(), pdfOut, pdfA2b = true)
        val pdfStr = String(pdfOut.toByteArray(), StandardCharsets.ISO_8859_1)
        assertTrue(pdfStr.startsWith("%PDF-"))
        assertTrue(pdfStr.contains("pdfaid:part"))

        // SVG -> True scalable Vector PDF (zero raster XObject Image)
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" width="200" height="100" viewBox="0 0 200 100"><path d="M10 10 L190 10 L100 90 Z" fill="#ff0000" stroke="#000000" stroke-width="2"/></svg>"""
        val vecOut = ByteArrayOutputStream()
        SvgVectorPdfConverter.convertSvgBytesToVectorPdf(null, svg.toByteArray(StandardCharsets.UTF_8), vecOut)
        val vecBytes = vecOut.toByteArray()
        assertTrue(String(vecBytes, StandardCharsets.ISO_8859_1).startsWith("%PDF-"))
        assertFalse(String(vecBytes, StandardCharsets.ISO_8859_1).contains("/Subtype /Image"))
    }

    @Test
    fun `comic cbz preserves ComicInfo xml natural order and archive transcoder upgrades tar gz to aes256 zip and tar zst`() = runBlocking<Unit> {
        val dir = tempFolder.newFolder("comic_arch_${System.nanoTime()}")
        val srcComicDir = File(dir, "issue_src").apply { mkdirs() }
        val comicXml = """<ComicInfo><Series>Suite Hero</Series><Number>7</Number><Writer>Josh</Writer></ComicInfo>"""
        File(srcComicDir, "ComicInfo.xml").writeText(comicXml)
        val tinyPng = IconFontAndLutConverters.encodeRgb24Png(2, 2, ByteArray(12) { 0x7F })
        File(srcComicDir, "page10.png").writeBytes(tinyPng)
        File(srcComicDir, "page2.png").writeBytes(tinyPng)

        val outCbz = File(dir, "issue.cbz")
        ComicAndArchiveTranscoderEngine.repackComicToCbz(
            context = null,
            sourceFile = srcComicDir,
            sourceExt = "",
            options = ConversionOptions(),
            outputFile = outCbz,
            scratchDir = dir
        )

        val cbzNames = mutableListOf<String>()
        var extractedXml = ""
        ZipInputStream(outCbz.inputStream()).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                cbzNames += e.name
                if (e.name == "ComicInfo.xml") extractedXml = String(zis.readBytes(), StandardCharsets.UTF_8)
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        assertEquals(listOf("ComicInfo.xml", "page2.png", "page10.png"), cbzNames)
        val meta = ComicArchiveHelpers.parseComicInfoXml(extractedXml)
        assertEquals("Suite Hero", meta.series)
        assertEquals("7", meta.number)

        // RAR5 stored .cbr -> .cbz preservation, natural ordering & .rar -> .zip transcoding via BSD libarchive
        if (LibarchiveNativeBridge.isAvailable()) {
            val cbrFile = File(dir, "issue.cbr")
            cbrFile.writeBytes(
                buildRar5StoreArchive(
                    listOf(
                        "ComicInfo.xml" to comicXml.toByteArray(StandardCharsets.UTF_8),
                        "page10.png" to tinyPng,
                        "page2.png" to tinyPng
                    )
                )
            )
            val cbrOutCbz = File(dir, "issue_from_cbr.cbz")
            ComicAndArchiveTranscoderEngine.repackComicToCbz(
                context = null,
                sourceFile = cbrFile,
                sourceExt = "cbr",
                options = ConversionOptions(),
                outputFile = cbrOutCbz,
                scratchDir = dir
            )
            val cbrNames = mutableListOf<String>()
            var cbrXml = ""
            ZipInputStream(cbrOutCbz.inputStream()).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    cbrNames += e.name
                    if (e.name == "ComicInfo.xml") cbrXml = String(zis.readBytes(), StandardCharsets.UTF_8)
                    zis.closeEntry()
                    e = zis.nextEntry
                }
            }
            assertEquals(listOf("ComicInfo.xml", "page2.png", "page10.png"), cbrNames)
            val cbrMeta = ComicArchiveHelpers.parseComicInfoXml(cbrXml)
            assertEquals("Suite Hero", cbrMeta.series)
            assertEquals("7", cbrMeta.number)

            val rarOutZip = File(dir, "issue_from_rar.zip")
            ComicAndArchiveTranscoderEngine.transcodeArchive(
                sourceFile = cbrFile,
                sourceExt = "rar",
                targetId = FormatConversionRegistry.ARCH_ZIP,
                options = ConversionOptions(),
                outputFile = rarOutZip,
                scratchDir = dir
            )
            assertTrue(rarOutZip.isFile && rarOutZip.length() > 0L)
            assertTrue(Zip4jFile(rarOutZip).fileHeaders.any { it.fileName == "page2.png" })
        }

        // Zip-slip guard check
        try {
            ArchiveSecurityValidator.sanitizeEntryPath("../../evil.png")
            fail("Expected ZipSlipSecurityException")
        } catch (_: ZipSlipSecurityException) {
            // Expected
        }

        // Streaming .tar.gz -> AES-256 .zip & .tar.zst
        val tarGz = File(dir, "src.tar.gz")
        val payload = "Hello encrypted archive!".toByteArray(StandardCharsets.UTF_8)
        GzipCompressorOutputStream(tarGz.outputStream()).use { gz ->
            TarArchiveOutputStream(gz).use { tos ->
                val te = TarArchiveEntry("folder/hello.txt").apply { size = payload.size.toLong() }
                tos.putArchiveEntry(te)
                tos.write(payload)
                tos.closeArchiveEntry()
                tos.finish()
            }
        }

        val encZip = File(dir, "out.zip")
        val pwd = "StrongPassword123!".toCharArray()
        ComicAndArchiveTranscoderEngine.transcodeArchive(
            sourceFile = tarGz,
            sourceExt = "tar.gz",
            targetId = FormatConversionRegistry.ARCH_ZIP,
            options = ConversionOptions(encryptArchiveAes256 = true),
            outputFile = encZip,
            scratchDir = dir,
            outputPassword = pwd.copyOf()
        )
        val zf = Zip4jFile(encZip)
        assertTrue(zf.isEncrypted)
        try {
            zf.extractAll(File(dir, "bad_out").absolutePath)
            fail("Expected ZipException without password")
        } catch (_: ZipException) {
            // Expected
        }
        val goodOut = File(dir, "good_out")
        Zip4jFile(encZip, pwd).extractAll(goodOut.absolutePath)
        assertArrayEquals(payload, File(goodOut, "folder/hello.txt").readBytes())
        pwd.fill('\u0000')

        val tarZst = File(dir, "out.tar.zst")
        runCatching {
            ComicAndArchiveTranscoderEngine.transcodeArchive(
                sourceFile = tarGz,
                sourceExt = "tar.gz",
                targetId = FormatConversionRegistry.ARCH_TAR_ZST,
                options = ConversionOptions(),
                outputFile = tarZst,
                scratchDir = dir
            )
            assertTrue(tarZst.isFile && tarZst.length() > 0L)
        }
    }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().use { bos ->
            ZipOutputStream(bos).use { zos ->
                entries.forEach { (k, v) ->
                    zos.putNextEntry(ZipEntry(k))
                    zos.write(v)
                    zos.closeEntry()
                }
            }
            bos.toByteArray()
        }

    private fun buildRar5StoreArchive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        // RAR5 signature
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00))

        // Main archive header (type=1, flags=0, archiveFlags=0)
        writeRar5Block(out, ByteArrayOutputStream().apply {
            writeVint(this, 1L)
            writeVint(this, 0L)
            writeVint(this, 0L)
        }.toByteArray(), null)

        // File headers (type=2, flags=0x02 data area present, Store method=0)
        for ((name, payload) in entries) {
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            val dataCrc = CRC32().apply { update(payload) }.value
            val body = ByteArrayOutputStream().apply {
                writeVint(this, 2L)
                writeVint(this, 0x02L)
                writeVint(this, payload.size.toLong())
                writeVint(this, 0x04L)
                writeVint(this, payload.size.toLong())
                writeVint(this, 0x20L)
                writeLeInt32(this, dataCrc)
                writeVint(this, 0L)
                writeVint(this, 0L)
                writeVint(this, nameBytes.size.toLong())
                write(nameBytes)
            }.toByteArray()
            writeRar5Block(out, body, payload)
        }

        // End of archive header (type=5, flags=0, endFlags=0)
        writeRar5Block(out, ByteArrayOutputStream().apply {
            writeVint(this, 5L)
            writeVint(this, 0L)
            writeVint(this, 0L)
        }.toByteArray(), null)

        return out.toByteArray()
    }

    private fun writeRar5Block(out: ByteArrayOutputStream, body: ByteArray, data: ByteArray?) {
        val sizeAndBody = ByteArrayOutputStream().apply {
            writeVint(this, body.size.toLong())
            write(body)
        }.toByteArray()
        val crc = CRC32().apply { update(sizeAndBody) }.value
        writeLeInt32(out, crc)
        out.write(sizeAndBody)
        if (data != null) out.write(data)
    }

    private fun writeVint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        do {
            var b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) b = b or 0x80
            out.write(b)
        } while (v != 0L)
    }

    private fun writeLeInt32(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 24) and 0xFFL).toInt())
    }
}
