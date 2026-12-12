package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.core.player.PlaybackProgressStore
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.data.local.AudiobookshelfDao
import com.danielsapps.suite1337.data.local.AudiobookshelfPendingSyncEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

enum class AbsManualSyncOutcome {
    REMOTE_NEWER_APPLIED,
    LOCAL_NEWER_PUSHED,
    IN_SYNC,
    QUEUED_OFFLINE
}

/**
 * Coordinates 2-way Audiobookshelf playback session sync (`/api/items/{id}/play`,
 * `/api/session/{id}/sync`, `/api/me/progress/{id}`) and bookmarks with [PlaybackProgressStore].
 * Uses [AudiobookshelfProgressReconciler] so stale Room-queued offline sessions never clobber
 * newer remote server progress.
 */
class AudiobookshelfSessionSyncManager(
    private val apiClient: AudiobookshelfApiClient,
    private val absDao: AudiobookshelfDao,
    private val progressStore: PlaybackProgressStore,
    private val endpointResolver: TwoTierEndpointResolver? = null,
    private val serverId: String = AudiobookshelfProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val flushMutex = Mutex()
    private val activeSessionIds = ConcurrentHashMap<String, String>()
    private val lastSyncTimestampByItem = ConcurrentHashMap<String, Long>()

    fun observePendingCount() = absDao.observePendingSyncCount(serverId)

    fun canonicalProgressKey(itemId: String): String = "abs_book:$serverId:$itemId"

    suspend fun startSession(itemId: String): AudiobookshelfPlaybackSession? = withContext(Dispatchers.IO) {
        if (!isServerReachable()) return@withContext null
        runCatching {
            val session = apiClient.startPlaybackSession(itemId)
            activeSessionIds[itemId] = session.sessionId
            lastSyncTimestampByItem[itemId] = clockMs()
            session
        }.getOrNull()
    }

    suspend fun recordProgressUpdate(
        itemId: String,
        title: String,
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        isFinished: Boolean,
        markPausedNow: Boolean,
        sessionIdOverride: String? = null
    ) = withContext(Dispatchers.IO) {
        val now = clockMs()
        val lastAt = lastSyncTimestampByItem.put(itemId, now) ?: now
        val deltaListened = (now - lastAt).coerceIn(0L, 60_000L)
        val key = canonicalProgressKey(itemId)

        progressStore.saveProgress(
            mediaUri = key,
            bucketId = "abs:$serverId",
            title = title,
            positionMs = positionMs,
            durationMs = durationMs,
            playbackSpeed = playbackSpeed,
            isAudiobookMode = true,
            markPausedNow = markPausedNow,
            nowEpochMs = now
        )
        runCatching {
            absDao.updatePinnedProgress(
                serverId = serverId,
                itemId = itemId,
                positionMs = positionMs.coerceAtLeast(0L),
                isFinished = isFinished,
                updatedAtMs = now,
                accessedAtMs = now
            )
        }

        val sessionId = sessionIdOverride?.takeIf { it.isNotBlank() } ?: activeSessionIds[itemId].orEmpty()
        val sent = isServerReachable() && runCatching {
            if (sessionId.isNotBlank()) {
                if (markPausedNow) {
                    apiClient.closeSession(sessionId, positionMs, durationMs, deltaListened)
                    activeSessionIds.remove(itemId)
                } else {
                    apiClient.syncSession(sessionId, positionMs, durationMs, deltaListened)
                }
            } else {
                apiClient.patchProgress(itemId, positionMs, durationMs, isFinished)
            }
            true
        }.getOrDefault(false)

        if (!sent) {
            queueProgressSnapshot(
                itemId = itemId,
                sessionId = sessionId,
                positionMs = positionMs,
                durationMs = durationMs,
                timeListenedMs = deltaListened,
                isFinished = isFinished,
                clientUpdatedAtMs = now
            )
        }
    }

    suspend fun addBookmark(
        itemId: String,
        timeMs: Long,
        title: String,
        chapterTitle: String? = null
    ) = withContext(Dispatchers.IO) {
        val now = clockMs()
        val timeSec = timeMs.coerceAtLeast(0L) / 1000.0
        val cleanTitle = title.trim().ifBlank { PlaybackProgressStore.formatBookmarkTime(timeMs) }
        progressStore.addBookmark(
            mediaUri = canonicalProgressKey(itemId),
            positionMs = timeMs.coerceAtLeast(0L),
            label = cleanTitle,
            chapterTitle = chapterTitle
        )
        val sent = isServerReachable() && runCatching {
            apiClient.upsertBookmark(itemId, timeSec, cleanTitle)
            true
        }.getOrDefault(false)
        if (!sent) {
            absDao.deleteCoalescedBookmarkActions(
                serverId = serverId,
                itemId = itemId,
                actionTypes = listOf(
                    AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT,
                    AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE
                ),
                bookmarkTimeSec = timeSec
            )
            absDao.insertPendingSync(
                AudiobookshelfPendingSyncEntity(
                    serverId = serverId,
                    itemId = itemId,
                    actionType = AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT,
                    bookmarkTimeSec = timeSec,
                    bookmarkTitle = cleanTitle,
                    clientUpdatedAtMs = now,
                    createdAtMs = now
                )
            )
        }
    }

    suspend fun deleteBookmark(itemId: String, bookmarkId: Long, timeMs: Long) = withContext(Dispatchers.IO) {
        val now = clockMs()
        val timeSec = timeMs.coerceAtLeast(0L) / 1000.0
        progressStore.deleteBookmark(bookmarkId)
        val sent = isServerReachable() && runCatching {
            apiClient.deleteBookmark(itemId, timeSec)
            true
        }.getOrDefault(false)
        if (!sent) {
            absDao.deleteCoalescedBookmarkActions(
                serverId = serverId,
                itemId = itemId,
                actionTypes = listOf(
                    AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT,
                    AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE
                ),
                bookmarkTimeSec = timeSec
            )
            absDao.insertPendingSync(
                AudiobookshelfPendingSyncEntity(
                    serverId = serverId,
                    itemId = itemId,
                    actionType = AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE,
                    bookmarkTimeSec = timeSec,
                    clientUpdatedAtMs = now,
                    createdAtMs = now
                )
            )
        }
    }

    suspend fun reconcileBookWithRemote(item: AudiobookshelfBookItem): AbsManualSyncOutcome =
        withContext(Dispatchers.IO) {
            if (!isServerReachable()) return@withContext AbsManualSyncOutcome.QUEUED_OFFLINE
            val me = runCatching { apiClient.fetchMe() }.getOrNull()
                ?: return@withContext AbsManualSyncOutcome.QUEUED_OFFLINE
            val remoteProgress = me.progressByItemId[item.id] ?: item.progress
            val remoteBookmarks = me.bookmarksByItemId[item.id] ?: item.bookmarks
            reconcileSingleItemInternal(
                itemId = item.id,
                title = item.title,
                durationFallbackMs = item.effectiveDurationMs,
                remoteProgress = remoteProgress,
                remoteBookmarks = remoteBookmarks
            )
        }

    suspend fun flushPendingQueue(): Int = flushMutex.withLock {
        withContext(Dispatchers.IO) {
            if (!isServerReachable()) return@withContext 0
            val pending = absDao.getPendingSyncOrdered(serverId)
            if (pending.isEmpty()) return@withContext 0
            val me = runCatching { apiClient.fetchMe() }.getOrNull() ?: return@withContext 0
            val byItem = pending.groupBy { it.itemId }
            var resolvedActions = 0
            for ((itemId, ops) in byItem) {
                val localProg = progressStore.getProgress(canonicalProgressKey(itemId))
                val remoteProg = me.progressByItemId[itemId]
                val progressOp = ops
                    .filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_PROGRESS }
                    .maxByOrNull { it.clientUpdatedAtMs }
                val progressOps = ops.filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_PROGRESS }

                if (progressOp != null) {
                    val outcome = runCatching {
                        reconcileProgressDecision(
                            itemId = itemId,
                            title = localProg?.title ?: itemId,
                            durationFallbackMs = maxOf(progressOp.durationMs, localProg?.durationMs ?: 0L),
                            localProg = localProg,
                            progressOp = progressOp,
                            remoteProg = remoteProg
                        )
                    }.isSuccess
                    if (outcome) {
                        progressOps.forEach { op ->
                            absDao.deletePendingSyncById(op.id)
                            resolvedActions++
                        }
                    }
                }

                val bookmarkOps = ops.filter {
                    it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT ||
                        it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE
                }
                if (bookmarkOps.isNotEmpty()) {
                    val ok = runCatching {
                        reconcileBookmarksInternal(
                            itemId = itemId,
                            remoteBookmarks = me.bookmarksByItemId[itemId].orEmpty(),
                            pendingOps = bookmarkOps
                        )
                    }.isSuccess
                    if (ok) {
                        bookmarkOps.forEach { op ->
                            absDao.deletePendingSyncById(op.id)
                            resolvedActions++
                        }
                    }
                }
            }
            resolvedActions
        }
    }

    private suspend fun reconcileSingleItemInternal(
        itemId: String,
        title: String,
        durationFallbackMs: Long,
        remoteProgress: AudiobookshelfMediaProgress?,
        remoteBookmarks: List<AudiobookshelfServerBookmark>
    ): AbsManualSyncOutcome {
        val pendingOps = absDao.getPendingSyncForItem(serverId, itemId)
        val localProg = progressStore.getProgress(canonicalProgressKey(itemId))
        val progressOp = pendingOps
            .filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_PROGRESS }
            .maxByOrNull { it.clientUpdatedAtMs }

        val decision = reconcileProgressDecision(
            itemId = itemId,
            title = title,
            durationFallbackMs = durationFallbackMs,
            localProg = localProg,
            progressOp = progressOp,
            remoteProg = remoteProgress
        )
        pendingOps
            .filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_PROGRESS }
            .forEach { absDao.deletePendingSyncById(it.id) }

        val bookmarkOps = pendingOps.filter {
            it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT ||
                it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE
        }
        reconcileBookmarksInternal(itemId, remoteBookmarks, bookmarkOps)
        bookmarkOps.forEach { absDao.deletePendingSyncById(it.id) }

        return when (decision) {
            is AbsProgressReconcileDecision.ApplyRemoteToLocal -> AbsManualSyncOutcome.REMOTE_NEWER_APPLIED
            is AbsProgressReconcileDecision.PushLocalToRemote -> AbsManualSyncOutcome.LOCAL_NEWER_PUSHED
            AbsProgressReconcileDecision.InSync -> AbsManualSyncOutcome.IN_SYNC
        }
    }

    private suspend fun reconcileProgressDecision(
        itemId: String,
        title: String,
        durationFallbackMs: Long,
        localProg: com.danielsapps.suite1337.data.local.PlaybackProgressEntity?,
        progressOp: AudiobookshelfPendingSyncEntity?,
        remoteProg: AudiobookshelfMediaProgress?
    ): AbsProgressReconcileDecision {
        val decision = AudiobookshelfProgressReconciler.reconcileProgress(
            localProgress = localProg,
            pendingSync = progressOp,
            remoteProgress = remoteProg
        )
        when (decision) {
            is AbsProgressReconcileDecision.ApplyRemoteToLocal -> {
                progressStore.saveProgress(
                    mediaUri = canonicalProgressKey(itemId),
                    bucketId = "abs:$serverId",
                    title = title,
                    positionMs = decision.positionMs,
                    durationMs = decision.durationMs.takeIf { it > 0L } ?: durationFallbackMs,
                    playbackSpeed = decision.preservedSpeed,
                    isAudiobookMode = true,
                    markPausedNow = true,
                    nowEpochMs = decision.remoteUpdatedAtMs.takeIf { it > 0L } ?: clockMs()
                )
                runCatching {
                    absDao.updatePinnedProgress(
                        serverId = serverId,
                        itemId = itemId,
                        positionMs = decision.positionMs,
                        isFinished = decision.isFinished,
                        updatedAtMs = decision.remoteUpdatedAtMs.takeIf { it > 0L } ?: clockMs(),
                        accessedAtMs = clockMs()
                    )
                }
            }
            is AbsProgressReconcileDecision.PushLocalToRemote -> {
                val dur = decision.durationMs.takeIf { it > 0L } ?: durationFallbackMs
                if (decision.sessionId.isNotBlank()) {
                    runCatching {
                        apiClient.syncSession(
                            sessionId = decision.sessionId,
                            currentTimeMs = decision.positionMs,
                            durationMs = dur,
                            timeListenedMs = decision.timeListenedMs
                        )
                    }.onFailure {
                        apiClient.patchProgress(
                            itemId = itemId,
                            currentTimeMs = decision.positionMs,
                            durationMs = dur,
                            isFinished = decision.isFinished
                        )
                    }
                } else {
                    apiClient.patchProgress(
                        itemId = itemId,
                        currentTimeMs = decision.positionMs,
                        durationMs = dur,
                        isFinished = decision.isFinished
                    )
                }
            }
            AbsProgressReconcileDecision.InSync -> Unit
        }
        return decision
    }

    private suspend fun reconcileBookmarksInternal(
        itemId: String,
        remoteBookmarks: List<AudiobookshelfServerBookmark>,
        pendingOps: List<AudiobookshelfPendingSyncEntity>
    ) {
        val key = canonicalProgressKey(itemId)
        val localBookmarks = progressStore.getBookmarks(key)
        val plan = AudiobookshelfProgressReconciler.reconcileBookmarks(
            itemId = itemId,
            localBookmarks = localBookmarks,
            remoteBookmarks = remoteBookmarks,
            pendingOps = pendingOps
        )
        plan.toDeleteLocalIds.forEach { progressStore.deleteBookmark(it) }
        plan.toAddLocal.forEach { bm ->
            progressStore.addBookmark(
                mediaUri = key,
                positionMs = bm.timeMs,
                label = bm.title
            )
        }
        plan.toPushDeleteRemoteTimesSec.forEach { timeSec ->
            runCatching { apiClient.deleteBookmark(itemId, timeSec) }
        }
        plan.toPushUpsertRemote.forEach { bm ->
            runCatching { apiClient.upsertBookmark(itemId, bm.timeSec, bm.title) }
        }
    }

    private suspend fun queueProgressSnapshot(
        itemId: String,
        sessionId: String,
        positionMs: Long,
        durationMs: Long,
        timeListenedMs: Long,
        isFinished: Boolean,
        clientUpdatedAtMs: Long
    ) {
        absDao.deletePendingSyncForItemAndAction(
            serverId = serverId,
            itemId = itemId,
            actionType = AudiobookshelfPendingSyncEntity.ACTION_PROGRESS
        )
        absDao.insertPendingSync(
            AudiobookshelfPendingSyncEntity(
                serverId = serverId,
                itemId = itemId,
                sessionId = sessionId,
                actionType = AudiobookshelfPendingSyncEntity.ACTION_PROGRESS,
                currentTimeMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                timeListenedMs = timeListenedMs.coerceAtLeast(0L),
                isFinished = isFinished,
                clientUpdatedAtMs = clientUpdatedAtMs,
                createdAtMs = clientUpdatedAtMs
            )
        )
    }

    private fun isServerReachable(): Boolean =
        endpointResolver == null || endpointResolver.getSnapshot(RemoteServiceId.AUDIOBOOKSHELF).state.isReachable
}
