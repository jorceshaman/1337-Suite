package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Independent pooled SMB `Connection` / `Session` / `DiskShare` lanes per `(serverId, share, creds)`.
 *
 * - [INTERACTIVE]: directory listing, `stat`, quota, share checks, and viewer random access.
 * - [THUMBNAIL]: thumbnail folder scheduler, remote Coil thumbnail decodes, pre-made DB seeding,
 *   and remote `.apk` icon extraction.
 * - [TRANSFER]: file copy / download / upload / `.apk` + `SmartShare` staging byte movement. Using a
 *   dedicated TCP connection keeps each lane's SMB2 credit window isolated (`Not enough credits`).
 */
enum class SmbSessionLane { INTERACTIVE, THUMBNAIL, TRANSFER }

/**
 * Re-entrancy token: a coroutine that already holds an SMB transfer slot for `serverKey` carries this
 * element so nested calls (`UnifiedTransferRegistry -> FileTransferManager -> SmbExplorerFileSystem ->
 * retry`) reuse the held permit instead of suspending on a second one (self-deadlock).
 */
class SmbTransferSlotHeldToken(
    val heldServerKeys: Set<String>,
    val policiesHoldingAnySmbPermit: Set<ServiceTransferPolicy> = emptySet()
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SmbTransferSlotHeldToken>

    fun holds(serverKey: String): Boolean = serverKey.trim().lowercase() in heldServerKeys

    fun holds(policy: ServiceTransferPolicy, serverKey: String): Boolean =
        policy in policiesHoldingAnySmbPermit || serverKey.trim().lowercase() in heldServerKeys

    fun plus(serverKey: String): SmbTransferSlotHeldToken =
        SmbTransferSlotHeldToken(heldServerKeys + serverKey.trim().lowercase(), policiesHoldingAnySmbPermit)

    fun plus(policy: ServiceTransferPolicy, serverKey: String): SmbTransferSlotHeldToken =
        SmbTransferSlotHeldToken(
            heldServerKeys = heldServerKeys + serverKey.trim().lowercase(),
            policiesHoldingAnySmbPermit = policiesHoldingAnySmbPermit + policy
        )
}

/** Process-wide view of which SMB servers are actively moving file bytes right now. */
object SmbTransferActivity {
    private val active = ConcurrentHashMap<String, AtomicInteger>()

    private fun key(serverId: String) = serverId.trim().lowercase()

    fun begin(serverId: String) {
        active.computeIfAbsent(key(serverId)) { AtomicInteger(0) }.incrementAndGet()
    }

    fun end(serverId: String) {
        val counter = active[key(serverId)] ?: return
        if (counter.decrementAndGet() <= 0) {
            counter.set(0)
        }
    }

    fun isTransferActive(serverId: String): Boolean = (active[key(serverId)]?.get() ?: 0) > 0

    fun anyActive(): Boolean = active.values.any { it.get() > 0 }

    fun resetForTest() = active.clear()

    /**
     * Cooperative yield for background thumbnail generation, `.1337thumbs.pack` v2 appends and
     * legacy-cache migration: suspends (cancellably, in [POLL_MS] steps) while a file transfer is
     * moving bytes on [serverId]. Bounded by [maxWaitMs] so a leaked counter can never starve
     * thumbnails forever.
     */
    suspend fun awaitQuiet(serverId: String, maxWaitMs: Long = MAX_YIELD_MS) {
        if (!isTransferActive(serverId)) return
        var waited = 0L
        while (isTransferActive(serverId) && waited < maxWaitMs) {
            delay(POLL_MS)
            waited += POLL_MS
        }
    }

    const val POLL_MS = 100L
    const val MAX_YIELD_MS = 60_000L
}

/**
 * Suspends (never fail-fast) for an SMB transfer slot on [sessionKey] and runs [block] holding it.
 * If the calling coroutine already holds a slot for this server ([SmbTransferSlotHeldToken]) the
 * block runs directly under the held permit.
 */
suspend fun <T> ServiceTransferPolicy.withSmbTransferSlot(
    sessionKey: String,
    direction: TransferDirection,
    sizeBytes: Long = 0L,
    block: suspend () -> T
): T {
    val canonKey = ServiceTransferPolicy.canonicalSessionKey(RemoteServiceId.SMB, sessionKey)
    val existing = currentCoroutineContext()[SmbTransferSlotHeldToken]
    if (existing != null && existing.holds(this, canonKey)) {
        return block()
    }
    val semaphore = smbTransferSemaphoreFor(sessionKey)
    return semaphore.withPermit {
        recordExternalSlotAcquire(RemoteServiceId.SMB, ServiceTransferPolicy.SMB_TRANSFER_WORKER_SLOTS)
        val token = existing?.plus(this, canonKey)
            ?: SmbTransferSlotHeldToken(setOf(canonKey), setOf(this))
        SmbTransferActivity.begin(sessionKey)
        try {
            withContext(token) {
                block()
            }
        } finally {
            try {
                SmbTransferActivity.end(sessionKey)
            } finally {
                recordExternalSlotRelease(RemoteServiceId.SMB, ServiceTransferPolicy.SMB_TRANSFER_WORKER_SLOTS)
            }
        }
    }
}

/**
 * Permit for a *stream handle that outlives the calling coroutine* (open input/output/random
 * access): reuses the held slot when the caller already holds one for [sessionKey], otherwise
 * suspends for a fresh one. Also marks the server as transfer-active until the permit is closed.
 */
suspend fun ServiceTransferPolicy.acquireSmbStreamPermit(
    sessionKey: String,
    direction: TransferDirection
): SmbStreamPermit {
    val canonKey = ServiceTransferPolicy.canonicalSessionKey(RemoteServiceId.SMB, sessionKey)
    val held = currentCoroutineContext()[SmbTransferSlotHeldToken]?.holds(this, canonKey) == true
    val semaphore: Semaphore? = if (held) null else smbTransferSemaphoreFor(sessionKey).also { sem ->
        sem.acquire()
        try {
            recordExternalSlotAcquire(RemoteServiceId.SMB, ServiceTransferPolicy.SMB_TRANSFER_WORKER_SLOTS)
        } catch (t: Throwable) {
            sem.release()
            throw t
        }
    }
    SmbTransferActivity.begin(sessionKey)
    return SmbStreamPermit(sessionKey, semaphore, this)
}

class SmbStreamPermit internal constructor(
    private val serverKey: String,
    private val semaphore: Semaphore?,
    private val policy: ServiceTransferPolicy
) : Closeable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            SmbTransferActivity.end(serverKey)
        } finally {
            if (semaphore != null) {
                try {
                    semaphore.release()
                } finally {
                    policy.recordExternalSlotRelease(RemoteServiceId.SMB, ServiceTransferPolicy.SMB_TRANSFER_WORKER_SLOTS)
                }
            }
        }
    }
}
