package com.danielsapps.suite1337.core.media

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure trim-window clamping math shared by Video/Audio editors and Smart Share
 * so locked-window scrubbing and VLC-style A/B pinning behave identically everywhere.
 */
object TrimWindowMath {
    const val MIN_CLIP_MS = 250L

    data class TrimRangeResult(
        val startMs: Long,
        val endMs: Long
    ) {
        val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
    }

    /**
     * Clamps [startMs]..[endMs] within [0, totalDurationMs] and enforces optional [maxDurationMs].
     */
    fun clampWindow(
        startMs: Long,
        endMs: Long,
        totalDurationMs: Long,
        maxDurationMs: Long?
    ): TrimRangeResult {
        if (totalDurationMs <= 0L) return TrimRangeResult(0L, 0L)
        val minSpan = min(MIN_CLIP_MS, totalDurationMs)
        var s = startMs.coerceIn(0L, (totalDurationMs - minSpan).coerceAtLeast(0L))
        var e = endMs.coerceIn((s + minSpan).coerceAtMost(totalDurationMs), totalDurationMs)

        if (maxDurationMs != null && maxDurationMs > 0L && (e - s) > maxDurationMs) {
            e = (s + maxDurationMs).coerceAtMost(totalDurationMs)
            if (e - s > maxDurationMs) {
                s = (e - maxDurationMs).coerceAtLeast(0L)
            }
        }
        return TrimRangeResult(s, e)
    }

    /**
     * Slides an active fixed-width window so its start lands near [newStartMs] while keeping
     * `(endMs - startMs)` constant within `[0, totalDurationMs]`.
     */
    fun slideWindow(
        newStartMs: Long,
        currentWindowDurationMs: Long,
        totalDurationMs: Long,
        maxDurationMs: Long?
    ): TrimRangeResult {
        if (totalDurationMs <= 0L) return TrimRangeResult(0L, 0L)
        val effectiveSpan = (if (maxDurationMs != null && maxDurationMs > 0L) {
            min(currentWindowDurationMs, maxDurationMs)
        } else {
            currentWindowDurationMs
        }).coerceIn(min(MIN_CLIP_MS, totalDurationMs), totalDurationMs)

        val clampedStart = newStartMs.coerceIn(0L, (totalDurationMs - effectiveSpan).coerceAtLeast(0L))
        return TrimRangeResult(clampedStart, clampedStart + effectiveSpan)
    }

    /**
     * VLC-style "Set Start Here (A)": pins `startMs = playheadMs`.
     * When [maxDurationMs] is active, automatically sets `endMs = min(totalDurationMs, playheadMs + maxDurationMs)`
     * (or keeps a shorter window if user already narrowed it).
     */
    fun pinStartA(
        playheadMs: Long,
        currentEndMs: Long,
        totalDurationMs: Long,
        maxDurationMs: Long?
    ): TrimRangeResult {
        if (totalDurationMs <= 0L) return TrimRangeResult(0L, 0L)
        val minSpan = min(MIN_CLIP_MS, totalDurationMs)
        val s = playheadMs.coerceIn(0L, (totalDurationMs - minSpan).coerceAtLeast(0L))
        val desiredEnd = when {
            maxDurationMs != null && maxDurationMs > 0L -> (s + maxDurationMs).coerceAtMost(totalDurationMs)
            currentEndMs > s + minSpan -> currentEndMs.coerceAtMost(totalDurationMs)
            else -> totalDurationMs
        }
        return clampWindow(s, desiredEnd, totalDurationMs, maxDurationMs)
    }

    /**
     * VLC-style "Set End Here (B)": pins `endMs = playheadMs`.
     * If `(endMs - currentStartMs) > maxDurationMs`, automatically pulls `startMs` forward to `endMs - maxDurationMs`.
     */
    fun pinEndB(
        playheadMs: Long,
        currentStartMs: Long,
        totalDurationMs: Long,
        maxDurationMs: Long?
    ): TrimRangeResult {
        if (totalDurationMs <= 0L) return TrimRangeResult(0L, 0L)
        val minSpan = min(MIN_CLIP_MS, totalDurationMs)
        val e = playheadMs.coerceIn(minSpan, totalDurationMs)
        val desiredStart = when {
            maxDurationMs != null && maxDurationMs > 0L && (e - currentStartMs) > maxDurationMs ->
                (e - maxDurationMs).coerceAtLeast(0L)
            currentStartMs < e - minSpan -> currentStartMs.coerceAtLeast(0L)
            maxDurationMs != null && maxDurationMs > 0L -> (e - maxDurationMs).coerceAtLeast(0L)
            else -> 0L
        }
        return clampWindow(desiredStart, e, totalDurationMs, maxDurationMs)
    }

    /**
     * Optional "Speed Up to Fit" calculation: returns speedup factor if required speedup is <= 1.5x.
     */
    fun computeSpeedUpToFitFactor(
        selectedDurationMs: Long,
        maxDurationMs: Long?,
        maxAllowedSpeed: Float = 1.5f
    ): Float? {
        if (maxDurationMs == null || maxDurationMs <= 0L || selectedDurationMs <= maxDurationMs) return null
        val ratio = selectedDurationMs.toFloat() / maxDurationMs.toFloat()
        return if (ratio <= maxAllowedSpeed) {
            ((ratio * 100f).roundToInt() / 100f).coerceIn(1.01f, maxAllowedSpeed)
        } else null
    }
}

data class VideoTargetPlan(
    val alreadyFits: Boolean,
    val targetBytes: Long,
    val effectiveDurationMs: Long,
    val recommendedVideoBitrateBps: Int,
    val recommendedAudioBitrateKbps: Int,
    val recommendedShortSidePx: Int?,
    val estimatedOutputBytes: Long,
    val codec: VideoCodecOption,
    val warningMessage: UiText? = null
) {
    val summaryLine: UiText
        get() = if (alreadyFits) {
            UiText.StringResource(
                R.string.target_plan_already_fits_video,
                MediaMetadataInfo.formatBytes(targetBytes)
            )
        } else {
            val res: UiText = recommendedShortSidePx?.let {
                UiText.StringResource(R.string.target_plan_resolution_p, it)
            } ?: UiText.StringResource(R.string.target_plan_orig_resolution)
            val vMbps = recommendedVideoBitrateBps / 1_000_000.0
            val vLabel: UiText = if (vMbps >= 1.0) {
                UiText.StringResource(R.string.target_plan_bitrate_mbps, vMbps)
            } else {
                UiText.StringResource(R.string.target_plan_bitrate_kbps, recommendedVideoBitrateBps / 1000)
            }
            val aLabel: UiText = if (recommendedAudioBitrateKbps > 0) {
                UiText.StringResource(R.string.target_plan_audio_kbps, recommendedAudioBitrateKbps)
            } else {
                UiText.StringResource(R.string.target_plan_audio_muted)
            }
            UiText.StringResource(
                R.string.target_plan_video_summary,
                res,
                vLabel,
                aLabel,
                MediaMetadataInfo.formatBytes(estimatedOutputBytes)
            )
        }
}

data class AudioTargetPlan(
    val alreadyFits: Boolean,
    val targetBytes: Long,
    val effectiveDurationMs: Long,
    val recommendedBitrateKbps: Int,
    val recommendedSampleRateHz: Int?,
    val estimatedOutputBytes: Long,
    val warningMessage: UiText? = null
) {
    val summaryLine: UiText
        get() = if (alreadyFits) {
            UiText.StringResource(
                R.string.target_plan_already_fits,
                MediaMetadataInfo.formatBytes(targetBytes)
            )
        } else if (recommendedSampleRateHz != null) {
            UiText.StringResource(
                R.string.target_plan_audio_summary_sr,
                recommendedBitrateKbps,
                recommendedSampleRateHz / 1000,
                MediaMetadataInfo.formatBytes(estimatedOutputBytes)
            )
        } else {
            UiText.StringResource(
                R.string.target_plan_audio_summary,
                recommendedBitrateKbps,
                MediaMetadataInfo.formatBytes(estimatedOutputBytes)
            )
        }
}

data class ImageTargetPlan(
    val alreadyFits: Boolean,
    val targetBytes: Long,
    val outputFormat: ImageOutputFormat,
    val initialMaxDimensionPx: Int?,
    val initialQuality: Int,
    val minQualityFloor: Int = 40,
    val dimensionStepFactor: Float = 0.85f,
    val warningMessage: UiText? = null
) {
    val summaryLine: UiText
        get() = if (alreadyFits) {
            UiText.StringResource(
                R.string.target_plan_already_fits,
                MediaMetadataInfo.formatBytes(targetBytes)
            )
        } else {
            val dim: UiText = initialMaxDimensionPx?.let {
                UiText.StringResource(R.string.target_plan_image_max_dim, it)
            } ?: UiText.StringResource(R.string.target_plan_image_orig_size)
            UiText.StringResource(
                R.string.target_plan_image_summary,
                UiText.StringResource(outputFormat.labelRes),
                minQualityFloor,
                initialQuality,
                dim
            )
        }
}

/**
 * Unified Target-Size Auto-Tuning calculator shared across regular Video, Audio, and Photo
 * editors as well as [com.danielsapps.suite1337.core.share.SmartShareOptimizer].
 */
object TargetSizeCalculator {

    private const val VIDEO_OVERHEAD_MARGIN = 0.94 // Reserve 6% for MP4/MKV muxing & VBR variance
    private const val AUDIO_OVERHEAD_MARGIN = 0.96 // Reserve 4% for container/ID3 overhead
    private const val MIN_USABLE_VIDEO_BPS = 150_000L
    private const val MAX_VIDEO_BPS = 50_000_000L
    const val STRICT_RETRY_MULTIPLIER = 0.85

    fun calculateVideoPlan(
        sourceFileSizeBytes: Long?,
        sourceDurationMs: Long,
        selectedStartMs: Long = 0L,
        selectedEndMs: Long? = null,
        speedFactor: Float = 1.0f,
        sourceShortSidePx: Int? = null,
        targetMaxBytes: Long,
        videoCodec: VideoCodecOption = VideoCodecOption.H264,
        muteAudio: Boolean = false,
        lockResolution: Boolean = false,
        requestedMaxShortSidePx: Int? = null,
        hasVisualOrContainerChanges: Boolean = false
    ): VideoTargetPlan {
        val safeTarget = targetMaxBytes.coerceAtLeast(32 * 1024L)
        val rawClipMs = ((selectedEndMs ?: sourceDurationMs) - selectedStartMs)
            .coerceAtLeast(500L)
        val safeSpeed = speedFactor.coerceIn(0.25f, 4.0f)
        val effectiveDurationMs = (rawClipMs / safeSpeed).toLong().coerceAtLeast(500L)
        val durationSec = effectiveDurationMs / 1000.0

        val isTrimmed = selectedStartMs > 0L || (selectedEndMs != null && sourceDurationMs > 0L && selectedEndMs < sourceDurationMs - 250L)
        val alreadyFits = sourceFileSizeBytes != null &&
            sourceFileSizeBytes in 1L..safeTarget &&
            !hasVisualOrContainerChanges &&
            !isTrimmed &&
            abs(safeSpeed - 1.0f) < 0.01f

        val usableBits = safeTarget * VIDEO_OVERHEAD_MARGIN * 8.0
        val totalBps = usableBits / durationSec

        // Dynamic audio budget based on how tight the total bitrate budget is
        val audioKbps = when {
            muteAudio -> 0
            totalBps < 450_000.0 -> 64
            totalBps < 1_100_000.0 -> 96
            else -> 128
        }
        val audioBps = audioKbps * 1000.0
        val rawVideoBps = (totalBps - audioBps).toLong()

        val warning: UiText? = if (rawVideoBps < MIN_USABLE_VIDEO_BPS) {
            UiText.StringResource(
                R.string.target_plan_warning_video_too_long,
                MediaMetadataInfo.formatBytes(safeTarget)
            )
        } else null

        val clampedVideoBps = rawVideoBps.coerceIn(MIN_USABLE_VIDEO_BPS, MAX_VIDEO_BPS)

        // Codec efficiency multiplier: HEVC & AV1 retain ~30% better quality per bit than H.264
        val codecFactor = when (videoCodec) {
            VideoCodecOption.HEVC, VideoCodecOption.AV1 -> 0.70
            else -> 1.0
        }

        val autoShortSide: Int? = if (lockResolution) {
            requestedMaxShortSidePx
        } else {
            val bitrateBasedCap = when {
                clampedVideoBps < (500_000L * codecFactor) -> 360
                clampedVideoBps < (1_200_000L * codecFactor) -> 480
                clampedVideoBps < (2_800_000L * codecFactor) -> 720
                else -> 1080
            }
            val combinedCap = listOfNotNull(bitrateBasedCap, requestedMaxShortSidePx).minOrNull()
            when {
                sourceShortSidePx != null && sourceShortSidePx > 0 && combinedCap != null ->
                    if (sourceShortSidePx > combinedCap) combinedCap else null
                else -> combinedCap
            }
        }

        val estimatedBytes = if (alreadyFits && sourceFileSizeBytes != null) {
            sourceFileSizeBytes
        } else {
            (((clampedVideoBps + audioBps) * durationSec) / 8.0 / VIDEO_OVERHEAD_MARGIN).toLong()
                .coerceAtMost(safeTarget)
        }

        return VideoTargetPlan(
            alreadyFits = alreadyFits,
            targetBytes = safeTarget,
            effectiveDurationMs = effectiveDurationMs,
            recommendedVideoBitrateBps = clampedVideoBps.toInt(),
            recommendedAudioBitrateKbps = audioKbps,
            recommendedShortSidePx = autoShortSide,
            estimatedOutputBytes = estimatedBytes,
            codec = videoCodec,
            warningMessage = warning
        )
    }

    fun calculateAudioPlan(
        sourceFileSizeBytes: Long?,
        sourceDurationMs: Long,
        selectedStartMs: Long = 0L,
        selectedEndMs: Long? = null,
        targetMaxBytes: Long,
        hasAudioFiltersOrFormatChange: Boolean = false
    ): AudioTargetPlan {
        val safeTarget = targetMaxBytes.coerceAtLeast(16 * 1024L)
        val effectiveDurationMs = ((selectedEndMs ?: sourceDurationMs) - selectedStartMs)
            .coerceAtLeast(500L)
        val durationSec = effectiveDurationMs / 1000.0

        val alreadyFits = sourceFileSizeBytes != null &&
            sourceFileSizeBytes in 1L..safeTarget &&
            !hasAudioFiltersOrFormatChange

        val usableBits = safeTarget * AUDIO_OVERHEAD_MARGIN * 8.0
        val rawKbps = ((usableBits / durationSec) / 1000.0).toInt()
        val clampedKbps = rawKbps.coerceIn(32, 320)
        val sampleRateHz = if (clampedKbps < 48) 24_000 else null

        val warning: UiText? = if (rawKbps < 32) {
            UiText.StringResource(
                R.string.target_plan_warning_audio_too_long,
                MediaMetadataInfo.formatBytes(safeTarget)
            )
        } else null

        val estimatedBytes = if (alreadyFits && sourceFileSizeBytes != null) {
            sourceFileSizeBytes
        } else {
            ((clampedKbps * 1000.0 * durationSec) / 8.0 / AUDIO_OVERHEAD_MARGIN).toLong()
        }

        return AudioTargetPlan(
            alreadyFits = alreadyFits,
            targetBytes = safeTarget,
            effectiveDurationMs = effectiveDurationMs,
            recommendedBitrateKbps = clampedKbps,
            recommendedSampleRateHz = sampleRateHz,
            estimatedOutputBytes = estimatedBytes,
            warningMessage = warning
        )
    }

    fun calculateImagePlan(
        sourceFileSizeBytes: Long?,
        sourceWidthPx: Int?,
        sourceHeightPx: Int?,
        targetMaxBytes: Long,
        outputFormat: ImageOutputFormat,
        requestedMaxDimensionPx: Int? = null,
        hasFormatOrExifChange: Boolean = false
    ): ImageTargetPlan {
        val safeTarget = targetMaxBytes.coerceAtLeast(8 * 1024L)
        val alreadyFits = sourceFileSizeBytes != null &&
            sourceFileSizeBytes in 1L..safeTarget &&
            !hasFormatOrExifChange

        val warning: UiText? = if (outputFormat == ImageOutputFormat.PNG && !alreadyFits) {
            UiText.StringResource(
                R.string.target_plan_warning_png_lossless,
                MediaMetadataInfo.formatBytes(safeTarget)
            )
        } else null

        val longest = max(sourceWidthPx ?: 0, sourceHeightPx ?: 0)
        val capDim = requestedMaxDimensionPx?.let { req ->
            if (longest > 0) min(longest, req) else req
        }

        return ImageTargetPlan(
            alreadyFits = alreadyFits,
            targetBytes = safeTarget,
            outputFormat = outputFormat,
            initialMaxDimensionPx = capDim,
            initialQuality = 95,
            minQualityFloor = 40,
            dimensionStepFactor = 0.85f,
            warningMessage = warning
        )
    }
}
