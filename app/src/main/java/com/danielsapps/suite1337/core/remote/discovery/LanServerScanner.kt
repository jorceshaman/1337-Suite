package com.danielsapps.suite1337.core.remote.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionRequiredException
import com.danielsapps.suite1337.core.remote.onboarding.SmartEndpointNormalizer
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

data class DiscoveredLanServer(
    val host: String,
    val port: Int,
    val displayName: String,
    val source: String,
    val serviceIdHint: RemoteServiceId? = null
)

data class LanScanProgress(
    val scannedHosts: Int = 0,
    val totalHosts: Int = 0,
    val isComplete: Boolean = false,
    val servers: List<DiscoveredLanServer> = emptyList(),
    val statusNote: String? = null
)

data class LanServiceScanProfile(
    val serviceId: RemoteServiceId,
    val ports: List<Int>,
    val mdnsTypes: List<String>,
    val queryNetBios: Boolean
) {
    companion object {
        fun forService(serviceId: RemoteServiceId): LanServiceScanProfile {
            val ports = SmartEndpointNormalizer.defaultServicePorts(serviceId)
                .ifEmpty { listOf(443, 80) }
            val mdnsTypes = when (serviceId) {
                RemoteServiceId.SMB -> listOf("_smb._tcp")
                RemoteServiceId.SFTP -> listOf("_sftp-ssh._tcp", "_ssh._tcp")
                RemoteServiceId.FTPS -> listOf("_ftp._tcp")
                RemoteServiceId.WEBDAV,
                RemoteServiceId.NEXTCLOUD -> listOf("_webdav._tcp", "_webdavs._tcp", "_http._tcp")
                else -> listOf("_http._tcp", "_https._tcp")
            }
            val queryNetBios = serviceId == RemoteServiceId.SMB ||
                serviceId == RemoteServiceId.SFTP ||
                serviceId == RemoteServiceId.FTPS ||
                serviceId == RemoteServiceId.WEBDAV ||
                serviceId == RemoteServiceId.NEXTCLOUD
            return LanServiceScanProfile(
                serviceId = serviceId,
                ports = ports,
                mdnsTypes = mdnsTypes,
                queryNetBios = queryNetBios
            )
        }
    }
}

/**
 * Pure-Kotlin generator of `/24` peer IPv4 addresses for bounded LAN and VPN server discovery.
 */
object LanSubnetTargetGenerator {
    fun generateSlash24Peers(localIpv4: String): List<String> {
        val octets = parseIpv4Octets(localIpv4) ?: return emptyList()
        val (a, b, c, selfHost) = octets
        val out = ArrayList<String>(253)
        for (host in 1..254) {
            if (host == selfHost) continue
            out += "$a.$b.$c.$host"
        }
        return out
    }

    /**
     * Strips `smb://`, `cifs://`, `http(s)://`, `sftp://`, `ftps://`, `\\`, userinfo, port, and
     * paths, returning a validated IPv4 literal if present (or `null` for hostnames/blank inputs).
     */
    fun extractIpv4FromEndpointHint(rawInput: String?): String? {
        if (rawInput.isNullOrBlank()) return null
        val host = SmbUriAndHostResolver.extractCleanHost(rawInput)
        return if (parseIpv4Octets(host) != null) host else null
    }

    /**
     * Derives deduplicated `/24` target IPv4 addresses across:
     * 1. The dialog's current Server input IPv4 (exact hint IP probed first),
     * 2. Active Wi-Fi / Ethernet / VPN interface & routed subnet IPv4s,
     * 3. Saved Tier 1 hosts from `ServerConfigRepository` (exact saved IPs probed ahead of peers).
     *
     * Caps distinct `/24` subnets to [maxSubnets] so discovery stays fast even over multi-route VPNs.
     */
    fun deriveScanTargets(
        activeInterfaceIps: List<String> = emptyList(),
        routedSubnetIps: List<String> = emptyList(),
        currentServerInput: String? = null,
        savedTier1Endpoints: List<String> = emptyList(),
        maxSubnets: Int = DEFAULT_MAX_SUBNETS
    ): List<String> {
        val selfIps = activeInterfaceIps
            .mapNotNull { extractIpv4FromEndpointHint(it) }
            .toSet()

        val targets = LinkedHashSet<String>()
        val selectedPrefixes = LinkedHashSet<String>()

        fun addSubnetFor(ip: String, includeSelfHost: Boolean) {
            val octets = parseIpv4Octets(ip) ?: return
            if (!SmartEndpointNormalizer.isPrivateOrLocalHost(ip)) return
            val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
            if (prefix !in selectedPrefixes) {
                if (selectedPrefixes.size >= maxSubnets.coerceAtLeast(1)) return
                selectedPrefixes.add(prefix)
            }
            if (includeSelfHost && ip !in selfIps) {
                targets.add(ip)
            }
            for (host in 1..254) {
                val candidate = "$prefix.$host"
                if (candidate !in selfIps) {
                    targets.add(candidate)
                }
            }
        }

        // 1. Prioritize exact IPv4 & /24 from the dialog's current Server input
        extractIpv4FromEndpointHint(currentServerInput)?.let { hintIp ->
            addSubnetFor(hintIp, includeSelfHost = true)
        }

        // 2. Active Wi-Fi / Ethernet / VPN interface and routed subnets
        activeInterfaceIps.forEach { rawIp ->
            extractIpv4FromEndpointHint(rawIp)?.let { addSubnetFor(it, includeSelfHost = false) }
        }
        routedSubnetIps.forEach { rawIp ->
            extractIpv4FromEndpointHint(rawIp)?.let { addSubnetFor(it, includeSelfHost = true) }
        }

        // 3. Saved Tier 1 hosts so SCAN still finds the NAS over 5G + VPN
        savedTier1Endpoints.forEach { endpoint ->
            extractIpv4FromEndpointHint(endpoint)?.let { savedIp ->
                addSubnetFor(savedIp, includeSelfHost = true)
            }
        }

        return targets.toList()
    }

    private fun parseIpv4Octets(raw: String): IntArray? {
        val parts = raw.trim().split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
            val v = p.toIntOrNull()?.takeIf { it in 0..255 } ?: return null
            out[i] = v
        }
        return out
    }

    const val DEFAULT_MAX_SUBNETS = 4
}

/**
 * Pure TCP socket sweep + NetBIOS `UDP :137` NBSTAT hostname lookup for LAN & VPN server discovery.
 *
 * Intentionally does NOT call `NsdManager.discoverServices(...)` so Android 15/16 Samsung One UI
 * never pops up a blocking system `"Choose a device to connect"` device picker during `SCAN`.
 *
 * Deterministically closes every active socket on cancellation.
 */
class LanServerScanner(
    context: Context?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val tcpTimeoutMs: Int = DEFAULT_TCP_TIMEOUT_MS,
    private val maxConcurrentProbes: Int = DEFAULT_MAX_CONCURRENT_PROBES,
    private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
) {
    private val appContext = context?.applicationContext

    fun scan(
        serviceId: RemoteServiceId,
        currentServerInput: String? = null,
        savedTier1Endpoints: List<String> = emptyList()
    ): Flow<LanScanProgress> = channelFlow {
        val profile = LanServiceScanProfile.forService(serviceId)
        val permCheckContext = appContext
        if (permCheckContext != null && !LocalNetworkPermissionCoordinator.isGranted(permCheckContext)) {
            trySend(
                LanScanProgress(
                    scannedHosts = 0,
                    totalHosts = 0,
                    isComplete = true,
                    servers = emptyList(),
                    statusNote = permCheckContext.getString(R.string.error_local_network_permission_required)
                )
            )
            return@channelFlow
        }
        val (interfaceIps, routedIps) = findActiveLanAndVpnIpv4Sources()
        val targets = LanSubnetTargetGenerator.deriveScanTargets(
            activeInterfaceIps = interfaceIps,
            routedSubnetIps = routedIps,
            currentServerInput = currentServerInput,
            savedTier1Endpoints = savedTier1Endpoints
        )
        val foundByKey = ConcurrentHashMap<String, DiscoveredLanServer>()
        val activeSockets = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
        val activeUdpSockets = Collections.newSetFromMap(ConcurrentHashMap<DatagramSocket, Boolean>())
        val scanned = AtomicInteger(0)

        fun snapshot(complete: Boolean, note: String? = null): LanScanProgress {
            val sorted = foundByKey.values.sortedWith(
                compareBy({ it.displayName.lowercase() }, { it.host }, { it.port })
            )
            return LanScanProgress(
                scannedHosts = scanned.get(),
                totalHosts = targets.size,
                isComplete = complete,
                servers = sorted,
                statusNote = note
            )
        }

        fun upsertFound(server: DiscoveredLanServer) {
            val key = "${server.host.lowercase()}:${server.port}"
            val existing = foundByKey[key]
            if (server.displayName.isNotBlank() && !server.displayName.equals(server.host, ignoreCase = true)) {
                SmbNetBiosHostResolver.recordDiscoveredHost(
                    hostname = server.displayName,
                    ipAddress = server.host
                )
            }
            if (existing == null ||
                (existing.displayName == existing.host && server.displayName != server.host)
            ) {
                foundByKey[key] = server
                trySend(snapshot(complete = false))
            }
        }

        try {
            if (targets.isEmpty()) {
                trySend(
                    snapshot(
                        complete = true,
                        note = "No LAN or VPN IPv4 subnet detected. Enter a server IP (e.g. 192.168.47.182) and tap SCAN."
                    )
                )
                return@channelFlow
            }

            trySend(snapshot(complete = false))

            val semaphore = Semaphore(maxConcurrentProbes)
            coroutineScope {
                val sweepJob = launch {
                    val jobs = targets.map { host ->
                        async {
                            semaphore.withPermit {
                                val openPort = probeFirstOpenPort(host, profile.ports, activeSockets)
                                if (openPort != null) {
                                    val netBiosName = if (profile.queryNetBios) {
                                        queryNetBiosName(host, activeUdpSockets)
                                    } else {
                                        null
                                    }
                                    val friendly = netBiosName?.takeIf { it.isNotBlank() } ?: host
                                    val source = if (!netBiosName.isNullOrBlank()) "NetBIOS" else "TCP :$openPort"
                                    upsertFound(
                                        DiscoveredLanServer(
                                            host = host,
                                            port = openPort,
                                            displayName = friendly,
                                            source = source,
                                            serviceIdHint = serviceId
                                        )
                                    )
                                }
                                val done = scanned.incrementAndGet()
                                if (done % 16 == 0 || done == targets.size) {
                                    trySend(snapshot(complete = false))
                                }
                            }
                        }
                    }
                    jobs.awaitAll()
                }
                try {
                    sweepJob.join()
                } finally {
                    coroutineContext.cancelChildren()
                }
            }

            trySend(snapshot(complete = true))
        } catch (ce: CancellationException) {
            throw ce
        } catch (permErr: LocalNetworkPermissionRequiredException) {
            trySend(
                snapshot(
                    complete = true,
                    note = appContext?.getString(R.string.error_local_network_permission_required)
                        ?: permErr.message
                )
            )
        } finally {
            activeSockets.forEach { runCatching { it.close() } }
            activeSockets.clear()
            activeUdpSockets.forEach { runCatching { it.close() } }
            activeUdpSockets.clear()
        }
    }.flowOn(ioDispatcher)

    private fun probeFirstOpenPort(
        host: String,
        ports: List<Int>,
        activeSockets: MutableSet<Socket>
    ): Int? {
        val targetAddr = runCatching {
            SmbNetBiosHostResolver.resolveInetAddressFast(host)
        }.getOrNull() ?: return null
        for (port in ports) {
            var socket: Socket? = null
            try {
                socket = socketBinder.connectTcpSocket(
                    targetAddress = targetAddr,
                    port = port,
                    connectTimeoutMs = tcpTimeoutMs,
                    tier = 1,
                    activeSocketsTracker = activeSockets
                )
                return port
            } catch (permErr: LocalNetworkPermissionRequiredException) {
                throw permErr
            } catch (_: Throwable) {
                // Closed or filtered port
            } finally {
                if (socket != null) {
                    activeSockets.remove(socket)
                    runCatching { socket.close() }
                }
            }
        }
        return null
    }

    private fun queryNetBiosName(
        host: String,
        activeUdpSockets: MutableSet<DatagramSocket>
    ): String? {
        val socket = runCatching { DatagramSocket() }.getOrNull() ?: return null
        activeUdpSockets += socket
        return try {
            socket.soTimeout = tcpTimeoutMs
            val txId = (host.hashCode() and 0x7FFF) xor 0x1337
            val query = NetBiosNodeStatusCodec.buildQueryPacket(txId)
            val addr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
            socketBinder.bindUdpSocketForTarget(socket, addr)
            socket.send(DatagramPacket(query, query.size, addr, NetBiosNodeStatusCodec.NETBIOS_NS_PORT))
            val recvBuf = ByteArray(1024)
            val packet = DatagramPacket(recvBuf, recvBuf.size)
            socket.receive(packet)
            NetBiosNodeStatusCodec.parseBestHostname(
                packet.data.copyOf(packet.length),
                expectedTransactionId = txId
            )
        } catch (_: Throwable) {
            null
        } finally {
            activeUdpSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    @Suppress("DEPRECATION")
    suspend fun findActiveLanAndVpnIpv4Sources(): Pair<List<String>, List<String>> = withContext(ioDispatcher) {
        val interfaceIps = LinkedHashSet<String>()
        val routedIps = LinkedHashSet<String>()

        runCatching {
            val cm = appContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                cm.allNetworks.forEach { network ->
                    val caps = cm.getNetworkCapabilities(network) ?: return@forEach
                    val isRelevant = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    if (!isRelevant) return@forEach
                    val lp = cm.getLinkProperties(network) ?: return@forEach
                    lp.linkAddresses.forEach { la ->
                        val addr = la.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                            val ip = addr.hostAddress ?: return@forEach
                            if (SmartEndpointNormalizer.isPrivateOrLocalHost(ip)) {
                                interfaceIps += ip
                            }
                        }
                    }
                    lp.routes.forEach { route ->
                        val dest = route.destination
                        val addr = dest.address
                        val prefixLen = dest.prefixLength
                        if (addr is Inet4Address &&
                            !addr.isLoopbackAddress &&
                            !addr.isLinkLocalAddress &&
                            prefixLen in 22..32
                        ) {
                            val ip = addr.hostAddress ?: return@forEach
                            if (SmartEndpointNormalizer.isPrivateOrLocalHost(ip)) {
                                routedIps += ip
                            }
                        }
                    }
                }
            }
        }

        // Supplement with NetworkInterface enumeration (includes tun*/wg*/ppp*/wlan*/eth* on VPNs)
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (SmartEndpointNormalizer.isPrivateOrLocalHost(ip)) {
                            interfaceIps += ip
                        }
                    }
                }
            }
        }

        val orderedIfaces = interfaceIps.sortedWith(
            compareBy(
                {
                    when {
                        it.startsWith("192.168.") -> 0
                        it.startsWith("10.") -> 1
                        else -> 2
                    }
                },
                { it }
            )
        )
        orderedIfaces to routedIps.toList()
    }

    suspend fun findLocalIpv4Address(): String? =
        findActiveLanAndVpnIpv4Sources().first.firstOrNull()

    companion object {
        const val DEFAULT_TCP_TIMEOUT_MS = 350
        const val DEFAULT_MAX_CONCURRENT_PROBES = 32
    }
}
