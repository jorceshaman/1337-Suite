package com.danielsapps.suite1337.core.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.settings.labelRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SavingsBadgeTone {
    SAVINGS,
    NEUTRAL,
    LARGER
}

data class EstimatedSizeResult(
    val originalBytes: Long?,
    val estimatedBytes: Long,
    val deltaBytes: Long?,
    val percentSaved: Int?,
    val badgeTone: SavingsBadgeTone,
    val keptDurationMs: Long,
    val breakdownLabel: UiText
) {
    val badgeLabel: UiText
        get() {
            val pct = percentSaved ?: return UiText.StringResource(
                R.string.size_est_badge_approx,
                MediaMetadataInfo.formatBytes(estimatedBytes)
            )
            return when {
                pct >= 2 -> UiText.StringResource(R.string.size_est_badge_smaller, pct)
                pct <= -2 -> UiText.StringResource(R.string.size_est_badge_larger, abs(pct))
                else -> UiText.StringResource(R.string.size_est_badge_same)
            }
        }
}

data class MediaSizeEstimateRequest(
    val source: MediaMetadataInfo?,
    val keptSegments: List<TimeRangeMs> = emptyList(),
    val extractAudioOnly: Boolean = false,
    val hasCoverImageToVideo: Boolean = false,
    val container: ContainerFormat = ContainerFormat.MP4,
    val videoCodec: VideoCodecOption = VideoCodecOption.MATCH_SOURCE,
    val audioCodec: AudioCodecOption = AudioCodecOption.MATCH_SOURCE,
    val videoCrf: Int = 23,
    val explicitVideoBitrateBps: Int? = null,
    val targetHeightPx: Int? = null,
    val targetFps: Int? = null,
    val audioBitrateKbps: Int = 192,
    val audioSampleRateHz: Int? = null,
    val speedFactor: Float = 1.0f,
    val audioTempo: Float = 1.0f,
    val reverseMode: ReverseMode = ReverseMode.NONE,
    val targetSizeBytes: Long? = null,
    val lockResolution: Boolean = false,
    val hasVisualFilters: Boolean = false,
    val hasAudioFilters: Boolean = false,
    // GIF / Animated WebP parameters
    val animatedFps: Int = 15,
    val animatedWidthPx: Int = 480
)

/**
 * Dynamic real-time file size & percent-saved estimator shared across all Media Studio tools
 * (Manual mode, Target Size mode, Multi-Cut ripple timeline, Audio-only extraction, GIF/WebP,
 * Slideshow, and debounced Photo probes).
 */
object MediaSizeEstimator {

    private const val CONTAINER_OVERHEAD = 1.04
    private const val AUDIO_ONLY_OVERHEAD = 1.02

    fun estimate(request: MediaSizeEstimateRequest): EstimatedSizeResult {
        val source = request.source
        val totalSourceDurationMs = (source?.durationMs ?: 0L).coerceAtLeast(1_000L)
        val rawKeptDurationMs = computeKeptDurationMs(request.keptSegments, totalSourceDurationMs)
        val isAudioOnly = request.extractAudioOnly || request.container.isAudioOnly || (source?.isAudioOnly == true && !request.hasCoverImageToVideo)
        val effectiveRate = if (isAudioOnly) {
            request.audioTempo.coerceIn(0.5f, 2.0f)
        } else {
            request.speedFactor.coerceIn(0.25f, 4.0f)
        }
        val speedAdjustedMs = (rawKeptDurationMs / effectiveRate).toLong().coerceAtLeast(250L)
        val finalDurationMs = if (!isAudioOnly && request.reverseMode == ReverseMode.BOOMERANG) {
            speedAdjustedMs * 2L
        } else {
            speedAdjustedMs
        }
        val durationSec = finalDurationMs / 1000.0
        val keptFraction = (rawKeptDurationMs.toDouble() / totalSourceDurationMs.toDouble()).coerceIn(0.01, 1.0)
        val originalBytes = source?.fileSizeBytes?.takeIf { it > 0L }

        // Target-size mode delegates to TargetSizeCalculator
        if (request.targetSizeBytes != null && request.targetSizeBytes > 0L) {
            val estimated = if (isAudioOnly) {
                TargetSizeCalculator.calculateAudioPlan(
                    sourceFileSizeBytes = originalBytes,
                    sourceDurationMs = totalSourceDurationMs,
                    selectedStartMs = 0L,
                    selectedEndMs = rawKeptDurationMs,
                    targetMaxBytes = request.targetSizeBytes,
                    hasAudioFiltersOrFormatChange = request.hasAudioFilters || request.audioCodec != AudioCodecOption.MATCH_SOURCE
                ).estimatedOutputBytes
            } else {
                val srcShort = source?.videoStream?.let { minOf(it.displayWidth, it.displayHeight) }
                TargetSizeCalculator.calculateVideoPlan(
                    sourceFileSizeBytes = originalBytes,
                    sourceDurationMs = totalSourceDurationMs,
                    selectedStartMs = 0L,
                    selectedEndMs = rawKeptDurationMs,
                    speedFactor = effectiveRate,
                    sourceShortSidePx = srcShort,
                    targetMaxBytes = request.targetSizeBytes,
                    videoCodec = request.videoCodec,
                    muteAudio = request.audioCodec == AudioCodecOption.MUTE,
                    lockResolution = request.lockResolution,
                    requestedMaxShortSidePx = request.targetHeightPx,
                    hasVisualOrContainerChanges = request.hasVisualFilters || request.videoCodec != VideoCodecOption.MATCH_SOURCE
                ).estimatedOutputBytes
            }
            return buildResult(
                originalBytes = originalBytes,
                estimatedBytes = estimated.coerceAtLeast(1024L),
                keptDurationMs = finalDurationMs,
                breakdown = UiText.StringResource(
                    R.string.size_est_breakdown_target,
                    MediaMetadataInfo.formatBytes(request.targetSizeBytes)
                )
            )
        }

        // Animated GIF / WebP estimation
        if (request.container.isAnimatedImage) {
            val fps = request.animatedFps.coerceIn(5, 30)
            val width = request.animatedWidthPx.coerceIn(160, 1080)
            val height = (width * 9) / 16
            val pixelsPerFrame = width.toDouble() * height.toDouble()
            val bytesPerPixelFrame = if (request.container == ContainerFormat.GIF) 0.16 else 0.075
            val estimated = (pixelsPerFrame * bytesPerPixelFrame * fps * durationSec).toLong().coerceAtLeast(8_192L)
            return buildResult(
                originalBytes = originalBytes,
                estimatedBytes = estimated,
                keptDurationMs = finalDurationMs,
                breakdown = UiText.StringResource(
                    R.string.size_est_breakdown_animated,
                    request.container.extension.uppercase(Locale.US),
                    width,
                    fps
                )
            )
        }

        // Audio bytes calculation
        val audioBytes = estimateAudioBytes(
            request = request,
            source = source,
            durationSec = durationSec,
            keptFraction = keptFraction,
            isAudioOnly = isAudioOnly
        )

        if (isAudioOnly) {
            val totalBytes = (audioBytes * AUDIO_ONLY_OVERHEAD).toLong().coerceAtLeast(2_048L)
            val aLabel: UiText = when {
                isLosslessAudioCopy(request, source, isAudioOnly = true) ->
                    UiText.StringResource(R.string.size_est_breakdown_audio_copy)
                request.audioCodec == AudioCodecOption.FLAC ->
                    UiText.StringResource(R.string.size_est_breakdown_audio_flac)
                request.audioCodec == AudioCodecOption.ALAC ->
                    UiText.StringResource(R.string.size_est_breakdown_audio_alac)
                request.audioCodec == AudioCodecOption.PCM_16 ->
                    UiText.StringResource(R.string.size_est_breakdown_audio_pcm16)
                request.audioCodec == AudioCodecOption.PCM_24 ->
                    UiText.StringResource(R.string.size_est_breakdown_audio_pcm24)
                else -> UiText.StringResource(
                    R.string.size_est_breakdown_audio_bitrate,
                    UiText.StringResource(request.audioCodec.labelRes),
                    request.audioBitrateKbps
                )
            }
            return buildResult(
                originalBytes = originalBytes,
                estimatedBytes = totalBytes,
                keptDurationMs = finalDurationMs,
                breakdown = aLabel
            )
        }

        // Video bytes calculation
        val videoBytes = estimateVideoBytes(
            request = request,
            source = source,
            durationSec = durationSec,
            keptFraction = keptFraction
        )
        val totalBytes = ((videoBytes + audioBytes) * CONTAINER_OVERHEAD).toLong().coerceAtLeast(4_096L)

        val videoDesc: UiText = when {
            request.hasCoverImageToVideo -> UiText.StringResource(
                R.string.size_est_video_cover,
                request.videoCodec.label.substringBefore(" (")
            )
            isLosslessVideoCopy(request) ->
                UiText.StringResource(R.string.size_est_video_copy)
            request.explicitVideoBitrateBps != null -> UiText.StringResource(
                R.string.size_est_video_bitrate,
                MediaMetadataInfo.formatBitrate(request.explicitVideoBitrateBps.toLong())
            )
            else -> UiText.StringResource(
                R.string.size_est_video_quality,
                request.videoCodec.label.substringBefore(" ("),
                request.videoCrf
            )
        }
        val audioDesc: UiText = if (request.audioCodec == AudioCodecOption.MUTE) {
            UiText.StringResource(R.string.size_est_audio_muted)
        } else {
            UiText.StringResource(R.string.size_est_audio_kbps, request.audioBitrateKbps)
        }
        return buildResult(
            originalBytes = originalBytes,
            estimatedBytes = totalBytes,
            keptDurationMs = finalDurationMs,
            breakdown = UiText.StringResource(R.string.size_est_breakdown_video_audio, videoDesc, audioDesc)
        )
    }

    private fun estimateVideoBytes(
        request: MediaSizeEstimateRequest,
        source: MediaMetadataInfo?,
        durationSec: Double,
        keptFraction: Double
    ): Double {
        // Static cover image + audio video is extremely compressible (~350 kbps)
        if (request.hasCoverImageToVideo) {
            return (350_000.0 * durationSec) / 8.0
        }

        val srcVideo = source?.videoStream
        if (isLosslessVideoCopy(request)) {
            val srcVideoBps = srcVideo?.bitrateBps
                ?: source?.overallBitrateBps?.let { total ->
                    val aBps = source.audioStream?.bitrateBps ?: 128_000L
                    (total - aBps).coerceAtLeast(250_000L)
                }
            if (srcVideoBps != null && srcVideoBps > 0L) {
                return (srcVideoBps * durationSec) / 8.0
            }
            if (source?.fileSizeBytes != null) {
                return source.fileSizeBytes * 0.88 * keptFraction
            }
        }

        // Explicit bitrate overrides CRF curve
        if (request.explicitVideoBitrateBps != null && request.explicitVideoBitrateBps > 0) {
            return (request.explicitVideoBitrateBps.toDouble() * durationSec) / 8.0
        }

        val srcW = srcVideo?.displayWidth?.takeIf { it > 0 } ?: 1920
        val srcH = srcVideo?.displayHeight?.takeIf { it > 0 } ?: 1080
        val outH = (request.targetHeightPx?.coerceAtMost(srcH) ?: srcH).coerceAtLeast(16)
        val outW = ((srcW.toDouble() / srcH.toDouble()) * outH).roundToInt().coerceAtLeast(16)
        val outFps = (request.targetFps?.toDouble() ?: srcVideo?.frameRate?.toDouble() ?: 30.0).coerceIn(10.0, 120.0)

        // Baseline H.264 CRF-23 bits-per-pixel-second curve (~4.5 Mbps for 1080p30)
        val pixelsPerSec = outW.toDouble() * outH.toDouble() * outFps
        val h264Crf23Bps = (pixelsPerSec * 0.072).coerceIn(350_000.0, 45_000_000.0)
        val crfFactor = 2.0.pow((23.0 - request.videoCrf.coerceIn(14, 38)) / 6.0)

        // Exact codec multipliers per spec: H.264=1.00x, H.265=0.68x, AV1=0.58x, VP9=0.72x
        val codecMultiplier = when (request.videoCodec) {
            VideoCodecOption.H264 -> 1.00
            VideoCodecOption.HEVC -> 0.68
            VideoCodecOption.AV1 -> 0.58
            VideoCodecOption.VP9 -> 0.72
            VideoCodecOption.VP8 -> 1.05
            VideoCodecOption.APV -> 1.25
            VideoCodecOption.PRORES -> 3.50
            VideoCodecOption.MATCH_SOURCE -> 0.90
        }

        val estimatedVideoBps = (h264Crf23Bps * crfFactor * codecMultiplier).coerceIn(180_000.0, 80_000_000.0)
        return (estimatedVideoBps * durationSec) / 8.0
    }

    private fun estimateAudioBytes(
        request: MediaSizeEstimateRequest,
        source: MediaMetadataInfo?,
        durationSec: Double,
        keptFraction: Double,
        isAudioOnly: Boolean
    ): Double {
        if (request.audioCodec == AudioCodecOption.MUTE) return 0.0
        val srcAudio = source?.audioStream
        val sampleRate = request.audioSampleRateHz ?: srcAudio?.sampleRateHz ?: 48_000
        val channels = (srcAudio?.channelCount ?: 2).coerceIn(1, 8)

        if (isLosslessAudioCopy(request, source, isAudioOnly)) {
            val srcAudioBps = srcAudio?.bitrateBps
                ?: if (isAudioOnly) source?.overallBitrateBps else 160_000L
            if (srcAudioBps != null && srcAudioBps > 0L) {
                return (srcAudioBps * durationSec) / 8.0
            }
            if (isAudioOnly && source?.fileSizeBytes != null) {
                return source.fileSizeBytes * keptFraction
            }
        }

        val audioBps = when (request.audioCodec) {
            AudioCodecOption.PCM_16 -> sampleRate.toDouble() * channels * 16.0
            AudioCodecOption.PCM_24 -> sampleRate.toDouble() * channels * 24.0
            AudioCodecOption.FLAC -> (sampleRate.toDouble() * channels * 16.0) * 0.58
            AudioCodecOption.ALAC -> (sampleRate.toDouble() * channels * 16.0) * 0.62
            AudioCodecOption.MUTE -> 0.0
            else -> request.audioBitrateKbps.coerceIn(32, 640) * 1000.0
        }
        return (audioBps * durationSec) / 8.0
    }

    fun estimateSlideshowBytes(
        imageCount: Int,
        slideDurationMs: Long,
        targetHeightPx: Int,
        hasAudio: Boolean
    ): EstimatedSizeResult {
        val totalMs = (imageCount.coerceAtLeast(1) * slideDurationMs.coerceAtLeast(500L))
        val durationSec = totalMs / 1000.0
        val videoBps = when {
            targetHeightPx >= 1080 -> 3_800_000.0
            targetHeightPx >= 720 -> 2_100_000.0
            else -> 1_100_000.0
        }
        val audioBps = if (hasAudio) 160_000.0 else 0.0
        val estimated = (((videoBps + audioBps) * durationSec) / 8.0 * CONTAINER_OVERHEAD).toLong().coerceAtLeast(16_384L)
        val safeCount = imageCount.coerceAtLeast(1)
        return EstimatedSizeResult(
            originalBytes = null,
            estimatedBytes = estimated,
            deltaBytes = null,
            percentSaved = null,
            badgeTone = SavingsBadgeTone.NEUTRAL,
            keptDurationMs = totalMs,
            breakdownLabel = UiText.PluralResource(
                R.plurals.size_est_slideshow_breakdown,
                safeCount,
                safeCount,
                targetHeightPx,
                MediaMetadataInfo.formatDurationMs(totalMs)
            )
        )
    }

    /**
     * Live photo output-size probe (intended to be called after a 150ms coroutine debounce).
     * Decodes a scaled sample bitmap and encodes into a memory stream to accurately reflect
     * JPEG / WebP / PNG / HEIC / AVIF compression ratios without writing to disk.
     */
    suspend fun probePhotoOutputSize(
        context: Context,
        uri: Uri,
        originalBytes: Long?,
        outputFormat: ImageOutputFormat,
        quality: Int,
        maxDimensionPx: Int?
    ): EstimatedSizeResult = withContext(Dispatchers.IO) {
        var bitmap: Bitmap? = null
        try {
            val source = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                ImageDecoder.createSource(File(uri.path!!))
            } else {
                ImageDecoder.createSource(context.contentResolver, uri)
            }
            var fullW = 0
            var fullH = 0
            var targetW = 0
            var targetH = 0
            var probeW = 0
            var probeH = 0

            bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                fullW = info.size.width.coerceAtLeast(1)
                fullH = info.size.height.coerceAtLeast(1)
                val maxDim = maxDimensionPx?.takeIf { it > 0 } ?: maxOf(fullW, fullH)
                val targetScale = minOf(1f, maxDim.toFloat() / maxOf(fullW, fullH).toFloat())
                targetW = (fullW * targetScale).roundToInt().coerceAtLeast(1)
                targetH = (fullH * targetScale).roundToInt().coerceAtLeast(1)

                // Decode probe capped at 720px longest side for fast (<30ms) memory probe, then scale pixel ratio
                val probeScale = minOf(1f, 720f / maxOf(targetW, targetH).toFloat())
                probeW = (targetW * probeScale).roundToInt().coerceAtLeast(1)
                probeH = (targetH * probeScale).roundToInt().coerceAtLeast(1)
                decoder.setTargetSize(probeW, probeH)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }

            val estimated = estimateCompressedBitmapBytes(
                probeBitmap = bitmap,
                targetWidth = targetW,
                targetHeight = targetH,
                outputFormat = outputFormat,
                quality = quality
            )
            val breakdown = if (outputFormat.supportsQuality) {
                UiText.StringResource(
                    R.string.size_est_photo_quality,
                    UiText.StringResource(outputFormat.labelRes),
                    quality,
                    targetW,
                    targetH
                )
            } else {
                UiText.StringResource(
                    R.string.size_est_photo_lossless,
                    UiText.StringResource(outputFormat.labelRes),
                    targetW,
                    targetH
                )
            }
            buildResult(
                originalBytes = originalBytes,
                estimatedBytes = estimated,
                keptDurationMs = 0L,
                breakdown = breakdown
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            // A newer debounced probe superseded this one: propagate instead of returning a bogus fallback estimate.
            throw ce
        } catch (_: Throwable) {
            val fallback = originalBytes ?: 512 * 1024L
            val breakdown = if (outputFormat.supportsQuality) {
                UiText.StringResource(
                    R.string.size_est_photo_fallback_quality,
                    UiText.StringResource(outputFormat.labelRes),
                    quality
                )
            } else {
                UiText.StringResource(outputFormat.labelRes)
            }
            buildResult(
                originalBytes = originalBytes,
                estimatedBytes = fallback,
                keptDurationMs = 0L,
                breakdown = breakdown
            )
        } finally {
            bitmap?.recycle()
        }
    }

    /**
     * Fast live output-size estimator directly from an in-memory [Bitmap] (used by Layer Photo Studio
     * and Multi-Photo Collage Maker where the preview bitmap is already composited).
     */
    suspend fun probeBitmapOutputSize(
        bitmap: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        originalBytes: Long?,
        outputFormat: ImageOutputFormat,
        quality: Int
    ): EstimatedSizeResult = withContext(Dispatchers.IO) {
        runCatching {
            val estimated = estimateCompressedBitmapBytes(
                probeBitmap = bitmap,
                targetWidth = targetWidth.coerceAtLeast(1),
                targetHeight = targetHeight.coerceAtLeast(1),
                outputFormat = outputFormat,
                quality = quality
            )
            val breakdown = if (outputFormat.supportsQuality) {
                UiText.StringResource(
                    R.string.size_est_photo_quality,
                    UiText.StringResource(outputFormat.labelRes),
                    quality,
                    targetWidth,
                    targetHeight
                )
            } else {
                UiText.StringResource(
                    R.string.size_est_photo_lossless,
                    UiText.StringResource(outputFormat.labelRes),
                    targetWidth,
                    targetHeight
                )
            }
            buildResult(
                originalBytes = originalBytes,
                estimatedBytes = estimated,
                keptDurationMs = 0L,
                breakdown = breakdown
            )
        }.getOrElse {
            buildResult(
                originalBytes = originalBytes,
                estimatedBytes = originalBytes ?: 512 * 1024L,
                keptDurationMs = 0L,
                breakdown = UiText.StringResource(outputFormat.labelRes)
            )
        }
    }

    private fun isLosslessVideoCopy(request: MediaSizeEstimateRequest): Boolean =
        request.videoCodec == VideoCodecOption.MATCH_SOURCE &&
            !request.hasVisualFilters &&
            request.explicitVideoBitrateBps == null &&
            request.targetHeightPx == null &&
            request.targetFps == null &&
            abs(request.speedFactor - 1.0f) <= 0.001f &&
            request.reverseMode == ReverseMode.NONE

    private fun isLosslessAudioCopy(
        request: MediaSizeEstimateRequest,
        source: MediaMetadataInfo?,
        isAudioOnly: Boolean
    ): Boolean {
        val unchangedRate = if (isAudioOnly) {
            abs(request.audioTempo - 1.0f) <= 0.001f
        } else {
            abs(request.speedFactor - 1.0f) <= 0.001f &&
                abs(request.audioTempo - 1.0f) <= 0.001f &&
                request.reverseMode == ReverseMode.NONE
        }
        return request.audioCodec == AudioCodecOption.MATCH_SOURCE &&
            !request.hasAudioFilters &&
            request.audioSampleRateHz == null &&
            source?.isTrackerOrMidi != true &&
            unchangedRate
    }

    internal fun scaleProbedImageBytes(
        probeEncodedBytes: Int,
        probeWidth: Int,
        probeHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        outputFormat: ImageOutputFormat
    ): Long {
        if (outputFormat == ImageOutputFormat.BMP) {
            return (targetWidth.coerceAtLeast(1).toLong() * targetHeight.coerceAtLeast(1).toLong() * 4L + 54L)
                .coerceAtLeast(1024L)
        }
        val probeBytes = probeEncodedBytes.toDouble().coerceAtLeast(512.0)
        val probeArea = (probeWidth.coerceAtLeast(1).toDouble() * probeHeight.coerceAtLeast(1).toDouble())
        val areaRatio = (targetWidth.coerceAtLeast(1).toDouble() * targetHeight.coerceAtLeast(1).toDouble()) / probeArea
        val areaScaled = probeBytes * areaRatio.pow(0.86)
        val formatFactor = when (outputFormat) {
            ImageOutputFormat.HEIC -> 0.85
            ImageOutputFormat.AVIF -> 0.72
            ImageOutputFormat.JXL -> 0.76
            ImageOutputFormat.TIFF -> 1.45
            else -> 1.0
        }
        return (areaScaled * formatFactor).toLong().coerceAtLeast(1024L)
    }

    private fun estimateCompressedBitmapBytes(
        probeBitmap: Bitmap,
        targetWidth: Int,
        targetHeight: Int,
        outputFormat: ImageOutputFormat,
        quality: Int
    ): Long {
        if (outputFormat == ImageOutputFormat.BMP) {
            return scaleProbedImageBytes(
                probeEncodedBytes = 0,
                probeWidth = probeBitmap.width,
                probeHeight = probeBitmap.height,
                targetWidth = targetWidth,
                targetHeight = targetHeight,
                outputFormat = outputFormat
            )
        }
        val baos = ByteArrayOutputStream()
        val compressFmt = when (outputFormat) {
            ImageOutputFormat.PNG, ImageOutputFormat.TIFF -> Bitmap.CompressFormat.PNG
            ImageOutputFormat.WEBP_LOSSLESS ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            ImageOutputFormat.WEBP, ImageOutputFormat.HEIC, ImageOutputFormat.AVIF, ImageOutputFormat.JXL ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
            ImageOutputFormat.JPEG, ImageOutputFormat.BMP -> Bitmap.CompressFormat.JPEG
        }
        val q = if (outputFormat.isLossless) 100 else quality.coerceIn(10, 100)
        probeBitmap.compress(compressFmt, q, baos)
        return scaleProbedImageBytes(
            probeEncodedBytes = baos.size(),
            probeWidth = probeBitmap.width,
            probeHeight = probeBitmap.height,
            targetWidth = targetWidth,
            targetHeight = targetHeight,
            outputFormat = outputFormat
        )
    }

    /**
     * Real-time output duration & byte estimator for the Multi-Clip Video & Audio Merger.
     */
    fun estimateMerge(
        sources: List<MediaMetadataInfo>,
        clipSpecs: List<com.danielsapps.suite1337.core.studio.merge.MergeClipSpec>,
        isLosslessConcat: Boolean,
        videoCodec: VideoCodecOption,
        audioCodec: AudioCodecOption,
        targetHeightPx: Int?,
        targetFps: Int?,
        transitionType: com.danielsapps.suite1337.core.studio.merge.MergeTransitionType,
        transitionDurationSec: Float,
        videoCrf: Int = 21,
        audioBitrateKbps: Int = 192
    ): EstimatedSizeResult {
        if (sources.isEmpty()) {
            return buildResult(
                originalBytes = null,
                estimatedBytes = 0L,
                keptDurationMs = 0L,
                breakdown = UiText.StringResource(R.string.studio_vm_empty_breakdown)
            )
        }
        val effectiveDurationsMs = sources.mapIndexed { idx, meta ->
            val spec = clipSpecs.getOrNull(idx)
            if (spec != null) {
                val (s, e) = spec.effectiveRangeMs(meta.durationMs)
                (e - s).coerceAtLeast(100L)
            } else {
                meta.durationMs.coerceAtLeast(100L)
            }
        }
        val trimmedOriginalBytes = sources.mapIndexedNotNull { idx, meta ->
            val bytes = meta.fileSizeBytes?.takeIf { it > 0L } ?: return@mapIndexedNotNull null
            val fullMs = meta.durationMs.coerceAtLeast(1L)
            val keptMs = effectiveDurationsMs[idx].coerceAtMost(fullMs)
            (bytes * (keptMs.toDouble() / fullMs.toDouble())).toLong()
        }.takeIf { it.isNotEmpty() }?.sum()

        var totalDurationMs = effectiveDurationsMs[0].toDouble()
        for (i in 1 until effectiveDurationsMs.size) {
            val nextMs = effectiveDurationsMs[i].toDouble()
            if (transitionType.usesXfade) {
                val maxSafeSec = kotlin.math.min(totalDurationMs, nextMs) * 0.45 / 1000.0
                val effSec = kotlin.math.min(transitionDurationSec.coerceIn(0.3f, 3.0f).toDouble(), kotlin.math.max(0.05, maxSafeSec))
                totalDurationMs = totalDurationMs + nextMs - effSec * 1000.0
            } else {
                totalDurationMs += nextMs
            }
        }
        val finalDurationMs = totalDurationMs.toLong().coerceAtLeast(200L)
        val durationSec = finalDurationMs / 1000.0

        val hasAnyVideo = sources.any { it.hasVideo }
        if (isLosslessConcat) {
            val rawTotal = trimmedOriginalBytes ?: (((if (hasAnyVideo) 4_000_000.0 else 192_000.0) * durationSec) / 8.0).toLong()
            val est = (rawTotal * 1.005).toLong().coerceAtLeast(4_096L)
            return buildResult(
                originalBytes = trimmedOriginalBytes,
                estimatedBytes = est,
                keptDurationMs = finalDurationMs,
                breakdown = UiText.StringResource(
                    R.string.merge_size_est_lossless_note,
                    MediaMetadataInfo.formatDurationMs(finalDurationMs)
                )
            )
        }

        val audioBps = if (audioCodec == AudioCodecOption.MUTE) 0.0 else audioBitrateKbps.coerceIn(64, 512) * 1000.0
        val videoBps = if (hasAnyVideo) {
            val (outW, outH) = com.danielsapps.suite1337.core.studio.merge.MultiClipMergeCommandBuilder.resolveOutputDimensions(sources, targetHeightPx)
            val outFps = com.danielsapps.suite1337.core.studio.merge.MultiClipMergeCommandBuilder.resolveOutputFps(sources, targetFps)
            val baseH264 = (outW.toDouble() * outH.toDouble() * outFps.toDouble() * 0.072).coerceIn(350_000.0, 45_000_000.0)
            val crfFactor = 2.0.pow((23.0 - videoCrf.coerceIn(16, 36)) / 6.0)
            val mult = when (videoCodec) {
                VideoCodecOption.HEVC -> 0.68
                VideoCodecOption.AV1 -> 0.58
                VideoCodecOption.VP9 -> 0.72
                else -> 1.00
            }
            (baseH264 * crfFactor * mult).coerceIn(180_000.0, 80_000_000.0)
        } else {
            0.0
        }
        val overhead = if (hasAnyVideo) CONTAINER_OVERHEAD else AUDIO_ONLY_OVERHEAD
        val estBytes = (((videoBps + audioBps) * durationSec) / 8.0 * overhead).toLong().coerceAtLeast(4_096L)
        return buildResult(
            originalBytes = trimmedOriginalBytes,
            estimatedBytes = estBytes,
            keptDurationMs = finalDurationMs,
            breakdown = UiText.StringResource(
                R.string.merge_size_est_reencode_note,
                MediaMetadataInfo.formatDurationMs(finalDurationMs)
            )
        )
    }

    private fun computeKeptDurationMs(keptSegments: List<TimeRangeMs>, fallbackTotalMs: Long): Long {
        if (keptSegments.isEmpty()) return fallbackTotalMs
        val sum = keptSegments.sumOf { it.durationMs }
        return if (sum > 0L) sum else fallbackTotalMs
    }

    private fun buildResult(
        originalBytes: Long?,
        estimatedBytes: Long,
        keptDurationMs: Long,
        breakdown: UiText
    ): EstimatedSizeResult {
        val delta = originalBytes?.let { estimatedBytes - it }
        val percentSaved = if (originalBytes != null && originalBytes > 0L) {
            (((originalBytes - estimatedBytes).toDouble() / originalBytes.toDouble()) * 100.0).roundToInt()
        } else {
            null
        }
        val tone = when {
            percentSaved == null -> SavingsBadgeTone.NEUTRAL
            percentSaved >= 5 -> SavingsBadgeTone.SAVINGS
            percentSaved <= -5 -> SavingsBadgeTone.LARGER
            else -> SavingsBadgeTone.NEUTRAL
        }
        return EstimatedSizeResult(
            originalBytes = originalBytes,
            estimatedBytes = estimatedBytes,
            deltaBytes = delta,
            percentSaved = percentSaved,
            badgeTone = tone,
            keptDurationMs = keptDurationMs,
            breakdownLabel = breakdown
        )
    }
}
