package com.danielsapps.suite1337.core.ai.enhancer

import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin resolution & neural pass-chain planner for Fixed Multiplier (`x2`–`x16`)
 * and Aspect-Ratio-Locked Target Minimum Resolution (`1080p`–`8K` or Custom Min Width/Height).
 */
object EnhancerResolutionCalculator {

    const val STREAMED_PIPELINE_THRESHOLD_PX = 8192
    const val MAX_NEURAL_MULTIPLIER = 16

    fun calculate(
        sourceWidth: Int,
        sourceHeight: Int,
        config: EnhancerJobConfig,
        availableNativeScales: Set<Int> = setOf(2, 3, 4)
    ): EnhancerResolutionPlan {
        val srcW = sourceWidth.coerceAtLeast(1)
        val srcH = sourceHeight.coerceAtLeast(1)
        val has1xPass = config.enablePortraitEnhance || config.enableBwColorize || config.enableBgRemoval

        if (!config.enableSuperRes) {
            return EnhancerResolutionPlan(
                sourceWidth = srcW,
                sourceHeight = srcH,
                outputWidth = srcW,
                outputHeight = srcH,
                requiredScale = 1.0,
                aiPassScales = emptyList(),
                aiTotalScale = 1,
                usesLanczosResample = false,
                skipUpscale = true,
                usesStreamedPipeline = max(srcW, srcH) > STREAMED_PIPELINE_THRESHOLD_PX,
                previewSummary = if (has1xPass) {
                    "${srcW}×${srcH} → ${srcW}×${srcH} [1× Enhance Only]"
                } else {
                    "${srcW}×${srcH} → ${srcW}×${srcH} [1× Pass-Through]"
                }
            )
        }

        return when (config.scalingMode) {
            EnhancerScalingMode.FIXED_MULTIPLIER -> {
                val multiplier = config.fixedMultiplier.factor
                val chain = buildPassChain(multiplier, availableNativeScales)
                val aiScale = chain.fold(1) { acc, f -> acc * f }
                val outW = srcW * multiplier
                val outH = srcH * multiplier
                val usesLanczos = aiScale != multiplier
                val summary = when {
                    usesLanczos -> "${srcW}×${srcH} → ${outW}×${outH} [${multiplier}× via ${aiScale}× AI + Lanczos-3]"
                    chain.size > 1 -> "${srcW}×${srcH} → ${outW}×${outH} [${multiplier}× via ${chain.joinToString("×")}× AI]"
                    else -> "${srcW}×${srcH} → ${outW}×${outH} [${multiplier}× AI]"
                }
                EnhancerResolutionPlan(
                    sourceWidth = srcW,
                    sourceHeight = srcH,
                    outputWidth = outW,
                    outputHeight = outH,
                    requiredScale = multiplier.toDouble(),
                    aiPassScales = chain,
                    aiTotalScale = aiScale,
                    usesLanczosResample = usesLanczos,
                    skipUpscale = false,
                    usesStreamedPipeline = maxOf(srcW * aiScale, srcH * aiScale, outW, outH) > STREAMED_PIPELINE_THRESHOLD_PX,
                    previewSummary = summary
                )
            }

            EnhancerScalingMode.TARGET_MIN_RESOLUTION -> {
                val (rawMinW, rawMinH, targetLabel) = resolveRawTargetMinimum(config)
                if (rawMinW <= 0 && rawMinH <= 0) {
                    return EnhancerResolutionPlan(
                        sourceWidth = srcW,
                        sourceHeight = srcH,
                        outputWidth = srcW,
                        outputHeight = srcH,
                        requiredScale = 1.0,
                        aiPassScales = emptyList(),
                        aiTotalScale = 1,
                        usesLanczosResample = false,
                        skipUpscale = true,
                        usesStreamedPipeline = max(srcW, srcH) > STREAMED_PIPELINE_THRESHOLD_PX,
                        previewSummary = "Enter Custom Min Width or Height"
                    )
                }

                val (reqW, reqH) = resolveOrientedTargetBounds(
                    srcW = srcW,
                    srcH = srcH,
                    rawMinW = rawMinW,
                    rawMinH = rawMinH,
                    orientationAware = config.orientationAware
                )

                val scaleW = if (reqW > 0) reqW.toDouble() / srcW.toDouble() else 0.0
                val scaleH = if (reqH > 0) reqH.toDouble() / srcH.toDouble() else 0.0
                val rawRequiredScale = max(scaleW, scaleH)

                if (rawRequiredScale <= 1.0) {
                    val suffix = if (has1xPass) " (Run 1× Passes)" else ""
                    return EnhancerResolutionPlan(
                        sourceWidth = srcW,
                        sourceHeight = srcH,
                        outputWidth = srcW,
                        outputHeight = srcH,
                        requiredScale = 1.0,
                        aiPassScales = emptyList(),
                        aiTotalScale = 1,
                        usesLanczosResample = false,
                        skipUpscale = true,
                        usesStreamedPipeline = max(srcW, srcH) > STREAMED_PIPELINE_THRESHOLD_PX,
                        previewSummary = "Already ≥ $targetLabel — Skip Upscale$suffix"
                    )
                }

                val chain = buildPassChainForRealScale(rawRequiredScale, availableNativeScales)
                val aiScale = chain.fold(1) { acc, f -> acc * f }

                when (config.resamplePolicy) {
                    TargetResamplePolicy.NEAREST_AI_CEILING -> {
                        val aiOutW = srcW * aiScale
                        val aiOutH = srcH * aiScale
                        val needsPostLanczos = (reqW > 0 && aiOutW < reqW) || (reqH > 0 && aiOutH < reqH)
                        val (outW, outH) = if (needsPostLanczos) {
                            computeExactAspectFitDimensions(srcW, srcH, reqW, reqH, rawRequiredScale)
                        } else {
                            aiOutW to aiOutH
                        }
                        val chainTag = if (chain.size > 1) "${aiScale}× (${chain.joinToString("×")}×)" else "${aiScale}×"
                        val summary = if (needsPostLanczos) {
                            "${srcW}×${srcH} → ${outW}×${outH} [${String.format(Locale.US, "%.2f", rawRequiredScale)}× via ${aiScale}× AI + Lanczos-3]"
                        } else {
                            "${srcW}×${srcH} → ${outW}×${outH} [$chainTag AI Ceiling]"
                        }
                        EnhancerResolutionPlan(
                            sourceWidth = srcW,
                            sourceHeight = srcH,
                            outputWidth = outW,
                            outputHeight = outH,
                            requiredScale = rawRequiredScale,
                            aiPassScales = chain,
                            aiTotalScale = aiScale,
                            usesLanczosResample = needsPostLanczos,
                            skipUpscale = false,
                            usesStreamedPipeline = maxOf(aiOutW, aiOutH, outW, outH) > STREAMED_PIPELINE_THRESHOLD_PX,
                            previewSummary = summary
                        )
                    }

                    TargetResamplePolicy.EXACT_MINIMUM_FIT -> {
                        val (outW, outH) = computeExactAspectFitDimensions(srcW, srcH, reqW, reqH, rawRequiredScale)
                        val aiOutW = srcW * aiScale
                        val aiOutH = srcH * aiScale
                        val usesLanczos = outW != aiOutW || outH != aiOutH
                        val summary = if (usesLanczos) {
                            "${srcW}×${srcH} → ${outW}×${outH} [${String.format(Locale.US, "%.2f", rawRequiredScale)}× via ${aiScale}× AI + Lanczos-3]"
                        } else {
                            "${srcW}×${srcH} → ${outW}×${outH} [${aiScale}× AI]"
                        }
                        EnhancerResolutionPlan(
                            sourceWidth = srcW,
                            sourceHeight = srcH,
                            outputWidth = outW,
                            outputHeight = outH,
                            requiredScale = rawRequiredScale,
                            aiPassScales = chain,
                            aiTotalScale = aiScale,
                            usesLanczosResample = usesLanczos,
                            skipUpscale = false,
                            usesStreamedPipeline = maxOf(aiOutW, aiOutH, outW, outH) > STREAMED_PIPELINE_THRESHOLD_PX,
                            previewSummary = summary
                        )
                    }
                }
            }
        }
    }

    /**
     * Builds the optimal sequence of neural super-resolution passes (products up to 16×)
     * for an integer target multiplier (`2`, `3`, `4`, `8`, `9`, or `16`).
     */
    fun buildPassChain(
        targetAiScale: Int,
        availableNativeScales: Set<Int> = setOf(2, 3, 4)
    ): List<Int> {
        return buildPassChainForRealScale(targetAiScale.toDouble(), availableNativeScales)
    }

    fun buildPassChainForRealScale(
        requiredScale: Double,
        availableNativeScales: Set<Int> = setOf(2, 3, 4)
    ): List<Int> {
        val validScales = availableNativeScales.filter { it in 2..4 }.sortedDescending().ifEmpty { listOf(4) }
        val chains = enumerateAchievableChains(validScales)

        val candidatesMeetingTarget = chains.filter { it.product.toDouble() + 1e-6 >= requiredScale }
        if (candidatesMeetingTarget.isNotEmpty()) {
            return candidatesMeetingTarget.minWith(
                compareBy<PassChainCandidate> { it.product }
                    .thenBy { it.passes.size }
                    .thenByDescending { it.passes.first() }
            ).passes
        }

        // If target exceeds max achievable <= 16 (e.g. >16x custom minimum), use max neural chain <= 16
        return chains.maxWith(
            compareBy<PassChainCandidate> { it.product }
                .thenBy { -it.passes.size }
        ).passes
    }

    fun resolveAutoTileSize(
        totalDeviceRamBytes: Long,
        availableHeapBytes: Long,
        qualityTier: EnhancerQualityTier,
        maxOutputEdgePx: Int
    ): Int {
        val ramGb = totalDeviceRamBytes / (1024.0 * 1024.0 * 1024.0)
        val heapMb = availableHeapBytes / (1024.0 * 1024.0)
        val base = when {
            ramGb >= 10.0 && heapMb >= 256.0 -> 384
            ramGb >= 6.0 && heapMb >= 160.0 -> 256
            ramGb >= 4.0 && heapMb >= 96.0 -> 192
            else -> 128
        }
        val tierClamped = if (qualityTier == EnhancerQualityTier.HIGH_DETAIL) {
            min(base, 256)
        } else {
            min(base, 384)
        }
        return when {
            maxOutputEdgePx >= 11_520 -> min(tierClamped, 128)
            maxOutputEdgePx >= 7_680 -> min(tierClamped, 192)
            maxOutputEdgePx > STREAMED_PIPELINE_THRESHOLD_PX -> min(tierClamped, 256)
            else -> tierClamped
        }
    }

    private fun resolveRawTargetMinimum(config: EnhancerJobConfig): Triple<Int, Int, String> {
        return when (config.targetPreset) {
            TargetResolutionPreset.CUSTOM -> {
                val w = (config.customMinWidthPx ?: 0).coerceAtLeast(0)
                val h = (config.customMinHeightPx ?: 0).coerceAtLeast(0)
                val label = when {
                    w > 0 && h > 0 -> "${w}×${h}"
                    w > 0 -> "${w}px W"
                    h > 0 -> "${h}px H"
                    else -> "Custom"
                }
                Triple(w, h, label)
            }
            else -> Triple(
                config.targetPreset.minWidthPx ?: 0,
                config.targetPreset.minHeightPx ?: 0,
                config.targetPreset.shortLabel
            )
        }
    }

    private fun resolveOrientedTargetBounds(
        srcW: Int,
        srcH: Int,
        rawMinW: Int,
        rawMinH: Int,
        orientationAware: Boolean
    ): Pair<Int, Int> {
        if (!orientationAware) {
            return rawMinW to rawMinH
        }
        val isPortraitSource = srcH > srcW
        return when {
            rawMinW > 0 && rawMinH > 0 -> {
                val targetLong = max(rawMinW, rawMinH)
                val targetShort = min(rawMinW, rawMinH)
                if (isPortraitSource) targetShort to targetLong else targetLong to targetShort
            }
            rawMinW > 0 -> {
                if (isPortraitSource) 0 to rawMinW else rawMinW to 0
            }
            rawMinH > 0 -> {
                if (isPortraitSource) rawMinH to 0 else 0 to rawMinH
            }
            else -> 0 to 0
        }
    }

    private fun computeExactAspectFitDimensions(
        srcW: Int,
        srcH: Int,
        reqW: Int,
        reqH: Int,
        requiredScale: Double
    ): Pair<Int, Int> {
        var outW = (srcW.toDouble() * requiredScale).roundToInt().coerceAtLeast(1)
        var outH = (srcH.toDouble() * requiredScale).roundToInt().coerceAtLeast(1)

        if (reqW > 0 && outW < reqW) {
            val s = reqW.toDouble() / srcW.toDouble()
            outW = reqW
            outH = max(reqH, (srcH.toDouble() * s).roundToInt())
        }
        if (reqH > 0 && outH < reqH) {
            val s = reqH.toDouble() / srcH.toDouble()
            outH = reqH
            outW = max(reqW, (srcW.toDouble() * s).roundToInt())
        }
        return outW to outH
    }

    private data class PassChainCandidate(
        val passes: List<Int>,
        val product: Int
    )

    private fun enumerateAchievableChains(validScales: List<Int>): List<PassChainCandidate> {
        val results = ArrayList<PassChainCandidate>()
        fun dfs(current: MutableList<Int>, product: Int) {
            if (current.isNotEmpty()) {
                results += PassChainCandidate(current.toList(), product)
            }
            if (current.size >= 4) return
            for (s in validScales) {
                val nextProd = product * s
                if (nextProd <= MAX_NEURAL_MULTIPLIER) {
                    current.add(s)
                    dfs(current, nextProd)
                    current.removeAt(current.lastIndex)
                }
            }
        }
        dfs(mutableListOf(), 1)
        return results
    }
}
