package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Persistent multi-file audiobook virtual timeline grouping a folder or single chaptered book
 * under one [bookKey] so `New` / `Started` / `Finished` shelves and cross-file resume progress
 * survive restarts and `.1337backup` v2 export/restore.
 */
@Entity(
    tableName = "audiobook_book_timelines",
    indices = [
        Index(value = ["bucketId"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class AudiobookBookTimelineEntity(
    @PrimaryKey val bookKey: String,
    val displayTitle: String,
    val bucketId: String,
    val authorOrFolder: String = "",
    val trackUrisJson: String = "[]",
    val trackDurationsMsJson: String = "[]",
    val totalDurationMs: Long = 0L,
    val currentTrackIndex: Int = 0,
    val globalPositionMs: Long = 0L,
    val statusOverride: String? = null,
    val coverUri: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Per-book character glossary note keyed by [bookKey]. Names are reusable for
 * Whisper Read-Along vocabulary priming.
 */
@Entity(
    tableName = "audiobook_character_notes",
    indices = [
        Index(value = ["bookKey", "firstTimestampMs"]),
        Index(value = ["bookKey", "characterName"])
    ]
)
data class AudiobookCharacterNoteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val bookKey: String,
    val characterName: String,
    val roleOrNotes: String = "",
    val firstTimestampMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface AudiobookDao {

    @Query("SELECT * FROM audiobook_book_timelines ORDER BY updatedAtMs DESC")
    fun observeAllTimelines(): Flow<List<AudiobookBookTimelineEntity>>

    @Query("SELECT * FROM audiobook_book_timelines ORDER BY updatedAtMs DESC")
    suspend fun getAllTimelines(): List<AudiobookBookTimelineEntity>

    @Query("SELECT * FROM audiobook_book_timelines WHERE bookKey = :bookKey LIMIT 1")
    suspend fun getTimeline(bookKey: String): AudiobookBookTimelineEntity?

    @Query("SELECT * FROM audiobook_book_timelines WHERE bookKey = :bookKey LIMIT 1")
    fun observeTimeline(bookKey: String): Flow<AudiobookBookTimelineEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimeline(entity: AudiobookBookTimelineEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTimelines(entities: List<AudiobookBookTimelineEntity>)

    @Query("DELETE FROM audiobook_book_timelines WHERE bookKey = :bookKey")
    suspend fun deleteTimeline(bookKey: String)

    @Query("DELETE FROM audiobook_book_timelines")
    suspend fun deleteAllTimelines()

    @Query("UPDATE audiobook_book_timelines SET statusOverride = :statusOverride, globalPositionMs = :globalPositionMs, currentTrackIndex = :trackIndex, updatedAtMs = :updatedAtMs WHERE bookKey = :bookKey")
    suspend fun updateTimelineProgressAndStatus(
        bookKey: String,
        statusOverride: String?,
        globalPositionMs: Long,
        trackIndex: Int,
        updatedAtMs: Long = System.currentTimeMillis()
    )

    @Query("SELECT * FROM audiobook_character_notes WHERE bookKey = :bookKey ORDER BY firstTimestampMs ASC, characterName COLLATE NOCASE ASC")
    fun observeNotesForBook(bookKey: String): Flow<List<AudiobookCharacterNoteEntity>>

    @Query("SELECT * FROM audiobook_character_notes WHERE bookKey = :bookKey ORDER BY firstTimestampMs ASC, characterName COLLATE NOCASE ASC")
    suspend fun getNotesForBook(bookKey: String): List<AudiobookCharacterNoteEntity>

    @Query("SELECT * FROM audiobook_character_notes ORDER BY bookKey ASC, firstTimestampMs ASC")
    suspend fun getAllCharacterNotes(): List<AudiobookCharacterNoteEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacterNote(note: AudiobookCharacterNoteEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCharacterNotes(notes: List<AudiobookCharacterNoteEntity>)

    @Query("DELETE FROM audiobook_character_notes WHERE id = :id")
    suspend fun deleteCharacterNoteById(id: Long)

    @Query("DELETE FROM audiobook_character_notes WHERE bookKey = :bookKey")
    suspend fun deleteNotesForBook(bookKey: String)

    @Query("DELETE FROM audiobook_character_notes")
    suspend fun deleteAllCharacterNotes()

    @Transaction
    suspend fun replaceTimelinesChunked(timelines: List<AudiobookBookTimelineEntity>, merge: Boolean) {
        if (!merge) deleteAllTimelines()
        timelines.chunked(400).forEach { chunk ->
            upsertTimelines(chunk)
        }
    }

    @Transaction
    suspend fun replaceCharacterNotesChunked(notes: List<AudiobookCharacterNoteEntity>, merge: Boolean) {
        if (!merge) deleteAllCharacterNotes()
        notes.chunked(400).forEach { chunk ->
            val sanitized = if (merge) chunk.map { it.copy(id = 0L) } else chunk
            upsertCharacterNotes(sanitized)
        }
    }

    companion object {
        /**
         * Formats saved character names into a concise Whisper initial prompt / vocabulary primer.
         */
        fun buildWhisperVocabularyPrompt(notes: List<AudiobookCharacterNoteEntity>, maxChars: Int = 400): String {
            if (notes.isEmpty() || maxChars <= 0) return ""
            val distinctNames = notes.asSequence()
                .map { it.characterName.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .toList()
            if (distinctNames.isEmpty()) return ""
            val sb = StringBuilder("Characters: ")
            var added = 0
            for (name in distinctNames) {
                val sep = if (added == 0) "" else ", "
                if (sb.length + sep.length + name.length > maxChars) break
                sb.append(sep).append(name)
                added++
            }
            return if (added == 0) "" else sb.toString()
        }
    }
}
