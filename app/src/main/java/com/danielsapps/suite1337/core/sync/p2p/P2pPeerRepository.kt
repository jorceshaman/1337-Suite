package com.danielsapps.suite1337.core.sync.p2p

import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class P2pPairedPeer(
    val peerId: String,
    val deviceName: String,
    val host: String,
    val port: Int = DEFAULT_P2P_PORT,
    val certSha256Hex: String,
    val sharedRootLabel: String = "Shared",
    val addedAtMs: Long = System.currentTimeMillis(),
    val lastSeenMs: Long = 0L
) {
    val providerId: String get() = "p2p:$peerId"

    companion object {
        const val DEFAULT_P2P_PORT: Int = 8447
    }
}

/**
 * Pure-Kotlin JSON store for paired mutual-TLS P2P folder-sync peers (included in `.1337backup` v2).
 */
class P2pPeerRepository(
    private val peersFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private val _peersFlow = MutableStateFlow<List<P2pPairedPeer>>(emptyList())
    val peersFlow: StateFlow<List<P2pPairedPeer>> = _peersFlow.asStateFlow()

    @Volatile
    private var cachedDeviceId: String? = null

    suspend fun getOrCreateLocalDeviceId(): String = withContext(Dispatchers.IO) {
        cachedDeviceId?.let { return@withContext it }
        mutex.withLock {
            val (id, peers) = readStateLocked()
            val resolved = id.ifBlank { "dev_${UUID.randomUUID().toString().replace("-", "").take(12)}" }
            if (resolved != id) writeStateLocked(resolved, peers)
            cachedDeviceId = resolved
            _peersFlow.value = peers
            resolved
        }
    }

    suspend fun loadPeers(): List<P2pPairedPeer> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (id, peers) = readStateLocked()
            if (id.isNotBlank()) cachedDeviceId = id
            _peersFlow.value = peers
            peers
        }
    }

    fun allowedFingerprintsSnapshot(): Set<String> =
        _peersFlow.value.mapNotNullTo(HashSet()) { P2pCertificatePinning.normalizeSha256HexOrNull(it.certSha256Hex) }

    suspend fun upsertPeer(peer: P2pPairedPeer): P2pPairedPeer = withContext(Dispatchers.IO) {
        val normFp = P2pCertificatePinning.normalizeSha256HexOrNull(peer.certSha256Hex)
            ?: throw IllegalArgumentException("Invalid SHA-256 certificate fingerprint.")
        mutex.withLock {
            val (id, current) = readStateLocked()
            val clean = peer.copy(
                deviceName = peer.deviceName.trim().ifBlank { peer.host },
                host = peer.host.trim(),
                port = peer.port.coerceIn(1, 65535),
                certSha256Hex = normFp,
                addedAtMs = if (peer.addedAtMs > 0L) peer.addedAtMs else clockMs()
            )
            val next = (listOf(clean) + current.filterNot { it.peerId == clean.peerId })
            writeStateLocked(id, next)
            _peersFlow.value = next
            clean
        }
    }

    suspend fun removePeer(peerId: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (id, current) = readStateLocked()
            val next = current.filterNot { it.peerId == peerId }
            writeStateLocked(id, next)
            _peersFlow.value = next
        }
    }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            val (id, peers) = readStateLocked()
            encodeState(id, peers)
        }
    }

    suspend fun importBackupJson(rawJson: String, merge: Boolean): Int = withContext(Dispatchers.IO) {
        if (rawJson.isBlank()) return@withContext 0
        val (_, incoming) = decodeState(rawJson)
        if (incoming.isEmpty()) return@withContext 0
        mutex.withLock {
            val (localId, existing) = readStateLocked()
            val next = if (merge) {
                val map = LinkedHashMap<String, P2pPairedPeer>()
                existing.forEach { map[it.peerId] = it }
                incoming.forEach { map[it.peerId] = it }
                map.values.toList()
            } else {
                incoming
            }
            writeStateLocked(localId, next)
            _peersFlow.value = next
        }
        incoming.size
    }

    private fun readStateLocked(): Pair<String, List<P2pPairedPeer>> {
        if (!peersFile.isFile) return "" to emptyList()
        val raw = runCatching { peersFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return "" to emptyList()
        return decodeState(raw)
    }

    private fun writeStateLocked(deviceId: String, peers: List<P2pPairedPeer>) {
        peersFile.parentFile?.mkdirs()
        val tmp = File(peersFile.parentFile, "${peersFile.name}.1337part")
        tmp.writeText(encodeState(deviceId, peers), StandardCharsets.UTF_8)
        Files.move(tmp.toPath(), peersFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        fun encodeState(deviceId: String, peers: List<P2pPairedPeer>): String = ImmichJson.stringify(
            ImmichJson.obj(
                "localDeviceId" to deviceId,
                "peers" to ImmichJson.arr(peers.map { p ->
                    ImmichJson.obj(
                        "peerId" to p.peerId,
                        "deviceName" to p.deviceName,
                        "host" to p.host,
                        "port" to p.port,
                        "certSha256Hex" to p.certSha256Hex,
                        "sharedRootLabel" to p.sharedRootLabel,
                        "addedAtMs" to p.addedAtMs,
                        "lastSeenMs" to p.lastSeenMs
                    )
                })
            )
        )

        fun decodeState(raw: String): Pair<String, List<P2pPairedPeer>> {
            val root = ImmichJson.parseObjectOrNull(raw) ?: return "" to emptyList()
            val devId = root.string("localDeviceId").orEmpty()
            val peers = root.array("peers")?.objects()?.mapNotNull { o ->
                val id = o.nonBlankString("peerId") ?: return@mapNotNull null
                val host = o.nonBlankString("host") ?: return@mapNotNull null
                val fp = P2pCertificatePinning.normalizeSha256HexOrNull(o.string("certSha256Hex")) ?: return@mapNotNull null
                P2pPairedPeer(
                    peerId = id,
                    deviceName = o.nonBlankString("deviceName") ?: host,
                    host = host,
                    port = (o.int("port") ?: P2pPairedPeer.DEFAULT_P2P_PORT).coerceIn(1, 65535),
                    certSha256Hex = fp,
                    sharedRootLabel = o.nonBlankString("sharedRootLabel") ?: "Shared",
                    addedAtMs = o.long("addedAtMs") ?: 0L,
                    lastSeenMs = o.long("lastSeenMs") ?: 0L
                )
            }.orEmpty()
            return devId to peers
        }
    }
}
