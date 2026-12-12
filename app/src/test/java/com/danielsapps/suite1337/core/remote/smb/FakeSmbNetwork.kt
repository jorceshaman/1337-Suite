package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic in-memory SMB "network" implementing the pool's transport seam. Every handle it
 * opens is tracked so tests can prove zero leaked handles, no double closes, no use-after-close and
 * that reconnects for one pool key never overlap (single-flight).
 *
 * Fault knobs: [connectLatencyMs] (blocking connect delay), [failNextConnects] (refused
 * connections), [dropAllSessions] (server drops every live session so handles report
 * disconnected and later I/O throws a stale-handle error).
 *
 * Handles encode their id in `negotiatedMaxReadSize` (`ID_BASE + id`) so a test holding only a
 * [SmbSessionPool.ShareLease] can find the backing fake via [handleFor].
 */
internal class FakeSmbNetwork : SmbTransportFactory {

    @Volatile
    var connectLatencyMs: Long = 0L
    val failNextConnects = AtomicInteger(0)

    val connectAttempts = AtomicInteger(0)
    val opened = AtomicInteger(0)
    val closed = AtomicInteger(0)
    val doubleCloses = AtomicInteger(0)
    val useAfterClose = AtomicInteger(0)
    val staleHandleErrors = AtomicInteger(0)
    val maxConcurrentConnectsForOneKey = AtomicInteger(0)

    private val nextId = AtomicInteger(1)
    private val liveHandles = ConcurrentHashMap<Int, FakeHandle>()
    private val allHandles = CopyOnWriteArrayList<FakeHandle>()
    private val connectsInFlight = ConcurrentHashMap<SmbSessionPool.PoolKey, AtomicInteger>()

    val liveHandleCount: Int get() = liveHandles.size

    override fun connect(
        key: SmbSessionPool.PoolKey,
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig
    ): SmbShareTransport {
        connectAttempts.incrementAndGet()
        val inFlight = connectsInFlight.computeIfAbsent(key) { AtomicInteger(0) }
        val concurrent = inFlight.incrementAndGet()
        try {
            maxConcurrentConnectsForOneKey.accumulateAndGet(concurrent) { a, b -> maxOf(a, b) }
            val latency = connectLatencyMs
            if (latency > 0L) Thread.sleep(latency)
            if (failNextConnects.getAndUpdate { if (it > 0) it - 1 else it } > 0) {
                throw IOException("Connection refused by fake SMB server")
            }
            val handle = FakeHandle(id = nextId.getAndIncrement())
            liveHandles[handle.id] = handle
            allHandles += handle
            opened.incrementAndGet()
            return handle
        } finally {
            inFlight.decrementAndGet()
        }
    }

    /** Server-side drop: every live session now reports disconnected and fails I/O as stale. */
    fun dropAllSessions() {
        liveHandles.values.forEach { it.dropped.set(true) }
    }

    fun handleFor(lease: SmbSessionPool.ShareLease): FakeHandle =
        checkNotNull(allHandles.firstOrNull { it.id == lease.negotiatedMaxReadSize - ID_BASE }) {
            "lease is not backed by a FakeSmbNetwork handle"
        }

    /**
     * Simulates a read through [lease]. Throws a stale-handle [IOException] when the server dropped
     * the session, and records a violation if the pool closed the handle under an active lease.
     */
    fun simulateRead(lease: SmbSessionPool.ShareLease) {
        val handle = handleFor(lease)
        if (handle.closedFlag.get()) {
            useAfterClose.incrementAndGet()
            throw IOException("use after close on handle ${handle.id}")
        }
        if (handle.dropped.get()) {
            staleHandleErrors.incrementAndGet()
            throw IOException("STATUS_NETWORK_NAME_DELETED on handle ${handle.id}")
        }
        handle.reads.incrementAndGet()
    }

    inner class FakeHandle(val id: Int) : SmbShareTransport {
        val dropped = AtomicBoolean(false)
        val closedFlag = AtomicBoolean(false)
        val reads = AtomicLong(0L)
        private val closeCalls = AtomicInteger(0)

        override val negotiatedDialect: SMB2Dialect = SMB2Dialect.SMB_3_0_2
        override val negotiatedMaxReadSize: Int = ID_BASE + id
        override val negotiatedMaxWriteSize: Int = 1_048_576
        override val diskShare: DiskShare
            get() = throw UnsupportedOperationException("FakeSmbNetwork handles have no SMBJ DiskShare")

        override fun isConnected(): Boolean = !dropped.get() && !closedFlag.get()

        override fun close() {
            if (closeCalls.incrementAndGet() > 1) {
                doubleCloses.incrementAndGet()
                return
            }
            closedFlag.set(true)
            liveHandles.remove(id)
            closed.incrementAndGet()
        }
    }

    companion object {
        /** Offset keeping fake read sizes far above SMB defaults so ids never collide with them. */
        const val ID_BASE = 10_000_000
    }
}
