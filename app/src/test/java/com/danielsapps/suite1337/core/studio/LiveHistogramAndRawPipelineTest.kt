package com.danielsapps.suite1337.core.studio

import com.danielsapps.suite1337.core.studio.color.HistogramWorkspace
import com.danielsapps.suite1337.core.studio.color.LiveHistogramAnalyzer
import com.danielsapps.suite1337.core.studio.raw.Png16BitEncoder
import com.danielsapps.suite1337.core.studio.raw.RawDevelopParams
import com.danielsapps.suite1337.core.studio.raw.RawTileMathProcessor
import com.danielsapps.suite1337.core.studio.raw.RawToneCurvePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

class LiveHistogramAndRawPipelineTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun `histogram bins RGB Rec709 luma clipping masks and clears stale residuals on reuse`() {
        val ws = HistogramWorkspace()
        val pixels = IntArray(64 * 64)
        // Top-left quadrant pure white (clipped highlight), bottom-right pure black (clipped shadow), rest mid gray (128)
        for (y in 0 until 64) {
            for (x in 0 until 64) {
                pixels[y * 64 + x] = when {
                    x < 32 && y < 32 -> argb(255, 255, 255)
                    x >= 32 && y >= 32 -> argb(0, 0, 0)
                    else -> argb(128, 64, 192)
                }
            }
        }
        LiveHistogramAnalyzer.analyzeArgbPixels(pixels, 64, 64, ws)
        assertEquals(64 * 64, ws.sampledPixelCount)
        assertEquals(1024, ws.highlightClippedCount)
        assertEquals(1024, ws.shadowClippedCount)
        assertEquals(25f, ws.highlightClipPercent, 0.05f)
        assertEquals(25f, ws.shadowClipPercent, 0.05f)
        assertEquals(1024, ws.rBins[255])
        assertEquals(1024, ws.rBins[0])
        assertEquals(2048, ws.rBins[128])
        assertEquals(2048, ws.gBins[64])
        assertEquals(2048, ws.bBins[192])
        assertTrue((ws.clipFlags[0].toInt() and LiveHistogramAnalyzer.CLIP_FLAG_HIGHLIGHT) != 0)
        assertTrue((ws.clipFlags[63 * 64 + 63].toInt() and LiveHistogramAnalyzer.CLIP_FLAG_SHADOW) != 0)

        // Reuse workspace with uniform neutral frame; old clipping residuals must vanish completely
        pixels.fill(argb(100, 100, 100))
        val prevGen = ws.generation
        LiveHistogramAnalyzer.analyzeArgbPixels(pixels, 64, 64, ws)
        assertTrue(ws.generation > prevGen)
        assertEquals(0, ws.highlightClippedCount)
        assertEquals(0, ws.shadowClippedCount)
        assertEquals(0, ws.rBins[255])
        assertEquals(0, ws.rBins[0])
        assertEquals(64 * 64, ws.lumaBins[100])
        assertTrue(ws.clipFlags.all { it.toInt() == 0 })
    }

    @Test
    fun `raw tile math handles exposure WB monotone curve and IEEE half conversion`() {
        // Half-float 1.0 (0x3C00), 0.5 (0x3800), 0.0 (0x0000)
        assertEquals(1.0f, RawTileMathProcessor.halfBitsToFloat(0x3C00.toShort()), 1e-5f)
        assertEquals(0.5f, RawTileMathProcessor.halfBitsToFloat(0x3800.toShort()), 1e-5f)
        assertEquals(0.0f, RawTileMathProcessor.halfBitsToFloat(0x0000.toShort()), 1e-5f)

        // Neutral WB = [1, 1, 1]; warm 9000K boosts red relative to blue
        val wb = FloatArray(3)
        RawTileMathProcessor.kelvinAndTintMultipliers(6500, 0f, wb)
        assertEquals(1f, wb[0], 1e-4f)
        assertEquals(1f, wb[1], 1e-4f)
        assertEquals(1f, wb[2], 1e-4f)
        RawTileMathProcessor.kelvinAndTintMultipliers(9000, 0f, wb)
        assertTrue(wb[0] > wb[2])

        // Monotone cubic spline stays non-decreasing on filmic S-curve
        val lut = RawTileMathProcessor.buildMonotoneCubicToneCurveLut(RawToneCurvePreset.FILMIC_S.anchors)
        for (i in 1 until lut.size) {
            assertTrue("Curve regressed at $i: ${lut[i]} < ${lut[i - 1]}", lut[i] + 1e-5f >= lut[i - 1])
        }

        // +1 EV roughly doubles linear light
        val pixel = floatArrayOf(0.5f, 0.5f, 0.5f)
        val linBefore = RawTileMathProcessor.srgbToLinear(pixel[0])
        RawTileMathProcessor.processFloatRgbTile(
            rgbTile = pixel,
            pixelCount = 1,
            params = RawDevelopParams(exposureEv = 1f),
            toneLut = FloatArray(0)
        )
        val linAfter = RawTileMathProcessor.srgbToLinear(pixel[0])
        assertEquals(linBefore * 2f, linAfter, 0.01f)
    }

    @Test
    fun `Png16BitEncoder writes valid RFC2083 signature 16-bit RGB IHDR and CRCs`() {
        val baos = ByteArrayOutputStream()
        Png16BitEncoder.encodeStreaming(width = 4, height = 2, output = baos) { y, rowRgb ->
            for (x in 0 until 4) {
                rowRgb[x * 3] = x / 3f
                rowRgb[x * 3 + 1] = y.toFloat()
                rowRgb[x * 3 + 2] = 0.5f
            }
        }
        val bytes = baos.toByteArray()
        assertEquals(0x89.toByte(), bytes[0])
        assertEquals('P'.code.toByte(), bytes[1])
        assertEquals('N'.code.toByte(), bytes[2])
        assertEquals('G'.code.toByte(), bytes[3])

        val buf = ByteBuffer.wrap(bytes)
        buf.position(8)
        val ihdrLen = buf.int
        assertEquals(13, ihdrLen)
        val typeBytes = ByteArray(4)
        buf.get(typeBytes)
        assertEquals("IHDR", String(typeBytes, Charsets.US_ASCII))
        val ihdrData = ByteArray(13)
        buf.get(ihdrData)
        val ihdrBuf = ByteBuffer.wrap(ihdrData)
        assertEquals(4, ihdrBuf.int)
        assertEquals(2, ihdrBuf.int)
        assertEquals(16, ihdrData[8].toInt() and 0xFF) // bitDepth = 16
        assertEquals(2, ihdrData[9].toInt() and 0xFF)  // colorType = 2 (RGB)
        val storedCrc = buf.int
        val crc = CRC32().apply {
            update(typeBytes)
            update(ihdrData)
        }.value.toInt()
        assertEquals(crc, storedCrc)
    }
}
