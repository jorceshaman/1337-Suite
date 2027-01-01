package com.danielsapps.suite1337.core.ai.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import java.util.UUID
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class SubjectMaskOutput(
    val alphaMask: FloatArray,
    val width: Int,
    val height: Int,
    val modelId: String,
    val modelName: String,
    val inferenceMs: Long
)

data class DepthMapOutput(
    val depthMask: FloatArray,
    val width: Int,
    val height: Int,
    val modelId: String
)

/**
 * Shared sequential on-demand ONNX runner for Subject Segmentation (`birefnet-lite` /
 * `modnet-portrait-matting` / bundled `u2netp`), MODNet Refine-Edge hair matting, Depth Anything V2
 * Small far-plane depth estimation, Sky/Background fusion, and MobileSAM Tap-to-Select.
 *
 * Strictly delegates session lifecycle to [OnnxSessionPool] (`OnnxSessionLeaseManager`) so
 * `OrtEnvironment` is never initialized at cold start and sessions evict cleanly after use.
 */
class LocalAiMaskingAndDepthRunner(
    private val context: Context,
    private val modelRepository: LocalAiModelRepository,
    private val sessionPool: OnnxSessionPool,
    private val localAiImageEngine: LocalAiImageEngine? = null
) {
    /**
     * Generates a soft foreground subject alpha mask `[0f..1f]` directly from an in-memory [Bitmap].
     * Always falls back offline to bundled `u2netp.onnx` when larger optional packs aren't installed.
     */
    suspend fun segmentSubjectFromBitmap(
        bitmap: Bitmap,
        preferPortraitMatting: Boolean = false
    ): SubjectMaskOutput = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val preferredOrder = if (preferPortraitMatting) {
            listOf("modnet-portrait-matting", "birefnet-lite", LocalAiModelRegistry.BUNDLED_U2NETP_ID)
        } else {
            listOf("birefnet-lite", "modnet-portrait-matting", LocalAiModelRegistry.BUNDLED_U2NETP_ID)
        }
        val resolved = resolveFirstAvailable(LocalAiCapability.BACKGROUND_REMOVAL, preferredOrder)
            ?: throw ModelRequiredException(LocalAiCapability.BACKGROUND_REMOVAL)

        val (outW, outH, alpha) = sessionPool.withQueueLease("subject_clipper") {
            sessionPool.withSequentialInference("subject_mask") {
                sessionPool.withSession(resolved.primaryFile) { env, session ->
                    runSingleImageMaskSession(env, session, bitmap, resolved.spec)
                }
            }
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        SubjectMaskOutput(
            alphaMask = alpha,
            width = outW,
            height = outH,
            modelId = resolved.spec.id,
            modelName = resolved.spec.name,
            inferenceMs = elapsedMs
        )
    }

    /**
     * Refines [baseMask] edges using `modnet-portrait-matting` hair/alpha matting when installed,
     * blending MODNet's soft alpha across the dilated transition band (`0.05..0.95`). Falls back
     * gracefully to edge-aware smoothing, then applies expand/contract and feather refinement.
     */
    suspend fun refineAlphaWithModnetHairMatting(
        sourceBitmap: Bitmap,
        baseMask: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        featherPx: Int = 2,
        expandContractPx: Int = 0
    ): FloatArray = withContext(Dispatchers.Default) {
        if (maskWidth <= 0 || maskHeight <= 0 || baseMask.size < maskWidth * maskHeight) {
            return@withContext baseMask
        }
        val modnet = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.BACKGROUND_REMOVAL,
                perJobOverrideModelId = "modnet-portrait-matting"
            )
        }.getOrNull()?.takeIf { it.spec.id == "modnet-portrait-matting" }

        val blended = if (modnet != null) {
            val (mw, mh, modAlpha) = sessionPool.withQueueLease("modnet_refine") {
                sessionPool.withSequentialInference("modnet_hair_matting") {
                    sessionPool.withSession(modnet.primaryFile) { env, session ->
                        runSingleImageMaskSession(env, session, sourceBitmap, modnet.spec)
                    }
                }
            }
            val resampledMod = resampleMaskBilinear(modAlpha, mw, mh, maskWidth, maskHeight)
            val edgeBand = computeTransitionBand(baseMask, maskWidth, maskHeight, radius = 3)
            FloatArray(maskWidth * maskHeight) { i ->
                val b = baseMask[i].coerceIn(0f, 1f)
                val band = edgeBand[i]
                if (band > 0.01f) {
                    (b * (1f - band * 0.78f) + resampledMod[i] * (band * 0.78f)).coerceIn(0f, 1f)
                } else b
            }
        } else {
            // Smooth edge-aware fallback preserving hard core and soft halo
            val smooth = boxSmoothMask(baseMask, maskWidth, maskHeight, radius = 1)
            FloatArray(maskWidth * maskHeight) { i ->
                val v = baseMask[i].coerceIn(0f, 1f)
                if (v in 0.04f..0.96f) (v * 0.45f + smooth[i] * 0.55f).coerceIn(0f, 1f) else v
            }
        }
        LocalAiMathAndTiling.refineAlphaMask(
            alpha = blended,
            width = maskWidth,
            height = maskHeight,
            expandShrinkPx = expandContractPx,
            featherPx = featherPx
        )
    }

    /**
     * Estimates monocular relative depth using `depth-anything-v2-small` when downloaded.
     * Returned values are normalized to `[0f..1f]` where `0f` = far plane and `1f` = near plane.
     */
    suspend fun estimateDepthMapFromBitmap(bitmap: Bitmap): DepthMapOutput? = withContext(Dispatchers.Default) {
        val resolved = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.DEPTH_ESTIMATION,
                perJobOverrideModelId = "depth-anything-v2-small"
            )
        }.getOrNull()?.takeIf { it.spec.id == "depth-anything-v2-small" } ?: return@withContext null

        val (outW, outH, rawNorm) = sessionPool.withQueueLease("depth_estimator") {
            sessionPool.withSequentialInference("depth_anything_v2") {
                sessionPool.withSession(resolved.primaryFile) { env, session ->
                    runSingleImageMaskSession(env, session, bitmap, resolved.spec)
                }
            }
        }
        DepthMapOutput(depthMask = rawNorm, width = outW, height = outH, modelId = resolved.spec.id)
    }

    /**
     * Generates a Sky / Far-Plane Background mask combining:
     * 1) `depth-anything-v2-small` far-plane depth (when installed),
     * 2) upper-frame CIE Lab color continuity seeded from the top sky band,
     * 3) optional `mobilesam` upper-frame seed mask (when installed & requested), and
     * 4) foreground subject exclusion (`1 - subjectAlpha`).
     */
    suspend fun generateSkyOrFarBackgroundMask(
        bitmap: Bitmap,
        preferMobileSamUpperSeed: Boolean = false
    ): SubjectMaskOutput = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val subject = segmentSubjectFromBitmap(bitmap)
        val w = subject.width
        val h = subject.height
        val depthOut = runCatching { estimateDepthMapFromBitmap(bitmap) }.getOrNull()
        val depthResampled = depthOut?.let { resampleMaskBilinear(it.depthMask, it.width, it.height, w, h) }

        val samUpperMask = if (preferMobileSamUpperSeed) {
            val samRes = runCatching {
                tapSelectObjectFromBitmap(bitmap, positivePoints = listOf(0.5f to 0.10f, 0.25f to 0.12f, 0.75f to 0.12f))
            }.getOrNull()
            samRes?.takeIf { it.modelId == "mobilesam" }?.let { resampleMaskBilinear(it.alphaMask, it.width, it.height, w, h) }
        } else null

        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        try {
            small.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (small !== bitmap && !small.isRecycled) small.recycle()
        }

        // Seed average Lab color from non-subject pixels in top 18% of frame
        val topRows = max(1, (h * 0.18f).roundToInt())
        var sumL = 0f; var sumA = 0f; var sumB = 0f; var count = 0
        val tmpLab = FloatArray(3)
        for (y in 0 until topRows) {
            val off = y * w
            for (x in 0 until w) {
                val fg = subject.alphaMask[off + x]
                if (fg > 0.45f) continue
                val px = pixels[off + x]
                rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, tmpLab)
                sumL += tmpLab[0]; sumA += tmpLab[1]; sumB += tmpLab[2]; count++
            }
        }
        val seedL = if (count > 0) sumL / count else 78f
        val seedA = if (count > 0) sumA / count else -4f
        val seedB = if (count > 0) sumB / count else -18f

        val skyMask = FloatArray(w * h)
        for (y in 0 until h) {
            val ny = y.toFloat() / max(1, h - 1)
            val verticalPrior = (1f - smoothstep(0.32f, 0.88f, ny))
            val off = y * w
            for (x in 0 until w) {
                val i = off + x
                val bgWeight = (1f - subject.alphaMask[i]).coerceIn(0f, 1f)
                val px = pixels[i]
                rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, tmpLab)
                val dL = tmpLab[0] - seedL
                val dA = tmpLab[1] - seedA
                val dB = tmpLab[2] - seedB
                val distSq = dL * dL * 0.45f + dA * dA + dB * dB
                val colorContinuity = exp(-distSq / (2f * 24f * 24f))
                val baseScore = if (depthResampled != null) {
                    val farPlane = 1f - smoothstep(0.22f, 0.58f, depthResampled[i])
                    (farPlane * 0.58f + colorContinuity * 0.30f + verticalPrior * 0.12f)
                } else {
                    (colorContinuity * 0.62f + verticalPrior * 0.38f)
                }
                val fused = if (samUpperMask != null) {
                    (baseScore * 0.55f + samUpperMask[i] * 0.45f)
                } else baseScore
                skyMask[i] = (fused * bgWeight).coerceIn(0f, 1f)
            }
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        val label = if (depthOut != null) "Depth Anything V2 + Sky Continuity" else "Sky Color & Subject Fallback"
        val id = if (depthOut != null) depthOut.modelId else subject.modelId
        SubjectMaskOutput(skyMask, w, h, id, label, elapsedMs)
    }

    /**
     * Runs `mobilesam` tap-to-select when installed, otherwise falls back to a fast pure-Kotlin
     * bilateral CIE Lab color-region mask seeded around [positivePoints].
     */
    suspend fun tapSelectObjectFromBitmap(
        bitmap: Bitmap,
        positivePoints: List<Pair<Float, Float>>,
        negativePoints: List<Pair<Float, Float>> = emptyList()
    ): SubjectMaskOutput = withContext(Dispatchers.Default) {
        val startNs = System.nanoTime()
        val safePos = positivePoints.ifEmpty { listOf(0.5f to 0.5f) }
        val engine = localAiImageEngine
        val hasSam = runCatching {
            modelRepository.resolveModelForCapability(
                capability = LocalAiCapability.SMART_TAP_SELECT,
                perJobOverrideModelId = "mobilesam"
            )
        }.getOrNull()?.spec?.id == "mobilesam"

        if (hasSam && engine != null) {
            val tmpFile = File(context.cacheDir, "tap_sam_${UUID.randomUUID().toString().take(8)}.png")
            try {
                withContext(Dispatchers.IO) {
                    FileOutputStream(tmpFile).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                }
                val sam = engine.tapSelectMask(
                    photoUri = Uri.fromFile(tmpFile),
                    positivePoints = safePos,
                    negativePoints = negativePoints,
                    perJobOverrideModelId = "mobilesam"
                ).getOrNull()
                if (sam != null) {
                    return@withContext SubjectMaskOutput(
                        alphaMask = sam.alphaMask,
                        width = sam.maskWidth,
                        height = sam.maskHeight,
                        modelId = sam.modelId,
                        modelName = sam.modelName,
                        inferenceMs = sam.inferenceMs
                    )
                }
            } finally {
                tmpFile.delete()
            }
        }

        // Pure-Kotlin bilateral CIE Lab color-region fallback
        val maxEdge = 256
        val ratio = min(1f, maxEdge.toFloat() / max(bitmap.width, bitmap.height).coerceAtLeast(1))
        val mw = (bitmap.width * ratio).roundToInt().coerceAtLeast(16)
        val mh = (bitmap.height * ratio).roundToInt().coerceAtLeast(16)
        val scaled = Bitmap.createScaledBitmap(bitmap, mw, mh, true)
        val pixels = IntArray(mw * mh)
        try {
            scaled.getPixels(pixels, 0, mw, 0, 0, mw, mh)
        } finally {
            if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
        }
        val mask = FloatArray(mw * mh)
        val tmpLab = FloatArray(3)
        val posSeeds = safePos.map { (nx, ny) ->
            val sx = (nx.coerceIn(0f, 1f) * (mw - 1)).roundToInt()
            val sy = (ny.coerceIn(0f, 1f) * (mh - 1)).roundToInt()
            val px = pixels[sy * mw + sx]
            val lab = FloatArray(3)
            rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, lab)
            Triple(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f), lab)
        }
        val negSeeds = negativePoints.map { (nx, ny) ->
            val sx = (nx.coerceIn(0f, 1f) * (mw - 1)).roundToInt()
            val sy = (ny.coerceIn(0f, 1f) * (mh - 1)).roundToInt()
            val px = pixels[sy * mw + sx]
            val lab = FloatArray(3)
            rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, lab)
            Triple(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f), lab)
        }
        for (y in 0 until mh) {
            val ny = y.toFloat() / max(1, mh - 1)
            for (x in 0 until mw) {
                val nx = x.toFloat() / max(1, mw - 1)
                val px = pixels[y * mw + x]
                rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, tmpLab)
                var posScore = 0f
                for ((sx, sy, lab) in posSeeds) {
                    val dSpace = sqrt((nx - sx) * (nx - sx) + (ny - sy) * (ny - sy))
                    val dColor = sqrt(sq(tmpLab[0] - lab[0]) + sq(tmpLab[1] - lab[1]) + sq(tmpLab[2] - lab[2]))
                    val w = exp(-(dSpace * dSpace) / (2f * 0.24f * 0.24f)) * exp(-(dColor * dColor) / (2f * 26f * 26f))
                    if (w > posScore) posScore = w
                }
                var negScore = 0f
                for ((sx, sy, lab) in negSeeds) {
                    val dSpace = sqrt((nx - sx) * (nx - sx) + (ny - sy) * (ny - sy))
                    val dColor = sqrt(sq(tmpLab[0] - lab[0]) + sq(tmpLab[1] - lab[1]) + sq(tmpLab[2] - lab[2]))
                    val w = exp(-(dSpace * dSpace) / (2f * 0.18f * 0.18f)) * exp(-(dColor * dColor) / (2f * 22f * 22f))
                    if (w > negScore) negScore = w
                }
                mask[y * mw + x] = (posScore * (1f - negScore)).coerceIn(0f, 1f)
            }
        }
        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        SubjectMaskOutput(mask, mw, mh, "color_region_fallback", "Color-Region Fallback", elapsedMs)
    }

    private suspend fun resolveFirstAvailable(
        capability: LocalAiCapability,
        ids: List<String>
    ): ResolvedLocalModel? {
        for (id in ids) {
            val found = runCatching {
                modelRepository.resolveModelForCapability(capability, perJobOverrideModelId = id)
            }.getOrNull()
            if (found != null && found.spec.id == id && found.primaryFile.isFile) {
                return found
            }
        }
        return runCatching { modelRepository.resolveModelForCapability(capability) }.getOrNull()
    }

    private fun runSingleImageMaskSession(
        env: ai.onnxruntime.OrtEnvironment,
        session: OrtSession,
        source: Bitmap,
        spec: LocalAiModelSpec
    ): Triple<Int, Int, FloatArray> {
        val inputName = OnnxTensorNameResolver.resolveSingleImageInputName(session, spec.inputTensorHint)
        val outputName = OnnxTensorNameResolver.resolvePrimaryOutputName(session, roleHint = "spatial")
        val inputShape = (session.inputInfo[inputName]?.info as? TensorInfo)?.shape
        val (inH, inW, isNhwc) = resolveInputLayout(inputShape, spec.inputSize)
        val resized = Bitmap.createScaledBitmap(source, inW, inH, true)
        return try {
            val (mean, std) = when (spec.normalization) {
                LocalAiNormalization.ZERO_CENTERED_HALF -> floatArrayOf(0.5f, 0.5f, 0.5f) to floatArrayOf(0.5f, 0.5f, 0.5f)
                LocalAiNormalization.SIGNED_NEG_ONE_TO_ONE -> floatArrayOf(0.5f, 0.5f, 0.5f) to floatArrayOf(0.5f, 0.5f, 0.5f)
                LocalAiNormalization.ZERO_TO_ONE -> floatArrayOf(0f, 0f, 0f) to floatArrayOf(1f, 1f, 1f)
                else -> floatArrayOf(0.485f, 0.456f, 0.406f) to floatArrayOf(0.229f, 0.224f, 0.225f)
            }
            val data = bitmapToFloats(resized, isNhwc, mean, std)
            val shape = if (isNhwc) longArrayOf(1, inH.toLong(), inW.toLong(), 3)
            else longArrayOf(1, 3, inH.toLong(), inW.toLong())
            OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outTensor = OnnxTensorNameResolver.extractOutputTensor(result, outputName)
                    val fb = outTensor.floatBuffer
                    fb.rewind()
                    val floats = FloatArray(fb.remaining())
                    fb.get(floats)
                    val (oh, ow) = extractSpatialDims(outTensor.info.shape, inH, inW)
                    Triple(ow, oh, normalizeToUnitRange(floats, oh * ow))
                }
            }
        } finally {
            if (resized !== source && !resized.isRecycled) resized.recycle()
        }
    }

    private fun resolveInputLayout(shape: LongArray?, fallback: Int): Triple<Int, Int, Boolean> {
        if (shape == null || shape.size < 4) return Triple(fallback, fallback, false)
        val isNhwc = shape[3] == 3L && shape[1] != 3L
        val h = (if (isNhwc) shape[1] else shape[2]).toInt().takeIf { it > 0 } ?: fallback
        val w = (if (isNhwc) shape[2] else shape[3]).toInt().takeIf { it > 0 } ?: fallback
        return Triple(h, w, isNhwc)
    }

    private fun extractSpatialDims(shape: LongArray, fallbackH: Int, fallbackW: Int): Pair<Int, Int> = when (shape.size) {
        4 -> shape[2].toInt().coerceAtLeast(1) to shape[3].toInt().coerceAtLeast(1)
        3 -> shape[1].toInt().coerceAtLeast(1) to shape[2].toInt().coerceAtLeast(1)
        2 -> shape[0].toInt().coerceAtLeast(1) to shape[1].toInt().coerceAtLeast(1)
        else -> fallbackH to fallbackW
    }

    private fun bitmapToFloats(bmp: Bitmap, isNhwc: Boolean, mean: FloatArray, std: FloatArray): FloatArray {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = FloatArray(w * h * 3)
        val plane = w * h
        for (i in 0 until plane) {
            val c = px[i]
            val r = (((c ushr 16) and 0xFF) / 255f - mean[0]) / std[0]
            val g = (((c ushr 8) and 0xFF) / 255f - mean[1]) / std[1]
            val b = ((c and 0xFF) / 255f - mean[2]) / std[2]
            if (isNhwc) {
                val j = i * 3; out[j] = r; out[j + 1] = g; out[j + 2] = b
            } else {
                out[i] = r; out[plane + i] = g; out[plane * 2 + i] = b
            }
        }
        return out
    }

    private fun normalizeToUnitRange(raw: FloatArray, count: Int): FloatArray {
        val safeN = min(count, raw.size)
        if (safeN <= 0) return FloatArray(0)
        var mn = Float.POSITIVE_INFINITY; var mx = Float.NEGATIVE_INFINITY
        for (i in 0 until safeN) {
            val v = raw[i]
            if (v.isFinite()) { if (v < mn) mn = v; if (v > mx) mx = v }
        }
        val out = FloatArray(safeN)
        if (!mn.isFinite() || !mx.isFinite()) return out
        val needsSigmoid = mn < -0.05f || mx > 1.05f
        if (needsSigmoid) {
            var smn = 1f; var smx = 0f
            for (i in 0 until safeN) {
                val v = raw[i].takeIf { it.isFinite() } ?: mn
                val s = if (mx - mn > 8f) (1f / (1f + exp(-v.coerceIn(-20f, 20f)))) else ((v - mn) / max(1e-6f, mx - mn))
                out[i] = s; if (s < smn) smn = s; if (s > smx) smx = s
            }
            val span = smx - smn
            if (span > 1e-4f && span < 0.85f) {
                for (i in 0 until safeN) out[i] = ((out[i] - smn) / span).coerceIn(0f, 1f)
            }
        } else {
            val span = mx - mn
            if (span > 1e-5f) {
                for (i in 0 until safeN) out[i] = ((raw[i].coerceIn(mn, mx) - mn) / span).coerceIn(0f, 1f)
            }
        }
        return out
    }

    companion object {
        fun resampleMaskBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
            if (sw == dw && sh == dh && src.size >= sw * sh) return src.copyOf(sw * sh)
            if (sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0 || src.isEmpty()) return FloatArray(dw * dh)
            val out = FloatArray(dw * dh)
            val sxScale = (sw - 1).coerceAtLeast(0).toFloat() / max(1, dw - 1)
            val syScale = (sh - 1).coerceAtLeast(0).toFloat() / max(1, dh - 1)
            for (y in 0 until dh) {
                val sy = y * syScale; val y0 = sy.toInt().coerceIn(0, sh - 1); val y1 = min(y0 + 1, sh - 1); val fy = sy - y0
                for (x in 0 until dw) {
                    val sx = x * sxScale; val x0 = sx.toInt().coerceIn(0, sw - 1); val x1 = min(x0 + 1, sw - 1); val fx = sx - x0
                    val top = src[y0 * sw + x0] * (1f - fx) + src[y0 * sw + x1] * fx
                    val bot = src[y1 * sw + x0] * (1f - fx) + src[y1 * sw + x1] * fx
                    out[y * dw + x] = (top * (1f - fy) + bot * fy).coerceIn(0f, 1f)
                }
            }
            return out
        }

        private fun computeTransitionBand(mask: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
            val band = FloatArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var lo = 1f; var hi = 0f
                    val y0 = max(0, y - radius); val y1 = min(h - 1, y + radius)
                    val x0 = max(0, x - radius); val x1 = min(w - 1, x + radius)
                    for (yy in y0..y1) {
                        val row = yy * w
                        for (xx in x0..x1) {
                            val v = mask[row + xx]
                            if (v < lo) lo = v; if (v > hi) hi = v
                        }
                    }
                    band[y * w + x] = (hi - lo).coerceIn(0f, 1f)
                }
            }
            return band
        }

        private fun boxSmoothMask(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var sum = 0f; var cnt = 0
                    for (dy in -radius..radius) {
                        val yy = (y + dy).coerceIn(0, h - 1)
                        for (dx in -radius..radius) {
                            sum += src[yy * w + (x + dx).coerceIn(0, w - 1)]; cnt++
                        }
                    }
                    out[y * w + x] = sum / max(1, cnt)
                }
            }
            return out
        }

        private fun rgbToLab(r: Int, g: Int, b: Int, out: FloatArray) {
            fun lin(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
            val lr = lin(r / 255f); val lg = lin(g / 255f); val lb = lin(b / 255f)
            val x = (lr * 0.4124564f + lg * 0.3575761f + lb * 0.1804375f) / 0.95047f
            val y = (lr * 0.2126729f + lg * 0.7151522f + lb * 0.0721750f)
            val z = (lr * 0.0193339f + lg * 0.1191920f + lb * 0.9503041f) / 1.08883f
            fun f(t: Float) = if (t > 0.008856f) t.pow(1f / 3f) else (7.787f * t) + 16f / 116f
            val fx = f(x); val fy = f(y); val fz = f(z)
            out[0] = 116f * fy - 16f; out[1] = 500f * (fx - fy); out[2] = 200f * (fy - fz)
        }

        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / max(1e-5f, edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun sq(v: Float): Float = v * v
    }
}
