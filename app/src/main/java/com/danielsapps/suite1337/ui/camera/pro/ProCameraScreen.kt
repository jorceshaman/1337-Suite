package com.danielsapps.suite1337.ui.camera.pro

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielsapps.suite1337.LocalHardwareShutterController
import com.danielsapps.suite1337.LocalMarkTransientSystemLaunch
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.burst.BurstHdrAndNdFuser
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import com.danielsapps.suite1337.core.camera.pro.ProCameraCaptureController
import com.danielsapps.suite1337.core.camera.pro.ProCameraMode
import com.danielsapps.suite1337.core.camera.pro.ProCameraOrientationAndLevelSensor
import com.danielsapps.suite1337.core.camera.pro.ProCameraPreviewAnalyzer
import com.danielsapps.suite1337.core.camera.pro.ProCameraVideoAudioController
import com.danielsapps.suite1337.core.camera.pro.ProCameraViewfinderLutRenderer
import com.danielsapps.suite1337.core.camera.pro.SystemCameraIngestBridge
import com.danielsapps.suite1337.core.camera.pro.SystemCameraIngestFilter
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.camera.photoscan.PhotoScanProCameraHost
import com.danielsapps.suite1337.ui.components.ClippingZebraCanvasOverlay
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-manual `Camera2` + `DngCreator` Pro Camera screen with:
 * - Physical/logical multi-lens switching (`0.6x`/`1x`/`3x`/`5x`/`Front`) & unbinned `50`/`200 MP`
 * - Live RGB+Luma Histogram, Zebra (`95%`/`3%`), Focus Peaking, Spirit Level, Grids, Palm Timer
 * - On-demand `RECORD_AUDIO` Pro Video (`24`/`30`/`60 fps`, Log/10-bit HLG, `.cube` 3D LUT GPU monitor)
 * - `200 MP` / Expert RAW System Pro Camera Auto-Ingest Bridge
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProCameraScreen(
    viewModel: ProCameraViewModel,
    onOpenRawDevelop: ((Uri) -> Unit)?,
    onOpenMediaViewer: (Uri, String?) -> Unit,
    onBack: () -> Unit,
    onOpenAiEnhancer: ((Uri) -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    initialPhotoScanMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val markTransientLaunch = LocalMarkTransientSystemLaunch.current
    val hardwareShutter = LocalHardwareShutterController.current

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val activeLutTable by viewModel.activeLutTable.collectAsStateWithLifecycle()
    val addMeGhostBitmap by viewModel.addMeGhostBitmap.collectAsStateWithLifecycle()
    val onionSkinBitmap by viewModel.onionSkinBitmap.collectAsStateWithLifecycle()
    val photoScanState by viewModel.photoScanCoordinator.state.collectAsStateWithLifecycle()
    LaunchedEffect(initialPhotoScanMode) { if (initialPhotoScanMode) viewModel.setComputationalMode(ProComputationalMode.PHOTO_SCAN) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var cameraPermRequestedOnce by remember { mutableStateOf(false) }

    val cameraPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val micPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.updateRecordAudioPermission(granted = granted, declined = !granted)
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) viewModel.addCustomSafTarget(uri)
    }

    val lutImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importLutFromUri(uri)
    }

    LaunchedEffect(Unit) {
        val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        viewModel.updateRecordAudioPermission(granted = micGranted, declined = false)
        if (!hasCameraPermission && !cameraPermRequestedOnce) {
            cameraPermRequestedOnce = true
            markTransientLaunch()
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.messages.collect { uiText ->
            snackbarHostState.showSnackbar(uiText.asString(context))
        }
    }

    val previewAnalyzer = remember(viewModel) {
        ProCameraPreviewAnalyzer(
            histogramWorkspace = viewModel.histogramWorkspace,
            peakingWorkspace = viewModel.peakingWorkspace,
            onAddMeTelemetry = viewModel::onAddMeTelemetryUpdated,
            onPhotoScanLuma = { l, w, h, ts -> val lv = viewModel.uiState.value.spiritLevel; viewModel.photoScanCoordinator.onPreviewLuma(l, w, h, ts, lv.pitchDeg, lv.rollDeg) }
        )
    }

    DisposableEffect(viewModel, previewAnalyzer) {
        viewModel.onAddMeReferenceChanged = { refLuma, refMask ->
            if (refLuma != null && refMask != null) {
                previewAnalyzer.setAddMeReference(refLuma, refMask)
            } else {
                previewAnalyzer.clearAddMeReference()
            }
        }
        onDispose {
            viewModel.onAddMeReferenceChanged = null
            previewAnalyzer.clearAddMeReference()
        }
    }

    var countdownJob by remember { mutableStateOf<Job?>(null) }
    var recTimerJob by remember { mutableStateOf<Job?>(null) }
    var previewSurface by remember { mutableStateOf<Surface?>(null) }
    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var viewfinderSize by remember { mutableStateOf(IntSize.Zero) }
    var touchReticlePos by remember { mutableStateOf<Offset?>(null) }
    var histGen by remember { mutableLongStateOf(0L) }
    var peakGen by remember { mutableLongStateOf(0L) }

    val videoAudioController = remember(viewModel) {
        ProCameraVideoAudioController(
            context = context.applicationContext,
            scope = scope,
            exportHelper = viewModel.exportHelper,
            mediaEngine = viewModel.mediaEngine,
            onStereoLevelDbfs = { l, r -> viewModel.onStereoLevelUpdated(l, r) },
            onRecordingSaved = { outcome -> viewModel.onCaptureSaved(outcome) },
            onLutBakeProgress = { pct -> viewModel.setLutBakePercent(pct) },
            onLutBakeSaved = { name ->
                viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_lut_bake_done, name))
            },
            onLutBakeError = { msg ->
                viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_lut_bake_error, msg))
            },
            onError = { msg ->
                viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_capture_error, msg))
            }
        )
    }

    var captureControllerRef by remember { mutableStateOf<ProCameraCaptureController?>(null) }
    val levelSensor = remember(viewModel) {
        ProCameraOrientationAndLevelSensor(context.applicationContext) { level ->
            viewModel.onSpiritLevelUpdated(level)
        }
    }

    fun triggerCaptureNow() {
        val current = viewModel.uiState.value
        val controller = captureControllerRef ?: return
        val lens = current.activeLens
        if (current.computationalMode == ProComputationalMode.PHOTO_SCAN && lens != null) {
            val step = BurstHdrAndNdFuser.buildExposureSchedule(ProComputationalMode.PHOTO_SCAN, current.virtualNdStrength, 1, current.meteredIso ?: current.isoValue, current.meteredShutterNs ?: current.shutterNs, lens.isoRange, lens.exposureTimeNsRange, lens.evCompensationRange, lens.evStepRatio, false)
            controller.captureComputationalBurst(current.toCaptureRequestParams(), step, false, { _, _, img, _, _, _ -> viewModel.photoScanCoordinator.onCamera2YuvFrame(img, lens.sensorOrientation) }, {}, { err -> viewModel.emitMessage(UiText.StringResource(R.string.photoscan_error_fusion, err)) })
            return
        }
        if (current.computationalMode == ProComputationalMode.SINGLE || current.mode == ProCameraMode.VIDEO || lens == null) {
            viewModel.setCapturing(true)
            controller.captureStill(current.toCaptureRequestParams(), current.activeSaveTarget)
            return
        }
        val schedule = BurstHdrAndNdFuser.buildExposureSchedule(
            mode = current.computationalMode,
            ndStrength = current.virtualNdStrength,
            astroFrames = current.astroTargetFrames,
            baseIso = if (current.isoAuto) (current.meteredIso ?: current.isoValue) else current.isoValue,
            baseShutterNs = if (current.shutterAuto) (current.meteredShutterNs ?: current.shutterNs) else current.shutterNs,
            isoRange = lens.isoRange,
            exposureRangeNs = lens.exposureTimeNsRange,
            evRange = lens.evCompensationRange,
            evStepRatio = lens.evStepRatio,
            isTripodStable = current.spiritLevel.isTripodStable
        )
        viewModel.burstPipeline.beginBurstSession(
            mode = current.computationalMode,
            captureFormat = current.captureFormat,
            saveTarget = current.activeSaveTarget,
            focalLengthMm = lens.focalLengthMm,
            sensorWidthMm = 6.4f,
            addMeSaveFrameBFlag = current.addMeSaveFrameB
        )
        val maxEdge = if (current.computationalMode == ProComputationalMode.DRIZZLE_48MP) 4032 else 2048
        val preferRaw = current.computationalMode in setOf(ProComputationalMode.HDR_PLUS, ProComputationalMode.NIGHT_SIGHT) &&
            current.captureFormat.includesRaw && lens.supportsRawSensor
        controller.captureComputationalBurst(
            params = current.toCaptureRequestParams(),
            schedule = schedule,
            preferRaw = preferRaw,
            onFrame = { idx, total, img, res, step, chars ->
                viewModel.burstPipeline.onBurstFrameArrived(idx, total, img, res, step, chars, maxEdge)
            },
            onComplete = {
                viewModel.burstPipeline.finalizeBurstCapture { sNs, eNs ->
                    levelSensor.gyroRingBuffer.samplesBetween(sNs, eNs)
                }
            },
            onAbort = { reason ->
                viewModel.burstPipeline.abortActiveCaptureOnly()
                viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_capture_error, reason))
            }
        )
    }

    fun startCountdownThenCapture(seconds: Int, fromPalm: Boolean) {
        if (countdownJob?.isActive == true) return
        countdownJob = scope.launch {
            for (rem in seconds downTo 1) {
                viewModel.setCountdown(rem, fromPalm)
                delay(1000L)
            }
            viewModel.setCountdown(null, false)
            triggerCaptureNow()
        }
    }

    val captureController = remember(viewModel) {
        ProCameraCaptureController(
            context = context.applicationContext,
            scope = scope,
            exportHelper = viewModel.exportHelper,
            previewAnalyzer = previewAnalyzer,
            onPalmTriggered = {
                scope.launch {
                    val s = viewModel.uiState.value
                    if (s.palmGestureEnabled && s.mode == ProCameraMode.PHOTO && !s.isCapturing && s.countdownSeconds == null) {
                        startCountdownThenCapture(3, fromPalm = true)
                    }
                }
            },
            onCaptureSaved = { outcome -> viewModel.onCaptureSaved(outcome) },
            onError = { msg ->
                viewModel.setCapturing(false)
                viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_capture_error, msg))
            },
            onHlgUnsupportedFallback = { viewModel.setHlgFallbackActive(true) },
            onMeteringUpdated = { iso, shutter -> viewModel.onMeteringUpdated(iso, shutter) }
        )
    }
    LaunchedEffect(captureController) { captureControllerRef = captureController }

    val ingestBridge = remember(viewModel) {
        SystemCameraIngestBridge(
            context = context.applicationContext,
            scope = scope,
            exportHelper = viewModel.exportHelper,
            onShotsImported = { shots -> viewModel.appendImportedShots(shots) }
        )
    }

    val lutRenderer = remember {
        ProCameraViewfinderLutRenderer(
            onRequestRender = { glViewRef?.requestRender() },
            onSurfaceReady = { _, surf, _, _ -> previewSurface = surf },
            onSurfaceDestroyed = { previewSurface = null }
        )
    }

    LaunchedEffect(activeLutTable, state.lutIntensity) {
        lutRenderer.setLutTable(activeLutTable, state.lutIntensity)
    }

    // Request RECORD_AUDIO strictly on demand when switching into Pro Video mode with audio enabled.
    LaunchedEffect(state.mode, state.videoAudioEnabled, state.hasRecordAudioPermission, state.micPermissionDeclined) {
        val policy = state.videoAudioPolicy
        if (policy.shouldRequestPermission && hasCameraPermission) {
            markTransientLaunch()
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Drive preview stereo audio meter only in Video mode when RECORD_AUDIO is granted and idle.
    LaunchedEffect(state.mode, state.videoAudioPolicy.recordAudioTrack, state.videoMicSource, state.isRecording, hasCameraPermission) {
        if (hasCameraPermission && state.mode == ProCameraMode.VIDEO && state.videoAudioPolicy.recordAudioTrack && !state.isRecording) {
            videoAudioController.startPreviewAudioMeter(state.videoMicSource, enabled = true)
        } else if (!state.isRecording) {
            videoAudioController.stopPreviewAudioMeter()
        }
    }

    // Periodically pull generation ticks from zero-allocation analyzer buffers.
    LaunchedEffect(state.showHistogram, state.showZebra, state.peakingColor) {
        while (true) {
            if (state.showHistogram || state.showZebra) histGen = viewModel.histogramWorkspace.generation
            if (state.peakingColor != com.danielsapps.suite1337.core.camera.pro.FocusPeakingColor.OFF) {
                peakGen = viewModel.peakingWorkspace.generation
            }
            delay(85L)
        }
    }

    // Open & configure Camera2 whenever lens, mode, computational mode, format, resolution, or GL surface changes.
    LaunchedEffect(
        hasCameraPermission,
        previewSurface,
        state.selectedLensIndex,
        state.mode,
        state.computationalMode,
        state.captureFormat,
        state.resolutionTier,
        state.videoColorProfile,
        state.videoFps,
        state.lenses.size
    ) {
        val surf = previewSurface ?: return@LaunchedEffect
        val lens = state.activeLens ?: return@LaunchedEffect
        if (!hasCameraPermission || state.isRecording) return@LaunchedEffect
        lutRenderer.updatePreviewGeometry(lens.sensorOrientation, lens.isFrontFacing, 1920, 1080)
        captureController.openAndConfigure(lens, surf, state.toCaptureRequestParams())
    }

    // Push live manual parameter changes without recreating the capture session.
    LaunchedEffect(
        state.isoAuto, state.isoValue, state.shutterAuto, state.shutterNs, state.evStepIndex,
        state.aeAfLocked, state.wbPreset, state.wbKelvin, state.wbTint, state.focusAuto,
        state.focusDistanceDiopters, state.showHistogram, state.showZebra, state.peakingColor,
        state.palmGestureEnabled, state.spiritLevel.exifOrientationDegrees
    ) {
        captureController.updateParams(state.toCaptureRequestParams())
    }

    fun startOrStopVideoRecording() {
        val lens = state.activeLens ?: return
        val pSurf = previewSurface ?: return
        if (state.isRecording) {
            recTimerJob?.cancel()
            recTimerJob = null
            videoAudioController.stopAndFinalizeRecording()
            viewModel.setRecordingState(false, 0)
            captureController.openAndConfigure(lens, pSurf, state.toCaptureRequestParams())
            return
        }
        val policy = state.videoAudioPolicy
        if (policy.shouldRequestPermission) {
            markTransientLaunch()
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        val recSurface = videoAudioController.prepareRecorder(
            fps = state.videoFps,
            colorProfile = state.videoColorProfile,
            recordAudioTrack = policy.recordAudioTrack,
            micSource = state.videoMicSource,
            saveTarget = state.activeSaveTarget,
            lutFilePath = state.selectedLut?.filePath,
            lutOutputMode = state.videoLutOutputMode,
            orientationHintDeg = (lens.sensorOrientation + state.spiritLevel.exifOrientationDegrees) % 360
        ) ?: return
        captureController.openAndConfigure(lens, pSurf, state.toCaptureRequestParams(), videoRecordSurf = recSurface)
        scope.launch {
            delay(220L)
            if (videoAudioController.startPreparedRecording(policy.recordAudioTrack)) {
                viewModel.setRecordingState(true, 0)
                recTimerJob = scope.launch {
                    var elapsed = 0
                    while (viewModel.uiState.value.isRecording) {
                        delay(1000L)
                        elapsed++
                        viewModel.setRecordingState(true, elapsed)
                    }
                }
            }
        }
    }

    fun handleShutterAction() {
        if (!hasCameraPermission) {
            markTransientLaunch()
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        if (state.mode == ProCameraMode.VIDEO) {
            startOrStopVideoRecording()
            return
        }
        if (countdownJob?.isActive == true) {
            countdownJob?.cancel()
            countdownJob = null
            viewModel.setCountdown(null, false)
            return
        }
        if (state.selfTimer.seconds > 0) {
            startCountdownThenCapture(state.selfTimer.seconds, fromPalm = false)
        } else {
            triggerCaptureNow()
        }
    }

    // Wire hardware volume shutter strictly while this screen is active and enabled.
    DisposableEffect(hardwareShutter, state.volumeShutterEnabled, hasCameraPermission) {
        hardwareShutter?.onVolumeShutter = if (state.volumeShutterEnabled && hasCameraPermission) {
            {
                handleShutterAction()
                true
            }
        } else null
        onDispose { hardwareShutter?.onVolumeShutter = null }
    }

    // Deterministic lifecycle teardown on ON_STOP and resume on ON_RESUME.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    glViewRef?.onResume()
                    if (viewModel.uiState.value.showSpiritLevel) levelSensor.start()
                    ingestBridge.resumeObserverIfActive()
                    val micNow = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (micNow && !viewModel.uiState.value.hasRecordAudioPermission) {
                        viewModel.updateRecordAudioPermission(granted = true, declined = false)
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    countdownJob?.cancel()
                    recTimerJob?.cancel()
                    if (videoAudioController.isRecording) {
                        videoAudioController.stopAndFinalizeRecording()
                        viewModel.setRecordingState(false, 0)
                    } else {
                        videoAudioController.releaseAll()
                    }
                    viewModel.onScreenStopped()
                    levelSensor.stop()
                    captureController.closeAll()
                    ingestBridge.unregisterObserverOnStop()
                    glViewRef?.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            countdownJob?.cancel()
            recTimerJob?.cancel()
            levelSensor.stop()
            videoAudioController.releaseAll()
            captureController.closeAll()
            ingestBridge.stopSession()
            val gv = glViewRef
            gv?.queueEvent { lutRenderer.releaseGlResources() }
        }
    }

    LaunchedEffect(state.showSpiritLevel, state.computationalMode, state.activeLens?.sensorOrientation) {
        previewAnalyzer.setPhotoScanActive(state.computationalMode == ProComputationalMode.PHOTO_SCAN, state.activeLens?.sensorOrientation ?: 90)
        if (state.showSpiritLevel || state.computationalMode == ProComputationalMode.PHOTO_SCAN) {
            levelSensor.start()
        } else if (state.computationalMode == ProComputationalMode.ASTRO_TRIPOD ||
            state.computationalMode != ProComputationalMode.SINGLE
        ) {
            levelSensor.startGyroOnly()
        } else {
            levelSensor.stop()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color.Black,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        modifier = modifier.fillMaxSize()
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding).background(Color.Black)) {
            if (!hasCameraPermission) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.pro_camera_perm_camera_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.pro_camera_perm_camera_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                    Button(
                        onClick = {
                            markTransientLaunch()
                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.pro_camera_perm_camera_grant))
                    }
                }
            } else {
                // GL ES 3.0 viewfinder with RENDERMODE_WHEN_DIRTY & zero-latency 3D .cube LUT monitor
                AndroidView(
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(3)
                            preserveEGLContextOnPause = true
                            setRenderer(lutRenderer)
                            renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                            glViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .onSizeChanged { viewfinderSize = it }
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                touchReticlePos = offset
                                if (viewfinderSize.width > 0 && viewfinderSize.height > 0) {
                                    captureController.setTouchMeterPoint(
                                        offset.x / viewfinderSize.width.toFloat(),
                                        offset.y / viewfinderSize.height.toFloat()
                                    )
                                }
                            }
                        }
                )

                // Viewfinder assists
                AddMeAndOnionViewfinderOverlay(
                    state = state,
                    addMeGhostBitmap = addMeGhostBitmap,
                    onionSkinBitmap = onionSkinBitmap,
                    onGhostAlphaChange = viewModel::setAddMeGhostAlpha,
                    onToggleSaveFrameB = viewModel::setAddMeSaveFrameB,
                    onRetakeFrameA = viewModel::retakeAddMeFrameA,
                    onCancelAddMe = viewModel::cancelAddMeSession,
                    modifier = Modifier.fillMaxSize()
                )
                ProFramingGridOverlay(mode = state.framingGrid, modifier = Modifier.fillMaxSize())
                if (state.showZebra) {
                    ClippingZebraCanvasOverlay(
                        workspace = viewModel.histogramWorkspace,
                        generation = histGen,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                ProFocusPeakingOverlay(
                    workspace = viewModel.peakingWorkspace,
                    generation = peakGen,
                    peakingColor = state.peakingColor,
                    modifier = Modifier.fillMaxSize()
                )
                if (state.showSpiritLevel) {
                    ProSpiritLevelOverlay(
                        level = state.spiritLevel,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                touchReticlePos?.let { pt ->
                    ProTouchFocusReticle(
                        locked = state.aeAfLocked,
                        modifier = Modifier
                            .padding(start = 0.dp, top = 0.dp)
                            .align(Alignment.TopStart)
                            .let { m ->
                                m.then(
                                    Modifier.padding(
                                        start = (pt.x / context.resources.displayMetrics.density - 32f).coerceAtLeast(0f).dp,
                                        top = (pt.y / context.resources.displayMetrics.density - 32f).coerceAtLeast(0f).dp
                                    )
                                )
                            }
                    )
                }
                state.countdownSeconds?.let { sec ->
                    ProCountdownOverlay(
                        seconds = sec,
                        fromPalm = state.palmCountdownActive,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }

            if (state.computationalMode == ProComputationalMode.PHOTO_SCAN && hasCameraPermission) {
                PhotoScanProCameraHost(coordinator = viewModel.photoScanCoordinator, state = photoScanState, saveTargets = state.saveTargets, selectedSaveTargetId = state.selectedSaveTargetId, onSelectSaveTarget = viewModel::setSaveTarget, onTriggerAutoCapture = ::triggerCaptureNow, onOpenAiEnhancer = onOpenAiEnhancer, onBack = onBack, modifier = Modifier.fillMaxSize())
            }
            TopHudAndBadges(
                state = state,
                hasCameraPermission = hasCameraPermission,
                histogramWorkspace = viewModel.histogramWorkspace,
                histGen = histGen,
                onBack = onBack,
                onOpenIngest = { viewModel.setShowIngestSheet(true) },
                onOpenSettings = { viewModel.setShowSettingsSheet(true) },
                onToggleZebra = { viewModel.setShowZebra(!state.showZebra) },
                photoScanGlareRemovalEnabled = photoScanState.guideUpdate.glareRemovalEnabled,
                onTogglePhotoScanGlareRemoval = { viewModel.photoScanCoordinator.toggleGlareRemoval() },
                modifier = Modifier.align(Alignment.TopCenter)
            )

            // Bottom tactile manual control panel
            ProCameraControlsPanel(
                state = state,
                onSelectLens = viewModel::selectLens,
                onSelectMode = viewModel::setMode,
                onSelectControlTab = viewModel::setActiveControlTab,
                onIsoChange = viewModel::setIso,
                onShutterChange = viewModel::setShutter,
                onEvChange = viewModel::setEvStepIndex,
                onWbPresetChange = viewModel::setWbPreset,
                onWbKelvinChange = viewModel::setWbKelvin,
                onWbTintChange = viewModel::setWbTint,
                onFocusChange = viewModel::setFocus,
                onToggleAeAfLock = { viewModel.setAeAfLocked(!state.aeAfLocked) },
                onLoadPreset = viewModel::loadPresetSlot,
                onSavePreset = viewModel::savePresetSlot,
                onShutterOrRecordClick = ::handleShutterAction,
                onOpenLastCapture = {
                    val last = state.lastCapture ?: return@ProCameraControlsPanel
                    onOpenMediaViewer(last.primaryUri, last.mimeType)
                },
                onDevelopLastRaw = onOpenRawDevelop?.let { openRaw ->
                    {
                        val last = state.lastCapture ?: return@let
                        openRaw(last.primaryUri)
                    }
                },
                onSelectComputationalMode = viewModel::setComputationalMode,
                onSelectVirtualNd = viewModel::setVirtualNdStrength,
                onSelectMultiExpBlend = viewModel::setMultiExposureBlendMode,
                onSelectMultiExpTarget = viewModel::setMultiExposureTargetShots,
                onOnionAlphaChange = viewModel::setOnionSkinAlpha,
                onFinishMultiExposure = viewModel::finishMultiExposureNow,
                onResetMultiExposure = viewModel::resetMultiExposure,
                onSelectAstroFrames = viewModel::setAstroTargetFrames,
                onOpenQueue = onOpenQueue,
                onOpenAiEnhancer = onOpenAiEnhancer?.let { openAi ->
                    {
                        val last = state.lastCapture ?: return@let
                        openAi(last.primaryUri)
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
            )
        }
    }

    if (state.showSettingsSheet) {
        ProCameraSettingsSheet(
            state = state,
            onSelectFormat = viewModel::setCaptureFormat,
            onSelectResolutionTier = viewModel::setResolutionTier,
            onSelectSaveTarget = viewModel::setSaveTarget,
            onPickCustomFolder = {
                markTransientLaunch()
                safFolderLauncher.launch(null)
            },
            onSelectPeakingColor = viewModel::setPeakingColor,
            onToggleZebra = viewModel::setShowZebra,
            onToggleHistogram = viewModel::setShowHistogram,
            onToggleSpiritLevel = viewModel::setShowSpiritLevel,
            onSelectFramingGrid = viewModel::setFramingGrid,
            onSelectSelfTimer = viewModel::setSelfTimer,
            onTogglePalmGesture = viewModel::setPalmGestureEnabled,
            onToggleVolumeShutter = viewModel::setVolumeShutterEnabled,
            onSelectVideoProfile = viewModel::setVideoColorProfile,
            onSelectVideoFps = viewModel::setVideoFps,
            onSelectMicSource = viewModel::setVideoMicSource,
            onToggleVideoAudio = viewModel::setVideoAudioEnabled,
            onSelectLut = viewModel::selectLut,
            onImportLut = {
                markTransientLaunch()
                lutImportLauncher.launch(arrayOf("*/*"))
            },
            onSelectLutOutputMode = viewModel::setVideoLutOutputMode,
            onDismiss = { viewModel.setShowSettingsSheet(false) }
        )
    }

    if (state.showIngestSheet) {
        SystemCameraIngestSheet(
            state = state,
            hasSamsungCamera = ingestBridge.isPackageInstalled(SystemCameraIngestFilter.PKG_SAMSUNG_CAMERA),
            hasExpertRaw = ingestBridge.isPackageInstalled(SystemCameraIngestFilter.PKG_SAMSUNG_EXPERT_RAW),
            onToggleAutoImport = viewModel::setIngestAutoImport,
            onToggleMoveOriginal = viewModel::setIngestMoveOriginal,
            onLaunchTarget = { target ->
                val intent = ingestBridge.buildLaunchIntent(target)
                if (intent.resolveActivity(context.packageManager) != null) {
                    ingestBridge.startSession(
                        target = state.activeSaveTarget,
                        autoImport = state.ingestAutoImport,
                        moveImportedOriginal = state.ingestMoveOriginal
                    )
                    viewModel.setIngestSessionActive(true)
                    viewModel.setShowIngestSheet(false)
                    markTransientLaunch()
                    context.startActivity(intent)
                } else {
                    viewModel.emitMessage(UiText.StringResource(R.string.pro_camera_ingest_no_camera))
                }
            },
            onStopMonitoring = {
                ingestBridge.stopSession()
                viewModel.setIngestSessionActive(false)
            },
            onOpenImportedShot = { uri, mime, isDng ->
                viewModel.setShowIngestSheet(false)
                if (isDng && onOpenRawDevelop != null) {
                    onOpenRawDevelop(uri)
                } else {
                    onOpenMediaViewer(uri, mime)
                }
            },
            onDismiss = { viewModel.setShowIngestSheet(false) }
        )
    }
}
