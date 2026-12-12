package com.danielsapps.suite1337.core.explorer.host

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

/**
 * Discovers active private Wi-Fi / Hotspot / Ethernet / USB-LAN IPv4 interfaces and
 * restricts incoming socket peers exclusively to RFC1918 / link-local LAN addresses.
 */
object LanNetworkInspector {

    private val EXCLUDED_IFACE_PREFIXES = listOf(
        "rmnet", "ccmni", "pdp", "wwan", "svnet", "clat", // cellular
        "tun", "tap", "ppp", "wg", "ipsec", "vti"          // VPN tunnels
    )

    private val PREFERRED_LAN_PREFIXES = listOf(
        "wlan", "ap", "swlan", "softap", "wifi", "eth", "rndis", "usb", "en", "wl"
    )

    fun discoverLanInterfaces(): List<LanNetworkInterfaceInfo> {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull()
            .orEmpty()
        val found = mutableListOf<LanNetworkInterfaceInfo>()

        for (iface in ifaces) {
            val up = runCatching { iface.isUp && !iface.isLoopback && !iface.isPointToPoint }.getOrDefault(false)
            if (!up) continue
            val name = iface.name.lowercase(Locale.US)
            if (EXCLUDED_IFACE_PREFIXES.any { name.startsWith(it) }) continue

            val addresses = runCatching { iface.inetAddresses.toList() }.getOrDefault(emptyList())
            for (addr in addresses) {
                if (addr !is Inet4Address) continue
                if (!addr.isSiteLocalAddress && !addr.isLinkLocalAddress) continue
                val hostAddr = addr.hostAddress ?: continue
                found += LanNetworkInterfaceInfo(
                    interfaceName = iface.name,
                    displayLabel = classifyInterfaceLabel(iface.name),
                    ipv4Address = hostAddr,
                    address = addr
                )
            }
        }

        return found.sortedWith(
            compareBy<LanNetworkInterfaceInfo>(
                { scoreInterface(it.interfaceName) },
                { if (it.address.isSiteLocalAddress) 0 else 1 },
                { it.interfaceName }
            )
        )
    }

    fun isAllowedPeerAddress(
        peer: InetAddress,
        allowLoopbackForTesting: Boolean = false
    ): Boolean {
        if (peer.isLoopbackAddress) return allowLoopbackForTesting
        if (peer.isMulticastAddress || peer.isAnyLocalAddress) return false
        return peer.isSiteLocalAddress || peer.isLinkLocalAddress
    }

    private fun scoreInterface(name: String): Int {
        val lower = name.lowercase(Locale.US)
        val idx = PREFERRED_LAN_PREFIXES.indexOfFirst { lower.startsWith(it) }
        return if (idx >= 0) idx else 100
    }

    private fun classifyInterfaceLabel(name: String): String {
        val lower = name.lowercase(Locale.US)
        return when {
            lower.startsWith("wlan") || lower.startsWith("wl") -> "Wi-Fi ($name)"
            lower.startsWith("ap") || lower.startsWith("swlan") || lower.startsWith("softap") -> "Hotspot ($name)"
            lower.startsWith("eth") || lower.startsWith("en") -> "Ethernet ($name)"
            lower.startsWith("rndis") || lower.startsWith("usb") -> "USB LAN ($name)"
            else -> "LAN ($name)"
        }
    }
}
