package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.AudiobookTimelineTrack
import com.danielsapps.suite1337.core.audiobook.MatroskaAndId3ChapterParser
import com.danielsapps.suite1337.core.music.synth.SuiteSynthNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM regression tests covering audiobook/audio play-resume crash guards:
 * - Standard audio/audiobook container scoping away from custom tracker/MIDI/chiptune extractors
 * - Header magic rejection of ID3/FLAC/OGG/EBML/MP4/WAV containers
 * - Safe multi-part `AudiobookBookTimeline` offset mapping & non-numeric `"hidden:"`/`"lan:"` IDs
 * - Malformed Matroska chapter byte arrays
 * - `PlaybackAudioEffectsController` safely skipping `audioSessionId <= 0` and surviving detach
 */
class AudioAndAudiobookPlayResumeSafetyTest {

    @Test
    fun `standard audio and audiobook extensions always resolve to STANDARD_ONLY extractors`() {
        val standardExts = listOf("m4b", "mka", "mp3", "m4a", "opus", "flac", "wav", "aac", "ogg", "mkv")
        for (ext in standardExts) {
            assertEquals(
                "Expected STANDARD_ONLY for .$ext",
                HybridExtractorsPolicy.Mode.STANDARD_ONLY,
                HybridExtractorsPolicy.selectMode(ext, contentType = null)
            )
        }
        // Tracker / MIDI / chiptune formats still route to synth-first extraction.
        for (ext in listOf("mod", "xm", "it", "s3m", "mid", "midi", "spc", "nsf")) {
            assertEquals(
                "Expected SYNTH_FIRST for .$ext",
                HybridExtractorsPolicy.Mode.SYNTH_FIRST,
                HybridExtractorsPolicy.selectMode(ext, contentType = null)
            )
        }
    }

    @Test
    fun `native synth bridge rejects standard media container headers`() {
        val id3 = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0, 0, 0)
        val flac = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 0, 0, 0, 34)
        val ogg = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte(), 0, 2, 0, 0)
        val ebml = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(), 0x81.toByte())
        val mp4 = byteArrayOf(0, 0, 0, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        val wav = "RIFF\u0024\u0000\u0000\u0000WAVE".toByteArray(Charsets.ISO_8859_1)
        val midi = "MThd\u0000\u0000\u0000\u0006".toByteArray(Charsets.ISO_8859_1)

        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(id3, id3.size))
        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(flac, flac.size))
        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(ogg, ogg.size))
        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(ebml, ebml.size))
        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(mp4, mp4.size))
        assertTrue(SuiteSynthNativeBridge.isStandardMediaContainerHeader(wav, wav.size))
        assertFalse(SuiteSynthNativeBridge.isStandardMediaContainerHeader(midi, midi.size))
    }

    @Test
    fun `audiobook timeline guards empty lists, zero durations, and non-numeric hidden or lan IDs`() {
        val emptyTimeline = AudiobookBookTimeline(
            bookKey = "hidden:empty",
            displayTitle = "Empty Book",
            bucketId = "hidden:/books",
            tracks = emptyList(),
            totalDurationMs = 0L
        )
        assertEquals(0 to 0L, emptyTimeline.globalToTrackOffset(45_000L))
        assertEquals(0L, emptyTimeline.trackToGlobalOffset(2, -10L))
        assertEquals(0f, emptyTimeline.progressFraction(10_000L), 0.0001f)

        val multiPart = AudiobookBookTimeline(
            bookKey = "lan:kestrel04:dune",
            displayTitle = "Part Series",
            bucketId = "lan:kestrel04",
            tracks = listOf(
                AudiobookTimelineTrack("hidden:/a/01.mp3", "Part 1", 60_000L, "mp3", 0L, 60_000L),
                AudiobookTimelineTrack("hidden:/a/02.mp3", "Part 2", 0L, "mp3", 60_000L, 60_000L),
                AudiobookTimelineTrack("lan://KESTREL04/books/03.m4b", "Part 3", 90_000L, "m4b", 60_000L, 150_000L)
            ),
            totalDurationMs = 150_000L
        )
        assertEquals(0 to 42_000L, multiPart.globalToTrackOffset(42_000L))
        assertEquals(2 to 15_000L, multiPart.globalToTrackOffset(75_000L))
        assertEquals(150_000L, multiPart.trackToGlobalOffset(99, 999_999L))
        assertEquals(0L, multiPart.globalToTrackOffset(-5_000L).second)

        assertNull(AudiobookBookTimeline.safeParseMediaStoreIdOrNull("hidden:/storage/emulated/0/.secret/ch1.mp3"))
        assertNull(AudiobookBookTimeline.safeParseMediaStoreIdOrNull("lan:kestrel04:/Books/ch1.m4b"))
        assertNull(AudiobookBookTimeline.safeParseMediaStoreIdOrNull("smb://192.168.47.182/Books/ch1.m4b"))
        assertNull(AudiobookBookTimeline.safeParseMediaStoreIdOrNull("content://com.danielsapps.suite1337/not_a_num"))
        assertNull(AudiobookBookTimeline.safeParseMediaStoreIdOrNull(""))
        assertEquals(123456L, AudiobookBookTimeline.safeParseMediaStoreIdOrNull("123456"))
        assertEquals(98765L, AudiobookBookTimeline.safeParseMediaStoreIdOrNull("content://media/external/audio/media/98765"))
    }

    @Test
    fun `malformed matroska chapter bytes never throw`() {
        assertTrue(MatroskaAndId3ChapterParser.parseMatroskaChaptersBytes(ByteArray(0)).isEmpty())
        val truncated = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75, 0xFF.toByte(), 0xFF.toByte())
        assertTrue(MatroskaAndId3ChapterParser.parseMatroskaChaptersBytes(truncated).isEmpty())
        val garbage = ByteArray(128) { (it * 37 + 0xB6).toByte() }
        assertTrue(MatroskaAndId3ChapterParser.parseMatroskaChaptersBytes(garbage).isEmpty())
    }

    @Test
    fun `audio effects controller safely ignores zero or negative audio sessions and survives detach`() {
        val effects = PlaybackAudioEffectsController()
        effects.attachToAudioSession(0)
        effects.attachToAudioSession(-1)
        effects.detachFromAudioSession()
        // Re-detaching and re-attaching invalid IDs stays completely safe without throwing.
        effects.detachFromAudioSession()
        effects.attachToAudioSession(0)
        assertFalse(effects.state.value.eqEnabled)
    }
}
