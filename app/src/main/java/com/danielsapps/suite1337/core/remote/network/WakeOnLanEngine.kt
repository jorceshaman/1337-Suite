package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class WolSendOutcome(
    val macNormalized: String,
    val broadcastAddress: String,
    val portsSent: List<Int>,
    val packetSizeBytes: Int
)

data class WolWakeOutcome(
    val packetSent: Boolean,
    val becameReachable: Boolean,
    val elapsedMs: Long,
    val broadcastUsed: String,
    val errorMessage: String? = null
)

/**
 * Pure-Kotlin Wake-on-LAN (AMD Magic Packet) builder, MAC parser, subnet broadcast resolver,
 * and `ACCESS_LOCAL_NETWORK`-gated UDP broadcaster targeting ports `9` and `7`.
 */
object WakeOnLanEngine {

    const val MAGIC_PACKET_BYTES: Int = 102
    const val MAC_ADDRESS_BYTES: Int = 6
    const val MAC_REPETITIONS: Int = 16
    const val DEFAULT_PORT_PRIMARY: Int = 9
    const val DEFAULT_PORT_SECONDARY: Int = 7
    const val GLOBAL_BROADCAST_IPV4: String = "255.255.255.255"

    private val MAC_HEX_REGEX = Regex("^[0-9A-Fa-f]{12}$")

    /**
     * Parses a 6-byte Ethernet MAC address from `:`, `-`, `.` (Cisco), or bare 12-hex formats.
     * Returns `null` when malformed.
     */
    fun parseMacAddress(raw: String?): ByteArray? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .replace(":", "")
            .replace("-", "")
            .replace(".", "")
            .replace(" ", "")
        if (!MAC_HEX_REGEX.matches(cleaned)) return null
        val out = ByteArray(MAC_ADDRESS_BYTES)
        for (i in 0 until MAC_ADDRESS_BYTES) {
            val pair = cleaned.substring(i * 2, i * 2 + 2)
            out[i] = pair.toInt(16).toByte()
        }
        return out
    }

    fun isValidMacAddress(raw: String?): Boolean = parseMacAddress(raw) != null

    fun normalizeMacOrEmpty(raw: String?): String =
        parseMacAddress(raw)?.let(::formatMacAddress).orEmpty()

    fun formatMacAddress(bytes: ByteArray): String {
        require(bytes.size == MAC_ADDRESS_BYTES) { "MAC address must be $MAC_ADDRESS_BYTES bytes" }
        return bytes.joinToString(":") { b ->
            String.format(Locale.US, "%02X", b.toInt() and 0xFF)
        }
    }

    /**
     * Builds the exact 102-byte Magic Packet: `6 × 0xFF` followed by `16 × macBytes`.
     */
    fun buildMagicPacket(macBytes: ByteArray): ByteArray {
        require(macBytes.size == MAC_ADDRESS_BYTES) {
            "MAC address must be exactly $MAC_ADDRESS_BYTES bytes, got ${macBytes.size}"
        }
        val packet = ByteArray(MAGIC_PACKET_BYTES)
        for (i in 0 until 6) {
            packet[i] = 0xFF.toByte()
        }
        var offset = 6
        repeat(MAC_REPETITIONS) {
            System.arraycopy(macBytes, 0, packet, offset, MAC_ADDRESS_BYTES)
            offset += MAC_ADDRESS_BYTES
        }
        return packet
    }

    fun deriveIpv4DirectedBroadcast(ipv4: Inet4Address, prefixLength: Int = 24): InetAddress {
        val bytes = ipv4.address.copyOf()
        val prefix = prefixLength.coerceIn(0, 32)
        val fullBytes = prefix / 8
        val remBits = prefix % 8
        for (i in fullBytes until 4) {
            if (i == fullBytes && remBits > 0) {
                val hostMask = (0xFF ushr remBits) and 0xFF
                bytes[i] = (bytes[i].toInt() or hostMask).toByte()
            } else {
                bytes[i] = 0xFF.toByte()
            }
        }
        return InetAddress.getByAddress(bytes)
    }

    fun resolveBroadcastAddress(
        configuredBroadcast: String? = null,
        tier1LocalUrl: String? = null,
        binder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
    ): InetAddress {
        val explicit = configuredBroadcast?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            val parsed = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(explicit)
            if (parsed is Inet4Address) return parsed
        }
        if (!tier1LocalUrl.isNullOrBlank()) {
            val cleanHost = SmbUriAndHostResolver.extractCleanHost(tier1LocalUrl)
            val parsedHost = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(cleanHost)
            if (parsedHost is Inet4Address && LocalNetworkPermissionCoordinator.isNonLoopbackLanAddress(parsedHost)) {
                val matchedSubnetPrefix = binder.currentNetworks()
                    .firstOrNull { it.isNonVpnLan && it.isOnLink(parsedHost) }
                    ?.linkSubnets
                    ?.firstOrNull { it.addressBytes.size == 4 && it.matches(parsedHost) }
                    ?.prefixLength ?: 24
                return deriveIpv4DirectedBroadcast(parsedHost, matchedSubnetPrefix)
            }
        }
        val lanPair = binder.currentNetworks()
            .firstOrNull { it.isNonVpnLan }
            ?.firstIpv4AndPrefix()
        if (lanPair != null) {
            val localIp = SmbNetBiosHostResolver.parseNumericInetAddressOrNull(lanPair.first) as? Inet4Address
            if (localIp != null) {
                return deriveIpv4DirectedBroadcast(localIp, lanPair.second)
            }
        }
        return InetAddress.getByName(GLOBAL_BROADCAST_IPV4)
    }

    suspend fun sendMagicPacket(
        macAddress: String,
        broadcastAddress: String? = null,
        tier1LocalUrl: String? = null,
        ports: IntArray = intArrayOf(DEFAULT_PORT_PRIMARY, DEFAULT_PORT_SECONDARY),
        binder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default,
        permissionChecker: (() -> Unit)? = null
    ): Result<WolSendOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val macBytes = parseMacAddress(macAddress)
                ?: throw IllegalArgumentException("Invalid MAC address: $macAddress")
            val packetBytes = buildMagicPacket(macBytes)
            val targetInet = resolveBroadcastAddress(
                configuredBroadcast = broadcastAddress,
                tier1LocalUrl = tier1LocalUrl,
                binder = binder
            )
            if (permissionChecker != null) {
                permissionChecker()
            } else {
                LocalNetworkPermissionCoordinator.ensureLanPermissionOrThrow(targetInet)
            }

            val sentPorts = ArrayList<Int>(ports.size)
            DatagramSocket().use { socket ->
                socket.broadcast = true
                runCatching { binder.bindUdpSocketForTarget(socket, targetInet) }
                for (port in ports) {
                    if (port !in 1..65535) continue
                    val packet = DatagramPacket(packetBytes, packetBytes.size, targetInet, port)
                    socket.send(packet)
                    sentPorts += port
                }
            }
            if (sentPorts.isEmpty()) {
                throw IOException("No valid UDP ports provided for Wake-on-LAN.")
            }
            WolSendOutcome(
                macNormalized = formatMacAddress(macBytes),
                broadcastAddress = targetInet.hostAddress ?: GLOBAL_BROADCAST_IPV4,
                portsSent = sentPorts,
                packetSizeBytes = packetBytes.size
            )
        }
    }
}
