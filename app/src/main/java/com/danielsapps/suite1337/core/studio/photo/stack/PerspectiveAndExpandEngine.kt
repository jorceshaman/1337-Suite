package com.danielsapps.suite1337.core.studio.photo.stack

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

data class PerspectiveWarpResult(
    val pixels: IntArray,
    val width: Int,
    val height: Int,
    val outOfBoundsMask: BooleanArray,
    val outOfBoundsCount: Int
)

/**
 * Pure-JVM 4-Way Perspective homography solver, Sobel auto-horizon detector,
 * Expand Canvas smart outpainting, and creative Frame borders.
 */
object PerspectiveAndExpandEngine {

    val IDENTITY_H = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    /** Builds the 4 destination corners `[tlX,tlY, trX,trY, brX,brY, blX,blY]` in pixel space. */
    fun buildDestinationQuad(
        width: Int,
        height: Int,
        payload: PhotoToolPayload.Perspective
    ): DoubleArray {
        val w = (width - 1).coerceAtLeast(1).toDouble()
        val h = (height - 1).coerceAtLeast(1).toDouble()
        val cx = w * 0.5
        val cy = h * 0.5
        val tx = (payload.tiltX.coerceIn(-100f, 100f) / 100.0) * 0.28
        val ty = (payload.tiltY.coerceIn(-100f, 100f) / 100.0) * 0.28
        val sx = 1.0 + (payload.scaleX.coerceIn(-100f, 100f) / 100.0) * 0.45
        val sy = 1.0 + (payload.scaleY.coerceIn(-100f, 100f) / 100.0) * 0.45
        val rad = Math.toRadians(payload.rotateDeg.coerceIn(-45f, 45f).toDouble())
        val cosR = cos(rad)
        val sinR = sin(rad)

        val baseCorners = doubleArrayOf(
            // TL, TR, BR, BL with keystone tilt pinching
            w * max(0.0, ty) + payload.freeTopLeftX * w,
            h * max(0.0, tx) + payload.freeTopLeftY * h,
            w - w * max(0.0, ty) + payload.freeTopRightX * w,
            h * max(0.0, -tx) + payload.freeTopRightY * h,
            w - w * max(0.0, -ty) + payload.freeBottomRightX * w,
            h - h * max(0.0, -tx) + payload.freeBottomRightY * h,
            w * max(0.0, -ty) + payload.freeBottomLeftX * w,
            h - h * max(0.0, tx) + payload.freeBottomLeftY * h
        )

        val out = DoubleArray(8)
        for (i in 0 until 4) {
            val dx = (baseCorners[i * 2] - cx) * sx
            val dy = (baseCorners[i * 2 + 1] - cy) * sy
            out[i * 2] = cx + dx * cosR - dy * sinR
            out[i * 2 + 1] = cy + dx * sinR + dy * cosR
        }
        return out
    }

    /** Exact row-major `3x3` homography (`h[8] = 1.0`) mapping `dstQuad -> srcQuad` via 8x8 Gaussian elimination. */
    fun solveHomography8x8(dstQuad: DoubleArray, srcQuad: DoubleArray): DoubleArray {
        if (dstQuad.size != 8 || srcQuad.size != 8) return IDENTITY_H.copyOf()
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val dx = dstQuad[i * 2]
            val dy = dstQuad[i * 2 + 1]
            val sx = srcQuad[i * 2]
            val sy = srcQuad[i * 2 + 1]
            val r0 = i * 2
            a[r0][0] = dx; a[r0][1] = dy; a[r0][2] = 1.0
            a[r0][6] = -dx * sx; a[r0][7] = -dy * sx; a[r0][8] = sx
            val r1 = r0 + 1
            a[r1][3] = dx; a[r1][4] = dy; a[r1][5] = 1.0
            a[r1][6] = -dx * sy; a[r1][7] = -dy * sy; a[r1][8] = sy
        }
        for (col in 0 until 8) {
            var pivot = col
            var best = abs(a[col][col])
            for (row in col + 1 until 8) {
                val cand = abs(a[row][col])
                if (cand > best) { best = cand; pivot = row }
            }
            if (best < 1e-10) return IDENTITY_H.copyOf()
            if (pivot != col) {
                val tmp = a[col]; a[col] = a[pivot]; a[pivot] = tmp
            }
            val div = a[col][col]
            for (c in col..8) a[col][c] /= div
            for (row in 0 until 8) {
                if (row == col) continue
                val f = a[row][col]
                if (abs(f) < 1e-12) continue
                for (c in col..8) a[row][c] -= f * a[col][c]
            }
        }
        return doubleArrayOf(
            a[0][8], a[1][8], a[2][8],
            a[3][8], a[4][8], a[5][8],
            a[6][8], a[7][8], 1.0
        )
    }

    fun projectPoint(h: DoubleArray, x: Double, y: Double): Pair<Double, Double> {
        val denom = h[6] * x + h[7] * y + h[8]
        if (abs(denom) < 1e-12) return Double.NaN to Double.NaN
        return ((h[0] * x + h[1] * y + h[2]) / denom) to ((h[3] * x + h[4] * y + h[5]) / denom)
    }

    /** Estimates dominant horizon/vertical roll correction in degrees (`-15°..+15°`) via Sobel histogram. */
    fun estimateAutoHorizonAngleDeg(pixels: IntArray, width: Int, height: Int): Float {
        if (width < 12 || height < 12) return 0f
        val step = max(1, min(width, height) / 160)
        val bins = DoubleArray(61) // -15..+15 in 0.5-deg increments
        fun lum(x: Int, y: Int): Double {
            val px = pixels[y * width + x]
            return 0.2126 * ((px ushr 16) and 0xFF) + 0.7152 * ((px ushr 8) and 0xFF) + 0.0722 * (px and 0xFF)
        }
        var y = step
        while (y < height - step) {
            var x = step
            while (x < width - step) {
                val gx = -lum(x - step, y - step) + lum(x + step, y - step) -
                    2.0 * lum(x - step, y) + 2.0 * lum(x + step, y) -
                    lum(x - step, y + step) + lum(x + step, y + step)
                val gy = -lum(x - step, y - step) - 2.0 * lum(x, y - step) - lum(x + step, y - step) +
                    lum(x - step, y + step) + 2.0 * lum(x, y + step) + lum(x + step, y + step)
                val mag = abs(gx) + abs(gy)
                if (mag > 45.0) {
                    var deg = Math.toDegrees(atan2(gy, gx))
                    // Fold near-horizontal and near-vertical gradients onto [-15, +15]
                    while (deg > 45.0) deg -= 90.0
                    while (deg < -45.0) deg += 90.0
                    if (deg in -15.0..15.0) {
                        val bin = ((deg + 15.0) * 2.0).roundToInt().coerceIn(0, 60)
                        bins[bin] += mag
                    }
                }
                x += step
            }
            y += step
        }
        var bestBin = 30
        var bestScore = bins[30]
        for (b in bins.indices) {
            if (bins[b] > bestScore) { bestScore = bins[b]; bestBin = b }
        }
        if (bestScore <= 1.0) return 0f
        return (-(bestBin * 0.5 - 15.0)).toFloat().coerceIn(-15f, 15f)
    }

    /** Bilinear inverse perspective warp that records every out-of-bounds destination pixel. */
    fun warpPerspectiveWithOutOfBoundsMask(
        pixels: IntArray,
        width: Int,
        height: Int,
        hDstToSrc: DoubleArray
    ): PerspectiveWarpResult {
        val out = IntArray(width * height)
        val mask = BooleanArray(width * height)
        var oobCount = 0
        val maxX = (width - 1).toDouble()
        val maxY = (height - 1).toDouble()
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                val (sx, sy) = projectPoint(hDstToSrc, x.toDouble(), y.toDouble())
                if (sx.isNaN() || sy.isNaN() || sx < 0.0 || sy < 0.0 || sx > maxX || sy > maxY) {
                    mask[row + x] = true
                    oobCount++
                    out[row + x] = 0xFF000000.toInt()
                } else {
                    out[row + x] = sampleBilinear(pixels, width, height, sx, sy)
                }
            }
        }
        return PerspectiveWarpResult(out, width, height, mask, oobCount)
    }

    fun applyPerspective(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.Perspective
    ): IntArray {
        val srcQuad = doubleArrayOf(
            0.0, 0.0,
            (width - 1).toDouble(), 0.0,
            (width - 1).toDouble(), (height - 1).toDouble(),
            0.0, (height - 1).toDouble()
        )
        val dstQuad = buildDestinationQuad(width, height, payload)
        val hDstToSrc = solveHomography8x8(dstQuad, srcQuad)
        val warped = warpPerspectiveWithOutOfBoundsMask(pixels, width, height, hDstToSrc)
        if (warped.outOfBoundsCount == 0) return warped.pixels
        return fillMaskedRegion(
            pixels = warped.pixels,
            width = width,
            height = height,
            mask = warped.outOfBoundsMask,
            fillMode = payload.fillMode,
            sourceForMirror = pixels,
            srcW = width,
            srcH = height,
            hDstToSrc = hDstToSrc
        )
    }

    /** Expands canvas borders up to `1.8x` per dimension and fills new margins via [SmartFillMode]. */
    fun applyExpandCanvas(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.ExpandCanvas
    ): Triple<IntArray, Int, Int> {
        val lp = (payload.leftPercent.coerceIn(0f, 40f) / 100f)
        val tp = (payload.topPercent.coerceIn(0f, 40f) / 100f)
        val rp = (payload.rightPercent.coerceIn(0f, 40f) / 100f)
        val bp = (payload.bottomPercent.coerceIn(0f, 40f) / 100f)
        val padL = (width * lp).roundToInt().coerceAtLeast(0)
        val padT = (height * tp).roundToInt().coerceAtLeast(0)
        val padR = (width * rp).roundToInt().coerceAtLeast(0)
        val padB = (height * bp).roundToInt().coerceAtLeast(0)
        if (padL == 0 && padT == 0 && padR == 0 && padB == 0) return Triple(pixels.copyOf(), width, height)

        val outW = (width + padL + padR).coerceAtMost((width * 1.8f).roundToInt().coerceAtLeast(width))
        val outH = (height + padT + padB).coerceAtMost((height * 1.8f).roundToInt().coerceAtLeast(height))
        val out = IntArray(outW * outH)
        val mask = BooleanArray(outW * outH) { true }
        for (y in 0 until height) {
            val dy = y + padT
            if (dy !in 0 until outH) continue
            for (x in 0 until width) {
                val dx = x + padL
                if (dx !in 0 until outW) continue
                out[dy * outW + dx] = pixels[y * width + x]
                mask[dy * outW + dx] = false
            }
        }
        val filled = fillMaskedRegion(
            pixels = out,
            width = outW,
            height = outH,
            mask = mask,
            fillMode = payload.fillMode,
            sourceForMirror = pixels,
            srcW = width,
            srcH = height,
            offsetX = padL,
            offsetY = padT
        )
        return Triple(filled, outW, outH)
    }

    fun fillMaskedRegion(
        pixels: IntArray,
        width: Int,
        height: Int,
        mask: BooleanArray,
        fillMode: SmartFillMode,
        sourceForMirror: IntArray? = null,
        srcW: Int = width,
        srcH: Int = height,
        hDstToSrc: DoubleArray? = null,
        offsetX: Int = 0,
        offsetY: Int = 0
    ): IntArray = when (fillMode) {
        SmartFillMode.WHITE -> pixels.copyOf().also { arr ->
            for (i in mask.indices) if (mask[i]) arr[i] = 0xFFFFFFFF.toInt()
        }
        SmartFillMode.BLACK -> pixels.copyOf().also { arr ->
            for (i in mask.indices) if (mask[i]) arr[i] = 0xFF000000.toInt()
        }
        SmartFillMode.MIRROR -> {
            val out = pixels.copyOf()
            val src = sourceForMirror ?: pixels
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    val idx = row + x
                    if (!mask[idx]) continue
                    val (rawX, rawY) = if (hDstToSrc != null) {
                        val (px, py) = projectPoint(hDstToSrc, x.toDouble(), y.toDouble())
                        if (px.isNaN() || py.isNaN()) (x.toDouble() to y.toDouble()) else (px to py)
                    } else {
                        ((x - offsetX).toDouble() to (y - offsetY).toDouble())
                    }
                    val mx = mirrorCoord(rawX.roundToInt(), srcW)
                    val my = mirrorCoord(rawY.roundToInt(), srcH)
                    out[idx] = src[my * srcW + mx]
                }
            }
            out
        }
        SmartFillMode.SMART_PATCH -> PatchMatchAndBlurEngine.inpaintPatchMatch(pixels, width, height, mask)
    }

    fun applyFrameBorder(
        pixels: IntArray,
        width: Int,
        height: Int,
        payload: PhotoToolPayload.FrameBorder
    ): IntArray {
        val wp = (payload.widthPercent.coerceIn(1f, 20f) / 100f)
        val basePx = max(2, (min(width, height) * wp).roundToInt())
        val topB = basePx
        val leftB = basePx
        val rightB = basePx
        val botB = if (payload.style == PhotoFrameStyle.POLAROID) (basePx * 3.1f).roundToInt() else basePx
        val out = pixels.copyOf()
        val frameArgb = when (payload.style) {
            PhotoFrameStyle.CLASSIC_WHITE -> 0xFFF7F7F5.toInt()
            PhotoFrameStyle.DARK_MATTE -> 0xFF1A1A1D.toInt()
            PhotoFrameStyle.POLAROID -> 0xFFF9F6EE.toInt()
            PhotoFrameStyle.FILM_STRIP -> 0xFF121212.toInt()
            PhotoFrameStyle.TORN_PAPER -> 0xFFECE6D8.toInt()
            PhotoFrameStyle.VINTAGE_BORDER -> 0xFFE3D5BE.toInt()
        }
        for (y in 0 until height) {
            val row = y * width
            for (x in 0 until width) {
                var inBorder = x < leftB || x >= width - rightB || y < topB || y >= height - botB
                if (!inBorder && payload.style == PhotoFrameStyle.TORN_PAPER) {
                    val jitter = (((x * 919 + y * 577 + payload.variation * 131) ushr 4) and 7) - 3
                    inBorder = x < leftB + jitter || x >= width - rightB - jitter ||
                        y < topB + jitter || y >= height - botB - jitter
                }
                if (inBorder) {
                    out[row + x] = frameArgb
                    if (payload.style == PhotoFrameStyle.FILM_STRIP) {
                        val sprocketBand = (x in (leftB / 5)..(leftB * 4 / 5)) || (x in (width - rightB * 4 / 5)..(width - rightB / 5))
                        val pitch = max(12, basePx * 2)
                        if (sprocketBand && (y % pitch) in (pitch / 4)..(pitch * 3 / 4)) {
                            out[row + x] = 0xFFEAEAEA.toInt()
                        }
                    }
                }
            }
        }
        return out
    }

    internal fun sampleBilinear(pixels: IntArray, w: Int, h: Int, x: Double, y: Double): Int {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceIn(0, w - 1)
        val y1 = (y0 + 1).coerceIn(0, h - 1)
        val fx = (x - x0).toFloat()
        val fy = (y - y0).toFloat()
        val p00 = pixels[y0 * w + x0]
        val p10 = pixels[y0 * w + x1]
        val p01 = pixels[y1 * w + x0]
        val p11 = pixels[y1 * w + x1]
        fun lerpC(shift: Int): Int {
            val c00 = (p00 ushr shift) and 0xFF
            val c10 = (p10 ushr shift) and 0xFF
            val c01 = (p01 ushr shift) and 0xFF
            val c11 = (p11 ushr shift) and 0xFF
            val top = c00 + (c10 - c00) * fx
            val bot = c01 + (c11 - c01) * fx
            return (top + (bot - top) * fy).roundToInt().coerceIn(0, 255)
        }
        return (lerpC(24) shl 24) or (lerpC(16) shl 16) or (lerpC(8) shl 8) or lerpC(0)
    }

    private fun mirrorCoord(v: Int, limit: Int): Int {
        if (limit <= 1) return 0
        val period = (limit - 1) * 2
        var m = v % period
        if (m < 0) m += period
        return if (m >= limit) period - m else m
    }
}
