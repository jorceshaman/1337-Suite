package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerOutputFormat
import com.danielsapps.suite1337.core.ai.enhancer.ExtendedExifMetadataCodec
import com.danielsapps.suite1337.core.ai.masking.NormalizedMaskRect
import com.danielsapps.suite1337.core.media.ImageFormatTranscoder
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.local.MediaTagEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

sealed interface CutoutBackdrop {
    data object Transparent : CutoutBackdrop
    data class SolidColor(val argb: Int) : CutoutBackdrop
    data class Gradient(
        val startArgb: Int,
        val endArgb: Int,
        val angleDegrees: Float = 135f
    ) : CutoutBackdrop
    data class BlurredOriginal(val radiusPx: Int = 18) : CutoutBackdrop
    data class GalleryPhoto(val backdropUri: Uri) : CutoutBackdrop
}

enum class LocalAiExportFormat(
    val label: String,
    val extension: String,
    val mimeType: String
) {
    PNG("Transparent PNG", "png", "image/png"),
    WEBP("Lossless/Alpha WebP", "webp", "image/webp"),
    JPEG("JPEG", "jpg", "image/jpeg")
}

data class AutoTagResult(
    val uri: String,
    val modelId: String,
    val modelName: String,
    val tags: List<ScoredTag>,
    val inferenceMs: Long
)

data class CutoutAlphaResult(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val maskWidth: Int,
    val maskHeight: Int,
    val rawAlpha: FloatArray,
    val modelId: String,
    val modelName: String,
    val inferenceMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CutoutAlphaResult) return false
        return sourceWidth == other.sourceWidth &&
            sourceHeight == other.sourceHeight &&
            maskWidth == other.maskWidth &&
            maskHeight == other.maskHeight &&
            rawAlpha.contentEquals(other.rawAlpha) &&
            modelId == other.modelId &&
            modelName == other.modelName &&
            inferenceMs == other.inferenceMs
    }

    override fun hashCode(): Int {
        var result = sourceWidth
        result = 31 * result + sourceHeight
        result = 31 * result + maskWidth
        result = 31 * result + maskHeight
        result = 31 * result + rawAlpha.contentHashCode()
        result = 31 * result + modelId.hashCode()
        result = 31 * result + modelName.hashCode()
        result = 31 * result + inferenceMs.hashCode()
        return result
    }
}

data class TapSelectMaskResult(
    val maskWidth: Int,
    val maskHeight: Int,
    val alphaMask: FloatArray,
    val modelId: String,
    val modelName: String,
    val encoderCached: Boolean,
    val inferenceMs: Long
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TapSelectMaskResult) return false
        return maskWidth == other.maskWidth &&
            maskHeight == other.maskHeight &&
            alphaMask.contentEquals(other.alphaMask) &&
            modelId == other.modelId &&
            modelName == other.modelName &&
            encoderCached == other.encoderCached &&
            inferenceMs == other.inferenceMs
    }

    override fun hashCode(): Int {
        var result = maskWidth
        result = 31 * result + maskHeight
        result = 31 * result + alphaMask.contentHashCode()
        result = 31 * result + modelId.hashCode()
        result = 31 * result + modelName.hashCode()
        result = 31 * result + encoderCached.hashCode()
        result = 31 * result + inferenceMs.hashCode()
        return result
    }
}

data class InpaintResult(
    val outputBitmap: Bitmap,
    val cropRegion: MaskCropRegion,
    val modelId: String,
    val modelName: String,
    val inferenceMs: Long
)

data class UpscaleResult(
    val outputBitmap: Bitmap,
    val tilesProcessed: Int,
    val modelId: String,
    val modelName: String,
    val inferenceMs: Long
)

data class OcrTextRegion(
    val text: String,
    val confidence: Float,
    val leftNorm: Float,
    val topNorm: Float,
    val rightNorm: Float,
    val bottomNorm: Float
)

data class OcrRecognitionResult(
    val regions: List<OcrTextRegion>,
    val fullText: String,
    val modelId: String,
    val modelName: String,
    val inferenceMs: Long
)

/**
 * Memory-safe on-device ONNX Runtime inference engine covering all 7 Local AI capability domains:
 * 1. Offline Photo Auto-Tagger (`MobileCLIP2-S0` & `WD-ViT-Tagger-v3`) -> Room [MediaTagDao]
 * 2. Background Remover & Subject Cutout (`U2NetP`, `RMBG-1.4`, `BiRefNet-Lite`, `MobileSAM`)
 * 3. Smart Tap-Select (`MobileSAM` cached-embedding `<200ms` decoder)
 * 4. Magic Eraser / Object & Watermark Removal (padded `512x512` crop-around-mask `LaMa`/`MI-GAN`)
 * 5. Super-Resolution Upscaler (`2x`/`4x` overlapping `256x256` tiles `SPAN-4x`/`Real-ESRGAN-x4plus`)
 * 6. Face Restoration (overlapping `256x256` tiles `GFPGAN v1.4`)
 * 7. Offline OCR (`PaddleOCR Mobile` det + rec)
 */
class LocalAiImageEngine(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val mediaTagDao: MediaTagDao,
    private val exportDestinationManager: ExportDestinationManager,
    private val imageTranscoder: ImageFormatTranscoder? = null,
    private val mediaClipEmbeddingDao: com.danielsapps.suite1337.data.local.MediaClipEmbeddingDao? = null
) {

    fun createTableStructureOcrEngine(): TableStructureOcrEngine =
        TableStructureOcrEngine(
            modelRepository = modelRepository,
            sessionPool = sessionPool,
            imageEngine = this
        )

    private class CachedSamEmbedding(
        val uriKey: String,
        val modelId: String,
        val geometry: SamLetterboxGeometry,
        val embedding: FloatArray,
        val shape: LongArray
    )

    private val samCacheMutex = Mutex()
    @Volatile
    private var cachedSamEmbedding: CachedSamEmbedding? = null

    init {
        sessionPool.registerEvictionListener {
            clearTransientCaches()
        }
    }

    fun clearTransientCaches() {
        cachedSamEmbedding = null
    }

    // -------------------------------------------------------------------------
    // 1. Offline Photo Auto-Tagger (MobileCLIP2-S0 & WD-ViT-Tagger-v3)
    // -------------------------------------------------------------------------

    suspend fun autoTagPhoto(
        photoUri: Uri,
        perJobOverrideModelId: String? = null,
        persistToRoom: Boolean = true
    ): Result<AutoTagResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                perJobOverrideModelId = perJobOverrideModelId,
                excludedPipelineKinds = setOf(LocalAiPipelineKind.CLIP_TEXT_ENCODER)
            ) ?: throw ModelRequiredException(LocalAiCapability.AUTO_IMAGE_TAGGER)

            val startNs = System.nanoTime()
            val decoded = decodeSubsampledForAutoTagger(
                uri = photoUri,
                targetInputSize = resolved.spec.inputSize.coerceAtLeast(224)
            ) ?: throw IOException("Unable to decode image for auto-tagging.")

            val scoredTags = try {
                when (resolved.spec.pipelineKind) {
                    LocalAiPipelineKind.VIT_MULTILABEL_TAGGER -> {
                        runWdVitTagger(decoded, resolved)
                    }
                    else -> {
                        runMobileClipTagger(decoded, resolved, persistUri = if (persistToRoom) photoUri.toString() else null)
                    }
                }
            } finally {
                decoded.recycle()
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val uriString = photoUri.toString()
            if (persistToRoom) {
                val now = System.currentTimeMillis()
                val entities = scoredTags.map { scored ->
                    MediaTagEntity(
                        uri = uriString,
                        tag = scored.tag,
                        confidence = scored.confidence,
                        source = MediaTagEntity.SOURCE_AI,
                        createdAtMs = now,
                        modelId = resolved.spec.id
                    )
                }
                mediaTagDao.replaceAiTagsForUri(uriString, entities)
            }

            AutoTagResult(
                uri = uriString,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                tags = scoredTags,
                inferenceMs = elapsedMs
            )
        }
    }

    suspend fun computeAndPersistClipVisionEmbedding(photoUri: Uri): Result<FloatArray> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                perJobOverrideModelId = "clip-vit-b32",
                excludedPipelineKinds = setOf(LocalAiPipelineKind.CLIP_TEXT_ENCODER)
            ) ?: throw ModelRequiredException(LocalAiCapability.AUTO_IMAGE_TAGGER)
            val decoded = decodeSubsampledForAutoTagger(photoUri, resolved.spec.inputSize.coerceAtLeast(224))
                ?: throw IOException("Unable to decode image for CLIP embedding.")
            try {
                val embedding = runClipVisionEncoderOnly(decoded, resolved)
                val normalized = ClipSemanticSearchMath.l2Normalize(embedding)
                if (normalized.isNotEmpty()) {
                    mediaClipEmbeddingDao?.upsert(
                        com.danielsapps.suite1337.data.local.MediaClipEmbeddingEntity(
                            uri = photoUri.toString(),
                            modelId = resolved.spec.id,
                            embeddingDim = normalized.size,
                            embeddingFp16 = ClipSemanticSearchMath.encodeFp16(normalized)
                        )
                    )
                }
                normalized
            } finally {
                decoded.recycle()
            }
        }
    }

    private suspend fun runClipVisionEncoderOnly(bitmap: Bitmap, resolved: ResolvedLocalModel): FloatArray {
        val visionFile = resolved.fileForRole(LocalAiArtifact.ROLE_VISION_ENCODER, LocalAiArtifact.ROLE_PRIMARY)
            ?: resolved.primaryFile
        return sessionPool.withSession(visionFile) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session, resolved.spec.inputTensorHint)
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "embedding")
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val (sizeH, sizeW, isNhwc) = resolveImageInputLayout(inputInfo?.shape, resolved.spec.inputSize)
            val resized = Bitmap.createScaledBitmap(bitmap, sizeW, sizeH, true)
            try {
                val floatData = bitmapToNormalizedFloats(
                    bitmap = resized,
                    isNhwc = isNhwc,
                    bgrOrder = false,
                    mean = CLIP_MEAN,
                    std = CLIP_STD
                )
                val shape = if (isNhwc) longArrayOf(1, sizeH.toLong(), sizeW.toLong(), 3)
                else longArrayOf(1, 3, sizeH.toLong(), sizeW.toLong())
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatData), shape).use { inputTensor ->
                    session.run(mapOf(inputName to inputTensor)).use { result ->
                        flattenTensorFloats(OnnxTensorNameResolver.extractOutputTensor(result, outputName))
                    }
                }
            } finally {
                if (resized !== bitmap) resized.recycle()
            }
        }
    }

    private suspend fun runMobileClipTagger(
        bitmap: Bitmap,
        resolved: ResolvedLocalModel,
        persistUri: String? = null
    ): List<ScoredTag> {
        val labelsFile = resolved.fileForRole(LocalAiArtifact.ROLE_TAG_LABELS, LocalAiArtifact.ROLE_LABELS)
        val embeddingsFile = resolved.fileForRole(LocalAiArtifact.ROLE_TAG_EMBEDDINGS, LocalAiArtifact.ROLE_EMBEDDINGS)
        val imageEmbedding = runClipVisionEncoderOnly(bitmap, resolved)
        val clipDao = mediaClipEmbeddingDao
        if (persistUri != null && clipDao != null && imageEmbedding.isNotEmpty() &&
            resolved.spec.id.contains("clip", ignoreCase = true)
        ) {
            val normalized = ClipSemanticSearchMath.l2Normalize(imageEmbedding)
            runCatching {
                clipDao.upsert(
                    com.danielsapps.suite1337.data.local.MediaClipEmbeddingEntity(
                        uri = persistUri,
                        modelId = resolved.spec.id,
                        embeddingDim = normalized.size,
                        embeddingFp16 = ClipSemanticSearchMath.encodeFp16(normalized)
                    )
                )
            }
        }

        val vocab = sessionPool.leaseManager.getOrLoadMobileClipVocabulary(
            modelKey = resolved.spec.id,
            labelsFile = labelsFile,
            embeddingsFile = embeddingsFile,
            embeddingDim = imageEmbedding.size
        )

        if (vocab.embeddingTable.size >= imageEmbedding.size && vocab.labels.isNotEmpty() && imageEmbedding.isNotEmpty()) {
            return LocalAiMathAndTiling.scoreClipEmbeddings(
                imageEmbedding = imageEmbedding,
                tagEmbeddings = vocab.embeddingTable,
                tagLabels = vocab.labels,
                embeddingDim = imageEmbedding.size,
                topK = resolved.spec.maxTagsPerImage.coerceAtLeast(1),
                minCosineSimilarity = resolved.spec.confidenceThreshold.coerceIn(0.05f, 0.95f)
            )
        }

        // Fallback for custom single-file classification ONNX models that emit direct logits
        if (vocab.labels.isNotEmpty()) {
            return LocalAiMathAndTiling.decodeWdVitLogits(
                outputs = imageEmbedding,
                tagLabels = vocab.labels,
                threshold = 0.25f,
                topK = 12
            )
        }
        return emptyList()
    }

    private suspend fun runWdVitTagger(
        bitmap: Bitmap,
        resolved: ResolvedLocalModel
    ): List<ScoredTag> {
        val labelsFile = resolved.fileForRole(LocalAiArtifact.ROLE_TAG_LABELS, LocalAiArtifact.ROLE_LABELS)
        val labels = sessionPool.leaseManager.getOrLoadWdVitLabels(resolved.spec.id, labelsFile)
        val rawOutputs = sessionPool.withSession(resolved.primaryFile) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session, resolved.spec.inputTensorHint)
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "embedding")
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val (sizeH, sizeW, isNhwc) = resolveImageInputLayout(inputInfo?.shape, resolved.spec.inputSize)
            val square = letterboxOnWhite(bitmap, sizeW, sizeH)
            try {
                // WD-ViT-Tagger-v3 expects [0..255] BGR float values
                val floatData = bitmapToRawRangeFloats(square, isNhwc = isNhwc, bgrOrder = true)
                val shape = if (isNhwc) longArrayOf(1, sizeH.toLong(), sizeW.toLong(), 3)
                else longArrayOf(1, 3, sizeH.toLong(), sizeW.toLong())

                OnnxTensor.createTensor(env, FloatBuffer.wrap(floatData), shape).use { inputTensor ->
                    session.run(mapOf(inputName to inputTensor)).use { result ->
                        flattenTensorFloats(OnnxTensorNameResolver.extractOutputTensor(result, outputName))
                    }
                }
            } finally {
                square.recycle()
            }
        }
        val alreadyProbs = rawOutputs.isNotEmpty() && rawOutputs.all { it in 0f..1f }
        return LocalAiMathAndTiling.decodeWdVitLogits(
            outputs = rawOutputs,
            tagLabels = labels,
            threshold = resolved.spec.confidenceThreshold.coerceIn(0.05f, 0.95f),
            topK = resolved.spec.maxTagsPerImage.coerceAtLeast(1),
            outputsAreProbabilities = alreadyProbs
        )
    }

    // -------------------------------------------------------------------------
    // 2. Background Remover & Subject Cutout
    // -------------------------------------------------------------------------

    suspend fun generateSubjectAlphaMask(
        photoUri: Uri,
        perJobOverrideModelId: String? = null,
        tapPointNormalized: Pair<Float, Float>? = null
    ): Result<CutoutAlphaResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                perJobOverrideModelId = perJobOverrideModelId
            ) ?: throw ModelRequiredException(LocalAiCapability.BACKGROUND_REMOVAL)

            val startNs = System.nanoTime()

            // If MobileSAM is selected for Background Removal, use tap-point (or center) SAM mask
            if (resolved.spec.pipelineKind == LocalAiPipelineKind.SAM_MASK_ENCODER_DECODER) {
                val pt = tapPointNormalized ?: (0.5f to 0.5f)
                val sam = tapSelectMask(
                    photoUri = photoUri,
                    positivePoints = listOf(pt),
                    perJobOverrideModelId = resolved.spec.id
                ).getOrThrow()
                val bounds = readImageBounds(photoUri)
                return@runCatching CutoutAlphaResult(
                    sourceWidth = bounds.first,
                    sourceHeight = bounds.second,
                    maskWidth = sam.maskWidth,
                    maskHeight = sam.maskHeight,
                    rawAlpha = sam.alphaMask,
                    modelId = sam.modelId,
                    modelName = sam.modelName,
                    inferenceMs = sam.inferenceMs
                )
            }

            val sourceBounds = readImageBounds(photoUri)
            val decoded = loadBitmapFromUri(photoUri, maxEdgePx = max(resolved.spec.inputSize, 1024))
                ?: throw IOException("Unable to decode photo for background removal.")

            val (maskW, maskH, alpha) = try {
                sessionPool.withSession(resolved.primaryFile) { env, session ->
                    val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(
                        session = session,
                        preferredHint = resolved.spec.inputTensorHint
                    )
                    val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(
                        session = session,
                        roleHint = "spatial"
                    )
                    val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
                    val (inH, inW, isNhwc) = resolveImageInputLayout(inputInfo?.shape, resolved.spec.inputSize)
                    val resized = Bitmap.createScaledBitmap(decoded, inW, inH, true)
                    try {
                        val (mean, std) = when (resolved.spec.normalization) {
                            LocalAiNormalization.ZERO_CENTERED_HALF -> ZERO_CENTERED_HALF_MEAN to ZERO_CENTERED_HALF_STD
                            LocalAiNormalization.SIGNED_NEG_ONE_TO_ONE -> HALF_MEAN to HALF_STD
                            LocalAiNormalization.ZERO_TO_ONE -> ZERO_MEAN to ONE_STD
                            else -> IMAGENET_MEAN to IMAGENET_STD
                        }
                        val inputData = bitmapToNormalizedFloats(
                            bitmap = resized,
                            isNhwc = isNhwc,
                            bgrOrder = false,
                            mean = mean,
                            std = std
                        )
                        val shape = if (isNhwc) longArrayOf(1, inH.toLong(), inW.toLong(), 3)
                        else longArrayOf(1, 3, inH.toLong(), inW.toLong())

                        OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
                            session.run(mapOf(inputName to tensor)).use { result ->
                                val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                                val outShape = outTensor.info.shape
                                val outFloats = flattenTensorFloats(outTensor)
                                val (oh, ow) = extractSpatialDims(outShape, inH, inW)
                                val normalized = normalizeMaskValues(outFloats, oh * ow)
                                Triple(ow, oh, normalized)
                            }
                        }
                    } finally {
                        if (resized !== decoded) resized.recycle()
                    }
                }
            } finally {
                decoded.recycle()
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            CutoutAlphaResult(
                sourceWidth = sourceBounds.first,
                sourceHeight = sourceBounds.second,
                maskWidth = maskW,
                maskHeight = maskH,
                rawAlpha = alpha,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                inferenceMs = elapsedMs
            )
        }
    }

    /**
     * Real-time cutout compositor applying Feather + Mask Expand/Shrink and optional backdrops
     * (Transparent, Solid Color, Gradient, Blurred Original, or Gallery Photo).
     */
    fun renderCutoutComposite(
        sourceBitmap: Bitmap,
        rawAlpha: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        expandShrinkPx: Int,
        featherPx: Int,
        backdrop: CutoutBackdrop,
        galleryBackdropBitmap: Bitmap? = null
    ): Bitmap {
        val outW = sourceBitmap.width
        val outH = sourceBitmap.height

        // Refine alpha at mask resolution first (fast real-time slider interaction)
        val refinedMask = LocalAiMathAndTiling.refineAlphaMask(
            alpha = rawAlpha,
            width = maskWidth,
            height = maskHeight,
            expandShrinkPx = expandShrinkPx,
            featherPx = featherPx
        )

        val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(outBitmap)

        // 1. Paint backdrop
        when (backdrop) {
            CutoutBackdrop.Transparent -> {
                outBitmap.eraseColor(Color.TRANSPARENT)
            }
            is CutoutBackdrop.SolidColor -> {
                outBitmap.eraseColor(backdrop.argb)
            }
            is CutoutBackdrop.Gradient -> {
                val rad = Math.toRadians(backdrop.angleDegrees.toDouble())
                val cx = outW * 0.5f
                val cy = outH * 0.5f
                val halfDiag = hypot(outW.toDouble(), outH.toDouble()).toFloat() * 0.5f
                val dx = (cos(rad) * halfDiag).toFloat()
                val dy = (sin(rad) * halfDiag).toFloat()
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(
                        cx - dx, cy - dy, cx + dx, cy + dy,
                        backdrop.startArgb, backdrop.endArgb,
                        Shader.TileMode.CLAMP
                    )
                }
                canvas.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), paint)
            }
            is CutoutBackdrop.BlurredOriginal -> {
                val blurred = createFastBlurredBitmap(sourceBitmap, backdrop.radiusPx)
                try {
                    canvas.drawBitmap(blurred, null, Rect(0, 0, outW, outH), Paint(Paint.FILTER_BITMAP_FLAG))
                } finally {
                    blurred.recycle()
                }
            }
            is CutoutBackdrop.GalleryPhoto -> {
                if (galleryBackdropBitmap != null && !galleryBackdropBitmap.isRecycled) {
                    val srcRect = centerCropRect(
                        srcW = galleryBackdropBitmap.width,
                        srcH = galleryBackdropBitmap.height,
                        dstW = outW,
                        dstH = outH
                    )
                    canvas.drawBitmap(
                        galleryBackdropBitmap,
                        srcRect,
                        Rect(0, 0, outW, outH),
                        Paint(Paint.FILTER_BITMAP_FLAG)
                    )
                } else {
                    outBitmap.eraseColor(Color.TRANSPARENT)
                }
            }
        }

        // 2. Alpha-composite foreground cutout over backdrop
        val fgPixels = IntArray(outW * outH)
        sourceBitmap.getPixels(fgPixels, 0, outW, 0, 0, outW, outH)
        val bgPixels = IntArray(outW * outH)
        outBitmap.getPixels(bgPixels, 0, outW, 0, 0, outW, outH)

        val scaleX = maskWidth.toFloat() / outW.toFloat()
        val scaleY = maskHeight.toFloat() / outH.toFloat()
        val isTransparentBg = backdrop is CutoutBackdrop.Transparent

        for (y in 0 until outH) {
            val my = (y * scaleY).coerceIn(0f, (maskHeight - 1).toFloat())
            val y0 = my.toInt()
            val y1 = min(maskHeight - 1, y0 + 1)
            val fy = my - y0
            val rowOff = y * outW

            for (x in 0 until outW) {
                val mx = (x * scaleX).coerceIn(0f, (maskWidth - 1).toFloat())
                val x0 = mx.toInt()
                val x1 = min(maskWidth - 1, x0 + 1)
                val fx = mx - x0

                val a00 = refinedMask[y0 * maskWidth + x0]
                val a10 = refinedMask[y0 * maskWidth + x1]
                val a01 = refinedMask[y1 * maskWidth + x0]
                val a11 = refinedMask[y1 * maskWidth + x1]
                val top = a00 + (a10 - a00) * fx
                val bot = a01 + (a11 - a01) * fx
                val a = (top + (bot - top) * fy).coerceIn(0f, 1f)

                val fg = fgPixels[rowOff + x]
                val fgR = Color.red(fg)
                val fgG = Color.green(fg)
                val fgB = Color.blue(fg)

                if (isTransparentBg) {
                    val outA = (a * 255f).roundToInt().coerceIn(0, 255)
                    bgPixels[rowOff + x] = Color.argb(outA, fgR, fgG, fgB)
                } else {
                    val bg = bgPixels[rowOff + x]
                    val invA = 1f - a
                    val r = (fgR * a + Color.red(bg) * invA).roundToInt().coerceIn(0, 255)
                    val g = (fgG * a + Color.green(bg) * invA).roundToInt().coerceIn(0, 255)
                    val b = (fgB * a + Color.blue(bg) * invA).roundToInt().coerceIn(0, 255)
                    bgPixels[rowOff + x] = Color.argb(255, r, g, b)
                }
            }
        }

        outBitmap.setPixels(bgPixels, 0, outW, 0, 0, outW, outH)
        return outBitmap
    }

    // -------------------------------------------------------------------------
    // 3. Smart Tap-Select (MobileSAM <200ms with cached image embedding)
    // -------------------------------------------------------------------------

    suspend fun tapSelectMask(
        photoUri: Uri,
        positivePoints: List<Pair<Float, Float>>,
        negativePoints: List<Pair<Float, Float>> = emptyList(),
        boxPromptNormalized: NormalizedMaskRect? = null,
        perJobOverrideModelId: String? = null
    ): Result<TapSelectMaskResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.SMART_TAP_SELECT,
                perJobOverrideModelId = perJobOverrideModelId
            ) ?: throw ModelRequiredException(LocalAiCapability.SMART_TAP_SELECT)

            val encoderFile = resolved.fileForRole(LocalAiArtifact.ROLE_ENCODER, LocalAiArtifact.ROLE_PRIMARY)
                ?: resolved.primaryFile
            val decoderFile = resolved.fileForRole(LocalAiArtifact.ROLE_DECODER, LocalAiArtifact.ROLE_SECONDARY)
                ?: throw IOException("MobileSAM decoder file is missing. Re-download MobileSAM in Model Manager.")

            val startNs = System.nanoTime()
            val uriKey = photoUri.toString()

            var wasCached = false
            val embeddingEntry = samCacheMutex.withLock {
                val current = cachedSamEmbedding
                if (current != null && current.uriKey == uriKey && current.modelId == resolved.spec.id) {
                    wasCached = true
                    current
                } else {
                    val decoded = loadBitmapFromUri(photoUri, maxEdgePx = 1024)
                        ?: throw IOException("Unable to decode image for MobileSAM encoder.")
                    try {
                        val (geometry, embData, embShape) = runSamEncoder(
                            bitmap = decoded,
                            encoderFile = encoderFile,
                            inputSize = resolved.spec.inputSize
                        )
                        val created = CachedSamEmbedding(
                            uriKey = uriKey,
                            modelId = resolved.spec.id,
                            geometry = geometry,
                            embedding = embData,
                            shape = embShape
                        )
                        cachedSamEmbedding = created
                        created
                    } finally {
                        decoded.recycle()
                    }
                }
            }

            val (maskW, maskH, alpha) = runSamDecoder(
                decoderFile = decoderFile,
                embedding = embeddingEntry,
                positivePoints = positivePoints,
                negativePoints = negativePoints,
                boxPromptNormalized = boxPromptNormalized
            )

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            TapSelectMaskResult(
                maskWidth = maskW,
                maskHeight = maskH,
                alphaMask = alpha,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                encoderCached = wasCached,
                inferenceMs = elapsedMs
            )
        }
    }

    private suspend fun runSamEncoder(
        bitmap: Bitmap,
        encoderFile: File,
        inputSize: Int
    ): Triple<SamLetterboxGeometry, FloatArray, LongArray> {
        return sessionPool.withSession(encoderFile, slot = OnnxSessionPool.SLOT_PRIMARY) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session, "image")
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "embedding")
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val (inH, inW, isNhwc) = resolveImageInputLayout(inputInfo?.shape, inputSize)
            val targetSide = max(inW, inH)
            val geometry = LocalAiMathAndTiling.computeSamLetterbox(
                originalWidth = bitmap.width,
                originalHeight = bitmap.height,
                targetSize = targetSide
            )
            // ResizeLongestSide + right/bottom zero-padding AFTER normalization so padded entries stay 0f.
            val scaled = Bitmap.createScaledBitmap(bitmap, geometry.resizedWidth, geometry.resizedHeight, true)
            try {
                val validW = min(scaled.width, inW)
                val validH = min(scaled.height, inH)
                val validPixels = IntArray(validW * validH)
                scaled.getPixels(validPixels, 0, validW, 0, 0, validW, validH)
                val inputData = LocalAiMathAndTiling.normalizeLetterboxRgbPixels(
                    pixels = validPixels,
                    validW = validW,
                    validH = validH,
                    targetW = inW,
                    targetH = inH,
                    isNhwc = isNhwc,
                    bgrOrder = false,
                    mean = SAM_MEAN,
                    std = SAM_STD
                )
                val shape = if (isNhwc) longArrayOf(1, inH.toLong(), inW.toLong(), 3)
                else longArrayOf(1, 3, inH.toLong(), inW.toLong())

                OnnxTensor.createTensor(env, FloatBuffer.wrap(inputData), shape).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { result ->
                        val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                        Triple(geometry, flattenTensorFloats(outTensor), outTensor.info.shape)
                    }
                }
            } finally {
                if (scaled !== bitmap) scaled.recycle()
            }
        }
    }

    private suspend fun runSamDecoder(
        decoderFile: File,
        embedding: CachedSamEmbedding,
        positivePoints: List<Pair<Float, Float>>,
        negativePoints: List<Pair<Float, Float>>,
        boxPromptNormalized: NormalizedMaskRect? = null
    ): Triple<Int, Int, FloatArray> {
        return sessionPool.withSession(decoderFile, slot = OnnxSessionPool.SLOT_SECONDARY) { env, session ->
            val geometry = embedding.geometry
            val box = boxPromptNormalized?.normalized()
            val boxPts = if (box != null) 2 else 0
            val padPts = if (box == null) 1 else 0
            val totalPts = positivePoints.size + negativePoints.size + boxPts + padPts
            val coords = FloatArray(totalPts * 2)
            val labels = FloatArray(totalPts)
            var idx = 0
            positivePoints.forEach { (nx, ny) ->
                val (px, py) = geometry.mapNormalizedPoint(nx, ny)
                coords[idx * 2] = px
                coords[idx * 2 + 1] = py
                labels[idx] = 1f
                idx++
            }
            negativePoints.forEach { (nx, ny) ->
                val (px, py) = geometry.mapNormalizedPoint(nx, ny)
                coords[idx * 2] = px
                coords[idx * 2 + 1] = py
                labels[idx] = 0f
                idx++
            }
            if (box != null) {
                val (lx, ty) = geometry.mapNormalizedPoint(box.left, box.top)
                val (rx, by) = geometry.mapNormalizedPoint(box.right, box.bottom)
                coords[idx * 2] = lx
                coords[idx * 2 + 1] = ty
                labels[idx] = 2f
                idx++
                coords[idx * 2] = rx
                coords[idx * 2 + 1] = by
                labels[idx] = 3f
                idx++
            } else {
                // Required SAM padding point with label -1 when no box prompt is provided
                coords[idx * 2] = 0f
                coords[idx * 2 + 1] = 0f
                labels[idx] = -1f
            }

            val tensorsToClose = mutableListOf<OnnxTensor>()
            try {
                val feeds = LinkedHashMap<String, OnnxTensor>()
                for (name in session.inputNames) {
                    val lower = name.lowercase()
                    val tensor = when {
                        lower.contains("embed") -> {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(embedding.embedding), embedding.shape)
                        }
                        lower.contains("point_coords") || lower.contains("coord") -> {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(coords), longArrayOf(1, totalPts.toLong(), 2))
                        }
                        lower.contains("point_labels") || lower.contains("label") -> {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(labels), longArrayOf(1, totalPts.toLong()))
                        }
                        lower.contains("mask_input") -> {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(FloatArray(256 * 256)), longArrayOf(1, 1, 256, 256))
                        }
                        lower.contains("has_mask") -> {
                            OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(0f)), longArrayOf(1))
                        }
                        lower.contains("orig_im_size") || lower.contains("im_size") -> {
                            OnnxTensor.createTensor(
                                env,
                                FloatBuffer.wrap(
                                    floatArrayOf(
                                        geometry.originalHeight.toFloat(),
                                        geometry.originalWidth.toFloat()
                                    )
                                ),
                                longArrayOf(2)
                            )
                        }
                        else -> continue
                    }
                    tensorsToClose += tensor
                    feeds[name] = tensor
                }

                session.run(feeds).use { result ->
                    val maskTensor = (0 until result.size())
                        .mapNotNull { result[it] as? OnnxTensor }
                        .maxByOrNull { it.info.shape.fold(1L) { acc, d -> acc * d.coerceAtLeast(1L) } }
                        ?: (result[0] as OnnxTensor)

                    val outShape = maskTensor.info.shape
                    val raw = flattenTensorFloats(maskTensor)
                    val (oh, ow) = extractSpatialDims(outShape, 256, 256)
                    val spatialCount = oh * ow
                    val maskSlice = if (raw.size >= spatialCount) raw.copyOf(spatialCount) else raw
                    val probs = FloatArray(spatialCount) { i ->
                        val v = maskSlice.getOrElse(i) { -10f }
                        LocalAiMathAndTiling.sigmoid(v)
                    }
                    geometry.cropValidMask(ow, oh, probs)
                }
            } finally {
                tensorsToClose.forEach { runCatching { it.close() } }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Magic Eraser / Object & Watermark Removal (Padded 512x512 Crop Inpaint)
    // -------------------------------------------------------------------------

    suspend fun eraseMaskedRegion(
        sourceBitmap: Bitmap,
        maskAlpha: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        perJobOverrideModelId: String? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): Result<InpaintResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.OBJECT_ERASE_INPAINT,
                perJobOverrideModelId = perJobOverrideModelId
            ) ?: throw ModelRequiredException(LocalAiCapability.OBJECT_ERASE_INPAINT)

            val startNs = System.nanoTime()
            onProgress(10, "Computing padded 512×512 mask crop…")

            // Locate mask bounds in mask space, then map to full-resolution source space
            var minX = maskWidth
            var minY = maskHeight
            var maxX = -1
            var maxY = -1
            for (y in 0 until maskHeight) {
                val off = y * maskWidth
                for (x in 0 until maskWidth) {
                    if (maskAlpha[off + x] > 0.15f) {
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                }
            }
            require(maxX >= minX && maxY >= minY) {
                "Paint or tap an object to erase before running Magic Eraser."
            }

            val sx = sourceBitmap.width.toFloat() / maskWidth.toFloat()
            val sy = sourceBitmap.height.toFloat() / maskHeight.toFloat()
            val cropRegion = LocalAiMathAndTiling.computePaddedMaskCrop(
                imageWidth = sourceBitmap.width,
                imageHeight = sourceBitmap.height,
                maskLeft = (minX * sx).toInt(),
                maskTop = (minY * sy).toInt(),
                maskRight = ((maxX + 1) * sx).roundToInt(),
                maskBottom = ((maxY + 1) * sy).roundToInt(),
                minCropSize = resolved.spec.inputSize.coerceAtLeast(512)
            )

            val modelSide = resolved.spec.inputSize.coerceIn(256, 512)
            val cropBitmap = Bitmap.createBitmap(
                sourceBitmap,
                cropRegion.left,
                cropRegion.top,
                cropRegion.width,
                cropRegion.height
            )
            val modelBitmap = Bitmap.createScaledBitmap(cropBitmap, modelSide, modelSide, true)
            val modelMask = FloatArray(modelSide * modelSide)
            // Resample user mask into crop's modelSide x modelSide grid
            for (my in 0 until modelSide) {
                val srcY = cropRegion.top + (my.toFloat() / modelSide) * cropRegion.height
                val origMaskY = (srcY / sy).toInt().coerceIn(0, maskHeight - 1)
                for (mx in 0 until modelSide) {
                    val srcX = cropRegion.left + (mx.toFloat() / modelSide) * cropRegion.width
                    val origMaskX = (srcX / sx).toInt().coerceIn(0, maskWidth - 1)
                    modelMask[my * modelSide + mx] = if (maskAlpha[origMaskY * maskWidth + origMaskX] > 0.15f) 1f else 0f
                }
            }

            onProgress(35, "Running ${resolved.spec.name} on 512×512 crop…")
            val inpaintedModelBitmap = try {
                runInpaintSession(modelBitmap, modelMask, modelSide, resolved)
            } finally {
                if (modelBitmap !== cropBitmap) modelBitmap.recycle()
                cropBitmap.recycle()
            }

            onProgress(80, "Feather-blending into full-resolution photo…")
            val scaledInpaint = Bitmap.createScaledBitmap(
                inpaintedModelBitmap,
                cropRegion.width,
                cropRegion.height,
                true
            )
            if (scaledInpaint !== inpaintedModelBitmap) inpaintedModelBitmap.recycle()

            val finalBitmap = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
            try {
                // Dilate + feather mask inside crop space for invisible seams
                val cropMask = FloatArray(cropRegion.width * cropRegion.height)
                for (cy in 0 until cropRegion.height) {
                    val origMaskY = ((cropRegion.top + cy) / sy).toInt().coerceIn(0, maskHeight - 1)
                    for (cx in 0 until cropRegion.width) {
                        val origMaskX = ((cropRegion.left + cx) / sx).toInt().coerceIn(0, maskWidth - 1)
                        cropMask[cy * cropRegion.width + cx] = maskAlpha[origMaskY * maskWidth + origMaskX]
                    }
                }
                val softMask = LocalAiMathAndTiling.refineAlphaMask(
                    alpha = cropMask,
                    width = cropRegion.width,
                    height = cropRegion.height,
                    expandShrinkPx = 4,
                    featherPx = cropRegion.featherPx.coerceAtMost(14)
                )

                val patchPixels = IntArray(cropRegion.width * cropRegion.height)
                scaledInpaint.getPixels(patchPixels, 0, cropRegion.width, 0, 0, cropRegion.width, cropRegion.height)
                val dstPixels = IntArray(cropRegion.width * cropRegion.height)
                finalBitmap.getPixels(
                    dstPixels,
                    0,
                    cropRegion.width,
                    cropRegion.left,
                    cropRegion.top,
                    cropRegion.width,
                    cropRegion.height
                )

                for (cy in 0 until cropRegion.height) {
                    val rowOff = cy * cropRegion.width
                    for (cx in 0 until cropRegion.width) {
                        val alpha = LocalAiMathAndTiling.computeCropFeatherAlpha(
                            localX = cx,
                            localY = cy,
                            cropWidth = cropRegion.width,
                            cropHeight = cropRegion.height,
                            featherPx = cropRegion.featherPx,
                            maskAlpha = softMask[rowOff + cx]
                        )
                        if (alpha > 0.001f) {
                            val p = patchPixels[rowOff + cx]
                            val d = dstPixels[rowOff + cx]
                            val inv = 1f - alpha
                            val r = (Color.red(p) * alpha + Color.red(d) * inv).roundToInt().coerceIn(0, 255)
                            val g = (Color.green(p) * alpha + Color.green(d) * inv).roundToInt().coerceIn(0, 255)
                            val b = (Color.blue(p) * alpha + Color.blue(d) * inv).roundToInt().coerceIn(0, 255)
                            dstPixels[rowOff + cx] = Color.argb(255, r, g, b)
                        }
                    }
                }

                finalBitmap.setPixels(
                    dstPixels,
                    0,
                    cropRegion.width,
                    cropRegion.left,
                    cropRegion.top,
                    cropRegion.width,
                    cropRegion.height
                )
            } finally {
                scaledInpaint.recycle()
            }

            onProgress(100, "Erase complete")
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            InpaintResult(
                outputBitmap = finalBitmap,
                cropRegion = cropRegion,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                inferenceMs = elapsedMs
            )
        }
    }

    private suspend fun runInpaintSession(
        cropBitmap: Bitmap,
        binaryMask: FloatArray,
        side: Int,
        resolved: ResolvedLocalModel
    ): Bitmap {
        return sessionPool.withSession(resolved.primaryFile) { env, session ->
            val tensorsToClose = mutableListOf<OnnxTensor>()
            try {
                val feeds = LinkedHashMap<String, OnnxTensor>()
                val (imageInputName, maskInputName) = OnnxTensorNameResolver.resolveInpaintInputNames(session)
                val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "spatial")

                val imgInfo = session.inputInfo[imageInputName]?.info as? TensorInfo
                val isUint8Image = imgInfo?.type == OnnxJavaType.UINT8

                val imageTensor = if (isUint8Image) {
                    val bytes = bitmapToUint8Chw(cropBitmap)
                    OnnxTensor.createTensor(
                        env,
                        ByteBuffer.wrap(bytes),
                        longArrayOf(1, 3, side.toLong(), side.toLong()),
                        OnnxJavaType.UINT8
                    )
                } else {
                    val floats = bitmapToNormalizedFloats(
                        bitmap = cropBitmap,
                        isNhwc = false,
                        bgrOrder = false,
                        mean = ZERO_MEAN,
                        std = ONE_STD
                    )
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), longArrayOf(1, 3, side.toLong(), side.toLong()))
                }
                tensorsToClose += imageTensor
                feeds[imageInputName] = imageTensor

                if (maskInputName != null) {
                    val maskInfo = session.inputInfo[maskInputName]?.info as? TensorInfo
                    val isUint8Mask = maskInfo?.type == OnnxJavaType.UINT8
                    // MI-GAN pipeline v2 expects uint8 mask where 255 = known, 0 = hole; LaMa expects float 1 = hole
                    val invertForMigan = isUint8Mask && (
                        resolved.spec.invertUint8InpaintMask ||
                            resolved.spec.id == "migan" ||
                            resolved.spec.id == "mi_gan"
                        )
                    val maskTensor = if (isUint8Mask) {
                        val bytes = ByteArray(side * side) { i ->
                            val isHole = binaryMask[i] > 0.5f
                            val v = if (invertForMigan) (if (isHole) 0 else 255) else (if (isHole) 255 else 0)
                            v.toByte()
                        }
                        OnnxTensor.createTensor(
                            env,
                            ByteBuffer.wrap(bytes),
                            longArrayOf(1, 1, side.toLong(), side.toLong()),
                            OnnxJavaType.UINT8
                        )
                    } else {
                        OnnxTensor.createTensor(
                            env,
                            FloatBuffer.wrap(binaryMask),
                            longArrayOf(1, 1, side.toLong(), side.toLong())
                        )
                    }
                    tensorsToClose += maskTensor
                    feeds[maskInputName] = maskTensor
                }

                session.run(feeds).use { result ->
                    val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                    tensorToBitmap(outTensor, fallbackW = side, fallbackH = side)
                }
            } finally {
                tensorsToClose.forEach { runCatching { it.close() } }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 5. Super-Resolution Upscaler (2x/4x) & Face Restoration (Overlapping 256x256 Tiles)
    // -------------------------------------------------------------------------

    suspend fun upscaleImageTiled(
        sourceBitmap: Bitmap,
        targetScale: Int = 2,
        perJobOverrideModelId: String? = null,
        originalMaxEdgePx: Int? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): Result<UpscaleResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.SUPER_RES_UPSCALE,
                perJobOverrideModelId = perJobOverrideModelId
            ) ?: throw ModelRequiredException(LocalAiCapability.SUPER_RES_UPSCALE)

            val clampedScale = if (targetScale >= 4) 4 else 2
            val startNs = System.nanoTime()
            // Cap output edge at 4096px for mobile memory safety; never silently shrink an already
            // high-resolution photo below its original dimensions when the user requested an upscale.
            val maxOutputEdge = 4096
            val maxSrcEdge = maxOutputEdge / clampedScale // 2048 for 2x, 1024 for 4x
            val trueOriginalMaxEdge = originalMaxEdgePx ?: max(sourceBitmap.width, sourceBitmap.height)
            if (trueOriginalMaxEdge >= maxOutputEdge) {
                throw IllegalArgumentException(
                    "Photo is already ${trueOriginalMaxEdge}px on its longest edge — ${clampedScale}x upscaling would exceed the safe ${maxOutputEdge}px mobile limit. Crop a region first or use Face Restore."
                )
            }
            val workingSrc = downscaleIfLarger(sourceBitmap, maxSrcEdge)
            val workingW = workingSrc.width
            val workingH = workingSrc.height

            val resultBitmap = try {
                runOverlappingTileTransform(
                    sourceBitmap = workingSrc,
                    resolved = resolved,
                    tileSize = 256,
                    overlap = 32,
                    outputScale = clampedScale,
                    signedNegOneToOne = false,
                    blendWithOriginal = 1.0f,
                    onProgress = onProgress
                )
            } finally {
                if (workingSrc !== sourceBitmap) workingSrc.recycle()
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val tiles = LocalAiMathAndTiling.computeTileGridCount(workingW, workingH, 256, 32)
            UpscaleResult(
                outputBitmap = resultBitmap,
                tilesProcessed = tiles,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                inferenceMs = elapsedMs
            )
        }
    }

    suspend fun restoreFacesTiled(
        sourceBitmap: Bitmap,
        blendStrength: Float = 0.85f,
        perJobOverrideModelId: String? = null,
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): Result<UpscaleResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.FACE_RESTORATION,
                perJobOverrideModelId = perJobOverrideModelId
            ) ?: throw ModelRequiredException(LocalAiCapability.FACE_RESTORATION)

            val startNs = System.nanoTime()
            val workingSrc = downscaleIfLarger(sourceBitmap, 2048)
            val workingW = workingSrc.width
            val workingH = workingSrc.height

            val resultBitmap = try {
                runOverlappingTileTransform(
                    sourceBitmap = workingSrc,
                    resolved = resolved,
                    tileSize = 256,
                    overlap = 32,
                    outputScale = 1,
                    signedNegOneToOne = true,
                    blendWithOriginal = blendStrength.coerceIn(0.1f, 1.0f),
                    onProgress = onProgress
                )
            } finally {
                if (workingSrc !== sourceBitmap) workingSrc.recycle()
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val tiles = LocalAiMathAndTiling.computeTileGridCount(workingW, workingH, 256, 32)
            UpscaleResult(
                outputBitmap = resultBitmap,
                tilesProcessed = tiles,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                inferenceMs = elapsedMs
            )
        }
    }

    private suspend fun runOverlappingTileTransform(
        sourceBitmap: Bitmap,
        resolved: ResolvedLocalModel,
        tileSize: Int,
        overlap: Int,
        outputScale: Int,
        signedNegOneToOne: Boolean,
        blendWithOriginal: Float,
        onProgress: (Int, String) -> Unit
    ): Bitmap {
        val srcW = sourceBitmap.width
        val srcH = sourceBitmap.height
        val outW = srcW * outputScale
        val outH = srcH * outputScale

        val tiles = LocalAiMathAndTiling.computeOverlappingTiles(srcW, srcH, tileSize, overlap)
        val totalPixels = outW * outH
        val accR = FloatArray(totalPixels)
        val accG = FloatArray(totalPixels)
        val accB = FloatArray(totalPixels)
        val accW = FloatArray(totalPixels)

        sessionPool.withSession(resolved.primaryFile) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session, resolved.spec.inputTensorHint)
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "spatial")
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val shapeHint = inputInfo?.shape
            val isNhwc = shapeHint != null && shapeHint.size == 4 && shapeHint[3] == 3L
            val fixedH = if (shapeHint != null && shapeHint.size == 4) {
                (if (isNhwc) shapeHint[1] else shapeHint[2]).toInt().takeIf { it > 0 }
            } else null
            val fixedW = if (shapeHint != null && shapeHint.size == 4) {
                (if (isNhwc) shapeHint[2] else shapeHint[3]).toInt().takeIf { it > 0 }
            } else null

            tiles.forEachIndexed { index, tile ->
                val pct = ((index * 95) / tiles.size.coerceAtLeast(1)).coerceIn(1, 95)
                onProgress(pct, "Processing tile ${index + 1}/${tiles.size} (${resolved.spec.name})…")

                val crop = Bitmap.createBitmap(sourceBitmap, tile.srcX, tile.srcY, tile.srcW, tile.srcH)
                val targetInW = fixedW ?: tile.srcW
                val targetInH = fixedH ?: tile.srcH
                val modelInBitmap = if (targetInW != tile.srcW || targetInH != tile.srcH) {
                    Bitmap.createScaledBitmap(crop, targetInW, targetInH, true)
                } else {
                    crop
                }

                val inferredTile = try {
                    val mean = if (signedNegOneToOne) HALF_MEAN else ZERO_MEAN
                    val std = if (signedNegOneToOne) HALF_STD else ONE_STD
                    val floats = bitmapToNormalizedFloats(
                        bitmap = modelInBitmap,
                        isNhwc = isNhwc,
                        bgrOrder = false,
                        mean = mean,
                        std = std
                    )
                    val shape = if (isNhwc) longArrayOf(1, targetInH.toLong(), targetInW.toLong(), 3)
                    else longArrayOf(1, 3, targetInH.toLong(), targetInW.toLong())

                    OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), shape).use { inTensor ->
                        session.run(mapOf(inputName to inTensor)).use { result ->
                            val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                            tensorToBitmap(
                                tensor = outTensor,
                                fallbackW = tile.srcW * outputScale,
                                fallbackH = tile.srcH * outputScale,
                                signedNegOneToOne = signedNegOneToOne
                            )
                        }
                    }
                } finally {
                    if (modelInBitmap !== crop) modelInBitmap.recycle()
                    crop.recycle()
                }

                val expectedTileOutW = tile.srcW * outputScale
                val expectedTileOutH = tile.srcH * outputScale
                val fittedTile = if (inferredTile.width != expectedTileOutW || inferredTile.height != expectedTileOutH) {
                    Bitmap.createScaledBitmap(inferredTile, expectedTileOutW, expectedTileOutH, true).also {
                        inferredTile.recycle()
                    }
                } else {
                    inferredTile
                }

                try {
                    val pixels = IntArray(expectedTileOutW * expectedTileOutH)
                    fittedTile.getPixels(pixels, 0, expectedTileOutW, 0, 0, expectedTileOutW, expectedTileOutH)

                    val dstStartX = tile.srcX * outputScale
                    val dstStartY = tile.srcY * outputScale
                    val ovL = tile.overlapLeft * outputScale
                    val ovT = tile.overlapTop * outputScale
                    val ovR = tile.overlapRight * outputScale
                    val ovB = tile.overlapBottom * outputScale

                    for (ly in 0 until expectedTileOutH) {
                        val dstRow = (dstStartY + ly) * outW + dstStartX
                        val srcRow = ly * expectedTileOutW
                        for (lx in 0 until expectedTileOutW) {
                            val w = LocalAiMathAndTiling.computeTileFeatherWeight(
                                localX = lx,
                                localY = ly,
                                tileW = expectedTileOutW,
                                tileH = expectedTileOutH,
                                overlapLeft = ovL,
                                overlapTop = ovT,
                                overlapRight = ovR,
                                overlapBottom = ovB
                            )
                            val px = pixels[srcRow + lx]
                            val dstIdx = dstRow + lx
                            accR[dstIdx] += Color.red(px) * w
                            accG[dstIdx] += Color.green(px) * w
                            accB[dstIdx] += Color.blue(px) * w
                            accW[dstIdx] += w
                        }
                    }
                } finally {
                    fittedTile.recycle()
                }
            }
        }

        onProgress(98, "Finalizing seamless image…")
        val finalPixels = IntArray(totalPixels)
        val origPixels = if (blendWithOriginal < 0.999f && outputScale == 1) {
            IntArray(totalPixels).also { sourceBitmap.getPixels(it, 0, outW, 0, 0, outW, outH) }
        } else null

        for (i in 0 until totalPixels) {
            val w = accW[i].coerceAtLeast(1e-4f)
            var r = (accR[i] / w).roundToInt().coerceIn(0, 255)
            var g = (accG[i] / w).roundToInt().coerceIn(0, 255)
            var b = (accB[i] / w).roundToInt().coerceIn(0, 255)
            if (origPixels != null) {
                val orig = origPixels[i]
                val inv = 1f - blendWithOriginal
                r = (r * blendWithOriginal + Color.red(orig) * inv).roundToInt().coerceIn(0, 255)
                g = (g * blendWithOriginal + Color.green(orig) * inv).roundToInt().coerceIn(0, 255)
                b = (b * blendWithOriginal + Color.blue(orig) * inv).roundToInt().coerceIn(0, 255)
            }
            finalPixels[i] = Color.argb(255, r, g, b)
        }

        val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(finalPixels, 0, outW, 0, 0, outW, outH)
        onProgress(100, "Complete")
        return outBitmap
    }

    // -------------------------------------------------------------------------
    // 6. Offline OCR (PaddleOCR Mobile Det + Rec)
    // -------------------------------------------------------------------------

    suspend fun recognizeText(
        photoUri: Uri,
        perJobOverrideModelId: String? = null
    ): Result<OcrRecognitionResult> = withContext(Dispatchers.Default) {
        runCatching {
            val bitmap = loadBitmapFromUri(photoUri, maxEdgePx = 1600)
                ?: throw IOException("Unable to decode image for offline OCR.")
            recognizeTextFromBitmap(
                bitmap = bitmap,
                recycleInput = true,
                perJobOverrideModelId = perJobOverrideModelId
            ).getOrThrow()
        }
    }

    suspend fun recognizeTextFromBitmap(
        bitmap: Bitmap,
        recycleInput: Boolean = false,
        perJobOverrideModelId: String? = null
    ): Result<OcrRecognitionResult> = withContext(Dispatchers.Default) {
        runCatching {
            val resolved = modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.LOCAL_OCR,
                perJobOverrideModelId = perJobOverrideModelId,
                requiredPipelineKind = LocalAiPipelineKind.PADDLE_OCR_DET_REC
            ) ?: run {
                if (recycleInput && !bitmap.isRecycled) bitmap.recycle()
                throw ModelRequiredException(LocalAiCapability.LOCAL_OCR)
            }

            val startNs = System.nanoTime()
            val regions = try {
                sessionPool.withSequentialInference(consumer = "pp_ocr") {
                    val detFile = resolved.fileForRole(LocalAiArtifact.ROLE_DETECTOR, LocalAiArtifact.ROLE_PRIMARY)
                        ?: resolved.primaryFile
                    val detBoxes = detectTextBoxes(bitmap, detFile, resolved.spec.inputSize)
                    val recFile = resolved.fileForRole(LocalAiArtifact.ROLE_RECOGNIZER, LocalAiArtifact.ROLE_SECONDARY)
                        ?: detFile
                    val charsetFile = resolved.fileForRole(LocalAiArtifact.ROLE_VOCAB, LocalAiArtifact.ROLE_LABELS)
                    val charset = sessionPool.leaseManager.getOrLoadPaddleCharset(
                        modelKey = resolved.spec.id,
                        charsetFile = charsetFile,
                        fallback = DEFAULT_ASCII_CHARSET
                    )
                    val effectiveBoxes = if (detBoxes.isNotEmpty()) detBoxes else listOf(
                        Rect(0, 0, bitmap.width, bitmap.height)
                    )
                    val rawRegions = recognizeBoxes(
                        sourceBitmap = bitmap,
                        boxes = effectiveBoxes,
                        recModelFile = recFile,
                        charset = charset,
                        fallbackRecHeight = resolved.spec.recInputHeight
                    )
                    if (resolved.spec.id == "ppocr-v4-arabic") {
                        rawRegions.map { r ->
                            r.copy(text = OcrScript.ARABIC.normalizeVisualToLogical(r.text))
                        }
                    } else {
                        rawRegions
                    }
                }
            } finally {
                if (recycleInput && !bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }

            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val fullText = regions.joinToString("\n") { it.text }.trim()
            OcrRecognitionResult(
                regions = regions,
                fullText = fullText,
                modelId = resolved.spec.id,
                modelName = resolved.spec.name,
                inferenceMs = elapsedMs
            )
        }
    }

    private suspend fun detectTextBoxes(
        bitmap: Bitmap,
        detModelFile: File,
        maxSide: Int
    ): List<Rect> {
        val scale = min(1f, maxSide.toFloat() / max(bitmap.width, bitmap.height).toFloat())
        val detW = (((bitmap.width * scale) / 32f).roundToInt().coerceAtLeast(1) * 32).coerceAtLeast(32)
        val detH = (((bitmap.height * scale) / 32f).roundToInt().coerceAtLeast(1) * 32).coerceAtLeast(32)
        val resized = Bitmap.createScaledBitmap(bitmap, detW, detH, true)

        val probMap: FloatArray
        val outH: Int
        val outW: Int
        try {
            val triple = sessionPool.withSession(detModelFile, slot = OnnxSessionPool.SLOT_PRIMARY) { env, session ->
                val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session)
                val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "spatial")
                val floats = bitmapToNormalizedFloats(
                    bitmap = resized,
                    isNhwc = false,
                    bgrOrder = false,
                    mean = IMAGENET_MEAN,
                    std = IMAGENET_STD
                )
                OnnxTensor.createTensor(env, FloatBuffer.wrap(floats), longArrayOf(1, 3, detH.toLong(), detW.toLong())).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { result ->
                        val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                        val (h, w) = extractSpatialDims(outTensor.info.shape, detH, detW)
                        Triple(w, h, flattenTensorFloats(outTensor))
                    }
                }
            }
            outW = triple.first
            outH = triple.second
            probMap = triple.third
        } finally {
            if (resized !== bitmap) resized.recycle()
        }

        // Extract connected-component bounding boxes from probability map (threshold >= 0.30)
        val visited = BooleanArray(outW * outH)
        val boxes = mutableListOf<Rect>()
        val queue = IntArray(outW * outH)
        val scaleToSrcX = bitmap.width.toFloat() / outW.toFloat()
        val scaleToSrcY = bitmap.height.toFloat() / outH.toFloat()

        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val startIdx = y * outW + x
                if (visited[startIdx] || probMap.getOrElse(startIdx) { 0f } < 0.30f) continue

                var head = 0
                var tail = 0
                queue[tail++] = startIdx
                visited[startIdx] = true

                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var area = 0

                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / outW
                    val cx = idx % outW
                    area++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy

                    val neighbors = intArrayOf(idx - 1, idx + 1, idx - outW, idx + outW)
                    for (n in neighbors) {
                        if (n < 0 || n >= outW * outH || visited[n]) continue
                        val nx = n % outW
                        if (abs(nx - cx) > 1) continue
                        if (probMap.getOrElse(n) { 0f } >= 0.30f) {
                            visited[n] = true
                            queue[tail++] = n
                        }
                    }
                }

                if (area >= 12) {
                    val padX = max(4, ((maxX - minX) * 0.08f).roundToInt())
                    val padY = max(3, ((maxY - minY) * 0.25f).roundToInt())
                    val left = ((minX - padX) * scaleToSrcX).toInt().coerceIn(0, bitmap.width - 1)
                    val top = ((minY - padY) * scaleToSrcY).toInt().coerceIn(0, bitmap.height - 1)
                    val right = ((maxX + padX + 1) * scaleToSrcX).roundToInt().coerceIn(left + 1, bitmap.width)
                    val bottom = ((maxY + padY + 1) * scaleToSrcY).roundToInt().coerceIn(top + 1, bitmap.height)
                    if (right - left >= 8 && bottom - top >= 8) {
                        boxes += Rect(left, top, right, bottom)
                    }
                }
            }
        }

        return boxes
            .sortedWith(compareBy<Rect> { it.top / 24 }.thenBy { it.left })
            .take(64)
    }

    private suspend fun recognizeBoxes(
        sourceBitmap: Bitmap,
        boxes: List<Rect>,
        recModelFile: File,
        charset: List<String>,
        fallbackRecHeight: Int = 32
    ): List<OcrTextRegion> {
        val regions = mutableListOf<OcrTextRegion>()
        sessionPool.withSession(recModelFile, slot = OnnxSessionPool.SLOT_SECONDARY) { env, session ->
            val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session)
            val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session)
            val inputInfo = session.inputInfo[inputName]?.info as? TensorInfo
            val targetH = PaddleOcrTensorShapeResolver.resolveRecognizerInputHeight(
                shape = inputInfo?.shape,
                fallbackRecHeight = fallbackRecHeight
            )

            for (box in boxes) {
                val cropW = box.width().coerceAtLeast(1)
                val cropH = box.height().coerceAtLeast(1)
                val aspectW = ((cropW.toFloat() / cropH.toFloat()) * targetH)
                    .roundToInt()
                    .coerceIn(32, 640)
                val crop = Bitmap.createBitmap(sourceBitmap, box.left, box.top, cropW, cropH)
                val resized = Bitmap.createScaledBitmap(crop, aspectW, targetH, true)
                try {
                    val floats = bitmapToNormalizedFloats(
                        bitmap = resized,
                        isNhwc = false,
                        bgrOrder = false,
                        mean = HALF_MEAN,
                        std = HALF_STD
                    )
                    OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(floats),
                        longArrayOf(1, 3, targetH.toLong(), aspectW.toLong())
                    ).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { result ->
                            val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                            val outShape = outTensor.info.shape
                            val outFloats = flattenTensorFloats(outTensor)
                            val timeSteps = outShape.getOrNull(outShape.lastIndex - 1)?.toInt() ?: 0
                            val numClasses = outShape.lastOrNull()?.toInt() ?: 0
                            val (decodedText, conf) = LocalAiMathAndTiling.decodeCtcGreedyText(
                                logits = outFloats,
                                timeSteps = timeSteps,
                                numClasses = numClasses,
                                charset = charset
                            )
                            if (decodedText.isNotBlank() && conf >= 0.25f) {
                                regions += OcrTextRegion(
                                    text = decodedText,
                                    confidence = conf,
                                    leftNorm = box.left.toFloat() / sourceBitmap.width.toFloat(),
                                    topNorm = box.top.toFloat() / sourceBitmap.height.toFloat(),
                                    rightNorm = box.right.toFloat() / sourceBitmap.width.toFloat(),
                                    bottomNorm = box.bottom.toFloat() / sourceBitmap.height.toFloat()
                                )
                            }
                        }
                    }
                } finally {
                    if (resized !== crop) resized.recycle()
                    crop.recycle()
                }
            }
        }
        return regions
    }

    // -------------------------------------------------------------------------
    // Export Helpers (Non-Destructive via ExportDestinationManager)
    // -------------------------------------------------------------------------

    suspend fun saveBitmapToTempCutoutFile(bitmap: Bitmap, prefix: String = "ai_cutout"): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "media_scratch/ai_cutouts").apply { mkdirs() }
            val outFile = File(dir, "${prefix}_${System.currentTimeMillis()}.png")
            outFile.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            outFile
        }

    suspend fun exportBitmapNonDestructively(
        bitmap: Bitmap,
        originalName: String,
        format: LocalAiExportFormat,
        toolLabel: String,
        sourceUri: Uri? = null,
        preserveExif: Boolean = true,
        preserveGps: Boolean = false
    ): Uri = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "media_scratch/ai_exports").apply { mkdirs() }
        val tempFile = File(tempDir, "export_${System.currentTimeMillis()}.${format.extension}")
        try {
            val preIcc = if (preserveExif && sourceUri != null) {
                runCatching {
                    context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                        ExtendedExifMetadataCodec.extractIccProfile(stream)
                    }
                }.getOrNull()
            } else null

            tempFile.outputStream().use { out ->
                val compressFormat = when (format) {
                    LocalAiExportFormat.PNG -> Bitmap.CompressFormat.PNG
                    LocalAiExportFormat.JPEG -> Bitmap.CompressFormat.JPEG
                    LocalAiExportFormat.WEBP -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSLESS
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                    }
                }
                val quality = if (format == LocalAiExportFormat.JPEG) 94 else 100
                bitmap.compress(compressFormat, quality, out)
            }
            val enhancerFmt = when (format) {
                LocalAiExportFormat.PNG -> EnhancerOutputFormat.PNG
                LocalAiExportFormat.JPEG -> EnhancerOutputFormat.JPEG
                LocalAiExportFormat.WEBP -> EnhancerOutputFormat.WEBP
            }
            val dateTakenMs = ExtendedExifMetadataCodec.applyExtendedMetadata(
                context = context,
                sourceUri = sourceUri,
                targetFile = tempFile,
                format = enhancerFmt,
                outputWidth = bitmap.width,
                outputHeight = bitmap.height,
                preserveExif = preserveExif,
                preserveGps = preserveGps,
                preExtractedIccProfile = preIcc
            )
            exportDestinationManager.exportFile(
                sourceFile = tempFile,
                extension = format.extension,
                mimeType = format.mimeType,
                filenameContext = ExportFilenameContext(
                    originalName = originalName,
                    resolution = "${bitmap.width}x${bitmap.height}",
                    tool = toolLabel
                ),
                dateTakenMs = dateTakenMs
            )
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    /**
     * Decodes a subsampled software [Bitmap] sized close to [targetInputSize] (preserving aspect
     * ratio) to minimize RAM churn during large whole-library auto-tagging batches.
     *
     * Uses `ImageDecoder.setTargetSize` on API 28+ with `BitmapFactory.Options.inSampleSize` and
     * `ImageFormatTranscoder` fallback for Camera RAW, JXL, TIFF, PSD, QOI, and SVG files.
     */
    suspend fun decodeSubsampledForAutoTagger(
        uri: Uri,
        targetInputSize: Int
    ): Bitmap? = withContext(Dispatchers.IO) {
        val safeTarget = targetInputSize.coerceIn(64, 1024)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decodedByImageDecoder = runCatching {
                val source = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                    ImageDecoder.createSource(File(uri.path!!))
                } else {
                    ImageDecoder.createSource(context.contentResolver, uri)
                }
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    val minEdge = min(srcW, srcH)
                    if (minEdge > safeTarget) {
                        val scale = safeTarget.toFloat() / minEdge.toFloat()
                        val maxEdgeCap = safeTarget * 2
                        var outW = (srcW * scale).roundToInt().coerceAtLeast(1)
                        var outH = (srcH * scale).roundToInt().coerceAtLeast(1)
                        val outMax = max(outW, outH)
                        if (outMax > maxEdgeCap) {
                            val capScale = maxEdgeCap.toFloat() / outMax.toFloat()
                            outW = (outW * capScale).roundToInt().coerceAtLeast(1)
                            outH = (outH * capScale).roundToInt().coerceAtLeast(1)
                        }
                        decoder.setTargetSize(outW, outH)
                    }
                }
            }.getOrNull()
            if (decodedByImageDecoder != null) {
                return@withContext decodedByImageDecoder
            }
        }

        val (origW, origH) = readRawImageBounds(uri)
        if (origW > 0 && origH > 0) {
            var inSampleSize = 1
            while ((origW / (inSampleSize * 2)) >= safeTarget && (origH / (inSampleSize * 2)) >= safeTarget) {
                inSampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, options)
                }
            }.getOrNull()
            if (raw != null) {
                val oriented = applyExifOrientation(uri, raw)
                if (oriented !== raw) raw.recycle()
                val fitted = downscaleIfLarger(oriented, safeTarget * 2)
                if (fitted !== oriented) oriented.recycle()
                return@withContext fitted
            }
        }

        imageTranscoder?.let { transcoder ->
            runCatching { transcoder.decodeBitmap(uri, maxDimensionPx = safeTarget) }.getOrNull()
        }
    }

    suspend fun loadBitmapFromUri(uri: Uri, maxEdgePx: Int = 2048): Bitmap? = withContext(Dispatchers.IO) {
        val (origW, origH) = readRawImageBounds(uri)
        if (origW > 0 && origH > 0) {
            var inSampleSize = 1
            while ((origW / (inSampleSize * 2)) >= maxEdgePx || (origH / (inSampleSize * 2)) >= maxEdgePx) {
                inSampleSize *= 2
            }

            val options = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, options)
                }
            }.getOrNull()

            if (raw != null) {
                val oriented = applyExifOrientation(uri, raw)
                if (oriented !== raw) raw.recycle()
                val fitted = downscaleIfLarger(oriented, maxEdgePx)
                if (fitted !== oriented) oriented.recycle()
                return@withContext fitted
            }
        }

        // Wide-format fallback (RAW, JXL, TIFF, PSD, QOI, SVG, AVIF, HEIC) via ImageFormatTranscoder
        imageTranscoder?.let { transcoder ->
            runCatching { transcoder.decodeBitmap(uri, maxDimensionPx = maxEdgePx) }.getOrNull()
        }
    }

    /**
     * Reads display-oriented image bounds (swapping width/height for 90°/270° EXIF orientations),
     * using native LibRaw sensor metadata for Camera RAW files.
     */
    suspend fun readOrientedImageBounds(uri: Uri): Pair<Int, Int> = withContext(Dispatchers.IO) {
        val rawMeta = inspectCameraRawBoundsIfApplicable(uri)
        if (rawMeta != null && rawMeta.first > 0 && rawMeta.second > 0) {
            return@withContext rawMeta
        }
        readImageBounds(uri)
    }

    private fun inspectCameraRawBoundsIfApplicable(uri: Uri): Pair<Int, Int>? {
        val displayName = runCatching {
            if (uri.scheme == "file") uri.lastPathSegment
            else context.contentResolver.query(
                uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val ext = displayName.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        if (ext !in com.danielsapps.suite1337.core.media.MediaFormatRegistry.RAW_EXTENSIONS) return null
        val localFile = uri.takeIf { it.scheme == "file" && !it.path.isNullOrBlank() }?.let { java.io.File(it.path!!) }
        var tempFile: java.io.File? = null
        return try {
            val file = localFile?.takeIf { it.isFile } ?: run {
                val f = java.io.File.createTempFile("raw_meta_", ".$ext", context.cacheDir)
                tempFile = f
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    f.outputStream().use { out -> inp.copyTo(out) }
                } ?: return null
                f
            }
            val meta = com.danielsapps.suite1337.core.studio.raw.LibRawSensorDecoder.inspectMetadata(file) ?: return null
            meta.orientedWidth to meta.orientedHeight
        } catch (_: Throwable) {
            null
        } finally {
            tempFile?.delete()
        }
    }

    private fun readRawImageBounds(uri: Uri): Pair<Int, Int> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            }
        }
        return opts.outWidth to opts.outHeight
    }

    private fun readImageBounds(uri: Uri): Pair<Int, Int> {
        val (rawW, rawH) = readRawImageBounds(uri)
        if (rawW <= 0 || rawH <= 0) return 1 to 1
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        return when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE -> rawH to rawW
            else -> rawW to rawH
        }
    }

    private fun applyExifOrientation(uri: Uri, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun downscaleIfLarger(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val maxDim = max(bitmap.width, bitmap.height)
        if (maxDim <= maxEdge) return bitmap
        val ratio = maxEdge.toFloat() / maxDim.toFloat()
        val w = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    // -------------------------------------------------------------------------
    // Tensor & File Conversion Helpers
    // -------------------------------------------------------------------------

    private fun resolveImageInputLayout(shape: LongArray?, fallbackSide: Int): Triple<Int, Int, Boolean> {
        if (shape == null || shape.size != 4) {
            return Triple(fallbackSide, fallbackSide, false)
        }
        val isNhwc = shape[3] == 3L && shape[1] != 3L
        val h = (if (isNhwc) shape[1] else shape[2]).toInt().takeIf { it in 64..2048 } ?: fallbackSide
        val w = (if (isNhwc) shape[2] else shape[3]).toInt().takeIf { it in 64..2048 } ?: fallbackSide
        return Triple(h, w, isNhwc)
    }

    private fun bitmapToNormalizedFloats(
        bitmap: Bitmap,
        isNhwc: Boolean,
        bgrOrder: Boolean,
        mean: FloatArray,
        std: FloatArray
    ): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h * 3)
        val plane = w * h

        if (isNhwc) {
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((Color.red(p) / 255f) - mean[0]) / std[0]
                val g = ((Color.green(p) / 255f) - mean[1]) / std[1]
                val b = ((Color.blue(p) / 255f) - mean[2]) / std[2]
                val base = i * 3
                if (bgrOrder) {
                    out[base] = b
                    out[base + 1] = g
                    out[base + 2] = r
                } else {
                    out[base] = r
                    out[base + 1] = g
                    out[base + 2] = b
                }
            }
        } else {
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = ((Color.red(p) / 255f) - mean[0]) / std[0]
                val g = ((Color.green(p) / 255f) - mean[1]) / std[1]
                val b = ((Color.blue(p) / 255f) - mean[2]) / std[2]
                if (bgrOrder) {
                    out[i] = b
                    out[plane + i] = g
                    out[plane * 2 + i] = r
                } else {
                    out[i] = r
                    out[plane + i] = g
                    out[plane * 2 + i] = b
                }
            }
        }
        return out
    }

    private fun bitmapToRawRangeFloats(bitmap: Bitmap, isNhwc: Boolean, bgrOrder: Boolean): FloatArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h * 3)
        val plane = w * h
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = Color.red(p).toFloat()
            val g = Color.green(p).toFloat()
            val b = Color.blue(p).toFloat()
            if (isNhwc) {
                val base = i * 3
                out[base] = if (bgrOrder) b else r
                out[base + 1] = g
                out[base + 2] = if (bgrOrder) r else b
            } else {
                out[i] = if (bgrOrder) b else r
                out[plane + i] = g
                out[plane * 2 + i] = if (bgrOrder) r else b
            }
        }
        return out
    }

    private fun bitmapToUint8Chw(bitmap: Bitmap): ByteArray {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val plane = w * h
        val out = ByteArray(plane * 3)
        for (i in pixels.indices) {
            val p = pixels[i]
            out[i] = Color.red(p).toByte()
            out[plane + i] = Color.green(p).toByte()
            out[plane * 2 + i] = Color.blue(p).toByte()
        }
        return out
    }

    private fun extractPrimaryFloatArray(result: OrtSession.Result): FloatArray {
        val tensor = result[0] as? OnnxTensor ?: return FloatArray(0)
        return flattenTensorFloats(tensor)
    }

    private fun flattenTensorFloats(tensor: OnnxTensor): FloatArray {
        val buf = tensor.floatBuffer
        if (buf != null) {
            val arr = FloatArray(buf.remaining())
            buf.get(arr)
            return arr
        }
        val byteBuf = tensor.byteBuffer ?: return FloatArray(0)
        return when (tensor.info.type) {
            OnnxJavaType.UINT8 -> {
                val arr = FloatArray(byteBuf.remaining())
                for (i in arr.indices) {
                    arr[i] = (byteBuf.get().toInt() and 0xFF) / 255f
                }
                arr
            }
            OnnxJavaType.FLOAT16 -> {
                val count = byteBuf.remaining() / 2
                byteBuf.order(ByteOrder.LITTLE_ENDIAN)
                FloatArray(count) {
                    val bits = byteBuf.short.toInt() and 0xFFFF
                    LocalAiMathAndTiling.halfToFloat(bits)
                }
            }
            else -> FloatArray(0)
        }
    }

    private fun tensorToBitmap(
        tensor: OnnxTensor,
        fallbackW: Int,
        fallbackH: Int,
        signedNegOneToOne: Boolean = false
    ): Bitmap {
        val shape = tensor.info.shape
        val isNhwc = shape.size == 4 && shape[3] == 3L && shape[1] != 3L
        val h = (if (shape.size == 4) (if (isNhwc) shape[1] else shape[2]) else fallbackH.toLong()).toInt().coerceAtLeast(1)
        val w = (if (shape.size == 4) (if (isNhwc) shape[2] else shape[3]) else fallbackW.toLong()).toInt().coerceAtLeast(1)

        val floats = flattenTensorFloats(tensor)
        var maxVal = 0f
        var minVal = 0f
        val sampleStep = max(1, floats.size / 1024)
        var idx = 0
        while (idx < floats.size) {
            val v = floats[idx]
            if (v > maxVal) maxVal = v
            if (v < minVal) minVal = v
            idx += sampleStep
        }
        val is255Range = maxVal > 2.5f
        val isNegOneRange = signedNegOneToOne || (!is255Range && minVal < -0.15f)

        val plane = w * h
        val pixels = IntArray(plane)
        for (i in 0 until plane) {
            val rf: Float
            val gf: Float
            val bf: Float
            if (isNhwc) {
                val base = i * 3
                rf = floats.getOrElse(base) { 0f }
                gf = floats.getOrElse(base + 1) { 0f }
                bf = floats.getOrElse(base + 2) { 0f }
            } else {
                rf = floats.getOrElse(i) { 0f }
                gf = floats.getOrElse(plane + i) { 0f }
                bf = floats.getOrElse(plane * 2 + i) { 0f }
            }

            val r = toChannelByte(rf, is255Range, isNegOneRange)
            val g = toChannelByte(gf, is255Range, isNegOneRange)
            val b = toChannelByte(bf, is255Range, isNegOneRange)
            pixels[i] = Color.argb(255, r, g, b)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun toChannelByte(v: Float, is255Range: Boolean, isNegOneRange: Boolean): Int {
        val scaled = when {
            is255Range -> v
            isNegOneRange -> (v * 0.5f + 0.5f) * 255f
            else -> v * 255f
        }
        return scaled.roundToInt().coerceIn(0, 255)
    }

    private fun extractSpatialDims(shape: LongArray, fallbackH: Int, fallbackW: Int): Pair<Int, Int> {
        if (shape.size >= 4) {
            val h = shape[shape.lastIndex - 1].toInt()
            val w = shape[shape.lastIndex].toInt()
            if (h > 1 && w > 1) return h to w
        }
        if (shape.size == 3) {
            val h = shape[1].toInt()
            val w = shape[2].toInt()
            if (h > 1 && w > 1) return h to w
        }
        return fallbackH to fallbackW
    }

    private fun normalizeMaskValues(raw: FloatArray, count: Int): FloatArray {
        val n = min(raw.size, count)
        if (n <= 0) return FloatArray(count)
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            val v = raw[i]
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        // If outputs are logits (negative values or >1.5), apply sigmoid; else min-max normalize
        val useSigmoid = minV < -0.25f || maxV > 1.5f
        return FloatArray(count) { i ->
            val v = raw.getOrElse(i) { 0f }
            if (useSigmoid) {
                LocalAiMathAndTiling.sigmoid(v)
            } else {
                val span = (maxV - minV).takeIf { it > 1e-5f } ?: 1f
                ((v - minV) / span).coerceIn(0f, 1f)
            }
        }
    }


    private fun parseWdVitLabelsCsv(file: File?): List<String> {
        if (file == null || !file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8)
            .drop(1) // Skip CSV header `tag_id,name,category,count`
            .mapNotNull { line ->
                val parts = line.split(',')
                if (parts.size >= 2) parts[1].trim().removeSurrounding("\"") else null
            }
    }

    private fun loadPaddleCharset(file: File?): List<String> {
        if (file != null && file.exists()) {
            val lines = file.readLines(Charsets.UTF_8)
            if (lines.isNotEmpty()) return lines + " "
        }
        return DEFAULT_ASCII_CHARSET
    }

    private fun letterboxOnWhite(bitmap: Bitmap, dstW: Int, dstH: Int): Bitmap {
        val out = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val scale = min(dstW.toFloat() / bitmap.width, dstH.toFloat() / bitmap.height)
        val scaledW = (bitmap.width * scale).roundToInt()
        val scaledH = (bitmap.height * scale).roundToInt()
        val left = (dstW - scaledW) / 2
        val top = (dstH - scaledH) / 2
        canvas.drawBitmap(
            bitmap,
            null,
            Rect(left, top, left + scaledW, top + scaledH),
            Paint(Paint.FILTER_BITMAP_FLAG)
        )
        return out
    }

    private fun centerCropRect(srcW: Int, srcH: Int, dstW: Int, dstH: Int): Rect {
        val srcAspect = srcW.toFloat() / srcH.toFloat()
        val dstAspect = dstW.toFloat() / dstH.toFloat()
        return if (srcAspect > dstAspect) {
            val targetW = (srcH * dstAspect).roundToInt().coerceAtMost(srcW)
            val left = (srcW - targetW) / 2
            Rect(left, 0, left + targetW, srcH)
        } else {
            val targetH = (srcW / dstAspect).roundToInt().coerceAtMost(srcH)
            val top = (srcH - targetH) / 2
            Rect(0, top, srcW, top + targetH)
        }
    }

    private fun createFastBlurredBitmap(source: Bitmap, radiusPx: Int): Bitmap {
        val factor = (radiusPx / 3).coerceIn(4, 24)
        val smallW = (source.width / factor).coerceAtLeast(16)
        val smallH = (source.height / factor).coerceAtLeast(16)
        val down = Bitmap.createScaledBitmap(source, smallW, smallH, true)
        return try {
            Bitmap.createScaledBitmap(down, source.width, source.height, true)
        } finally {
            if (down !== source) down.recycle()
        }
    }

    companion object {
        private val ZERO_MEAN = floatArrayOf(0f, 0f, 0f)
        private val ONE_STD = floatArrayOf(1f, 1f, 1f)
        private val HALF_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val HALF_STD = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val ZERO_CENTERED_HALF_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
        private val ZERO_CENTERED_HALF_STD = floatArrayOf(1.0f, 1.0f, 1.0f)
        private val IMAGENET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val IMAGENET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private val CLIP_MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
        private val CLIP_STD = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)
        private val SAM_MEAN = floatArrayOf(123.675f / 255f, 116.28f / 255f, 103.53f / 255f)
        private val SAM_STD = floatArrayOf(58.395f / 255f, 57.12f / 255f, 57.375f / 255f)
        private val DEFAULT_ASCII_CHARSET: List<String> = (32..126).map { it.toChar().toString() }
    }
}
