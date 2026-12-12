package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import java.util.BitSet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job

/**
 * Snapshot of the currently mounted Explorer viewport (List or Grid), carrying both the exact
 * index range inside the active folder's `entries` list AND the top-to-bottom visible entry paths.
 */
data class ExplorerViewportSnapshot(
    val visibleRange: IntRange,
    val visiblePaths: Set<String> = emptySet(),
    val generation: Long = 0L
)

const val PARENT_FOLDER_ROW_KEY = "__explorer_parent_folder__"

/**
 * Zero-map `O(visibleCount)` viewport resolver replacing eager `HashMap(folderEntries.size * 2)`
 * allocations. Matches `entry.name` (or legacy `"$mountId::$path"` keys) directly against the
 * visible index window in [folderEntries] with a rare linear fallback for synthetic out-of-order keys.
 */
class PrecomputedViewportLookup(
    private val folderEntries: List<ExplorerNode>
) {
    fun resolve(
        visibleKeysAndIndices: List<Pair<Any?, Int>>,
        displayedNodes: List<ExplorerNode>,
        generation: Long = 0L,
        leadingHeaderCount: Int = 0
    ): ExplorerViewportSnapshot {
        if (folderEntries.isEmpty()) {
            return ExplorerViewportSnapshot(IntRange.EMPTY, emptySet(), generation)
        }
        val matchedPaths = LinkedHashSet<String>(visibleKeysAndIndices.size)
        var minIdx = Int.MAX_VALUE
        var maxIdx = Int.MIN_VALUE
        val headerShift = leadingHeaderCount.coerceAtLeast(0)

        for ((rawItemKey, listIndex) in visibleKeysAndIndices) {
            if (rawItemKey == PARENT_FOLDER_ROW_KEY) continue
            val matchedIdx = resolveIndex(rawItemKey, listIndex - headerShift, displayedNodes)
            if (matchedIdx >= 0 && matchedIdx < folderEntries.size) {
                if (matchedIdx < minIdx) minIdx = matchedIdx
                if (matchedIdx > maxIdx) maxIdx = matchedIdx
                matchedPaths.add(folderEntries[matchedIdx].path)
            }
        }
        return if (matchedPaths.isEmpty() || minIdx > maxIdx) {
            val fallbackLast = minOf(15, folderEntries.lastIndex)
            ExplorerViewportSnapshot(0..fallbackLast, emptySet(), generation)
        } else {
            ExplorerViewportSnapshot(minIdx..maxIdx, matchedPaths, generation)
        }
    }

    private fun resolveIndex(
        rawItemKey: Any?,
        adjustedIdx: Int,
        displayedNodes: List<ExplorerNode>
    ): Int {
        if (rawItemKey is String) {
            val sep = rawItemKey.indexOf("::")
            val isLegacyKey = sep >= 0
            val targetName = if (isLegacyKey) {
                rawItemKey.substring(rawItemKey.lastIndexOf('/') + 1)
            } else {
                rawItemKey
            }
            if (adjustedIdx in displayedNodes.indices) {
                val cand = displayedNodes[adjustedIdx]
                if (cand.name == targetName && (!isLegacyKey || matchesLegacyKey(cand, rawItemKey, sep))) {
                    if (folderEntries === displayedNodes) return adjustedIdx
                    if (adjustedIdx in folderEntries.indices && folderEntries[adjustedIdx].name == cand.name) return adjustedIdx
                }
            }
            if (adjustedIdx in folderEntries.indices && folderEntries[adjustedIdx].name == targetName) {
                return adjustedIdx
            }
            for (i in folderEntries.indices) {
                val e = folderEntries[i]
                if (e.name == targetName && (!isLegacyKey || matchesLegacyKey(e, rawItemKey, sep))) {
                    return i
                }
            }
            return -1
        }
        if (adjustedIdx !in displayedNodes.indices) return -1
        if (folderEntries === displayedNodes) return adjustedIdx
        val target = displayedNodes[adjustedIdx]
        if (adjustedIdx in folderEntries.indices && folderEntries[adjustedIdx].name == target.name) {
            return adjustedIdx
        }
        return folderEntries.indexOfFirst { it.name == target.name }
    }

    private fun matchesLegacyKey(entry: ExplorerNode, rawKey: String, sep: Int): Boolean {
        val mount = rawKey.substring(0, sep)
        if (entry.mountId != mount) return false
        val pathPart = ExplorerPathUtils.normalizePath(rawKey.substring(sep + 2))
        return ExplorerPathUtils.normalizePath(entry.path) == pathPart
    }
}

fun resolveMountedViewportSnapshot(
    visibleKeysAndIndices: List<Pair<Any?, Int>>,
    displayedNodes: List<ExplorerNode>,
    folderEntries: List<ExplorerNode>,
    generation: Long = 0L,
    leadingHeaderCount: Int = 0
): ExplorerViewportSnapshot = PrecomputedViewportLookup(folderEntries).resolve(
    visibleKeysAndIndices = visibleKeysAndIndices,
    displayedNodes = displayedNodes,
    generation = generation,
    leadingHeaderCount = leadingHeaderCount
)

/** Tracks whether an in-flight thumbnail slot is still doing cancellable I/O or local CPU decoding. */
enum class ThumbSlotPhase {
    READING_IO,
    DECODING
}

/** Targeted sub-job cancellation signal strictly for preempting an off-screen `Tier 2` read. */
class PreemptOffScreenThumbException :
    CancellationException("Preempted off-screen Tier 2 thumbnail read")

internal class PendingThumbTask(
    val key: String,
    val folderIndex: Int,
    val node: ExplorerNode,
    val deferred: CompletableDeferred<ByteArray?>
)

internal class InFlightThumbSlot(
    val task: PendingThumbTask,
    val lane: ThumbnailLane,
    val startedSeq: Long
) {
    val phase = AtomicReference(ThumbSlotPhase.READING_IO)
    val preempted = AtomicBoolean(false)

    @Volatile
    private var subJob: Job? = null

    fun attachJob(job: Job) {
        subJob = job
        if (preempted.get()) {
            job.cancel(PreemptOffScreenThumbException())
        }
    }

    fun detachJob() {
        subJob = null
    }

    fun requestPreempt(): Boolean {
        if (phase.get() != ThumbSlotPhase.READING_IO) return false
        if (!preempted.compareAndSet(false, true)) return false
        subJob?.cancel(PreemptOffScreenThumbException())
        return true
    }

    fun throwIfPreempted() {
        if (preempted.get()) {
            throw PreemptOffScreenThumbException()
        }
    }
}

/**
 * Memory-compact `BitSet` + lazy cursor 3-tier priority queue for an active folder sweep.
 *
 * Uses `~5.6 KB` (`BitSet(entries.size)`) + `1 byte/item` (`laneByIndex`) for a 45,000-file folder,
 * keeping explicit index collections strictly bounded to visible `Tier 0` (`<= 48` indices) and
 * lookahead `Tier 1` (`<= 72` indices) while `tier2PhotoCursor` / `tier2VideoCursor` advance lazily
 * across `0 until entries.size`. `CompletableDeferred` waiters are created strictly on demand.
 */
internal class FolderViewportTaskQueue(
    private val entries: List<ExplorerNode>,
    private val laneByIndex: ByteArray,
    private val claimedOrDoneBits: BitSet,
    private val mountId: String,
    initialVisibleRange: IntRange,
    initialVisibleNames: Collection<String> = emptySet(),
    initialGeneration: Long = 1L,
    private val photoMaxPermits: Int = SmbThumbnailPackManager.PHOTO_THUMB_PERMITS,
    private val videoMaxPermits: Int = SmbThumbnailPackManager.VIDEO_THUMB_PERMITS,
    private val itemKeyBuilder: (String, ExplorerNode) -> String = { m, n -> "$m::${n.path}" }
) {
    private val lock = Any()
    private val seqCounter = AtomicLong(0L)
    private var viewportGeneration: Long = initialGeneration.coerceAtLeast(1L)
    private var visibleRange: IntRange = initialVisibleRange
    private var tier0Indices = ArrayList<Int>(MAX_TIER0_INDICES)
    private val tier0Set = HashSet<Int>(MAX_TIER0_INDICES)
    private var tier1Indices = ArrayList<Int>(MAX_TIER1_INDICES)
    private val tier1Set = HashSet<Int>(MAX_TIER1_INDICES)
    private val coilWaiterCounts = HashMap<Int, Int>()
    private val coilWaiterOrder = LinkedHashSet<Int>()
    private val inFlightPhotoSlots = LinkedHashSet<InFlightThumbSlot>()
    private val inFlightVideoSlots = LinkedHashSet<InFlightThumbSlot>()
    private val activeDeferreds = HashMap<Int, CompletableDeferred<ByteArray?>>()
    private var tier2PhotoCursor = 0
    private var tier2VideoCursor = 0
    private var remainingPhoto = 0
    private var remainingVideo = 0

    init {
        for (i in entries.indices) {
            if (!claimedOrDoneBits.get(i)) {
                when (laneByIndex[i]) {
                    LANE_PHOTO -> remainingPhoto++
                    LANE_VIDEO -> remainingVideo++
                }
            }
        }
        rebuildTierWindowsLocked(initialVisibleRange, initialVisibleNames)
    }

    fun currentGeneration(): Long = synchronized(lock) { viewportGeneration }

    fun findEntryIndexByPath(virtualPath: String): Int {
        val targetName = virtualPath.substringAfterLast('/')
        for (i in entries.indices) {
            if (entries[i].name == targetName) return i
        }
        return -1
    }

    fun getOrCreateDeferredForIndex(idx: Int): CompletableDeferred<ByteArray?>? = synchronized(lock) {
        if (idx !in entries.indices) return@synchronized null
        activeDeferreds[idx]?.let { return@synchronized it }
        if (claimedOrDoneBits.get(idx) && !isInFlightIndexLocked(idx)) return@synchronized null
        CompletableDeferred<ByteArray?>().also { activeDeferreds[idx] = it }
    }

    fun coilWaiterCountFor(idx: Int): Int = synchronized(lock) { coilWaiterCounts[idx] ?: 0 }

    fun priorityTierFor(idx: Int): Int = synchronized(lock) {
        when {
            idx in tier0Set -> 0
            (coilWaiterCounts[idx] ?: 0) > 0 -> -1
            idx in tier1Set -> 1
            else -> 2
        }
    }

    fun hasPending(lane: ThumbnailLane): Boolean = synchronized(lock) {
        if (lane == ThumbnailLane.VIDEO) remainingVideo > 0 else remainingPhoto > 0
    }

    fun hasVisiblePending(): Boolean = synchronized(lock) {
        tier0Indices.any { isUnclaimedLocked(it) } || coilWaiterOrder.any { isUnclaimedLocked(it) }
    }

    fun hasInteractivePending(): Boolean = synchronized(lock) {
        tier0Indices.any { isUnclaimedLocked(it) } ||
            coilWaiterOrder.any { isUnclaimedLocked(it) } ||
            tier1Indices.any { isUnclaimedLocked(it) }
    }

    fun hasInteractivePendingForLane(lane: ThumbnailLane): Boolean = synchronized(lock) {
        val code = laneCode(lane)
        tier0Indices.any { laneByIndex[it] == code && isUnclaimedLocked(it) } ||
            coilWaiterOrder.any { laneByIndex[it] == code && isUnclaimedLocked(it) } ||
            tier1Indices.any { laneByIndex[it] == code && isUnclaimedLocked(it) }
    }

    fun hasAnyPending(): Boolean = synchronized(lock) { remainingPhoto > 0 || remainingVideo > 0 }

    fun remainingCount(): Int = synchronized(lock) { remainingPhoto + remainingVideo }

    fun onCoilWaiterEnter(idx: Int): Int = synchronized(lock) {
        val next = (coilWaiterCounts[idx] ?: 0) + 1
        coilWaiterCounts[idx] = next
        coilWaiterOrder.add(idx)
        next
    }

    fun onCoilWaiterExit(idx: Int): Int = synchronized(lock) {
        val remaining = ((coilWaiterCounts[idx] ?: 1) - 1).coerceAtLeast(0)
        if (remaining == 0) {
            coilWaiterCounts.remove(idx)
            coilWaiterOrder.remove(idx)
            if (!isInFlightIndexLocked(idx)) {
                val def = activeDeferreds[idx]
                if (def != null && !def.isCompleted) activeDeferreds.remove(idx)
            }
        } else {
            coilWaiterCounts[idx] = remaining
        }
        remaining
    }

    fun updateViewport(
        newRange: IntRange,
        newVisibleNamesOrdered: Collection<String>,
        explicitGeneration: Long? = null
    ) {
        synchronized(lock) {
            viewportGeneration = if (explicitGeneration != null && explicitGeneration > viewportGeneration) {
                explicitGeneration
            } else {
                viewportGeneration + 1L
            }
            visibleRange = newRange
            rebuildTierWindowsLocked(newRange, newVisibleNamesOrdered)
            preemptOffScreenSlotsLocked()
        }
    }

    fun popNextSlot(lane: ThumbnailLane): InFlightThumbSlot? = synchronized(lock) {
        val code = laneCode(lane)
        if (lane == ThumbnailLane.VIDEO && remainingVideo <= 0) return null
        if (lane != ThumbnailLane.VIDEO && remainingPhoto <= 0) return null
        val idx = pickNextIndexLocked(code) ?: return null
        claimedOrDoneBits.set(idx)
        if (lane == ThumbnailLane.VIDEO) remainingVideo-- else remainingPhoto--
        val node = entries[idx]
        val deferred = activeDeferreds.getOrPut(idx) { CompletableDeferred() }
        val task = PendingThumbTask(itemKeyBuilder(mountId, node), idx, node, deferred)
        val slot = InFlightThumbSlot(task = task, lane = lane, startedSeq = seqCounter.incrementAndGet())
        val inFlightSet = if (lane == ThumbnailLane.VIDEO) inFlightVideoSlots else inFlightPhotoSlots
        inFlightSet.add(slot)
        slot
    }

    fun requeuePreemptedSlot(lane: ThumbnailLane, slot: InFlightThumbSlot) = synchronized(lock) {
        val inFlightSet = if (lane == ThumbnailLane.VIDEO) inFlightVideoSlots else inFlightPhotoSlots
        inFlightSet.remove(slot)
        val idx = slot.task.folderIndex
        if (claimedOrDoneBits.get(idx)) {
            claimedOrDoneBits.clear(idx)
            if (lane == ThumbnailLane.VIDEO) {
                remainingVideo++
                if (idx < tier2VideoCursor) tier2VideoCursor = idx
            } else {
                remainingPhoto++
                if (idx < tier2PhotoCursor) tier2PhotoCursor = idx
            }
        }
    }

    fun completeSlot(lane: ThumbnailLane, slot: InFlightThumbSlot) = synchronized(lock) {
        val inFlightSet = if (lane == ThumbnailLane.VIDEO) inFlightVideoSlots else inFlightPhotoSlots
        inFlightSet.remove(slot)
        val idx = slot.task.folderIndex
        coilWaiterCounts.remove(idx)
        coilWaiterOrder.remove(idx)
        activeDeferreds.remove(idx)
    }

    fun clearAll(cancelReason: CancellationException = CancellationException("Folder thumbnail sweep aborted")) {
        synchronized(lock) {
            inFlightPhotoSlots.forEach { it.requestPreempt() }
            inFlightVideoSlots.forEach { it.requestPreempt() }
            inFlightPhotoSlots.clear()
            inFlightVideoSlots.clear()
            activeDeferreds.values.forEach { if (!it.isCompleted) it.cancel(cancelReason) }
            activeDeferreds.clear()
            tier0Indices.clear(); tier0Set.clear()
            tier1Indices.clear(); tier1Set.clear()
            coilWaiterCounts.clear(); coilWaiterOrder.clear()
            remainingPhoto = 0; remainingVideo = 0
        }
    }

    private fun pickNextIndexLocked(code: Byte): Int? {
        for (i in tier0Indices.indices) {
            val idx = tier0Indices[i]
            if (laneByIndex[idx] == code && isUnclaimedLocked(idx)) return idx
        }
        val waiterIter = coilWaiterOrder.iterator()
        while (waiterIter.hasNext()) {
            val idx = waiterIter.next()
            if (laneByIndex[idx] == code && isUnclaimedLocked(idx)) return idx
        }
        for (i in tier1Indices.indices) {
            val idx = tier1Indices[i]
            if (laneByIndex[idx] == code && isUnclaimedLocked(idx)) return idx
        }
        var cursor = if (code == LANE_VIDEO) tier2VideoCursor else tier2PhotoCursor
        val size = entries.size
        while (cursor < size) {
            val next = claimedOrDoneBits.nextClearBit(cursor)
            if (next >= size) {
                cursor = size
                break
            }
            cursor = next + 1
            if (laneByIndex[next] == code) {
                if (code == LANE_VIDEO) tier2VideoCursor = cursor else tier2PhotoCursor = cursor
                return next
            }
        }
        if (code == LANE_VIDEO) tier2VideoCursor = cursor else tier2PhotoCursor = cursor
        return null
    }

    private fun rebuildTierWindowsLocked(range: IntRange, visibleNamesOrdered: Collection<String>) {
        tier0Indices.clear()
        tier0Set.clear()
        tier1Indices.clear()
        tier1Set.clear()
        if (entries.isEmpty()) return

        if (visibleNamesOrdered.isNotEmpty()) {
            val nameSet = if (visibleNamesOrdered is Set<String>) visibleNamesOrdered else visibleNamesOrdered.toSet()
            // Fast scan bounded by visibleRange +/- 4 when aligned, falling back to a single pass if shifted.
            val windowStart = if (!range.isEmpty()) (range.first - 4).coerceAtLeast(0) else 0
            val windowEnd = if (!range.isEmpty()) (range.last + 4).coerceAtMost(entries.lastIndex) else entries.lastIndex
            for (i in windowStart..windowEnd) {
                if (tier0Indices.size >= MAX_TIER0_INDICES) break
                if (entries[i].name in nameSet && tier0Set.add(i)) tier0Indices.add(i)
            }
            if (tier0Indices.size < minOf(nameSet.size, MAX_TIER0_INDICES)) {
                for (i in entries.indices) {
                    if (tier0Indices.size >= MAX_TIER0_INDICES) break
                    if (entries[i].name in nameSet && tier0Set.add(i)) tier0Indices.add(i)
                }
            }
        } else if (!range.isEmpty() && range.first <= range.last) {
            val start = range.first.coerceIn(0, entries.lastIndex)
            val end = range.last.coerceIn(start, entries.lastIndex)
            for (i in start..end) {
                if (tier0Indices.size >= MAX_TIER0_INDICES) break
                if (tier0Set.add(i)) tier0Indices.add(i)
            }
        }

        if (!range.isEmpty() && range.first <= range.last) {
            val first = range.first.coerceAtLeast(0)
            val last = range.last.coerceAtMost(entries.lastIndex)
            val fwdEnd = (last + SmbThumbnailFolderScheduler.LOOKAHEAD_AFTER).coerceAtMost(entries.lastIndex)
            for (i in (last + 1)..fwdEnd) {
                if (tier1Indices.size >= MAX_TIER1_INDICES) break
                if (i !in tier0Set && tier1Set.add(i)) tier1Indices.add(i)
            }
            val backStart = (first - SmbThumbnailFolderScheduler.LOOKAHEAD_BEFORE).coerceAtLeast(0)
            for (i in (first - 1) downTo backStart) {
                if (tier1Indices.size >= MAX_TIER1_INDICES) break
                if (i !in tier0Set && tier1Set.add(i)) tier1Indices.add(i)
            }
        }
    }

    private fun preemptOffScreenSlotsLocked() {
        preemptLaneLocked(LANE_PHOTO, inFlightPhotoSlots, photoMaxPermits)
        preemptLaneLocked(LANE_VIDEO, inFlightVideoSlots, videoMaxPermits)
    }

    private fun preemptLaneLocked(
        code: Byte,
        inFlightSet: LinkedHashSet<InFlightThumbSlot>,
        maxPermits: Int
    ) {
        var neededTier0 = 0
        for (i in tier0Indices.indices) {
            val idx = tier0Indices[i]
            if (laneByIndex[idx] == code && isUnclaimedLocked(idx)) neededTier0++
        }
        for (idx in coilWaiterOrder) {
            if (laneByIndex[idx] == code && idx !in tier0Set && isUnclaimedLocked(idx)) neededTier0++
        }
        if (neededTier0 <= 0) return
        val activeNonPreempted = inFlightSet.count { !it.preempted.get() }
        val freeSlots = (maxPermits - activeNonPreempted).coerceAtLeast(0)
        val toPreemptCount = (neededTier0 - freeSlots).coerceAtLeast(0)
        if (toPreemptCount <= 0) return

        val victims = inFlightSet
            .filter { slot ->
                val idx = slot.task.folderIndex
                !slot.preempted.get() &&
                    slot.phase.get() == ThumbSlotPhase.READING_IO &&
                    idx !in tier0Set &&
                    idx !in tier1Set &&
                    (coilWaiterCounts[idx] ?: 0) == 0
            }
            .sortedByDescending { it.startedSeq }
            .take(toPreemptCount)
        for (victim in victims) victim.requestPreempt()
    }

    private fun isUnclaimedLocked(idx: Int): Boolean =
        idx in entries.indices && laneByIndex[idx] != LANE_SKIP && !claimedOrDoneBits.get(idx)

    private fun isInFlightIndexLocked(idx: Int): Boolean =
        inFlightPhotoSlots.any { it.task.folderIndex == idx } ||
            inFlightVideoSlots.any { it.task.folderIndex == idx }

    companion object {
        const val LANE_SKIP: Byte = 0
        const val LANE_PHOTO: Byte = 1
        const val LANE_VIDEO: Byte = 2
        const val MAX_TIER0_INDICES = 48
        const val MAX_TIER1_INDICES = 72

        fun laneCode(lane: ThumbnailLane): Byte =
            if (lane == ThumbnailLane.VIDEO) LANE_VIDEO else LANE_PHOTO
    }
}

internal class PagedSmbSeekableThumbSource(
    private val smbFile: com.hierynomus.smbj.share.File,
    override val sizeBytes: Long,
    private val pageSize: Int,
    private val backoffMs: Long,
    private val checkActive: () -> Unit,
    private val onChunkRead: () -> Unit,
    private val onCreditRetry: () -> Unit
) : SeekableThumbSource {
    private var page0Offset = -1L
    private var page0Data = ByteArray(0)
    private var page1Offset = -1L
    private var page1Data = ByteArray(0)
    private val closed = AtomicBoolean(false)

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (closed.get() || length <= 0 || position < 0L || position >= sizeBytes) return -1
        checkActive()
        val alignedOffset = (position / pageSize.toLong()) * pageSize.toLong()
        val page = loadPage(alignedOffset) ?: return -1
        val inPageOffset = (position - alignedOffset).toInt()
        if (inPageOffset >= page.size) return -1
        val count = kotlin.math.min(length, page.size - inPageOffset)
        System.arraycopy(page, inPageOffset, buffer, offset, count)
        return count
    }

    private fun loadPage(alignedOffset: Long): ByteArray? {
        if (page0Offset == alignedOffset) return page0Data
        if (page1Offset == alignedOffset) {
            val tmpOff = page0Offset; val tmpData = page0Data
            page0Offset = page1Offset; page0Data = page1Data
            page1Offset = tmpOff; page1Data = tmpData
            return page0Data
        }
        val want = kotlin.math.min(pageSize.toLong(), sizeBytes - alignedOffset).toInt()
        if (want <= 0) return null
        val data = ByteArray(want)
        var filled = 0
        while (filled < want) {
            checkActive()
            onChunkRead()
            val read = try {
                smbFile.read(data, alignedOffset + filled, filled, want - filled)
            } catch (t: Throwable) {
                if (t is CancellationException || !SmbThumbnailPackManager.isTransientSmbCreditShortage(t)) throw t
                onCreditRetry()
                Thread.sleep(backoffMs.coerceAtLeast(1L))
                checkActive()
                smbFile.read(data, alignedOffset + filled, filled, want - filled)
            }
            if (read <= 0) break
            filled += read
        }
        val trimmed = if (filled == data.size) data else data.copyOf(filled)
        page1Offset = page0Offset; page1Data = page0Data
        page0Offset = alignedOffset; page0Data = trimmed
        return trimmed
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) runCatching { smbFile.close() }
    }
}
