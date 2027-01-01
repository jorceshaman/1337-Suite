package com.danielsapps.suite1337.ui.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.view.View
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import com.danielsapps.suite1337.core.documents.DocumentHandoffPolicy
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
    volumeBoosterEngine: com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine? = null,
    onOpenVolumeBooster: (() -> Unit)? = null,
    onnxSessionPool: com.danielsapps.suite1337.core.ai.local.OnnxSessionPool? = null,
    onOpenCutoutInLayerStudio: ((Uri) -> Unit)? = null,
    clipEmbeddingDao: com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao? = null,
    motionPhotoOperations: com.danielsapps.suite1337.core.media.MotionPhotoOperations? = null,
    stickerAndIdPhotoEngine: com.danielsapps.suite1337.core.media.photo.StickerAndIdPhotoEngine? = null,
    audioRingtoneSetter: com.danielsapps.suite1337.core.media.AudioRingtoneSetter? = null,
    onOpenSimilarPhotoUri: ((Uri) -> Unit)? = null,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val showVolumeBooster = onOpenVolumeBooster != null && settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)
    val boosterState by if (showVolumeBooster && volumeBoosterEngine != null) {
        volumeBoosterEngine.state.collectAsStateWithLifecycle()
    } else {
        remember { mutableStateOf(com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState()) }
    }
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
    val initialItems = remember(viewModel) { viewModel.initialItemsSnapshot() }
    val initialPageOnEntry = remember(viewModel, initialItemId) {
        viewModel.resolveInitialPage(initialItems, initialItemId)
    }
    var hasJumpedToInitial by remember(viewModel, initialItemId) {
        mutableStateOf(initialItems.isNotEmpty())
    }
    var activePhotoBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var activePhotoSourceDims by remember { mutableStateOf(0 to 0) }

    // Zero-allocation live RGB/Luma histogram & clipping zebra state
    val histogramWorkspace = remember { HistogramWorkspace() }
    var histogramGen by remember { mutableLongStateOf(0L) }
    var activeVideoSurface by remember { mutableStateOf<View?>(null) }

    // Live non-destructive photo rotation/mirror state (reset per page)

    // Slideshow state (2s / 3s / 5s / 10s, Loop, Shuffle, FLAG_KEEP_SCREEN_ON)

    val pagerState = rememberPagerState(
        initialPage = initialPageOnEntry,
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
    if (showVolumeBooster && volumeBoosterEngine != null) {
        com.danielsapps.suite1337.ui.music.booster.VolumeBoosterSessionBinder(
            engine = volumeBoosterEngine,
            sourceTag = "media_viewer",
            audioSessionId = playerState.audioSessionId,
            isPlaying = playerState.isPlaying,
            isVideo = currentItem?.isVideo == true
        )
    }
    val isCurrentFavorite = currentItem != null && currentItem.uri.toString() in state.favoriteUris
    var viewerHudToast by remember { mutableStateOf<String?>(null) }

    // Sync Live Media Leveler config (including autoEnableLevelerForInAppVideos) into HybridMediaPlayer
    val effectiveViewerLevelerMode = remember(currentItem?.isVideo, boosterState, showVolumeBooster) {
        com.danielsapps.suite1337.ui.gallery.viewer.resolveEffectiveViewerLevelerMode(
            isVideo = currentItem?.isVideo == true,
            showVolumeBooster = showVolumeBooster,
            boosterState = boosterState
        )
    }
    com.danielsapps.suite1337.ui.gallery.viewer.MediaViewerRuntimeEffects(
        activity = activity,
        isVideo = currentItem?.isVideo == true,
        isControlsLocked = ui.isVideoControlsLocked,
        showVolumeBooster = showVolumeBooster,
        brightnessMode = settings.openedMediaBrightnessMode,
        customBrightnessPercent = settings.openedMediaCustomBrightnessPercent,
        rememberedBrightnessPercent = settings.rememberedViewerBrightnessPercent,
        activeDragBrightness = ui.activeDragBrightness,
        allowVolumeKeyBoostOver100 = settings.allowVolumeKeyBoostOver100,
        isLibVlcEngine = playerState.activeEngine == com.danielsapps.suite1337.core.player.ActivePlayerEngine.LIB_VLC,
        vlcVolumePercent = playerState.vlcVolumePercent,
        isPlaying = playerState.isPlaying,
        isEnded = playerState.isEnded,
        boosterState = boosterState,
        effectiveLevelerMode = effectiveViewerLevelerMode,
        orientationLockMode = ui.orientationLockMode,
        sleepTimerRemainingSec = ui.sleepTimerRemainingSec,
        sleepAtEndOfVideo = ui.sleepAtEndOfVideo,
        headsetResetMsg = stringResource(R.string.viewer_hud_boost_headset_reset),
        onSyncLeveler = { cfg, dpActive -> viewModel.setLiveLevelerConfig(cfg, dpActive) },
        onApplyVlcOverAmp = viewModel::setVlcOverAmplifiedVolume,
        onApplyInViewerBoost = { pct -> volumeBoosterEngine?.setInViewerSessionBoostPercent("media_viewer", pct) },
        onHeadsetResetToast = { msg -> viewerHudToast = msg },
        onSleepRemainingChanged = { ui.sleepTimerRemainingSec = it },
        onSleepAtEndTriggered = { ui.sleepAtEndOfVideo = false },
        onPauseVideo = viewModel::pauseVideo,
        onSleepMessage = { scope.launch { snackbarHostState.showSnackbar(resources.getString(R.string.viewer_sleep_timer_paused_msg)) } }
    )

    DisposableEffect(viewModel) {
        onDispose { viewModel.releaseEphemeralSessionOnClose() }
    }
    DisposableEffect(activity, lifecycleOwner, currentItem?.isVideo, currentItem?.isAudio, ui.activePhotoHasUltraHdrGainmap, ui.ultraHdrPreviewEnabled) {
        val window = activity?.window
        if (window != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val wantHdr = currentItem != null && !currentItem.isVideo && !currentItem.isAudio &&
                ui.activePhotoHasUltraHdrGainmap && ui.ultraHdrPreviewEnabled
            window.colorMode = if (wantHdr) {
                android.content.pm.ActivityInfo.COLOR_MODE_HDR
            } else {
                android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
            val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                    window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
                } else if (event == androidx.lifecycle.Lifecycle.Event.ON_START && wantHdr) {
                    window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_HDR
                }
            }
            lifecycleOwner.lifecycle.addObserver(obs)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(obs)
                window.colorMode = android.content.pm.ActivityInfo.COLOR_MODE_DEFAULT
            }
        } else {
            onDispose {}
        }
    }
    LaunchedEffect(currentItem?.id, hasJumpedToInitial) {
        ui.isCurrentPageZoomed = false
        ui.currentPageScale = ViewerGestureEngine.DEFAULT_ZOOM
        ui.isVideoControlsLocked = false
        ui.showViewerOverflow = false
        ui.showActionsSheet = false
        ui.showQuickCropOverlay = false
        activeDismissDragPx = 0f
        isVideoScrubbingSeekbar = false
        ui.photoRotationDeg = 0
        ui.photoMirrorHorizontal = false
        ui.activePhotoHasUltraHdrGainmap = false
        activeVideoSurface = null
        activePhotoBitmap = null
        activePhotoSourceDims = 0 to 0
        viewModel.onViewerPageChanged(pagerState.currentPage)
        if (hasJumpedToInitial) {
            viewModel.onActiveItemChanged(currentItem)
        }
    }
    LaunchedEffect(currentItem?.uri, playerState.durationMs) {
        val item = currentItem ?: return@LaunchedEffect
        if (item.isVideo && playerState.durationMs > 0L) {
            val pendingSeek = com.danielsapps.suite1337.core.gallery.GalleryViewerSessionBridge
                .consumePendingSeekTimestampMs(item.uri.toString())
            if (pendingSeek != null) {
                viewModel.seekTo(pendingSeek.coerceIn(0L, playerState.durationMs))
            }
        }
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
        ui.showSleepTimerDialog ||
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

    com.danielsapps.suite1337.ui.gallery.viewer.MediaViewerSlideshowAndPipEffects(
        activity = activity,
        lifecycleOwner = lifecycleOwner,
        pipHost = pipHost,
        pagerState = pagerState,
        itemCount = state.items.size,
        currentItem = currentItem,
        isInPip = isInPip,
        isPlaying = playerState.isPlaying,
        videoWidth = playerState.videoWidth,
        videoHeight = playerState.videoHeight,
        videoBoundsRect = videoBoundsRect,
        ui = ui,
        onTogglePlayPause = viewModel::togglePlayPause,
        onSeekDeltaMs = viewModel::seekDeltaMs,
        onPauseVideo = viewModel::pauseVideo
    )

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

    val subjectClipper = remember(onnxSessionPool, viewModel.localAiModelRepository, viewModel.localAiImageEngine) {
        if (onnxSessionPool != null && viewModel.localAiModelRepository != null) {
            com.danielsapps.suite1337.ui.gallery.viewer.SubjectClipperController(
                context = context, scope = scope,
                aiRunner = com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner(
                    context, viewModel.localAiModelRepository, onnxSessionPool, viewModel.localAiImageEngine
                ),
                storage = viewModel.scopedStorage ?: com.danielsapps.suite1337.core.storage.ScopedMediaStorage(context),
                transcoder = viewModel.imageFormatTranscoder,
                mountRegistry = mountRegistry,
                remoteStorageCoordinator = viewModel.remoteStorageCoordinatorProvider?.invoke(),
                onShowMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } },
                onMediaSaved = { viewModel.repository.refresh() }
            )
        } else null
    }
    DisposableEffect(subjectClipper) { onDispose { subjectClipper?.dismiss() } }

    fun launchWallpaperPicker(item: GalleryMediaItem) = launchViewerWallpaperPicker(context, resources, viewModel, item) { msg ->
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    fun launchExternalEditor(item: GalleryMediaItem) = launchViewerExternalEditor(context, resources, viewModel, item) { msg ->
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }

    val handleViewerExit: () -> Unit = {
        subjectClipper?.dismiss()
        viewModel.notifyViewerClosing(currentItem)
        if (currentItem?.isVideo == true) {
            viewModel.stopPlaybackForViewerExit()
        }
        onBack()
    }
    BackHandler {
        if (subjectClipper != null && subjectClipper.state !is com.danielsapps.suite1337.ui.gallery.viewer.SubjectClipperState.Idle) {
            subjectClipper.dismiss()
        } else handleViewerExit()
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
                userScrollEnabled = !ui.isVideoControlsLocked &&
                    !ui.isCurrentPageZoomed &&
                    !ui.showQuickCropOverlay &&
                    activeDismissDragPx <= 0f &&
                    !(currentItem?.isVideo == true && settings.videoHorizontalDragSeekEnabled) &&
                    (subjectClipper == null || subjectClipper.state is com.danielsapps.suite1337.ui.gallery.viewer.SubjectClipperState.Idle),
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
                        chapters = state.videoChapters,
                        abLoop = state.abLoop,
                        chromeVisible = ui.chromeVisible && !isInPip,
                        isLocked = ui.isVideoControlsLocked,
                        horizontalDragSeekEnabled = settings.videoHorizontalDragSeekEnabled,
                        canNavigateSiblings = state.items.size > 1,
                        activeDragBrightness = ui.activeDragBrightness,
                        inViewerBoostPercent = if (playerState.activeEngine == com.danielsapps.suite1337.core.player.ActivePlayerEngine.LIB_VLC) {
                            (playerState.vlcVolumePercent - 100).coerceAtLeast(0)
                        } else boosterState.inViewerBoostPercent,
                        liveLevelerMode = effectiveViewerLevelerMode,
                        showLevelerControl = showVolumeBooster,
                        showPipControl = pipHost != null && settings.isFeatureVisible(AppFeature.PIP_PLAYBACK),
                        showBackgroundAudioControl = settings.isFeatureVisible(AppFeature.BACKGROUND_AUDIO) && settings.backgroundAudioEnabled,
                        showShareControl = onSmartShare != null && settings.isFeatureVisible(AppFeature.SMART_SHARE),
                        orientationLockMode = ui.orientationLockMode,
                        sleepTimerRemainingSec = ui.sleepTimerRemainingSec,
                        sleepAtEndOfVideo = ui.sleepAtEndOfVideo,
                        bottomControlsExcludeTopY = if (ui.chromeVisible && !isInPip) ui.bottomActionBarTopY else null,
                        externalHudToast = if (isActivePage) viewerHudToast else null,
                        onClearExternalHudToast = { viewerHudToast = null },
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
                        onLockChanged = { locked -> ui.isVideoControlsLocked = locked },
                        onBrightnessDragged = { nextB ->
                            ui.activeDragBrightness = nextB
                            viewModel.setRememberedViewerBrightnessPercent(
                                com.danielsapps.suite1337.ui.gallery.viewer.OpenedMediaBrightnessPolicy.toRememberedPercent(nextB)
                            )
                        },
                        onInViewerBoostChanged = { pct ->
                            volumeBoosterEngine?.setInViewerSessionBoostPercent("media_viewer", pct)
                        },
                        onVlcOverAmpVolumeChanged = { vlcVol -> viewModel.setVlcOverAmplifiedVolume(vlcVol) },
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
                        onSeekTo = { ms ->
                            viewModel.seekTo(ms)
                            ui.videoInteractionEpoch++
                        },
                        onSeekDeltaMs = { delta ->
                            viewModel.seekDeltaMs(delta)
                            ui.videoInteractionEpoch++
                        },
                        onPrevItem = if (pagerState.currentPage > 0) {
                            { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } }
                        } else null,
                        onNextItem = if (pagerState.currentPage < state.items.lastIndex) {
                            { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } }
                        } else null,
                        onCycleLevelerMode = {
                            volumeBoosterEngine?.cycleLevelerMode()
                        },
                        onOpenTracksAndSync = {
                            ui.showTrackSheet = true
                            ui.videoInteractionEpoch++
                        },
                        onSelectSpeed = {
                            viewModel.setPlaybackSpeed(it)
                            ui.videoInteractionEpoch++
                        },
                        onCycleAspectRatio = {
                            viewModel.cycleVideoScaleMode()
                            ui.videoInteractionEpoch++
                        },
                        onOpenAbLoopControls = {
                            ui.showAbLoopDialog = true
                            ui.videoInteractionEpoch++
                        },
                        onRequestPip = if (pipHost != null) {
                            {
                                val w = playerState.videoWidth.takeIf { it > 0 } ?: item.width.takeIf { it > 0 } ?: 16
                                val h = playerState.videoHeight.takeIf { it > 0 } ?: item.height.takeIf { it > 0 } ?: 9
                                pipHost.requestEnterPip(w, h)
                            }
                        } else null,
                        onPlayAsAudio = {
                            val pos = viewModel.releaseVideoForBackgroundAudioHandoff()
                            if (onPlayAsBackgroundAudio != null) onPlayAsBackgroundAudio(item, pos, playerState.playbackSpeed)
                            else com.danielsapps.suite1337.core.player.BackgroundAudioPlaybackService.startBackgroundPlayback(
                                context, item.uri, item.displayName, pos
                            )
                        },
                        onCycleOrientationLock = { ui.orientationLockMode = ui.orientationLockMode.nextMode() },
                        onOpenSleepTimer = { ui.showSleepTimerDialog = true },
                        onToggleDragSeekMode = { viewModel.setVideoHorizontalDragSeekEnabled(!settings.videoHorizontalDragSeekEnabled) },
                        onEditVideo = { viewModel.pauseVideo(); onEditVideoTrim(item.uri) },
                        onShareVideo = onSmartShare?.let { shareFn -> { viewModel.pauseVideo(); shareFn(listOf(item.uri)) } },
                        onDeleteVideo = { ui.showDeleteDialog = true },
                        onMoreActions = { ui.showActionsSheet = true; ui.videoInteractionEpoch++ },
                        onTryRepair = onTryRepairUri?.takeIf { settings.isFeatureVisible(AppFeature.MEDIA_REPAIR) }
                            ?.let { fn -> { fn(item.uri) } },
                        onSurfaceContainerAvailable = { view ->
                            if (isActivePage) activeVideoSurface = view
                        },
                        onLongPressPausedFrame = if (isActivePage && subjectClipper != null) { pos, sz ->
                            subjectClipper.triggerLongPressClip(item, ui.currentPageScale, pos, sz, null, activeVideoSurface, playerState.isPlaying, 0, false)
                        } else null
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
                        onSelectSpeed = viewModel::setPlaybackSpeed,
                        volumeBoostPercent = boosterState.boostPercent,
                        onOpenVolumeBooster = if (showVolumeBooster) onOpenVolumeBooster else null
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
                        onActivePhotoHasGainmapChanged = if (isActivePage) {
                            { hasGm -> ui.activePhotoHasUltraHdrGainmap = hasGm }
                        } else null,
                        onLongPressSubject = if (isActivePage && subjectClipper != null) { pos, sz ->
                            subjectClipper.triggerLongPressClip(item, ui.currentPageScale, pos, sz, activePhotoBitmap, null, false, ui.photoRotationDeg, ui.photoMirrorHorizontal)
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

        if (subjectClipper != null) {
            com.danielsapps.suite1337.ui.gallery.viewer.SubjectClipperOverlay(
                state = subjectClipper.state,
                onCopyClipboard = subjectClipper::copyCutoutToClipboard,
                onSavePng = subjectClipper::saveTransparentPng,
                onOpenAsLayer = { subjectClipper.openAsLayerInLayerStudio(onOpenCutoutInLayerStudio ?: onOpenLayerStudio) },
                onMakeSticker = subjectClipper::makeSticker,
                onShare = { subjectClipper.shareCutout(onSmartShare) },
                onDismiss = subjectClipper::dismiss,
                modifier = Modifier.fillMaxSize()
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
        localAiImageEngine = viewModel.localAiImageEngine,
        clipEmbeddingDao = clipEmbeddingDao,
        motionPhotoOperations = motionPhotoOperations,
        stickerAndIdPhotoEngine = stickerAndIdPhotoEngine,
        audioRingtoneSetter = audioRingtoneSetter,
        onOpenSimilarPhotoUri = onOpenSimilarPhotoUri,
        launchWallpaperPicker = ::launchWallpaperPicker, launchExternalEditor = ::launchExternalEditor
    )
}
