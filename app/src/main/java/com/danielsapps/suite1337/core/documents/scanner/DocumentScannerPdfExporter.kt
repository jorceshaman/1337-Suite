package com.danielsapps.suite1337.core.documents.scanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTextRegion
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxInitializer
import com.danielsapps.suite1337.core.pdf.scanner.ScanTimestampNoteStampConfig
import com.danielsapps.suite1337.core.pdf.scanner.ScanTimestampStampRenderer
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.DocumentCleanupOptions
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.DocumentIlluminationAndMoireProcessor
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.FingerStainAndHandwritingEraser
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.ScannerEraseStroke
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

data class ScannedPageInput(
    val sourceBitmap: Bitmap,
    val quad: DocumentQuad,
    val filter: DocumentScanFilter,
    val rotationDegrees: Int = 0,
    val cleanupOptions: DocumentCleanupOptions = DocumentCleanupOptions(),
    val eraseStrokes: List<ScannerEraseStroke> = emptyList(),
    val autoRemoveFingers: Boolean = false,
    val eraseHandwriting: Boolean = false,
    val preferLamaInpaint: Boolean = false,
    val stampConfig: ScanTimestampNoteStampConfig = ScanTimestampNoteStampConfig(),
    val skipPerspectiveWarp: Boolean = false
)

data class ExportedScannedPdfResult(
    val exportedUri: Uri,
    val stagedFile: File,
    val displayName: String,
    val pageCount: Int,
    val ocrModelMissing: Boolean,
    val ocrRegionCount: Int
)

/**
 * Applies projective homography deskew, edge-finger / stain / handwriting erasure, shadow/glare,
 * bleed-through, screen-moiré cleanup, Sauvola B&W / Magic Color / Warm Paper / Whiteboard filters,
 * timestamp/note stamping, and **PDFBox-Android** invisible coordinate-aligned searchable vector
 * OCR text layers (`RenderingMode.NEITHER` / `3 Tr`) across unlimited pages, exporting
 * non-destructively via [ExportDestinationManager].
 */
object DocumentScannerPdfExporter {

    private const val MAX_OUTPUT_EDGE_PX = 2000

    fun renderDeskewedPageBitmap(
        source: Bitmap,
        quad: DocumentQuad,
        filter: DocumentScanFilter,
        rotationDegrees: Int,
        maxEdgePx: Int = MAX_OUTPUT_EDGE_PX,
        cleanupOptions: DocumentCleanupOptions = DocumentCleanupOptions(),
        eraseStrokes: List<ScannerEraseStroke> = emptyList(),
        autoRemoveFingers: Boolean = false,
        eraseHandwriting: Boolean = false,
        stampConfig: ScanTimestampNoteStampConfig = ScanTimestampNoteStampConfig(),
        skipPerspectiveWarp: Boolean = false
    ): Bitmap {
        val srcW = source.width
        val srcH = source.height
        val dstW: Int
        val dstH: Int
        val warped: IntArray

        if (skipPerspectiveWarp) {
            val scale = (maxEdgePx.toFloat() / maxOf(srcW, srcH).coerceAtLeast(1)).coerceAtMost(1f)
            dstW = (srcW * scale).toInt().coerceAtLeast(16)
            dstH = (srcH * scale).toInt().coerceAtLeast(16)
            val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(source, dstW, dstH, true) else source
            warped = IntArray(dstW * dstH)
            try {
                scaled.getPixels(warped, 0, dstW, 0, 0, dstW, dstH)
            } finally {
                if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            }
        } else {
            val dims = DocumentHomographyMath.estimateOutputDimensions(quad, srcW, srcH, maxEdgePx)
            dstW = dims.first
            dstH = dims.second
            val srcPixels = IntArray(srcW * srcH)
            source.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
            val pxQuad = quad.toPixelQuad(srcW, srcH)
            val h = DocumentHomographyMath.computeHomographyDstToSrc(pxQuad, dstW, dstH)
            warped = DocumentHomographyMath.warpPerspectiveArgb(srcPixels, srcW, srcH, dstW, dstH, h)
        }

        var working = warped
        if (autoRemoveFingers) {
            working = FingerStainAndHandwritingEraser.autoRemoveEdgeFingers(working, dstW, dstH).first
        }
        if (eraseStrokes.isNotEmpty()) {
            val mask = FingerStainAndHandwritingEraser.rasterizeStrokesToMask(eraseStrokes, dstW, dstH)
            working = FingerStainAndHandwritingEraser.fillMaskWithPaperGrain(working, dstW, dstH, mask)
        }
        if (eraseHandwriting) {
            working = FingerStainAndHandwritingEraser.eraseHandwritingCleanWorksheet(working, dstW, dstH).first
        }
        if (cleanupOptions.hasAnyActive) {
            working = DocumentIlluminationAndMoireProcessor.process(working, dstW, dstH, cleanupOptions)
        }
        val filtered = DocumentImageFilters.applyFilter(working, dstW, dstH, filter)

        var outBitmap = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(filtered, 0, dstW, 0, 0, dstW, dstH)

        val normRot = ((rotationDegrees % 360) + 360) % 360
        if (normRot != 0) {
            val matrix = Matrix().apply { postRotate(normRot.toFloat()) }
            val rotated = Bitmap.createBitmap(outBitmap, 0, 0, outBitmap.width, outBitmap.height, matrix, true)
            if (rotated !== outBitmap) outBitmap.recycle()
            outBitmap = rotated
        }

        if (stampConfig.enabled) {
            val stamped = ScanTimestampStampRenderer.applyStampIfEnabled(outBitmap, stampConfig)
            if (stamped !== outBitmap) {
                outBitmap.recycle()
                outBitmap = stamped
            }
        }
        return outBitmap
    }

    suspend fun renderProcessedPageBitmapAsync(
        page: ScannedPageInput,
        localAiImageEngine: LocalAiImageEngine?,
        maxEdgePx: Int = MAX_OUTPUT_EDGE_PX
    ): Bitmap {
        if (!page.preferLamaInpaint || localAiImageEngine == null || (page.eraseStrokes.isEmpty() && !page.autoRemoveFingers)) {
            return renderDeskewedPageBitmap(
                source = page.sourceBitmap,
                quad = page.quad,
                filter = page.filter,
                rotationDegrees = page.rotationDegrees,
                maxEdgePx = maxEdgePx,
                cleanupOptions = page.cleanupOptions,
                eraseStrokes = page.eraseStrokes,
                autoRemoveFingers = page.autoRemoveFingers,
                eraseHandwriting = page.eraseHandwriting,
                stampConfig = page.stampConfig,
                skipPerspectiveWarp = page.skipPerspectiveWarp
            )
        }

        // First warp only, run optional LaMa ONNX inpaint for strokes/edge fingers, then cleanup & filter.
        val baseWarped = renderDeskewedPageBitmap(
            source = page.sourceBitmap,
            quad = page.quad,
            filter = DocumentScanFilter.ORIGINAL,
            rotationDegrees = 0,
            maxEdgePx = maxEdgePx,
            skipPerspectiveWarp = page.skipPerspectiveWarp
        )
        var inpainted = baseWarped
        try {
            val w = baseWarped.width
            val h = baseWarped.height
            val mask = BooleanArray(w * h)
            if (page.eraseStrokes.isNotEmpty()) {
                val strokeMask = FingerStainAndHandwritingEraser.rasterizeStrokesToMask(page.eraseStrokes, w, h)
                for (i in mask.indices) if (strokeMask[i]) mask[i] = true
            }
            if (page.autoRemoveFingers) {
                val px = IntArray(w * h)
                baseWarped.getPixels(px, 0, w, 0, 0, w, h)
                val fingerMask = FingerStainAndHandwritingEraser.autoRemoveEdgeFingers(px, w, h).second
                for (i in mask.indices) if (fingerMask[i]) mask[i] = true
            }
            inpainted = FingerStainAndHandwritingEraser.eraseMaskWithOptionalLama(
                source = baseWarped,
                mask = mask,
                preferLamaOnnx = true,
                localAiImageEngine = localAiImageEngine
            )
            return renderDeskewedPageBitmap(
                source = inpainted,
                quad = DocumentQuad.fullPage(),
                filter = page.filter,
                rotationDegrees = page.rotationDegrees,
                maxEdgePx = maxEdgePx,
                cleanupOptions = page.cleanupOptions,
                eraseHandwriting = page.eraseHandwriting,
                stampConfig = page.stampConfig,
                skipPerspectiveWarp = true
            )
        } finally {
            if (inpainted !== baseWarped && !inpainted.isRecycled) inpainted.recycle()
            if (!baseWarped.isRecycled) baseWarped.recycle()
        }
    }

    suspend fun exportToPdf(
        pages: List<ScannedPageInput>,
        title: String,
        embedOcrTextLayer: Boolean,
        localAiImageEngine: LocalAiImageEngine?,
        exportDestinationManager: ExportDestinationManager,
        stagingDir: File,
        ocrScript: OcrScript = OcrScript.ENGLISH,
        context: Context? = null,
        onPageProgress: (pageOneBased: Int, totalPages: Int, runningOcr: Boolean) -> Unit = { _, _, _ -> }
    ): ExportedScannedPdfResult = withContext(Dispatchers.Default) {
        if (pages.isEmpty()) throw IOException("No scanned pages to export.")
        PdfBoxInitializer.ensureInitialized(context)
        stagingDir.mkdirs()
        val safeTitle = title.trim().ifBlank { "Scanned Document" }
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .take(80)
        val stagedFile = File(stagingDir, "${safeTitle}_${System.currentTimeMillis()}.pdf")

        var ocrModelMissing = false
        var ocrRegionCount = 0

        try {
            PDDocument(MemoryUsageSetting.setupMainMemoryOnly()).use { doc ->
                val font = PDType1Font.HELVETICA
                pages.forEachIndexed { index, page ->
                    onPageProgress(index + 1, pages.size, false)
                    val deskewed = renderProcessedPageBitmapAsync(page, localAiImageEngine)
                    try {
                        val ocrRegions: List<OcrTextRegion> =
                            if (embedOcrTextLayer && localAiImageEngine != null && !ocrModelMissing) {
                                onPageProgress(index + 1, pages.size, true)
                                val res = localAiImageEngine.recognizeTextFromBitmap(
                                    bitmap = deskewed,
                                    recycleInput = false,
                                    perJobOverrideModelId = ocrScript.modelId
                                )
                                res.fold(
                                    onSuccess = {
                                        ocrRegionCount += it.regions.size
                                        it.regions
                                    },
                                    onFailure = {
                                        ocrModelMissing = true
                                        emptyList()
                                    }
                                )
                            } else {
                                emptyList()
                            }

                        // Normalize page dimensions to ~72 DPI points matching image aspect
                        val targetLongPt = 842f
                        val maxPx = maxOf(deskewed.width, deskewed.height).coerceAtLeast(1)
                        val ptScale = targetLongPt / maxPx.toFloat()
                        val pageW = (deskewed.width * ptScale).coerceAtLeast(72f)
                        val pageH = (deskewed.height * ptScale).coerceAtLeast(72f)

                        val pdPage = PDPage(PDRectangle(pageW, pageH))
                        doc.addPage(pdPage)
                        val imgObj = JPEGFactory.createFromImage(doc, deskewed, 0.90f)

                        PDPageContentStream(doc, pdPage).use { cs ->
                            cs.drawImage(imgObj, 0f, 0f, pageW, pageH)
                            if (ocrRegions.isNotEmpty()) {
                                cs.saveGraphicsState()
                                cs.setRenderingMode(RenderingMode.NEITHER)
                                cs.setFont(font, 10f)
                                for (region in ocrRegions) {
                                    val safeText = sanitizeWinAnsiForSearchLayer(region.text)
                                    if (safeText.isEmpty()) continue
                                    val leftPt = region.leftNorm.coerceIn(0f, 0.99f) * pageW
                                    val rightPt = region.rightNorm.coerceIn(region.leftNorm + 0.01f, 1f) * pageW
                                    val topPdfY = (1f - region.topNorm.coerceIn(0f, 1f)) * pageH
                                    val bottomPdfY = (1f - region.bottomNorm.coerceIn(0f, 1f)) * pageH
                                    val boxW = (rightPt - leftPt).coerceAtLeast(8f)
                                    val boxH = (topPdfY - bottomPdfY).coerceAtLeast(6f)
                                    val fontSizePt = (boxH * 0.85f).coerceIn(4f, 48f)
                                    val naturalW = runCatching {
                                        (font.getStringWidth(safeText) / 1000f) * fontSizePt
                                    }.getOrDefault(boxW).coerceAtLeast(1f)
                                    val hScale = ((boxW / naturalW) * 100f).coerceIn(25f, 350f)

                                    cs.beginText()
                                    cs.setFont(font, fontSizePt)
                                    cs.setHorizontalScaling(hScale)
                                    cs.newLineAtOffset(leftPt, bottomPdfY + boxH * 0.14f)
                                    cs.showText(safeText)
                                    cs.endText()
                                }
                                cs.restoreGraphicsState()
                            }
                        }
                    } finally {
                        if (!deskewed.isRecycled) deskewed.recycle()
                    }
                }

                withContext(Dispatchers.IO) {
                    FileOutputStream(stagedFile).use { out ->
                        doc.save(out)
                        out.flush()
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { stagedFile.delete() }
            throw t
        }

        val displayName = if (safeTitle.endsWith(".pdf", true)) safeTitle else "$safeTitle.pdf"
        val exportedUri = exportDestinationManager.exportFile(
            sourceFile = stagedFile,
            extension = "pdf",
            mimeType = "application/pdf",
            filenameContext = ExportFilenameContext(
                originalName = safeTitle,
                tool = "scan"
            ),
            useDirectDisplayName = displayName
        )

        ExportedScannedPdfResult(
            exportedUri = exportedUri,
            stagedFile = stagedFile,
            displayName = displayName,
            pageCount = pages.size,
            ocrModelMissing = ocrModelMissing,
            ocrRegionCount = ocrRegionCount
        )
    }

    private fun sanitizeWinAnsiForSearchLayer(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")
            .map { ch -> if (ch.code in 0x20..0x7E || ch.code in 0xA0..0xFF) ch else ' ' }
            .joinToString("")
            .trim()
}
