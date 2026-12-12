package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailFolderScheduler
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import java.io.File
import java.util.BitSet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Proactive whole-folder sweep for local (`LOCAL_DIRECT`) folders backed by a `BitSet(entries.size)`
 * + lazy `tier2PhotoCursor` / `tier2VideoCursor` so 50,000-photo local folders keep zero per-file
 * pending queues on the heap. Visible `Tier 0`/`Tier 1` items decode immediately while off-screen
 * `Tier 2` items yield whenever an active `ThumbnailLocationQueueCoordinator` job owns this location.
 */
internal class LocalFolderThumbnailSweeper(
    private val store: MirroredThumbDbStore,
    private val decode: (File, ThumbnailLane) -> ByteArray? = LocalThumbnailWebpDecoder::decodeWebp,
    private val classifyLane: (ExplorerNode) -> ThumbnailLane? = { SmbThumbnailPackManager.classifyThumbnailLane(it) },
    private val photoWorkers: Int = SmbThumbnailPackManager.PHOTO_THUMB_PERMITS,
    private val videoWorkers: Int = SmbThumbnailPackManager.VIDEO_THUMB_PERMITS,
    private val thumbManager: SmbThumbnailPackManager? = null,
    private val locationKeyId: String = BackgroundThumbWork.DEFAULT_LOCATION_KEY,
    private val visibleRangeProvider: () -> IntRange? = { null },
    private val shouldYieldTier2: () -> Boolean = { false }
) {
    private fun interactiveWindow(viewportStartIndex: Int): IntRange {
        val range = visibleRangeProvider()
        return if (range == null || range.isEmpty()) {
            val start = (viewportStartIndex - SmbThumbnailFolderScheduler.LOOKAHEAD_BEFORE).coerceAtLeast(0)
            start..(viewportStartIndex + DEFAULT_INTERACTIVE_END_INDEX)
        } else {
            val start = (range.first - SmbThumbnailFolderScheduler.LOOKAHEAD_BEFORE).coerceAtLeast(0)
            start..(range.last + SmbThumbnailFolderScheduler.LOOKAHEAD_AFTER)
        }
    }

    suspend fun sweep(
        spec: MirroredThumbFolderSpec,
        entries: List<ExplorerNode>,
        viewportStartIndex: Int,
        sink: ExplorerThumbnailProgressSink?,
        hashSweepConfig: FolderHashSweepConfig = FolderHashSweepConfig(),
        onThumbsWritten: (List<ExplorerNode>) -> Unit = {}
    ) {
        if (entries.isEmpty()) return
        val laneByIndex = ByteArray(entries.size)
        val claimedOrDone = BitSet(entries.size)
        var cached = 0
        var remainingPhoto = 0
        var remainingVideo = 0
        if (sink != null) {
            for (i in entries.indices) {
                if ((i and 0x1FF) == 0) currentCoroutineContext().ensureActive()
                val node = entries[i]
                val lane = classifyLane(node)
                if (lane == null) {
                    claimedOrDone.set(i)
                } else if (store.hasFreshLocalEntrySync(spec, node.name, node.sizeBytes, node.modifiedMs)) {
                    claimedOrDone.set(i)
                    cached++
                } else if (lane == ThumbnailLane.VIDEO) {
                    laneByIndex[i] = LANE_VIDEO
                    remainingVideo++
                } else {
                    laneByIndex[i] = LANE_PHOTO
                    remainingPhoto++
                }
            }
            sink.onPlanned(cached)
        }
        if (remainingPhoto == 0 && remainingVideo == 0 && !hashSweepConfig.enabled) return

        val queueLock = Any()
        var photoCursor = 0
        var videoCursor = 0

        val batch = ArrayList<PackWriteItem>(FLUSH_BATCH)
        val batchNodes = ArrayList<ExplorerNode>(FLUSH_BATCH)
        val batchMutex = Mutex()

        suspend fun flush(force: Boolean) {
            val (items, nodes) = batchMutex.withLock {
                if (batch.isEmpty() || (!force && batch.size < FLUSH_BATCH)) return
                val i = batch.toList(); val n = batchNodes.toList()
                batch.clear(); batchNodes.clear()
                i to n
            }
            store.upsertEntries(spec, items)
            onThumbsWritten(nodes)
        }

        fun pollNext(code: Byte): Pair<Int, Boolean>? = synchronized(queueLock) {
            val rem = if (code == LANE_VIDEO) remainingVideo else remainingPhoto
            if (rem <= 0) return null
            val window = interactiveWindow(viewportStartIndex)
            val wStart = window.first.coerceIn(0, entries.lastIndex)
            val wEnd = window.last.coerceIn(wStart, entries.lastIndex)
            for (idx in wStart..wEnd) {
                if (laneByIndex[idx] == code && !claimedOrDone.get(idx)) {
                    claimedOrDone.set(idx)
                    if (code == LANE_VIDEO) remainingVideo-- else remainingPhoto--
                    return idx to true
                }
            }
            if (shouldYieldTier2()) return null
            var cur = if (code == LANE_VIDEO) videoCursor else photoCursor
            val size = entries.size
            while (cur < size) {
                val next = claimedOrDone.nextClearBit(cur)
                if (next >= size) { cur = size; break }
                cur = next + 1
                if (laneByIndex[next] == code) {
                    claimedOrDone.set(next)
                    if (code == LANE_VIDEO) { remainingVideo--; videoCursor = cur }
                    else { remainingPhoto--; photoCursor = cur }
                    return next to false
                }
            }
            if (code == LANE_VIDEO) videoCursor = cur else photoCursor = cur
            null
        }

        fun hasRemaining(code: Byte): Boolean = synchronized(queueLock) {
            if (code == LANE_VIDEO) remainingVideo > 0 else remainingPhoto > 0
        }

        suspend fun worker(code: Byte) {
            val lane = if (code == LANE_VIDEO) ThumbnailLane.VIDEO else ThumbnailLane.PHOTO
            while (true) {
                currentCoroutineContext().ensureActive()
                if (sink?.isStopRequested() == true) return
                val picked = pollNext(code)
                if (picked == null) {
                    if (!hasRemaining(code)) return
                    flush(force = true)
                    delay(TIER2_YIELD_POLL_MS)
                    continue
                }
                val (idx, isInteractive) = picked
                val node = entries[idx]
                try {
                    if (!store.hasFreshLocalEntrySync(spec, node.name, node.sizeBytes, node.modifiedMs)) {
                        val file = File(node.path)
                        val webp = if (file.isFile) {
                            val decodeBlock: suspend () -> ByteArray? = {
                                if (thumbManager != null) {
                                    thumbManager.folderScheduler.runSingleFlightStandalone(
                                        spec.mountId, node.path, countsAsInteractive = isInteractive
                                    ) {
                                        if (store.hasFreshLocalEntrySync(spec, node.name, node.sizeBytes, node.modifiedMs)) {
                                            store.readThumbnailWebpSync(spec, node.name, node.sizeBytes, node.modifiedMs)
                                        } else {
                                            thumbManager.withLanePermit(
                                                lane = lane, requestEpoch = 0L, mountId = spec.mountId,
                                                folderPath = spec.folderPath, requireActiveFolderGate = false
                                            ) { decode(file, lane) }
                                        }
                                    }
                                } else decode(file, lane)
                            }
                            if (isInteractive) decodeBlock()
                            else withContext(BackgroundThumbWork(locationKeyId)) { decodeBlock() }
                        } else null
                        if (webp != null && !store.hasFreshLocalEntrySync(spec, node.name, node.sizeBytes, node.modifiedMs)) {
                            val dims = FolderThumbPackCodec.parseImageDimensions(webp)
                                ?: (LocalThumbnailWebpDecoder.EDGE_PX to LocalThumbnailWebpDecoder.EDGE_PX)
                            batchMutex.withLock {
                                batch += PackWriteItem(
                                    fileName = node.name, sourceSizeBytes = node.sizeBytes,
                                    sourceModifiedMs = node.modifiedMs, width = dims.first,
                                    height = dims.second, format = ThumbPackFormatCode.WEBP,
                                    encodedBytes = webp
                                )
                                batchNodes += node
                            }
                            flush(force = false)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
                sink?.onItemsProcessed()
            }
        }

        try {
            if (sink != null && (remainingPhoto > 0 || remainingVideo > 0)) {
                coroutineScope {
                    if (remainingPhoto > 0) repeat(photoWorkers.coerceAtLeast(1)) { launch(Dispatchers.IO) { worker(LANE_PHOTO) } }
                    if (remainingVideo > 0) repeat(videoWorkers.coerceAtLeast(1)) { launch(Dispatchers.IO) { worker(LANE_VIDEO) } }
                }
            }
            if (hashSweepConfig.enabled && sink?.isStopRequested() != true) {
                flush(force = true)
                ExplorerHashSweepHelper.sweepFolderHashes(
                    store = store,
                    spec = spec,
                    nodes = entries,
                    config = hashSweepConfig,
                    computeHash = { node, hook ->
                        ExplorerHashSweepHelper.computeLocalFileHash(
                            file = File(node.path),
                            sizeBytes = node.sizeBytes,
                            config = hashSweepConfig,
                            onChunkHook = hook,
                        )
                    },
                    onChunkHook = {
                        currentCoroutineContext().ensureActive()
                        if (sink?.isStopRequested() == true) throw CancellationException("Hash sweep stopped")
                        while (shouldYieldTier2()) {
                            currentCoroutineContext().ensureActive()
                            delay(TIER2_YIELD_POLL_MS)
                        }
                    },
                )
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { flush(force = true) }
                runCatching { store.releaseFolderIndex(spec) }
                runCatching { store.hashListStore.releaseFolderCache(spec) }
            }
        }
        if (sink != null && !sink.isStopRequested()) sink.onSweepComplete()
    }

    private companion object {
        const val LANE_PHOTO: Byte = 1
        const val LANE_VIDEO: Byte = 2
        const val FLUSH_BATCH = 25
        const val TIER2_YIELD_POLL_MS = 100L
        const val DEFAULT_INTERACTIVE_END_INDEX = 15 + SmbThumbnailFolderScheduler.LOOKAHEAD_AFTER
    }
}
