package com.danielsapps.suite1337.core.documents.pdf

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitWidthDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDComboBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDListBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * Lazy initializer for PDFBox-Android font/CMap resources.
 * Never call from `Application.onCreate()` or `AppContainer` construction.
 */
object PdfBoxInitializer {
    private val lock = Any()

    @Volatile
    private var attempted = false

    fun ensureInitialized(context: Context?) {
        if (context == null) return
        if (PDFBoxResourceLoader.isReady()) return
        synchronized(lock) {
            if (PDFBoxResourceLoader.isReady()) return
            if (!attempted) {
                attempted = true
                runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
            }
        }
    }

    fun isReady(): Boolean = runCatching { PDFBoxResourceLoader.isReady() }.getOrDefault(false)
}

/**
 * Pure-Java / Android PDF manipulation engine backed by `com.tom-roush:pdfbox-android`
 * operating strictly in main memory for decrypted streams so plaintext copies are never written
 * to temporary storage:
 * - Password open/save (`RC4-128`, `AES-128`, `AES-256`)
 * - Cross-API digital text & normalized `RectF` bounding-box extraction/search
 * - Interactive AcroForm field reading/filling/flattening
 * - Recursive TOC bookmark outline reading/writing
 * - Lossless embedded image extraction (`DCTDecode` / `JPXDecode` raw copy + PNG fallback)
 * - Cryptographic X.509 CMS detached signing & verification (`adbe.pkcs7.detached`)
 * - PDF/A-2b XMP + sRGB OutputIntent archival export
 * - Lossless vector page reorder, rotate, split, and merge.
 */
object PdfBoxProEngine {

    private const val MAX_EXTRACTED_IMAGES = 250
    private const val MAX_OUTLINE_DEPTH = 12
    private const val MAX_OUTLINE_NODES = 1_500

    fun <R> withLoadedDocument(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null,
        block: (PDDocument) -> R
    ): R {
        PdfBoxInitializer.ensureInitialized(context)
        val pwdStr = password?.takeIf { it.isNotEmpty() }?.let { String(it) } ?: ""
        val doc = try {
            PDDocument.load(
                ByteArrayInputStream(pdfBytes),
                pwdStr,
                MemoryUsageSetting.setupMainMemoryOnly()
            )
        } catch (inv: InvalidPasswordException) {
            throw PdfPasswordRequiredException(
                wrongPassword = password != null && password.isNotEmpty(),
                message = inv.message ?: "PDF password required or incorrect."
            )
        }
        return doc.use(block)
    }

    fun <R> withLoadedDocument(
        context: Context? = null,
        pdfFile: File,
        password: CharArray? = null,
        block: (PDDocument) -> R
    ): R {
        PdfBoxInitializer.ensureInitialized(context)
        val pwdStr = password?.takeIf { it.isNotEmpty() }?.let { String(it) } ?: ""
        val doc = try {
            PDDocument.load(
                pdfFile,
                pwdStr,
                MemoryUsageSetting.setupMainMemoryOnly()
            )
        } catch (inv: InvalidPasswordException) {
            throw PdfPasswordRequiredException(
                wrongPassword = password != null && password.isNotEmpty(),
                message = inv.message ?: "PDF password required or incorrect."
            )
        }
        return doc.use(block)
    }

    /**
     * Encrypts and saves a PDF directly to [outputStream] using RC4-128, AES-128, or AES-256
     * without writing any unencrypted intermediate file to disk.
     */
    fun encryptPdf(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        newUserPassword: CharArray,
        newOwnerPassword: CharArray = newUserPassword,
        cipher: PdfEncryptionCipher = PdfEncryptionCipher.AES_256,
        permissions: AccessPermission = AccessPermission(),
        outputStream: OutputStream
    ) {
        try {
            withLoadedDocument(context, sourceBytes, sourcePassword) { doc ->
                val userStr = String(newUserPassword)
                val ownerStr = if (newOwnerPassword.isNotEmpty()) String(newOwnerPassword) else userStr
                val policy = StandardProtectionPolicy(ownerStr, userStr, permissions).apply {
                    encryptionKeyLength = cipher.keyLengthBits
                    isPreferAES = cipher.useAes
                }
                doc.protect(policy)
                doc.save(outputStream)
                outputStream.flush()
            }
        } finally {
            newUserPassword.fill('\u0000')
            if (newOwnerPassword !== newUserPassword) newOwnerPassword.fill('\u0000')
        }
    }

    fun extractPageTextAndBoxes(
        context: Context? = null,
        pdfBytes: ByteArray,
        pageIndex: Int,
        password: CharArray? = null
    ): List<PdfPageTextSpan> = withLoadedDocument(context, pdfBytes, password) { doc ->
        if (pageIndex !in 0 until doc.numberOfPages) return@withLoadedDocument emptyList()
        val page = doc.getPage(pageIndex)
        val pw = page.cropBox.width.coerceAtLeast(1f)
        val ph = page.cropBox.height.coerceAtLeast(1f)
        val spans = mutableListOf<PdfPageTextSpan>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                val clean = text.orEmpty()
                if (clean.isNotBlank() && !textPositions.isNullOrEmpty()) {
                    var minL = Float.MAX_VALUE
                    var minT = Float.MAX_VALUE
                    var maxR = 0f
                    var maxB = 0f
                    for (tp in textPositions) {
                        val l = tp.xDirAdj
                        val b = tp.yDirAdj
                        val h = tp.heightDir.coerceAtLeast(tp.fontSizeInPt * 0.6f).coerceAtLeast(1f)
                        val t = (b - h).coerceAtLeast(0f)
                        val r = l + tp.widthDirAdj.coerceAtLeast(1f)
                        if (l < minL) minL = l
                        if (t < minT) minT = t
                        if (r > maxR) maxR = r
                        if (b > maxB) maxB = b
                    }
                    val norm = PdfNormRect(
                        left = (minL / pw).coerceIn(0f, 1f),
                        top = (minT / ph).coerceIn(0f, 1f),
                        right = (maxR / pw).coerceIn(0f, 1f),
                        bottom = (maxB / ph).coerceIn(0f, 1f)
                    )
                    spans += PdfPageTextSpan(text = clean, boundsNorm = listOf(norm))
                }
                super.writeString(text, textPositions)
            }
        }
        stripper.startPage = pageIndex + 1
        stripper.endPage = pageIndex + 1
        stripper.sortByPosition = true
        stripper.getText(doc)
        spans
    }

    fun searchTextWithBounds(
        context: Context? = null,
        pdfBytes: ByteArray,
        query: String,
        password: CharArray? = null
    ): List<PdfSearchMatch> {
        val needle = query.trim()
        if (needle.isEmpty()) return emptyList()
        return withLoadedDocument(context, pdfBytes, password) { doc ->
            val matches = mutableListOf<PdfSearchMatch>()
            for (pageIdx in 0 until doc.numberOfPages) {
                val page = doc.getPage(pageIdx)
                val pw = page.cropBox.width.coerceAtLeast(1f)
                val ph = page.cropBox.height.coerceAtLeast(1f)
                val stripper = object : PDFTextStripper() {
                    override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                        val line = text.orEmpty()
                        if (line.isNotEmpty() && !textPositions.isNullOrEmpty()) {
                            var searchFrom = 0
                            while (true) {
                                val hit = line.indexOf(needle, startIndex = searchFrom, ignoreCase = true)
                                if (hit < 0) break
                                val endIdx = (hit + needle.length).coerceAtMost(textPositions.size)
                                val startIdx = hit.coerceIn(0, (textPositions.size - 1).coerceAtLeast(0))
                                if (endIdx > startIdx) {
                                    var minL = Float.MAX_VALUE
                                    var minT = Float.MAX_VALUE
                                    var maxR = 0f
                                    var maxB = 0f
                                    for (i in startIdx until endIdx) {
                                        val tp = textPositions[i]
                                        val l = tp.xDirAdj
                                        val b = tp.yDirAdj
                                        val h = tp.heightDir.coerceAtLeast(tp.fontSizeInPt * 0.6f).coerceAtLeast(1f)
                                        val t = (b - h).coerceAtLeast(0f)
                                        val r = l + tp.widthDirAdj.coerceAtLeast(1f)
                                        if (l < minL) minL = l
                                        if (t < minT) minT = t
                                        if (r > maxR) maxR = r
                                        if (b > maxB) maxB = b
                                    }
                                    matches += PdfSearchMatch(
                                        pageIndex = pageIdx,
                                        boundsNorm = listOf(
                                            PdfNormRect(
                                                left = (minL / pw).coerceIn(0f, 1f),
                                                top = (minT / ph).coerceIn(0f, 1f),
                                                right = (maxR / pw).coerceIn(0f, 1f),
                                                bottom = (maxB / ph).coerceIn(0f, 1f)
                                            )
                                        )
                                    )
                                }
                                searchFrom = hit + needle.length.coerceAtLeast(1)
                            }
                        }
                        super.writeString(text, textPositions)
                    }
                }
                stripper.startPage = pageIdx + 1
                stripper.endPage = pageIdx + 1
                stripper.sortByPosition = true
                stripper.getText(doc)
            }
            matches
        }
    }

    // ---- AcroForm Reading & Filling ----

    fun readAcroFormFields(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null
    ): List<PdfAcroFormField> = withLoadedDocument(context, pdfBytes, password) { doc ->
        val acroForm = doc.documentCatalog.acroForm ?: return@withLoadedDocument emptyList()
        val pageIndexMap = HashMap<PDPage, Int>(doc.numberOfPages)
        for (i in 0 until doc.numberOfPages) pageIndexMap[doc.getPage(i)] = i

        val fields = mutableListOf<PdfAcroFormField>()
        for (field in acroForm.fieldTree) {
            val (kind, options, checked) = classifyField(field)
            val widget = field.widgets.firstOrNull()
            val page = widget?.page
            val pageIdx = page?.let { pageIndexMap[it] } ?: 0
            val rect = if (widget?.rectangle != null && page != null) {
                val r = widget.rectangle
                val mb = page.cropBox
                val pw = mb.width.coerceAtLeast(1f)
                val ph = mb.height.coerceAtLeast(1f)
                PdfNormRect(
                    left = ((r.lowerLeftX - mb.lowerLeftX) / pw).coerceIn(0f, 1f),
                    top = (1f - (r.upperRightY - mb.lowerLeftY) / ph).coerceIn(0f, 1f),
                    right = ((r.upperRightX - mb.lowerLeftX) / pw).coerceIn(0f, 1f),
                    bottom = (1f - (r.lowerLeftY - mb.lowerLeftY) / ph).coerceIn(0f, 1f)
                )
            } else {
                null
            }
            fields += PdfAcroFormField(
                name = field.fullyQualifiedName.orEmpty(),
                label = field.alternateFieldName?.takeIf { it.isNotBlank() }
                    ?: field.partialName?.takeIf { it.isNotBlank() }
                    ?: field.fullyQualifiedName.orEmpty(),
                kind = kind,
                textValue = field.valueAsString.orEmpty(),
                checked = checked,
                options = options,
                isReadOnly = field.isReadOnly,
                isRequired = field.isRequired,
                pageIndex = pageIdx,
                boundsNorm = rect
            )
        }
        fields
    }

    fun fillAcroFormFields(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        textUpdates: Map<String, String>,
        checkboxUpdates: Map<String, Boolean>,
        flatten: Boolean = false,
        outputStream: OutputStream
    ) {
        withLoadedDocument(context, sourceBytes, password) { doc ->
            val acroForm = doc.documentCatalog.acroForm
                ?: throw IOException("This PDF does not contain interactive form fields.")
            ensureAcroFormDefaultResources(acroForm)
            for ((name, value) in textUpdates) {
                val field = acroForm.getField(name) ?: continue
                if (field.isReadOnly) continue
                when (field) {
                    is PDTextField, is PDChoice, is PDRadioButton -> field.setValue(value)
                    else -> runCatching { field.setValue(value) }
                }
            }
            for ((name, checked) in checkboxUpdates) {
                val field = acroForm.getField(name) as? PDCheckBox ?: continue
                if (field.isReadOnly) continue
                if (checked) field.check() else field.unCheck()
            }
            runCatching { acroForm.refreshAppearances() }
            if (flatten) {
                runCatching { acroForm.flatten() }
            }
            if (doc.isEncrypted && password != null && password.isNotEmpty()) {
                val pwdStr = String(password)
                val policy = StandardProtectionPolicy(pwdStr, pwdStr, doc.currentAccessPermission ?: AccessPermission()).apply {
                    encryptionKeyLength = 256
                    isPreferAES = true
                }
                doc.protect(policy)
            }
            doc.save(outputStream)
            outputStream.flush()
        }
    }

    private fun ensureAcroFormDefaultResources(acroForm: com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm) {
        val dr = acroForm.defaultResources ?: PDResources().also { acroForm.defaultResources = it }
        val helv = COSName.getPDFName("Helv")
        if (runCatching { dr.getFont(helv) }.getOrNull() == null) {
            dr.put(helv, com.tom_roush.pdfbox.pdmodel.font.PDType1Font.HELVETICA)
        }
        val zadb = COSName.getPDFName("ZaDb")
        if (runCatching { dr.getFont(zadb) }.getOrNull() == null) {
            dr.put(zadb, com.tom_roush.pdfbox.pdmodel.font.PDType1Font.ZAPF_DINGBATS)
        }
        if (acroForm.defaultAppearance.isNullOrBlank()) {
            acroForm.defaultAppearance = "/Helv 11 Tf 0 g"
        }
    }

    private fun classifyField(field: PDField): Triple<PdfFormFieldKind, List<String>, Boolean> = when (field) {
        is PDCheckBox -> Triple(PdfFormFieldKind.CHECKBOX, emptyList(), field.isChecked)
        is PDRadioButton -> Triple(PdfFormFieldKind.RADIO, field.onValues.toList(), false)
        is PDComboBox -> Triple(PdfFormFieldKind.DROPDOWN, field.options.orEmpty(), false)
        is PDListBox -> Triple(PdfFormFieldKind.LISTBOX, field.options.orEmpty(), false)
        is PDSignatureField -> Triple(PdfFormFieldKind.SIGNATURE, emptyList(), field.signature != null)
        else -> Triple(PdfFormFieldKind.TEXT, emptyList(), false)
    }

    // ---- TOC Bookmark Outline Reading & Writing ----

    fun readOutline(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null
    ): List<PdfOutlineNode> = withLoadedDocument(context, pdfBytes, password) { doc ->
        val root = doc.documentCatalog.documentOutline ?: return@withLoadedDocument emptyList()
        val counter = intArrayOf(0)
        readOutlineNode(doc, root, depth = 0, counter = counter)
    }

    private fun readOutlineNode(
        doc: PDDocument,
        parent: PDOutlineNode,
        depth: Int,
        counter: IntArray
    ): List<PdfOutlineNode> {
        if (depth > MAX_OUTLINE_DEPTH) return emptyList()
        val result = mutableListOf<PdfOutlineNode>()
        var child = parent.firstChild
        while (child != null && counter[0] < MAX_OUTLINE_NODES) {
            counter[0]++
            val targetPage = runCatching { child.findDestinationPage(doc) }.getOrNull()
            val pageIdx = targetPage?.let { doc.pages.indexOf(it).coerceAtLeast(0) } ?: 0
            val grandChildren = readOutlineNode(doc, child, depth + 1, counter)
            result += PdfOutlineNode(
                title = child.title.orEmpty().ifBlank { "Section" },
                pageIndex = pageIdx,
                depth = depth,
                children = grandChildren
            )
            child = child.nextSibling
        }
        return result
    }

    fun writeOutline(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        nodes: List<PdfOutlineNode>,
        outputStream: OutputStream
    ) {
        withLoadedDocument(context, sourceBytes, password) { doc ->
            val outline = PDDocumentOutline()
            appendOutlineItems(doc, outline, nodes)
            outline.openNode()
            doc.documentCatalog.documentOutline = outline
            doc.save(outputStream)
            outputStream.flush()
        }
    }

    private fun appendOutlineItems(doc: PDDocument, parent: PDOutlineNode, nodes: List<PdfOutlineNode>) {
        if (doc.numberOfPages <= 0) return
        for (node in nodes) {
            val item = PDOutlineItem()
            item.title = node.title.ifBlank { "Section" }
            val page = doc.getPage(node.pageIndex.coerceIn(0, doc.numberOfPages - 1))
            val dest = PDPageFitWidthDestination().apply { this.page = page }
            item.destination = dest
            if (node.children.isNotEmpty()) {
                appendOutlineItems(doc, item, node.children)
                item.openNode()
            }
            parent.addLast(item)
        }
    }

    // ---- Lossless Embedded Image Extraction ----

    fun extractEmbeddedImages(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null,
        pageFilter: Set<Int>? = null
    ): List<PdfExtractedImageInfo> = withLoadedDocument(context, pdfBytes, password) { doc ->
        val extracted = mutableListOf<PdfExtractedImageInfo>()
        for (pageIdx in 0 until doc.numberOfPages) {
            if (pageFilter != null && pageIdx !in pageFilter) continue
            if (extracted.size >= MAX_EXTRACTED_IMAGES) break
            val resources = doc.getPage(pageIdx).resources ?: continue
            collectImagesFromResources(resources, pageIdx, extracted)
        }
        extracted
    }

    private fun collectImagesFromResources(
        resources: PDResources,
        pageIndex: Int,
        out: MutableList<PdfExtractedImageInfo>
    ) {
        for (name in resources.xObjectNames) {
            if (out.size >= MAX_EXTRACTED_IMAGES) return
            val xObj = runCatching { resources.getXObject(name) }.getOrNull() ?: continue
            when (xObj) {
                is PDFormXObject -> xObj.resources?.let { collectImagesFromResources(it, pageIndex, out) }
                is PDImageXObject -> {
                    val suffix = xObj.suffix?.lowercase(Locale.US).orEmpty()
                    val isDirectJpegOrJp2 = suffix == "jpg" || suffix == "jpeg" || suffix == "jp2"
                    val imgBytes: ByteArray
                    val outFmt: String
                    val losslessRaw: Boolean
                    if (isDirectJpegOrJp2) {
                        val filterNames = listOf(COSName.DCT_DECODE.name, COSName.JPX_DECODE.name)
                        imgBytes = xObj.createInputStream(filterNames).use { it.readBytes() }
                        outFmt = if (suffix == "jp2") "jp2" else "jpg"
                        losslessRaw = true
                    } else {
                        val bmp = runCatching { xObj.image }.getOrNull()
                        if (bmp != null) {
                            val baos = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
                            if (!bmp.isRecycled) bmp.recycle()
                            imgBytes = baos.toByteArray()
                            outFmt = "png"
                            losslessRaw = true
                        } else {
                            // Pure-JVM fallback encoding decoded RGB/Gray samples as lossless PNG
                            imgBytes = encodeRawImageStreamAsPng(xObj)
                            outFmt = "png"
                            losslessRaw = imgBytes.isNotEmpty()
                        }
                    }
                    if (imgBytes.isNotEmpty()) {
                        out += PdfExtractedImageInfo(
                            pageIndex = pageIndex,
                            imageIndex = out.size,
                            width = xObj.width,
                            height = xObj.height,
                            format = outFmt,
                            losslessRawStream = losslessRaw,
                            bytes = imgBytes
                        )
                    }
                }
            }
        }
    }

    private fun encodeRawImageStreamAsPng(img: PDImageXObject): ByteArray {
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0 || w > 8192 || h > 8192) return ByteArray(0)
        val raw = runCatching { img.createInputStream().use { it.readBytes() } }.getOrNull() ?: return ByteArray(0)
        val expectedRgb = w * h * 3
        val expectedGray = w * h
        val colorType = when {
            raw.size >= expectedRgb -> 2 // Truecolor RGB
            raw.size >= expectedGray -> 0 // Grayscale
            else -> return ByteArray(0)
        }
        val bpp = if (colorType == 2) 3 else 1
        val rowLen = w * bpp
        val scanlines = ByteArrayOutputStream(h * (rowLen + 1))
        for (y in 0 until h) {
            scanlines.write(0) // filter type None
            scanlines.write(raw, y * rowLen, rowLen)
        }
        val idat = ByteArrayOutputStream()
        DeflaterOutputStream(idat).use { it.write(scanlines.toByteArray()) }

        val png = ByteArrayOutputStream()
        png.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteBuffer.allocate(13)
            .putInt(w).putInt(h).put(8.toByte()).put(colorType.toByte())
            .put(0.toByte()).put(0.toByte()).put(0.toByte()).array()
        writePngChunk(png, "IHDR", ihdr)
        writePngChunk(png, "IDAT", idat.toByteArray())
        writePngChunk(png, "IEND", ByteArray(0))
        return png.toByteArray()
    }

    private fun writePngChunk(out: OutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(StandardCharsets.US_ASCII)
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }.value.toInt()
        out.write(ByteBuffer.allocate(4).putInt(crc).array())
    }

    // ---- Cryptographic X.509 CMS Signing, Verification & PDF/A-2b ----

    fun signPdfWithPkcs12Bytes(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        pkcs12Bytes: ByteArray,
        pkcs12Password: CharArray,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) = PdfBoxSigningAndPdfAHelper.signPdfWithPkcs12Bytes(
        context = context,
        sourceBytes = sourceBytes,
        sourcePassword = sourcePassword,
        pkcs12Bytes = pkcs12Bytes,
        pkcs12Password = pkcs12Password,
        reason = reason,
        location = location,
        outputStream = outputStream
    )

    fun signPdfWithPkcs12(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        pkcs12File: File,
        pkcs12Password: CharArray,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) = PdfBoxSigningAndPdfAHelper.signPdfWithPkcs12(
        context = context,
        sourceBytes = sourceBytes,
        sourcePassword = sourcePassword,
        pkcs12File = pkcs12File,
        pkcs12Password = pkcs12Password,
        reason = reason,
        location = location,
        outputStream = outputStream
    )

    fun signPdfWithKey(
        context: Context? = null,
        sourceBytes: ByteArray,
        sourcePassword: CharArray? = null,
        privateKey: PrivateKey,
        certChain: List<X509Certificate>,
        reason: String = "Digitally signed in 1337 Suite",
        location: String = "",
        outputStream: OutputStream
    ) = PdfBoxSigningAndPdfAHelper.signPdfWithKey(
        context = context,
        sourceBytes = sourceBytes,
        sourcePassword = sourcePassword,
        privateKey = privateKey,
        certChain = certChain,
        reason = reason,
        location = location,
        outputStream = outputStream
    )

    fun verifySignatures(
        context: Context? = null,
        pdfBytes: ByteArray,
        password: CharArray? = null
    ): List<PdfSignatureVerification> =
        PdfBoxSigningAndPdfAHelper.verifySignatures(context, pdfBytes, password)

    fun exportPdfA2b(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        title: String = "Document",
        author: String = "1337 Suite",
        outputStream: OutputStream
    ) = PdfBoxSigningAndPdfAHelper.exportPdfA2b(context, sourceBytes, password, title, author, outputStream)

    // ---- Lossless Vector Page Edit & Merge ----

    fun rebuildVectorPages(
        context: Context? = null,
        sourceBytes: ByteArray,
        password: CharArray? = null,
        orderedEdits: List<PdfPageEditSpec>,
        outputStream: OutputStream
    ) {
        if (orderedEdits.isEmpty()) throw IOException("Keep at least one page.")
        withLoadedDocument(context, sourceBytes, password) { srcDoc ->
            PDDocument(MemoryUsageSetting.setupMainMemoryOnly()).use { outDoc ->
                for (edit in orderedEdits) {
                    if (edit.sourcePageIndex !in 0 until srcDoc.numberOfPages) continue
                    val imported = outDoc.importPage(srcDoc.getPage(edit.sourcePageIndex))
                    val extra = ((edit.extraRotationDegrees % 360) + 360) % 360
                    if (extra != 0) {
                        imported.rotation = (imported.rotation + extra) % 360
                    }
                }
                outDoc.save(outputStream)
                outputStream.flush()
            }
        }
    }

    fun mergeVectorPdfs(
        context: Context? = null,
        sources: List<Pair<ByteArray, CharArray?>>,
        outputStream: OutputStream
    ) {
        if (sources.size < 2) throw IOException("Select at least two PDFs to merge.")
        val opened = mutableListOf<PDDocument>()
        try {
            PDDocument(MemoryUsageSetting.setupMainMemoryOnly()).use { outDoc ->
                for ((bytes, pwd) in sources) {
                    val doc = try {
                        PdfBoxInitializer.ensureInitialized(context)
                        PDDocument.load(
                            ByteArrayInputStream(bytes),
                            pwd?.takeIf { it.isNotEmpty() }?.let { String(it) } ?: "",
                            MemoryUsageSetting.setupMainMemoryOnly()
                        )
                    } catch (inv: InvalidPasswordException) {
                        throw PdfPasswordRequiredException(wrongPassword = pwd?.isNotEmpty() == true)
                    }
                    opened += doc
                    for (i in 0 until doc.numberOfPages) {
                        outDoc.importPage(doc.getPage(i))
                    }
                }
                outDoc.save(outputStream)
                outputStream.flush()
            }
        } finally {
            opened.forEach { runCatching { it.close() } }
        }
    }

    internal fun buildMinimalSrgbIccProfile(): ByteArray =
        PdfBoxSigningAndPdfAHelper.buildMinimalSrgbIccProfile()
}
