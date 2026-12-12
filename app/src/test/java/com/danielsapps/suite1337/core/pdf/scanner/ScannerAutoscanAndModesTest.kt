package com.danielsapps.suite1337.core.pdf.scanner

import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.documents.scanner.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class ScannerAutoscanAndModesTest {

    private fun stableQuad(dx: Float = 0f, dy: Float = 0f): DocumentQuad = DocumentQuad(
        topLeft = Point2D(0.12f + dx, 0.14f + dy),
        topRight = Point2D(0.88f + dx, 0.15f + dy),
        bottomRight = Point2D(0.86f + dx, 0.87f + dy),
        bottomLeft = Point2D(0.10f + dx, 0.86f + dy)
    )

    @Test
    fun `turn page mode never double fires on stationary page until motion spike and fresh stability`() {
        val sm = AutoscanAndTurnPageStateMachine(
            stabilityDurationMs = 800L,
            cornerStabilityThresholdNorm = 0.03f,
            maxStableMotionDelta = 0.025f,
            pageTurnMotionSpikeThreshold = 0.09f,
            minMotionSpikeFrames = 2,
            minSharpnessScore = 0.01f
        )
        sm.mode = ScannerAutoTriggerMode.TURN_PAGE_AUTO_CAPTURE

        val q = stableQuad()
        var t = 0L
        var firedAt = -1
        for (i in 0..10) {
            val ev = sm.onFrame(t, q, true, interFrameLumaDelta = 0.005f, sharpnessScore = 0.05f)
            if (ev.fireCapture) {
                firedAt = i
                break
            }
            t += 150L
        }
        assertTrue("Expected initial capture to fire", firedAt >= 0)
        assertEquals(1, sm.captureCount)
        assertEquals(TurnPagePhase.AWAITING_PAGE_TURN_MOTION, sm.phase)

        // Feed 60 stationary frames spanning 9 seconds -> MUST NEVER double-fire!
        for (i in 0 until 60) {
            t += 150L
            val ev = sm.onFrame(t, q, true, interFrameLumaDelta = 0.004f, sharpnessScore = 0.06f)
            assertFalse("Stationary frame $i must NOT double-fire", ev.fireCapture)
            assertEquals(1, sm.captureCount)
        }

        // Single brief flicker spike (1 frame < minMotionSpikeFrames=2) must NOT unlock capture.
        t += 150L
        assertFalse(sm.onFrame(t, q, true, interFrameLumaDelta = 0.12f, sharpnessScore = 0.02f).fireCapture)
        t += 150L
        assertFalse(sm.onFrame(t, q, true, interFrameLumaDelta = 0.005f, sharpnessScore = 0.06f).fireCapture)
        assertEquals(TurnPagePhase.AWAITING_PAGE_TURN_MOTION, sm.phase)

        // Real page-turn motion spike across 3 frames -> transitions to MOTION_IN_PROGRESS.
        repeat(3) {
            t += 120L
            val ev = sm.onFrame(t, null, false, interFrameLumaDelta = 0.19f, sharpnessScore = 0.004f)
            assertFalse(ev.fireCapture)
        }
        assertEquals(TurnPagePhase.MOTION_IN_PROGRESS, sm.phase)

        // Fresh page settles, blurry frame holds off, then sharp stability window completes -> capture #2!
        t += 150L
        assertFalse(sm.onFrame(t, q, true, interFrameLumaDelta = 0.008f, sharpnessScore = 0.002f).fireCapture)
        assertEquals(TurnPagePhase.MOTION_IN_PROGRESS, sm.phase)

        var firedSecond = false
        for (i in 0..10) {
            t += 150L
            val ev = sm.onFrame(t, q, true, interFrameLumaDelta = 0.005f, sharpnessScore = 0.05f)
            if (ev.fireCapture) {
                firedSecond = true
                break
            }
        }
        assertTrue("Expected second capture after page turn + fresh stability", firedSecond)
        assertEquals(2, sm.captureCount)
        assertEquals(TurnPagePhase.AWAITING_PAGE_TURN_MOTION, sm.phase)
    }

    @Test
    fun `hands free autoscan ignores blurry frames and resets countdown when quad drifts`() {
        val sm = AutoscanAndTurnPageStateMachine(stabilityDurationMs = 600L)
        sm.mode = ScannerAutoTriggerMode.HANDS_FREE_AUTOSCAN

        val q1 = stableQuad(0f, 0f)
        // Blurry frame cannot start countdown
        val blur = sm.onFrame(0L, q1, true, interFrameLumaDelta = 0.002f, sharpnessScore = 0.001f)
        assertFalse(blur.isQuadStable)
        assertTrue(blur.isBlurry)

        // Start stable countdown
        sm.onFrame(100L, q1, true, interFrameLumaDelta = 0.004f, sharpnessScore = 0.05f)
        val mid = sm.onFrame(450L, q1, true, interFrameLumaDelta = 0.004f, sharpnessScore = 0.05f)
        assertTrue(mid.countdownProgress > 0.5f)
        assertFalse(mid.fireCapture)

        // Drift quad sharply -> resets countdown to 0
        val drifted = sm.onFrame(550L, stableQuad(0.08f, 0.04f), true, interFrameLumaDelta = 0.004f, sharpnessScore = 0.05f)
        assertEquals(0f, drifted.countdownProgress, 0.01f)
        assertFalse(drifted.fireCapture)
    }

    @Test
    fun `dual page book spine split respects LTR and RTL order and curved dewarp straightens parabolic text lines`() {
        val w = 240
        val h = 140
        val spread = IntArray(w * h) { 0xFFFFFFFF.toInt() }

        // Dark vertical binding spine at x = 114 (~0.475)
        for (y in 0 until h) {
            for (x in 110..118) {
                spread[y * w + x] = 0xFF3A3A3A.toInt()
            }
        }
        // Left page has darker blue marker square; right page has red marker square to verify LTR vs RTL ordering
        for (y in 30..100) {
            for (x in 20..80) spread[y * w + x] = 0xFF1E3A8A.toInt()
            for (x in 150..210) spread[y * w + x] = 0xFF991B1B.toInt()
        }

        val spineFrac = BookDewarpAndSpecialLayoutsEngine.detectSpineXFraction(spread, w, h)
        assertTrue("Expected spine near 0.475, got $spineFrac", abs(spineFrac - 0.475f) < 0.05f)

        val ltr = BookDewarpAndSpecialLayoutsEngine.splitAndDewarpBookSpread(spread, w, h, BookReadingOrder.LTR, applyDewarp = false)
        val rtl = BookDewarpAndSpecialLayoutsEngine.splitAndDewarpBookSpread(spread, w, h, BookReadingOrder.RTL, applyDewarp = false)
        val ltrFirstCenter = ltr.firstPage.argb[(65 * ltr.firstPage.width) + 40]
        val rtlFirstCenter = rtl.firstPage.argb[(65 * rtl.firstPage.width) + 40]
        assertTrue("LTR first page should contain blue left page", (ltrFirstCenter and 0xFF) > ((ltrFirstCenter ushr 16) and 0xFF))
        assertTrue("RTL first page should contain red right page", ((rtlFirstCenter ushr 16) and 0xFF) > (rtlFirstCenter and 0xFF))

        // Construct curved synthetic single book page with parabolic arched top & bottom ink lines
        val pw = 160
        val ph = 120
        val curved = IntArray(pw * ph) { 0xFFFFFFFF.toInt() }
        fun parabolaTop(u: Double): Double = 0.20 + 0.16 * (u - 0.5) * (u - 0.5) * 4.0 // curves down by 16% at edges
        fun parabolaBot(u: Double): Double = 0.72 + 0.16 * (u - 0.5) * (u - 0.5) * 4.0
        for (x in 4 until pw - 4) {
            val u = x.toDouble() / (pw - 1)
            val yt = (parabolaTop(u) * (ph - 1)).roundToInt().coerceIn(2, ph - 3)
            val yb = (parabolaBot(u) * (ph - 1)).roundToInt().coerceIn(2, ph - 3)
            for (dy in -1..1) {
                curved[(yt + dy) * pw + x] = 0xFF111111.toInt()
                curved[(yb + dy) * pw + x] = 0xFF111111.toInt()
            }
        }

        val dewarped = BookDewarpAndSpecialLayoutsEngine.dewarpCurvedBookPage(curved, pw, ph)
        // Measure Y-centroid variation of top ink line across left/mid/right strips after dewarping
        fun rowSpread(argb: IntArray): Int {
            val topYs = ArrayList<Int>()
            for (x in listOf(18, 48, 80, 112, 142)) {
                for (y in 0 until ph / 2) {
                    if ((argb[y * pw + x] and 0xFF) < 120) {
                        topYs += y
                        break
                    }
                }
            }
            return if (topYs.isEmpty()) 999 else (topYs.max() - topYs.min())
        }
        val spreadBefore = rowSpread(curved)
        val spreadAfter = rowSpread(dewarped.argb)
        assertTrue("Expected dewarping to flatten curved text line (before=$spreadBefore, after=$spreadAfter)", spreadAfter < spreadBefore)
    }

    @Test
    fun `business card extractor parses all contact fields into vCard 4 and vCard 3`() {
        val sampleOcr = """
            Elena Vance
            Principal Systems Architect
            Kestrel Labs Inc.
            Tel: +1 (512) 555-0194
            Mobile: 512-555-0148
            elena.vance@kestrellabs.example
            www.kestrellabs.example
            742 Evergreen Terrace, Suite 400, Austin, TX 78701
        """.trimIndent()
        val contact = BusinessCardVcfExtractor.extractContactFromOcr(sampleOcr)
        assertEquals("Elena Vance", contact.fullName)
        assertEquals("Principal Systems Architect", contact.jobTitle)
        assertEquals("Kestrel Labs Inc.", contact.company)
        assertEquals(2, contact.phones.size)
        assertEquals("elena.vance@kestrellabs.example", contact.emails.firstOrNull())
        assertTrue(contact.urls.any { it.contains("kestrellabs.example") })
        assertTrue(contact.address.contains("742 Evergreen Terrace"))

        val v4 = BusinessCardVcfExtractor.toVcardString(contact, version4 = true)
        assertTrue(v4.contains("VERSION:4.0"))
        assertTrue(v4.contains("FN:Elena Vance"))
        assertTrue(v4.contains("N:Vance;Elena;;;"))
        assertTrue(v4.contains("VALUE=uri:tel:+15125550194"))
        assertTrue(v4.contains("EMAIL;TYPE=work:elena.vance@kestrellabs.example"))
        assertTrue(v4.contains("END:VCARD"))

        val v3 = BusinessCardVcfExtractor.toVcardString(contact, version4 = false)
        assertTrue(v3.contains("VERSION:3.0"))
        assertTrue(v3.contains("TEL;TYPE=WORK,VOICE:+1 (512) 555-0194"))
    }

    @Test
    fun `multi card collage layout keeps 2 to 8 items strictly inside page bounds without overlaps and ID sheet keeps 1 to 1 ratio`() {
        val pageW = 595f
        val pageH = 842f
        val margin = 24f
        for (count in 2..8) {
            val ratios = List(count) { i -> if (i % 2 == 0) 0.72f else 1.58f }
            val rects = BookDewarpAndSpecialLayoutsEngine.planMultiItemCollageLayout(ratios, pageW, pageH, margin, gutter = 12f)
            assertEquals(count, rects.size)
            rects.forEach { r ->
                assertTrue(r.left >= margin - 0.1f && r.right <= pageW - margin + 0.1f)
                assertTrue(r.top >= margin - 0.1f && r.bottom <= pageH - margin + 0.1f)
                assertTrue(r.width > 10f && r.height > 10f)
            }
            for (i in rects.indices) {
                for (j in i + 1 until rects.size) {
                    val a = rects[i]; val b = rects[j]
                    val overlaps = a.left < b.right - 0.5f && a.right > b.left + 0.5f &&
                        a.top < b.bottom - 0.5f && a.bottom > b.top + 0.5f
                    assertFalse("Collage cells $i and $j overlapped for count=$count", overlaps)
                }
            }
        }

        // Verify CR80 ID-1 1:1 physical proportions on A4 (210 x 297 mm -> 85.60 x 53.98 mm)
        val (sheetW, sheetH) = BookDewarpAndSpecialLayoutsEngine.sheetPixelSize(com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset.A4, dpi = 200)
        val (front, back) = BookDewarpAndSpecialLayoutsEngine.planIdCardOneToOneRects(sheetW, sheetH, IdCardPhysicalStandard.CR80_ID1, com.danielsapps.suite1337.core.documents.pdf.PdfPageSizePreset.A4)
        val cardWFrac = front.width / sheetW
        assertEquals(85.60f / 210f, cardWFrac, 0.005f)
        assertTrue(back.top > front.bottom)
    }

    @Test
    fun `timestamp and project note stamp formatter respects flags`() {
        val cfg = ScanTimestampNoteStampConfig(
            enabled = true,
            includeDate = true,
            includeTime = false,
            projectNoteLabel = "Expense #42",
            epochMillisOverride = 1_767_000_000_000L
        )
        val text = cfg.formatStampText()
        assertTrue(text.contains("Expense #42"))
        assertFalse(text.contains(":"))
    }
}
