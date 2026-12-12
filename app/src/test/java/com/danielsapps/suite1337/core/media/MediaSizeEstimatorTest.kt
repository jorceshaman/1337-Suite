package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.studio.merge.MergeClipSpec
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import com.danielsapps.suite1337.core.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSizeEstimatorTest {

    private fun sample1080pVideo(
        durationMs: Long = 60_000L,
        fileSizeBytes: Long = 60L * 1024L * 1024L,
        videoBitrateBps: Long = 7_500_000L,
        audioBitrateBps: Long = 192_000L
    ): MediaMetadataInfo {
        val video = VideoStreamInfo(
            codecMime = "video/avc",
            codecLabel = "H.264",
            width = 1920,
            height = 1080,
            rotationDegrees = 0,
            frameRate = 30f,
            bitrateBps = videoBitrateBps,
            profile = null,
            isHdr = false
        )
        val audio = AudioStreamInfo(
            codecMime = "audio/mp4a-latm",
            codecLabel = "AAC",
            sampleRateHz = 48_000,
            channelCount = 2,
            bitrateBps = audioBitrateBps
        )
        return MediaMetadataInfo(
            uri = TestUriSupport.create("content://media/video/demo.mp4"),
            fileName = "demo.mp4",
            fileSizeBytes = fileSizeBytes,
            containerMimeType = "video/mp4",
            containerExtension = "mp4",
            durationMs = durationMs,
            overallBitrateBps = videoBitrateBps + audioBitrateBps,
            videoStream = video,
            audioStream = audio,
            audioStreams = listOf(audio)
        )
    }

    @Test
    fun codecMultipliersFollowExpectedHierarchy() {
        val source = sample1080pVideo()
        val base = MediaSizeEstimateRequest(
            source = source,
            videoCrf = 23,
            audioCodec = AudioCodecOption.MUTE
        )
        val h264 = MediaSizeEstimator.estimate(base.copy(videoCodec = VideoCodecOption.H264)).estimatedBytes
        val vp9 = MediaSizeEstimator.estimate(base.copy(videoCodec = VideoCodecOption.VP9)).estimatedBytes
        val h265 = MediaSizeEstimator.estimate(base.copy(videoCodec = VideoCodecOption.HEVC)).estimatedBytes
        val av1 = MediaSizeEstimator.estimate(base.copy(videoCodec = VideoCodecOption.AV1)).estimatedBytes

        // Verify exact ratios: VP9 = 0.72x, HEVC = 0.68x, AV1 = 0.58x of H.264
        assertEquals(0.72, vp9.toDouble() / h264.toDouble(), 0.02)
        assertEquals(0.68, h265.toDouble() / h264.toDouble(), 0.02)
        assertEquals(0.58, av1.toDouble() / h264.toDouble(), 0.02)
    }

    @Test
    fun explicitBitrateAppliesContainerOverhead() {
        val source = sample1080pVideo(durationMs = 10_000L)
        val result = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                videoCodec = VideoCodecOption.H264,
                explicitVideoBitrateBps = 4_000_000,
                audioCodec = AudioCodecOption.AAC,
                audioBitrateKbps = 128
            )
        )
        // Video: 4,000,000 * 10 / 8 = 5,000,000 B
        // Audio: 128,000 * 10 / 8 = 160,000 B
        // Total with 1.04x mux overhead = 5,366,400 B
        val expected = ((5_000_000.0 + 160_000.0) * 1.04).toLong()
        assertEquals(expected, result.estimatedBytes)
    }

    @Test
    fun multiCutKeptSegmentsScaleEstimateProportionally() {
        val source = sample1080pVideo(durationMs = 60_000L)
        val full = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                keptSegments = listOf(TimeRangeMs(0L, 60_000L))
            )
        )
        val half = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                keptSegments = listOf(TimeRangeMs(0L, 15_000L), TimeRangeMs(45_000L, 60_000L))
            )
        )
        assertEquals(30_000L, half.keptDurationMs)
        assertEquals(0.5, half.estimatedBytes.toDouble() / full.estimatedBytes.toDouble(), 0.03)
    }

    @Test
    fun boomerangModeDoublesDurationAndSize() {
        val source = sample1080pVideo(durationMs = 20_000L)
        val normal = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                videoCodec = VideoCodecOption.H264,
                reverseMode = ReverseMode.NONE
            )
        )
        val boomerang = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                videoCodec = VideoCodecOption.H264,
                reverseMode = ReverseMode.BOOMERANG
            )
        )
        assertEquals(normal.keptDurationMs * 2L, boomerang.keptDurationMs)
        assertEquals(2.0, boomerang.estimatedBytes.toDouble() / normal.estimatedBytes.toDouble(), 0.02)
    }

    @Test
    fun extractAudioOnlyProducesLargeSavingsBadge() {
        val source = sample1080pVideo(durationMs = 60_000L, fileSizeBytes = 60L * 1024L * 1024L)
        val audioOnly = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                extractAudioOnly = true,
                container = ContainerFormat.M4A,
                audioCodec = AudioCodecOption.AAC,
                audioBitrateKbps = 192
            )
        )
        assertEquals(SavingsBadgeTone.SAVINGS, audioOnly.badgeTone)
        assertTrue((audioOnly.percentSaved ?: 0) >= 90)
        assertTrue(audioOnly.estimatedBytes < 2L * 1024L * 1024L)
    }

    @Test
    fun targetSizeModeRespectsTargetBudget() {
        val source = sample1080pVideo(durationMs = 60_000L, fileSizeBytes = 60L * 1024L * 1024L)
        val targetBytes = 10L * 1024L * 1024L
        val result = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                videoCodec = VideoCodecOption.HEVC,
                targetSizeBytes = targetBytes
            )
        )
        assertTrue(result.estimatedBytes <= targetBytes)
        assertEquals(SavingsBadgeTone.SAVINGS, result.badgeTone)
    }

    @Test
    fun slideshowEstimatorScalesWithPhotoCountAndResolution() {
        val small = MediaSizeEstimator.estimateSlideshowBytes(
            imageCount = 5,
            slideDurationMs = 3_000L,
            targetHeightPx = 720,
            hasAudio = false
        )
        val large = MediaSizeEstimator.estimateSlideshowBytes(
            imageCount = 20,
            slideDurationMs = 3_000L,
            targetHeightPx = 1080,
            hasAudio = true
        )
        assertEquals(15_000L, small.keptDurationMs)
        assertEquals(60_000L, large.keptDurationMs)
        assertTrue(large.estimatedBytes > small.estimatedBytes * 4L)
    }

    @Test
    fun streamCopyUsesProbedBitratesAndFallsBackToOverallOrFileSize() {
        val probed = sample1080pVideo(
            durationMs = 10_000L,
            fileSizeBytes = 10_000_000L,
            videoBitrateBps = 4_000_000L,
            audioBitrateBps = 200_000L
        )
        val exact = MediaSizeEstimator.estimate(MediaSizeEstimateRequest(source = probed))
        // (4,000,000 + 200,000) * 10 / 8 * 1.04 = 5,460,000
        assertEquals(((4_200_000.0 * 10.0) / 8.0 * 1.04).toLong(), exact.estimatedBytes)

        // Missing stream bitrates -> overall bitrate subtraction (video = overall - audio)
        val noStreamBps = probed.copy(
            overallBitrateBps = 3_200_000L,
            videoStream = probed.videoStream!!.copy(bitrateBps = null),
            audioStream = probed.audioStream!!.copy(bitrateBps = null)
        )
        val derived = MediaSizeEstimator.estimate(MediaSizeEstimateRequest(source = noStreamBps))
        // video = 3,200,000 - 128,000 = 3,072,000 bps; audio fallback = 160,000 bps
        val expectedDerived = (((3_072_000.0 + 160_000.0) * 10.0) / 8.0 * 1.04).toLong()
        assertEquals(expectedDerived, derived.estimatedBytes)

        // Missing all bitrates -> fileSize * 0.88 * keptFraction (video) + 160 kbps audio
        val noBitrates = probed.copy(
            overallBitrateBps = null,
            fileSizeBytes = 10_000_000L,
            videoStream = probed.videoStream.copy(bitrateBps = null),
            audioStream = probed.audioStream.copy(bitrateBps = null)
        )
        val halfFileSize = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = noBitrates,
                keptSegments = listOf(TimeRangeMs(0L, 5_000L))
            )
        )
        val expectedHalfVideo = 10_000_000.0 * 0.88 * 0.5
        val expectedHalfAudio = (160_000.0 * 5.0) / 8.0
        assertEquals(((expectedHalfVideo + expectedHalfAudio) * 1.04).toLong(), halfFileSize.estimatedBytes)

        // Audio-only missing all bitrates -> fileSize * keptFraction * 1.02
        val audioOnlyNoBps = noBitrates.copy(videoStream = null, audioStreams = listOf(noBitrates.audioStream!!))
        val audioFallback = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = audioOnlyNoBps,
                extractAudioOnly = true,
                container = ContainerFormat.M4A,
                keptSegments = listOf(TimeRangeMs(0L, 5_000L))
            )
        )
        assertEquals((10_000_000.0 * 0.5 * 1.02).toLong(), audioFallback.estimatedBytes)
    }

    @Test
    fun speedReverseAndAudioTempoDisqualifyStreamCopy() {
        val highBitrateSource = sample1080pVideo(
            durationMs = 10_000L,
            videoBitrateBps = 25_000_000L,
            audioBitrateBps = 320_000L
        )
        val copyEstimate = MediaSizeEstimator.estimate(MediaSizeEstimateRequest(source = highBitrateSource))
        val speedEstimate = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(source = highBitrateSource, speedFactor = 2.0f)
        )
        val reverseEstimate = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(source = highBitrateSource, reverseMode = ReverseMode.REVERSE)
        )
        assertEquals(UiText.StringResource(R.string.size_est_video_copy), (copyEstimate.breakdownLabel as UiText.StringResource).args[0])
        assertTrue(speedEstimate.breakdownLabel != copyEstimate.breakdownLabel)
        assertTrue(reverseEstimate.breakdownLabel != copyEstimate.breakdownLabel)
        // Re-encoding 1080p30 at CRF23 is far lower than 25 Mbps stream-copy
        assertTrue(speedEstimate.estimatedBytes < copyEstimate.estimatedBytes / 2L)
        assertTrue(reverseEstimate.estimatedBytes < copyEstimate.estimatedBytes / 2L)

        val audioOnlyTempo = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = highBitrateSource,
                extractAudioOnly = true,
                container = ContainerFormat.M4A,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                audioTempo = 1.5f
            )
        )
        assertTrue(audioOnlyTempo.breakdownLabel != UiText.StringResource(R.string.size_est_breakdown_audio_copy))
    }

    @Test
    fun audioOnlyOverheadAndLosslessCodecsFollowExpectedFormulas() {
        val source = sample1080pVideo(durationMs = 10_000L)
        val pcm16 = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                extractAudioOnly = true,
                container = ContainerFormat.WAV,
                audioCodec = AudioCodecOption.PCM_16,
                audioSampleRateHz = 48_000
            )
        ).estimatedBytes
        val pcm24 = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                extractAudioOnly = true,
                container = ContainerFormat.WAV,
                audioCodec = AudioCodecOption.PCM_24,
                audioSampleRateHz = 48_000
            )
        ).estimatedBytes
        val flac = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                extractAudioOnly = true,
                container = ContainerFormat.FLAC,
                audioCodec = AudioCodecOption.FLAC,
                audioSampleRateHz = 48_000
            )
        ).estimatedBytes
        val alac = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                extractAudioOnly = true,
                container = ContainerFormat.M4A,
                audioCodec = AudioCodecOption.ALAC,
                audioSampleRateHz = 48_000
            )
        ).estimatedBytes

        val basePcm16Bps = 48_000.0 * 2.0 * 16.0
        val expectedPcm16 = (((basePcm16Bps * 10.0) / 8.0) * 1.02).toLong()
        val expectedPcm24 = ((((48_000.0 * 2.0 * 24.0) * 10.0) / 8.0) * 1.02).toLong()
        val expectedFlac = ((((basePcm16Bps * 0.58) * 10.0) / 8.0) * 1.02).toLong()
        val expectedAlac = ((((basePcm16Bps * 0.62) * 10.0) / 8.0) * 1.02).toLong()
        assertEquals(expectedPcm16, pcm16)
        assertEquals(expectedPcm24, pcm24)
        assertEquals(expectedFlac, flac)
        assertEquals(expectedAlac, alac)
    }

    @Test
    fun animatedGifAndWebpFollowPixelRateAndDurationScaling() {
        val source = sample1080pVideo(durationMs = 4_000L)
        val gif = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                container = ContainerFormat.GIF,
                animatedFps = 15,
                animatedWidthPx = 480
            )
        ).estimatedBytes
        val webp = MediaSizeEstimator.estimate(
            MediaSizeEstimateRequest(
                source = source,
                container = ContainerFormat.WEBP,
                animatedFps = 15,
                animatedWidthPx = 480
            )
        ).estimatedBytes
        assertEquals(0.075 / 0.16, webp.toDouble() / gif.toDouble(), 0.01)
    }

    @Test
    fun estimateMergeAppliesLosslessOverheadAndXfadeDurationOverlap() {
        val a = sample1080pVideo(durationMs = 10_000L, fileSizeBytes = 10_000_000L)
        val b = sample1080pVideo(durationMs = 10_000L, fileSizeBytes = 6_000_000L)
        val specs = listOf(MergeClipSpec(uri = a.uri), MergeClipSpec(uri = b.uri))

        val lossless = MediaSizeEstimator.estimateMerge(
            sources = listOf(a, b),
            clipSpecs = specs,
            isLosslessConcat = true,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            targetHeightPx = null,
            targetFps = null,
            transitionType = MergeTransitionType.CUT,
            transitionDurationSec = 1.0f
        )
        assertEquals(20_000L, lossless.keptDurationMs)
        assertEquals((16_000_000.0 * 1.005).toLong(), lossless.estimatedBytes)

        val xfade = MediaSizeEstimator.estimateMerge(
            sources = listOf(a, b),
            clipSpecs = specs,
            isLosslessConcat = false,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            targetHeightPx = 1080,
            targetFps = 30,
            transitionType = MergeTransitionType.CROSSFADE,
            transitionDurationSec = 2.0f
        )
        assertEquals(18_000L, xfade.keptDurationMs)
    }

    @Test
    fun scaleProbedImageBytesHandlesBmpExactAndAreaRatioFormatFactors() {
        assertEquals(
            1000L * 500L * 4L + 54L,
            MediaSizeEstimator.scaleProbedImageBytes(0, 500, 250, 1000, 500, ImageOutputFormat.BMP)
        )
        val avif = MediaSizeEstimator.scaleProbedImageBytes(50_000, 500, 500, 1000, 1000, ImageOutputFormat.AVIF)
        val jxl = MediaSizeEstimator.scaleProbedImageBytes(50_000, 500, 500, 1000, 1000, ImageOutputFormat.JXL)
        val heic = MediaSizeEstimator.scaleProbedImageBytes(50_000, 500, 500, 1000, 1000, ImageOutputFormat.HEIC)
        val jpeg = MediaSizeEstimator.scaleProbedImageBytes(50_000, 500, 500, 1000, 1000, ImageOutputFormat.JPEG)
        val tiff = MediaSizeEstimator.scaleProbedImageBytes(50_000, 500, 500, 1000, 1000, ImageOutputFormat.TIFF)
        assertTrue(avif < jxl && jxl < heic && heic < jpeg && jpeg < tiff)
        assertEquals(0.72, avif.toDouble() / jpeg.toDouble(), 0.01)
        assertEquals(1.45, tiff.toDouble() / jpeg.toDouble(), 0.01)
    }
}
