package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Offline Room queue for Audiobookshelf playback progress & bookmark mutations.
 * Each row carries [clientUpdatedAtMs] so reconciliation on reconnect never clobbers
 * newer remote server progress.
 */
@Entity(
    tableName = "abs_pending_sync",
    indices = [
        Index(value = ["serverId", "createdAtMs"]),
        Index(value = ["serverId", "itemId", "actionType"])
    ]
)
data class AudiobookshelfPendingSyncEntity(
    @androidx.room.PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val serverId: String,
    val itemId: String,
    val sessionId: String = "",
    val actionType: String,
    val currentTimeMs: Long = 0L,
    val durationMs: Long = 0L,
    val timeListenedMs: Long = 0L,
    val isFinished: Boolean = false,
    val bookmarkTimeSec: Double = 0.0,
    val bookmarkTitle: String = "",
    val clientUpdatedAtMs: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis()
) {
    companion object {
        const val ACTION_PROGRESS = "PROGRESS"
        const val ACTION_BOOKMARK_UPSERT = "BOOKMARK_UPSERT"
        const val ACTION_BOOKMARK_DELETE = "BOOKMARK_DELETE"
    }
}

/**
 * Offline-pinned Audiobookshelf book metadata (single `.m4b` or multi-file audio folder) stored
 * inside `filesDir/abs_offline_cache/<serverId>/<itemHash>/`.
 */
@Entity(
    tableName = "abs_pinned_books",
    primaryKeys = ["serverId", "itemId"],
    indices = [
        Index(value = ["serverId", "lastAccessedAtMs"])
    ]
)
data class AudiobookshelfPinnedBookEntity(
    val serverId: String,
    val itemId: String,
    val libraryId: String = "",
    val title: String,
    val subtitle: String = "",
    val authorName: String = "",
    val narratorName: String = "",
    val seriesName: String = "",
    val seriesSequence: String = "",
    val description: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val localDirPath: String,
    val tracksJson: String = "[]",
    val chaptersJson: String = "[]",
    val resumePositionMs: Long = 0L,
    val isFinished: Boolean = false,
    val updatedAtMs: Long = 0L,
    val pinnedAtMs: Long = System.currentTimeMillis(),
    val lastAccessedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface AudiobookshelfDao {

    @Query("SELECT * FROM abs_pending_sync WHERE serverId = :serverId ORDER BY createdAtMs ASC, id ASC")
    suspend fun getPendingSyncOrdered(serverId: String): List<AudiobookshelfPendingSyncEntity>

    @Query("SELECT * FROM abs_pending_sync WHERE serverId = :serverId AND itemId = :itemId ORDER BY clientUpdatedAtMs DESC, id DESC")
    suspend fun getPendingSyncForItem(serverId: String, itemId: String): List<AudiobookshelfPendingSyncEntity>

    @Query("SELECT COUNT(*) FROM abs_pending_sync WHERE serverId = :serverId")
    fun observePendingSyncCount(serverId: String): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingSync(entity: AudiobookshelfPendingSyncEntity): Long

    @Query("DELETE FROM abs_pending_sync WHERE id = :id")
    suspend fun deletePendingSyncById(id: Long)

    @Query("DELETE FROM abs_pending_sync WHERE serverId = :serverId AND itemId = :itemId AND actionType = :actionType")
    suspend fun deletePendingSyncForItemAndAction(serverId: String, itemId: String, actionType: String)

    @Query(
        "DELETE FROM abs_pending_sync WHERE serverId = :serverId AND itemId = :itemId " +
            "AND actionType IN (:actionTypes) AND ABS(bookmarkTimeSec - :bookmarkTimeSec) < 1.0"
    )
    suspend fun deleteCoalescedBookmarkActions(
        serverId: String,
        itemId: String,
        actionTypes: List<String>,
        bookmarkTimeSec: Double
    )

    @Query("DELETE FROM abs_pending_sync WHERE serverId = :serverId")
    suspend fun clearPendingSyncForServer(serverId: String)

    @Query("SELECT * FROM abs_pinned_books WHERE serverId = :serverId ORDER BY lastAccessedAtMs DESC")
    fun observePinnedBooks(serverId: String): Flow<List<AudiobookshelfPinnedBookEntity>>

    @Query("SELECT * FROM abs_pinned_books WHERE serverId = :serverId ORDER BY lastAccessedAtMs DESC")
    suspend fun getAllPinnedBooks(serverId: String): List<AudiobookshelfPinnedBookEntity>

    @Query("SELECT * FROM abs_pinned_books WHERE serverId = :serverId AND itemId = :itemId LIMIT 1")
    suspend fun getPinnedBook(serverId: String, itemId: String): AudiobookshelfPinnedBookEntity?

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM abs_pinned_books WHERE serverId = :serverId")
    suspend fun sumPinnedBytes(serverId: String): Long

    @Query("SELECT COUNT(*) FROM abs_pinned_books WHERE serverId = :serverId")
    suspend fun countPinnedBooks(serverId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPinnedBook(entity: AudiobookshelfPinnedBookEntity)

    @Query(
        "UPDATE abs_pinned_books SET resumePositionMs = :positionMs, isFinished = :isFinished, " +
            "updatedAtMs = :updatedAtMs, lastAccessedAtMs = :accessedAtMs " +
            "WHERE serverId = :serverId AND itemId = :itemId"
    )
    suspend fun updatePinnedProgress(
        serverId: String,
        itemId: String,
        positionMs: Long,
        isFinished: Boolean,
        updatedAtMs: Long,
        accessedAtMs: Long
    )

    @Query("UPDATE abs_pinned_books SET lastAccessedAtMs = :accessedAtMs WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun touchPinnedBook(serverId: String, itemId: String, accessedAtMs: Long)

    @Query("DELETE FROM abs_pinned_books WHERE serverId = :serverId AND itemId = :itemId")
    suspend fun deletePinnedBook(serverId: String, itemId: String)

    @Query("DELETE FROM abs_pinned_books WHERE serverId = :serverId")
    suspend fun clearPinnedForServer(serverId: String)
}
