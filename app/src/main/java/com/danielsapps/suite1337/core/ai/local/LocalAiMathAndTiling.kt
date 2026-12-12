package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.core.security.Hashing
import java.io.File
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MaskCropRegion(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val featherPx: Int
) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
}

data class TileWindow(
    val srcX: Int,
    val srcY: Int,
    val srcW: Int,
    val srcH: Int,
    val overlapLeft: Int,
    val overlapTop: Int,
    val overlapRight: Int,
    val overlapBottom: Int
)

data class ScoredTag(
    val tag: String,
    val confidence: Float
)

/**
 * Aspect-preserving ResizeLongestSide + right/bottom zero-padding geometry for MobileSAM / SAM.
 */
data class SamLetterboxGeometry(
    val originalWidth: Int,
    val originalHeight: Int,
    val targetSize: Int,
    val resizedWidth: Int,
    val resizedHeight: Int
) {
    fun mapNormalizedPoint(nx: Float, ny: Float): Pair<Float, Float> {
        val x = nx.coerceIn(0f, 1f) * resizedWidth.toFloat()
        val y = ny.coerceIn(0f, 1f) * resizedHeight.toFloat()
        return x to y
    }

    /**
     * When the SAM decoder emits a square mask (e.g. 256×256) matching the padded square input,
     * slices out the valid top-left unpadded region corresponding to the original image aspect ratio.
     */
    fun cropValidMask(maskW: Int, maskH: Int, probs: FloatArray): Triple<Int, Int, FloatArray> {
        if (maskW <= 0 || maskH <= 0 || probs.size < maskW * maskH) {
            return Triple(maskW, maskH, probs)
        }
        // The padded decoder output is always square. A non-square mask already has the original
        // aspect ratio (decoder cropped/upsampled it), so it must be returned as-is. A square mask
        // is cropped even for near-square images (e.g. 1040x1000) to avoid ~4% stretching.
        if (maskW != maskH) {
            return Triple(maskW, maskH, probs)
        }
        val validW = (maskW * (resizedWidth.toFloat() / targetSize.coerceAtLeast(1).toFloat()))
            .roundToInt()
            .coerceIn(1, maskW)
        val validH = (maskH * (resizedHeight.toFloat() / targetSize.coerceAtLeast(1).toFloat()))
            .roundToInt()
            .coerceIn(1, maskH)
        if (validW == maskW && validH == maskH) {
            return Triple(maskW, maskH, probs)
        }
        val cropped = FloatArray(validW * validH)
        for (y in 0 until validH) {
            System.arraycopy(probs, y * maskW, cropped, y * validW, validW)
        }
        return Triple(validW, validH, cropped)
    }
}

/**
 * Pure JVM-testable mathematical & spatial utilities for memory-safe ONNX image pipelines:
 * - Padded 512x512 crop-around-mask bounding & feather blending for Magic Eraser inpainting
 * - Overlapping 256x256 tile grids & raised-cosine feather blending for Super-Res & Face Restoration
 * - Separable alpha mask expand/shrink & feather refinement for real-time Background Cutout tuning
 * - MobileCLIP2-S0 cosine dot-product top-K scoring & WD-ViT-Tagger-v3 sigmoid decoding
 * - PaddleOCR Mobile CTC greedy text decoding & SHA-256 verification
 */
object LocalAiMathAndTiling {

    /**
     * Computes a padded crop region centered around the user's brush or tap-select mask so
     * inpainting models (`LaMa-Dilated` / `MI-GAN`) operate on a bounded 512x512 crop and
     * never load full 12MP–50MP tensors into heap memory.
     */
    fun computePaddedMaskCrop(
        imageWidth: Int,
        imageHeight: Int,
        maskLeft: Int,
        maskTop: Int,
        maskRight: Int,
        maskBottom: Int,
        paddingRatio: Float = 0.45f,
        minCropSize: Int = 512
    ): MaskCropRegion {
        require(imageWidth > 0 && imageHeight > 0) { "Image dimensions must be positive." }
        val clampedL = maskLeft.coerceIn(0, imageWidth - 1)
        val clampedT = maskTop.coerceIn(0, imageHeight - 1)
        val clampedR = maskRight.coerceIn(clampedL + 1, imageWidth)
        val clampedB = maskBottom.coerceIn(clampedT + 1, imageHeight)

        val maskW = clampedR - clampedL
        val maskH = clampedB - clampedT
        val pad = max(
            (max(maskW, maskH) * paddingRatio).roundToInt(),
            64
        )
        val desiredSide = max(
            minCropSize,
            max(maskW, maskH) + pad * 2
        )

        val cropW = min(imageWidth, desiredSide)
        val cropH = min(imageHeight, desiredSide)

        val centerX = (clampedL + clampedR) / 2
        val centerY = (clampedT + clampedB) / 2

        val left = (centerX - cropW / 2).coerceIn(0, imageWidth - cropW)
        val top = (centerY - cropH / 2).coerceIn(0, imageHeight - cropH)
        val featherPx = (min(cropW, cropH) * 0.05f).roundToInt().coerceIn(8, 36)

        return MaskCropRegion(
            left = left,
            top = top,
            width = cropW,
            height = cropH,
            featherPx = featherPx
        )
    }

    /**
     * Computes a smooth blend alpha in `[0, 1]` combining the dilated/feathered mask alpha with
     * a raised-cosine border fade so the inpainted crop blends seamlessly back into the original photo.
     */
    fun computeCropFeatherAlpha(
        localX: Int,
        localY: Int,
        cropWidth: Int,
        cropHeight: Int,
        featherPx: Int,
        maskAlpha: Float
    ): Float {
        if (maskAlpha <= 0f) return 0f
        val safeFeather = featherPx.coerceAtLeast(1)
        val edgeDist = min(
            min(localX, cropWidth - 1 - localX),
            min(localY, cropHeight - 1 - localY)
        )
        val borderWeight = if (edgeDist >= safeFeather) {
            1f
        } else {
            val t = (edgeDist.toFloat() / safeFeather.toFloat()).coerceIn(0f, 1f)
            (0.5f - 0.5f * cos(t * PI)).toFloat()
        }
        return (maskAlpha.coerceIn(0f, 1f) * borderWeight).coerceIn(0f, 1f)
    }

    /**
     * Generates an exhaustive grid of overlapping square tiles (default 256x256 with 32px overlap)
     * covering the entire source image without exceeding mobile RAM limits.
     */
    fun computeOverlappingTiles(
        imageWidth: Int,
        imageHeight: Int,
        tileSize: Int = 256,
        overlap: Int = 32
    ): List<TileWindow> {
        require(imageWidth > 0 && imageHeight > 0) { "Image dimensions must be positive." }
        require(tileSize > overlap * 2 && overlap >= 0) { "Tile size must exceed 2 * overlap." }

        val stride = tileSize - overlap
        val xStarts = buildAxisStarts(imageWidth, tileSize, stride)
        val yStarts = buildAxisStarts(imageHeight, tileSize, stride)

        val windows = ArrayList<TileWindow>(xStarts.size * yStarts.size)
        for (yi in yStarts.indices) {
            val y = yStarts[yi]
            val h = min(tileSize, imageHeight - y)
            val overlapTop = if (yi == 0) 0 else min(overlap, (yStarts[yi - 1] + min(tileSize, imageHeight - yStarts[yi - 1])) - y).coerceAtLeast(0)
            val overlapBottom = if (yi == yStarts.lastIndex) 0 else min(overlap, (y + h) - yStarts[yi + 1]).coerceAtLeast(0)

            for (xi in xStarts.indices) {
                val x = xStarts[xi]
                val w = min(tileSize, imageWidth - x)
                val overlapLeft = if (xi == 0) 0 else min(overlap, (xStarts[xi - 1] + min(tileSize, imageWidth - xStarts[xi - 1])) - x).coerceAtLeast(0)
                val overlapRight = if (xi == xStarts.lastIndex) 0 else min(overlap, (x + w) - xStarts[xi + 1]).coerceAtLeast(0)

                windows += TileWindow(
                    srcX = x,
                    srcY = y,
                    srcW = w,
                    srcH = h,
                    overlapLeft = overlapLeft,
                    overlapTop = overlapTop,
                    overlapRight = overlapRight,
                    overlapBottom = overlapBottom
                )
            }
        }
        return windows
    }

    private fun buildAxisStarts(length: Int, tileSize: Int, stride: Int): List<Int> {
        if (length <= tileSize) return listOf(0)
        val starts = mutableListOf<Int>()
        var pos = 0
        while (pos + tileSize < length) {
            starts += pos
            pos += stride
        }
        val finalStart = (length - tileSize).coerceAtLeast(0)
        if (starts.isEmpty() || starts.last() != finalStart) {
            starts += finalStart
        }
        return starts
    }

    /**
     * Raised-cosine 2D feathering weight for seamless blending of overlapping super-resolution
     * or face-restoration tiles.
     */
    fun computeTileFeatherWeight(
        localX: Int,
        localY: Int,
        tileW: Int,
        tileH: Int,
        overlapLeft: Int,
        overlapTop: Int,
        overlapRight: Int,
        overlapBottom: Int
    ): Float {
        val wx = axisWeight(localX, tileW, overlapLeft, overlapRight)
        val wy = axisWeight(localY, tileH, overlapTop, overlapBottom)
        return (wx * wy).coerceIn(0.001f, 1.0f)
    }

    private fun axisWeight(pos: Int, size: Int, overlapStart: Int, overlapEnd: Int): Float {
        var w = 1f
        if (overlapStart > 0 && pos < overlapStart) {
            val t = ((pos + 0.5f) / overlapStart.toFloat()).coerceIn(0f, 1f)
            w *= (0.5f - 0.5f * cos(t * PI)).toFloat()
        }
        val distFromEnd = size - 1 - pos
        if (overlapEnd > 0 && distFromEnd < overlapEnd) {
            val t = ((distFromEnd + 0.5f) / overlapEnd.toFloat()).coerceIn(0f, 1f)
            w *= (0.5f - 0.5f * cos(t * PI)).toFloat()
        }
        return w
    }

    /**
     * Applies separable morphological expand/shrink (dilate if > 0, erode if < 0) followed by
     * separable box-blur feathering on a normalized `[0, 1]` alpha mask.
     */
    fun refineAlphaMask(
        alpha: FloatArray,
        width: Int,
        height: Int,
        expandShrinkPx: Int,
        featherPx: Int
    ): FloatArray {
        require(alpha.size == width * height) { "Alpha array size must equal width * height." }
        var current = alpha.copyOf()

        val morphRadius = abs(expandShrinkPx).coerceAtMost(24)
        if (morphRadius > 0) {
            val dilate = expandShrinkPx > 0
            current = separableMorphology(current, width, height, morphRadius, dilate)
        }

        val blurRadius = featherPx.coerceIn(0, 24)
        if (blurRadius > 0) {
            current = separableBoxBlur(current, width, height, blurRadius)
        }

        return current
    }

    private fun separableMorphology(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        dilate: Boolean
    ): FloatArray {
        val temp = FloatArray(src.size)
        // Horizontal pass
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                var best = src[rowOffset + x]
                val x0 = max(0, x - radius)
                val x1 = min(width - 1, x + radius)
                for (kx in x0..x1) {
                    val v = src[rowOffset + kx]
                    best = if (dilate) max(best, v) else min(best, v)
                }
                temp[rowOffset + x] = best
            }
        }
        // Vertical pass
        val out = FloatArray(src.size)
        for (y in 0 until height) {
            val y0 = max(0, y - radius)
            val y1 = min(height - 1, y + radius)
            val rowOffset = y * width
            for (x in 0 until width) {
                var best = temp[rowOffset + x]
                for (ky in y0..y1) {
                    val v = temp[ky * width + x]
                    best = if (dilate) max(best, v) else min(best, v)
                }
                out[rowOffset + x] = best
            }
        }
        return out
    }

    private fun separableBoxBlur(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int
    ): FloatArray {
        val temp = FloatArray(src.size)
        for (y in 0 until height) {
            val rowOffset = y * width
            var sum = 0f
            var count = 0
            for (kx in 0..min(width - 1, radius)) {
                sum += src[rowOffset + kx]
                count++
            }
            for (x in 0 until width) {
                temp[rowOffset + x] = sum / count.coerceAtLeast(1)
                val removeIdx = x - radius
                if (removeIdx >= 0) {
                    sum -= src[rowOffset + removeIdx]
                    count--
                }
                val addIdx = x + radius + 1
                if (addIdx < width) {
                    sum += src[rowOffset + addIdx]
                    count++
                }
            }
        }
        val out = FloatArray(src.size)
        for (x in 0 until width) {
            var sum = 0f
            var count = 0
            for (ky in 0..min(height - 1, radius)) {
                sum += temp[ky * width + x]
                count++
            }
            for (y in 0 until height) {
                out[y * width + x] = (sum / count.coerceAtLeast(1)).coerceIn(0f, 1f)
                val removeIdx = y - radius
                if (removeIdx >= 0) {
                    sum -= temp[removeIdx * width + x]
                    count--
                }
                val addIdx = y + radius + 1
                if (addIdx < height) {
                    sum += temp[addIdx * width + x]
                    count++
                }
            }
        }
        return out
    }

    /**
     * Scores an L2-normalized MobileCLIP2-S0 image embedding against a flat `[numTags * dim]`
     * precomputed text embedding table via cosine dot-product, returning the top-K semantic tags.
     */
    fun scoreClipEmbeddings(
        imageEmbedding: FloatArray,
        tagEmbeddings: FloatArray,
        tagLabels: List<String>,
        embeddingDim: Int,
        topK: Int = 10,
        minCosineSimilarity: Float = 0.21f
    ): List<ScoredTag> {
        if (embeddingDim <= 0 || imageEmbedding.size < embeddingDim || tagLabels.isEmpty()) {
            return emptyList()
        }
        val numTags = min(tagLabels.size, tagEmbeddings.size / embeddingDim)
        if (numTags <= 0) return emptyList()

        // L2-normalize image vector
        var imgNormSq = 0.0
        for (d in 0 until embeddingDim) {
            val v = imageEmbedding[d].toDouble()
            imgNormSq += v * v
        }
        val imgNorm = sqrt(imgNormSq).takeIf { it > 1e-8 } ?: return emptyList()
        val normImg = FloatArray(embeddingDim) { d -> (imageEmbedding[d] / imgNorm).toFloat() }

        val scored = ArrayList<Pair<Float, ScoredTag>>(numTags)
        for (i in 0 until numTags) {
            val base = i * embeddingDim
            var dot = 0.0
            var tagNormSq = 0.0
            for (d in 0 until embeddingDim) {
                val tv = tagEmbeddings[base + d].toDouble()
                dot += normImg[d] * tv
                tagNormSq += tv * tv
            }
            val tagNorm = sqrt(tagNormSq)
            if (tagNorm <= 1e-8) continue
            val cosine = (dot / tagNorm).toFloat()
            if (cosine >= minCosineSimilarity) {
                // Map CLIP cosine similarity smoothly into intuitive (0, 1) confidence while preserving rank order
                val confidence = sigmoid((cosine - 0.22f) * 10.0f).coerceIn(0.01f, 0.9999f)
                val label = normalizeTagLabel(tagLabels[i])
                if (label.isNotBlank()) {
                    scored += cosine to ScoredTag(tag = label, confidence = confidence)
                }
            }
        }

        return scored
            .sortedByDescending { it.first }
            .map { it.second }
            .distinctBy { it.tag.lowercase() }
            .take(topK)
    }

    /**
     * Decodes multi-label logits (or probabilities) from `WD-ViT-Tagger-v3` into clean searchable
     * semantic tags sorted by descending confidence.
     */
    fun decodeWdVitLogits(
        outputs: FloatArray,
        tagLabels: List<String>,
        threshold: Float = 0.35f,
        topK: Int = 18,
        outputsAreProbabilities: Boolean = false
    ): List<ScoredTag> {
        val count = min(outputs.size, tagLabels.size)
        if (count <= 0) return emptyList()
        val scored = ArrayList<ScoredTag>()
        for (i in 0 until count) {
            val prob = if (outputsAreProbabilities) {
                outputs[i].coerceIn(0f, 1f)
            } else {
                sigmoid(outputs[i])
            }
            if (prob >= threshold) {
                val clean = normalizeTagLabel(tagLabels[i])
                if (clean.isNotBlank() && clean !in RATING_META_TAGS) {
                    scored += ScoredTag(tag = clean, confidence = prob)
                }
            }
        }
        return scored
            .sortedByDescending { it.confidence }
            .distinctBy { it.tag.lowercase() }
            .take(topK)
    }

    /**
     * Greedy CTC decoder for PaddleOCR Mobile recognition outputs `[timeSteps * numClasses]`.
     * Index 0 is treated as the CTC blank token.
     */
    fun decodeCtcGreedyText(
        logits: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        charset: List<String>
    ): Pair<String, Float> {
        if (timeSteps <= 0 || numClasses <= 1 || logits.size < timeSteps * numClasses) {
            return "" to 0f
        }
        val sb = StringBuilder()
        var prevIdx = 0
        var probSum = 0f
        var tokenCount = 0

        for (t in 0 until timeSteps) {
            val offset = t * numClasses
            var bestIdx = 0
            var bestVal = logits[offset]
            for (c in 1 until numClasses) {
                val v = logits[offset + c]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx) {
                val charIdx = bestIdx - 1
                if (charIdx in charset.indices) {
                    sb.append(charset[charIdx])
                    probSum += bestVal.coerceIn(0f, 1f)
                    tokenCount++
                }
            }
            prevIdx = bestIdx
        }

        val confidence = if (tokenCount > 0) (probSum / tokenCount).coerceIn(0f, 1f) else 0f
        return sb.toString().trim() to confidence
    }

    fun normalizeTagLabel(raw: String): String {
        return raw.trim()
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
    }

    fun sigmoid(x: Float): Float {
        val clamped = x.coerceIn(-40f, 40f).toDouble()
        return (1.0 / (1.0 + exp(-clamped))).toFloat()
    }

    fun sha256Hex(bytes: ByteArray): String = Hashing.sha256Hex(bytes)

    fun sha256Hex(file: File): String = Hashing.sha256Hex(file)

    fun sha256Hex(inputStream: InputStream): String = Hashing.sha256Hex(inputStream)

    /**
     * Converts IEEE-754 half-precision (FP16) bits stored in little-endian pairs to Float.
     */
    fun halfToFloat(bits: Int): Float {
        val sign = (bits and 0x8000) shl 16
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x03FF
        return when (exp) {
            0 -> {
                if (mant == 0) {
                    Float.fromBits(sign)
                } else {
                    var m = mant
                    var e = -14
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x03FF
                    val floatBits = sign or ((e + 127) shl 23) or (m shl 13)
                    Float.fromBits(floatBits)
                }
            }
            31 -> {
                val floatBits = sign or 0x7F800000 or (mant shl 13)
                Float.fromBits(floatBits)
            }
            else -> {
                val floatBits = sign or ((exp + 112) shl 23) or (mant shl 13)
                Float.fromBits(floatBits)
            }
        }
    }

    /**
     * Converts a 32-bit IEEE-754 [Float] to IEEE-754 half-precision (FP16) 16-bit representation.
     */
    fun floatToHalf(value: Float): Short {
        val bits = value.toBits()
        val sign = (bits ushr 16) and 0x8000
        var mantissa = bits and 0x007FFFFF
        val exp = ((bits ushr 23) and 0xFF) - 127 + 15

        return when {
            ((bits ushr 23) and 0xFF) == 0xFF -> {
                // NaN or Inf
                if (mantissa != 0) {
                    (sign or 0x7E00 or (mantissa ushr 13)).toShort()
                } else {
                    (sign or 0x7C00).toShort()
                }
            }
            exp <= 0 -> {
                if (exp < -10) {
                    sign.toShort()
                } else {
                    mantissa = (mantissa or 0x00800000) ushr (1 - exp)
                    val rounded = (mantissa + 0x00001000) ushr 13
                    (sign or rounded).toShort()
                }
            }
            exp >= 31 -> {
                (sign or 0x7C00).toShort()
            }
            else -> {
                val rounded = mantissa + 0x00001000
                if ((rounded and 0x00800000) != 0) {
                    val nextExp = exp + 1
                    if (nextExp >= 31) {
                        (sign or 0x7C00).toShort()
                    } else {
                        (sign or (nextExp shl 10)).toShort()
                    }
                } else {
                    (sign or (exp shl 10) or (rounded ushr 13)).toShort()
                }
            }
        }
    }

    /**
     * Edge-pads RGB foreground colors outward into transparent pixels (`alpha < 16`) across
     * [iterations] 8-connected neighbor dilation passes, returning `(opaqueEdgePaddedRgb, straightAlphaBytes)`.
     * Prevents dark/black halos when super-resolving transparent cutouts or PNGs.
     */
    fun bleedForegroundColorsIntoTransparent(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        iterations: Int = 12
    ): Pair<IntArray, ByteArray> {
        require(width > 0 && height > 0 && argbPixels.size == width * height) {
            "Pixel array size must match ${width}x${height}."
        }
        val total = width * height
        val rgbOut = IntArray(total)
        val alphaBytes = ByteArray(total)
        var seeded = BooleanArray(total)

        var sumR = 0L
        var sumG = 0L
        var sumB = 0L
        var fgCount = 0L

        for (i in 0 until total) {
            val px = argbPixels[i]
            val a = (px ushr 24) and 0xFF
            alphaBytes[i] = a.toByte()
            if (a >= 16) {
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                rgbOut[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                seeded[i] = true
                sumR += r
                sumG += g
                sumB += b
                fgCount++
            }
        }

        if (fgCount == 0L || fgCount == total.toLong()) {
            if (fgCount == 0L) {
                rgbOut.fill(0xFFFFFFFF.toInt())
            }
            return rgbOut to alphaBytes
        }

        val fallbackColor = (0xFF shl 24) or
            (((sumR / fgCount).toInt() and 0xFF) shl 16) or
            (((sumG / fgCount).toInt() and 0xFF) shl 8) or
            ((sumB / fgCount).toInt() and 0xFF)

        var nextRgb = rgbOut.copyOf()
        var nextSeeded = seeded.copyOf()
        val safeIterations = iterations.coerceIn(1, 32)

        for (iter in 0 until safeIterations) {
            var changedAny = false
            for (y in 0 until height) {
                val rowOff = y * width
                for (x in 0 until width) {
                    val idx = rowOff + x
                    if (seeded[idx]) continue

                    var accR = 0
                    var accG = 0
                    var accB = 0
                    var nCount = 0

                    val y0 = max(0, y - 1)
                    val y1 = min(height - 1, y + 1)
                    val x0 = max(0, x - 1)
                    val x1 = min(width - 1, x + 1)
                    for (ny in y0..y1) {
                        val nRow = ny * width
                        for (nx in x0..x1) {
                            val nIdx = nRow + nx
                            if (seeded[nIdx]) {
                                val npx = rgbOut[nIdx]
                                accR += (npx ushr 16) and 0xFF
                                accG += (npx ushr 8) and 0xFF
                                accB += npx and 0xFF
                                nCount++
                            }
                        }
                    }

                    if (nCount > 0) {
                        val r = accR / nCount
                        val g = accG / nCount
                        val b = accB / nCount
                        nextRgb[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                        nextSeeded[idx] = true
                        changedAny = true
                    }
                }
            }
            System.arraycopy(nextRgb, 0, rgbOut, 0, total)
            System.arraycopy(nextSeeded, 0, seeded, 0, total)
            if (!changedAny) break
        }

        for (i in 0 until total) {
            if (!seeded[i]) {
                rgbOut[i] = fallbackColor
            }
        }

        return rgbOut to alphaBytes
    }

    fun computeSamLetterbox(
        originalWidth: Int,
        originalHeight: Int,
        targetSize: Int = 1024
    ): SamLetterboxGeometry {
        val safeW = originalWidth.coerceAtLeast(1)
        val safeH = originalHeight.coerceAtLeast(1)
        val safeTarget = targetSize.coerceAtLeast(64)
        val scale = safeTarget.toFloat() / max(safeW, safeH).toFloat()
        val resizedW = (safeW * scale).roundToInt().coerceIn(1, safeTarget)
        val resizedH = (safeH * scale).roundToInt().coerceIn(1, safeTarget)
        return SamLetterboxGeometry(
            originalWidth = safeW,
            originalHeight = safeH,
            targetSize = safeTarget,
            resizedWidth = resizedW,
            resizedHeight = resizedH
        )
    }

    fun computeTileGridCount(imageWidth: Int, imageHeight: Int, tileSize: Int = 256, overlap: Int = 32): Int {
        val stride = (tileSize - overlap).coerceAtLeast(1)
        val cols = if (imageWidth <= tileSize) 1 else ceil((imageWidth - tileSize).toDouble() / stride).toInt() + 1
        val rows = if (imageHeight <= tileSize) 1 else ceil((imageHeight - tileSize).toDouble() / stride).toInt() + 1
        return cols * rows
    }

    /**
     * Normalizes valid ARGB pixels (`validW x validH`) into a `targetW x targetH x 3` float tensor
     * while leaving right/bottom letterbox padding strictly at `0f` (matching reference MobileSAM).
     */
    fun normalizeLetterboxRgbPixels(
        pixels: IntArray,
        validW: Int,
        validH: Int,
        targetW: Int,
        targetH: Int,
        isNhwc: Boolean,
        bgrOrder: Boolean,
        mean: FloatArray,
        std: FloatArray
    ): FloatArray {
        val cw = validW.coerceIn(0, targetW)
        val ch = validH.coerceIn(0, targetH)
        val plane = targetW * targetH
        val out = FloatArray(plane * 3)
        for (y in 0 until ch) {
            val srcRow = y * validW
            val dstRow = y * targetW
            for (x in 0 until cw) {
                val p = pixels[srcRow + x]
                val r = (((p ushr 16) and 0xFF) / 255f - mean[0]) / std[0]
                val g = (((p ushr 8) and 0xFF) / 255f - mean[1]) / std[1]
                val b = ((p and 0xFF) / 255f - mean[2]) / std[2]
                val pixIdx = dstRow + x
                if (isNhwc) {
                    val base = pixIdx * 3
                    if (bgrOrder) {
                        out[base] = b; out[base + 1] = g; out[base + 2] = r
                    } else {
                        out[base] = r; out[base + 1] = g; out[base + 2] = b
                    }
                } else {
                    if (bgrOrder) {
                        out[pixIdx] = b; out[plane + pixIdx] = g; out[plane * 2 + pixIdx] = r
                    } else {
                        out[pixIdx] = r; out[plane + pixIdx] = g; out[plane * 2 + pixIdx] = b
                    }
                }
            }
        }
        return out
    }

    private val RATING_META_TAGS = setOf("general", "sensitive", "questionable", "explicit")
}
