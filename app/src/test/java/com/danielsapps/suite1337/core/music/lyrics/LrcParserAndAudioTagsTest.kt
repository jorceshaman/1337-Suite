package com.danielsapps.suite1337.core.music.lyrics

import com.danielsapps.suite1337.core.music.library.AudioTagHeaderProbe
import com.danielsapps.suite1337.core.music.tags.AudioTagCodec
import com.danielsapps.suite1337.core.music.tags.AudioTagData
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class LrcParserAndAudioTagsTest {

    @Test
    fun `LrcParser parses centiseconds, milliseconds, multi-timestamps, offsets, and inline word tags`() {
        val raw = """
            [ar:Test Artist]
            [ti:Synthwave Dream]
            [offset:500]
            [00:05.25]First <00:05.50>line here
            [00:10.125][00:40.00]Repeated chorus line
            [01:02:50]Colon separator line
        """.trimIndent()

        val doc = LrcParser.parse(raw, LyricsSource.SIDECAR_LRC)
        assertTrue(doc.isSynced)
        assertEquals(500, doc.embeddedOffsetMs)
        assertEquals(4, doc.lines.size)
        assertEquals(5_250L, doc.lines[0].timestampMs)
        assertEquals("First line here", doc.lines[0].text)
        assertEquals(10_125L, doc.lines[1].timestampMs)
        assertEquals("Repeated chorus line", doc.lines[1].text)
        assertEquals(40_000L, doc.lines[2].timestampMs)
        assertEquals("Repeated chorus line", doc.lines[2].text)
        assertEquals(62_500L, doc.lines[3].timestampMs)

        // Active line index respects both embedded offset (+500ms) and user offset
        assertEquals(-1, LrcParser.findActiveLineIndex(doc.lines, 4_000L, doc.embeddedOffsetMs, 0))
        assertEquals(0, LrcParser.findActiveLineIndex(doc.lines, 4_800L, doc.embeddedOffsetMs, 0))
        assertEquals(1, LrcParser.findActiveLineIndex(doc.lines, 9_500L, doc.embeddedOffsetMs, 200))

        val reserialized = LrcParser.serializeLrc(doc)
        assertTrue(reserialized.contains("[offset:500]"))
        assertTrue(reserialized.contains("[00:05.25]First line here"))
    }

    @Test
    fun `LrcParser handles unsynced plain lyrics cleanly`() {
        val doc = LrcParser.parse("Verse one\nVerse two\n", LyricsSource.EMBEDDED_SYNCED)
        assertFalse(doc.isSynced)
        assertEquals(LyricsSource.EMBEDDED_TEXT, doc.source)
        assertEquals(2, doc.lines.size)
        assertEquals("Verse one", doc.lines[0].text)
    }

    @Test
    fun `AudioTagCodec round-trips MP3 ID3v2_4 preserving ReplayGain TXXX and audio frames`() {
        val rawAudioPayload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64, 0x11, 0x22, 0x33, 0x44)
        val rgPayload = ByteArrayOutputStream().apply {
            write(3) // UTF-8
            write("REPLAYGAIN_TRACK_GAIN\u0000-4.20 dB".toByteArray(StandardCharsets.UTF_8))
        }.toByteArray()
        val initialMp3 = ByteArrayOutputStream().apply {
            val frame = ByteArrayOutputStream().apply {
                write("TXXX".toByteArray(StandardCharsets.US_ASCII))
                write(syncSafe(rgPayload.size))
                write(0)
                write(0)
                write(rgPayload)
            }.toByteArray()
            write("ID3".toByteArray(StandardCharsets.US_ASCII))
            write(4)
            write(0)
            write(0)
            write(syncSafe(frame.size))
            write(frame)
            write(rawAudioPayload)
        }.toByteArray()

        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4)
        val tags = AudioTagData(
            title = "Midnight Drive",
            artist = "Neon Runner",
            albumArtist = "Neon Collective",
            album = "Night City",
            genre = "Synthwave",
            year = "2026",
            trackNumber = "3",
            discNumber = "1",
            lyrics = "[00:01.00]Driving fast",
            ratingStars = 5,
            coverBytes = fakeJpeg,
            coverMimeType = "image/jpeg"
        )

        val updated = AudioTagCodec.writeId3v2(initialMp3, tags)
        val readBack = AudioTagCodec.readId3v2(updated)
        assertEquals("Midnight Drive", readBack.title)
        assertEquals("Neon Runner", readBack.artist)
        assertEquals("Neon Collective", readBack.albumArtist)
        assertEquals("Night City", readBack.album)
        assertEquals("Synthwave", readBack.genre)
        assertEquals("2026", readBack.year)
        assertEquals("3", readBack.trackNumber)
        assertEquals("1", readBack.discNumber)
        assertEquals("[00:01.00]Driving fast", readBack.lyrics)
        assertEquals(5, readBack.ratingStars)
        assertArrayEquals(fakeJpeg, readBack.coverBytes)

        // Preserved ReplayGain TXXX frame
        val rgProbe = AudioTagHeaderProbe.probeBytes(updated, "mp3")
        assertNotNull(rgProbe.replayGainTrackDb)
        assertEquals(-4.20f, rgProbe.replayGainTrackDb!!, 0.01f)

        // Preserved raw MPEG audio payload at the end
        val tail = updated.copyOfRange(updated.size - rawAudioPayload.size, updated.size)
        assertArrayEquals(rawAudioPayload, tail)

        // Embedded lyrics extractor picks up synced LRC from USLT
        val extracted = EmbeddedLyricsExtractor.extractFromBytes(updated, "mp3")
        assertNotNull(extracted)
        assertTrue(extracted!!.isSynced)
        assertEquals("Driving fast", extracted.lines.first().text)
    }

    @Test
    fun `AudioTagCodec round-trips FLAC Vorbis Comments and Picture block preserving ReplayGain and audio`() {
        val rawFlacAudio = byteArrayOf(0xFF.toByte(), 0xF8.toByte(), 0x55, 0x66, 0x77, 0x88.toByte())
        val streamInfo = ByteArray(34) { 0 }
        val vendor = "libFLAC".toByteArray(StandardCharsets.UTF_8)
        val rgEntry = "REPLAYGAIN_ALBUM_GAIN=-3.10 dB".toByteArray(StandardCharsets.UTF_8)
        val vcBody = ByteArrayOutputStream().apply {
            write(intLE(vendor.size))
            write(vendor)
            write(intLE(1))
            write(intLE(rgEntry.size))
            write(rgEntry)
        }.toByteArray()

        val initialFlac = ByteArrayOutputStream().apply {
            write("fLaC".toByteArray(StandardCharsets.US_ASCII))
            write(byteArrayOf(0x00, 0x00, 0x00, 34)) // STREAMINFO
            write(streamInfo)
            write(byteArrayOf(0x84.toByte(), ((vcBody.size shr 16) and 0xFF).toByte(), ((vcBody.size shr 8) and 0xFF).toByte(), (vcBody.size and 0xFF).toByte()))
            write(vcBody)
            write(rawFlacAudio)
        }.toByteArray()

        val fakePng = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 1, 2, 3)
        val updated = AudioTagCodec.writeFlac(
            initialFlac,
            AudioTagData(
                title = "Lossless Echo",
                artist = "FLAC Artist",
                album = "Masters",
                genre = "Ambient",
                year = "2025",
                trackNumber = "2",
                discNumber = "1",
                lyrics = "[00:02.50]Deep echo",
                ratingStars = 4,
                coverBytes = fakePng,
                coverMimeType = "image/png"
            )
        )

        val readBack = AudioTagCodec.readFlac(updated)
        assertEquals("Lossless Echo", readBack.title)
        assertEquals("FLAC Artist", readBack.artist)
        assertEquals("Masters", readBack.album)
        assertEquals("Ambient", readBack.genre)
        assertEquals("2025", readBack.year)
        assertEquals(4, readBack.ratingStars)
        assertEquals("image/png", readBack.coverMimeType)
        assertArrayEquals(fakePng, readBack.coverBytes)

        val rgProbe = AudioTagHeaderProbe.probeBytes(updated, "flac")
        assertEquals(-3.10f, rgProbe.replayGainAlbumDb!!, 0.01f)

        val tail = updated.copyOfRange(updated.size - rawFlacAudio.size, updated.size)
        assertArrayEquals(rawFlacAudio, tail)
    }

    private fun syncSafe(v: Int): ByteArray = byteArrayOf(
        ((v shr 21) and 0x7F).toByte(),
        ((v shr 14) and 0x7F).toByte(),
        ((v shr 7) and 0x7F).toByte(),
        (v and 0x7F).toByte()
    )

    private fun intLE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte()
    )
}
