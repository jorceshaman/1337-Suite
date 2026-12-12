package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.data.local.NextcloudDao
import com.danielsapps.suite1337.data.local.NextcloudNoteCacheEntity
import com.danielsapps.suite1337.data.local.NextcloudPendingNoteSaveEntity
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

sealed interface NoteSaveOutcome {
    data class SavedOnline(val note: NextcloudNote) : NoteSaveOutcome
    data class SavedOfflineQueued(val note: NextcloudNote) : NoteSaveOutcome
}

data class NoteFlushResult(
    val syncedCount: Int,
    val remainingCount: Int,
    val conflicts: List<NextcloudNote> = emptyList()
)

/**
 * Offline-resilient Nextcloud Notes repository backed by Room (`nextcloud_notes_cache` and
 * `nextcloud_notes_pending_saves`), ETag `If-Match` conflict protection, and automatic flush on
 * [NetworkChangeMonitor] recovery.
 */
class NextcloudNotesRepository(
    private val ocsClient: NextcloudOcsClient,
    private val nextcloudDao: NextcloudDao,
    networkChangeMonitor: NetworkChangeMonitor? = null,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val localTempIdGen = AtomicLong(-clockMs())

    val notesFlow: Flow<List<NextcloudNote>> = nextcloudDao.observeNotes().map { rows ->
        rows.map { it.toDomain() }
    }

    val pendingSaveCountFlow: Flow<Int> = nextcloudDao.observePendingNoteSaves().map { it.size }

    init {
        networkChangeMonitor?.registerWakeQueueListener { topology ->
            if (topology.hasAnyNetwork) {
                scope.launch { runCatching { flushPendingSaves() } }
            }
        }
    }

    suspend fun getCachedNotes(): List<NextcloudNote> =
        nextcloudDao.getAllNotes().map { it.toDomain() }

    suspend fun getCachedNote(noteId: Long): NextcloudNote? =
        nextcloudDao.getNoteById(noteId)?.toDomain()

    suspend fun refreshNotes(): List<NextcloudNote> {
        val remoteNotes = ocsClient.listNotes()
        val pendingIds = nextcloudDao.getPendingNoteSaves().map { it.noteId }.toSet()
        val now = clockMs()
        val merged = remoteNotes.mapNotNull { remote ->
            if (remote.id in pendingIds) {
                // Keep unsynced local draft intact until flushed or resolved
                nextcloudDao.getNoteById(remote.id)
            } else {
                remote.toEntity(hasPendingOfflineSave = false, updatedAtMs = now)
            }
        }
        nextcloudDao.upsertNotes(merged)
        return nextcloudDao.getAllNotes().map { it.toDomain() }
    }

    suspend fun createNote(
        title: String,
        content: String,
        category: String = "",
        favorite: Boolean = false
    ): NoteSaveOutcome {
        val cleanTitle = title.trim().ifBlank { content.lineSequence().firstOrNull()?.take(60)?.trim().orEmpty().ifBlank { "Untitled" } }
        return try {
            val created = ocsClient.createNote(cleanTitle, content, category.trim(), favorite)
            nextcloudDao.upsertNote(created.toEntity(hasPendingOfflineSave = false, updatedAtMs = clockMs()))
            NoteSaveOutcome.SavedOnline(created)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: IOException) {
            if (err is NextcloudOcsException && err.httpStatusCode in 400..499 && err.httpStatusCode != 408) {
                throw err
            }
            val tempId = localTempIdGen.decrementAndGet()
            val nowSec = clockMs() / 1000L
            val localNote = NextcloudNote(
                id = tempId,
                title = cleanTitle,
                content = content,
                category = category.trim(),
                favorite = favorite,
                modifiedEpochSec = nowSec,
                etag = "",
                hasPendingOfflineSave = true
            )
            nextcloudDao.upsertNote(localNote.toEntity(hasPendingOfflineSave = true, updatedAtMs = clockMs()))
            nextcloudDao.upsertPendingNoteSave(
                NextcloudPendingNoteSaveEntity(
                    queueId = "create:$tempId",
                    noteId = tempId,
                    isNewNote = true,
                    title = cleanTitle,
                    content = content,
                    category = category.trim(),
                    favorite = favorite,
                    baseEtag = "",
                    queuedAtMs = clockMs()
                )
            )
            NoteSaveOutcome.SavedOfflineQueued(localNote)
        }
    }

    suspend fun saveNote(
        noteId: Long,
        title: String,
        content: String,
        category: String,
        favorite: Boolean,
        baseEtag: String?,
        forceOverwrite: Boolean = false
    ): NoteSaveOutcome {
        val effectiveTitle = title.trim().ifBlank {
            content.lineSequence().firstOrNull()?.take(60)?.trim().orEmpty().ifBlank { "Untitled" }
        }
        val cleanCategory = category.trim()
        if (noteId < 0L) {
            val nowSec = clockMs() / 1000L
            val localNote = NextcloudNote(
                id = noteId,
                title = effectiveTitle,
                content = content,
                category = cleanCategory,
                favorite = favorite,
                modifiedEpochSec = nowSec,
                etag = "",
                hasPendingOfflineSave = true
            )
            nextcloudDao.upsertNote(localNote.toEntity(hasPendingOfflineSave = true, updatedAtMs = clockMs()))
            nextcloudDao.upsertPendingNoteSave(
                NextcloudPendingNoteSaveEntity(
                    queueId = "create:$noteId",
                    noteId = noteId,
                    isNewNote = true,
                    title = effectiveTitle,
                    content = content,
                    category = cleanCategory,
                    favorite = favorite,
                    baseEtag = "",
                    queuedAtMs = clockMs()
                )
            )
            return NoteSaveOutcome.SavedOfflineQueued(localNote)
        }

        return try {
            val updated = ocsClient.updateNote(
                noteId = noteId,
                title = effectiveTitle,
                content = content,
                category = cleanCategory,
                favorite = favorite,
                ifMatchEtag = if (forceOverwrite) null else baseEtag
            )
            nextcloudDao.deletePendingNoteSavesForNote(noteId)
            nextcloudDao.upsertNote(updated.toEntity(hasPendingOfflineSave = false, updatedAtMs = clockMs()))
            NoteSaveOutcome.SavedOnline(updated)
        } catch (conflict: NextcloudEtagConflictException) {
            throw conflict
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: IOException) {
            if (err is NextcloudOcsException && err.httpStatusCode in 400..499 && err.httpStatusCode != 408) {
                throw err
            }
            val nowMs = clockMs()
            val queuedNote = NextcloudNote(
                id = noteId,
                title = effectiveTitle,
                content = content,
                category = cleanCategory,
                favorite = favorite,
                modifiedEpochSec = nowMs / 1000L,
                etag = baseEtag.orEmpty(),
                hasPendingOfflineSave = true
            )
            nextcloudDao.upsertNote(queuedNote.toEntity(hasPendingOfflineSave = true, updatedAtMs = nowMs))
            nextcloudDao.upsertPendingNoteSave(
                NextcloudPendingNoteSaveEntity(
                    queueId = "update:$noteId",
                    noteId = noteId,
                    isNewNote = false,
                    title = effectiveTitle,
                    content = content,
                    category = cleanCategory,
                    favorite = favorite,
                    baseEtag = baseEtag.orEmpty(),
                    queuedAtMs = nowMs
                )
            )
            NoteSaveOutcome.SavedOfflineQueued(queuedNote)
        }
    }

    suspend fun reloadNoteFromServer(noteId: Long): NextcloudNote {
        val serverNote = ocsClient.getNote(noteId)
        nextcloudDao.deletePendingNoteSavesForNote(noteId)
        nextcloudDao.upsertNote(serverNote.toEntity(hasPendingOfflineSave = false, updatedAtMs = clockMs()))
        return serverNote
    }

    suspend fun deleteNote(noteId: Long): Boolean {
        nextcloudDao.deletePendingNoteSavesForNote(noteId)
        nextcloudDao.deleteNoteById(noteId)
        return if (noteId < 0L) true else ocsClient.deleteNote(noteId)
    }

    suspend fun flushPendingSaves(): NoteFlushResult {
        val pending = nextcloudDao.getPendingNoteSaves()
        if (pending.isEmpty()) return NoteFlushResult(0, 0)
        var synced = 0
        val conflicts = ArrayList<NextcloudNote>()
        for (item in pending) {
            try {
                if (item.isNewNote || item.noteId < 0L) {
                    val created = ocsClient.createNote(item.title, item.content, item.category, item.favorite)
                    nextcloudDao.deletePendingNoteSave(item.queueId)
                    nextcloudDao.deleteNoteById(item.noteId)
                    nextcloudDao.upsertNote(created.toEntity(hasPendingOfflineSave = false, updatedAtMs = clockMs()))
                    synced++
                } else {
                    val updated = ocsClient.updateNote(
                        noteId = item.noteId,
                        title = item.title,
                        content = item.content,
                        category = item.category,
                        favorite = item.favorite,
                        ifMatchEtag = item.baseEtag.takeIf { it.isNotBlank() }
                    )
                    nextcloudDao.deletePendingNoteSave(item.queueId)
                    nextcloudDao.upsertNote(updated.toEntity(hasPendingOfflineSave = false, updatedAtMs = clockMs()))
                    synced++
                }
            } catch (_: NextcloudEtagConflictException) {
                nextcloudDao.getNoteById(item.noteId)?.let { conflicts += it.toDomain() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Keep queued until network recovers
            }
        }
        val remaining = nextcloudDao.getPendingNoteSaves().size
        return NoteFlushResult(syncedCount = synced, remainingCount = remaining, conflicts = conflicts)
    }

    suspend fun clearAllLocalCache() {
        nextcloudDao.clearPendingNoteSaves()
        nextcloudDao.clearNotesCache()
    }

    private fun NextcloudNoteCacheEntity.toDomain(): NextcloudNote = NextcloudNote(
        id = noteId,
        title = title,
        content = content,
        category = category,
        favorite = favorite,
        modifiedEpochSec = modifiedEpochSec,
        etag = etag,
        readonly = readonly,
        hasPendingOfflineSave = hasPendingOfflineSave
    )

    private fun NextcloudNote.toEntity(hasPendingOfflineSave: Boolean, updatedAtMs: Long): NextcloudNoteCacheEntity =
        NextcloudNoteCacheEntity(
            noteId = id,
            title = title,
            content = content,
            category = category,
            favorite = favorite,
            modifiedEpochSec = modifiedEpochSec,
            etag = etag,
            readonly = readonly,
            hasPendingOfflineSave = hasPendingOfflineSave,
            updatedAtMs = updatedAtMs
        )
}
