package com.danielsapps.suite1337.core.scheduler

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ActiveSlotSnapshot
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import java.io.Closeable
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class LaneTelemetrySnapshot(
    val lane: ResourceLane,
    val activeCount: Int,
    val maxSlots: Int,
    val waitingCount: Int,
    val detail: String = ""
)

data class MultiLaneTelemetry(
    val lanes: Map<ResourceLane, LaneTelemetrySnapshot> = emptyMap(),
    val ramGate: RamGateTelemetry = RamGateTelemetry()
) {
    val totalActiveCount: Int
        get() = lanes.values.sumOf { it.activeCount }
}

/**
 * Coordinates the suite's 4 independent execution resource lanes so unrelated workloads proceed
 * concurrently instead of stalling behind one global FIFO worker queue:
 * - [ResourceLane.NETWORK_TRANSFER]: bounded per-service/tier semaphores in [ServiceTransferPolicy]
 * - [ResourceLane.DISK_ARCHIVE_IO]: priority-ordered bounded I/O slots for archives, checksums & codecs
 * - [ResourceLane.REMOTE_AI]: bounded per-host GPU (`1/1`) & BYOK slots in [ServiceTransferPolicy]
 * - [ResourceLane.HEAVY_LOCAL_COMPUTE]: RAM-gated priority arbiter ([AvailableRamGate]) for local ONNX & FFmpeg
 */
class MultiLaneJobScheduler(
    private val transferPolicy: ServiceTransferPolicy,
    val availableRamGate: AvailableRamGate,
    private val maxConcurrentDiskIo: Int = DEFAULT_DISK_IO_SLOTS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private class DiskWaiter(
        val id: Long,
        val priority: JobPriority,
        val label: String,
        val deferred: CompletableDeferred<Closeable>
    ) : Comparable<DiskWaiter> {
        override fun compareTo(other: DiskWaiter): Int {
            val byPrio = other.priority.weight.compareTo(priority.weight)
            return if (byPrio != 0) byPrio else id.compareTo(other.id)
        }
    }

    private data class DiskTelemetry(
        val activeCount: Int = 0,
        val waitingCount: Int = 0,
        val activeLabels: List<String> = emptyList()
    )

    private val diskLock = Any()
    private val diskIdGen = AtomicLong(0L)
    private val activeDiskEntries = LinkedHashMap<Long, String>()
    private val diskWaiters = PriorityQueue<DiskWaiter>()
    private val _diskTelemetryFlow = MutableStateFlow(DiskTelemetry())

    val telemetryFlow: StateFlow<MultiLaneTelemetry> = combine(
        transferPolicy.activeSlotsFlow,
        _diskTelemetryFlow,
        availableRamGate.stateFlow
    ) { slots: Map<RemoteServiceId, ActiveSlotSnapshot>, disk: DiskTelemetry, ram: RamGateTelemetry ->
        val networkServices = slots.values.filter {
            it.serviceId.supportsTransferUploads && it.activeSlots > 0
        }
        val remoteAiServices = slots.values.filter {
            !it.serviceId.supportsTransferUploads && it.activeSlots > 0
        }
        val networkActive = networkServices.sumOf { it.activeSlots }
        val networkMax = networkServices.sumOf { it.maxSlots }.coerceAtLeast(3)
        val networkDetail = if (networkServices.isEmpty()) {
            "Idle"
        } else {
            networkServices.joinToString(", ") { "${it.serviceId.displayName} (${it.activeSlots}/${it.maxSlots})" }
        }

        val remoteAiActive = remoteAiServices.sumOf { it.activeSlots }
        val remoteAiMax = remoteAiServices.sumOf { it.maxSlots }.coerceAtLeast(2)
        val remoteAiDetail = if (remoteAiServices.isEmpty()) {
            "Idle"
        } else {
            remoteAiServices.joinToString(", ") { "${it.serviceId.displayName} (${it.activeSlots}/${it.maxSlots})" }
        }

        val computeDetail = when {
            ram.activeLabels.isNotEmpty() -> ram.activeLabels.joinToString(", ")
            ram.availableRamMb > 0L -> "${ram.availableRamMb} MB free RAM"
            else -> "Idle"
        }

        val diskDetail = if (disk.activeLabels.isEmpty()) {
            "Idle"
        } else {
            disk.activeLabels.joinToString(", ")
        }

        val lanesMap = linkedMapOf(
            ResourceLane.NETWORK_TRANSFER to LaneTelemetrySnapshot(
                lane = ResourceLane.NETWORK_TRANSFER,
                activeCount = networkActive,
                maxSlots = networkMax,
                waitingCount = 0,
                detail = networkDetail
            ),
            ResourceLane.DISK_ARCHIVE_IO to LaneTelemetrySnapshot(
                lane = ResourceLane.DISK_ARCHIVE_IO,
                activeCount = disk.activeCount,
                maxSlots = maxConcurrentDiskIo,
                waitingCount = disk.waitingCount,
                detail = diskDetail
            ),
            ResourceLane.REMOTE_AI to LaneTelemetrySnapshot(
                lane = ResourceLane.REMOTE_AI,
                activeCount = remoteAiActive,
                maxSlots = remoteAiMax,
                waitingCount = 0,
                detail = remoteAiDetail
            ),
            ResourceLane.HEAVY_LOCAL_COMPUTE to LaneTelemetrySnapshot(
                lane = ResourceLane.HEAVY_LOCAL_COMPUTE,
                activeCount = ram.activeComputeCount,
                maxSlots = AvailableRamGate.MAX_CONCURRENT_COMPUTE,
                waitingCount = ram.waitingCount,
                detail = computeDetail
            )
        )
        MultiLaneTelemetry(lanes = lanesMap, ramGate = ram)
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = MultiLaneTelemetry()
    )

    suspend fun <T> withDiskIoPermit(
        priority: JobPriority = JobPriority.NORMAL,
        label: String = "Disk & Archive I/O",
        block: suspend () -> T
    ): T {
        val permit = acquireDiskPermit(priority, label)
        return try {
            block()
        } finally {
            permit.close()
        }
    }

    suspend fun <T> withLocalComputePermit(
        kind: LocalComputeKind,
        priority: JobPriority = JobPriority.NORMAL,
        estimatedRamMb: Long = AvailableRamGate.defaultEstimateMb(kind),
        label: String = kind.name,
        block: suspend () -> T
    ): T = availableRamGate.withComputePermit(
        kind = kind,
        priority = priority,
        estimatedRamMb = estimatedRamMb,
        label = label,
        block = block
    )

    suspend fun <T> withNetworkPermit(
        serviceId: RemoteServiceId,
        direction: TransferDirection,
        sizeBytes: Long = 0L,
        sessionKey: String = serviceId.id,
        rpmLimit: Int = 15,
        block: suspend () -> T
    ): T = transferPolicy.withTransferPermit(
        serviceId = serviceId,
        direction = direction,
        sizeBytes = sizeBytes,
        sessionKey = sessionKey,
        rpmLimit = rpmLimit,
        block = block
    )

    suspend fun <T> withRemoteAiPermit(
        serviceId: RemoteServiceId,
        sizeBytes: Long = 0L,
        sessionKey: String = serviceId.id,
        rpmLimit: Int = 15,
        block: suspend () -> T
    ): T = transferPolicy.withTransferPermit(
        serviceId = serviceId,
        direction = TransferDirection.AI_REQUEST,
        sizeBytes = sizeBytes,
        sessionKey = sessionKey,
        rpmLimit = rpmLimit,
        block = block
    )

    private suspend fun acquireDiskPermit(
        priority: JobPriority,
        label: String
    ): Closeable {
        var immediate: Closeable? = null
        var deferred: CompletableDeferred<Closeable>? = null
        var waiterRef: DiskWaiter? = null

        synchronized(diskLock) {
            if (diskWaiters.isEmpty() && activeDiskEntries.size < maxConcurrentDiskIo) {
                val id = diskIdGen.incrementAndGet()
                activeDiskEntries[id] = label
                immediate = createDiskPermit(id)
                publishDiskTelemetryLocked()
            } else {
                val d = CompletableDeferred<Closeable>()
                val waiter = DiskWaiter(
                    id = diskIdGen.incrementAndGet(),
                    priority = priority,
                    label = label,
                    deferred = d
                )
                diskWaiters.add(waiter)
                waiterRef = waiter
                deferred = d
                publishDiskTelemetryLocked()
            }
        }

        if (immediate != null) return immediate!!

        return try {
            deferred!!.await()
        } catch (t: Throwable) {
            synchronized(diskLock) {
                diskWaiters.remove(waiterRef)
                dispatchDiskWaitersLocked()
                publishDiskTelemetryLocked()
            }
            throw t
        }
    }

    private fun createDiskPermit(entryId: Long): Closeable {
        val released = AtomicBoolean(false)
        return Closeable {
            if (!released.compareAndSet(false, true)) return@Closeable
            synchronized(diskLock) {
                activeDiskEntries.remove(entryId)
                dispatchDiskWaitersLocked()
                publishDiskTelemetryLocked()
            }
        }
    }

    private fun dispatchDiskWaitersLocked() {
        while (activeDiskEntries.size < maxConcurrentDiskIo && diskWaiters.isNotEmpty()) {
            val next = diskWaiters.poll() ?: break
            if (!next.deferred.isActive) continue
            val id = diskIdGen.incrementAndGet()
            activeDiskEntries[id] = next.label
            val permit = createDiskPermit(id)
            if (!next.deferred.complete(permit)) {
                activeDiskEntries.remove(id)
            }
        }
    }

    private fun publishDiskTelemetryLocked() {
        _diskTelemetryFlow.value = DiskTelemetry(
            activeCount = activeDiskEntries.size,
            waitingCount = diskWaiters.size,
            activeLabels = activeDiskEntries.values.toList()
        )
    }

    companion object {
        const val DEFAULT_DISK_IO_SLOTS = 2
    }
}
