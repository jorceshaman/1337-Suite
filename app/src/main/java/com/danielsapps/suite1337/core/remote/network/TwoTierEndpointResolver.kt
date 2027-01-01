package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class TwoTierConnectionState(val label: String) {
    CONNECTING("Connecting…"),
    ACTIVE_TIER_1_LOCAL("Local Wi-Fi Address"),
    ACTIVE_TIER_2_HOSTED("Remote Web Address"),
    UNREACHABLE("Unreachable");

    val isReachable: Boolean
        get() = this == ACTIVE_TIER_1_LOCAL || this == ACTIVE_TIER_2_HOSTED
}

data class TierProbeOutcome(
    val tier: Int,
    val targetUrl: String,
    val reachable: Boolean,
    val latencyMs: Long?,
    val statusCode: Int? = null,
    val message: String,
    val negotiatedSecuritySummary: String? = null,
    val localNetPermissionDenied: Boolean = false
)

data class TwoTierDiagnosticReport(
    val serviceId: RemoteServiceId,
    val resolvedState: TwoTierConnectionState,
    val activeBaseUrl: String?,
    val tier1Outcome: TierProbeOutcome?,
    val tier2Outcome: TierProbeOutcome?,
    val testedAtMs: Long
)

data class EndpointResolutionSnapshot(
    val serviceId: RemoteServiceId,
    val state: TwoTierConnectionState = TwoTierConnectionState.UNREACHABLE,
    val activeBaseUrl: String? = null,
    val activeLatencyMs: Long? = null,
    val tier1LastOutcome: TierProbeOutcome? = null,
    val tier2LastOutcome: TierProbeOutcome? = null,
    val lastResolvedAtMs: Long = 0L,
    val statusMessage: String? = null
) {
    val requiresLocalNetworkPermission: Boolean
        get() = !state.isReachable && tier1LastOutcome?.localNetPermissionDenied == true
}

sealed interface EndpointValidationResult {
    data class Valid(val normalizedUrl: String) : EndpointValidationResult
    data class Invalid(val reason: String) : EndpointValidationResult
}

/**
 * Validates Tier 1 Local IP/LAN URLs (allowing cleartext `http://`, `https://`, or `smb://`)
 * vs. Tier 2 Hosted Web URLs (requiring `https://` for web endpoints).
 */
object EndpointUrlValidator {

    fun validate(
        serviceId: RemoteServiceId,
        tier: Int,
        rawUrl: String
    ): EndpointValidationResult {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) {
            return EndpointValidationResult.Invalid("Address is blank.")
        }
        val normalized = SmartEndpointNormalizer.normalize(
            serviceId = serviceId,
            rawInput = trimmed,
            tier = tier
        )
        return if (normalized.isValid) {
            EndpointValidationResult.Valid(normalized.normalizedUrl)
        } else {
            EndpointValidationResult.Invalid(normalized.warningOrError ?: "Malformed URL.")
        }
    }
}

/**
 * Local-first 2-tier connection cascade resolver.
 *
 * Always probes **Tier 1 (Local IP / LAN)** first (`1.5s` connect / `2.5s` read). If unreachable or
 * omitted, automatically cascades to **Tier 2 (Hosted Web)** (`5s` connect / `8s` read), emitting
 * [TwoTierConnectionState.CONNECTING], [TwoTierConnectionState.ACTIVE_TIER_1_LOCAL],
 * [TwoTierConnectionState.ACTIVE_TIER_2_HOSTED], or [TwoTierConnectionState.UNREACHABLE].
 */
class TwoTierEndpointResolver(
    private val configRepository: ServerConfigRepository,
    prober: EndpointProber? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    oauthTokenProvider: (suspend (RemoteServiceId) -> String?)? = null,
    private val topologySignatureProvider: () -> String = {
        LanAwareNetworkSocketBinder.Default.currentTopologySignature()
    },
    private val localNetPermissionProvider: () -> Boolean = {
        LocalNetworkPermissionCoordinator.isGranted()
    }
) {
    private val prober: EndpointProber = prober ?: DefaultNetworkEndpointProber(
        ioDispatcher = ioDispatcher,
        oauthTokenProvider = oauthTokenProvider
    )

    internal data class ServerEndpointCacheKey(
        val serverId: String,
        val activeTopologySignature: String,
        val localNetPermGranted: Boolean
    )

    private data class CachedServerEndpoint(
        val snapshot: EndpointResolutionSnapshot,
        val configSignature: Int,
        val resolvedAtMs: Long
    )

    private data class ServiceResolveSignature(
        val configHash: Int,
        val topologySignature: String,
        val localNetPermGranted: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val perServiceMutexes = ConcurrentHashMap<RemoteServiceId, Mutex>()
    private val perServerMutexes = ConcurrentHashMap<String, Mutex>()
    private val resolvedServerCache = ConcurrentHashMap<ServerEndpointCacheKey, CachedServerEndpoint>()
    val probeInvocationCount = AtomicInteger(0)

    /**
     * Set by `RemoteStorageCoordinator`: returns true when `SmbSessionPool` already holds a live
     * connected session for the given `serverId`, in which case SMB endpoints are resolved without
     * any probe socket. SMB servers that do need probing are only ever probed with a raw TCP `:445`
     * connect (never an HTTP `OkHttpClient`/`HttpURLConnection` request).
     */
    @Volatile
    var openSmbSessionChecker: ((serverId: String) -> Boolean)? = null

    private val resolveStartCounters = ConcurrentHashMap<RemoteServiceId, AtomicLong>()
    private val lastResolvedSignatures = ConcurrentHashMap<RemoteServiceId, ServiceResolveSignature>()

    private val _statesFlow = MutableStateFlow(defaultSnapshotMap())
    val statesFlow: StateFlow<Map<RemoteServiceId, EndpointResolutionSnapshot>> = _statesFlow.asStateFlow()

    fun getSnapshot(serviceId: RemoteServiceId): EndpointResolutionSnapshot =
        _statesFlow.value[serviceId] ?: EndpointResolutionSnapshot(serviceId)

    fun invalidateServer(serverId: String) {
        resolvedServerCache.keys.removeIf { it.serverId == serverId }
    }

    fun invalidateAllCachedEndpoints() {
        resolvedServerCache.clear()
        lastResolvedSignatures.clear()
    }

    fun resetProbeCounterForTest() {
        probeInvocationCount.set(0)
        (prober as? DefaultNetworkEndpointProber)?.resetProbeCountForTest()
    }

    internal fun cachedServerEntryCountForTest(): Int = resolvedServerCache.size

    private fun currentCacheKey(serverId: String): ServerEndpointCacheKey = ServerEndpointCacheKey(
        serverId = serverId,
        activeTopologySignature = topologySignatureProvider(),
        localNetPermGranted = localNetPermissionProvider()
    )

    private fun lookupFreshCachedServer(
        cacheKey: ServerEndpointCacheKey,
        configSignature: Int
    ): EndpointResolutionSnapshot? {
        val cached = resolvedServerCache[cacheKey] ?: return null
        if (!cached.snapshot.state.isReachable) return null
        if (cached.configSignature != configSignature) return null
        val ageMs = clockMs() - cached.resolvedAtMs
        if (ageMs < 0L || ageMs >= RESOLVED_ENDPOINT_TTL_MS) return null
        return cached.snapshot
    }

    /**
     * Resolves an endpoint for a specific [serverId] (primary `serviceId.id` or extra mount ID)
     * with a `60_000L` ms TTL cache keyed by `(serverId, activeTopologySignature, localNetPermGranted)`
     * so subfolder taps perform **0** pre-flight TCP socket probes while network or permission flips
     * immediately invalidate stale routes.
     */
    suspend fun resolveForServer(
        serverId: String,
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        forceRefresh: Boolean = false,
        persistState: Boolean = (serverId == serviceId.id)
    ): EndpointResolutionSnapshot = withContext(ioDispatcher) {
        // Never resolve against the empty cold-start default config map.
        configRepository.awaitInitialSnapshot()
        val cfgSig = config.hashCode()
        val cacheKey = currentCacheKey(serverId)
        if (!forceRefresh) {
            lookupFreshCachedServer(cacheKey, cfgSig)?.let { return@withContext it }
            if (serviceId == RemoteServiceId.SMB && openSmbSessionChecker?.invoke(serverId) == true) {
                smbSnapshotFromOpenSession(serviceId, config)?.let { return@withContext it }
            }
        }
        val mutex = perServerMutexes.getOrPut(serverId) { Mutex() }
        mutex.withLock {
            val freshKey = currentCacheKey(serverId)
            if (!forceRefresh) {
                lookupFreshCachedServer(freshKey, cfgSig)?.let { return@withLock it }
            }
            val report = testTwoTierConnection(config, persistState = persistState)
            val snapshot = EndpointResolutionSnapshot(
                serviceId = serviceId,
                state = report.resolvedState,
                activeBaseUrl = report.activeBaseUrl,
                activeLatencyMs = when (report.resolvedState) {
                    TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> report.tier1Outcome?.latencyMs
                    TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> report.tier2Outcome?.latencyMs
                    else -> null
                },
                tier1LastOutcome = report.tier1Outcome,
                tier2LastOutcome = report.tier2Outcome,
                lastResolvedAtMs = report.testedAtMs,
                statusMessage = when {
                    report.resolvedState.isReachable -> "Connected (${report.activeBaseUrl.orEmpty()})"
                    report.tier1Outcome?.localNetPermissionDenied == true ->
                        report.tier1Outcome.message
                    else -> "Server unreachable"
                }
            )
            if (snapshot.state.isReachable) {
                resolvedServerCache.keys.removeIf { it.serverId == serverId && it != freshKey }
                resolvedServerCache[freshKey] = CachedServerEndpoint(
                    snapshot = snapshot,
                    configSignature = cfgSig,
                    resolvedAtMs = report.testedAtMs
                )
            } else {
                invalidateServer(serverId)
            }
            snapshot
        }
    }

    suspend fun resolve(
        serviceId: RemoteServiceId,
        configOverride: RemoteServiceConfig? = null
    ): EndpointResolutionSnapshot = withContext(ioDispatcher) {
        if (configOverride == null) configRepository.awaitInitialSnapshot()
        val mutex = perServiceMutexes.getOrPut(serviceId) { Mutex() }
        val startCounter = resolveStartCounters.getOrPut(serviceId) { AtomicLong() }
        val startsAtEntry = startCounter.get()
        mutex.withLock {
            val config = configOverride ?: configRepository.getConfig(serviceId)
            val prev = getSnapshot(serviceId)
            val sig = ServiceResolveSignature(
                configHash = config.hashCode(),
                topologySignature = topologySignatureProvider(),
                localNetPermGranted = localNetPermissionProvider()
            )
            if (configOverride == null &&
                startCounter.get() > startsAtEntry &&
                prev.state != TwoTierConnectionState.CONNECTING &&
                lastResolvedSignatures[serviceId] == sig
            ) {
                return@withLock prev
            }
            startCounter.incrementAndGet()
            lastResolvedSignatures[serviceId] = sig
            val resolved = resolveLocked(serviceId, config, prev)
            if (configOverride == null) {
                val cacheKey = ServerEndpointCacheKey(
                    serverId = serviceId.id,
                    activeTopologySignature = sig.topologySignature,
                    localNetPermGranted = sig.localNetPermGranted
                )
                if (resolved.state.isReachable) {
                    resolvedServerCache.keys.removeIf { it.serverId == serviceId.id && it != cacheKey }
                    resolvedServerCache[cacheKey] = CachedServerEndpoint(
                        snapshot = resolved,
                        configSignature = sig.configHash,
                        resolvedAtMs = resolved.lastResolvedAtMs
                    )
                } else {
                    invalidateServer(serviceId.id)
                }
            }
            resolved
        }
    }

    /**
     * Non-disruptive Tier 1 upgrade probe used when currently active on Tier 2 Hosted Web:
     * keeps [TwoTierConnectionState.ACTIVE_TIER_2_HOSTED] live unless Tier 1 Local IP succeeds.
     */
    suspend fun recheckLocalTier1(serviceId: RemoteServiceId): EndpointResolutionSnapshot =
        withContext(ioDispatcher) {
            val mutex = perServiceMutexes.getOrPut(serviceId) { Mutex() }
            mutex.withLock {
                val current = getSnapshot(serviceId)
                val config = configRepository.getConfig(serviceId)
                if (current.state != TwoTierConnectionState.ACTIVE_TIER_2_HOSTED) {
                    return@withLock resolveLocked(serviceId, config, current)
                }
                if (!config.hasTier1Endpoint) {
                    return@withLock current
                }
                val tier1Outcome = validateAndProbe(serviceId, config, tier = 1, rawUrl = config.tier1LocalUrl)
                if (tier1Outcome.reachable) {
                    updateState(
                        serviceId,
                        EndpointResolutionSnapshot(
                            serviceId = serviceId,
                            state = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                            activeBaseUrl = tier1Outcome.targetUrl,
                            activeLatencyMs = tier1Outcome.latencyMs,
                            tier1LastOutcome = tier1Outcome,
                            tier2LastOutcome = current.tier2LastOutcome,
                            lastResolvedAtMs = clockMs(),
                            statusMessage = "Upgraded to Tier 1 Local IP (${tier1Outcome.latencyMs ?: 0}ms)"
                        )
                    )
                } else {
                    updateState(
                        serviceId,
                        current.copy(
                            tier1LastOutcome = tier1Outcome,
                            lastResolvedAtMs = clockMs(),
                            statusMessage = "Tier 2 active (Tier 1 unavailable: ${tier1Outcome.message})"
                        )
                    )
                }
            }
        }

    /**
     * Probes both Tier 1 (if configured) and Tier 2 (if configured) independently so Settings can
     * display per-tier latency & diagnostics simultaneously.
     */
    suspend fun testTwoTierConnection(
        config: RemoteServiceConfig,
        persistState: Boolean = true
    ): TwoTierDiagnosticReport = withContext(ioDispatcher) {
        val mutex = perServiceMutexes.getOrPut(config.serviceId) { Mutex() }
        mutex.withLock {
            val prev = getSnapshot(config.serviceId)
            if (persistState) {
                updateState(
                    config.serviceId,
                    prev.copy(
                        state = TwoTierConnectionState.CONNECTING,
                        statusMessage = "Testing 2-tier connection…"
                    )
                )
            }

            try {
                val tier1Outcome = if (config.hasTier1Endpoint) {
                    validateAndProbe(config.serviceId, config, tier = 1, rawUrl = config.tier1LocalUrl)
                } else null

                val tier2Raw = config.effectiveTier2Url
                val tier2Outcome = if (tier2Raw.isNotBlank()) {
                    validateAndProbe(config.serviceId, config, tier = 2, rawUrl = tier2Raw)
                } else null

                val resolvedState = when {
                    tier1Outcome?.reachable == true -> TwoTierConnectionState.ACTIVE_TIER_1_LOCAL
                    tier2Outcome?.reachable == true -> TwoTierConnectionState.ACTIVE_TIER_2_HOSTED
                    else -> TwoTierConnectionState.UNREACHABLE
                }
                val activeUrl = when (resolvedState) {
                    TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> tier1Outcome?.targetUrl
                    TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> tier2Outcome?.targetUrl
                    else -> null
                }
                val activeLatency = when (resolvedState) {
                    TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> tier1Outcome?.latencyMs
                    TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> tier2Outcome?.latencyMs
                    else -> null
                }
                val now = clockMs()
                val message = when (resolvedState) {
                    TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ->
                        "Tier 1 Local IP active (${activeLatency ?: 0}ms)"
                    TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
                        "Tier 2 Hosted active (${activeLatency ?: 0}ms)"
                    else -> listOfNotNull(
                        tier1Outcome?.let { "Tier 1: ${it.message}" },
                        tier2Outcome?.let { "Tier 2: ${it.message}" }
                    ).joinToString(" • ").ifBlank { "No reachable endpoints" }
                }

                if (persistState) {
                    updateState(
                        config.serviceId,
                        EndpointResolutionSnapshot(
                            serviceId = config.serviceId,
                            state = resolvedState,
                            activeBaseUrl = activeUrl,
                            activeLatencyMs = activeLatency,
                            tier1LastOutcome = tier1Outcome,
                            tier2LastOutcome = tier2Outcome,
                            lastResolvedAtMs = now,
                            statusMessage = message
                        )
                    )
                }

                TwoTierDiagnosticReport(
                    serviceId = config.serviceId,
                    resolvedState = resolvedState,
                    activeBaseUrl = activeUrl,
                    tier1Outcome = tier1Outcome,
                    tier2Outcome = tier2Outcome,
                    testedAtMs = now
                )
            } catch (ce: CancellationException) {
                if (persistState) {
                    withContext(NonCancellable) {
                        updateState(config.serviceId, prev)
                    }
                }
                throw ce
            }
        }
    }

    suspend fun clearState(serviceId: RemoteServiceId) {
        lastResolvedSignatures.remove(serviceId)
        invalidateServer(serviceId.id)
        updateState(serviceId, EndpointResolutionSnapshot(serviceId = serviceId))
    }

    /**
     * Sends Wake-on-LAN UDP magic packets (ports 9 & 7) for a configured Tier 1 server and
     * optionally polls Tier 1 reachability every `2.5s` up to `config.wolBootWaitSeconds`.
     */
    suspend fun wakeServer(
        serviceId: RemoteServiceId,
        configOverride: RemoteServiceConfig? = null,
        waitForBoot: Boolean = false,
        onPollTick: ((elapsedSec: Int) -> Unit)? = null
    ): WolWakeOutcome = withContext(ioDispatcher) {
        val config = configOverride ?: configRepository.getConfig(serviceId)
        if (!config.hasWolMacAddress) {
            return@withContext WolWakeOutcome(
                packetSent = false,
                becameReachable = false,
                elapsedMs = 0L,
                broadcastUsed = "",
                errorMessage = "No valid Wake-on-LAN MAC address configured."
            )
        }
        val startMs = clockMs()
        val sendResult = WakeOnLanEngine.sendMagicPacket(
            macAddress = config.wolMacAddress,
            broadcastAddress = config.wolBroadcastAddress,
            tier1LocalUrl = config.tier1LocalUrl
        )
        val sent = sendResult.getOrElse { err ->
            return@withContext WolWakeOutcome(
                packetSent = false,
                becameReachable = false,
                elapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                broadcastUsed = "",
                errorMessage = err.message ?: "Wake-on-LAN packet send failed."
            )
        }
        if (!waitForBoot || !config.hasTier1Endpoint) {
            return@withContext WolWakeOutcome(
                packetSent = true,
                becameReachable = false,
                elapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
                broadcastUsed = sent.broadcastAddress
            )
        }
        val deadlineMs = startMs + config.wolBootWaitSeconds.coerceIn(10, 180) * 1_000L
        invalidateServer(serviceId.id)
        while (true) {
            val outcome = validateAndProbe(serviceId, config, tier = 1, rawUrl = config.tier1LocalUrl)
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            if (outcome.reachable) {
                updateState(
                    serviceId,
                    EndpointResolutionSnapshot(
                        serviceId = serviceId,
                        state = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                        activeBaseUrl = outcome.targetUrl,
                        activeLatencyMs = outcome.latencyMs,
                        tier1LastOutcome = outcome,
                        lastResolvedAtMs = clockMs(),
                        statusMessage = "Awake on Tier 1 Local IP (${outcome.latencyMs ?: 0}ms)"
                    )
                )
                return@withContext WolWakeOutcome(
                    packetSent = true,
                    becameReachable = true,
                    elapsedMs = elapsedMs,
                    broadcastUsed = sent.broadcastAddress
                )
            }
            onPollTick?.invoke((elapsedMs / 1_000L).toInt())
            if (clockMs() >= deadlineMs) break
            kotlinx.coroutines.delay(WOL_POLL_INTERVAL_MS)
        }
        WolWakeOutcome(
            packetSent = true,
            becameReachable = false,
            elapsedMs = (clockMs() - startMs).coerceAtLeast(0L),
            broadcastUsed = sent.broadcastAddress
        )
    }

    /**
     * Auto-wake helper invoked before scheduled sync or remote AI requests: probes first, and
     * only if unreachable sends WoL magic packets and waits up to `config.wolBootWaitSeconds`.
     */
    suspend fun ensureAwakeIfConfigured(
        serviceId: RemoteServiceId,
        configOverride: RemoteServiceConfig? = null
    ): Boolean = withContext(ioDispatcher) {
        val config = configOverride ?: configRepository.getConfig(serviceId)
        if (!config.wolAutoWakeBeforeJobs || !config.hasWolMacAddress || !config.hasTier1Endpoint) {
            return@withContext false
        }
        val initial = validateAndProbe(serviceId, config, tier = 1, rawUrl = config.tier1LocalUrl)
        if (initial.reachable) return@withContext true
        wakeServer(serviceId, configOverride = config, waitForBoot = true).becameReachable
    }

    private suspend fun resolveLocked(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        prev: EndpointResolutionSnapshot
    ): EndpointResolutionSnapshot {
        if (!config.hasAnyEndpoint) {
            return updateState(
                serviceId,
                EndpointResolutionSnapshot(
                    serviceId = serviceId,
                    state = TwoTierConnectionState.UNREACHABLE,
                    lastResolvedAtMs = clockMs(),
                    statusMessage = "No server address configured"
                )
            )
        }
        updateState(
            serviceId,
            prev.copy(state = TwoTierConnectionState.CONNECTING, statusMessage = "Probing connection…")
        )
        return try {
            var tier1Outcome: TierProbeOutcome? = null
            if (config.hasTier1Endpoint) {
                tier1Outcome = validateAndProbe(serviceId, config, tier = 1, rawUrl = config.tier1LocalUrl)
                if (tier1Outcome.reachable) {
                    return updateState(
                        serviceId,
                        EndpointResolutionSnapshot(
                            serviceId = serviceId,
                            state = TwoTierConnectionState.ACTIVE_TIER_1_LOCAL,
                            activeBaseUrl = tier1Outcome.targetUrl,
                            activeLatencyMs = tier1Outcome.latencyMs,
                            tier1LastOutcome = tier1Outcome,
                            tier2LastOutcome = prev.tier2LastOutcome,
                            lastResolvedAtMs = clockMs(),
                            statusMessage = "Connected via Tier 1 Local IP (${tier1Outcome.latencyMs ?: 0}ms)"
                        )
                    )
                }
            }
            var tier2Outcome: TierProbeOutcome? = null
            val tier2Raw = config.effectiveTier2Url
            if (tier2Raw.isNotBlank()) {
                tier2Outcome = validateAndProbe(serviceId, config, tier = 2, rawUrl = tier2Raw)
                if (tier2Outcome.reachable) {
                    return updateState(
                        serviceId,
                        EndpointResolutionSnapshot(
                            serviceId = serviceId,
                            state = TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
                            activeBaseUrl = tier2Outcome.targetUrl,
                            activeLatencyMs = tier2Outcome.latencyMs,
                            tier1LastOutcome = tier1Outcome,
                            tier2LastOutcome = tier2Outcome,
                            lastResolvedAtMs = clockMs(),
                            statusMessage = "Connected via Tier 2 Hosted (${tier2Outcome.latencyMs ?: 0}ms)"
                        )
                    )
                }
            }
            val failureReason = listOfNotNull(
                tier1Outcome?.let { "Tier 1: ${it.message}" },
                tier2Outcome?.let { "Tier 2: ${it.message}" }
            ).joinToString(" • ").ifBlank { "Server unreachable" }
            updateState(
                serviceId,
                EndpointResolutionSnapshot(
                    serviceId = serviceId,
                    state = TwoTierConnectionState.UNREACHABLE,
                    tier1LastOutcome = tier1Outcome,
                    tier2LastOutcome = tier2Outcome,
                    lastResolvedAtMs = clockMs(),
                    statusMessage = failureReason
                )
            )
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                updateState(serviceId, prev)
            }
            throw ce
        } catch (t: Throwable) {
            lastResolvedSignatures.remove(serviceId)
            updateState(
                serviceId,
                EndpointResolutionSnapshot(
                    serviceId = serviceId,
                    state = TwoTierConnectionState.UNREACHABLE,
                    lastResolvedAtMs = clockMs(),
                    statusMessage = "Server unreachable"
                )
            )
        }
    }

    private fun smbSnapshotFromOpenSession(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig
    ): EndpointResolutionSnapshot? {
        val useTier1 = config.hasTier1Endpoint
        val raw = (if (useTier1) config.tier1LocalUrl else config.effectiveTier2Url).takeIf { it.isNotBlank() }
            ?: return null
        val target = (EndpointUrlValidator.validate(serviceId, if (useTier1) 1 else 2, raw)
            as? EndpointValidationResult.Valid)?.normalizedUrl ?: raw.trim()
        val outcome = TierProbeOutcome(
            tier = if (useTier1) 1 else 2,
            targetUrl = target,
            reachable = true,
            latencyMs = 0L,
            message = "SMB session already connected (probe skipped)"
        )
        return EndpointResolutionSnapshot(
            serviceId = serviceId,
            state = if (useTier1) TwoTierConnectionState.ACTIVE_TIER_1_LOCAL else TwoTierConnectionState.ACTIVE_TIER_2_HOSTED,
            activeBaseUrl = target,
            activeLatencyMs = 0L,
            tier1LastOutcome = outcome.takeIf { useTier1 },
            tier2LastOutcome = outcome.takeIf { !useTier1 },
            lastResolvedAtMs = clockMs(),
            statusMessage = "Connected ($target)"
        )
    }

    private suspend fun validateAndProbe(
        serviceId: RemoteServiceId,
        config: RemoteServiceConfig,
        tier: Int,
        rawUrl: String
    ): TierProbeOutcome {
        return when (val validation = EndpointUrlValidator.validate(serviceId, tier, rawUrl)) {
            is EndpointValidationResult.Invalid -> TierProbeOutcome(
                tier = tier,
                targetUrl = rawUrl.trim(),
                reachable = false,
                latencyMs = null,
                message = validation.reason
            )
            is EndpointValidationResult.Valid -> {
                val connectMs = if (tier == 1) TIER_1_CONNECT_TIMEOUT_MS else TIER_2_CONNECT_TIMEOUT_MS
                val readMs = if (tier == 1) TIER_1_READ_TIMEOUT_MS else TIER_2_READ_TIMEOUT_MS
                probeInvocationCount.incrementAndGet()
                prober.probe(
                    serviceId = serviceId,
                    config = config,
                    tier = tier,
                    baseUrl = validation.normalizedUrl,
                    connectTimeoutMs = connectMs,
                    readTimeoutMs = readMs
                )
            }
        }
    }

    private fun updateState(
        serviceId: RemoteServiceId,
        snapshot: EndpointResolutionSnapshot
    ): EndpointResolutionSnapshot {
        _statesFlow.update { it + (serviceId to snapshot) }
        return snapshot
    }

    companion object {
        const val RESOLVED_ENDPOINT_TTL_MS = 60_000L
        const val WOL_POLL_INTERVAL_MS = 2_500L
        const val TIER_1_CONNECT_TIMEOUT_MS = 1_500
        const val TIER_1_READ_TIMEOUT_MS = 2_500
        const val TIER_2_CONNECT_TIMEOUT_MS = 5_000
        const val TIER_2_READ_TIMEOUT_MS = 8_000

        /**
         * Interactive browsing (SMB/SFTP/FTPS/WebDAV/etc.) is permitted on any active network,
         * explicitly including 5G/LTE + VPN (`TRANSPORT_VPN` over metered `TRANSPORT_CELLULAR`).
         */
        fun isInteractiveBrowsingPermitted(topology: NetworkTopologySnapshot): Boolean =
            topology.hasAnyNetwork

        private fun defaultSnapshotMap(): Map<RemoteServiceId, EndpointResolutionSnapshot> =
            RemoteServiceId.entries.associateWith { EndpointResolutionSnapshot(serviceId = it) }
    }
}
