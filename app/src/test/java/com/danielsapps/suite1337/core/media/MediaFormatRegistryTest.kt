package com.danielsapps.suite1337.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFormatRegistryTest {

    @Test
    fun `all required video extensions are registered`() {
        val expectedVideos = listOf(
            "mp4", "m4v", "mkv", "webm", "mov", "avi", "ts", "m2ts", "mts", "vob",
            "flv", "wmv", "asf", "3gp", "3g2", "ogv", "mxf", "rmvb", "divx"
        )
        expectedVideos.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing video extension .$ext", spec)
            assertEquals("Wrong family for .$ext", MediaFamily.VIDEO, spec!!.family)
            assertTrue("Expected .$ext to be video", spec.isVideo)
        }
    }

    @Test
    fun `all required audio tracker and midi extensions are registered with proper playback routes`() {
        val expectedAudio = listOf(
            "mp3", "m4a", "m4b", "aac", "flac", "opus", "ogg", "oga", "wav", "wma",
            "alac", "aiff", "aif", "ac3", "eac3", "dts", "amr", "awb", "mka", "weba"
        )
        expectedAudio.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing audio extension .$ext", spec)
            assertEquals("Wrong family for .$ext", MediaFamily.AUDIO, spec!!.family)
            assertTrue(spec.isAudioLike)
        }

        val expectedTrackers = listOf(
            "xm", "it", "s3m", "mod", "mptm", "med", "669", "mtm", "okt", "far", "umx"
        )
        expectedTrackers.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing tracker extension .$ext", spec)
            assertEquals(MediaFamily.TRACKER, spec!!.family)
            assertEquals(PlaybackRoute.MEDIA3_SYNTH_PCM, spec.playbackRoute)
            assertTrue("Tracker .$ext should be flagged as MediaStore-skipped", spec.oftenSkippedByMediaStore)
        }

        val expectedChiptunes = listOf("spc", "nsf", "nsfe", "vgm", "vgz", "gbs", "hes", "ay", "kss", "sap")
        expectedChiptunes.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing chiptune extension .$ext", spec)
            assertEquals(PlaybackRoute.MEDIA3_SYNTH_PCM, spec!!.playbackRoute)
            assertTrue(MediaFormatRegistry.isChiptuneExtension(ext))
        }

        val smfMidis = listOf("mid", "midi", "kar")
        smfMidis.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing SMF MIDI extension .$ext", spec)
            assertEquals(MediaFamily.MIDI, spec!!.family)
            assertEquals(PlaybackRoute.MEDIA3_SYNTH_PCM, spec.playbackRoute)
            assertTrue("MIDI .$ext should be flagged as MediaStore-skipped", spec.oftenSkippedByMediaStore)
        }

        val legacyMidis = listOf("xmf", "mxmf", "rtttl")
        legacyMidis.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing MIDI extension .$ext", spec)
            assertEquals(MediaFamily.MIDI, spec!!.family)
            assertEquals(PlaybackRoute.ANDROID_MIDI_PLAYER, spec.playbackRoute)
            assertTrue("MIDI .$ext should be flagged as MediaStore-skipped", spec.oftenSkippedByMediaStore)
        }
    }

    @Test
    fun `all required photo vector and camera raw extensions are registered`() {
        val expectedPhotos = listOf(
            "jpg", "jpeg", "jpe", "jfif", "png", "apng", "webp", "gif", "bmp", "dib",
            "heic", "heif", "avci", "avif", "jxl", "jp2", "j2k", "j2c", "tif", "tiff",
            "psd", "qoi", "svg", "svgz", "tga", "ico", "cur", "wbmp"
        )
        expectedPhotos.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing photo extension .$ext", spec)
            assertEquals("Wrong family for .$ext", MediaFamily.IMAGE, spec!!.family)
            assertEquals(PlaybackRoute.IMAGE_VIEWER, spec.playbackRoute)
        }

        val expectedRaw = listOf(
            "dng", "cr2", "cr3", "nef", "nrw", "arw", "srf", "sr2", "orf", "rw2",
            "raf", "pef", "srw", "3fr", "erf", "kdc", "dcr", "mrw", "x3f", "raw"
        )
        expectedRaw.forEach { ext ->
            val spec = MediaFormatRegistry.fromExtension(ext)
            assertNotNull("Missing RAW extension .$ext", spec)
            assertEquals(MediaFamily.IMAGE, spec!!.family)
            assertEquals(ImageCategory.RAW, spec.imageCategory)
            assertTrue(spec.isRaw)
            assertTrue(spec.isRawOrExotic)
        }
    }

    @Test
    fun `mediaStore skipped formats and playback routing work as expected`() {
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("jxl"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("psd"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("qoi"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("xm"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("mid"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("vob"))
        assertFalse(MediaFormatRegistry.isStandardMediaStoreIndexed("dts"))

        assertTrue(MediaFormatRegistry.isStandardMediaStoreIndexed("mp4"))
        assertTrue(MediaFormatRegistry.isStandardMediaStoreIndexed("jpg"))
        assertTrue(MediaFormatRegistry.isStandardMediaStoreIndexed("mp3"))

        assertEquals(
            PlaybackRoute.MEDIA3_SYNTH_PCM,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "xm", mimeType = "application/octet-stream")
        )
        assertEquals(
            PlaybackRoute.MEDIA3_SYNTH_PCM,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "mid", mimeType = "audio/midi")
        )
        assertEquals(
            PlaybackRoute.MEDIA3_SYNTH_PCM,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "spc")
        )
        assertEquals(
            PlaybackRoute.LIBVLC_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "vob", mimeType = "video/mpeg")
        )
        assertEquals(
            PlaybackRoute.LIBVLC_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "mkv", audioMimeTypes = listOf("audio/ac3"))
        )
        assertEquals(
            PlaybackRoute.MEDIA3_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "mp4", mimeType = "video/mp4")
        )
        assertEquals(
            PlaybackRoute.MEDIA3_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "ts", mimeType = "video/mp2t")
        )
        assertEquals(
            PlaybackRoute.MEDIA3_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "m2ts", mimeType = "video/mp2t")
        )
        // APV (Android 16+) & AC-3/E-AC-3 route to Media3 when hardware decoder exists, else LibVLC
        assertEquals(
            PlaybackRoute.MEDIA3_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(
                extension = "apv",
                hasDeviceDecoderForMime = { it == "video/apv" }
            )
        )
        assertEquals(
            PlaybackRoute.LIBVLC_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(
                extension = "apv",
                hasDeviceDecoderForMime = { false }
            )
        )
        assertEquals(
            PlaybackRoute.MEDIA3_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(
                extension = "mkv",
                audioMimeTypes = listOf("audio/ac3"),
                hasDeviceDecoderForMime = { it == "audio/ac3" }
            )
        )
        assertEquals(
            PlaybackRoute.LIBVLC_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "dtshd")
        )
        assertEquals(
            PlaybackRoute.LIBVLC_PRIMARY,
            MediaFormatRegistry.resolvePlaybackRoute(extension = "truehd")
        )
    }

    @Test
    fun `fromFileName and fromMimeType resolve uppercase extensions and mime aliases`() {
        assertEquals("jxl", MediaFormatRegistry.fromFileName("PHOTO_001.JXL")?.extension)
        assertEquals("cr3", MediaFormatRegistry.fromFileName("IMG_1234.CR3")?.extension)
        assertEquals("mkv", MediaFormatRegistry.fromMimeType("video/x-matroska")?.extension)
        assertEquals("psd", MediaFormatRegistry.fromMimeType("image/vnd.adobe.photoshop")?.extension)
        assertEquals("mid", MediaFormatRegistry.fromMimeType("audio/midi")?.extension)
        assertEquals("apv", MediaFormatRegistry.fromFileName("CLIP_001.APV")?.extension)
    }
}
