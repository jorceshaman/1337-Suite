package com.danielsapps.suite1337.core.camera.photoscan

import com.danielsapps.suite1337.core.documents.scanner.DocumentHomographyMath
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-JVM PhotoScan print post-processor handling:
 * - Polaroid / vintage white-or-cream border detection (`detectPolaroidInnerCropBounds`)
 * - Upright `90°` orientation check from Polaroid chin geometry
 * - Non-destructive faded-color / yellowed-paper restoration (`restoreVintagePrintColors`)
 * - Rect/quad cropping and lossless `90°` clockwise rotation
 */
object PhotoScanPrintPostProcessor {

    /**
     * Detects white/cream vintage or Polaroid print borders along all 4 sides. Returns `null`
     * when no clean light border strips are present.
     */
    fun detectPolaroidInnerCropBounds(argb: IntArray, width: Int, height: Int): PhotoScanInnerCropBounds? {
        if (width < 40 || height < 40 || argb.size < width * height) return null

        fun isPaperRow(y: Int): Boolean {
            val rowOff = y * width
            var paper = 0
            var diffSum = 0
            var prevLum = -1
            for (x in 0 until width) {
                val px = argb[rowOff + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val lum = (r * 77 + g * 150 + b * 29) ushr 8
                if (lum >= 184 && (maxC - minC) <= 42) paper++
                if (prevLum >= 0) diffSum += abs(lum - prevLum)
                prevLum = lum
            }
            val avgGrad = diffSum.toFloat() / (width - 1).coerceAtLeast(1).toFloat()
            return (paper.toFloat() / width.toFloat()) >= 0.82f && avgGrad <= 10.5f
        }

        fun isPaperCol(x: Int): Boolean {
            var paper = 0
            var diffSum = 0
            var prevLum = -1
            for (y in 0 until height) {
                val px = argb[y * width + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val lum = (r * 77 + g * 150 + b * 29) ushr 8
                if (lum >= 184 && (maxC - minC) <= 42) paper++
                if (prevLum >= 0) diffSum += abs(lum - prevLum)
                prevLum = lum
            }
            val avgGrad = diffSum.toFloat() / (height - 1).coerceAtLeast(1).toFloat()
            return (paper.toFloat() / height.toFloat()) >= 0.82f && avgGrad <= 10.5f
        }

        val maxRowScan = (height * 0.36f).roundToInt()
        val maxColScan = (width * 0.36f).roundToInt()
        var top = 0; while (top < maxRowScan && isPaperRow(top)) top++
        var bot = 0; while (bot < maxRowScan && isPaperRow(height - 1 - bot)) bot++
        var left = 0; while (left < maxColScan && isPaperCol(left)) left++
        var right = 0; while (right < maxColScan && isPaperCol(width - 1 - right)) right++

        val tFrac = top.toFloat() / height.toFloat()
        val bFrac = bot.toFloat() / height.toFloat()
        val lFrac = left.toFloat() / width.toFloat()
        val rFrac = right.toFloat() / width.toFloat()

        // Must have a meaningful border on at least 3 sides and keep enough interior content
        val sidesWithBorder = listOf(tFrac, bFrac, lFrac, rFrac).count { it >= 0.025f }
        if (sidesWithBorder < 3) return null
        val innerW = 1f - lFrac - rFrac
        val innerH = 1f - tFrac - bFrac
        if (innerW < 0.40f || innerH < 0.35f) return null

        val maxSideVal = max(max(tFrac, bFrac), max(lFrac, rFrac))
        val secondMax = listOf(tFrac, bFrac, lFrac, rFrac).sortedDescending()[1]
        val isChin = maxSideVal >= 0.08f && maxSideVal >= secondMax * 1.65f
        val widest = when {
            !isChin -> PolaroidBorderSide.UNIFORM
            bFrac == maxSideVal -> PolaroidBorderSide.BOTTOM
            tFrac == maxSideVal -> PolaroidBorderSide.TOP
            lFrac == maxSideVal -> PolaroidBorderSide.LEFT
            else -> PolaroidBorderSide.RIGHT
        }
        return PhotoScanInnerCropBounds(
            leftNorm = lFrac.coerceIn(0f, 0.36f),
            topNorm = tFrac.coerceIn(0f, 0.36f),
            rightNorm = (1f - rFrac).coerceIn(0.64f, 1f),
            bottomNorm = (1f - bFrac).coerceIn(0.64f, 1f),
            isPolaroidChinDetected = isChin,
            widestBorderSide = widest
        )
    }

    /**
     * Suggests clockwise upright rotation (`0`, `90`, `180`, `270`). Uses Polaroid chin geometry
     * when detected, otherwise defaults safely to `0`.
     */
    fun suggestUprightRotationDegrees(
        argb: IntArray,
        width: Int,
        height: Int,
        innerBounds: PhotoScanInnerCropBounds?
    ): Int {
        if (innerBounds != null && innerBounds.isPolaroidChinDetected) {
            return when (innerBounds.widestBorderSide) {
                PolaroidBorderSide.BOTTOM -> 0
                PolaroidBorderSide.RIGHT -> 90
                PolaroidBorderSide.TOP -> 180
                PolaroidBorderSide.LEFT -> 270
                else -> 0
            }
        }
        return 0
    }

    /**
     * Non-destructive vintage print restoration:
     * - Auto `1.5%..98.5%` black/white-point stretch (blended 78/22 per-channel / global)
     * - Yellowed-paper highlight white-balance neutralization (clamped gains `[0.85, 1.30]`)
     * - Gentle midtone contrast & vibrance boost
     */
    fun restoreVintagePrintColors(argb: IntArray, width: Int, height: Int): IntArray {
        val n = width * height
        if (n <= 0 || argb.size < n) return argb.copyOf()
        val hr = IntArray(256); val hg = IntArray(256); val hb = IntArray(256)
        val hl = IntArray(256)
        for (i in 0 until n) {
            val px = argb[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            hr[r]++; hg[g]++; hb[b]++
            hl[((r * 77 + g * 150 + b * 29) ushr 8).coerceIn(0, 255)]++
        }
        fun pct(hist: IntArray, fraction: Float): Int {
            val target = (n * fraction).toInt().coerceIn(0, n - 1)
            var acc = 0
            for (v in 0..255) {
                acc += hist[v]
                if (acc > target) return v
            }
            return 255
        }
        val gLo = pct(hl, 0.015f).toFloat(); val gHi = max(gLo + 16f, pct(hl, 0.985f).toFloat())
        val rLo = pct(hr, 0.015f).toFloat(); val rHi = max(rLo + 16f, pct(hr, 0.985f).toFloat())
        val grLo = pct(hg, 0.015f).toFloat(); val grHi = max(grLo + 16f, pct(hg, 0.985f).toFloat())
        val bLo = pct(hb, 0.015f).toFloat(); val bHi = max(bLo + 16f, pct(hb, 0.985f).toFloat())

        // Paper-highlight WB neutralization for yellowed vintage prints
        val hiTarget = (rHi + grHi + bHi) / 3f
        val wbR = (hiTarget / rHi.coerceAtLeast(32f)).coerceIn(0.85f, 1.30f)
        val wbG = (hiTarget / grHi.coerceAtLeast(32f)).coerceIn(0.85f, 1.30f)
        val wbB = (hiTarget / bHi.coerceAtLeast(32f)).coerceIn(0.85f, 1.30f)

        fun buildLut(cLo: Float, cHi: Float, wb: Float): IntArray = IntArray(256) { v ->
            val lo = cLo * 0.78f + gLo * 0.22f
            val hi = cHi * 0.78f + gHi * 0.22f
            val norm = ((v - lo) / (hi - lo).coerceAtLeast(16f)).coerceIn(0f, 1f)
            val wbNorm = (norm * wb).coerceIn(0f, 1f)
            val curved = wbNorm * wbNorm * (3f - 2f * wbNorm)
            val blended = wbNorm * 0.72f + curved * 0.28f
            (blended * 255f).roundToInt().coerceIn(0, 255)
        }
        val lutR = buildLut(rLo, rHi, wbR)
        val lutG = buildLut(grLo, grHi, wbG)
        val lutB = buildLut(bLo, bHi, wbB)

        val out = IntArray(n)
        for (i in 0 until n) {
            val px = argb[i]
            val r0 = lutR[(px ushr 16) and 0xFF]
            val g0 = lutG[(px ushr 8) and 0xFF]
            val b0 = lutB[px and 0xFF]
            val lum = 0.299f * r0 + 0.587f * g0 + 0.114f * b0
            val satBoost = 1.12f
            val r = (lum + (r0 - lum) * satBoost).roundToInt().coerceIn(0, 255)
            val g = (lum + (g0 - lum) * satBoost).roundToInt().coerceIn(0, 255)
            val b = (lum + (b0 - lum) * satBoost).roundToInt().coerceIn(0, 255)
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    fun cropArgbRect(image: PhotoScanRgbImage, bounds: PhotoScanInnerCropBounds): PhotoScanRgbImage {
        val x0 = (bounds.leftNorm * image.width).roundToInt().coerceIn(0, image.width - 2)
        val y0 = (bounds.topNorm * image.height).roundToInt().coerceIn(0, image.height - 2)
        val x1 = (bounds.rightNorm * image.width).roundToInt().coerceIn(x0 + 1, image.width)
        val y1 = (bounds.bottomNorm * image.height).roundToInt().coerceIn(y0 + 1, image.height)
        val cw = (x1 - x0).coerceAtLeast(1)
        val ch = (y1 - y0).coerceAtLeast(1)
        val out = IntArray(cw * ch)
        for (y in 0 until ch) {
            System.arraycopy(image.argb, (y0 + y) * image.width + x0, out, y * cw, cw)
        }
        return PhotoScanRgbImage(cw, ch, out)
    }

    fun cropArgbWithQuad(image: PhotoScanRgbImage, quadNorm: DocumentQuad, maxEdgePx: Int = 1600): PhotoScanRgbImage {
        val (outW, outH) = DocumentHomographyMath.estimateOutputDimensions(quadNorm, image.width, image.height, maxEdgePx)
        val pxQuad = quadNorm.toPixelQuad(image.width, image.height)
        val h = DocumentHomographyMath.computeHomographyDstToSrc(pxQuad, outW, outH)
        return PhotoScanRgbImage(outW, outH, DocumentHomographyMath.warpPerspectiveArgb(image.argb, image.width, image.height, outW, outH, h))
    }

    fun rotateArgbClockwise(image: PhotoScanRgbImage, degrees: Int): PhotoScanRgbImage {
        val normDeg = ((degrees % 360) + 360) % 360
        if (normDeg == 0) return image
        val w = image.width; val h = image.height; val src = image.argb
        return when (normDeg) {
            90 -> {
                val out = IntArray(w * h)
                for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = src[y * w + x]
                PhotoScanRgbImage(h, w, out)
            }
            180 -> {
                val out = IntArray(w * h)
                for (i in 0 until w * h) out[w * h - 1 - i] = src[i]
                PhotoScanRgbImage(w, h, out)
            }
            270 -> {
                val out = IntArray(w * h)
                for (y in 0 until h) for (x in 0 until w) out[(w - 1 - x) * h + y] = src[y * w + x]
                PhotoScanRgbImage(h, w, out)
            }
            else -> image
        }
    }
}
