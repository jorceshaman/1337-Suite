package com.danielsapps.suite1337.core.studio.photo.stack

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-JVM PatchMatch exemplar texture synthesis / healing, Lens Blur / Tilt-Shift,
 * Motion Blur (`Directional`, `Radial`, `Zoom`), and 7-mode Double Exposure compositor.
 */
object PatchMatchAndBlurEngine {

    fun rasterizeHealStrokesToMask(width: Int, height: Int, strokes: List<HealStroke>): BooleanArray {
        val mask = BooleanArray(width * height)
        if (width <= 0 || height <= 0 || strokes.isEmpty()) return mask
        val diag = hypot(width.toFloat(), height.toFloat())
        for (stroke in strokes) {
            val rPx = (stroke.radiusNorm.coerceIn(0.005f, 0.2f) * diag * 0.5f).coerceAtLeast(2f)
            val rSq = rPx * rPx
            val pts = stroke.points
            if (pts.isEmpty()) continue
            for (i in pts.indices) {
                val p0 = pts[i]
                val p1 = if (i + 1 < pts.size) pts[i + 1] else p0
                val x0 = p0.x * (width - 1); val y0 = p0.y * (height - 1)
                val x1 = p1.x * (width - 1); val y1 = p1.y * (height - 1)
                val steps = max(1, (hypot(x1 - x0, y1 - y0) / (rPx * 0.35f)).roundToInt())
                for (s in 0..steps) {
                    val t = s.toFloat() / steps
                    val cx = x0 + (x1 - x0) * t
                    val cy = y0 + (y1 - y0) * t
                    val lx = (cx - rPx).toInt().coerceAtLeast(0)
                    val rx = (cx + rPx).toInt().coerceAtMost(width - 1)
                    val ty = (cy - rPx).toInt().coerceAtLeast(0)
                    val by = (cy + rPx).toInt().coerceAtMost(height - 1)
                    for (y in ty..by) {
                        val dy = y - cy
                        val row = y * width
                        for (x in lx..rx) {
                            val dx = x - cx
                            if (dx * dx + dy * dy <= rSq) mask[row + x] = true
                        }
                    }
                }
            }
        }
        return mask
    }

    /**
     * Fast exemplar PatchMatch texture synthesis filling `true` pixels in [mask] from valid
     * neighboring pixels. Works over a padded ROI clamped to [maxWorkSide] for bounded latency.
     */
    fun inpaintPatchMatch(
        pixels: IntArray,
        width: Int,
        height: Int,
        mask: BooleanArray,
        maxWorkSide: Int = 320
    ): IntArray {
        val out = pixels.copyOf()
        var minX = width; var minY = height; var maxX = -1; var maxY = -1
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                if (mask[row + x]) {
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) return out

        val pad = max(24, max(maxX - minX, maxY - minY) / 2).coerceAtMost(128)
        val roiL = (minX - pad).coerceAtLeast(0)
        val roiT = (minY - pad).coerceAtLeast(0)
        val roiR = (maxX + pad).coerceAtMost(width - 1)
        val roiB = (maxY + pad).coerceAtMost(height - 1)
        val roiW = roiR - roiL + 1
        val roiH = roiB - roiT + 1

        val scale = if (max(roiW, roiH) > maxWorkSide) maxWorkSide.toFloat() / max(roiW, roiH).toFloat() else 1f
        val workW = (roiW * scale).roundToInt().coerceAtLeast(8)
        val workH = (roiH * scale).roundToInt().coerceAtLeast(8)
        val workPx = IntArray(workW * workH)
        val workMask = BooleanArray(workW * workH)

        for (y in 0 until workH) {
            val sy = (roiT + (y / scale).roundToInt()).coerceIn(roiT, roiB)
            for (x in 0 until workW) {
                val sx = (roiL + (x / scale).roundToInt()).coerceIn(roiL, roiR)
                workPx[y * workW + x] = pixels[sy * width + sx]
                workMask[y * workW + x] = mask[sy * width + sx]
            }
        }

        val healedWork = runPatchMatchRoi(workPx, workW, workH, workMask)

        for (y in roiT..roiB) {
            val wy = ((y - roiT) * scale).roundToInt().coerceIn(0, workH - 1)
            val row = y * width
            for (x in roiL..roiR) {
                val idx = row + x
                if (!mask[idx]) continue
                val wx = ((x - roiL) * scale).roundToInt().coerceIn(0, workW - 1)
                out[idx] = healedWork[wy * workW + wx]
            }
        }
        return out
    }

    private fun runPatchMatchRoi(src: IntArray, w: Int, h: Int, mask: BooleanArray): IntArray {
        val buf = src.copyOf()
        val known = BooleanArray(mask.size) { !mask[it] }
        val knownCount = known.count { it }
        if (knownCount == 0) return buf

        // Collect candidate valid source coordinates
        val validXs = IntArray(knownCount)
        val validYs = IntArray(knownCount)
        var ptr = 0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (known[row + x]) { validXs[ptr] = x; validYs[ptr] = y; ptr++ }
            }
        }

        // Step 1: Inward onion-peel boundary diffusion initialization
        val filled = known.copyOf()
        val pending = ArrayList<Int>()
        for (iter in 0 until max(w, h)) {
            pending.clear()
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    val idx = row + x
                    if (filled[idx]) continue
                    var rS = 0; var gS = 0; var bS = 0; var c = 0
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny !in 0 until h) continue
                        for (dx in -1..1) {
                            val nx = x + dx
                            if (nx !in 0 until w) continue
                            val nIdx = ny * w + nx
                            if (filled[nIdx]) {
                                val p = buf[nIdx]
                                rS += (p ushr 16) and 0xFF; gS += (p ushr 8) and 0xFF; bS += p and 0xFF; c++
                            }
                        }
                    }
                    if (c > 0) {
                        buf[idx] = (0xFF shl 24) or ((rS / c) shl 16) or ((gS / c) shl 8) or (bS / c)
                        pending.add(idx)
                    }
                }
            }
            if (pending.isEmpty()) break
            for (idx in pending) filled[idx] = true
        }

        // Step 2: Deterministic PatchMatch refinement matching unknown patches against strictly known source patches
        val patchR = 2
        val rng = Random(133742)
        val nnfX = IntArray(w * h)
        val nnfY = IntArray(w * h)
        val nnfErr = LongArray(w * h) { Long.MAX_VALUE }
        val maskedCoords = ArrayList<Int>()
        for (i in mask.indices) {
            if (mask[i]) {
                val pick = rng.nextInt(knownCount)
                nnfX[i] = validXs[pick]
                nnfY[i] = validYs[pick]
                maskedCoords.add(i)
            }
        }
        if (maskedCoords.isEmpty()) return buf

        fun patchError(x: Int, y: Int, sx: Int, sy: Int): Long {
            if (sx < patchR || sy < patchR || sx >= w - patchR || sy >= h - patchR) return Long.MAX_VALUE
            var err = 0L
            for (dy in -patchR..patchR) {
                val yA = (y + dy).coerceIn(0, h - 1)
                val yB = sy + dy
                for (dx in -patchR..patchR) {
                    val xB = sx + dx
                    if (mask[yB * w + xB]) return Long.MAX_VALUE // source patch must be fully valid
                    val xA = (x + dx).coerceIn(0, w - 1)
                    val pA = buf[yA * w + xA]
                    val pB = src[yB * w + xB]
                    val dr = ((pA ushr 16) and 0xFF) - ((pB ushr 16) and 0xFF)
                    val dg = ((pA ushr 8) and 0xFF) - ((pB ushr 8) and 0xFF)
                    val db = (pA and 0xFF) - (pB and 0xFF)
                    err += (dr * dr + dg * dg + db * db).toLong()
                }
            }
            return err
        }

        // Only allow strictly interior valid patches if enough exist
        val hasInterior = (0 until knownCount).any {
            val vx = validXs[it]; val vy = validYs[it]
            vx >= patchR && vy >= patchR && vx < w - patchR && vy < h - patchR
        }
        if (!hasInterior) return buf

        val result = buf.copyOf()
        for (pass in 0 until 3) {
            val forward = (pass % 2 == 0)
            val indices = if (forward) maskedCoords else maskedCoords.asReversed()
            for (idx in indices) {
                val x = idx % w
                val y = idx / w
                var bestX = nnfX[idx]; var bestY = nnfY[idx]
                var bestE = patchError(x, y, bestX, bestY)
                // Propagation from neighbor
                val d = if (forward) -1 else 1
                val nx = x + d
                if (nx in 0 until w && mask[y * w + nx]) {
                    val candX = nnfX[y * w + nx] - d
                    val candY = nnfY[y * w + nx]
                    val e = patchError(x, y, candX, candY)
                    if (e < bestE) { bestE = e; bestX = candX; bestY = candY }
                }
                val ny = y + d
                if (ny in 0 until h && mask[ny * w + x]) {
                    val candX = nnfX[ny * w + x]
                    val candY = nnfY[ny * w + x] - d
                    val e = patchError(x, y, candX, candY)
                    if (e < bestE) { bestE = e; bestX = candX; bestY = candY }
                }
                // Shrinking random search
                var radius = max(w, h) / 2
                while (radius >= 2) {
                    val candX = (bestX + rng.nextInt(-radius, radius + 1)).coerceIn(patchR, w - patchR - 1)
                    val candY = (bestY + rng.nextInt(-radius, radius + 1)).coerceIn(patchR, h - patchR - 1)
                    val e = patchError(x, y, candX, candY)
                    if (e < bestE) { bestE = e; bestX = candX; bestY = candY }
                    radius /= 2
                }
                nnfX[idx] = bestX; nnfY[idx] = bestY; nnfErr[idx] = bestE
                if (bestE < Long.MAX_VALUE) {
                    result[idx] = src[bestY * w + bestX]
                }
            }
            for (idx in maskedCoords) buf[idx] = result[idx]
        }
        return buf
    }

    /** Elliptical or Linear Tilt-Shift Lens Blur with smooth transition and optional vignette. */
    fun applyLensBlur(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.LensBlur
    ): IntArray {
        val blurPx = PhotoColorAndUPointEngine.radiusForSide(width, height, (payload.blurStrength.coerceIn(0f, 100f) / 100f) * 0.025f)
        val blurred = PhotoColorAndUPointEngine.fastBoxBlurArgb(pixels, width, height, blurPx)
        val cx = payload.centerX.coerceIn(0f, 1f) * width
        val cy = payload.centerY.coerceIn(0f, 1f) * height
        val rad = (payload.radius.coerceIn(0.08f, 0.85f) * min(width, height)).coerceAtLeast(8f)
        val trans = (payload.transition.coerceIn(0.05f, 0.7f) * min(width, height)).coerceAtLeast(6f)
        val radAngle = Math.toRadians(payload.angleDeg.toDouble())
        val cosA = cos(radAngle).toFloat(); val sinA = sin(radAngle).toFloat()
        val vig = payload.vignetteStrength.coerceIn(0f, 100f) / 100f
        val out = IntArray(pixels.size)
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val dx = x - cx; val dy = y - cy
                val d = when (payload.shape) {
                    LensBlurShape.ELLIPTICAL -> sqrt(dx * dx + dy * dy)
                    LensBlurShape.LINEAR_TILT_SHIFT -> abs(-dx * sinA + dy * cosA)
                }
                val t = ((d - rad) / trans).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                val aPx = pixels[row + x]; val bPx = blurred[row + x]
                var r = lerp(((aPx ushr 16) and 0xFF) / 255f, ((bPx ushr 16) and 0xFF) / 255f, t)
                var g = lerp(((aPx ushr 8) and 0xFF) / 255f, ((bPx ushr 8) and 0xFF) / 255f, t)
                var b = lerp((aPx and 0xFF) / 255f, (bPx and 0xFF) / 255f, t)
                if (vig > 0.01f) {
                    val vGain = 1f - t * vig * 0.45f
                    r *= vGain; g *= vGain; b *= vGain
                }
                out[row + x] = PhotoColorAndUPointEngine.packArgb((aPx ushr 24) and 0xFF, r, g, b)
            }
        }
        return out
    }

    /** 13-tap Directional, Radial Spin, or Zoom Burst Motion Blur. */
    fun applyMotionBlur(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.MotionBlur
    ): IntArray {
        val str = payload.strength.coerceIn(0f, 100f) / 100f
        if (str <= 0.005f) return pixels.copyOf()
        val taps = 13
        val half = taps / 2
        val cx = payload.centerX.coerceIn(0f, 1f) * width
        val cy = payload.centerY.coerceIn(0f, 1f) * height
        val clearR = (payload.clearCenterRadius.coerceIn(0f, 0.7f) * min(width, height)).coerceAtLeast(1f)
        val maxSide = max(width, height).toFloat()
        val angleRad = Math.toRadians(payload.angleDeg.toDouble())
        val dirX = cos(angleRad).toFloat() * str * maxSide * 0.06f
        val dirY = sin(angleRad).toFloat() * str * maxSide * 0.06f
        val spinAngle = (str * 0.35 * PI).toFloat()
        val zoomSpan = str * 0.22f
        val out = IntArray(pixels.size)

        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val dx = x - cx; val dy = y - cy
                val dist = sqrt(dx * dx + dy * dy)
                val maskW = if (payload.mode == MotionBlurMode.DIRECTIONAL) 1f
                else ((dist - clearR) / (clearR * 0.8f + 8f)).coerceIn(0f, 1f)
                if (maskW <= 0.01f) { out[row + x] = pixels[row + x]; continue }
                var rS = 0f; var gS = 0f; var bS = 0f
                for (k in -half..half) {
                    val u = k.toFloat() / half.coerceAtLeast(1) * maskW
                    val sx: Double; val sy: Double
                    when (payload.mode) {
                        MotionBlurMode.DIRECTIONAL -> {
                            sx = (x + dirX * u).toDouble(); sy = (y + dirY * u).toDouble()
                        }
                        MotionBlurMode.RADIAL_SPIN -> {
                            val theta = spinAngle * u
                            val c = cos(theta); val s = sin(theta)
                            sx = (cx + dx * c - dy * s).toDouble(); sy = (cy + dx * s + dy * c).toDouble()
                        }
                        MotionBlurMode.ZOOM_BURST -> {
                            val sc = 1f - zoomSpan * u
                            sx = (cx + dx * sc).toDouble(); sy = (cy + dy * sc).toDouble()
                        }
                    }
                    val sp = PerspectiveAndExpandEngine.sampleBilinear(
                        pixels, width, height,
                        sx.coerceIn(0.0, (width - 1).toDouble()),
                        sy.coerceIn(0.0, (height - 1).toDouble())
                    )
                    rS += (sp ushr 16) and 0xFF; gS += (sp ushr 8) and 0xFF; bS += sp and 0xFF
                }
                val a = (pixels[row + x] ushr 24) and 0xFF
                out[row + x] = (a shl 24) or
                    ((rS / taps).roundToInt().coerceIn(0, 255) shl 16) or
                    ((gS / taps).roundToInt().coerceIn(0, 255) shl 8) or
                    (bS / taps).roundToInt().coerceIn(0, 255)
            }
        }
        return out
    }

    /** Exact pure-JVM per-pixel blend math for all 7 Double Exposure blend modes. */
    fun blendPixel(
        baseArgb: Int,
        overArgb: Int,
        mode: DoubleExposureBlendMode,
        opacity: Float
    ): Int {
        val alpha = opacity.coerceIn(0f, 1f) * (((overArgb ushr 24) and 0xFF) / 255f)
        val br = ((baseArgb ushr 16) and 0xFF) / 255f
        val bg = ((baseArgb ushr 8) and 0xFF) / 255f
        val bb = (baseArgb and 0xFF) / 255f
        val or = ((overArgb ushr 16) and 0xFF) / 255f
        val og = ((overArgb ushr 8) and 0xFF) / 255f
        val ob = (overArgb and 0xFF) / 255f
        fun ch(b: Float, o: Float): Float = when (mode) {
            DoubleExposureBlendMode.DEFAULT -> o
            DoubleExposureBlendMode.LIGHTEN -> max(b, o)
            DoubleExposureBlendMode.DARKEN -> min(b, o)
            DoubleExposureBlendMode.ADD -> min(1f, b + o)
            DoubleExposureBlendMode.SUBTRACT -> max(0f, b - o)
            DoubleExposureBlendMode.MULTIPLY -> b * o
            DoubleExposureBlendMode.OVERLAY -> if (b < 0.5f) 2f * b * o else 1f - 2f * (1f - b) * (1f - o)
        }
        return PhotoColorAndUPointEngine.packArgb(
            (baseArgb ushr 24) and 0xFF,
            lerp(br, ch(br, or), alpha),
            lerp(bg, ch(bg, og), alpha),
            lerp(bb, ch(bb, ob), alpha)
        )
    }

    /** Applies a transformed Double Exposure overlay image onto the base image buffer. */
    fun applyDoubleExposure(
        basePixels: IntArray,
        baseW: Int,
        baseH: Int,
        overPixels: IntArray?,
        overW: Int,
        overH: Int,
        payload: PhotoToolPayload.DoubleExposure
    ): IntArray {
        if (overPixels == null || overW <= 0 || overH <= 0) return basePixels.copyOf()
        val op = (payload.opacity.coerceIn(0f, 100f) / 100f)
        if (op <= 0.002f) return basePixels.copyOf()
        val sc = payload.scale.coerceIn(0.25f, 4f)
        val cxB = baseW * 0.5 + payload.offsetX * baseW
        val cyB = baseH * 0.5 + payload.offsetY * baseH
        val rad = -Math.toRadians(payload.rotationDeg.toDouble())
        val cosR = cos(rad); val sinR = sin(rad)
        val fitScale = max(baseW.toDouble() / overW.toDouble(), baseH.toDouble() / overH.toDouble()) * sc
        val invFit = 1.0 / fitScale
        val cxO = overW * 0.5; val cyO = overH * 0.5
        val out = basePixels.copyOf()
        for (y in 0 until baseH) {
            val dy = y - cyB
            val row = y * baseW
            for (x in 0 until baseW) {
                val dx = x - cxB
                val ox = cxO + (dx * cosR - dy * sinR) * invFit
                val oy = cyO + (dx * sinR + dy * cosR) * invFit
                if (ox < 0.0 || oy < 0.0 || ox > overW - 1.0 || oy > overH - 1.0) continue
                val overArgb = PerspectiveAndExpandEngine.sampleBilinear(overPixels, overW, overH, ox, oy)
                out[row + x] = blendPixel(basePixels[row + x], overArgb, payload.blendMode, op)
            }
        }
        return out
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
