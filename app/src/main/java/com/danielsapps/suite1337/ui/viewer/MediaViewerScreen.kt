package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.mutableIntStateOf

import android.app.Activity
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
import androidx.compose.material.icons.filled.Loop
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalPipHostController
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastMediaSpec
import com.danielsapps.suite1337.core.remote.dlna.DlnaCastSessionController
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import com.danielsapps.suite1337.ui.components.LiveHistogramOverlayCard
import com.danielsapps.suite1337.ui.components.VideoHistogramSamplerEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random


@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MediaViewerScreen(
    viewModel: MediaViewerViewModel,
    initialItemId: String,
    settings: AppSettings = AppSettings(),
    onEditPhotoConvert: (Uri) -> Unit,
    onEditPhotoFrame: (Uri) -> Unit,
    onEditPhotoStripExif: (Uri) -> Unit,
    onOpenLayerStudio: ((Uri) -> Unit)? = null,
    onOpenRawLutStudio: ((Uri) -> Unit)? = null,
    onOpenColorPicker: ((Uri) -> Unit)? = null,
    /** Non-null only when Paperless-ngx is enabled, credentialed and not hidden (see [DocumentHandoffPolicy]). */
    onArchiveToPaperless: ((GalleryMediaItem) -> Unit)? = null,
    onScanAsDocument: ((Uri) -> Unit)? = null,
    onOpenLocalAiStudio: ((Uri) -> Unit)? = null,
    onOpenInAiEnhancer: ((Uri) -> Unit)? = null,
    onOpenAutoTaggerModels: (() -> Unit)? = null,
    onEditVideoTrim: (Uri) -> Unit,
    onEditVideoConvert: (Uri) -> Unit,
    onEditVideoTransform: (Uri) -> Unit,
    onEditVideoPower: (Uri) -> Unit,
    onEditVideoFrameGrab: (Uri) -> Unit,
    onOpenFullInspector: (Uri) -> Unit,
    onOpenVisionAiStudio: ((Uri, String?) -> Unit)? = null,
    onSmartShare: ((List<Uri>) -> Unit)? = null,
    onLocalSend: ((List<Uri>) -> Unit)? = null,
    onRevealInExplorer: ((GalleryMediaItem) -> Unit)? = null,
    onTryRepairUri: ((Uri) -> Unit)? = null,
    onPlayAsBackgroundAudio: ((GalleryMediaItem, Long, Float) -> Unit)? = null,
    dlnaCastController: DlnaCastSessionController? = null,
    mountRegistry: com.danielsapps.suite1337.core.explorer.fs.MountRegistry? = null,
    onBuildDlnaCastSpec: ((GalleryMediaItem, Long) -> DlnaCastMediaSpec)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = remember(context) { context.findActivity() }
    val pipHost = LocalPipHostController.current
    val isInPip by (pipHost?.isInPipMode?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) })
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ui = remember { MediaViewerOverlayUiState() }

    var activeDismissDragPx by remember { mutableFloatStateOf(0f) }
    var activeDismissViewportHeightPx by remember { mutableFloatStateOf(1f) }
    var isVideoScrubbingSeekbar by remember { mutableStateOf(false) }
    var videoBoundsRect by remember { mutableStateOf<android.graphics.Rect?>(null) }
    var hasJumpedToInitial by remember { mutableStateOf(false) }
    var activePhotoBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var activePhotoSourceDims by remember { mutableStateOf(0 to 0) }

    // Zero-allocation live RGB/Luma histogram & clipping zebra state
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }
    var activeVideoSurface by remember { mutableStateOf<View?>(null) }

    // Live non-destructive photo rotation/mirror state (reset per page)

    // Slideshow state (2s / 3s / 5s / 10s, Loop, Shuffle, FLAG_KEEP_SCREEN_ON)

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { state.items.size }
    )

    // Jump once to the tapped item inside the originating folder
    LaunchedEffect(state.items, initialItemId) {
        if (!hasJumpedToInitial && state.items.isNotEmpty()) {
            val idx = viewModel.resolveInitialPage(state.items, initialItemId)
            pagerState.scrollToPage(idx)
            hasJumpedToInitial = true
        }
    }

    val currentItem: GalleryMediaItem? = state.items.getOrNull(pagerState.currentPage)
    val isCurrentFavorite = currentItem != null && currentItem.uri.toString() in state.favoriteUris

    DisposableEffect(viewModel) {
        onDispose { viewModel.releaseEphemeralSessionOnClose() }
    }
    LaunchedEffect(currentItem?.id) {
        ui.isCurrentPageZoomed = false
        ui.currentPageScale = ViewerGestureEngine.MIN_ZOOM
        ui.showViewerOverflow = false
        ui.showActionsSheet = false
        ui.showQuickCropOverlay = false
        activeDismissDragPx = 0f
        isVideoScrubbingSeekbar = false
        ui.photoRotationDeg = 0
        ui.photoMirrorHorizontal = false
        activeVideoSurface = null
        activePhotoBitmap = null
        activePhotoSourceDims = 0 to 0
        viewModel.onViewerPageChanged(pagerState.currentPage)
        viewModel.onActiveItemChanged(currentItem)
    }

    LaunchedEffect(ui.chromeVisible) {
        if (!ui.chromeVisible) {
            ui.showViewerOverflow = false
        }
    }

    // Accessibility TouchExploration (TalkBack) observer keeps video controls visible when active
    var isTouchExplorationEnabled by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        isTouchExplorationEnabled = am?.isTouchExplorationEnabled == true
        val listener = android.view.accessibility.AccessibilityManager.TouchExplorationStateChangeListener { enabled ->
            isTouchExplorationEnabled = enabled
        }
        am?.addTouchExplorationStateChangeListener(listener)
        onDispose { am?.removeTouchExplorationStateChangeListener(listener) }
    }

    val isAnyOverlayOpen = ui.showInfoSheet ||
        ui.showTrackSheet ||
        ui.showSlideshowSheet ||
        ui.showCastSheet ||
        ui.showViewerOverflow ||
        ui.showActionsSheet ||
        ui.showQuickCropOverlay ||
        ui.showRenameDialog ||
        ui.showAbLoopDialog ||
        ui.showDecoderDialog ||
        ui.activeAlbumAction != null ||
        ui.showDeleteDialog ||
        state.qrScanResult != null

    LaunchedEffect(currentItem?.isVideo, playerState.isEnded) {
        if (currentItem?.isVideo == true && playerState.isEnded) {
            ui.chromeVisible = true
        }
    }

    // Auto-hide video controls after configured delay (default 3s; 0 = Never / manual tap only)
    LaunchedEffect(
        currentItem?.id,
        currentItem?.isVideo,
        ui.chromeVisible,
        settings.videoControlsAutoHideSeconds,
        playerState.isPlaying,
        playerState.isEnded,
        isVideoScrubbingSeekbar,
        isAnyOverlayOpen,
        ui.showViewerOverflow,
        isTouchExplorationEnabled,
        ui.videoInteractionEpoch
    ) {
        val shouldRun = VideoControlsAutoHidePolicy.shouldRunAutoHideCountdown(
            isVideo = currentItem?.isVideo == true,
            chromeVisible = ui.chromeVisible,
            autoHideSeconds = settings.videoControlsAutoHideSeconds,
            isPlaying = playerState.isPlaying,
            isEnded = playerState.isEnded,
            isScrubbingSeekbar = isVideoScrubbingSeekbar,
            isAnySheetOrDialogOpen = isAnyOverlayOpen,
            isAccessibilityTouchExplorationEnabled = isTouchExplorationEnabled,
            isAnyMenuOpen = ui.showViewerOverflow
        )
        if (!shouldRun) return@LaunchedEffect
        delay(settings.videoControlsAutoHideSeconds * 1_000L)
        ui.chromeVisible = false
    }

    LaunchedEffect(ui.showHistogram, currentItem?.uri, currentItem?.isVideo, currentItem?.isAudio) {
        val item = currentItem
        if (!ui.showHistogram || item == null || item.isVideo || item.isAudio) return@LaunchedEffect
        val ok = withContext(Dispatchers.IO) {
            val sample = decodeViewerHistogramSample(context, item.uri, maxSidePx = 512) ?: return@withContext false
            try {
                LiveHistogramAnalyzer.analyzeBitmap(sample, histogramWorkspace)
            } finally {
                if (!sample.isRecycled) sample.recycle()
            }
        }
        if (ok) {
            histogramGen = histogramWorkspace.generation
        }
    }

    VideoHistogramSamplerEffect(
        enabled = ui.showHistogram && currentItem?.isVideo == true && !isInPip,
        isPlaying = playerState.isPlaying,
        positionKey = playerState.positionMs / 150L,
        surfaceContainer = activeVideoSurface,
        workspace = histogramWorkspace,
        onFrameAnalyzed = { histogramGen = it }
    )

    // Keep screen awake during active slideshow and always clear on stop/dispose
    DisposableEffect(activity, ui.slideshowActive) {
        if (ui.slideshowActive) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Slideshow auto-advance loop
    LaunchedEffect(
        ui.slideshowActive,
        ui.slideshowIntervalSec,
        ui.slideshowLoop,
        ui.slideshowShuffle,
        pagerState.currentPage,
        state.items.size
    ) {
        if (!ui.slideshowActive || state.items.size <= 1) return@LaunchedEffect
        delay(ui.slideshowIntervalSec * 1000L)
        if (!ui.slideshowActive) return@LaunchedEffect
        val total = state.items.size
        val nextPage = if (ui.slideshowShuffle) {
            var candidate = Random.nextInt(total)
            if (candidate == pagerState.currentPage) {
                candidate = (candidate + 1) % total
            }
            candidate
        } else {
            val linear = pagerState.currentPage + 1
            if (linear < total) linear
            else if (ui.slideshowLoop) 0
            else {
                ui.slideshowActive = false
                return@LaunchedEffect
            }
        }
        pagerState.animateScrollToPage(nextPage)
    }

    DisposableEffect(pipHost, currentItem?.isVideo) {
        if (currentItem?.isVideo == true && pipHost != null) {
            pipHost.attachTransportCallbacks(
                togglePlayPause = viewModel::togglePlayPause,
                seekDeltaMs = viewModel::seekDeltaMs
            )
        }
        onDispose {
            pipHost?.attachTransportCallbacks(null, null)
        }
    }

    LaunchedEffect(
        currentItem?.id,
        currentItem?.isVideo,
        playerState.isPlaying,
        playerState.videoWidth,
        playerState.videoHeight,
        videoBoundsRect
    ) {
        val effW = playerState.videoWidth.takeIf { it > 0 } ?: (currentItem?.width?.takeIf { it > 0 } ?: 16)
        val effH = playerState.videoHeight.takeIf { it > 0 } ?: (currentItem?.height?.takeIf { it > 0 } ?: 9)
        pipHost?.updatePlaybackState(
            isPlaying = (currentItem?.isVideo == true) && playerState.isPlaying,
            width = effW,
            height = effH,
            isVideoScreenVisible = currentItem?.isVideo == true,
            rectHint = videoBoundsRect
        )
    }

    DisposableEffect(lifecycleOwner, isInPip) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !isInPip) {
                viewModel.pauseVideo()
                ui.slideshowActive = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pipHost?.updatePlaybackState(isPlaying = false, isVideoScreenVisible = false, rectHint = null)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val deleteSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemDeleteCompleted(result.resultCode == Activity.RESULT_OK)
    }

    LaunchedEffect(state.pendingDeleteIntentSender) {
        val sender = state.pendingDeleteIntentSender ?: return@LaunchedEffect
        deleteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    val cropWriteSenderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onSystemCropWriteCompleted(result.resultCode == Activity.RESULT_OK) { ok ->
            if (ok) ui.showQuickCropOverlay = false
        }
    }

    LaunchedEffect(state.pendingCropWriteIntentSender) {
        val sender = state.pendingCropWriteIntentSender ?: return@LaunchedEffect
        cropWriteSenderLauncher.launch(IntentSenderRequest.Builder(sender).build())
    }

    LaunchedEffect(state.statusMessage) {
        val msg = state.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg.asString(context))
        viewModel.clearStatusMessage()
    }

    fun openInfoForCurrent() {
        currentItem?.let { item ->
            viewModel.inspectItem(item)
            ui.showInfoSheet = true
        }
    }

    fun launchWallpaperPicker(item: GalleryMediaItem) {
        val grantUri = runCatching { viewModel.resolveGrantableUri(item) }.getOrElse { item.uri }
        val launched = runCatching {
            val wm = WallpaperManager.getInstance(context)
            val intent = wm.getCropAndSetWallpaperIntent(grantUri).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!launched) {
            val fallbackOk = runCatching {
                val attach = Intent(Intent.ACTION_ATTACH_DATA).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    setDataAndType(grantUri, "image/*")
                    putExtra("mimeType", "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(
                    Intent.createChooser(attach, resources.getString(R.string.viewer_chooser_wallpaper))
                )
            }.isSuccess
            if (!fallbackOk) {
                scope.launch {
                    snackbarHostState.showSnackbar(resources.getString(R.string.viewer_no_wallpaper_picker))
                }
            }
        }
    }

    fun launchExternalEditor(item: GalleryMediaItem) {
        viewModel.pauseVideo()
        val grantUri = runCatching { viewModel.resolveGrantableUri(item) }.getOrElse { item.uri }
        val mime = if (item.isVideo) "video/*" else "image/*"
        val ok = runCatching {
            val editIntent = Intent(Intent.ACTION_EDIT).apply {
                setDataAndType(grantUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(editIntent, resources.getString(R.string.viewer_chooser_external_edit))
            )
        }.isSuccess
        if (!ok) {
            scope.launch {
                snackbarHostState.showSnackbar(resources.getString(R.string.viewer_no_external_editor))
            }
        }
    }

    val handleViewerExit: () -> Unit = {
        viewModel.notifyViewerClosing(currentItem)
        if (currentItem?.isVideo == true) {
            viewModel.stopPlaybackForViewerExit()
        }
        onBack()
    }
    BackHandler {
        handleViewerExit()
    }

    val rootDismissVisuals = remember(activeDismissDragPx, activeDismissViewportHeightPx) {
        ViewerGestureEngine.computeDismissVisuals(activeDismissDragPx, activeDismissViewportHeightPx)
    }
    val handleSwipeDismissExit: () -> Unit = {
        activeDismissDragPx = 0f
        handleViewerExit()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = rootDismissVisuals.scrimAlpha))
            .onGloballyPositioned { coords ->
                val b = coords.boundsInWindow()
                videoBoundsRect = android.graphics.Rect(b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt())
                activeDismissViewportHeightPx = (b.bottom - b.top).coerceAtLeast(1f)
            }
    ) {
        if (state.items.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.viewer_empty_folder), color = Color.White)
            }
        } else {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !ui.isCurrentPageZoomed && !ui.showQuickCropOverlay && activeDismissDragPx <= 0f,
                beyondViewportPageCount = 0,
                key = { page ->
                    com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
                        .pageKeyOrNull(state.items, page) ?: state.items[page].id
                },
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = state.items[page]
                val isActivePage = page == pagerState.currentPage

                if (item.isVideo) {
                    ViewerVideoPage(
                        item = item,
                        isActivePage = isActivePage,
                        hybridPlayer = viewModel.hybridPlayer,
                        playerState = playerState,
                        videoScaleMode = state.videoScaleMode,
                        abLoop = state.abLoop,
                        chromeVisible = ui.chromeVisible && !isInPip,
                        bottomControlsExcludeTopY = if (ui.chromeVisible && !isInPip) ui.bottomActionBarTopY else null,
                        showManualDecoderSwitch = settings.isFeatureVisible(AppFeature.MANUAL_DECODER_OVERRIDE),
                        onToggleChrome = {
                            ui.chromeVisible = !ui.chromeVisible
                            ui.videoInteractionEpoch++
                        },
                        onUserInteraction = { ui.videoInteractionEpoch++ },
                        onScrubbingChanged = { scrubbing ->
                            isVideoScrubbingSeekbar = scrubbing
                            if (!scrubbing) ui.videoInteractionEpoch++
                        },
                        onZoomChanged = { zoomed ->
                            if (isActivePage) ui.isCurrentPageZoomed = zoomed
                        },
                        resetZoomEpoch = if (isActivePage) ui.resetZoomEpoch else 0,
                        onScaleChanged = { nextScale ->
                            if (isActivePage) ui.currentPageScale = nextScale
                        },
                        onDismissDragChanged = { dragY ->
                            if (isActivePage) activeDismissDragPx = dragY
                        },
                        onSwipeUpInfo = { openInfoForCurrent() },
                        onSwipeDownDismiss = handleSwipeDismissExit,
                        onTogglePlayPause = {
                            viewModel.togglePlayPause()
                            ui.videoInteractionEpoch++
                        },
                        onToggleMute = {
                            viewModel.toggleMute()
                            ui.videoInteractionEpoch++
                        },
                        onOpenAbLoopControls = {
                            ui.showAbLoopDialog = true
                            ui.videoInteractionEpoch++
                        },
                        onSeekTo = { ms ->
                            viewModel.seekTo(ms)
                            ui.videoInteractionEpoch++
                        },
                        onSelectEngine = {
                            viewModel.setEnginePreference(it)
                            ui.videoInteractionEpoch++
                        },
                        onSelectSpeed = {
                            viewModel.setPlaybackSpeed(it)
                            ui.videoInteractionEpoch++
                        },
                        onToggleScaleMode = {
                            viewModel.toggleVideoScaleMode()
                            ui.videoInteractionEpoch++
                        },
                        onOpenTracks = {
                            ui.showTrackSheet = true
                            ui.videoInteractionEpoch++
                        },
                        onSetAbStart = {
                            viewModel.setAbLoopStart()
                            ui.videoInteractionEpoch++
                        },
                        onSetAbEnd = {
                            viewModel.setAbLoopEnd()
                            ui.videoInteractionEpoch++
                        },
                        onToggleAbLoop = {
                            viewModel.toggleAbLoop()
                            ui.videoInteractionEpoch++
                        },
                        onClearAbLoop = {
                            viewModel.clearAbLoop()
                            ui.videoInteractionEpoch++
                        },
                        onTryRepair = onTryRepairUri?.takeIf { settings.isFeatureVisible(AppFeature.MEDIA_REPAIR) }
                            ?.let { fn -> { fn(item.uri) } },
                        onSurfaceContainerAvailable = { view ->
                            if (isActivePage) activeVideoSurface = view
                        }
                    )
                } else if (item.isAudio) {
                    ViewerAudioPage(
                        item = item,
                        isActivePage = isActivePage,
                        playerState = playerState,
                        chromeVisible = ui.chromeVisible && !isInPip,
                        showManualDecoderSwitch = settings.isFeatureVisible(AppFeature.MANUAL_DECODER_OVERRIDE),
                        onToggleChrome = { ui.chromeVisible = !ui.chromeVisible },
                        onSwipeUpInfo = { openInfoForCurrent() },
                        onSwipeDownDismiss = handleSwipeDismissExit,
                        onTogglePlayPause = viewModel::togglePlayPause,
                        onSeekTo = viewModel::seekTo,
                        onSelectEngine = viewModel::setEnginePreference,
                        onSelectSpeed = viewModel::setPlaybackSpeed
                    )
                } else {
                    val activeTiff = state.tiffState.takeIf { it.uri == item.uri && it.pageCount > 1 }
                    ViewerPhotoPage(
                        item = item,
                        tiffState = activeTiff,
                        rotationDegrees = if (isActivePage) ui.photoRotationDeg else 0,
                        mirrorHorizontal = if (isActivePage) ui.photoMirrorHorizontal else false,
                        onSelectTiffPage = viewModel::selectTiffPage,
                        onTap = {
                            val (nextChrome, nextSlideshow, _) = ViewerGestureEngine.toggleOverlayOnSingleTap(
                                chromeVisible = ui.chromeVisible,
                                slideshowActive = ui.slideshowActive,
                                zoomPan = ViewerZoomPanState(scale = ui.currentPageScale)
                            )
                            ui.slideshowActive = nextSlideshow
                            ui.chromeVisible = nextChrome
                        },
                        onSwipeUpInfo = { openInfoForCurrent() },
                        onSwipeDownDismiss = handleSwipeDismissExit,
                        onDismissDragChanged = { dragY ->
                            if (isActivePage) activeDismissDragPx = dragY
                        },
                        resetZoomEpoch = if (isActivePage) ui.resetZoomEpoch else 0,
                        onScaleChanged = { nextScale ->
                            if (isActivePage) ui.currentPageScale = nextScale
                        },
                        isExplorerSession = viewModel.isExplorerSession,
                        cropRefreshEpoch = state.cropRefreshEpoch,
                        onTrackMemoryKey = { k -> viewModel.ephemeralPhotoLoader.trackMemoryCacheKey(page, k) },
                        pageIndex = page,
                        ephemeralPhotoLoader = viewModel.ephemeralPhotoLoader,
                        mountRegistry = mountRegistry,
                        onActivePhotoBitmapReady = if (isActivePage) {
                            { bmp, sw, sh ->
                                activePhotoBitmap = bmp
                                activePhotoSourceDims = sw to sh
                            }
                        } else null,
                        onZoomChanged = { zoomed ->
                            if (isActivePage) {
                                ui.isCurrentPageZoomed = zoomed
                            }
                        }
                    )
                }
            }
        }

        if (ui.showHistogram && ui.showClippingZebra && !isInPip && currentItem != null && !currentItem.isAudio) {
            ClippingZebraCanvasOverlay(
                workspace = histogramWorkspace,
                generation = histogramGen,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (ui.showHistogram && !isInPip && currentItem != null && !currentItem.isAudio) {
            LiveHistogramOverlayCard(
                workspace = histogramWorkspace,
                generation = histogramGen,
                showClippingZebra = ui.showClippingZebra,
                onToggleClippingZebra = { ui.showClippingZebra = !ui.showClippingZebra },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = if (ui.chromeVisible) 96.dp else 16.dp)
                    .fillMaxWidth(0.72f)
            )
        }

        MediaViewerTopOverlays(
            ui = ui, state = state, playerState = playerState, settings = settings,
            currentItem = currentItem, isCurrentFavorite = isCurrentFavorite, isInPip = isInPip,
            pagerState = pagerState, viewModel = viewModel, context = context, scope = scope,
            snackbarHostState = snackbarHostState, dlnaCastController = dlnaCastController,
            mountRegistry = mountRegistry, onBuildDlnaCastSpec = onBuildDlnaCastSpec,
            onBack = handleViewerExit, openInfoForCurrent = ::openInfoForCurrent,
            launchWallpaperPicker = ::launchWallpaperPicker, onOpenFullInspector = onOpenFullInspector,
            onOpenColorPicker = onOpenColorPicker, onScanAsDocument = onScanAsDocument,
            onArchiveToPaperless = onArchiveToPaperless, onOpenInAiEnhancer = onOpenInAiEnhancer,
            onOpenLocalAiStudio = onOpenLocalAiStudio, onOpenVisionAiStudio = onOpenVisionAiStudio,
            onRevealInExplorer = onRevealInExplorer, onSmartShare = onSmartShare,
            onLocalSend = onLocalSend, onTryRepairUri = onTryRepairUri,
            onPlayAsBackgroundAudio = onPlayAsBackgroundAudio
        )

        MediaViewerBottomOverlayBar(
            ui = ui, state = state, playerState = playerState, settings = settings,
            currentItem = currentItem, isInPip = isInPip, viewModel = viewModel,
            onEditPhotoConvert = onEditPhotoConvert, onEditPhotoFrame = onEditPhotoFrame,
            onEditPhotoStripExif = onEditPhotoStripExif, onOpenLayerStudio = onOpenLayerStudio,
            onOpenRawLutStudio = onOpenRawLutStudio, onOpenColorPicker = onOpenColorPicker,
            onArchiveToPaperless = onArchiveToPaperless, onScanAsDocument = onScanAsDocument,
            onOpenLocalAiStudio = onOpenLocalAiStudio, onOpenInAiEnhancer = onOpenInAiEnhancer,
            onEditVideoTrim = onEditVideoTrim, onEditVideoConvert = onEditVideoConvert,
            onEditVideoTransform = onEditVideoTransform, onEditVideoPower = onEditVideoPower,
            onEditVideoFrameGrab = onEditVideoFrameGrab, onOpenFullInspector = onOpenFullInspector,
            onOpenVisionAiStudio = onOpenVisionAiStudio, onSmartShare = onSmartShare,
            onLocalSend = onLocalSend, onTryRepairUri = onTryRepairUri,
            onPlayAsBackgroundAudio = onPlayAsBackgroundAudio,
            context = context, dlnaCastController = dlnaCastController,
            onBuildDlnaCastSpec = onBuildDlnaCastSpec, onRevealInExplorer = onRevealInExplorer,
            launchWallpaperPicker = ::launchWallpaperPicker, launchExternalEditor = ::launchExternalEditor
        )

        if (ui.showQuickCropOverlay && currentItem != null && !currentItem.isVideo && !currentItem.isAudio) {
            com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropOverlay(
                item = currentItem,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = viewModel.remoteStorageCoordinatorProvider?.invoke(),
                transcoder = viewModel.imageFormatTranscoder,
                initialBitmap = activePhotoBitmap,
                initialSourceWidth = activePhotoSourceDims.first,
                initialSourceHeight = activePhotoSourceDims.second,
                isSaving = state.isTransferring,
                onDismiss = { ui.showQuickCropOverlay = false },
                onSave = { cropState, saveMode ->
                    viewModel.saveQuickCroppedPhoto(currentItem, cropState, saveMode) { ok ->
                        if (ok) {
                            activePhotoBitmap = null
                            activePhotoSourceDims = 0 to 0
                            ui.showQuickCropOverlay = false
                        }
                    }
                }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 84.dp)
        )
    }

    MediaViewerSheetsHost(
        ui = ui, state = state, playerState = playerState, settings = settings,
        currentItem = currentItem, viewModel = viewModel, context = context, scope = scope,
        dlnaCastController = dlnaCastController, onBuildDlnaCastSpec = onBuildDlnaCastSpec,
        onOpenAutoTaggerModels = onOpenAutoTaggerModels, onOpenVisionAiStudio = onOpenVisionAiStudio,
        onOpenFullInspector = onOpenFullInspector, resources = resources,
        snackbarHostState = snackbarHostState, mountRegistry = mountRegistry,
        onEditPhotoStripExif = onEditPhotoStripExif, openInfoForCurrent = ::openInfoForCurrent,
        onRevealInExplorer = onRevealInExplorer, onOpenLayerStudio = onOpenLayerStudio,
        onOpenRawLutStudio = onOpenRawLutStudio, onOpenColorPicker = onOpenColorPicker,
        onArchiveToPaperless = onArchiveToPaperless, onScanAsDocument = onScanAsDocument,
        onOpenLocalAiStudio = onOpenLocalAiStudio, onOpenInAiEnhancer = onOpenInAiEnhancer,
        onEditVideoPower = onEditVideoPower, onEditVideoFrameGrab = onEditVideoFrameGrab,
        onTryRepairUri = onTryRepairUri, onPlayAsBackgroundAudio = onPlayAsBackgroundAudio,
        launchWallpaperPicker = ::launchWallpaperPicker, launchExternalEditor = ::launchExternalEditor
    )
}
