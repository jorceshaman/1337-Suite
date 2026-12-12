package com.danielsapps.suite1337.core.remote.network

import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide, callback-fed snapshot of live `TRANSPORT_WIFI` / `TRANSPORT_ETHERNET` /
 * `TRANSPORT_VPN` (and cellular) networks.
 *
 * `NetworkChangeMonitor`'s registered `ConnectivityManager.NetworkCallback` pushes every
 * `(Network, NetworkCapabilities, LinkProperties)` update here as a [BindableLanNetwork] (which
 * retains the `Network` handle used by `Network.bindSocket`). `LanAwareNetworkSocketBinder.Default`
 * reads this registry first, so foreground services and background `WorkManager` / transfer
 * coroutines always have the active `wlan0` network even when Android 16/17 filters
 * `ConnectivityManager.getAllNetworks()` while the app is in a background state.
 */
object CallbackNetworkRegistry {
    private val networks = ConcurrentHashMap<Long, BindableLanNetwork>()

    fun upsert(network: BindableLanNetwork) {
        networks[network.handle] = network
    }

    fun remove(handle: Long) {
        networks.remove(handle)
    }

    fun clear() {
        networks.clear()
    }

    fun snapshot(): List<BindableLanNetwork> = networks.values.toList()

    /**
     * Stabilized routing-only signature hashing only `wifiHandle`, `wifiIpv4SubnetPrefix`,
     * `ethernetHandle`, `vpnActive`, and `vpnPrefix`—ignoring volatile Wi-Fi RSSI, link bandwidth,
     * and cellular capability churn.
     */
    fun activeRoutingTopologySignature(
        source: List<BindableLanNetwork> = snapshot()
    ): String {
        if (source.isEmpty()) return "wifi=none|wifiSub=none|eth=none|vpn=false|vpnSub=none"
        val wifiNet = source
            .filter { it.isWifi && !it.isVpn }
            .minByOrNull { it.handle }
        val ethNet = source
            .filter { it.isEthernet && !it.isVpn }
            .minByOrNull { it.handle }
        val vpnNets = source.filter { it.isVpn }.sortedBy { it.handle }
        val wifiHandle = wifiNet?.handle?.toString() ?: "none"
        val wifiSub = wifiNet?.let(::formatIpv4SubnetPrefix) ?: "none"
        val ethHandle = ethNet?.handle?.toString() ?: "none"
        val vpnActive = vpnNets.isNotEmpty()
        val vpnSub = if (vpnActive) {
            vpnNets.mapNotNull(::formatIpv4SubnetPrefix).distinct().sorted().joinToString(",").ifEmpty { "none" }
        } else {
            "none"
        }
        return "wifi=$wifiHandle|wifiSub=$wifiSub|eth=$ethHandle|vpn=$vpnActive|vpnSub=$vpnSub"
    }

    private fun formatIpv4SubnetPrefix(net: BindableLanNetwork): String? {
        val pair = net.firstIpv4AndPrefix() ?: return null
        val ip = pair.first
        val prefixLen = pair.second.coerceIn(0, 32)
        val parsed = com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
            .parseNumericInetAddressOrNull(ip) ?: return null
        val bytes = parsed.address.copyOf()
        if (bytes.size != 4) return null
        val fullBytes = prefixLen / 8
        val remBits = prefixLen % 8
        for (i in fullBytes until 4) {
            if (i == fullBytes && remBits > 0) {
                val mask = (0xFF shl (8 - remBits)) and 0xFF
                bytes[i] = (bytes[i].toInt() and mask).toByte()
            } else {
                bytes[i] = 0
            }
        }
        return "${bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }}/$prefixLen"
    }

    /**
     * Callback snapshots are authoritative; `allNetworks` results (non-empty only) merely supplement
     * networks the callbacks have not reported yet.
     */
    fun mergeWithSupplement(
        callbackNetworks: List<BindableLanNetwork>,
        supplement: List<BindableLanNetwork>
    ): List<BindableLanNetwork> {
        if (callbackNetworks.isEmpty()) return supplement
        if (supplement.isEmpty()) return callbackNetworks
        val known = callbackNetworks.mapTo(HashSet()) { it.handle }
        return callbackNetworks + supplement.filter { it.handle !in known }
    }
}
