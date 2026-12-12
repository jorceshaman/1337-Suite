package com.danielsapps.suite1337.core.pdf.scanner.cleanup

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Optional CamScanner / Adobe Scan Pro cleanup toggles applied non-destructively prior to the
 * final page filter preset.
 */
data class DocumentCleanupOptions(
    val removeShadowsAndGlare: Boolean = false,
    val suppressBleedThrough: Boolean = false,
    val removeScreenMoire: Boolean = false
) {
    val hasAnyActive: Boolean
        get() = removeShadowsAndGlare || suppressBleedThrough || removeScreenMoire
}

/**
 * Pure-Kotlin illumination division, thin-paper bleed-through suppression, and anisotropic LCD
 * screen-moiré de-patterning engine. Operates strictly on ARGB `IntArray` buffers so both Android
 * production rendering and host-JVM unit tests run identical math.
 */
object DocumentIlluminationAndMoireProcessor {

    fun process(
        argb: IntArray,
        width: Int,
        height: Int,
        options: DocumentCleanupOptions
    ): IntArray {
        if (!options.hasAnyActive || width < 8 || height < 8 || argb.size < width * height) {
            return argb.copyOf()
        }
        var current = argb.copyOf()
        if (options.removeScreenMoire) {
            current = removeScreenMoire(current, width, height)
        }
        if (options.removeShadowsAndGlare) {
            current = removeShadowsAndGlare(current, width, height)
        }
        if (options.suppressBleedThrough) {
            current = suppressThinPaperBleedThrough(current, width, height)
        }
        return current
    }

    /**
     * Removes uneven shadows and specular glare hotspots via downsampled morphological dilation
     * (local paper-envelope background `B(x, y)`) followed by per-channel illumination division.
     */
    fun removeShadowsAndGlare(
        argb: IntArray,
        width: Int,
        height: Int,
        targetPaperLevel: Float = 248f
    ): IntArray {
        val (bgR, bgG, bgB) = estimatePaperBackgroundRgb(argb, width, height)
        val out = IntArray(width * height)
        for (i in 0 until width * height) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val br = bgR[i].coerceAtLeast(36f)
            val bg = bgG[i].coerceAtLeast(36f)
            val bb = bgB[i].coerceAtLeast(36f)

            var nr = (r / br) * targetPaperLevel
            var ng = (g / bg) * targetPaperLevel
            var nb = (b / bb) * targetPaperLevel

            // Soft-compress specular glare hotspots above 245 toward neutral paper white
            val maxC = max(nr, max(ng, nb))
            val minC = min(nr, min(ng, nb))
            if (maxC > 240f && (maxC - minC) < 22f) {
                nr = nr * 0.25f + 252f * 0.75f
                ng = ng * 0.25f + 252f * 0.75f
                nb = nb * 0.25f + 252f * 0.75f
            }
            out[i] = (0xFF shl 24) or
                (nr.roundToInt().coerceIn(0, 255) shl 16) or
                (ng.roundToInt().coerceIn(0, 255) shl 8) or
                nb.roundToInt().coerceIn(0, 255)
        }
        return out
    }

    /**
     * Suppresses faint reverse-side bleed-through ink showing through thin double-sided paper
     * while sharpening high-contrast foreground typography.
     *
     * Uses normalized reflectance `rho = luma / B_luma`: pixels with `rho >= 0.62` (typical ghost
     * reverse ink in `0.62..0.90`) are smoothly pushed up to the clean paper floor, whereas dark
     * foreground text (`rho < 0.52`) is deepened to improve legibility & OCR confidence.
     */
    fun suppressThinPaperBleedThrough(
        argb: IntArray,
        width: Int,
        height: Int,
        paperFloorRho: Float = 0.62f,
        foregroundInkRho: Float = 0.50f
    ): IntArray {
        val (bgR, bgG, bgB) = estimatePaperBackgroundRgb(argb, width, height)
        val count = width * height
        val out = IntArray(count)
        for (i in 0 until count) {
            val px = argb[i]
            val r = ((px ushr 16) and 0xFF).toFloat()
            val g = ((px ushr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val chroma = maxC - minC

            val br = bgR[i].coerceAtLeast(36f)
            val bg = bgG[i].coerceAtLeast(36f)
            val bb = bgB[i].coerceAtLeast(36f)
            val bLum = (0.299f * br + 0.587f * bg + 0.114f * bb).coerceAtLeast(36f)
            val pLum = 0.299f * r + 0.587f * g + 0.114f * b
            val rho = (pLum / bLum).coerceIn(0f, 1.3f)

            when {
                // Faint reverse-side bleed-through ghosting (achromatic/muted mid-light ink)
                rho >= paperFloorRho && chroma < 42f -> {
                    val t = ((rho - paperFloorRho) / 0.16f).coerceIn(0f, 1f)
                    val lift = 0.85f + t * 0.15f
                    val nr = (r * (1f - lift) + 255f * lift).roundToInt().coerceIn(0, 255)
                    val ng = (g * (1f - lift) + 255f * lift).roundToInt().coerceIn(0, 255)
                    val nb = (b * (1f - lift) + 255f * lift).roundToInt().coerceIn(0, 255)
                    out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                // Transition band: gently lighten muted reverse smudges while retaining thin strokes
                rho > foregroundInkRho && chroma < 38f -> {
                    val t = (rho - foregroundInkRho) / (paperFloorRho - foregroundInkRho).coerceAtLeast(0.01f)
                    val smooth = t * t * (3f - 2f * t)
                    val nr = ((r / br) * 255f * (1f - smooth * 0.72f) + 255f * (smooth * 0.72f)).roundToInt().coerceIn(0, 255)
                    val ng = ((g / bg) * 255f * (1f - smooth * 0.72f) + 255f * (smooth * 0.72f)).roundToInt().coerceIn(0, 255)
                    val nb = ((b / bb) * 255f * (1f - smooth * 0.72f) + 255f * (smooth * 0.72f)).roundToInt().coerceIn(0, 255)
                    out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
                // Crisp dark foreground ink or deliberate colored stamps/highlights
                else -> {
                    val contrastBoost = if (rho <= foregroundInkRho && chroma < 35f) 0.78f else 1.0f
                    val nr = ((r / br) * 255f * contrastBoost).roundToInt().coerceIn(0, 255)
                    val ng = ((g / bg) * 255f * contrastBoost).roundToInt().coerceIn(0, 255)
                    val nb = ((b / bb) * 255f * contrastBoost).roundToInt().coerceIn(0, 255)
                    out[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
        return out
    }

    /**
     * Suppresses rainbow subpixel & periodic `2–4 px` moiré grid interference on photographed LCD
     * monitors/TVs via Y-edge-guided anisotropic bilateral smoothing on `Cb`/`Cr` chroma plus
     * gentle edge-preserving periodic luma suppression.
     */
    fun removeScreenMoire(
        argb: IntArray,
        width: Int,
        height: Int
    ): IntArray {
        val count = width * height
        val yArr = FloatArray(count)
        val cbArr = FloatArray(count)
        val crArr = FloatArray(count)
        for (i in 0 until count) {
            val px = argb[i]
            val r = ((px ushr 16) and 0xFF).toFloat()
            val g = ((px ushr 8) and 0xFF).toFloat()
            val b = (px and 0xFF).toFloat()
            yArr[i] = 0.299f * r + 0.587f * g + 0.114f * b
            cbArr[i] = -0.168736f * r - 0.331264f * g + 0.5f * b
            crArr[i] = 0.5f * r - 0.418688f * g - 0.081312f * b
        }

        // Separable edge-preserving bilateral chroma smoothing (kills RGB LCD moiré rainbows)
        val cbMid = FloatArray(count)
        val crMid = FloatArray(count)
        val chromaRadius = min(5, max(2, min(width, height) / 48))
        val sigmaYChroma = 26f
        val invTwoSigmaYSq = 1f / (2f * sigmaYChroma * sigmaYChroma)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val centerY = yArr[row + x]
                var sumW = 0f; var sumCb = 0f; var sumCr = 0f
                val x0 = max(0, x - chromaRadius)
                val x1 = min(width - 1, x + chromaRadius)
                for (nx in x0..x1) {
                    val dy = yArr[row + nx] - centerY
                    val w = exp(-(dy * dy) * invTwoSigmaYSq)
                    sumW += w
                    sumCb += cbArr[row + nx] * w
                    sumCr += crArr[row + nx] * w
                }
                val invW = 1f / sumW.coerceAtLeast(1e-4f)
                cbMid[row + x] = sumCb * invW
                crMid[row + x] = sumCr * invW
            }
        }
        val cbOut = FloatArray(count)
        val crOut = FloatArray(count)
        for (y in 0 until height) {
            val row = y * width
            val y0 = max(0, y - chromaRadius)
            val y1 = min(height - 1, y + chromaRadius)
            for (x in 0 until width) {
                val centerY = yArr[row + x]
                var sumW = 0f; var sumCb = 0f; var sumCr = 0f
                for (ny in y0..y1) {
                    val idx = ny * width + x
                    val dy = yArr[idx] - centerY
                    val w = exp(-(dy * dy) * invTwoSigmaYSq)
                    sumW += w
                    sumCb += cbMid[idx] * w
                    sumCr += crMid[idx] * w
                }
                val invW = 1f / sumW.coerceAtLeast(1e-4f)
                cbOut[row + x] = sumCb * invW
                crOut[row + x] = sumCr * invW
            }
        }

        // Gentle edge-preserving luma smoothing suppressing periodic pixel-grid ripples (< 22 luma)
        // while keeping crisp text/UI edges untouched.
        val yOut = FloatArray(count)
        val sigmaYLuma = 18f
        val invTwoSigmaLumaSq = 1f / (2f * sigmaYLuma * sigmaYLuma)
        val lumaRadius = 2
        for (y in 0 until height) {
            val row = y * width
            val y0 = max(0, y - lumaRadius)
            val y1 = min(height - 1, y + lumaRadius)
            for (x in 0 until width) {
                val centerY = yArr[row + x]
                var sumW = 0f; var sumY = 0f
                val x0 = max(0, x - lumaRadius)
                val x1 = min(width - 1, x + lumaRadius)
                for (ny in y0..y1) {
                    val nRow = ny * width
                    for (nx in x0..x1) {
                        val v = yArr[nRow + nx]
                        val dy = v - centerY
                        val w = exp(-(dy * dy) * invTwoSigmaLumaSq)
                        sumW += w
                        sumY += v * w
                    }
                }
                val smooth = sumY / sumW.coerceAtLeast(1e-4f)
                // Blend lightly so subpixel grid ripple dissolves without softening sharp text
                yOut[row + x] = centerY * 0.25f + smooth * 0.75f
            }
        }

        val out = IntArray(count)
        for (i in 0 until count) {
            val yv = yOut[i]
            val cb = cbOut[i]
            val cr = crOut[i]
            val r = (yv + 1.402f * cr).roundToInt().coerceIn(0, 255)
            val g = (yv - 0.344136f * cb - 0.714136f * cr).roundToInt().coerceIn(0, 255)
            val b = (yv + 1.772f * cb).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    /**
     * Computes a smooth per-pixel paper-background RGB envelope by downsampling onto a coarse
     * grid, applying separable morphological dilation (max-filter removing ink strokes), smoothing,
     * and bilinearly upsampling back to `[width × height]`.
     */
    internal fun estimatePaperBackgroundRgb(
        argb: IntArray,
        width: Int,
        height: Int
    ): Triple<FloatArray, FloatArray, FloatArray> {
        val targetMax = 48
        val scale = min(1f, targetMax.toFloat() / max(width, height).coerceAtLeast(1))
        val gw = max(8, (width * scale).roundToInt())
        val gh = max(8, (height * scale).roundToInt())
        val gCount = gw * gh
        val rGrid = FloatArray(gCount)
        val gGrid = FloatArray(gCount)
        val bGrid = FloatArray(gCount)

        // Bin-wise bright-percentile sampling (85th percentile approximated via max of 3x3 probes)
        for (gy in 0 until gh) {
            val y0 = (gy * height) / gh
            val y1 = max(y0 + 1, ((gy + 1) * height) / gh)
            for (gx in 0 until gw) {
                val x0 = (gx * width) / gw
                val x1 = max(x0 + 1, ((gx + 1) * width) / gw)
                var bestLuma = -1f
                var bestR = 240f; var bestG = 240f; var bestB = 240f
                val stepY = max(1, (y1 - y0) / 4)
                val stepX = max(1, (x1 - x0) / 4)
                var y = y0
                while (y < y1) {
                    val rowOff = y * width
                    var x = x0
                    while (x < x1) {
                        val px = argb[rowOff + x]
                        val r = ((px ushr 16) and 0xFF).toFloat()
                        val g = ((px ushr 8) and 0xFF).toFloat()
                        val b = (px and 0xFF).toFloat()
                        val lum = 0.299f * r + 0.587f * g + 0.114f * b
                        if (lum > bestLuma) {
                            bestLuma = lum; bestR = r; bestG = g; bestB = b
                        }
                        x += stepX
                    }
                    y += stepY
                }
                val idx = gy * gw + gx
                rGrid[idx] = bestR; gGrid[idx] = bestG; bGrid[idx] = bestB
            }
        }

        // Separable box-dilate (radius 2) + box-blur (radius 2) to eliminate wide ink blocks
        val rad = max(1, min(gw, gh) / 14)
        val rDil = boxBlur2D(dilate2D(rGrid, gw, gh, rad), gw, gh, rad)
        val gDil = boxBlur2D(dilate2D(gGrid, gw, gh, rad), gw, gh, rad)
        val bDil = boxBlur2D(dilate2D(bGrid, gw, gh, rad), gw, gh, rad)

        val outR = FloatArray(width * height)
        val outG = FloatArray(width * height)
        val outB = FloatArray(width * height)
        val scaleX = (gw - 1).toFloat() / (width - 1).coerceAtLeast(1)
        val scaleY = (gh - 1).toFloat() / (height - 1).coerceAtLeast(1)

        for (y in 0 until height) {
            val fy = y * scaleY
            val y0 = fy.toInt().coerceIn(0, gh - 1)
            val y1 = min(y0 + 1, gh - 1)
            val wy = fy - y0
            val dstRow = y * width
            for (x in 0 until width) {
                val fx = x * scaleX
                val x0 = fx.toInt().coerceIn(0, gw - 1)
                val x1 = min(x0 + 1, gw - 1)
                val wx = fx - x0
                val i00 = y0 * gw + x0; val i10 = y0 * gw + x1
                val i01 = y1 * gw + x0; val i11 = y1 * gw + x1
                val w00 = (1f - wx) * (1f - wy); val w10 = wx * (1f - wy)
                val w01 = (1f - wx) * wy; val w11 = wx * wy
                outR[dstRow + x] = rDil[i00] * w00 + rDil[i10] * w10 + rDil[i01] * w01 + rDil[i11] * w11
                outG[dstRow + x] = gDil[i00] * w00 + gDil[i10] * w10 + gDil[i01] * w01 + gDil[i11] * w11
                outB[dstRow + x] = bDil[i00] * w00 + bDil[i10] * w10 + bDil[i01] * w01 + bDil[i11] * w11
            }
        }
        return Triple(outR, outG, outB)
    }

    private fun dilate2D(src: FloatArray, w: Int, h: Int, rad: Int): FloatArray {
        val mid = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = 0f
                for (nx in max(0, x - rad)..min(w - 1, x + rad)) {
                    val v = src[row + nx]
                    if (v > m) m = v
                }
                mid[row + x] = m
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = 0f
                for (ny in max(0, y - rad)..min(h - 1, y + rad)) {
                    val v = mid[ny * w + x]
                    if (v > m) m = v
                }
                out[row + x] = m
            }
        }
        return out
    }

    private fun boxBlur2D(src: FloatArray, w: Int, h: Int, rad: Int): FloatArray {
        val mid = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0f; var c = 0
                for (nx in max(0, x - rad)..min(w - 1, x + rad)) {
                    s += src[row + nx]; c++
                }
                mid[row + x] = s / c.coerceAtLeast(1)
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var s = 0f; var c = 0
                for (ny in max(0, y - rad)..min(h - 1, y + rad)) {
                    s += mid[ny * w + x]; c++
                }
                out[row + x] = s / c.coerceAtLeast(1)
            }
        }
        return out
    }
}
