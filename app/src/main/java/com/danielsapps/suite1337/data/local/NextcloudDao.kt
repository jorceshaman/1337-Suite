package com.danielsapps.suite1337.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

@Entity(
    tableName = "nextcloud_chunk_sessions",
    indices = [
        Index(value = ["destinationPath"]),
        Index(value = ["updatedAtMs"])
    ]
)
data class NextcloudChunkSessionEntity(
    @PrimaryKey val sessionKey: String,
    val transferUuid: String,
    val destinationPath: String,
    val totalBytes: Long,
    val lastModifiedMs: Long,
    val completedChunks: Int = 0,
    val bytesUploaded: Long = 0L,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "nextcloud_notes_cache",
    indices = [
        Index(value = ["category"]),
        Index(value = ["favorite", "modifiedEpochSec"])
    ]
)
data class NextcloudNoteCacheEntity(
    @PrimaryKey val noteId: Long,
    val title: String,
    val content: String,
    val category: String = "",
    val favorite: Boolean = false,
    val modifiedEpochSec: Long = 0L,
    val etag: String = "",
    val readonly: Boolean = false,
    val hasPendingOfflineSave: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "nextcloud_notes_pending_saves",
    indices = [
        Index(value = ["noteId"]),
        Index(value = ["queuedAtMs"])
    ]
)
data class NextcloudPendingNoteSaveEntity(
    @PrimaryKey val queueId: String,
    val noteId: Long,
    val isNewNote: Boolean = false,
    val title: String,
    val content: String,
    val category: String = "",
    val favorite: Boolean = false,
    val baseEtag: String = "",
    val queuedAtMs: Long = System.currentTimeMillis()
)

@Dao
interface NextcloudDao {
    // ---- Chunked Upload v2 Resume Sessions ----
    @Query("SELECT * FROM nextcloud_chunk_sessions WHERE sessionKey = :sessionKey LIMIT 1")
    suspend fun getChunkSession(sessionKey: String): NextcloudChunkSessionEntity?

    @Query("SELECT * FROM nextcloud_chunk_sessions WHERE transferUuid = :transferUuid LIMIT 1")
    suspend fun getChunkSessionByUuid(transferUuid: String): NextcloudChunkSessionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChunkSession(entity: NextcloudChunkSessionEntity)

    @Query("DELETE FROM nextcloud_chunk_sessions WHERE sessionKey = :sessionKey")
    suspend fun deleteChunkSession(sessionKey: String)

    @Query("DELETE FROM nextcloud_chunk_sessions WHERE transferUuid = :transferUuid")
    suspend fun deleteChunkSessionByUuid(transferUuid: String)

    @Query("DELETE FROM nextcloud_chunk_sessions WHERE updatedAtMs < :olderThanMs")
    suspend fun pruneStaleChunkSessions(olderThanMs: Long): Int

    @Query("DELETE FROM nextcloud_chunk_sessions")
    suspend fun clearChunkSessions()

    // ---- Nextcloud Notes Cache ----
    @Query("SELECT * FROM nextcloud_notes_cache ORDER BY favorite DESC, modifiedEpochSec DESC, noteId DESC")
    fun observeNotes(): Flow<List<NextcloudNoteCacheEntity>>

    @Query("SELECT * FROM nextcloud_notes_cache ORDER BY favorite DESC, modifiedEpochSec DESC, noteId DESC")
    suspend fun getAllNotes(): List<NextcloudNoteCacheEntity>

    @Query("SELECT * FROM nextcloud_notes_cache WHERE noteId = :noteId LIMIT 1")
    suspend fun getNoteById(noteId: Long): NextcloudNoteCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNote(entity: NextcloudNoteCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNotes(entities: List<NextcloudNoteCacheEntity>)

    @Query("DELETE FROM nextcloud_notes_cache WHERE noteId = :noteId")
    suspend fun deleteNoteById(noteId: Long)

    @Query("DELETE FROM nextcloud_notes_cache")
    suspend fun clearNotesCache()

    // ---- Nextcloud Notes Offline Save Queue ----
    @Query("SELECT * FROM nextcloud_notes_pending_saves ORDER BY queuedAtMs ASC")
    fun observePendingNoteSaves(): Flow<List<NextcloudPendingNoteSaveEntity>>

    @Query("SELECT * FROM nextcloud_notes_pending_saves ORDER BY queuedAtMs ASC")
    suspend fun getPendingNoteSaves(): List<NextcloudPendingNoteSaveEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingNoteSave(entity: NextcloudPendingNoteSaveEntity)

    @Query("DELETE FROM nextcloud_notes_pending_saves WHERE queueId = :queueId")
    suspend fun deletePendingNoteSave(queueId: String)

    @Query("DELETE FROM nextcloud_notes_pending_saves WHERE noteId = :noteId")
    suspend fun deletePendingNoteSavesForNote(noteId: Long)

    @Query("DELETE FROM nextcloud_notes_pending_saves")
    suspend fun clearPendingNoteSaves()
}

class InMemoryNextcloudDao : NextcloudDao {
    private val sessions = MutableStateFlow<Map<String, NextcloudChunkSessionEntity>>(emptyMap())
    private val notes = MutableStateFlow<Map<Long, NextcloudNoteCacheEntity>>(emptyMap())
    private val pendingSaves = MutableStateFlow<Map<String, NextcloudPendingNoteSaveEntity>>(emptyMap())

    override suspend fun getChunkSession(sessionKey: String): NextcloudChunkSessionEntity? =
        sessions.value[sessionKey]

    override suspend fun getChunkSessionByUuid(transferUuid: String): NextcloudChunkSessionEntity? =
        sessions.value.values.firstOrNull { it.transferUuid == transferUuid }

    override suspend fun upsertChunkSession(entity: NextcloudChunkSessionEntity) {
        sessions.update { it + (entity.sessionKey to entity) }
    }

    override suspend fun deleteChunkSession(sessionKey: String) {
        sessions.update { it - sessionKey }
    }

    override suspend fun deleteChunkSessionByUuid(transferUuid: String) {
        sessions.update { map -> map.filterValues { it.transferUuid != transferUuid } }
    }

    override suspend fun pruneStaleChunkSessions(olderThanMs: Long): Int {
        var removed = 0
        sessions.update { map ->
            val kept = map.filterValues { it.updatedAtMs >= olderThanMs }
            removed = map.size - kept.size
            kept
        }
        return removed
    }

    override suspend fun clearChunkSessions() {
        sessions.value = emptyMap()
    }

    override fun observeNotes(): Flow<List<NextcloudNoteCacheEntity>> =
        notes.map { map ->
            map.values.sortedWith(
                compareByDescending<NextcloudNoteCacheEntity> { it.favorite }
                    .thenByDescending { it.modifiedEpochSec }
                    .thenByDescending { it.noteId }
            )
        }

    override suspend fun getAllNotes(): List<NextcloudNoteCacheEntity> =
        notes.value.values.sortedWith(
            compareByDescending<NextcloudNoteCacheEntity> { it.favorite }
                .thenByDescending { it.modifiedEpochSec }
                .thenByDescending { it.noteId }
        )

    override suspend fun getNoteById(noteId: Long): NextcloudNoteCacheEntity? =
        notes.value[noteId]

    override suspend fun upsertNote(entity: NextcloudNoteCacheEntity) {
        notes.update { it + (entity.noteId to entity) }
    }

    override suspend fun upsertNotes(entities: List<NextcloudNoteCacheEntity>) {
        notes.update { current ->
            val next = current.toMutableMap()
            entities.forEach { next[it.noteId] = it }
            next
        }
    }

    override suspend fun deleteNoteById(noteId: Long) {
        notes.update { it - noteId }
    }

    override suspend fun clearNotesCache() {
        notes.value = emptyMap()
    }

    override fun observePendingNoteSaves(): Flow<List<NextcloudPendingNoteSaveEntity>> =
        pendingSaves.map { map -> map.values.sortedBy { it.queuedAtMs } }

    override suspend fun getPendingNoteSaves(): List<NextcloudPendingNoteSaveEntity> =
        pendingSaves.value.values.sortedBy { it.queuedAtMs }

    override suspend fun upsertPendingNoteSave(entity: NextcloudPendingNoteSaveEntity) {
        pendingSaves.update { it + (entity.queueId to entity) }
    }

    override suspend fun deletePendingNoteSave(queueId: String) {
        pendingSaves.update { it - queueId }
    }

    override suspend fun deletePendingNoteSavesForNote(noteId: Long) {
        pendingSaves.update { map -> map.filterValues { it.noteId != noteId } }
    }

    override suspend fun clearPendingNoteSaves() {
        pendingSaves.value = emptyMap()
    }
}
