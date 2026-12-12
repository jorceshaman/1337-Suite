package com.danielsapps.suite1337.core.documents.pdf

import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTextRegion
import com.danielsapps.suite1337.core.ai.local.TableOcrExporter
import com.danielsapps.suite1337.core.ai.local.TableStructureOcrEngine
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.util.Date
import java.util.zip.ZipInputStream

class PdfBoxProAndTableOcrTest {

    @Test
    fun `pdfbox pro engine handles lazy init text search encryption acroform outline signing and pdfa2b`() {
        val basePdf = buildSamplePdfWithForm()

        // 1. Digital text & normalized bbox search
        val spans = PdfBoxProEngine.extractPageTextAndBoxes(pdfBytes = basePdf, pageIndex = 0)
        assertTrue(spans.any { it.text.contains("Invoice") })
        val matches = PdfBoxProEngine.searchTextWithBounds(pdfBytes = basePdf, query = "Total")
        assertTrue(matches.isNotEmpty())
        assertEquals(0, matches.first().pageIndex)
        assertTrue(matches.first().boundsNorm.first().left in 0f..1f)

        // 2. AES-256 encrypted save & reopen + wrong-password rejection
        val aesOut = ByteArrayOutputStream()
        PdfBoxProEngine.encryptPdf(
            sourceBytes = basePdf,
            newUserPassword = "secret-pdf".toCharArray(),
            cipher = PdfEncryptionCipher.AES_256,
            outputStream = aesOut
        )
        val encryptedBytes = aesOut.toByteArray()
        try {
            PdfBoxProEngine.extractPageTextAndBoxes(pdfBytes = encryptedBytes, pageIndex = 0, password = "wrong".toCharArray())
            fail("Expected PdfPasswordRequiredException on wrong password")
        } catch (ex: PdfPasswordRequiredException) {
            assertTrue(ex.wrongPassword)
        }
        val decSpans = PdfBoxProEngine.extractPageTextAndBoxes(pdfBytes = encryptedBytes, pageIndex = 0, password = "secret-pdf".toCharArray())
        assertTrue(decSpans.any { it.text.contains("Invoice") })

        // 3. AcroForm read & fill
        val fields = PdfBoxProEngine.readAcroFormFields(pdfBytes = basePdf)
        assertTrue(fields.any { it.name == "customerName" && it.kind == PdfFormFieldKind.TEXT })
        assertTrue(fields.any { it.name == "approved" && it.kind == PdfFormFieldKind.CHECKBOX })
        val filledOut = ByteArrayOutputStream()
        PdfBoxProEngine.fillAcroFormFields(
            sourceBytes = basePdf,
            textUpdates = mapOf("customerName" to "Ada Lovelace"),
            checkboxUpdates = mapOf("approved" to true),
            outputStream = filledOut
        )
        val updatedFields = PdfBoxProEngine.readAcroFormFields(pdfBytes = filledOut.toByteArray())
        assertEquals("Ada Lovelace", updatedFields.first { it.name == "customerName" }.textValue)
        assertTrue(updatedFields.first { it.name == "approved" }.checked)

        // 4. TOC Outline write & read
        val outlinedOut = ByteArrayOutputStream()
        PdfBoxProEngine.writeOutline(
            sourceBytes = basePdf,
            nodes = listOf(PdfOutlineNode("Summary", 0, 0)),
            outputStream = outlinedOut
        )
        val readOutline = PdfBoxProEngine.readOutline(pdfBytes = outlinedOut.toByteArray())
        assertEquals(1, readOutline.size)
        assertEquals("Summary", readOutline.first().title)

        // 5. Cryptographic X.509 CMS detached signing & verification
        BouncyCastleInitializer.ensureInstalled()
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val dn = X500Name("CN=1337 Suite Test Signer")
        val certHolder = JcaX509v3CertificateBuilder(
            dn,
            BigInteger.valueOf(now),
            Date(now - 60_000L),
            Date(now + 86_400_000L),
            dn,
            kp.public
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
        val cert = JcaX509CertificateConverter().getCertificate(certHolder)

        val signedOut = ByteArrayOutputStream()
        PdfBoxProEngine.signPdfWithKey(
            sourceBytes = basePdf,
            privateKey = kp.private,
            certChain = listOf(cert),
            reason = "Unit test sign",
            outputStream = signedOut
        )
        val verifications = PdfBoxProEngine.verifySignatures(pdfBytes = signedOut.toByteArray())
        assertEquals(1, verifications.size)
        assertTrue("Expected valid signature, got: ${verifications[0]}", verifications[0].signatureValid)
        assertTrue("Expected whole-doc coverage, got: ${verifications[0]}", verifications[0].coversWholeDocument)
        assertTrue("Expected valid cert time, got: ${verifications[0]}", verifications[0].certificateTimeValid)

        // 6. PDF/A-2b XMP + sRGB OutputIntent export
        val pdfaOut = ByteArrayOutputStream()
        PdfBoxProEngine.exportPdfA2b(
            sourceBytes = basePdf,
            title = "Archive Test",
            author = "1337 Suite",
            outputStream = pdfaOut
        )
        val pdfaBytes = pdfaOut.toByteArray()
        PDDocument.load(ByteArrayInputStream(pdfaBytes)).use { doc ->
            val xmp = doc.documentCatalog.metadata.exportXMPMetadata().use { it.readBytes().toString(StandardCharsets.UTF_8) }
            assertTrue(xmp.contains("<pdfaid:part>2</pdfaid:part>"))
            assertTrue(xmp.contains("<pdfaid:conformance>B</pdfaid:conformance>"))
            assertFalse(doc.documentCatalog.outputIntents.isEmpty())
        }
    }

    @Test
    fun `table ocr token assembly geometric clustering and html csv xlsx exporters produce valid outputs`() {
        val tokens = listOf(
            "<thead>", "<tr>", "<th", "colspan=\"2\"", ">", "</th>", "<th>", "</th>", "</tr>", "</thead>",
            "<tbody>", "<tr>", "<td>", "</td>", "<td>", "</td>", "<td>", "</td>", "</tr>", "</tbody>"
        )
        val grid = TableStructureOcrEngine.assembleGridFromStructureTokens(
            tokens = tokens,
            cellTexts = listOf("Q1, \"North\"", "Notes", "Alpha\nLine", "Beta", "42"),
            script = OcrScript.ENGLISH,
            usedSlanetModel = true
        )
        assertEquals(2, grid.rows)
        assertEquals(3, grid.cols)

        val html = TableOcrExporter.toHtml(grid)
        assertTrue(html.contains("""colspan="2""""))
        assertTrue(html.contains("&quot;North&quot;"))

        val csv = TableOcrExporter.toCsv(grid)
        assertTrue(csv.contains("\"Q1, \"\"North\"\"\""))
        assertTrue(csv.contains("\"Alpha\nLine\""))

        val xlsxBytes = TableOcrExporter.toXlsxBytes(grid, sheetName = "Summary")
        val entries = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(xlsxBytes)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                entries[e.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
                zis.closeEntry()
            }
        }
        assertTrue(entries.containsKey("xl/workbook.xml"))
        assertTrue(entries.containsKey("xl/sharedStrings.xml"))
        assertTrue(entries.containsKey("xl/worksheets/sheet1.xml"))
        assertTrue(entries.getValue("xl/worksheets/sheet1.xml").contains("<mergeCells"))
        assertTrue(entries.getValue("xl/worksheets/sheet1.xml").contains("""ref="A1:B1""""))

        // Geometric fallback clustering test
        val regions = listOf(
            OcrTextRegion("Item", 0.9f, 0.05f, 0.10f, 0.20f, 0.15f),
            OcrTextRegion("Price", 0.9f, 0.55f, 0.10f, 0.70f, 0.15f),
            OcrTextRegion("Book", 0.9f, 0.05f, 0.25f, 0.22f, 0.30f),
            OcrTextRegion("$12", 0.9f, 0.55f, 0.25f, 0.68f, 0.30f)
        )
        val geo = TableStructureOcrEngine.buildTableGridFromRegions(regions)
        assertEquals(2, geo.rows)
        assertEquals(2, geo.cols)
        assertEquals("Item", geo.cellMatrix()[0][0])
        assertEquals("$12", geo.cellMatrix()[1][1])
    }

    private fun buildSamplePdfWithForm(): ByteArray {
        val baos = ByteArrayOutputStream()
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)

            // Register standard Type1 Helvetica directly via COSDictionary so pure-JVM unit tests
            // avoid Android asset AFM loading inside PDType1Font.<clinit>.
            val fontDict = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setItem(COSName.BASE_FONT, COSName.getPDFName("Helvetica"))
            }
            val fontResources = COSDictionary().apply {
                setItem(COSName.getPDFName("F1"), fontDict)
            }
            val resources = PDResources()
            resources.cosObject.setItem(COSName.FONT, fontResources)
            page.resources = resources

            val content = "BT /F1 14 Tf 72 700 Td (Invoice #1337) Tj 0 -24 Td (Total: 99.00 USD) Tj ET\n"
            val pdStream = PDStream(doc, ByteArrayInputStream(content.toByteArray(StandardCharsets.US_ASCII)))
            page.setContents(pdStream)

            val acroForm = PDAcroForm(doc)
            doc.documentCatalog.acroForm = acroForm
            acroForm.defaultResources = resources
            val textField = PDTextField(acroForm).apply {
                partialName = "customerName"
                defaultAppearance = "/F1 12 Tf 0 g"
            }
            val checkBox = PDCheckBox(acroForm).apply {
                partialName = "approved"
            }
            acroForm.fields.add(textField)
            acroForm.fields.add(checkBox)
            textField.value = "Initial"
            doc.save(baos)
        }
        return baos.toByteArray()
    }
}
