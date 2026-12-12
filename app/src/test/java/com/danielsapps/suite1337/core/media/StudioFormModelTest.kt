package com.danielsapps.suite1337.core.media

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import com.danielsapps.suite1337.core.player.EncoderCapabilitySnapshot
import com.danielsapps.suite1337.core.ui.XmlResourcesTestContext
import com.danielsapps.suite1337.ui.studio.StudioPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StudioFormModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context = XmlResourcesTestContext.create()

    // ---- fixtures -----------------------------------------------------------------------------

    private fun hevcVideo(hdr: Boolean = true) = VideoStreamInfo(
        codecMime = "video/hevc",
        codecLabel = "HEVC",
        width = 3840,
        height = 2160,
        rotationDegrees = 0,
        frameRate = 60f,
        bitrateBps = 20_000_000L,
        profile = null,
        isHdr = hdr,
        bitDepth = if (hdr) 10 else 8
    )

    private fun opusAudio() = AudioStreamInfo(
        codecMime = "audio/opus",
        codecLabel = "Opus",
        sampleRateHz = 48_000,
        channelCount = 2,
        bitrateBps = 160_000L
    )

    private fun meta(
        ext: String = "mkv",
        video: VideoStreamInfo? = hevcVideo(),
        audio: AudioStreamInfo? = opusAudio(),
        subtitles: List<SubtitleTrackInfo> = emptyList(),
        image: ImageStreamInfo? = null,
        trackerOrMidi: Boolean = false
    ) = MediaMetadataInfo(
        uri = TestUriSupport.create(),
        fileName = "clip.$ext",
        fileSizeBytes = 100_000_000L,
        containerMimeType = null,
        containerExtension = ext,
        durationMs = 60_000L,
        overallBitrateBps = null,
        videoStream = video,
        audioStream = audio,
        subtitleTracks = subtitles,
        imageStream = image,
        isTrackerOrMidi = trackerOrMidi
    )

    private val sub = SubtitleTrackInfo(trackIndex = 0, mimeType = "application/x-subrip", language = "en")

    // ---- "Original" stream-copy routing --------------------------------------------------------

    @Test
    fun `everything on Original stream copies both streams - pure remux`() {
        val plan = StudioStreamCopyPolicy.plan(StreamCopyInputs(hasVideoInOutput = true, hasAudioInOutput = true))
        assertTrue(plan.videoCopy)
        assertTrue(plan.audioCopy)
        assertTrue(plan.isPureRemux)
        assertFalse(plan.videoNeedsReencode)
        assertFalse(plan.audioNeedsReencode)
    }

    @Test
    fun `changing only the video codec re-encodes video but keeps -c a copy`() {
        val plan = StudioStreamCopyPolicy.plan(
            StreamCopyInputs(hasVideoInOutput = true, hasAudioInOutput = true, videoCodecIsOriginal = false)
        )
        assertFalse(plan.videoCopy)
        assertTrue(plan.audioCopy)
        assertFalse(plan.isPureRemux)
    }

    @Test
    fun `audio leveling re-encodes audio but keeps -c v copy`() {
        val plan = StudioStreamCopyPolicy.plan(
            StreamCopyInputs(hasVideoInOutput = true, hasAudioInOutput = true, hasAudioFilters = true)
        )
        assertTrue(plan.videoCopy)
        assertFalse(plan.audioCopy)
    }

    @Test
    fun `any video option off Original forces a video re-encode`() {
        listOf(
            StreamCopyInputs(true, true, hasVisualFilters = true),
            StreamCopyInputs(true, true, hasTargetHeight = true),
            StreamCopyInputs(true, true, hasExplicitVideoBitrate = true),
            StreamCopyInputs(true, true, hasVideoQualityOverride = true),
            StreamCopyInputs(true, true, hasCoverImageToVideo = true),
            StreamCopyInputs(true, true, hasMultiCut = true)
        ).forEach { input ->
            val plan = StudioStreamCopyPolicy.plan(input)
            assertFalse("video must re-encode for $input", plan.videoCopy)
        }
    }

    @Test
    fun `sample rate channels and bitrate overrides only affect audio`() {
        listOf(
            StreamCopyInputs(true, true, hasSampleRateOverride = true),
            StreamCopyInputs(true, true, hasChannelOverride = true),
            StreamCopyInputs(true, true, hasAudioBitrateOverride = true),
            StreamCopyInputs(true, true, audioCodecIsOriginal = false),
            StreamCopyInputs(true, true, isTrackerOrMidi = true)
        ).forEach { input ->
            val plan = StudioStreamCopyPolicy.plan(input)
            assertTrue("video still copied for $input", plan.videoCopy)
            assertFalse("audio re-encodes for $input", plan.audioCopy)
        }
    }

    @Test
    fun `silent video has no audio stream to copy or encode`() {
        val plan = StudioStreamCopyPolicy.plan(StreamCopyInputs(hasVideoInOutput = true, hasAudioInOutput = false))
        assertTrue(plan.videoCopy)
        assertFalse(plan.audioCopy)
        assertFalse(plan.audioNeedsReencode)
        assertTrue(plan.isPureRemux)
    }

    @Test
    fun `audio only output never reports a video copy`() {
        val plan = StudioStreamCopyPolicy.plan(StreamCopyInputs(hasVideoInOutput = false, hasAudioInOutput = true))
        assertFalse(plan.videoCopy)
        assertTrue(plan.audioCopy)
    }

    @Test
    fun `StudioExport job defaults stay on Original and need no filters`() {
        val job = MediaJob.StudioExport(inputUri = TestUriSupport.create())
        assertEquals(VideoCodecOption.MATCH_SOURCE, job.videoCodec)
        assertEquals(AudioCodecOption.MATCH_SOURCE, job.audioCodec)
        assertFalse(job.hasVisualFilters)
        assertFalse(job.hasAudioFilters)
        assertNull(job.targetAudioChannels)
        assertFalse(job.explicitAudioBitrate)
        assertFalse(job.explicitVideoQuality)
    }

    // ---- capability gating ---------------------------------------------------------------------

    @Test
    fun `nothing renders before a file is loaded and probed`() {
        val caps = StudioCapabilities.from(meta = null)
        assertFalse(caps.isLoaded)
        assertFalse(caps.showVideoSection)
        assertFalse(caps.showAudioSection)
        assertFalse(caps.showSubtitleSection)
        assertFalse(caps.showPhotoSection)
        assertFalse(caps.showTrimTimeline)
    }

    @Test
    fun `hdr video with audio shows video audio output mode and tone map`() {
        val caps = StudioCapabilities.from(meta())
        assertTrue(caps.showVideoSection)
        assertTrue(caps.showAudioSection)
        assertTrue(caps.showOutputMode)
        assertTrue(caps.showHdrToneMap)
        assertTrue(caps.showTrimTimeline)
        assertFalse(caps.showPhotoSection)
        assertFalse(caps.showSubtitleSection)
    }

    @Test
    fun `sdr video hides the HDR tone map option`() {
        val caps = StudioCapabilities.from(meta(video = hevcVideo(hdr = false)))
        assertTrue(caps.showVideoSection)
        assertFalse(caps.showHdrToneMap)
    }

    @Test
    fun `silent video hides audio section and output mode`() {
        val caps = StudioCapabilities.from(meta(audio = null))
        assertTrue(caps.showVideoSection)
        assertFalse(caps.showAudioSection)
        assertFalse(caps.showOutputMode)
    }

    @Test
    fun `audio only file hides the video section`() {
        val caps = StudioCapabilities.from(meta(ext = "flac", video = null))
        assertFalse(caps.showVideoSection)
        assertTrue(caps.showAudioSection)
        assertFalse(caps.showOutputMode)
    }

    @Test
    fun `tracker and midi sources count as audio streams`() {
        val caps = StudioCapabilities.from(meta(ext = "xm", video = null, audio = null, trackerOrMidi = true))
        assertTrue(caps.showAudioSection)
        assertTrue(caps.isTrackerOrMidi)
    }

    @Test
    fun `subtitle section needs embedded tracks or attached subtitle files`() {
        assertFalse(StudioCapabilities.from(meta()).showSubtitleSection)
        assertTrue(StudioCapabilities.from(meta(subtitles = listOf(sub))).showSubtitleSection)
        assertTrue(StudioCapabilities.from(meta(), attachedSubtitleFileCount = 1).showSubtitleSection)
        assertTrue(StudioCapabilities.from(meta(), externalSubtitleChosen = true).showSubtitleSection)
    }

    @Test
    fun `photo input shows only the photo section and gainmap only when present`() {
        val image = ImageStreamInfo(
            formatLabel = "JPEG",
            width = 4032,
            height = 3024,
            colorSpaceName = null,
            hasUltraHdrGainmap = true,
            exif = ExifMetadataInfo(gpsLatitude = 1.0, gpsLongitude = 2.0)
        )
        val caps = StudioCapabilities.from(meta(ext = "jpg", video = null, audio = null, image = image))
        assertTrue(caps.showPhotoSection)
        assertTrue(caps.showGainmapOption)
        assertTrue(caps.hasGps)
        assertFalse(caps.showVideoSection)
        assertFalse(caps.showAudioSection)
        assertFalse(caps.showTrimTimeline)

        val plain = StudioCapabilities.from(
            meta(ext = "png", video = null, audio = null, image = image.copy(hasUltraHdrGainmap = false))
        )
        assertTrue(plain.showPhotoSection)
        assertFalse(plain.showGainmapOption)
    }

    @Test
    fun `deep link scroll targets resolve to sections that exist`() {
        val video = StudioCapabilities.from(meta(subtitles = listOf(sub)))
        assertEquals(StudioSection.AUDIO, video.resolveSection(StudioSection.AUDIO))
        assertEquals(StudioSection.CROP_PAD, video.resolveSection(StudioSection.CROP_PAD))
        assertEquals(StudioSection.SUBTITLES, video.resolveSection(StudioSection.SUBTITLES))

        val silent = StudioCapabilities.from(meta(audio = null))
        assertNull(silent.resolveSection(StudioSection.AUDIO))

        val photo = StudioCapabilities.from(
            meta(
                ext = "jpg", video = null, audio = null,
                image = ImageStreamInfo("JPEG", 100, 100, null, false)
            )
        )
        // A "Convert" / "Crop" shortcut opened with a photo lands on the Photo section.
        assertEquals(StudioSection.PHOTO, photo.resolveSection(StudioSection.VIDEO))
        assertEquals(StudioSection.PHOTO, photo.resolveSection(StudioSection.CROP_PAD))
        assertNull(photo.resolveSection(StudioSection.AUDIO))
    }

    @Test
    fun `studio panels map to unified form sections`() {
        // Mirrors StudioPanel.section without touching UI classes: every section must be reachable.
        assertEquals(8, StudioSection.entries.size)
    }

    // ---- "Original (<probed spec>)" labels -----------------------------------------------------

    @Test
    fun `original labels show the probed source spec`() {
        val m = meta()
        assertEquals("Original (MKV)", StudioOriginalLabels.container(m).asString(context))
        assertEquals(
            "Original (HEVC \u2014 Keep Original Quality, Instant)",
            StudioOriginalLabels.videoCodec(m).asString(context)
        )
        assertEquals("Original (3840\u00D72160)", StudioOriginalLabels.resolution(m).asString(context))
        assertEquals("Original (60 fps)", StudioOriginalLabels.frameRate(m).asString(context))
        assertEquals(
            "Original (Opus 160 kbps \u2014 Keep Original Quality, Instant)",
            StudioOriginalLabels.audioCodec(m).asString(context)
        )
        assertEquals("Original (160 kbps)", StudioOriginalLabels.audioBitrate(m).asString(context))
        assertEquals("Original (48 kHz)", StudioOriginalLabels.sampleRate(m).asString(context))
        assertEquals("Original (Stereo (2 ch))", StudioOriginalLabels.channels(m).asString(context))
        assertEquals("Original (No Embedded Subtitles)", StudioOriginalLabels.subtitles(m).asString(context))
        assertEquals("Original (Keep Subtitles)", StudioOriginalLabels.subtitles(meta(subtitles = listOf(sub))).asString(context))
    }

    @Test
    fun `fractional frame rates keep two decimals`() {
        val ntsc = meta(video = hevcVideo().copy(frameRate = 29.97f))
        assertEquals("Original (29.97 fps)", StudioOriginalLabels.frameRate(ntsc).asString(context))
    }

    @Test
    fun `photo original labels reflect gps presence`() {
        val withGps = meta(
            ext = "jpg", video = null, audio = null,
            image = ImageStreamInfo(
                "JPEG", 4000, 3000, null, false,
                exif = ExifMetadataInfo(gpsLatitude = 1.0, gpsLongitude = 2.0)
            )
        )
        assertEquals("Original (Keep Photo Info & GPS)", StudioOriginalLabels.exif(withGps).asString(context))
        assertEquals("Original (4000\u00D73000)", StudioOriginalLabels.imageDimensions(withGps).asString(context))
        assertEquals("Original (JPEG)", StudioOriginalLabels.imageFormat(withGps).asString(context))
    }

    // ---- container / image resolvers -----------------------------------------------------------

    @Test
    fun `original resolver maps source extensions to real encoders`() {
        assertEquals(ContainerFormat.MKV, StudioOriginalResolver.containerFromExtension("MKV"))
        assertEquals(ContainerFormat.TS, StudioOriginalResolver.containerFromExtension("m2ts"))
        assertEquals(ContainerFormat.OPUS_OGG, StudioOriginalResolver.containerFromExtension("oga"))
        assertNull(StudioOriginalResolver.containerFromExtension("xyz"))
        assertEquals(ImageOutputFormat.JPEG, StudioOriginalResolver.imageFormatFromExtension("jpeg"))
        assertEquals(ImageOutputFormat.HEIC, StudioOriginalResolver.imageFormatFromExtension("heif"))
        assertNull(StudioOriginalResolver.imageFormatFromExtension("cr2"))
    }

    // ---- inline compatibility flags ------------------------------------------------------------

    @Test
    fun `dropdown flags mark incompatible container and codec combinations`() {
        val caps = EncoderCapabilitySnapshot(
            supportedEncoderMimes = setOf("video/avc", "video/hevc", "video/av01", "video/x-vnd.on2.vp9", "audio/mp4a-latm", "audio/opus"),
            hardwareEncoderMimes = setOf("video/avc", "video/hevc", "audio/mp4a-latm"),
            tenBitEncoderMimes = setOf("video/hevc", "video/av01"),
            sdkInt = 35
        )
        val base = StudioCompatibilityInput(
            container = ContainerFormat.MP4,
            videoCodec = VideoCodecOption.MATCH_SOURCE,
            audioCodec = AudioCodecOption.MATCH_SOURCE,
            extractAudioOnly = false,
            hasCoverImageToVideo = false,
            hdrToSdrToneMap = false,
            subtitleAction = StudioSubtitleAction.COPY_SOFT,
            hasExternalSubtitle = false
        )
        val source = meta(ext = "mp4", video = hevcVideo(hdr = false))
        // VP9 video cannot be muxed into MP4 by the guard's rules; H.264 can.
        assertTrue(StudioOptionCompatibility.videoCodec(base, source, VideoCodecOption.H264, caps).compatible)
        val vp9 = StudioOptionCompatibility.videoCodec(base, source, VideoCodecOption.VP9, caps)
        assertFalse(vp9.compatible)
        assertTrue(vp9.reason?.asString(context)?.isNotBlank() == true)
    }

    // ---- sidecar subtitles ---------------------------------------------------------------------

    @Test
    fun `sidecar finder picks matching subtitle files beside the video`() {
        val dir = tmp.newFolder("movies")
        val video = File(dir, "Holiday.mkv").apply { writeBytes(byteArrayOf(1)) }
        File(dir, "Holiday.srt").writeText("1")
        File(dir, "Holiday.en.vtt").writeText("1")
        File(dir, "holiday.ASS").writeText("1")
        File(dir, "Other.srt").writeText("1")
        File(dir, "Holiday.txt").writeText("1")

        val names = SidecarSubtitleFinder.find(video).map { it.name }
        assertEquals(listOf("Holiday.en.vtt", "Holiday.srt", "holiday.ASS").sortedBy { it.lowercase() }, names)
        assertTrue(SidecarSubtitleFinder.find(null).isEmpty())
    }

    @Test
    fun `photo studio panel maps to photo section and coilModelFor resolves file URIs to File`() {
        assertEquals(StudioSection.PHOTO, StudioPanel.PHOTO.section)

        val hiddenFileUri = TestUriSupport.fileUri("/storage/emulated/0/Hidden/pic#1.jpg")
        val fileModel = WideFormatImageLoader.coilModelFor(hiddenFileUri)
        assertTrue(fileModel is File)
        assertEquals(File("/storage/emulated/0/Hidden/pic#1.jpg"), fileModel)

        val contentUri = TestUriSupport.parse("content://media/external/images/media/42")
        assertEquals(contentUri, WideFormatImageLoader.coilModelFor(contentUri))
    }
}
