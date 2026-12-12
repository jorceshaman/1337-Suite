package com.danielsapps.suite1337.core.remote.smb

import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.smbj.share.DiskShare
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val leaseCloseScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private fun isOnAndroidMainThread(): Boolean =
    runCatching { android.os.Looper.getMainLooper()?.thread === Thread.currentThread() }
        .getOrDefault(false)

/**
 * Reference-counted holder for a pooled `(Connection, Session, DiskShare)` transport.
 *
 * Guarantee: [evictAndCloseIfIdle] and pool sweeps NEVER close the underlying `DiskShare` /
 * `Session` / `Connection` while [activeLeases] `> 0`. Instead, they set [evicted] = `true` so
 * subsequent callers open a fresh share, and the last [releaseLease] closes the transport cleanly
 * once [activeLeases] drops to `0`.
 */
internal class SmbShareLeaseHolder(
    val key: SmbSessionPool.PoolKey,
    val transport: SmbShareTransport,
    initialLastUsedAtMs: Long = System.currentTimeMillis(),
    val connectedTopologySignature: String = ""
) {
    val diskShare: DiskShare get() = transport.diskShare
    val negotiatedDialect: SMB2Dialect get() = transport.negotiatedDialect
    val negotiatedMaxReadSize: Int get() = transport.negotiatedMaxReadSize
    val negotiatedMaxWriteSize: Int get() = transport.negotiatedMaxWriteSize

    val lock = ReentrantLock()
    val activeLeases = AtomicInteger(0)
    val evicted = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    @Volatile
    var lastUsedAtMs: Long = initialLastUsedAtMs

    fun isConnectedSafe(): Boolean =
        runCatching { transport.isConnected() }.getOrDefault(false)

    fun isReusable(nowMs: Long, idleTtlMs: Long): Boolean {
        if (evicted.get() || closed.get()) return false
        if (activeLeases.get() == 0 && (nowMs - lastUsedAtMs) > idleTtlMs) {
            return false
        }
        return isConnectedSafe()
    }

    /**
     * Atomically checks liveness, eviction flag, topology signature, and idle TTL under [lock]
     * and increments [activeLeases] before unlocking.
     */
    fun tryAcquireLease(
        nowMs: Long,
        idleTtlMs: Long,
        expectedTopologySig: String?
    ): Boolean {
        var shouldCloseExpired = false
        val acquired = lock.withLock {
            if (evicted.get() || closed.get()) {
                false
            } else if (expectedTopologySig != null && connectedTopologySignature != expectedTopologySig) {
                false
            } else if (activeLeases.get() == 0 && (nowMs - lastUsedAtMs) > idleTtlMs) {
                evicted.set(true)
                shouldCloseExpired = closed.compareAndSet(false, true)
                false
            } else if (!isConnectedSafe()) {
                evicted.set(true)
                if (activeLeases.get() == 0) {
                    shouldCloseExpired = closed.compareAndSet(false, true)
                }
                false
            } else {
                activeLeases.incrementAndGet()
                lastUsedAtMs = nowMs
                true
            }
        }
        if (shouldCloseExpired) {
            dispatchClose(transport)
        }
        return acquired
    }

    /** Marks the initial lease for a brand-new holder created under pool mutex. */
    fun acquireInitialLease(nowMs: Long) {
        lock.withLock {
            lastUsedAtMs = nowMs
            activeLeases.set(1)
        }
    }

    /** Marks this holder evicted so no new lease can borrow it (never closes while leased). */
    fun markEvicted() {
        evicted.set(true)
    }

    /**
     * Marks this holder evicted and closes its underlying transport ONLY if [activeLeases] is `0`.
     * Active leases finish safely on the open `DiskShare`, and the final [releaseLease] closes it.
     */
    fun markEvictedAndCloseIfIdle(): Boolean {
        val shouldClose = lock.withLock {
            evicted.set(true)
            activeLeases.get() == 0 && closed.compareAndSet(false, true)
        }
        if (shouldClose) {
            dispatchClose(transport)
        }
        return shouldClose
    }

    /**
     * Closes this holder only when idle (`activeLeases == 0`) and either already evicted,
     * disconnected, or idle for at least [maxIdleMs]. Returns `true` if removed & closed.
     */
    fun closeIfIdleAndExpired(nowMs: Long, maxIdleMs: Long): Boolean {
        val shouldClose = lock.withLock {
            if (activeLeases.get() != 0) return@withLock false
            val expired = evicted.get() ||
                (nowMs - lastUsedAtMs) >= maxIdleMs ||
                !isConnectedSafe()
            if (!expired) return@withLock false
            evicted.set(true)
            closed.compareAndSet(false, true)
        }
        if (shouldClose) {
            dispatchClose(transport)
        }
        return shouldClose
    }

    /**
     * Releases one lease; if this was the last lease on an evicted holder, removes it from the
     * pool map and closes the transport quietly.
     */
    fun releaseLease(
        nowMs: Long,
        onEvictedFromPool: (SmbShareLeaseHolder) -> Unit
    ) {
        var shouldRemove = false
        var shouldClose = false
        lock.withLock {
            lastUsedAtMs = nowMs
            val remaining = (activeLeases.get() - 1).coerceAtLeast(0)
            activeLeases.set(remaining)
            if (evicted.get()) {
                shouldRemove = true
                if (remaining == 0) {
                    shouldClose = closed.compareAndSet(false, true)
                }
            }
        }
        if (shouldRemove) {
            onEvictedFromPool(this)
        }
        if (shouldClose) {
            dispatchClose(transport)
        }
    }

    private fun dispatchClose(target: SmbShareTransport) {
        if (isOnAndroidMainThread()) {
            leaseCloseScope.launch {
                runCatching { target.close() }
            }
        } else {
            runCatching { target.close() }
        }
    }
}
