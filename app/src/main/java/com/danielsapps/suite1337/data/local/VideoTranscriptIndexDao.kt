package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction

/**
 * Timestamped spoken-word subtitle/transcript cue indexed for instant offline video dialogue search.
 */
@Entity(
    tableName = "video_transcript_index",
    indices = [
        Index(value = ["uri"]),
        Index(value = ["uri", "startMs"])
    ]
)
data class VideoTranscriptIndexEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val uri: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val languageCode: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface VideoTranscriptIndexDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(cues: List<VideoTranscriptIndexEntity>)

    @Query("DELETE FROM video_transcript_index WHERE uri = :uri")
    suspend fun deleteByUri(uri: String)

    @Transaction
    suspend fun replaceForUri(uri: String, cues: List<VideoTranscriptIndexEntity>) {
        deleteByUri(uri)
        if (cues.isNotEmpty()) {
            RoomBatchChunker.forEachChunk(cues) { chunk -> insertAll(chunk) }
        }
    }

    @Query(
        "SELECT * FROM video_transcript_index " +
            "WHERE LOWER(text) LIKE '%' || LOWER(:query) || '%' " +
            "ORDER BY startMs ASC LIMIT :limit"
    )
    suspend fun searchSpokenCues(query: String, limit: Int = 500): List<VideoTranscriptIndexEntity>

    @Query(
        "SELECT DISTINCT uri FROM video_transcript_index " +
            "WHERE LOWER(text) LIKE '%' || LOWER(:query) || '%' LIMIT :limit"
    )
    suspend fun getUrisMatchingQuery(query: String, limit: Int = 2_000): List<String>

    @Query("SELECT * FROM video_transcript_index WHERE uri = :uri ORDER BY startMs ASC")
    suspend fun getByUri(uri: String): List<VideoTranscriptIndexEntity>

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getByUri(oldUri)
        if (existing.isEmpty()) return
        deleteByUri(oldUri)
        deleteByUri(newUri)
        insertAll(existing.map { it.copy(id = 0L, uri = newUri) })
    }
}
