package com.danielsapps.suite1337.core.studio.raw

import com.danielsapps.suite1337.core.studio.color.Lut3dProcessor
import com.danielsapps.suite1337.core.studio.color.Lut3dTable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure-Kotlin high-bit-depth (float32 / IEEE-754 half-float) tiled camera RAW math processor.
 * Designed for zero per-pixel allocations across 128-row processing tiles.
 */
object RawTileMathProcessor {

    const val TONE_CURVE_LUT_SIZE = 4096

    /** Lazy 65,536-entry IEEE-754 binary16 -> IEEE-754 float32 conversion table. */
    val halfToFloatLut: FloatArray by lazy {
        FloatArray(65536) { bits -> decodeHalfToFloatBits(bits) }
    }

    fun halfBitsToFloat(half: Short): Float = halfToFloatLut[half.toInt() and 0xFFFF]

    internal fun decodeHalfToFloatBits(bits: Int): Float {
        val sign = (bits ushr 15) and 0x1
        val exp = (bits ushr 10) and 0x1F
        val mant = bits and 0x3FF

        val fBits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign shl 31
                } else {
                    var m = mant
                    var e = 127 - 15 + 1
                    while ((m and 0x400) == 0) {
                        m = m shl 1
                        e--
                    }
                    m = m and 0x3FF
                    (sign shl 31) or (e shl 23) or (m shl 13)
                }
            }
            31 -> {
                // Clamp Inf/NaN safely for imaging
                return if (mant != 0) 0f else if (sign == 1) 0f else 1f
            }
            else -> (sign shl 31) or ((exp + (127 - 15)) shl 23) or (mant shl 13)
        }
        return Float.fromBits(fBits)
    }

    /** IEC 61966-2-1 sRGB -> linear-light transfer function. */
    fun srgbToLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    /** IEC 61966-2-1 linear-light -> sRGB transfer function. */
    fun linearToSrgb(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
    }

    /**
     * Luminance-preserving Planckian-locus White Balance multipliers (`6500K`, `tint = 0` -> `[1, 1, 1]`).
     */
    fun kelvinAndTintMultipliers(tempKelvin: Int, tint: Float, outMul: FloatArray) {
        val clampedTemp = tempKelvin.coerceIn(2000, 12000)
        val clampedTint = tint.coerceIn(-100f, 100f)

        // Normalized offset relative to D65 (6500K): warm (>6500K) boosts R / cools B relative to camera ref
        val shift = (clampedTemp - 6500f) / 5500f
        val rGain = (1f + shift * 0.42f).coerceAtLeast(0.4f)
        val bGain = (1f - shift * 0.42f).coerceAtLeast(0.4f)
        // Positive tint shifts toward magenta (lowers green slightly), negative toward green
        val gGain = (1f - (clampedTint / 100f) * 0.28f).coerceAtLeast(0.45f)

        val lumaNorm = (0.2126f * rGain + 0.7152f * gGain + 0.0722f * bGain).coerceAtLeast(0.01f)
        outMul[0] = rGain / lumaNorm
        outMul[1] = gGain / lumaNorm
        outMul[2] = bGain / lumaNorm
    }

    /**
     * Builds a monotone cubic Hermite (Fritsch-Carlson) tone-curve lookup table across 5 anchors
     * spaced at `x = [0.0, 0.25, 0.5, 0.75, 1.0]`, preventing overshoot or ringing.
     */
    fun buildMonotoneCubicToneCurveLut(
        anchorsY: List<Float>,
        outLut: FloatArray = FloatArray(TONE_CURVE_LUT_SIZE)
    ): FloatArray {
        val n = 5
        val ys = FloatArray(n) { i ->
            (anchorsY.getOrNull(i) ?: RawDevelopParams.DEFAULT_CURVE_ANCHORS[i]).coerceIn(0f, 1f)
        }
        val h = 0.25f
        val deltas = FloatArray(n - 1) { i -> (ys[i + 1] - ys[i]) / h }
        val tangents = FloatArray(n)
        tangents[0] = deltas[0]
        tangents[n - 1] = deltas[n - 2]
        for (i in 1 until n - 1) {
            tangents[i] = if (deltas[i - 1] * deltas[i] <= 0f) {
                0f
            } else {
                0.5f * (deltas[i - 1] + deltas[i])
            }
        }
        // Fritsch-Carlson monotonicity limiter
        for (i in 0 until n - 1) {
            val d = deltas[i]
            if (abs(d) < 1e-6f) {
                tangents[i] = 0f
                tangents[i + 1] = 0f
            } else {
                val a = tangents[i] / d
                val b = tangents[i + 1] / d
                val s = a * a + b * b
                if (s > 9f) {
                    val tau = 3f / sqrt(s)
                    tangents[i] = tau * a * d
                    tangents[i + 1] = tau * b * d
                }
            }
        }

        val lastIdx = outLut.size - 1
        for (i in 0..lastIdx) {
            val x = i.toFloat() / lastIdx.toFloat()
            val seg = min((x * 4f).toInt(), 3)
            val t = ((x - seg * h) / h).coerceIn(0f, 1f)
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2f * t3 - 3f * t2 + 1f
            val h10 = t3 - 2f * t2 + t
            val h01 = -2f * t3 + 3f * t2
            val h11 = t3 - t2
            val y = h00 * ys[seg] + h10 * h * tangents[seg] + h01 * ys[seg + 1] + h11 * h * tangents[seg + 1]
            outLut[i] = y.coerceIn(0f, 1f)
        }
        return outLut
    }

    /**
     * Develops a contiguous RGB float32 tile (`[r0, g0, b0, r1, g1, b1, ...]`) in-place with
     * zero per-pixel heap allocations. When [isLinearSensorInput] is `true` (native LibRaw 16-bit
     * linear sensor buffers), values skip `srgbToLinear` and stay linear through exposure, WB,
     * and highlight recovery headroom before encoding to sRGB for tone curve and LUT grading.
     */
    fun processFloatRgbTile(
        rgbTile: FloatArray,
        pixelCount: Int,
        params: RawDevelopParams,
        toneLut: FloatArray,
        lut3d: Lut3dTable? = null,
        wbMul: FloatArray = FloatArray(3),
        tmpLutRgb: FloatArray = FloatArray(3),
        isLinearSensorInput: Boolean = false,
        grading: LightroomGradingBundle? = null,
        rgbCurveLuts: RawLightroomGradingEngine.RgbCurvesLutSet? = null
    ) {
        val safeParams = params.sanitized()
        val expMul = 2.0.pow(safeParams.exposureEv.toDouble()).toFloat()
        val hasExp = abs(safeParams.exposureEv) > 0.005f
        val hasWb = safeParams.tempKelvin != 6500 || abs(safeParams.tint) > 0.5f
        if (hasWb) {
            kelvinAndTintMultipliers(safeParams.tempKelvin, safeParams.tint, wbMul)
        } else {
            wbMul[0] = 1f
            wbMul[1] = 1f
            wbMul[2] = 1f
        }
        val hlRec = safeParams.highlightRecovery
        val shLift = safeParams.shadowLift
        val contrast = safeParams.contrast
        val contrastGain = 1f + contrast * 0.65f
        val blacksShift = safeParams.blacks * 0.14f
        val whitesScale = (1f + safeParams.whites * 0.25f).coerceIn(0.65f, 1.5f)
        val vibrance = safeParams.vibrance
        val saturation = safeParams.saturation
        val hasCurve = safeParams.hasNonDefaultCurve && toneLut.size >= 2
        val curveLast = (toneLut.size - 1).toFloat()
        val useLut = lut3d != null && safeParams.hasActiveLut
        val lutAlpha = safeParams.lutIntensity

        var idx = 0
        var p = 0
        while (p < pixelCount) {
            var r = if (isLinearSensorInput) rgbTile[idx].coerceAtLeast(0f) else rgbTile[idx].coerceIn(0f, 1f)
            var g = if (isLinearSensorInput) rgbTile[idx + 1].coerceAtLeast(0f) else rgbTile[idx + 1].coerceIn(0f, 1f)
            var b = if (isLinearSensorInput) rgbTile[idx + 2].coerceAtLeast(0f) else rgbTile[idx + 2].coerceIn(0f, 1f)

            // 1. Linear-space Exposure, White Balance & Highlight Recovery
            if (isLinearSensorInput || hasExp || hasWb || hlRec > 0.005f) {
                var lr = (if (isLinearSensorInput) r else srgbToLinear(r)) * expMul * wbMul[0]
                var lg = (if (isLinearSensorInput) g else srgbToLinear(g)) * expMul * wbMul[1]
                var lb = (if (isLinearSensorInput) b else srgbToLinear(b)) * expMul * wbMul[2]

                if (hlRec > 0.005f) {
                    val knee = 0.62f
                    val strength = hlRec * 0.85f
                    if (lr > knee) lr = knee + (lr - knee) / (1f + (lr - knee) * (2.5f * strength))
                    if (lg > knee) lg = knee + (lg - knee) / (1f + (lg - knee) * (2.5f * strength))
                    if (lb > knee) lb = knee + (lb - knee) / (1f + (lb - knee) * (2.5f * strength))
                }

                r = linearToSrgb(lr)
                g = linearToSrgb(lg)
                b = linearToSrgb(lb)
            }

            // 2. Blacks / Whites endpoint trim
            if (abs(blacksShift) > 0.0005f || abs(whitesScale - 1f) > 0.0005f) {
                r = (r * whitesScale + blacksShift).coerceIn(0f, 1f)
                g = (g * whitesScale + blacksShift).coerceIn(0f, 1f)
                b = (b * whitesScale + blacksShift).coerceIn(0f, 1f)
            }

            // 3. Shadow Lift (weighted toward lower luminance)
            if (abs(shLift) > 0.005f) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val w = (1f - luma).coerceIn(0f, 1f)
                val delta = shLift * 0.28f * (w * w)
                r = (r + delta).coerceIn(0f, 1f)
                g = (g + delta).coerceIn(0f, 1f)
                b = (b + delta).coerceIn(0f, 1f)
            }

            // 4. Contrast around middle gray (0.5)
            if (abs(contrast) > 0.005f) {
                r = ((r - 0.5f) * contrastGain + 0.5f).coerceIn(0f, 1f)
                g = ((g - 0.5f) * contrastGain + 0.5f).coerceIn(0f, 1f)
                b = ((b - 0.5f) * contrastGain + 0.5f).coerceIn(0f, 1f)
            }

            // 5. Monotone Cubic Tone Curve
            if (hasCurve) {
                r = sampleCurve(toneLut, curveLast, r)
                g = sampleCurve(toneLut, curveLast, g)
                b = sampleCurve(toneLut, curveLast, b)
            }

            // 6. Vibrance & Saturation
            if (abs(vibrance) > 0.005f || abs(saturation) > 0.005f) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val sat = maxC - minC
                val satScale = (1f + saturation) * (1f + vibrance * (1f - sat) * 0.85f)
                r = (luma + (r - luma) * satScale).coerceIn(0f, 1f)
                g = (luma + (g - luma) * satScale).coerceIn(0f, 1f)
                b = (luma + (b - luma) * satScale).coerceIn(0f, 1f)
            }

            // 7. Optional 3D LUT trilinear grading
            if (useLut) {
                Lut3dProcessor.sampleTrilinear(lut3d!!, r, g, b, lutAlpha, tmpLutRgb)
                r = tmpLutRgb[0]
                g = tmpLutRgb[1]
                b = tmpLutRgb[2]
            }

            rgbTile[idx] = r
            rgbTile[idx + 1] = g
            rgbTile[idx + 2] = b
            idx += 3
            p++
        }

        // 8. Lightroom RGB Spline Curves, 8-Channel HSL + Point Color & 3-Way Color Wheels
        if (grading != null && (!grading.hsl.isIdentity || !grading.colorWheels.isIdentity || rgbCurveLuts != null)) {
            RawLightroomGradingEngine.applyGradingToFloatRgbTile(
                rgbTile = rgbTile,
                pixelCount = pixelCount,
                hsl = grading.hsl,
                wheels = grading.colorWheels,
                curveLuts = rgbCurveLuts
            )
        }
    }

    private fun sampleCurve(lut: FloatArray, lastIdx: Float, x: Float): Float {
        val pos = x.coerceIn(0f, 1f) * lastIdx
        val i0 = pos.toInt().coerceIn(0, lut.size - 1)
        val i1 = if (i0 < lut.size - 1) i0 + 1 else i0
        val frac = pos - i0
        return lut[i0] + (lut[i1] - lut[i0]) * frac
    }
}
