package com.danielsapps.suite1337.core.radio

import com.danielsapps.suite1337.core.radio.dvr.DvrSegmentNamer
import com.danielsapps.suite1337.core.radio.dvr.IcyInterleavedStreamDemuxer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class RadioIcyAndLiveDvrSplitTest {

    @Test
    fun parseRawIcyBlock_preservesApostrophesAndFiltersNoise() {
        val raw = "StreamTitle='AC/DC - Don't Stop Believin'';StreamUrl='http://192.168.47.182';\u0000\u0000"
            .toByteArray(Charsets.UTF_8)
        val parsed = RadioIcyMetadataParser.parseRawIcyBlock(raw)
        assertNotNull(parsed)
        assertEquals("AC/DC", parsed!!.artist)
        assertEquals("Don't Stop Believin'", parsed.title)
        assertEquals("http://192.168.47.182", parsed.streamUrl)

        val noise = "StreamTitle='-';StreamUrl='';".toByteArray(Charsets.UTF_8)
        assertNull(RadioIcyMetadataParser.parseRawIcyBlock(noise))

        val id3 = RadioIcyMetadataParser.fromId3Frames("Midnight Drive", "Kestrel")
        assertNotNull(id3)
        assertEquals("Kestrel", id3!!.artist)
        assertEquals("Midnight Drive", id3.title)
    }

    @Test
    fun sanitizeSegmentFileName_stripsIllegalCharsAndBuildsArtistTitle() {
        val track = ParsedIcyTrack(
            rawStreamTitle = "Artist/One: Live - Song?*<>|Title",
            artist = "Artist/One: Live",
            title = "Song?*<>|Title"
        )
        val fileName = DvrSegmentNamer.buildSegmentFileName(
            stationName = "Kestrel:FM",
            track = track,
            segmentIndex = 0,
            containerExt = "MP3"
        )
        assertTrue(fileName.endsWith(".mp3"))
        assertTrue(!fileName.contains('/'))
        assertTrue(!fileName.contains(':'))
        assertTrue(!fileName.contains('?'))
        assertTrue(!fileName.contains('*'))
        assertTrue(!fileName.contains('|'))
        assertTrue(fileName.contains(" - "))
    }

    @Test
    fun icyDemuxer_stripsMetadataLosslesslyAndSplitsOnTrackChange() {
        val metaInt = 16
        val audio1 = ByteArray(metaInt) { (it + 1).toByte() }
        val audio2 = ByteArray(metaInt) { (it + 20).toByte() }
        val audio3 = ByteArray(metaInt) { (it + 50).toByte() }
        val audio4 = ByteArray(metaInt) { (it + 80).toByte() }

        fun encodeMetaBlock(text: String): ByteArray {
            val raw = text.toByteArray(Charsets.UTF_8)
            val blocks = (raw.size + 15) / 16
            val padded = raw.copyOf(blocks * 16)
            return byteArrayOf(blocks.toByte()) + padded
        }

        val streamBytes = ByteArrayOutputStream().apply {
            write(audio1)
            write(encodeMetaBlock("StreamTitle='Band A - First Track';"))
            write(audio2)
            write(byteArrayOf(0)) // Empty ICY metadata frame
            write(audio3)
            write(encodeMetaBlock("StreamTitle='Band B - Second Track';"))
            write(audio4)
        }.toByteArray()

        val observedTracks = mutableListOf<String>()
        val closedSegments = mutableListOf<Pair<ParsedIcyTrack?, ByteArray>>()
        var currentBuf = ByteArrayOutputStream()
        var totalReportedNetBytes = 0L

        val demuxer = IcyInterleavedStreamDemuxer(
            icyMetaInt = metaInt,
            autoSplitOnIcyChange = true,
            minSegmentBytesForSplit = 16L
        )
        val result = demuxer.demux(
            input = ByteArrayInputStream(streamBytes),
            sink = object : IcyInterleavedStreamDemuxer.SegmentSink {
                override fun openNextSegment(track: ParsedIcyTrack?, segmentIndex: Int): OutputStream {
                    currentBuf = ByteArrayOutputStream()
                    return currentBuf
                }

                override fun closeCurrentSegment(track: ParsedIcyTrack?, bytesWritten: Long, segmentIndex: Int) {
                    closedSegments += track to currentBuf.toByteArray()
                }
            },
            onTrackChanged = { observedTracks += it.displayLabel },
            onBytesRead = { totalReportedNetBytes += it }
        )

        assertEquals(listOf("Band A - First Track", "Band B - Second Track"), observedTracks)
        assertEquals(streamBytes.size.toLong(), totalReportedNetBytes)
        assertEquals((audio1.size + audio2.size + audio3.size + audio4.size).toLong(), result.totalAudioBytes)
        assertEquals(2, result.trackSplitCount)
        assertEquals(3, closedSegments.size)

        // Verify audio bytes are 100% lossless with zero ICY metadata leaked.
        assertArrayEquals(audio1, closedSegments[0].second)
        assertArrayEquals(audio2 + audio3, closedSegments[1].second)
        assertArrayEquals(audio4, closedSegments[2].second)
    }
}
