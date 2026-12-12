package com.danielsapps.suite1337.core.remote.localsend

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.nio.charset.StandardCharsets

/**
 * Ephemeral LocalSend v2.1 LAN discovery combining `NsdManager` (`_localsend._tcp.`) with
 * UDP multicast fallback (`224.0.0.167:53317`). Acquires `MulticastLock` strictly while active
 * and releases every socket, listener, and lock deterministically inside [stop].
 */
class LocalSendDiscoveryManager(
    private val context: Context,
    private val transferClient: LocalSendTransferClient,
    private val onPeerDiscovered: (LocalSendPeer) -> Unit,
    private val allowLoopbackForTesting: Boolean = false
) {
    private val nsdManager: NsdManager? = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager: WifiManager? =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var scope: CoroutineScope? = null
    private var multicastSocket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listenJob: Job? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var activeLocalFingerprint: String = ""

    @Volatile
    var isActive: Boolean = false
        private set

    @Synchronized
    fun start(
        localDto: LocalSendRegisterDto,
        registerAsReceiver: Boolean
    ) {
        if (isActive) {
            scope?.launch { sendMulticastAnnouncement(localDto.toMulticastDto(announce = registerAsReceiver)) }
            return
        }
        isActive = true
        activeLocalFingerprint = LocalSendFingerprintFormatter.normalizeHex64(localDto.fingerprint)
        val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = newScope

        acquireMulticastLock()
        if (registerAsReceiver) {
            registerNsdService(localDto)
        }
        startNsdDiscovery()
        startUdpMulticastListener(localDto)
        newScope.launch {
            sendMulticastAnnouncement(localDto.toMulticastDto(announce = registerAsReceiver))
        }
    }

    @Synchronized
    fun announceAgain(localDto: LocalSendRegisterDto, announce: Boolean) {
        val currentScope = scope ?: return
        currentScope.launch {
            sendMulticastAnnouncement(localDto.toMulticastDto(announce = announce))
        }
    }

    @Synchronized
    fun stop() {
        isActive = false
        registrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        registrationListener = null

        discoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        discoveryListener = null

        runCatching { listenJob?.cancel() }
        listenJob = null

        runCatching { multicastSocket?.close() }
        multicastSocket = null

        releaseMulticastLock()

        runCatching { scope?.cancel() }
        scope = null
    }

    private fun acquireMulticastLock() {
        runCatching {
            val lock = multicastLock ?: wifiManager?.createMulticastLock("suite1337_localsend")?.apply {
                setReferenceCounted(false)
                multicastLock = this
            }
            if (lock != null && !lock.isHeld) {
                lock.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            val lock = multicastLock
            if (lock != null && lock.isHeld) {
                lock.release()
            }
            multicastLock = null
        }
    }

    private fun registerNsdService(localDto: LocalSendRegisterDto) {
        val manager = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = localDto.alias.take(48)
            serviceType = LOCALSEND_NSD_SERVICE_TYPE
            port = localDto.port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        registrationListener = listener
        runCatching {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun startNsdDiscovery() {
        val manager = nsdManager ?: return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_localsend._tcp")) return
                runCatching {
                    @Suppress("DEPRECATION")
                    manager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val host = serviceInfo.host ?: return
                            if (!LanNetworkInspector.isAllowedPeerAddress(host, allowLoopbackForTesting)) return
                            val ip = host.hostAddress ?: return
                            val port = serviceInfo.port.takeIf { it in 1..65535 } ?: return
                            scope?.launch {
                                runCatching {
                                    val peer = transferClient.queryPeerInfo(ip, port, preferHttps = true)
                                    if (peer.fingerprint != activeLocalFingerprint) {
                                        onPeerDiscovered(peer)
                                    }
                                }
                            }
                        }
                    })
                }
            }
            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(LOCALSEND_NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun startUdpMulticastListener(localDto: LocalSendRegisterDto) {
        val activeScope = scope ?: return
        listenJob = activeScope.launch {
            val socket = try {
                MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(LOCALSEND_DEFAULT_PORT))
                    val group = InetAddress.getByName(LOCALSEND_MULTICAST_GROUP)
                    runCatching { joinGroup(group) }
                }
            } catch (_: Throwable) {
                // Port may be in use by another app; fall back to ephemeral send-only socket
                runCatching { MulticastSocket() }.getOrNull() ?: return@launch
            }
            multicastSocket = socket

            val buffer = ByteArray(4096)
            while (isActive && !socket.isClosed) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: Throwable) {
                    if (!isActive || socket.isClosed) break else continue
                }
                val senderAddr = packet.address ?: continue
                if (!LanNetworkInspector.isAllowedPeerAddress(senderAddr, allowLoopbackForTesting)) continue
                val senderIp = senderAddr.hostAddress ?: continue
                val json = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                val dto = LocalSendMulticastDto.fromJsonString(json) ?: continue
                if (dto.fingerprint == activeLocalFingerprint) continue

                val peer = LocalSendPeer(
                    id = dto.fingerprint,
                    alias = dto.alias,
                    deviceModel = dto.deviceModel,
                    ipAddress = senderIp,
                    port = dto.port,
                    protocol = dto.protocol,
                    fingerprint = dto.fingerprint,
                    verifiedTls = false
                )
                onPeerDiscovered(peer)

                if (dto.announce) {
                    activeScope.launch {
                        runCatching {
                            transferClient.sendRegister(
                                targetIp = senderIp,
                                targetPort = dto.port,
                                protocol = dto.protocol,
                                localDto = localDto
                            )
                        }
                    }
                }
            }
        }
    }

    private fun sendMulticastAnnouncement(dto: LocalSendMulticastDto) {
        val bytes = dto.toJsonString().toByteArray(StandardCharsets.UTF_8)
        val group = runCatching { InetAddress.getByName(LOCALSEND_MULTICAST_GROUP) }.getOrNull() ?: return
        val packet = DatagramPacket(bytes, bytes.size, group, LOCALSEND_DEFAULT_PORT)
        runCatching {
            val sendSocket = multicastSocket ?: MulticastSocket().also { temp ->
                try {
                    temp.timeToLive = 2
                    temp.send(packet)
                } finally {
                    runCatching { temp.close() }
                }
                return
            }
            sendSocket.timeToLive = 2
            sendSocket.send(packet)
        }
    }

    private fun LocalSendRegisterDto.toMulticastDto(announce: Boolean): LocalSendMulticastDto =
        LocalSendMulticastDto(
            alias = alias,
            version = version,
            deviceModel = deviceModel,
            deviceType = deviceType,
            fingerprint = fingerprint,
            port = port,
            protocol = protocol,
            download = download,
            announce = announce
        )
}
