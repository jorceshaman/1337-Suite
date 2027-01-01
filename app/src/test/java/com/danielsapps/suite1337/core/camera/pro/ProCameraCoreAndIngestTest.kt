package com.danielsapps.suite1337.core.camera.pro

import com.danielsapps.suite1337.core.backup.SuiteBackupArchivePayload
import com.danielsapps.suite1337.core.backup.SuiteBackupJsonCodec
import com.danielsapps.suite1337.core.navigation.DrawerDestinationRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProCameraCoreAndIngestTest {

    private fun fakeLens(
        cameraId: String = "0",
        supportsRaw: Boolean = true,
        supportsHeic: Boolean = true,
        supportsMaxRes: Boolean = false,
        stdSizes: List<SizeSpec> = listOf(SizeSpec(4000, 3000)),
        maxSizes: List<SizeSpec> = emptyList(),
        rawSizes: List<SizeSpec> = if (supportsRaw) listOf(SizeSpec(4000, 3000)) else emptyList(),
        maxRawSizes: List<SizeSpec> = emptyList()
    ): ProLensInfo = ProLensInfo(
        cameraId = cameraId,
        logicalParentId = null,
        isPhysicalSubCamera = false,
        isFrontFacing = false,
        focalLengthMm = 6.3f,
        equivalent35mmMm = 24f,
        zoomBadge = if (cameraId == "0") "1x" else "3x",
        supportsRawSensor = supportsRaw,
        supportsHeic = supportsHeic,
        supportsMaxResolutionSensor = supportsMaxRes,
        standardJpegSizes = stdSizes,
        maxResolutionSizes = maxSizes,
        rawSizes = rawSizes,
        maxResolutionRawSizes = maxRawSizes,
        isoRange = 50..6400,
        exposureTimeNsRange = ProCameraMathAndPolicies.MIN_SHUTTER_NS..ProCameraMathAndPolicies.MAX_SHUTTER_NS,
        evCompensationRange = -6..6,
        evStepRatio = 1f / 3f,
        minFocusDistanceDiopters = 10f,
        supportsManualFocus = true,
        supportsManualSensor = true,
        supportsHlg10Video = true,
        sensorOrientation = 90
    )

    @Test
    fun `kelvin and tint math produces monotonic RggbChannelVector gains within hardware bounds`() {
        val daylight = ProCameraMathAndPolicies.kelvinTintToRggbGains(5500, 0f)
        assertEquals(1.0f, daylight.red, 0.02f)
        assertEquals(1.0f, daylight.greenEven, 0.02f)
        assertEquals(1.0f, daylight.greenOdd, 0.02f)
        assertEquals(1.0f, daylight.blue, 0.02f)

        val kelvinSteps = listOf(2000, 3200, 4200, 5500, 6500, 7500, 10000)
        val ratios = kelvinSteps.map { k ->
            val g = ProCameraMathAndPolicies.kelvinTintToRggbGains(k, 0f)
            assertTrue("Red out of bounds at ${k}K: ${g.red}", g.red in 0.5f..4.0f)
            assertTrue("Blue out of bounds at ${k}K: ${g.blue}", g.blue in 0.5f..4.0f)
            g.red / g.blue
        }
        for (i in 1 until ratios.size) {
            assertTrue(
                "Expected R/B ratio to increase with Kelvin: ${ratios[i - 1]} -> ${ratios[i]}",
                ratios[i] > ratios[i - 1]
            )
        }

        val greenTint = ProCameraMathAndPolicies.kelvinTintToRggbGains(5500, -50f)
        val neutralTint = ProCameraMathAndPolicies.kelvinTintToRggbGains(5500, 0f)
        val magentaTint = ProCameraMathAndPolicies.kelvinTintToRggbGains(5500, 50f)
        assertTrue(greenTint.greenEven > neutralTint.greenEven)
        assertTrue(neutralTint.greenEven > magentaTint.greenEven)
        assertEquals(greenTint.greenEven, greenTint.greenOdd, 0.0001f)
    }

    @Test
    fun `shutter speed formatting covers 1_12000s through 30s and clamps ladder`() {
        assertEquals("1/12000s", ProCameraMathAndPolicies.formatShutterSpeed(83_333L))
        assertEquals("1/4000s", ProCameraMathAndPolicies.formatShutterSpeed(250_000L))
        assertEquals("1/125s", ProCameraMathAndPolicies.formatShutterSpeed(8_000_000L))
        assertEquals("1/30s", ProCameraMathAndPolicies.formatShutterSpeed(33_333_333L))
        assertEquals("1/2s", ProCameraMathAndPolicies.formatShutterSpeed(500_000_000L))
        assertEquals("1s", ProCameraMathAndPolicies.formatShutterSpeed(1_000_000_000L))
        assertEquals("1.5s", ProCameraMathAndPolicies.formatShutterSpeed(1_500_000_000L))
        assertEquals("30s", ProCameraMathAndPolicies.formatShutterSpeed(30_000_000_000L))

        val clamped = ProCameraMathAndPolicies.clampedShutterStops(1_000_000L..1_000_000_000L)
        assertTrue(clamped.isNotEmpty())
        assertTrue(clamped.all { it in 1_000_000L..1_000_000_000L })
    }

    @Test
    fun `per-lens RAW fallback and unbinned 50MP 200MP tier resolution degrade cleanly`() {
        val rawCapableLens = fakeLens(
            cameraId = "0",
            supportsRaw = true,
            supportsHeic = true,
            supportsMaxRes = true,
            stdSizes = listOf(SizeSpec(4000, 3000)),
            maxSizes = listOf(SizeSpec(16320, 12240), SizeSpec(8160, 6120)),
            maxRawSizes = listOf(SizeSpec(8160, 6120))
        )
        val noRawAuxLens = fakeLens(cameraId = "2", supportsRaw = false, supportsHeic = false, supportsMaxRes = false)

        val okRaw = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(ProCaptureFormat.RAW_DNG, rawCapableLens)
        assertEquals(ProCaptureFormat.RAW_DNG, okRaw.effectiveFormat)
        assertFalse(okRaw.degradedFromRaw)

        val degradedRaw = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(ProCaptureFormat.RAW_DNG, noRawAuxLens)
        assertEquals(ProCaptureFormat.JPEG, degradedRaw.effectiveFormat)
        assertTrue(degradedRaw.degradedFromRaw)

        val degradedPair = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(ProCaptureFormat.RAW_PLUS_JPEG, noRawAuxLens)
        assertEquals(ProCaptureFormat.JPEG, degradedPair.effectiveFormat)
        assertTrue(degradedPair.degradedFromRaw)

        val degradedHeic = ProCameraMathAndPolicies.resolveEffectiveCaptureFormat(ProCaptureFormat.HEIC, noRawAuxLens)
        assertEquals(ProCaptureFormat.JPEG, degradedHeic.effectiveFormat)
        assertTrue(degradedHeic.degradedFromHeic)

        val tier200 = ProCameraMathAndPolicies.resolveEffectiveResolutionTier(
            ProResolutionTier.MAX_RES_200MP, rawCapableLens, ProCaptureFormat.JPEG
        )
        assertEquals(ProResolutionTier.MAX_RES_200MP, tier200.tier)
        assertTrue(tier200.useMaxResolutionPixelMode)
        assertEquals(16320, tier200.targetSize?.width)

        val tier50 = ProCameraMathAndPolicies.resolveEffectiveResolutionTier(
            ProResolutionTier.MAX_RES_50MP, rawCapableLens, ProCaptureFormat.JPEG
        )
        assertEquals(ProResolutionTier.MAX_RES_50MP, tier50.tier)
        assertTrue(tier50.useMaxResolutionPixelMode)
        assertEquals(8160, tier50.targetSize?.width)

        val tierAuxFallback = ProCameraMathAndPolicies.resolveEffectiveResolutionTier(
            ProResolutionTier.MAX_RES_200MP, noRawAuxLens, ProCaptureFormat.JPEG
        )
        assertEquals(ProResolutionTier.BINNED_STANDARD, tierAuxFallback.tier)
        assertFalse(tierAuxFallback.useMaxResolutionPixelMode)
    }

    @Test
    fun `on-demand RECORD_AUDIO policy never requests mic for photos and enables muted video fallback`() {
        val photoDecision = ProCameraMathAndPolicies.resolveVideoAudioPolicy(
            mode = ProCameraMode.PHOTO,
            audioEnabledByUser = true,
            hasRecordAudioPermission = false,
            permissionDeclined = false
        )
        assertFalse(photoDecision.shouldRequestPermission)
        assertFalse(photoDecision.recordAudioTrack)
        assertFalse(photoDecision.showMutedFallbackBadge)

        val videoNeedsPrompt = ProCameraMathAndPolicies.resolveVideoAudioPolicy(
            mode = ProCameraMode.VIDEO,
            audioEnabledByUser = true,
            hasRecordAudioPermission = false,
            permissionDeclined = false
        )
        assertTrue(videoNeedsPrompt.shouldRequestPermission)
        assertFalse(videoNeedsPrompt.recordAudioTrack)

        val videoDeclined = ProCameraMathAndPolicies.resolveVideoAudioPolicy(
            mode = ProCameraMode.VIDEO,
            audioEnabledByUser = true,
            hasRecordAudioPermission = false,
            permissionDeclined = true
        )
        assertFalse(videoDeclined.shouldRequestPermission)
        assertFalse(videoDeclined.recordAudioTrack)
        assertTrue(videoDeclined.showMutedFallbackBadge)

        val videoGranted = ProCameraMathAndPolicies.resolveVideoAudioPolicy(
            mode = ProCameraMode.VIDEO,
            audioEnabledByUser = true,
            hasRecordAudioPermission = true,
            permissionDeclined = false
        )
        assertFalse(videoGranted.shouldRequestPermission)
        assertTrue(videoGranted.recordAudioTrack)
        assertFalse(videoGranted.showMutedFallbackBadge)
    }

    @Test
    fun `SystemCameraIngestBridge filters pending, old, duplicate, and non-image rows and prioritizes OEM packages`() {
        val handoffSec = 1_700_000_100L
        val rows = listOf(
            IngestMediaRow(1L, "old.jpg", "image/jpeg", 1_700_000_099L, isPending = 0, sizeBytes = 4_000_000L),
            IngestMediaRow(2L, "pending_200mp.jpg", "image/jpeg", 1_700_000_105L, isPending = 1, sizeBytes = 25_000_000L),
            IngestMediaRow(3L, "already.dng", "image/x-adobe-dng", 1_700_000_106L, isPending = 0, sizeBytes = 40_000_000L),
            IngestMediaRow(4L, "clip.mp4", "video/mp4", 1_700_000_107L, isPending = 0, sizeBytes = 10_000_000L),
            IngestMediaRow(5L, "empty.jpg", "image/jpeg", 1_700_000_108L, isPending = 0, sizeBytes = 0L),
            IngestMediaRow(6L, "expert_raw.dng", "image/x-adobe-dng", 1_700_000_109L, isPending = 0, sizeBytes = 52_000_000L),
            IngestMediaRow(7L, "ultra_200mp.heic", "image/heic", 1_700_000_110L, isPending = 0, sizeBytes = 19_000_000L)
        )
        val filtered = SystemCameraIngestFilter.filterIngestCandidates(rows, handoffSec, alreadyImportedIds = setOf(3L))
        assertEquals(listOf(6L, 7L), filtered.map { it.id })

        val bothInstalled = setOf(SystemCameraIngestFilter.PKG_SAMSUNG_CAMERA, SystemCameraIngestFilter.PKG_SAMSUNG_EXPERT_RAW)
        assertEquals(
            SystemCameraIngestFilter.PKG_SAMSUNG_CAMERA,
            SystemCameraIngestFilter.choosePreferredPackage(SystemCameraTarget.SAMSUNG_CAMERA_200MP, bothInstalled)
        )
        assertEquals(
            SystemCameraIngestFilter.PKG_SAMSUNG_EXPERT_RAW,
            SystemCameraIngestFilter.choosePreferredPackage(SystemCameraTarget.SAMSUNG_EXPERT_RAW, bothInstalled)
        )
        assertNull(
            SystemCameraIngestFilter.choosePreferredPackage(SystemCameraTarget.SAMSUNG_CAMERA_200MP, emptySet())
        )
        assertNull(
            SystemCameraIngestFilter.choosePreferredPackage(SystemCameraTarget.GENERIC_SYSTEM_CAMERA, bothInstalled)
        )
    }

    @Test
    fun `C1-C3 presets round-trip through ProCameraPresetCodec and SuiteBackupJsonCodec v2`() {
        val presets = mapOf(
            1 to ProCameraCustomPreset(
                slot = 1,
                mode = ProCameraMode.PHOTO,
                captureFormat = ProCaptureFormat.RAW_DNG,
                resolutionTier = ProResolutionTier.MAX_RES_200MP,
                isoAuto = false,
                isoValue = 400,
                shutterAuto = false,
                shutterNs = 4_000_000L,
                wbPreset = ProWhiteBalancePreset.MANUAL_KELVIN,
                wbKelvin = 6200,
                wbTint = -12f,
                peakingColor = FocusPeakingColor.YELLOW,
                palmGestureEnabled = true
            ),
            3 to ProCameraCustomPreset(
                slot = 3,
                mode = ProCameraMode.VIDEO,
                videoColorProfile = ProVideoColorProfile.HLG_10BIT,
                videoFps = ProVideoFps.FPS_60,
                videoMicSource = ProVideoMicSource.EXTERNAL_USB_C,
                videoLutOutputMode = ProVideoLutOutputMode.BAKE_LUT_MEDIA3_GPU,
                selectedLutId = "warm_film_stock.cube"
            )
        )
        val json = ProCameraPresetCodec.encodeMap(presets)
        val decoded = ProCameraPresetCodec.decodeMap(json)
        assertEquals(presets, decoded)

        val encodedBackup = SuiteBackupJsonCodec.encodePayload(
            SuiteBackupArchivePayload(
                exportedAtEpochMs = 1_700_000_000_000L,
                appSettings = AppSettings(proCameraPresetsJson = json)
            )
        )
        val decodedBackup = SuiteBackupJsonCodec.decodePayload(encodedBackup)
        assertNotNull(decodedBackup)
        assertEquals(json, decodedBackup!!.appSettings.proCameraPresetsJson)
    }

    @Test
    fun `DrawerDestinationRegistry exposes Pro RAW Camera under Gallery and Media Studio and hides when disabled`() {
        val galleryEntry = DrawerDestinationRegistry.items.firstOrNull {
            it.id == DrawerDestinationRegistry.ITEM_PRO_RAW_CAMERA_GALLERY
        }
        val studioEntry = DrawerDestinationRegistry.items.firstOrNull {
            it.id == DrawerDestinationRegistry.ITEM_PRO_RAW_CAMERA_STUDIO
        }
        assertNotNull(galleryEntry)
        assertNotNull(studioEntry)
        assertEquals(DrawerDestinationRegistry.GROUP_GALLERY, galleryEntry!!.parentGroupId)
        assertEquals(DrawerDestinationRegistry.GROUP_MEDIA_STUDIO, studioEntry!!.parentGroupId)

        val visibleSettings = AppSettings()
        assertTrue(DrawerDestinationRegistry.isRouteAccessible("pro_raw_camera", visibleSettings))
        val hiddenSettings = AppSettings(showAllFeatures = false, hiddenFeatureIds = setOf(AppFeature.PRO_RAW_CAMERA.id))
        assertFalse(DrawerDestinationRegistry.isRouteAccessible("pro_raw_camera", hiddenSettings))
        assertFalse(DrawerDestinationRegistry.isItemVisible(galleryEntry, hiddenSettings))
        assertFalse(DrawerDestinationRegistry.isItemVisible(studioEntry, hiddenSettings))
    }

    @Test
    fun `PalmGestureStateMachine debounces consecutive frames and enforces cooldown`() {
        val sm = PalmGestureStateMachine(requiredConsecutiveFrames = 3, cooldownMs = 4000L)
        assertFalse(sm.onFrame(true, 100L))
        assertFalse(sm.onFrame(true, 200L))
        assertTrue(sm.onFrame(true, 300L))
        assertFalse(sm.onFrame(true, 1000L)) // inside cooldown
        assertFalse(sm.onFrame(true, 4400L))
        assertFalse(sm.onFrame(true, 4500L))
        assertTrue(sm.onFrame(true, 4600L))
    }

    @Test
    fun `AndroidManifest declares RECORD_AUDIO and Samsung camera package queries`() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.isFile }?.readText().orEmpty()
        assertTrue(manifest.contains("android.permission.RECORD_AUDIO"))
        assertTrue(manifest.contains("com.sec.android.app.camera"))
        assertTrue(manifest.contains("com.samsung.android.app.galaxyraw"))
        assertTrue(manifest.contains("android.media.action.STILL_IMAGE_CAMERA"))
    }
}
