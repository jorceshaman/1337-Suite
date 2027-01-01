package com.danielsapps.suite1337.core.camera.photoscan

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.documents.scanner.DocumentQuad
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class PhotoScanEngineAndGuideTest {

    @Test
    fun `dot guide controller traverses full 4-dot dwell state machine`() {
        val ctrl = PhotoScanDotGuideController(glareRemovalEnabled = true, requiredDwellMs = 300L)
        assertEquals(PhotoScanGuideStage.IDLE, ctrl.stage)

        val base = ctrl.onBaseFrameCaptured(
            baseQuadNorm = DocumentQuad.fullPage(),
            timestampMs = 1_000L,
            pitchDeg = 0f,
            rollDeg = 0f
        )
        assertEquals(PhotoScanGuideStage.BASE_CAPTURED, base.stage)
        assertEquals(4, base.dots.size)
        assertEquals(0, base.completedDotCount)
        assertFalse(base.fastSingleShotBypassed)

        val expectedStages = listOf(
            PhotoScanGuideStage.DOT_2,
            PhotoScanGuideStage.DOT_3,
            PhotoScanGuideStage.DOT_4,
            PhotoScanGuideStage.COMPLETE
        )
        var t = 1_250L
        for (dotIdx in 0 until 4) {
            val target = base.dots[dotIdx]
            // Shift print so target dot moves onto viewfinder center (0.5, 0.5)
            val dx = 0.5f - target.baseX
            val dy = 0.5f - target.baseY

            val first = ctrl.onTrackingTelemetry(dx, dy, sharpnessScore = 0.01f, pitchDeg = 0f, rollDeg = 0f, timestampMs = t, motionJitterNorm = 0f)
            assertNull("Must not fire immediately on entering dot $dotIdx", first.triggerAutoCaptureDotIndex)
            assertEquals(dotIdx, first.activeDotIndex)

            val mid = ctrl.onTrackingTelemetry(dx, dy, sharpnessScore = 0.01f, pitchDeg = 0f, rollDeg = 0f, timestampMs = t + 150L, motionJitterNorm = 0f)
            assertNull("Must still be dwelling at +150ms", mid.triggerAutoCaptureDotIndex)
            assertTrue(mid.dwellProgress in 0.45f..0.55f)

            val fire = ctrl.onTrackingTelemetry(dx, dy, sharpnessScore = 0.01f, pitchDeg = 0f, rollDeg = 0f, timestampMs = t + 310L, motionJitterNorm = 0f)
            assertEquals("Auto-shutter must fire at +310ms for dot $dotIdx", dotIdx, fire.triggerAutoCaptureDotIndex)

            val ack = ctrl.onDotFrameCaptured(dotIdx, timestampMs = t + 320L)
            assertEquals(expectedStages[dotIdx], ack.stage)
            assertEquals(dotIdx + 1, ack.completedDotCount)
            assertTrue(ack.dots[dotIdx].captured)
            t += 900L
        }
        assertEquals(PhotoScanGuideStage.COMPLETE, ctrl.stage)
    }

    @Test
    fun `dot guide controller resets dwell on jitter, tilt excess, and blurry frames`() {
        val ctrl = PhotoScanDotGuideController(
            glareRemovalEnabled = true,
            requiredDwellMs = 300L,
            maxJitterNorm = 0.014f,
            maxTiltDeltaDeg = 12.0f,
            minSharpnessScore = 0.0025f
        )
        val base = ctrl.onBaseFrameCaptured(DocumentQuad.fullPage(), timestampMs = 0L, pitchDeg = 0f, rollDeg = 0f)
        val d0 = base.dots[0]
        val dx = 0.5f - d0.baseX
        val dy = 0.5f - d0.baseY

        // Dwell 200ms steady -> inject jitter -> dwell must reset
        ctrl.onTrackingTelemetry(dx, dy, 0.01f, 0f, 0f, 200L, motionJitterNorm = 0f)
        val mid = ctrl.onTrackingTelemetry(dx, dy, 0.01f, 0f, 0f, 400L, motionJitterNorm = 0f)
        assertTrue(mid.dwellProgress > 0.6f)
        val jittered = ctrl.onTrackingTelemetry(dx, dy, 0.01f, 0f, 0f, 450L, motionJitterNorm = 0.03f)
        assertTrue(jittered.isJittering)
        assertEquals(0f, jittered.dwellProgress, 1e-4f)
        assertNull(jittered.triggerAutoCaptureDotIndex)

        // Tilt excess blocks dwell and flags Keep Phone Level warning
        val tilted = ctrl.onTrackingTelemetry(dx, dy, 0.01f, pitchDeg = 18f, rollDeg = 0f, timestampMs = 800L, motionJitterNorm = 0f)
        assertTrue(tilted.isTiltExcessive)
        assertEquals(18f, tilted.tiltDeltaDeg, 0.01f)
        assertNull(tilted.triggerAutoCaptureDotIndex)

        // Blurry frames block dwell
        val blurry = ctrl.onTrackingTelemetry(dx, dy, 0.0005f, pitchDeg = 0f, rollDeg = 0f, timestampMs = 1_200L, motionJitterNorm = 0f)
        assertTrue(blurry.isBlurry)
        assertNull(blurry.triggerAutoCaptureDotIndex)

        // Recover level + sharp + steady -> fires after fresh 300ms dwell
        ctrl.onTrackingTelemetry(dx, dy, 0.01f, 0f, 0f, 1_300L, motionJitterNorm = 0f)
        val ready = ctrl.onTrackingTelemetry(dx, dy, 0.01f, 0f, 0f, 1_610L, motionJitterNorm = 0f)
        assertEquals(0, ready.triggerAutoCaptureDotIndex)
    }

    @Test
    fun `fast 1-shot mode bypasses 4-dot workflow immediately`() {
        val ctrl = PhotoScanDotGuideController(glareRemovalEnabled = false)
        val update = ctrl.onBaseFrameCaptured(DocumentQuad.fullPage(), timestampMs = 500L)
        assertEquals(PhotoScanGuideStage.COMPLETE, update.stage)
        assertTrue(update.fastSingleShotBypassed)
        assertFalse(update.glareRemovalEnabled)
        assertTrue(update.dots.isEmpty())
    }

    @Test
    fun `glare fusion engine removes specular blobs across 5 shifted frames with smooth seam-free recovery`() {
        val w = 160
        val h = 120
        val clean = synthesizeTexturedPrint(w, h, withWhiteBorder = true)

        // Base frame + 4 shifted quadrant frames, each with a bright white glare hotspot in a distinct quadrant
        val glareCenters = listOf(
            (w * 0.50f) to (h * 0.50f),
            (w * 0.25f) to (h * 0.28f),
            (w * 0.75f) to (h * 0.28f),
            (w * 0.75f) to (h * 0.72f),
            (w * 0.25f) to (h * 0.72f)
        )
        val shifts = listOf(0 to 0, 4 to 2, -4 to 2, -4 to -2, 4 to -2)
        val radius = 14f

        val frames = glareCenters.indices.map { idx ->
            val (gx, gy) = glareCenters[idx]
            val (sx, sy) = shifts[idx]
            val withGlare = addGlareBlob(clean, gx, gy, radius)
            shiftImage(withGlare, sx, sy)
        }

        val fused = PhotoScanGlareFusionEngine.fuseMultiAngleFrames(
            baseFrame = frames[0],
            baseQuadNorm = DocumentQuad.fullPage(),
            quadrantFrames = frames.drop(1),
            hintOffsetsNorm = shifts.drop(1).map { (sx, sy) ->
                (sx.toFloat() / w.toFloat()) to (sy.toFloat() / h.toFloat())
            },
            config = PhotoScanFusionConfig(maxOutputEdgePx = 160, enableSubPixelTileRefinement = true)
        )
        assertTrue(fused.usedMultiAngleFusion)
        assertEquals(5, fused.framesFusedCount)
        assertTrue("Expected glare pixels suppressed fraction > 0", fused.glarePixelsSuppressedFraction > 0.01f)

        // Verify glare recovery inside every glare hotspot vs. single glared base frame
        for ((idx, center) in glareCenters.withIndex()) {
            val (gx, gy) = center
            val fusedErr = meanRgbErrorInDisk(fused.fusedImage, clean, gx, gy, radius * 0.65f)
            val singleErr = meanRgbErrorInDisk(frames[idx], clean, gx + shifts[idx].first, gy + shifts[idx].second, radius * 0.65f)
            assertTrue("Glared source error should be large ($singleErr)", singleErr > 65.0)
            assertTrue("Fused glare recovery error should be small at center $idx ($fusedErr)", fusedErr < 14.0)
        }

        // Verify genuine white border pixels stay bright (not mistakenly rejected as glare)
        val fw = fused.fusedImage.width
        val borderPx = fused.fusedImage.argb[3 * fw + (fw / 2)]
        val br = (borderPx ushr 16) and 0xFF
        val bg = (borderPx ushr 8) and 0xFF
        val bb = borderPx and 0xFF
        assertTrue("Genuine white border must remain bright ($br,$bg,$bb)", br > 225 && bg > 225 && bb > 225)

        // Verify smooth seam-free boundary across Frame 0 glare rim (no hard step discontinuity)
        val (g0x, g0y) = glareCenters[0]
        var maxExcessSeam = 0
        val fRow = g0y.roundToInt() * fw
        val cRow = g0y.roundToInt() * clean.width
        for (x in (g0x - radius - 4).toInt()..(g0x + radius + 4).toInt()) {
            if (x !in 1 until minOf(fw, clean.width) - 1) continue
            val fusedStep = pixelRgbDiff(fused.fusedImage.argb[fRow + x], fused.fusedImage.argb[fRow + x - 1])
            val cleanStep = pixelRgbDiff(clean.argb[cRow + x], clean.argb[cRow + x - 1])
            val excess = fusedStep - cleanStep
            if (excess > maxExcessSeam) maxExcessSeam = excess
        }
        assertTrue("Seam excess across glare rim should stay smooth ($maxExcessSeam)", maxExcessSeam < 28)
    }

    @Test
    fun `Polaroid inner border detection, upright chin rotation, and vintage color restore work cleanly`() {
        // Upright Polaroid with wider bottom chin (18% bottom vs 5% top/left/right)
        val w = 120
        val h = 140
        val polaroid = synthesizePolaroidPrint(w, h, top = 7, bot = 26, left = 6, right = 6)
        val bounds = PhotoScanGlareFusionEngine.detectPolaroidInnerCropBounds(polaroid.argb, w, h)
        assertNotNull(bounds)
        assertTrue(bounds!!.isPolaroidChinDetected)
        assertEquals(PolaroidBorderSide.BOTTOM, bounds.widestBorderSide)
        assertEquals(0, PhotoScanGlareFusionEngine.suggestUprightRotationDegrees(polaroid.argb, w, h, bounds))

        // Cropping to inner photo removes white border
        val innerCropped = PhotoScanGlareFusionEngine.cropArgbRect(polaroid, bounds)
        val innerCenterPx = innerCropped.argb[(innerCropped.height / 2) * innerCropped.width + (innerCropped.width / 2)]
        assertTrue("Inner crop dimensions smaller than full Polaroid", innerCropped.width < w && innerCropped.height < h)
        assertTrue("Inner photo corner should not be pure white", ((innerCropped.argb[2 * innerCropped.width + 2] ushr 16) and 0xFF) < 200 || (innerCropped.argb[2 * innerCropped.width + 2] and 0xFF) < 200)
        assertEquals(innerCenterPx, innerCenterPx)

        // Rotated Polaroid (chin on right side) suggests 90° clockwise upright rotation
        val rotated = synthesizePolaroidPrint(h, w, top = 6, bot = 6, left = 7, right = 26)
        val rotBounds = PhotoScanGlareFusionEngine.detectPolaroidInnerCropBounds(rotated.argb, h, w)
        assertNotNull(rotBounds)
        assertEquals(PolaroidBorderSide.RIGHT, rotBounds!!.widestBorderSide)
        assertEquals(90, PhotoScanGlareFusionEngine.suggestUprightRotationDegrees(rotated.argb, h, w, rotBounds))

        // Yellowed, low-contrast vintage print restore expands range & neutralizes yellow cast
        val faded = IntArray(80 * 80) { i ->
            val x = i % 80
            val y = i / 80
            val t = (x + y) / 158f
            val r = (120 + t * 90).roundToInt().coerceIn(0, 255)
            val g = (115 + t * 82).roundToInt().coerceIn(0, 255)
            val b = (88 + t * 50).roundToInt().coerceIn(0, 255) // strong yellow cast on highlights
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val restored = PhotoScanGlareFusionEngine.restoreVintagePrintColors(faded, 80, 80)
        val hiBefore = faded[79 * 80 + 79]
        val hiAfter = restored[79 * 80 + 79]
        val yellowCastBefore = ((hiBefore ushr 16) and 0xFF) - (hiBefore and 0xFF)
        val yellowCastAfter = ((hiAfter ushr 16) and 0xFF) - (hiAfter and 0xFF)
        assertTrue("Yellow R-B imbalance must drop ($yellowCastBefore -> $yellowCastAfter)", yellowCastAfter < yellowCastBefore)
        val loAfter = ((restored[0] ushr 16) and 0xFF)
        val loBefore = ((faded[0] ushr 16) and 0xFF)
        assertTrue("Black point must stretch darker ($loBefore -> $loAfter)", loAfter < loBefore)
    }

    @Test
    fun `sticky archival date formats EXIF DateTimeOriginal, validates leap years, and persists in backup`() {
        val date = PhotoScanArchivalDateCodec.parseIsoDate("1996-08-15")
        assertNotNull(date)
        assertEquals("1996:08:15 12:00:00", PhotoScanArchivalDateCodec.formatExifDateTimeOriginal(date!!))
        assertEquals("1996-08-15", PhotoScanArchivalDateCodec.formatIsoDate(date))
        assertNotNull(PhotoScanArchivalDateCodec.parseIsoDate("2000-02-29"))
        assertNull(PhotoScanArchivalDateCodec.parseIsoDate("1999-02-29"))
        assertNull(PhotoScanArchivalDateCodec.parseIsoDate("1996-13-01"))

        val encoded = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(
                exportedAtEpochMs = 1_700_000_000_000L,
                appSettings = AppSettings(photoScanStickyDateIso = "1996-08-15")
            )
        )
        val decoded = SuiteBackupJsonCodec.decodePayload(encoded)
        assertNotNull(decoded)
        assertEquals("1996-08-15", decoded!!.appSettings.photoScanStickyDateIso)
    }

    @Test
    fun `DrawerDestinationRegistry exposes PhotoScan under Gallery and Media Studio and hides when disabled`() {
        val galleryEntry = DrawerDestinationRegistry.items.firstOrNull {
            it.id == DrawerDestinationRegistry.ITEM_PHOTO_SCAN_GALLERY
        }
        val studioEntry = DrawerDestinationRegistry.items.firstOrNull {
            it.id == DrawerDestinationRegistry.ITEM_PHOTO_SCAN_STUDIO
        }
        assertNotNull(galleryEntry)
        assertNotNull(studioEntry)
        assertEquals(DrawerDestinationRegistry.GROUP_GALLERY, galleryEntry!!.parentGroupId)
        assertEquals(DrawerDestinationRegistry.GROUP_MEDIA_STUDIO, studioEntry!!.parentGroupId)

        val visible = AppSettings()
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("photo_scan", visible))
        val hidden = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.PHOTO_SCAN.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("photo_scan", hidden))
        assertFalse(DrawerDestinationRegistry.isItemVisible(galleryEntry, hidden))
        assertFalse(DrawerDestinationRegistry.isItemVisible(studioEntry, hidden))
    }

    private fun synthesizeTexturedPrint(w: Int, h: Int, withWhiteBorder: Boolean): PhotoScanRgbImage {
        val argb = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val border = withWhiteBorder && (x < 7 || x >= w - 7 || y < 7 || y >= h - 7)
                argb[y * w + x] = if (border) {
                    0xFFFAF9F6.toInt()
                } else {
                    val checker = if (((x / 12) + (y / 12)) % 2 == 0) 20 else -18
                    val wave = (sin(x * 0.22) * 18 + sin(y * 0.19) * 16).roundToInt()
                    val r = (75 + (x * 110) / w + checker + wave).coerceIn(25, 195)
                    val g = (110 + (y * 70) / h - checker / 2 + wave / 2).coerceIn(25, 190)
                    val b = (145 - (x * 80) / w + checker + wave).coerceIn(25, 195)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return PhotoScanRgbImage(w, h, argb)
    }

    private fun synthesizePolaroidPrint(w: Int, h: Int, top: Int, bot: Int, left: Int, right: Int): PhotoScanRgbImage {
        val argb = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inside = x in left until (w - right) && y in top until (h - bot)
                argb[y * w + x] = if (!inside) {
                    0xFFF8F6F0.toInt()
                } else {
                    val wave = (sin(x * 0.3) * 28 + sin(y * 0.25) * 24).roundToInt()
                    val r = (60 + (x * 95) / w + wave).coerceIn(20, 175)
                    val g = (95 + (y * 70) / h - wave / 2).coerceIn(20, 170)
                    val b = (130 - (x * 65) / w + wave).coerceIn(20, 180)
                    (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return PhotoScanRgbImage(w, h, argb)
    }

    private fun addGlareBlob(src: PhotoScanRgbImage, cx: Float, cy: Float, radius: Float): PhotoScanRgbImage {
        val out = src.argb.copyOf()
        val w = src.width; val h = src.height
        for (y in 0 until h) {
            for (x in 0 until w) {
                val d = hypot(x - cx, y - cy)
                if (d < radius) {
                    val t = (1f - d / radius).coerceIn(0f, 1f)
                    val mix = (t * 2.2f).coerceIn(0f, 1f)
                    val px = out[y * w + x]
                    val r = (((px ushr 16) and 0xFF) * (1f - mix) + 253f * mix).roundToInt().coerceIn(0, 255)
                    val g = (((px ushr 8) and 0xFF) * (1f - mix) + 253f * mix).roundToInt().coerceIn(0, 255)
                    val b = ((px and 0xFF) * (1f - mix) + 253f * mix).roundToInt().coerceIn(0, 255)
                    out[y * w + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
        return PhotoScanRgbImage(w, h, out)
    }

    private fun shiftImage(src: PhotoScanRgbImage, dx: Int, dy: Int): PhotoScanRgbImage {
        val w = src.width; val h = src.height
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val sy = (y - dy).coerceIn(0, h - 1)
            for (x in 0 until w) {
                val sx = (x - dx).coerceIn(0, w - 1)
                out[y * w + x] = src.argb[sy * w + sx]
            }
        }
        return PhotoScanRgbImage(w, h, out)
    }

    private fun meanRgbErrorInDisk(a: PhotoScanRgbImage, b: PhotoScanRgbImage, cx: Float, cy: Float, r: Float): Double {
        var sum = 0.0; var cnt = 0
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if (hypot(x - cx, y - cy) <= r) {
                    val pa = a.argb[y * a.width + x]
                    val pb = b.argb[y * b.width + x]
                    sum += (abs(((pa ushr 16) and 0xFF) - ((pb ushr 16) and 0xFF)) +
                        abs(((pa ushr 8) and 0xFF) - ((pb ushr 8) and 0xFF)) +
                        abs((pa and 0xFF) - (pb and 0xFF))) / 3.0
                    cnt++
                }
            }
        }
        return if (cnt > 0) sum / cnt else 0.0
    }

    private fun pixelRgbDiff(p1: Int, p2: Int): Int =
        maxOf(
            abs(((p1 ushr 16) and 0xFF) - ((p2 ushr 16) and 0xFF)),
            abs(((p1 ushr 8) and 0xFF) - ((p2 ushr 8) and 0xFF)),
            abs((p1 and 0xFF) - (p2 and 0xFF))
        )
}
