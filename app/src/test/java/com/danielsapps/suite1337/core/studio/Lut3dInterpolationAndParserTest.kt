package com.danielsapps.suite1337.core.studio

import com.danielsapps.suite1337.core.studio.color.Lut3dParser
import com.danielsapps.suite1337.core.studio.color.Lut3dProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class Lut3dInterpolationAndParserTest {

    @Test
    fun `identity cube preserves arbitrary RGB samples accurately`() {
        val table = Lut3dParser.createIdentity(size = 5, title = "Identity Test")
        val out = FloatArray(3)
        val probes = listOf(
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(1f, 1f, 1f),
            floatArrayOf(0.25f, 0.5f, 0.75f),
            floatArrayOf(0.13f, 0.62f, 0.91f)
        )
        for (p in probes) {
            Lut3dProcessor.sampleTrilinear(table, p[0], p[1], p[2], intensity = 1f, outRgb = out)
            assertEquals(p[0], out[0], 1e-4f)
            assertEquals(p[1], out[1], 1e-4f)
            assertEquals(p[2], out[2], 1e-4f)
        }
    }

    @Test
    fun `cube parser handles domain bounds and exact trilinear interpolation`() {
        val cubeText = """
            # Test 2x2x2 cube
            TITLE "Corner Cube"
            DOMAIN_MIN 0.0 0.0 0.0
            DOMAIN_MAX 1.0 1.0 1.0
            LUT_3D_SIZE 2
            0.0 0.0 0.0
            1.0 0.0 0.0
            0.0 1.0 0.0
            1.0 1.0 0.0
            0.0 0.0 1.0
            1.0 0.0 1.0
            0.0 1.0 1.0
            1.0 0.5 0.25
        """.trimIndent()

        val table = Lut3dParser.parse(cubeText.byteInputStream().bufferedReader(), "cube")
        assertEquals("Corner Cube", table.title)
        assertEquals(2, table.size)

        val out = FloatArray(3)
        // Midpoint (0.5, 0.5, 0.5) = exact average of all 8 corners
        // R: (0+1+0+1+0+1+0+1)/8 = 0.5
        // G: (0+0+1+1+0+0+1+0.5)/8 = 3.5/8 = 0.4375
        // B: (0+0+0+0+1+1+1+0.25)/8 = 3.25/8 = 0.40625
        Lut3dProcessor.sampleTrilinear(table, 0.5f, 0.5f, 0.5f, intensity = 1f, outRgb = out)
        assertEquals(0.5f, out[0], 1e-4f)
        assertEquals(0.4375f, out[1], 1e-4f)
        assertEquals(0.40625f, out[2], 1e-4f)

        // Asymmetric point (0.25, 0.75, 0.5)
        // 0% intensity returns input unchanged
        Lut3dProcessor.sampleTrilinear(table, 0.25f, 0.75f, 0.5f, intensity = 0f, outRgb = out)
        assertEquals(0.25f, out[0], 1e-4f)
        assertEquals(0.75f, out[1], 1e-4f)
        assertEquals(0.5f, out[2], 1e-4f)

        // 50% intensity blends midway between input and LUT output
        val full = FloatArray(3)
        val half = FloatArray(3)
        Lut3dProcessor.sampleTrilinear(table, 0.8f, 0.9f, 0.85f, intensity = 1f, outRgb = full)
        Lut3dProcessor.sampleTrilinear(table, 0.8f, 0.9f, 0.85f, intensity = 0.5f, outRgb = half)
        assertEquals((0.8f + full[0]) * 0.5f, half[0], 1e-4f)
        assertEquals((0.9f + full[1]) * 0.5f, half[1], 1e-4f)
        assertEquals((0.85f + full[2]) * 0.5f, half[2], 1e-4f)
    }

    @Test
    fun `3dl parser transposes blue-fastest order to canonical red-fastest`() {
        // 2x2x2 .3dl order is r outer, g middle, b inner (blue fastest), integer range 0..1023
        val text3dl = """
            # Autodesk .3dl sample
            0 1023
            0 0 0
            0 0 1023
            0 1023 0
            0 1023 1023
            1023 0 0
            1023 0 1023
            1023 1023 0
            1023 1023 1023
        """.trimIndent()

        val table = Lut3dParser.parse(text3dl.byteInputStream().bufferedReader(), "3dl", "Sample3DL")
        assertEquals(2, table.size)
        val out = FloatArray(3)
        // Pure red corner (1, 0, 0) must map to (1, 0, 0)
        Lut3dProcessor.sampleTrilinear(table, 1f, 0f, 0f, intensity = 1f, outRgb = out)
        assertEquals(1f, out[0], 1e-3f)
        assertEquals(0f, out[1], 1e-3f)
        assertEquals(0f, out[2], 1e-3f)
        // Pure blue corner (0, 0, 1) must map to (0, 0, 1)
        Lut3dProcessor.sampleTrilinear(table, 0f, 0f, 1f, intensity = 1f, outRgb = out)
        assertEquals(0f, out[0], 1e-3f)
        assertEquals(0f, out[1], 1e-3f)
        assertEquals(1f, out[2], 1e-3f)
    }

    @Test
    fun `writeBlendedCubeFile round-trips scaled intensity accurately`() {
        val tempDir = Files.createTempDirectory("lut_roundtrip").toFile()
        try {
            val outFile = File(tempDir, "blended.cube")
            val source = Lut3dParser.parse(
                Lut3dParser.buildStarterCubeText("crisp_monochrome").byteInputStream().bufferedReader(),
                "cube"
            )
            Lut3dProcessor.writeBlendedCubeFile(source, intensity = 0.5f, outFile = outFile)
            assertTrue(outFile.isFile && outFile.length() > 100L)

            val reloaded = Lut3dParser.parse(outFile)
            assertEquals(source.size, reloaded.size)
            val expected = FloatArray(3)
            val actual = FloatArray(3)
            Lut3dProcessor.sampleTrilinear(source, 0.9f, 0.2f, 0.3f, intensity = 0.5f, outRgb = expected)
            Lut3dProcessor.sampleTrilinear(reloaded, 0.9f, 0.2f, 0.3f, intensity = 1.0f, outRgb = actual)
            assertEquals(expected[0], actual[0], 1e-3f)
            assertEquals(expected[1], actual[1], 1e-3f)
            assertEquals(expected[2], actual[2], 1e-3f)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
