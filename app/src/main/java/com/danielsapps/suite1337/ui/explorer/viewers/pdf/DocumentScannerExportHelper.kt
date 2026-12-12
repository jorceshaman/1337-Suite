package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.Context
import android.graphics.Bitmap
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuadDetector
import com.danielsapps.suite1337.core.documents.scanner.DocumentScannerPdfExporter
import com.danielsapps.suite1337.core.documents.scanner.ScannedPageInput
import com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap
import com.danielsapps.suite1337.core.pdf.toolkit.PdfAndScanToPptxConverter
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageAndBatesConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfWatermarkAndBatesEngine
import com.danielsapps.suite1337.core.pdf.toolkit.VerticalLongImageExporter
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

internal fun ScannedPageDraft.toInput(state: DocumentScannerUiState): ScannedPageInput = ScannedPageInput(
    sourceBitmap = sourceBitmap,
    quad = quad,
    filter = filter,
    rotationDegrees = rotationDegrees,
    cleanupOptions = cleanupOptions,
    eraseStrokes = eraseStrokes,
    autoRemoveFingers = autoRemoveFingers,
    eraseHandwriting = eraseHandwriting,
    preferLamaInpaint = state.preferLamaInpaint,
    stampConfig = state.stampConfig,
    skipPerspectiveWarp = skipPerspectiveWarp
)

/**
 * Extracted Office/watermark/PPTX/long-image export & quad-detection helper for
 * [DocumentScannerViewModel], keeping both files comfortably under 800 lines.
 */
internal class DocumentScannerExportHelper(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<DocumentScannerUiState>,
    private val exportDestinationManager: ExportDestinationManager,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val stagingDirProvider: () -> File
) {

    fun exportOfficeDigitized(outputBaseName: String, ocrScript: OcrScript, asXlsx: Boolean) {
        val snapshot = uiState.value
        if (snapshot.pages.isEmpty() || snapshot.isExporting) return
        val ext = if (asXlsx) "xlsx" else "docx"
        val mime = if (asXlsx) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        else "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        val jobId = "scan_${ext}:${UUID.randomUUID()}"
        val base = outputBaseName.ifBlank { snapshot.documentTitle.ifBlank { "scanned_doc" } }
        scope.launch {
            uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            publishExportJob(jobId, base, EditConversionJobState.RUNNING, 0, 0, snapshot.pages.size)
            val outTmp = File(stagingDirProvider(), "${base}_${System.currentTimeMillis()}.$ext")
            try {
                val rendered = withContext(Dispatchers.Default) {
                    snapshot.pages.map { DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(it.toInput(snapshot), localAiImageEngine, 1600) }
                }
                try {
                    withContext(Dispatchers.Default) {
                        FileOutputStream(outTmp).use { out ->
                            if (asXlsx) {
                                ScanAndPdfToOfficeDigitizer.convertScanBitmapsToXlsx(rendered, ocrScript, localAiImageEngine, out) { d, t ->
                                    publishExportJob(jobId, base, EditConversionJobState.RUNNING, (d * 100) / t.coerceAtLeast(1), d, t)
                                }
                            } else {
                                ScanAndPdfToOfficeDigitizer.convertScanBitmapsToDocx(rendered, base, ocrScript, localAiImageEngine, out) { d, t ->
                                    publishExportJob(jobId, base, EditConversionJobState.RUNNING, (d * 100) / t.coerceAtLeast(1), d, t)
                                }
                            }
                        }
                    }
                } finally {
                    rendered.forEach { if (!it.isRecycled) it.recycle() }
                }
                val uri = exportDestinationManager.exportFile(
                    sourceFile = outTmp,
                    extension = ext,
                    mimeType = mime,
                    filenameContext = ExportFilenameContext(originalName = base, tool = "scan_to_$ext"),
                    useDirectDisplayName = "$base.$ext"
                )
                publishExportJob(jobId, base, EditConversionJobState.COMPLETED, 100, snapshot.pages.size, snapshot.pages.size)
                uiState.update { it.copy(isExporting = false, progressText = null, exportedPdfUri = uri, statusMessage = UiText.StringResource(R.string.doc_scan_saved_snack, "$base.$ext")) }
            } catch (err: Throwable) {
                publishExportJob(jobId, base, EditConversionJobState.FAILED, 0, 0, snapshot.pages.size, err.message)
                uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                runCatching { outTmp.delete() }
            }
        }
    }

    fun exportWatermarkedScannedPdf(watermark: PdfTiledWatermarkConfig, numbering: PdfPageAndBatesConfig, outputBaseName: String) {
        val snapshot = uiState.value
        if (snapshot.pages.isEmpty() || snapshot.isExporting) return
        scope.launch {
            uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val base = outputBaseName.ifBlank { snapshot.documentTitle.ifBlank { "scanned_watermarked" } }
                val res = DocumentScannerPdfExporter.exportToPdf(snapshot.pages.map { it.toInput(snapshot) }, base, snapshot.embedOcrTextLayer, localAiImageEngine, exportDestinationManager, stagingDirProvider(), context = appContext)
                val outTmp = File(stagingDirProvider(), "${base}_wm_${System.currentTimeMillis()}.pdf")
                val exportedUri = try {
                    val rawBytes = withContext(Dispatchers.IO) { res.stagedFile.readBytes() }
                    withContext(Dispatchers.Default) {
                        FileOutputStream(outTmp).use { out -> PdfWatermarkAndBatesEngine.applyWatermarkAndNumbering(appContext, rawBytes, watermark = watermark, numbering = numbering, outputStream = out) }
                    }
                    exportDestinationManager.exportFile(outTmp, "pdf", "application/pdf", ExportFilenameContext(originalName = base, tool = "scan_watermark"), useDirectDisplayName = "$base.pdf")
                } finally { runCatching { outTmp.delete() } }
                uiState.update { it.copy(isExporting = false, progressText = null, exportedPdfUri = exportedUri, statusMessage = UiText.StringResource(R.string.doc_scan_saved_snack, "$base.pdf")) }
            }.onFailure { err ->
                uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportScansToPptx(outputBaseName: String, ocrScript: OcrScript) {
        val snapshot = uiState.value
        if (snapshot.pages.isEmpty() || snapshot.isExporting) return
        scope.launch {
            uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            val base = outputBaseName.ifBlank { snapshot.documentTitle.ifBlank { "scanned_slides" } }
            val outTmp = File(stagingDirProvider(), "${base}_${System.currentTimeMillis()}.pptx")
            try {
                val deskewed = withContext(Dispatchers.Default) {
                    snapshot.pages.map { DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(it.toInput(snapshot), localAiImageEngine, 1600) }
                }
                try {
                    withContext(Dispatchers.Default) {
                        FileOutputStream(outTmp).use { out -> PdfAndScanToPptxConverter.convertScanBitmapsToPptx(deskewed, base, ocrScript, localAiImageEngine, out) }
                    }
                } finally { deskewed.forEach { if (!it.isRecycled) it.recycle() } }
                val uri = exportDestinationManager.exportFile(outTmp, "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", ExportFilenameContext(originalName = base, tool = "scan_to_pptx"), useDirectDisplayName = "$base.pptx")
                uiState.update { it.copy(isExporting = false, progressText = null, exportedPdfUri = uri, statusMessage = UiText.StringResource(R.string.doc_scan_saved_snack, "$base.pptx")) }
            } catch (err: Throwable) {
                uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally { runCatching { outTmp.delete() } }
        }
    }

    fun exportScansToLongImage(widthCap: LongImageWidthCap, format: LongImageFormat, includeDivider: Boolean, outputBaseName: String) {
        val snapshot = uiState.value
        if (snapshot.pages.isEmpty() || snapshot.isExporting) return
        scope.launch {
            uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val base = outputBaseName.ifBlank { snapshot.documentTitle.ifBlank { "scanned_long" } }
                val sizes = snapshot.pages.map { it.sourceBitmap.width.coerceAtLeast(1) to it.sourceBitmap.height.coerceAtLeast(1) }
                val uri = VerticalLongImageExporter.exportToLongImage(
                    context = appContext,
                    pageSizes = sizes,
                    widthCap = widthCap,
                    format = format,
                    includeDividerHairline = includeDivider,
                    outputBaseName = base,
                    exportDestinationManager = exportDestinationManager,
                    renderPageBitmap = { idx, targetW ->
                        DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(snapshot.pages[idx].toInput(snapshot), localAiImageEngine, targetW.coerceIn(1080, 2160))
                    }
                )
                uiState.update { it.copy(isExporting = false, progressText = null, exportedPdfUri = uri, statusMessage = UiText.StringResource(R.string.doc_scan_saved_snack, "$base.${format.extension}")) }
            }.onFailure { err ->
                uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    suspend fun detectQuadForBitmap(bitmap: Bitmap): DocumentQuad = withContext(Dispatchers.Default) {
        val scale = (220f / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)).coerceAtMost(1f)
        val sw = (bitmap.width * scale).toInt().coerceAtLeast(16)
        val sh = (bitmap.height * scale).toInt().coerceAtLeast(16)
        val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(bitmap, sw, sh, true) else bitmap
        try {
            val pixels = IntArray(scaled.width * scaled.height)
            scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            DocumentQuadDetector.detectDocumentQuad(pixels, scaled.width, scaled.height)
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
    }

    private fun publishExportJob(jobId: String, label: String, state: EditConversionJobState, percent: Int, done: Int, total: Int, error: String? = null) {
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                rootLabel = label,
                state = state,
                percent = percent.coerceIn(0, 100),
                unitsDone = done,
                unitsTotal = total.coerceAtLeast(1),
                itemsDone = done,
                itemsTotal = total.coerceAtLeast(1),
                errorDetail = error
            )
        )
    }
}
