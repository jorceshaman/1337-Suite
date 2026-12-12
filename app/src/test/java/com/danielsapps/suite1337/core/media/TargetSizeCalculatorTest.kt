package com.danielsapps.suite1337.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetSizeCalculatorTest {

    private val mb = 1024L * 1024L

    @Test
    fun videoPlanReturnsAlreadyFitsWhenUnderTargetWithoutEdits() {
        val plan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 10L * mb,
            sourceDurationMs = 30_000L,
            targetMaxBytes = 20L * mb
        )
        assertTrue(plan.alreadyFits)
        assertEquals(10L * mb, plan.estimatedOutputBytes)
        assertNull(plan.warningMessage)
    }

    @Test
    fun videoPlanDoesNotShortCircuitWhenTrimmedOrSpeedChanged() {
        val trimmedPlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 10L * mb,
            sourceDurationMs = 60_000L,
            selectedStartMs = 5_000L,
            selectedEndMs = 30_000L,
            targetMaxBytes = 20L * mb
        )
        assertFalse(trimmedPlan.alreadyFits)
        assertEquals(25_000L, trimmedPlan.effectiveDurationMs)

        val spedUpPlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 10L * mb,
            sourceDurationMs = 30_000L,
            speedFactor = 1.5f,
            targetMaxBytes = 20L * mb
        )
        assertFalse(spedUpPlan.alreadyFits)
        assertEquals(20_000L, spedUpPlan.effectiveDurationMs)
    }

    @Test
    fun videoPlanCalculatesDynamicAudioAndResolutionStepDown() {
        // 600s video squeezed into 20 MB -> tight bitrate budget (~260 kbps total)
        val tightPlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 120L * mb,
            sourceDurationMs = 600_000L,
            sourceShortSidePx = 1080,
            targetMaxBytes = 20L * mb,
            videoCodec = VideoCodecOption.H264
        )
        assertFalse(tightPlan.alreadyFits)
        assertEquals(64, tightPlan.recommendedAudioBitrateKbps)
        assertEquals(360, tightPlan.recommendedShortSidePx)
        assertTrue(tightPlan.estimatedOutputBytes <= 20L * mb)

        // Short 15s video into 20 MB -> high bitrate budget, 128 kbps audio, no downscale needed from 1080p
        val generousPlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 35L * mb,
            sourceDurationMs = 15_000L,
            sourceShortSidePx = 1080,
            targetMaxBytes = 20L * mb,
            videoCodec = VideoCodecOption.H264
        )
        assertEquals(128, generousPlan.recommendedAudioBitrateKbps)
        assertNull(generousPlan.recommendedShortSidePx)
        assertTrue(generousPlan.recommendedVideoBitrateBps > 5_000_000)
    }

    @Test
    fun videoPlanRespectsMuteLockResolutionHevcEfficiencyAndWarning() {
        // Muted + lockResolution keeps requested cap (null) even on tight bitrate
        val lockedMuted = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 80L * mb,
            sourceDurationMs = 400_000L,
            sourceShortSidePx = 1080,
            targetMaxBytes = 20L * mb,
            muteAudio = true,
            lockResolution = true
        )
        assertEquals(0, lockedMuted.recommendedAudioBitrateKbps)
        assertNull(lockedMuted.recommendedShortSidePx)

        // Compare H.264 vs HEVC at ~950 kbps video bitrate: H.264 steps down to 480p, HEVC keeps 720p
        val h264Plan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 80L * mb,
            sourceDurationMs = 150_000L,
            sourceShortSidePx = 1080,
            targetMaxBytes = 20L * mb,
            videoCodec = VideoCodecOption.H264
        )
        val hevcPlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 80L * mb,
            sourceDurationMs = 150_000L,
            sourceShortSidePx = 1080,
            targetMaxBytes = 20L * mb,
            videoCodec = VideoCodecOption.HEVC
        )
        assertEquals(480, h264Plan.recommendedShortSidePx)
        assertEquals(720, hevcPlan.recommendedShortSidePx)

        // Ultra-long clip (2 hours into 5 MB) triggers quality warning
        val impossiblePlan = TargetSizeCalculator.calculateVideoPlan(
            sourceFileSizeBytes = 500L * mb,
            sourceDurationMs = 7_200_000L,
            targetMaxBytes = 5L * mb
        )
        assertNotNull(impossiblePlan.warningMessage)
        assertEquals(150_000, impossiblePlan.recommendedVideoBitrateBps)
    }

    @Test
    fun audioPlanClampsBitrateAndLowersSampleRateUnder48Kbps() {
        val fits = TargetSizeCalculator.calculateAudioPlan(
            sourceFileSizeBytes = 2L * mb,
            sourceDurationMs = 180_000L,
            targetMaxBytes = 5L * mb
        )
        assertTrue(fits.alreadyFits)
        assertNull(fits.warningMessage)

        // Very long audio (4 hours) squeezed into 2 MB -> clamps to 32 kbps & 24 kHz with warning
        val ultraLong = TargetSizeCalculator.calculateAudioPlan(
            sourceFileSizeBytes = 200L * mb,
            sourceDurationMs = 4L * 3600_000L,
            targetMaxBytes = 2L * mb
        )
        assertFalse(ultraLong.alreadyFits)
        assertEquals(32, ultraLong.recommendedBitrateKbps)
        assertEquals(24_000, ultraLong.recommendedSampleRateHz)
        assertNotNull(ultraLong.warningMessage)

        // Short clip into large budget clamps at 320 kbps
        val shortHigh = TargetSizeCalculator.calculateAudioPlan(
            sourceFileSizeBytes = 40L * mb,
            sourceDurationMs = 30_000L,
            targetMaxBytes = 20L * mb
        )
        assertEquals(320, shortHigh.recommendedBitrateKbps)
        assertNull(shortHigh.recommendedSampleRateHz)
    }

    @Test
    fun imagePlanWarnsForLosslessPngAndCapsDimension() {
        val pngPlan = TargetSizeCalculator.calculateImagePlan(
            sourceFileSizeBytes = 12L * mb,
            sourceWidthPx = 4000,
            sourceHeightPx = 3000,
            targetMaxBytes = 5L * mb,
            outputFormat = ImageOutputFormat.PNG,
            requestedMaxDimensionPx = 2048
        )
        assertFalse(pngPlan.alreadyFits)
        assertNotNull(pngPlan.warningMessage)
        assertEquals(2048, pngPlan.initialMaxDimensionPx)

        val jpgFits = TargetSizeCalculator.calculateImagePlan(
            sourceFileSizeBytes = 1L * mb,
            sourceWidthPx = 1200,
            sourceHeightPx = 800,
            targetMaxBytes = 5L * mb,
            outputFormat = ImageOutputFormat.JPEG,
            requestedMaxDimensionPx = 2048
        )
        assertTrue(jpgFits.alreadyFits)
        assertNull(jpgFits.warningMessage)
        assertEquals(1200, jpgFits.initialMaxDimensionPx)
    }

    @Test
    fun trimWindowMathClampsSlidesPinsAndComputesSpeedUpToFit() {
        // clampWindow enforces maxDurationMs
        val clamped = TrimWindowMath.clampWindow(
            startMs = 10_000L,
            endMs = 120_000L,
            totalDurationMs = 180_000L,
            maxDurationMs = 60_000L
        )
        assertEquals(10_000L, clamped.startMs)
        assertEquals(70_000L, clamped.endMs)

        // slideWindow keeps locked window width and clamps at end of timeline
        val slid = TrimWindowMath.slideWindow(
            newStartMs = 150_000L,
            currentWindowDurationMs = 60_000L,
            totalDurationMs = 180_000L,
            maxDurationMs = 60_000L
        )
        assertEquals(120_000L, slid.startMs)
        assertEquals(180_000L, slid.endMs)

        // pinStartA with maxDurationMs automatically sets endMs = start + maxDurationMs
        val pinnedA = TrimWindowMath.pinStartA(
            playheadMs = 45_000L,
            currentEndMs = 60_000L,
            totalDurationMs = 180_000L,
            maxDurationMs = 60_000L
        )
        assertEquals(45_000L, pinnedA.startMs)
        assertEquals(105_000L, pinnedA.endMs)

        // pinEndB pulls startMs forward when (playhead - currentStart) > maxDurationMs
        val pinnedB = TrimWindowMath.pinEndB(
            playheadMs = 150_000L,
            currentStartMs = 10_000L,
            totalDurationMs = 180_000L,
            maxDurationMs = 60_000L
        )
        assertEquals(90_000L, pinnedB.startMs)
        assertEquals(150_000L, pinnedB.endMs)

        // computeSpeedUpToFitFactor returns valid speedup when <= 1.5x, null when > 1.5x or already fits
        assertEquals(1.25f, TrimWindowMath.computeSpeedUpToFitFactor(75_000L, 60_000L)!!, 0.001f)
        assertNull(TrimWindowMath.computeSpeedUpToFitFactor(100_000L, 60_000L))
        assertNull(TrimWindowMath.computeSpeedUpToFitFactor(50_000L, 60_000L))
    }
}
