package com.danielsapps.suite1337.core.studio.raw

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM high-precision Lightroom Mobile color-grading math:
 * - 8-channel HSL Color Mixer with periodic raised-cosine angular interpolation + Point Color
 * - 3-way Shadows / Midtones / Highlights color wheels with Balance & Blending crossover
 * - Generalized Fritsch-Carlson monotone cubic Hermite splines for Master / R / G / B tone curves
 */
object RawLightroomGradingEngine {

    private val CHANNEL_CENTERS = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 275f, 315f)

    class RgbCurvesLutSet(
        val master: FloatArray?,
        val red: FloatArray?,
        val green: FloatArray?,
        val blue: FloatArray?
    ) {
        val hasAny: Boolean get() = master != null || red != null || green != null || blue != null

        companion object {
            fun fromParams(params: RgbSplineCurvesParams, lutSize: Int = 4096): RgbCurvesLutSet = RgbCurvesLutSet(
                master = if (RgbSplineCurvesParams.isDefault(params.master)) null else buildMonotoneSplineLut(params.master, lutSize),
                red = if (RgbSplineCurvesParams.isDefault(params.red)) null else buildMonotoneSplineLut(params.red, lutSize),
                green = if (RgbSplineCurvesParams.isDefault(params.green)) null else buildMonotoneSplineLut(params.green, lutSize),
                blue = if (RgbSplineCurvesParams.isDefault(params.blue)) null else buildMonotoneSplineLut(params.blue, lutSize)
            )
        }
    }

    /**
     * Computes periodic raised-cosine angular weights across the 8 HSL channel centers
     * (`[0, 30, 60, 120, 180, 240, 275, 315]` wrapping seamlessly to `360 == 0`).
     * Guarantees `sum(outWeights) == 1.0f` and exact `1.0f` at every channel center.
     */
    fun computeHslChannelWeights(hueDeg: Float, outWeights: FloatArray) {
        for (i in 0 until 8) outWeights[i] = 0f
        val h = ((hueDeg % 360f) + 360f) % 360f
        var seg = 7
        for (i in 0 until 7) {
            if (h >= CHANNEL_CENTERS[i] && h < CHANNEL_CENTERS[i + 1]) {
                seg = i
                break
            }
        }
        val c0 = CHANNEL_CENTERS[seg]
        val c1 = if (seg == 7) 360f else CHANNEL_CENTERS[seg + 1]
        val nextSeg = (seg + 1) and 7
        val t = ((h - c0) / max(1e-4f, c1 - c0)).coerceIn(0f, 1f)
        // Raised-cosine partition-of-unity blend: smooth C1 derivative at every center
        val w1 = 0.5f * (1f - cos(t * PI.toFloat()))
        outWeights[seg] = 1f - w1
        outWeights[nextSeg] = w1
    }

    /**
     * Computes normalized `(shadow, midtone, highlight)` crossover weights for luminance `luma ∈ [0, 1]`.
     * Guarantees non-negative weights summing to `1.0f`, `wS(0)=1`, `wH(1)=1`, and smooth Balance/Blending.
     */
    fun computeThreeWayLuminanceWeights(
        luma: Float,
        balance: Float,
        blending: Float,
        outWeights: FloatArray
    ) {
        val y = luma.coerceIn(0f, 1f)
        val pivot = (0.5f - balance.coerceIn(-1f, 1f) * 0.28f).coerceIn(0.18f, 0.82f)
        val halfBlend = 0.10f + blending.coerceIn(0f, 1f) * 0.34f
        val sEnd = (pivot + halfBlend * 0.45f).coerceIn(0.15f, 0.96f)
        val sStart = (pivot - halfBlend * 1.15f).coerceIn(0f, sEnd - 0.06f)
        val hStart = (pivot - halfBlend * 0.45f).coerceIn(0.04f, 0.85f)
        val hEnd = (pivot + halfBlend * 1.15f).coerceIn(hStart + 0.06f, 1f)

        val wShadow = 1f - smoothstep(sStart, sEnd, y)
        val wHighlight = smoothstep(hStart, hEnd, y)
        val sumSH = wShadow + wHighlight
        if (sumSH > 1f) {
            val inv = 1f / sumSH
            outWeights[0] = wShadow * inv
            outWeights[1] = 0f
            outWeights[2] = wHighlight * inv
        } else {
            outWeights[0] = wShadow
            outWeights[1] = (1f - sumSH).coerceIn(0f, 1f)
            outWeights[2] = wHighlight
        }
    }

    /**
     * Builds a monotone cubic Hermite (Fritsch-Carlson) lookup table over arbitrary sorted
     * control knots `(x, y)` in `[0f..1f]`. Guarantees zero overshoot on monotonic knot sequences.
     */
    fun buildMonotoneSplineLut(
        points: List<CurveControlPoint>,
        lutSize: Int = 4096
    ): FloatArray {
        val safeLutSize = lutSize.coerceAtLeast(2)
        val pts = RgbSplineCurvesParams.sanitizePoints(points)
        val n = pts.size
        val xs = FloatArray(n) { pts[it].x }
        val ys = FloatArray(n) { pts[it].y }
        val hs = FloatArray(n - 1) { max(1e-5f, xs[it + 1] - xs[it]) }
        val ds = FloatArray(n - 1) { (ys[it + 1] - ys[it]) / hs[it] }
        val ms = FloatArray(n)
        ms[0] = ds[0]
        ms[n - 1] = ds[n - 2]
        for (i in 1 until n - 1) {
            ms[i] = if (ds[i - 1] * ds[i] <= 0f) 0f else (ds[i - 1] + ds[i]) * 0.5f
        }
        // Fritsch-Carlson monotonicity limiter
        for (i in 0 until n - 1) {
            val d = ds[i]
            if (abs(d) < 1e-6f) {
                ms[i] = 0f
                ms[i + 1] = 0f
            } else {
                val a = ms[i] / d
                val b = ms[i + 1] / d
                val s = a * a + b * b
                if (s > 9f) {
                    val tau = 3f / sqrt(s)
                    ms[i] = tau * a * d
                    ms[i + 1] = tau * b * d
                }
            }
        }
        val lut = FloatArray(safeLutSize)
        val lastIdx = (safeLutSize - 1).toFloat()
        var seg = 0
        for (i in 0 until safeLutSize) {
            val x = i.toFloat() / lastIdx
            if (x <= xs[0]) {
                lut[i] = ys[0].coerceIn(0f, 1f)
            } else if (x >= xs[n - 1]) {
                lut[i] = ys[n - 1].coerceIn(0f, 1f)
            } else {
                while (seg < n - 2 && x > xs[seg + 1]) seg++
                val h = hs[seg]
                val t = ((x - xs[seg]) / h).coerceIn(0f, 1f)
                val t2 = t * t
                val t3 = t2 * t
                val h00 = 2f * t3 - 3f * t2 + 1f
                val h10 = t3 - 2f * t2 + t
                val h01 = -2f * t3 + 3f * t2
                val h11 = t3 - t2
                lut[i] = (h00 * ys[seg] + h10 * h * ms[seg] + h01 * ys[seg + 1] + h11 * h * ms[seg + 1]).coerceIn(0f, 1f)
            }
        }
        return lut
    }

    /** Applies 8-channel HSL mixer, Point Color, 3-way Color Wheels, and RGB spline curves in-place. */
    fun applyGradingToFloatRgbTile(
        rgbTile: FloatArray,
        pixelCount: Int,
        hsl: HslColorMixerParams?,
        wheels: ThreeWayColorGradeParams?,
        curveLuts: RgbCurvesLutSet?
    ) {
        val hasHsl = hsl != null && !hsl.isIdentity
        val hasWheels = wheels != null && !wheels.isIdentity
        val hasCurves = curveLuts != null && curveLuts.hasAny
        if (!hasHsl && !hasWheels && !hasCurves) return

        val hueDeltaArr = FloatArray(8)
        val satDeltaArr = FloatArray(8)
        val lumDeltaArr = FloatArray(8)
        if (hasHsl) {
            HslColorChannel.entries.forEachIndexed { idx, ch ->
                val adj = hsl.adjustmentFor(ch)
                hueDeltaArr[idx] = adj.hue * 45f
                satDeltaArr[idx] = adj.saturation
                lumDeltaArr[idx] = adj.luminance
            }
        }
        val pt = hsl?.pointColor?.takeIf { !it.isIdentity }
        val hslTmp = FloatArray(3)
        val rgbTmp = FloatArray(3)
        val weights8 = FloatArray(8)
        val wheelW = FloatArray(3)

        val shR = if (hasWheels) wheelVecR(wheels.shadows) else 0f
        val shG = if (hasWheels) wheelVecG(wheels.shadows) else 0f
        val shB = if (hasWheels) wheelVecB(wheels.shadows) else 0f
        val midR = if (hasWheels) wheelVecR(wheels.midtones) else 0f
        val midG = if (hasWheels) wheelVecG(wheels.midtones) else 0f
        val midB = if (hasWheels) wheelVecB(wheels.midtones) else 0f
        val hiR = if (hasWheels) wheelVecR(wheels.highlights) else 0f
        val hiG = if (hasWheels) wheelVecG(wheels.highlights) else 0f
        val hiB = if (hasWheels) wheelVecB(wheels.highlights) else 0f

        var idx = 0
        for (p in 0 until pixelCount) {
            var r = rgbTile[idx].coerceIn(0f, 1f)
            var g = rgbTile[idx + 1].coerceIn(0f, 1f)
            var b = rgbTile[idx + 2].coerceIn(0f, 1f)

            if (hasCurves) {
                curveLuts.master?.let { lut ->
                    r = sampleLut(lut, r); g = sampleLut(lut, g); b = sampleLut(lut, b)
                }
                curveLuts.red?.let { r = sampleLut(it, r) }
                curveLuts.green?.let { g = sampleLut(it, g) }
                curveLuts.blue?.let { b = sampleLut(it, b) }
            }

            if (hasHsl) {
                rgbToHsl(r, g, b, hslTmp)
                val sat = hslTmp[1]
                val chromaGate = smoothstep(0.02f, 0.12f, sat)
                if (chromaGate > 0.001f) {
                    computeHslChannelWeights(hslTmp[0], weights8)
                    var dH = 0f; var dS = 0f; var dL = 0f
                    for (k in 0 until 8) {
                        val w = weights8[k]
                        if (w > 0.0001f) {
                            dH += w * hueDeltaArr[k]
                            dS += w * satDeltaArr[k]
                            dL += w * lumDeltaArr[k]
                        }
                    }
                    if (pt != null) {
                        val angDist = circularHueDistanceDeg(hslTmp[0], pt.targetHueDeg)
                        val sigmaH = pt.hueRangeDeg.coerceAtLeast(8f) * 0.55f
                        val wH = exp(-(angDist * angDist) / (2f * sigmaH * sigmaH))
                        val wS = exp(-((sat - pt.targetSat) * (sat - pt.targetSat)) / (2f * 0.30f * 0.30f))
                        val wL = exp(-((hslTmp[2] - pt.targetLum) * (hslTmp[2] - pt.targetLum)) / (2f * 0.35f * 0.35f))
                        val wPt = wH * wS * wL
                        dH += wPt * pt.hueShift * 45f
                        dS += wPt * pt.satShift
                        dL += wPt * pt.lumShift
                    }
                    val newH = ((hslTmp[0] + dH * chromaGate) % 360f + 360f) % 360f
                    val newS = (sat * (1f + dS * chromaGate * 0.90f)).coerceIn(0f, 1f)
                    val newL = (hslTmp[2] + dL * chromaGate * 0.28f * (0.35f + 0.65f * sat)).coerceIn(0f, 1f)
                    hslToRgb(newH, newS, newL, rgbTmp)
                    r = rgbTmp[0]; g = rgbTmp[1]; b = rgbTmp[2]
                }
            }

            if (hasWheels) {
                val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
                computeThreeWayLuminanceWeights(luma, wheels.balance, wheels.blending, wheelW)
                val ws = wheelW[0]; val wm = wheelW[1]; val wh = wheelW[2]
                val lumOff = (ws * wheels.shadows.luminance + wm * wheels.midtones.luminance + wh * wheels.highlights.luminance) * 0.20f
                val tintR = (ws * shR + wm * midR + wh * hiR) * 0.24f
                val tintG = (ws * shG + wm * midG + wh * hiG) * 0.24f
                val tintB = (ws * shB + wm * midB + wh * hiB) * 0.24f
                r = (r + lumOff + tintR).coerceIn(0f, 1f)
                g = (g + lumOff + tintG).coerceIn(0f, 1f)
                b = (b + lumOff + tintB).coerceIn(0f, 1f)
            }

            rgbTile[idx] = r; rgbTile[idx + 1] = g; rgbTile[idx + 2] = b
            idx += 3
        }
    }

    fun rgbToHsl(r: Float, g: Float, b: Float, out: FloatArray) {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        val l = 0.5f * (mx + mn)
        val s = if (d < 1e-5f) 0f else d / max(1e-5f, 1f - abs(2f * l - 1f))
        val h = when {
            d < 1e-5f -> 0f
            mx == r -> 60f * (((g - b) / d) % 6f)
            mx == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        out[0] = ((h % 360f) + 360f) % 360f
        out[1] = s.coerceIn(0f, 1f)
        out[2] = l.coerceIn(0f, 1f)
    }

    fun hslToRgb(hDeg: Float, s: Float, l: Float, out: FloatArray) {
        val h = ((hDeg % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
        val m = l - c * 0.5f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        out[0] = (r1 + m).coerceIn(0f, 1f)
        out[1] = (g1 + m).coerceIn(0f, 1f)
        out[2] = (b1 + m).coerceIn(0f, 1f)
    }

    fun circularHueDistanceDeg(a: Float, b: Float): Float {
        val d = abs(((a - b) % 360f + 540f) % 360f - 180f)
        return d.coerceIn(0f, 180f)
    }

    private fun wheelVecR(w: ColorWheelGrade): Float {
        if (w.saturation <= 0.001f) return 0f
        val rad = w.hueDeg * (PI / 180.0)
        return (cos(rad).toFloat() * w.saturation)
    }

    private fun wheelVecG(w: ColorWheelGrade): Float {
        if (w.saturation <= 0.001f) return 0f
        val rad = (w.hueDeg - 120f) * (PI / 180.0)
        return (cos(rad).toFloat() * w.saturation)
    }

    private fun wheelVecB(w: ColorWheelGrade): Float {
        if (w.saturation <= 0.001f) return 0f
        val rad = (w.hueDeg - 240f) * (PI / 180.0)
        return (cos(rad).toFloat() * w.saturation)
    }

    private fun sampleLut(lut: FloatArray, x: Float): Float {
        val pos = x.coerceIn(0f, 1f) * (lut.size - 1)
        val i0 = pos.toInt().coerceIn(0, lut.lastIndex)
        val i1 = min(i0 + 1, lut.lastIndex)
        val f = pos - i0
        return lut[i0] + (lut[i1] - lut[i0]) * f
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(1e-5f, edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
