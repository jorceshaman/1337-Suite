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
 * Persistent per-file audiobook & long-form media resume state keyed by [mediaUri],
 * with an indexed [bucketId] so folders with multiple audiobooks preserve independent
 * resume positions, playback speeds (`0.5x`–`3.0x`), and pause timestamps (for 8s Smart Rewind
 * after pauses exceeding 10 minutes).
 */
@Entity(
    tableName = "playback_progress",
    indices = [
        Index(value = ["bucketId"]),
        Index(value = ["updatedAtMs"]),
        Index(value = ["bucketId", "updatedAtMs"])
    ]
)
data class PlaybackProgressEntity(
    @PrimaryKey val mediaUri: String,
    val bucketId: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val playbackSpeed: Float = 1.0f,
    val lastPausedAtEpochMs: Long = 0L,
    val isAudiobookMode: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Timestamped user bookmarks for audiobooks and long-form audio sessions.
 */
@Entity(
    tableName = "audiobook_bookmarks",
    indices = [
        Index(value = ["mediaUri", "positionMs"])
    ]
)
data class AudiobookBookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val mediaUri: String,
    val positionMs: Long,
    val label: String,
    val chapterTitle: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

@Dao
interface PlaybackProgressDao {
    @Query("SELECT * FROM playback_progress WHERE mediaUri = :mediaUri LIMIT 1")
    fun observeForMedia(mediaUri: String): Flow<PlaybackProgressEntity?>

    @Query("SELECT * FROM playback_progress WHERE mediaUri = :mediaUri LIMIT 1")
    suspend fun getForMedia(mediaUri: String): PlaybackProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE bucketId = :bucketId ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeLatestForBucket(bucketId: String): Flow<PlaybackProgressEntity?>

    @Query("SELECT * FROM playback_progress WHERE bucketId = :bucketId ORDER BY updatedAtMs DESC LIMIT 1")
    suspend fun getLatestForBucket(bucketId: String): PlaybackProgressEntity?

    @Query("SELECT * FROM playback_progress WHERE bucketId = :bucketId ORDER BY updatedAtMs DESC")
    suspend fun getAllForBucket(bucketId: String): List<PlaybackProgressEntity>

    @Query("SELECT * FROM playback_progress ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<PlaybackProgressEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: PlaybackProgressEntity)

    @Query("DELETE FROM playback_progress WHERE mediaUri = :mediaUri")
    suspend fun clearMedia(mediaUri: String)

    @Query("DELETE FROM playback_progress WHERE bucketId = :bucketId")
    suspend fun clearBucket(bucketId: String)

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getForMedia(oldUri) ?: return
        upsert(existing.copy(mediaUri = newUri))
        clearMedia(oldUri)
    }
}

@Dao
interface AudiobookBookmarkDao {
    @Query("SELECT * FROM audiobook_bookmarks WHERE mediaUri = :mediaUri ORDER BY positionMs ASC")
    fun observeForMedia(mediaUri: String): Flow<List<AudiobookBookmarkEntity>>

    @Query("SELECT * FROM audiobook_bookmarks WHERE mediaUri = :mediaUri ORDER BY positionMs ASC")
    suspend fun getForMedia(mediaUri: String): List<AudiobookBookmarkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookmark: AudiobookBookmarkEntity): Long

    @Query("DELETE FROM audiobook_bookmarks WHERE id = :bookmarkId")
    suspend fun deleteById(bookmarkId: Long)

    @Query("DELETE FROM audiobook_bookmarks WHERE mediaUri = :mediaUri")
    suspend fun deleteAllForMedia(mediaUri: String)

    @Transaction
    suspend fun migrateUri(oldUri: String, newUri: String) {
        if (oldUri == newUri || oldUri.isBlank() || newUri.isBlank()) return
        val existing = getForMedia(oldUri)
        if (existing.isEmpty()) return
        existing.forEach { bookmark ->
            insert(bookmark.copy(id = 0L, mediaUri = newUri))
        }
        deleteAllForMedia(oldUri)
    }
}
