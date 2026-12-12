package com.danielsapps.suite1337.core.documents.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DocumentHomographyAndScannerTest {

    @Test
    fun `orderCornersClockwise produces TL TR BR BL regardless of input permutation`() {
        val shuffled = listOf(
            Point2D(0.88f, 0.90f),
            Point2D(0.10f, 0.85f),
            Point2D(0.80f, 0.14f),
            Point2D(0.18f, 0.10f)
        )
        val quad = DocumentHomographyMath.orderCornersClockwise(shuffled)
        assertEquals(0.18f, quad.topLeft.x, 1e-4f)
        assertEquals(0.10f, quad.topLeft.y, 1e-4f)
        assertEquals(0.80f, quad.topRight.x, 1e-4f)
        assertEquals(0.14f, quad.topRight.y, 1e-4f)
        assertEquals(0.88f, quad.bottomRight.x, 1e-4f)
        assertEquals(0.90f, quad.bottomRight.y, 1e-4f)
        assertEquals(0.10f, quad.bottomLeft.x, 1e-4f)
        assertEquals(0.85f, quad.bottomLeft.y, 1e-4f)
        assertTrue(quad.isConvex())
        assertTrue(quad.area() > 0.4)
    }

    @Test
    fun `computeHomographyDstToSrc maps all four destination corners exactly onto source quad`() {
        val srcQuad = DocumentQuad(
            topLeft = Point2D(42f, 28f),
            topRight = Point2D(268f, 52f),
            bottomRight = Point2D(292f, 360f),
            bottomLeft = Point2D(18f, 344f)
        )
        val dstW = 240
        val dstH = 320
        val h = DocumentHomographyMath.computeHomographyDstToSrc(srcQuad, dstW, dstH)

        val corners = listOf(
            (0.0 to 0.0) to srcQuad.topLeft,
            ((dstW - 1).toDouble() to 0.0) to srcQuad.topRight,
            ((dstW - 1).toDouble() to (dstH - 1).toDouble()) to srcQuad.bottomRight,
            (0.0 to (dstH - 1).toDouble()) to srcQuad.bottomLeft
        )
        for ((dstPt, expectedSrc) in corners) {
            val (px, py) = DocumentHomographyMath.projectPoint(h, dstPt.first, dstPt.second)
            assertEquals(expectedSrc.x.toDouble(), px, 1e-3)
            assertEquals(expectedSrc.y.toDouble(), py, 1e-3)
        }
    }

    @Test
    fun `warpPerspectiveArgb rectifies skewed bright page cleanly with distinct corner markers`() {
        val srcW = 120
        val srcH = 120
        val pixels = IntArray(srcW * srcH) { 0xFF202020.toInt() }
        val srcQuad = DocumentQuad(
            topLeft = Point2D(20f, 16f),
            topRight = Point2D(98f, 24f),
            bottomRight = Point2D(108f, 102f),
            bottomLeft = Point2D(12f, 96f)
        )
        // Paint the 4 source corners with distinct colors (R, G, B, Yellow)
        fun setBlock(cx: Float, cy: Float, color: Int) {
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val x = (cx + dx).toInt().coerceIn(0, srcW - 1)
                    val y = (cy + dy).toInt().coerceIn(0, srcH - 1)
                    pixels[y * srcW + x] = color
                }
            }
        }
        setBlock(srcQuad.topLeft.x, srcQuad.topLeft.y, 0xFFFF0000.toInt())
        setBlock(srcQuad.topRight.x, srcQuad.topRight.y, 0xFF00FF00.toInt())
        setBlock(srcQuad.bottomRight.x, srcQuad.bottomRight.y, 0xFF0000FF.toInt())
        setBlock(srcQuad.bottomLeft.x, srcQuad.bottomLeft.y, 0xFFFFFF00.toInt())

        val dstW = 80
        val dstH = 80
        val h = DocumentHomographyMath.computeHomographyDstToSrc(srcQuad, dstW, dstH)
        val warped = DocumentHomographyMath.warpPerspectiveArgb(pixels, srcW, srcH, dstW, dstH, h)

        assertEquals(0xFFFF0000.toInt(), warped[0])
        assertEquals(0xFF00FF00.toInt(), warped[dstW - 1])
        assertEquals(0xFF0000FF.toInt(), warped[(dstH - 1) * dstW + (dstW - 1)])
        assertEquals(0xFFFFFF00.toInt(), warped[(dstH - 1) * dstW])
    }

    @Test
    fun `detectDocumentQuad locates bright sheet on dark desk and falls back on flat image`() {
        val w = 160
        val h = 160
        val desk = IntArray(w * h) { 0xFF1E1E1E.toInt() }
        for (y in 24..136) {
            for (x in 30..130) {
                desk[y * w + x] = 0xFFF2F2EE.toInt()
            }
        }
        val detected = DocumentQuadDetector.detectDocumentQuad(desk, w, h)
        assertTrue(detected.isConvex())
        assertTrue("topLeft.x=${detected.topLeft.x}", abs(detected.topLeft.x - 30f / 159f) < 0.08f)
        assertTrue("topLeft.y=${detected.topLeft.y}", abs(detected.topLeft.y - 24f / 159f) < 0.08f)
        assertTrue("bottomRight.x=${detected.bottomRight.x}", abs(detected.bottomRight.x - 130f / 159f) < 0.08f)
        assertTrue("bottomRight.y=${detected.bottomRight.y}", abs(detected.bottomRight.y - 136f / 159f) < 0.08f)

        val flat = IntArray(w * h) { 0xFF808080.toInt() }
        val fallback = DocumentQuadDetector.detectDocumentQuad(flat, w, h)
        assertEquals(0.07f, fallback.topLeft.x, 1e-4f)
        assertEquals(0.93f, fallback.bottomRight.x, 1e-4f)
    }

    @Test
    fun `adaptive filters remove uneven lighting shadow while preserving dark ink`() {
        val w = 96
        val h = 96
        val img = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Strong left-to-right shadow gradient across paper: 120..240
                val paper = 120 + (x * 120) / (w - 1)
                val isInkStripe = (x in 20..23 && y in 20..75) || (x in 70..73 && y in 20..75)
                val v = if (isInkStripe) (paper * 0.35f).toInt() else paper
                img[y * w + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
            }
        }

        val bw = DocumentImageFilters.applyFilter(img, w, h, DocumentScanFilter.BLACK_AND_WHITE)
        assertEquals(0xFF000000.toInt(), bw[48 * w + 21]) // ink in shadowed side
        assertEquals(0xFF000000.toInt(), bw[48 * w + 71]) // ink in bright side
        assertEquals(0xFFFFFFFF.toInt(), bw[48 * w + 10]) // shadowed background becomes white
        assertEquals(0xFFFFFFFF.toInt(), bw[48 * w + 85]) // bright background stays white

        val magic = DocumentImageFilters.applyFilter(img, w, h, DocumentScanFilter.MAGIC_COLOR)
        val shadowBg = magic[48 * w + 10] and 0xFF
        val shadowInk = magic[48 * w + 21] and 0xFF
        assertTrue("Expected bright normalized paper ($shadowBg)", shadowBg > 200)
        assertTrue("Expected dark ink ($shadowInk)", shadowInk < 100)
        assertFalse(shadowBg == shadowInk)
    }
}
