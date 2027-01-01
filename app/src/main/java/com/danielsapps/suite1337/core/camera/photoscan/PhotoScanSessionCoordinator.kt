package com.danielsapps.suite1337.core.camera.photoscan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.Image
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.camera.pro.ProCameraCaptureOutcome
import com.danielsapps.suite1337.core.camera.pro.ProCameraExportHelper
import com.danielsapps.suite1337.core.camera.pro.ProSaveTarget
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuadDetector
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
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
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class PhotoScanReviewState(
    val previewBitmap: Bitmap,
    val baseFusedImage: PhotoScanRgbImage,
    val innerCropBounds: PhotoScanInnerCropBounds?,
    val cropToInnerPhoto: Boolean,
    val customCornerQuad: DocumentQuad,
    val isAdjustingCorners: Boolean = false,
    val rotationDegrees: Int = 0,
    val autoRotatedApplied: Boolean = false,
    val restoreVintageColors: Boolean = false,
    val framesFusedCount: Int = 1,
    val usedMultiAngleFusion: Boolean = false
)

data class PhotoScanSessionState(
    val guideUpdate: PhotoScanGuideUpdate = PhotoScanGuideUpdate(),
    val isFusing: Boolean = false,
    val fusionPercent: Int = 0,
    val reviewSession: PhotoScanReviewState? = null,
    val isSaving: Boolean = false,
    val lastSavedUri: Uri? = null,
    val stickyArchivalDate: PhotoScanArchivalDate? = null,
    val dotCompletedTick: Long = 0L
)

/**
 * Shared Android PhotoScan session coordinator for both `ProCameraScreen` and
 * `DocumentScannerScreen`:
 * - Spills each captured Camera2 `Image` or `Bitmap` sequentially into `cacheDir/photoscan_<sid>/`
 *   and closes incoming `Image` handles immediately in `finally`.
 * - Drives [PhotoScanDotGuideController] for guided `1 + 4`-dot auto-capture & 1-shot fast bypass.
 * - Executes [PhotoScanGlareFusionEngine.fuseStreaming] on `Dispatchers.Default` with progress
 *   published to [UnifiedEditConversionRegistry].
 * - Manages non-destructive review transforms (Polaroid inner-vs-outer crop, manual 4-corner
 *   loupe adjustment, upright 90° rotation, vintage faded-color / yellow-cast restore) and writes
 *   sticky batch `EXIF DateTimeOriginal` via [ProCameraExportHelper] / `ExportDestinationManager`.
 */
class PhotoScanSessionCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsPreferences: AppSettingsPreferences,
    private val exportHelper: ProCameraExportHelper,
    private val editConversionRegistry: UnifiedEditConversionRegistry?,
    private val onCaptureSaved: (ProCameraCaptureOutcome) -> Unit = {},
    private val onLockAeAfChanged: (Boolean) -> Unit = {},
    private val onMessage: (UiText) -> Unit = {}
) {
    private val controller = PhotoScanDotGuideController(glareRemovalEnabled = true)
    private val lock = Any()

    private val _state = MutableStateFlow(PhotoScanSessionState())
    val state: StateFlow<PhotoScanSessionState> = _state.asStateFlow()

    private var sessionDir: File? = null
    private val spilledFrames = ArrayList<SpilledFrameRef>(5)
    private var activeFusionJob: Job? = null
    private var activePreviewJob: Job? = null
    private var lastBaseLuma: FloatArray? = null
    private var lastBaseW = 0
    private var lastBaseH = 0
    private var latestPitchDeg = 0f
    private var latestRollDeg = 0f
    private var pendingCaptureDotIndex: Int? = null

    private data class SpilledFrameRef(val file: File, val rotationDeg: Int)

    init {
        scope.launch {
            settingsPreferences.settingsFlow.collect { settings ->
                val parsed = PhotoScanArchivalDateCodec.parseIsoDate(settings.photoScanStickyDateIso)
                _state.update { it.copy(stickyArchivalDate = parsed) }
            }
        }
    }

    val isWaitingForDots: Boolean
        get() = controller.stage != PhotoScanGuideStage.IDLE && controller.stage != PhotoScanGuideStage.COMPLETE

    val isGlareRemovalEnabled: Boolean
        get() = controller.glareRemovalEnabled

    fun toggleGlareRemoval(): Boolean {
        val next = !controller.glareRemovalEnabled
        val update = controller.setGlareRemovalEnabled(next)
        if (update.stage == PhotoScanGuideStage.IDLE) {
            clearSpillDirLocked()
            pendingCaptureDotIndex = null
            onLockAeAfChanged(false)
        }
        _state.update { it.copy(guideUpdate = update) }
        return next
    }

    fun setStickyArchivalDate(date: PhotoScanArchivalDate?) {
        val clean = date?.let { PhotoScanArchivalDateCodec.clamp(it) }
        _state.update { it.copy(stickyArchivalDate = clean) }
        val iso = clean?.let { PhotoScanArchivalDateCodec.formatIsoDate(it) }.orEmpty()
        scope.launch {
            runCatching { settingsPreferences.setPhotoScanStickyDateIso(iso) }
        }
    }

    fun updateLatestOrientation(pitchDeg: Float, rollDeg: Float) {
        latestPitchDeg = pitchDeg
        latestRollDeg = rollDeg
    }

    fun onPreviewLuma(luma: FloatArray, width: Int, height: Int, timestampMs: Long, pitchDeg: Float, rollDeg: Float) {
        latestPitchDeg = pitchDeg
        latestRollDeg = rollDeg
        val currentStage = controller.stage
        if (currentStage == PhotoScanGuideStage.IDLE) {
            if (lastBaseLuma == null || lastBaseLuma!!.size != luma.size) {
                lastBaseLuma = FloatArray(luma.size)
            }
            System.arraycopy(luma, 0, lastBaseLuma!!, 0, luma.size)
            lastBaseW = width
            lastBaseH = height
            return
        }
        if (currentStage == PhotoScanGuideStage.COMPLETE || _state.value.isFusing || _state.value.reviewSession != null) {
            return
        }
        val update = controller.onPreviewLumaFrame(luma, width, height, timestampMs, pitchDeg, rollDeg)
        _state.update { it.copy(guideUpdate = update) }
    }

    /**
     * Handles a Camera2 `YUV_420_888` [Image] delivered by `BurstCapturePipeline` /
     * `ProCameraCaptureController`. Closes [image] immediately before returning.
     */
    fun onCamera2YuvFrame(image: Image, sensorRotationDeg: Int) {
        val dir = ensureSessionDirLocked()
        val isBase = controller.stage == PhotoScanGuideStage.IDLE
        val dotIndex = if (isBase) null else (pendingCaptureDotIndex ?: _state.value.guideUpdate.activeDotIndex)
        pendingCaptureDotIndex = null
        val idx = synchronized(lock) { spilledFrames.size }
        val outFile = File(dir, String.format(Locale.US, "frame_%02d.jpg", idx))
        try {
            val nv21 = yuv420ToNv21(image)
            val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            FileOutputStream(outFile).buffered(32 * 1024).use { out ->
                yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 94, out)
            }
            val ref = SpilledFrameRef(outFile, ((sensorRotationDeg % 360) + 360) % 360)
            synchronized(lock) { spilledFrames.add(ref) }
            onFrameSpilled(ref, isBase, dotIndex)
        } catch (t: Throwable) {
            outFile.delete()
            if (!isBase) {
                val u = controller.onDotCaptureFailed()
                _state.update { it.copy(guideUpdate = u) }
            }
            onMessage(UiText.StringResource(R.string.photoscan_error_fusion, t.message ?: t.javaClass.simpleName))
        } finally {
            runCatching { image.close() }
        }
    }

    /**
     * Handles an already-oriented [Bitmap] captured by `LiveAutoscanCameraPane`.
     * Caller relinquishes ownership; this method compresses to cache and recycles [bitmap].
     */
    fun onBitmapFrameCaptured(bitmap: Bitmap) {
        val isBase = controller.stage == PhotoScanGuideStage.IDLE
        val dotIndex = if (isBase) null else (pendingCaptureDotIndex ?: _state.value.guideUpdate.activeDotIndex)
        pendingCaptureDotIndex = null
        scope.launch(Dispatchers.IO) {
            val dir = ensureSessionDirLocked()
            val idx = synchronized(lock) { spilledFrames.size }
            val outFile = File(dir, String.format(Locale.US, "frame_%02d.jpg", idx))
            try {
                FileOutputStream(outFile).buffered(32 * 1024).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out)
                }
                val ref = SpilledFrameRef(outFile, 0)
                synchronized(lock) { spilledFrames.add(ref) }
                onFrameSpilled(ref, isBase, dotIndex)
            } catch (t: Throwable) {
                outFile.delete()
                if (!isBase) {
                    val u = controller.onDotCaptureFailed()
                    _state.update { it.copy(guideUpdate = u) }
                }
                onMessage(UiText.StringResource(R.string.photoscan_error_fusion, t.message ?: t.javaClass.simpleName))
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        }
    }

    fun markAutoCaptureDispatched(dotIndex: Int) {
        pendingCaptureDotIndex = dotIndex
    }

    private fun onFrameSpilled(ref: SpilledFrameRef, isBase: Boolean, dotIndex: Int?) {
        val nowMs = System.currentTimeMillis()
        if (isBase) {
            val baseQuad = runCatching {
                val sample = decodeOrientedBitmap(ref.file, ref.rotationDeg, maxEdgePx = 280)
                try {
                    val w = sample.width; val h = sample.height
                    val px = IntArray(w * h); sample.getPixels(px, 0, w, 0, 0, w, h)
                    DocumentQuadDetector.detectDocumentQuad(px, w, h)
                } finally {
                    if (!sample.isRecycled) sample.recycle()
                }
            }.getOrDefault(DocumentQuad.fullPage())

            val update = controller.onBaseFrameCaptured(
                baseQuadNorm = baseQuad,
                baseLuma = lastBaseLuma,
                width = lastBaseW,
                height = lastBaseH,
                timestampMs = nowMs,
                pitchDeg = latestPitchDeg,
                rollDeg = latestRollDeg
            )
            _state.update { it.copy(guideUpdate = update) }
            if (update.stage == PhotoScanGuideStage.COMPLETE) {
                startFusion()
            } else {
                onLockAeAfChanged(true)
            }
        } else {
            val idx = dotIndex ?: controller.snapshot().activeDotIndex ?: 0
            val update = controller.onDotFrameCaptured(idx, nowMs)
            _state.update {
                it.copy(
                    guideUpdate = update,
                    dotCompletedTick = it.dotCompletedTick + 1L
                )
            }
            if (update.stage == PhotoScanGuideStage.COMPLETE) {
                onLockAeAfChanged(false)
                startFusion()
            }
        }
    }

    private fun startFusion() {
        val refs: List<SpilledFrameRef>
        val baseQuad: DocumentQuad
        val hints: List<Pair<Float, Float>>
        synchronized(lock) {
            refs = spilledFrames.toList()
            baseQuad = controller.snapshot().baseQuad ?: DocumentQuad.fullPage()
            hints = controller.capturedHintOffsetsNorm()
        }
        if (refs.isEmpty()) return

        activeFusionJob?.cancel()
        val jobId = "photoscan_${UUID.randomUUID().toString().take(8)}"
        val rootLabel = context.getString(R.string.feature_photo_scan_title)
        _state.update { it.copy(isFusing = true, fusionPercent = 0) }
        publishJob(jobId, rootLabel, EditConversionJobState.RUNNING, 0)

        activeFusionJob = scope.launch(Dispatchers.Default) {
            try {
                val result = PhotoScanGlareFusionEngine.fuseStreaming(
                    frameCount = refs.size,
                    baseQuadNorm = baseQuad,
                    loadFrame = { idx -> loadRgbImage(refs[idx], maxEdgePx = 1440) },
                    hintOffsetsNorm = hints,
                    config = PhotoScanFusionConfig(maxOutputEdgePx = 1440),
                    onProgress = { pct ->
                        _state.update { it.copy(fusionPercent = pct) }
                        publishJob(jobId, rootLabel, EditConversionJobState.RUNNING, pct)
                    }
                )
                val initialCrop = result.innerCropBounds != null
                val initialQuad = if (initialCrop) result.innerCropBounds!!.toDocumentQuad() else DocumentQuad.fullPage()
                val initialRot = result.suggestedRotationDegrees
                val preview = renderReviewBitmap(
                    base = result.fusedImage,
                    quadNorm = initialQuad,
                    rotationDeg = initialRot,
                    restoreColors = false
                )
                val oldBmp = _state.value.reviewSession?.previewBitmap
                _state.update {
                    it.copy(
                        isFusing = false,
                        fusionPercent = 100,
                        reviewSession = PhotoScanReviewState(
                            previewBitmap = preview,
                            baseFusedImage = result.fusedImage,
                            innerCropBounds = result.innerCropBounds,
                            cropToInnerPhoto = initialCrop,
                            customCornerQuad = initialQuad,
                            rotationDegrees = initialRot,
                            autoRotatedApplied = initialRot != 0,
                            restoreVintageColors = false,
                            framesFusedCount = result.framesFusedCount,
                            usedMultiAngleFusion = result.usedMultiAngleFusion
                        )
                    )
                }
                if (oldBmp != null && oldBmp !== preview && !oldBmp.isRecycled) oldBmp.recycle()
                publishJob(jobId, rootLabel, EditConversionJobState.COMPLETED, 100)
            } catch (ce: CancellationException) {
                publishJob(jobId, rootLabel, EditConversionJobState.CANCELLED, 0)
                throw ce
            } catch (t: Throwable) {
                publishJob(jobId, rootLabel, EditConversionJobState.FAILED, 0, t.message)
                _state.update { it.copy(isFusing = false, fusionPercent = 0) }
                onMessage(UiText.StringResource(R.string.photoscan_error_fusion, t.message ?: t.javaClass.simpleName))
                resetSession()
            } finally {
                synchronized(lock) { clearSpillDirLocked() }
            }
        }
    }

    fun setCropToInnerPhoto(cropInner: Boolean) = mutateReviewAndRefresh { r ->
        val nextQuad = if (cropInner && r.innerCropBounds != null) {
            r.innerCropBounds.toDocumentQuad()
        } else {
            DocumentQuad.fullPage()
        }
        r.copy(cropToInnerPhoto = cropInner, customCornerQuad = nextQuad)
    }

    fun setAdjustingCorners(adjusting: Boolean) {
        _state.update { st ->
            val r = st.reviewSession ?: return@update st
            st.copy(reviewSession = r.copy(isAdjustingCorners = adjusting))
        }
    }

    fun updateReviewCorner(cornerIndex: Int, normX: Float, normY: Float) {
        _state.update { st ->
            val r = st.reviewSession ?: return@update st
            val pt = com.danielsapps.suite1337.core.documents.scanner.Point2D(normX.coerceIn(0f, 1f), normY.coerceIn(0f, 1f))
            val q = r.customCornerQuad
            val next = when (cornerIndex) {
                0 -> q.copy(topLeft = pt)
                1 -> q.copy(topRight = pt)
                2 -> q.copy(bottomRight = pt)
                else -> q.copy(bottomLeft = pt)
            }
            st.copy(reviewSession = r.copy(customCornerQuad = next))
        }
    }

    fun commitCornerAdjustment() = mutateReviewAndRefresh { it.copy(isAdjustingCorners = false) }

    fun rotateReview90Clockwise() = mutateReviewAndRefresh { r ->
        r.copy(rotationDegrees = (r.rotationDegrees + 90) % 360)
    }

    fun toggleRestoreVintageColors() = mutateReviewAndRefresh { r ->
        r.copy(restoreVintageColors = !r.restoreVintageColors)
    }

    fun saveReviewedPrint(
        saveTarget: ProSaveTarget,
        scanAnother: Boolean,
        onSavedDone: () -> Unit = {}
    ) {
        val review = _state.value.reviewSession ?: return
        val archivalDate = _state.value.stickyArchivalDate
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true) }
        scope.launch(Dispatchers.IO) {
            val stem = "PSCAN_${SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())}"
            val tempDir = File(context.cacheDir, "photoscan_export").apply { mkdirs() }
            val tempJpg = File(tempDir, "$stem.jpg")
            try {
                val finalBmp = withContext(Dispatchers.Default) {
                    renderReviewBitmap(review.baseFusedImage, review.customCornerQuad, review.rotationDegrees, review.restoreVintageColors)
                }
                try {
                    FileOutputStream(tempJpg).buffered(32 * 1024).use { out ->
                        finalBmp.compress(Bitmap.CompressFormat.JPEG, 94, out)
                    }
                } finally {
                    if (!finalBmp.isRecycled) finalBmp.recycle()
                }
                writeExifMetadata(tempJpg, archivalDate)
                val dateTakenMs = archivalDate?.let { PhotoScanArchivalDateCodec.toEpochMillis(it) }
                    ?: System.currentTimeMillis()
                val (savedUri, displayName) = exportHelper.saveAtomically(
                    sourceFile = tempJpg,
                    stem = stem,
                    extension = "jpg",
                    mimeType = "image/jpeg",
                    target = saveTarget,
                    dateTakenMs = dateTakenMs
                )
                _state.update { it.copy(isSaving = false, lastSavedUri = savedUri) }
                onCaptureSaved(
                    ProCameraCaptureOutcome(
                        primaryUri = savedUri,
                        primaryDisplayName = displayName,
                        isDng = false,
                        mimeType = "image/jpeg"
                    )
                )
                val msg = if (archivalDate != null) {
                    UiText.StringResource(
                        R.string.photoscan_saved_dated_snack,
                        displayName,
                        PhotoScanArchivalDateCodec.formatIsoDate(archivalDate)
                    )
                } else {
                    UiText.StringResource(R.string.photoscan_saved_snack, displayName)
                }
                onMessage(msg)
                resetSession()
                if (!scanAnother) onSavedDone()
            } catch (t: Throwable) {
                _state.update { it.copy(isSaving = false) }
                onMessage(UiText.StringResource(R.string.photoscan_error_save, t.message ?: t.javaClass.simpleName))
            } finally {
                runCatching { tempJpg.delete() }
            }
        }
    }

    fun buildReviewedBitmapForBatch(): Bitmap? {
        val r = _state.value.reviewSession ?: return null
        return renderReviewBitmap(r.baseFusedImage, r.customCornerQuad, r.rotationDegrees, r.restoreVintageColors)
    }

    suspend fun stageForAiHandoff(preset: PhotoScanAiHandoffPreset): Uri? = withContext(Dispatchers.IO) {
        val r = _state.value.reviewSession ?: return@withContext null
        val archivalDate = _state.value.stickyArchivalDate
        val dir = File(context.cacheDir, "photoscan_handoff").apply { mkdirs() }
        val file = File(dir, "photoscan_ai_${System.currentTimeMillis()}.jpg")
        return@withContext runCatching {
            val bmp = withContext(Dispatchers.Default) {
                renderReviewBitmap(r.baseFusedImage, r.customCornerQuad, r.rotationDegrees, r.restoreVintageColors)
            }
            try {
                FileOutputStream(file).buffered(32 * 1024).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 94, out)
                }
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
            writeExifMetadata(file, archivalDate)
            PhotoScanAiHandoffBus.setPending(preset)
            Uri.fromFile(file)
        }.onFailure {
            runCatching { file.delete() }
            onMessage(UiText.StringResource(R.string.photoscan_handoff_ai_failed))
        }.getOrNull()
    }

    fun resetSession() {
        activeFusionJob?.cancel()
        activeFusionJob = null
        activePreviewJob?.cancel()
        activePreviewJob = null
        synchronized(lock) { clearSpillDirLocked() }
        pendingCaptureDotIndex = null
        onLockAeAfChanged(false)
        val oldReviewBmp = _state.value.reviewSession?.previewBitmap
        val resetUpdate = controller.reset()
        _state.update {
            it.copy(
                guideUpdate = resetUpdate,
                isFusing = false,
                fusionPercent = 0,
                reviewSession = null,
                isSaving = false
            )
        }
        if (oldReviewBmp != null && !oldReviewBmp.isRecycled) oldReviewBmp.recycle()
    }

    fun onScreenStopped() {
        if (controller.stage != PhotoScanGuideStage.IDLE && controller.stage != PhotoScanGuideStage.COMPLETE) {
            resetSession()
        }
    }

    fun close() = resetSession()

    private fun mutateReviewAndRefresh(transform: (PhotoScanReviewState) -> PhotoScanReviewState) {
        val current = _state.value.reviewSession ?: return
        val updated = transform(current)
        _state.update { it.copy(reviewSession = updated) }
        activePreviewJob?.cancel()
        activePreviewJob = scope.launch(Dispatchers.Default) {
            val bmp = renderReviewBitmap(
                base = updated.baseFusedImage,
                quadNorm = updated.customCornerQuad,
                rotationDeg = updated.rotationDegrees,
                restoreColors = updated.restoreVintageColors
            )
            val old = _state.value.reviewSession?.previewBitmap
            _state.update { st ->
                val cur = st.reviewSession ?: return@update st
                st.copy(reviewSession = cur.copy(previewBitmap = bmp))
            }
            if (old != null && old !== bmp && !old.isRecycled) old.recycle()
        }
    }

    private fun renderReviewBitmap(
        base: PhotoScanRgbImage,
        quadNorm: DocumentQuad,
        rotationDeg: Int,
        restoreColors: Boolean
    ): Bitmap {
        val cropped = if (isFullQuad(quadNorm)) base else PhotoScanGlareFusionEngine.cropArgbWithQuad(base, quadNorm, 1600)
        val rotated = PhotoScanGlareFusionEngine.rotateArgbClockwise(cropped, rotationDeg)
        val pixels = if (restoreColors) {
            PhotoScanGlareFusionEngine.restoreVintagePrintColors(rotated.argb, rotated.width, rotated.height)
        } else {
            rotated.argb
        }
        return Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, rotated.width, 0, 0, rotated.width, rotated.height)
        }
    }

    private fun isFullQuad(q: DocumentQuad): Boolean =
        q.topLeft.x <= 0.005f && q.topLeft.y <= 0.005f &&
            q.topRight.x >= 0.995f && q.topRight.y <= 0.005f &&
            q.bottomRight.x >= 0.995f && q.bottomRight.y >= 0.995f &&
            q.bottomLeft.x <= 0.005f && q.bottomLeft.y >= 0.995f

    private fun loadRgbImage(ref: SpilledFrameRef, maxEdgePx: Int): PhotoScanRgbImage {
        val bmp = decodeOrientedBitmap(ref.file, ref.rotationDeg, maxEdgePx)
        try {
            val w = bmp.width; val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            return PhotoScanRgbImage(w, h, px)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun decodeOrientedBitmap(file: File, rotationDeg: Int, maxEdgePx: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxSide = max(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while ((maxSide / sample) > maxEdgePx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: error("Failed to decode PhotoScan frame.")
        val rot = ((rotationDeg % 360) + 360) % 360
        if (rot == 0) return decoded
        val matrix = Matrix().apply { postRotate(rot.toFloat()) }
        val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (rotated !== decoded) decoded.recycle()
        return rotated
    }

    private fun writeExifMetadata(file: File, archivalDate: PhotoScanArchivalDate?) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "1337 Suite PhotoScan")
            if (archivalDate != null) {
                val formatted = PhotoScanArchivalDateCodec.formatExifDateTimeOriginal(archivalDate)
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formatted)
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, formatted)
                exif.setAttribute(ExifInterface.TAG_DATETIME, formatted)
            }
            exif.saveAttributes()
        }
    }

    private fun yuv420ToNv21(image: Image): ByteArray {
        val w = image.width; val h = image.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val yPlane = image.planes[0]; val uPlane = image.planes[1]; val vPlane = image.planes[2]
        val yBuf = yPlane.buffer; val uBuf = uPlane.buffer; val vBuf = vPlane.buffer
        var out = 0
        for (y in 0 until h) {
            val rowOff = y * yPlane.rowStride
            for (x in 0 until w) nv21[out++] = yBuf.get(rowOff + x * yPlane.pixelStride)
        }
        val uvH = h / 2; val uvW = w / 2
        for (y in 0 until uvH) {
            val uRow = y * uPlane.rowStride; val vRow = y * vPlane.rowStride
            for (x in 0 until uvW) {
                nv21[out++] = vBuf.get(vRow + x * vPlane.pixelStride)
                nv21[out++] = uBuf.get(uRow + x * uPlane.pixelStride)
            }
        }
        return nv21
    }

    private fun ensureSessionDirLocked(): File = synchronized(lock) {
        val cur = sessionDir
        if (cur != null && cur.isDirectory) return cur
        File(context.cacheDir, "photoscan_${UUID.randomUUID().toString().take(8)}").apply {
            mkdirs()
            sessionDir = this
        }
    }

    private fun clearSpillDirLocked() {
        spilledFrames.clear()
        sessionDir?.let { dir -> runCatching { dir.deleteRecursively() } }
        sessionDir = null
    }

    private fun publishJob(
        jobId: String,
        label: String,
        state: EditConversionJobState,
        percent: Int,
        error: String? = null
    ) {
        editConversionRegistry?.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                rootLabel = label,
                state = state,
                percent = percent.coerceIn(0, 100),
                unitsDone = percent,
                unitsTotal = 100,
                itemsDone = if (state == EditConversionJobState.COMPLETED) 1 else 0,
                itemsTotal = 1,
                errorDetail = error
            )
        )
    }

    companion object {
        const val DEFAULT_SAVE_TARGET_ID = "default_dcim_suite"

        fun buildSaveTargets(
            context: Context,
            settings: com.danielsapps.suite1337.core.settings.AppSettings,
            syncProfiles: List<com.danielsapps.suite1337.data.local.SyncProfileEntity>,
            exportDestinationManager: com.danielsapps.suite1337.core.storage.ExportDestinationManager,
            privacyUnlocked: Boolean,
            folders: List<com.danielsapps.suite1337.core.gallery.GalleryFolder>
        ): List<ProSaveTarget> = buildList {
            add(
                ProSaveTarget(
                    id = DEFAULT_SAVE_TARGET_ID,
                    kind = com.danielsapps.suite1337.core.camera.pro.ProSaveDestinationKind.DEFAULT_DCIM_SUITE,
                    displayLabel = context.getString(R.string.pro_camera_dest_default),
                    relativePath = com.danielsapps.suite1337.core.storage.ExportDestinationManager.DEFAULT_MEDIA_RELATIVE_PATH
                )
            )
            if (!settings.customExportTreeUri.isNullOrBlank()) {
                val name = settings.customExportDisplayName
                    ?: runCatching {
                        exportDestinationManager.resolveTreeDisplayName(Uri.parse(settings.customExportTreeUri))
                    }.getOrDefault("Custom Folder")
                add(
                    ProSaveTarget(
                        id = "custom_saf",
                        kind = com.danielsapps.suite1337.core.camera.pro.ProSaveDestinationKind.CUSTOM_SAF_TREE,
                        displayLabel = context.getString(R.string.pro_camera_dest_custom, name),
                        explicitTreeUri = settings.customExportTreeUri
                    )
                )
            }
            syncProfiles.filter { it.localPath.isNotBlank() && it.localMountId == "internal" }.forEach { profile ->
                add(
                    ProSaveTarget(
                        id = "sync:${profile.profileId}",
                        kind = com.danielsapps.suite1337.core.camera.pro.ProSaveDestinationKind.FOLDER_SYNC_PAIRED_DIR,
                        displayLabel = context.getString(R.string.pro_camera_dest_sync, profile.name),
                        absoluteDirPath = profile.localPath
                    )
                )
            }
            if (settings.showHiddenFolders && settings.isHiddenFoldersFeatureEnabled && privacyUnlocked) {
                folders.filter { it.isHiddenFolder || it.hasNomedia }
                    .take(12)
                    .forEach { folder ->
                        val dirPath = folder.relativePath.takeIf { it.startsWith("/") }
                            ?: "/storage/emulated/0/${folder.relativePath.trim('/')}"
                        add(
                            ProSaveTarget(
                                id = "nomedia:${folder.bucketId}",
                                kind = com.danielsapps.suite1337.core.camera.pro.ProSaveDestinationKind.UNLOCKED_NOMEDIA_DIR,
                                displayLabel = context.getString(R.string.pro_camera_dest_nomedia, folder.displayName),
                                absoluteDirPath = dirPath
                            )
                        )
                    }
            }
        }
    }
}
