package com.danielsapps.suite1337.core.studio.portrait

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.arthenica.ffmpegkit.ReturnCode
import com.danielsapps.suite1337.core.ai.local.LocalAiImageEngine
import com.danielsapps.suite1337.core.media.FfmpegCancelableRunner
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.studio.photo.stack.PatchMatchAndBlurEngine
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-JVM 2.5D depth-mesh parallax projector computing camera motion paths, occluded-edge
 * masks for LaMa / PatchMatch background fill, and two-layer displaced frame composition.
 */
object DepthParallaxProjector {

    /**
     * Returns `(dxNorm, dyNorm, zoom)` camera offset for [frameIndex] of [totalFrames].
     * Subtle overscan zoom prevents border tearing during depth displacement.
     */
    fun cameraOffsetForFrame(
        frameIndex: Int,
        totalFrames: Int,
        config: ParallaxExportConfig
    ): Triple<Float, Float, Float> {
        val denom = max(1, totalFrames - 1).toFloat()
        val t = (frameIndex.toFloat() / denom).coerceIn(0f, 1f)
        val amp = config.amplitudeFraction.coerceIn(0.01f, 0.08f)
        val angle = t * (2f * PI.toFloat())
        return when (config.motionPreset) {
            ParallaxMotionPreset.HORIZONTAL_DRIFT -> {
                val dx = sin(angle) * amp
                Triple(dx, 0f, 1.0f + amp * 1.6f)
            }
            ParallaxMotionPreset.VERTICAL_ARC -> {
                val dx = (t - 0.5f) * amp * 1.4f
                val dy = -sin(t * PI.toFloat()) * amp * 0.75f
                Triple(dx, dy, 1.0f + amp * 1.8f)
            }
            ParallaxMotionPreset.CIRCULAR_ORBIT -> {
                val dx = cos(angle) * amp * 0.85f
                val dy = sin(angle) * amp * 0.55f
                Triple(dx, dy, 1.0f + amp * 1.9f)
            }
            ParallaxMotionPreset.DOLLY_ZOOM -> {
                val wave = sin(t * PI.toFloat())
                Triple(0f, -wave * amp * 0.25f, 1.0f + amp * 1.4f + wave * 0.08f)
            }
        }
    }

    /** Identifies occluded background pixels revealed around foreground silhouettes. */
    fun computeOcclusionMask(
        depth: FloatArray,
        subjectMask: FloatArray?,
        width: Int,
        height: Int,
        maxShiftPx: Int
    ): BooleanArray {
        val count = width * height
        val mask = BooleanArray(count)
        if (count <= 0 || depth.size < count) return mask
        val dilate = maxShiftPx.coerceIn(2, 24)
        val hasSubject = subjectMask != null && subjectMask.size >= count
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val i = row + x
                val isFg = if (hasSubject) subjectMask!![i] > 0.35f else depth[i] > 0.58f
                if (!isFg) continue
                val x0 = (x - dilate).coerceAtLeast(0)
                val x1 = (x + dilate).coerceAtMost(width - 1)
                val step = max(1, dilate / 3)
                var sx = x0
                while (sx <= x1) {
                    mask[row + sx] = true
                    sx += step
                }
            }
        }
        return mask
    }

    /**
     * Composites a single 2.5D parallax frame from the foreground plate and occluded-edge-filled
     * background plate using depth-scaled camera displacement.
     */
    fun projectParallaxFrame(
        fgPixels: IntArray,
        bgInpaintedPixels: IntArray,
        depth: FloatArray,
        subjectMask: FloatArray?,
        width: Int,
        height: Int,
        dxNorm: Float,
        dyNorm: Float,
        zoom: Float
    ): IntArray {
        val count = width * height
        val out = IntArray(count)
        val hasMask = subjectMask != null && subjectMask.size >= count
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val invZoom = 1f / zoom.coerceAtLeast(1.0f)
        val maxShiftX = dxNorm * width
        val maxShiftY = dyNorm * height

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val idx = row + x
                val zx = cx + (x - cx) * invZoom
                val zy = cy + (y - cy) * invZoom

                // Background drifts subtly opposite to foreground depth plane
                val bgX = (zx - maxShiftX * 0.18f).coerceIn(0f, (width - 1).toFloat())
                val bgY = (zy - maxShiftY * 0.18f).coerceIn(0f, (height - 1).toFloat())
                val bgSample = FrequencySeparationRetouchMath.bilinearSample(bgInpaintedPixels, width, height, bgX, bgY)

                val d = depth[idx].coerceIn(0f, 1f)
                val fgShiftX = maxShiftX * (0.2f + d * 0.8f)
                val fgShiftY = maxShiftY * (0.2f + d * 0.8f)
                val fgX = (zx + fgShiftX).coerceIn(0f, (width - 1).toFloat())
                val fgY = (zy + fgShiftY).coerceIn(0f, (height - 1).toFloat())

                val fgIdx = fgY.roundToInt().coerceIn(0, height - 1) * width +
                    fgX.roundToInt().coerceIn(0, width - 1)
                val alpha = if (hasMask) subjectMask!![fgIdx].coerceIn(0f, 1f) else {
                    ((depth[fgIdx] - 0.35f) / 0.35f).coerceIn(0f, 1f)
                }
                if (alpha <= 0.02f) {
                    out[idx] = bgSample
                } else {
                    val fgSample = FrequencySeparationRetouchMath.bilinearSample(fgPixels, width, height, fgX, fgY)
                    if (alpha >= 0.98f) {
                        out[idx] = fgSample
                    } else {
                        val invA = 1f - alpha
                        val r = (((bgSample ushr 16) and 0xFF) * invA + ((fgSample ushr 16) and 0xFF) * alpha).roundToInt().coerceIn(0, 255)
                        val g = (((bgSample ushr 8) and 0xFF) * invA + ((fgSample ushr 8) and 0xFF) * alpha).roundToInt().coerceIn(0, 255)
                        val b = ((bgSample and 0xFF) * invA + (fgSample and 0xFF) * alpha).roundToInt().coerceIn(0, 255)
                        out[idx] = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }
        return out
    }
}

/**
 * Exports a smooth 2.5D Live Parallax `.mp4` camera-drift clip from a portrait render, filling
 * occluded silhouette edges with `lama-dilated` (when installed) or PatchMatch exemplar fill,
 * and encoding via Media3 `Transformer` with automatic `FFmpeg` H.264 fallback.
 */
class ParallaxClipExporter(
    private val context: Context,
    private val localAiImageEngine: LocalAiImageEngine?,
    private val exportDestinationManager: ExportDestinationManager,
    private val editConversionRegistry: UnifiedEditConversionRegistry?
) {
    suspend fun exportParallaxMp4(
        sourceBitmap: Bitmap,
        depthMap: FloatArray,
        subjectMask: FloatArray?,
        originalDisplayName: String,
        config: ParallaxExportConfig,
        onProgress: (Int) -> Unit = {}
    ): Uri = withContext(Dispatchers.IO) {
        val jobId = "parallax_${UUID.randomUUID().toString().take(8)}"
        val cancelled = AtomicBoolean(false)
        val baseTitle = "2.5D Parallax: $originalDisplayName"
        editConversionRegistry?.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.FILE_EDIT_OR_CONVERSION,
                rootLabel = baseTitle,
                state = EditConversionJobState.RUNNING,
                percent = 2
            ),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() { cancelled.set(true) }
                override fun retry() {}
            }
        )

        val workDir = File(context.cacheDir, "parallax_${UUID.randomUUID().toString().take(8)}").apply { mkdirs() }
        try {
            val scale = min(1f, config.maxLongEdgePx.coerceIn(480, 1440).toFloat() / max(sourceBitmap.width, sourceBitmap.height).coerceAtLeast(1))
            val outW = (((sourceBitmap.width * scale).roundToInt() / 2) * 2).coerceAtLeast(64)
            val outH = (((sourceBitmap.height * scale).roundToInt() / 2) * 2).coerceAtLeast(64)

            val scaledBmp = Bitmap.createScaledBitmap(sourceBitmap, outW, outH, true)
            val fgPixels = IntArray(outW * outH)
            try {
                scaledBmp.getPixels(fgPixels, 0, outW, 0, 0, outW, outH)
            } finally {
                if (scaledBmp !== sourceBitmap && !scaledBmp.isRecycled) scaledBmp.recycle()
            }
            val depthResampled = com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
                .resampleMaskBilinear(depthMap, sourceBitmap.width, sourceBitmap.height, outW, outH)
            val maskResampled = subjectMask?.let {
                com.danielsapps.suite1337.core.ai.local.LocalAiMaskingAndDepthRunner
                    .resampleMaskBilinear(it, sourceBitmap.width, sourceBitmap.height, outW, outH)
            }

            onProgress(10)
            val maxShiftPx = (outW * config.amplitudeFraction * 1.2f).roundToInt().coerceIn(4, 24)
            val occlusion = DepthParallaxProjector.computeOcclusionMask(depthResampled, maskResampled, outW, outH, maxShiftPx)
            val bgPlate = buildOccludedEdgeFilledBackground(fgPixels, outW, outH, occlusion)

            val fps = config.fps.coerceIn(24, 30)
            val totalFrames = (config.durationSec.coerceIn(1.5f, 6.0f) * fps).roundToInt().coerceAtLeast(30)
            val framesDir = File(workDir, "frames").apply { mkdirs() }
            val frameFiles = ArrayList<File>(totalFrames)
            val scratchBmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            try {
                for (i in 0 until totalFrames) {
                    currentCoroutineContext().ensureActive()
                    if (cancelled.get()) throw CancellationException("Parallax export cancelled")
                    val (dx, dy, zoom) = DepthParallaxProjector.cameraOffsetForFrame(i, totalFrames, config)
                    val framePx = DepthParallaxProjector.projectParallaxFrame(
                        fgPixels, bgPlate, depthResampled, maskResampled, outW, outH, dx, dy, zoom
                    )
                    scratchBmp.setPixels(framePx, 0, outW, 0, 0, outW, outH)
                    val fFile = File(framesDir, String.format(Locale.US, "frame_%04d.jpg", i))
                    FileOutputStream(fFile).use { out ->
                        scratchBmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    frameFiles += fFile
                    val pct = 15 + ((i + 1) * 60) / totalFrames
                    onProgress(pct)
                    if (i % 6 == 0) {
                        editConversionRegistry?.publish(
                            EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, baseTitle, state = EditConversionJobState.RUNNING, percent = pct)
                        )
                    }
                }
            } finally {
                if (!scratchBmp.isRecycled) scratchBmp.recycle()
            }

            val outMp4 = File(workDir, "parallax.mp4")
            onProgress(78)
            val encodedWithMedia3 = runCatching {
                encodeFramesViaMedia3(frameFiles, outW, outH, fps, outMp4)
            }.isSuccess && outMp4.isFile && outMp4.length() > 0L

            if (!encodedWithMedia3) {
                encodeFramesViaFfmpeg(framesDir, fps, outMp4)
            }

            onProgress(95)
            val baseStem = originalDisplayName.substringBeforeLast('.').ifBlank { "portrait" }
            val exportedUri = exportDestinationManager.exportFile(
                sourceFile = outMp4,
                extension = "mp4",
                mimeType = "video/mp4",
                filenameContext = ExportFilenameContext(originalName = originalDisplayName, tool = "parallax_25d"),
                useDirectDisplayName = "${baseStem}_parallax.mp4"
            )
            onProgress(100)
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, baseTitle, activePath = exportedUri.toString(), state = EditConversionJobState.COMPLETED, percent = 100)
            )
            exportedUri
        } catch (ce: CancellationException) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, baseTitle, state = EditConversionJobState.CANCELLED, percent = 0)
            )
            throw ce
        } catch (t: Throwable) {
            editConversionRegistry?.publish(
                EditConversionJobItem(jobId, EditConversionKind.FILE_EDIT_OR_CONVERSION, baseTitle, state = EditConversionJobState.FAILED, errorDetail = t.message ?: "Export failed")
            )
            throw t
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private suspend fun buildOccludedEdgeFilledBackground(
        fgPixels: IntArray, w: Int, h: Int, occlusion: BooleanArray
    ): IntArray {
        val engine = localAiImageEngine
        if (engine != null) {
            val tmpBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val alphaMask = FloatArray(w * h) { if (occlusion[it]) 1f else 0f }
            try {
                tmpBmp.setPixels(fgPixels, 0, w, 0, 0, w, h)
                val lamaOut = runCatching {
                    engine.eraseMaskedRegion(
                        sourceBitmap = tmpBmp,
                        maskAlpha = alphaMask,
                        maskWidth = w,
                        maskHeight = h,
                        perJobOverrideModelId = "lama-dilated"
                    ).getOrNull()
                }.getOrNull()
                if (lamaOut != null) {
                    val px = IntArray(w * h)
                    lamaOut.outputBitmap.getPixels(px, 0, w, 0, 0, w, h)
                    if (!lamaOut.outputBitmap.isRecycled) lamaOut.outputBitmap.recycle()
                    return px
                }
            } finally {
                if (!tmpBmp.isRecycled) tmpBmp.recycle()
            }
        }
        return PatchMatchAndBlurEngine.inpaintPatchMatch(fgPixels, w, h, occlusion, maxWorkSide = 320)
    }

    @OptIn(UnstableApi::class)
    private suspend fun encodeFramesViaMedia3(
        frames: List<File>, width: Int, height: Int, fps: Int, outMp4: File
    ) {
        val frameDurationMs = (1000L / fps.coerceAtLeast(1)).coerceAtLeast(16L)
        val presentation = Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT)
        val effects = Effects(emptyList(), listOf(presentation))
        val items = frames.map { file ->
            val mediaItem = MediaItem.Builder().setUri(Uri.fromFile(file)).setImageDurationMs(frameDurationMs).build()
            EditedMediaItem.Builder(mediaItem).setFrameRate(fps).setEffects(effects).build()
        }
        val composition = Composition.Builder(EditedMediaItemSequence.withVideoFrom(items)).build()
        val thread = HandlerThread("ParallaxMedia3Encoder").apply { start() }
        val completion = CompletableDeferred<Unit>()
        try {
            val posted = android.os.Handler(thread.looper).post {
                try {
                    val transformer = Transformer.Builder(context)
                        .setLooper(thread.looper)
                        .setUsePlatformDiagnostics(false)
                        .setVideoMimeType(MimeTypes.VIDEO_H264)
                        .setEncoderFactory(DefaultEncoderFactory.Builder(context).setEnableFallback(true).build())
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(c: Composition, r: ExportResult) { completion.complete(Unit) }
                            override fun onError(c: Composition, r: ExportResult, e: ExportException) { completion.completeExceptionally(e) }
                        }).build()
                    transformer.start(composition, outMp4.absolutePath)
                } catch (t: Throwable) {
                    completion.completeExceptionally(t)
                }
            }
            if (!posted) throw IllegalStateException("Media3 encoder looper unavailable")
            completion.await()
        } finally {
            runCatching { thread.quitSafely() }
        }
    }

    private suspend fun encodeFramesViaFfmpeg(framesDir: File, fps: Int, outMp4: File) {
        val args = arrayOf(
            "-y",
            "-framerate", fps.toString(),
            "-i", File(framesDir, "frame_%04d.jpg").absolutePath,
            "-c:v", "libx264",
            "-pix_fmt", "yuv420p",
            "-movflags", "+faststart",
            outMp4.absolutePath
        )
        val session = FfmpegCancelableRunner.executeArguments(args)
        if (!ReturnCode.isSuccess(session.returnCode)) {
            if (ReturnCode.isCancel(session.returnCode)) throw CancellationException("FFmpeg parallax export cancelled")
            throw IllegalStateException("FFmpeg failed to encode 2.5D parallax clip.")
        }
    }
}
