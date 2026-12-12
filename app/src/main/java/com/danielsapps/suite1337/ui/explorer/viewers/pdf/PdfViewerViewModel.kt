package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.ModelRequiredException
import com.danielsapps.suite1337.core.ai.local.OcrRecognitionResult
import com.danielsapps.suite1337.core.ai.local.OcrScript
import com.danielsapps.suite1337.core.ai.local.OcrTableGrid
import com.danielsapps.suite1337.core.ai.local.TableOcrExporter
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.ScannedPdfPreOcrAndSyncManager
import com.danielsapps.suite1337.core.documents.pdf.PdfAcroFormField
import com.danielsapps.suite1337.core.documents.pdf.PdfBoxProEngine
import com.danielsapps.suite1337.core.documents.pdf.PdfColorTheme
import com.danielsapps.suite1337.core.documents.pdf.PdfDocumentSession
import com.danielsapps.suite1337.core.documents.pdf.PdfEncryptionCipher
import com.danielsapps.suite1337.core.documents.pdf.PdfGotoLink
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.documents.pdf.PdfOutlineNode
import com.danielsapps.suite1337.core.documents.pdf.PdfPageEditSpec
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSize
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.documents.pdf.PdfPasswordRequiredException
import com.danielsapps.suite1337.core.documents.pdf.PdfSearchMatch
import com.danielsapps.suite1337.core.documents.pdf.PdfSignatureVerification
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.pdf.toolkit.DocumentTranslationCoordinator
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageFormat
import com.danielsapps.suite1337.core.pdf.toolkit.LongImageWidthCap
import com.danielsapps.suite1337.core.pdf.toolkit.PdfPageAndBatesConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.core.pdf.toolkit.SuitePrintLauncher
import com.danielsapps.suite1337.core.pdf.security.PdfRedactionArea
import com.danielsapps.suite1337.core.pdf.security.PdfRedactionRequest
import com.danielsapps.suite1337.core.pdf.security.PdfSignaturePlacement
import com.danielsapps.suite1337.core.pdf.security.PdfSignatureStampVault
import com.danielsapps.suite1337.core.pdf.security.PdfTrueRedactionEngine
import com.danielsapps.suite1337.core.pdf.security.PdfVectorSignatureAndUnlockEngine
import com.danielsapps.suite1337.core.pdf.security.SavedPdfSignatureStamp
import com.danielsapps.suite1337.core.security.SecretVault
import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.PdfOcrPageCacheStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets

data class PdfViewerUiState(
    val hasDocument: Boolean = false,
    val isLoading: Boolean = false,
    val displayName: String = "",
    val documentKey: String = "",
    val pageCount: Int = 0,
    val currentPageIndex: Int = 0,
    val currentPageBitmap: Bitmap? = null,
    val currentPageSize: PdfPageSize = PdfPageSize(595, 842),
    val currentTileBitmap: Bitmap? = null,
    val currentTileNormRect: PdfNormRect? = null,
    val colorTheme: PdfColorTheme = PdfColorTheme.ORIGINAL,
    val outline: List<PdfOutlineNode> = emptyList(),
    val bookmarks: List<AudiobookBookmarkEntity> = emptyList(),
    val gotoLinks: List<PdfGotoLink> = emptyList(),
    val isSearchOpen: Boolean = false,
    val searchQuery: String = "",
    val isSearching: Boolean = false,
    val searchMatches: List<PdfSearchMatch> = emptyList(),
    val activeMatchIndex: Int = 0,
    val isNativeTextApiAvailable: Boolean = false,
    val isSelectionMode: Boolean = false,
    val selectionStartPoint: Pair<Float, Float>? = null,
    val selectionRects: List<PdfNormRect> = emptyList(),
    val selectedText: String = "",
    val isOcrRunning: Boolean = false,
    val selectedOcrScript: OcrScript = OcrScript.ENGLISH,
    val ocrResult: OcrRecognitionResult? = null,
    val ocrTableGrid: OcrTableGrid? = null,
    val ocrModelMissing: Boolean = false,
    val needsPassword: Boolean = false,
    val wrongPasswordAttempt: Boolean = false,
    val errorText: UiText? = null,
    val statusMessage: UiText? = null,
    val lastExportedUri: Uri? = null,
    val isToolkitBusy: Boolean = false,
    val toolkitEdits: List<PdfPageEditSpec> = emptyList(),
    val toolkitThumbnails: Map<Int, Bitmap> = emptyMap(),
    val mergeQueueUris: List<Uri> = emptyList(),
    val imagesToPdfUris: List<Uri> = emptyList(),
    val acroFormFields: List<PdfAcroFormField> = emptyList(),
    val signatureVerifications: List<PdfSignatureVerification> = emptyList(),
    val extractedImageCount: Int? = null,
    val savedSignatures: List<SavedPdfSignatureStamp> = emptyList(),
    val redactionAreas: List<PdfRedactionArea> = emptyList(),
    val redactionMatchCount: Int? = null,
    val isRedactionBoxMode: Boolean = false
)

class PdfViewerViewModel(
    private val appContext: Context,
    mountRegistry: MountRegistry,
    private val playbackProgressStore: PlaybackProgressStore,
    exportDestinationManager: ExportDestinationManager,
    private val settingsPreferences: AppSettingsPreferences,
    private val localAiImageEngine: LocalAiImageEngine?,
    ocrCacheStore: PdfOcrPageCacheStore? = null,
    preOcrAndSyncManager: ScannedPdfPreOcrAndSyncManager? = null,
    translationCoordinator: DocumentTranslationCoordinator? = null,
    editConversionRegistry: UnifiedEditConversionRegistry? = null,
    secretVault: SecretVault? = null
) : ViewModel() {

    private val session = PdfDocumentSession(appContext, mountRegistry)
    private val signatureVault: PdfSignatureStampVault? = secretVault?.let(::PdfSignatureStampVault)

    private val _uiState = MutableStateFlow(
        PdfViewerUiState(
            colorTheme = PdfColorTheme.fromStored(settingsPreferences.settingsState.value.pdfColorTheme),
            isNativeTextApiAvailable = session.isNativeTextApiAvailable
        )
    )
    val uiState: StateFlow<PdfViewerUiState> = _uiState.asStateFlow()

    private var activeMountId: String? = null
    private var activePath: String? = null
    private var activeUri: Uri? = null
    private var activeName: String? = null
    private var sessionPassword: CharArray? = null
    private var bookmarksJob: Job? = null
    private var tileJob: Job? = null
    private var searchJob: Job? = null
    private var renderJob: Job? = null

    private val proToolkitOps = PdfViewerProToolkitOps(
        appContext = appContext,
        scope = viewModelScope,
        session = session,
        uiState = _uiState,
        exportDestinationManager = exportDestinationManager,
        localAiImageEngine = localAiImageEngine,
        activeUriProvider = { activeUri },
        sessionPasswordProvider = { sessionPassword }
    )

    private val extendedOps = PdfViewerExtendedOps(
        appContext = appContext,
        scope = viewModelScope,
        session = session,
        uiState = _uiState,
        proToolkitOps = proToolkitOps,
        exportDestinationManager = exportDestinationManager,
        localAiImageEngine = localAiImageEngine,
        ocrCacheStore = ocrCacheStore,
        preOcrAndSyncManager = preOcrAndSyncManager,
        translationCoordinator = translationCoordinator,
        editConversionRegistry = editConversionRegistry,
        activeMountIdProvider = { activeMountId },
        activePathProvider = { activePath },
        activeUriProvider = { activeUri },
        sessionPasswordProvider = { sessionPassword }
    )

    val readAlongAdapter get() = extendedOps.readAlongAdapter
    val companionDescriptor get() = extendedOps.companionDescriptor
    val isIndexingReadAlongWindow get() = extendedOps.isIndexingReadAlongWindow
    val overlayPreviewBitmap get() = extendedOps.overlayPreviewBitmap
    val isTranslatingOverlay get() = extendedOps.isTranslatingOverlay

    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
            session.onTrimMemory(level, retainBitmap = _uiState.value.currentPageBitmap)
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && !_uiState.value.isToolkitBusy) {
                val thumbs = _uiState.value.toolkitThumbnails.values.toList()
                _uiState.update { it.copy(toolkitThumbnails = emptyMap()) }
                thumbs.forEach { bmp -> if (!bmp.isRecycled) bmp.recycle() }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
            onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }

    init {
        appContext.registerComponentCallbacks(trimCallbacks)
    }

    val currentLocalFile: File?
        get() = session.documentFile

    fun resolveSourceUriForM4b(): Uri? = activeUri ?: currentLocalFile?.let(Uri::fromFile)

    suspend fun extractPageParagraphsForAloud(pageIndex: Int = _uiState.value.currentPageIndex): List<String> {
        if (!session.isOpen || pageIndex !in 0 until session.pageCount) return emptyList()
        val digital = runCatching {
            val bytes = proToolkitOps.readCurrentPdfBytesInRam()
            withContext(Dispatchers.Default) {
                PdfBoxProEngine.extractPageTextAndBoxes(appContext, bytes, pageIndex, sessionPassword)
                    .map { it.text.trim() }
                    .filter { it.isNotEmpty() }
            }
        }.getOrDefault(emptyList())
        if (digital.isNotEmpty()) return digital

        val engine = localAiImageEngine ?: return emptyList()
        return runCatching {
            val bmp = session.renderPage(pageIndex, maxEdgePx = 1600, forPrint = true)
            val ocr = engine.recognizeTextFromBitmap(bitmap = bmp, recycleInput = false).getOrNull()
            ocr?.fullText?.split(Regex("""\r?\n\s*\r?\n"""))
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    fun openDocument(
        mountId: String? = null,
        path: String? = null,
        uri: Uri? = null,
        name: String? = null,
        password: String? = null
    ) {
        if (mountId.isNullOrBlank() && path.isNullOrBlank() && uri == null) return
        activeMountId = mountId
        activePath = path
        activeUri = uri
        activeName = name
        val docKey = buildDocumentKey(mountId, path, uri)

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    hasDocument = true,
                    isLoading = true,
                    errorText = null,
                    needsPassword = false,
                    wrongPasswordAttempt = false,
                    documentKey = docKey,
                    ocrResult = null,
                    ocrModelMissing = false,
                    selectedText = "",
                    selectionRects = emptyList(),
                    searchMatches = emptyList(),
                    activeMatchIndex = 0
                )
            }
            try {
                session.open(mountId = mountId, path = path, uri = uri, fileName = name, password = password)
                sessionPassword?.fill('\u0000')
                sessionPassword = password?.takeIf { it.isNotEmpty() }?.toCharArray()
                val savedProgress = runCatching { playbackProgressStore.getDocumentPageProgress(docKey) }.getOrNull()
                val resumeIdx = (savedProgress?.first ?: 0).coerceIn(0, (session.pageCount - 1).coerceAtLeast(0))

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        displayName = session.displayName,
                        pageCount = session.pageCount,
                        currentPageIndex = resumeIdx,
                        outline = session.outline,
                        isNativeTextApiAvailable = session.isNativeTextApiAvailable,
                        toolkitEdits = List(session.pageCount) { idx -> PdfPageEditSpec(idx) },
                        statusMessage = if (resumeIdx > 0) {
                            UiText.StringResource(R.string.pdf_viewer_resumed_page, resumeIdx + 1)
                        } else null
                    )
                }
                observeBookmarks(docKey)
                loadPage(resumeIdx)
                extendedOps.onDocumentOpened(docKey, session.displayName, session.pageCount, resumeIdx)
            } catch (pwd: PdfPasswordRequiredException) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        needsPassword = true,
                        wrongPasswordAttempt = pwd.wrongPassword,
                        displayName = name ?: uri?.lastPathSegment.orEmpty().ifBlank { "Document.pdf" },
                        errorText = if (pwd.wrongPassword) {
                            UiText.StringResource(R.string.pdf_viewer_err_wrong_password)
                        } else {
                            UiText.StringResource(R.string.pdf_viewer_err_password_required)
                        }
                    )
                }
            } catch (t: Throwable) {
                _uiState.update { it.copy(isLoading = false, errorText = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun submitPassword(password: String) =
        openDocument(activeMountId, activePath, activeUri, activeName, password)

    fun goToPage(pageIndex: Int) {
        if (!session.isOpen || session.pageCount == 0) return
        val clamped = pageIndex.coerceIn(0, session.pageCount - 1)
        if (clamped == _uiState.value.currentPageIndex && _uiState.value.currentPageBitmap != null) return
        loadPage(clamped)
    }

    private fun loadPage(pageIndex: Int) {
        renderJob?.cancel()
        tileJob?.cancel()
        renderJob = viewModelScope.launch {
            runCatching {
                val bmp = session.renderPage(pageIndex, maxEdgePx = 1520)
                val size = session.getPageSize(pageIndex)
                val links = session.getPageGotoLinks(pageIndex)
                _uiState.update {
                    it.copy(
                        currentPageIndex = pageIndex,
                        currentPageBitmap = bmp,
                        currentPageSize = size,
                        currentTileBitmap = null,
                        currentTileNormRect = null,
                        gotoLinks = links,
                        selectionStartPoint = null,
                        selectionRects = emptyList(),
                        selectedText = "",
                        ocrResult = null,
                        ocrModelMissing = false
                    )
                }
                val docKey = _uiState.value.documentKey
                if (docKey.isNotBlank()) {
                    playbackProgressStore.saveDocumentPageProgress(docKey, session.displayName, pageIndex, session.pageCount)
                }
                extendedOps.scheduleReadAlongWindow(pageIndex)
            }.onFailure { err ->
                _uiState.update { it.copy(statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun requestViewportTile(normRect: PdfNormRect, targetWidthPx: Int, targetHeightPx: Int) {
        if (!session.isOpen) return
        val pageIdx = _uiState.value.currentPageIndex
        tileJob?.cancel()
        tileJob = viewModelScope.launch {
            runCatching {
                val tile = session.renderPageTile(
                    pageIndex = pageIdx,
                    normLeft = normRect.left,
                    normTop = normRect.top,
                    normRight = normRect.right,
                    normBottom = normRect.bottom,
                    targetWidthPx = targetWidthPx,
                    targetHeightPx = targetHeightPx
                )
                val previous = _uiState.value.currentTileBitmap
                _uiState.update {
                    if (it.currentPageIndex == pageIdx) {
                        it.copy(currentTileBitmap = tile, currentTileNormRect = normRect)
                    } else {
                        if (!tile.isRecycled) tile.recycle()
                        it
                    }
                }
                if (previous != null && previous !== tile && !previous.isRecycled) previous.recycle()
            }
        }
    }

    fun clearViewportTile() {
        tileJob?.cancel()
        val old = _uiState.value.currentTileBitmap
        _uiState.update { it.copy(currentTileBitmap = null, currentTileNormRect = null) }
        if (old != null && !old.isRecycled) old.recycle()
    }

    fun setColorTheme(theme: PdfColorTheme) {
        _uiState.update { it.copy(colorTheme = theme) }
        viewModelScope.launch { settingsPreferences.setPdfColorTheme(theme.name) }
    }

    fun toggleSearchBar(open: Boolean) {
        _uiState.update {
            it.copy(isSearchOpen = open, searchMatches = if (open) it.searchMatches else emptyList(), activeMatchIndex = 0)
        }
    }

    fun updateSearchQuery(query: String) { _uiState.update { it.copy(searchQuery = query) } }

    fun runSearch() {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty() || !session.isOpen) return
        if (!session.isNativeTextApiAvailable) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_viewer_search_needs_api35)) }
            return
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true) }
            val matches = session.searchTextAllPages(query)
            _uiState.update {
                it.copy(
                    isSearching = false,
                    searchMatches = matches,
                    activeMatchIndex = 0,
                    statusMessage = if (matches.isEmpty()) UiText.StringResource(R.string.pdf_viewer_search_no_matches) else null
                )
            }
            matches.firstOrNull()?.let { first ->
                if (first.pageIndex != _uiState.value.currentPageIndex) loadPage(first.pageIndex)
            }
        }
    }

    fun stepSearchMatch(delta: Int) {
        val matches = _uiState.value.searchMatches
        if (matches.isEmpty()) return
        val next = (_uiState.value.activeMatchIndex + delta + matches.size) % matches.size
        _uiState.update { it.copy(activeMatchIndex = next) }
        val targetPage = matches[next].pageIndex
        if (targetPage != _uiState.value.currentPageIndex) loadPage(targetPage)
    }

    fun setSelectionMode(enabled: Boolean) {
        _uiState.update {
            it.copy(isSelectionMode = enabled, selectionStartPoint = null, selectionRects = emptyList(), selectedText = "")
        }
    }

    fun onSelectionTap(normX: Float, normY: Float) {
        if (!session.isOpen || !session.isNativeTextApiAvailable) return
        val start = _uiState.value.selectionStartPoint
        if (start == null) {
            _uiState.update { it.copy(selectionStartPoint = normX to normY, selectionRects = emptyList(), selectedText = "") }
            return
        }
        val pageIdx = _uiState.value.currentPageIndex
        viewModelScope.launch {
            val result = session.selectTextBetweenNormPoints(pageIdx, start.first, start.second, normX, normY)
            if (result != null) {
                _uiState.update { it.copy(selectionStartPoint = null, selectedText = result.first, selectionRects = result.second) }
            } else {
                _uiState.update {
                    it.copy(
                        selectionStartPoint = null,
                        selectedText = "",
                        selectionRects = emptyList(),
                        statusMessage = UiText.StringResource(R.string.pdf_viewer_text_empty_try_ocr)
                    )
                }
            }
        }
    }

    fun clearSelectedText() {
        _uiState.update { it.copy(selectedText = "", selectionRects = emptyList(), selectionStartPoint = null) }
    }

    fun setOcrScript(script: OcrScript) { _uiState.update { it.copy(selectedOcrScript = script) } }

    fun runOfflineOcrOnCurrentPage(scriptOverride: OcrScript? = null) {
        if (!session.isOpen) return
        val engine = localAiImageEngine ?: run {
            _uiState.update { it.copy(ocrModelMissing = true) }
            return
        }
        val script = scriptOverride ?: _uiState.value.selectedOcrScript
        val pageIdx = _uiState.value.currentPageIndex
        viewModelScope.launch {
            _uiState.update {
                it.copy(selectedOcrScript = script, isOcrRunning = true, ocrModelMissing = false, ocrResult = null, ocrTableGrid = null)
            }
            try {
                val bmp = session.renderPage(pageIdx, maxEdgePx = 1600, forPrint = true)
                engine.recognizeTextFromBitmap(bmp, recycleInput = false, perJobOverrideModelId = script.modelId).fold(
                    onSuccess = { ocr -> _uiState.update { it.copy(isOcrRunning = false, ocrResult = ocr, ocrModelMissing = false) } },
                    onFailure = { err ->
                        val missing = err is ModelRequiredException
                        _uiState.update {
                            it.copy(
                                isOcrRunning = false,
                                ocrModelMissing = missing,
                                statusMessage = if (!missing) UserFriendlyErrorMapper.map(err) else null
                            )
                        }
                    }
                )
            } catch (t: Throwable) {
                _uiState.update { it.copy(isOcrRunning = false, statusMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun runTableOcrOnCurrentPage() {
        if (!session.isOpen) return
        val engine = localAiImageEngine ?: run {
            _uiState.update { it.copy(ocrModelMissing = true) }
            return
        }
        val script = _uiState.value.selectedOcrScript
        val pageIdx = _uiState.value.currentPageIndex
        viewModelScope.launch {
            _uiState.update { it.copy(isOcrRunning = true, ocrModelMissing = false, ocrTableGrid = null) }
            try {
                val bmp = session.renderPage(pageIdx, maxEdgePx = 1600, forPrint = true)
                engine.createTableStructureOcrEngine().recognizeTable(bmp, script = script, recycleInput = false).fold(
                    onSuccess = { grid -> _uiState.update { it.copy(isOcrRunning = false, ocrTableGrid = grid) } },
                    onFailure = { err ->
                        val missing = err is ModelRequiredException
                        _uiState.update {
                            it.copy(
                                isOcrRunning = false,
                                ocrModelMissing = missing,
                                statusMessage = if (!missing) UserFriendlyErrorMapper.map(err) else null
                            )
                        }
                    }
                )
            } catch (t: Throwable) {
                _uiState.update { it.copy(isOcrRunning = false, statusMessage = UserFriendlyErrorMapper.map(t)) }
            }
        }
    }

    fun exportTableOcr(asXlsx: Boolean) {
        val grid = _uiState.value.ocrTableGrid ?: return
        val stem = session.displayName.substringBeforeLast('.').ifBlank { "pdf_table" }
        val pageNum = _uiState.value.currentPageIndex + 1
        val ext = if (asXlsx) "xlsx" else "csv"
        val mime = if (asXlsx) "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" else "text/csv"
        val base = "${stem}_p${pageNum}_table"
        viewModelScope.launch {
            _uiState.update { it.copy(isToolkitBusy = true) }
            runCatching {
                val uri = withContext(Dispatchers.IO) {
                    val bytes = if (asXlsx) TableOcrExporter.toXlsxBytes(grid, sheetName = "Page $pageNum")
                    else TableOcrExporter.toCsv(grid).toByteArray(StandardCharsets.UTF_8)
                    proToolkitOps.exportBytes(bytes, ext, mime, base, tool = "pdf_table_ocr")
                }
                _uiState.update {
                    it.copy(
                        isToolkitBusy = false,
                        lastExportedUri = uri,
                        statusMessage = UiText.StringResource(R.string.pdf_pro_saved_status, "$base.$ext")
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isToolkitBusy = false, statusMessage = UserFriendlyErrorMapper.map(err)) }
            }
        }
    }

    fun dismissOcrSheet() { _uiState.update { it.copy(ocrResult = null, ocrTableGrid = null, ocrModelMissing = false) } }

    private fun observeBookmarks(docKey: String) {
        bookmarksJob?.cancel()
        bookmarksJob = viewModelScope.launch {
            playbackProgressStore.observeBookmarks(docKey).collect { list -> _uiState.update { it.copy(bookmarks = list) } }
        }
    }

    fun addBookmark(label: String) {
        val docKey = _uiState.value.documentKey
        if (docKey.isBlank()) return
        val pageIdx = _uiState.value.currentPageIndex
        viewModelScope.launch {
            val resolvedLabel = label.trim().ifBlank { appContext.getString(R.string.pdf_viewer_bookmark_label, pageIdx + 1) }
            playbackProgressStore.addBookmark(mediaUri = docKey, positionMs = pageIdx.toLong(), label = resolvedLabel)
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_viewer_bookmark_added, pageIdx + 1)) }
        }
    }

    fun deleteBookmark(bookmarkId: Long) {
        viewModelScope.launch {
            playbackProgressStore.deleteBookmark(bookmarkId)
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.pdf_viewer_bookmark_removed)) }
        }
    }

    // Delegated Page Toolkit & Pro PDFBox actions
    fun loadToolkitThumbnails() = proToolkitOps.loadToolkitThumbnails()
    fun rotateToolkitPage(position: Int) = proToolkitOps.rotateToolkitPage(position)
    fun moveToolkitPage(position: Int, delta: Int) = proToolkitOps.moveToolkitPage(position, delta)
    fun deleteToolkitPage(position: Int) = proToolkitOps.deleteToolkitPage(position)
    fun resetToolkitEdits() = proToolkitOps.resetToolkitEdits()
    fun saveToolkitEdits(outputBaseName: String) = proToolkitOps.saveToolkitEdits(outputBaseName)
    fun splitPages(rangeRaw: String, outputBaseName: String) = proToolkitOps.splitPages(rangeRaw, outputBaseName)
    fun exportPagesToImages(allPages: Boolean, dpi: Int, format: ImageOutputFormat) = proToolkitOps.exportPagesToImages(allPages, dpi, format)
    fun addMergeUris(uris: List<Uri>) { _uiState.update { it.copy(mergeQueueUris = (it.mergeQueueUris + uris).distinct()) } }
    fun removeMergeUri(uri: Uri) { _uiState.update { it.copy(mergeQueueUris = it.mergeQueueUris - uri) } }
    fun clearMergeUris() { _uiState.update { it.copy(mergeQueueUris = emptyList()) } }
    fun mergeQueuedPdfs(outputBaseName: String) = proToolkitOps.mergeQueuedPdfs(outputBaseName)
    fun setImagesToPdfSelection(uris: List<Uri>) { _uiState.update { it.copy(imagesToPdfUris = uris) } }
    fun convertImagesToPdf(preset: PdfPageSizePreset, embedOcr: Boolean, outputBaseName: String) = proToolkitOps.convertImagesToPdf(preset, embedOcr, outputBaseName)
    fun loadAcroFormFields() = proToolkitOps.loadAcroFormFields()
    fun saveFilledAcroForm(textValues: Map<String, String>, checkValues: Map<String, Boolean>, flatten: Boolean = false, outputBaseName: String) =
        proToolkitOps.saveFilledAcroForm(textValues, checkValues, flatten, outputBaseName)
    fun saveUpdatedOutline(nodes: List<PdfOutlineNode>, outputBaseName: String) = proToolkitOps.saveUpdatedOutline(nodes, outputBaseName)
    fun saveEncryptedPdf(userPassword: CharArray, ownerPassword: CharArray?, cipher: PdfEncryptionCipher, outputBaseName: String) = proToolkitOps.saveEncryptedPdf(userPassword, ownerPassword, cipher, outputBaseName)
    fun saveUnlockedPdf(currentPassword: CharArray, outputBaseName: String) = proToolkitOps.saveUnlockedPdf(currentPassword, outputBaseName)
    fun extractEmbeddedImages() = proToolkitOps.extractEmbeddedImages()
    fun verifyPdfSignatures() = proToolkitOps.verifyPdfSignatures()
    fun signPdfWithPkcs12(pkcs12Uri: Uri, keystorePassword: CharArray, reason: String, location: String, outputBaseName: String) = proToolkitOps.signPdfWithPkcs12(pkcs12Uri, keystorePassword, reason, location, outputBaseName)
    fun exportPdfA2b(title: String, author: String, outputBaseName: String) = proToolkitOps.exportPdfA2b(title, author, outputBaseName)

    fun loadSavedSignatures() {
        val vault = signatureVault ?: return
        viewModelScope.launch {
            val list = runCatching { vault.loadAll() }.getOrDefault(emptyList())
            _uiState.update { it.copy(savedSignatures = list) }
        }
    }

    fun saveSignatureToVault(item: SavedPdfSignatureStamp) {
        val vault = signatureVault ?: return
        viewModelScope.launch {
            val list = runCatching { vault.save(item) }.getOrDefault(emptyList())
            _uiState.update { it.copy(savedSignatures = list) }
        }
    }

    fun deleteSignatureFromVault(id: String) {
        val vault = signatureVault ?: return
        viewModelScope.launch {
            val list = runCatching { vault.delete(id) }.getOrDefault(emptyList())
            _uiState.update { it.copy(savedSignatures = list) }
        }
    }

    fun placeWetInkSignature(
        item: SavedPdfSignatureStamp,
        pageIndex: Int,
        boundsNorm: PdfNormRect,
        flatten: Boolean,
        outputBaseName: String
    ) = proToolkitOps.placeWetInkSignature(item, pageIndex, boundsNorm, flatten, outputBaseName)

    fun setRedactionBoxMode(enabled: Boolean) { _uiState.update { it.copy(isRedactionBoxMode = enabled) } }
    fun addRedactionBoxOnCurrentPage(boundsNorm: PdfNormRect) {
        val pageIdx = _uiState.value.currentPageIndex
        _uiState.update { it.copy(redactionAreas = it.redactionAreas + PdfRedactionArea(pageIdx, boundsNorm)) }
    }
    fun clearRedactionBoxes() { _uiState.update { it.copy(redactionAreas = emptyList(), redactionMatchCount = null) } }

    fun previewRedactionMatches(terms: List<String>, regexes: List<String>) =
        proToolkitOps.previewRedactionMatches(terms, regexes)

    fun applyTrueRedaction(terms: List<String>, regexes: List<String>, scrubMeta: Boolean, outputBaseName: String) =
        proToolkitOps.applyTrueRedaction(terms, regexes, scrubMeta, outputBaseName)

    // Delegated Read-Along & CamScanner-parity operations
    fun setReadAlongUpdateCallback(cb: (() -> Unit)?) = extendedOps.setReadAlongUpdateCallback(cb)
    fun enqueuePreOcrAndSyncEntirePdf() = extendedOps.enqueuePreOcrAndSyncEntirePdf()
    fun applyWatermarkAndBates(wm: PdfTiledWatermarkConfig, num: PdfPageAndBatesConfig, range: String, name: String) =
        extendedOps.applyWatermarkAndBates(wm, num, range, name)
    fun exportEditablePptx(outputBaseName: String, ocrScript: OcrScript) = extendedOps.exportEditablePptx(outputBaseName, ocrScript)
    fun exportEditableDocx(outputBaseName: String, ocrScript: OcrScript) = extendedOps.exportEditableDocx(outputBaseName, ocrScript)
    fun exportEditableXlsx(outputBaseName: String, ocrScript: OcrScript) = extendedOps.exportEditableXlsx(outputBaseName, ocrScript)
    fun exportLongImage(range: String, widthCap: LongImageWidthCap, format: LongImageFormat, divider: Boolean, name: String) =
        extendedOps.exportLongImage(range, widthCap, format, divider, name)
    fun generateOverlayTranslatedPreview(target: AiExecutionTarget, languageLabel: String) =
        extendedOps.generateOverlayTranslatedPreview(target, languageLabel)
    fun exportOverlayTranslation(asPdf: Boolean, outputBaseName: String) = extendedOps.exportOverlayTranslation(asPdf, outputBaseName)
    fun clearOverlayPreview() = extendedOps.clearOverlayPreview()
    fun printCurrentPdf(activityContext: Context): Boolean =
        SuitePrintLauncher.printPdfSession(activityContext, _uiState.value.displayName.ifBlank { "Document.pdf" }, session, activeUri) { sessionPassword }

    fun clearStatusMessage() { _uiState.update { it.copy(statusMessage = null) } }

    override fun onCleared() {
        runCatching { appContext.unregisterComponentCallbacks(trimCallbacks) }
        sessionPassword?.fill('\u0000')
        sessionPassword = null
        tileJob?.cancel()
        renderJob?.cancel()
        searchJob?.cancel()
        bookmarksJob?.cancel()
        val oldTile = _uiState.value.currentTileBitmap
        if (oldTile != null && !oldTile.isRecycled) oldTile.recycle()
        extendedOps.dispose()
        session.close()
        super.onCleared()
    }

    private fun buildDocumentKey(mountId: String?, path: String?, uri: Uri?): String = when {
        !mountId.isNullOrBlank() && !path.isNullOrBlank() -> "pdf:$mountId:$path"
        uri != null -> "pdf:$uri"
        else -> "pdf:unknown"
    }

    companion object {
        fun factory(
            context: Context,
            mountRegistry: MountRegistry,
            playbackProgressStore: PlaybackProgressStore,
            exportDestinationManager: ExportDestinationManager,
            settingsPreferences: AppSettingsPreferences,
            localAiImageEngine: LocalAiImageEngine?,
            ocrCacheStore: PdfOcrPageCacheStore? = null,
            preOcrAndSyncManager: ScannedPdfPreOcrAndSyncManager? = null,
            translationCoordinator: DocumentTranslationCoordinator? = null,
            editConversionRegistry: UnifiedEditConversionRegistry? = null,
            secretVault: SecretVault? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return PdfViewerViewModel(
                    appContext = context.applicationContext,
                    mountRegistry = mountRegistry,
                    playbackProgressStore = playbackProgressStore,
                    exportDestinationManager = exportDestinationManager,
                    settingsPreferences = settingsPreferences,
                    localAiImageEngine = localAiImageEngine,
                    ocrCacheStore = ocrCacheStore,
                    preOcrAndSyncManager = preOcrAndSyncManager,
                    translationCoordinator = translationCoordinator,
                    editConversionRegistry = editConversionRegistry,
                    secretVault = secretVault
                ) as T
            }
        }
    }
}
