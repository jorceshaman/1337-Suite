package com.danielsapps.suite1337.core.camera.burst

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.ai.local.LocalAiModelRepository
import com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager
import com.danielsapps.suite1337.core.camera.pro.ProCameraCaptureOutcome
import com.danielsapps.suite1337.core.camera.pro.ProCameraExportHelper
import com.danielsapps.suite1337.core.camera.pro.ProCaptureFormat
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.media.ImageOutputFormat
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Orchestrates computational multi-frame capture sessions (HDR+, Night Sight, `48 MP` Drizzle,
 * Virtual ND, Guided Multiple Exposure, Astrophotography Tripod stacking, and Guided `"Add Me"`
 * dual-exposure compositing), routing heavy post-capture merges through
 * [UnifiedEditConversionRegistry] (`Transfers, Activity & Quotas` Tab 2) and leasing ONNX
 * segmentation sequentially via [OnnxSessionLeaseManager].
 */
class BurstCapturePipeline(
    private val context: Context,
    private val scope: CoroutineScope,
    private val exportHelper: ProCameraExportHelper,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val onnxSessionLeaseManager: OnnxSessionLeaseManager?,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val localAiModelRepository: LocalAiModelRepository?,
    private val imageFormatTranscoder: ImageFormatTranscoder?,
    private val onCaptureSaved: (ProCameraCaptureOutcome) -> Unit,
    private val onBurstProgress: (done: Int, total: Int) -> Unit,
    private val onAddMeStageChanged: (AddMeSessionStage) -> Unit,
    private val onAddMeGhostReady: (Bitmap?, FloatArray?, FloatArray?) -> Unit,
    private val onOnionSkinReady: (Bitmap?, Int) -> Unit,
    private val onUnlockAeAfRequested: () -> Unit,
    private val onMessage: (UiText) -> Unit,
    private val onError: (String) -> Unit
) {
    val multiExposureSession = GuidedMultiExposureSession()

    private val lock = Any()
    private var activeSpillStore: BurstStreamingSpillStore? = null
    private var activeCaptureMode: ProComputationalMode = ProComputationalMode.SINGLE
    private var activeCaptureFormat: ProCaptureFormat = ProCaptureFormat.JPEG
    private var activeSaveTarget: ProSaveTarget? = null
    private var activeFocalMm: Float = 6.3f
    private var activeSensorWidthMm: Float = 6.4f
    private var activeImageWidth: Int = 1280
    private var activeGyroSamples: List<GyroSample> = emptyList()
    private var activeMergeJobs = mutableMapOf<String, Job>()

    private var addMeFrameA: PlanarRgbFrame? = null
    private var addMeMaskA: FloatArray? = null
    private var addMeGhostBitmap: Bitmap? = null
    private var onionSkinBitmap: Bitmap? = null
    private var addMeSaveFrameB: Boolean = false

    fun beginBurstSession(
        mode: ProComputationalMode,
        captureFormat: ProCaptureFormat,
        saveTarget: ProSaveTarget,
        focalLengthMm: Float = 6.3f,
        sensorWidthMm: Float = 6.4f,
        addMeSaveFrameBFlag: Boolean = false
    ): BurstStreamingSpillStore {
        abortActiveCaptureOnly()
        val sid = UUID.randomUUID().toString().take(8)
        val store = BurstStreamingSpillStore(context.cacheDir, sid)
        synchronized(lock) {
            activeSpillStore = store
            activeCaptureMode = mode
            activeCaptureFormat = captureFormat
            activeSaveTarget = saveTarget
            activeFocalMm = focalLengthMm
            activeSensorWidthMm = sensorWidthMm
            addMeSaveFrameB = addMeSaveFrameBFlag
        }
        return store
    }

    /**
     * Ingests a single frame from `CameraCaptureSession.captureBurst(...)` sequentially.
     * Caller closes [image] immediately after this returns.
     */
    fun onBurstFrameArrived(
        index: Int,
        total: Int,
        image: Image,
        result: TotalCaptureResult?,
        step: ExposureBracketStep,
        characteristics: CameraCharacteristics?,
        maxLongEdgePx: Int
    ) {
        val store = synchronized(lock) { activeSpillStore } ?: return
        runCatching {
            val rawSpilled = if (result != null && characteristics != null && image.format == android.graphics.ImageFormat.RAW_SENSOR) {
                store.spillRawImage(image, characteristics, result, step.relativeExposureRatio, maxLongEdgePx)
            } else null
            val meta = rawSpilled ?: store.spillYuvImage(image, step.relativeExposureRatio, maxLongEdgePx)
            synchronized(lock) { activeImageWidth = meta.width }
            onBurstProgress(index + 1, total)
        }.onFailure { err ->
            onError(err.message ?: err.javaClass.simpleName)
        }
    }

    fun finalizeBurstCapture(gyroSamplesProvider: (Long, Long) -> List<GyroSample>) {
        val store: BurstStreamingSpillStore
        val mode: ProComputationalMode
        val format: ProCaptureFormat
        val target: ProSaveTarget
        val focalMm: Float
        val sensorW: Float
        val saveB: Boolean
        synchronized(lock) {
            store = activeSpillStore ?: return
            activeSpillStore = null
            mode = activeCaptureMode
            format = activeCaptureFormat
            target = activeSaveTarget ?: return
            focalMm = activeFocalMm
            sensorW = activeSensorWidthMm
            saveB = addMeSaveFrameB
        }
        onBurstProgress(0, 0)

        val metas = store.snapshotMetas()
        if (metas.isEmpty()) {
            store.close()
            onError("No burst frames captured.")
            return
        }
        val firstTs = metas.minOf { it.timestampNs }
        val lastTs = metas.maxOf { it.timestampNs }
        activeGyroSamples = runCatching { gyroSamplesProvider(firstTs, lastTs) }.getOrDefault(emptyList())

        when (mode) {
            ProComputationalMode.MULTIPLE_EXPOSURE -> {
                scope.launch(Dispatchers.Default) {
                    try {
                        val frame = store.readFrameInto(0)
                        val snap = multiExposureSession.addShot(frame)
                        val preview = multiExposureSession.buildOnionSkinPreviewBitmap()
                        val old = onionSkinBitmap
                        onionSkinBitmap = preview
                        if (old != null && old !== preview) old.recycle()
                        onOnionSkinReady(preview, multiExposureSession.shotCount)
                        if (multiExposureSession.shotCount >= multiExposureSession.targetShots) {
                            exportPlanarFrame(snap, "MEX", format, target, isDrizzle = false, hasGainmap = false)
                            resetMultiExposure()
                        }
                    } catch (t: Throwable) {
                        onError(t.message ?: t.javaClass.simpleName)
                    } finally {
                        store.close()
                    }
                }
            }

            ProComputationalMode.ADD_ME -> {
                val frameAReady = synchronized(lock) { addMeFrameA != null && addMeMaskA != null }
                if (!frameAReady) {
                    handleAddMeFrameA(store, format, target)
                } else {
                    handleAddMeFrameB(store, format, target, saveB)
                }
            }

            else -> {
                enqueueBackgroundBurstMerge(
                    store = store,
                    mode = mode,
                    format = format,
                    target = target,
                    focalMm = focalMm,
                    sensorWidthMm = sensorW,
                    gyroSamples = activeGyroSamples
                )
            }
        }
    }

    fun finishMultiExposureNow(format: ProCaptureFormat, target: ProSaveTarget) {
        if (multiExposureSession.shotCount <= 0) return
        scope.launch(Dispatchers.Default) {
            runCatching {
                val frame = multiExposureSession.snapshotFrame()
                exportPlanarFrame(frame, "MEX", format, target, isDrizzle = false, hasGainmap = false)
                resetMultiExposure()
            }.onFailure { err ->
                onError(err.message ?: err.javaClass.simpleName)
            }
        }
    }

    fun resetMultiExposure() {
        multiExposureSession.reset()
        val old = onionSkinBitmap
        onionSkinBitmap = null
        old?.recycle()
        onOnionSkinReady(null, 0)
    }

    fun cancelAddMeSession() {
        synchronized(lock) {
            addMeFrameA = null
            addMeMaskA = null
            val old = addMeGhostBitmap
            addMeGhostBitmap = null
            old?.recycle()
        }
        onAddMeGhostReady(null, null, null)
        onAddMeStageChanged(AddMeSessionStage.IDLE)
        onUnlockAeAfRequested()
    }

    fun abortActiveCaptureOnly() {
        val store = synchronized(lock) {
            activeSpillStore.also { activeSpillStore = null }
        }
        store?.abort()
        onBurstProgress(0, 0)
    }

    fun abortAll() {
        abortActiveCaptureOnly()
        val jobs = synchronized(lock) {
            val copy = activeMergeJobs.values.toList()
            activeMergeJobs.clear()
            copy
        }
        jobs.forEach { it.cancel() }
        resetMultiExposure()
        cancelAddMeSession()
    }

    private fun handleAddMeFrameA(store: BurstStreamingSpillStore, format: ProCaptureFormat, target: ProSaveTarget) {
        onAddMeStageChanged(AddMeSessionStage.EXTRACTING_SUBJECT_A)
        scope.launch(Dispatchers.Default) {
            var tempFile: File? = null
            try {
                val frameA = store.readFrameInto(0)
                val bmpA = BurstHdrAndNdFuser.planarRgbToArgbBitmap(frameA)
                try {
                    val savedFile = File(context.cacheDir, "addme_a_${UUID.randomUUID().toString().take(8)}.jpg")
                    tempFile = savedFile
                    encodeBitmapToFile(bmpA, ProCaptureFormat.JPEG, savedFile)
                    exportHelper.saveAtomically(savedFile, stampStem("ADDME_A"), "jpg", "image/jpeg", target)
                    val maskA = extractSubjectMask(savedFile, frameA.width, frameA.height)
                    val (refLumaSmall, refMaskSmall) = buildAlignmentReference(frameA, maskA)
                    val ghostBmp = buildGhostOverlayBitmap(bmpA, maskA)
                    synchronized(lock) {
                        addMeFrameA = frameA
                        addMeMaskA = maskA
                        val old = addMeGhostBitmap
                        addMeGhostBitmap = ghostBmp
                        old?.recycle()
                    }
                    onAddMeGhostReady(ghostBmp, refLumaSmall, refMaskSmall)
                    onAddMeStageChanged(AddMeSessionStage.READY_FOR_FRAME_B)
                } finally {
                    bmpA.recycle()
                }
            } catch (t: Throwable) {
                onError(t.message ?: t.javaClass.simpleName)
                cancelAddMeSession()
            } finally {
                tempFile?.delete()
                store.close()
            }
        }
    }

    private fun handleAddMeFrameB(
        store: BurstStreamingSpillStore,
        format: ProCaptureFormat,
        target: ProSaveTarget,
        saveFrameB: Boolean
    ) {
        val frameA: PlanarRgbFrame
        val maskA: FloatArray
        synchronized(lock) {
            frameA = addMeFrameA ?: run { store.close(); return }
            maskA = addMeMaskA ?: run { store.close(); return }
        }
        onAddMeStageChanged(AddMeSessionStage.COMPOSITING_FINAL)
        val jobId = "procam_addme_${UUID.randomUUID().toString().take(8)}"
        val jobLabel = context.getString(R.string.pro_camera_comp_add_me)
        val cancelledFlag = AtomicBoolean(false)
        registerJob(jobId, jobLabel, cancelledFlag)

        val job = scope.launch(Dispatchers.Default) {
            var tempB: File? = null
            try {
                publishJob(jobId, jobLabel, EditConversionJobState.RUNNING, 15, 1, 4)
                val frameB = store.readFrameInto(0)
                val bmpB = BurstHdrAndNdFuser.planarRgbToArgbBitmap(frameB)
                try {
                    val savedFile = File(context.cacheDir, "addme_b_${UUID.randomUUID().toString().take(8)}.jpg")
                    tempB = savedFile
                    encodeBitmapToFile(bmpB, ProCaptureFormat.JPEG, savedFile)
                    if (saveFrameB) {
                        exportHelper.saveAtomically(savedFile, stampStem("ADDME_B"), "jpg", "image/jpeg", target)
                    }
                    publishJob(jobId, jobLabel, EditConversionJobState.RUNNING, 40, 2, 4)
                    val maskB = extractSubjectMask(savedFile, frameB.width, frameB.height)
                    if (cancelledFlag.get()) throw CancellationException("Cancelled")
                    publishJob(jobId, jobLabel, EditConversionJobState.RUNNING, 68, 3, 4)

                    val (matchedB, matchedMaskB) = if (frameB.width == frameA.width && frameB.height == frameA.height) {
                        frameB to maskB
                    } else {
                        resizePlanarAndMask(frameB, maskB, frameA.width, frameA.height)
                    }
                    val result = AddMeCompositor.compositeAddMe(frameA, maskA, matchedB, matchedMaskB)
                    val outcome = exportPlanarFrame(result.composite, "ADDME_GROUP", format, target, isDrizzle = false, hasGainmap = false)
                    publishJob(jobId, jobLabel, EditConversionJobState.COMPLETED, 100, 4, 4)
                    onMessage(UiText.StringResource(R.string.pro_camera_add_me_done_snack, outcome.primaryDisplayName))
                } finally {
                    bmpB.recycle()
                }
            } catch (ce: CancellationException) {
                publishJob(jobId, jobLabel, EditConversionJobState.CANCELLED, 0, 0, 4)
            } catch (t: Throwable) {
                publishJob(jobId, jobLabel, EditConversionJobState.FAILED, 0, 0, 4, t.message)
                onError(t.message ?: t.javaClass.simpleName)
            } finally {
                tempB?.delete()
                store.close()
                synchronized(lock) { activeMergeJobs.remove(jobId) }
                cancelAddMeSession()
            }
        }
        synchronized(lock) { activeMergeJobs[jobId] = job }
    }

    private fun enqueueBackgroundBurstMerge(
        store: BurstStreamingSpillStore,
        mode: ProComputationalMode,
        format: ProCaptureFormat,
        target: ProSaveTarget,
        focalMm: Float,
        sensorWidthMm: Float,
        gyroSamples: List<GyroSample>
    ) {
        val jobId = "procam_burst_${UUID.randomUUID().toString().take(8)}"
        val jobLabel = context.getString(mode.labelRes)
        val metas = store.snapshotMetas()
        val paused = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)

        registerJob(jobId, jobLabel, cancelled, paused)
        onMessage(UiText.StringResource(R.string.pro_camera_burst_queued_snack, jobLabel))

        val job = scope.launch(Dispatchers.Default) {
            var lastPublishMs = 0L
            fun report(pct: Int, done: Int) {
                val now = System.currentTimeMillis()
                if (now - lastPublishMs >= 500L || pct >= 100) {
                    lastPublishMs = now
                    publishJob(jobId, jobLabel, EditConversionJobState.RUNNING, pct, done, metas.size)
                }
            }

            try {
                val sharpnessScores = FloatArray(metas.size) { metas[it].sharpnessScore }
                val clipped = FloatArray(metas.size) { metas[it].highlightClipFraction }
                val refIdx = TilePyramidAligner.selectSharpestReferenceIndex(sharpnessScores, clipped)
                val refMeta = metas[refIdx]
                val homographies = List<FloatArray?>(metas.size) { i ->
                    if (i == refIdx) null
                    else GyroIntegratedHomography.buildRotationHomography(
                        gyroSamples, refMeta.timestampNs, metas[i].timestampNs, focalMm, sensorWidthMm, refMeta.width, refMeta.height
                    )
                }

                // Keep at most 1 reusable candidate frame buffer in RAM during burst merge
                var reusableCand: PlanarRgbFrame? = null
                fun checkStateBlocking() {
                    while (paused.get() && !cancelled.get()) Thread.sleep(150L)
                    if (cancelled.get()) throw CancellationException("Cancelled")
                }
                val streamProvider: (Int) -> PlanarRgbFrame = { idx ->
                    checkStateBlocking()
                    store.readFrameInto(idx, reusableCand).also { reusableCand = it }
                }

                when (mode) {
                    ProComputationalMode.HDR_PLUS, ProComputationalMode.NIGHT_SIGHT -> {
                        val isNight = mode == ProComputationalMode.NIGHT_SIGHT
                        val hdr = BurstHdrAndNdFuser.fuseHdrBurstToLinear16(
                            frameCount = metas.size, referenceIndex = refIdx, frameProvider = streamProvider,
                            initialHomographies = homographies, isNightSight = isNight, onProgress = { report(it, metas.size) }
                        )
                        reusableCand = null
                        val (bmp, hasGainmap) = BurstHdrAndNdFuser.renderHdr16ToBitmapWithGainmap(hdr, isNight)
                        try {
                            exportBitmap(bmp, if (isNight) "NIGHT" else "HDR", format, target, isDrizzle = false, hasGainmap = hasGainmap)
                        } finally {
                            bmp.recycle()
                        }
                    }

                    ProComputationalMode.DRIZZLE_48MP -> {
                        val drizzled = DrizzleSuperResEngine.drizzleSuperResolve(
                            frameCount = metas.size, referenceIndex = refIdx, frameProvider = streamProvider,
                            frameSharpnessWeights = sharpnessScores, initialHomographies = homographies,
                            onProgress = { report(it, metas.size) }
                        )
                        reusableCand = null
                        exportPlanarFrame(drizzled, "DRIZZLE_48MP", format, target, isDrizzle = true, hasGainmap = false)
                    }

                    ProComputationalMode.VIRTUAL_ND -> {
                        val nd = BurstHdrAndNdFuser.fuseVirtualNd(
                            frameCount = metas.size, referenceIndex = refIdx, frameProvider = streamProvider,
                            onProgress = { report(it, metas.size) }
                        )
                        reusableCand = null
                        exportPlanarFrame(nd, "VND", format, target, isDrizzle = false, hasGainmap = false)
                    }

                    ProComputationalMode.ASTRO_TRIPOD -> {
                        val (astro, _) = AstroStarStacker.stackStarAlignedFromSpillStore(
                            store = store, frameCount = metas.size, referenceIndex = refIdx,
                            checkPauseOrCancel = ::checkStateBlocking, onProgress = { report(it, metas.size) }
                        )
                        exportPlanarFrame(astro, "ASTRO", format, target, isDrizzle = false, hasGainmap = false)
                    }

                    else -> Unit
                }
                publishJob(jobId, jobLabel, EditConversionJobState.COMPLETED, 100, metas.size, metas.size)
            } catch (_: CancellationException) {
                publishJob(jobId, jobLabel, EditConversionJobState.CANCELLED, 0, 0, metas.size)
            } catch (t: Throwable) {
                publishJob(jobId, jobLabel, EditConversionJobState.FAILED, 0, 0, metas.size, t.message)
                onError(t.message ?: t.javaClass.simpleName)
            } finally {
                store.close()
                synchronized(lock) { activeMergeJobs.remove(jobId) }
            }
        }
        synchronized(lock) { activeMergeJobs[jobId] = job }
    }

    private suspend fun extractSubjectMask(photoFile: File, targetW: Int, targetH: Int): FloatArray {
        val engine = localAiImageEngine
        val repo = localAiModelRepository
        val leaseMgr = onnxSessionLeaseManager
        if (engine != null && repo != null && leaseMgr != null) {
            val preferredIds = listOf("birefnet-lite", "modnet-portrait-matting", "isnet-general-use", "u2netp")
            val installed = repo.installedModelsForCapability(LocalAiCapability.BACKGROUND_REMOVAL).map { it.spec.id }
            val chosenId = preferredIds.firstOrNull { it in installed }
            if (chosenId != null) {
                val res = runCatching {
                    leaseMgr.withQueueLease(owner = "pro_camera_add_me", evictOnDrain = true) {
                        engine.generateSubjectAlphaMask(Uri.fromFile(photoFile), perJobOverrideModelId = chosenId)
                    }.getOrNull()
                }.getOrNull()
                if (res != null && res.rawAlpha.size >= res.maskWidth * res.maskHeight) {
                    return resampleMaskBilinear(res.rawAlpha, res.maskWidth, res.maskHeight, targetW, targetH)
                }
            }
        }
        // Lightweight fallback center-weighted elliptical matte when ONNX model is unavailable
        return FloatArray(targetW * targetH) { idx ->
            val x = (idx % targetW).toFloat() / targetW.coerceAtLeast(1)
            val y = (idx / targetW).toFloat() / targetH.coerceAtLeast(1)
            val dx = (x - 0.5f) / 0.34f
            val dy = (y - 0.54f) / 0.40f
            val d = dx * dx + dy * dy
            (1f - (d - 0.45f) * 1.15f).coerceIn(0f, 1f)
        }
    }

    private fun buildAlignmentReference(frame: PlanarRgbFrame, mask: FloatArray): Pair<FloatArray, FloatArray> {
        val rw = ALIGN_REF_W
        val rh = ALIGN_REF_H
        val luma = frame.extractLumaOrGreen()
        val refLuma = FloatArray(rw * rh)
        val refMask = FloatArray(rw * rh)
        for (y in 0 until rh) {
            val sy = (y * frame.height) / rh
            val sRow = sy * frame.width
            val dRow = y * rw
            for (x in 0 until rw) {
                val sx = (x * frame.width) / rw
                refLuma[dRow + x] = luma[sRow + sx]
                refMask[dRow + x] = mask[sRow + sx]
            }
        }
        return refLuma to refMask
    }

    private fun buildGhostOverlayBitmap(source: Bitmap, mask: FloatArray): Bitmap {
        val maxEdge = 720
        val scale = min(1f, maxEdge.toFloat() / max(source.width, source.height).coerceAtLeast(1))
        val gw = (source.width * scale).roundToInt().coerceAtLeast(1)
        val gh = (source.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (gw != source.width || gh != source.height) {
            Bitmap.createScaledBitmap(source, gw, gh, true)
        } else source.copy(Bitmap.Config.ARGB_8888, true)
        val out = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
        val px = IntArray(gw * gh)
        scaled.getPixels(px, 0, gw, 0, 0, gw, gh)
        val maskW = source.width
        val maskH = source.height
        for (y in 0 until gh) {
            val my = (y * maskH) / gh
            val mRow = my * maskW
            val pRow = y * gw
            for (x in 0 until gw) {
                val mx = (x * maskW) / gw
                val a = mask[mRow + mx].coerceIn(0f, 1f)
                val c = px[pRow + x]
                // Emphasize Frame A group silhouettes cleanly while keeping background aligned
                val outAlpha = ((0.42f + 0.48f * a) * 255f).roundToInt().coerceIn(0, 255)
                px[pRow + x] = Color.argb(outAlpha, Color.red(c), Color.green(c), Color.blue(c))
            }
        }
        out.setPixels(px, 0, gw, 0, 0, gw, gh)
        if (scaled !== source) scaled.recycle()
        return out
    }

    private suspend fun exportPlanarFrame(
        frame: PlanarRgbFrame,
        prefix: String,
        format: ProCaptureFormat,
        target: ProSaveTarget,
        isDrizzle: Boolean,
        hasGainmap: Boolean
    ): ProCameraCaptureOutcome {
        val bmp = BurstHdrAndNdFuser.planarRgbToArgbBitmap(frame)
        return try {
            exportBitmap(bmp, prefix, format, target, isDrizzle, hasGainmap)
        } finally {
            bmp.recycle()
        }
    }

    private suspend fun exportBitmap(
        bmp: Bitmap,
        prefix: String,
        format: ProCaptureFormat,
        target: ProSaveTarget,
        isDrizzle: Boolean,
        hasGainmap: Boolean
    ): ProCameraCaptureOutcome = withContext(Dispatchers.IO) {
        val useHeic = format == ProCaptureFormat.HEIC
        val ext = if (useHeic) "heic" else "jpg"
        val mime = if (useHeic) "image/heic" else "image/jpeg"
        val stem = stampStem(prefix)
        val scratch = File(context.cacheDir, "$stem.$ext")
        try {
            encodeBitmapToFile(bmp, format, scratch)
            val (uri, displayName) = exportHelper.saveAtomically(scratch, stem, ext, mime, target)
            val outcome = ProCameraCaptureOutcome(uri, null, displayName, isDng = false, mimeType = mime, isDrizzle48Mp = isDrizzle, hasUltraHdrGainmap = hasGainmap)
            onCaptureSaved(outcome)
            outcome
        } finally {
            scratch.delete()
        }
    }

    private suspend fun encodeBitmapToFile(bmp: Bitmap, format: ProCaptureFormat, outFile: File) {
        if (format == ProCaptureFormat.HEIC && imageFormatTranscoder != null) {
            imageFormatTranscoder.encodeBitmapToFile(bmp, ImageOutputFormat.HEIC, 94, outFile)
        } else {
            outFile.outputStream().buffered().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
        }
    }

    private fun registerJob(jobId: String, label: String, cancelled: AtomicBoolean, paused: AtomicBoolean = AtomicBoolean(false)) {
        editConversionRegistry?.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = label,
                state = EditConversionJobState.QUEUED,
                percent = 0
            ),
            object : EditConversionJobActions {
                override fun pause() {
                    paused.set(true)
                    publishJob(jobId, label, EditConversionJobState.PAUSED, editConversionRegistry.get(jobId)?.percent ?: 0, 0, 1)
                }
                override fun resume() {
                    paused.set(false)
                    publishJob(jobId, label, EditConversionJobState.RUNNING, editConversionRegistry.get(jobId)?.percent ?: 0, 0, 1)
                }
                override fun cancel() {
                    cancelled.set(true)
                    synchronized(lock) { activeMergeJobs[jobId]?.cancel() }
                }
                override fun retry() = Unit
            }
        )
    }

    private fun publishJob(jobId: String, label: String, state: EditConversionJobState, pct: Int, done: Int, total: Int, err: String? = null) {
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = label,
                state = state,
                percent = pct.coerceIn(0, 100),
                unitsDone = done,
                unitsTotal = total.coerceAtLeast(1),
                itemsDone = done,
                itemsTotal = total.coerceAtLeast(1),
                errorDetail = err
            )
        )
    }

    private fun resampleMaskBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val out = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val sy = (y.toFloat() * (sh - 1)) / max(1, dh - 1)
            val dRow = y * dw
            for (x in 0 until dw) {
                val sx = (x.toFloat() * (sw - 1)) / max(1, dw - 1)
                out[dRow + x] = TilePyramidAligner.sampleBilinear(src, sw, sh, sx, sy).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun resizePlanarAndMask(src: PlanarRgbFrame, mask: FloatArray, dw: Int, dh: Int): Pair<PlanarRgbFrame, FloatArray> {
        val r = FloatArray(dw * dh)
        val g = FloatArray(dw * dh)
        val b = FloatArray(dw * dh)
        val m = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val sy = (y.toFloat() * (src.height - 1)) / max(1, dh - 1)
            val row = y * dw
            for (x in 0 until dw) {
                val sx = (x.toFloat() * (src.width - 1)) / max(1, dw - 1)
                r[row + x] = TilePyramidAligner.sampleBilinear(src.r, src.width, src.height, sx, sy)
                g[row + x] = TilePyramidAligner.sampleBilinear(src.g, src.width, src.height, sx, sy)
                b[row + x] = TilePyramidAligner.sampleBilinear(src.b, src.width, src.height, sx, sy)
                m[row + x] = TilePyramidAligner.sampleBilinear(mask, src.width, src.height, sx, sy)
            }
        }
        return PlanarRgbFrame(dw, dh, r, g, b, src.timestampNs) to m
    }

    private fun stampStem(prefix: String): String =
        "${prefix}_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}"

    companion object {
        const val ALIGN_REF_W = 160
        const val ALIGN_REF_H = 120
    }
}
