package com.danielsapps.suite1337.core.camera.pro

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ColorSpaceTransform
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Rational
import android.view.Surface
import com.danielsapps.suite1337.core.camera.burst.BurstCamera2Runner
import com.danielsapps.suite1337.core.camera.burst.ExposureBracketStep
import com.danielsapps.suite1337.core.camera.burst.ProComputationalMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Deterministic `android.hardware.camera2` session & `DngCreator` capture controller.
 * Supports logical/physical sub-camera switching, unbinned `50 MP` / `200 MP`
 * `SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION`, manual ISO/Shutter/EV/WB(Kelvin+Tint)/Focus,
 * AE/AF touch metering & lock, Flat Log tone curves, and 10-bit HLG video surfaces.
 *
 * Every handle (`CameraCaptureSession`, `CameraDevice`, `ImageReader`s, `Image`s, `DngCreator`,
 * `HandlerThread`) is closed deterministically on [closeAll] / `ON_STOP` / `finally`.
 */
class ProCameraCaptureController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val exportHelper: ProCameraExportHelper,
    private val previewAnalyzer: ProCameraPreviewAnalyzer,
    private val onPalmTriggered: () -> Unit,
    private val onCaptureSaved: (ProCameraCaptureOutcome) -> Unit,
    private val onError: (String) -> Unit,
    private val onHlgUnsupportedFallback: () -> Unit = {},
    private val onMeteringUpdated: (iso: Int?, shutterNs: Long?) -> Unit = { _, _ -> }
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val lock = Any()

    private var handlerThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var cameraExecutor: Executor? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var activeLens: ProLensInfo? = null
    private var activeCharacteristics: CameraCharacteristics? = null
    private var previewSurface: Surface? = null
    private var recordingSurface: Surface? = null
    private var analysisReader: ImageReader? = null
    private var processedReader: ImageReader? = null
    private var burstYuvReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private val burstRunner = BurstCamera2Runner()
    @Volatile
    private var skipRawInBurstFallback = false

    @Volatile
    private var currentParams = ProCaptureRequestParams()
    @Volatile
    private var lastAutoIso: Int = 100
    @Volatile
    private var lastAutoShutterNs: Long = 8_000_000L
    @Volatile
    private var activeTouchRect: MeteringRectangle? = null
    @Volatile
    private var usingMaxResPixelMode = false
    @Volatile
    private var lastMeterEmitMs = 0L

    private val isCapturing = AtomicBoolean(false)
    private val pendingCaptures = ConcurrentHashMap<String, PendingCapturePair>()

    private data class PendingCapturePair(
        val stem: String,
        val target: ProSaveTarget,
        val expectRaw: Boolean,
        val expectProcessed: Boolean,
        val processedExt: String,
        val processedMime: String,
        val sensorOrientation: Int,
        val deviceOrientationDeg: Int,
        val chars: CameraCharacteristics,
        var rawFile: File? = null,
        var processedFile: File? = null,
        var captureResult: TotalCaptureResult? = null,
        var rawDone: Boolean = false,
        var processedDone: Boolean = false,
        var matchedTimestamp: Long? = null
    )

    private val pendingRawImages = ConcurrentHashMap<Long, Image>()
    private val pendingRawResults = ConcurrentHashMap<Long, TotalCaptureResult>()

    private fun ensureThread(): Pair<Handler, Executor> = synchronized(lock) {
        val existing = handlerThread
        val h = cameraHandler
        val ex = cameraExecutor
        if (existing != null && existing.isAlive && h != null && ex != null) {
            return h to ex
        }
        val thread = HandlerThread("ProCamera2Thread").apply { start() }
        val handler = Handler(thread.looper)
        val executor = Executor { command -> handler.post(command) }
        handlerThread = thread
        cameraHandler = handler
        cameraExecutor = executor
        handler to executor
    }

    @SuppressLint("MissingPermission")
    fun openAndConfigure(
        lens: ProLensInfo,
        previewSurf: Surface,
        params: ProCaptureRequestParams,
        videoRecordSurf: Surface? = null
    ) {
        currentParams = params
        val (handler, _) = ensureThread()
        handler.post {
            closeSessionOnlyLocked()
            val needsReopen = cameraDevice == null || activeLens?.openCameraId != lens.openCameraId
            if (activeLens?.cameraId != lens.cameraId) skipRawInBurstFallback = false
            previewSurface = previewSurf
            recordingSurface = videoRecordSurf
            activeLens = lens
            activeCharacteristics = runCatching {
                cameraManager.getCameraCharacteristics(lens.cameraId)
            }.getOrNull() ?: runCatching {
                cameraManager.getCameraCharacteristics(lens.openCameraId)
            }.getOrNull()

            if (!needsReopen && cameraDevice != null) {
                createSessionInternal(cameraDevice!!, lens, previewSurf, params, videoRecordSurf)
                return@post
            }

            closeDeviceLocked()
            runCatching {
                cameraManager.openCamera(
                    lens.openCameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            synchronized(lock) {
                                cameraDevice = device
                            }
                            val pSurf = previewSurface ?: return
                            createSessionInternal(device, lens, pSurf, currentParams, recordingSurface)
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            runCatching { device.close() }
                            synchronized(lock) {
                                if (cameraDevice === device) cameraDevice = null
                            }
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            runCatching { device.close() }
                            synchronized(lock) {
                                if (cameraDevice === device) cameraDevice = null
                            }
                            onError("Camera2 error $error")
                        }
                    },
                    handler
                )
            }.onFailure { err ->
                onError(err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun updateParams(params: ProCaptureRequestParams) {
        currentParams = params
        val h = synchronized(lock) { cameraHandler } ?: return
        h.post {
            val session = synchronized(lock) { captureSession } ?: return@post
            val device = synchronized(lock) { cameraDevice } ?: return@post
            val pSurf = previewSurface ?: return@post
            val lens = activeLens ?: return@post
            runCatching {
                val builder = buildPreviewRequest(device, lens, pSurf, params, recordingSurface)
                session.setRepeatingRequest(builder.build(), repeatingCallback, h)
            }
        }
    }

    fun setTouchMeterPoint(normX: Float, normY: Float) {
        val chars = activeCharacteristics ?: return
        val activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return
        val regionW = (activeArray.width() * 0.16f).toInt().coerceAtLeast(32)
        val regionH = (activeArray.height() * 0.16f).toInt().coerceAtLeast(32)
        val cx = activeArray.left + (normX.coerceIn(0.05f, 0.95f) * activeArray.width()).toInt()
        val cy = activeArray.top + (normY.coerceIn(0.05f, 0.95f) * activeArray.height()).toInt()
        val rect = Rect(
            (cx - regionW / 2).coerceAtLeast(activeArray.left),
            (cy - regionH / 2).coerceAtLeast(activeArray.top),
            (cx + regionW / 2).coerceAtMost(activeArray.right),
            (cy + regionH / 2).coerceAtMost(activeArray.bottom)
        )
        activeTouchRect = MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX)
        updateParams(currentParams)
        val h = synchronized(lock) { cameraHandler } ?: return
        h.post {
            val session = synchronized(lock) { captureSession } ?: return@post
            val device = synchronized(lock) { cameraDevice } ?: return@post
            val pSurf = previewSurface ?: return@post
            val lens = activeLens ?: return@post
            if (currentParams.focusAuto) {
                runCatching {
                    val trigger = buildPreviewRequest(device, lens, pSurf, currentParams, recordingSurface)
                    trigger.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
                    session.capture(trigger.build(), null, h)
                }
            }
        }
    }

    fun clearTouchMeterPoint() {
        activeTouchRect = null
        updateParams(currentParams)
    }

    fun captureStill(params: ProCaptureRequestParams, saveTarget: ProSaveTarget) {
        if (!isCapturing.compareAndSet(false, true)) return
        currentParams = params
        val h = synchronized(lock) { cameraHandler } ?: run {
            isCapturing.set(false)
            return
        }
        h.post {
            val session = synchronized(lock) { captureSession }
            val device = synchronized(lock) { cameraDevice }
            val lens = activeLens
            val chars = activeCharacteristics
            if (session == null || device == null || lens == null || chars == null) {
                isCapturing.set(false)
                onError("Camera session is not ready.")
                return@post
            }

            val resolvedFormat = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(params.captureFormat, lens)
            val format = resolvedFormat.effectiveFormat
            val pReader = processedReader
            val rReader = rawReader
            val expectRaw = format.includesRaw && rReader != null
            val expectProcessed = (format.includesProcessed || !expectRaw) && pReader != null
            if (!expectRaw && !expectProcessed) {
                isCapturing.set(false)
                onError("No capture surface available for selected format.")
                return@post
            }

            val stem = "IMG_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}"
            val useHeic = format == ProCaptureFormat.HEIC && lens.supportsHeic
            val pending = PendingCapturePair(
                stem = stem,
                target = saveTarget,
                expectRaw = expectRaw,
                expectProcessed = expectProcessed,
                processedExt = if (useHeic) "heic" else "jpg",
                processedMime = if (useHeic) "image/heic" else "image/jpeg",
                sensorOrientation = lens.sensorOrientation,
                deviceOrientationDeg = params.exifOrientationDegrees,
                chars = chars,
                rawDone = !expectRaw,
                processedDone = !expectProcessed
            )
            pendingCaptures[stem] = pending

            runCatching {
                val template = if (params.mode == ProCameraMode.VIDEO) {
                    CameraDevice.TEMPLATE_VIDEO_SNAPSHOT
                } else {
                    CameraDevice.TEMPLATE_STILL_CAPTURE
                }
                val builder = device.createCaptureRequest(template)
                if (expectProcessed) builder.addTarget(pReader.surface)
                if (expectRaw) builder.addTarget(rReader.surface)
                applyManualControls(builder, lens, params, isStillCapture = true)
                builder.set(
                    CaptureRequest.JPEG_ORIENTATION,
                    computeJpegOrientation(lens.sensorOrientation, params.exifOrientationDegrees, lens.isFrontFacing)
                )
                if (usingMaxResPixelMode) {
                    builder.set(CaptureRequest.SENSOR_PIXEL_MODE, CaptureRequest.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                }
                builder.setTag(stem)

                session.capture(
                    builder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            val tag = request.tag as? String ?: return
                            val pair = pendingCaptures[tag] ?: return
                            pair.captureResult = result
                            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP)
                            if (ts != null && pair.expectRaw) {
                                pair.matchedTimestamp = ts
                                pendingRawResults[ts] = result
                                tryWritePendingRaw(tag, pair)
                            }
                            checkFinalizeCapture(tag, pair)
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: CaptureFailure
                        ) {
                            val tag = request.tag as? String ?: return
                            pendingCaptures.remove(tag)
                            isCapturing.set(false)
                            onError("Still capture failed (${failure.reason})")
                        }
                    },
                    h
                )
            }.onFailure { err ->
                pendingCaptures.remove(stem)
                isCapturing.set(false)
                onError(err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun captureComputationalBurst(
        params: ProCaptureRequestParams,
        schedule: List<ExposureBracketStep>,
        preferRaw: Boolean,
        onFrame: (index: Int, total: Int, image: Image, result: TotalCaptureResult?, step: ExposureBracketStep, chars: CameraCharacteristics?) -> Unit,
        onComplete: () -> Unit,
        onAbort: (String) -> Unit
    ) {
        currentParams = params
        val h = synchronized(lock) { cameraHandler } ?: run { onAbort("Camera handler unavailable."); return }
        h.post {
            val session = synchronized(lock) { captureSession }
            val device = synchronized(lock) { cameraDevice }
            val lens = activeLens
            val chars = activeCharacteristics
            val yuvReader = synchronized(lock) { burstYuvReader }
            val rReader = synchronized(lock) { rawReader }
            if (session == null || device == null || lens == null || yuvReader == null) {
                onAbort("Computational burst stream not configured.")
                return@post
            }
            burstRunner.beginBurst(
                session = session, device = device, lens = lens, yuvReader = yuvReader, rawReader = rReader,
                preferRaw = preferRaw, schedule = schedule,
                applyBaseControls = { b -> applyManualControls(b, lens, params, isStillCapture = true) },
                handler = h,
                onFrame = { i, t, img, res, step -> onFrame(i, t, img, res, step, chars) },
                onComplete = onComplete, onAbort = onAbort
            )
        }
    }

    fun abortActiveBurst() {
        burstRunner.abort()
    }

    fun closeAll() {
        val threadToQuit: HandlerThread?
        synchronized(lock) {
            closeSessionOnlyLocked()
            closeDeviceLocked()
            activeLens = null
            activeCharacteristics = null
            previewSurface = null
            recordingSurface = null
            threadToQuit = handlerThread
            handlerThread = null
            cameraHandler = null
            cameraExecutor = null
        }
        pendingCaptures.clear()
        clearPendingRawBuffers()
        skipRawInBurstFallback = false
        isCapturing.set(false)
        if (threadToQuit != null) {
            runCatching {
                threadToQuit.quitSafely()
                threadToQuit.join(600L)
            }
        }
    }

    private fun closeSessionOnlyLocked() {
        burstRunner.abort()
        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.abortCaptures() }
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { analysisReader?.close() }
        analysisReader = null
        runCatching { processedReader?.close() }
        processedReader = null
        runCatching { burstYuvReader?.close() }
        burstYuvReader = null
        runCatching { rawReader?.close() }
        rawReader = null
        clearPendingRawBuffers()
    }

    private fun closeDeviceLocked() {
        runCatching { cameraDevice?.close() }
        cameraDevice = null
    }

    private fun clearPendingRawBuffers() {
        pendingRawImages.values.forEach { img -> runCatching { img.close() } }
        pendingRawImages.clear()
        pendingRawResults.clear()
    }

    private fun createSessionInternal(
        device: CameraDevice,
        lens: ProLensInfo,
        previewSurf: Surface,
        params: ProCaptureRequestParams,
        videoRecordSurf: Surface?
    ) {
        val (handler, executor) = ensureThread()
        val resolvedFormat = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(params.captureFormat, lens)
        val effFormat = resolvedFormat.effectiveFormat
        val resDecision = ProCameraMathAndPolicies.resolveEffectiveResolutionTier(params.resolutionTier, lens, effFormat)
        usingMaxResPixelMode = params.mode == ProCameraMode.PHOTO && resDecision.useMaxResolutionPixelMode

        val aReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val img = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                try {
                    val p = currentParams
                    val triggered = previewAnalyzer.analyzeFrame(
                        image = img,
                        nowMs = System.currentTimeMillis(),
                        computeHistogram = p.computeHistogram || p.mode == ProCameraMode.PHOTO,
                        computePeaking = p.computePeaking,
                        detectPalm = p.detectPalm && p.mode == ProCameraMode.PHOTO
                    )
                    if (triggered) onPalmTriggered()
                } finally {
                    img.close()
                }
            }, handler)
        }

        val pReader: ImageReader?
        val bYuvReader: ImageReader?
        val rReader: ImageReader?
        val isComputationalPhoto = params.mode == ProCameraMode.PHOTO && params.computationalMode != ProComputationalMode.SINGLE
        if (params.mode == ProCameraMode.PHOTO) {
            val useHeic = effFormat == ProCaptureFormat.HEIC && lens.supportsHeic
            val pFmt = if (useHeic) ImageFormat.HEIC else ImageFormat.JPEG
            val pSize = resDecision.targetSize ?: lens.standardJpegSizes.firstOrNull() ?: SizeSpec(4000, 3000)
            if (isComputationalPhoto) {
                pReader = null
                val ySize = lens.yuvSizes.firstOrNull { it.width <= 4032 && it.height <= 3024 }
                    ?: lens.yuvSizes.firstOrNull()
                    ?: pSize
                bYuvReader = ImageReader.newInstance(ySize.width, ySize.height, ImageFormat.YUV_420_888, 3).apply {
                    setOnImageAvailableListener({ reader ->
                        val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                        burstRunner.handleBurstImage(img)
                    }, handler)
                }
            } else {
                bYuvReader = null
                pReader = if (effFormat.includesProcessed || !lens.supportsRawSensor) {
                    ImageReader.newInstance(pSize.width, pSize.height, pFmt, 2).apply {
                        setOnImageAvailableListener({ reader -> handleProcessedImage(reader) }, handler)
                    }
                } else null
            }

            val rSize = if (usingMaxResPixelMode && lens.maxResolutionRawSizes.isNotEmpty()) {
                lens.maxResolutionRawSizes.maxByOrNull { it.pixelCount }
            } else {
                lens.rawSizes.maxByOrNull { it.pixelCount }
            }
            val allowRaw = !skipRawInBurstFallback && effFormat.includesRaw && lens.supportsRawSensor && rSize != null
            rReader = if (allowRaw) {
                ImageReader.newInstance(rSize.width, rSize.height, ImageFormat.RAW_SENSOR, 2).apply {
                    setOnImageAvailableListener({ reader ->
                        if (burstRunner.isBurstActive) {
                            val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return@setOnImageAvailableListener
                            burstRunner.handleBurstImage(img)
                        } else {
                            handleRawImage(reader)
                        }
                    }, handler)
                }
            } else null
        } else {
            pReader = null
            bYuvReader = null
            rReader = null
        }

        synchronized(lock) {
            analysisReader = aReader
            processedReader = pReader
            burstYuvReader = bYuvReader
            rawReader = rReader
        }

        val outputs = ArrayList<OutputConfiguration>(4)
        val wantHlg = params.mode == ProCameraMode.VIDEO &&
            params.videoColorProfile == ProVideoColorProfile.HLG_10BIT &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val canUseHlg = wantHlg && lens.supportsHlg10Video
        if (wantHlg && !lens.supportsHlg10Video) {
            onHlgUnsupportedFallback()
        }

        fun addOutput(surface: Surface, allowHlg: Boolean = false) {
            val cfg = OutputConfiguration(surface)
            if (lens.requiresPhysicalOutputId) cfg.setPhysicalCameraId(lens.cameraId)
            if (allowHlg && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                cfg.dynamicRangeProfile = DynamicRangeProfiles.HLG10
            }
            outputs.add(cfg)
        }

        addOutput(previewSurf, allowHlg = canUseHlg)
        addOutput(aReader.surface, allowHlg = false)
        if (videoRecordSurf != null && params.mode == ProCameraMode.VIDEO) {
            addOutput(videoRecordSurf, allowHlg = canUseHlg)
        }
        pReader?.let { addOutput(it.surface, allowHlg = false) }
        bYuvReader?.let { addOutput(it.surface, allowHlg = false) }
        rReader?.let { addOutput(it.surface, allowHlg = false) }

        val sessionCfg = SessionConfiguration(
            SessionConfiguration.SESSION_REGULAR,
            outputs,
            executor,
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    synchronized(lock) { captureSession = session }
                    runCatching {
                        val req = buildPreviewRequest(device, lens, previewSurf, params, videoRecordSurf)
                        session.setRepeatingRequest(req.build(), repeatingCallback, handler)
                    }.onFailure { err ->
                        onError(err.message ?: err.javaClass.simpleName)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (usingMaxResPixelMode) {
                        usingMaxResPixelMode = false
                        createSessionInternal(
                            device, lens, previewSurf,
                            params.copy(resolutionTier = ProResolutionTier.BINNED_STANDARD),
                            videoRecordSurf
                        )
                    } else if (isComputationalPhoto && !skipRawInBurstFallback && rReader != null) {
                        skipRawInBurstFallback = true
                        createSessionInternal(device, lens, previewSurf, params, videoRecordSurf)
                    } else {
                        skipRawInBurstFallback = false
                        onError("Camera2 session configuration failed.")
                    }
                }
            }
        )

        runCatching { device.createCaptureSession(sessionCfg) }.onFailure { err ->
            onError(err.message ?: err.javaClass.simpleName)
        }
    }

    private fun buildPreviewRequest(
        device: CameraDevice,
        lens: ProLensInfo,
        previewSurf: Surface,
        params: ProCaptureRequestParams,
        videoRecordSurf: Surface?
    ): CaptureRequest.Builder {
        val template = if (params.mode == ProCameraMode.VIDEO) {
            CameraDevice.TEMPLATE_RECORD
        } else {
            CameraDevice.TEMPLATE_PREVIEW
        }
        val builder = device.createCaptureRequest(template)
        builder.addTarget(previewSurf)
        analysisReader?.surface?.let { builder.addTarget(it) }
        if (params.mode == ProCameraMode.VIDEO && videoRecordSurf != null) {
            builder.addTarget(videoRecordSurf)
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, android.util.Range(params.videoFps.fps, params.videoFps.fps))
        }
        applyManualControls(builder, lens, params, isStillCapture = false)
        return builder
    }

    private fun applyManualControls(
        builder: CaptureRequest.Builder,
        lens: ProLensInfo,
        params: ProCaptureRequestParams,
        isStillCapture: Boolean
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        val touchRect = activeTouchRect
        val manualSensorActive = lens.supportsManualSensor && (!params.isoAuto || !params.shutterAuto)
        if (manualSensorActive) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val iso = if (!params.isoAuto) params.isoValue.coerceIn(lens.isoRange) else lastAutoIso.coerceIn(lens.isoRange)
            val exp = if (!params.shutterAuto) params.shutterNs.coerceIn(lens.exposureTimeNsRange) else lastAutoShutterNs.coerceIn(lens.exposureTimeNsRange)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, params.evStepIndex.coerceIn(lens.evCompensationRange))
            builder.set(CaptureRequest.CONTROL_AE_LOCK, params.aeAfLocked)
            if (touchRect != null) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(touchRect))
            }
        }

        if (!params.focusAuto && lens.supportsManualFocus) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, params.focusDistanceDiopters.coerceIn(0f, lens.minFocusDistanceDiopters))
        } else {
            val afMode = if (params.mode == ProCameraMode.VIDEO) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
            if (touchRect != null) {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(touchRect))
            }
        }

        if (params.wbPreset.isManualGains) {
            val kelvin = if (params.wbPreset == ProWhiteBalancePreset.MANUAL_KELVIN) params.wbKelvin else params.wbPreset.kelvin
            val gains = ProCameraMathAndPolicies.kelvinTintToRggbGains(kelvin, params.wbTint)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            builder.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, IDENTITY_COLOR_SPACE_TRANSFORM)
            builder.set(CaptureRequest.COLOR_CORRECTION_GAINS, RggbChannelVector(gains.red, gains.greenEven, gains.greenOdd, gains.blue))
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, params.aeAfLocked)
        }

        if (params.mode == ProCameraMode.VIDEO && params.videoColorProfile == ProVideoColorProfile.FLAT_LOG_CURVE) {
            val curve = ProCameraMathAndPolicies.buildFlatLogTonemapCurve()
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(curve, curve, curve))
        }
        if (isStillCapture) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
        }
    }

    private val repeatingCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastAutoIso = it }
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastAutoShutterNs = it }
            val now = System.currentTimeMillis()
            if (now - lastMeterEmitMs > 250L) {
                lastMeterEmitMs = now
                onMeteringUpdated(lastAutoIso, lastAutoShutterNs)
            }
        }
    }

    private fun handleProcessedImage(reader: ImageReader) {
        val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val entry = pendingCaptures.entries.firstOrNull { !it.value.processedDone } ?: run { img.close(); return }
        val (tag, pair) = entry
        val scratch = File(context.cacheDir, "${pair.stem}.${pair.processedExt}")
        try {
            val buffer = img.planes[0].buffer; val bytes = ByteArray(buffer.remaining()); buffer.get(bytes)
            scratch.writeBytes(bytes); pair.processedFile = scratch; pair.processedDone = true
        } catch (t: Throwable) {
            scratch.delete(); pair.processedDone = true; onError(t.message ?: t.javaClass.simpleName)
        } finally {
            img.close()
        }
        checkFinalizeCapture(tag, pair)
    }

    private fun handleRawImage(reader: ImageReader) {
        val img = runCatching { reader.acquireNextImage() }.getOrNull() ?: return
        val ts = img.timestamp; pendingRawImages[ts] = img
        if (pendingRawImages.size > 2) {
            pendingRawImages.keys.minOrNull()?.takeIf { it != ts }?.let { pendingRawImages.remove(it)?.close(); pendingRawResults.remove(it) }
        }
        val entry = pendingCaptures.entries.firstOrNull { !it.value.rawDone && it.value.matchedTimestamp == ts }
            ?: pendingCaptures.entries.firstOrNull { !it.value.rawDone && it.value.captureResult != null }
        if (entry != null) { entry.value.matchedTimestamp = ts; tryWritePendingRaw(entry.key, entry.value); checkFinalizeCapture(entry.key, entry.value) }
    }

    private fun tryWritePendingRaw(tag: String, pair: PendingCapturePair) {
        if (pair.rawDone) return
        val ts = pair.matchedTimestamp ?: return
        val img = pendingRawImages.remove(ts) ?: return
        val result = pendingRawResults.remove(ts) ?: pair.captureResult ?: run { img.close(); return }
        val scratch = File(context.cacheDir, "${pair.stem}.dng")
        try {
            DngCreator(pair.chars, result).use { dng ->
                dng.setOrientation(toExifOrientation(pair.sensorOrientation, pair.deviceOrientationDeg))
                scratch.outputStream().buffered().use { out -> dng.writeImage(out, img) }
            }
            pair.rawFile = scratch; pair.rawDone = true
        } catch (t: Throwable) {
            scratch.delete(); pair.rawDone = true; onError(t.message ?: t.javaClass.simpleName)
        } finally {
            img.close()
        }
        checkFinalizeCapture(tag, pair)
    }

    private fun checkFinalizeCapture(tag: String, pair: PendingCapturePair) {
        if (!pair.rawDone || !pair.processedDone || pendingCaptures.remove(tag) == null) return
        val rawF = pair.rawFile; val procF = pair.processedFile
        scope.launch(Dispatchers.IO) {
            try {
                val rawSaved = rawF?.let { exportHelper.saveAtomically(it, pair.stem, "dng", "image/x-adobe-dng", pair.target) }
                val procSaved = procF?.let { exportHelper.saveAtomically(it, pair.stem, pair.processedExt, pair.processedMime, pair.target) }
                val primary = rawSaved ?: procSaved
                if (primary != null) {
                    onCaptureSaved(
                        ProCameraCaptureOutcome(
                            primaryUri = primary.first, secondaryUri = if (rawSaved != null) procSaved?.first else null,
                            primaryDisplayName = primary.second, isDng = rawSaved != null,
                            mimeType = if (rawSaved != null) "image/x-adobe-dng" else pair.processedMime
                        )
                    )
                }
            } catch (t: Throwable) {
                onError(t.message ?: t.javaClass.simpleName)
            } finally {
                rawF?.delete(); procF?.delete(); isCapturing.set(false)
            }
        }
    }

    private fun computeJpegOrientation(sensorOrientation: Int, deviceDeg: Int, isFront: Boolean): Int =
        if (isFront) (sensorOrientation - deviceDeg + 360) % 360 else (sensorOrientation + deviceDeg) % 360

    private fun toExifOrientation(sensorOrientation: Int, deviceDeg: Int): Int = when ((sensorOrientation + deviceDeg) % 360) {
        90 -> android.media.ExifInterface.ORIENTATION_ROTATE_90
        180 -> android.media.ExifInterface.ORIENTATION_ROTATE_180
        270 -> android.media.ExifInterface.ORIENTATION_ROTATE_270
        else -> android.media.ExifInterface.ORIENTATION_NORMAL
    }

    companion object {
        private val IDENTITY_COLOR_SPACE_TRANSFORM = ColorSpaceTransform(intArrayOf(1, 1, 0, 1, 0, 1, 0, 1, 1, 1, 0, 1, 0, 1, 0, 1, 1, 1))
    }
}
