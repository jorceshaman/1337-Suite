package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class AudiobookProgressAndSmartRewindTest {

    @Test
    fun `audiobook mode auto-activates for m4b, tracks over 15 minutes, or AUDIOBOOKS folder tag`() {
        assertTrue(
            PlaybackProgressStore.shouldActivateAudiobookMode(
                extension = "m4b",
                durationMs = 120_000L
            )
        )
        assertTrue(
            PlaybackProgressStore.shouldActivateAudiobookMode(
                extension = "mp3",
                durationMs = 15L * 60_000L + 1L
            )
        )
        assertTrue(
            PlaybackProgressStore.shouldActivateAudiobookMode(
                extension = "opus",
                durationMs = 60_000L,
                folderTags = setOf(FolderMediaTag.AUDIOBOOKS)
            )
        )
        assertFalse(
            PlaybackProgressStore.shouldActivateAudiobookMode(
                extension = "mp3",
                durationMs = 4L * 60_000L,
                folderTags = setOf(FolderMediaTag.MUSIC)
            )
        )
    }

    @Test
    fun `smart rewind steps back 8 seconds only when paused longer than 10 minutes`() {
        val pausedAt = 1_000_000L
        val savedPositionMs = 420_000L // 7:00

        // Paused 9m59s -> no rewind
        val shortPause = PlaybackProgressStore.computeSmartRewind(
            savedPositionMs = savedPositionMs,
            lastPausedAtEpochMs = pausedAt,
            nowEpochMs = pausedAt + (10L * 60_000L) - 1_000L
        )
        assertFalse(shortPause.appliedSmartRewind)
        assertEquals(savedPositionMs, shortPause.resumePositionMs)
        assertEquals(0L, shortPause.rewindAmountMs)

        // Paused 12m -> rewind 8s
        val longPause = PlaybackProgressStore.computeSmartRewind(
            savedPositionMs = savedPositionMs,
            lastPausedAtEpochMs = pausedAt,
            nowEpochMs = pausedAt + (12L * 60_000L)
        )
        assertTrue(longPause.appliedSmartRewind)
        assertEquals(savedPositionMs - 8_000L, longPause.resumePositionMs)
        assertEquals(8_000L, longPause.rewindAmountMs)

        // Clamps safely at 0ms near the start of the book
        val nearStart = PlaybackProgressStore.computeSmartRewind(
            savedPositionMs = 3_500L,
            lastPausedAtEpochMs = pausedAt,
            nowEpochMs = pausedAt + (30L * 60_000L)
        )
        assertTrue(nearStart.appliedSmartRewind)
        assertEquals(0L, nearStart.resumePositionMs)
        assertEquals(3_500L, nearStart.rewindAmountMs)
    }

    @Test
    fun `chapter extractor parses Nero M4B chpl atom payload accurately`() {
        val payload = buildChplPayload(
            listOf(
                0L to "Prologue",
                125_000L to "Chapter 1: Awakening",
                540_000L to "Chapter 2: The Journey"
            )
        )

        val chapters = ChapterExtractor.parseChplPayload(payload, totalDurationMs = 900_000L)

        assertEquals(3, chapters.size)
        assertEquals("Prologue", chapters[0].title)
        assertEquals(0L, chapters[0].startMs)
        assertEquals(125_000L, chapters[0].endMs)

        assertEquals("Chapter 1: Awakening", chapters[1].title)
        assertEquals(125_000L, chapters[1].startMs)
        assertEquals(540_000L, chapters[1].endMs)

        assertEquals("Chapter 2: The Journey", chapters[2].title)
        assertEquals(540_000L, chapters[2].startMs)
        assertEquals(900_000L, chapters[2].endMs)
    }

    @Test
    fun `chapter extractor parses Ogg Opus Vorbis CHAPTERxxx comments`() {
        val vorbisComments = """
            CHAPTER001=00:00:00.000
            CHAPTER001NAME=Introduction
            CHAPTER002=00:14:32.500
            CHAPTER002NAME=Part One
            CHAPTER003=01:02:10.000
            CHAPTER003NAME=Finale
        """.trimIndent()

        val chapters = ChapterExtractor.parseVorbisChapterComments(
            rawComments = vorbisComments,
            totalDurationMs = 4_500_000L
        )

        assertEquals(3, chapters.size)
        assertEquals("Introduction", chapters[0].title)
        assertEquals(0L, chapters[0].startMs)
        assertEquals("Part One", chapters[1].title)
        assertEquals((14L * 60L + 32L) * 1000L + 500L, chapters[1].startMs)
        assertEquals("Finale", chapters[2].title)
        assertEquals((3600L + 120L + 10L) * 1000L, chapters[2].startMs)
        assertEquals(4_500_000L, chapters[2].endMs)
    }

    private fun buildChplPayload(entries: List<Pair<Long, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        // version = 1, flags = 0,0,0, reserved = 0,0,0,0
        out.write(byteArrayOf(1, 0, 0, 0, 0, 0, 0, 0))
        out.write(entries.size and 0xFF)
        entries.forEach { (startMs, title) ->
            val ticks = startMs * 10_000L
            val tsBytes = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(ticks).array()
            out.write(tsBytes)
            val titleBytes = title.toByteArray(StandardCharsets.UTF_8)
            out.write(titleBytes.size and 0xFF)
            out.write(titleBytes)
        }
        return out.toByteArray()
    }
}
