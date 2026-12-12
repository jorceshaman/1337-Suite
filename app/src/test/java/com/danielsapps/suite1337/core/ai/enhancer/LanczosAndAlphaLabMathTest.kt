package com.danielsapps.suite1337.core.ai.enhancer

import com.danielsapps.suite1337.core.ai.local.LocalAiMathAndTiling
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class LanczosAndAlphaLabMathTest {

    @Test
    fun `lanczos3 resampler preserves dimensions, solid color, and opaque alpha`() {
        val src = InMemoryPixelRaster(16, 12)
        val fill = (0xFF shl 24) or (120 shl 16) or (180 shl 8) or 60
        val row = IntArray(16) { fill }
        for (y in 0 until 12) src.writeRow(y, row)

        val dst = InMemoryPixelRaster(32, 24)
        Lanczos3Resampler.resample(source = src, destination = dst, preserveAlpha = true)

        val outRow = IntArray(32)
        for (y in 0 until 24) {
            dst.readRow(y, outRow)
            for (x in 0 until 32) {
                val px = outRow[x]
                assertEquals(255, (px ushr 24) and 0xFF)
                assertTrue(abs(((px ushr 16) and 0xFF) - 120) <= 2)
                assertTrue(abs(((px ushr 8) and 0xFF) - 180) <= 2)
                assertTrue(abs((px and 0xFF) - 60) <= 2)
            }
        }
    }

    @Test
    fun `disk backed raster strip read write and png streaming encoder work cleanly`() {
        val dir = java.nio.file.Files.createTempDirectory("enhancer_raster_test_").toFile()
        try {
            val disk = DiskBackedArgbImage(40, 30, File(dir, "test_disk.argb"), deleteFileOnClose = true)
            disk.use { raster ->
                for (y in 0 until 30) {
                    val line = IntArray(40) { x ->
                        val r = (x * 6) and 0xFF
                        val g = (y * 8) and 0xFF
                        val b = 200
                        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                    raster.writeRow(y, line)
                }

                val check = IntArray(40)
                raster.readRow(15, check)
                assertEquals(60, (check[10] ushr 16) and 0xFF)
                assertEquals(120, (check[10] ushr 8) and 0xFF)
                assertEquals(200, check[10] and 0xFF)

                val pngFile = File(dir, "streamed.png")
                StreamedPngEncoder.encode(raster, pngFile)
                assertTrue(pngFile.exists() && pngFile.length() > 100L)
                val hdr = pngFile.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
                assertEquals(0x89.toByte(), hdr[0])
                assertEquals('P'.code.toByte(), hdr[1])
                assertEquals('N'.code.toByte(), hdr[2])
                assertEquals('G'.code.toByte(), hdr[3])
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `bleedForegroundColorsIntoTransparent eliminates black fringes around cutouts`() {
        // 5x5 image with central bright red pixel (240, 30, 20) surrounded by black transparent (0, 0, 0, alpha=0)
        val pixels = IntArray(25) { 0x00000000 }
        pixels[12] = (255 shl 24) or (240 shl 16) or (30 shl 8) or 20

        val (bledRgb, origAlpha) = LocalAiMathAndTiling.bleedForegroundColorsIntoTransparent(
            argbPixels = pixels,
            width = 5,
            height = 5,
            iterations = 4
        )
        assertEquals(255, origAlpha[12].toInt() and 0xFF)
        assertEquals(0, origAlpha[0].toInt() and 0xFF)
        // Adjacent transparent pixel at index 11 must adopt foreground red color rather than black (0,0,0)
        val adj = bledRgb[11]
        assertTrue(((adj ushr 16) and 0xFF) > 200)
        assertTrue(((adj ushr 8) and 0xFF) < 50)
    }

    @Test
    fun `CIE LAB roundtrip and luminance-preserving colorization keep exact L star`() {
        val lab = LabColorizationEngine.srgbToLab(142, 196, 84)
        val backArgb = LabColorizationEngine.labToSrgbArgb(lab[0], lab[1], lab[2], alpha = 255)
        assertTrue(abs(((backArgb ushr 16) and 0xFF) - 142) <= 2)
        assertTrue(abs(((backArgb ushr 8) and 0xFF) - 196) <= 2)
        assertTrue(abs((backArgb and 0xFF) - 84) <= 2)

        // Apply predicted warm chrominance onto neutral grayscale raster -> luminance stays sharp
        val grayRaster = InMemoryPixelRaster(8, 8)
        val row = IntArray(8) { x ->
            val v = 40 + x * 25
            (255 shl 24) or (v shl 16) or (v shl 8) or v
        }
        for (y in 0 until 8) grayRaster.writeRow(y, row)

        val lBefore = FloatArray(8) { x ->
            grayRaster.readRow(0, row)
            val px = row[x]
            LabColorizationEngine.srgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF)[0]
        }

        val abA = FloatArray(4) { 25f }
        val abB = FloatArray(4) { 20f }
        LabColorizationEngine.applyPredictedAbPreservingLuminance(
            raster = grayRaster,
            abGridA = abA,
            abGridB = abB,
            gridW = 2,
            gridH = 2,
            saturation = 1.0f
        )

        val outRow = IntArray(8)
        grayRaster.readRow(4, outRow)
        for (x in 0 until 8) {
            val px = outRow[x]
            val lAfter = LabColorizationEngine.srgbToLab((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF)[0]
            assertTrue("Expected luminance L* preserved within tolerance", abs(lAfter - lBefore[x]) < 2.5f)
            // Warm tint means R > B
            assertTrue(((outRow[x] ushr 16) and 0xFF) > (outRow[x] and 0xFF))
        }
    }

    @Test
    fun `fp16 half conversion round-trips standard normalized tensor values`() {
        for (sample in listOf(0f, 0.25f, 0.5f, 1.0f, -1.0f, 0.125f)) {
            val h = LocalAiMathAndTiling.floatToHalf(sample)
            val f = LocalAiMathAndTiling.halfToFloat(h.toInt() and 0xFFFF)
            assertTrue("Mismatch for $sample -> $f", abs(f - sample) < 1e-3f)
        }
    }

    @Test
    fun `DiskBackedArgbImage sub-region read write and RollingBandTileAccumulator reuse single band allocation`() {
        val dir = java.nio.file.Files.createTempDirectory("band_region_test_").toFile()
        try {
            val disk = DiskBackedArgbImage(32, 24, File(dir, "sub.argb"), deleteFileOnClose = true)
            disk.use { raster ->
                val patch = IntArray(6 * 4) { i -> (0xFF shl 24) or (i shl 16) or ((i * 3) shl 8) or 99 }
                raster.writeRegion(10, 8, 6, 4, patch)
                val readBack = raster.readRegion(10, 8, 6, 4)
                assertTrue(patch.contentEquals(readBack))
            }

            // RollingBandTileAccumulator stitches overlapping tiles with 1 band allocation
            val dst = InMemoryPixelRaster(64, 64)
            val acc = RollingBandTileAccumulator(outW = 64, outH = 64, maxTileOutH = 24, destination = dst)
            val tiles = LocalAiMathAndTiling.computeOverlappingTiles(32, 32, tileSize = 10, overlap = 2)
            for (tile in tiles) {
                val tileOutW = tile.srcW * 2
                val tileOutH = tile.srcH * 2
                val pixels = IntArray(tileOutW * tileOutH) { (0xFF shl 24) or (80 shl 16) or (140 shl 8) or 200 }
                acc.accumulateTile(tile, 2, pixels)
            }
            acc.finish()
            assertEquals(1, acc.bandAllocationCount)
            val row = IntArray(64)
            dst.readRow(63, row)
            assertEquals((0xFF shl 24) or (80 shl 16) or (140 shl 8) or 200, row[63])
        } finally {
            dir.deleteRecursively()
        }
    }
}
