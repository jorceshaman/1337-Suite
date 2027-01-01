package com.danielsapps.suite1337.ui.explorer.viewers.pdf

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.HideSource
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Transform
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.tts.EbookToM4bGenerator
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudController
import com.danielsapps.suite1337.core.ai.local.tts.LiveReaderAloudState
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.audiobook.readalong.HighlightTarget
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSyncController
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongUiState
import com.danielsapps.suite1337.core.audiobook.readalong.pdf.PdfViewportTransformMath
import com.danielsapps.suite1337.core.conversion.ConversionSourceRef
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.documents.pdf.PdfColorTheme
import com.danielsapps.suite1337.core.documents.pdf.PdfNormRect
import com.danielsapps.suite1337.core.player.FolderAudioSessionController
import com.danielsapps.suite1337.core.player.FolderAudioSessionState
import com.danielsapps.suite1337.ui.books.GenerateNeuralM4bSheet
import com.danielsapps.suite1337.ui.books.NeuralAloudControlBar
import com.danielsapps.suite1337.ui.components.AppTopBar
import com.danielsapps.suite1337.ui.components.SuiteSlider
import com.danielsapps.suite1337.ui.conversion.LocalAppSettingsSnapshot
import com.danielsapps.suite1337.ui.conversion.LocalFormatConversionLauncher
import com.danielsapps.suite1337.ui.explorer.viewers.epub.IdleMatchingAudiobookBanner
import com.danielsapps.suite1337.ui.viewer.ViewerGestureEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

@Composable
fun PdfViewerScreen(
    viewModel: PdfViewerViewModel,
    initialMountId: String? = null,
    initialPath: String? = null,
    initialUri: Uri? = null,
    initialName: String? = null,
    initialMode: String? = null,
    isPaperlessConfigured: Boolean = false,
    liveReaderAloudController: LiveReaderAloudController? = null,
    ebookToM4bGenerator: EbookToM4bGenerator? = null,
    readAlongSyncController: ReadAlongSyncController? = null,
    folderAudioSessionController: FolderAudioSessionController? = null,
    aiVisionAndCloudCoordinator: AiVisionAndCloudCoordinator? = null,
    aiTextAssistantEngine: com.danielsapps.suite1337.core.ai.providers.AiTextAssistantEngine? = null,
    onOpenScanner: () -> Unit = {},
    onOpenOcrModelManager: () -> Unit = {},
    onOpenTtsModelManager: () -> Unit = {},
    onArchiveToPaperless: ((File, String) -> Unit)? = null,
    onOpenExportedUri: (Uri) -> Unit = {},
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val aloudState by (liveReaderAloudController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(LiveReaderAloudState()) })
    val isAloudForThisDoc = aloudState.isActive && aloudState.documentUri == state.documentKey
    val readAlongAdapter by viewModel.readAlongAdapter.collectAsStateWithLifecycle()
    val companionDesc by viewModel.companionDescriptor.collectAsStateWithLifecycle()
    val isIndexingWindow by viewModel.isIndexingReadAlongWindow.collectAsStateWithLifecycle()
    val overlayPreviewBmp by viewModel.overlayPreviewBitmap.collectAsStateWithLifecycle()
    val isTranslatingOverlay by viewModel.isTranslatingOverlay.collectAsStateWithLifecycle()
    val readAlongState by (readAlongSyncController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(ReadAlongUiState()) })
    val audioSession by (folderAudioSessionController?.state?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(FolderAudioSessionState()) })
    val lifecycleOwner = LocalLifecycleOwner.current
    var availableAiTargets by remember { mutableStateOf<List<AiExecutionTarget>>(emptyList()) }
    var showDocAiSheet by remember { mutableStateOf(false) }

    PdfReadAlongVisibilityEffect(context, lifecycleOwner, readAlongSyncController)
    LaunchedEffect(readAlongSyncController) {
        viewModel.setReadAlongUpdateCallback { readAlongSyncController?.notifyAdapterSegmentsUpdated() }
    }
    LaunchedEffect(readAlongAdapter, companionDesc, readAlongSyncController) {
        val adapter = readAlongAdapter ?: return@LaunchedEffect
        val comp = companionDesc ?: return@LaunchedEffect
        readAlongSyncController?.startObservingAudio()
        readAlongSyncController?.bindOpenedReaderDocument(comp, adapter)
    }
    LaunchedEffect(audioSession.hasActiveSession, companionDesc, state.displayName, readAlongSyncController) {
        val comp = companionDesc ?: return@LaunchedEffect
        if (!audioSession.hasActiveSession) {
            readAlongSyncController?.findIdleMatchingAudiobook(comp.uriOrPath, state.displayName, comp.mountId, comp.path)
        }
    }
    LaunchedEffect(readAlongState.activeHighlight, audioSession.isPlaying, readAlongState.autoScrollPausedByUser, state.currentPageIndex, isAloudForThisDoc) {
        if (isAloudForThisDoc || !audioSession.isPlaying || readAlongState.autoScrollPausedByUser) return@LaunchedEffect
        val pdfTarget = readAlongState.activeHighlight?.target as? HighlightTarget.PdfPageBounds ?: return@LaunchedEffect
        if (pdfTarget.pageIndex != state.currentPageIndex && pdfTarget.pageIndex in 0 until state.pageCount) {
            viewModel.goToPage(pdfTarget.pageIndex)
        }
    }
    LaunchedEffect(aiVisionAndCloudCoordinator) {
        if (aiVisionAndCloudCoordinator != null) {
            availableAiTargets = runCatching { aiVisionAndCloudCoordinator.getAvailableTargets() }.getOrDefault(emptyList())
        }
    }

    var showOverflow by remember { mutableStateOf(false) }
    var showOutlineSheet by remember { mutableStateOf(false) }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showToolkitSheet by remember { mutableStateOf(false) }
    var showProToolsSheet by remember { mutableStateOf(false) }
    var showWetInkSheet by remember { mutableStateOf(false) }
    var showRedactionSheet by remember { mutableStateOf(false) }
    var showWatermarkSheet by remember { mutableStateOf(false) }
    var showPptxLongSheet by remember { mutableStateOf(false) }
    var showOverlayTranslateSheet by remember { mutableStateOf(false) }
    var toolkitInitialTab by remember { mutableStateOf(PdfToolkitTab.ORGANIZE) }
    var showGotoDialog by remember { mutableStateOf(false) }
    var showBookmarkDialog by remember { mutableStateOf(false) }
    var showGenerateM4bSheet by remember { mutableStateOf(false) }
    var isTtsModelAvailable by remember { mutableStateOf(true) }
    var pendingAutoAdvancePage by remember { mutableStateOf<Int?>(null) }
    var passwordDraft by remember { mutableStateOf("") }
    var gotoDraft by remember { mutableStateOf("") }
    var bookmarkLabelDraft by remember { mutableStateOf("") }

    var zoomScale by remember(state.currentPageIndex, state.documentKey) { mutableFloatStateOf(1f) }
    var panOffset by remember(state.currentPageIndex, state.documentKey) { mutableStateOf(Offset.Zero) }

    val openPdfLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.openDocument(uri = uri, name = uri.lastPathSegment?.substringAfterLast('/'))
    }

    LaunchedEffect(initialMountId, initialPath, initialUri, initialName) {
        if (!initialMountId.isNullOrBlank() || !initialPath.isNullOrBlank() || initialUri != null) {
            viewModel.openDocument(initialMountId, initialPath, initialUri, initialName)
        }
    }
    LaunchedEffect(initialMode) {
        when (initialMode?.uppercase()) {
            "IMAGES_TO_PDF" -> { toolkitInitialTab = PdfToolkitTab.IMAGES_TO_PDF; showToolkitSheet = true }
            "MERGE" -> { toolkitInitialTab = PdfToolkitTab.MERGE; showToolkitSheet = true }
        }
    }
    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }
    LaunchedEffect(pendingAutoAdvancePage, state.currentPageIndex, state.currentPageBitmap) {
        val target = pendingAutoAdvancePage ?: return@LaunchedEffect
        if (state.currentPageIndex == target && state.currentPageBitmap != null) {
            pendingAutoAdvancePage = null
            delay(150L)
            val paragraphs = viewModel.extractPageParagraphsForAloud(target)
            if (paragraphs.isNotEmpty()) {
                liveReaderAloudController?.startNarration(
                    documentUri = state.documentKey,
                    documentTitle = state.displayName,
                    chapterOrPageIndex = target,
                    paragraphs = paragraphs,
                    onSectionFinished = { done ->
                        if (done + 1 < state.pageCount) {
                            pendingAutoAdvancePage = done + 1
                            viewModel.goToPage(done + 1)
                        }
                    }
                )
            }
        }
    }
    LaunchedEffect(zoomScale, panOffset, state.currentPageIndex, state.hasDocument) {
        if (!state.hasDocument || zoomScale <= 1.5f) {
            viewModel.clearViewportTile()
            return@LaunchedEffect
        }
        delay(180L)
        val halfW = (0.5f / zoomScale).coerceIn(0.05f, 0.5f)
        val halfH = (0.5f / zoomScale).coerceIn(0.05f, 0.5f)
        val cx = (0.5f + (-panOffset.x / (zoomScale * 1000f)).coerceIn(-0.45f, 0.45f)).coerceIn(halfW, 1f - halfW)
        val cy = (0.5f + (-panOffset.y / (zoomScale * 1400f)).coerceIn(-0.45f, 0.45f)).coerceIn(halfH, 1f - halfH)
        viewModel.requestViewportTile(
            PdfNormRect((cx - halfW).coerceIn(0f, 1f), (cy - halfH).coerceIn(0f, 1f), (cx + halfW).coerceIn(0f, 1f), (cy + halfH).coerceIn(0f, 1f)),
            targetWidthPx = 1280,
            targetHeightPx = 1600
        )
    }

    val isCurrentPageBookmarked = remember(state.bookmarks, state.currentPageIndex) {
        state.bookmarks.any { it.positionMs.toInt() == state.currentPageIndex }
    }
    val pageBgColor = when (state.colorTheme) {
        PdfColorTheme.ORIGINAL -> MaterialTheme.colorScheme.surfaceContainerLow
        PdfColorTheme.SEPIA -> Color(0xFFF4ECD8)
        PdfColorTheme.NIGHT_DARK -> Color(0xFF141414)
        PdfColorTheme.AMOLED -> Color.Black
    }
    val colorFilter = remember(state.colorTheme) { buildPdfColorFilter(state.colorTheme) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AppTopBar(
                title = if (state.hasDocument && state.displayName.isNotBlank()) state.displayName else stringResource(R.string.pdf_viewer_title),
                subtitle = if (state.hasDocument && state.pageCount > 0) stringResource(R.string.pdf_viewer_page_indicator, state.currentPageIndex + 1, state.pageCount) else null,
                onBack = onBack,
                actions = {
                    if (state.hasDocument) {
                        IconButton(onClick = { viewModel.toggleSearchBar(!state.isSearchOpen) }) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.pdf_viewer_cd_search))
                        }
                        IconButton(onClick = { showOutlineSheet = true }) {
                            Icon(Icons.AutoMirrored.Rounded.FormatListBulleted, contentDescription = stringResource(R.string.pdf_viewer_cd_outline))
                        }
                        IconButton(onClick = {
                            if (isCurrentPageBookmarked) {
                                state.bookmarks.firstOrNull { it.positionMs.toInt() == state.currentPageIndex }?.let { viewModel.deleteBookmark(it.id) }
                            } else { bookmarkLabelDraft = ""; showBookmarkDialog = true }
                        }) {
                            Icon(
                                imageVector = if (isCurrentPageBookmarked) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
                                contentDescription = stringResource(if (isCurrentPageBookmarked) R.string.pdf_viewer_cd_bookmark_remove else R.string.pdf_viewer_cd_bookmark_add)
                            )
                        }
                        Box {
                            IconButton(onClick = { showOverflow = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.pdf_viewer_cd_more))
                            }
                            DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                                if (liveReaderAloudController != null && !state.needsPassword && state.pageCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.RecordVoiceOver, contentDescription = null) },
                                        text = { Text(stringResource(R.string.reader_aloud_menu_item)) },
                                        onClick = {
                                            showOverflow = false
                                            scope.launch {
                                                val paras = viewModel.extractPageParagraphsForAloud(state.currentPageIndex)
                                                if (paras.isEmpty()) {
                                                    snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_no_text_error))
                                                } else {
                                                    liveReaderAloudController.startNarration(
                                                        documentUri = state.documentKey,
                                                        documentTitle = state.displayName,
                                                        chapterOrPageIndex = state.currentPageIndex,
                                                        paragraphs = paras,
                                                        onSectionFinished = { done ->
                                                            if (done + 1 < state.pageCount) {
                                                                pendingAutoAdvancePage = done + 1
                                                                viewModel.goToPage(done + 1)
                                                            }
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    )
                                }
                                if (ebookToM4bGenerator != null && !state.needsPassword && state.pageCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Headphones, contentDescription = null) },
                                        text = { Text(stringResource(R.string.reader_aloud_generate_m4b_menu)) },
                                        onClick = {
                                            showOverflow = false
                                            scope.launch {
                                                isTtsModelAvailable = liveReaderAloudController?.refreshModelAvailability() ?: true
                                                showGenerateM4bSheet = true
                                            }
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_cd_toolkit)) },
                                    onClick = { showOverflow = false; toolkitInitialTab = PdfToolkitTab.ORGANIZE; showToolkitSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.PictureAsPdf, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_pro_menu_title)) },
                                    onClick = { showOverflow = false; showProToolsSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Draw, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_wet_ink_menu_item)) },
                                    onClick = { showOverflow = false; viewModel.loadSavedSignatures(); showWetInkSheet = true }
                                )
                                if (aiTextAssistantEngine != null && !state.needsPassword && state.pageCount > 0) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.TextFields, contentDescription = null) },
                                        text = { Text(stringResource(R.string.doc_ai_menu_item)) },
                                        onClick = { showOverflow = false; showDocAiSheet = true }
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.HideSource, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_redact_menu_item)) },
                                    onClick = { showOverflow = false; showRedactionSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.VerifiedUser, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_wm_menu_item)) },
                                    onClick = { showOverflow = false; showWatermarkSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Slideshow, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_pptx_long_menu_item)) },
                                    onClick = { showOverflow = false; showPptxLongSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Translate, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_overlay_menu_item)) },
                                    onClick = { showOverflow = false; showOverlayTranslateSheet = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Print, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_print_menu_item)) },
                                    onClick = {
                                        showOverflow = false
                                        markTransientLaunch()
                                        viewModel.printCurrentPdf(context)
                                    }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.TextFields, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_run_ocr_btn)) },
                                    onClick = { showOverflow = false; viewModel.runOfflineOcrOnCurrentPage() }
                                )
                                if (state.isNativeTextApiAvailable) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.SelectAll, contentDescription = null) },
                                        text = { Text(stringResource(if (state.isSelectionMode) R.string.pdf_viewer_action_done_select else R.string.pdf_viewer_action_select_text)) },
                                        onClick = { showOverflow = false; viewModel.setSelectionMode(!state.isSelectionMode) }
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Contrast, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_cd_theme)) },
                                    onClick = { showOverflow = false; showThemeDialog = true }
                                )
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_action_scan_doc)) },
                                    onClick = { showOverflow = false; onOpenScanner() }
                                )
                                if (isPaperlessConfigured && onArchiveToPaperless != null) {
                                    viewModel.currentLocalFile?.let { file ->
                                        DropdownMenuItem(
                                            leadingIcon = { Icon(Icons.Rounded.CloudUpload, contentDescription = null) },
                                            text = { Text(stringResource(R.string.pdf_viewer_cd_archive_paperless)) },
                                            onClick = { showOverflow = false; onArchiveToPaperless(file, state.displayName) }
                                        )
                                    }
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_action_open_pdf)) },
                                    onClick = { showOverflow = false; markTransientLaunch(); openPdfLauncher.launch(arrayOf("application/pdf")) }
                                )
                                val conversionLauncher = LocalFormatConversionLauncher.current
                                val appSettings = LocalAppSettingsSnapshot.current
                                val pdfSourceRef = remember(initialMountId, initialPath, initialUri, state.displayName, viewModel.currentLocalFile) {
                                    val localFile = viewModel.currentLocalFile
                                    ConversionSourceRef(
                                        mountId = initialMountId,
                                        path = initialPath ?: localFile?.absolutePath,
                                        uriString = (initialUri ?: localFile?.let(Uri::fromFile))?.toString().orEmpty(),
                                        displayName = state.displayName.ifBlank { "document.pdf" },
                                        mimeType = "application/pdf",
                                        sizeBytes = localFile?.length() ?: 0L
                                    )
                                }
                                if (conversionLauncher != null && pdfSourceRef.uriString.isNotBlank() && FormatConversionRegistry.canConvert(listOf(pdfSourceRef), appSettings)) {
                                    DropdownMenuItem(
                                        leadingIcon = { Icon(Icons.Rounded.Transform, contentDescription = null) },
                                        text = { Text(stringResource(R.string.conversion_action_convert_format)) },
                                        onClick = { showOverflow = false; conversionLauncher(listOf(pdfSourceRef)) }
                                    )
                                }
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                                    text = { Text(stringResource(R.string.pdf_viewer_action_share)) },
                                    onClick = {
                                        showOverflow = false
                                        val targetUri = initialUri ?: viewModel.currentLocalFile?.let(Uri::fromFile)
                                        if (targetUri != null) runCatching {
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = "application/pdf"
                                                putExtra(Intent.EXTRA_STREAM, targetUri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(intent, state.displayName))
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (state.hasDocument && state.pageCount > 0 && !state.needsPassword) {
                Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                    if (isAloudForThisDoc && liveReaderAloudController != null) {
                        NeuralAloudControlBar(
                            state = aloudState,
                            onTogglePlayPause = liveReaderAloudController::togglePlayPause,
                            onPrevSentence = liveReaderAloudController::skipPreviousSentence,
                            onNextSentence = liveReaderAloudController::skipNextSentence,
                            onStop = liveReaderAloudController::stop,
                            onSelectVoice = liveReaderAloudController::selectVoice,
                            onSelectSpeed = liveReaderAloudController::selectSpeed,
                            onOpenTtsModelManager = onOpenTtsModelManager
                        )
                    }
                    Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { if (audioSession.isPlaying) readAlongSyncController?.onUserScrolledManually(); viewModel.goToPage(state.currentPageIndex - 1) }, enabled = state.currentPageIndex > 0) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.pdf_viewer_cd_prev_page))
                            }
                            if (state.pageCount > 1) {
                                SuiteSlider(
                                    value = state.currentPageIndex.toFloat(),
                                    onValueChange = { if (audioSession.isPlaying) readAlongSyncController?.onUserScrolledManually(); viewModel.goToPage(it.roundToInt()) },
                                    valueRange = 0f..(state.pageCount - 1).toFloat(),
                                    steps = (state.pageCount - 2).coerceIn(0, 40),
                                    modifier = Modifier.weight(1f)
                                )
                            } else Spacer(Modifier.weight(1f))
                            TextButton(onClick = { gotoDraft = (state.currentPageIndex + 1).toString(); showGotoDialog = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text("${state.currentPageIndex + 1}/${state.pageCount}")
                            }
                            IconButton(onClick = { if (audioSession.isPlaying) readAlongSyncController?.onUserScrolledManually(); viewModel.goToPage(state.currentPageIndex + 1) }, enabled = state.currentPageIndex < state.pageCount - 1) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = stringResource(R.string.pdf_viewer_cd_next_page))
                            }
                        }
                    }
                }
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).background(pageBgColor)) {
            if (state.isSearchOpen && state.hasDocument) {
                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = state.searchQuery,
                            onValueChange = viewModel::updateSearchQuery,
                            placeholder = { Text(stringResource(R.string.pdf_viewer_search_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { viewModel.runSearch() }),
                            modifier = Modifier.weight(1f)
                        )
                        if (state.isSearching) CircularProgressIndicator(modifier = Modifier.size(20.dp))
                        else if (state.searchMatches.isNotEmpty()) {
                            Text(stringResource(R.string.pdf_viewer_search_matches, state.activeMatchIndex + 1, state.searchMatches.size), style = MaterialTheme.typography.labelSmall)
                            IconButton(onClick = { viewModel.stepSearchMatch(-1) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.pdf_viewer_cd_prev_match)) }
                            IconButton(onClick = { viewModel.stepSearchMatch(1) }) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = stringResource(R.string.pdf_viewer_cd_next_match)) }
                        } else TextButton(onClick = viewModel::runSearch, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pdf_viewer_cd_search)) }
                        IconButton(onClick = { viewModel.toggleSearchBar(false) }) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.pdf_viewer_cd_clear_search)) }
                    }
                }
            }
            if (state.isSelectionMode && state.hasDocument) {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(state.selectedText.ifBlank { stringResource(R.string.pdf_viewer_selection_hint) }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (state.selectedText.isNotBlank()) IconButton(onClick = {
                            copyPdfTextToClipboard(context, state.selectedText)
                            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.pdf_viewer_selection_copied)) }
                        }) { Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.pdf_viewer_action_copy_text)) }
                        TextButton(onClick = { viewModel.setSelectionMode(false) }) { Text(stringResource(R.string.pdf_viewer_action_done_select)) }
                    }
                }
            }
            if (state.isRedactionBoxMode && state.hasDocument) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.pdf_redact_box_hint), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.setRedactionBoxMode(false); showRedactionSheet = true }) { Text(stringResource(R.string.pdf_viewer_action_done_select)) }
                    }
                }
            }
            if (isAloudForThisDoc && aloudState.activeChunk != null) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = aloudState.activeChunk!!.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            } else if (state.hasDocument && !state.needsPassword && readAlongSyncController != null) {
                if (!audioSession.hasActiveSession && readAlongState.idleMatchingAudiobook != null) {
                    IdleMatchingAudiobookBanner(
                        match = readAlongState.idleMatchingAudiobook!!,
                        onPlayMatching = {
                            val m = readAlongState.idleMatchingAudiobook ?: return@IdleMatchingAudiobookBanner
                            com.danielsapps.suite1337.ui.explorer.viewers.epub.playIdleReadAlongMatch(
                                folderAudioSessionController,
                                m
                            )
                        }
                    )
                } else if (audioSession.hasActiveSession) {
                    PdfReadAlongStatusStrip(
                        state = readAlongState,
                        isPlaying = audioSession.isPlaying,
                        isScannedPdf = readAlongAdapter?.hasScannedPages == true,
                        isIndexingWindow = isIndexingWindow,
                        onRecenter = readAlongSyncController::recenterOnAudio,
                        onPreOcrEntirePdf = viewModel::enqueuePreOcrAndSyncEntirePdf
                    )
                }
            }
            when {
                !state.hasDocument -> PdfHubEmptyContent(
                    onOpenPdf = { markTransientLaunch(); openPdfLauncher.launch(arrayOf("application/pdf")) },
                    onScanDoc = onOpenScanner,
                    onImagesToPdf = { toolkitInitialTab = PdfToolkitTab.IMAGES_TO_PDF; showToolkitSheet = true },
                    onMergePdfs = { toolkitInitialTab = PdfToolkitTab.MERGE; showToolkitSheet = true }
                )
                state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.pdf_viewer_loading))
                    }
                }
                state.needsPassword -> Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.heightIn(min = 12.dp))
                    Text(stringResource(R.string.pdf_viewer_password_title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(stringResource(R.string.pdf_viewer_password_body, state.displayName), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    OutlinedTextField(value = passwordDraft, onValueChange = { passwordDraft = it }, label = { Text(stringResource(R.string.pdf_viewer_password_label)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), isError = state.wrongPasswordAttempt, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.heightIn(min = 12.dp))
                    Button(onClick = { viewModel.submitPassword(passwordDraft) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.pdf_viewer_password_unlock)) }
                }
                state.errorText != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(state.errorText!!.asString(), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                        Button(onClick = { markTransientLaunch(); openPdfLauncher.launch(arrayOf("application/pdf")) }, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.pdf_viewer_action_open_pdf)) }
                    }
                }
                else -> Box(
                    modifier = Modifier.fillMaxSize().pointerInput(state.currentPageIndex, state.isSelectionMode) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (zoomScale * zoom).coerceIn(PdfViewportTransformMath.MIN_ZOOM, PdfViewportTransformMath.MAX_ZOOM)
                            zoomScale = newScale
                            panOffset = if (newScale > 1.02f) Offset((panOffset.x + pan.x).coerceIn(-3600f, 3600f), (panOffset.y + pan.y).coerceIn(-4800f, 4800f)) else Offset.Zero
                            if (audioSession.isPlaying && (zoom != 1f || pan != Offset.Zero)) {
                                readAlongSyncController?.onUserScrolledManually()
                            }
                        }
                    },
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = state.currentPageBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        Box(
                            modifier = Modifier.fillMaxWidth().aspectRatio(state.currentPageSize.aspectRatio.coerceIn(0.3f, 3.0f))
                                .graphicsLayer { scaleX = zoomScale; scaleY = zoomScale; translationX = panOffset.x; translationY = panOffset.y }
                                .pointerInput(state.currentPageIndex, state.isSelectionMode, state.gotoLinks) {
                                    detectTapGestures(
                                        onDoubleTap = { tap ->
                                            val nx = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (tap.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val seg = if (audioSession.hasActiveSession && readAlongSyncController != null) {
                                                PdfViewportTransformMath.findSegmentAtNormalizedPoint(
                                                    readAlongAdapter?.segmentsForChapter(state.currentPageIndex).orEmpty(),
                                                    nx,
                                                    ny
                                                )
                                            } else null
                                            if (seg != null) {
                                                readAlongSyncController?.seekToSegmentOrEstimate(seg.chapterIndex, seg.segmentIndex, seg.rawText)
                                            } else {
                                                val next = ViewerGestureEngine.nextDoubleTapScale(zoomScale)
                                                zoomScale = next
                                                if (next <= 1.01f) panOffset = Offset.Zero
                                            }
                                        },
                                        onLongPress = { tap ->
                                            if (!audioSession.hasActiveSession || readAlongSyncController == null) return@detectTapGestures
                                            val nx = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (tap.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val seg = PdfViewportTransformMath.findSegmentAtNormalizedPoint(
                                                readAlongAdapter?.segmentsForChapter(state.currentPageIndex).orEmpty(),
                                                nx,
                                                ny
                                            )
                                            if (seg != null) {
                                                readAlongSyncController.seekToSegmentOrEstimate(seg.chapterIndex, seg.segmentIndex, seg.rawText)
                                            }
                                        },
                                        onTap = { tap ->
                                            val nx = (tap.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            val ny = (tap.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                            if (state.isSelectionMode) viewModel.onSelectionTap(nx, ny)
                                            else state.gotoLinks.firstOrNull { l -> l.boundsNorm.any { r -> nx in r.left..r.right && ny in r.top..r.bottom } }?.let { viewModel.goToPage(it.targetPageIndex) }
                                        }
                                    )
                                }
                        ) {
                            Image(bitmap = bmp.asImageBitmap(), contentDescription = stringResource(R.string.pdf_viewer_page_indicator, state.currentPageIndex + 1, state.pageCount), colorFilter = colorFilter, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                            val tile = state.currentTileBitmap
                            val tileRect = state.currentTileNormRect
                            if (tile != null && !tile.isRecycled && tileRect != null && zoomScale > 1.5f) {
                                val tileImg = remember(tile) { tile.asImageBitmap() }
                                Canvas(Modifier.fillMaxSize()) {
                                    drawImage(tileImg, dstOffset = IntOffset((tileRect.left * size.width).roundToInt(), (tileRect.top * size.height).roundToInt()), dstSize = IntSize(((tileRect.right - tileRect.left) * size.width).roundToInt().coerceAtLeast(1), ((tileRect.bottom - tileRect.top) * size.height).roundToInt().coerceAtLeast(1)), colorFilter = colorFilter)
                                }
                            }
                            if (!isAloudForThisDoc) {
                                PdfReadAlongHighlightCanvas(
                                    target = readAlongState.activeHighlight?.target as? HighlightTarget.PdfPageBounds,
                                    currentPageIndex = state.currentPageIndex
                                )
                            }
                            val activeHighlights = remember(state.searchMatches, state.activeMatchIndex, state.currentPageIndex, state.selectionRects) {
                                state.searchMatches.filter { it.pageIndex == state.currentPageIndex }.flatMap { it.boundsNorm } to state.selectionRects
                            }
                            PdfRedactionCanvasOverlay(
                                currentPageIndex = state.currentPageIndex,
                                redactionAreas = state.redactionAreas,
                                isRedactionBoxMode = state.isRedactionBoxMode,
                                onAddBox = viewModel::addRedactionBoxOnCurrentPage
                            )
                            if (activeHighlights.first.isNotEmpty() || activeHighlights.second.isNotEmpty()) {
                                Canvas(Modifier.fillMaxSize()) {
                                    activeHighlights.first.forEach { r -> drawRect(Color(0x66FFEB3B), Offset(r.left * size.width, r.top * size.height), Size((r.right - r.left) * size.width, (r.bottom - r.top) * size.height)) }
                                    activeHighlights.second.forEach { r -> drawRect(Color(0x552196F3), Offset(r.left * size.width, r.top * size.height), Size((r.right - r.left) * size.width, (r.bottom - r.top) * size.height)) }
                                }
                            }
                        }
                    } else CircularProgressIndicator()
                    if (state.isOcrRunning) Surface(shape = RoundedCornerShape(12.dp), tonalElevation = 6.dp, modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(20.dp))
                            Text(stringResource(R.string.pdf_viewer_ocr_running, state.currentPageIndex + 1))
                        }
                    }
                }
            }
        }
    }

    if (showOutlineSheet) PdfOutlineBookmarksSheet(state.outline, state.bookmarks, { showOutlineSheet = false; viewModel.goToPage(it) }, viewModel::deleteBookmark, { showOutlineSheet = false })
    if (showToolkitSheet) PdfPageToolkitSheet(state, toolkitInitialTab, viewModel::loadToolkitThumbnails, viewModel::rotateToolkitPage, viewModel::moveToolkitPage, viewModel::deleteToolkitPage, viewModel::resetToolkitEdits, viewModel::saveToolkitEdits, viewModel::splitPages, viewModel::exportPagesToImages, viewModel::addMergeUris, viewModel::removeMergeUri, viewModel::clearMergeUris, viewModel::mergeQueuedPdfs, viewModel::setImagesToPdfSelection, viewModel::convertImagesToPdf, { showToolkitSheet = false; onOpenExportedUri(it) }, { showToolkitSheet = false })
    PdfSecurityAndProSheetsHost(
        viewModel, state, showProToolsSheet, showWetInkSheet, showRedactionSheet,
        { showProToolsSheet = false },
        { showProToolsSheet = false; viewModel.loadSavedSignatures(); showWetInkSheet = true },
        { showWetInkSheet = false }, { showRedactionSheet = false }, onOpenExportedUri
    )
    PdfCamScannerSheetsHost(
        viewModel, state, availableAiTargets, overlayPreviewBmp, isTranslatingOverlay,
        showWatermarkSheet, showPptxLongSheet, showOverlayTranslateSheet,
        { showWatermarkSheet = false }, { showPptxLongSheet = false }, { showOverlayTranslateSheet = false }, onOpenExportedUri
    )
    if (showThemeDialog) PdfThemeDialog(state.colorTheme, { viewModel.setColorTheme(it); showThemeDialog = false }, { showThemeDialog = false })
    if (showGotoDialog) PdfGotoDialog(state.pageCount, gotoDraft, { gotoDraft = it }, viewModel::goToPage, { showGotoDialog = false })
    if (showBookmarkDialog) PdfBookmarkDialog(bookmarkLabelDraft, { bookmarkLabelDraft = it }, { viewModel.addBookmark(bookmarkLabelDraft); showBookmarkDialog = false }, { showBookmarkDialog = false })
    if (state.ocrResult != null || state.ocrTableGrid != null || state.ocrModelMissing) {
        PdfOcrResultDialog(state, viewModel::runOfflineOcrOnCurrentPage, viewModel::runTableOcrOnCurrentPage, viewModel::exportTableOcr, { txt ->
            copyPdfTextToClipboard(context, txt)
            scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.pdf_viewer_selection_copied)) }
        }, onOpenOcrModelManager, viewModel::dismissOcrSheet)
    }
    if (showGenerateM4bSheet && ebookToM4bGenerator != null) {
        GenerateNeuralM4bSheet(
            initialTitle = state.displayName.ifBlank { initialName ?: "document.pdf" },
            initialVoice = aloudState.selectedVoice,
            initialSpeed = aloudState.speed,
            isTtsModelAvailable = isTtsModelAvailable,
            onOpenTtsModelManager = onOpenTtsModelManager,
            onDismiss = { showGenerateM4bSheet = false },
            onConfirm = { options ->
                val uri = viewModel.resolveSourceUriForM4b()
                if (uri != null) {
                    ebookToM4bGenerator.enqueue(uri, state.displayName.ifBlank { initialName ?: "document.pdf" }, options)
                    scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_queued_toast)) }
                } else {
                    scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.reader_m4b_no_text_error)) }
                }
            }
        )
    }
    if (showDocAiSheet && aiTextAssistantEngine != null) {
        com.danielsapps.suite1337.ui.explorer.viewers.DocumentAiAssistantSheet(
            documentTitle = state.displayName.ifBlank { initialName ?: "document.pdf" },
            excerptLoader = {
                viewModel.extractPageParagraphsForAloud(state.currentPageIndex).joinToString("\n\n")
            },
            assistantEngine = aiTextAssistantEngine,
            sourcePathOrUri = state.documentKey.ifBlank { initialUri?.toString() },
            onDismiss = { showDocAiSheet = false }
        )
    }
}
