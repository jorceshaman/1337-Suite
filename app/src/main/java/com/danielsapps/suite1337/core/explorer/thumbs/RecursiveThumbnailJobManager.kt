package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

data class RecursiveThumbRoot(val path: String, val name: String)

/** Everything needed to (re)start a recursive sweep, serializable into WorkManager input `Data`. */
data class RecursiveThumbJobSpec(
    val jobId: String,
    val mountId: String,
    val providerTypeName: String,
    val rootLabel: String,
    val roots: List<RecursiveThumbRoot>,
    val options: RecursiveThumbOptions,
    val serverLabelOrHost: String = "",
    val shareOrVolumeLabel: String = ""
) {
    val providerType: ExplorerProviderType
        get() = ExplorerProviderType.entries.firstOrNull { it.name == providerTypeName } ?: ExplorerProviderType.LOCAL_DIRECT

    fun toJson(): String = JSONObject()
        .put("jobId", jobId).put("mountId", mountId).put("provider", providerTypeName)
        .put("rootLabel", rootLabel).put("server", serverLabelOrHost).put("volume", shareOrVolumeLabel)
        .put("skipExisting", options.skipExisting).put("includeVideos", options.includeVideos)
        .put("includeHidden", options.includeHiddenSubfolders)
        .put("generateHashes", options.generateHashes)
        .put("hashScopeMode", options.hashScopeMode.name)
        .put("hashFullReadThreshold", options.hashFullReadThreshold.name)
        .put("roots", JSONArray().also { arr ->
            roots.forEach { arr.put(JSONObject().put("p", it.path).put("n", it.name)) }
        })
        .toString()

    companion object {
        fun fromJson(json: String): RecursiveThumbJobSpec? = runCatching {
            val o = JSONObject(json)
            val arr = o.getJSONArray("roots")
            RecursiveThumbJobSpec(
                jobId = o.getString("jobId"),
                mountId = o.getString("mountId"),
                providerTypeName = o.getString("provider"),
                rootLabel = o.optString("rootLabel"),
                roots = (0 until arr.length()).map { i ->
                    arr.getJSONObject(i).let { RecursiveThumbRoot(it.getString("p"), it.optString("n")) }
                },
                options = RecursiveThumbOptions(
                    skipExisting = o.optBoolean("skipExisting", true),
                    includeVideos = o.optBoolean("includeVideos", true),
                    includeHiddenSubfolders = o.optBoolean("includeHidden", false),
                    generateHashes = o.optBoolean("generateHashes", false),
                    hashScopeMode = ThumbHashScopeMode.fromStored(o.optString("hashScopeMode")),
                    hashFullReadThreshold = ThumbHashFullReadThreshold.fromStored(o.optString("hashFullReadThreshold")),
                ),
                serverLabelOrHost = o.optString("server"),
                shareOrVolumeLabel = o.optString("volume")
            )
        }.getOrNull()
    }
}

/** What `ExplorerScreen` needs to decide whether a tab sits inside an active sweep. */
data class RecursiveThumbJobView(
    val jobId: String,
    val mountId: String,
    val rootPaths: List<String>,
    val progress: RecursiveThumbProgress
) {
    fun covers(tabMountId: String, tabPath: String): Boolean {
        if (tabMountId != mountId) return false
        val norm = ExplorerPathUtils.normalizePath(tabPath)
        return rootPaths.any { ExplorerPathUtils.isSameOrDescendantPath(ExplorerPathUtils.normalizePath(it), norm) }
    }
}

/** Hands a job to the process that runs it (WorkManager `mediaProcessing` FGS in production). */
interface RecursiveThumbJobLauncher {
    fun launch(spec: RecursiveThumbJobSpec, resume: Boolean)
    fun cancel(jobId: String)
}

enum class RecursiveThumbRunOutcome { COMPLETED, CANCELLED, FAILED, CHECKPOINTED }

/**
 * Owns recursive thumbnail jobs: publishes live `500 ms`-throttled state into
 * [UnifiedEditConversionRegistry] (`TransfersQueueScreen` Tab 2), exposes [activeViews] for `ExplorerScreen`'s
 * header strip, and implements Tab 2 **Pause / Resume / Cancel / Retry** on top of [RecursiveThumbJobControl].
 *
 * Execution is delegated to [launcher] (a WorkManager worker, so the sweep is an Android 15-17
 * `mediaProcessing` foreground service with a clean `onTimeout()` checkpoint); without a launcher jobs run in [scope].
 */
class RecursiveThumbnailJobManager(
    private val scope: CoroutineScope,
    private val registry: UnifiedEditConversionRegistry,
    private val generatorFactory: suspend (RecursiveThumbJobSpec, RecursiveThumbJobControl, Boolean) -> RecursiveFolderThumbnailGenerator?,
    private val publishIntervalMs: Long = PUBLISH_INTERVAL_MS,
    private val notificationController: EditConversionNotificationController? = null,
    private val notificationTitleAndDetail: (EditConversionJobItem) -> Pair<String, String> = { item ->
        ("Thumbnails: ${item.rootLabel}") to "${item.unitsDone}/${item.unitsTotal} • ${item.itemsDone}/${item.itemsTotal}"
    },
    val locationQueueCoordinator: ThumbnailLocationQueueCoordinator = ThumbnailLocationQueueCoordinator()
) {
    @Volatile var launcher: RecursiveThumbJobLauncher? = null

    private class JobRuntime(
        val spec: RecursiveThumbJobSpec,
        val locationKey: StorageLocationQueueKey
    ) {
        val control = RecursiveThumbJobControl()
        val pauseWatcherRunning = AtomicBoolean(false)
        @Volatile var runner: Deferred<RecursiveThumbProgress>? = null
        @Volatile var generator: RecursiveFolderThumbnailGenerator? = null
        @Volatile var userCancelled = false
        @Volatile var pausedYieldRequested = false
        @Volatile var checkpointRequested = false
        @Volatile var resumeOnStart = false
        @Volatile var lastItem: EditConversionJobItem? = null
        @Volatile var lastProgress: RecursiveThumbProgress = RecursiveThumbProgress()
    }

    private val runtimes = ConcurrentHashMap<String, JobRuntime>()
    private val _activeViews = MutableStateFlow<List<RecursiveThumbJobView>>(emptyList())
    val activeViews: StateFlow<List<RecursiveThumbJobView>> = _activeViews.asStateFlow()

    /** Registers [spec] into its storage-location FIFO queue and starts immediately only if that location is idle. */
    fun enqueue(spec: RecursiveThumbJobSpec, resume: Boolean = false): String =
        when (val result = enqueueWithResult(spec, resume)) {
            is EnqueueThumbJobResult.StartedImmediately -> result.jobId
            is EnqueueThumbJobResult.QueuedBehindActive -> result.jobId
            is EnqueueThumbJobResult.Deduplicated -> result.existingJobId
        }

    fun enqueueWithResult(
        spec: RecursiveThumbJobSpec,
        resume: Boolean = false,
        allowDedup: Boolean = !resume
    ): EnqueueThumbJobResult =
        when (val decision = locationQueueCoordinator.submit(spec, allowDedup = allowDedup)) {
            is ThumbnailLocationQueueCoordinator.SubmitDecision.Deduplicated ->
                EnqueueThumbJobResult.Deduplicated(
                    existingJobId = decision.existingJobId,
                    locationKey = decision.locationKey,
                    isActiveNow = decision.isActiveNow,
                    queuePosition = decision.queuePosition
                )
            is ThumbnailLocationQueueCoordinator.SubmitDecision.StartNow -> {
                val rt = register(spec, decision.locationKey)
                rt.userCancelled = false
                rt.pausedYieldRequested = false
                rt.checkpointRequested = false
                rt.resumeOnStart = resume
                rt.control.resume()
                publishItem(rt, EditConversionJobState.RUNNING, EditConversionDelayReason.NONE, RecursiveThumbProgress(status = RecursiveThumbStatus.RUNNING))
                dispatchRuntime(rt, resume)
                refreshLocationQueuePositions(decision.locationKey.keyId)
                EnqueueThumbJobResult.StartedImmediately(spec.jobId, decision.locationKey)
            }
            is ThumbnailLocationQueueCoordinator.SubmitDecision.Queued -> {
                val rt = register(spec, decision.locationKey)
                rt.userCancelled = false
                rt.pausedYieldRequested = false
                rt.checkpointRequested = false
                rt.resumeOnStart = resume
                rt.control.resume()
                publishItem(rt, EditConversionJobState.QUEUED, EditConversionDelayReason.NONE, RecursiveThumbProgress(status = RecursiveThumbStatus.QUEUED))
                refreshLocationQueuePositions(decision.locationKey.keyId)
                EnqueueThumbJobResult.QueuedBehindActive(spec.jobId, decision.locationKey, decision.queuePosition)
            }
        }

    fun pause(jobId: String) {
        val rt = runtimes[jobId] ?: return
        val pausedWaitingLoc = locationQueueCoordinator.pauseWaitingJob(jobId)
        if (pausedWaitingLoc != null) {
            rt.control.pause()
            publishItem(rt, EditConversionJobState.PAUSED, EditConversionDelayReason.USER_PAUSED, rt.lastProgress.copy(status = RecursiveThumbStatus.PAUSED))
            refreshLocationQueuePositions(pausedWaitingLoc.keyId)
            return
        }
        rt.control.pause()
        rt.pausedYieldRequested = true
        publishItem(rt, EditConversionJobState.PAUSED, EditConversionDelayReason.USER_PAUSED, rt.lastProgress.copy(status = RecursiveThumbStatus.PAUSED))
        if (rt.pauseWatcherRunning.compareAndSet(false, true)) {
            scope.launch {
                try {
                    val gen = rt.generator
                    if (gen != null) {
                        withTimeoutOrNull(PAUSE_FLUSH_WAIT_MS) {
                            gen.progress.first { p ->
                                p.status == RecursiveThumbStatus.PAUSED ||
                                    p.status.isTerminal ||
                                    rt.userCancelled ||
                                    !rt.control.isPaused
                            }
                        }
                    }
                    if (!rt.control.isPaused || rt.userCancelled) return@launch
                    val promoted = locationQueueCoordinator.onJobPausedAndFlushed(jobId) ?: return@launch
                    if (launcher != null && rt.runner != null) {
                        rt.pausedYieldRequested = true
                        launcher?.cancel(jobId)
                    }
                    promoted.second?.let(::dispatchExistingJob)
                    refreshLocationQueuePositions(promoted.first.keyId)
                } finally {
                    rt.pauseWatcherRunning.set(false)
                }
            }
        }
    }

    fun resume(jobId: String) {
        val rt = runtimes[jobId] ?: return
        when (val decision = locationQueueCoordinator.onPausedJobResumed(jobId)) {
            is ThumbnailLocationQueueCoordinator.ResumeDecision.ResumeImmediately -> {
                rt.pausedYieldRequested = false
                rt.control.resume()
                publishItem(rt, EditConversionJobState.RUNNING, EditConversionDelayReason.NONE, rt.lastProgress.copy(status = RecursiveThumbStatus.RUNNING))
                if (rt.runner == null) {
                    dispatchRuntime(rt, resume = true)
                }
                refreshLocationQueuePositions(decision.locationKey.keyId)
            }
            is ThumbnailLocationQueueCoordinator.ResumeDecision.QueuedToRunNext -> {
                // Keep coroutine parked (if alive) until the currently active job yields/finishes.
                rt.control.pause()
                rt.pausedYieldRequested = true
                publishItem(rt, EditConversionJobState.QUEUED, EditConversionDelayReason.NONE, rt.lastProgress.copy(status = RecursiveThumbStatus.QUEUED))
                refreshLocationQueuePositions(decision.locationKey.keyId)
            }
            null -> {
                if (!rt.userCancelled && rt.runner != null) {
                    rt.pausedYieldRequested = false
                    rt.control.resume()
                    publishItem(rt, EditConversionJobState.RUNNING, EditConversionDelayReason.NONE, rt.lastProgress.copy(status = RecursiveThumbStatus.RUNNING))
                }
            }
        }
    }

    /** Promotes a waiting `QUEUED` job to slot `#1` on its storage location. */
    fun runNext(jobId: String): Boolean {
        val locKey = locationQueueCoordinator.promoteWaitingJobToFront(jobId) ?: return false
        refreshLocationQueuePositions(locKey.keyId)
        return true
    }

    /** Cancels all waiting (`QUEUED`) jobs for [locationKeyId] without disturbing the active job. */
    fun cancelQueuedForLocation(locationKeyId: String): Int {
        val cancelledIds = locationQueueCoordinator.cancelAllWaitingForLocation(locationKeyId)
        cancelledIds.forEach { id ->
            val rt = runtimes[id] ?: return@forEach
            rt.userCancelled = true
            rt.pausedYieldRequested = false
            rt.generator?.shouldCheckpointOnCancel = { false }
            rt.control.resume()
            launcher?.cancel(id)
            notificationController?.endSession(id)
            finish(rt, rt.lastProgress.copy(status = RecursiveThumbStatus.CANCELLED), advanceQueue = false)
        }
        refreshLocationQueuePositions(locationKeyId)
        return cancelledIds.size
    }

    /** Aborts remaining work immediately; thumbnails already flushed to `thumbs.1337db` are preserved. */
    fun cancel(jobId: String) {
        val rt = runtimes[jobId] ?: return
        rt.userCancelled = true
        rt.pausedYieldRequested = false
        rt.generator?.shouldCheckpointOnCancel = { false }
        val runner = rt.runner
        if (runner != null) {
            runner.cancel()
            rt.control.resume()
            launcher?.cancel(jobId)
        } else {
            rt.control.resume()
            launcher?.cancel(jobId)
            notificationController?.endSession(jobId)
            finish(rt, rt.lastProgress.copy(status = RecursiveThumbStatus.CANCELLED), advanceQueue = true)
        }
    }

    fun retry(jobId: String) {
        val rt = runtimes[jobId] ?: return
        val state = registry.get(jobId)?.state
        if (state != EditConversionJobState.FAILED && state != EditConversionJobState.CANCELLED) return
        enqueueWithResult(rt.spec, resume = true, allowDedup = false)
    }

    /** Called from `Worker.onStopped()` when the system stops the job (e.g. FGS `onTimeout()`). */
    fun requestSystemCheckpoint(jobId: String) {
        val rt = runtimes[jobId] ?: return
        rt.checkpointRequested = true
        rt.generator?.shouldCheckpointOnCancel = { !rt.userCancelled && !rt.pausedYieldRequested }
    }

    /** Pauses every running sweep (used on `TRIM_MEMORY` style pressure or when a vault locks). */
    fun pauseAll() = runtimes.keys.forEach(::pause)

    /**
     * Runs [spec] to completion on the calling coroutine. [onProgress] receives `500 ms`-throttled snapshots
     * (the worker forwards them to its single-slot foreground notification). When [onProgress] is `null`,
     * [notificationController] owns the single `(tag = null, notificationId)` notification slot directly.
     */
    @OptIn(FlowPreview::class)
    suspend fun runJob(
        spec: RecursiveThumbJobSpec,
        resume: Boolean = false,
        isExternalUserCancel: () -> Boolean = { false },
        onProgress: (suspend (EditConversionJobItem) -> Unit)? = null
    ): RecursiveThumbRunOutcome {
        val locKey = locationQueueCoordinator.claimDirectIfIdle(spec)
        val rt = register(spec, locKey)
        if (rt.userCancelled || isExternalUserCancel()) {
            rt.userCancelled = true
            notificationController?.endSession(spec.jobId)
            finish(rt, RecursiveThumbProgress(status = RecursiveThumbStatus.CANCELLED), advanceQueue = true)
            return RecursiveThumbRunOutcome.CANCELLED
        }
        val ownsNotification = onProgress == null && notificationController != null
        if (ownsNotification) {
            val initItem = rt.lastItem ?: EditConversionJobItem(
                jobId = spec.jobId,
                kind = EditConversionKind.RECURSIVE_THUMBNAILS,
                rootLabel = spec.rootLabel,
                locationKeyId = rt.locationKey.keyId,
                locationDisplayName = rt.locationKey.displayName,
                locationProtocolBadge = rt.locationKey.protocolBadge,
                locationShortLabel = rt.locationKey.shortTargetLabel,
                transferHostLabel = rt.locationKey.transferHostLabel
            )
            val (initTitle, initDetail) = notificationTitleAndDetail(initItem)
            notificationController.startOrAdoptSession(
                sessionId = spec.jobId,
                title = initTitle,
                batchId = spec.jobId,
                onCancel = { cancel(spec.jobId) }
            )
            notificationController.recordAndNotify(
                sessionId = spec.jobId,
                percent = 0,
                detail = initDetail,
                isForeground = false,
                forceFlush = true,
                titleOverride = initTitle
            )
        }
        try {
            val generator = generatorFactory(spec, rt.control, resume)
            if (generator == null) {
                finish(rt, RecursiveThumbProgress(status = RecursiveThumbStatus.FAILED, errorDetail = "Source unavailable"), advanceQueue = true)
                return RecursiveThumbRunOutcome.FAILED
            }
            rt.generator = generator
            // Any cancellation except an explicit user Cancel or pause-yield is a checkpoint: in-RAM thumbs flush first.
            generator.shouldCheckpointOnCancel = { !rt.userCancelled && !rt.pausedYieldRequested && !isExternalUserCancel() }
            val roots = spec.roots.map { r ->
                ExplorerNode(
                    mountId = spec.mountId, providerType = spec.providerType, path = r.path, name = r.name,
                    kind = ExplorerNodeKind.DIRECTORY, sizeBytes = 0L, lastModifiedMs = 0L, uriString = "", isHidden = false
                )
            }
            return coroutineScope {
                val reporter = launch {
                    generator.progress.sample(publishIntervalMs).collect { p ->
                        publishFromProgress(rt, p)?.let { item ->
                            if (onProgress != null) {
                                onProgress(item)
                            } else if (ownsNotification) {
                                val (title, detail) = notificationTitleAndDetail(item)
                                notificationController.recordAndNotify(
                                    sessionId = spec.jobId,
                                    percent = item.percent,
                                    detail = detail,
                                    isForeground = false,
                                    forceFlush = item.percent <= 0 || item.percent >= 100,
                                    titleOverride = title
                                )
                            }
                        }
                    }
                }
                val runner = async { generator.run(roots) }
                rt.runner = runner
                try {
                    val finalProgress = runner.await()
                    reporter.cancel()
                    finish(rt, finalProgress, advanceQueue = true)
                    RecursiveThumbRunOutcome.COMPLETED
                } catch (_: CancellationException) {
                    reporter.cancel()
                    val cancelledByUser = rt.userCancelled || isExternalUserCancel()
                    val yieldedForPause = !cancelledByUser && rt.pausedYieldRequested && rt.control.isPaused
                    withContext(NonCancellable) {
                        runner.join()
                        when {
                            cancelledByUser -> {
                                rt.userCancelled = true
                                finish(rt, generator.progress.value.copy(status = RecursiveThumbStatus.CANCELLED), advanceQueue = true)
                            }
                            yieldedForPause -> {
                                // Keep PAUSED state in the registry; queue slot was already yielded in pause().
                                publishItem(rt, EditConversionJobState.PAUSED, EditConversionDelayReason.USER_PAUSED, generator.progress.value.copy(status = RecursiveThumbStatus.PAUSED))
                            }
                            else -> {
                                checkpointDelayed(rt, generator.progress.value)
                            }
                        }
                    }
                    when {
                        cancelledByUser || yieldedForPause -> RecursiveThumbRunOutcome.CANCELLED
                        else -> RecursiveThumbRunOutcome.CHECKPOINTED
                    }
                } catch (t: Throwable) {
                    reporter.cancel()
                    finish(rt, generator.progress.value.copy(status = RecursiveThumbStatus.FAILED, errorDetail = t.message), advanceQueue = true)
                    RecursiveThumbRunOutcome.FAILED
                } finally {
                    rt.runner = null
                    rt.generator = null
                }
            }
        } finally {
            if (ownsNotification) {
                notificationController.endSession(spec.jobId)
            }
        }
    }

    // -------------------------------------------------------------------------------------------

    private fun dispatchExistingJob(jobId: String) {
        val rt = runtimes[jobId] ?: return
        if (rt.userCancelled) {
            val next = locationQueueCoordinator.onJobCancelledOrFinished(jobId)
            next?.second?.let(::dispatchExistingJob)
            next?.first?.let { refreshLocationQueuePositions(it.keyId) }
            return
        }
        rt.pausedYieldRequested = false
        if (rt.runner != null) {
            rt.control.resume()
            publishItem(rt, EditConversionJobState.RUNNING, EditConversionDelayReason.NONE, rt.lastProgress.copy(status = RecursiveThumbStatus.RUNNING))
        } else {
            rt.control.resume()
            publishItem(rt, EditConversionJobState.RUNNING, EditConversionDelayReason.NONE, rt.lastProgress.copy(status = RecursiveThumbStatus.RUNNING))
            dispatchRuntime(rt, resume = rt.resumeOnStart || rt.lastProgress.itemsProcessed > 0)
        }
    }

    private fun dispatchRuntime(rt: JobRuntime, resume: Boolean) {
        val l = launcher
        if (l != null) l.launch(rt.spec, resume) else scope.launch { runJob(rt.spec, resume) }
    }

    private fun register(spec: RecursiveThumbJobSpec, locationKey: StorageLocationQueueKey): JobRuntime {
        val existing = runtimes[spec.jobId]
        if (existing != null) return existing
        val rt = JobRuntime(spec, locationKey)
        runtimes[spec.jobId] = rt
        val item = EditConversionJobItem(
            jobId = spec.jobId,
            kind = EditConversionKind.RECURSIVE_THUMBNAILS,
            rootLabel = spec.rootLabel,
            locationKeyId = locationKey.keyId,
            locationDisplayName = locationKey.displayName,
            locationProtocolBadge = locationKey.protocolBadge,
            locationShortLabel = locationKey.shortTargetLabel,
            transferHostLabel = locationKey.transferHostLabel
        )
        rt.lastItem = item
        registry.register(item, object : EditConversionJobActions {
            override fun pause() = this@RecursiveThumbnailJobManager.pause(spec.jobId)
            override fun resume() = this@RecursiveThumbnailJobManager.resume(spec.jobId)
            override fun cancel() = this@RecursiveThumbnailJobManager.cancel(spec.jobId)
            override fun retry() = this@RecursiveThumbnailJobManager.retry(spec.jobId)
            override fun runNext() { this@RecursiveThumbnailJobManager.runNext(spec.jobId) }
            override fun cancelQueuedForLocation() { this@RecursiveThumbnailJobManager.cancelQueuedForLocation(locationKey.keyId) }
        })
        return rt
    }

    private fun publishFromProgress(rt: JobRuntime, p: RecursiveThumbProgress): EditConversionJobItem? {
        if (locationQueueCoordinator.queuePositionForJob(rt.spec.jobId) > 0) {
            return publishItem(rt, EditConversionJobState.QUEUED, EditConversionDelayReason.NONE, p.copy(status = RecursiveThumbStatus.QUEUED))
        }
        if (rt.control.isPaused && !p.status.isTerminal) {
            return publishItem(rt, EditConversionJobState.PAUSED, EditConversionDelayReason.USER_PAUSED, p.copy(status = RecursiveThumbStatus.PAUSED))
        }
        val (state, reason) = mapStatus(p.status)
        return publishItem(rt, state, reason, p)
    }

    private fun checkpointDelayed(rt: JobRuntime, p: RecursiveThumbProgress) {
        publishItem(rt, EditConversionJobState.DELAYED, EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT, p)
    }

    private fun finish(rt: JobRuntime, p: RecursiveThumbProgress, advanceQueue: Boolean) {
        val (state, reason) = mapStatus(p.status)
        if (state.isTerminal) _activeViews.update { list -> list.filterNot { it.jobId == rt.spec.jobId } }
        publishItem(rt, state, reason, p)
        if (advanceQueue) {
            val promoted = locationQueueCoordinator.onJobCancelledOrFinished(rt.spec.jobId)
            promoted?.second?.let(::dispatchExistingJob)
            promoted?.first?.let { refreshLocationQueuePositions(it.keyId) }
        }
    }

    private fun refreshLocationQueuePositions(locationKeyId: String) {
        val snap = locationQueueCoordinator.snapshotForLocation(locationKeyId)
        val queuedCount = snap?.queuedCount ?: 0
        val waitingIds = snap?.waitingJobIds.orEmpty()
        waitingIds.forEachIndexed { idx, id ->
            val rt = runtimes[id] ?: return@forEachIndexed
            val cur = registry.get(id) ?: rt.lastItem ?: return@forEachIndexed
            if (cur.state.isIncomplete) {
                val updated = cur.copy(queuePosition = idx + 1, queuedCountForLocation = queuedCount)
                rt.lastItem = updated
                registry.publish(updated)
            }
        }
        listOfNotNull(snap?.activeJobId).plus(snap?.pausedJobIds.orEmpty()).forEach { id ->
            val rt = runtimes[id] ?: return@forEach
            val cur = registry.get(id) ?: rt.lastItem ?: return@forEach
            if (cur.state.isIncomplete) {
                val updated = cur.copy(queuePosition = 0, queuedCountForLocation = queuedCount)
                rt.lastItem = updated
                registry.publish(updated)
            }
        }
        // Fallback when bucket is already removed after last job ends.
        if (snap == null) {
            runtimes.values.filter { it.locationKey.keyId == locationKeyId }.forEach { rt ->
                val cur = registry.get(rt.spec.jobId) ?: return@forEach
                if (cur.queuedCountForLocation != 0 || cur.queuePosition != 0) {
                    val updated = cur.copy(queuePosition = 0, queuedCountForLocation = 0)
                    rt.lastItem = updated
                    registry.publish(updated)
                }
            }
        }
    }

    private fun publishItem(
        rt: JobRuntime,
        state: EditConversionJobState,
        reason: EditConversionDelayReason,
        p: RecursiveThumbProgress
    ): EditConversionJobItem {
        rt.lastProgress = p
        val queuePos = if (state == EditConversionJobState.QUEUED) {
            locationQueueCoordinator.queuePositionForJob(rt.spec.jobId)
        } else 0
        val queuedCount = locationQueueCoordinator.queuedCountForLocation(rt.locationKey.keyId)
        val item = EditConversionJobItem(
            jobId = rt.spec.jobId,
            kind = EditConversionKind.RECURSIVE_THUMBNAILS,
            rootLabel = rt.spec.rootLabel,
            activePath = p.currentFolderPath,
            state = state,
            delayReason = reason,
            percent = if (state == EditConversionJobState.COMPLETED) 100 else p.percent,
            unitsDone = p.foldersCompleted,
            unitsTotal = p.foldersDiscovered,
            itemsDone = p.itemsProcessed,
            itemsTotal = p.itemsDiscovered,
            itemsPerSecond = p.itemsPerSecond,
            etaSeconds = p.etaSeconds,
            failedItems = p.failedItems,
            errorDetail = p.errorDetail,
            createdAtMs = rt.lastItem?.createdAtMs ?: 0L,
            locationKeyId = rt.locationKey.keyId,
            locationDisplayName = rt.locationKey.displayName,
            locationProtocolBadge = rt.locationKey.protocolBadge,
            locationShortLabel = rt.locationKey.shortTargetLabel,
            queuePosition = queuePos,
            queuedCountForLocation = queuedCount,
            transferHostLabel = rt.locationKey.transferHostLabel
        )
        rt.lastItem = item
        registry.publish(item)
        if (state.isIncomplete && state != EditConversionJobState.QUEUED) {
            val view = RecursiveThumbJobView(rt.spec.jobId, rt.spec.mountId, rt.spec.roots.map { it.path }, p.copy(status = statusFor(state, reason)))
            _activeViews.update { list ->
                val idx = list.indexOfFirst { it.jobId == view.jobId }
                if (idx < 0) list + view else list.toMutableList().also { it[idx] = view }
            }
        } else if (state == EditConversionJobState.QUEUED) {
            _activeViews.update { list -> list.filterNot { it.jobId == rt.spec.jobId } }
        }
        return item
    }

    private fun statusFor(state: EditConversionJobState, reason: EditConversionDelayReason): RecursiveThumbStatus = when {
        state == EditConversionJobState.QUEUED -> RecursiveThumbStatus.QUEUED
        state == EditConversionJobState.PAUSED -> RecursiveThumbStatus.PAUSED
        reason == EditConversionDelayReason.PAUSED_FOR_TRANSFER -> RecursiveThumbStatus.PAUSED_FOR_TRANSFER
        reason == EditConversionDelayReason.WAITING_FOR_NETWORK -> RecursiveThumbStatus.WAITING_FOR_NETWORK
        else -> RecursiveThumbStatus.RUNNING
    }

    private fun mapStatus(s: RecursiveThumbStatus): Pair<EditConversionJobState, EditConversionDelayReason> = when (s) {
        RecursiveThumbStatus.QUEUED -> EditConversionJobState.QUEUED to EditConversionDelayReason.NONE
        RecursiveThumbStatus.RUNNING -> EditConversionJobState.RUNNING to EditConversionDelayReason.NONE
        RecursiveThumbStatus.PAUSING, RecursiveThumbStatus.PAUSED ->
            EditConversionJobState.PAUSED to EditConversionDelayReason.USER_PAUSED
        RecursiveThumbStatus.PAUSED_FOR_TRANSFER ->
            EditConversionJobState.DELAYED to EditConversionDelayReason.PAUSED_FOR_TRANSFER
        RecursiveThumbStatus.WAITING_FOR_NETWORK ->
            EditConversionJobState.DELAYED to EditConversionDelayReason.WAITING_FOR_NETWORK
        RecursiveThumbStatus.COMPLETED -> EditConversionJobState.COMPLETED to EditConversionDelayReason.NONE
        RecursiveThumbStatus.CANCELLED -> EditConversionJobState.CANCELLED to EditConversionDelayReason.NONE
        RecursiveThumbStatus.FAILED -> EditConversionJobState.FAILED to EditConversionDelayReason.NONE
    }

    companion object {
        const val PUBLISH_INTERVAL_MS = 500L
        private const val PAUSE_FLUSH_WAIT_MS = 10_000L
        fun newJobId(): String = "recursive_thumbs:${java.util.UUID.randomUUID()}"
    }
}
