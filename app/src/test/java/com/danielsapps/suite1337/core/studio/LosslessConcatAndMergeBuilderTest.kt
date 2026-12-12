package com.danielsapps.suite1337.core.studio

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioStreamInfo
import com.danielsapps.suite1337.core.media.ContainerCodecCompatibilityGuard
import com.danielsapps.suite1337.core.media.ContainerFormat
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.MediaSizeEstimator
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.VideoStreamInfo
import com.danielsapps.suite1337.core.studio.merge.LosslessConcatMismatchReason
import com.danielsapps.suite1337.core.studio.merge.MergeAspectNormalization
import com.danielsapps.suite1337.core.studio.merge.MergeClipSpec
import com.danielsapps.suite1337.core.studio.merge.MergePlanInput
import com.danielsapps.suite1337.core.studio.merge.MergeTransitionType
import com.danielsapps.suite1337.core.studio.merge.MultiClipMergeCommandBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LosslessConcatAndMergeBuilderTest {

    private fun sampleVideoMeta(
        name: String = "clip.mp4",
        codecMime: String = "video/avc",
        codecRaw: String = "h264",
        profileName: String = "High",
        width: Int = 1920,
        height: Int = 1080,
        pixelFormat: String = "yuv420p",
        bitDepth: Int = 8,
        isHdr: Boolean = false,
        audioMime: String = "audio/mp4a-latm",
        audioRaw: String = "aac",
        sampleRate: Int = 48_000,
        channels: Int = 2,
        channelLayout: String = "stereo",
        durationMs: Long = 10_000L,
        fileSizeBytes: Long = 10_000_000L,
        includeAudio: Boolean = true
    ): MediaMetadataInfo = MediaMetadataInfo(
        uri = TestUriSupport.create("file:///storage/emulated/0/Movies/$name"),
        fileName = name,
        fileSizeBytes = fileSizeBytes,
        containerMimeType = "video/mp4",
        containerExtension = "mp4",
        durationMs = durationMs,
        overallBitrateBps = (fileSizeBytes * 8_000L) / durationMs,
        videoStream = VideoStreamInfo(
            codecMime = codecMime,
            codecLabel = codecRaw.uppercase(),
            codecNameRaw = codecRaw,
            width = width,
            height = height,
            rotationDegrees = 0,
            frameRate = 30f,
            bitrateBps = 7_500_000L,
            profile = null,
            profileName = profileName,
            pixelFormat = pixelFormat,
            bitDepth = bitDepth,
            isHdr = isHdr
        ),
        audioStream = if (includeAudio) {
            AudioStreamInfo(
                codecMime = audioMime,
                codecLabel = audioRaw.uppercase(),
                codecNameRaw = audioRaw,
                sampleRateHz = sampleRate,
                channelCount = channels,
                channelLayout = channelLayout,
                bitrateBps = 192_000L
            )
        } else null
    )

    @Test
    fun `evaluateLosslessConcat accepts matching clips and builds concat copy command`() {
        val c1 = sampleVideoMeta("a.mp4")
        val c2 = sampleVideoMeta("b.mp4")
        val report = ContainerCodecCompatibilityGuard.evaluateLosslessConcat(listOf(c1, c2))
        assertTrue(report.canLosslessConcat)
        assertTrue(report.reasons.isEmpty())

        val plan = MultiClipMergeCommandBuilder.build(
            MergePlanInput(
                metas = listOf(c1, c2),
                clipSpecs = listOf(
                    MergeClipSpec(uri = c1.uri, trimStartMs = 1000L, trimEndMs = 8000L),
                    MergeClipSpec(uri = c2.uri)
                ),
                inputPaths = listOf("/tmp/a.mp4", "/tmp/b.mp4"),
                concatListFilePath = "/tmp/list.txt",
                outputPath = "/tmp/out.mp4",
                container = ContainerFormat.MP4
            )
        )
        assertTrue(plan.isLosslessConcat)
        val script = plan.concatScriptContent
        assertNotNull(script)
        assertTrue(script!!.contains("inpoint 1.000"))
        assertTrue(script.contains("outpoint 8.000"))
        assertTrue(plan.ffmpegArgs.contains("-f"))
        assertTrue(plan.ffmpegArgs.contains("concat"))
        assertTrue(plan.ffmpegArgs.contains("-safe"))
        assertTrue(plan.ffmpegArgs.contains("-c"))
        assertTrue(plan.ffmpegArgs.contains("copy"))
        assertEquals(17_000L, plan.estimatedDurationMs)
    }

    @Test
    fun `evaluateLosslessConcat flags every mismatch reason accurately`() {
        val base = sampleVideoMeta("a.mp4")

        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(listOf(base))
                .reasons.contains(LosslessConcatMismatchReason.TOO_FEW_CLIPS)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(listOf(base, base), hasTransition = true)
                .reasons.contains(LosslessConcatMismatchReason.TRANSITION_REQUIRES_ENCODE)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(listOf(base, base), hasGainOrLoudnorm = true)
                .reasons.contains(LosslessConcatMismatchReason.AUDIO_FILTER_OR_GAIN_ACTIVE)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, base),
                videoCodec = VideoCodecOption.H264
            ).reasons.contains(LosslessConcatMismatchReason.CODEC_OR_SCALE_OVERRIDE)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", includeAudio = false))
            ).reasons.contains(LosslessConcatMismatchReason.STREAM_PRESENCE_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", codecMime = "video/hevc", codecRaw = "hevc"))
            ).reasons.contains(LosslessConcatMismatchReason.VIDEO_CODEC_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", profileName = "Main"))
            ).reasons.contains(LosslessConcatMismatchReason.VIDEO_PROFILE_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", width = 1280, height = 720))
            ).reasons.contains(LosslessConcatMismatchReason.VIDEO_RESOLUTION_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", pixelFormat = "yuv420p10le", bitDepth = 10))
            ).reasons.contains(LosslessConcatMismatchReason.VIDEO_PIXEL_FORMAT_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", audioMime = "audio/opus", audioRaw = "opus"))
            ).reasons.contains(LosslessConcatMismatchReason.AUDIO_CODEC_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", sampleRate = 44_100))
            ).reasons.contains(LosslessConcatMismatchReason.AUDIO_LAYOUT_MISMATCH)
        )
        assertTrue(
            ContainerCodecCompatibilityGuard.evaluateLosslessConcat(
                listOf(base, sampleVideoMeta("b.mp4", channels = 6, channelLayout = "5.1"))
            ).reasons.contains(LosslessConcatMismatchReason.AUDIO_LAYOUT_MISMATCH)
        )
    }

    @Test
    fun `normalized crossfade join builds xfade acrossfade blurred pad and loudnorm graph`() {
        val c1 = sampleVideoMeta("a.mp4", width = 1920, height = 1080, durationMs = 10_000L)
        val c2 = sampleVideoMeta("b.mp4", width = 1280, height = 720, durationMs = 8_000L)

        val plan = MultiClipMergeCommandBuilder.build(
            MergePlanInput(
                metas = listOf(c1, c2),
                clipSpecs = listOf(
                    MergeClipSpec(uri = c1.uri, gainDb = 3.0f),
                    MergeClipSpec(uri = c2.uri)
                ),
                inputPaths = listOf("/tmp/a.mp4", "/tmp/b.mp4"),
                concatListFilePath = "/tmp/list.txt",
                outputPath = "/tmp/out.mp4",
                container = ContainerFormat.MP4,
                transitionType = MergeTransitionType.CROSSFADE,
                transitionDurationSec = 1.5f,
                aspectNormalization = MergeAspectNormalization.BLURRED_PAD,
                normalizeLoudness = true,
                targetFps = 30
            )
        )
        assertFalse(plan.isLosslessConcat)
        val filterArgIdx = plan.ffmpegArgs.indexOf("-filter_complex")
        assertTrue(filterArgIdx >= 0)
        val graph = plan.ffmpegArgs[filterArgIdx + 1]
        assertTrue(graph.contains("xfade="))
        assertTrue(graph.contains("acrossfade="))
        assertTrue(graph.contains("boxblur"))
        assertTrue(graph.contains("loudnorm"))
        assertTrue(graph.contains("volume=3.00dB"))
        assertEquals(16_500L, plan.estimatedDurationMs)
    }

    @Test
    fun `MediaSizeEstimator estimateMerge accounts for overlap and lossless copy`() {
        val c1 = sampleVideoMeta("a.mp4", durationMs = 10_000L, fileSizeBytes = 10_000_000L)
        val c2 = sampleVideoMeta("b.mp4", durationMs = 10_000L, fileSizeBytes = 10_000_000L)
        val lossless = MediaSizeEstimator.estimateMerge(
            sources = listOf(c1, c2),
            clipSpecs = emptyList(),
            isLosslessConcat = true,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            targetHeightPx = null,
            targetFps = null,
            transitionType = MergeTransitionType.CUT,
            transitionDurationSec = 0f
        )
        assertEquals(20_000L, lossless.keptDurationMs)
        assertEquals((20_000_000L * 1.005).toLong(), lossless.estimatedBytes)

        val xfade = MediaSizeEstimator.estimateMerge(
            sources = listOf(c1, c2),
            clipSpecs = emptyList(),
            isLosslessConcat = false,
            videoCodec = VideoCodecOption.H264,
            audioCodec = AudioCodecOption.AAC,
            targetHeightPx = 1080,
            targetFps = 30,
            transitionType = MergeTransitionType.CROSSFADE,
            transitionDurationSec = 2.0f
        )
        assertEquals(18_000L, xfade.keptDurationMs)
        assertTrue(xfade.estimatedBytes > 0L)
    }
}
