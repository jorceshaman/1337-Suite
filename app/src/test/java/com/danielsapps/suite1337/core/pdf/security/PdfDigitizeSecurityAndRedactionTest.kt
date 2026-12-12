package com.danielsapps.suite1337.core.pdf.security

import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTableCell
import com.danielsapps.suite1337.core.ai.local.OcrTableGrid
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfEncryptionCipher
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.documents.pdf.PdfPasswordRequiredException
import com.danielsapps.suite1337.core.pdf.digitize.DigitizedCellValue
import com.danielsapps.suite1337.core.pdf.digitize.DigitizedDocxElement
import com.danielsapps.suite1337.core.pdf.digitize.DigitizedDocxPage
import com.danielsapps.suite1337.core.pdf.digitize.DigitizedSheetSpec
import com.danielsapps.suite1337.core.pdf.digitize.OpenXmlDigitizedDocxWriter
import com.danielsapps.suite1337.core.pdf.digitize.OpenXmlDigitizedXlsxWriter
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.core.security.InMemorySecretVault
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.util.Date
import java.util.zip.DeflaterOutputStream
import java.util.zip.ZipInputStream

class PdfDigitizeSecurityAndRedactionTest {

    @Test
    fun `digitized xlsx writes numeric currency cells and mergeCells and docx emits headings tables and figures`() {
        val parsed = OpenXmlDigitizedXlsxWriter.parseNumericOrCurrencyCell("\$1,245.50") as DigitizedCellValue.NumberValue
        assertEquals(1245.5, parsed.value, 0.001)
        assertTrue(OpenXmlDigitizedXlsxWriter.parseNumericOrCurrencyCell("00142") is DigitizedCellValue.Text)

        val grid = OcrTableGrid(
            rows = 3,
            cols = 2,
            cells = listOf(
                OcrTableCell(0, 0, colSpan = 2, text = "Expense Report", isHeader = true),
                OcrTableCell(1, 0, text = "Item", isHeader = true),
                OcrTableCell(1, 1, text = "Amount", isHeader = true),
                OcrTableCell(2, 0, text = "Cloud Hosting"),
                OcrTableCell(2, 1, text = "\$1,245.50")
            ),
            script = OcrScript.ENGLISH
        )

        val xlsxBytes = ByteArrayOutputStream().also {
            OpenXmlDigitizedXlsxWriter.writeWorkbook(listOf(DigitizedSheetSpec("Receipts", grid)), it)
        }.toByteArray()
        val xlsxEntries = readZipUtf8(xlsxBytes)
        val sheetXml = xlsxEntries.getValue("xl/worksheets/sheet1.xml")
        assertTrue(sheetXml.contains("<mergeCell ref=\"A1:B1\"/>"))
        assertTrue(sheetXml.contains("<v>1245.5</v>"))

        val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
        val docxBytes = ByteArrayOutputStream().also {
            OpenXmlDigitizedDocxWriter.writeDocx(
                pages = listOf(
                    DigitizedDocxPage(
                        elements = listOf(
                            DigitizedDocxElement.Heading("Quarterly Statement", level = 1),
                            DigitizedDocxElement.Paragraph("Prepared cleanly offline."),
                            DigitizedDocxElement.Table(grid),
                            DigitizedDocxElement.Figure(fakePng, "png")
                        )
                    )
                ),
                title = "Statement",
                out = it
            )
        }.toByteArray()
        val docxEntries = readZipUtf8(docxBytes)
        val docXml = docxEntries.getValue("word/document.xml")
        assertTrue(docXml.contains("Heading1"))
        assertTrue(docXml.contains("Quarterly Statement"))
        assertTrue(docXml.contains("<w:gridSpan w:val=\"2\"/>"))
        assertTrue(docXml.contains("<w:drawing>"))
        assertTrue(docxEntries.containsKey("word/media/image1.png"))
    }

    @Test
    fun `acroforms fill round trip flatten and vault vector signature placement succeed`() = runBlocking {
        val formPdf = buildAcroFormPdf()
        val fields = PdfBoxProEngine.readAcroFormFields(pdfBytes = formPdf)
        assertEquals(2, fields.size)

        // Editable fill round-trip
        val filledEditable = ByteArrayOutputStream().also {
            PdfBoxProEngine.fillAcroFormFields(
                sourceBytes = formPdf,
                textUpdates = mapOf("ApplicantName" to "Jane Doe"),
                checkboxUpdates = mapOf("AcceptedTerms" to true),
                flatten = false,
                outputStream = it
            )
        }.toByteArray()
        val reread = PdfBoxProEngine.readAcroFormFields(pdfBytes = filledEditable)
        assertEquals("Jane Doe", reread.first { it.name == "ApplicantName" }.textValue)
        assertTrue(reread.first { it.name == "AcceptedTerms" }.checked)

        // Flattened fill removes editable AcroForm widgets
        val filledFlat = ByteArrayOutputStream().also {
            PdfBoxProEngine.fillAcroFormFields(
                sourceBytes = formPdf,
                textUpdates = mapOf("ApplicantName" to "Jane Doe"),
                checkboxUpdates = mapOf("AcceptedTerms" to true),
                flatten = true,
                outputStream = it
            )
        }.toByteArray()
        PDDocument.load(ByteArrayInputStream(filledFlat)).use { doc ->
            assertTrue(doc.documentCatalog.acroForm?.fields.isNullOrEmpty())
        }

        // Vector signature vault persistence + stamping onto PDF
        val vault = PdfSignatureStampVault(InMemorySecretVault())
        val sig = SavedPdfSignatureStamp(
            label = "Jane Ink",
            kind = SignatureStampKind.WET_INK_SIGNATURE,
            strokes = listOf(VectorInkStroke(listOf(VectorInkPoint(0.05f, 0.8f), VectorInkPoint(0.9f, 0.2f))))
        )
        vault.save(sig)
        assertEquals(1, vault.loadAll().size)

        val stamped = ByteArrayOutputStream().also {
            PdfVectorSignatureAndUnlockEngine.placeVectorSignaturesAndStampsOnPdf(
                sourceBytes = filledEditable,
                placements = listOf(PdfSignaturePlacement(0, PdfNormRect(0.5f, 0.7f, 0.9f, 0.85f), sig)),
                outputStream = it
            )
        }.toByteArray()
        assertTrue(stamped.size > filledEditable.size)
    }

    @Test
    fun `aes 256 encrypt wrong password reject decrypt unlock round trip and char array zeroing`() {
        val raw = buildMixedContentPdf()
        val userPwd = "SuiteUser!2026".toCharArray()
        val ownerPwd = "SuiteOwner!2026".toCharArray()

        val encrypted = ByteArrayOutputStream().also {
            PdfBoxProEngine.encryptPdf(
                sourceBytes = raw,
                newUserPassword = userPwd,
                newOwnerPassword = ownerPwd,
                cipher = PdfEncryptionCipher.AES_256,
                outputStream = it
            )
        }.toByteArray()
        assertTrue("User password CharArray must be zeroed", userPwd.all { it == '\u0000' })
        assertTrue("Owner password CharArray must be zeroed", ownerPwd.all { it == '\u0000' })

        var threwWrongPwd = false
        try {
            PdfBoxProEngine.extractPageTextAndBoxes(pdfBytes = encrypted, pageIndex = 0, password = "wrong".toCharArray())
        } catch (e: PdfPasswordRequiredException) {
            threwWrongPwd = e.wrongPassword
        }
        assertTrue("Wrong password must throw PdfPasswordRequiredException", threwWrongPwd)

        val unlocked = ByteArrayOutputStream().also {
            val unlockChars = "SuiteUser!2026".toCharArray()
            PdfVectorSignatureAndUnlockEngine.unlockAndDecryptPdf(
                sourceBytes = encrypted,
                password = unlockChars,
                outputStream = it
            )
            assertTrue("Unlock password CharArray must be zeroed", unlockChars.all { c -> c == '\u0000' })
        }.toByteArray()

        PDDocument.load(ByteArrayInputStream(unlocked)).use { doc ->
            assertFalse(doc.isEncrypted)
            assertTrue(PDFTextStripper().getText(doc).contains("Status: OK"))
        }
    }

    @Test
    fun `x509 pkcs7 detached signature verifies signer and full certificate chain`() {
        BouncyCastleInitializer.ensureInstalled()
        val caPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val leafPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val start = Date(now - 86_400_000L)
        val end = Date(now + 30L * 86_400_000L)
        val converter = JcaX509CertificateConverter()

        val caName = X500Name("CN=1337 Test Root CA")
        val caCert: X509Certificate = converter.getCertificate(
            JcaX509v3CertificateBuilder(caName, BigInteger.ONE, start, end, caName, caPair.public)
                .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
                .build(JcaContentSignerBuilder("SHA256withRSA").build(caPair.private))
        )
        val leafName = X500Name("CN=Alice Signer")
        val leafCert: X509Certificate = converter.getCertificate(
            JcaX509v3CertificateBuilder(caName, BigInteger.valueOf(2), start, end, leafName, leafPair.public)
                .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
                .build(JcaContentSignerBuilder("SHA256withRSA").build(caPair.private))
        )

        val src = buildMixedContentPdf()
        val signed = ByteArrayOutputStream().also {
            PdfBoxProEngine.signPdfWithKey(
                sourceBytes = src,
                privateKey = leafPair.private,
                certChain = listOf(leafCert, caCert),
                reason = "Approved",
                location = "Lab",
                outputStream = it
            )
        }.toByteArray()

        val results = PdfBoxProEngine.verifySignatures(pdfBytes = signed)
        assertEquals(1, results.size)
        val v = results.first()
        assertTrue("Expected signatureValid=true", v.signatureValid)
        assertTrue("Expected coversWholeDocument=true", v.coversWholeDocument)
        assertTrue("Expected certificateTimeValid=true", v.certificateTimeValid)
        assertTrue("Expected full X.509 chain verified", v.chainVerified)
        assertEquals(2, v.certChainLength)
    }

    @Test
    fun `true redaction strips mixed line glyphs xmp metadata and raster image pixels from raw uncompressed streams`() {
        val secretSsn = "123-45-6789"
        val secretEmail = "leaked.user@example.org"
        val sourcePdf = buildMixedContentPdf(secretSsn = secretSsn, secretEmail = secretEmail)

        val out = ByteArrayOutputStream()
        val report = PdfTrueRedactionEngine.redactPdf(
            sourceBytes = sourcePdf,
            request = PdfRedactionRequest(
                areas = listOf(PdfRedactionArea(0, PdfNormRect(0.05f, 0.55f, 0.35f, 0.85f))), // intersects raster image
                literalTerms = listOf(secretEmail),
                regexPatterns = listOf("""\b\d{3}-\d{2}-\d{4}\b"""),
                fillColorArgb = 0xFF000000.toInt(),
                scrubMetadataAndXmp = true,
                compressOutputStreams = false
            ),
            outputStream = out
        )
        val redactedBytes = out.toByteArray()
        assertTrue(report.redactedAreaCount >= 2)
        assertTrue(report.textOperatorStrippedCount >= 1)
        assertTrue("Expected raster image scrubbed", report.rasterImagesScrubbedCount >= 1)

        // 1. Assert redacted strings are 100% absent from PDFTextStripper while surviving text remains!
        PDDocument.load(ByteArrayInputStream(redactedBytes)).use { doc ->
            val extracted = PDFTextStripper().getText(doc)
            assertFalse("SSN leaked in PDFTextStripper: $extracted", extracted.contains(secretSsn))
            assertFalse("Email leaked in PDFTextStripper: $extracted", extracted.contains(secretEmail))
            assertTrue("Surviving text on same line missing: $extracted", extracted.contains("Status: OK"))

            // 2. Assert redacted strings are 100% absent from every raw COSStream!
            doc.getDocument().objects.forEach { obj ->
                val cs = obj.getObject() as? COSStream ?: return@forEach
                val decoded = runCatching { cs.createInputStream().use { it.readBytes().toString(StandardCharsets.ISO_8859_1) } }.getOrDefault("")
                assertFalse("SSN leaked inside COSStream!", decoded.contains(secretSsn))
                assertFalse("Email leaked inside COSStream!", decoded.contains(secretEmail))
            }

            // 3. Assert raster image pixels inside redaction box were physically zeroed to black!
            val imgRes = doc.getPage(0).resources.getXObject(COSName.getPDFName("Im1")) as PDImageXObject
            val rawRgb = imgRes.createInputStream().use { it.readBytes() }
            assertEquals("Top-left redacted pixel R must be 0", 0, rawRgb[0].toInt() and 0xFF)
            assertEquals("Top-left redacted pixel G must be 0", 0, rawRgb[1].toInt() and 0xFF)
            assertEquals("Top-left redacted pixel B must be 0", 0, rawRgb[2].toInt() and 0xFF)
        }

        // 4. Assert raw uncompressed PDF file bytes contain ZERO occurrences of SSN or Email!
        val rawText = String(redactedBytes, StandardCharsets.ISO_8859_1)
        assertFalse("SSN leaked in raw PDF bytes!", rawText.contains(secretSsn))
        assertFalse("Email leaked in raw PDF bytes!", rawText.contains(secretEmail))
    }

    private fun buildMixedContentPdf(
        secretSsn: String = "123-45-6789",
        secretEmail: String = "leaked.user@example.org"
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.documentInformation.subject = "Owner $secretEmail"
            val xmp = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?><x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:description>$secretEmail</dc:description></rdf:Description></rdf:RDF></x:xmpmeta><?xpacket end="w"?>"""
            doc.documentCatalog.metadata = PDMetadata(doc).apply { importXMPMetadata(xmp.toByteArray(StandardCharsets.UTF_8)) }

            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val fontDict = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.TYPE1)
                setItem(COSName.BASE_FONT, COSName.getPDFName("Helvetica"))
            }
            val resources = PDResources()
            resources.cosObject.setItem(COSName.FONT, COSDictionary().apply { setItem(COSName.getPDFName("F1"), fontDict) })

            // Solid bright white 20x20 RGB raster image drawn at lower-left (x=40..220, y=120..300)
            val rgb = ByteArray(20 * 20 * 3) { 0xFF.toByte() }
            val deflated = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { d -> d.write(rgb) } }.toByteArray()
            val img = PDImageXObject(doc, ByteArrayInputStream(deflated), COSName.FLATE_DECODE, 20, 20, 8, PDDeviceRGB.INSTANCE)
            resources.put(COSName.getPDFName("Im1"), img)
            page.resources = resources

            val content = """
                BT /F1 12 Tf 72 700 Td (Customer SSN: $secretSsn Status: OK) Tj ET
                BT /F1 12 Tf 72 670 Td (Contact: $secretEmail) Tj ET
                q 180 0 0 180 40 120 cm /Im1 Do Q
            """.trimIndent()
            page.setContents(PDStream(doc, ByteArrayInputStream(content.toByteArray(StandardCharsets.US_ASCII))))
            doc.save(baos)
        }
        return baos.toByteArray()
    }

    private fun buildAcroFormPdf(): ByteArray {
        val baos = ByteArrayOutputStream()
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.LETTER)
            doc.addPage(page)
            val form = PDAcroForm(doc)
            doc.documentCatalog.acroForm = form

            val textField = PDTextField(form).apply {
                partialName = "ApplicantName"
                widgets.first().rectangle = PDRectangle(72f, 700f, 200f, 24f)
                widgets.first().page = page
            }
            val checkBox = PDCheckBox(form).apply {
                partialName = "AcceptedTerms"
                widgets.first().rectangle = PDRectangle(72f, 660f, 18f, 18f)
                widgets.first().page = page
            }
            form.fields = listOf(textField, checkBox)
            page.annotations.addAll(listOf(textField.widgets.first() as PDAnnotationWidget, checkBox.widgets.first() as PDAnnotationWidget))

            PDPageContentStream(doc, page).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 12f)
                cs.newLineAtOffset(72f, 740f)
                cs.showText("Application Form")
                cs.endText()
            }
            doc.save(baos)
        }
        return baos.toByteArray()
    }

    private fun readZipUtf8(bytes: ByteArray): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                map[e.name] = zis.readBytes().toString(StandardCharsets.UTF_8)
                zis.closeEntry()
            }
        }
        return map
    }
}
