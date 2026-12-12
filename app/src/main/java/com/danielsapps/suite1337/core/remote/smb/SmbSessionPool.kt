package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.security.Hashing
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.security.SecurityProvider
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Thread-safe persistent SMB2/SMB3 connection + session + [DiskShare] pool.
 *
 * Keeps a multiplexed TCP [Connection] + SMB [Session] + [DiskShare] warm per
 * `(serverId, host, port, shareName, credentialHash, isLocalTier, lane)` using reference-counted
 * [SmbShareLeaseHolder] instances. Evicting, invalidating, or rotating topology NEVER closes an
 * in-use `DiskShare`; the final [ShareLease.close] closes the transport once `activeLeases == 0`.
 */
class SmbSessionPool internal constructor(
    val securityProvider: SecurityProvider,
    private val idleTtlMs: Long,
    private val clockMs: () -> Long,
    private val transportFactory: SmbTransportFactory,
    private val topologySignatureProvider: () -> String = {
        LanAwareNetworkSocketBinder.Default.currentTopologySignature()
    }
) {
    constructor(
        securityProvider: SecurityProvider = HybridHardwareAesSecurityProvider(),
        idleTtlMs: Long = DEFAULT_IDLE_TTL_MS,
        clockMs: () -> Long = System::currentTimeMillis
    ) : this(securityProvider, idleTtlMs, clockMs, SmbjTransportFactory(securityProvider))

    internal data class PoolKey(
        val serverId: String = "",
        val host: String,
        val port: Int,
        val shareName: String,
        val username: String,
        val domain: String,
        val guestMode: Boolean,
        val passwordDigestHex: String,
        val isLocalTier: Boolean,
        val dfsEnabled: Boolean = false,
        val lane: SmbSessionLane = SmbSessionLane.INTERACTIVE
    )

    inner class ShareLease internal constructor(
        internal val holder: SmbShareLeaseHolder
    ) : Closeable {
        private val released = AtomicBoolean(false)

        val share: DiskShare
            get() = holder.diskShare

        val dialect: SMB2Dialect
            get() = holder.negotiatedDialect

        val activeLeases: Int
            get() = holder.activeLeases.get()

        fun isConnected(): Boolean =
            !holder.evicted.get() && holder.isConnectedSafe()

        val negotiatedMaxReadSize: Int
            get() = holder.negotiatedMaxReadSize

        val negotiatedMaxWriteSize: Int
            get() = holder.negotiatedMaxWriteSize

        fun clampedReadBufferSize(requestedBytes: Int = ServiceTransferPolicy.SMB_DEFAULT_BUFFER_BYTES): Int =
            ServiceTransferPolicy.clampSmbBufferSize(
                requestedBytes = requestedBytes,
                negotiatedMaxBytes = negotiatedMaxReadSize
            )

        fun clampedWriteBufferSize(requestedBytes: Int = ServiceTransferPolicy.SMB_DEFAULT_BUFFER_BYTES): Int =
            ServiceTransferPolicy.clampSmbBufferSize(
                requestedBytes = requestedBytes,
                negotiatedMaxBytes = negotiatedMaxWriteSize
            )

        /** Marks the backing holder evicted so subsequent acquires open a fresh share. */
        fun invalidate() {
            holder.markEvicted()
            entries.remove(holder.key, holder)
        }

        override fun close() {
            if (!released.compareAndSet(false, true)) return
            holder.releaseLease(
                nowMs = clockMs(),
                onEvictedFromPool = { evictedHolder ->
                    entries.remove(evictedHolder.key, evictedHolder)
                }
            )
        }
    }

    private val entries = ConcurrentHashMap<PoolKey, SmbShareLeaseHolder>()
    private val keyMutexes = ConcurrentHashMap<PoolKey, Mutex>()
    private val dfsRequiredShares = ConcurrentHashMap.newKeySet<String>()
    private val lastIdleSweepMs = AtomicLong(0L)
    private val lastTopologySignature = AtomicReference("")
    val connectShareCallCount = AtomicInteger(0)

    fun onTopologyChanged(newSignature: String = topologySignatureProvider()) {
        val prev = lastTopologySignature.getAndSet(newSignature)
        if (prev.isNotEmpty() && prev != newSignature) {
            evictAll()
        }
    }

    suspend fun onTopologyChangedAsync(newSignature: String = topologySignatureProvider()) =
        withContext(Dispatchers.IO) {
            onTopologyChanged(newSignature)
        }

    fun resetConnectShareCountForTest() {
        connectShareCallCount.set(0)
    }

    fun isDfsRequiredFor(spec: SmbEndpointSpec): Boolean =
        dfsShareKey(spec.host, spec.port, spec.shareName) in dfsRequiredShares

    fun markDfsRequired(spec: SmbEndpointSpec) {
        val shareKey = dfsShareKey(spec.host, spec.port, spec.shareName)
        if (shareKey.isNotEmpty()) {
            dfsRequiredShares.add(shareKey)
        }
    }

    suspend fun acquire(
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        dfsEnabled: Boolean = isDfsRequiredFor(spec),
        serverId: String = "",
        lane: SmbSessionLane = SmbSessionLane.INTERACTIVE
    ): ShareLease = withContext(Dispatchers.IO) {
        require(!spec.shareName.equals("IPC$", ignoreCase = true)) {
            "IPC$ PipeShare must never be pooled in SmbSessionPool."
        }
        if (isLocalTier) {
            LocalNetworkPermissionCoordinator.ensureLanPermissionForHostOrThrow(spec.host)
        }
        val currentTopologySig = topologySignatureProvider()
        val prevTopologySig = lastTopologySignature.getAndSet(currentTopologySig)
        if (prevTopologySig.isNotEmpty() && prevTopologySig != currentTopologySig) {
            evictAll()
        }
        val key = buildPoolKey(spec, config, isLocalTier, dfsEnabled, serverId, lane)
        val fastNowMs = clockMs()
        // Warm fast-path: borrow existing DiskShare handle atomically under holder.lock before unlock.
        entries[key]?.let { warmHolder ->
            if (warmHolder.tryAcquireLease(fastNowMs, idleTtlMs, currentTopologySig)) {
                if (entries[key] === warmHolder) {
                    return@withContext ShareLease(warmHolder)
                }
                ShareLease(warmHolder).close()
            }
        }

        val mutex = keyMutexes.computeIfAbsent(key) { Mutex() }
        mutex.withLock {
            val nowMs = clockMs()
            val prevSweep = lastIdleSweepMs.get()
            if (nowMs - prevSweep >= IDLE_SWEEP_INTERVAL_MS && lastIdleSweepMs.compareAndSet(prevSweep, nowMs)) {
                evictIdleEntriesLocked(nowMs)
            }

            val existing = entries[key]
            if (existing != null && existing.tryAcquireLease(nowMs, idleTtlMs, currentTopologySig)) {
                return@withLock ShareLease(existing)
            }

            if (existing != null && entries.remove(key, existing)) {
                existing.markEvictedAndCloseIfIdle()
            }

            // Evict stale entries targeting the same server/host/share/lane with older creds/tier.
            entries.entries.toList().forEach { (otherKey, otherHolder) ->
                if (otherKey != key &&
                    otherKey.lane == key.lane &&
                    otherKey.serverId == key.serverId &&
                    otherKey.host.equals(key.host, ignoreCase = true) &&
                    otherKey.port == key.port &&
                    otherKey.shareName.equals(key.shareName, ignoreCase = true)
                ) {
                    if (entries.remove(otherKey, otherHolder)) {
                        otherHolder.markEvictedAndCloseIfIdle()
                    }
                }
            }

            val created = connectShareHolder(key, spec, config, currentTopologySig, nowMs)
            created.acquireInitialLease(nowMs)
            entries[key] = created
            ShareLease(created)
        }
    }

    /**
     * True when the pool holds a live, non-evicted session for [serverId].
     */
    fun hasOpenSession(serverId: String): Boolean {
        val wanted = serverId.trim().lowercase(Locale.ROOT)
        if (wanted.isEmpty()) return false
        val nowMs = clockMs()
        return entries.entries.any { (key, holder) ->
            key.serverId == wanted && holder.isReusable(nowMs, idleTtlMs)
        }
    }

    suspend fun evictHostAsync(host: String, port: Int? = null) = withContext(Dispatchers.IO) {
        evictHost(host, port)
    }

    suspend fun evictAllAsync() = withContext(Dispatchers.IO) {
        evictAll()
    }

    suspend fun evictIdleConnectionsAsync(
        nowMs: Long = clockMs(),
        maxIdleMs: Long = idleTtlMs
    ): Int = withContext(Dispatchers.IO) {
        evictIdleConnections(nowMs, maxIdleMs)
    }

    fun evict(
        serverId: String? = null,
        host: String? = null,
        shareName: String? = null,
        lane: SmbSessionLane? = null,
        port: Int? = null
    ) {
        val normServerId = serverId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val cleanHost = host?.let {
            SmbUriAndHostResolver.extractCleanHost(it).ifBlank { SmbUriAndHostResolver.sanitizeNdrString(it) }
                .lowercase(Locale.ROOT)
        }?.takeIf { it.isNotEmpty() }
        val normShare = shareName?.let {
            SmbUriAndHostResolver.sanitizeNdrString(it).trim('/', '\\').lowercase(Locale.ROOT)
        }?.takeIf { it.isNotEmpty() }

        entries.entries.toList().forEach { (key, holder) ->
            val matchesServer = normServerId == null || key.serverId == normServerId
            val matchesHost = cleanHost == null || key.host.equals(cleanHost, ignoreCase = true)
            val matchesPort = port == null || key.port == port
            val matchesShare = normShare == null || key.shareName.equals(normShare, ignoreCase = true)
            val matchesLane = lane == null || key.lane == lane
            if (matchesServer && matchesHost && matchesPort && matchesShare && matchesLane) {
                if (entries.remove(key, holder)) {
                    holder.markEvictedAndCloseIfIdle()
                }
            }
        }
    }

    fun evictServer(serverId: String) {
        evict(serverId = serverId)
    }

    fun evictHost(host: String, port: Int? = null) {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(host)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(host) }
        val hostPrefix = "${cleanHost.lowercase(Locale.US)}:${port ?: ""}"
        dfsRequiredShares.removeIf { shareKey ->
            if (port != null) {
                shareKey.startsWith("$hostPrefix/")
            } else {
                shareKey.startsWith("${cleanHost.lowercase(Locale.US)}:")
            }
        }
        evict(host = cleanHost, port = port)
    }

    fun evictAll() {
        dfsRequiredShares.clear()
        entries.entries.toList().forEach { (key, holder) ->
            if (entries.remove(key, holder)) {
                holder.markEvictedAndCloseIfIdle()
            }
        }
    }

    /**
     * Closes pooled SMB connections whose active lease count is 0 and that have remained idle
     * for at least [maxIdleMs] (or have been evicted/disconnected). Active leases remain open.
     */
    fun evictIdleConnections(
        nowMs: Long = clockMs(),
        maxIdleMs: Long = idleTtlMs
    ): Int {
        var closedCount = 0
        entries.entries.toList().forEach { (key, holder) ->
            if (holder.closeIfIdleAndExpired(nowMs, maxIdleMs)) {
                entries.remove(key, holder)
                closedCount++
            }
        }
        return closedCount
    }

    fun activePoolCount(): Int = entries.size

    private fun connectShareHolder(
        key: PoolKey,
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig,
        topologySignature: String,
        nowMs: Long
    ): SmbShareLeaseHolder {
        connectShareCallCount.incrementAndGet()
        val transport = transportFactory.connect(key, spec, config)
        return SmbShareLeaseHolder(
            key = key,
            transport = transport,
            initialLastUsedAtMs = nowMs,
            connectedTopologySignature = topologySignature
        )
    }

    private fun evictIdleEntriesLocked(nowMs: Long) {
        entries.entries.toList().forEach { (key, holder) ->
            if (holder.closeIfIdleAndExpired(nowMs, idleTtlMs)) {
                entries.remove(key, holder)
            }
        }
    }

    private fun buildPoolKey(
        spec: SmbEndpointSpec,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        dfsEnabled: Boolean,
        serverId: String,
        lane: SmbSessionLane = SmbSessionLane.INTERACTIVE
    ): PoolKey {
        val username = config.username.trim()
        val domain = config.smbDomain.trim().ifBlank {
            val rawDomainOrShare = config.domainOrShare.trim()
            when {
                rawDomainOrShare.contains('\\') -> rawDomainOrShare.substringBefore('\\')
                rawDomainOrShare.contains('/') -> rawDomainOrShare.substringBefore('/')
                else -> ""
            }
        }
        val guestMode = username.isBlank() && config.allowKeylessLocalAuth
        val digestHex = Hashing.sha256Hex(config.password)
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(spec.host)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(spec.host) }
        return PoolKey(
            serverId = serverId.trim().lowercase(Locale.ROOT),
            host = cleanHost.lowercase(Locale.ROOT),
            port = spec.port,
            shareName = SmbUriAndHostResolver.sanitizeNdrString(spec.shareName).lowercase(Locale.ROOT),
            username = username,
            domain = domain,
            guestMode = guestMode,
            passwordDigestHex = digestHex,
            isLocalTier = isLocalTier,
            dfsEnabled = dfsEnabled,
            lane = lane
        )
    }

    private fun dfsShareKey(host: String, port: Int, shareName: String): String {
        val cleanHost = SmbUriAndHostResolver.extractCleanHost(host)
            .ifBlank { SmbUriAndHostResolver.sanitizeNdrString(host) }
            .lowercase(Locale.US)
        val cleanShare = SmbUriAndHostResolver.sanitizeNdrString(shareName)
            .trim('/', '\\')
            .lowercase(Locale.US)
        return if (cleanHost.isEmpty() || cleanShare.isEmpty()) "" else "$cleanHost:$port/$cleanShare"
    }

    companion object {
        const val DEFAULT_IDLE_TTL_MS = 5 * 60 * 1000L
        const val IDLE_SWEEP_INTERVAL_MS = 15_000L
    }
}
