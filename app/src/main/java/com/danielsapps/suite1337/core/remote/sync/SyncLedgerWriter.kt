package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections

/**
 * Buffers ledger upserts/deletes produced while transfers run and writes them to Room in chunked
 * batches. Ledger rows describe transfers that already happened on disk or remote, so every flush
 * runs under [NonCancellable] and re-queues its batch at the head of the buffer when the DAO write
 * fails, so the next run never mistakes finished files for brand-new conflicts.
 */
internal class SyncLedgerWriter(
    private val folderSyncDao: FolderSyncDao,
    private val profileId: String,
    private val flushThreshold: Int = FLUSH_THRESHOLD,
    private val ledgerPrefix: String = ""
) {
    private val pendingUpserts = Collections.synchronizedList(mutableListOf<SyncStateLedgerEntity>())
    private val pendingDeletes = Collections.synchronizedList(mutableListOf<String>())
    private val flushMutex = Mutex()

    fun enqueueUpsert(entity: SyncStateLedgerEntity) {
        val scoped = if (ledgerPrefix.isEmpty() || entity.relativePath.startsWith(ledgerPrefix)) {
            entity
        } else {
            entity.copy(relativePath = "$ledgerPrefix${entity.relativePath}")
        }
        pendingUpserts.add(scoped)
    }

    fun enqueueDelete(relativePath: String) {
        val scoped = if (ledgerPrefix.isEmpty() || relativePath.startsWith(ledgerPrefix)) {
            relativePath
        } else {
            "$ledgerPrefix$relativePath"
        }
        pendingDeletes.add(scoped)
    }

    val pendingUpsertCount: Int get() = pendingUpserts.size
    val pendingDeleteCount: Int get() = pendingDeletes.size

    /** Writes buffered rows once a buffer reaches the threshold, or unconditionally when [force] is set. */
    suspend fun flush(force: Boolean = false) {
        withContext(NonCancellable) {
            flushMutex.withLock {
                val toUpsert = synchronized(pendingUpserts) {
                    if (force || pendingUpserts.size >= flushThreshold) {
                        val copy = pendingUpserts.toList()
                        pendingUpserts.clear()
                        copy
                    } else emptyList()
                }
                if (toUpsert.isNotEmpty()) {
                    try {
                        folderSyncDao.upsertLedgerEntriesChunked(toUpsert)
                    } catch (t: Throwable) {
                        pendingUpserts.addAll(0, toUpsert)
                        throw t
                    }
                }
                val toDelete = synchronized(pendingDeletes) {
                    if (force || pendingDeletes.size >= flushThreshold) {
                        val copy = pendingDeletes.toList()
                        pendingDeletes.clear()
                        copy
                    } else emptyList()
                }
                if (toDelete.isNotEmpty()) {
                    try {
                        folderSyncDao.deleteLedgerPathsChunked(profileId, toDelete)
                    } catch (t: Throwable) {
                        pendingDeletes.addAll(0, toDelete)
                        throw t
                    }
                }
            }
        }
    }

    companion object {
        const val FLUSH_THRESHOLD = 40
    }
}
