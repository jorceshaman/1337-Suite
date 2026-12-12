package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.ui.UiText
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Canonical FIFO queue target for background thumbnail generation. Equality and hashing are keyed
 * strictly on [keyId] so multiple shares on the same SMB server coalesce into one queue.
 */
data class StorageLocationQueueKey(
    val keyId: String,
    val displayName: UiText,
    val protocolBadge: String,
    val shortTargetLabel: UiText = displayName,
    val transferServerAliases: Set<String> = emptySet(),
    val transferHostLabel: String = ""
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is StorageLocationQueueKey && keyId == other.keyId)

    override fun hashCode(): Int = keyId.hashCode()
}

/** Result returned to the Explorer UI when one folder root is submitted to the location FIFO queue. */
sealed interface EnqueueThumbJobResult {
    val locationKey: StorageLocationQueueKey

    data class StartedImmediately(
        val jobId: String,
        override val locationKey: StorageLocationQueueKey
    ) : EnqueueThumbJobResult

    data class QueuedBehindActive(
        val jobId: String,
        override val locationKey: StorageLocationQueueKey,
        val queuePosition: Int
    ) : EnqueueThumbJobResult

    data class Deduplicated(
        val existingJobId: String,
        override val locationKey: StorageLocationQueueKey,
        val isActiveNow: Boolean,
        val queuePosition: Int
    ) : EnqueueThumbJobResult {
        val displaySlot: Int get() = if (isActiveNow) 1 else queuePosition.coerceAtLeast(1)
    }
}

data class LocationQueueSnapshot(
    val locationKey: StorageLocationQueueKey,
    val activeJobId: String?,
    val waitingJobIds: List<String>,
    val pausedJobIds: List<String>
) {
    val queuedCount: Int get() = waitingJobIds.size
    fun positionOf(jobId: String): Int = waitingJobIds.indexOf(jobId).let { if (it >= 0) it + 1 else 0 }
}

/**
 * Fair round-robin permit pool sitting in front of the shared `Semaphore(6)` photo + `Semaphore(2)`
 * video decoder pool so a fast local job can never starve an active remote job (or vice versa)
 * while interactive viewport requests always win permits immediately.
 */
class FairLocationThumbPermitPool(
    private val photoSemaphore: Semaphore,
    private val videoSemaphore: Semaphore,
    private val isInteractiveBusy: (ThumbnailLane?) -> Boolean = { false }
) {
    private class Waiter(
        val gate: CompletableDeferred<Unit> = CompletableDeferred(),
        val state: AtomicInteger = AtomicInteger(0) // 0=waiting, 1=granted, -1=cancelled
    )

    private class LaneState(val sem: Semaphore) {
        val queues = LinkedHashMap<String, ArrayDeque<Waiter>>()
        val rotation = ArrayDeque<String>()
    }

    private val lock = Any()
    private val photoState = LaneState(photoSemaphore)
    private val videoState = LaneState(videoSemaphore)

    private fun stateFor(lane: ThumbnailLane): LaneState =
        if (lane == ThumbnailLane.VIDEO) videoState else photoState

    suspend fun acquire(lane: ThumbnailLane, locationKeyId: String) {
        val state = stateFor(lane)
        val loc = locationKeyId.ifBlank { BackgroundThumbWork.DEFAULT_LOCATION_KEY }
        while (isInteractiveBusy(lane)) {
            currentCoroutineContext().ensureActive()
            delay(BackgroundThumbWork.YIELD_POLL_MS)
        }
        val waiter = synchronized(lock) {
            if (!isInteractiveBusy(lane) && state.rotation.isEmpty() && state.sem.tryAcquire()) {
                return
            }
            val w = Waiter()
            val q = state.queues.getOrPut(loc) { ArrayDeque() }
            q.addLast(w)
            if (loc !in state.rotation) state.rotation.addLast(loc)
            pumpLocked(lane, state)
            w
        }
        try {
            while (waiter.state.get() == 0) {
                val signaled = withTimeoutOrNull(BackgroundThumbWork.YIELD_POLL_MS) {
                    waiter.gate.await()
                    true
                }
                if (signaled == true) break
                currentCoroutineContext().ensureActive()
                synchronized(lock) {
                    if (!isInteractiveBusy(lane)) pumpLocked(lane, state)
                }
            }
            if (waiter.state.get() != 1) {
                waiter.gate.await()
            }
        } catch (ce: CancellationException) {
            if (waiter.state.compareAndSet(0, -1)) {
                synchronized(lock) { removeCancelledLocked(state, loc, waiter) }
            } else if (waiter.state.get() == 1) {
                release(lane)
            }
            throw ce
        }
    }

    fun release(lane: ThumbnailLane) {
        val state = stateFor(lane)
        synchronized(lock) {
            state.sem.release()
            if (!isInteractiveBusy(lane)) pumpLocked(lane, state)
        }
    }

    /** Called after an interactive request releases a permit directly back to the underlying semaphore. */
    fun onExternalPermitReleased(lane: ThumbnailLane) {
        val state = stateFor(lane)
        synchronized(lock) {
            if (!isInteractiveBusy(lane)) pumpLocked(lane, state)
        }
    }

    private fun pumpLocked(lane: ThumbnailLane, state: LaneState) {
        while (state.rotation.isNotEmpty() && !isInteractiveBusy(lane)) {
            if (!state.sem.tryAcquire()) return
            var granted = false
            while (state.rotation.isNotEmpty()) {
                val nextLoc = state.rotation.removeFirst()
                val queue = state.queues[nextLoc]
                if (queue == null || queue.isEmpty()) {
                    state.queues.remove(nextLoc)
                    continue
                }
                val waiter = queue.removeFirst()
                if (queue.isNotEmpty()) {
                    state.rotation.addLast(nextLoc)
                } else {
                    state.queues.remove(nextLoc)
                }
                if (waiter.state.compareAndSet(0, 1)) {
                    waiter.gate.complete(Unit)
                    granted = true
                    break
                }
            }
            if (!granted) {
                state.sem.release()
                return
            }
        }
    }

    private fun removeCancelledLocked(state: LaneState, loc: String, target: Waiter) {
        val queue = state.queues[loc] ?: return
        queue.remove(target)
        if (queue.isEmpty()) {
            state.queues.remove(loc)
            state.rotation.remove(loc)
        }
    }
}

/**
 * App-scoped coordinator enforcing **strict `maxActive = 1` FIFO queuing per storage location**
 * (`local:primary`, `local:volume:<id>`, `<scheme>:<serverId>`) while allowing independent queues
 * on distinct locations/servers to run concurrently across the shared decoder pool.
 */
class ThumbnailLocationQueueCoordinator(
    private val serverConfigRepository: ServerConfigRepository? = null,
    private val mountRegistryProvider: (() -> MountRegistry?)? = null,
    private val cryptomatorBackingProvider: ((String) -> Pair<ExplorerFileSystem, String>?)? = null,
    private val isTransferActive: (String) -> Boolean = { SmbTransferActivity.isTransferActive(it) }
) {
    data class QueuedJobEntry(
        val jobId: String,
        val locationKey: StorageLocationQueueKey,
        val roots: List<RecursiveThumbRoot>,
        val options: RecursiveThumbOptions
    )

    sealed interface SubmitDecision {
        val locationKey: StorageLocationQueueKey

        data class StartNow(override val locationKey: StorageLocationQueueKey) : SubmitDecision
        data class Queued(
            override val locationKey: StorageLocationQueueKey,
            val queuePosition: Int
        ) : SubmitDecision
        data class Deduplicated(
            val existingJobId: String,
            override val locationKey: StorageLocationQueueKey,
            val isActiveNow: Boolean,
            val queuePosition: Int
        ) : SubmitDecision
    }

    sealed interface ResumeDecision {
        val locationKey: StorageLocationQueueKey

        data class ResumeImmediately(override val locationKey: StorageLocationQueueKey) : ResumeDecision
        data class QueuedToRunNext(
            override val locationKey: StorageLocationQueueKey,
            val queuePosition: Int
        ) : ResumeDecision
    }

    private class LocationQueueBucket(var key: StorageLocationQueueKey) {
        var activeEntry: QueuedJobEntry? = null
        val waitingQueue = ArrayDeque<QueuedJobEntry>()
        val pausedEntries = LinkedHashMap<String, QueuedJobEntry>()
    }

    private val lock = Any()
    private val buckets = LinkedHashMap<String, LocationQueueBucket>()
    private val jobToLocationKeyId = HashMap<String, String>()

    fun resolveQueueKey(folderUri: String): StorageLocationQueueKey =
        StorageLocationQueueKeyResolver.resolveByUri(
            folderUri = folderUri,
            serverConfigRepository = serverConfigRepository,
            mountRegistry = mountRegistryProvider?.invoke(),
            cryptomatorBackingProvider = cryptomatorBackingProvider
        )

    fun resolveQueueKey(spec: RecursiveThumbJobSpec): StorageLocationQueueKey {
        val firstPath = spec.roots.firstOrNull()?.path.orEmpty()
        return resolveQueueKey(
            mountId = spec.mountId,
            providerType = spec.providerType,
            folderPath = firstPath,
            serverLabelOrHost = spec.serverLabelOrHost,
            shareOrVolumeLabel = spec.shareOrVolumeLabel
        )
    }

    fun resolveQueueKey(
        mountId: String,
        providerType: ExplorerProviderType,
        folderPath: String,
        serverLabelOrHost: String = "",
        shareOrVolumeLabel: String = ""
    ): StorageLocationQueueKey =
        StorageLocationQueueKeyResolver.resolve(
            mountId = mountId,
            providerType = providerType,
            folderPath = folderPath,
            serverLabelOrHost = serverLabelOrHost,
            shareOrVolumeLabel = shareOrVolumeLabel,
            serverConfigRepository = serverConfigRepository,
            mountRegistry = mountRegistryProvider?.invoke(),
            cryptomatorBackingProvider = cryptomatorBackingProvider
        )

    /** True strictly when [locationKey] is an SMB server with an active file transfer on any of its aliases. */
    fun isTransferActiveForLocation(locationKey: StorageLocationQueueKey): Boolean {
        if (locationKey.protocolBadge != "SMB") return false
        return locationKey.transferServerAliases.any { alias ->
            alias.isNotBlank() && isTransferActive(alias)
        }
    }

    fun submit(spec: RecursiveThumbJobSpec, allowDedup: Boolean = true): SubmitDecision {
        val locationKey = resolveQueueKey(spec)
        val entry = QueuedJobEntry(
            jobId = spec.jobId,
            locationKey = locationKey,
            roots = spec.roots,
            options = spec.options
        )
        synchronized(lock) {
            val existingBucketKey = jobToLocationKeyId[spec.jobId]
            if (existingBucketKey != null) {
                val existingBucket = buckets[existingBucketKey]
                if (existingBucket != null) {
                    if (existingBucket.activeEntry?.jobId == spec.jobId) {
                        return SubmitDecision.Deduplicated(spec.jobId, existingBucket.key, true, 0)
                    }
                    val idx = existingBucket.waitingQueue.indexOfFirst { it.jobId == spec.jobId }
                    if (idx >= 0) {
                        return SubmitDecision.Deduplicated(spec.jobId, existingBucket.key, false, idx + 1)
                    }
                    existingBucket.pausedEntries.remove(spec.jobId)
                    jobToLocationKeyId.remove(spec.jobId)
                }
            }
            val bucket = buckets.getOrPut(locationKey.keyId) { LocationQueueBucket(locationKey) }
            bucket.key = locationKey
            if (allowDedup) {
                findCoveringEntryLocked(bucket, entry)?.let { (covering, isActive, pos) ->
                    return SubmitDecision.Deduplicated(covering.jobId, bucket.key, isActive, pos)
                }
            }
            jobToLocationKeyId[spec.jobId] = locationKey.keyId
            return if (bucket.activeEntry == null) {
                bucket.activeEntry = entry
                SubmitDecision.StartNow(bucket.key)
            } else {
                bucket.waitingQueue.addLast(entry)
                SubmitDecision.Queued(bucket.key, bucket.waitingQueue.size)
            }
        }
    }

    /** Registers a direct `runJob()` call (outside `enqueue`) when its location currently has no active job. */
    fun claimDirectIfIdle(spec: RecursiveThumbJobSpec): StorageLocationQueueKey {
        val locationKey = resolveQueueKey(spec)
        synchronized(lock) {
            val existingLoc = jobToLocationKeyId[spec.jobId]
            if (existingLoc != null) {
                return buckets[existingLoc]?.key ?: locationKey
            }
            val bucket = buckets.getOrPut(locationKey.keyId) { LocationQueueBucket(locationKey) }
            bucket.key = locationKey
            if (bucket.activeEntry == null) {
                bucket.activeEntry = QueuedJobEntry(spec.jobId, locationKey, spec.roots, spec.options)
                jobToLocationKeyId[spec.jobId] = locationKey.keyId
            }
            return bucket.key
        }
    }

    /** Moves a currently waiting job into paused state without affecting the active job. */
    fun pauseWaitingJob(jobId: String): StorageLocationQueueKey? = synchronized(lock) {
        val locId = jobToLocationKeyId[jobId] ?: return null
        val bucket = buckets[locId] ?: return null
        val idx = bucket.waitingQueue.indexOfFirst { it.jobId == jobId }
        if (idx < 0) return null
        val entry = bucket.waitingQueue.removeAt(idx)
        bucket.pausedEntries[jobId] = entry
        bucket.key
    }

    /**
     * Marks an active job paused after its in-flight items are flushed to `thumbs.1337db`,
     * immediately promoting the next waiting FIFO job on that location to active.
     */
    fun onJobPausedAndFlushed(jobId: String): Pair<StorageLocationQueueKey, String?>? = synchronized(lock) {
        val locId = jobToLocationKeyId[jobId] ?: return null
        val bucket = buckets[locId] ?: return null
        val active = bucket.activeEntry
        if (active?.jobId == jobId) {
            bucket.pausedEntries[jobId] = active
            val next = bucket.waitingQueue.removeFirstOrNull()
            bucket.activeEntry = next
            return bucket.key to next?.jobId
        }
        val idx = bucket.waitingQueue.indexOfFirst { it.jobId == jobId }
        if (idx >= 0) {
            val waiting = bucket.waitingQueue.removeAt(idx)
            bucket.pausedEntries[jobId] = waiting
            return bucket.key to null
        }
        null
    }

    /** Resumes a paused job: starts immediately if the location is idle, or inserts at slot `#1`. */
    fun onPausedJobResumed(jobId: String): ResumeDecision? = synchronized(lock) {
        val locId = jobToLocationKeyId[jobId] ?: return null
        val bucket = buckets[locId] ?: return null
        if (bucket.activeEntry?.jobId == jobId) {
            return ResumeDecision.ResumeImmediately(bucket.key)
        }
        val entry = bucket.pausedEntries.remove(jobId) ?: return null
        if (bucket.activeEntry == null) {
            bucket.activeEntry = entry
            ResumeDecision.ResumeImmediately(bucket.key)
        } else {
            bucket.waitingQueue.removeAll { it.jobId == jobId }
            bucket.waitingQueue.addFirst(entry)
            ResumeDecision.QueuedToRunNext(bucket.key, 1)
        }
    }

    /** Promotes a waiting job to slot `#1` of its location's waiting queue (`Run Next`). */
    fun promoteWaitingJobToFront(jobId: String): StorageLocationQueueKey? = synchronized(lock) {
        val locId = jobToLocationKeyId[jobId] ?: return null
        val bucket = buckets[locId] ?: return null
        val idx = bucket.waitingQueue.indexOfFirst { it.jobId == jobId }
        if (idx <= 0) return null
        val entry = bucket.waitingQueue.removeAt(idx)
        bucket.waitingQueue.addFirst(entry)
        bucket.key
    }

    /**
     * Releases [jobId] after completion, failure, or cancellation; if it was the active job for
     * its location, immediately promotes the next waiting FIFO job and returns its ID.
     */
    fun onJobCancelledOrFinished(jobId: String): Pair<StorageLocationQueueKey, String?>? = synchronized(lock) {
        val locId = jobToLocationKeyId.remove(jobId) ?: return null
        val bucket = buckets[locId] ?: return null
        var nextJobId: String? = null
        if (bucket.activeEntry?.jobId == jobId) {
            val next = bucket.waitingQueue.removeFirstOrNull()
            bucket.activeEntry = next
            nextJobId = next?.jobId
        } else {
            bucket.waitingQueue.removeAll { it.jobId == jobId }
            bucket.pausedEntries.remove(jobId)
        }
        if (bucket.activeEntry == null && bucket.waitingQueue.isEmpty() && bucket.pausedEntries.isEmpty()) {
            buckets.remove(locId)
        }
        bucket.key to nextJobId
    }

    /** Drains all waiting (`QUEUED`) jobs on [locationKeyId] without touching the active job. */
    fun cancelAllWaitingForLocation(locationKeyId: String): List<String> = synchronized(lock) {
        val bucket = buckets[locationKeyId] ?: return emptyList()
        val removed = bucket.waitingQueue.map { it.jobId }
        removed.forEach { jobToLocationKeyId.remove(it) }
        bucket.waitingQueue.clear()
        if (bucket.activeEntry == null && bucket.pausedEntries.isEmpty()) {
            buckets.remove(locationKeyId)
        }
        removed
    }

    fun locationKeyForJob(jobId: String): StorageLocationQueueKey? = synchronized(lock) {
        jobToLocationKeyId[jobId]?.let { buckets[it]?.key }
    }

    fun snapshotForLocation(locationKeyId: String): LocationQueueSnapshot? = synchronized(lock) {
        val bucket = buckets[locationKeyId] ?: return null
        LocationQueueSnapshot(
            locationKey = bucket.key,
            activeJobId = bucket.activeEntry?.jobId,
            waitingJobIds = bucket.waitingQueue.map { it.jobId },
            pausedJobIds = bucket.pausedEntries.keys.toList()
        )
    }

    fun hasActiveJobForLocation(locationKeyId: String): Boolean = synchronized(lock) {
        buckets[locationKeyId]?.activeEntry != null
    }

    fun hasActiveJobForMount(
        mountId: String,
        providerType: ExplorerProviderType,
        folderPath: String
    ): Boolean {
        val key = resolveQueueKey(mountId = mountId, providerType = providerType, folderPath = folderPath)
        return hasActiveJobForLocation(key.keyId)
    }

    fun queuePositionForJob(jobId: String): Int = synchronized(lock) {
        val locId = jobToLocationKeyId[jobId] ?: return 0
        val bucket = buckets[locId] ?: return 0
        val idx = bucket.waitingQueue.indexOfFirst { it.jobId == jobId }
        if (idx >= 0) idx + 1 else 0
    }

    fun queuedCountForLocation(locationKeyId: String): Int = synchronized(lock) {
        buckets[locationKeyId]?.waitingQueue?.size ?: 0
    }

    private fun findCoveringEntryLocked(
        bucket: LocationQueueBucket,
        requested: QueuedJobEntry
    ): Triple<QueuedJobEntry, Boolean, Int>? {
        bucket.activeEntry?.let { active ->
            if (entryCovers(active, requested)) return Triple(active, true, 0)
        }
        bucket.waitingQueue.forEachIndexed { idx, waiting ->
            if (entryCovers(waiting, requested)) return Triple(waiting, false, idx + 1)
        }
        return null
    }

    private fun entryCovers(existing: QueuedJobEntry, requested: QueuedJobEntry): Boolean {
        val eo = existing.options
        val ro = requested.options
        // Superset options invariant: existing job must generate at least everything requested wants.
        val coversVideos = eo.includeVideos || !ro.includeVideos
        val coversHidden = eo.includeHiddenSubfolders || !ro.includeHiddenSubfolders
        val coversRebuild = !eo.skipExisting || ro.skipExisting
        if (!coversVideos || !coversHidden || !coversRebuild) return false
        if (requested.roots.isEmpty()) return false

        val existingPaths = existing.roots.map { ExplorerPathUtils.normalizePath(it.path) }
        return requested.roots.all { reqRoot ->
            val normReq = ExplorerPathUtils.normalizePath(reqRoot.path)
            existingPaths.any { normEx ->
                isPathCoveredByRoot(normEx, normReq, eo.maxDepth, eo.includeHiddenSubfolders)
            }
        }
    }

    private fun isPathCoveredByRoot(
        ancestorPath: String,
        candidatePath: String,
        maxDepth: Int,
        includeHidden: Boolean
    ): Boolean {
        if (!ExplorerPathUtils.isSameOrDescendantPath(ancestorPath, candidatePath)) return false
        if (ancestorPath == candidatePath) return true
        val relative = candidatePath.removePrefix(ancestorPath.trimEnd('/')).trim('/')
        if (relative.isEmpty()) return true
        val segs = relative.split('/').filter { it.isNotBlank() }
        if (segs.size > maxDepth) return false
        if (!includeHidden && segs.any { it.startsWith(".") }) return false
        return true
    }

    companion object {
        const val MAX_ACTIVE_JOBS_PER_LOCATION = 1
    }
}
