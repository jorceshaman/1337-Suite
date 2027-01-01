package com.danielsapps.suite1337.core.sync.p2p

import android.content.Context
import android.os.Build
import android.os.Environment
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.security.SecretVault
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class P2pListenerUiState(
    val isRunning: Boolean = false,
    val hostIpv4: String = "",
    val port: Int = P2pPairedPeer.DEFAULT_P2P_PORT,
    val sharedRootPath: String = "",
    val deviceName: String = "",
    val fingerprintSha256Hex: String = "",
    val pairingUri: String = "",
    val errorMessage: String? = null
)

/**
 * Coordinates the local mutual-TLS P2P Folder Sync listener and keeps paired `p2p:*`
 * [P2pSyncStorageProvider] instances synchronized inside [SyncStorageProviderRegistry].
 */
class P2pSyncController(
    private val context: Context,
    val peerRepository: P2pPeerRepository,
    private val secretVault: SecretVault,
    private val providerRegistry: SyncStorageProviderRegistry
) {
    private val mutex = Mutex()
    private var server: P2pSyncProtocolServer? = null
    private var cachedIdentity: P2pDeviceIdentity? = null
    private val registeredIds = HashSet<String>()

    private val _listenerState = MutableStateFlow(P2pListenerUiState())
    val listenerState: StateFlow<P2pListenerUiState> = _listenerState.asStateFlow()

    suspend fun ensureIdentity(): P2pDeviceIdentity = mutex.withLock {
        cachedIdentity?.let { return@withLock it }
        val deviceId = peerRepository.getOrCreateLocalDeviceId()
        val deviceName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "1337Suite-Android"
        val id = P2pIdentityAndTlsFactory.loadOrCreatePersistentIdentity(
            noBackupDir = context.noBackupFilesDir,
            secretVault = secretVault,
            deviceId = deviceId,
            deviceName = deviceName
        )
        cachedIdentity = id
        val lanIp = LanNetworkInspector.discoverLanInterfaces().firstOrNull()?.ipv4Address.orEmpty()
        val defaultRoot = defaultSharedRoot().absolutePath
        _listenerState.update {
            it.copy(
                deviceName = id.deviceName,
                fingerprintSha256Hex = id.certSha256Hex,
                sharedRootPath = it.sharedRootPath.ifBlank { defaultRoot },
                hostIpv4 = lanIp,
                pairingUri = if (lanIp.isNotBlank()) {
                    P2pPairingPayload(id.deviceId, id.deviceName, lanIp, it.port, id.certSha256Hex, File(defaultRoot).name).toPairingUri()
                } else it.pairingUri
            )
        }
        id
    }

    suspend fun refreshRegisteredProviders() = withContext(Dispatchers.IO) {
        val peers = peerRepository.loadPeers()
        val keep = peers.mapTo(HashSet()) { it.providerId }
        synchronized(registeredIds) {
            registeredIds.filter { it !in keep }.forEach { oldId ->
                providerRegistry.unregister(oldId)
            }
            registeredIds.retainAll(keep)
            peers.forEach { peer ->
                providerRegistry.register(
                    P2pSyncStorageProvider(
                        peer = peer,
                        localIdentityProvider = { ensureIdentity() }
                    )
                )
                registeredIds.add(peer.providerId)
            }
        }
    }

    suspend fun startListener(
        sharedRootPath: String? = null,
        port: Int = P2pPairedPeer.DEFAULT_P2P_PORT,
        readOnly: Boolean = false
    ): Result<P2pListenerUiState> = withContext(Dispatchers.IO) {
        runCatching {
            if (!LocalNetworkPermissionCoordinator.isGranted(context)) {
                throw IllegalStateException("Local network permission required.")
            }
            val iface = LanNetworkInspector.discoverLanInterfaces().firstOrNull()
                ?: throw IllegalStateException("Connect to Wi-Fi or Ethernet first.")
            val identity = ensureIdentity()
            peerRepository.loadPeers()
            val rootDir = sharedRootPath?.takeIf { it.isNotBlank() }?.let(::File) ?: defaultSharedRoot()
            val hostFs = ScopedHostFileSystem(
                rootDirectory = rootDir,
                readOnly = readOnly,
                disallowedPrivateRoots = listOfNotNull(
                    context.filesDir, context.cacheDir, context.noBackupFilesDir, context.dataDir
                ),
                protectedFolderPaths = emptySet()
            )
            stopListener()
            val srv = P2pSyncProtocolServer(
                bindAddress = iface.address,
                port = port,
                identity = identity,
                allowedPeerFingerprints = { peerRepository.allowedFingerprintsSnapshot() },
                hostFs = hostFs,
                allowLoopbackForTesting = false
            )
            srv.start()
            server = srv
            val payload = P2pPairingPayload(
                peerId = identity.deviceId,
                deviceName = identity.deviceName,
                host = iface.ipv4Address,
                port = srv.boundPort,
                certSha256Hex = identity.certSha256Hex,
                sharedRootLabel = rootDir.name.ifBlank { "Shared" }
            )
            val next = P2pListenerUiState(
                isRunning = true,
                hostIpv4 = iface.ipv4Address,
                port = srv.boundPort,
                sharedRootPath = rootDir.absolutePath,
                deviceName = identity.deviceName,
                fingerprintSha256Hex = identity.certSha256Hex,
                pairingUri = payload.toPairingUri()
            )
            _listenerState.value = next
            next
        }.onFailure { err ->
            _listenerState.update { it.copy(isRunning = false, errorMessage = err.message) }
        }
    }

    fun stopListener() {
        val active = server
        server = null
        runCatching { active?.stop() }
        _listenerState.update { it.copy(isRunning = false) }
    }

    fun onFolderSyncVisibilityChanged(visible: Boolean) {
        if (!visible) {
            stopListener()
            synchronized(registeredIds) {
                registeredIds.forEach { providerRegistry.unregister(it) }
                registeredIds.clear()
            }
        }
    }

    private fun defaultSharedRoot(): File =
        runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
            ?.takeIf { it.exists() && it.isDirectory }
            ?: Environment.getExternalStorageDirectory()
}
