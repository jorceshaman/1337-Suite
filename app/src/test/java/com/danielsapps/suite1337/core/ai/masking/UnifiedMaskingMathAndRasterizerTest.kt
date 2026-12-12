package com.danielsapps.suite1337.core.ai.masking

import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedMaskingMathAndRasterizerTest {

    @Test
    fun `rasterizer supports brush, eraser, lasso polygon, box, and raster mask union_subtract_replace`() {
        val w = 100
        val h = 100

        // 1) Box covering center [0.25..0.75, 0.25..0.75]
        var state = UnifiedMaskHistoryState()
            .push(MaskOperation.Box(NormalizedMaskRect(0.25f, 0.25f, 0.75f, 0.75f)))

        var alpha = UnifiedMaskRasterizer.rasterize(state, w, h)
        assertEquals(1f, alpha[50 * w + 50], 0.001f)
        assertEquals(0f, alpha[5 * w + 5], 0.001f)

        // 2) Eraser stroke across center (0.4..0.6, 0.5) carves out the middle
        state = state.push(
            MaskOperation.Stroke(
                points = listOf(NormalizedPoint(0.4f, 0.5f), NormalizedPoint(0.6f, 0.5f)),
                radiusNormalized = 0.08f,
                isEraser = true
            )
        )
        alpha = UnifiedMaskRasterizer.rasterize(state, w, h)
        assertEquals(0f, alpha[50 * w + 50], 0.001f)
        assertEquals(1f, alpha[30 * w + 30], 0.001f)

        // 3) Undo removes eraser stroke cleanly; Redo restores it
        val undone = state.undo()
        assertEquals(1f, UnifiedMaskRasterizer.rasterize(undone, w, h)[50 * w + 50], 0.001f)
        val redone = undone.redo()
        assertEquals(0f, UnifiedMaskRasterizer.rasterize(redone, w, h)[50 * w + 50], 0.001f)

        // 4) Lasso triangle at top-left quadrant (0.05..0.20) fills interior
        val lassoState = UnifiedMaskHistoryState().push(
            MaskOperation.Lasso(
                polygon = listOf(
                    NormalizedPoint(0.10f, 0.05f),
                    NormalizedPoint(0.22f, 0.20f),
                    NormalizedPoint(0.05f, 0.20f)
                )
            )
        )
        val lassoAlpha = UnifiedMaskRasterizer.rasterize(lassoState, w, h)
        assertEquals(1f, lassoAlpha[16 * w + 12], 0.001f)
        assertEquals(0f, lassoAlpha[80 * w + 80], 0.001f)

        // 5) Bilinear RasterMask union & subtract
        val smallMaskW = 10
        val smallMaskH = 10
        val smallAlpha = FloatArray(smallMaskW * smallMaskH)
        smallAlpha[1 * smallMaskW + 1] = 1f // top-left corner cell (~10..20px in 100x100)
        val merged = redone
            .push(MaskOperation.RasterMask(smallMaskW, smallMaskH, smallAlpha, RasterCombineMode.UNION))
            .push(
                MaskOperation.RasterMask(
                    smallMaskW,
                    smallMaskH,
                    FloatArray(100) { idx -> if (idx / 10 in 2..3 && idx % 10 in 2..3) 1f else 0f },
                    RasterCombineMode.SUBTRACT
                )
            )
        val mergedAlpha = UnifiedMaskRasterizer.rasterize(merged, w, h)
        assertTrue(mergedAlpha[10 * w + 10] > 0.5f)
        assertEquals(0f, mergedAlpha[30 * w + 30], 0.001f)
    }

    @Test
    fun `invert, clear, dilation, and feather sliders behave deterministically`() {
        val base = UnifiedMaskHistoryState()
            .push(MaskOperation.Box(NormalizedMaskRect(0.4f, 0.4f, 0.6f, 0.6f)))

        val inverted = base.invert()
        val invAlpha = UnifiedMaskRasterizer.rasterize(inverted, 50, 50)
        assertEquals(1f, invAlpha[0], 0.001f)
        assertEquals(0f, invAlpha[25 * 50 + 25], 0.001f)

        val cleared = inverted.clear()
        assertFalse(cleared.hasOperations)
        val clrAlpha = UnifiedMaskRasterizer.rasterize(cleared, 50, 50)
        assertTrue(clrAlpha.all { it == 0f })

        val dilated = UnifiedMaskRasterizer.rasterize(base, 50, 50, dilationPx = 4, featherPx = 2)
        // Pixel just outside [20..30] box (x=18, y=25) becomes non-zero after +4px dilation + 2px feather
        assertTrue("Dilated boundary should expand beyond original box", dilated[25 * 50 + 18] > 0.2f)
    }

    @Test
    fun `MaskCanvasViewportMath round-trips screen and normalized coords under letterbox, zoom, and pan`() {
        val containerW = 1000f
        val containerH = 1000f
        val imageW = 2000
        val imageH = 1000 // 2:1 landscape -> letterboxed to y=[250..750], height=500

        val fitted = MaskCanvasViewportMath.computeFittedBounds(containerW, containerH, imageW, imageH)
        assertEquals(0f, fitted.left, 0.01f)
        assertEquals(250f, fitted.top, 0.01f)
        assertEquals(1000f, fitted.width, 0.01f)
        assertEquals(500f, fitted.height, 0.01f)

        val targetNorm = NormalizedPoint(0.25f, 0.80f)
        val zoom = 2.0f
        val panX = 120f
        val panY = -60f

        val (sx, sy) = MaskCanvasViewportMath.normalizedToScreen(
            point = targetNorm,
            containerWidth = containerW,
            containerHeight = containerH,
            imageWidth = imageW,
            imageHeight = imageH,
            zoomScale = zoom,
            panX = panX,
            panY = panY
        )

        val recovered = MaskCanvasViewportMath.screenToNormalized(
            screenX = sx,
            screenY = sy,
            containerWidth = containerW,
            containerHeight = containerH,
            imageWidth = imageW,
            imageHeight = imageH,
            zoomScale = zoom,
            panX = panX,
            panY = panY
        )
        assertEquals(targetNorm.x, recovered.x, 0.002f)
        assertEquals(targetNorm.y, recovered.y, 0.002f)

        // Box transform with SamLetterboxGeometry keeps non-square alignment
        val samGeom = LocalAiMathAndTiling.computeSamLetterbox(imageW, imageH, targetSize = 1024)
        val (topLeftX, topLeftY) = samGeom.mapNormalizedPoint(0.1f, 0.2f)
        val (botRightX, botRightY) = samGeom.mapNormalizedPoint(0.9f, 0.8f)
        assertEquals(102.4f, topLeftX, 0.1f)
        assertEquals(102.4f, topLeftY, 0.1f)
        assertEquals(921.6f, botRightX, 0.1f)
        assertEquals(409.6f, botRightY, 0.1f)
    }
}
