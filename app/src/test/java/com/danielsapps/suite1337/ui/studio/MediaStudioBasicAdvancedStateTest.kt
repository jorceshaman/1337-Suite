package com.danielsapps.suite1337.ui.studio

import android.net.TestUriSupport
import com.danielsapps.suite1337.BuildConfig
import com.danielsapps.suite1337.core.media.AudioCodecOption
import com.danielsapps.suite1337.core.media.AudioEqPreset
import com.danielsapps.suite1337.core.media.AudioStreamInfo
import com.danielsapps.suite1337.core.media.ImageStreamInfo
import com.danielsapps.suite1337.core.media.MediaMetadataInfo
import com.danielsapps.suite1337.core.media.StreamCopyInputs
import com.danielsapps.suite1337.core.media.StudioStreamCopyPolicy
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.media.VideoStreamInfo
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStudioBasicAdvancedStateTest {

    @Test
    fun `versionName is bumped to 1_0_2`() {
        assertEquals("1.0.2", BuildConfig.VERSION_NAME)
    }

    @Test
    fun `freshly loaded photo video and audio start with zero modified advanced options`() {
        val uri = TestUriSupport.create()
        val photoMeta = MediaMetadataInfo(
            uri = uri,
            fileName = "IMG_001.jpg",
            fileSizeBytes = 2_000_000L,
            containerMimeType = "image/jpeg",
            containerExtension = "jpg",
            durationMs = 0L,
            overallBitrateBps = null,
            videoStream = null,
            audioStream = null,
            imageStream = ImageStreamInfo(
                formatLabel = "JPEG",
                width = 4000,
                height = 3000,
                colorSpaceName = "sRGB",
                hasUltraHdrGainmap = false
            )
        )
        val freshPhoto = MediaStudioUiState(inputUri = uri, metadata = photoMeta)
        assertEquals(0, freshPhoto.advancedModifiedCount)
        assertFalse(freshPhoto.imageHasChanges)

        // Basic edits enable export WITHOUT incrementing advanced badge
        val basicPhoto = freshPhoto.copy(
            photoCropState = QuickPhotoCropState(left = 0.1f, top = 0.1f, right = 0.9f, bottom = 0.9f),
            photoBrightness = 15f
        )
        assertTrue(basicPhoto.imageHasChanges)
        assertEquals(0, basicPhoto.advancedModifiedCount)

        // Advanced photo overrides increment badge accurately
        val advPhoto = basicPhoto.copy(imageQuality = 75, imageStripExif = true)
        assertEquals(2, advPhoto.advancedModifiedCount)

        val videoMeta = MediaMetadataInfo(
            uri = uri,
            fileName = "clip.mp4",
            fileSizeBytes = 50_000_000L,
            containerMimeType = "video/mp4",
            containerExtension = "mp4",
            durationMs = 60_000L,
            overallBitrateBps = 6_000_000L,
            videoStream = VideoStreamInfo("video/avc", "H.264", 1920, 1080, 0, 30f, 5_500_000L, null, false, 8),
            audioStream = AudioStreamInfo("audio/mp4a-latm", "AAC", 48_000, 2, 192_000L)
        )
        val freshVideo = MediaStudioUiState(inputUri = uri, metadata = videoMeta)
        assertEquals(0, freshVideo.advancedModifiedCount)
        assertEquals(VideoCodecOption.MATCH_SOURCE, freshVideo.videoCodec)
        assertEquals(AudioCodecOption.MATCH_SOURCE, freshVideo.audioCodec)
        assertTrue(
            StudioStreamCopyPolicy.plan(
                StreamCopyInputs(
                    hasVideoInOutput = true,
                    hasAudioInOutput = true,
                    videoCodecIsOriginal = freshVideo.videoCodec == VideoCodecOption.MATCH_SOURCE,
                    hasVideoQualityOverride = !freshVideo.videoQualityOriginal,
                    audioCodecIsOriginal = freshVideo.audioCodec == AudioCodecOption.MATCH_SOURCE,
                    hasAudioBitrateOverride = !freshVideo.audioBitrateOriginal
                )
            ).videoCopy
        )

        val modifiedVideo = freshVideo.copy(
            videoCrf = 28,
            videoQualityOriginal = false,
            hdrToSdrToneMap = true,
            eqPreset = AudioEqPreset.VOCAL_CLARITY
        )
        assertEquals(3, modifiedVideo.advancedModifiedCount)
        assertEquals(AudioCodecOption.MATCH_SOURCE, modifiedVideo.audioCodec)
    }
}
