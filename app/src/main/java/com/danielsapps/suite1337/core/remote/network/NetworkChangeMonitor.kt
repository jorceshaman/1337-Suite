package com.danielsapps.suite1337.core.remote.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

enum class NetworkTransportKind {
    WIFI,
    CELLULAR,
    VPN,
    ETHERNET,
    OTHER
}

data class NetworkTopologySnapshot(
    val hasAnyNetwork: Boolean = false,
    val transports: Set<NetworkTransportKind> = emptySet(),
    val isUnmetered: Boolean = false,
    val linkAddressesSignature: String = ""
) {
    val hasLanOrVpn: Boolean
        get() = NetworkTransportKind.WIFI in transports ||
            NetworkTransportKind.ETHERNET in transports ||
            NetworkTransportKind.VPN in transports
}

private data class TrackedNetworkState(
    val transports: Set<NetworkTransportKind>,
    val isUnmetered: Boolean,
    val linkAddresses: List<String>
)

/**
 * App-scoped network monitor watching Wi-Fi, Cellular, VPN, and Ethernet transitions via
 * [ConnectivityManager.NetworkCallback] (`800ms` debounce across `onAvailable`, `onLost`,
 * `onCapabilitiesChanged`, and `onLinkPropertiesChanged`) to:
 * - Automatically retry [TwoTierConnectionState.UNREACHABLE] services,
 * - Automatically upgrade [TwoTierConnectionState.ACTIVE_TIER_2_HOSTED] routes back to Tier 1 Local IP when LAN/VPN connects,
 * - Fail over from Tier 1 to Tier 2 when LAN/VPN drops or IP addresses change, and
 * - Wake waiting transfer queues, alongside manual **Retry Now** and **Re-check Local IP** controls.
 */
class NetworkChangeMonitor(
    private val context: Context?,
    private val configRepository: ServerConfigRepository,
    private val resolver: TwoTierEndpointResolver,
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isServicePermitted: (RemoteServiceId) -> Boolean = { true },
    private val isConfigActivelyPermitted: (RemoteServiceConfig) -> Boolean = { cfg ->
        cfg.isEnabled && cfg.hasAnyEndpoint && isServicePermitted(cfg.serviceId)
    }
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val started = AtomicBoolean(false)
    private val trackedNetworks = ConcurrentHashMap<Long, TrackedNetworkState>()
    private val wakeListeners = CopyOnWriteArrayList<suspend (NetworkTopologySnapshot) -> Unit>()
    private val topologyEvictionListeners = CopyOnWriteArrayList<suspend (NetworkTopologySnapshot) -> Unit>()

    private val _topologyFlow = MutableStateFlow(NetworkTopologySnapshot())
    val topologyFlow: StateFlow<NetworkTopologySnapshot> = _topologyFlow.asStateFlow()

    private val _wakeTransferQueueEvents = MutableSharedFlow<NetworkTopologySnapshot>(extraBufferCapacity = 16)
    val wakeTransferQueueEvents: SharedFlow<NetworkTopologySnapshot> = _wakeTransferQueueEvents.asSharedFlow()

    private val debounceLock = Any()
    private var debounceJob: Job? = null
    private var activeReconcileJob: Job? = null
    @Volatile
    private var reconcileDirty: Boolean = false
    private var lastReconciledTopology: NetworkTopologySnapshot = NetworkTopologySnapshot()
    private val lastRoutingSignature = java.util.concurrent.atomic.AtomicReference<String?>(null)

    private val connectivityManager: ConnectivityManager? by lazy {
        context?.applicationContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }

    private val callbackSnapshots = ConcurrentHashMap<Long, Triple<Network, NetworkCapabilities?, LinkProperties?>>()

    /**
     * Mirrors every callback-delivered `(Network, NetworkCapabilities, LinkProperties)` triple into
     * [CallbackNetworkRegistry] so `LanAwareNetworkSocketBinder` keeps a live `TRANSPORT_WIFI`
     * `Network` handle for background workers even if `getAllNetworks()` is filtered.
     */
    private fun publishCallbackSnapshot(network: Network, caps: NetworkCapabilities?, lp: LinkProperties?) {
        val handle = network.networkHandle
        val prev = callbackSnapshots[handle]
        val merged = Triple(network, caps ?: prev?.second, lp ?: prev?.third)
        callbackSnapshots[handle] = merged
        val activeHandle = runCatching { connectivityManager?.activeNetwork?.networkHandle }.getOrNull()
        runCatching {
            CallbackNetworkRegistry.upsert(
                LanAwareNetworkSocketBinder.toBindableLanNetwork(network, merged.second, merged.third, activeHandle)
            )
        }
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val cm = connectivityManager
            val caps = runCatching { cm?.getNetworkCapabilities(network) }.getOrNull()
            val lp = runCatching { cm?.getLinkProperties(network) }.getOrNull()
            publishCallbackSnapshot(network, caps, lp)
            onNetworkAvailable(
                networkId = network.networkHandle,
                transports = extractTransports(caps),
                isUnmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true,
                linkAddresses = extractLinkAddresses(lp)
            )
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            publishCallbackSnapshot(network, networkCapabilities, null)
            onNetworkCapabilitiesChanged(
                networkId = network.networkHandle,
                transports = extractTransports(networkCapabilities),
                isUnmetered = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            )
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            publishCallbackSnapshot(network, null, linkProperties)
            onNetworkLinkPropertiesChanged(
                networkId = network.networkHandle,
                linkAddresses = extractLinkAddresses(linkProperties)
            )
        }

        override fun onLost(network: Network) {
            callbackSnapshots.remove(network.networkHandle)
            CallbackNetworkRegistry.remove(network.networkHandle)
            onNetworkLost(network.networkHandle)
        }
    }

    fun start() {
        val cm = connectivityManager ?: return
        if (!started.compareAndSet(false, true)) return

        trackedNetworks.clear()
        lastReconciledTopology = NetworkTopologySnapshot()
        seedActiveNetworkSnapshot(cm)

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            // Keep VPN interfaces included and avoid requiring NET_CAPABILITY_INTERNET so
            // offline LAN-only Wi-Fi routers still trigger Tier 1 probes.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        runCatching {
            cm.registerNetworkCallback(request, networkCallback)
        }.onFailure {
            started.set(false)
        }
    }

    fun stop() {
        if (!started.compareAndSet(true, false)) return
        synchronized(debounceLock) {
            debounceJob?.cancel()
            debounceJob = null
            activeReconcileJob?.cancel()
            activeReconcileJob = null
            reconcileDirty = false
        }
        trackedNetworks.clear()
        callbackSnapshots.clear()
        CallbackNetworkRegistry.clear()
        lastReconciledTopology = NetworkTopologySnapshot()
        lastRoutingSignature.set(null)
        _topologyFlow.value = NetworkTopologySnapshot()
        runCatching {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        }
    }

    override fun close() {
        stop()
        synchronized(debounceLock) {
            debounceJob?.cancel()
            debounceJob = null
            activeReconcileJob?.cancel()
            activeReconcileJob = null
            reconcileDirty = false
        }
        scope.cancel()
    }

    fun registerWakeQueueListener(listener: suspend (NetworkTopologySnapshot) -> Unit) {
        wakeListeners += listener
    }

    fun unregisterWakeQueueListener(listener: suspend (NetworkTopologySnapshot) -> Unit) {
        wakeListeners.remove(listener)
    }

    fun registerTopologyEvictionListener(listener: suspend (NetworkTopologySnapshot) -> Unit) {
        topologyEvictionListeners += listener
    }

    fun unregisterTopologyEvictionListener(listener: suspend (NetworkTopologySnapshot) -> Unit) {
        topologyEvictionListeners.remove(listener)
    }

    fun currentTopologySignature(): String {
        val fromCallbacks = CallbackNetworkRegistry.snapshot()
        if (fromCallbacks.isNotEmpty()) {
            return CallbackNetworkRegistry.activeRoutingTopologySignature(fromCallbacks)
        }
        return computeTrackedRoutingSignature()
    }

    /**
     * Pure-Kotlin routing-only signature derived from [trackedNetworks] (used both on Android
     * when callbacks haven't populated link properties yet and in pure-JVM tests). Ignores
     * volatile cellular capability churn, Wi-Fi RSSI ticks, and link bandwidth changes.
     */
    private fun computeTrackedRoutingSignature(): String {
        val wifiEntry = trackedNetworks.entries
            .filter { NetworkTransportKind.WIFI in it.value.transports && NetworkTransportKind.VPN !in it.value.transports }
            .minByOrNull { it.key }
        val ethEntry = trackedNetworks.entries
            .filter { NetworkTransportKind.ETHERNET in it.value.transports && NetworkTransportKind.VPN !in it.value.transports }
            .minByOrNull { it.key }
        val vpnEntries = trackedNetworks.entries
            .filter { NetworkTransportKind.VPN in it.value.transports }
            .sortedBy { it.key }
        val wifiHandle = wifiEntry?.key?.toString() ?: "none"
        val wifiSub = wifiEntry?.value?.linkAddresses?.firstIpv4Subnet24() ?: "none"
        val ethHandle = ethEntry?.key?.toString() ?: "none"
        val vpnActive = vpnEntries.isNotEmpty()
        val vpnSub = if (vpnActive) {
            vpnEntries.mapNotNull { it.value.linkAddresses.firstIpv4Subnet24() }.distinct().sorted().joinToString(",").ifEmpty { "none" }
        } else {
            "none"
        }
        return "wifi=$wifiHandle|wifiSub=$wifiSub|eth=$ethHandle|vpn=$vpnActive|vpnSub=$vpnSub"
    }

    private fun List<String>.firstIpv4Subnet24(): String? {
        val ip = firstOrNull { addr ->
            addr.contains('.') && !addr.startsWith("127.") && !addr.contains(':')
        } ?: return null
        val slash = ip.indexOf('/')
        val cleanIp = if (slash > 0) ip.substring(0, slash) else ip
        val parts = cleanIp.split('.')
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}.0/24" else cleanIp
    }

    /**
     * Pure-Kotlin callback entry point invoked by Android [ConnectivityManager.NetworkCallback]
     * and directly by JVM unit tests to verify the `800ms` debounce and route transitions.
     */
    fun onNetworkAvailable(
        networkId: Long,
        transports: Set<NetworkTransportKind>,
        isUnmetered: Boolean,
        linkAddresses: List<String> = emptyList()
    ) {
        val existing = trackedNetworks[networkId]
        trackedNetworks[networkId] = TrackedNetworkState(
            transports = if (transports.isNotEmpty()) transports else existing?.transports.orEmpty(),
            isUnmetered = isUnmetered,
            linkAddresses = if (linkAddresses.isNotEmpty()) linkAddresses else existing?.linkAddresses.orEmpty()
        )
        publishTopologyAndScheduleReconcile()
    }

    fun onNetworkCapabilitiesChanged(
        networkId: Long,
        transports: Set<NetworkTransportKind>,
        isUnmetered: Boolean
    ) {
        val existing = trackedNetworks[networkId]
        trackedNetworks[networkId] = TrackedNetworkState(
            transports = transports,
            isUnmetered = isUnmetered,
            linkAddresses = existing?.linkAddresses.orEmpty()
        )
        publishTopologyAndScheduleReconcile()
    }

    fun onNetworkLinkPropertiesChanged(
        networkId: Long,
        linkAddresses: List<String>
    ) {
        val existing = trackedNetworks[networkId]
        trackedNetworks[networkId] = TrackedNetworkState(
            transports = existing?.transports.orEmpty(),
            isUnmetered = existing?.isUnmetered ?: false,
            linkAddresses = linkAddresses
        )
        publishTopologyAndScheduleReconcile()
    }

    fun onNetworkLost(networkId: Long) {
        trackedNetworks.remove(networkId)
        publishTopologyAndScheduleReconcile()
    }

    /**
     * Manual 1-tap **Retry Now** for any `UNREACHABLE` service.
     */
    suspend fun retryNow(serviceId: RemoteServiceId): EndpointResolutionSnapshot {
        val result = resolver.resolve(serviceId)
        if (result.state.isReachable) {
            emitWakeQueues(_topologyFlow.value)
        }
        return result
    }

    /**
     * Manual 1-tap **Retry All Unreachable**.
     */
    suspend fun retryAllUnreachableNow() {
        val configs = configRepository.awaitLoadedConfigs()
        var anyRecovered = false
        coroutineScope {
            configs.values
                .filter { isConfigActivelyPermitted(it) && isServicePermitted(it.serviceId) }
                .filter { resolver.getSnapshot(it.serviceId).state == TwoTierConnectionState.UNREACHABLE }
                .map { cfg ->
                    async {
                        val res = resolver.resolve(cfg.serviceId)
                        if (res.state.isReachable) anyRecovered = true
                    }
                }
                .awaitAll()
        }
        if (anyRecovered) {
            emitWakeQueues(_topologyFlow.value)
        }
    }

    /**
     * Manual 1-tap **Re-check Local IP** while connected via Tier 2 Hosted Web.
     */
    suspend fun recheckLocalIpNow(serviceId: RemoteServiceId): EndpointResolutionSnapshot {
        val result = resolver.recheckLocalTier1(serviceId)
        if (result.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
            emitWakeQueues(_topologyFlow.value)
        }
        return result
    }

    private fun seedActiveNetworkSnapshot(cm: ConnectivityManager) {
        runCatching {
            val active = cm.activeNetwork ?: return
            val caps = cm.getNetworkCapabilities(active)
            val lp = cm.getLinkProperties(active)
            publishCallbackSnapshot(active, caps, lp)
            trackedNetworks[active.networkHandle] = TrackedNetworkState(
                transports = extractTransports(caps),
                isUnmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true,
                linkAddresses = extractLinkAddresses(lp)
            )
            _topologyFlow.value = buildSnapshot()
            lastRoutingSignature.set(currentTopologySignature())
        }
    }

    private fun publishTopologyAndScheduleReconcile() {
        _topologyFlow.value = buildSnapshot()
        synchronized(debounceLock) {
            reconcileDirty = true
            if (activeReconcileJob?.isActive == true) {
                return
            }
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(debounceMs)
                startReconcileLoopIfIdle()
            }
        }
    }

    private fun startReconcileLoopIfIdle() {
        synchronized(debounceLock) {
            if (activeReconcileJob?.isActive == true) return
            activeReconcileJob = scope.launch {
                while (true) {
                    val runNow = synchronized(debounceLock) {
                        if (reconcileDirty) {
                            reconcileDirty = false
                            true
                        } else {
                            activeReconcileJob = null
                            false
                        }
                    }
                    if (!runNow) break
                    reconcileRoutesOnTopologyChange()
                }
            }
        }
    }

    private fun buildSnapshot(): NetworkTopologySnapshot {
        val values = trackedNetworks.values.toList()
        if (values.isEmpty()) {
            return NetworkTopologySnapshot(
                hasAnyNetwork = false,
                transports = emptySet(),
                isUnmetered = false,
                linkAddressesSignature = ""
            )
        }
        val combinedTransports = LinkedHashSet<NetworkTransportKind>()
        var anyUnmetered = false
        val addresses = sortedSetOf<String>()
        values.forEach { entry ->
            combinedTransports.addAll(entry.transports)
            if (entry.isUnmetered) anyUnmetered = true
            addresses.addAll(entry.linkAddresses)
        }
        return NetworkTopologySnapshot(
            hasAnyNetwork = true,
            transports = combinedTransports,
            isUnmetered = anyUnmetered,
            linkAddressesSignature = addresses.joinToString(",")
        )
    }

    private suspend fun reconcileRoutesOnTopologyChange() {
        val currentTopology = _topologyFlow.value
        val previousTopology = lastReconciledTopology
        val currentRoutingSig = currentTopologySignature()
        val prevRoutingSig = lastRoutingSignature.getAndSet(currentRoutingSig)
        val routingIdentityChanged = prevRoutingSig != null && prevRoutingSig != currentRoutingSig
        if (routingIdentityChanged) {
            resolver.invalidateAllCachedEndpoints()
            topologyEvictionListeners.forEach { listener ->
                runCatching { listener(currentTopology) }
            }
        } else if (prevRoutingSig == null && previousTopology.linkAddressesSignature.isNotEmpty() &&
            previousTopology.linkAddressesSignature != currentTopology.linkAddressesSignature
        ) {
            resolver.invalidateAllCachedEndpoints()
            topologyEvictionListeners.forEach { listener ->
                runCatching { listener(currentTopology) }
            }
        }

        val configs = configRepository.awaitLoadedConfigs()
        val enabledServices = configs.values.filter {
            isConfigActivelyPermitted(it) && isServicePermitted(it.serviceId)
        }
        if (enabledServices.isEmpty()) {
            lastReconciledTopology = currentTopology
            if (currentTopology.hasAnyNetwork) {
                emitWakeQueues(currentTopology)
            }
            return
        }

        val addressesChanged = previousTopology.linkAddressesSignature != currentTopology.linkAddressesSignature

        coroutineScope {
            enabledServices.map { cfg ->
                async {
                    val snapshot = resolver.getSnapshot(cfg.serviceId)
                    when (snapshot.state) {
                        TwoTierConnectionState.UNREACHABLE -> {
                            if (currentTopology.hasAnyNetwork) {
                                resolver.resolve(cfg.serviceId)
                            }
                        }
                        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED -> {
                            if (cfg.hasTier1Endpoint && (currentTopology.hasLanOrVpn || addressesChanged)) {
                                resolver.recheckLocalTier1(cfg.serviceId)
                            }
                        }
                        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL -> {
                            if (!currentTopology.hasAnyNetwork || !currentTopology.hasLanOrVpn || addressesChanged) {
                                resolver.resolve(cfg.serviceId)
                            }
                        }
                        TwoTierConnectionState.CONNECTING -> Unit
                    }
                }
            }.awaitAll()
        }

        lastReconciledTopology = currentTopology
        if (currentTopology.hasAnyNetwork) {
            emitWakeQueues(currentTopology)
        }
    }

    private suspend fun emitWakeQueues(topology: NetworkTopologySnapshot) {
        _wakeTransferQueueEvents.tryEmit(topology)
        wakeListeners.forEach { listener ->
            runCatching { listener(topology) }
        }
    }

    private fun extractTransports(caps: NetworkCapabilities?): Set<NetworkTransportKind> {
        if (caps == null) return emptySet()
        return buildSet {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(NetworkTransportKind.WIFI)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(NetworkTransportKind.CELLULAR)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(NetworkTransportKind.VPN)
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(NetworkTransportKind.ETHERNET)
            if (isEmpty()) add(NetworkTransportKind.OTHER)
        }
    }

    private fun extractLinkAddresses(lp: LinkProperties?): List<String> {
        if (lp == null) return emptyList()
        return lp.linkAddresses
            .mapNotNull { it.address?.hostAddress?.takeIf(String::isNotBlank) }
            .distinct()
            .sorted()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 800L
    }
}
