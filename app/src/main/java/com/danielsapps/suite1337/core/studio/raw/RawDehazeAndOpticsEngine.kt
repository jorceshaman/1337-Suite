package com.danielsapps.suite1337.core.studio.raw

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM tiled spatial image processing for Lightroom-style:
 * - Dark-Channel Prior **Dehaze** with clamped atmospheric transmission `[MIN_TRANSMISSION, 1f]`
 * - Dual-scale **Clarity** (midtone-weighted) & **Texture** (fine high-pass)
 * - **Optics**: Brown-Conrady radial lens distortion, radial R/B Chromatic Aberration, & Vignette
 */
object RawDehazeAndOpticsEngine {

    const val MIN_TRANSMISSION: Float = 0.12f

    /**
     * Computes the atmospheric light vector `A[3]` and clamped dark-channel transmission map
     * `t[w * h]` strictly within `[MIN_TRANSMISSION, 1f]`, preventing NaN/Inf/divide-by-zero even
     * on pure-white, pure-black, or solid-haze frames.
     */
    fun computeDarkChannelTransmission(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        dehaze: Float,
        patchRadius: Int = max(2, min(10, min(width, height) / 24))
    ): Pair<FloatArray, FloatArray> {
        val total = width * height
        if (total <= 0) return FloatArray(3) { 0.85f } to FloatArray(0)
        val omega = (dehaze.coerceIn(0f, 1f) * 0.88f).coerceIn(0f, 0.92f)

        // 1. Per-pixel minimum channel -> separable sliding min (dark channel)
        val minChan = FloatArray(total) { i ->
            val j = i * 3
            min(rgbFloat[j], min(rgbFloat[j + 1], rgbFloat[j + 2])).coerceIn(0f, 1f)
        }
        val dark = separableMinFilter(minChan, width, height, patchRadius)

        // 2. Atmospheric light A from top 0.1% brightest dark-channel pixels (safe floor 0.55)
        val topCount = max(1, total / 1000)
        val sampleStride = max(1, total / 4096)
        val thresholdSamples = ArrayList<Float>((total / sampleStride) + 1)
        var s = 0
        while (s < total) {
            thresholdSamples += dark[s]
            s += sampleStride
        }
        thresholdSamples.sortDescending()
        val cutoff = thresholdSamples[min(topCount - 1, thresholdSamples.lastIndex)]
        var sumR = 0f; var sumG = 0f; var sumB = 0f; var cnt = 0
        for (i in 0 until total) {
            if (dark[i] >= cutoff) {
                val j = i * 3
                sumR += rgbFloat[j].coerceIn(0f, 1f)
                sumG += rgbFloat[j + 1].coerceIn(0f, 1f)
                sumB += rgbFloat[j + 2].coerceIn(0f, 1f)
                cnt++
            }
        }
        val atm = floatArrayOf(
            if (cnt > 0) (sumR / cnt).coerceIn(0.55f, 1f) else 0.9f,
            if (cnt > 0) (sumG / cnt).coerceIn(0.55f, 1f) else 0.9f,
            if (cnt > 0) (sumB / cnt).coerceIn(0.55f, 1f) else 0.9f
        )

        // 3. Normalized dark channel + box-smoothed transmission clamped to [MIN_TRANSMISSION, 1f]
        val normMin = FloatArray(total) { i ->
            val j = i * 3
            min(
                (rgbFloat[j] / atm[0]).coerceIn(0f, 1f),
                min((rgbFloat[j + 1] / atm[1]).coerceIn(0f, 1f), (rgbFloat[j + 2] / atm[2]).coerceIn(0f, 1f))
            )
        }
        val normDark = separableMinFilter(normMin, width, height, patchRadius)
        val smoothDark = separableBoxBlurScalar(normDark, width, height, max(2, patchRadius))
        val transmission = FloatArray(total) { i ->
            val raw = 1f - omega * smoothDark[i]
            if (raw.isFinite()) raw.coerceIn(MIN_TRANSMISSION, 1f) else 1f
        }
        return atm to transmission
    }

    fun applyDehazeFloatRgb(rgbFloat: FloatArray, width: Int, height: Int, dehaze: Float) {
        val d = dehaze.coerceIn(-1f, 1f)
        if (abs(d) < 0.005f || width <= 0 || height <= 0) return
        if (d < 0f) {
            // Negative dehaze: add gentle bright atmospheric veil
            val veil = (-d) * 0.42f
            for (i in 0 until width * height) {
                val j = i * 3
                rgbFloat[j] = (rgbFloat[j] * (1f - veil) + 0.94f * veil).coerceIn(0f, 1f)
                rgbFloat[j + 1] = (rgbFloat[j + 1] * (1f - veil) + 0.95f * veil).coerceIn(0f, 1f)
                rgbFloat[j + 2] = (rgbFloat[j + 2] * (1f - veil) + 0.98f * veil).coerceIn(0f, 1f)
            }
            return
        }
        val (atm, trans) = computeDarkChannelTransmission(rgbFloat, width, height, d)
        val aR = atm[0]; val aG = atm[1]; val aB = atm[2]
        for (i in 0 until width * height) {
            val t = trans[i].coerceIn(MIN_TRANSMISSION, 1f)
            val invT = 1f / t
            val j = i * 3
            val r = (rgbFloat[j] - aR) * invT + aR
            val g = (rgbFloat[j + 1] - aG) * invT + aG
            val b = (rgbFloat[j + 2] - aB) * invT + aB
            rgbFloat[j] = if (r.isFinite()) r.coerceIn(0f, 1f) else 0f
            rgbFloat[j + 1] = if (g.isFinite()) g.coerceIn(0f, 1f) else 0f
            rgbFloat[j + 2] = if (b.isFinite()) b.coerceIn(0f, 1f) else 0f
        }
    }

    fun applyClarityAndTextureFloatRgb(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        clarity: Float,
        texture: Float
    ) {
        val cl = clarity.coerceIn(-1f, 1f)
        val tx = texture.coerceIn(-1f, 1f)
        if ((abs(cl) < 0.005f && abs(tx) < 0.005f) || width <= 2 || height <= 2) return
        val total = width * height
        val luma = FloatArray(total) { i ->
            val j = i * 3
            0.2126f * rgbFloat[j] + 0.7152f * rgbFloat[j + 1] + 0.0722f * rgbFloat[j + 2]
        }
        val midBlur = if (abs(cl) > 0.005f) {
            separableBoxBlurScalar(luma, width, height, max(3, min(18, max(width, height) / 48)))
        } else null
        val fineBlur = if (abs(tx) > 0.005f) {
            separableBoxBlurScalar(luma, width, height, max(1, min(4, max(width, height) / 180)))
        } else null

        for (i in 0 until total) {
            val lum = luma[i]
            var delta = 0f
            if (midBlur != null) {
                // Midtone weighting keeps blacks clean and avoids highlight halos
                val midW = (4f * lum * (1f - lum)).coerceIn(0.15f, 1f)
                delta += (lum - midBlur[i]) * cl * 1.15f * midW
            }
            if (fineBlur != null) {
                delta += (lum - fineBlur[i]) * tx * 0.95f
            }
            if (abs(delta) > 1e-5f) {
                val j = i * 3
                rgbFloat[j] = (rgbFloat[j] + delta).coerceIn(0f, 1f)
                rgbFloat[j + 1] = (rgbFloat[j + 1] + delta).coerceIn(0f, 1f)
                rgbFloat[j + 2] = (rgbFloat[j + 2] + delta).coerceIn(0f, 1f)
            }
        }
    }

    fun applyOpticsFloatRgb(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        optics: PresenceAndOpticsParams
    ) {
        if (!optics.hasOptics || width <= 2 || height <= 2) return
        val hasWarp = abs(optics.lensDistortion) > 0.005f || abs(optics.caRedCyan) > 0.005f || abs(optics.caBlueYellow) > 0.005f
        val vig = optics.lensVignette.coerceIn(-1f, 1f)
        val vigMid = optics.vignetteMidpoint.coerceIn(0.15f, 0.90f)
        val cx = (width - 1) * 0.5f
        val cy = (height - 1) * 0.5f
        val invRx = 1f / max(1f, cx)
        val invRy = 1f / max(1f, cy)
        val maxDiag = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
        val k1 = optics.lensDistortion * 0.28f
        val caR = 1f + optics.caRedCyan * 0.008f
        val caB = 1f + optics.caBlueYellow * 0.008f

        val src = if (hasWarp) rgbFloat.copyOf() else rgbFloat
        for (y in 0 until height) {
            val ny = (y - cy) * invRy
            val rowOff = y * width
            for (x in 0 until width) {
                val nx = (x - cx) * invRx
                val r2 = nx * nx + ny * ny
                val dstIdx = (rowOff + x) * 3
                var r: Float
                var g: Float
                var b: Float
                if (hasWarp) {
                    val baseScale = 1f + k1 * r2
                    val gx = cx + nx * baseScale * cx
                    val gy = cy + ny * baseScale * cy
                    g = sampleBilinearChannel(src, width, height, gx, gy, 1)
                    if (abs(optics.caRedCyan) > 0.005f) {
                        val rx = cx + nx * baseScale * caR * cx
                        val ry = cy + ny * baseScale * caR * cy
                        r = sampleBilinearChannel(src, width, height, rx, ry, 0)
                    } else {
                        r = sampleBilinearChannel(src, width, height, gx, gy, 0)
                    }
                    if (abs(optics.caBlueYellow) > 0.005f) {
                        val bx = cx + nx * baseScale * caB * cx
                        val by = cy + ny * baseScale * caB * cy
                        b = sampleBilinearChannel(src, width, height, bx, by, 2)
                    } else {
                        b = sampleBilinearChannel(src, width, height, gx, gy, 2)
                    }
                } else {
                    r = src[dstIdx]; g = src[dstIdx + 1]; b = src[dstIdx + 2]
                }
                if (abs(vig) > 0.005f) {
                    val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy)) / maxDiag
                    val t = ((d - vigMid * 0.6f) / max(0.08f, 1f - vigMid * 0.6f)).coerceIn(0f, 1f)
                    val gain = (1f + vig * 0.72f * t * t).coerceIn(0.15f, 1.85f)
                    r *= gain; g *= gain; b *= gain
                }
                rgbFloat[dstIdx] = r.coerceIn(0f, 1f)
                rgbFloat[dstIdx + 1] = g.coerceIn(0f, 1f)
                rgbFloat[dstIdx + 2] = b.coerceIn(0f, 1f)
            }
        }
    }

    private fun sampleBilinearChannel(buf: FloatArray, w: Int, h: Int, x: Float, y: Float, ch: Int): Float {
        val sx = x.coerceIn(0f, (w - 1).toFloat())
        val sy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = sx.toInt().coerceIn(0, w - 1)
        val y0 = sy.toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = sx - x0
        val fy = sy - y0
        val p00 = buf[(y0 * w + x0) * 3 + ch]
        val p10 = buf[(y0 * w + x1) * 3 + ch]
        val p01 = buf[(y1 * w + x0) * 3 + ch]
        val p11 = buf[(y1 * w + x1) * 3 + ch]
        val top = p00 + (p10 - p00) * fx
        val bot = p01 + (p11 - p01) * fx
        return top + (bot - top) * fy
    }

    private fun separableMinFilter(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, 16)
        val tmp = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var m = 1f
                val x0 = max(0, x - r); val x1 = min(w - 1, x + r)
                for (xx in x0..x1) {
                    val v = src[row + xx]
                    if (v < m) m = v
                }
                tmp[row + x] = m
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            for (y in 0 until h) {
                var m = 1f
                val y0 = max(0, y - r); val y1 = min(h - 1, y + r)
                for (yy in y0..y1) {
                    val v = tmp[yy * w + x]
                    if (v < m) m = v
                }
                out[y * w + x] = m
            }
        }
        return out
    }

    internal fun separableBoxBlurScalar(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        val r = radius.coerceIn(1, max(1, min(w, h) / 2))
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        val div = (r * 2 + 1).toFloat()
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            for (dx in -r..r) sum += src[row + dx.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = sum / div
                sum += src[row + min(w - 1, x + r + 1)] - src[row + max(0, x - r)]
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            for (dy in -r..r) sum += tmp[dy.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / div
                sum += tmp[min(h - 1, y + r + 1) * w + x] - tmp[max(0, y - r) * w + x]
            }
        }
        return out
    }

    fun estimateKernelDeltaHint(pixels: Int): Int = max(1, (pixels / 1000))
}
