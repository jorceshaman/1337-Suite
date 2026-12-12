package com.danielsapps.suite1337.core.documents.scanner

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class DocumentScanFilter {
    ORIGINAL,
    MAGIC_COLOR,
    BLACK_AND_WHITE,
    GRAYSCALE,
    WARM_PAPER,
    WHITEBOARD
}

/**
 * Pure-Kotlin integral-image document enhancement filters handling uneven shadows, lighting
 * gradients, Sauvola adaptive binarization, warm paper tinting, and whiteboard marker boost
 * cleanly without OpenCV or native bloat.
 */
object DocumentImageFilters {

    fun applyFilter(
        argb: IntArray,
        width: Int,
        height: Int,
        filter: DocumentScanFilter
    ): IntArray {
        if (filter == DocumentScanFilter.ORIGINAL || width <= 0 || height <= 0 || argb.size < width * height) {
            return argb.copyOf()
        }
        val count = width * height
        val gray = IntArray(count)
        for (i in 0 until count) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            gray[i] = ((r * 77 + g * 150 + b * 29) ushr 8).coerceIn(0, 255)
        }

        val integral = buildIntegralImage(gray, width, height)
        val radius = max(12, min(width, height) / 14)
        val out = IntArray(count)

        when (filter) {
            DocumentScanFilter.ORIGINAL -> return argb.copyOf()
            DocumentScanFilter.BLACK_AND_WHITE -> {
                // True Sauvola adaptive thresholding using S1 (sum) & S2 (sum of squares):
                // T(x,y) = m(x,y) * (1 + k * (s(x,y) / R - 1)), preventing blank shaded-paper speckles.
                val integralSq = buildIntegralImageSq(gray, width, height)
                val k = 0.26
                val rDyn = 128.0
                for (y in 0 until height) {
                    val y0 = max(0, y - radius)
                    val y1 = min(height - 1, y + radius)
                    val row = y * width
                    for (x in 0 until width) {
                        val x0 = max(0, x - radius)
                        val x1 = min(width - 1, x + radius)
                        val area = ((x1 - x0 + 1) * (y1 - y0 + 1)).toDouble()
                        val sum = queryIntegral(integral, width, x0, y0, x1, y1).toDouble()
                        val sumSq = queryIntegral(integralSq, width, x0, y0, x1, y1).toDouble()
                        val mean = sum / area
                        val variance = max(0.0, (sumSq / area) - (mean * mean))
                        val stdDev = sqrt(variance)
                        val threshold = mean * (1.0 + k * ((stdDev / rDyn) - 1.0))
                        out[row + x] = if (gray[row + x].toDouble() < threshold) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                    }
                }
            }
            DocumentScanFilter.GRAYSCALE -> {
                for (y in 0 until height) {
                    val y0 = max(0, y - radius)
                    val y1 = min(height - 1, y + radius)
                    val row = y * width
                    for (x in 0 until width) {
                        val x0 = max(0, x - radius)
                        val x1 = min(width - 1, x + radius)
                        val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                        val localMean = (queryIntegral(integral, width, x0, y0, x1, y1).toFloat() / area)
                            .coerceAtLeast(16f)
                        val ratio = gray[row + x].toFloat() / localMean
                        val v = (((ratio - 0.50f) / 0.44f) * 255f).roundToInt().coerceIn(0, 255)
                        out[row + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                    }
                }
            }
            DocumentScanFilter.WARM_PAPER -> {
                // Soft sepia/cream reading paper preserving crisp ink with reduced blue glare.
                for (y in 0 until height) {
                    val y0 = max(0, y - radius)
                    val y1 = min(height - 1, y + radius)
                    val row = y * width
                    for (x in 0 until width) {
                        val x0 = max(0, x - radius)
                        val x1 = min(width - 1, x + radius)
                        val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                        val localMean = (queryIntegral(integral, width, x0, y0, x1, y1).toFloat() / area)
                            .coerceAtLeast(24f)
                        val px = argb[row + x]
                        val gain = (244f / localMean).coerceIn(0.8f, 2.8f)
                        val r = ((((px ushr 16) and 0xFF) * gain / 255f - 0.10f) / 0.85f).coerceIn(0f, 1f)
                        val g = ((((px ushr 8) and 0xFF) * gain / 255f - 0.10f) / 0.85f).coerceIn(0f, 1f)
                        val b = (((px and 0xFF) * gain / 255f - 0.10f) / 0.85f).coerceIn(0f, 1f)
                        val ri = (r * 250f).roundToInt().coerceIn(0, 255)
                        val gi = (g * 240f).roundToInt().coerceIn(0, 255)
                        val bi = (b * 214f).roundToInt().coerceIn(0, 255)
                        out[row + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                    }
                }
            }
            DocumentScanFilter.WHITEBOARD -> {
                // Suppress projector/glossy glare hotspots while keeping colored dry-erase strokes vivid.
                for (y in 0 until height) {
                    val y0 = max(0, y - radius)
                    val y1 = min(height - 1, y + radius)
                    val row = y * width
                    for (x in 0 until width) {
                        val x0 = max(0, x - radius)
                        val x1 = min(width - 1, x + radius)
                        val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                        val localMean = (queryIntegral(integral, width, x0, y0, x1, y1).toFloat() / area)
                            .coerceAtLeast(32f)
                        val px = argb[row + x]
                        val r0 = (px ushr 16) and 0xFF
                        val g0 = (px ushr 8) and 0xFF
                        val b0 = px and 0xFF
                        val maxC = max(r0, max(g0, b0))
                        val minC = min(r0, min(g0, b0))
                        val chroma = maxC - minC

                        val gain = (252f / localMean).coerceIn(0.75f, 3.0f)
                        val lumaRatio = gray[row + x].toFloat() / localMean
                        if (lumaRatio > 0.90f && chroma < 24) {
                            // Flatten glare hotspots & glossy board sheen to clean white
                            out[row + x] = 0xFFFFFFFF.toInt()
                        } else {
                            var ri = (((r0 * gain) / 255f - 0.08f) / 0.84f * 255f).roundToInt().coerceIn(0, 255)
                            var gi = (((g0 * gain) / 255f - 0.08f) / 0.84f * 255f).roundToInt().coerceIn(0, 255)
                            var bi = (((b0 * gain) / 255f - 0.08f) / 0.84f * 255f).roundToInt().coerceIn(0, 255)
                            if (chroma >= 18) {
                                // Vivid boost for red, blue, green, and purple whiteboard markers
                                val lum = ri * 0.299f + gi * 0.587f + bi * 0.114f
                                ri = (lum + (ri - lum) * 1.55f).roundToInt().coerceIn(0, 255)
                                gi = (lum + (gi - lum) * 1.55f).roundToInt().coerceIn(0, 255)
                                bi = (lum + (bi - lum) * 1.55f).roundToInt().coerceIn(0, 255)
                            }
                            out[row + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                        }
                    }
                }
            }
            DocumentScanFilter.MAGIC_COLOR -> {
                for (y in 0 until height) {
                    val y0 = max(0, y - radius)
                    val y1 = min(height - 1, y + radius)
                    val row = y * width
                    for (x in 0 until width) {
                        val x0 = max(0, x - radius)
                        val x1 = min(width - 1, x + radius)
                        val area = (x1 - x0 + 1) * (y1 - y0 + 1)
                        val localMean = (queryIntegral(integral, width, x0, y0, x1, y1).toFloat() / area)
                            .coerceAtLeast(24f)
                        val px = argb[row + x]
                        val r0 = (px ushr 16) and 0xFF
                        val g0 = (px ushr 8) and 0xFF
                        val b0 = px and 0xFF

                        val gain = (248f / localMean).coerceIn(0.8f, 3.2f)
                        val r = r0 * gain
                        val g = g0 * gain
                        val b = b0 * gain

                        fun boost(c: Float): Int {
                            val norm = (c / 255f).coerceIn(0f, 1.3f)
                            val stretched = ((norm - 0.14f) / 0.80f).coerceIn(0f, 1f)
                            return (stretched * 255f).roundToInt().coerceIn(0, 255)
                        }

                        var ri = boost(r)
                        var gi = boost(g)
                        var bi = boost(b)

                        val luma = (ri * 0.299f + gi * 0.587f + bi * 0.114f)
                        if (luma < 235f) {
                            ri = (luma + (ri - luma) * 1.25f).roundToInt().coerceIn(0, 255)
                            gi = (luma + (gi - luma) * 1.25f).roundToInt().coerceIn(0, 255)
                            bi = (luma + (bi - luma) * 1.25f).roundToInt().coerceIn(0, 255)
                        }
                        out[row + x] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                    }
                }
            }
        }
        return out
    }

    private fun buildIntegralImage(gray: IntArray, width: Int, height: Int): LongArray {
        val stride = width + 1
        val integral = LongArray((height + 1) * stride)
        for (y in 1..height) {
            var rowSum = 0L
            val srcRow = (y - 1) * width
            val dstRow = y * stride
            val prevRow = (y - 1) * stride
            for (x in 1..width) {
                rowSum += gray[srcRow + x - 1]
                integral[dstRow + x] = integral[prevRow + x] + rowSum
            }
        }
        return integral
    }

    private fun buildIntegralImageSq(gray: IntArray, width: Int, height: Int): LongArray {
        val stride = width + 1
        val integral = LongArray((height + 1) * stride)
        for (y in 1..height) {
            var rowSum = 0L
            val srcRow = (y - 1) * width
            val dstRow = y * stride
            val prevRow = (y - 1) * stride
            for (x in 1..width) {
                val g = gray[srcRow + x - 1].toLong()
                rowSum += g * g
                integral[dstRow + x] = integral[prevRow + x] + rowSum
            }
        }
        return integral
    }

    private fun queryIntegral(integral: LongArray, width: Int, x0: Int, y0: Int, x1: Int, y1: Int): Long {
        val stride = width + 1
        return integral[(y1 + 1) * stride + (x1 + 1)] -
            integral[y0 * stride + (x1 + 1)] -
            integral[(y1 + 1) * stride + x0] +
            integral[y0 * stride + x0]
    }
}
