package com.danielsapps.suite1337.core.scheduler

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.yield
import java.io.Closeable
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class MemorySnapshot(
    val availableSystemRamMb: Long,
    val totalSystemRamMb: Long,
    val jvmFreeHeapMb: Long,
    val isSystemLowMemory: Boolean
)

fun interface MemorySnapshotProvider {
    fun sample(): MemorySnapshot
}

class AndroidMemorySnapshotProvider(
    context: Context
) : MemorySnapshotProvider {
    private val appContext = context.applicationContext
    private val activityManager by lazy {
        appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    }

    override fun sample(): MemorySnapshot {
        val memInfo = ActivityManager.MemoryInfo()
        val am = activityManager
        val availMb: Long
        val totalMb: Long
        val lowMem: Boolean
        if (am != null) {
            am.getMemoryInfo(memInfo)
            availMb = (memInfo.availMem / BYTES_PER_MB).coerceAtLeast(0L)
            totalMb = (memInfo.totalMem / BYTES_PER_MB).coerceAtLeast(0L)
            lowMem = memInfo.lowMemory
        } else {
            val rt = Runtime.getRuntime()
            val maxMb = rt.maxMemory() / BYTES_PER_MB
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / BYTES_PER_MB
            availMb = (maxMb - usedMb).coerceAtLeast(128L)
            totalMb = maxMb
            lowMem = availMb < 128L
        }
        val rt = Runtime.getRuntime()
        val jvmFreeMb = ((rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / BYTES_PER_MB)
            .coerceAtLeast(0L)
        return MemorySnapshot(
            availableSystemRamMb = availMb,
            totalSystemRamMb = totalMb,
            jvmFreeHeapMb = jvmFreeMb,
            isSystemLowMemory = lowMem
        )
    }

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
    }
}

data class RamGateTelemetry(
    val availableRamMb: Long = 0L,
    val totalRamMb: Long = 0L,
    val reservedRamMb: Long = 0L,
    val activeComputeCount: Int = 0,
    val activeHeavyCount: Int = 0,
    val waitingCount: Int = 0,
    val isLowMemory: Boolean = false,
    val activeLabels: List<String> = emptyList()
)

/**
 * Memory-aware admission gate & priority fairness arbiter for [ResourceLane.HEAVY_LOCAL_COMPUTE].
 *
 * Guarantees that:
 * - At most **1** heavy neural/FFmpeg/raster compute pass executes simultaneously so NPU/CPU threads
 *   and multi-hundred-MB tensor arenas never thrash or OOM each other.
 * - Light audio/remux tasks ([LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX]) may run concurrently
 *   with another local compute job *only* when `!isSystemLowMemory` and
 *   `availableSystemRamMb >= activeReservedMb + estimatedRamMb + safetyHeadroomMb`.
 * - Waiters are dispatched strictly by [JobPriority] (`INTERACTIVE > HIGH > NORMAL > LOW_BACKGROUND`),
 *   breaking ties FIFO.
 */
class AvailableRamGate(
    private val snapshotProvider: MemorySnapshotProvider,
    private val safetyHeadroomMb: Long = DEFAULT_SAFETY_HEADROOM_MB
) {
    private data class ActiveComputeEntry(
        val id: Long,
        val kind: LocalComputeKind,
        val estimatedRamMb: Long,
        val priority: JobPriority,
        val label: String
    )

    private class QueuedWaiter(
        val sequence: Long,
        val kind: LocalComputeKind,
        val estimatedRamMb: Long,
        val priority: JobPriority,
        val label: String,
        val deferred: CompletableDeferred<ComputePermit>
    ) : Comparable<QueuedWaiter> {
        override fun compareTo(other: QueuedWaiter): Int {
            val byPriority = other.priority.weight.compareTo(priority.weight)
            return if (byPriority != 0) byPriority else sequence.compareTo(other.sequence)
        }
    }

    inner class ComputePermit internal constructor(
        private val entryId: Long
    ) : Closeable {
        private val closed = AtomicBoolean(false)

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            synchronized(gateLock) {
                activeEntries.remove(entryId)
                dispatchWaitersLocked()
                publishTelemetryLocked(snapshotProvider.sample())
            }
        }
    }

    private val gateLock = Any()
    private val idGen = AtomicLong(0L)
    private val activeEntries = LinkedHashMap<Long, ActiveComputeEntry>()
    private val waiters = PriorityQueue<QueuedWaiter>()

    private val _stateFlow = MutableStateFlow(RamGateTelemetry())
    val stateFlow: StateFlow<RamGateTelemetry> = _stateFlow.asStateFlow()

    suspend fun acquirePermit(
        kind: LocalComputeKind,
        priority: JobPriority = JobPriority.NORMAL,
        estimatedRamMb: Long = defaultEstimateMb(kind),
        label: String = kind.name
    ): ComputePermit {
        val clampedEstMb = estimatedRamMb.coerceAtLeast(32L)
        var immediate: ComputePermit? = null
        var deferred: CompletableDeferred<ComputePermit>? = null
        var queuedWaiter: QueuedWaiter? = null

        synchronized(gateLock) {
            val snap = snapshotProvider.sample()
            if (waiters.isEmpty() && canAdmitLocked(kind, clampedEstMb, snap)) {
                val id = idGen.incrementAndGet()
                activeEntries[id] = ActiveComputeEntry(
                    id = id,
                    kind = kind,
                    estimatedRamMb = clampedEstMb,
                    priority = priority,
                    label = label
                )
                immediate = ComputePermit(id)
                publishTelemetryLocked(snap)
            } else {
                val d = CompletableDeferred<ComputePermit>()
                val waiter = QueuedWaiter(
                    sequence = idGen.incrementAndGet(),
                    kind = kind,
                    estimatedRamMb = clampedEstMb,
                    priority = priority,
                    label = label,
                    deferred = d
                )
                waiters.add(waiter)
                deferred = d
                queuedWaiter = waiter
                publishTelemetryLocked(snap)
            }
        }

        if (immediate != null) return immediate!!

        return try {
            deferred!!.await()
        } catch (t: Throwable) {
            synchronized(gateLock) {
                waiters.remove(queuedWaiter)
                dispatchWaitersLocked()
                publishTelemetryLocked(snapshotProvider.sample())
            }
            throw t
        }
    }

    suspend fun <T> withComputePermit(
        kind: LocalComputeKind,
        priority: JobPriority = JobPriority.NORMAL,
        estimatedRamMb: Long = defaultEstimateMb(kind),
        label: String = kind.name,
        block: suspend () -> T
    ): T {
        val permit = acquirePermit(
            kind = kind,
            priority = priority,
            estimatedRamMb = estimatedRamMb,
            label = label
        )
        return try {
            block()
        } finally {
            permit.close()
        }
    }

    /**
     * Cooperative yield point between tiled AI passes or video GOP segments when an interactive
     * foreground edit with higher [JobPriority] is waiting for resources.
     */
    suspend fun yieldToHigherPriorityIfWaiting(currentPriority: JobPriority) {
        val higherWaiting = synchronized(gateLock) {
            val top = waiters.peek() ?: return@synchronized false
            top.priority.weight > currentPriority.weight
        }
        if (higherWaiting) {
            yield()
        }
    }

    fun highestWaitingPriority(): JobPriority? = synchronized(gateLock) {
        waiters.peek()?.priority
    }

    fun refreshTelemetry() {
        synchronized(gateLock) {
            publishTelemetryLocked(snapshotProvider.sample())
        }
    }

    private fun canAdmitLocked(
        kind: LocalComputeKind,
        estimatedRamMb: Long,
        snap: MemorySnapshot
    ): Boolean {
        if (activeEntries.isEmpty()) {
            // Even at low memory, allow at least 1 active job to make forward progress so queues cannot starve.
            return true
        }
        val activeHeavy = activeEntries.values.count { isHeavyKind(it.kind) }
        if (isHeavyKind(kind) && activeHeavy >= 1) {
            return false
        }
        if (activeEntries.size >= MAX_CONCURRENT_COMPUTE) {
            return false
        }
        if (snap.isSystemLowMemory) {
            return false
        }
        val reservedMb = activeEntries.values.sumOf { it.estimatedRamMb }
        return snap.availableSystemRamMb >= reservedMb + estimatedRamMb + safetyHeadroomMb
    }

    private fun dispatchWaitersLocked() {
        val snap = snapshotProvider.sample()
        val deferredBuffer = ArrayList<QueuedWaiter>()
        while (waiters.isNotEmpty()) {
            val candidate = waiters.poll() ?: break
            if (!candidate.deferred.isActive) {
                continue
            }
            if (canAdmitLocked(candidate.kind, candidate.estimatedRamMb, snap)) {
                val id = idGen.incrementAndGet()
                activeEntries[id] = ActiveComputeEntry(
                    id = id,
                    kind = candidate.kind,
                    estimatedRamMb = candidate.estimatedRamMb,
                    priority = candidate.priority,
                    label = candidate.label
                )
                val permit = ComputePermit(id)
                if (!candidate.deferred.complete(permit)) {
                    activeEntries.remove(id)
                }
            } else {
                deferredBuffer += candidate
                if (waiters.peek()?.priority?.weight != candidate.priority.weight) {
                    // Preserve strict priority order while still scanning same-priority light tasks if heavy blocked.
                    break
                }
            }
        }
        waiters.addAll(deferredBuffer)
    }

    private fun publishTelemetryLocked(snap: MemorySnapshot) {
        val activeList = activeEntries.values.toList()
        _stateFlow.value = RamGateTelemetry(
            availableRamMb = snap.availableSystemRamMb,
            totalRamMb = snap.totalSystemRamMb,
            reservedRamMb = activeList.sumOf { it.estimatedRamMb },
            activeComputeCount = activeList.size,
            activeHeavyCount = activeList.count { isHeavyKind(it.kind) },
            waitingCount = waiters.size,
            isLowMemory = snap.isSystemLowMemory,
            activeLabels = activeList.map { it.label }
        )
    }

    companion object {
        const val DEFAULT_SAFETY_HEADROOM_MB = 512L
        const val MAX_CONCURRENT_COMPUTE = 2

        fun isHeavyKind(kind: LocalComputeKind): Boolean = when (kind) {
            LocalComputeKind.ONNX_HEAVY_TILED,
            LocalComputeKind.ONNX_LIGHT,
            LocalComputeKind.FFMPEG_HEAVY_VIDEO -> true
            LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX -> false
        }

        fun defaultEstimateMb(kind: LocalComputeKind): Long = when (kind) {
            LocalComputeKind.ONNX_HEAVY_TILED -> 640L
            LocalComputeKind.ONNX_LIGHT -> 320L
            LocalComputeKind.FFMPEG_HEAVY_VIDEO -> 420L
            LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX -> 128L
        }
    }
}
