package com.danielsapps.suite1337.ui.scanner

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.photoscan.PhotoScanSessionState
import com.danielsapps.suite1337.core.camera.pro.ProCameraOrientationAndLevelSensor
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuadDetector
import com.danielsapps.suite1337.core.pdf.scanner.AutoscanAndTurnPageStateMachine
import com.danielsapps.suite1337.core.pdf.scanner.BookReadingOrder
import com.danielsapps.suite1337.core.pdf.scanner.ScannerAutoTriggerMode
import com.danielsapps.suite1337.core.pdf.scanner.ScannerCapturePreset
import com.danielsapps.suite1337.core.pdf.scanner.TurnPagePhase
import com.danielsapps.suite1337.ui.camera.photoscan.PhotoScanCaptureOverlay
import com.danielsapps.suite1337.ui.camera.photoscan.PhotoScanGlareToggleChip
import com.danielsapps.suite1337.ui.components.StatusBadgeChip
import com.danielsapps.suite1337.ui.settings.components.SettingsDropdownRow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live `Camera2` scanner viewfinder with real-time quad tracking, stability countdown
 * **Hands-Free Autoscan**, **"Turn Page to Auto Capture"** continuous book motion triggering,
 * and 6 capture presets (`Document/Receipt`, `Book Dual-Page`, `ID/Passport 1:1`,
 * `Multi-Card Collage`, `Whiteboard/Slide`, `Business Card -> .vcf`).
 *
 * Deterministically closes `CameraCaptureSession`, `CameraDevice`, both `ImageReader`s, and the
 * `HandlerThread` on `ON_STOP` and `DisposableEffect.onDispose`.
 */
@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("MissingPermission")
@Composable
fun LiveAutoscanCameraPane(
    activePreset: ScannerCapturePreset,
    autoTriggerMode: ScannerAutoTriggerMode,
    bookReadingOrder: BookReadingOrder,
    capturedPageCount: Int,
    onSelectPreset: (ScannerCapturePreset) -> Unit,
    onSelectTriggerMode: (ScannerAutoTriggerMode) -> Unit,
    onSelectBookReadingOrder: (BookReadingOrder) -> Unit,
    onBitmapCaptured: (Bitmap, Boolean) -> Unit,
    onError: () -> Unit,
    onClose: () -> Unit,
    isPhotoScanEnabled: Boolean = true,
    photoScanState: PhotoScanSessionState? = null,
    onTogglePhotoScanGlareRemoval: () -> Unit = {},
    onPhotoScanPreviewLuma: (FloatArray, Int, Int, Long, Float, Float) -> Unit = { _, _, _, _, _, _ -> },
    onPhotoScanOrientationChanged: (Float, Float) -> Unit = { _, _ -> },
    onPhotoScanAutoCaptureDispatched: (Int) -> Unit = {},
    onPhotoScanBitmapCaptured: (Bitmap) -> Unit = {},
    onCancelPhotoScan: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var cameraDevice by remember { mutableStateOf<CameraDevice?>(null) }
    var captureSession by remember { mutableStateOf<CameraCaptureSession?>(null) }
    var jpegReader by remember { mutableStateOf<ImageReader?>(null) }
    var analysisReader by remember { mutableStateOf<ImageReader?>(null) }
    var previewSurfaceRef by remember { mutableStateOf<Surface?>(null) }
    var sensorOrientation by remember { mutableIntStateOf(90) }
    val isCapturing = remember { AtomicBoolean(false) }
    var textureRef by remember { mutableStateOf<TextureView?>(null) }

    var liveQuad by remember { mutableStateOf<DocumentQuad?>(null) }
    var livePhase by remember { mutableStateOf(TurnPagePhase.SEEKING_INITIAL_STABILITY) }
    var countdownProgress by remember { mutableFloatStateOf(0f) }
    var countdownRemainingSec by remember { mutableFloatStateOf(0f) }
    var liveBlurry by remember { mutableStateOf(false) }

    val stateMachine = remember { AutoscanAndTurnPageStateMachine() }
    val prevLumaGridRef = remember { arrayOfNulls<FloatArray>(1) }
    val lastAnalysisTimeRef = remember { longArrayOf(0L) }
    val latestAnglesRef = remember { floatArrayOf(0f, 0f) }
    val photoScanLumaRef = remember { FloatArray(64 * 48) }
    val currentPresetRef = remember { mutableStateOf(activePreset) }
    val currentTriggerRef = remember { mutableStateOf(autoTriggerMode) }
    val currentCountRef = remember { mutableIntStateOf(capturedPageCount) }
    val currentPhotoScanStateRef = remember { mutableStateOf(photoScanState) }
    currentPresetRef.value = activePreset
    currentTriggerRef.value = autoTriggerMode
    currentCountRef.value = capturedPageCount
    currentPhotoScanStateRef.value = photoScanState

    val photoScanLevelSensor = remember {
        ProCameraOrientationAndLevelSensor(context.applicationContext) { lvl ->
            latestAnglesRef[0] = lvl.pitchDeg
            latestAnglesRef[1] = lvl.rollDeg
            onPhotoScanOrientationChanged(lvl.pitchDeg, lvl.rollDeg)
        }
    }

    LaunchedEffect(activePreset) {
        if (activePreset == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE) {
            photoScanLevelSensor.start()
        } else {
            photoScanLevelSensor.stop()
            onCancelPhotoScan()
        }
    }

    LaunchedEffect(autoTriggerMode) {
        stateMachine.mode = autoTriggerMode
        livePhase = stateMachine.phase
        countdownProgress = 0f
    }

    val cameraThread = remember { HandlerThread("SuiteDocAutoscanCam").apply { start() } }
    val cameraHandler = remember(cameraThread) { Handler(cameraThread.looper) }

    fun releaseCamera() {
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { jpegReader?.close() }
        jpegReader = null
        runCatching { analysisReader?.close() }
        analysisReader = null
        runCatching { previewSurfaceRef?.release() }
        previewSurfaceRef = null
        isCapturing.set(false)
    }

    fun triggerStillCapture(fromAutoTrigger: Boolean) {
        val dev = cameraDevice ?: return
        val sess = captureSession ?: return
        val rdr = jpegReader ?: return
        if (!isCapturing.compareAndSet(false, true)) return
        runCatching {
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(rdr.surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                if (currentPresetRef.value == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE &&
                    currentPhotoScanStateRef.value?.guideUpdate?.baseQuad != null
                ) {
                    set(CaptureRequest.CONTROL_AE_LOCK, true)
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                }
            }
            sess.capture(req.build(), null, cameraHandler)
            if (!fromAutoTrigger) {
                stateMachine.onManualCaptureCompleted(System.currentTimeMillis())
                livePhase = stateMachine.phase
            }
        }.onFailure {
            isCapturing.set(false)
            onError()
        }
    }

    fun startCameraPreview(surfaceTexture: SurfaceTexture) {
        releaseCamera()
        runCatching {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                val chars = manager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull() ?: run { onError(); return }
            val chars = manager.getCameraCharacteristics(cameraId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = streamMap?.getOutputSizes(ImageFormat.JPEG).orEmpty()
            val chosenJpeg = jpegSizes
                .filter { maxOf(it.width, it.height) <= 2400 }
                .maxByOrNull { it.width * it.height }
                ?: jpegSizes.firstOrNull()
            val readerW = chosenJpeg?.width ?: 1920
            val readerH = chosenJpeg?.height ?: 1080
            surfaceTexture.setDefaultBufferSize(minOf(readerW, 1280), minOf(readerH, 960))

            val stillReader = ImageReader.newInstance(readerW, readerH, ImageFormat.JPEG, 2)
            jpegReader = stillReader
            stillReader.setOnImageAvailableListener({ r ->
                val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (raw != null) {
                        val matrix = Matrix().apply { postRotate(sensorOrientation.toFloat()) }
                        val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
                        if (rotated !== raw) raw.recycle()
                        if (currentPresetRef.value == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE) {
                            onPhotoScanBitmapCaptured(rotated)
                        } else {
                            val keepOpen = currentTriggerRef.value == ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE ||
                                currentPresetRef.value == ScannerCapturePreset.DOCUMENT_RECEIPT &&
                                currentTriggerRef.value == ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN ||
                                (currentPresetRef.value == ScannerCapturePreset.ID_PASSPORT_CARD && currentCountRef.value < 1) ||
                                (currentPresetRef.value == ScannerCapturePreset.MULTI_ITEM_COLLAGE && currentCountRef.value < 7)
                            onBitmapCaptured(rotated, keepOpen)
                        }
                    }
                } finally {
                    image.close()
                    isCapturing.set(false)
                }
            }, cameraHandler)

            val yuvSizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val chosenYuv = yuvSizes
                .filter { maxOf(it.width, it.height) <= 480 }
                .minByOrNull { absDiff(maxOf(it.width, it.height), 240) }
                ?: yuvSizes.minByOrNull { it.width * it.height }
            val aW = chosenYuv?.width ?: 320
            val aH = chosenYuv?.height ?: 240
            val yuvReader = ImageReader.newInstance(aW, aH, ImageFormat.YUV_420_888, 2)
            analysisReader = yuvReader
            yuvReader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val nowMs = System.currentTimeMillis()
                    if (currentPresetRef.value == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE) {
                        if (nowMs - lastAnalysisTimeRef[0] < 80L) return@setOnImageAvailableListener
                        lastAnalysisTimeRef[0] = nowMs
                        if (isCapturing.get()) return@setOnImageAvailableListener
                        sampleRotatedYuvLumaInto(img, sensorOrientation, photoScanLumaRef, 64, 48)
                        onPhotoScanPreviewLuma(photoScanLumaRef, 64, 48, nowMs, latestAnglesRef[0], latestAnglesRef[1])
                        return@setOnImageAvailableListener
                    }
                    if (nowMs - lastAnalysisTimeRef[0] < 130L) return@setOnImageAvailableListener
                    lastAnalysisTimeRef[0] = nowMs
                    if (isCapturing.get()) return@setOnImageAvailableListener

                    val (argb, lumaGrid) = sampleRotatedYuvFrame(img, sensorOrientation)
                    val metrics = AutoscanAndTurnPageStateMachine.computeMetricsFromLumaGrid(
                        lumaGrid, prevLumaGridRef[0]
                    )
                    prevLumaGridRef[0] = metrics.lumaGrid
                    val detected = DocumentQuadDetector.detectDocumentQuad(argb.pixels, argb.width, argb.height)
                    val valid = AutoscanAndTurnPageStateMachine.isQuadReasonableForAutoscan(detected)

                    val eval = stateMachine.onFrame(
                        timestampMs = nowMs,
                        detectedQuad = if (valid) detected else null,
                        quadValid = valid,
                        interFrameLumaDelta = metrics.interFrameLumaDelta,
                        sharpnessScore = metrics.sharpnessScore
                    )
                    liveQuad = if (valid) detected else null
                    livePhase = eval.phase
                    countdownProgress = eval.countdownProgress
                    countdownRemainingSec = eval.countdownSecondsRemaining
                    liveBlurry = eval.isBlurry

                    if (eval.fireCapture) {
                        triggerStillCapture(fromAutoTrigger = true)
                    }
                } finally {
                    img.close()
                }
            }, cameraHandler)

            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        cameraDevice = device
                        val previewSurface = Surface(surfaceTexture)
                        previewSurfaceRef = previewSurface
                        @Suppress("DEPRECATION")
                        runCatching {
                            device.createCaptureSession(
                                listOf(previewSurface, stillReader.surface, yuvReader.surface),
                                object : CameraCaptureSession.StateCallback() {
                                    override fun onConfigured(session: CameraCaptureSession) {
                                        captureSession = session
                                        val req = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                            addTarget(previewSurface)
                                            addTarget(yuvReader.surface)
                                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                        }
                                        runCatching { session.setRepeatingRequest(req.build(), null, cameraHandler) }
                                    }

                                    override fun onConfigureFailed(session: CameraCaptureSession) = onError()
                                },
                                cameraHandler
                            )
                        }.onFailure { onError() }
                    }

                    override fun onDisconnected(device: CameraDevice) = releaseCamera()

                    override fun onError(device: CameraDevice, error: Int) {
                        releaseCamera()
                        onError()
                    }
                },
                cameraHandler
            )
        }.onFailure { onError() }
    }

    val isPhotoScanLocked = activePreset == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE &&
        photoScanState?.guideUpdate?.baseQuad != null
    LaunchedEffect(isPhotoScanLocked, captureSession, cameraDevice, previewSurfaceRef, analysisReader) {
        val dev = cameraDevice ?: return@LaunchedEffect
        val sess = captureSession ?: return@LaunchedEffect
        val pSurf = previewSurfaceRef ?: return@LaunchedEffect
        val yuvSurf = analysisReader?.surface ?: return@LaunchedEffect
        runCatching {
            val req = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(pSurf)
                addTarget(yuvSurf)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_LOCK, isPhotoScanLocked)
                set(CaptureRequest.CONTROL_AWB_LOCK, isPhotoScanLocked)
            }
            sess.setRepeatingRequest(req.build(), null, cameraHandler)
        }
    }

    LaunchedEffect(photoScanState?.guideUpdate?.triggerAutoCaptureDotIndex) {
        val dotIdx = photoScanState?.guideUpdate?.triggerAutoCaptureDotIndex ?: return@LaunchedEffect
        onPhotoScanAutoCaptureDispatched(dotIdx)
        triggerStillCapture(fromAutoTrigger = true)
    }

    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                photoScanLevelSensor.stop()
                releaseCamera()
            } else if (event == Lifecycle.Event.ON_START) {
                if (currentPresetRef.value == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE) {
                    photoScanLevelSensor.start()
                }
                val st = textureRef?.surfaceTexture
                if (st != null && cameraDevice == null) {
                    startCameraPreview(st)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(obs)
            photoScanLevelSensor.stop()
            releaseCamera()
            runCatching { cameraThread.quitSafely() }
        }
    }

    Box(modifier = modifier.background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                TextureView(ctx).apply {
                    textureRef = this
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            startCameraPreview(st)
                        }
                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            releaseCamera()
                            return true
                        }
                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        )

        if (activePreset == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE && photoScanState != null) {
            PhotoScanCaptureOverlay(
                state = photoScanState,
                onCancel = onCancelPhotoScan,
                topBannerPaddingDp = 136,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Live tracked quad boundary overlay + optional book center-spine guide
            val accent = if (livePhase == TurnPagePhase.COUNTDOWN) Color(0xFF4CAF50) else Color(0xFF29B6F6)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val q = liveQuad
                if (q != null) {
                    val pts = q.asList().map { Offset(it.x * size.width, it.y * size.height) }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        lineTo(pts[1].x, pts[1].y)
                        lineTo(pts[2].x, pts[2].y)
                        lineTo(pts[3].x, pts[3].y)
                        close()
                    }
                    drawPath(path, color = accent.copy(alpha = 0.16f))
                    drawPath(path, color = accent, style = Stroke(width = 3.dp.toPx()))
                    pts.forEach { drawCircle(accent, radius = 6.dp.toPx(), center = it) }
                }
                if (activePreset == ScannerCapturePreset.BOOK_DUAL_PAGE) {
                    val midX = size.width * 0.5f
                    drawLine(
                        color = Color.Yellow.copy(alpha = 0.72f),
                        start = Offset(midX, size.height * 0.12f),
                        end = Offset(midX, size.height * 0.80f),
                        strokeWidth = 2.dp.toPx()
                    )
                }
            }
        }

        // Top controls: preset + trigger dropdown + live phase status badge
        Surface(
            color = Color.Black.copy(alpha = 0.65f),
            shape = RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val visiblePresets = remember(isPhotoScanEnabled) {
                    ScannerCapturePreset.entries.filter {
                        it != ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE || isPhotoScanEnabled
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SettingsDropdownRow(
                        title = stringResource(R.string.doc_scan_preset_label),
                        options = visiblePresets,
                        selectedOption = activePreset,
                        optionLabel = { resources.getString(presetLabelRes(it)) },
                        onOptionSelected = onSelectPreset,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (activePreset == ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE && photoScanState != null) {
                        PhotoScanGlareToggleChip(
                            enabled = photoScanState.guideUpdate.glareRemovalEnabled,
                            onToggle = onTogglePhotoScanGlareRemoval
                        )
                    } else {
                        SettingsDropdownRow(
                            title = stringResource(R.string.doc_scan_trigger_label),
                            options = ScannerAutoTriggerMode.entries.toList(),
                            selectedOption = autoTriggerMode,
                            optionLabel = { resources.getString(triggerLabelRes(it)) },
                            onOptionSelected = onSelectTriggerMode,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                }

                if (activePreset == ScannerCapturePreset.BOOK_DUAL_PAGE) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = bookReadingOrder == BookReadingOrder.LTR,
                            onClick = { onSelectBookReadingOrder(BookReadingOrder.LTR) },
                            label = { Text(stringResource(R.string.doc_scan_book_ltr)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                        FilterChip(
                            selected = bookReadingOrder == BookReadingOrder.RTL,
                            onClick = { onSelectBookReadingOrder(BookReadingOrder.RTL) },
                            label = { Text(stringResource(R.string.doc_scan_book_rtl)) },
                            modifier = Modifier.heightIn(min = 48.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (livePhase == TurnPagePhase.COUNTDOWN && countdownProgress > 0f) {
                        CircularProgressIndicator(
                            progress = { countdownProgress },
                            modifier = Modifier.size(20.dp),
                            color = Color(0xFF4CAF50),
                            strokeWidth = 3.dp
                        )
                    }
                    val statusLabel = when {
                        activePreset == ScannerCapturePreset.ID_PASSPORT_CARD && capturedPageCount == 0 ->
                            stringResource(R.string.doc_scan_id_step_front)
                        activePreset == ScannerCapturePreset.ID_PASSPORT_CARD && capturedPageCount == 1 ->
                            stringResource(R.string.doc_scan_id_step_back)
                        autoTriggerMode == ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE && livePhase == TurnPagePhase.AWAITING_PAGE_TURN_MOTION ->
                            stringResource(R.string.doc_scan_status_turn_page)
                        livePhase == TurnPagePhase.MOTION_IN_PROGRESS ->
                            stringResource(R.string.doc_scan_status_turning)
                        livePhase == TurnPagePhase.COUNTDOWN ->
                            stringResource(R.string.doc_scan_status_capturing_in, countdownRemainingSec.coerceAtLeast(0.1f))
                        liveBlurry ->
                            stringResource(R.string.doc_scan_status_blurry)
                        autoTriggerMode != ScannerAutoTriggerMode.MANUAL ->
                            stringResource(R.string.doc_scan_status_hold_steady)
                        else -> ""
                    }
                    if (statusLabel.isNotBlank()) {
                        StatusBadgeChip(text = statusLabel, maxLines = 1)
                    }
                }
            }
        }

        // Bottom shutter bar
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(
                    text = if (capturedPageCount > 0) stringResource(R.string.doc_scan_done_pages_btn, capturedPageCount)
                    else stringResource(R.string.pdf_viewer_cancel),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                enabled = captureSession != null && cameraDevice != null && jpegReader != null,
                onClick = { triggerStillCapture(fromAutoTrigger = false) },
                modifier = Modifier.heightIn(min = 52.dp)
            ) {
                Icon(Icons.Rounded.CameraAlt, contentDescription = stringResource(R.string.doc_scan_capture_cd))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.doc_scan_capture_cd), fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private class GrayArgbFrame(val pixels: IntArray, val width: Int, val height: Int)

private fun sampleRotatedYuvFrame(image: Image, rotationDeg: Int): Pair<GrayArgbFrame, FloatArray> {
    val yPlane = image.planes[0]
    val buf = yPlane.buffer
    val rowStride = yPlane.rowStride
    val pixStride = yPlane.pixelStride
    val srcW = image.width
    val srcH = image.height
    val gridSide = AutoscanAndTurnPageStateMachine.GRID_SIDE
    val grid = FloatArray(gridSide * gridSide)
    val argb = IntArray(gridSide * gridSide)
    val rot = ((rotationDeg % 360) + 360) % 360

    for (gy in 0 until gridSide) {
        for (gx in 0 until gridSide) {
            val u = gx.toFloat() / (gridSide - 1)
            val v = gy.toFloat() / (gridSide - 1)
            val (su, sv) = when (rot) {
                90 -> v to (1f - u)
                180 -> (1f - u) to (1f - v)
                270 -> (1f - v) to u
                else -> u to v
            }
            val sx = (su * (srcW - 1)).toInt().coerceIn(0, srcW - 1)
            val sy = (sv * (srcH - 1)).toInt().coerceIn(0, srcH - 1)
            val offset = sy * rowStride + sx * pixStride
            val lum = if (offset in 0 until buf.limit()) buf.get(offset).toInt() and 0xFF else 128
            val idx = gy * gridSide + gx
            grid[idx] = lum / 255f
            argb[idx] = (0xFF shl 24) or (lum shl 16) or (lum shl 8) or lum
        }
    }
    return GrayArgbFrame(argb, gridSide, gridSide) to grid
}

private fun sampleRotatedYuvLumaInto(image: Image, rotationDeg: Int, out: FloatArray, outW: Int, outH: Int) {
    val yPlane = image.planes[0]
    val buf = yPlane.buffer
    val rowStride = yPlane.rowStride
    val pixStride = yPlane.pixelStride
    val srcW = image.width
    val srcH = image.height
    val rot = ((rotationDeg % 360) + 360) % 360
    val inv255 = 1f / 255f
    for (gy in 0 until outH) {
        val v = gy.toFloat() / (outH - 1).coerceAtLeast(1)
        val dstOff = gy * outW
        for (gx in 0 until outW) {
            val u = gx.toFloat() / (outW - 1).coerceAtLeast(1)
            val (su, sv) = when (rot) {
                90 -> v to (1f - u)
                180 -> (1f - u) to (1f - v)
                270 -> (1f - v) to u
                else -> u to v
            }
            val sx = (su * (srcW - 1)).toInt().coerceIn(0, srcW - 1)
            val sy = (sv * (srcH - 1)).toInt().coerceIn(0, srcH - 1)
            val offset = sy * rowStride + sx * pixStride
            val lum = if (offset in 0 until buf.limit()) buf.get(offset).toInt() and 0xFF else 128
            out[dstOff + gx] = lum * inv255
        }
    }
}

private fun absDiff(a: Int, b: Int): Int = if (a >= b) a - b else b - a

internal fun presetLabelRes(preset: ScannerCapturePreset): Int = when (preset) {
    ScannerCapturePreset.DOCUMENT_RECEIPT -> R.string.doc_scan_preset_doc_receipt
    ScannerCapturePreset.BOOK_DUAL_PAGE -> R.string.doc_scan_preset_book_spread
    ScannerCapturePreset.ID_PASSPORT_CARD -> R.string.doc_scan_preset_id_card
    ScannerCapturePreset.MULTI_ITEM_COLLAGE -> R.string.doc_scan_preset_collage
    ScannerCapturePreset.WHITEBOARD_SLIDE -> R.string.doc_scan_preset_whiteboard
    ScannerCapturePreset.BUSINESS_CARD_VCF -> R.string.doc_scan_preset_business_card
    ScannerCapturePreset.PHOTO_PRINT_GLARE_FREE -> R.string.doc_scan_preset_photo_print
}

internal fun triggerLabelRes(mode: ScannerAutoTriggerMode): Int = when (mode) {
    ScannerAutoTriggerMode.MANUAL -> R.string.doc_scan_trigger_manual
    ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN -> R.string.doc_scan_trigger_autoscan
    ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE -> R.string.doc_scan_trigger_turn_page
}
