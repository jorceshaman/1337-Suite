package com.danielsapps.suite1337.core.studio.photo.stack

import com.danielsapps.suite1337.core.backup.BackupRestoreMode
import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.drafts.StudioDraftDomain
import com.danielsapps.suite1337.core.drafts.StudioDraftEnvelope
import com.danielsapps.suite1337.core.drafts.StudioDraftManager
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoEditStackCoreUnitTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun solidFrame(w: Int, h: Int, argb: Int): PixelFrame =
        PixelFrame(IntArray(w * h) { argb }, w, h)

    @Test
    fun stackLifecycleInsertMidEditDisableDeleteAndReplayParity() {
        val base = solidFrame(24, 24, 0xFF808080.toInt())
        val stepTune = PhotoEditStep("s1", toolPayload = PhotoToolPayload.TuneImage(brightness = 20f))
        val stepDetails = PhotoEditStep("s2", toolPayload = PhotoToolPayload.Details(structure = 15f))
        val stepVig = PhotoEditStep("s3", toolPayload = PhotoToolPayload.Vignette(outerBrightness = -40f))

        var stack = PhotoEditStack()
            .appendStep(stepTune)
            .appendStep(stepVig)
            .insertStepAt(1, stepDetails)
        assertEquals(listOf("s1", "s2", "s3"), stack.steps.map { it.stepId })

        val cache = PhotoEditStackReplayEngine.PrefixCache()
        val firstPass = PhotoEditStackReplayEngine.replayPixels(base, stack, prefixCache = cache)
        val uncachedPass = PhotoEditStackReplayEngine.replayPixels(base, stack, prefixCache = null)
        assertArrayEquals(uncachedPass.pixels, firstPass.pixels)

        // Mid-stack tweak on step 0 updates downstream output identically with or without cache
        stack = stack.updateStep("s1") {
            it.copy(toolPayload = PhotoToolPayload.TuneImage(brightness = 55f))
        }
        val editedCached = PhotoEditStackReplayEngine.replayPixels(base, stack, prefixCache = cache)
        val editedFresh = PhotoEditStackReplayEngine.replayPixels(base, stack, prefixCache = null)
        assertArrayEquals(editedFresh.pixels, editedCached.pixels)
        assertNotEquals(firstPass.pixels[12 * 24 + 12], editedCached.pixels[12 * 24 + 12])

        // Disable step 0 returns center pixel close to unmodified gray (vignette inner=0)
        val disabledStack = stack.toggleStepEnabled("s1")
        val disabledFrame = PhotoEditStackReplayEngine.replayPixels(base, disabledStack)
        val centerR = (disabledFrame.pixels[12 * 24 + 12] ushr 16) and 0xFF
        assertTrue("Expected disabled tune step near 128, got $centerR", abs(centerR - 128) <= 3)

        // Delete mid step
        val deletedStack = disabledStack.deleteStep("s2")
        assertEquals(listOf("s1", "s3"), deletedStack.steps.map { it.stepId })

        // Per-step brush mask: 0% left half, 100% right half
        val halfMask = ByteArray(16 * 16) { idx -> if ((idx % 16) >= 8) 255.toByte() else 0.toByte() }
        val maskedStep = PhotoEditStep(
            stepId = "m1",
            toolPayload = PhotoToolPayload.TuneImage(brightness = 60f),
            stepBrushMask = StepBrushMask.encodeAlphaBytes(halfMask, 16, 16)
        )
        val maskedOut = PhotoEditStackReplayEngine.replayPixels(base, PhotoEditStack(steps = listOf(maskedStep)))
        val leftR = (maskedOut.pixels[12 * 24 + 2] ushr 16) and 0xFF
        val rightR = (maskedOut.pixels[12 * 24 + 21] ushr 16) and 0xFF
        assertEquals(128, leftR)
        assertTrue("Right masked half should brighten significantly, got $rightR", rightR > 175)

        // Inverted mask flips effect side
        val invertedStep = maskedStep.copy(stepBrushMask = maskedStep.stepBrushMask!!.copy(inverted = true))
        val invOut = PhotoEditStackReplayEngine.replayPixels(base, PhotoEditStack(steps = listOf(invertedStep)))
        assertTrue(((invOut.pixels[12 * 24 + 2] ushr 16) and 0xFF) > 175)
        assertEquals(128, (invOut.pixels[12 * 24 + 21] ushr 16) and 0xFF)
    }

    @Test
    fun uPointControlPointBilateralSpatialAndLabMaskMath() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h)
        // Left half: sky blue (40, 120, 220), Right half: warm orange (230, 110, 40)
        for (y in 0 until h) {
            for (x in 0 until w) {
                pixels[y * w + x] = if (x < 32) 0xFF2878DC.toInt() else 0xFFE66E28.toInt()
            }
        }
        val point = SelectiveControlPoint(
            id = "sky",
            normX = 28f / 63f, // right next to boundary on the blue side
            normY = 32f / 63f,
            radiusNorm = 0.50f,
            brightness = 50f,
            labTolerance = 25f
        )
        val mask = PhotoColorAndUPointEngine.computeControlPointInfluenceMask(pixels, w, h, point)
        val anchorWeight = mask[32 * w + 28]
        val sameColorNear = mask[32 * w + 24]
        val sameColorFar = mask[32 * w + 6]
        val diffColorNear = mask[32 * w + 34] // very close spatially, completely different CIE Lab!
        val outsideRadius = mask[0]

        assertTrue("Anchor weight should be ~1.0, got $anchorWeight", anchorWeight > 0.95f)
        assertTrue("Spatial falloff must decrease with distance ($sameColorNear vs $sameColorFar)", sameColorNear > sameColorFar)
        assertTrue("Lab color selectivity must strongly attenuate contrasting color ($sameColorNear vs $diffColorNear)", sameColorNear > 0.7f && diffColorNear < 0.15f)
        assertEquals(0f, outsideRadius, 1e-4f)

        val adjusted = PhotoColorAndUPointEngine.applySelectiveUPoint(pixels, w, h, PhotoToolPayload.SelectiveUPoint(listOf(point)))
        val blueBefore = pixels[32 * w + 28] and 0xFF
        val blueAfter = adjusted[32 * w + 28] and 0xFF
        val orangeBefore = (pixels[32 * w + 34] ushr 16) and 0xFF
        val orangeAfter = (adjusted[32 * w + 34] ushr 16) and 0xFF
        assertTrue("Target blue pixel should brighten", blueAfter > blueBefore)
        assertTrue("Contrasting orange pixel should remain largely unchanged", abs(orangeAfter - orangeBefore) <= 4)
    }

    @Test
    fun perspectiveHomographySmartFillAndExpandCanvas() {
        val w = 48
        val h = 48
        val srcQuad = doubleArrayOf(0.0, 0.0, 47.0, 0.0, 47.0, 47.0, 0.0, 47.0)
        // Identity check
        val idH = PerspectiveAndExpandEngine.solveHomography8x8(srcQuad, srcQuad)
        val (ix, iy) = PerspectiveAndExpandEngine.projectPoint(idH, 19.0, 31.0)
        assertEquals(19.0, ix, 1e-4)
        assertEquals(31.0, iy, 1e-4)

        // Free 4-corner homography projection accuracy
        val dstQuad = doubleArrayOf(6.0, 2.0, 41.0, 4.0, 46.0, 44.0, 1.0, 45.0)
        val hMat = PerspectiveAndExpandEngine.solveHomography8x8(dstQuad, srcQuad)
        for (c in 0 until 4) {
            val (px, py) = PerspectiveAndExpandEngine.projectPoint(hMat, dstQuad[c * 2], dstQuad[c * 2 + 1])
            assertEquals(srcQuad[c * 2], px, 1e-4)
            assertEquals(srcQuad[c * 2 + 1], py, 1e-4)
        }

        // Tilt keystone exposes out-of-bounds top corner triangles while preserving center
        val payload = PhotoToolPayload.Perspective(tiltY = 60f, fillMode = SmartFillMode.WHITE)
        val tiltQuad = PerspectiveAndExpandEngine.buildDestinationQuad(w, h, payload)
        val tiltH = PerspectiveAndExpandEngine.solveHomography8x8(tiltQuad, srcQuad)
        val srcPixels = IntArray(w * h) { 0xFF336699.toInt() }
        val warped = PerspectiveAndExpandEngine.warpPerspectiveWithOutOfBoundsMask(srcPixels, w, h, tiltH)
        assertTrue("Expected pinched out-of-bounds pixels > 0", warped.outOfBoundsCount > 0)
        assertTrue("Top-left corner should be out of bounds", warped.outOfBoundsMask[0])
        assertFalse("Center pixel should stay in bounds", warped.outOfBoundsMask[24 * w + 24])

        val whiteFilled = PerspectiveAndExpandEngine.fillMaskedRegion(warped.pixels, w, h, warped.outOfBoundsMask, SmartFillMode.WHITE)
        assertEquals(0xFFFFFFFF.toInt(), whiteFilled[0])
        assertEquals(0xFF336699.toInt(), whiteFilled[24 * w + 24])

        val blackFilled = PerspectiveAndExpandEngine.fillMaskedRegion(warped.pixels, w, h, warped.outOfBoundsMask, SmartFillMode.BLACK)
        assertEquals(0xFF000000.toInt(), blackFilled[0])

        val mirrorFilled = PerspectiveAndExpandEngine.fillMaskedRegion(
            warped.pixels, w, h, warped.outOfBoundsMask, SmartFillMode.MIRROR, srcPixels, w, h, tiltH
        )
        assertEquals(0xFF336699.toInt(), mirrorFilled[0])

        val patchFilled = PerspectiveAndExpandEngine.fillMaskedRegion(warped.pixels, w, h, warped.outOfBoundsMask, SmartFillMode.SMART_PATCH)
        assertEquals(0xFF336699.toInt(), patchFilled[0])

        // Expand Canvas dimensions + border fill
        val (expPx, expW, expH) = PerspectiveAndExpandEngine.applyExpandCanvas(
            srcPixels, w, h,
            PhotoToolPayload.ExpandCanvas(leftPercent = 10f, topPercent = 10f, rightPercent = 10f, bottomPercent = 10f, fillMode = SmartFillMode.WHITE)
        )
        assertTrue(expW > w && expH > h)
        assertEquals(0xFFFFFFFF.toInt(), expPx[0])
        assertEquals(0xFF336699.toInt(), expPx[(expH / 2) * expW + (expW / 2)])
    }

    @Test
    fun doubleExposureBlendModesPixelMath() {
        val baseDark = 0xFF406080.toInt() // (64, 96, 128)
        val over = 0xFF8040C0.toInt()     // (128, 64, 192)
        val baseBright = 0xFFC0C0C0.toInt() // (192, 192, 192)

        assertEquals(over, PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.DEFAULT, 1f))
        assertEquals(0xFF8060C0.toInt(), PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.LIGHTEN, 1f))
        assertEquals(0xFF404080.toInt(), PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.DARKEN, 1f))
        assertEquals(0xFFC0A0FF.toInt(), PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.ADD, 1f))
        assertEquals(0xFF002000.toInt(), PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.SUBTRACT, 1f))

        // MULTIPLY: (64/255)*(128/255) ≈ 32
        val mul = PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.MULTIPLY, 1f)
        assertTrue(abs(((mul ushr 16) and 0xFF) - 32) <= 1)

        // OVERLAY dark branch (b < 0.5 -> 2*b*o)
        val ovDark = PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.OVERLAY, 1f)
        assertTrue(abs(((ovDark ushr 16) and 0xFF) - 64) <= 2)

        // OVERLAY bright branch (b >= 0.5 -> 1 - 2*(1-b)*(1-o))
        val ovBright = PatchMatchAndBlurEngine.blendPixel(baseBright, over, DoubleExposureBlendMode.OVERLAY, 1f)
        // Neutral-gray over.R = 0x80 (~0.502) keeps base 192 unchanged
        assertTrue(abs(((ovBright ushr 16) and 0xFF) - 192) <= 1)
        // Dark over.G = 0x40 (64) darkens base 192 toward ~160
        assertTrue(abs(((ovBright ushr 8) and 0xFF) - 160) <= 2)
        // Bright over.B = 0xC0 (192) lifts base 192 above 192 toward ~224
        assertTrue(abs((ovBright and 0xFF) - 224) <= 2)

        // 50% opacity interpolation check for DEFAULT
        val half = PatchMatchAndBlurEngine.blendPixel(baseDark, over, DoubleExposureBlendMode.DEFAULT, 0.5f)
        assertTrue(abs(((half ushr 16) and 0xFF) - 96) <= 1)

        // Full-buffer transform + opacity composite check
        val base16 = IntArray(16 * 16) { baseDark }
        val over16 = IntArray(16 * 16) { over }
        val composited = PatchMatchAndBlurEngine.applyDoubleExposure(
            base16, 16, 16, over16, 16, 16,
            PhotoToolPayload.DoubleExposure(
                overlayUri = "memory://test",
                blendMode = DoubleExposureBlendMode.ADD,
                opacity = 100f,
                scale = 1f
            )
        )
        assertEquals(0xFFC0A0FF.toInt(), composited[8 * 16 + 8])
    }

    @Test
    fun stackSidecarQrLookCardZxingDraftAndBackupV2RoundTrip() = runBlocking {
        val rawMask = ByteArray(16 * 16) { 128.toByte() }
        val fullStack = PhotoEditStack(
            steps = listOf(
                PhotoEditStep("st1", toolPayload = PhotoToolPayload.TuneImage(brightness = 14f, ambiance = 22f), stepBrushMask = StepBrushMask.encodeAlphaBytes(rawMask, 16, 16)),
                PhotoEditStep("st2", toolPayload = PhotoToolPayload.Healing(listOf(HealStroke(listOf(NormPoint(0.2f, 0.3f)))))),
                PhotoEditStep("st3", toolPayload = PhotoToolPayload.DoubleExposure(overlayUri = "smb://KESTREL04/share/cloud.jpg", blendMode = DoubleExposureBlendMode.LIGHTEN)),
                PhotoEditStep("st4", toolPayload = PhotoToolPayload.SelectiveUPoint(listOf(SelectiveControlPoint("p1", 0.5f, 0.5f, saturation = 25f))))
            )
        )

        // 1. .1337stack sidecar keeps mask & healing strokes intact
        val sidecarJson = PhotoEditStackCodec.encodeSidecarJson(PhotoStackSidecarDocument(sourceFileName = "sample.jpg", updatedAtMs = 42L, stack = fullStack))
        val decodedSidecar = PhotoEditStackCodec.decodeSidecarJson(sidecarJson)
        assertNotNull(decodedSidecar)
        assertEquals(4, decodedSidecar!!.stack.steps.size)
        assertNotNull(decodedSidecar.stack.steps[0].stepBrushMask)

        // 2. Portable QR Look Card strips mask, Healing, and URI-bound Double Exposure + survives ZXing round-trip
        val look = PhotoLookRecipe(id = "lk1", name = "Golden Hour", createdAtMs = 123L, stack = fullStack)
        val qrPayload = PhotoLookRecipeCodec.encodeToQrPayload(look)
        assertTrue(qrPayload.startsWith(PhotoLookRecipeCodec.QR_PREFIX))
        val (qrDim, qrPixels) = ColorPaletteAndQrEngine.encodeQrMatrix(qrPayload, sizePx = 512, marginModules = 3)
        val scanned = ColorPaletteAndQrEngine.scanPixels(qrDim, qrDim, qrPixels)
        assertNotNull(scanned)
        val fromQr = PhotoLookRecipeCodec.decodeFromQrPayload(scanned!!.rawText)
        assertNotNull(fromQr)
        assertEquals("Golden Hour", fromQr!!.name)
        assertEquals(2, fromQr.stack.steps.size)
        assertNull(fromQr.stack.steps[0].stepBrushMask)

        // 3. .1337look.json round-trip
        val lookJson = PhotoLookRecipeCodec.encodeLookJson(look)
        val fromJson = PhotoLookRecipeCodec.decodeLookJson(lookJson)
        assertNotNull(fromJson)
        assertEquals(2, fromJson!!.stack.steps.size)

        // 4. StudioDraftManager PHOTO_EDIT_STACK checkpoint round-trip
        val draftMgr = StudioDraftManager(tempDir.newFolder("drafts"))
        val env = StudioDraftEnvelope(
            domain = StudioDraftDomain.PHOTO_EDIT_STACK,
            draftId = "d1",
            sourceUri = "file:///storage/emulated/0/DCIM/sample.jpg",
            sourceDisplayName = "sample.jpg",
            updatedAtEpochMs = 999L,
            photoStackJson = PhotoEditStackCodec.encodeStackJson(fullStack)
        )
        draftMgr.saveCheckpointNow(env)
        val loadedDraft = draftMgr.loadDraft(StudioDraftDomain.PHOTO_EDIT_STACK)
        assertNotNull(loadedDraft)
        assertEquals(4, PhotoEditStackCodec.decodeStackJson(loadedDraft!!.envelope.photoStackJson!!)?.steps?.size)

        // 5. PhotoLookRepository + .1337backup v2 payload round-trip (MERGE & REPLACE)
        val repoFile = File(tempDir.newFolder("looks"), "photo_looks.json")
        val repo = PhotoLookRepository(repoFile)
        repo.saveLook(look)
        val exportedLooksJson = repo.exportBackupJson()
        val backupJson = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(exportedAtEpochMs = 555L, appSettings = AppSettings(), photoLooksJson = exportedLooksJson)
        )
        val decodedBackup = SuiteBackupJsonCodec.decodePayload(backupJson)
        assertNotNull(decodedBackup)
        assertTrue(decodedBackup!!.photoLooksJson.contains("Golden Hour"))
        val repo2 = PhotoLookRepository(File(tempDir.newFolder("looks2"), "photo_looks.json"))
        assertEquals(1, repo2.importBackupJson(decodedBackup.photoLooksJson, merge = false))
        assertTrue(repo2.ensureLoaded().any { it.name == "Golden Hour" })
    }
}
