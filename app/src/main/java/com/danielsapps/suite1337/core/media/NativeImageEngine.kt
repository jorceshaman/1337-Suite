package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropMath
import kotlin.math.abs
import com.danielsapps.suite1337.core.media.photo.CollageRenderer
import com.danielsapps.suite1337.core.media.photo.LayerCompositor
import com.danielsapps.suite1337.core.media.photo.PhotoStitchSplitProcessor
import com.danielsapps.suite1337.core.media.photo.SvgAndAnimatedFrameProcessor
import com.danielsapps.suite1337.core.media.photo.WatermarkBorderProcessor
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.studio.color.Lut3dProcessor
import com.danielsapps.suite1337.core.studio.color.LutRepository
import com.danielsapps.suite1337.core.studio.raw.RawDevelopEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full-codec offline photo & canvas engine backed by [ImageFormatTranscoder]
 * (`ImageDecoder` → `ImageToolboxLibs` / Coil 3 → `FFmpegKit` fallback), preserving
 * ICC color profiles and API 34+ Ultra HDR [Bitmap.getGainmap] whenever supported.
 *
 * Handles:
 * - Batch/single format conversion & target-size compression across all 9 [ImageOutputFormat]s
 * - Blurred framing & privacy EXIF stripping
 * - Multi-photo Stitcher & `N×M` Grid Splitter
 * - Batch Watermarking (Text, PNG Logo, EXIF Date/Camera) & Polaroid / Gallery / Color-Matched Borders
 * - SVG/SVGZ high-res Rasterizer & Animated GIF/WebP/APNG/JXL Frame Extractor
 * - Non-destructive Layer Photo Studio full-resolution compositing
 * - Multi-Photo Collage full-resolution rendering
 */
class NativeImageEngine(
    private val context: Context,
    private val inspector: MediaInspector,
    private val storage: ScopedMediaStorage,
    private val transcoder: ImageFormatTranscoder,
    private val stitchSplitProcessor: PhotoStitchSplitProcessor = PhotoStitchSplitProcessor(
        transcoder,
        inspector,
        storage
    ),
    private val watermarkBorderProcessor: WatermarkBorderProcessor = WatermarkBorderProcessor(
        context,
        transcoder,
        inspector,
        storage
    ),
    private val svgAnimatedProcessor: SvgAndAnimatedFrameProcessor = SvgAndAnimatedFrameProcessor(
        transcoder,
        inspector,
        storage
    ),
    private val layerCompositor: LayerCompositor = LayerCompositor(transcoder, inspector, storage),
    private val collageRenderer: CollageRenderer = CollageRenderer(transcoder, storage),
    private val lutRepository: LutRepository? = null,
    private val rawDevelopEngine: RawDevelopEngine? = null
) : MediaEngine {

    override fun execute(job: MediaJob): Flow<MediaProgress> = flow {
        emit(MediaProgress.Queued)
        try {
            when (job) {
                is MediaJob.ConvertImage -> executeConvert(job) { emit(it) }
                is MediaJob.CompressImage -> executeCompress(job) { emit(it) }
                is MediaJob.FrameImage -> executeFrame(job) { emit(it) }
                is MediaJob.StripExif -> executeStripExif(job) { emit(it) }
                is MediaJob.StitchImages -> stitchSplitProcessor.executeStitch(job) { emit(it) }
                is MediaJob.SplitImageGrid -> stitchSplitProcessor.executeSplitGrid(job) { emit(it) }
                is MediaJob.WatermarkBorderImage -> watermarkBorderProcessor.executeWatermarkBorder(job) { emit(it) }
                is MediaJob.RasterizeSvg -> svgAnimatedProcessor.executeRasterizeSvg(job) { emit(it) }
                is MediaJob.ExtractAnimatedFrames -> svgAnimatedProcessor.executeExtractFrames(job) { emit(it) }
                is MediaJob.LayerPhotoComposite -> layerCompositor.executeLayerComposite(job) { emit(it) }
                is MediaJob.CollageExport -> collageRenderer.executeCollageExport(job) { emit(it) }
                is MediaJob.DevelopRaw -> {
                    val engine = rawDevelopEngine
                        ?: throw UnsupportedOperationException("RAW develop engine unavailable.")
                    engine.executeDevelopRaw(job) { emit(it) }
                }
                else -> throw UnsupportedOperationException("Job ${job.summaryTitle} is not an image job.")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            emit(MediaProgress.Error(t, EngineType.NATIVE_IMAGE))
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun executeConvert(
        job: MediaJob.ConvertImage,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 18,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = context.getString(R.string.engine_status_img_decode_full)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: storage.resolveDisplayName(job.inputUri).substringBeforeLast('.')
        var bitmap = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = MAX_SAFE_DIMENSION_PX)
        if (!job.lutFilePath.isNullOrBlank() && job.lutIntensity > 0.005f) {
            val lut = lutRepository?.loadTable(job.lutFilePath)
            if (lut != null) {
                val graded = Lut3dProcessor.applyTiled(
                    source = bitmap,
                    lut = lut,
                    intensity = job.lutIntensity,
                    preserveGainmap = true
                )
                if (graded !== bitmap && !bitmap.isRecycled) bitmap.recycle()
                bitmap = graded
            }
        }
        val scratch = storage.createScratchFile("img_conv", job.outputFormat.extension)
        try {
            emitProgress(
                MediaProgress.Running(
                    percent = 65,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = context.getString(R.string.engine_status_img_encode_fmt, job.outputFormat.label)
                )
            )
            transcoder.encodeBitmapToFile(bitmap, job.outputFormat, job.quality, scratch)
            if (job.stripExif) {
                ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
            }
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_converted",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${bitmap.width}x${bitmap.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "convert"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            scratch.delete()
        }
    }

    private suspend fun executeCompress(
        job: MediaJob.CompressImage,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 15,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = context.getString(R.string.engine_status_img_decode_safe)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: storage.resolveDisplayName(job.inputUri).substringBeforeLast('.')
        val boundPx = (job.maxDimensionPx ?: MAX_SAFE_DIMENSION_PX).coerceIn(128, MAX_SAFE_DIMENSION_PX)
        var workingBitmap = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = boundPx)
        workingBitmap = applyPhotoEdits(
            source = workingBitmap,
            rotationDegrees = job.rotationDegrees,
            flipHorizontal = job.flipHorizontal,
            flipVertical = job.flipVertical,
            dropGainmap = job.dropGainmap,
            crop = job.crop,
            straightenDegrees = job.straightenDegrees,
            brightness = job.brightness,
            contrast = job.contrast,
            saturation = job.saturation,
            warmth = job.warmth
        )
        if (!job.lutFilePath.isNullOrBlank() && job.lutIntensity > 0.005f) {
            val lut = lutRepository?.loadTable(job.lutFilePath)
            if (lut != null) {
                val graded = Lut3dProcessor.applyTiled(
                    source = workingBitmap,
                    lut = lut,
                    intensity = job.lutIntensity,
                    preserveGainmap = !job.dropGainmap
                )
                if (graded !== workingBitmap && !workingBitmap.isRecycled) workingBitmap.recycle()
                workingBitmap = graded
            }
        }
        val scratch = storage.createScratchFile("img_cmp", job.outputFormat.extension)

        try {
            val targetBytes = job.targetSizeBytes?.takeIf { it > 1024L }
            if (targetBytes == null || job.outputFormat.isLossless) {
                emitProgress(
                    MediaProgress.Running(
                        percent = 70,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.engine_status_img_encode_fmt, job.outputFormat.label)
                    )
                )
                transcoder.encodeBitmapToFile(workingBitmap, job.outputFormat, job.quality, scratch)
            } else {
                val plan = TargetSizeCalculator.calculateImagePlan(
                    sourceFileSizeBytes = meta?.fileSizeBytes,
                    sourceWidthPx = workingBitmap.width,
                    sourceHeightPx = workingBitmap.height,
                    targetMaxBytes = targetBytes,
                    outputFormat = job.outputFormat,
                    requestedMaxDimensionPx = job.maxDimensionPx
                )
                var attempts = 0
                while (attempts < 6) {
                    emitProgress(
                        MediaProgress.Running(
                            percent = (30 + attempts * 10).coerceAtMost(88),
                            engine = EngineType.NATIVE_IMAGE,
                            statusMessage = context.getString(
                                R.string.engine_status_img_optimize_size,
                                MediaMetadataInfo.formatBytes(targetBytes)
                            )
                        )
                    )
                    var low = plan.minQualityFloor
                    var high = max(plan.minQualityFloor, job.quality.coerceIn(45, 95))
                    var bestQuality = low
                    var fitFound = false

                    while (low <= high) {
                        val mid = (low + high) / 2
                        transcoder.encodeBitmapToFile(workingBitmap, job.outputFormat, mid, scratch)
                        if (scratch.length() <= targetBytes) {
                            bestQuality = mid
                            fitFound = true
                            low = mid + 3
                        } else {
                            high = mid - 3
                        }
                    }

                    if (fitFound) {
                        transcoder.encodeBitmapToFile(workingBitmap, job.outputFormat, bestQuality, scratch)
                        break
                    }

                    val nextW = (workingBitmap.width * plan.dimensionStepFactor).roundToInt().coerceAtLeast(256)
                    val nextH = (workingBitmap.height * plan.dimensionStepFactor).roundToInt().coerceAtLeast(256)
                    if (nextW == workingBitmap.width && nextH == workingBitmap.height) {
                        transcoder.encodeBitmapToFile(workingBitmap, job.outputFormat, 25, scratch)
                        break
                    }
                    val scaled = ImageFormatTranscoder.scaleBitmapPreservingGainmap(workingBitmap, nextW, nextH)
                    workingBitmap.recycle()
                    workingBitmap = scaled
                    attempts++
                }
            }

            if (job.stripExif) {
                ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
            }

            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_compressed",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${workingBitmap.width}x${workingBitmap.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "compress"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!workingBitmap.isRecycled) workingBitmap.recycle()
            scratch.delete()
        }
    }

    /**
     * Single-pass photo edits (Photo section of the unified Studio form): rotation, flips and optional
     * Ultra HDR gainmap removal, preserving the gainmap through geometry changes when it is kept.
     */
    private fun applyPhotoEdits(
        source: Bitmap,
        rotationDegrees: Int,
        flipHorizontal: Boolean,
        flipVertical: Boolean,
        dropGainmap: Boolean,
        crop: NormalizedCrop? = null,
        straightenDegrees: Float = 0f,
        brightness: Float = 0f,
        contrast: Float = 0f,
        saturation: Float = 0f,
        warmth: Float = 0f
    ): Bitmap {
        var current = source
        val rot = ((rotationDegrees % 360) + 360) % 360
        if (rot != 0) {
            val rotated = ImageFormatTranscoder.rotateBitmapPreservingGainmap(current, rot)
            if (rotated !== current) current.recycle()
            current = rotated
        }
        if (flipHorizontal || flipVertical) {
            val flipped = ImageFormatTranscoder.flipBitmapPreservingGainmap(current, flipHorizontal, flipVertical)
            if (flipped !== current) current.recycle()
            current = flipped
        }
        if (abs(straightenDegrees) >= 0.05f) {
            val scale = QuickPhotoCropMath.straightenSafeScale(
                current.width.toFloat(), current.height.toFloat(), straightenDegrees
            )
            val straightened = Bitmap.createBitmap(current.width, current.height, current.config ?: Bitmap.Config.ARGB_8888)
            val matrix = Matrix().apply {
                postTranslate(-current.width * 0.5f, -current.height * 0.5f)
                postRotate(straightenDegrees)
                postScale(scale, scale)
                postTranslate(straightened.width * 0.5f, straightened.height * 0.5f)
            }
            Canvas(straightened).drawBitmap(current, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            if (!dropGainmap) ImageFormatTranscoder.copyGainmapIfPresent(current, straightened)
            if (current !== source) current.recycle()
            current = straightened
        }
        if (crop != null && !crop.isIdentity) {
            val cropped = ImageFormatTranscoder.cropBitmapPreservingGainmap(current, crop)
            if (cropped !== current) current.recycle()
            current = cropped
        }
        val hasColorAdjust = abs(brightness) >= 0.5f || abs(contrast) >= 0.5f ||
            abs(saturation) >= 0.5f || abs(warmth) >= 0.5f
        if (hasColorAdjust) {
            val cm = ColorMatrix()
            val c = (1f + contrast / 100f).coerceIn(0.1f, 2.5f)
            val bShift = brightness * 2.55f
            val cTranslate = 128f * (1f - c) + bShift
            val w = (warmth / 100f).coerceIn(-1f, 1f)
            val toneMatrix = ColorMatrix(
                floatArrayOf(
                    c * (1f + w * 0.22f), 0f, 0f, 0f, cTranslate,
                    0f, c * (1f + w * 0.04f), 0f, 0f, cTranslate,
                    0f, 0f, c * (1f - w * 0.22f), 0f, cTranslate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val satMatrix = ColorMatrix().apply { setSaturation((1f + saturation / 100f).coerceIn(0f, 2f)) }
            cm.postConcat(toneMatrix)
            cm.postConcat(satMatrix)
            val adjusted = Bitmap.createBitmap(current.width, current.height, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
            Canvas(adjusted).drawBitmap(current, 0f, 0f, paint)
            if (!dropGainmap) ImageFormatTranscoder.copyGainmapIfPresent(current, adjusted)
            if (current !== source) current.recycle()
            current = adjusted
        }
        if (dropGainmap && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && current.hasGainmap()) {
            val plain = current.copy(Bitmap.Config.ARGB_8888, true)
            if (plain != null) {
                plain.gainmap = null
                current.recycle()
                current = plain
            }
        }
        return current
    }

    private suspend fun executeFrame(
        job: MediaJob.FrameImage,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        emitProgress(
            MediaProgress.Running(
                percent = 20,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = context.getString(R.string.engine_status_img_decode_frame)
            )
        )
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: storage.resolveDisplayName(job.inputUri).substringBeforeLast('.')
        var current = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = MAX_SAFE_DIMENSION_PX)
        val scratch = storage.createScratchFile("img_frame", job.outputFormat.extension)

        try {
            job.crop?.takeIf { !it.isIdentity }?.let { crop ->
                emitProgress(
                    MediaProgress.Running(
                        percent = 35,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.engine_status_img_crop)
                    )
                )
                val cropped = ImageFormatTranscoder.cropBitmapPreservingGainmap(current, crop)
                current.recycle()
                current = cropped
            }

            val rot = ((job.rotationDegrees % 360) + 360) % 360
            if (rot != 0) {
                emitProgress(
                    MediaProgress.Running(
                        percent = 50,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.engine_status_img_rotate, rot)
                    )
                )
                val rotated = ImageFormatTranscoder.rotateBitmapPreservingGainmap(current, rot)
                current.recycle()
                current = rotated
            }

            job.aspectRatioPreset.ratioWidthToHeight?.let { targetRatio ->
                emitProgress(
                    MediaProgress.Running(
                        percent = 68,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(
                            R.string.engine_status_img_blur_frame,
                            context.getString(job.aspectRatioPreset.labelRes)
                        )
                    )
                )
                val framed = renderBlurredAspectFrame(current, targetRatio, job.blurBackgroundRadius)
                current.recycle()
                current = framed
            }

            emitProgress(
                MediaProgress.Running(
                    percent = 85,
                    engine = EngineType.NATIVE_IMAGE,
                    statusMessage = context.getString(R.string.engine_status_img_encode_fmt, job.outputFormat.label)
                )
            )
            transcoder.encodeBitmapToFile(current, job.outputFormat, job.quality, scratch)
            if (job.stripExif) {
                ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
            }

            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_framed",
                extension = job.outputFormat.extension,
                mimeType = job.outputFormat.mimeType,
                resolutionLabel = "${current.width}x${current.height}",
                codecLabel = job.outputFormat.extension,
                toolLabel = "frame"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!current.isRecycled) current.recycle()
            scratch.delete()
        }
    }

    private suspend fun executeStripExif(
        job: MediaJob.StripExif,
        emitProgress: suspend (MediaProgress) -> Unit
    ) {
        val meta = runCatching { inspector.inspect(job.inputUri) }.getOrNull()
        val ext = (meta?.containerExtension ?: storage.resolveExtension(job.inputUri, "jpg")).lowercase(Locale.US)
        val baseName = meta?.fileName?.substringBeforeLast('.') ?: storage.resolveDisplayName(job.inputUri).substringBeforeLast('.')

        emitProgress(
            MediaProgress.Running(
                percent = 30,
                engine = EngineType.NATIVE_IMAGE,
                statusMessage = context.getString(R.string.engine_status_img_strip_exif)
            )
        )

        // Lossless in-place EXIF scrub on JPEG/PNG/WebP without re-encoding pixels
        if (ext in setOf("jpg", "jpeg", "png", "webp") && meta?.imageStream?.isAnimated != true) {
            val scratch = storage.copyUriToScratchFile(job.inputUri, "exif_strip", ext)
            try {
                ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
                emitProgress(
                    MediaProgress.Running(
                        percent = 80,
                        engine = EngineType.NATIVE_IMAGE,
                        statusMessage = context.getString(R.string.engine_status_img_save_clean)
                    )
                )
                val mime = when (ext) {
                    "png" -> "image/png"
                    "webp" -> "image/webp"
                    else -> "image/jpeg"
                }
                val saved = storage.commitScratchFile(
                    scratchFile = scratch,
                    explicitTargetUri = job.explicitOutputUri,
                    suggestedBaseName = "${baseName}_clean",
                    extension = ext,
                    mimeType = mime,
                    toolLabel = "strip_exif"
                )
                emitProgress(
                    MediaProgress.Success(
                        outputUri = saved,
                        engineUsed = EngineType.NATIVE_IMAGE,
                        wasRemuxed = true
                    )
                )
                return
            } finally {
                scratch.delete()
            }
        }

        // Full-codec decode + clean JPEG export preserving API 34+ Ultra HDR gainmap
        val bitmap = transcoder.decodeBitmap(job.inputUri, maxDimensionPx = MAX_SAFE_DIMENSION_PX)
        val scratch = storage.createScratchFile("exif_clean", "jpg")
        try {
            transcoder.encodeBitmapToFile(bitmap, ImageOutputFormat.JPEG, 95, scratch)
            ImageFormatTranscoder.scrubSensitiveExifTags(scratch)
            val saved = storage.commitScratchFile(
                scratchFile = scratch,
                explicitTargetUri = job.explicitOutputUri,
                suggestedBaseName = "${baseName}_clean",
                extension = "jpg",
                mimeType = "image/jpeg",
                resolutionLabel = "${bitmap.width}x${bitmap.height}",
                codecLabel = "jpg",
                toolLabel = "strip_exif"
            )
            emitProgress(
                MediaProgress.Success(
                    outputUri = saved,
                    engineUsed = EngineType.NATIVE_IMAGE
                )
            )
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            scratch.delete()
        }
    }

    private fun renderBlurredAspectFrame(
        foreground: Bitmap,
        targetRatio: Float,
        blurRadius: Int
    ): Bitmap {
        val srcW = foreground.width
        val srcH = foreground.height
        val srcRatio = srcW.toFloat() / srcH.toFloat()

        val rawOutW: Int
        val rawOutH: Int
        if (srcRatio > targetRatio) {
            rawOutW = srcW
            rawOutH = (srcW / targetRatio).roundToInt()
        } else {
            rawOutH = srcH
            rawOutW = (srcH * targetRatio).roundToInt()
        }
        val longest = max(rawOutW, rawOutH)
        val capScale = if (longest > MAX_SAFE_DIMENSION_PX) MAX_SAFE_DIMENSION_PX.toFloat() / longest else 1f
        val outW = (rawOutW * capScale).roundToInt().coerceAtLeast(16)
        val outH = (rawOutH * capScale).roundToInt().coerceAtLeast(16)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val smallMax = 160
        val smallScale = min(smallMax.toFloat() / outW, smallMax.toFloat() / outH).coerceAtMost(1f)
        val bgW = (outW * smallScale).roundToInt().coerceAtLeast(16)
        val bgH = (outH * smallScale).roundToInt().coerceAtLeast(16)
        val bgRaw = Bitmap.createBitmap(bgW, bgH, Bitmap.Config.ARGB_8888)
        try {
            val bgCanvas = Canvas(bgRaw)
            val coverScale = max(bgW.toFloat() / srcW, bgH.toFloat() / srcH)
            val drawW = (srcW * coverScale).roundToInt()
            val drawH = (srcH * coverScale).roundToInt()
            val left = (bgW - drawW) / 2
            val top = (bgH - drawH) / 2
            bgCanvas.drawBitmap(foreground, null, Rect(left, top, left + drawW, top + drawH), paint)

            val blurredBg = ImageFormatTranscoder.fastBoxBlur(bgRaw, blurRadius.coerceIn(2, 30))
            try {
                canvas.drawBitmap(blurredBg, null, Rect(0, 0, outW, outH), paint)
            } finally {
                if (blurredBg !== bgRaw) blurredBg.recycle()
            }
        } finally {
            bgRaw.recycle()
        }

        val fitScale = min(outW.toFloat() / srcW, outH.toFloat() / srcH)
        val fgW = (srcW * fitScale).roundToInt()
        val fgH = (srcH * fitScale).roundToInt()
        val fgLeft = (outW - fgW) / 2
        val fgTop = (outH - fgH) / 2
        canvas.drawBitmap(foreground, null, Rect(fgLeft, fgTop, fgLeft + fgW, fgTop + fgH), paint)

        return output
    }

    companion object {
        private const val MAX_SAFE_DIMENSION_PX = ImageFormatTranscoder.MAX_SAFE_DIMENSION_PX

        // Retained for backward compatibility with unit tests & router diagnostics
        val FFMPEG_ONLY_IMAGE_EXTENSIONS = setOf("tif", "tiff", "bmp", "ico", "tga", "psd")
    }
}
