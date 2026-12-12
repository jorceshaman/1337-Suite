package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressSink
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbCanonicalKeys
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import java.io.File
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Proactive whole-folder dual-lane (`6` photo + `2` video) thumbnail scheduler backed by a compact
 * `java.util.BitSet` + lazy `tier2Cursor` (`~5.6 KB` for 45,000 items), bounded `Tier 0`/`Tier 1`
 * index sets, live `coilWaiterCount` tracking, and targeted `Tier 2` slot preemption.
 */
class SmbThumbnailFolderScheduler(
    private val packManager: SmbThumbnailPackManager
) {
    @Volatile var mirroredThumbDbStore: MirroredThumbDbStore? = null
    @Volatile var serverLabelProvider: (String) -> String = { it }
    @Volatile var shouldYieldTier2ForMount: (mountId: String, folderPath: String) -> Boolean = { _, _ -> false }

    private class RegisteredFolderEntries(
        val mountId: String,
        val normFolder: String,
        val epoch: Long,
        val entries: List<ExplorerNode>
    ) {
        fun findByName(fileName: String): ExplorerNode? {
            for (i in entries.indices) {
                val e = entries[i]
                if (e.name == fileName) return e
            }
            return null
        }
    }

    private class FolderSweepSession(
        val tabId: String?,
        val mountId: String,
        val normFolder: String,
        val epoch: Long,
        val viewportQueue: FolderViewportTaskQueue
    ) {
        val cancelled = AtomicBoolean(false)
    }

    val inFlightRequests = ConcurrentHashMap<String, CompletableDeferred<ByteArray?>>()
    private val registeredFolders = ConcurrentHashMap<String, RegisteredFolderEntries>()
    private val activeSessionsByFolder = ConcurrentHashMap<String, FolderSweepSession>()
    private val standaloneInFlightByFolder = ConcurrentHashMap<String, AtomicInteger>()

    /** Stores only the shared `List<ExplorerNode>` reference per active folder (zero per-file map bloat). */
    fun registerFolderNodes(
        mountId: String,
        folderPath: String,
        nodes: List<ExplorerNode>,
        requestEpoch: Long
    ) {
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        registeredFolders[folderSessionKey(mountId, normFolder)] =
            RegisteredFolderEntries(mountId, normFolder, requestEpoch, nodes)
        if (registeredFolders.size > MAX_REGISTERED_FOLDERS) {
            val activeEpochs = activeSessionsByFolder.values.mapTo(HashSet()) { it.epoch }
            registeredFolders.entries.removeIf { it.value.epoch !in activeEpochs && it.value.epoch < requestEpoch }
        }
    }

    fun activeStandaloneCountForFolder(mountId: String, folderPath: String): Int {
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        return standaloneInFlightByFolder[folderSessionKey(mountId, normFolder)]?.get() ?: 0
    }

    fun itemKey(mountId: String, virtualPath: String): String =
        "$mountId::${ExplorerPathUtils.normalizePath(virtualPath)}"

    fun hasInteractiveDemand(): Boolean =
        activeSessionsByFolder.values.any { !it.cancelled.get() && it.viewportQueue.hasInteractivePending() } ||
            standaloneInFlightByFolder.values.any { it.get() > 0 }

    fun hasInteractiveDemandForMount(mountId: String): Boolean =
        activeSessionsByFolder.values.any {
            it.mountId == mountId && !it.cancelled.get() && it.viewportQueue.hasInteractivePending()
        } || standaloneInFlightByFolder.entries.any { (k, count) ->
            k.startsWith("$mountId::") && count.get() > 0
        }

    private fun folderSessionKey(mountId: String, normFolder: String): String = "$mountId::$normFolder"

    fun onEpochChanged(tabId: String?, nextMountId: String?, nextFolderPath: String?, newEpoch: Long) {
        val nextFolderKey = if (nextMountId != null && nextFolderPath != null) {
            folderSessionKey(nextMountId, SmbThumbnailPackCache.normalizeFolderPath(nextFolderPath))
        } else null
        val toCancel = activeSessionsByFolder.entries.toList().filter { (key, session) ->
            when {
                tabId == null -> true
                session.tabId != null && session.tabId == tabId -> key != nextFolderKey || session.epoch < newEpoch
                else -> false
            }
        }
        toCancel.forEach { (key, session) ->
            if (activeSessionsByFolder.remove(key, session)) {
                cancelSessionDeferreds(session)
                registeredFolders.remove(key)
            }
        }
    }

    fun updateVisibleRange(tabId: String?, mountId: String, folderPath: String, newRange: IntRange) =
        updateViewport(tabId, mountId, folderPath, newRange, emptyList(), null)

    fun updateViewport(
        tabId: String?,
        mountId: String,
        folderPath: String,
        visibleRange: IntRange,
        visiblePaths: Collection<String> = emptyList(),
        generation: Long? = null
    ) {
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        val session = activeSessionsByFolder[folderSessionKey(mountId, normFolder)]
            ?: activeSessionsByFolder.values.firstOrNull { tabId != null && it.tabId == tabId }
            ?: return
        val visibleNames = if (visiblePaths.isEmpty()) emptyList() else visiblePaths.map { it.substringAfterLast('/') }
        session.viewportQueue.updateViewport(visibleRange, visibleNames, generation)
    }

    fun activeCoilWaiterCountFor(mountId: String, virtualPath: String): Int {
        val parentFolder = SmbThumbnailPackCache.normalizeFolderPath(ExplorerPathUtils.parentPath(virtualPath, "/") ?: "/")
        val session = activeSessionsByFolder[folderSessionKey(mountId, parentFolder)] ?: return 0
        val idx = session.viewportQueue.findEntryIndexByPath(virtualPath)
        return if (idx >= 0) session.viewportQueue.coilWaiterCountFor(idx) else 0
    }

    fun priorityTierFor(mountId: String, virtualPath: String): Int {
        val parentFolder = SmbThumbnailPackCache.normalizeFolderPath(ExplorerPathUtils.parentPath(virtualPath, "/") ?: "/")
        val session = activeSessionsByFolder[folderSessionKey(mountId, parentFolder)] ?: return 2
        val idx = session.viewportQueue.findEntryIndexByPath(virtualPath)
        return if (idx >= 0) session.viewportQueue.priorityTierFor(idx) else 2
    }

    fun getCachedThumbFileIfValid(mountId: String, virtualPath: String): File? {
        val meta = registeredMetaFor(mountId, virtualPath) ?: return null
        return packManager.getValidLocalThumbFile(mountId, virtualPath, meta.first, meta.second)
    }

    fun registeredMetaFor(mountId: String, virtualPath: String): Triple<Long, Long, ThumbnailLane>? {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parentFolder = SmbThumbnailPackCache.normalizeFolderPath(ExplorerPathUtils.parentPath(normPath, "/") ?: "/")
        val reg = registeredFolders[folderSessionKey(mountId, parentFolder)] ?: return null
        val node = reg.findByName(normPath.substringAfterLast('/')) ?: return null
        val lane = SmbThumbnailPackManager.classifyThumbnailLane(node) ?: return null
        return Triple(node.sizeBytes, node.modifiedMs, lane)
    }

    suspend fun awaitOrPromoteInFlight(mountId: String, virtualPath: String): InFlightJoinResult {
        val key = itemKey(mountId, virtualPath)
        val parentFolder = SmbThumbnailPackCache.normalizeFolderPath(ExplorerPathUtils.parentPath(virtualPath, "/") ?: "/")
        val session = activeSessionsByFolder[folderSessionKey(mountId, parentFolder)]
        if (session != null) {
            val idx = session.viewportQueue.findEntryIndexByPath(virtualPath)
            if (idx >= 0) {
                val deferred = inFlightRequests[key] ?: session.viewportQueue.getOrCreateDeferredForIndex(idx)
                if (deferred != null) {
                    session.viewportQueue.onCoilWaiterEnter(idx)
                    return try {
                        InFlightJoinResult(found = true, bytes = deferred.await())
                    } catch (ce: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        InFlightJoinResult(found = false, bytes = null)
                    } catch (_: Throwable) {
                        InFlightJoinResult(found = true, bytes = null)
                    } finally {
                        session.viewportQueue.onCoilWaiterExit(idx)
                    }
                }
            }
        }
        val standalone = inFlightRequests[key] ?: return InFlightJoinResult(found = false, bytes = null)
        return try {
            InFlightJoinResult(found = true, bytes = standalone.await())
        } catch (ce: CancellationException) {
            currentCoroutineContext().ensureActive()
            InFlightJoinResult(found = false, bytes = null)
        } catch (_: Throwable) {
            InFlightJoinResult(found = true, bytes = null)
        }
    }

    suspend fun runSingleFlightStandalone(
        mountId: String,
        virtualPath: String,
        countsAsInteractive: Boolean = true,
        block: suspend () -> ByteArray?
    ): ByteArray? {
        val key = itemKey(mountId, virtualPath)
        val mine = CompletableDeferred<ByteArray?>()
        val existing = inFlightRequests.putIfAbsent(key, mine)
        if (existing != null) {
            return try { existing.await() } catch (ce: CancellationException) {
                currentCoroutineContext().ensureActive(); null
            } catch (_: Throwable) { null }
        }
        val parentFolder = SmbThumbnailPackCache.normalizeFolderPath(ExplorerPathUtils.parentPath(virtualPath, "/") ?: "/")
        val folderCounter = if (countsAsInteractive) {
            standaloneInFlightByFolder.computeIfAbsent(folderSessionKey(mountId, parentFolder)) { AtomicInteger(0) }
        } else null
        folderCounter?.incrementAndGet()
        return try {
            block().also { mine.complete(it) }
        } catch (ce: CancellationException) {
            mine.cancel(ce); throw ce
        } catch (t: Throwable) {
            mine.complete(null); throw t
        } finally {
            folderCounter?.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
            inFlightRequests.remove(key, mine)
        }
    }

    suspend fun warmFolder(
        requestEpoch: Long,
        mountId: String,
        folderPath: String,
        nodes: List<ExplorerNode>,
        mode: ExplorerRemoteThumbMode,
        initialVisibleRange: IntRange,
        ioAdapter: FolderThumbIoAdapter,
        onThumbCached: (ExplorerNode) -> Unit = {},
        tabId: String? = null,
        initialVisiblePaths: Set<String> = emptySet(),
        initialViewportGeneration: Long = 1L,
        progress: ExplorerThumbnailProgressSink? = null,
        hashSweepConfig: com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig =
            com.danielsapps.suite1337.core.explorer.thumbs.FolderHashSweepConfig()
    ) {
        if ((mode == ExplorerRemoteThumbMode.OFF && !hashSweepConfig.enabled) || nodes.isEmpty()) return
        val normFolder = SmbThumbnailPackCache.normalizeFolderPath(folderPath)
        packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)

        val laneByIndex = ByteArray(nodes.size)
        val claimedOrDoneBits = BitSet(nodes.size)
        var totalEligible = 0
        for (i in nodes.indices) {
            val lane = SmbThumbnailPackManager.classifyThumbnailLane(nodes[i])
            if (lane == null) {
                claimedOrDoneBits.set(i)
            } else {
                laneByIndex[i] = FolderViewportTaskQueue.laneCode(lane)
                totalEligible++
            }
        }
        if (totalEligible == 0 && !hashSweepConfig.enabled) return
        val fullStreamHashes = ConcurrentHashMap<String, com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result>()

        val sessionKey = folderSessionKey(mountId, normFolder)
        registeredFolders[sessionKey] = RegisteredFolderEntries(mountId, normFolder, requestEpoch, nodes)

        val useUniversalStore = packManager.universalThumbPackStore
        val localMirroredStore = mirroredThumbDbStore
        val mirroredSpec = SmbThumbnailMirroredSeedHelper.smbMirroredSpec(
            localMirroredStore, mountId, normFolder, serverLabelProvider
        )
        val canonicalFolderKey = ThumbCanonicalKeys.folderKey(mountId, normFolder)
        val isLegacyV1PackMode = localMirroredStore == null && !(ioAdapter is SmbClientThumbIoAdapter && useUniversalStore != null)
        val existingPackMap = if (isLegacyV1PackMode) LinkedHashMap<String, ThumbEntry>() else null
        val mergedPackEntries = if (isLegacyV1PackMode && mode == ExplorerRemoteThumbMode.SHARED_PACK) {
            ConcurrentHashMap<String, ThumbEntry>()
        } else null
        val packWriteMutex = Mutex()
        val uncommittedPackCount = AtomicInteger(0)
        val shareWriteAccessDenied = AtomicBoolean(false)
        val v2Planner = V2FlushPlanner()

        progress?.onSeeding(0)
        val alreadyIndexedCount = SmbThumbnailMirroredSeedHelper.seedAndCollectIndexedNames(
            packManager = packManager, localMirroredStore = localMirroredStore, mirroredSpec = mirroredSpec,
            ioAdapter = ioAdapter, mountId = mountId, normFolder = normFolder,
            canonicalFolderKey = canonicalFolderKey, nodes = nodes, laneByIndex = laneByIndex,
            claimedOrDoneBits = claimedOrDoneBits, mode = mode,
            timestampToleranceMs = TIMESTAMP_TOLERANCE_MS, onThumbCached = onThumbCached
        )

        val flushBatchInterval = if (ioAdapter is SmbClientThumbIoAdapter && (localMirroredStore != null || useUniversalStore != null)) {
            V2_APPEND_BATCH_SIZE
        } else PACK_CHECKPOINT_INTERVAL

        suspend fun commitPackCheckpoint(force: Boolean, ignoreEpoch: Boolean = false) {
            if (localMirroredStore != null && mirroredSpec != null) {
                packWriteMutex.withLock {
                    val toFlush = v2Planner.snapshot()
                    if (toFlush.isEmpty()) return@withLock
                    if (!ignoreEpoch && !packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) return@withLock
                    val packItems = toFlush.map { e ->
                        PackWriteItem(e.fileName, e.sourceSizeBytes, e.sourceLastModifiedMs, e.width, e.height, ThumbPackFormatCode.WEBP, e.encodedBytes)
                    }
                    localMirroredStore.upsertEntries(mirroredSpec, packItems)
                    packManager.packCommitCount.incrementAndGet()
                    v2Planner.markFlushed(toFlush)
                }
                return
            }
            if (mode != ExplorerRemoteThumbMode.SHARED_PACK || shareWriteAccessDenied.get()) return
            packWriteMutex.withLock {
                if (shareWriteAccessDenied.get()) return@withLock
                val smbAdapter = ioAdapter as? SmbClientThumbIoAdapter
                if (smbAdapter != null && useUniversalStore != null) {
                    val toFlush = v2Planner.snapshot()
                    val folderKey = ThumbCanonicalKeys.folderKey(mountId, normFolder)
                    val backend = SmbFolderThumbPackCoordinator.smbBackendFor(smbAdapter.smbClient, normFolder)
                    if (toFlush.isEmpty() && useUniversalStore.queuedAppendCount(folderKey) == 0) return@withLock
                    if (!ignoreEpoch && !packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) return@withLock
                    useUniversalStore.flushQueued(folderKey, backend)
                    if (toFlush.isEmpty()) return@withLock
                    val ok = SmbFolderThumbPackCoordinator.flushV2Batch(useUniversalStore, mountId, normFolder, backend, toFlush)
                    if (ok) { packManager.packCommitCount.incrementAndGet(); v2Planner.markFlushed(toFlush) }
                    else shareWriteAccessDenied.set(true)
                    return@withLock
                }
                val merged = mergedPackEntries ?: return@withLock
                val threshold = if (force) 1 else flushBatchInterval
                val pendingCount = uncommittedPackCount.get()
                if (pendingCount < threshold || merged.isEmpty()) return@withLock
                if (!packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) return@withLock
                val snapshot = LinkedHashMap<String, ThumbEntry>(merged)
                val parsed = SmbThumbnailPackCache.ParsedPack(System.currentTimeMillis(), snapshot)
                val packBytes = SmbThumbnailPackCache.encodePack(parsed)
                if (packBytes.size > SmbThumbnailPackCache.MAX_PACK_SIZE_BYTES) return@withLock
                val committed = ioAdapter.writePackAtomic(
                    folderPath = normFolder, packBytes = packBytes,
                    onBeforeCommitCheck = { packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder) },
                    onAccessDenied = { shareWriteAccessDenied.set(true) }
                )
                if (committed) {
                    packManager.packCommitCount.incrementAndGet()
                    uncommittedPackCount.updateAndGet { cur -> (cur - pendingCount).coerceAtLeast(0) }
                    ioAdapter.mirrorPackLocally(normFolder, parsed)
                }
            }
        }

        if (isLegacyV1PackMode && mode == ExplorerRemoteThumbMode.SHARED_PACK && existingPackMap != null && mergedPackEntries != null) {
            packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
            val rawPack = runCatching {
                ioAdapter.readPackBytes(normFolder, { packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder) }) {
                    packManager.chunkChecksPassed.incrementAndGet()
                    packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
                }
            }.getOrElse { if (it is CancellationException) throw it else null }
            val decoded = rawPack?.takeIf { it.isNotEmpty() }?.let { runCatching { SmbThumbnailPackCache.decodePack(it) }.getOrNull() }
            if (decoded != null) {
                existingPackMap.putAll(decoded.entries)
                mergedPackEntries.putAll(decoded.entries)
                for (i in nodes.indices) {
                    if (laneByIndex[i] == FolderViewportTaskQueue.LANE_SKIP) continue
                    val node = nodes[i]
                    val entry = decoded.entries[node.name] ?: continue
                    if (entry.sourceSizeBytes == node.sizeBytes && abs(entry.sourceLastModifiedMs - node.modifiedMs) <= TIMESTAMP_TOLERANCE_MS) {
                        packManager.packHitCount.incrementAndGet()
                        packManager.writeLocalCachedThumb(mountId, node.path, node.sizeBytes, node.modifiedMs, entry.encodedBytes)
                        onThumbCached(node)
                    }
                }
            }
        }

        var localCachedCount = 0
        for (i in nodes.indices) {
            if ((i and 0xFF) == 0) packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
            if (claimedOrDoneBits.get(i)) continue
            val node = nodes[i]
            val localFile = packManager.getValidLocalThumbFile(mountId, node.path, node.sizeBytes, node.modifiedMs) ?: continue
            claimedOrDoneBits.set(i)
            localCachedCount++
            packManager.cacheHitCount.incrementAndGet()
            onThumbCached(node)
            if (mergedPackEntries != null && existingPackMap != null) {
                val existing = existingPackMap[node.name]
                val inPack = existing != null && existing.sourceSizeBytes == node.sizeBytes &&
                    abs(existing.sourceLastModifiedMs - node.modifiedMs) <= TIMESTAMP_TOLERANCE_MS
                if (!inPack) {
                    runCatching { localFile.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { bytes ->
                        mergedPackEntries[node.name] = ThumbEntry(
                            node.name, node.sizeBytes, node.modifiedMs,
                            SmbThumbnailPackManager.TARGET_EDGE_PX, SmbThumbnailPackManager.TARGET_EDGE_PX,
                            SmbThumbnailPackCache.ThumbFormat.WEBP, bytes
                        )
                        uncommittedPackCount.incrementAndGet()
                    }
                }
            }
        }

        val viewportQueue = FolderViewportTaskQueue(
            entries = nodes, laneByIndex = laneByIndex, claimedOrDoneBits = claimedOrDoneBits,
            mountId = mountId, initialVisibleRange = initialVisibleRange,
            initialVisibleNames = initialVisiblePaths.map { it.substringAfterLast('/') },
            initialGeneration = initialViewportGeneration,
            photoMaxPermits = packManager.effectivePhotoWorkerCount,
            videoMaxPermits = packManager.effectiveVideoWorkerCount,
            itemKeyBuilder = { m, n -> itemKey(m, n.path) }
        )
        val session = FolderSweepSession(tabId, mountId, normFolder, requestEpoch, viewportQueue)
        activeSessionsByFolder.put(sessionKey, session)?.let { previous ->
            if (previous.epoch <= requestEpoch) cancelSessionDeferreds(previous)
        }
        progress?.onPlanned(alreadyIndexedCount + localCachedCount)

        try {
            if (!session.viewportQueue.hasAnyPending()) {
                commitPackCheckpoint(force = true)
            } else {
            supervisorScope {
                suspend fun runLaneWorker(lane: ThumbnailLane) {
                    while (true) {
                        if (session.cancelled.get()) throw CancellationException("Folder sweep cancelled")
                        packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
                        if (SmbTransferActivity.isTransferActive(mountId)) {
                            progress?.onTransferPause(true)
                            try { SmbTransferActivity.awaitQuiet(mountId) } finally { progress?.onTransferPause(false) }
                        }
                        while (!session.viewportQueue.hasInteractivePendingForLane(lane) &&
                            session.viewportQueue.hasPending(lane) &&
                            shouldYieldTier2ForMount(mountId, normFolder)
                        ) {
                            if (session.cancelled.get()) throw CancellationException("Folder sweep cancelled")
                            packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
                            if (v2Planner.snapshot().isNotEmpty()) commitPackCheckpoint(force = true)
                            delay(TIER2_YIELD_POLL_MS)
                        }
                        val slot = session.viewportQueue.popNextSlot(lane) ?: break
                        val task = slot.task
                        inFlightRequests[task.key] = task.deferred
                        if (localMirroredStore != null && mirroredSpec != null &&
                            localMirroredStore.hasFreshLocalEntrySync(mirroredSpec, task.node.name, task.node.sizeBytes, task.node.modifiedMs)
                        ) {
                            val existingBytes = localMirroredStore.readThumbnailWebpSync(mirroredSpec, task.node.name, task.node.sizeBytes, task.node.modifiedMs)
                            session.viewportQueue.completeSlot(lane, slot)
                            progress?.onItemsProcessed()
                            if (!task.deferred.isCompleted) task.deferred.complete(existingBytes)
                            inFlightRequests.remove(task.key, task.deferred)
                            if (existingBytes != null) {
                                packManager.notifyThumbReady(mountId, normFolder, task.node.path)
                                onThumbCached(task.node)
                            }
                            continue
                        }
                        var encodedBytes: ByteArray? = null
                        var wasPreempted = false
                        try {
                            val entry = supervisorScope {
                                val taskJob = async {
                                    if (lane == ThumbnailLane.VIDEO) {
                                        packManager.fetchOrGenerateVideoThumbnail(
                                            requestEpoch = requestEpoch, mountId = mountId, folderPath = normFolder,
                                            fileName = task.node.name, virtualPath = task.node.path,
                                            sizeBytes = task.node.sizeBytes, lastModifiedMs = task.node.modifiedMs,
                                            checkTaskActive = { slot.throwIfPreempted() },
                                            withSeekableSource = { onBeforeOpen, onChunkCheck, block ->
                                                runCatching {
                                                    ioAdapter.withVideoSeekableSource(
                                                        node = task.node,
                                                        onBeforeOpen = { slot.throwIfPreempted(); onBeforeOpen() },
                                                        onChunkCheck = { slot.throwIfPreempted(); onChunkCheck() },
                                                        checkActive = {
                                                            slot.throwIfPreempted()
                                                            if (session.cancelled.get() || !packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) {
                                                                throw CancellationException("Video sweep superseded for $normFolder")
                                                            }
                                                        },
                                                        block = { src -> block(src) }
                                                    )
                                                }.getOrElse { err -> if (err is CancellationException) throw err else null }
                                            }
                                        )
                                    } else {
                                        packManager.fetchOrGeneratePhotoProbeThumbnail(
                                            requestEpoch = requestEpoch, mountId = mountId, folderPath = normFolder,
                                            fileName = task.node.name, virtualPath = task.node.path,
                                            sizeBytes = task.node.sizeBytes, lastModifiedMs = task.node.modifiedMs,
                                            onBeforeDecode = { slot.phase.set(ThumbSlotPhase.DECODING) },
                                            onFullStreamHashed = if (hashSweepConfig.enabled) { res ->
                                                fullStreamHashes[ThumbCanonicalKeys.entryName(task.node.name)] = res
                                            } else null,
                                            readProbeCancellable = { onBeforeOpen, onChunkCheck ->
                                                runCatching {
                                                    ioAdapter.readPhotoOrPreview(
                                                        node = task.node,
                                                        onBeforeOpen = { slot.throwIfPreempted(); onBeforeOpen() },
                                                        onChunkCheck = { slot.throwIfPreempted(); onChunkCheck() }
                                                    )
                                                }.getOrElse { err -> if (err is CancellationException) throw err else null }
                                            }
                                        )
                                    }
                                }
                                slot.attachJob(taskJob)
                                try { taskJob.await() } finally { slot.detachJob() }
                            }
                            if (entry != null) {
                                encodedBytes = entry.encodedBytes
                                useUniversalStore?.putWebpImmediate(canonicalFolderKey, entry.fileName, entry.sourceSizeBytes, entry.sourceLastModifiedMs, entry.encodedBytes)
                                if (!task.deferred.isCompleted) task.deferred.complete(entry.encodedBytes)
                                packManager.notifyThumbReady(mountId, normFolder, task.node.path)
                                onThumbCached(task.node)
                                if (localMirroredStore != null || (ioAdapter is SmbClientThumbIoAdapter && useUniversalStore != null)) {
                                    v2Planner.add(entry)
                                    if (v2Planner.shouldFlush(tier0Drained = !session.viewportQueue.hasVisiblePending())) {
                                        commitPackCheckpoint(force = false)
                                    }
                                } else if (mergedPackEntries != null) {
                                    mergedPackEntries[entry.fileName] = entry
                                    if (uncommittedPackCount.incrementAndGet() >= flushBatchInterval) commitPackCheckpoint(force = false)
                                }
                            }
                        } catch (ce: CancellationException) {
                            if (slot.preempted.get() && !session.cancelled.get() && packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) {
                                wasPreempted = true
                                inFlightRequests.remove(task.key, task.deferred)
                                session.viewportQueue.requeuePreemptedSlot(lane, slot)
                                continue
                            }
                            if (!session.cancelled.get() && packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) {
                                currentCoroutineContext().ensureActive()
                                wasPreempted = true
                                session.viewportQueue.completeSlot(lane, slot)
                                progress?.onItemsProcessed()
                                if (!task.deferred.isCompleted) task.deferred.complete(null)
                                inFlightRequests.remove(task.key, task.deferred)
                                continue
                            }
                            task.deferred.cancel(ce)
                            session.viewportQueue.completeSlot(lane, slot)
                            inFlightRequests.remove(task.key, task.deferred)
                            throw ce
                        } catch (_: Throwable) {
                            encodedBytes = null
                        } finally {
                            if (!wasPreempted) {
                                session.viewportQueue.completeSlot(lane, slot)
                                progress?.onItemsProcessed()
                                if (!task.deferred.isCompleted) task.deferred.complete(encodedBytes)
                                inFlightRequests.remove(task.key, task.deferred)
                            }
                        }
                    }
                }
                repeat(packManager.effectivePhotoWorkerCount) { launch(Dispatchers.IO) { runLaneWorker(ThumbnailLane.PHOTO) } }
                repeat(packManager.effectiveVideoWorkerCount) { launch(Dispatchers.IO) { runLaneWorker(ThumbnailLane.VIDEO) } }
            }
            if (!session.cancelled.get() && packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) progress?.onSweepComplete()
            commitPackCheckpoint(force = true)
            }
            if (hashSweepConfig.enabled && localMirroredStore != null && mirroredSpec != null &&
                ioAdapter is SmbClientThumbIoAdapter && !session.cancelled.get() &&
                packManager.isRequestStillActive(requestEpoch, mountId, normFolder)
            ) {
                com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper.sweepFolderHashes(
                    store = localMirroredStore,
                    spec = mirroredSpec,
                    nodes = nodes,
                    config = hashSweepConfig,
                    preComputedByName = fullStreamHashes,
                    computeHash = { hashNode, hook ->
                        com.danielsapps.suite1337.core.explorer.thumbs.ExplorerHashSweepHelper.computeSmbFileHash(
                            smbClient = ioAdapter.smbClient,
                            node = hashNode,
                            config = hashSweepConfig,
                            onChunkHook = hook,
                        )
                    },
                    onChunkHook = {
                        if (session.cancelled.get()) throw CancellationException("Folder hash sweep cancelled")
                        packManager.ensureActiveOrCancel(requestEpoch, mountId, normFolder)
                        if (SmbTransferActivity.isTransferActive(mountId)) {
                            SmbTransferActivity.awaitQuiet(mountId)
                        }
                    },
                )
            }
        } finally {
            withContext(NonCancellable) { runCatching { commitPackCheckpoint(force = true, ignoreEpoch = true) } }
            cancelSessionDeferreds(session)
            activeSessionsByFolder.remove(sessionKey, session)
            if (!packManager.isRequestStillActive(requestEpoch, mountId, normFolder)) registeredFolders.remove(sessionKey)
        }
    }

    fun stopSweepForTab(tabId: String) {
        activeSessionsByFolder.values.filter { it.tabId == tabId }.forEach { cancelSessionDeferreds(it) }
    }

    /**
     * Cancels active thumbnail sweeps and in-flight requests overlapping [sourcePaths] on
     * [mountId] so open SMB read handles never cause `STATUS_SHARING_VIOLATION` during moves.
     */
    fun cancelInFlightUnderPaths(mountId: String, sourcePaths: Collection<String>) {
        if (sourcePaths.isEmpty()) return
        val normSources = sourcePaths.map { ExplorerPathUtils.normalizePath(it) }
        val cancelErr = CancellationException("Paused for SMB move on $mountId")
        activeSessionsByFolder.entries.toList().forEach { (_, session) ->
            if (session.mountId != mountId) return@forEach
            val overlaps = normSources.any { src ->
                val srcParent = ExplorerPathUtils.parentPath(src, "/") ?: "/"
                ExplorerPathUtils.isSameOrDescendantPath(src, session.normFolder) ||
                    ExplorerPathUtils.normalizePath(srcParent) == ExplorerPathUtils.normalizePath(session.normFolder)
            }
            if (overlaps) cancelSessionDeferreds(session)
        }
        inFlightRequests.entries.toList().forEach { (key, def) ->
            if (!key.startsWith("$mountId::")) return@forEach
            val path = key.substringAfter("$mountId::")
            if (normSources.any { src -> ExplorerPathUtils.isSameOrDescendantPath(src, path) }) {
                if (inFlightRequests.remove(key, def) && !def.isCompleted) {
                    def.cancel(cancelErr)
                }
            }
        }
    }

    private fun cancelSessionDeferreds(session: FolderSweepSession) {
        session.cancelled.set(true)
        val cancelErr = CancellationException("Folder thumbnail sweep aborted for ${session.normFolder}")
        session.viewportQueue.clearAll(cancelErr)
        val prefix = "${session.mountId}::${session.normFolder}/"
        inFlightRequests.entries.removeIf { (k, def) ->
            if (k.startsWith(prefix)) {
                if (!def.isCompleted) def.cancel(cancelErr)
                true
            } else false
        }
    }

    companion object {
        const val LOOKAHEAD_AFTER = 36
        const val LOOKAHEAD_BEFORE = 18
        const val PACK_CHECKPOINT_INTERVAL = 25
        const val V2_APPEND_BATCH_SIZE = 50
        private const val TIER2_YIELD_POLL_MS = 100L
        private const val MAX_REGISTERED_FOLDERS = 8
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L

        internal fun computePriorityRank(folderIndex: Int, visibleRange: IntRange, isPromoted: Boolean): Long {
            if (isPromoted) return folderIndex.toLong()
            val first = visibleRange.first; val last = visibleRange.last
            if (!visibleRange.isEmpty() && first <= last) {
                if (folderIndex in first..last) return 1_000_000L + (folderIndex - first).toLong()
                if (folderIndex in (last + 1)..(last + LOOKAHEAD_AFTER)) return 2_000_000L + (folderIndex - (last + 1)).toLong()
                val backStart = (first - LOOKAHEAD_BEFORE).coerceAtLeast(0)
                if (folderIndex in backStart..(first - 1)) return 3_000_000L + ((first - 1) - folderIndex).toLong()
            }
            return 4_000_000L + folderIndex.toLong()
        }
    }
}
