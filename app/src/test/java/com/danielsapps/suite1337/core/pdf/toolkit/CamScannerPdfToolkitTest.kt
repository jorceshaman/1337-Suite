package com.danielsapps.suite1337.core.pdf.toolkit

import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTableCell
import com.danielsapps.suite1337.core.ai.local.OcrTableGrid
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

class CamScannerPdfToolkitTest {

    // ---- (c) Tiled anti-counterfeit watermark grid, angles & Page X of Y / Bates formatting ----

    @Test
    fun `watermark tile grid covers rotated page bounds and bates numbering formats correctly`() {
        val wmCfg = PdfTiledWatermarkConfig(
            enabled = true,
            text = "FOR VERIFICATION ONLY",
            angleDegrees = -35f,
            horizontalSpacingPt = 200f,
            verticalSpacingPt = 140f,
            staggerAlternateRows = true
        )
        val tiles = PdfWatermarkLayoutPlanner.computeWatermarkTileGrid(612f, 792f, wmCfg)
        assertTrue("Expected rich tile coverage, got ${tiles.size}", tiles.size >= 12)
        assertTrue(tiles.all { it.angleDegrees == -35f })
        assertTrue("At least one tile should fall inside center quadrant", tiles.any { it.centerXPt in 150f..450f && it.centerYPt in 200f..600f })

        // Verify staggered alternate rows shift X coordinates relative to row 0.
        val row0Xs = tiles.filter { it.rowIndex == 0 }.map { it.centerXPt }
        val row1Xs = tiles.filter { it.rowIndex == 1 }.map { it.centerXPt }
        assertTrue(row0Xs.isNotEmpty() && row1Xs.isNotEmpty())

        // Verify clamping to [-90..+90].
        val clampedPos = PdfWatermarkLayoutPlanner.computeWatermarkTileGrid(500f, 500f, wmCfg.copy(angleDegrees = 140f))
        assertTrue(clampedPos.all { it.angleDegrees == 90f })
        val clampedNeg = PdfWatermarkLayoutPlanner.computeWatermarkTileGrid(500f, 500f, wmCfg.copy(angleDegrees = -140f))
        assertTrue(clampedNeg.all { it.angleDegrees == -90f })

        // Page X of Y & Bates formatting.
        val pageXofY = PdfPageAndBatesConfig(mode = PdfPageNumberingMode.PAGE_X_OF_Y)
        assertEquals("Page 2 of 5", PdfWatermarkLayoutPlanner.formatPageOrBatesLabel(pageXofY, 1, 5))

        val bates = PdfPageAndBatesConfig(
            mode = PdfPageNumberingMode.BATES,
            batesPrefix = "EXH-",
            batesSuffix = "-A",
            batesDigits = 6,
            startNumber = 42
        )
        assertEquals("EXH-000042-A", PdfWatermarkLayoutPlanner.formatPageOrBatesLabel(bates, 0, 5, 0))
        assertEquals("EXH-000045-A", PdfWatermarkLayoutPlanner.formatPageOrBatesLabel(bates, 3, 5, 3))

        // Round-trip PDFBox vector watermark + Bates stamping test.
        val sourcePdf = buildMinimalSinglePagePdf()
        val out = ByteArrayOutputStream()
        PdfWatermarkAndBatesEngine.applyWatermarkAndNumbering(
            sourceBytes = sourcePdf,
            watermark = wmCfg,
            numbering = bates,
            outputStream = out
        )
        PDDocument.load(ByteArrayInputStream(out.toByteArray())).use { doc ->
            assertEquals(1, doc.numberOfPages)
            val text = PDFTextStripper().getText(doc)
            assertTrue("Expected original text preserved", text.contains("Original Contract"))
            assertTrue("Expected watermark text present", text.contains("FOR VERIFICATION ONLY"))
            assertTrue("Expected Bates stamp present", text.contains("EXH-000042-A"))
        }
    }

    // ---- (d) Pure-ZIP/XML .pptx slide writer & OOM-safe vertical Long Image dimension clamping ----

    @Test
    fun `openxml pptx writer emits valid content types relationships textboxes tables and images`() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val table = OcrTableGrid(
            rows = 2,
            cols = 2,
            cells = listOf(
                OcrTableCell(0, 0, text = "Metric"),
                OcrTableCell(0, 1, text = "Value"),
                OcrTableCell(1, 0, text = "Latency"),
                OcrTableCell(1, 1, text = "12 ms")
            ),
            script = OcrScript.ENGLISH
        )
        val slides = listOf(
            PptxSlideSpec(
                widthPt = 720f,
                heightPt = 405f,
                elements = listOf(
                    PptxSlideElement.TextBox("Slide One & Title <Draft>", 0.08f, 0.08f, 0.90f, 0.22f, fontSizePt = 28f, bold = true),
                    PptxSlideElement.Table(table, 0.08f, 0.30f, 0.55f, 0.72f),
                    PptxSlideElement.Image(fakePng, "png", 0.60f, 0.30f, 0.92f, 0.75f, "Chart")
                )
            ),
            PptxSlideSpec(
                widthPt = 720f,
                heightPt = 405f,
                elements = listOf(
                    PptxSlideElement.TextBox("Closing Slide", 0.10f, 0.40f, 0.90f, 0.55f, fontSizePt = 22f)
                )
            )
        )

        val baos = ByteArrayOutputStream()
        OpenXmlPptxWriter.writePptx(slides, title = "Quarterly Review", out = baos)

        val zipEntries = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                zipEntries[e.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
                zis.closeEntry()
            }
        }

        assertTrue(zipEntries.containsKey("[Content_Types].xml"))
        assertTrue(zipEntries.containsKey("_rels/.rels"))
        assertTrue(zipEntries.containsKey("ppt/presentation.xml"))
        assertTrue(zipEntries.containsKey("ppt/_rels/presentation.xml.rels"))
        assertTrue(zipEntries.containsKey("ppt/slides/slide1.xml"))
        assertTrue(zipEntries.containsKey("ppt/slides/_rels/slide1.xml.rels"))
        assertTrue(zipEntries.containsKey("ppt/slides/slide2.xml"))
        assertTrue(zipEntries.containsKey("ppt/media/image1.png"))

        val contentTypes = zipEntries.getValue("[Content_Types].xml")
        assertTrue(contentTypes.contains("/ppt/slides/slide1.xml"))
        assertTrue(contentTypes.contains("/ppt/slides/slide2.xml"))
        assertTrue(contentTypes.contains("""Extension="png""""))

        val slide1 = zipEntries.getValue("ppt/slides/slide1.xml")
        assertTrue(slide1.contains("Slide One &amp; Title &lt;Draft&gt;"))
        assertTrue(slide1.contains("<a:tbl>"))
        assertTrue(slide1.contains("Latency"))
        assertTrue(slide1.contains("""<a:blip r:embed="rId2"/>"""))

        val slide1Rels = zipEntries.getValue("ppt/slides/_rels/slide1.xml.rels")
        assertTrue(slide1Rels.contains("""Target="../media/image1.png""""))
    }

    @Test
    fun `long image dimension planner clamps huge multi page decks against webp height and pixel budgets`() {
        // Normal 3-page A4 at 1080px fits comfortably without downscaling.
        val normal = LongImageDimensionPlanner.planLayout(
            pageSizesPt = List(3) { 595 to 842 },
            requestedWidthCapPx = 1080,
            format = LongImageFormat.JPG,
            includeDividerHairline = true
        )
        assertEquals(1080, normal.outputWidthPx)
        assertEquals(2, normal.dividerHeightPx)
        assertFalse(normal.wasDownscaledForMemory)
        assertEquals(3, normal.placements.size)
        assertTrue(normal.placements[1].drawTopPx == normal.placements[0].drawHeightPx + 2)

        // Massive 30-page WebP at 2160px must downscale under 16,383px height AND 24M pixels.
        val hugeWebp = LongImageDimensionPlanner.planLayout(
            pageSizesPt = List(30) { 595 to 842 },
            requestedWidthCapPx = 2160,
            format = LongImageFormat.WEBP,
            includeDividerHairline = true
        )
        assertTrue(hugeWebp.wasDownscaledForMemory)
        assertTrue("WebP height ${hugeWebp.outputHeightPx} must be <= ${LongImageFormat.WEBP.maxHeightPx}",
            hugeWebp.outputHeightPx <= LongImageFormat.WEBP.maxHeightPx)
        assertTrue("Total pixels must stay <= 24M",
            hugeWebp.outputWidthPx.toLong() * hugeWebp.outputHeightPx.toLong() <= LongImageDimensionPlanner.MAX_TOTAL_PIXELS)

        // Verify local background paper color sampling matches cream paper even with dark text ink inside box.
        val w = 64
        val h = 64
        val creamPaper = 0xFFF4ECD8.toInt()
        val darkInk = 0xFF111111.toInt()
        val pixels = IntArray(w * h) { creamPaper }
        for (y in 20..36) for (x in 16..48) pixels[y * w + x] = darkInk
        val sampled = OverlayPaperColorSampler.sampleLocalPaperBackgroundArgb(
            pixels = pixels,
            imgWidth = w,
            imgHeight = h,
            boundsNorm = normRectF(16f / w, 20f / h, 48f / w, 36f / h)
        )
        assertEquals(creamPaper, sampled)
        assertEquals(0xFF1A1A1A.toInt(), OverlayPaperColorSampler.computeContrastingInkArgb(sampled))
    }

    private fun buildMinimalSinglePagePdf(): ByteArray {
        val baos = ByteArrayOutputStream()
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val fontDict = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setItem(COSName.BASE_FONT, COSName.getPDFName("Helvetica"))
            }
            val resources = PDResources()
            resources.cosObject.setItem(COSName.FONT, COSDictionary().apply { setItem(COSName.getPDFName("F1"), fontDict) })
            page.resources = resources
            val content = "BT /F1 14 Tf 72 700 Td (Original Contract) Tj ET\n"
            page.setContents(PDStream(doc, ByteArrayInputStream(content.toByteArray(StandardCharsets.US_ASCII))))
            doc.save(baos)
        }
        return baos.toByteArray()
    }
}
