package com.danielsapps.suite1337.core.studio.raw

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Pure-JVM composable local adjustment mask engine supporting:
 * - AI raster masks (`AI_SUBJECT`, `AI_SKY_BACKGROUND`, `TAP_SELECT_OBJECT`)
 * - Procedural masks (`LINEAR_GRADIENT`, `RADIAL_GRADIENT`, `COLOR_RANGE`, `LUMINANCE_RANGE`)
 * - Boolean composition (`ADD`, `SUBTRACT`, `INTERSECT`, component & mask `Invert`) clamped `[0f..1f]`
 * - Independent per-mask Exposure, WB, Contrast, Saturation, HSL, RGB Curves & Sharpness
 */
object RawLocalMaskEngine {

    fun evaluateComponentMask(
        component: LocalMaskComponent,
        rgbFloat: FloatArray,
        width: Int,
        height: Int
    ): FloatArray {
        val total = width * height
        if (total <= 0) return FloatArray(0)
        val raw = when (component.kind) {
            LocalMaskSourceKind.AI_SUBJECT,
            LocalMaskSourceKind.AI_SKY_BACKGROUND,
            LocalMaskSourceKind.TAP_SELECT_OBJECT -> {
                val decoded = component.decodeRasterAlpha()
                if (decoded.isEmpty() || component.rasterWidth <= 0 || component.rasterHeight <= 0) {
                    FloatArray(total)
                } else {
                    resampleBilinear(decoded, component.rasterWidth, component.rasterHeight, width, height)
                }
            }
            LocalMaskSourceKind.LINEAR_GRADIENT -> evaluateLinearGradient(component, width, height)
            LocalMaskSourceKind.RADIAL_GRADIENT -> evaluateRadialGradient(component, width, height)
            LocalMaskSourceKind.COLOR_RANGE -> evaluateColorRange(component, rgbFloat, total)
            LocalMaskSourceKind.LUMINANCE_RANGE -> evaluateLuminanceRange(component, rgbFloat, total)
        }
        if (component.inverted) {
            for (i in 0 until total) raw[i] = (1f - raw[i]).coerceIn(0f, 1f)
        } else {
            for (i in 0 until total) raw[i] = raw[i].coerceIn(0f, 1f)
        }
        return raw
    }

    /**
     * Composes [components] sequentially using Boolean `ADD` / `SUBTRACT` / `INTERSECT`,
     * applying optional top-level [topInverted] and [opacity], strictly clamped in `[0f..1f]`.
     */
    fun composeBooleanMasks(
        components: List<LocalMaskComponent>,
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        topInverted: Boolean = false,
        opacity: Float = 1f
    ): FloatArray {
        val total = width * height
        if (total <= 0 || components.isEmpty()) return FloatArray(max(0, total))
        val acc = FloatArray(total)
        var initialized = false
        for (cmp in components) {
            val layer = evaluateComponentMask(cmp, rgbFloat, width, height)
            if (!initialized) {
                if (cmp.op == MaskBooleanOp.SUBTRACT) {
                    for (i in 0 until total) acc[i] = (1f - layer[i]).coerceIn(0f, 1f)
                } else {
                    System.arraycopy(layer, 0, acc, 0, total)
                }
                initialized = true
                continue
            }
            when (cmp.op) {
                MaskBooleanOp.ADD -> {
                    for (i in 0 until total) acc[i] = (acc[i] + layer[i]).coerceIn(0f, 1f)
                }
                MaskBooleanOp.SUBTRACT -> {
                    for (i in 0 until total) acc[i] = (acc[i] - layer[i]).coerceIn(0f, 1f)
                }
                MaskBooleanOp.INTERSECT -> {
                    for (i in 0 until total) acc[i] = (acc[i] * layer[i]).coerceIn(0f, 1f)
                }
            }
        }
        val safeOp = opacity.coerceIn(0f, 1f)
        for (i in 0 until total) {
            val v = if (topInverted) 1f - acc[i] else acc[i]
            acc[i] = (v * safeOp).coerceIn(0f, 1f)
        }
        return acc
    }

    fun applyLocalMasksFloatRgb(
        rgbFloat: FloatArray,
        width: Int,
        height: Int,
        masks: List<NamedLocalMask>
    ) {
        val active = masks.filter { it.enabled && it.components.isNotEmpty() && it.opacity > 0.005f && !it.adjustments.isIdentity }
        if (active.isEmpty() || width <= 0 || height <= 0) return
        val total = width * height
        val wbMul = FloatArray(3)
        for (mask in active) {
            val weights = composeBooleanMasks(
                components = mask.components,
                rgbFloat = rgbFloat,
                width = width,
                height = height,
                topInverted = mask.inverted,
                opacity = mask.opacity
            )
            val adj = mask.adjustments.sanitized()
            val work = rgbFloat.copyOf()
            val hasBasic = abs(adj.exposureEv) > 0.005f || abs(adj.tempShift) > 0.005f ||
                abs(adj.tintShift) > 0.005f || abs(adj.contrast) > 0.005f || abs(adj.saturation) > 0.005f
            if (hasBasic) {
                val expMul = 2.0.pow(adj.exposureEv.toDouble()).toFloat()
                RawTileMathProcessor.kelvinAndTintMultipliers(
                    tempKelvin = (6500 + (adj.tempShift * 3500f).toInt()).coerceIn(2000, 12000),
                    tint = adj.tintShift * 100f,
                    outMul = wbMul
                )
                val ctGain = 1f + adj.contrast * 0.65f
                val satGain = 1f + adj.saturation
                for (i in 0 until total) {
                    val j = i * 3
                    var r = work[j]; var g = work[j + 1]; var b = work[j + 2]
                    if (abs(adj.exposureEv) > 0.005f || abs(adj.tempShift) > 0.005f || abs(adj.tintShift) > 0.005f) {
                        r = RawTileMathProcessor.linearToSrgb(RawTileMathProcessor.srgbToLinear(r) * expMul * wbMul[0])
                        g = RawTileMathProcessor.linearToSrgb(RawTileMathProcessor.srgbToLinear(g) * expMul * wbMul[1])
                        b = RawTileMathProcessor.linearToSrgb(RawTileMathProcessor.srgbToLinear(b) * expMul * wbMul[2])
                    }
                    if (abs(adj.contrast) > 0.005f) {
                        r = ((r - 0.5f) * ctGain + 0.5f).coerceIn(0f, 1f)
                        g = ((g - 0.5f) * ctGain + 0.5f).coerceIn(0f, 1f)
                        b = ((b - 0.5f) * ctGain + 0.5f).coerceIn(0f, 1f)
                    }
                    if (abs(adj.saturation) > 0.005f) {
                        val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        r = (lum + (r - lum) * satGain).coerceIn(0f, 1f)
                        g = (lum + (g - lum) * satGain).coerceIn(0f, 1f)
                        b = (lum + (b - lum) * satGain).coerceIn(0f, 1f)
                    }
                    work[j] = r; work[j + 1] = g; work[j + 2] = b
                }
            }
            val curveLuts = if (adj.curves.isIdentity) null else RawLightroomGradingEngine.RgbCurvesLutSet.fromParams(adj.curves)
            RawLightroomGradingEngine.applyGradingToFloatRgbTile(work, total, adj.hsl, null, curveLuts)
            if (adj.sharpness > 0.005f && width > 2 && height > 2) {
                val lum = FloatArray(total) { i ->
                    val j = i * 3
                    0.2126f * work[j] + 0.7152f * work[j + 1] + 0.0722f * work[j + 2]
                }
                val blur = RawDehazeAndOpticsEngine.separableBoxBlurScalar(lum, width, height, 1)
                val k = adj.sharpness * 1.35f
                for (i in 0 until total) {
                    val d = (lum[i] - blur[i]) * k
                    val j = i * 3
                    work[j] = (work[j] + d).coerceIn(0f, 1f)
                    work[j + 1] = (work[j + 1] + d).coerceIn(0f, 1f)
                    work[j + 2] = (work[j + 2] + d).coerceIn(0f, 1f)
                }
            }
            for (i in 0 until total) {
                val w = weights[i]
                if (w <= 0.001f) continue
                val j = i * 3
                val inv = 1f - w
                rgbFloat[j] = (rgbFloat[j] * inv + work[j] * w).coerceIn(0f, 1f)
                rgbFloat[j + 1] = (rgbFloat[j + 1] * inv + work[j + 1] * w).coerceIn(0f, 1f)
                rgbFloat[j + 2] = (rgbFloat[j + 2] * inv + work[j + 2] * w).coerceIn(0f, 1f)
            }
        }
    }

    private fun evaluateLinearGradient(c: LocalMaskComponent, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val dx = c.endX - c.startX
        val dy = c.endY - c.startY
        val lenSq = max(1e-5f, dx * dx + dy * dy)
        val denomX = max(1, w - 1).toFloat()
        val denomY = max(1, h - 1).toFloat()
        for (y in 0 until h) {
            val ny = y / denomY
            val off = y * w
            for (x in 0 until w) {
                val nx = x / denomX
                val proj = ((nx - c.startX) * dx + (ny - c.startY) * dy) / lenSq
                out[off + x] = (1f - smoothstep(0f, 1f, proj)).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun evaluateRadialGradient(c: LocalMaskComponent, w: Int, h: Int): FloatArray {
        val out = FloatArray(w * h)
        val rx = max(0.02f, c.radiusX)
        val ry = max(0.02f, c.radiusY)
        val inner = (1f - c.feather.coerceIn(0.02f, 0.98f)).coerceIn(0f, 0.96f)
        val denomX = max(1, w - 1).toFloat()
        val denomY = max(1, h - 1).toFloat()
        for (y in 0 until h) {
            val ey = (y / denomY - c.centerY) / ry
            val off = y * w
            for (x in 0 until w) {
                val ex = (x / denomX - c.centerX) / rx
                val d = sqrt(ex * ex + ey * ey)
                out[off + x] = (1f - smoothstep(inner, 1f, d)).coerceIn(0f, 1f)
            }
        }
        return out
    }

    private fun evaluateColorRange(c: LocalMaskComponent, rgbFloat: FloatArray, total: Int): FloatArray {
        val out = FloatArray(total)
        val hsl = FloatArray(3)
        val tol = max(6f, c.hueToleranceDeg)
        val sigma = tol * 0.55f
        for (i in 0 until total) {
            val j = i * 3
            RawLightroomGradingEngine.rgbToHsl(rgbFloat[j], rgbFloat[j + 1], rgbFloat[j + 2], hsl)
            val dH = RawLightroomGradingEngine.circularHueDistanceDeg(hsl[0], c.targetHueDeg)
            val wHue = exp(-(dH * dH) / (2f * sigma * sigma))
            val wSat = smoothstep(max(0f, c.satMin - 0.08f), c.satMin + 0.08f, hsl[1])
            out[i] = (wHue * wSat).coerceIn(0f, 1f)
        }
        return out
    }

    private fun evaluateLuminanceRange(c: LocalMaskComponent, rgbFloat: FloatArray, total: Int): FloatArray {
        val out = FloatArray(total)
        val lo = min(c.lumaMin, c.lumaMax).coerceIn(0f, 1f)
        val hi = max(c.lumaMin, c.lumaMax).coerceIn(0f, 1f)
        val f = max(0.01f, c.lumaFeather)
        for (i in 0 until total) {
            val j = i * 3
            val lum = (0.2126f * rgbFloat[j] + 0.7152f * rgbFloat[j + 1] + 0.0722f * rgbFloat[j + 2]).coerceIn(0f, 1f)
            val wLo = if (lo <= 0.001f) 1f else smoothstep(lo - f, lo, lum)
            val wHi = if (hi >= 0.999f) 1f else 1f - smoothstep(hi, hi + f, lum)
            out[i] = (wLo * wHi).coerceIn(0f, 1f)
        }
        return out
    }

    private fun resampleBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        if (sw == dw && sh == dh && src.size >= sw * sh) return src.copyOf(sw * sh)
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

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(1e-5f, edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
