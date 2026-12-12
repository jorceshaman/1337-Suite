package com.danielsapps.suite1337.core.ai.enhancer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class EnhancerResolutionCalculatorTest {

    @Test
    fun `fixed multipliers x2 to x16 compute exact pass chains and streamed threshold`() {
        val srcW = 1000
        val srcH = 750

        val plan2x = EnhancerResolutionCalculator.calculate(
            srcW, srcH,
            EnhancerJobConfig(
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = FixedScaleMultiplier.X2
            )
        )
        assertEquals(2000, plan2x.outputWidth)
        assertEquals(1500, plan2x.outputHeight)
        assertEquals(listOf(2), plan2x.aiPassScales)
        assertFalse(plan2x.usesLanczosResample)
        assertFalse(plan2x.usesStreamedPipeline)

        val plan3x = EnhancerResolutionCalculator.calculate(
            srcW, srcH,
            EnhancerJobConfig(
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = FixedScaleMultiplier.X3
            )
        )
        assertEquals(3000, plan3x.outputWidth)
        assertEquals(2250, plan3x.outputHeight)
        assertEquals(listOf(3), plan3x.aiPassScales)
        assertFalse(plan3x.usesLanczosResample)

        val plan8x = EnhancerResolutionCalculator.calculate(
            srcW, srcH,
            EnhancerJobConfig(
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = FixedScaleMultiplier.X8
            )
        )
        assertEquals(8000, plan8x.outputWidth)
        assertEquals(6000, plan8x.outputHeight)
        assertEquals(8, plan8x.aiTotalScale)
        assertFalse(plan8x.usesStreamedPipeline)

        val plan9x = EnhancerResolutionCalculator.calculate(
            srcW, srcH,
            EnhancerJobConfig(
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = FixedScaleMultiplier.X9
            )
        )
        assertEquals(9000, plan9x.outputWidth)
        assertEquals(6750, plan9x.outputHeight)
        assertEquals(listOf(3, 3), plan9x.aiPassScales)
        assertEquals(9, plan9x.aiTotalScale)
        assertTrue(plan9x.usesStreamedPipeline)

        val plan16x = EnhancerResolutionCalculator.calculate(
            srcW, srcH,
            EnhancerJobConfig(
                scalingMode = EnhancerScalingMode.FIXED_MULTIPLIER,
                fixedMultiplier = FixedScaleMultiplier.X16
            )
        )
        assertEquals(16000, plan16x.outputWidth)
        assertEquals(12000, plan16x.outputHeight)
        assertEquals(listOf(4, 4), plan16x.aiPassScales)
        assertEquals(16, plan16x.aiTotalScale)
        assertTrue(plan16x.usesStreamedPipeline)
    }

    @Test
    fun `target minimum 4K preserves landscape 3 to 2 aspect ratio via Exact Minimum Fit`() {
        val cfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.UHD_4K,
            orientationAware = true,
            resamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT
        )
        val plan = EnhancerResolutionCalculator.calculate(1200, 800, cfg)

        // requiredScale = max(3840/1200, 2160/800) = max(3.2, 2.7) = 3.2
        assertEquals(3.2, plan.requiredScale, 1e-4)
        assertEquals(3840, plan.outputWidth)
        assertEquals(2560, plan.outputHeight)
        assertEquals(listOf(4), plan.aiPassScales)
        assertEquals(4, plan.aiTotalScale)
        assertTrue(plan.usesLanczosResample)
        assertFalse(plan.skipUpscale)
        assertTrue(plan.outputWidth >= 3840 && plan.outputHeight >= 2160)
        val srcRatio = 1200.0 / 800.0
        val outRatio = plan.outputWidth.toDouble() / plan.outputHeight.toDouble()
        assertTrue(abs(srcRatio - outRatio) < 1e-4)
    }

    @Test
    fun `orientation-aware toggle adapts portrait targets to short and long edge vs strict WxH`() {
        val portraitAwareCfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.UHD_4K,
            orientationAware = true,
            resamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT
        )
        val awarePlan = EnhancerResolutionCalculator.calculate(800, 1200, portraitAwareCfg)
        // Portrait input 800x1200 vs 4K [2160x3840] -> requiredScale = 3.2 -> 2560x3840
        assertEquals(2560, awarePlan.outputWidth)
        assertEquals(3840, awarePlan.outputHeight)
        assertTrue(awarePlan.outputWidth >= 2160 && awarePlan.outputHeight >= 3840)

        val strictCfg = portraitAwareCfg.copy(orientationAware = false)
        val strictPlan = EnhancerResolutionCalculator.calculate(800, 1200, strictCfg)
        // Strict W >= 3840, H >= 2160 on 800x1200 -> requiredScale = 3840/800 = 4.8 -> 3840x5760
        assertEquals(4.8, strictPlan.requiredScale, 1e-4)
        assertEquals(3840, strictPlan.outputWidth)
        assertEquals(5760, strictPlan.outputHeight)
        assertTrue(strictPlan.aiTotalScale >= 6) // 2*3 or 2*4 or 3*2 depending on candidate chain
        assertTrue(strictPlan.usesLanczosResample)
    }

    @Test
    fun `ultrawide 21 to 9 input meets BOTH min width and min height without crop or stretch`() {
        val cfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.UHD_4K,
            orientationAware = true,
            resamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT
        )
        // 2560x1080 -> 4K (3840x2160): max(3840/2560=1.5, 2160/1080=2.0) = 2.0 -> 5120x2160
        val plan = EnhancerResolutionCalculator.calculate(2560, 1080, cfg)
        assertEquals(5120, plan.outputWidth)
        assertEquals(2160, plan.outputHeight)
        assertTrue(plan.outputWidth >= 3840 && plan.outputHeight >= 2160)
        assertEquals(listOf(2), plan.aiPassScales)
        assertFalse(plan.usesLanczosResample)
    }

    @Test
    fun `custom single-edge minimum width or height locks aspect ratio cleanly`() {
        val widthOnlyCfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.CUSTOM,
            customMinWidthPx = 5000,
            customMinHeightPx = null,
            orientationAware = false,
            resamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT
        )
        val wPlan = EnhancerResolutionCalculator.calculate(1000, 500, widthOnlyCfg)
        assertEquals(5000, wPlan.outputWidth)
        assertEquals(2500, wPlan.outputHeight)
        assertEquals(listOf(3, 2), wPlan.aiPassScales) // 6x -> Lanczos-3 down to 5000x2500
        assertTrue(wPlan.usesLanczosResample)

        val heightOnlyCfg = widthOnlyCfg.copy(customMinWidthPx = null, customMinHeightPx = 2880)
        val hPlan = EnhancerResolutionCalculator.calculate(1600, 960, heightOnlyCfg)
        assertEquals(4800, hPlan.outputWidth)
        assertEquals(2880, hPlan.outputHeight)
    }

    @Test
    fun `nearest AI multiplier ceiling avoids post-downsampling`() {
        val cfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.UHD_4K,
            orientationAware = true,
            resamplePolicy = TargetResamplePolicy.NEAREST_AI_CEILING
        )
        val plan = EnhancerResolutionCalculator.calculate(1200, 800, cfg)
        // requiredScale = 3.2 -> smallest integer AI multiplier >= 3.2 is 4x -> 4800x3200, zero Lanczos
        assertEquals(4800, plan.outputWidth)
        assertEquals(3200, plan.outputHeight)
        assertFalse(plan.usesLanczosResample)
        assertEquals(listOf(4), plan.aiPassScales)
    }

    @Test
    fun `inputs already meeting or exceeding target never downscale`() {
        val cfg = EnhancerJobConfig(
            scalingMode = EnhancerScalingMode.TARGET_MIN_RESOLUTION,
            targetPreset = TargetResolutionPreset.UHD_4K,
            orientationAware = true,
            resamplePolicy = TargetResamplePolicy.EXACT_MINIMUM_FIT
        )
        val plan = EnhancerResolutionCalculator.calculate(5000, 3000, cfg)
        assertTrue(plan.skipUpscale)
        assertFalse(plan.usesLanczosResample)
        assertEquals(5000, plan.outputWidth)
        assertEquals(3000, plan.outputHeight)
        assertTrue(plan.aiPassScales.isEmpty())
        assertTrue(plan.previewSummary.contains("Skip Upscale"))
    }

    @Test
    fun `resolveAutoTileSize clamps wide 8K and 12K outputs to bound band RAM`() {
        val tile8k = EnhancerResolutionCalculator.resolveAutoTileSize(
            totalDeviceRamBytes = 16L * 1024L * 1024L * 1024L,
            availableHeapBytes = 512L * 1024L * 1024L,
            qualityTier = EnhancerQualityTier.FAST,
            maxOutputEdgePx = 7_680
        )
        assertTrue("Expected tile <= 192 at 8K, got $tile8k", tile8k <= 192)

        val tile12k = EnhancerResolutionCalculator.resolveAutoTileSize(
            totalDeviceRamBytes = 16L * 1024L * 1024L * 1024L,
            availableHeapBytes = 512L * 1024L * 1024L,
            qualityTier = EnhancerQualityTier.FAST,
            maxOutputEdgePx = 12_000
        )
        assertTrue("Expected tile <= 128 at 12K, got $tile12k", tile12k <= 128)
    }
}
