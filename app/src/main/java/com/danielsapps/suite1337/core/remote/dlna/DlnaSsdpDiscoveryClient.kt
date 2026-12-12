package com.danielsapps.suite1337.core.remote.dlna

import android.content.Context
import android.net.wifi.WifiManager
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure-Kotlin SSDP (`239.255.255.250:1900`, `MediaRenderer:1`) discovery client.
 * Sockets and `WifiManager.MulticastLock` are opened **strictly** during an active discovery call
 * (while the Cast sheet is open) and closed deterministically in `finally {}`.
 */
class DlnaSsdpDiscoveryClient(
    private val context: Context? = null,
    private val allowLoopbackForTesting: Boolean = false,
    private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
) {

    suspend fun discoverRenderers(
        timeoutMs: Long = 3_500L,
        onDeviceFound: (DlnaRendererDevice) -> Unit = {}
    ): List<DlnaRendererDevice> = withContext(Dispatchers.IO) {
        if (!allowLoopbackForTesting && context != null && !LocalNetworkPermissionCoordinator.isGranted(context)) {
            return@withContext emptyList()
        }
        val seenLocations = ConcurrentHashMap.newKeySet<String>()
        val discovered = LinkedHashMap<String, DlnaRendererDevice>()
        val wifiManager = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = runCatching {
            wifiManager?.createMulticastLock("suite1337_dlna_ssdp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        var socket: DatagramSocket? = null
        try {
            val s = DatagramSocket()
            s.broadcast = true
            s.soTimeout = 450
            socket = s

            val groupAddr = InetAddress.getByName(SSDP_MULTICAST_ADDR)
            if (!allowLoopbackForTesting) {
                runCatching { socketBinder.bindUdpSocketForTarget(s, groupAddr) }
            }
            SEARCH_TARGETS.forEach { target ->
                val payload = buildMSearchPacket(target, mxSeconds = 2).toByteArray(StandardCharsets.US_ASCII)
                val packet = DatagramPacket(payload, payload.size, groupAddr, SSDP_PORT)
                runCatching { s.send(packet) }
            }

            val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(800L, 10_000L)
            val rxBuf = ByteArray(4096)
            while (currentCoroutineContext().isActive && System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(rxBuf, rxBuf.size)
                try {
                    s.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: IOException) {
                    break
                }
                val peerIp = packet.address ?: continue
                if (!LanNetworkInspector.isAllowedPeerAddress(peerIp, allowLoopbackForTesting)) {
                    continue
                }
                val raw = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                val headers = DlnaSoapCodec.parseSsdpHeaders(raw)
                val location = headers["location"] ?: continue
                if (!seenLocations.add(location)) continue
                if (!isAllowedLanLocation(location)) continue
                val device = runCatching { fetchAndParseDevice(location) }.getOrNull() ?: continue
                if (discovered.putIfAbsent(device.udn, device) == null) {
                    onDeviceFound(device)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            runCatching { socket?.close() }
            runCatching {
                if (multicastLock?.isHeld == true) {
                    multicastLock.release()
                }
            }
        }
        discovered.values.toList()
    }

    private fun isAllowedLanLocation(locationUrl: String): Boolean {
        val uri = runCatching { URI(locationUrl) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
        return runCatching {
            val addr = InetAddress.getByName(host)
            LanNetworkInspector.isAllowedPeerAddress(addr, allowLoopbackForTesting)
        }.getOrDefault(false)
    }

    private fun fetchAndParseDevice(locationUrl: String): DlnaRendererDevice? {
        val targetUrl = URL(locationUrl)
        val conn = (if (allowLoopbackForTesting) {
            targetUrl.openConnection() as HttpURLConnection
        } else {
            socketBinder.openHttpConnection(targetUrl, tier = 1, preferOnLinkWifiBypass = true)
        }).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 2_500
            readTimeout = 3_000
            setRequestProperty("Accept", "text/xml, application/xml, */*")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) return null
            val xml = conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val buf = CharArray(64 * 1024)
                val read = reader.read(buf)
                if (read > 0) String(buf, 0, read) else ""
            }
            DlnaSoapCodec.parseDeviceDescription(locationUrl, xml)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    companion object {
        const val SSDP_MULTICAST_ADDR = "239.255.255.250"
        const val SSDP_PORT = 1900
        private val SEARCH_TARGETS = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1"
        )

        fun buildMSearchPacket(searchTarget: String, mxSeconds: Int = 2): String =
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $SSDP_MULTICAST_ADDR:$SSDP_PORT\r\n" +
                "MAN: \"ssdp:discover\"\r\n" +
                "MX: ${mxSeconds.coerceIn(1, 5)}\r\n" +
                "ST: $searchTarget\r\n" +
                "USER-AGENT: Android/1337Suite UPnP/1.0\r\n" +
                "\r\n"
    }
}

/**
 * Pure-Kotlin HTTP SOAP 1.1 client for `AVTransport:1` and `RenderingControl:1` commands against
 * LAN UPnP renderers.
 */
class DlnaSoapClient(
    private val allowLoopbackForTesting: Boolean = false,
    private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
) {

    suspend fun setAvTransportUri(
        device: DlnaRendererDevice,
        mediaUrl: String,
        didlLiteXml: String
    ) {
        execute(device.avTransportControlUrl, DlnaSoapCodec.buildSetAvTransportUri(mediaUrl, didlLiteXml))
    }

    suspend fun play(device: DlnaRendererDevice) {
        execute(device.avTransportControlUrl, DlnaSoapCodec.buildPlay())
    }

    suspend fun pause(device: DlnaRendererDevice) {
        execute(device.avTransportControlUrl, DlnaSoapCodec.buildPause())
    }

    suspend fun stop(device: DlnaRendererDevice) {
        execute(device.avTransportControlUrl, DlnaSoapCodec.buildStop())
    }

    suspend fun seek(device: DlnaRendererDevice, positionMs: Long) {
        execute(device.avTransportControlUrl, DlnaSoapCodec.buildSeek(positionMs))
    }

    suspend fun getPositionInfo(device: DlnaRendererDevice): DlnaPositionInfo {
        val xml = execute(device.avTransportControlUrl, DlnaSoapCodec.buildGetPositionInfo())
        return DlnaSoapCodec.parsePositionInfo(xml)
    }

    suspend fun getTransportState(device: DlnaRendererDevice): DlnaTransportState {
        val xml = execute(device.avTransportControlUrl, DlnaSoapCodec.buildGetTransportInfo())
        return DlnaSoapCodec.parseTransportState(xml)
    }

    suspend fun setVolume(device: DlnaRendererDevice, volumePercent: Int) {
        val ctrl = device.renderingControlUrl ?: return
        execute(ctrl, DlnaSoapCodec.buildSetVolume(volumePercent))
    }

    suspend fun getVolume(device: DlnaRendererDevice): Int? {
        val ctrl = device.renderingControlUrl ?: return null
        val xml = execute(ctrl, DlnaSoapCodec.buildGetVolume())
        return DlnaSoapCodec.parseVolume(xml)
    }

    private suspend fun execute(controlUrl: String, request: DlnaSoapRequest): String =
        withContext(Dispatchers.IO) {
            val uri = URI(controlUrl)
            val host = uri.host ?: throw IOException("DLNA control URL missing host.")
            val addr = InetAddress.getByName(host)
            if (!LanNetworkInspector.isAllowedPeerAddress(addr, allowLoopbackForTesting)) {
                throw SecurityException("Refusing DLNA SOAP command to non-LAN address.")
            }
            val targetUrl = URL(controlUrl)
            val conn = (if (allowLoopbackForTesting) {
                targetUrl.openConnection() as HttpURLConnection
            } else {
                socketBinder.openHttpConnection(targetUrl, tier = 1, preferOnLinkWifiBypass = true)
            }).apply {
                requestMethod = "POST"
                doOutput = true
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                setRequestProperty("SOAPACTION", request.soapActionHeader)
                setRequestProperty("Connection", "close")
            }
            try {
                val payload = request.xmlBody.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    val fault = DlnaSoapCodec.parseSoapFault(body)
                    throw IOException(fault ?: "DLNA renderer returned HTTP $code")
                }
                body
            } finally {
                runCatching { conn.disconnect() }
            }
        }
}
