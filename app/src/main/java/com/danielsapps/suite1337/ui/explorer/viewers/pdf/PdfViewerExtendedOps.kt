package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.normRectF
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfReadAlongDocumentAdapter
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfRollingOcrScheduler
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.ScannedPdfPreOcrAndSyncManager
import com.danielsapps.suite1337.core.documents.pdf.PdfDocumentSession
import com.danielsapps.suite1337.core.documents.pdf.PdfPageRangeParser
import com.danielsapps.suite1337.core.pdf.toolkit.DocumentTranslationCoordinator
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap
import com.danielsapps.suite1337.core.pdf.toolkit.OverlayTextSpan
import com.danielsapps.suite1337.core.pdf.toolkit.PdfAndScanToPptxConverter
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageAndBatesConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfWatermarkAndBatesEngine
import com.danielsapps.suite1337.core.pdf.toolkit.VerticalLongImageExporter
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.PdfContentHasher
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Extended CamScanner-parity & PDF Read-Along operations for [PdfViewerViewModel], keeping the
 * main ViewModel and screen comfortably below 750 lines.
 */
internal class PdfViewerExtendedOps(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val session: PdfDocumentSession,
    private val uiState: MutableStateFlow<PdfViewerUiState>,
    private val proToolkitOps: PdfViewerProToolkitOps,
    private val exportDestinationManager: ExportDestinationManager,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val ocrCacheStore: PdfOcrPageCacheStore?,
    private val preOcrAndSyncManager: ScannedPdfPreOcrAndSyncManager?,
    private val translationCoordinator: DocumentTranslationCoordinator?,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val activeMountIdProvider: () -> String?,
    private val activePathProvider: () -> String?,
    private val activeUriProvider: () -> Uri?,
    private val sessionPasswordProvider: () -> CharArray?
) {
    private val _readAlongAdapter = MutableStateFlow<PdfReadAlongDocumentAdapter?>(null)
    val readAlongAdapter: StateFlow<PdfReadAlongDocumentAdapter?> = _readAlongAdapter.asStateFlow()

    private val _companionDescriptor = MutableStateFlow<CompanionDescriptor?>(null)
    val companionDescriptor: StateFlow<CompanionDescriptor?> = _companionDescriptor.asStateFlow()

    private val _isIndexingReadAlongWindow = MutableStateFlow(false)
    val isIndexingReadAlongWindow: StateFlow<Boolean> = _isIndexingReadAlongWindow.asStateFlow()

    private val _overlayPreviewBitmap = MutableStateFlow<Bitmap?>(null)
    val overlayPreviewBitmap: StateFlow<Bitmap?> = _overlayPreviewBitmap.asStateFlow()

    private val _overlaySpans = MutableStateFlow<List<OverlayTextSpan>>(emptyList())
    val overlaySpans: StateFlow<List<OverlayTextSpan>> = _overlaySpans.asStateFlow()

    private val _isTranslatingOverlay = MutableStateFlow(false)
    val isTranslatingOverlay: StateFlow<Boolean> = _isTranslatingOverlay.asStateFlow()

    private var rollingOcrScheduler: PdfRollingOcrScheduler? = null
    private var windowIndexJob: Job? = null
    private var onReadAlongUpdated: (() -> Unit)? = null

    fun setReadAlongUpdateCallback(cb: (() -> Unit)?) {
        onReadAlongUpdated = cb
    }

    fun onDocumentOpened(docKey: String, displayName: String, pageCount: Int, initialPage: Int) {
        if (pageCount <= 0) return
        val local = session.documentFile
        val docHash = if (local != null && local.isFile) {
            PdfContentHasher.hashFileFast(local)
        } else {
            PdfContentHasher.hashStringFallback(docKey)
        }
        val adapter = PdfReadAlongDocumentAdapter(
            companionId = docKey,
            displayTitle = displayName.substringBeforeLast('.').ifBlank { displayName },
            docContentHash = docHash,
            pageCount = pageCount,
            isRtlScript = uiState.value.selectedOcrScript.isRtl
        )
        _readAlongAdapter.value = adapter
        _companionDescriptor.value = CompanionDescriptor(
            companionId = docKey,
            bookKey = docKey,
            displayName = displayName,
            formatExtension = "pdf",
            uriOrPath = activeUriProvider()?.toString() ?: activePathProvider().orEmpty(),
            mountId = activeMountIdProvider().orEmpty(),
            path = activePathProvider().orEmpty()
        )
        val cache = ocrCacheStore
        rollingOcrScheduler = if (cache != null) {
            PdfRollingOcrScheduler(
                cacheStore = cache,
                nativeLineExtractor = { idx -> session.extractNativeDigitalPageLines(idx) },
                pageBitmapRenderer = { idx -> runCatching { session.renderPage(idx, maxEdgePx = 1500, forPrint = true) }.getOrNull() },
                ocrRunner = { bmp, script ->
                    PdfRollingOcrScheduler.runLocalPpOcrForPage(
                        localAiImageEngine = localAiImageEngine,
                        docContentHash = docHash,
                        pageIndex = initialPage,
                        bitmap = bmp,
                        script = script
                    )
                },
                onSegmentsUpdated = { onReadAlongUpdated?.invoke() }
            )
        } else null
        scheduleReadAlongWindow(initialPage)
    }

    fun scheduleReadAlongWindow(activePageIndex: Int) {
        val adapter = _readAlongAdapter.value ?: return
        val scheduler = rollingOcrScheduler
        if (scheduler == null) {
            windowIndexJob?.cancel()
            windowIndexJob = scope.launch {
                val native = runCatching { session.extractNativeDigitalPageLines(activePageIndex) }.getOrDefault(emptyList())
                if (native.isNotEmpty()) {
                    adapter.setPageLines(activePageIndex, native, isScannedOcr = false)
                    onReadAlongUpdated?.invoke()
                }
            }
            return
        }
        windowIndexJob?.cancel()
        windowIndexJob = scope.launch {
            _isIndexingReadAlongWindow.value = true
            try {
                scheduler.ensureWindowIndexed(
                    adapter = adapter,
                    activePage = activePageIndex,
                    script = uiState.value.selectedOcrScript,
                    radius = PdfRollingOcrScheduler.DEFAULT_LOOKAHEAD_RADIUS
                )
            } finally {
                _isIndexingReadAlongWindow.value = false
            }
        }
    }

    fun enqueuePreOcrAndSyncEntirePdf() {
        val adapter = _readAlongAdapter.value ?: return
        val mgr = preOcrAndSyncManager ?: return
        mgr.enqueuePreOcrAndSync(
            adapter = adapter,
            script = uiState.value.selectedOcrScript,
            nativeLineExtractor = { idx -> session.extractNativeDigitalPageLines(idx) },
            pageBitmapRenderer = { idx -> runCatching { session.renderPage(idx, maxEdgePx = 1500, forPrint = true) }.getOrNull() },
            ocrRunner = { bmp, script ->
                PdfRollingOcrScheduler.runLocalPpOcrForPage(
                    localAiImageEngine = localAiImageEngine,
                    docContentHash = adapter.docContentHash,
                    pageIndex = 0,
                    bitmap = bmp,
                    script = script
                )
            },
            onProgressPageDone = { onReadAlongUpdated?.invoke() }
        )
        uiState.update {
            it.copy(statusMessage = UiText.StringResource(R.string.pdf_read_along_pre_ocr_queued))
        }
    }

    fun applyWatermarkAndBates(
        watermark: PdfTiledWatermarkConfig,
        numbering: PdfPageAndBatesConfig,
        pageRangeRaw: String,
        outputBaseName: String
    ) {
        if (!session.isOpen) return
        val targetPages = if (pageRangeRaw.isBlank()) null else {
            PdfPageRangeParser.parseOneBasedRanges(pageRangeRaw, session.pageCount).toSet().takeIf { it.isNotEmpty() }
                ?: run {
                    uiState.update {
                        it.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_split_invalid, session.pageCount))
                    }
                    return
                }
        }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val bytes = proToolkitOps.readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfWatermarkAndBatesEngine.applyWatermarkAndNumbering(
                            context = appContext,
                            sourceBytes = bytes,
                            password = sessionPasswordProvider(),
                            watermark = watermark,
                            numbering = numbering,
                            targetPageIndices = targetPages,
                            outputStream = out
                        )
                    }.toByteArray()
                }
                val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_watermarked" }
                val uri = proToolkitOps.exportBytes(outBytes, "pdf", "application/pdf", base, tool = "pdf_watermark")
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pdf")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportEditableDocx(outputBaseName: String, ocrScript: OcrScript) =
        exportOfficeDigitizedPdf(outputBaseName, ocrScript, asXlsx = false)

    fun exportEditableXlsx(outputBaseName: String, ocrScript: OcrScript) =
        exportOfficeDigitizedPdf(outputBaseName, ocrScript, asXlsx = true)

    private fun exportOfficeDigitizedPdf(outputBaseName: String, ocrScript: OcrScript, asXlsx: Boolean) {
        if (!session.isOpen) return
        val ext = if (asXlsx) "xlsx" else "docx"
        val mime = if (asXlsx) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        else "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        val jobId = "doc_${ext}:${UUID.randomUUID()}"
        val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_$ext" }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, 0, 0, session.pageCount)
            runCatching {
                val pdfBytes = proToolkitOps.readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        if (asXlsx) {
                            com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer.convertPdfBytesToXlsx(
                                context = appContext,
                                pdfBytes = pdfBytes,
                                password = sessionPasswordProvider(),
                                ocrScript = ocrScript,
                                localAiImageEngine = localAiImageEngine,
                                pageBitmapRenderer = { idx -> runCatching { session.renderPage(idx, maxEdgePx = 1500, forPrint = true) }.getOrNull() },
                                outputStream = out
                            ) { done, total ->
                                publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, (done * 100) / total.coerceAtLeast(1), done, total)
                            }
                        } else {
                            com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer.convertPdfBytesToDocx(
                                context = appContext,
                                pdfBytes = pdfBytes,
                                password = sessionPasswordProvider(),
                                title = base,
                                ocrScript = ocrScript,
                                localAiImageEngine = localAiImageEngine,
                                pageBitmapRenderer = { idx -> runCatching { session.renderPage(idx, maxEdgePx = 1500, forPrint = true) }.getOrNull() },
                                outputStream = out
                            ) { done, total ->
                                publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, (done * 100) / total.coerceAtLeast(1), done, total)
                            }
                        }
                    }.toByteArray()
                }
                val uri = proToolkitOps.exportBytes(outBytes, ext, mime, base, tool = "pdf_to_$ext")
                publishToolkitJob(jobId, base, EditConversionJobState.COMPLETED, 100, session.pageCount, session.pageCount)
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.$ext")
                    )
                }
            }.onFailure { err ->
                publishToolkitJob(jobId, base, EditConversionJobState.FAILED, 0, 0, session.pageCount, err.message)
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportEditablePptx(outputBaseName: String, ocrScript: OcrScript) {
        if (!session.isOpen) return
        val jobId = "doc_pptx:${UUID.randomUUID()}"
        val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_slides" }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, 0, 0, session.pageCount)
            runCatching {
                val pdfBytes = proToolkitOps.readCurrentPdfBytesInRam()
                val outBytes = withContext(Dispatchers.Default) {
                    ByteArrayOutputStream().also { out ->
                        PdfAndScanToPptxConverter.convertPdfBytesToPptx(
                            context = appContext,
                            pdfBytes = pdfBytes,
                            password = sessionPasswordProvider(),
                            title = base,
                            ocrScript = ocrScript,
                            localAiImageEngine = localAiImageEngine,
                            pageBitmapRenderer = { idx -> runCatching { session.renderPage(idx, maxEdgePx = 1500, forPrint = true) }.getOrNull() },
                            outputStream = out,
                            onPageProgress = { done, total ->
                                val pct = (done * 100) / total.coerceAtLeast(1)
                                publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, pct, done, total)
                            }
                        )
                    }.toByteArray()
                }
                val uri = proToolkitOps.exportBytes(
                    bytes = outBytes,
                    extension = "pptx",
                    mimeType = "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    outputBaseName = base,
                    tool = "pdf_to_pptx"
                )
                publishToolkitJob(jobId, base, EditConversionJobState.COMPLETED, 100, session.pageCount, session.pageCount)
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.pptx")
                    )
                }
            }.onFailure { err ->
                publishToolkitJob(jobId, base, EditConversionJobState.FAILED, 0, 0, session.pageCount, err.message)
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportLongImage(
        pageRangeRaw: String,
        widthCap: LongImageWidthCap,
        format: LongImageFormat,
        includeDivider: Boolean,
        outputBaseName: String
    ) {
        if (!session.isOpen) return
        val indices = if (pageRangeRaw.isBlank()) {
            (0 until session.pageCount).toList()
        } else {
            PdfPageRangeParser.parseOneBasedRanges(pageRangeRaw, session.pageCount)
        }
        if (indices.isEmpty()) {
            uiState.update {
                it.copy(statusMessage = UiText.StringResource(R.string.pdf_toolkit_split_invalid, session.pageCount))
            }
            return
        }
        val jobId = "doc_long_img:${UUID.randomUUID()}"
        val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_long" }
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, 0, 0, indices.size)
            runCatching {
                val sizes = indices.map { idx ->
                    val s = session.getPageSize(idx)
                    s.widthPt to s.heightPt
                }
                val uri = VerticalLongImageExporter.exportToLongImage(
                    context = appContext,
                    pageSizes = sizes,
                    widthCap = widthCap,
                    format = format,
                    includeDividerHairline = includeDivider,
                    outputBaseName = base,
                    exportDestinationManager = exportDestinationManager,
                    renderPageBitmap = { localPos, targetW ->
                        val srcIdx = indices[localPos]
                        val bmp = session.renderPage(srcIdx, maxEdgePx = targetW.coerceIn(1080, 2160), forPrint = true)
                        bmp.copy(Bitmap.Config.ARGB_8888, false)
                    },
                    onPageProgress = { done, total ->
                        val pct = (done * 100) / total.coerceAtLeast(1)
                        publishToolkitJob(jobId, base, EditConversionJobState.RUNNING, pct, done, total)
                    }
                )
                publishToolkitJob(jobId, base, EditConversionJobState.COMPLETED, 100, indices.size, indices.size)
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.${format.extension}")
                    )
                }
            }.onFailure { err ->
                publishToolkitJob(jobId, base, EditConversionJobState.FAILED, 0, 0, indices.size, err.message)
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun generateOverlayTranslatedPreview(
        target: AiExecutionTarget,
        targetLanguageLabel: String
    ) {
        val translator = translationCoordinator ?: run {
            uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_overlay_no_provider)) }
            return
        }
        val pageIdx = uiState.value.currentPageIndex
        scope.launch {
            _isTranslatingOverlay.value = true
            try {
                val bmp = session.renderPage(pageIdx, maxEdgePx = 1500, forPrint = true)
                val nativeLines = session.extractNativeDigitalPageLines(pageIdx)
                val linesForTranslation = if (nativeLines.isNotEmpty()) {
                    nativeLines.map { it.text to it.bounds }
                } else {
                    val engine = localAiImageEngine
                    val ocr = engine?.recognizeTextFromBitmap(
                        bmp,
                        recycleInput = false,
                        perJobOverrideModelId = uiState.value.selectedOcrScript.modelId
                    )?.getOrNull()
                    ocr?.regions?.map { reg ->
                        reg.text to normRectF(reg.leftNorm, reg.topNorm, reg.rightNorm, reg.bottomNorm)
                    }.orEmpty()
                }
                if (linesForTranslation.isEmpty()) {
                    uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_viewer_ocr_empty)) }
                    return@launch
                }
                val spans = translator.translateLinesInPlace(
                    target = target,
                    lines = linesForTranslation,
                    targetLanguage = targetLanguageLabel,
                    sourcePathOrUri = activeUriProvider()?.toString() ?: activePathProvider()
                )
                val preview = withContext(Dispatchers.Default) {
                    DocumentTranslationCoordinator.renderTranslatedOverlayBitmap(bmp, spans)
                }
                val old = _overlayPreviewBitmap.value
                _overlaySpans.value = spans
                _overlayPreviewBitmap.value = preview
                if (old != null && old !== preview && !old.isRecycled) old.recycle()
            } catch (t: Throwable) {
                uiState.update { it.copy(statusMessage = UserFriendlyErrorMapper.map(t)) }
            } finally {
                _isTranslatingOverlay.value = false
            }
        }
    }

    fun exportOverlayTranslation(asPdf: Boolean, outputBaseName: String) {
        val bmp = _overlayPreviewBitmap.value ?: return
        scope.launch {
            uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val base = outputBaseName.ifBlank { session.displayName.substringBeforeLast('.') + "_translated" }
                val uri = DocumentTranslationCoordinator.exportOverlayBitmap(
                    context = appContext,
                    bitmap = bmp,
                    asPdf = asPdf,
                    outputBaseName = base,
                    exportDestinationManager = exportDestinationManager
                )
                val ext = if (asPdf) "pdf" else "png"
                uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.$ext")
                    )
                }
            }.onFailure { err ->
                uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun clearOverlayPreview() {
        val old = _overlayPreviewBitmap.value
        _overlayPreviewBitmap.value = null
        _overlaySpans.value = emptyList()
        if (old != null && !old.isRecycled) old.recycle()
    }

    fun dispose() {
        windowIndexJob?.cancel()
        clearOverlayPreview()
    }

    private fun publishToolkitJob(
        jobId: String,
        label: String,
        state: EditConversionJobState,
        percent: Int,
        done: Int,
        total: Int,
        error: String? = null
    ) {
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
