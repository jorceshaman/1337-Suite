package com.danielsapps.suite1337.core.ai.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAiTileAndCropMathTest {

    @Test
    fun `padded mask crop on 50MP image stays bounded and encloses mask`() {
        val imgW = 8192
        val imgH = 6144
        val crop = LocalAiMathAndTiling.computePaddedMaskCrop(
            imageWidth = imgW,
            imageHeight = imgH,
            maskLeft = 3000,
            maskTop = 2100,
            maskRight = 3180,
            maskBottom = 2260
        )

        assertTrue("Crop must remain inside image width", crop.left >= 0 && crop.right <= imgW)
        assertTrue("Crop must remain inside image height", crop.top >= 0 && crop.bottom <= imgH)
        assertTrue("Crop must enclose mask horizontally", crop.left <= 3000 && crop.right >= 3180)
        assertTrue("Crop must enclose mask vertically", crop.top <= 2100 && crop.bottom >= 2260)
        assertEquals("Small mask should expand to at least 512px context crop", 512, crop.width)
        assertEquals("Small mask should expand to at least 512px context crop", 512, crop.height)
    }

    @Test
    fun `padded mask crop near corner clamps cleanly without out of bounds`() {
        val crop = LocalAiMathAndTiling.computePaddedMaskCrop(
            imageWidth = 4032,
            imageHeight = 3024,
            maskLeft = 0,
            maskTop = 0,
            maskRight = 90,
            maskBottom = 110
        )

        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
        assertEquals(512, crop.width)
        assertEquals(512, crop.height)
    }

    @Test
    fun `crop feather alpha fades smoothly to zero at border and stays one in interior`() {
        val borderAlpha = LocalAiMathAndTiling.computeCropFeatherAlpha(
            localX = 0,
            localY = 256,
            cropWidth = 512,
            cropHeight = 512,
            featherPx = 24,
            maskAlpha = 1f
        )
        val midFadeAlpha = LocalAiMathAndTiling.computeCropFeatherAlpha(
            localX = 12,
            localY = 256,
            cropWidth = 512,
            cropHeight = 512,
            featherPx = 24,
            maskAlpha = 1f
        )
        val centerAlpha = LocalAiMathAndTiling.computeCropFeatherAlpha(
            localX = 256,
            localY = 256,
            cropWidth = 512,
            cropHeight = 512,
            featherPx = 24,
            maskAlpha = 1f
        )

        assertEquals(0f, borderAlpha, 0.001f)
        assertEquals(0.5f, midFadeAlpha, 0.02f)
        assertEquals(1f, centerAlpha, 0.001f)
    }

    @Test
    fun `overlapping 256x256 tile grid exhaustively covers non-multiple dimensions with valid feather weights`() {
        val w = 700
        val h = 530
        val tiles = LocalAiMathAndTiling.computeOverlappingTiles(w, h, tileSize = 256, overlap = 32)
        assertEquals(LocalAiMathAndTiling.computeTileGridCount(w, h, 256, 32), tiles.size)

        val coverage = IntArray(w * h)
        for (tile in tiles) {
            assertTrue(tile.srcX >= 0 && tile.srcX + tile.srcW <= w)
            assertTrue(tile.srcY >= 0 && tile.srcY + tile.srcH <= h)
            assertTrue(tile.srcW <= 256 && tile.srcH <= 256)
            for (ly in 0 until tile.srcH) {
                for (lx in 0 until tile.srcW) {
                    val weight = LocalAiMathAndTiling.computeTileFeatherWeight(
                        localX = lx,
                        localY = ly,
                        tileW = tile.srcW,
                        tileH = tile.srcH,
                        overlapLeft = tile.overlapLeft,
                        overlapTop = tile.overlapTop,
                        overlapRight = tile.overlapRight,
                        overlapBottom = tile.overlapBottom
                    )
                    assertTrue("Tile feather weight must be positive and <= 1", weight in 0.001f..1.0f)
                    coverage[(tile.srcY + ly) * w + (tile.srcX + lx)]++
                }
            }
        }
        assertTrue("Every pixel must be covered by at least one tile", coverage.all { it >= 1 })
        assertTrue("Overlap strips should be covered by >= 2 tiles", coverage.any { it >= 2 })
    }

    @Test
    fun `refineAlphaMask dilates erodes and feathers predictably`() {
        val size = 11
        val mask = FloatArray(size * size)
        // Single 3x3 square in the center (indices 4..6)
        for (y in 4..6) {
            for (x in 4..6) {
                mask[y * size + x] = 1f
            }
        }

        val expanded = LocalAiMathAndTiling.refineAlphaMask(mask, size, size, expandShrinkPx = 1, featherPx = 0)
        assertEquals(1f, expanded[3 * size + 5], 0.001f)
        assertEquals(0f, expanded[2 * size + 5], 0.001f)

        val shrunk = LocalAiMathAndTiling.refineAlphaMask(mask, size, size, expandShrinkPx = -1, featherPx = 0)
        assertEquals(1f, shrunk[5 * size + 5], 0.001f)
        assertEquals(0f, shrunk[4 * size + 5], 0.001f)

        val feathered = LocalAiMathAndTiling.refineAlphaMask(mask, size, size, expandShrinkPx = 0, featherPx = 1)
        val edgeVal = feathered[3 * size + 5]
        assertTrue("Feathered edge should be soft intermediate alpha (got $edgeVal)", edgeVal > 0f && edgeVal < 1f)
    }

    @Test
    fun `computeSamLetterbox preserves aspect ratio and slices valid unpadded mask region`() {
        val landscape = LocalAiMathAndTiling.computeSamLetterbox(1920, 1080, targetSize = 1024)
        assertEquals(1024, landscape.resizedWidth)
        assertEquals(576, landscape.resizedHeight)

        // Normalized center (0.5, 0.5) maps to (512, 288) inside the 1024x1024 padded canvas, not (512, 512)
        val (px, py) = landscape.mapNormalizedPoint(0.5f, 0.5f)
        assertEquals(512f, px, 0.01f)
        assertEquals(288f, py, 0.01f)

        // Square 256x256 decoder mask slices down to 256x144 (16:9) valid top-left region
        val squareMask = FloatArray(256 * 256) { idx ->
            val y = idx / 256
            if (y < 144) 0.9f else 0.1f
        }
        val (validW, validH, cropped) = landscape.cropValidMask(256, 256, squareMask)
        assertEquals(256, validW)
        assertEquals(144, validH)
        assertEquals(256 * 144, cropped.size)
        assertTrue(cropped.all { it > 0.85f })

        val portrait = LocalAiMathAndTiling.computeSamLetterbox(1080, 1920, targetSize = 1024)
        assertEquals(576, portrait.resizedWidth)
        assertEquals(1024, portrait.resizedHeight)
        val (pW, pH, _) = portrait.cropValidMask(256, 256, FloatArray(256 * 256))
        assertEquals(144, pW)
        assertEquals(256, pH)
    }

    @Test
    fun `cropValidMask crops square padded mask for near-square 1040x1000 image`() {
        val geo = LocalAiMathAndTiling.computeSamLetterbox(1040, 1000, targetSize = 1024)
        assertEquals(1024, geo.resizedWidth)
        assertEquals(985, geo.resizedHeight)
        val (w, h, cropped) = geo.cropValidMask(256, 256, FloatArray(256 * 256) { 0.5f })
        assertEquals(256, w)
        assertEquals(246, h) // round(256 * 985 / 1024)
        assertEquals(w * h, cropped.size)
    }

    @Test
    fun `cropValidMask returns non-square original-aspect mask untouched`() {
        val geo = LocalAiMathAndTiling.computeSamLetterbox(1040, 1000, targetSize = 1024)
        val probs = FloatArray(1040 * 1000)
        val (w, h, out) = geo.cropValidMask(1040, 1000, probs)
        assertEquals(1040, w)
        assertEquals(1000, h)
        assertTrue(out === probs)
    }

    @Test
    fun `letterbox forward then inverse crop round-trips normalized points`() {
        val sizes = listOf(1920 to 1080, 1080 to 1920, 1040 to 1000, 1000 to 1040, 4000 to 3000, 777 to 333)
        for ((ow, oh) in sizes) {
            val geo = LocalAiMathAndTiling.computeSamLetterbox(ow, oh, targetSize = 1024)
            val (cw, ch, cropped) = geo.cropValidMask(256, 256, FloatArray(256 * 256))
            assertEquals(cropped.size, cw * ch)
            for ((nx, ny) in listOf(0.1f to 0.2f, 0.5f to 0.5f, 0.9f to 0.95f)) {
                val (px, py) = geo.mapNormalizedPoint(nx, ny)
                // padded canvas coords -> 256 mask coords -> cropped mask coords -> normalized
                val mx = px / geo.targetSize * 256f
                val my = py / geo.targetSize * 256f
                assertEquals("x $ow x $oh", nx, mx / cw, 0.01f)
                assertEquals("y $ow x $oh", ny, my / ch, 0.01f)
            }
        }
    }

    @Test
    fun `normalizeLetterboxRgbPixels leaves padded right and bottom entries strictly at zero`() {
        val pixels = IntArray(2 * 1) { (0xFF shl 24) or (128 shl 16) or (64 shl 8) or 32 }
        val tensor = LocalAiMathAndTiling.normalizeLetterboxRgbPixels(
            pixels = pixels,
            validW = 2,
            validH = 1,
            targetW = 4,
            targetH = 4,
            isNhwc = false,
            bgrOrder = false,
            mean = floatArrayOf(0.485f, 0.456f, 0.406f),
            std = floatArrayOf(0.229f, 0.224f, 0.225f)
        )
        // Row 0 cols 0..1 are normalized non-zero, cols 2..3 and rows 1..3 stay 0f across all 3 channels
        val plane = 16
        assertTrue(tensor[0] != 0f)
        assertEquals(0f, tensor[2], 0f)
        assertEquals(0f, tensor[4], 0f)
        assertEquals(0f, tensor[plane + 2], 0f)
        assertEquals(0f, tensor[2 * plane + 15], 0f)
    }
}
