package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionCoordinator
import com.danielsapps.suite1337.core.camera.pro.ProCameraExportHelper
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.documents.pdf.PdfPageToolkitEngine
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuadDetector
import com.danielsapps.suite1337.core.documents.scanner.DocumentScanFilter
import com.danielsapps.suite1337.core.documents.scanner.DocumentScannerPdfExporter
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import com.danielsapps.suite1337.core.documents.scanner.ScannedPageInput
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.pdf.digitize.ScanAndPdfToOfficeDigitizer
import com.danielsapps.suite1337.core.pdf.scanner.BookDewarpAndSpecialLayoutsEngine
import com.danielsapps.suite1337.core.pdf.scanner.BookReadingOrder
import com.danielsapps.suite1337.core.pdf.scanner.BusinessCardContact
import com.danielsapps.suite1337.core.pdf.scanner.BusinessCardVcfExtractor
import com.danielsapps.suite1337.core.pdf.scanner.GalleryDocumentCandidate
import com.danielsapps.suite1337.core.pdf.scanner.GalleryDocumentReceiptFinder
import com.danielsapps.suite1337.core.pdf.scanner.IdCardPhysicalStandard
import com.danielsapps.suite1337.core.pdf.scanner.ScanTimestampNoteStampConfig
import com.danielsapps.suite1337.core.pdf.scanner.ScannerAutoTriggerMode
import com.danielsapps.suite1337.core.pdf.scanner.ScannerCapturePreset
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.DocumentCleanupOptions
import com.danielsapps.suite1337.core.pdf.scanner.cleanup.ScannerEraseStroke
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap
import com.danielsapps.suite1337.core.pdf.toolkit.PdfAndScanToPptxConverter
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageAndBatesConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfWatermarkAndBatesEngine
import com.danielsapps.suite1337.core.pdf.toolkit.SuitePrintLauncher
import com.danielsapps.suite1337.core.pdf.toolkit.VerticalLongImageExporter
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.ui.scanner.ScannerCanvasEditMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

data class ScannedPageDraft(
    val id: String = UUID.randomUUID().toString(),
    val sourceBitmap: Bitmap,
    val quad: DocumentQuad,
    val filter: DocumentScanFilter = DocumentScanFilter.MAGIC_COLOR,
    val rotationDegrees: Int = 0,
    val cleanupOptions: DocumentCleanupOptions = DocumentCleanupOptions(),
    val eraseStrokes: List<ScannerEraseStroke> = emptyList(),
    val autoRemoveFingers: Boolean = false,
    val eraseHandwriting: Boolean = false,
    val skipPerspectiveWarp: Boolean = false
)

data class DocumentScannerUiState(
    val pages: List<ScannedPageDraft> = emptyList(),
    val activePageIndex: Int = 0,
    val previewBitmap: Bitmap? = null,
    val canvasEditMode: ScannerCanvasEditMode = ScannerCanvasEditMode.CORNERS,
    val brushRadiusNorm: Float = 0.032f,
    val isCameraOpen: Boolean = false,
    val capturePreset: ScannerCapturePreset = ScannerCapturePreset.DOCUMENT_RECEIPT,
    val autoTriggerMode: ScannerAutoTriggerMode = ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN,
    val bookReadingOrder: BookReadingOrder = BookReadingOrder.LTR,
    val applyCurvedDewarp: Boolean = true,
    val idCardStandard: IdCardPhysicalStandard = IdCardPhysicalStandard.CR80_ID1,
    val idAntiCopyWatermark: Boolean = false,
    val sheetSizePreset: PdfPageSizePreset = PdfPageSizePreset.A4,
    val stampConfig: ScanTimestampNoteStampConfig = ScanTimestampNoteStampConfig(),
    val preferLamaInpaint: Boolean = false,
    val documentTitle: String = "",
    val embedOcrTextLayer: Boolean = true,
    val isExporting: Boolean = false,
    val progressText: UiText? = null,
    val exportedPdfUri: Uri? = null,
    val exportedStagedFile: File? = null,
    val exportedDisplayName: String? = null,
    val ocrModelMissingNotice: Boolean = false,
    val businessCardContact: BusinessCardContact? = null,
    val isExtractingBusinessCard: Boolean = false,
    val isScanningGalleryDocs: Boolean = false,
    val galleryDocumentCandidates: List<GalleryDocumentCandidate> = emptyList(),
    val statusMessage: UiText? = null,
    val isPhotoScanEnabled: Boolean = true,
    val photoScanSaveTargets: List<ProSaveTarget> = emptyList(),
    val selectedPhotoScanSaveTargetId: String = PhotoScanSessionCoordinator.DEFAULT_SAVE_TARGET_ID
) {
    val activePage: ScannedPageDraft? get() = pages.getOrNull(activePageIndex)
    val isPreviewMode: Boolean get() = canvasEditMode == ScannerCanvasEditMode.PREVIEW
}

class DocumentScannerViewModel(
    private val appContext: Context,
    private val exportDestinationManager: ExportDestinationManager,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val mediaStoreRepository: MediaStoreRepository? = null,
    private val mediaTagDao: MediaTagDao? = null,
    private val editConversionRegistry: UnifiedEditConversionRegistry? = null,
    private val settingsPreferences: AppSettingsPreferences? = null,
    private val folderSyncDao: FolderSyncDao? = null,
    private val privacyLockManager: PrivacyLockManager? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DocumentScannerUiState(documentTitle = appContext.getString(R.string.doc_scan_default_title))
    )
    val uiState: StateFlow<DocumentScannerUiState> = _uiState.asStateFlow()

    private var pendingRetakeIndex: Int? = null
    private val stagingDir: File
        get() = File(appContext.cacheDir, "explorer_staging/doc_scanner").apply { mkdirs() }
    private val exportHelper = DocumentScannerExportHelper(
        appContext, viewModelScope, _uiState, exportDestinationManager, localAiImageEngine, editConversionRegistry
    ) { stagingDir }
    val photoScanCoordinator: PhotoScanSessionCoordinator? = settingsPreferences?.let { prefs ->
        PhotoScanSessionCoordinator(
            context = appContext,
            scope = viewModelScope,
            settingsPreferences = prefs,
            exportHelper = ProCameraExportHelper(appContext, exportDestinationManager),
            editConversionRegistry = editConversionRegistry,
            onCaptureSaved = { mediaStoreRepository?.refresh() },
            onMessage = { msg -> _uiState.update { it.copy(statusMessage = msg) } }
        )
    }

    init {
        if (settingsPreferences != null && folderSyncDao != null && privacyLockManager != null && mediaStoreRepository != null) {
            viewModelScope.launch {
                combine(
                    settingsPreferences.settingsFlow,
                    folderSyncDao.observeProfiles(),
                    privacyLockManager.isUnlocked,
                    mediaStoreRepository.observeAllDiscoveredFolders()
                ) { settings, profiles, unlocked, folders ->
                    settings.isFeatureVisible(AppFeature.PHOTO_SCAN) to PhotoScanSessionCoordinator.buildSaveTargets(
                        appContext, settings, profiles, exportDestinationManager, unlocked, folders
                    )
                }.collect { (enabled, targets) ->
                    _uiState.update { st ->
                        val nextId = if (targets.any { it.id == st.selectedPhotoScanSaveTargetId }) {
                            st.selectedPhotoScanSaveTargetId
                        } else PhotoScanSessionCoordinator.DEFAULT_SAVE_TARGET_ID
                        st.copy(isPhotoScanEnabled = enabled, photoScanSaveTargets = targets, selectedPhotoScanSaveTargetId = nextId)
                    }
                }
            }
        }
    }

    fun setPhotoScanSaveTarget(id: String) = _uiState.update { it.copy(selectedPhotoScanSaveTargetId = id) }

    fun addReviewedPhotoScanToPdfBatch() {
        val bmp = photoScanCoordinator?.buildReviewedBitmapForBatch() ?: return
        addCapturedBitmap(bmp, keepCameraOpen = false)
        photoScanCoordinator?.resetSession()
        _uiState.update { it.copy(isCameraOpen = false, statusMessage = UiText.StringResource(R.string.photoscan_added_to_pdf_snack)) }
    }

    fun setCameraOpen(open: Boolean, retakePageIndex: Int? = null) {
        pendingRetakeIndex = retakePageIndex
        _uiState.update { it.copy(isCameraOpen = open) }
    }

    fun selectCapturePreset(preset: ScannerCapturePreset) {
        _uiState.update { state ->
            val nextTrigger = if (preset == ScannerCapturePreset.BOOK_DUAL_PAGE) {
                ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE
            } else state.autoTriggerMode
            state.copy(capturePreset = preset, autoTriggerMode = nextTrigger)
        }
    }

    fun selectAutoTriggerMode(mode: ScannerAutoTriggerMode) {
        _uiState.update { it.copy(autoTriggerMode = mode) }
    }

    fun selectBookReadingOrder(order: BookReadingOrder) {
        _uiState.update { it.copy(bookReadingOrder = order) }
    }

    fun setApplyCurvedDewarp(enabled: Boolean) {
        _uiState.update { it.copy(applyCurvedDewarp = enabled) }
    }

    fun setIdCardStandard(standard: IdCardPhysicalStandard) {
        _uiState.update { it.copy(idCardStandard = standard) }
    }

    fun setIdAntiCopyWatermark(enabled: Boolean) {
        _uiState.update { it.copy(idAntiCopyWatermark = enabled) }
    }

    fun setSheetSizePreset(preset: PdfPageSizePreset) {
        _uiState.update { it.copy(sheetSizePreset = preset) }
    }

    fun setStampConfig(config: ScanTimestampNoteStampConfig) {
        _uiState.update { it.copy(stampConfig = config) }
        refreshPreviewIfNeeded()
    }

    fun setPreferLamaInpaint(enabled: Boolean) {
        _uiState.update { it.copy(preferLamaInpaint = enabled) }
    }

    fun setCanvasEditMode(mode: ScannerCanvasEditMode) {
        _uiState.update { it.copy(canvasEditMode = mode) }
        if (mode == ScannerCanvasEditMode.PREVIEW) refreshPreviewIfNeeded()
    }

    fun setBrushRadiusNorm(radius: Float) {
        _uiState.update { it.copy(brushRadiusNorm = radius.coerceIn(0.01f, 0.08f)) }
    }

    fun addCapturedBitmap(bitmap: Bitmap, keepCameraOpen: Boolean = false) {
        viewModelScope.launch(Dispatchers.Default) {
            val defaultFilter = if (_uiState.value.capturePreset == ScannerCapturePreset.WHITEBOARD_SLIDE) {
                DocumentScanFilter.WHITEBOARD
            } else DocumentScanFilter.MAGIC_COLOR
            val detected = detectQuadForBitmap(bitmap)
            val retakeIdx = pendingRetakeIndex
            pendingRetakeIndex = null
            val draft = ScannedPageDraft(
                sourceBitmap = bitmap,
                quad = detected,
                filter = defaultFilter,
                cleanupOptions = DocumentCleanupOptions(
                    removeShadowsAndGlare = _uiState.value.capturePreset == ScannerCapturePreset.WHITEBOARD_SLIDE
                )
            )
            var recycledOld: Bitmap? = null
            _uiState.update { state ->
                val list = state.pages.toMutableList()
                val targetIdx = if (retakeIdx != null && retakeIdx in list.indices) {
                    recycledOld = list[retakeIdx].sourceBitmap
                    list[retakeIdx] = draft
                    retakeIdx
                } else {
                    list.add(draft)
                    list.lastIndex
                }
                state.copy(
                    pages = list,
                    activePageIndex = targetIdx,
                    isCameraOpen = keepCameraOpen && retakeIdx == null,
                    canvasEditMode = ScannerCanvasEditMode.CORNERS
                )
            }
            recycledOld?.let { if (!it.isRecycled) it.recycle() }
            if (!keepCameraOpen) refreshPreviewIfNeeded()
        }
    }

    fun importImageUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val defaultFilter = if (_uiState.value.capturePreset == ScannerCapturePreset.WHITEBOARD_SLIDE) {
                DocumentScanFilter.WHITEBOARD
            } else DocumentScanFilter.MAGIC_COLOR
            val added = mutableListOf<ScannedPageDraft>()
            for (uri in uris) {
                val bmp = PdfPageToolkitEngine.decodeOrientedBitmap(appContext, uri, 2000) ?: continue
                added += ScannedPageDraft(
                    sourceBitmap = bmp,
                    quad = detectQuadForBitmap(bmp),
                    filter = defaultFilter
                )
            }
            if (added.isNotEmpty()) {
                _uiState.update { state ->
                    val updated = state.pages + added
                    state.copy(
                        pages = updated,
                        activePageIndex = updated.lastIndex,
                        isCameraOpen = false,
                        canvasEditMode = ScannerCanvasEditMode.CORNERS
                    )
                }
                refreshPreviewIfNeeded()
            }
        }
    }

    fun selectPage(index: Int) {
        if (index !in _uiState.value.pages.indices) return
        _uiState.update { it.copy(activePageIndex = index) }
        refreshPreviewIfNeeded()
    }

    fun updateActiveCorner(cornerIndex: Int, normX: Float, normY: Float) = mutateActivePage { page ->
        val pt = Point2D(normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f))
        val q = page.quad
        page.copy(
            quad = when (cornerIndex) {
                0 -> q.copy(topLeft = pt)
                1 -> q.copy(topRight = pt)
                2 -> q.copy(bottomRight = pt)
                else -> q.copy(bottomLeft = pt)
            }
        )
    }

    fun autoDetectActivePage() {
        val page = _uiState.value.activePage ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val detected = detectQuadForBitmap(page.sourceBitmap)
            _uiState.update { state ->
                val idx = state.pages.indexOfFirst { it.id == page.id }
                if (idx < 0) return@update state
                val list = state.pages.toMutableList()
                list[idx] = list[idx].copy(quad = detected, skipPerspectiveWarp = false)
                state.copy(pages = list)
            }
            refreshPreviewIfNeeded()
        }
    }

    fun setFullPageQuad() {
        mutateActivePage { it.copy(quad = DocumentQuad.fullPage()) }
        refreshPreviewIfNeeded()
    }

    fun rotateActivePage() {
        mutateActivePage { it.copy(rotationDegrees = (it.rotationDegrees + 90) % 360) }
        refreshPreviewIfNeeded()
    }

    fun setFilter(filter: DocumentScanFilter) {
        mutateActivePage(switchToPreview = true) { it.copy(filter = filter) }
        refreshPreviewIfNeeded()
    }

    fun toggleShadowGlareRemoval() {
        mutateActivePage(switchToPreview = true) {
            it.copy(cleanupOptions = it.cleanupOptions.copy(removeShadowsAndGlare = !it.cleanupOptions.removeShadowsAndGlare))
        }
        refreshPreviewIfNeeded()
    }

    fun toggleBleedThroughSuppression() {
        mutateActivePage(switchToPreview = true) {
            it.copy(cleanupOptions = it.cleanupOptions.copy(suppressBleedThrough = !it.cleanupOptions.suppressBleedThrough))
        }
        refreshPreviewIfNeeded()
    }

    fun toggleScreenMoireRemoval() {
        mutateActivePage(switchToPreview = true) {
            it.copy(cleanupOptions = it.cleanupOptions.copy(removeScreenMoire = !it.cleanupOptions.removeScreenMoire))
        }
        refreshPreviewIfNeeded()
    }

    fun addEraseStroke(stroke: ScannerEraseStroke) =
        mutateActivePage { it.copy(eraseStrokes = it.eraseStrokes + stroke) }

    fun undoEraseStroke() {
        mutateActivePage { if (it.eraseStrokes.isEmpty()) it else it.copy(eraseStrokes = it.eraseStrokes.dropLast(1)) }
        refreshPreviewIfNeeded()
    }

    fun clearEraseStrokes() {
        mutateActivePage { it.copy(eraseStrokes = emptyList()) }
        refreshPreviewIfNeeded()
    }

    fun toggleAutoRemoveFingers() {
        mutateActivePage(switchToPreview = true) { it.copy(autoRemoveFingers = !it.autoRemoveFingers) }
        refreshPreviewIfNeeded()
    }

    fun toggleEraseHandwriting() {
        mutateActivePage(switchToPreview = true) { it.copy(eraseHandwriting = !it.eraseHandwriting) }
        refreshPreviewIfNeeded()
    }

    fun movePage(index: Int, delta: Int) {
        _uiState.update { state ->
            val target = index + delta
            if (index !in state.pages.indices || target !in state.pages.indices) return@update state
            val list = state.pages.toMutableList()
            val item = list.removeAt(index)
            list.add(target, item)
            state.copy(pages = list, activePageIndex = if (state.activePageIndex == index) target else state.activePageIndex)
        }
    }

    fun deletePage(index: Int) {
        val removed = _uiState.value.pages.getOrNull(index) ?: return
        _uiState.update { state ->
            val list = state.pages.toMutableList().apply { removeAt(index) }
            state.copy(pages = list, activePageIndex = state.activePageIndex.coerceIn(0, (list.size - 1).coerceAtLeast(0)))
        }
        if (!removed.sourceBitmap.isRecycled) removed.sourceBitmap.recycle()
        refreshPreviewIfNeeded()
    }

    fun setDocumentTitle(title: String) = _uiState.update { it.copy(documentTitle = title) }
    fun setEmbedOcrTextLayer(enabled: Boolean) = _uiState.update { it.copy(embedOcrTextLayer = enabled) }

    // ---- Special Capture Preset Actions ----

    fun splitActiveBookSpread() {
        val state = _uiState.value
        val page = state.activePage ?: return
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val deskewed = DocumentScannerPdfExporter.renderDeskewedPageBitmap(
                    page.sourceBitmap, page.quad, DocumentScanFilter.ORIGINAL, page.rotationDegrees, maxEdgePx = 2200
                )
                val (p1, p2) = try {
                    val w = deskewed.width
                    val h = deskewed.height
                    val pixels = IntArray(w * h)
                    deskewed.getPixels(pixels, 0, w, 0, 0, w, h)
                    val split = BookDewarpAndSpecialLayoutsEngine.splitAndDewarpBookSpread(
                        spreadArgb = pixels,
                        width = w,
                        height = h,
                        readingOrder = state.bookReadingOrder,
                        applyDewarp = state.applyCurvedDewarp
                    )
                    val b1 = Bitmap.createBitmap(split.firstPage.width, split.firstPage.height, Bitmap.Config.ARGB_8888)
                    b1.setPixels(split.firstPage.argb, 0, split.firstPage.width, 0, 0, split.firstPage.width, split.firstPage.height)
                    val b2 = Bitmap.createBitmap(split.secondPage.width, split.secondPage.height, Bitmap.Config.ARGB_8888)
                    b2.setPixels(split.secondPage.argb, 0, split.secondPage.width, 0, 0, split.secondPage.width, split.secondPage.height)
                    b1 to b2
                } finally {
                    if (!deskewed.isRecycled) deskewed.recycle()
                }
                val d1 = ScannedPageDraft(sourceBitmap = p1, quad = DocumentQuad.fullPage(), filter = page.filter, skipPerspectiveWarp = true)
                val d2 = ScannedPageDraft(sourceBitmap = p2, quad = DocumentQuad.fullPage(), filter = page.filter, skipPerspectiveWarp = true)
                _uiState.update { cur ->
                    val idx = cur.pages.indexOfFirst { it.id == page.id }.coerceAtLeast(0)
                    val list = cur.pages.toMutableList()
                    if (idx in list.indices) {
                        val old = list.removeAt(idx)
                        if (!old.sourceBitmap.isRecycled) old.sourceBitmap.recycle()
                        list.add(idx, d2)
                        list.add(idx, d1)
                    } else {
                        list.add(d1); list.add(d2)
                    }
                    cur.copy(
                        pages = list,
                        activePageIndex = idx,
                        isExporting = false,
                        progressText = null,
                        canvasEditMode = ScannerCanvasEditMode.PREVIEW,
                        statusMessage = UiText.StringResource(R.string.doc_scan_book_split_done)
                    )
                }
                refreshPreviewIfNeeded()
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun composeIdCardSheet() {
        val state = _uiState.value
        if (state.pages.isEmpty()) {
            showError(UiText.StringResource(R.string.doc_scan_id_need_pages))
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val front = DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(state.pages[0].toInput(state), localAiImageEngine, 1600)
                val back = state.pages.getOrNull(1)?.let {
                    DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(it.toInput(state), localAiImageEngine, 1600)
                }
                val sheet = try {
                    BookDewarpAndSpecialLayoutsEngine.composeIdCardSheetBitmap(
                        front = front,
                        back = back,
                        standard = state.idCardStandard,
                        preset = state.sheetSizePreset,
                        watermarkConfig = if (state.idAntiCopyWatermark) PdfTiledWatermarkConfig(enabled = true) else null
                    )
                } finally {
                    if (!front.isRecycled) front.recycle()
                    if (back != null && !back.isRecycled) back.recycle()
                }
                val oldPages = _uiState.value.pages
                _uiState.update {
                    it.copy(
                        pages = listOf(ScannedPageDraft(sourceBitmap = sheet, quad = DocumentQuad.fullPage(), filter = DocumentScanFilter.ORIGINAL, skipPerspectiveWarp = true)),
                        activePageIndex = 0,
                        isExporting = false,
                        progressText = null,
                        canvasEditMode = ScannerCanvasEditMode.PREVIEW
                    )
                }
                oldPages.forEach { if (!it.sourceBitmap.isRecycled) it.sourceBitmap.recycle() }
                refreshPreviewIfNeeded()
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun composeMultiCardCollageSheet() {
        val state = _uiState.value
        if (state.pages.size < 2) {
            showError(UiText.StringResource(R.string.doc_scan_collage_need_two))
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(isExporting = true, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val rendered = state.pages.take(8).map {
                    DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(it.toInput(state), localAiImageEngine, 1200)
                }
                val sheet = try {
                    BookDewarpAndSpecialLayoutsEngine.composeMultiItemCollageBitmap(rendered, state.sheetSizePreset)
                } finally {
                    rendered.forEach { if (!it.isRecycled) it.recycle() }
                }
                val oldPages = _uiState.value.pages
                _uiState.update {
                    it.copy(
                        pages = listOf(ScannedPageDraft(sourceBitmap = sheet, quad = DocumentQuad.fullPage(), filter = DocumentScanFilter.ORIGINAL, skipPerspectiveWarp = true)),
                        activePageIndex = 0,
                        isExporting = false,
                        progressText = null,
                        canvasEditMode = ScannerCanvasEditMode.PREVIEW
                    )
                }
                oldPages.forEach { if (!it.sourceBitmap.isRecycled) it.sourceBitmap.recycle() }
                refreshPreviewIfNeeded()
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun extractBusinessCardVcf() {
        val state = _uiState.value
        val page = state.activePage ?: return
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(isExtractingBusinessCard = true, progressText = UiText.StringResource(R.string.doc_scan_vcard_ocr_running)) }
            runCatching {
                val deskewed = DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(page.toInput(state), localAiImageEngine, 1600)
                val contact = try {
                    val ocr = localAiImageEngine?.recognizeTextFromBitmap(deskewed, recycleInput = false)?.getOrNull()
                    if (ocr != null) BusinessCardVcfExtractor.extractContactFromOcr(ocr.fullText, ocr.regions)
                    else BusinessCardContact()
                } finally {
                    if (!deskewed.isRecycled) deskewed.recycle()
                }
                _uiState.update { it.copy(isExtractingBusinessCard = false, progressText = null, businessCardContact = contact) }
            }.onFailure { err ->
                _uiState.update { it.copy(isExtractingBusinessCard = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun dismissBusinessCardSheet() = _uiState.update { it.copy(businessCardContact = null) }

    fun exportBusinessCardVcfFile(contact: BusinessCardContact, version4: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isExporting = true) }
            val safeName = contact.fullName.ifBlank { "contact" }.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val tmp = File(stagingDir, "${safeName}_${System.currentTimeMillis()}.vcf")
            try {
                tmp.writeText(BusinessCardVcfExtractor.toVcardString(contact, version4), StandardCharsets.UTF_8)
                val uri = exportDestinationManager.exportFile(
                    sourceFile = tmp,
                    extension = "vcf",
                    mimeType = "text/vcard",
                    filenameContext = ExportFilenameContext(originalName = safeName, tool = "business_card"),
                    useDirectDisplayName = "$safeName.vcf"
                )
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        exportedPdfUri = uri,
                        businessCardContact = null,
                        statusMessage = UiText.StringResource(R.string.doc_scan_vcard_saved, "$safeName.vcf")
                    )
                }
            } catch (err: Throwable) {
                _uiState.update { it.copy(isExporting = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            } finally {
                runCatching { tmp.delete() }
            }
        }
    }

    fun scanGalleryForDocuments() {
        val repo = mediaStoreRepository ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isScanningGalleryDocs = true, galleryDocumentCandidates = emptyList()) }
            val items = repo.loadAllVisibleMediaSnapshot()
            val tagsByUri = runCatching { mediaTagDao?.getAllTags().orEmpty().groupBy { it.uri } }.getOrDefault(emptyMap())
            val ranked = GalleryDocumentReceiptFinder.rankCandidates(items, tagsByUri)
            _uiState.update { it.copy(isScanningGalleryDocs = false, galleryDocumentCandidates = ranked) }
        }
    }

    // ---- Export Pipelines (PDF, Watermark, DOCX, XLSX, PPTX, Long Image, Print) ----

    fun exportPdf(onCompleteArchive: ((File, String) -> Unit)? = null) {
        val snapshot = _uiState.value
        if (snapshot.pages.isEmpty() || snapshot.isExporting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true, ocrModelMissingNotice = false, progressText = UiText.StringResource(R.string.doc_scan_processing)) }
            runCatching {
                val result = DocumentScannerPdfExporter.exportToPdf(
                    pages = snapshot.pages.map { it.toInput(snapshot) },
                    title = snapshot.documentTitle,
                    embedOcrTextLayer = snapshot.embedOcrTextLayer,
                    localAiImageEngine = localAiImageEngine,
                    exportDestinationManager = exportDestinationManager,
                    stagingDir = stagingDir,
                    context = appContext,
                    onPageProgress = { page, total, runningOcr ->
                        _uiState.update {
                            it.copy(
                                progressText = if (runningOcr) UiText.StringResource(R.string.doc_scan_processing_ocr, page, total)
                                else UiText.StringResource(R.string.doc_scan_processing)
                            )
                        }
                    }
                )
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        progressText = null,
                        exportedPdfUri = result.exportedUri,
                        exportedStagedFile = result.stagedFile,
                        exportedDisplayName = result.displayName,
                        ocrModelMissingNotice = result.ocrModelMissing,
                        statusMessage = UiText.StringResource(R.string.doc_scan_saved_snack, result.displayName)
                    )
                }
                if (onCompleteArchive != null) onCompleteArchive(result.stagedFile, result.displayName)
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false, progressText = null, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun exportScansToDocx(outputBaseName: String, ocrScript: OcrScript) =
        exportHelper.exportOfficeDigitized(outputBaseName, ocrScript, asXlsx = false)
    fun exportScansToXlsx(outputBaseName: String, ocrScript: OcrScript) =
        exportHelper.exportOfficeDigitized(outputBaseName, ocrScript, asXlsx = true)
    fun exportWatermarkedScannedPdf(watermark: PdfTiledWatermarkConfig, numbering: PdfPageAndBatesConfig, outputBaseName: String) =
        exportHelper.exportWatermarkedScannedPdf(watermark, numbering, outputBaseName)
    fun exportScansToPptx(outputBaseName: String, ocrScript: OcrScript) =
        exportHelper.exportScansToPptx(outputBaseName, ocrScript)
    fun exportScansToLongImage(widthCap: LongImageWidthCap, format: LongImageFormat, includeDivider: Boolean, outputBaseName: String) =
        exportHelper.exportScansToLongImage(widthCap, format, includeDivider, outputBaseName)

    fun printScannedPages(activityContext: Context): Boolean {
        val state = _uiState.value
        if (state.pages.isEmpty()) return false
        return SuitePrintLauncher.printScannedPages(
            context = activityContext,
            jobName = state.documentTitle.ifBlank { "Scanned Document" },
            pages = state.pages.map { it.toInput(state) }
        )
    }

    fun clearStatusMessage() = _uiState.update { it.copy(statusMessage = null) }
    fun showError(uiText: UiText) = _uiState.update { it.copy(statusMessage = uiText) }

    private fun mutateActivePage(switchToPreview: Boolean = false, transform: (ScannedPageDraft) -> ScannedPageDraft) {
        _uiState.update { state ->
            val idx = state.activePageIndex
            val page = state.pages.getOrNull(idx) ?: return@update state
            val list = state.pages.toMutableList()
            list[idx] = transform(page)
            state.copy(
                pages = list,
                canvasEditMode = if (switchToPreview) ScannerCanvasEditMode.PREVIEW else state.canvasEditMode
            )
        }
    }

    private fun refreshPreviewIfNeeded() {
        val state = _uiState.value
        val page = state.activePage ?: run {
            val old = state.previewBitmap
            _uiState.update { it.copy(previewBitmap = null) }
            if (old != null && !old.isRecycled) old.recycle()
            return
        }
        if (state.canvasEditMode != ScannerCanvasEditMode.PREVIEW) return
        viewModelScope.launch(Dispatchers.Default) {
            val bmp = DocumentScannerPdfExporter.renderProcessedPageBitmapAsync(page.toInput(state), localAiImageEngine, 1200)
            val old = _uiState.value.previewBitmap
            _uiState.update { it.copy(previewBitmap = bmp) }
            if (old != null && old !== bmp && !old.isRecycled) old.recycle()
        }
    }

    private suspend fun detectQuadForBitmap(bitmap: Bitmap): DocumentQuad = exportHelper.detectQuadForBitmap(bitmap)

    override fun onCleared() {
        photoScanCoordinator?.close()
        val state = _uiState.value
        state.previewBitmap?.let { if (!it.isRecycled) it.recycle() }
        state.pages.forEach { if (!it.sourceBitmap.isRecycled) it.sourceBitmap.recycle() }
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            exportDestinationManager: ExportDestinationManager,
            localAiImageEngine: LocalAiImageEngine?,
            mediaStoreRepository: MediaStoreRepository? = null,
            mediaTagDao: MediaTagDao? = null,
            editConversionRegistry: UnifiedEditConversionRegistry? = null,
            settingsPreferences: AppSettingsPreferences? = null,
            folderSyncDao: FolderSyncDao? = null,
            privacyLockManager: PrivacyLockManager? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                DocumentScannerViewModel(
                    appContext = context.applicationContext,
                    exportDestinationManager = exportDestinationManager,
                    localAiImageEngine = localAiImageEngine,
                    mediaStoreRepository = mediaStoreRepository,
                    mediaTagDao = mediaTagDao,
                    editConversionRegistry = editConversionRegistry,
                    settingsPreferences = settingsPreferences,
                    folderSyncDao = folderSyncDao,
                    privacyLockManager = privacyLockManager
                ) as T
        }
    }
}
