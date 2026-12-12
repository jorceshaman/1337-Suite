package com.danielsapps.suite1337.core.studio.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class Lut3dParserHardeningTest {

    private fun parse(text: String, ext: String = "cube"): Lut3dTable =
        Lut3dParser.parse(BufferedReader(StringReader(text)), ext)

    private fun identityCube(size: Int): String = buildString {
        appendLine("LUT_3D_SIZE $size")
        val d = (size - 1).toFloat()
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            appendLine("${r / d} ${g / d} ${b / d}")
        }
    }

    @Test
    fun `valid cube parses and keeps red fastest ordering`() {
        val lut = parse(identityCube(2))
        assertEquals(2, lut.size)
        // Second texel is (r=1,g=0,b=0).
        assertEquals(1f, lut.rgbData[3], 0f)
        assertEquals(0f, lut.rgbData[4], 0f)
    }

    @Test
    fun `non-finite values are rejected instead of reaching the shader`() {
        val inf = identityCube(2).replaceFirst("1.0 0.0 0.0", "1e999 0.0 0.0")
        val ex = assertThrows(IllegalArgumentException::class.java) { parse(inf) }
        assertTrue(ex.message!!.contains("Non-finite"))
    }

    @Test
    fun `conflicting size declarations fail with a clear error`() {
        val text = "LUT_3D_SIZE 2\nLUT_3D_SIZE 3\n" + "0 0 0\n".repeat(8)
        val ex = assertThrows(IllegalArgumentException::class.java) { parse(text) }
        assertTrue(ex.message!!.contains("Conflicting LUT_3D_SIZE"))
    }

    @Test
    fun `size header must be inside the supported range`() {
        assertThrows(IllegalArgumentException::class.java) { parse("LUT_3D_SIZE 1\n0 0 0\n") }
        assertThrows(IllegalArgumentException::class.java) { parse("LUT_3D_SIZE 130\n0 0 0\n") }
    }

    @Test
    fun `incomplete cube table is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { parse("LUT_3D_SIZE 2\n0 0 0\n1 1 1\n") }
    }

    /** Data rows with no size header must not be buffered without bound (OOM via a hostile or corrupt file). */
    @Test
    fun `headerless data rows stop at the largest supported lattice`() {
        val limitRows = Lut3dParser.MAX_DEFERRED_FLOATS / 3
        val reader = object : BufferedReader(StringReader("")) {
            private var emitted = 0
            override fun readLine(): String? = if (emitted++ <= limitRows + 8) "0.5 0.5 0.5" else null
        }
        val ex = assertThrows(IllegalArgumentException::class.java) { Lut3dParser.parse(reader, "cube") }
        assertTrue(ex.message!!.contains("exceed"))
    }

    @Test
    fun `3dl with a non-finite entry is rejected`() {
        val rows = buildString {
            for (r in 0 until 2) for (g in 0 until 2) for (b in 0 until 2) {
                appendLine("${r * 1023} ${g * 1023} ${b * 1023}")
            }
        }.replaceFirst("1023 1023 1023", "1e999 1023 1023")
        assertThrows(IllegalArgumentException::class.java) { parse(rows, "3dl") }
    }

    @Test
    fun `valid 3dl is normalised into the canonical lattice`() {
        val rows = buildString {
            appendLine("Mesh 4 10")
            for (r in 0 until 2) for (g in 0 until 2) for (b in 0 until 2) {
                appendLine("${r * 1023} ${g * 1023} ${b * 1023}")
            }
        }
        val lut = parse(rows, "3dl")
        assertEquals(2, lut.size)
        assertTrue(lut.rgbData.all { it == 0f || it == 1f })
    }
}
