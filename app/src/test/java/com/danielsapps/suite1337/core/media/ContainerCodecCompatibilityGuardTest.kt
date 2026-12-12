package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.player.DeviceCodecCapabilityChecker
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContainerCodecCompatibilityGuardTest {

    private val modernHwCapabilities = EncoderCapabilitySnapshot(
        supportedEncoderMimes = setOf(
            "video/avc",
            "video/hevc",
            "video/av01",
            "video/x-vnd.on2.vp9",
            "audio/mp4a-latm",
            "audio/opus"
        ),
        hardwareEncoderMimes = setOf(
            "video/avc",
            "video/hevc",
            "audio/mp4a-latm"
        ),
        tenBitEncoderMimes = setOf("video/hevc", "video/av01"),
        sdkInt = 35
    )

    private fun sampleMetadata(
        ext: String = "mkv",
        videoMime: String? = "video/hevc",
        videoCodecLabel: String = "HEVC",
        isHdr: Boolean = false,
        bitDepth: Int = 8,
        audioMime: String? = "audio/mp4a-latm",
        audioCodecLabel: String = "AAC",
        audioRaw: String? = null,
        subtitles: List<SubtitleTrackInfo> = emptyList()
    ): MediaMetadataInfo {
        val video = videoMime?.let {
            VideoStreamInfo(
                codecMime = it,
                codecLabel = videoCodecLabel,
                width = 1920,
                height = 1080,
                rotationDegrees = 0,
                frameRate = 30f,
                bitrateBps = 5_000_000L,
                profile = null,
                isHdr = isHdr,
                bitDepth = bitDepth
            )
        }
        val audio = audioMime?.let {
            AudioStreamInfo(
                codecMime = it,
                codecLabel = audioCodecLabel,
                sampleRateHz = 48_000,
                channelCount = 2,
                bitrateBps = 192_000L,
                codecNameRaw = audioRaw
            )
        }
        return MediaMetadataInfo(
            uri = TestUriSupport.create("content://media/video/sample.$ext"),
            fileName = "sample.$ext",
            fileSizeBytes = 50L * 1024L * 1024L,
            containerMimeType = "video/x-matroska",
            containerExtension = ext,
            durationMs = 60_000L,
            overallBitrateBps = 6_000_000L,
            videoStream = video,
            audioStream = audio,
            audioStreams = listOfNotNull(audio),
            subtitleTracks = subtitles
        )
    }

    @Test
    fun mp4RejectsDtsTrueHdPcmAndVorbisWithQuickFixChips() {
        val incompatibleAudios = listOf(
            Triple("audio/vnd.dts", "DTS", "dts"),
            Triple("audio/true-hd", "TrueHD", "truehd"),
            Triple("audio/raw", "PCM", "pcm_s16le"),
            Triple("audio/vorbis", "Vorbis", "vorbis")
        )

        incompatibleAudios.forEach { (mime, label, raw) ->
            val source = sampleMetadata(audioMime = mime, audioCodecLabel = label, audioRaw = raw)
            val report = ContainerCodecCompatibilityGuard.evaluate(
                input = StudioCompatibilityInput(
                    container = ContainerFormat.MP4,
                    videoCodec = VideoCodecOption.MATCH_SOURCE,
                    audioCodec = AudioCodecOption.MATCH_SOURCE,
                    extractAudioOnly = false,
                    hasCoverImageToVideo = false,
                    hdrToSdrToneMap = false,
                    subtitleAction = StudioSubtitleAction.STRIP,
                    hasExternalSubtitle = false
                ),
                source = source,
                capabilities = modernHwCapabilities
            )

            assertTrue("Expected MP4 to block $label audio", report.isExportBlocked)
            val fixes = report.blockingIssues.flatMap { it.quickFixes }
            assertTrue(fixes.any { it == CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV) })
            assertTrue(fixes.any { it == CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.AAC) })
            assertTrue(fixes.any { it == CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.OPUS) })
        }
    }

    @Test
    fun mp4BlocksAssAndPgsSubtitlesAndOffersMkvOrBurnIn() {
        val assSource = sampleMetadata(
            subtitles = listOf(
                SubtitleTrackInfo(
                    trackIndex = 0,
                    mimeType = "text/x-ssa",
                    language = "eng",
                    codecNameRaw = "ass",
                    isBitmapSubtitle = false
                )
            )
        )
        val pgsSource = sampleMetadata(
            subtitles = listOf(
                SubtitleTrackInfo(
                    trackIndex = 0,
                    mimeType = "application/pgs",
                    language = "eng",
                    codecNameRaw = "hdmv_pgs_subtitle",
                    isBitmapSubtitle = true
                )
            )
        )

        listOf(assSource, pgsSource).forEach { src ->
            val report = ContainerCodecCompatibilityGuard.evaluate(
                input = StudioCompatibilityInput(
                    container = ContainerFormat.MP4,
                    videoCodec = VideoCodecOption.MATCH_SOURCE,
                    audioCodec = AudioCodecOption.MATCH_SOURCE,
                    extractAudioOnly = false,
                    hasCoverImageToVideo = false,
                    hdrToSdrToneMap = false,
                    subtitleAction = StudioSubtitleAction.COPY_SOFT,
                    hasExternalSubtitle = false
                ),
                source = src,
                capabilities = modernHwCapabilities
            )

            assertTrue(report.isExportBlocked)
            val fixes = report.blockingIssues.flatMap { it.quickFixes }
            assertTrue(fixes.any { it == CompatibilityQuickFix.SwitchContainer(ContainerFormat.MKV) })
            assertTrue(fixes.any { it == CompatibilityQuickFix.BurnInSubtitles })
            assertTrue(fixes.any { it == CompatibilityQuickFix.StripSubtitles })
        }
    }

    @Test
    fun mkvAcceptsDtsAndPgsAndRoutesToFfmpegGpl() {
        val source = sampleMetadata(
            audioMime = "audio/vnd.dts",
            audioCodecLabel = "DTS",
            audioRaw = "dts",
            subtitles = listOf(
                SubtitleTrackInfo(
                    trackIndex = 0,
                    mimeType = "application/pgs",
                    language = "eng",
                    codecNameRaw = "hdmv_pgs_subtitle",
                    isBitmapSubtitle = true
                )
            )
        )
        val report = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MKV,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MATCH_SOURCE,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.COPY_SOFT,
                hasExternalSubtitle = false
            ),
            source = source,
            capabilities = modernHwCapabilities
        )

        assertFalse("MKV must universally allow DTS + PGS", report.isExportBlocked)
        assertEquals(ExportEngineTarget.FFMPEG_GPL, report.routing.target)
    }

    @Test
    fun webmBlocksH264AndAacButAcceptsVp9AndOpus() {
        val source = sampleMetadata(videoMime = "video/avc", videoCodecLabel = "H.264")
        val blocked = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.WEBM,
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = source,
            capabilities = modernHwCapabilities
        )
        assertTrue(blocked.isExportBlocked)
        assertEquals(2, blocked.blockingIssues.size)

        val valid = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.WEBM,
                videoCodec = VideoCodecOption.VP9,
                audioCodec = AudioCodecOption.OPUS,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = source,
            capabilities = modernHwCapabilities
        )
        assertFalse(valid.isExportBlocked)
    }

    @Test
    fun hdrSourceFlagsToneMapWhenTargeting8BitH264OrGif() {
        val hdrSource = sampleMetadata(
            videoMime = "video/hevc",
            videoCodecLabel = "HEVC",
            isHdr = true,
            bitDepth = 10
        )

        val h264Report = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = hdrSource,
            capabilities = modernHwCapabilities
        )
        assertTrue(
            h264Report.issues.any { issue ->
                issue.quickFixes.any { it == CompatibilityQuickFix.EnableHdrToSdrToneMap }
            }
        )

        val gifReport = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.GIF,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.MUTE,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = hdrSource,
            capabilities = modernHwCapabilities
        )
        assertTrue(gifReport.isExportBlocked)
        assertTrue(
            gifReport.blockingIssues.flatMap { it.quickFixes }
                .contains(CompatibilityQuickFix.EnableHdrToSdrToneMap)
        )
    }

    @Test
    fun routingSelectsMedia3HardwareForStandardMp4AndFfmpegForComplexFilters() {
        val source = sampleMetadata(ext = "mp4", videoMime = "video/avc", videoCodecLabel = "H.264")
        val hwReport = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false,
                hasComplexFfmpegFilters = false
            ),
            source = source,
            capabilities = modernHwCapabilities
        )
        assertFalse(hwReport.isExportBlocked)
        assertEquals(ExportEngineTarget.MEDIA3_HARDWARE, hwReport.routing.target)

        val filterReport = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.H264,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false,
                hasComplexFfmpegFilters = true
            ),
            source = source,
            capabilities = modernHwCapabilities
        )
        assertEquals(ExportEngineTarget.FFMPEG_GPL, filterReport.routing.target)
    }

    @Test
    fun apvRequiresAndroid16HardwareEncoder() {
        val source = sampleMetadata(ext = "mp4", videoMime = "video/hevc", videoCodecLabel = "HEVC")
        val olderDevice = modernHwCapabilities.copy(sdkInt = 35)
        val blocked = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.APV,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = source,
            capabilities = olderDevice
        )
        assertTrue(blocked.isExportBlocked)

        val android16 = modernHwCapabilities.copy(
            sdkInt = 36,
            supportedEncoderMimes = modernHwCapabilities.supportedEncoderMimes + DeviceCodecCapabilityChecker.MIME_APV,
            hardwareEncoderMimes = modernHwCapabilities.hardwareEncoderMimes + DeviceCodecCapabilityChecker.MIME_APV
        )
        val allowed = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.MP4,
                videoCodec = VideoCodecOption.APV,
                audioCodec = AudioCodecOption.AAC,
                extractAudioOnly = false,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = source,
            capabilities = android16
        )
        assertFalse(allowed.isExportBlocked)
    }

    @Test
    fun audioContainersEnforceCompatibleCodecs() {
        val audioSource = sampleMetadata(
            ext = "flac",
            videoMime = null,
            audioMime = "audio/flac",
            audioCodecLabel = "FLAC",
            audioRaw = "flac"
        )

        val wavBlocked = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.WAV,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.OPUS,
                extractAudioOnly = true,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = audioSource,
            capabilities = modernHwCapabilities
        )
        assertTrue(wavBlocked.isExportBlocked)
        assertTrue(
            wavBlocked.blockingIssues.flatMap { it.quickFixes }
                .contains(CompatibilityQuickFix.SwitchAudioCodec(AudioCodecOption.PCM_16))
        )

        val m4aFlacAllowed = ContainerCodecCompatibilityGuard.evaluate(
            input = StudioCompatibilityInput(
                container = ContainerFormat.M4A,
                videoCodec = VideoCodecOption.MATCH_SOURCE,
                audioCodec = AudioCodecOption.FLAC,
                extractAudioOnly = true,
                hasCoverImageToVideo = false,
                hdrToSdrToneMap = false,
                subtitleAction = StudioSubtitleAction.STRIP,
                hasExternalSubtitle = false
            ),
            source = audioSource,
            capabilities = modernHwCapabilities
        )
        assertFalse(m4aFlacAllowed.isExportBlocked)
    }
}
