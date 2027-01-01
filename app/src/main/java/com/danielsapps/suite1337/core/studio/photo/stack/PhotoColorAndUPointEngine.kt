package com.danielsapps.suite1337.core.studio.photo.stack

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM pixel processing engine covering:
 * - CIE `Lab` (D65) conversion & U-Point bilateral Selective Control Points
 * - Tune Image, White Balance (with neutral-gray eyedropper math), Details, Vignette
 * - HDR Scape, Tonal Contrast (Low / Mid / High band local contrast)
 * - Creative Look emulations (`Drama`, `Grunge`, `Vintage`, `Grainy Film`, `Retrolux`, `Noir`, `B&W Optical`)
 */
object PhotoColorAndUPointEngine {

    private const val REF_X = 0.95047
    private const val REF_Y = 1.00000
    private const val REF_Z = 1.08883

    /** Converts sRGB `[0..255]` into CIE `Lab` (D65) into `out[0..2]` (`L` `0..100`, `a`/`b` `~-128..127`). */
    fun rgbToLab(r: Int, g: Int, b: Int, out: FloatArray) {
        val sr = linearizeSrgb(r / 255.0)
        val sg = linearizeSrgb(g / 255.0)
        val sb = linearizeSrgb(b / 255.0)
        val x = (sr * 0.4124564 + sg * 0.3575761 + sb * 0.1804375) / REF_X
        val y = (sr * 0.2126729 + sg * 0.7151522 + sb * 0.0721750) / REF_Y
        val z = (sr * 0.0193339 + sg * 0.1191920 + sb * 0.9503041) / REF_Z
        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)
        out[0] = (116.0 * fy - 16.0).toFloat()
        out[1] = (500.0 * (fx - fy)).toFloat()
        out[2] = (200.0 * (fy - fz)).toFloat()
    }

    private fun linearizeSrgb(c: Double): Double =
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

    private fun labF(t: Double): Double =
        if (t > 0.008856) cbrt(t) else (7.787 * t) + (16.0 / 116.0)

    /**
     * Computes the bilateral spatial x CIE `Lab` color-similarity influence mask `[0f..1f]` for one
     * U-Point [SelectiveControlPoint]. Anchor color is averaged over a `3x3` patch to suppress noise.
     */
    fun computeControlPointInfluenceMask(
        pixels: IntArray,
        width: Int,
        height: Int,
        point: SelectiveControlPoint
    ): FloatArray {
        val total = width * height
        if (total <= 0 || pixels.size < total) return FloatArray(0)
        val cx = (point.normX.coerceIn(0f, 1f) * (width - 1).coerceAtLeast(0))
        val cy = (point.normY.coerceIn(0f, 1f) * (height - 1).coerceAtLeast(0))
        val ix = cx.roundToInt().coerceIn(0, width - 1)
        val iy = cy.roundToInt().coerceIn(0, height - 1)

        var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
        for (dy in -1..1) {
            val py = (iy + dy).coerceIn(0, height - 1)
            for (dx in -1..1) {
                val px = pixels[py * width + (ix + dx).coerceIn(0, width - 1)]
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
                cnt++
            }
        }
        val anchorLab = FloatArray(3)
        rgbToLab(rSum / cnt, gSum / cnt, bSum / cnt, anchorLab)
        val l0 = anchorLab[0]; val a0 = anchorLab[1]; val b0 = anchorLab[2]

        val diag = hypot(width.toFloat(), height.toFloat())
        val radiusPx = (point.radiusNorm.coerceIn(0.05f, 0.9f) * diag * 0.5f).coerceAtLeast(4f)
        val invRadius = 1f / radiusPx
        val sigma = point.labTolerance.coerceIn(8f, 80f)
        val invTwoSigmaSq = -0.5f / (sigma * sigma)

        val mask = FloatArray(total)
        val curLab = FloatArray(3)
        for (y in 0 until height) {
            val dy = y - cy
            val rowOff = y * width
            for (x in 0 until width) {
                val dx = x - cx
                val dist = sqrt(dx * dx + dy * dy)
                if (dist >= radiusPx) continue
                val t = 1f - dist * invRadius
                val wSpatial = t * t * (3f - 2f * t) // smoothstep falloff
                val px = pixels[rowOff + x]
                rgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF, curLab)
                val dL = curLab[0] - l0
                val da = curLab[1] - a0
                val db = curLab[2] - b0
                val deltaESq = dL * dL + da * da + db * db
                val wColor = exp(deltaESq * invTwoSigmaSq)
                mask[rowOff + x] = (wSpatial * wColor).coerceIn(0f, 1f)
            }
        }
        return mask
    }

    /** Renders a monochrome white-on-black preview of one control point's influence mask. */
    fun renderControlPointMaskPreview(
        pixels: IntArray,
        width: Int,
        height: Int,
        point: SelectiveControlPoint
    ): IntArray {
        val mask = computeControlPointInfluenceMask(pixels, width, height, point)
        val out = IntArray(mask.size)
        for (i in mask.indices) {
            val v = (mask[i] * 255f).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return out
    }

    fun applySelectiveUPoint(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.SelectiveUPoint
    ): IntArray {
        val activePoints = payload.points.take(PhotoToolPayload.SelectiveUPoint.MAX_CONTROL_POINTS)
            .filter { abs(it.brightness) > 0.1f || abs(it.contrast) > 0.1f || abs(it.saturation) > 0.1f || abs(it.structure) > 0.1f }
        if (activePoints.isEmpty()) return pixels.copyOf()

        val needsStructure = activePoints.any { abs(it.structure) > 0.1f }
        val blurred = if (needsStructure) fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, 0.008f)) else null
        val masks = activePoints.map { computeControlPointInfluenceMask(pixels, width, height, it) }
        val out = IntArray(pixels.size)

        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f
            var brSum = 0f; var ctSum = 0f; var saSum = 0f; var stSum = 0f
            for (k in activePoints.indices) {
                val w = masks[k][i]
                if (w <= 0.002f) continue
                val pt = activePoints[k]
                brSum += w * (pt.brightness / 100f)
                ctSum += w * (pt.contrast / 100f)
                saSum += w * (pt.saturation / 100f)
                stSum += w * (pt.structure / 100f)
            }
            if (abs(brSum) > 0.001f || abs(ctSum) > 0.001f || abs(saSum) > 0.001f || abs(stSum) > 0.001f) {
                val br = brSum.coerceIn(-1f, 1f) * 0.45f
                r += br; g += br; b += br
                if (abs(ctSum) > 0.001f) {
                    val cf = 1f + ctSum.coerceIn(-1f, 1f) * 0.75f
                    r = (r - 0.5f) * cf + 0.5f
                    g = (g - 0.5f) * cf + 0.5f
                    b = (b - 0.5f) * cf + 0.5f
                }
                if (abs(saSum) > 0.001f) {
                    val sf = 1f + saSum.coerceIn(-1f, 1f) * 1.1f
                    val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    r = lum + (r - lum) * sf
                    g = lum + (g - lum) * sf
                    b = lum + (b - lum) * sf
                }
                if (blurred != null && abs(stSum) > 0.001f) {
                    val bp = blurred[i]
                    val amount = stSum.coerceIn(-1f, 1f) * 1.35f
                    r += (r - ((bp ushr 16) and 0xFF) / 255f) * amount
                    g += (g - ((bp ushr 8) and 0xFF) / 255f) * amount
                    b += (b - (bp and 0xFF) / 255f) * amount
                }
            }
            out[i] = packArgb(a, r, g, b)
        }
        return out
    }

    /** Neutral-gray eyedropper solver returning `(temperatureOffset, tintOffset)` in `-100..+100`. */
    fun computeNeutralGrayOffsets(r: Int, g: Int, b: Int): Pair<Float, Float> {
        val avg = ((r + g + b) / 3f).coerceAtLeast(1f)
        val temp = ((b - r) / avg * 120f).coerceIn(-100f, 100f)
        val tint = ((g - (r + b) * 0.5f) / avg * 140f).coerceIn(-100f, 100f)
        return temp to tint
    }

    fun applyWhiteBalance(pixels: IntArray, payload: PhotoToolPayload.WhiteBalance): IntArray {
        val temp = payload.temperature.coerceIn(-100f, 100f) / 100f
        val tint = payload.tint.coerceIn(-100f, 100f) / 100f
        if (abs(temp) < 0.001f && abs(tint) < 0.001f) return pixels.copyOf()
        val rGain = (1f + temp * 0.30f + tint * 0.12f).coerceIn(0.6f, 1.45f)
        val gGain = (1f - tint * 0.24f).coerceIn(0.65f, 1.4f)
        val bGain = (1f - temp * 0.30f + tint * 0.12f).coerceIn(0.6f, 1.45f)
        val norm = 1f / (0.2126f * rGain + 0.7152f * gGain + 0.0722f * bGain)
        val rn = rGain * norm; val gn = gGain * norm; val bn = bGain * norm
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            out[i] = packArgb(
                (px ushr 24) and 0xFF,
                (((px ushr 16) and 0xFF) / 255f) * rn,
                (((px ushr 8) and 0xFF) / 255f) * gn,
                ((px and 0xFF) / 255f) * bn
            )
        }
        return out
    }

    fun applyTuneImage(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.TuneImage): IntArray {
        val br = payload.brightness.coerceIn(-100f, 100f) / 100f
        val ct = payload.contrast.coerceIn(-100f, 100f) / 100f
        val sa = payload.saturation.coerceIn(-100f, 100f) / 100f
        val am = payload.ambiance.coerceIn(-100f, 100f) / 100f
        val hi = payload.highlights.coerceIn(-100f, 100f) / 100f
        val sh = payload.shadows.coerceIn(-100f, 100f) / 100f
        val wa = payload.warmth.coerceIn(-100f, 100f) / 100f
        val blurred = if (abs(am) > 0.005f) fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, 0.045f)) else null
        val ctFactor = 1f + ct * 0.75f
        val saFactor = 1f + sa * 1.05f
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f
            var lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            if (blurred != null) {
                val bp = blurred[i]
                val bLum = 0.2126f * (((bp ushr 16) and 0xFF) / 255f) +
                    0.7152f * (((bp ushr 8) and 0xFF) / 255f) +
                    0.0722f * ((bp and 0xFF) / 255f)
                val equalize = (0.5f - bLum) * am * 0.48f
                val detail = (lum - bLum) * am * 0.35f
                r += equalize + detail; g += equalize + detail; b += equalize + detail
                lum = (lum + equalize + detail).coerceIn(0f, 1f)
            }
            if (abs(sh) > 0.001f) {
                val sw = (1f - lum).coerceIn(0f, 1f).let { it * it }
                val delta = sh * 0.45f * sw
                r += delta; g += delta; b += delta
            }
            if (abs(hi) > 0.001f) {
                val hw = lum.coerceIn(0f, 1f).let { it * it }
                val delta = hi * 0.45f * hw
                r += delta; g += delta; b += delta
            }
            if (abs(br) > 0.001f) {
                val db = br * 0.42f
                r += db; g += db; b += db
            }
            if (abs(ct) > 0.001f) {
                r = (r - 0.5f) * ctFactor + 0.5f
                g = (g - 0.5f) * ctFactor + 0.5f
                b = (b - 0.5f) * ctFactor + 0.5f
            }
            if (abs(wa) > 0.001f) {
                r += wa * 0.14f
                b -= wa * 0.14f
            }
            if (abs(sa) > 0.001f) {
                val l2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = l2 + (r - l2) * saFactor
                g = l2 + (g - l2) * saFactor
                b = l2 + (b - l2) * saFactor
            }
            out[i] = packArgb(a, r, g, b)
        }
        return out
    }

    fun applyDetails(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.Details): IntArray {
        val st = payload.structure.coerceIn(-100f, 100f) / 100f
        val sp = payload.sharpening.coerceIn(0f, 100f) / 100f
        if (abs(st) < 0.001f && sp < 0.001f) return pixels.copyOf()
        val midBlur = if (abs(st) > 0.001f) fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, 0.012f)) else null
        val fineBlur = if (sp > 0.001f) fastBoxBlurArgb(pixels, width, height, max(1, radiusForSide(width, height, 0.003f))) else null
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = (px ushr 24) and 0xFF
            var r = ((px ushr 16) and 0xFF) / 255f
            var g = ((px ushr 8) and 0xFF) / 255f
            var b = (px and 0xFF) / 255f
            if (midBlur != null) {
                val mp = midBlur[i]
                val k = st * 1.15f
                r += (r - ((mp ushr 16) and 0xFF) / 255f) * k
                g += (g - ((mp ushr 8) and 0xFF) / 255f) * k
                b += (b - (mp and 0xFF) / 255f) * k
            }
            if (fineBlur != null) {
                val fp = fineBlur[i]
                val k = sp * 1.5f
                r += (r - ((fp ushr 16) and 0xFF) / 255f) * k
                g += (g - ((fp ushr 8) and 0xFF) / 255f) * k
                b += (b - (fp and 0xFF) / 255f) * k
            }
            out[i] = packArgb(a, r, g, b)
        }
        return out
    }

    fun applyVignette(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.Vignette): IntArray {
        val cx = payload.centerX.coerceIn(0f, 1f) * width
        val cy = payload.centerY.coerceIn(0f, 1f) * height
        val rad = (payload.radius.coerceIn(0.15f, 1.2f) * max(width, height) * 0.65f).coerceAtLeast(8f)
        val outer = payload.outerBrightness.coerceIn(-100f, 100f) / 100f
        val inner = payload.innerBrightness.coerceIn(-100f, 100f) / 100f
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            val dy = (y - cy) / rad
            val row = y * width
            for (x in 0 until width) {
                val dx = (x - cx) / rad
                val d = sqrt(dx * dx + dy * dy)
                val innerW = (1f - d).coerceIn(0f, 1f).let { it * it }
                val outerW = (d - 0.55f).coerceIn(0f, 1.2f).let { (it / 1.2f).coerceIn(0f, 1f) }
                val gain = 1f + inner * innerW * 0.55f + outer * outerW * outerW * 0.90f
                val px = pixels[row + x]
                out[row + x] = packArgb(
                    (px ushr 24) and 0xFF,
                    (((px ushr 16) and 0xFF) / 255f) * gain,
                    (((px ushr 8) and 0xFF) / 255f) * gain,
                    ((px and 0xFF) / 255f) * gain
                )
            }
        }
        return out
    }

    fun applyHdrScape(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.HdrScape): IntArray {
        val strength = payload.filterStrength.coerceIn(0f, 100f) / 100f
        val br = payload.brightness.coerceIn(-100f, 100f) / 100f
        val sa = payload.saturation.coerceIn(-100f, 100f) / 100f
        val radRatio = when (payload.style) {
            HdrScapeStyle.FINE -> 0.015f
            HdrScapeStyle.PEOPLE -> 0.032f
            HdrScapeStyle.NATURE -> 0.042f
            HdrScapeStyle.STRONG -> 0.055f
        }
        val styleGain = when (payload.style) {
            HdrScapeStyle.PEOPLE -> 0.72f
            HdrScapeStyle.FINE -> 1.1f
            HdrScapeStyle.NATURE -> 1.0f
            HdrScapeStyle.STRONG -> 1.45f
        }
        val blurred = fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, radRatio))
        val out = IntArray(pixels.size)
        val saFactor = 1f + (sa + strength * 0.25f)
        for (i in pixels.indices) {
            val px = pixels[i]; val bp = blurred[i]
            val r0 = ((px ushr 16) and 0xFF) / 255f
            val g0 = ((px ushr 8) and 0xFF) / 255f
            val b0 = (px and 0xFF) / 255f
            val rb = ((bp ushr 16) and 0xFF) / 255f
            val gb = ((bp ushr 8) and 0xFF) / 255f
            val bb = (bp and 0xFF) / 255f
            val lumB = 0.2126f * rb + 0.7152f * gb + 0.0722f * bb
            val compress = (0.5f - lumB) * strength * 0.55f * styleGain
            val detail = strength * 0.9f * styleGain
            var r = r0 + (r0 - rb) * detail + compress + br * 0.3f
            var g = g0 + (g0 - gb) * detail + compress + br * 0.3f
            var b = b0 + (b0 - bb) * detail + compress + br * 0.3f
            val l2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
            r = l2 + (r - l2) * saFactor
            g = l2 + (g - l2) * saFactor
            b = l2 + (b - l2) * saFactor
            out[i] = packArgb((px ushr 24) and 0xFF, r, g, b)
        }
        return out
    }

    fun applyTonalContrast(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.TonalContrast): IntArray {
        val hiK = payload.highTones.coerceIn(0f, 100f) / 100f
        val midK = payload.midTones.coerceIn(0f, 100f) / 100f
        val loK = payload.lowTones.coerceIn(0f, 100f) / 100f
        val protS = payload.protectShadows.coerceIn(0f, 100f) / 100f
        val protH = payload.protectHighlights.coerceIn(0f, 100f) / 100f
        val blur = fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, 0.018f))
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val px = pixels[i]; val bp = blur[i]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            val rb = ((bp ushr 16) and 0xFF) / 255f
            val gb = ((bp ushr 8) and 0xFF) / 255f
            val bb = (bp and 0xFF) / 255f
            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val wLow = (1f - lum * 2.2f).coerceIn(0f, 1f) * (1f - protS * (1f - lum).coerceIn(0f, 1f) * 0.85f)
            val wHigh = ((lum - 0.52f) * 2.1f).coerceIn(0f, 1f) * (1f - protH * lum * 0.85f)
            val wMid = (1f - abs(lum - 0.5f) * 2f).coerceIn(0f, 1f)
            val gain = (wLow * loK + wMid * midK + wHigh * hiK) * 1.45f
            out[i] = packArgb((px ushr 24) and 0xFF, r + (r - rb) * gain, g + (g - gb) * gain, b + (b - bb) * gain)
        }
        return out
    }

    fun applyCreativeLook(pixels: IntArray, width: Int, height: Int, payload: PhotoToolPayload.CreativeLook): IntArray {
        val fs = payload.filterStrength.coerceIn(0f, 100f) / 100f
        val br = payload.brightness.coerceIn(-100f, 100f) / 100f
        val ct = payload.contrast.coerceIn(-100f, 100f) / 100f
        val sa = payload.saturation.coerceIn(-100f, 100f) / 100f
        val wa = payload.warmth.coerceIn(-100f, 100f) / 100f
        val grain = payload.grain.coerceIn(0f, 100f) / 100f
        val vig = payload.vignette.coerceIn(0f, 100f) / 100f
        val leak = payload.lightLeak.coerceIn(0f, 100f) / 100f
        val scratch = payload.scratches.coerceIn(0f, 100f) / 100f
        val blur = if (payload.family == CreativeLookFamily.DRAMA || payload.family == CreativeLookFamily.GRUNGE) {
            fastBoxBlurArgb(pixels, width, height, radiusForSide(width, height, 0.025f))
        } else null
        val (wr, wg, wb) = when (payload.bwFilter) {
            BwOpticalFilter.NEUTRAL -> Triple(0.299f, 0.587f, 0.114f)
            BwOpticalFilter.RED -> Triple(0.62f, 0.30f, 0.08f)
            BwOpticalFilter.ORANGE -> Triple(0.50f, 0.40f, 0.10f)
            BwOpticalFilter.YELLOW -> Triple(0.42f, 0.48f, 0.10f)
            BwOpticalFilter.GREEN -> Triple(0.18f, 0.68f, 0.14f)
            BwOpticalFilter.BLUE -> Triple(0.14f, 0.28f, 0.58f)
        }
        val out = IntArray(pixels.size)
        val cx = width * 0.5f; val cy = height * 0.5f
        val maxR = hypot(cx, cy).coerceAtLeast(1f)
        for (y in 0 until height) {
            val row = y * width
            val ny = y.toFloat() / height.coerceAtLeast(1)
            for (x in 0 until width) {
                val i = row + x
                val px = pixels[i]
                var r = ((px ushr 16) and 0xFF) / 255f
                var g = ((px ushr 8) and 0xFF) / 255f
                var b = (px and 0xFF) / 255f
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                when (payload.family) {
                    CreativeLookFamily.DRAMA -> {
                        val bp = blur!![i]
                        val rb = ((bp ushr 16) and 0xFF) / 255f
                        val gb = ((bp ushr 8) and 0xFF) / 255f
                        val bb = (bp and 0xFF) / 255f
                        val l2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        val dr = (r + (r - rb) * 0.9f) * (1f - 0.12f)
                        val dg = (g + (g - gb) * 0.9f) * (1f - 0.10f)
                        val db = (b + (b - bb) * 0.9f) * (1f - 0.04f)
                        val satMix = (1f - 0.35f * fs)
                        r = lerp(r, l2 + (dr - l2) * satMix, fs)
                        g = lerp(g, l2 + (dg - l2) * satMix, fs)
                        b = lerp(b, l2 + (db - l2) * satMix, fs)
                    }
                    CreativeLookFamily.GRUNGE -> {
                        val bp = blur!![i]
                        val rb = ((bp ushr 16) and 0xFF) / 255f
                        val gb = ((bp ushr 8) and 0xFF) / 255f
                        val bb = (bp and 0xFF) / 255f
                        r = lerp(r, (r + (r - rb) * 0.7f) * 1.04f + 0.04f, fs)
                        g = lerp(g, (g + (g - gb) * 0.7f) * 0.96f + 0.02f, fs)
                        b = lerp(b, (b + (b - bb) * 0.7f) * 0.85f + 0.01f, fs)
                    }
                    CreativeLookFamily.VINTAGE -> {
                        val fade = 0.08f * fs
                        val tr = r * 0.92f + 0.09f * (1f - lum) + fade
                        val tg = g * 0.89f + 0.04f * lum + fade
                        val tb = b * 0.76f + 0.10f * (1f - lum) + fade
                        r = lerp(r, tr, fs); g = lerp(g, tg, fs); b = lerp(b, tb, fs)
                    }
                    CreativeLookFamily.GRAINY_FILM -> {
                        val lift = 0.04f * fs
                        r = r * (1f - lift) + lift
                        g = g * (1f - lift) + lift
                        b = b * (1f - lift) + lift
                    }
                    CreativeLookFamily.RETROLUX -> {
                        val nx = x.toFloat() / width.coerceAtLeast(1)
                        val leakW = ((1f - nx * 1.25f) * (1f - abs(ny - 0.35f) * 1.6f)).coerceIn(0f, 1f) * leak
                        r += leakW * 0.55f; g += leakW * 0.24f; b += leakW * 0.05f
                        if (scratch > 0.01f) {
                            val colHash = ((x * 374761393 + payload.styleIndex * 668265263) ushr 16) and 0x3FF
                            if (colHash < (scratch * 8f).toInt()) {
                                val sVal = 0.18f * scratch
                                r += sVal; g += sVal; b += sVal
                            }
                        }
                    }
                    CreativeLookFamily.NOIR -> {
                        val mono = (r * 0.35f + g * 0.50f + b * 0.15f).let { m -> (m - 0.5f) * (1f + 0.65f * fs) + 0.5f }
                        val wash = mono * 0.96f
                        r = lerp(r, wash, fs); g = lerp(g, wash, fs); b = lerp(b, wash * 1.03f, fs)
                    }
                    CreativeLookFamily.BW_OPTICAL -> {
                        val mono = (r * wr + g * wg + b * wb).coerceIn(0f, 1f)
                        r = lerp(r, mono, fs); g = lerp(g, mono, fs); b = lerp(b, mono, fs)
                    }
                }
                if (abs(br) > 0.001f) { val d = br * 0.35f; r += d; g += d; b += d }
                if (abs(ct) > 0.001f) {
                    val cf = 1f + ct * 0.7f
                    r = (r - 0.5f) * cf + 0.5f; g = (g - 0.5f) * cf + 0.5f; b = (b - 0.5f) * cf + 0.5f
                }
                if (abs(wa) > 0.001f) { r += wa * 0.14f; b -= wa * 0.14f }
                if (abs(sa) > 0.001f && payload.family != CreativeLookFamily.BW_OPTICAL) {
                    val l2 = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val sf = 1f + sa
                    r = l2 + (r - l2) * sf; g = l2 + (g - l2) * sf; b = l2 + (b - l2) * sf
                }
                if (grain > 0.005f) {
                    val n = (((x * 1973 + y * 9277 + payload.styleIndex * 26699) xor ((x + y) * 31337)) and 0xFF) / 255f - 0.5f
                    val gn = n * grain * 0.22f
                    r += gn; g += gn; b += gn
                }
                if (vig > 0.005f) {
                    val d = hypot(x - cx, y - cy) / maxR
                    val vg = 1f - (d * d * vig * 0.68f).coerceIn(0f, 0.85f)
                    r *= vg; g *= vg; b *= vg
                }
                out[i] = packArgb((px ushr 24) and 0xFF, r, g, b)
            }
        }
        return out
    }

    /** Fast separable 2-pass `O(W*H)` box blur on ARGB `IntArray` buffers (pure JVM). */
    fun fastBoxBlurArgb(src: IntArray, width: Int, height: Int, radius: Int): IntArray {
        val r = radius.coerceIn(1, max(1, min(width, height) / 2))
        val cur = src.copyOf()
        val tmp = IntArray(src.size)
        val div = r * 2 + 1
        repeat(2) {
            for (y in 0 until height) {
                var rSum = 0; var gSum = 0; var bSum = 0
                val row = y * width
                for (dx in -r..r) {
                    val px = cur[row + dx.coerceIn(0, width - 1)]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF
                }
                for (x in 0 until width) {
                    tmp[row + x] = (cur[row + x] and (0xFF shl 24)) or
                        ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val pOut = cur[row + (x - r).coerceIn(0, width - 1)]
                    val pIn = cur[row + (x + r + 1).coerceIn(0, width - 1)]
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            for (x in 0 until width) {
                var rSum = 0; var gSum = 0; var bSum = 0
                for (dy in -r..r) {
                    val px = tmp[dy.coerceIn(0, height - 1) * width + x]
                    rSum += (px ushr 16) and 0xFF; gSum += (px ushr 8) and 0xFF; bSum += px and 0xFF
                }
                for (y in 0 until height) {
                    val idx = y * width + x
                    cur[idx] = (tmp[idx] and (0xFF shl 24)) or
                        ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                    val pOut = tmp[(y - r).coerceIn(0, height - 1) * width + x]
                    val pIn = tmp[(y + r + 1).coerceIn(0, height - 1) * width + x]
                    rSum += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    gSum += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    bSum += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
        }
        return cur
    }

    internal fun radiusForSide(w: Int, h: Int, ratio: Float): Int =
        (max(w, h) * ratio).roundToInt().coerceIn(1, 36)

    internal fun packArgb(a: Int, r: Float, g: Float, b: Float): Int =
        (a.coerceIn(0, 255) shl 24) or
            ((r * 255f).roundToInt().coerceIn(0, 255) shl 16) or
            ((g * 255f).roundToInt().coerceIn(0, 255) shl 8) or
            (b * 255f).roundToInt().coerceIn(0, 255)

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
