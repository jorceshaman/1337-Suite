package com.danielsapps.suite1337.core.remote.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import java.io.IOException
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory

class CidrSubnetPrefix(
    val addressBytes: ByteArray,
    val prefixLength: Int
) {
    fun matches(target: InetAddress): Boolean {
        val targetBytes = target.address
        if (targetBytes.size != addressBytes.size) return false
        val maxBits = addressBytes.size * 8
        val clampedPrefix = prefixLength.coerceIn(0, maxBits)
        val fullBytes = clampedPrefix / 8
        val remainingBits = clampedPrefix % 8
        for (i in 0 until fullBytes) {
            if (targetBytes[i] != addressBytes[i]) return false
        }
        if (remainingBits > 0) {
            val mask = (0xFF shl (8 - remainingBits)) and 0xFF
            if ((targetBytes[fullBytes].toInt() and mask) != (addressBytes[fullBytes].toInt() and mask)) {
                return false
            }
        }
        return true
    }

    companion object {
        fun parseOrNull(cidr: String): CidrSubnetPrefix? {
            val slash = cidr.indexOf('/')
            val ipPart = (if (slash > 0) cidr.substring(0, slash) else cidr).trim()
            val addr = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(ipPart) ?: return null
            val defaultBits = addr.address.size * 8
            val prefix = if (slash > 0) {
                cidr.substring(slash + 1).trim().toIntOrNull()?.coerceIn(0, defaultBits) ?: return null
            } else {
                if (addr is Inet4Address) 24 else 64
            }
            return CidrSubnetPrefix(addr.address, prefix)
        }
    }
}

enum class SocketBoundMode(val tag: String) {
    WIFI("wifi"),
    VPN("vpn"),
    DEFAULT("default")
}

data class BindableLanNetwork(
    val handle: Long,
    val transports: Set<NetworkTransportKind>,
    val linkSubnets: List<CidrSubnetPrefix>,
    val localIpv4Addresses: List<String> = emptyList(),
    val isDefaultActive: Boolean = false,
    val bindTcp: (Socket) -> Unit = {},
    val bindUdp: (DatagramSocket) -> Unit = {},
    val openUrl: ((URL) -> HttpURLConnection)? = null
) {
    val isVpn: Boolean get() = NetworkTransportKind.VPN in transports
    val isWifi: Boolean get() = NetworkTransportKind.WIFI in transports
    val isEthernet: Boolean get() = NetworkTransportKind.ETHERNET in transports
    val isNonVpnLan: Boolean get() = !isVpn && (isWifi || isEthernet)

    fun isOnLink(target: InetAddress): Boolean =
        linkSubnets.any { it.matches(target) }

    fun firstIpv4AndPrefix(): Pair<String, Int>? {
        val ip = localIpv4Addresses.firstOrNull { !it.startsWith("127.") } ?: return null
        val matchingSubnet = linkSubnets.firstOrNull { prefix ->
            prefix.addressBytes.size == 4 &&
                SmbNetBiosHostResolver.parseNumericInetAddressOrNull(ip)?.let { prefix.matches(it) } == true
        }
        return ip to (matchingSubnet?.prefixLength ?: 24)
    }
}

data class PlannedSocketRoute(
    val network: BindableLanNetwork?,
    val boundMode: SocketBoundMode
)

data class RemoteSocketDiagnosticSnapshot(
    val localNetPermGranted: Boolean,
    val tierLabel: String,
    val netsSummary: String,
    val boundMode: SocketBoundMode,
    val localIpv4: String? = null,
    val localPrefixLen: Int = 24,
    val targetIpv4: String? = null
)

/**
 * Stackless diagnostic marker attached as a suppressed exception onto socket/transport failures
 * so collapsible error cards can display `[localNetPerm=... tier=... nets=... bound=...]` and
 * pseudonymized subnet routes without leaking raw IP addresses.
 */
class RemoteSocketDiagnosticTag(
    val snapshot: RemoteSocketDiagnosticSnapshot
) : Throwable(null, null, false, false) {
    fun attachTo(throwable: Throwable): Throwable {
        if (throwable.suppressed.none { it is RemoteSocketDiagnosticTag }) {
            runCatching { throwable.addSuppressed(this) }
        }
        return throwable
    }
}

/**
 * Deterministic zero-leak IPv4 pseudonymizer replacing raw addresses with bucketed subnet labels
 * (`[lan-A:host1]`, `[lan-A:host2]`, `[lan-B:host1]`, `[wan-A:host1]`, `[loopback]`).
 */
object DiagnosticSubnetRedactor {

    private val IPV4_PORT_REGEX = Regex(
        """\b((?:(?:25[0-5]|2[0-4]\d|[01]?\d\d?)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d\d?))(?::(\d{1,5}))?\b"""
    )

    data class RedactionResult(
        val redactedMessage: String,
        val routeSummary: String?
    )

    fun redactIpsAndBuildRoute(
        rawMessage: String,
        localIpv4: String?,
        localPrefixLen: Int = 24,
        targetIpv4: String? = null
    ): RedactionResult {
        val subnetLabels = LinkedHashMap<String, String>()
        val hostLabelsBySubnet = LinkedHashMap<String, LinkedHashMap<String, String>>()
        var nextLanIndex = 0
        var nextWanIndex = 0

        fun labelForIp(ip: String): String {
            val clean = ip.trim()
            if (clean.startsWith("127.")) return "[loopback]"
            val parsed = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(clean) ?: return "[redacted-ip]"
            val isPrivate = LocalNetworkPermissionCoordinator.isNonLoopbackLanAddress(parsed)
            val effectivePrefix = if (isPrivate) localPrefixLen.coerceIn(8, 30) else 24
            val subnetKey = buildSubnetKey(parsed.address, effectivePrefix, isPrivate)
            val subnetTag = subnetLabels.getOrPut(subnetKey) {
                if (isPrivate) {
                    val letter = indexToLetters(nextLanIndex++)
                    "lan-$letter"
                } else {
                    val letter = indexToLetters(nextWanIndex++)
                    "wan-$letter"
                }
            }
            val hostsInSubnet = hostLabelsBySubnet.getOrPut(subnetKey) { LinkedHashMap() }
            val hostTag = hostsInSubnet.getOrPut(clean) {
                "host${hostsInSubnet.size + 1}"
            }
            return "[$subnetTag:$hostTag]"
        }

        val cleanLocal = localIpv4?.takeIf { isValidIpv4Literal(it) }
        val cleanTarget = targetIpv4?.takeIf { isValidIpv4Literal(it) }
        val localToken = cleanLocal?.let(::labelForIp)
        val targetToken = cleanTarget?.let(::labelForIp)

        val redacted = IPV4_PORT_REGEX.replace(rawMessage) { match ->
            val ip = match.groupValues[1]
            val port = match.groupValues[2]
            val token = labelForIp(ip)
            if (port.isNotEmpty()) "$token:$port" else token
        }

        val route = if (localToken != null && targetToken != null &&
            localToken != "[loopback]" && targetToken != "[loopback]"
        ) {
            "$localToken -> $targetToken"
        } else {
            null
        }
        return RedactionResult(redactedMessage = redacted, routeSummary = route)
    }

    private fun buildSubnetKey(bytes: ByteArray, prefixLen: Int, isPrivate: Boolean): String {
        val masked = bytes.copyOf()
        val fullBytes = prefixLen / 8
        val remBits = prefixLen % 8
        if (fullBytes < masked.size) {
            if (remBits > 0) {
                val mask = (0xFF shl (8 - remBits)) and 0xFF
                masked[fullBytes] = (masked[fullBytes].toInt() and mask).toByte()
                for (i in fullBytes + 1 until masked.size) masked[i] = 0
            } else {
                for (i in fullBytes until masked.size) masked[i] = 0
            }
        }
        val kind = if (isPrivate) "P" else "W"
        return "$kind:${masked.joinToString(".") { (it.toInt() and 0xFF).toString() }}/$prefixLen"
    }

    private fun isValidIpv4Literal(raw: String): Boolean =
        IPV4_PORT_REGEX.matchEntire(raw.trim()) != null && ':' !in raw

    private fun indexToLetters(index: Int): String {
        if (index < 26) return ('A' + index).toString()
        val hi = (index / 26) - 1
        val lo = index % 26
        return "${('A' + hi)}${('A' + lo)}"
    }
}

/**
 * Routes non-VPN LAN TCP/UDP/HTTP sockets cleanly onto connected `TRANSPORT_WIFI` /
 * `TRANSPORT_ETHERNET` networks so active `5G+` mobile data cannot hijack LAN traffic, while
 * preserving `TRANSPORT_VPN` routing away from home and falling back to on-link Wi-Fi if a
 * hairpinned VPN route times out on home Wi-Fi.
 */
class LanAwareNetworkSocketBinder(
    private val networksProvider: () -> List<BindableLanNetwork>,
    private val permissionChecker: () -> Boolean = { LocalNetworkPermissionCoordinator.isGranted() },
    private val permissionEnforcer: (InetAddress) -> Unit = {
        LocalNetworkPermissionCoordinator.ensureLanPermissionOrThrow(it)
    },
    private val socketFactory: () -> Socket = { Socket() },
    private val socketConnector: (Socket, InetSocketAddress, Int) -> Unit = { sock, addr, timeoutMs ->
        sock.connect(addr, timeoutMs)
    }
) {
    fun currentNetworks(): List<BindableLanNetwork> = networksProvider()

    fun currentTopologySignature(): String =
        CallbackNetworkRegistry.activeRoutingTopologySignature(networksProvider())

    fun formatNetsSummary(networks: List<BindableLanNetwork> = networksProvider()): String {
        if (networks.isEmpty()) return "none"
        val kinds = networks.flatMap { it.transports }.toSet()
        return buildList {
            if (NetworkTransportKind.WIFI in kinds) add("wifi")
            if (NetworkTransportKind.ETHERNET in kinds) add("eth")
            if (NetworkTransportKind.VPN in kinds) add("vpn")
            if (NetworkTransportKind.CELLULAR in kinds) add("cell")
            if (isEmpty() && NetworkTransportKind.OTHER in kinds) add("other")
        }.joinToString("+").ifBlank { "none" }
    }

    fun currentDiagnosticSnapshot(
        tier: Int = 1,
        boundMode: SocketBoundMode? = null,
        targetIpv4: String? = null
    ): RemoteSocketDiagnosticSnapshot {
        val nets = networksProvider()
        val hasVpn = nets.any { it.isVpn }
        val resolvedMode = boundMode ?: when {
            hasVpn -> SocketBoundMode.VPN
            nets.any { it.isNonVpnLan } -> SocketBoundMode.WIFI
            else -> SocketBoundMode.DEFAULT
        }
        val lanPair = nets.firstOrNull { it.isNonVpnLan }?.firstIpv4AndPrefix()
            ?: nets.firstOrNull()?.firstIpv4AndPrefix()
        return RemoteSocketDiagnosticSnapshot(
            localNetPermGranted = permissionChecker(),
            tierLabel = if (tier == 2) "T2" else "T1",
            netsSummary = formatNetsSummary(nets),
            boundMode = resolvedMode,
            localIpv4 = lanPair?.first,
            localPrefixLen = lanPair?.second ?: 24,
            targetIpv4 = targetIpv4
        )
    }

    fun planSocketRoutes(
        target: InetAddress,
        networks: List<BindableLanNetwork> = networksProvider()
    ): List<PlannedSocketRoute> {
        if (target.isLoopbackAddress) {
            return listOf(PlannedSocketRoute(network = null, boundMode = SocketBoundMode.DEFAULT))
        }
        val hasVpn = networks.any { it.isVpn }
        val onLinkLan = networks
            .filter { it.isNonVpnLan && it.isOnLink(target) }
            .sortedWith(compareByDescending<BindableLanNetwork> { it.isEthernet }.thenByDescending { it.isDefaultActive })
        val anyNonVpnLan = networks
            .filter { it.isNonVpnLan }
            .sortedWith(compareByDescending<BindableLanNetwork> { it.isEthernet }.thenByDescending { it.isDefaultActive })
        val isPrivateLan = LocalNetworkPermissionCoordinator.isNonLoopbackLanAddress(target)

        return if (!hasVpn) {
            val preferredLan = onLinkLan.firstOrNull()
                ?: if (isPrivateLan) anyNonVpnLan.firstOrNull() else null
            if (preferredLan != null) {
                listOf(
                    PlannedSocketRoute(network = preferredLan, boundMode = SocketBoundMode.WIFI),
                    PlannedSocketRoute(network = null, boundMode = SocketBoundMode.DEFAULT)
                )
            } else {
                listOf(PlannedSocketRoute(network = null, boundMode = SocketBoundMode.DEFAULT))
            }
        } else {
            val routes = ArrayList<PlannedSocketRoute>(2)
            routes += PlannedSocketRoute(network = null, boundMode = SocketBoundMode.VPN)
            // Fall back to on-link Wi-Fi/Ethernet ONLY when the active LAN matches the target subnet,
            // so away-from-home VPN routing never leaks LAN traffic onto untrusted Wi-Fi.
            onLinkLan.firstOrNull()?.let { matchingHomeLan ->
                routes += PlannedSocketRoute(network = matchingHomeLan, boundMode = SocketBoundMode.WIFI)
            }
            routes
        }
    }

    fun connectTcpSocket(
        targetAddress: InetAddress,
        port: Int,
        connectTimeoutMs: Int,
        localBind: InetSocketAddress? = null,
        tier: Int = 1,
        activeCloser: AtomicReference<(() -> Unit)?>? = null,
        activeSocketsTracker: MutableSet<Socket>? = null
    ): Socket {
        val networks = networksProvider()
        val hasVpn = networks.any { it.isVpn }
        val lanPair = networks.firstOrNull { it.isNonVpnLan && it.isOnLink(targetAddress) }?.firstIpv4AndPrefix()
            ?: networks.firstOrNull { it.isNonVpnLan }?.firstIpv4AndPrefix()
            ?: networks.firstOrNull()?.firstIpv4AndPrefix()
        val targetIpv4 = (targetAddress as? Inet4Address)?.hostAddress

        try {
            permissionEnforcer(targetAddress)
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            val diag = RemoteSocketDiagnosticSnapshot(
                localNetPermGranted = false,
                tierLabel = if (tier == 2) "T2" else "T1",
                netsSummary = formatNetsSummary(networks),
                boundMode = if (hasVpn) SocketBoundMode.VPN else SocketBoundMode.DEFAULT,
                localIpv4 = lanPair?.first,
                localPrefixLen = lanPair?.second ?: 24,
                targetIpv4 = targetIpv4
            )
            throw RemoteSocketDiagnosticTag(diag).attachTo(permErr)
        }

        val routes = planSocketRoutes(targetAddress, networks)
        var lastError: Throwable? = null
        var lastBoundMode = routes.firstOrNull()?.boundMode ?: SocketBoundMode.DEFAULT

        for ((index, route) in routes.withIndex()) {
            lastBoundMode = route.boundMode
            val socket = socketFactory()
            activeSocketsTracker?.add(socket)
            activeCloser?.set { runCatching { socket.close() } }
            val attemptTimeout = if (hasVpn && routes.size > 1 && index == 0) {
                ((connectTimeoutMs * 3L) / 5L).toInt().coerceIn(150, 2_000).coerceAtMost(connectTimeoutMs)
            } else {
                connectTimeoutMs.coerceAtLeast(150)
            }
            try {
                route.network?.bindTcp?.invoke(socket)
                if (localBind != null) {
                    socket.bind(localBind)
                }
                socketConnector(socket, InetSocketAddress(targetAddress, port), attemptTimeout)
                return socket
            } catch (t: Throwable) {
                lastError = t
                activeSocketsTracker?.remove(socket)
                runCatching { socket.close() }
                if (index == 0) activeCloser?.set(null)
            }
        }

        val failure = lastError ?: IOException("Unable to connect TCP socket.")
        val diag = RemoteSocketDiagnosticSnapshot(
            localNetPermGranted = permissionChecker(),
            tierLabel = if (tier == 2) "T2" else "T1",
            netsSummary = formatNetsSummary(networks),
            boundMode = lastBoundMode,
            localIpv4 = lanPair?.first,
            localPrefixLen = lanPair?.second ?: 24,
            targetIpv4 = targetIpv4
        )
        throw RemoteSocketDiagnosticTag(diag).attachTo(failure)
    }

    fun bindUdpSocketForTarget(socket: DatagramSocket, targetAddress: InetAddress?) {
        if (targetAddress != null) {
            permissionEnforcer(targetAddress)
        } else if (!permissionChecker()) {
            throw LocalNetworkPermissionRequiredException()
        }
        val networks = networksProvider()
        val hasVpn = networks.any { it.isVpn }
        if (hasVpn) return
        val preferredLan = if (targetAddress != null) {
            networks.firstOrNull { it.isNonVpnLan && it.isOnLink(targetAddress) }
                ?: if (LocalNetworkPermissionCoordinator.isNonLoopbackLanAddress(targetAddress)) {
                    networks.firstOrNull { it.isNonVpnLan }
                } else null
        } else {
            networks.firstOrNull { it.isNonVpnLan }
        }
        preferredLan?.let { runCatching { it.bindUdp(socket) } }
    }

    fun openHttpConnection(
        url: URL,
        tier: Int = 1,
        preferOnLinkWifiBypass: Boolean = false
    ): HttpURLConnection {
        val host = url.host.orEmpty()
        val isLanHost = LocalNetworkPermissionCoordinator.isNonLoopbackLanHost(host)
        if (isLanHost) {
            LocalNetworkPermissionCoordinator.ensureLanPermissionForHostOrThrow(host)
        }
        val networks = networksProvider()
        val targetAddr = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(host)
        val hasVpn = networks.any { it.isVpn }
        val matchingLan = if (targetAddr != null) {
            networks.firstOrNull { it.isNonVpnLan && it.isOnLink(targetAddr) }
                ?: if (isLanHost) networks.firstOrNull { it.isNonVpnLan } else null
        } else if (isLanHost || tier == 1) {
            networks.firstOrNull { it.isNonVpnLan }
        } else {
            null
        }
        if (matchingLan?.openUrl != null && (preferOnLinkWifiBypass || (!hasVpn && isLanHost))) {
            runCatching { return matchingLan.openUrl.invoke(url) }
        }
        return url.openConnection() as HttpURLConnection
    }

    fun hasOnLinkWifiFallbackWhileVpnActive(rawHostOrUrl: String?): Boolean {
        val networks = networksProvider()
        if (networks.none { it.isVpn }) return false
        val cleanHost = com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
            .extractCleanHost(rawHostOrUrl.orEmpty())
        val addr = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(cleanHost)
        return if (addr != null) {
            networks.any { it.isNonVpnLan && it.isOnLink(addr) }
        } else {
            LocalNetworkPermissionCoordinator.isNonLoopbackLanHost(cleanHost) &&
                networks.any { it.isNonVpnLan }
        }
    }

    fun createPreConnectAwareSocket(tier: Int = 1): Socket = object : Socket() {
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            val inetEndpoint = endpoint as? InetSocketAddress
            if (inetEndpoint != null) {
                val targetAddr = inetEndpoint.address
                    ?: SmbNetBiosHostResolver.resolveInetAddressFast(inetEndpoint.hostString)
                permissionEnforcer(targetAddr)
                val routes = planSocketRoutes(targetAddr, networksProvider())
                routes.firstOrNull()?.network?.bindTcp?.invoke(this)
            }
            super.connect(endpoint, timeout)
            runCatching { tcpNoDelay = true }
            runCatching { keepAlive = true }
        }
    }

    fun asSocketFactory(tier: Int = 1): SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = createPreConnectAwareSocket(tier = tier)

        override fun createSocket(host: String, port: Int): Socket {
            val addr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
            return connectTcpSocket(addr, port, DEFAULT_FACTORY_CONNECT_TIMEOUT_MS, tier = tier).also {
                runCatching { it.tcpNoDelay = true }
                runCatching { it.keepAlive = true }
            }
        }

        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
            val addr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
            return connectTcpSocket(
                addr,
                port,
                DEFAULT_FACTORY_CONNECT_TIMEOUT_MS,
                localBind = InetSocketAddress(localHost, localPort),
                tier = tier
            ).also {
                runCatching { it.tcpNoDelay = true }
                runCatching { it.keepAlive = true }
            }
        }

        override fun createSocket(host: InetAddress, port: Int): Socket =
            connectTcpSocket(host, port, DEFAULT_FACTORY_CONNECT_TIMEOUT_MS, tier = tier).also {
                runCatching { it.tcpNoDelay = true }
                runCatching { it.keepAlive = true }
            }

        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            connectTcpSocket(
                address,
                port,
                DEFAULT_FACTORY_CONNECT_TIMEOUT_MS,
                localBind = InetSocketAddress(localAddress, localPort),
                tier = tier
            ).also {
                runCatching { it.tcpNoDelay = true }
                runCatching { it.keepAlive = true }
            }
    }

    companion object {
        private const val DEFAULT_FACTORY_CONNECT_TIMEOUT_MS = 5_000
        private val testNetworksOverrideRef = AtomicReference<List<BindableLanNetwork>?>(null)

        internal fun installTestNetworksOverride(networks: List<BindableLanNetwork>?) {
            testNetworksOverrideRef.set(networks)
        }

        internal fun resetForTesting() {
            testNetworksOverrideRef.set(null)
            CallbackNetworkRegistry.clear()
        }

        val Default: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder(
            networksProvider = {
                testNetworksOverrideRef.get() ?: CallbackNetworkRegistry.mergeWithSupplement(
                    callbackNetworks = CallbackNetworkRegistry.snapshot(),
                    supplement = queryAndroidNetworks(LocalNetworkPermissionCoordinator.applicationContextOrNull())
                )
            }
        )

        /**
         * Builds a bindable snapshot from a callback-delivered `(Network, NetworkCapabilities,
         * LinkProperties)` triple (used by `NetworkChangeMonitor` and the `allNetworks` supplement).
         */
        fun toBindableLanNetwork(
            network: Network,
            caps: NetworkCapabilities?,
            lp: LinkProperties?,
            activeHandle: Long?
        ): BindableLanNetwork {
            val transports = buildSet {
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add(NetworkTransportKind.WIFI)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add(NetworkTransportKind.ETHERNET)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add(NetworkTransportKind.CELLULAR)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add(NetworkTransportKind.VPN)
                if (isEmpty()) add(NetworkTransportKind.OTHER)
            }
            val subnets = lp?.linkAddresses.orEmpty().mapNotNull { la ->
                val addr = la.address ?: return@mapNotNull null
                CidrSubnetPrefix(addr.address, la.prefixLength)
            }
            val ipv4s = lp?.linkAddresses.orEmpty().mapNotNull { la ->
                val addr = la.address as? Inet4Address ?: return@mapNotNull null
                addr.hostAddress?.takeIf { it.isNotBlank() }
            }
            return BindableLanNetwork(
                handle = network.networkHandle,
                transports = transports,
                linkSubnets = subnets,
                localIpv4Addresses = ipv4s,
                isDefaultActive = activeHandle != null && network.networkHandle == activeHandle,
                bindTcp = { sock -> network.bindSocket(sock) },
                bindUdp = { sock -> network.bindSocket(sock) },
                openUrl = { url -> network.openConnection(url) as HttpURLConnection }
            )
        }

        @Suppress("DEPRECATION")
        private fun queryAndroidNetworks(context: Context?): List<BindableLanNetwork> {
            val cm = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return emptyList()
            val activeHandle = runCatching { cm.activeNetwork?.networkHandle }.getOrNull()
            return runCatching {
                cm.allNetworks.mapNotNull { network ->
                    val caps = cm.getNetworkCapabilities(network) ?: return@mapNotNull null
                    toBindableLanNetwork(network, caps, cm.getLinkProperties(network), activeHandle)
                }
            }.getOrDefault(emptyList())
        }
    }
}
