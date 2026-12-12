package com.danielsapps.suite1337.core.pdf.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.pdf.toolkit.PdfTiledWatermarkConfig
import com.danielsapps.suite1337.core.pdf.toolkit.PdfWatermarkLayoutPlanner
import com.danielsapps.suite1337.data.local.MediaTagEntity
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class BookReadingOrder {
    LTR,
    RTL
}

enum class IdCardPhysicalStandard(
    val widthMm: Float,
    val heightMm: Float
) {
    /** ISO/IEC 7810 ID-1 (driver's license, national ID, credit card). */
    CR80_ID1(85.60f, 53.98f),
    /** ISO/IEC 7810 ID-3 / ICAO TD3 passport spread. */
    PASSPORT_TD3(125.0f, 88.0f)
}

/**
 * Quadratic polynomial `y(u) = a * u^2 + b * u + c` where `u ∈ [0..1]` is normalized X
 * and `y ∈ [0..1]` is normalized Y.
 */
data class QuadraticCurveCoeffs(
    val a: Double,
    val b: Double,
    val c: Double
) {
    fun eval(u: Double): Double = a * u * u + b * u + c
}

data class DewarpedPagePixels(
    val argb: IntArray,
    val width: Int,
    val height: Int,
    val topCurve: QuadraticCurveCoeffs,
    val bottomCurve: QuadraticCurveCoeffs
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DewarpedPagePixels) return false
        return width == other.width && height == other.height &&
            topCurve == other.topCurve && bottomCurve == other.bottomCurve &&
            argb.contentEquals(other.argb)
    }

    override fun hashCode(): Int = (width * 31 + height) * 31 + argb.contentHashCode()
}

data class BookSpreadSplitResult(
    val spineXFraction: Float,
    val firstPage: DewarpedPagePixels,
    val secondPage: DewarpedPagePixels
)

data class CollageCellRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
}

data class GalleryDocumentCandidate(
    val item: GalleryMediaItem,
    val score: Float,
    val matchedReasonKeys: List<String>
)

/**
 * Pure-Kotlin geometry & layout engine covering:
 * - **Book Dual-Page Spread** spine detection, LTR/RTL splitting, and quadratic polynomial
 *   **Curved Page Dewarp** straightening warped binding text lines.
 * - **ID / Passport Card** 1:1 physical-scale sheet compositor (`A4` / `US Letter`) with optional
 *   Prompt-70 staggered diagonal anti-copy watermark.
 * - **Multi-Card / Receipt Collage Sheet** (`2`–`8` items per sheet).
 * - **Gallery Document & Receipt Finder** pure heuristic scorer.
 */
object BookDewarpAndSpecialLayoutsEngine {

    private const val MM_PER_INCH = 25.4f
    private const val A4_WIDTH_MM = 210f
    private const val A4_HEIGHT_MM = 297f
    private const val LETTER_WIDTH_MM = 215.9f
    private const val LETTER_HEIGHT_MM = 279.4f

    /**
     * Locates the vertical book binding spine in normalized `[0.38f..0.62f]` X space by finding
     * the column combining lowest average paper luminance (gutter shadow trough) and lowest
     * horizontal text-line gradient density.
     */
    fun detectSpineXFraction(argb: IntArray, width: Int, height: Int): Float {
        if (width < 32 || height < 32 || argb.size < width * height) return 0.50f
        val startX = (width * 0.38f).toInt().coerceIn(2, width - 3)
        val endX = (width * 0.62f).toInt().coerceIn(startX + 1, width - 2)
        val y0 = (height * 0.10f).toInt()
        val y1 = (height * 0.90f).toInt().coerceAtLeast(y0 + 1)
        val spanY = (y1 - y0).coerceAtLeast(1)

        val lumaScores = DoubleArray(endX - startX + 1)
        val edgeScores = DoubleArray(endX - startX + 1)
        for (x in startX..endX) {
            var sumLuma = 0.0
            var sumEdge = 0.0
            for (y in y0 until y1 step 2) {
                val idx = y * width + x
                val lum = lumaOf(argb[idx])
                val lumL = lumaOf(argb[idx - 1])
                val lumR = lumaOf(argb[idx + 1])
                sumLuma += lum
                sumEdge += abs(lumR - lumL)
            }
            val i = x - startX
            val samples = ((spanY + 1) / 2).coerceAtLeast(1)
            lumaScores[i] = sumLuma / samples
            edgeScores[i] = sumEdge / samples
        }

        val maxLuma = lumaScores.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val minLuma = lumaScores.minOrNull() ?: 0.0
        val maxEdge = edgeScores.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        if (maxLuma - minLuma < 4.0 && maxEdge < 8.0) return 0.50f

        val halfWindow = max(2, width / 120)
        var bestX = width / 2
        var bestCost = Double.MAX_VALUE
        for (x in startX..endX) {
            var acc = 0.0
            var cnt = 0
            for (dx in -halfWindow..halfWindow) {
                val cx = (x + dx).coerceIn(startX, endX) - startX
                val normLuma = lumaScores[cx] / maxLuma
                val normEdge = edgeScores[cx] / maxEdge
                // Slight center prior breaks flat ties toward 0.50
                val centerBias = abs(((x + dx).toDouble() / width) - 0.50) * 0.35
                acc += normLuma * 0.65 + normEdge * 0.35 + centerBias
                cnt++
            }
            val cost = acc / cnt.coerceAtLeast(1)
            if (cost < bestCost) {
                bestCost = cost
                bestX = x
            }
        }
        return (bestX.toFloat() / width.toFloat()).coerceIn(0.38f, 0.62f)
    }

    /**
     * Estimates top and bottom quadratic page-curvature polynomials from horizontal text-row
     * / dark-ink envelopes sampled across `16` vertical strips.
     */
    fun estimateTopAndBottomCurvePolynomials(
        pageArgb: IntArray,
        width: Int,
        height: Int,
        stripCount: Int = 16
    ): Pair<QuadraticCurveCoeffs, QuadraticCurveCoeffs> {
        val identity = QuadraticCurveCoeffs(0.0, 0.0, 0.0) to QuadraticCurveCoeffs(0.0, 0.0, 1.0)
        if (width < 24 || height < 24 || pageArgb.size < width * height) return identity

        val strips = stripCount.coerceIn(6, 24)
        val stripW = max(2, width / strips)
        val us = ArrayList<Double>(strips)
        val topYs = ArrayList<Double>(strips)
        val botYs = ArrayList<Double>(strips)

        // Compute global paper baseline (75th percentile luminance) to separate ink from paper.
        val hist = IntArray(256)
        val step = max(1, (width * height) / 16_384)
        var totalSamples = 0
        var i = 0
        while (i < width * height) {
            hist[lumaOf(pageArgb[i]).toInt().coerceIn(0, 255)]++
            totalSamples++
            i += step
        }
        var acc = 0
        var paperLuma = 220
        val target75 = (totalSamples * 0.75).toInt()
        for (b in 0..255) {
            acc += hist[b]
            if (acc >= target75) {
                paperLuma = b
                break
            }
        }
        val inkThresh = (paperLuma * 0.72).coerceIn(45.0, 200.0)

        for (s in 0 until strips) {
            val sx0 = (s * width) / strips
            val sx1 = min(width, sx0 + stripW)
            if (sx1 <= sx0) continue

            var topY = -1
            var botY = -1
            // Find topmost and bottommost strong ink row (at least 18% of strip width)
            val minInkCols = max(1, ((sx1 - sx0) * 0.18).roundToInt())
            for (y in 2 until height - 2) {
                var ink = 0
                val rowOff = y * width
                for (x in sx0 until sx1) {
                    if (lumaOf(pageArgb[rowOff + x]) < inkThresh) ink++
                }
                if (ink >= minInkCols) {
                    topY = y
                    break
                }
            }
            for (y in height - 3 downTo 2) {
                var ink = 0
                val rowOff = y * width
                for (x in sx0 until sx1) {
                    if (lumaOf(pageArgb[rowOff + x]) < inkThresh) ink++
                }
                if (ink >= minInkCols) {
                    botY = y
                    break
                }
            }

            if (topY >= 0 && botY > topY + height * 0.12) {
                val u = ((sx0 + sx1) * 0.5) / (width - 1).coerceAtLeast(1)
                us += u
                topYs += topY.toDouble() / (height - 1).coerceAtLeast(1)
                botYs += botY.toDouble() / (height - 1).coerceAtLeast(1)
            }
        }

        if (us.size < 4) return identity

        val fittedTop = fitQuadraticLeastSquares(us, topYs)
        val fittedBot = fitQuadraticLeastSquares(us, botYs)

        // Preserve comfortable top/bottom page padding relative to the fitted ink envelope so
        // margins aren't aggressively cropped off while straightening curvature identically.
        val avgTop = (0..10).map { fittedTop.eval(it / 10.0) }.average()
        val avgBot = (0..10).map { fittedBot.eval(it / 10.0) }.average()
        val paddedTop = fittedTop.copy(c = fittedTop.c - avgTop)
        val paddedBot = fittedBot.copy(c = fittedBot.c + (1.0 - avgBot))

        // Guard against inverted or extreme degenerate fits
        val sampleSpanMin = (0..8).minOf { k ->
            val u = k / 8.0
            paddedBot.eval(u) - paddedTop.eval(u)
        }
        if (sampleSpanMin < 0.30 || abs(fittedTop.a) > 0.65 || abs(fittedBot.a) > 0.65) {
            return identity
        }
        return paddedTop to paddedBot
    }

    /**
     * Straightens a curved book page by backward-warping `(u, v)` along top & bottom quadratic
     * polynomials `[topCurve]` and `[bottomCurve]` with bilinear interpolation.
     */
    fun dewarpCurvedBookPage(
        pageArgb: IntArray,
        width: Int,
        height: Int,
        topCurve: QuadraticCurveCoeffs? = null,
        bottomCurve: QuadraticCurveCoeffs? = null
    ): DewarpedPagePixels {
        if (width < 8 || height < 8 || pageArgb.size < width * height) {
            return DewarpedPagePixels(
                pageArgb.copyOf(), width, height,
                QuadraticCurveCoeffs(0.0, 0.0, 0.0),
                QuadraticCurveCoeffs(0.0, 0.0, 1.0)
            )
        }
        val (resolvedTop, resolvedBottom) = if (topCurve != null && bottomCurve != null) {
            topCurve to bottomCurve
        } else {
            estimateTopAndBottomCurvePolynomials(pageArgb, width, height)
        }

        val out = IntArray(width * height)
        val maxX = width - 1
        val maxY = height - 1
        val invMaxX = 1.0 / maxX.coerceAtLeast(1)
        val invMaxY = 1.0 / maxY.coerceAtLeast(1)

        val colTopPx = DoubleArray(width) { u -> resolvedTop.eval(u * invMaxX) * maxY }
        val colBotPx = DoubleArray(width) { u -> resolvedBottom.eval(u * invMaxX) * maxY }

        for (v in 0 until height) {
            val vn = v * invMaxY
            val dstRow = v * width
            for (u in 0 until width) {
                val sy = colTopPx[u] * (1.0 - vn) + colBotPx[u] * vn
                if (sy < 0.0 || sy > maxY.toDouble()) {
                    out[dstRow + u] = 0xFFFFFFFF.toInt()
                    continue
                }
                val y0 = sy.toInt().coerceIn(0, maxY)
                val y1 = min(y0 + 1, maxY)
                val fy = sy - y0
                val p0 = pageArgb[y0 * width + u]
                val p1 = pageArgb[y1 * width + u]
                val w0 = 1.0 - fy
                val r = (((p0 ushr 16) and 0xFF) * w0 + ((p1 ushr 16) and 0xFF) * fy).roundToInt().coerceIn(0, 255)
                val g = (((p0 ushr 8) and 0xFF) * w0 + ((p1 ushr 8) and 0xFF) * fy).roundToInt().coerceIn(0, 255)
                val b = ((p0 and 0xFF) * w0 + (p1 and 0xFF) * fy).roundToInt().coerceIn(0, 255)
                out[dstRow + u] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return DewarpedPagePixels(out, width, height, resolvedTop, resolvedBottom)
    }

    /**
     * Splits a dual-page book spread at [spineXFractionOverride] (or auto-detected spine), applies
     * curved-line dewarp to each half when [applyDewarp] is true, and returns pages ordered by
     * [readingOrder] (`LTR` = left then right; `RTL` = right then left).
     */
    fun splitAndDewarpBookSpread(
        spreadArgb: IntArray,
        width: Int,
        height: Int,
        readingOrder: BookReadingOrder = BookReadingOrder.LTR,
        applyDewarp: Boolean = true,
        spineXFractionOverride: Float? = null
    ): BookSpreadSplitResult {
        val spineFrac = (spineXFractionOverride ?: detectSpineXFraction(spreadArgb, width, height))
            .coerceIn(0.25f, 0.75f)
        val splitX = (spineFrac * width).roundToInt().coerceIn(4, width - 4)
        val leftW = splitX
        val rightW = width - splitX

        val leftPixels = IntArray(leftW * height)
        val rightPixels = IntArray(rightW * height)
        for (y in 0 until height) {
            val srcOff = y * width
            System.arraycopy(spreadArgb, srcOff, leftPixels, y * leftW, leftW)
            System.arraycopy(spreadArgb, srcOff + splitX, rightPixels, y * rightW, rightW)
        }

        val leftProcessed = if (applyDewarp) {
            dewarpCurvedBookPage(leftPixels, leftW, height)
        } else {
            DewarpedPagePixels(leftPixels, leftW, height, QuadraticCurveCoeffs(0.0, 0.0, 0.0), QuadraticCurveCoeffs(0.0, 0.0, 1.0))
        }
        val rightProcessed = if (applyDewarp) {
            dewarpCurvedBookPage(rightPixels, rightW, height)
        } else {
            DewarpedPagePixels(rightPixels, rightW, height, QuadraticCurveCoeffs(0.0, 0.0, 0.0), QuadraticCurveCoeffs(0.0, 0.0, 1.0))
        }

        return if (readingOrder == BookReadingOrder.RTL) {
            BookSpreadSplitResult(spineFrac, rightProcessed, leftProcessed)
        } else {
            BookSpreadSplitResult(spineFrac, leftProcessed, rightProcessed)
        }
    }

    /**
     * Fits degree-2 polynomial `a*u^2 + b*u + c` via normal equations `(X^T X) beta = X^T y`.
     */
    internal fun fitQuadraticLeastSquares(us: List<Double>, ys: List<Double>): QuadraticCurveCoeffs {
        val n = us.size
        if (n < 3) return QuadraticCurveCoeffs(0.0, 0.0, ys.averageOrDefault(0.0))
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
        var t0 = 0.0; var t1 = 0.0; var t2 = 0.0
        for (i in 0 until n) {
            val u = us[i]
            val u2 = u * u
            val y = ys[i]
            s0 += 1.0; s1 += u; s2 += u2; s3 += u2 * u; s4 += u2 * u2
            t0 += y; t1 += u * y; t2 += u2 * y
        }
        // Matrix ordering for [a, b, c] where a*u^2 + b*u + c = y
        val m = arrayOf(
            doubleArrayOf(s4, s3, s2, t2),
            doubleArrayOf(s3, s2, s1, t1),
            doubleArrayOf(s2, s1, s0, t0)
        )
        for (col in 0 until 3) {
            var pivot = col
            var maxAbs = abs(m[col][col])
            for (r in col + 1 until 3) {
                val cand = abs(m[r][col])
                if (cand > maxAbs) { maxAbs = cand; pivot = r }
            }
            if (maxAbs < 1e-12) return QuadraticCurveCoeffs(0.0, 0.0, ys.averageOrDefault(0.0))
            if (pivot != col) {
                val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            }
            val diag = m[col][col]
            for (j in col..3) m[col][j] /= diag
            for (r in 0 until 3) {
                if (r == col) continue
                val f = m[r][col]
                for (j in col..3) m[r][j] -= f * m[col][j]
            }
        }
        return QuadraticCurveCoeffs(a = m[0][3], b = m[1][3], c = m[2][3])
    }

    // ---- ID / Passport 1:1 Printable Sheet & Multi-Item Collage Layout ----

    fun sheetPixelSize(preset: PdfPageSizePreset, dpi: Int = 200): Pair<Int, Int> {
        val safeDpi = dpi.coerceIn(72, 300).toFloat()
        val (wMm, hMm) = when (preset) {
            PdfPageSizePreset.US_LETTER -> LETTER_WIDTH_MM to LETTER_HEIGHT_MM
            else -> A4_WIDTH_MM to A4_HEIGHT_MM
        }
        return ((wMm / MM_PER_INCH) * safeDpi).roundToInt() to ((hMm / MM_PER_INCH) * safeDpi).roundToInt()
    }

    fun planIdCardOneToOneRects(
        sheetWidthPx: Int,
        sheetHeightPx: Int,
        standard: IdCardPhysicalStandard = IdCardPhysicalStandard.CR80_ID1,
        preset: PdfPageSizePreset = PdfPageSizePreset.A4
    ): Pair<CollageCellRect, CollageCellRect> {
        val sheetWMm = if (preset == PdfPageSizePreset.US_LETTER) LETTER_WIDTH_MM else A4_WIDTH_MM
        val sheetHMm = if (preset == PdfPageSizePreset.US_LETTER) LETTER_HEIGHT_MM else A4_HEIGHT_MM
        val cardW = (standard.widthMm / sheetWMm) * sheetWidthPx
        val cardH = (standard.heightMm / sheetHMm) * sheetHeightPx
        val left = (sheetWidthPx - cardW) * 0.5f
        val gap = (18f / sheetHMm) * sheetHeightPx
        val top1 = (sheetHeightPx - (cardH * 2f + gap)) * 0.5f
        val front = CollageCellRect(left, top1, left + cardW, top1 + cardH)
        val back = CollageCellRect(left, top1 + cardH + gap, left + cardW, top1 + cardH * 2f + gap)
        return front to back
    }

    fun composeIdCardSheetBitmap(
        front: Bitmap,
        back: Bitmap?,
        standard: IdCardPhysicalStandard = IdCardPhysicalStandard.CR80_ID1,
        preset: PdfPageSizePreset = PdfPageSizePreset.A4,
        dpi: Int = 200,
        watermarkConfig: PdfTiledWatermarkConfig? = null
    ): Bitmap {
        val (sheetW, sheetH) = sheetPixelSize(preset, dpi)
        val out = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val (frontRect, backRect) = planIdCardOneToOneRects(sheetW, sheetH, standard, preset)
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(110, 120, 130, 145)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        drawFittedIntoRect(canvas, front, frontRect, imgPaint)
        canvas.drawRect(frontRect.left, frontRect.top, frontRect.right, frontRect.bottom, borderPaint)
        if (back != null && !back.isRecycled) {
            drawFittedIntoRect(canvas, back, backRect, imgPaint)
            canvas.drawRect(backRect.left, backRect.top, backRect.right, backRect.bottom, borderPaint)
        }

        if (watermarkConfig != null && watermarkConfig.enabled && watermarkConfig.text.isNotBlank()) {
            val sheetWPt = if (preset == PdfPageSizePreset.US_LETTER) 612f else 595f
            val sheetHPt = if (preset == PdfPageSizePreset.US_LETTER) 792f else 842f
            val ptToPxX = sheetW / sheetWPt
            val ptToPxY = sheetH / sheetHPt
            val tiles = PdfWatermarkLayoutPlanner.computeWatermarkTileGrid(sheetWPt, sheetHPt, watermarkConfig)
            val wmPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = watermarkConfig.colorArgb
                alpha = (watermarkConfig.opacity.coerceIn(0.05f, 0.85f) * 255f).roundToInt()
                textSize = (watermarkConfig.fontSizePt * ptToPxX).coerceIn(18f, 96f)
                isFakeBoldText = true
                textAlign = Paint.Align.CENTER
            }
            val fm = wmPaint.fontMetrics
            val baselineOffset = -(fm.ascent + fm.descent) * 0.5f
            for (tile in tiles) {
                canvas.save()
                canvas.translate(tile.centerXPt * ptToPxX, tile.centerYPt * ptToPxY)
                canvas.rotate(tile.angleDegrees)
                canvas.drawText(watermarkConfig.text, 0f, baselineOffset, wmPaint)
                canvas.restore()
            }
        }
        return out
    }

    /**
     * Computes clean, non-overlapping aspect-fitted cell rects for `2`–`8` receipts/cards on one
     * printable A4 / US Letter sheet.
     */
    fun planMultiItemCollageLayout(
        itemAspectRatios: List<Float>,
        pageWidth: Float,
        pageHeight: Float,
        margin: Float = 28f,
        gutter: Float = 16f
    ): List<CollageCellRect> {
        val count = itemAspectRatios.size.coerceIn(0, 8)
        if (count == 0) return emptyList()
        val ratios = itemAspectRatios.take(8).map { it.coerceIn(0.2f, 5.0f) }

        val (cols, rows) = when (count) {
            1 -> 1 to 1
            2 -> if (pageWidth >= pageHeight) 2 to 1 else 1 to 2
            3, 4 -> 2 to 2
            5, 6 -> 2 to 3
            else -> 2 to 4
        }
        val availW = (pageWidth - margin * 2f - gutter * (cols - 1)).coerceAtLeast(10f)
        val availH = (pageHeight - margin * 2f - gutter * (rows - 1)).coerceAtLeast(10f)
        val cellW = availW / cols
        val cellH = availH / rows

        val out = ArrayList<CollageCellRect>(count)
        for (i in 0 until count) {
            val r = i / cols
            val c = i % cols
            val slotL = margin + c * (cellW + gutter)
            val slotT = margin + r * (cellH + gutter)
            val aspect = ratios[i]
            val slotAspect = cellW / cellH
            val drawW: Float
            val drawH: Float
            if (aspect >= slotAspect) {
                drawW = cellW
                drawH = cellW / aspect
            } else {
                drawH = cellH
                drawW = cellH * aspect
            }
            val offX = (cellW - drawW) * 0.5f
            val offY = (cellH - drawH) * 0.5f
            out += CollageCellRect(
                left = slotL + offX,
                top = slotT + offY,
                right = slotL + offX + drawW,
                bottom = slotT + offY + drawH
            )
        }
        return out
    }

    fun composeMultiItemCollageBitmap(
        items: List<Bitmap>,
        preset: PdfPageSizePreset = PdfPageSizePreset.A4,
        dpi: Int = 200
    ): Bitmap {
        val (sheetW, sheetH) = sheetPixelSize(preset, dpi)
        val out = Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val subset = items.filter { !it.isRecycled }.take(8)
        if (subset.isEmpty()) return out
        val rects = planMultiItemCollageLayout(
            itemAspectRatios = subset.map { it.width.toFloat() / it.height.coerceAtLeast(1) },
            pageWidth = sheetW.toFloat(),
            pageHeight = sheetH.toFloat(),
            margin = sheetW * 0.04f,
            gutter = sheetW * 0.025f
        )
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val hairline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(65, 130, 140, 155)
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        subset.forEachIndexed { idx, bmp ->
            val r = rects[idx]
            drawFittedIntoRect(canvas, bmp, r, imgPaint)
            canvas.drawRect(RectF(r.left, r.top, r.right, r.bottom), hairline)
        }
        return out
    }

    private fun drawFittedIntoRect(canvas: Canvas, bmp: Bitmap, dst: CollageCellRect, paint: Paint) {
        val dstRect = Rect(dst.left.roundToInt(), dst.top.roundToInt(), dst.right.roundToInt(), dst.bottom.roundToInt())
        canvas.drawBitmap(bmp, null, dstRect, paint)
    }

    private fun lumaOf(argb: Int): Double {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    private fun List<Double>.averageOrDefault(fallback: Double): Double =
        if (isEmpty()) fallback else average()
}

/**
 * Pure heuristic finder surfacing likely receipts, invoices, IDs, whiteboards, and scanned pages
 * from the device gallery using filenames, folder names, Room AI tags, and page aspect ratios.
 */
object GalleryDocumentReceiptFinder {

    private val NAME_KEYWORDS = listOf(
        "receipt", "invoice", "bill", "scan", "scanned", "doc", "document",
        "form", "contract", "statement", "tax", "whiteboard", "slide", "card", "id_", "passport"
    )
    private val AI_TAG_KEYWORDS = setOf(
        "document", "receipt", "paper", "text", "invoice", "whiteboard", "menu", "book",
        "letter", "form", "handwriting", "business card", "contract", "newspaper", "note"
    )

    fun rankCandidates(
        items: List<GalleryMediaItem>,
        tagsByUri: Map<String, List<MediaTagEntity>> = emptyMap(),
        minScore: Float = 2.0f,
        maxResults: Int = 80
    ): List<GalleryDocumentCandidate> {
        val out = ArrayList<GalleryDocumentCandidate>()
        for (item in items) {
            if (!item.isImage || item.isHiddenFile) continue
            var score = 0f
            val reasons = ArrayList<String>(3)
            val nameLower = item.displayName.lowercase(Locale.US)
            val folderLower = item.bucketName.lowercase(Locale.US)
            val relLower = item.relativePath.lowercase(Locale.US)

            if (NAME_KEYWORDS.any { nameLower.contains(it) }) {
                score += 4.0f
                reasons += "filename"
            }
            if (folderLower.contains("scan") || folderLower.contains("doc") ||
                folderLower.contains("receipt") || relLower.contains("documents/")
            ) {
                score += 3.0f
                reasons += "folder"
            }
            val itemTags = tagsByUri[item.uri.toString()].orEmpty()
            val matchedAi = itemTags.filter { it.tag.lowercase(Locale.US) in AI_TAG_KEYWORDS }
            if (matchedAi.isNotEmpty()) {
                score += 3.5f + matchedAi.maxOf { it.confidence }
                reasons += "ai_tag"
            }
            if (item.width > 0 && item.height > 0) {
                val ratio = item.width.toFloat() / item.height.toFloat()
                // A4 / Letter portrait (~0.70–0.77), landscape (~1.30–1.42), ID card (~1.55–1.62), receipt (~0.30–0.58)
                val isPageAspect = ratio in 0.66f..0.80f || ratio in 1.25f..1.65f || ratio in 0.28f..0.58f
                if (isPageAspect && (nameLower.startsWith("img_") || reasons.isNotEmpty())) {
                    score += if (reasons.isNotEmpty()) 1.0f else 0.8f
                    if ("aspect" !in reasons) reasons += "aspect"
                }
            }
            if (score >= minScore) {
                out += GalleryDocumentCandidate(item, score, reasons)
            }
        }
        return out.sortedWith(compareByDescending<GalleryDocumentCandidate> { it.score }
            .thenByDescending { it.item.dateModifiedSec })
            .take(maxResults)
    }
}
