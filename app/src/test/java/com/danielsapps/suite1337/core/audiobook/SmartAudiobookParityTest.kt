package com.danielsapps.suite1337.core.audiobook

import com.danielsapps.suite1337.core.backup.SuiteBackupAudiobookCodec
import com.danielsapps.suite1337.data.local.AudiobookCharacterNoteEntity
import com.danielsapps.suite1337.data.local.AudiobookDao
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

class SmartAudiobookParityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `AudiobookBookTimeline sorts tracks naturally, maps offsets accurately, and classifies shelves`() {
        val timeline = AudiobookBookTimeline.buildFromTracks(
            bookKey = "folder:book1",
            displayTitle = "Dune",
            bucketId = "b1",
            rawTracks = listOf(
                AudiobookTimelineTrack("content://book/10", "Chapter 10.mp3", 30_000L, "mp3"),
                AudiobookTimelineTrack("content://book/2", "Chapter 2.mp3", 20_000L, "mp3"),
                AudiobookTimelineTrack("content://book/1", "Chapter 1.mp3", 10_000L, "mp3")
            )
        )
        assertEquals(
            listOf("Chapter 1.mp3", "Chapter 2.mp3", "Chapter 10.mp3"),
            timeline.tracks.map { it.title }
        )
        assertEquals(60_000L, timeline.totalDurationMs)

        // Offset round-trip across file boundaries
        assertEquals(0 to 5_000L, timeline.globalToTrackOffset(5_000L))
        assertEquals(1 to 0L, timeline.globalToTrackOffset(10_000L))
        assertEquals(1 to 15_000L, timeline.globalToTrackOffset(25_000L))
        assertEquals(2 to 10_000L, timeline.globalToTrackOffset(40_000L))
        assertEquals(2 to 30_000L, timeline.globalToTrackOffset(99_000L))
        assertEquals(25_000L, timeline.trackToGlobalOffset(1, 15_000L))
        assertEquals(40_000L, timeline.trackToGlobalOffset(2, 10_000L))

        // Shelf status classification
        assertEquals(AudiobookShelfStatus.NEW, timeline.shelfStatus(0L))
        assertEquals(AudiobookShelfStatus.STARTED, timeline.shelfStatus(100L))
        assertEquals(AudiobookShelfStatus.STARTED, timeline.shelfStatus(56_999L))
        assertEquals(AudiobookShelfStatus.FINISHED, timeline.shelfStatus(57_000L)) // 95%
        assertEquals(AudiobookShelfStatus.FINISHED, AudiobookShelfStatus.classify(100L, 60_000L, "FINISHED"))
        assertEquals(AudiobookShelfStatus.NEW, AudiobookShelfStatus.classify(59_000L, 60_000L, "NEW"))

        // Pure-JVM entity serialization round-trip
        val entity = timeline.toEntity(currentTrackIndex = 1, globalPositionMs = 22_000L, updatedAtMs = 1234L)
        val decoded = AudiobookBookTimeline.fromEntity(entity)
        assertEquals(timeline.bookKey, decoded.bookKey)
        assertEquals(timeline.totalDurationMs, decoded.totalDurationMs)
        assertEquals(timeline.tracks.map { it.uri }, decoded.tracks.map { it.uri })
        assertEquals(timeline.tracks.map { it.durationMs }, decoded.tracks.map { it.durationMs })
    }

    @Test
    fun `Matroska mka EBML parser extracts SeekHead and ChapterAtom cues accurately`() {
        val atom1 = ebmlElem(
            0xB6,
            ebmlElem(0x91, uIntBytes(0L)) +
                ebmlElem(0x92, uIntBytes(30_000_000_000L)) +
                ebmlElem(0x80, ebmlElem(0x85, "Prologue".toByteArray(StandardCharsets.UTF_8)))
        )
        val atom2 = ebmlElem(
            0xB6,
            ebmlElem(0x91, uIntBytes(30_000_000_000L)) +
                ebmlElem(0x80, ebmlElem(0x85, "Chapter One".toByteArray(StandardCharsets.UTF_8)))
        )
        val chaptersPayload = ebmlElem(0x45B9, atom1 + atom2)
        val chaptersElem = ebmlElem(0x1043A770, chaptersPayload)

        // Build SeekHead referencing Chapters relative offset after SeekHead
        val dummySeekEntry = ebmlElem(
            0x4DBB,
            ebmlElem(0x53AB, byteArrayOf(0x10, 0x43, 0xA7.toByte(), 0x70)) +
                ebmlElem(0x53AC, byteArrayOf(0x00, 0x00))
        )
        val seekHeadLen = ebmlElem(0x114D9B74, dummySeekEntry).size
        val seekEntry = ebmlElem(
            0x4DBB,
            ebmlElem(0x53AB, byteArrayOf(0x10, 0x43, 0xA7.toByte(), 0x70)) +
                ebmlElem(0x53AC, byteArrayOf(((seekHeadLen shr 8) and 0xFF).toByte(), (seekHeadLen and 0xFF).toByte()))
        )
        val seekHead = ebmlElem(0x114D9B74, seekEntry)
        val segment = ebmlElem(0x18538067, seekHead + chaptersElem)

        val mkaFile = File(tempFolder.root, "sample.mka").apply { writeBytes(segment) }
        val chapters = MatroskaAndId3ChapterParser.parseMatroskaFile(mkaFile, totalDurationMs = 95_000L)
        assertEquals(2, chapters.size)
        assertEquals("Prologue", chapters[0].title)
        assertEquals(0L, chapters[0].startMs)
        assertEquals(30_000L, chapters[0].endMs)
        assertEquals("Chapter One", chapters[1].title)
        assertEquals(30_000L, chapters[1].startMs)
        assertEquals(95_000L, chapters[1].endMs)
    }

    @Test
    fun `MP3 ID3v2 CHAP frame parser extracts chapter titles and timestamps`() {
        val chapBody = ByteArrayOutputStream().apply {
            write("chp1".toByteArray(StandardCharsets.ISO_8859_1))
            write(0)
            write(ByteBuffer.allocate(16).putInt(12_000).putInt(45_000).putInt(-1).putInt(-1).array())
            val titlePayload = byteArrayOf(0x03) + "Opening Scene".toByteArray(StandardCharsets.UTF_8)
            write("TIT2".toByteArray(StandardCharsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).putInt(titlePayload.size).array())
            write(byteArrayOf(0, 0))
            write(titlePayload)
        }.toByteArray()

        val frameHeader = ByteArrayOutputStream().apply {
            write("CHAP".toByteArray(StandardCharsets.ISO_8859_1))
            write(ByteBuffer.allocate(4).putInt(chapBody.size).array())
            write(byteArrayOf(0, 0))
            write(chapBody)
        }.toByteArray()

        val sz = frameHeader.size
        val syncSafe = byteArrayOf(
            ((sz shr 21) and 0x7F).toByte(),
            ((sz shr 14) and 0x7F).toByte(),
            ((sz shr 7) and 0x7F).toByte(),
            (sz and 0x7F).toByte()
        )
        val mp3Bytes = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0) + syncSafe + frameHeader
        val mp3File = File(tempFolder.root, "book.mp3").apply { writeBytes(mp3Bytes) }
        val chapters = MatroskaAndId3ChapterParser.parseMp3Id3ChaptersFile(mp3File, totalDurationMs = 120_000L)
        assertEquals(1, chapters.size)
        assertEquals("Opening Scene", chapters[0].title)
        assertEquals(12_000L, chapters[0].startMs)
        assertEquals(45_000L, chapters[0].endMs)
    }

    @Test
    fun `sleep timer math, shake debounce, and face-down state machine behave deterministically`() {
        assertEquals(18_000L, SleepTimerMath.computeRemainingToEndOfChapterMs(12_000L, 30_000L, 60_000L))
        assertEquals(48_000L, SleepTimerMath.computeRemainingToEndOfChapterMs(12_000L, null, 60_000L))
        assertEquals(1f, SleepTimerMath.computeFadeGain(60_000L), 0.001f)
        assertEquals(0.25f, SleepTimerMath.computeFadeGain(30_000L), 0.001f)
        assertEquals(0f, SleepTimerMath.computeFadeGain(0L), 0.001f)
        assertTrue(SleepTimerMath.shouldTriggerChime(3_500L, 2_500L))
        assertFalse(SleepTimerMath.shouldTriggerChime(2_500L, 1_500L))

        val shake = ShakeDetectorStateMachine(thresholdG = 2.0f, debounceMs = 1_500L)
        assertFalse(shake.onAccelerometerSample(0f, 9.8f, 0f, nowMs = 0L))
        assertTrue(shake.onAccelerometerSample(25f, 0f, 0f, nowMs = 1_000L))
        assertFalse(shake.onAccelerometerSample(25f, 0f, 0f, nowMs = 1_800L)) // debounced
        assertTrue(shake.onAccelerometerSample(25f, 0f, 0f, nowMs = 2_600L))

        val faceDown = FaceDownOrientationStateMachine(stableHoldMs = 1_200L, resumeGraceWindowMs = 15_000L)
        assertEquals(FaceDownAction.NONE, faceDown.onSample(-9.5f, isNearProximity = true, isPlaying = true, autoResumeEnabled = true, nowMs = 0L))
        assertEquals(FaceDownAction.NONE, faceDown.onSample(-9.5f, isNearProximity = true, isPlaying = true, autoResumeEnabled = true, nowMs = 800L))
        assertEquals(FaceDownAction.PAUSE, faceDown.onSample(-9.5f, isNearProximity = true, isPlaying = true, autoResumeEnabled = true, nowMs = 1_300L))
        assertEquals(FaceDownAction.AUTO_RESUME, faceDown.onSample(9.0f, isNearProximity = false, isPlaying = false, autoResumeEnabled = true, nowMs = 10_000L))

        // Pickup after >15s should NOT auto-resume
        faceDown.reset()
        assertEquals(FaceDownAction.NONE, faceDown.onSample(-9.5f, isNearProximity = true, isPlaying = true, autoResumeEnabled = true, nowMs = 0L))
        assertEquals(FaceDownAction.PAUSE, faceDown.onSample(-9.5f, isNearProximity = true, isPlaying = true, autoResumeEnabled = true, nowMs = 1_500L))
        assertEquals(FaceDownAction.NONE, faceDown.onSample(9.0f, isNearProximity = false, isPlaying = false, autoResumeEnabled = true, nowMs = 20_000L))
    }

    @Test
    fun `seek history undo stack, backup codec, and Whisper vocabulary prompt round-trip cleanly`() {
        val undo = SeekHistoryUndoStack(maxEntries = 3)
        assertNull(undo.recordJump(0, 10_000L, 10_000L, 0, 10_500L, 10_500L, SeekHistoryReason.MANUAL_SEEK)) // <1s ignored
        assertNotNull(undo.recordJump(0, 10_000L, 10_000L, 0, 50_000L, 50_000L, SeekHistoryReason.MANUAL_SEEK, "scrub"))
        assertNotNull(undo.recordJump(0, 50_000L, 50_000L, 1, 0L, 60_000L, SeekHistoryReason.CHAPTER_JUMP))
        assertNotNull(undo.recordJump(1, 0L, 60_000L, 1, 15_000L, 75_000L, SeekHistoryReason.BOOKMARK_JUMP))
        assertNotNull(undo.recordJump(1, 15_000L, 75_000L, 1, 5_000L, 65_000L, SeekHistoryReason.SMART_REWIND))
        assertEquals(3, undo.size())
        assertEquals(SeekHistoryReason.SMART_REWIND, undo.popUndo()?.reason)
        assertEquals(SeekHistoryReason.BOOKMARK_JUMP, undo.popUndo()?.reason)

        val notes = listOf(
            AudiobookCharacterNoteEntity(1L, "folder:b1", "Paul Atreides", "Heir", 10_000L, 1L, 1L),
            AudiobookCharacterNoteEntity(2L, "folder:b1", "Lady Jessica", "Mother", 25_000L, 1L, 1L),
            AudiobookCharacterNoteEntity(3L, "folder:b1", "paul atreides", "dup", 40_000L, 1L, 1L)
        )
        val encoded = SuiteBackupAudiobookCodec.encodeCharacterNotes(notes)
        val decoded = SuiteBackupAudiobookCodec.decodeCharacterNotes(encoded)
        assertEquals(3, decoded.size)
        assertEquals("Paul Atreides", decoded[0].characterName)
        assertEquals("Characters: Paul Atreides, Lady Jessica", AudiobookDao.buildWhisperVocabularyPrompt(notes))
    }

    private fun ebmlElem(id: Int, payload: ByteArray): ByteArray {
        val idBytes = when {
            id <= 0xFF -> byteArrayOf(id.toByte())
            id <= 0xFFFF -> byteArrayOf((id shr 8).toByte(), id.toByte())
            else -> byteArrayOf((id shr 24).toByte(), (id shr 16).toByte(), (id shr 8).toByte(), id.toByte())
        }
        val len = payload.size
        val sizeBytes = when {
            len < 127 -> byteArrayOf((0x80 or len).toByte())
            else -> byteArrayOf((0x40 or (len shr 8)).toByte(), (len and 0xFF).toByte())
        }
        return idBytes + sizeBytes + payload
    }

    private fun uIntBytes(value: Long): ByteArray {
        if (value == 0L) return byteArrayOf(0)
        val buf = ByteBuffer.allocate(8).putLong(value).array()
        val firstNonZero = buf.indexOfFirst { it != 0.toByte() }.coerceAtLeast(0)
        return buf.copyOfRange(firstNonZero, 8)
    }
}
