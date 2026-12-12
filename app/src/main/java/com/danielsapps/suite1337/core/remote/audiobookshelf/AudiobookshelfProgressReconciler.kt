package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.AudiobookshelfPendingSyncEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import kotlin.math.abs

sealed interface AbsProgressReconcileDecision {
    data object InSync : AbsProgressReconcileDecision

    data class ApplyRemoteToLocal(
        val positionMs: Long,
        val durationMs: Long,
        val isFinished: Boolean,
        val remoteUpdatedAtMs: Long,
        val preservedSpeed: Float
    ) : AbsProgressReconcileDecision

    data class PushLocalToRemote(
        val positionMs: Long,
        val durationMs: Long,
        val isFinished: Boolean,
        val clientUpdatedAtMs: Long,
        val timeListenedMs: Long,
        val sessionId: String
    ) : AbsProgressReconcileDecision
}

data class AbsBookmarkMergePlan(
    val toAddLocal: List<AudiobookshelfServerBookmark>,
    val toDeleteLocalIds: List<Long>,
    val toPushUpsertRemote: List<AudiobookshelfServerBookmark>,
    val toPushDeleteRemoteTimesSec: List<Double>
)

data class ResolvedMultiFileTrack(
    val trackIndex: Int,
    val offsetWithinTrackMs: Long
)

/**
 * Pure-Kotlin 2-way Audiobookshelf reconciliation engine.
 * Guarantees stale offline Room-queued sessions never clobber newer remote server progress.
 */
object AudiobookshelfProgressReconciler {

    const val DEFAULT_TOLERANCE_MS = 1_000L

    fun resolveTrackAndOffsetMs(
        tracks: List<AudiobookshelfAudioTrack>,
        globalPositionMs: Long
    ): ResolvedMultiFileTrack {
        if (tracks.isEmpty()) return ResolvedMultiFileTrack(0, globalPositionMs.coerceAtLeast(0L))
        val target = globalPositionMs.coerceAtLeast(0L)
        for (track in tracks) {
            val start = track.startOffsetMs.coerceAtLeast(0L)
            val end = start + track.durationMs.coerceAtLeast(0L)
            if (target < end || track == tracks.last()) {
                return ResolvedMultiFileTrack(
                    trackIndex = track.index,
                    offsetWithinTrackMs = (target - start).coerceAtLeast(0L)
                )
            }
        }
        return ResolvedMultiFileTrack(tracks.last().index, 0L)
    }

    fun computeBookGlobalPositionMs(
        tracks: List<AudiobookshelfAudioTrack>,
        trackIndex: Int,
        positionWithinTrackMs: Long
    ): Long {
        val match = tracks.firstOrNull { it.index == trackIndex } ?: tracks.getOrNull(trackIndex)
        return ((match?.startOffsetMs ?: 0L) + positionWithinTrackMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    fun reconcileProgress(
        localProgress: PlaybackProgressEntity?,
        pendingSync: AudiobookshelfPendingSyncEntity?,
        remoteProgress: AudiobookshelfMediaProgress?,
        toleranceMs: Long = DEFAULT_TOLERANCE_MS
    ): AbsProgressReconcileDecision {
        val preservedSpeed = localProgress?.playbackSpeed ?: 1.0f

        val localUpdated = localProgress?.updatedAtMs ?: 0L
        val pendingUpdated = pendingSync?.clientUpdatedAtMs ?: 0L
        val effectiveLocalUpdated = maxOf(localUpdated, pendingUpdated)

        val usePending = pendingSync != null && pendingUpdated >= localUpdated
        val effectiveLocalPos = if (usePending) pendingSync.currentTimeMs else localProgress?.positionMs ?: 0L
        val effectiveLocalDur = if (usePending) {
            pendingSync.durationMs.takeIf { it > 0L } ?: localProgress?.durationMs ?: 0L
        } else {
            localProgress?.durationMs ?: 0L
        }
        val effectiveLocalFinished = if (usePending) pendingSync.isFinished else {
            effectiveLocalDur > 0L && effectiveLocalPos >= (effectiveLocalDur * 0.99f).toLong()
        }

        if (remoteProgress == null) {
            return if (effectiveLocalUpdated > 0L) {
                AbsProgressReconcileDecision.PushLocalToRemote(
                    positionMs = effectiveLocalPos.coerceAtLeast(0L),
                    durationMs = effectiveLocalDur.coerceAtLeast(0L),
                    isFinished = effectiveLocalFinished,
                    clientUpdatedAtMs = effectiveLocalUpdated,
                    timeListenedMs = pendingSync?.timeListenedMs ?: 0L,
                    sessionId = pendingSync?.sessionId.orEmpty()
                )
            } else {
                AbsProgressReconcileDecision.InSync
            }
        }

        if (effectiveLocalUpdated <= 0L) {
            return AbsProgressReconcileDecision.ApplyRemoteToLocal(
                positionMs = remoteProgress.currentTimeMs.coerceAtLeast(0L),
                durationMs = remoteProgress.durationMs.coerceAtLeast(effectiveLocalDur),
                isFinished = remoteProgress.isFinished,
                remoteUpdatedAtMs = remoteProgress.lastUpdateMs,
                preservedSpeed = preservedSpeed
            )
        }

        val deltaUpdated = effectiveLocalUpdated - remoteProgress.lastUpdateMs
        return when {
            deltaUpdated < -toleranceMs -> {
                AbsProgressReconcileDecision.ApplyRemoteToLocal(
                    positionMs = remoteProgress.currentTimeMs.coerceAtLeast(0L),
                    durationMs = remoteProgress.durationMs.coerceAtLeast(effectiveLocalDur),
                    isFinished = remoteProgress.isFinished,
                    remoteUpdatedAtMs = remoteProgress.lastUpdateMs,
                    preservedSpeed = preservedSpeed
                )
            }
            deltaUpdated > toleranceMs -> {
                AbsProgressReconcileDecision.PushLocalToRemote(
                    positionMs = effectiveLocalPos.coerceAtLeast(0L),
                    durationMs = effectiveLocalDur.coerceAtLeast(remoteProgress.durationMs),
                    isFinished = effectiveLocalFinished,
                    clientUpdatedAtMs = effectiveLocalUpdated,
                    timeListenedMs = pendingSync?.timeListenedMs ?: 0L,
                    sessionId = pendingSync?.sessionId.orEmpty()
                )
            }
            abs(effectiveLocalPos - remoteProgress.currentTimeMs) <= toleranceMs &&
                effectiveLocalFinished == remoteProgress.isFinished -> {
                AbsProgressReconcileDecision.InSync
            }
            else -> {
                AbsProgressReconcileDecision.ApplyRemoteToLocal(
                    positionMs = remoteProgress.currentTimeMs.coerceAtLeast(0L),
                    durationMs = remoteProgress.durationMs.coerceAtLeast(effectiveLocalDur),
                    isFinished = remoteProgress.isFinished,
                    remoteUpdatedAtMs = remoteProgress.lastUpdateMs,
                    preservedSpeed = preservedSpeed
                )
            }
        }
    }

    fun reconcileBookmarks(
        itemId: String,
        localBookmarks: List<AudiobookBookmarkEntity>,
        remoteBookmarks: List<AudiobookshelfServerBookmark>,
        pendingOps: List<AudiobookshelfPendingSyncEntity>
    ): AbsBookmarkMergePlan {
        val matchesBucket: (Double, Double) -> Boolean = { a, b -> abs(a - b) < 1.0 }

        val rawDeleteOps = pendingOps.filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_DELETE }
        val rawUpsertOps = pendingOps.filter { it.actionType == AudiobookshelfPendingSyncEntity.ACTION_BOOKMARK_UPSERT }

        // The offline queue can hold add -> delete -> re-add for the same spot. Only the *latest* op per
        // 1-second bucket may win, otherwise a deleted bookmark is resurrected on the server (or a re-added
        // one is wiped locally) when the queue flushes.
        val pendingDeletes = rawDeleteOps
            .filter { del ->
                rawUpsertOps.none { up ->
                    matchesBucket(up.bookmarkTimeSec, del.bookmarkTimeSec) && up.clientUpdatedAtMs > del.clientUpdatedAtMs
                }
            }
            .map { it.bookmarkTimeSec }
        val pendingUpserts = rawUpsertOps.filter { up ->
            rawDeleteOps.none { del ->
                matchesBucket(up.bookmarkTimeSec, del.bookmarkTimeSec) && del.clientUpdatedAtMs >= up.clientUpdatedAtMs
            }
        }

        val toDeleteLocal = mutableListOf<Long>()
        val toPushUpsert = mutableListOf<AudiobookshelfServerBookmark>()
        val toPushDelete = mutableListOf<Double>()
        val toAddLocal = mutableListOf<AudiobookshelfServerBookmark>()

        pendingDeletes.forEach { delSec ->
            localBookmarks.filter { matchesBucket(it.positionMs / 1000.0, delSec) }.forEach {
                toDeleteLocal += it.id
            }
            if (remoteBookmarks.any { matchesBucket(it.timeSec, delSec) }) {
                toPushDelete += delSec
            }
        }

        pendingUpserts.forEach { op ->
            if (remoteBookmarks.none { matchesBucket(it.timeSec, op.bookmarkTimeSec) }) {
                toPushUpsert += AudiobookshelfServerBookmark(
                    libraryItemId = itemId,
                    timeSec = op.bookmarkTimeSec,
                    title = op.bookmarkTitle,
                    createdAtMs = op.clientUpdatedAtMs
                )
            }
        }

        remoteBookmarks.forEach { remoteBm ->
            val deletedLocally = pendingDeletes.any { matchesBucket(it, remoteBm.timeSec) }
            if (!deletedLocally && localBookmarks.none { matchesBucket(it.positionMs / 1000.0, remoteBm.timeSec) }) {
                toAddLocal += remoteBm
            }
        }

        return AbsBookmarkMergePlan(
            toAddLocal = toAddLocal,
            toDeleteLocalIds = toDeleteLocal.distinct(),
            toPushUpsertRemote = toPushUpsert,
            toPushDeleteRemoteTimesSec = toPushDelete
        )
    }
}
