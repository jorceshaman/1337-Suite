package com.danielsapps.suite1337.core.documents.pdf

import android.content.Context
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocumentCatalog
import com.tom_roush.pdfbox.pdmodel.common.PDMetadata
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDOutputIntent
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.PDSignature
import com.tom_roush.pdfbox.pdmodel.interactive.digitalsignature.SignatureInterface
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.CMSSignedData
import org.bouncycastle.cms.CMSSignedDataGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.cms.jcajce.JcaSimpleSignerInfoVerifierBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cryptographic X.509 CMS detached PDF signing/verification and PDF/A-2b XMP + sRGB
 * ICC OutputIntent archival export helpers extracted from [PdfBoxProEngine].
 */
internal object PdfBoxSigningAndPdfAHelper {

    fun signPdfWithPkcs12Bytes(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        pkcs12Bytes: ByteArray,
        pkcs12Password: CharArray,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) {
        BouncyCastleInitializer.ensureInstalled()
        val ks = KeyStore.getInstance("PKCS12")
        try {
            ByteArrayInputStream(pkcs12Bytes).use { ks.load(it, pkcs12Password) }
            val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
                ?: throw IOException("No signing private key found in PKCS#12 keystore.")
            val privateKey = ks.getKey(alias, pkcs12Password) as? PrivateKey
                ?: throw IOException("Unable to load signing private key.")
            val chain = ks.getCertificateChain(alias)?.mapNotNull { it as? X509Certificate }
                ?: throw IOException("No X.509 certificate chain found for alias $alias.")
            signPdfWithKey(context, sourceBytes, sourcePassword, privateKey, chain, reason, location, outputStream)
        } finally {
            pkcs12Password.fill('\u0000')
        }
    }

    fun signPdfWithPkcs12(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        pkcs12File: File,
        pkcs12Password: CharArray,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) {
        BouncyCastleInitializer.ensureInstalled()
        val ks = KeyStore.getInstance("PKCS12")
        try {
            FileInputStream(pkcs12File).use { ks.load(it, pkcs12Password) }
            val alias = ks.aliases().toList().firstOrNull { ks.isKeyEntry(it) }
                ?: throw IOException("No signing private key found in PKCS#12 keystore.")
            val privateKey = ks.getKey(alias, pkcs12Password) as? PrivateKey
                ?: throw IOException("Unable to load signing private key.")
            val chain = ks.getCertificateChain(alias)?.mapNotNull { it as? X509Certificate }
                ?: throw IOException("No X.509 certificate chain found for alias $alias.")
            signPdfWithKey(context, sourceBytes, sourcePassword, privateKey, chain, reason, location, outputStream)
        } finally {
            pkcs12Password.fill('\u0000')
        }
    }

    fun signPdfWithKey(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        privateKey: PrivateKey,
        certChain: List<X509Certificate>,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) {
        if (certChain.isEmpty()) throw IOException("Certificate chain must not be empty.")
        BouncyCastleInitializer.ensureInstalled()
        val signerCert = certChain.first()
        val sigAlg = when (privateKey.algorithm.uppercase(Locale.US)) {
            "EC", "ECDSA" -> "SHA256withECDSA"
            "DSA" -> "SHA256withDSA"
            else -> "SHA256withRSA"
        }

        PdfBoxProEngine.withLoadedDocument(context, sourceBytes, sourcePassword) { doc ->
            val signature = PDSignature().apply {
                setFilter(PDSignature.FILTER_ADOBE_PPKLITE)
                setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED)
                name = signerCert.subjectX500Principal.name
                this.reason = reason
                if (location.isNotBlank()) this.location = location
                signDate = Calendar.getInstance()
            }
            val sigInterface = SignatureInterface { contentStream ->
                val rawData = contentStream.readBytes()
                val gen = CMSSignedDataGenerator()
                val contentSigner = JcaContentSignerBuilder(sigAlg).build(privateKey)
                val signerInfoGen = JcaSignerInfoGeneratorBuilder(
                    JcaDigestCalculatorProviderBuilder().build()
                ).build(contentSigner, signerCert)
                gen.addSignerInfoGenerator(signerInfoGen)
                gen.addCertificates(JcaCertStore(certChain))
                val cmsData = gen.generate(CMSProcessableByteArray(rawData), false)
                cmsData.encoded
            }
            doc.addSignature(signature, sigInterface)
            doc.saveIncremental(outputStream)
            outputStream.flush()
        }
    }

    fun verifySignatures(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null
    ): List<PdfSignatureVerification> {
        BouncyCastleInitializer.ensureInstalled()
        return PdfBoxProEngine.withLoadedDocument(context, pdfBytes, password) { doc ->
            val sigFields = runCatching { doc.signatureFields }.getOrDefault(emptyList())
            val sigDicts = if (sigFields.isNotEmpty()) {
                sigFields.mapNotNull { f -> f.signature?.let { f.fullyQualifiedName.orEmpty() to it } }
            } else {
                doc.signatureDictionaries.mapIndexed { i, s -> "Signature${i + 1}" to s }
            }
            val certConverter = JcaX509CertificateConverter()
            sigDicts.map { (fieldName, sig) ->
                val byteRange = sig.byteRange
                val coversWhole = byteRange != null && byteRange.size == 4 &&
                    byteRange[0] == 0 &&
                    (byteRange[2].toLong() + byteRange[3].toLong()) == pdfBytes.size.toLong()
                var valid = false
                var subjectDn = ""
                var issuerDn = ""
                var certTimeOk = false
                var chainVerified = false
                var chainLength = 0
                runCatching {
                    val signedContent = sig.getSignedContent(pdfBytes)
                    val cmsBytes = sig.getContents(pdfBytes)
                    val contentInfo = ASN1InputStream(ByteArrayInputStream(cmsBytes)).use { asn1 ->
                        ContentInfo.getInstance(asn1.readObject())
                    }
                    val cms = CMSSignedData(CMSProcessableByteArray(signedContent), contentInfo)
                    val certs = cms.certificates
                    val allHolders = certs.getMatches(null).map { certConverter.getCertificate(it) }
                    chainLength = allHolders.size
                    val signerInfos = cms.signerInfos.signers
                    if (signerInfos.isNotEmpty()) {
                        var allVerified = true
                        for (signerInfo in signerInfos) {
                            @Suppress("UNCHECKED_CAST")
                            val matches = certs.getMatches(
                                signerInfo.sid as org.bouncycastle.util.Selector<X509CertificateHolder>
                            )
                            val holder = matches.firstOrNull() ?: run { allVerified = false; break }
                            val x509 = certConverter.getCertificate(holder)
                            if (subjectDn.isEmpty()) {
                                subjectDn = x509.subjectX500Principal.name
                                issuerDn = x509.issuerX500Principal.name
                                val signDate = sig.signDate?.time ?: Date()
                                certTimeOk = runCatching {
                                    x509.checkValidity(signDate)
                                    true
                                }.getOrDefault(false)
                                chainVerified = verifyCertChainLinks(x509, allHolders)
                            }
                            val verifier = JcaSimpleSignerInfoVerifierBuilder().build(holder)
                            if (!signerInfo.verify(verifier)) {
                                allVerified = false
                            }
                        }
                        valid = allVerified
                    }
                }
                PdfSignatureVerification(
                    fieldName = fieldName,
                    signerName = sig.name.orEmpty().ifBlank { subjectDn },
                    subjectDn = subjectDn,
                    issuerDn = issuerDn,
                    reason = sig.reason.orEmpty(),
                    location = sig.location.orEmpty(),
                    signDateMs = sig.signDate?.timeInMillis,
                    signatureValid = valid,
                    coversWholeDocument = coversWhole,
                    certificateTimeValid = certTimeOk,
                    chainVerified = chainVerified,
                    certChainLength = chainLength
                )
            }
        }
    }

    private fun verifyCertChainLinks(leaf: X509Certificate, pool: List<X509Certificate>): Boolean {
        var current = leaf
        val visited = HashSet<String>()
        for (hop in 0 until 10) {
            val id = current.subjectX500Principal.name + "#" + current.serialNumber
            if (!visited.add(id)) return false
            if (current.subjectX500Principal == current.issuerX500Principal) {
                return runCatching { current.verify(current.publicKey); true }.getOrDefault(false)
            }
            val issuer = pool.firstOrNull { it.subjectX500Principal == current.issuerX500Principal } ?: return false
            val ok = runCatching { current.verify(issuer.publicKey); true }.getOrDefault(false)
            if (!ok) return false
            current = issuer
        }
        return false
    }

    fun exportPdfA2b(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        title: String = "Document",
        author: String = "1337 Suite",
        outputStream: OutputStream
    ) {
        PdfBoxProEngine.withLoadedDocument(context, sourceBytes, password) { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.version = 1.7f
            val catalog: PDDocumentCatalog = doc.documentCatalog

            val info = doc.documentInformation.apply {
                this.title = title
                this.author = author
                creator = "1337 Media and File Suite"
                producer = "PDFBox-Android / 1337 Suite"
                modificationDate = Calendar.getInstance()
            }
            doc.documentInformation = info

            val xmpBytes = buildPdfA2bXmpMetadata(title, author)
            val metadata = PDMetadata(doc).apply { importXMPMetadata(xmpBytes) }
            catalog.metadata = metadata

            // Embed minimal valid ICC v2 sRGB OutputIntent profile for PDF/A-2b RGB conformance.
            val iccBytes = buildMinimalSrgbIccProfile()
            val intent = PDOutputIntent(doc, ByteArrayInputStream(iccBytes)).apply {
                this.info = "sRGB IEC61966-2.1"
                outputCondition = "sRGB"
                outputConditionIdentifier = "sRGB IEC61966-2.1"
                registryName = "http://www.color.org"
            }
            catalog.addOutputIntent(intent)

            // Ensure document trailer carries a valid /ID array (required by PDF/A-2b).
            val docIdBytes = MessageDigest.getInstance("MD5")
                .digest("$title|${System.currentTimeMillis()}".toByteArray(StandardCharsets.UTF_8))
            val idArray = COSArray().apply {
                add(COSString(docIdBytes))
                add(COSString(docIdBytes))
            }
            doc.document.trailer.setItem(COSName.ID, idArray)
            if (!catalog.cosObject.containsKey(COSName.LANG)) {
                catalog.language = "en"
            }

            doc.save(outputStream)
            outputStream.flush()
        }
    }

    private fun buildPdfA2bXmpMetadata(title: String, author: String): ByteArray {
        val escTitle = escapeXml(title)
        val escAuthor = escapeXml(author)
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val nowIso = sdf.format(Date())
        val xmp = """
            <?xpacket begin="&#xFEFF;" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description rdf:about=""
                    xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/"
                    xmlns:dc="http://purl.org/dc/elements/1.1/"
                    xmlns:xmp="http://ns.adobe.com/xap/1.0/"
                    xmlns:pdf="http://ns.adobe.com/pdf/1.3/">
                  <pdfaid:part>2</pdfaid:part>
                  <pdfaid:conformance>B</pdfaid:conformance>
                  <dc:format>application/pdf</dc:format>
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">$escTitle</rdf:li></rdf:Alt></dc:title>
                  <dc:creator><rdf:Seq><rdf:li>$escAuthor</rdf:li></rdf:Seq></dc:creator>
                  <xmp:CreatorTool>1337 Media and File Suite</xmp:CreatorTool>
                  <xmp:CreateDate>$nowIso</xmp:CreateDate>
                  <xmp:ModifyDate>$nowIso</xmp:ModifyDate>
                  <pdf:Producer>PDFBox-Android / 1337 Suite</pdf:Producer>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>
            <?xpacket end="w"?>
        """.trimIndent()
        return xmp.toByteArray(StandardCharsets.UTF_8)
    }

    private fun escapeXml(s: String): String = buildString(s.length) {
        s.forEach { c ->
            when (c) {
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '&' -> append("&amp;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    /**
     * Generates a compact, structurally valid ICC v2.4 RGB display profile header + required tags
     * (`desc`, `wtpt`, `rXYZ`, `gXYZ`, `bXYZ`, `rTRC`, `gTRC`, `bTRC`, `cprt`) for sRGB PDF/A-2b.
     */
    internal fun buildMinimalSrgbIccProfile(): ByteArray {
        val descText = "sRGB IEC61966-2.1\u0000".toByteArray(StandardCharsets.US_ASCII)
        val descTag = ByteArrayOutputStream().apply {
            write("desc".toByteArray(StandardCharsets.US_ASCII))
            write(ByteBuffer.allocate(4).putInt(0).array())
            write(ByteBuffer.allocate(4).putInt(descText.size).array())
            write(descText)
            write(ByteArray(12))
        }.toByteArray()

        val cprtTag = ByteArrayOutputStream().apply {
            write("text".toByteArray(StandardCharsets.US_ASCII))
            write(ByteBuffer.allocate(4).putInt(0).array())
            write("CC0 / 1337 Suite sRGB\u0000".toByteArray(StandardCharsets.US_ASCII))
        }.toByteArray()

        fun xyzTag(x: Int, y: Int, z: Int): ByteArray = ByteBuffer.allocate(20).apply {
            put("XYZ ".toByteArray(StandardCharsets.US_ASCII))
            putInt(0)
            putInt(x); putInt(y); putInt(z)
        }.array()

        val gammaTag = ByteBuffer.allocate(14).apply {
            put("curv".toByteArray(StandardCharsets.US_ASCII))
            putInt(0)
            putInt(1)
            putShort(0x0233.toShort())
        }.array()

        val tags = listOf(
            "desc" to descTag,
            "cprt" to cprtTag,
            "wtpt" to xyzTag(0x0000F6D6, 0x00010000, 0x0000D32D),
            "rXYZ" to xyzTag(0x00006FA2, 0x000038F5, 0x00000390),
            "gXYZ" to xyzTag(0x00006299, 0x0000B785, 0x000018DA),
            "bXYZ" to xyzTag(0x000024A0, 0x00000F84, 0x0000B6CF),
            "rTRC" to gammaTag,
            "gTRC" to gammaTag,
            "bTRC" to gammaTag
        )

        val headerSize = 128
        val tableSize = 4 + tags.size * 12
        var cursor = headerSize + tableSize
        val tagEntries = mutableListOf<Triple<String, Int, Int>>()
        val body = ByteArrayOutputStream()
        for ((sig, raw) in tags) {
            val paddedLen = (raw.size + 3) and 3.inv()
            tagEntries += Triple(sig, cursor, raw.size)
            body.write(raw)
            repeat(paddedLen - raw.size) { body.write(0) }
            cursor += paddedLen
        }

        val totalSize = cursor
        val profile = ByteBuffer.allocate(totalSize).apply {
            putInt(totalSize)
            put("1337".toByteArray(StandardCharsets.US_ASCII))
            put(byteArrayOf(0x02, 0x40, 0x00, 0x00))
            put("mntr".toByteArray(StandardCharsets.US_ASCII))
            put("RGB ".toByteArray(StandardCharsets.US_ASCII))
            put("XYZ ".toByteArray(StandardCharsets.US_ASCII))
            position(36)
            put("acsp".toByteArray(StandardCharsets.US_ASCII))
            put("MSFT".toByteArray(StandardCharsets.US_ASCII))
            position(68)
            putInt(0x0000F6D6); putInt(0x00010000); putInt(0x0000D32D)
            position(128)
            putInt(tags.size)
            for ((sig, off, sz) in tagEntries) {
                put(sig.toByteArray(StandardCharsets.US_ASCII))
                putInt(off)
                putInt(sz)
            }
            put(body.toByteArray())
        }
        return profile.array()
    }
}
