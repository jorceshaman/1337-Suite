package com.danielsapps.suite1337.core.pdf.scanner.cleanup

import com.danielsapps.suite1337.core.documents.scanner.DocumentImageFilters
import com.danielsapps.suite1337.core.documents.scanner.DocumentScanFilter
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ScannerCleanupAndHandwritingEraserTest {

    private fun luma(argb: Int): Double =
        0.299 * ((argb ushr 16) and 0xFF) + 0.587 * ((argb ushr 8) and 0xFF) + 0.114 * (argb and 0xFF)

    @Test
    fun `bleed through suppression lifts faint reverse side ghost ink to white while keeping crisp foreground text`() {
        val w = 96
        val h = 64
        val page = IntArray(w * h) { 0xFFF2F0EA.toInt() } // Off-white thin receipt paper (~240)
        // Reverse-side bleed-through ghost stroke (pale gray ~185, reflectance ~0.77)
        for (y in 18..46) for (x in 16..24) page[y * w + x] = 0xFFB8B6B0.toInt()
        // Real dark foreground printed text bar (black ~22, reflectance ~0.09)
        for (y in 18..46) for (x in 62..72) page[y * w + x] = 0xFF161616.toInt()

        val cleaned = DocumentIlluminationAndMoireProcessor.suppressThinPaperBleedThrough(page, w, h)
        val ghostBefore = luma(page[30 * w + 20])
        val ghostAfter = luma(cleaned[30 * w + 20])
        val textAfter = luma(cleaned[30 * w + 66])

        assertTrue("Ghost bleed-through should lift near paper white (before=$ghostBefore, after=$ghostAfter)", ghostAfter >= 242.0)
        assertTrue("Foreground ink must remain dark & sharp (after=$textAfter)", textAfter <= 40.0)
    }

    @Test
    fun `shadow removal normalizes dark illumination gradient and sauvola bw keeps blank shaded paper clean`() {
        val w = 96
        val h = 64
        val shaded = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Smooth shadow gradient from 125 (left) to 245 (right)
                val lum = (125 + (x * 120) / w).coerceIn(0, 255)
                shaded[y * w + x] = (0xFF shl 24) or (lum shl 16) or (lum shl 8) or lum
            }
        }
        // Dark ink line inside the shadowed region
        for (y in 20..44) for (x in 18..22) shaded[y * w + x] = 0xFF121212.toInt()

        val normalized = DocumentIlluminationAndMoireProcessor.removeShadowsAndGlare(shaded, w, h)
        val leftPaperAfter = luma(normalized[32 * w + 6])
        val rightPaperAfter = luma(normalized[32 * w + 88])
        assertTrue("Expected shadow leveling (left=$leftPaperAfter, right=$rightPaperAfter)", abs(leftPaperAfter - rightPaperAfter) < 18.0)

        val bw = DocumentImageFilters.applyFilter(shaded, w, h, DocumentScanFilter.BLACK_AND_WHITE)
        // Blank shaded region must stay pure white (no speckle noise), ink stroke must stay black
        assertTrue((bw[32 * w + 6] and 0xFF) == 255)
        assertTrue((bw[32 * w + 20] and 0xFF) == 0)
    }

    @Test
    fun `screen moire filter reduces rainbow chroma interference on photographed monitor`() {
        val w = 64
        val h = 48
        val moire = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Repeating RGB subpixel rainbow interference on white display
                val band = (x + y) % 3
                moire[y * w + x] = when (band) {
                    0 -> 0xFFFFD6D6.toInt()
                    1 -> 0xFFD6FFD6.toInt()
                    else -> 0xFFD6D6FF.toInt()
                }
            }
        }
        fun avgChroma(arr: IntArray): Double = arr.map { px ->
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            (maxOf(r, g, b) - minOf(r, g, b)).toDouble()
        }.average()

        val cleaned = DocumentIlluminationAndMoireProcessor.removeScreenMoire(moire, w, h)
        assertTrue("Expected chroma moire suppression (before=${avgChroma(moire)}, after=${avgChroma(cleaned)})",
            avgChroma(cleaned) < avgChroma(moire) * 0.45)
    }

    @Test
    fun `erase handwriting cleans blue red pen and lighter pencil while preserving dense printed black text even where crossed`() {
        val w = 100
        val h = 80
        val sheet = IntArray(w * h) { 0xFFFAF8F5.toInt() }

        // Dense printed black typography bar (x=15..35, y=35..43)
        for (y in 35..43) for (x in 15..35) sheet[y * w + x] = 0xFF101010.toInt()

        // Blue pen circle / stroke crossing RIGHT through the black printed text bar
        for (y in 20..58) sheet[y * w + 25] = 0xFF1D4ED8.toInt()
        for (x in 10..42) sheet[22 * w + x] = 0xFF1D4ED8.toInt()

        // Red teacher checkmark on right side
        for (i in 0..16) {
            sheet[(40 + i) * w + (60 + i)] = 0xFFDC2626.toInt()
            sheet[(56 - i) * w + (76 + i)] = 0xFFDC2626.toInt()
        }

        // Lighter graphite pencil annotation (achromatic mid-gray ~148, rho ~0.60, isolated component)
        for (x in 55..85) {
            sheet[20 * w + x] = 0xFF949494.toInt()
            sheet[21 * w + x] = 0xFF989898.toInt()
        }

        val (cleaned, mask) = FingerStainAndHandwritingEraser.eraseHandwritingCleanWorksheet(sheet, w, h)

        // Blue pen mark outside text is erased to paper white
        assertTrue(mask[22 * w + 12])
        assertTrue("Blue pen should be erased to paper tone", luma(cleaned[22 * w + 12]) >= 238.0)

        // Red checkmark is erased
        assertTrue(mask[46 * w + 66])
        assertTrue("Red ink should be erased to paper tone", luma(cleaned[46 * w + 66]) >= 238.0)

        // Lighter graphite pencil mark is erased
        assertTrue("Pencil stroke should be detected & erased", mask[20 * w + 70])
        assertTrue("Pencil stroke should match paper tone", luma(cleaned[20 * w + 70]) >= 238.0)

        // Printed black typography survives untouched — even right next to the crossing blue pen!
        assertTrue("Printed black letter must survive", !mask[39 * w + 20] && luma(cleaned[39 * w + 20]) <= 30.0)
        assertTrue("Printed black pixel crossed by pen must survive", !mask[39 * w + 25] && luma(cleaned[39 * w + 25]) <= 30.0)
    }

    @Test
    fun `auto remove edge fingers fills border skin tone blob with local paper grain`() {
        val w = 96
        val h = 96
        val page = IntArray(w * h) { 0xFFF5F5F5.toInt() }
        // Skin-toned thumb holding the left margin edge (x=0..9, y=35..58)
        for (y in 35..58) for (x in 0..9) page[y * w + x] = 0xFFD99E7B.toInt()
        // Interior printed text must NOT be touched
        for (y in 40..50) for (x in 40..60) page[y * w + x] = 0xFF151515.toInt()

        val (cleaned, mask) = FingerStainAndHandwritingEraser.autoRemoveEdgeFingers(page, w, h)
        assertTrue("Border thumb should be detected", mask[46 * w + 4])
        assertTrue("Border thumb should be replaced with paper tone", luma(cleaned[46 * w + 4]) >= 225.0)
        assertTrue("Interior text must remain intact", !mask[45 * w + 50] && luma(cleaned[45 * w + 50]) <= 30.0)
    }
}
