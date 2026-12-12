package com.danielsapps.suite1337.core.remote.localsend

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.util.UUID

data class LocalSendUiState(
    val isReceiving: Boolean = false,
    val boundPort: Int = LOCALSEND_DEFAULT_PORT,
    val deviceAlias: String = "1337 Suite",
    val requirePin: Boolean = false,
    val pinCode: String = "",
    val idleTimeoutMinutes: Int = 10,
    val fingerprintColonHex: String = "",
    val shortVerifyCode: String = "",
    val isScanning: Boolean = false,
    val nearbyPeers: List<LocalSendPeer> = emptyList(),
    val pendingIncomingPrompt: IncomingLocalSendPrompt? = null,
    val pendingPinChallenge: LocalSendPinChallenge? = null,
    val transferState: LocalSendTransferState = LocalSendTransferState.Idle
)

/**
 * Ephemeral LocalSend v2.1 coordinator. Starts **zero** sockets, listeners, or multicast locks
 * at cold start; activates strictly while sending or when **Receive Mode** is toggled on, and
 * auto-stops after the configured idle window or when [stopAll] is invoked.
 */
class LocalSendController(
    private val context: Context,
    private val exportDestinationManager: ExportDestinationManager,
    private val allowLoopbackForTesting: Boolean = false,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transferClient = LocalSendTransferClient()
    private val defaultAlias = Build.MODEL?.takeIf { it.isNotBlank() } ?: "1337 Suite"

    private val _uiState = MutableStateFlow(LocalSendUiState(deviceAlias = defaultAlias))
    val uiState: StateFlow<LocalSendUiState> = _uiState.asStateFlow()

    private val incomingFileSink = IncomingLocalSendFileSink { fileDto, sanitizedName, input, expectedBytes, onBytesRead ->
        val tempDir = File(context.cacheDir, "localsend_incoming").apply { mkdirs() }
        val tempFile = File(tempDir, ResumableTransferLedger.hiddenPartFileName("${UUID.randomUUID()}_$sanitizedName"))
        val transferId = "localsend:${UUID.randomUUID()}"
        unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
            explicitTransferId = transferId,
            batchId = "localsend",
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.LAN_SHARE,
            protocolLabel = "LocalSend",
            title = sanitizedName,
            sourceUri = "localsend://incoming",
            destParentUri = tempDir.absolutePath,
            destDisplayName = sanitizedName,
            partUriOrToken = tempFile.absolutePath,
            totalBytes = expectedBytes.coerceAtLeast(0L)
        )
        unifiedTransferRegistry?.ledger?.markActive(transferId, routeTierLabel = "Tier 1 LAN")
        var copied = 0L
        try {
            FileOutputStream(tempFile).use { out ->
                val buf = ByteArray(LocalSendEmbeddedServer.IO_BUFFER_BYTES)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    copied += n.toLong()
                    if (expectedBytes > 0L && copied > expectedBytes) {
                        throw SecurityException("Incoming file exceeded declared byte size.")
                    }
                    out.write(buf, 0, n)
                    unifiedTransferRegistry?.updateLiveProgress(transferId, copied, expectedBytes, routeTierLabel = "Tier 1 LAN", state = ResumableTransferState.ACTIVE)
                    onBytesRead(copied)
                }
                out.flush()
            }
            val ext = sanitizedName.substringAfterLast('.', missingDelimiterValue = "bin").lowercase()
            val exported = exportDestinationManager.exportFile(
                sourceFile = tempFile,
                extension = ext,
                mimeType = fileDto.fileType.ifBlank { "application/octet-stream" },
                filenameContext = ExportFilenameContext(
                    originalName = sanitizedName,
                    tool = "localsend"
                ),
                useDirectDisplayName = sanitizedName
            )
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.markCompleted(transferId, copied)
            exported
        } catch (t: Throwable) {
            val permDenied = LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(t)
            unifiedTransferRegistry?.clearLiveProgress(transferId)
            unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(
                transferId, copied, expectedBytes, tempFile.absolutePath,
                newState = if (permDenied) ResumableTransferState.DELAYED else ResumableTransferState.FAILED,
                delayReason = if (permDenied) TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED else TransferDelayReason.CONNECTION_LOST_RETRYING,
                lastError = if (permDenied) context.getString(R.string.error_local_network_permission_required) else t.message
            )
            throw t
        } finally {
            runCatching { tempFile.delete() }
        }
    }

    private var embeddedServer: LocalSendEmbeddedServer? = null
    private var discoveryManager: LocalSendDiscoveryManager? = null
    private var pendingPromptDecision: CompletableDeferred<Boolean>? = null
    private var idleAutoStopJob: Job? = null
    private var activeSendJob: Job? = null
    private var ephemeralClientFingerprint: String = ""

    fun setDeviceAlias(alias: String) {
        _uiState.update { it.copy(deviceAlias = alias.take(48)) }
    }

    fun setRequirePin(enabled: Boolean) {
        _uiState.update { it.copy(requirePin = enabled) }
    }

    fun setPinCode(pin: String) {
        _uiState.update { it.copy(pinCode = pin.filter { ch -> !ch.isWhitespace() }.take(12)) }
    }

    fun setIdleTimeoutMinutes(minutes: Int) {
        val clamped = minutes.coerceIn(5, 30)
        _uiState.update { it.copy(idleTimeoutMinutes = clamped) }
        if (_uiState.value.isReceiving) {
            resetIdleAutoStopTimer()
        }
    }

    fun clearTransferStatus() {
        _uiState.update { it.copy(transferState = LocalSendTransferState.Idle) }
    }

    fun dismissPinChallenge() {
        _uiState.update { it.copy(pendingPinChallenge = null) }
    }

    fun setReceiveModeEnabled(enabled: Boolean) {
        if (enabled) startReceiveMode() else stopReceiveMode()
    }

    private fun failFastIfLocalNetworkDenied(): Boolean {
        if (allowLoopbackForTesting || LocalNetworkPermissionCoordinator.isGranted(context)) {
            return false
        }
        _uiState.update {
            it.copy(
                isReceiving = false,
                isScanning = false,
                transferState = LocalSendTransferState.Failed(
                    context.getString(R.string.error_local_network_permission_required)
                )
            )
        }
        return true
    }

    fun startReceiveMode() {
        if (failFastIfLocalNetworkDenied()) return
        scope.launch {
            val lanIp = LanNetworkInspector.discoverLanInterfaces().firstOrNull()?.ipv4Address ?: "127.0.0.1"
            val server = embeddedServer ?: LocalSendEmbeddedServer(
                aliasProvider = { _uiState.value.deviceAlias },
                deviceModel = Build.MODEL,
                expectedPinProvider = {
                    val s = _uiState.value
                    if (s.requirePin && s.pinCode.isNotBlank()) s.pinCode else null
                },
                incomingFileSink = incomingFileSink,
                onPeerRegistered = { peerIp, dto ->
                    upsertPeer(
                        LocalSendPeer(
                            id = dto.fingerprint,
                            alias = dto.alias,
                            deviceModel = dto.deviceModel,
                            ipAddress = peerIp,
                            port = dto.port,
                            protocol = dto.protocol,
                            fingerprint = dto.fingerprint
                        )
                    )
                },
                onPromptIncoming = { prompt ->
                    pendingPromptDecision?.complete(false)
                    val decision = CompletableDeferred<Boolean>()
                    pendingPromptDecision = decision
                    _uiState.update { it.copy(pendingIncomingPrompt = prompt) }
                    try {
                        decision.await()
                    } finally {
                        pendingPromptDecision = null
                        _uiState.update { cur ->
                            if (cur.pendingIncomingPrompt?.sessionId == prompt.sessionId) {
                                cur.copy(pendingIncomingPrompt = null)
                            } else {
                                cur
                            }
                        }
                    }
                },
                onSessionCancelled = { sessionId ->
                    if (_uiState.value.pendingIncomingPrompt?.sessionId == sessionId) {
                        pendingPromptDecision?.complete(false)
                    }
                },
                onTransferProgress = { fileName, percent ->
                    _uiState.update {
                        it.copy(transferState = LocalSendTransferState.Receiving(fileName, percent))
                    }
                },
                onSessionCompleted = { count ->
                    _uiState.update {
                        it.copy(transferState = LocalSendTransferState.Completed(count))
                    }
                },
                onActivity = ::resetIdleAutoStopTimer,
                allowLoopbackForTesting = allowLoopbackForTesting
            ).also { embeddedServer = it }

            val port = runCatching {
                server.start(preferredPort = LOCALSEND_DEFAULT_PORT, useTls = true, lanIpv4 = lanIp)
            }.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        isReceiving = false,
                        transferState = LocalSendTransferState.Failed(err.message ?: "Unable to start receiver")
                    )
                }
                return@launch
            }

            ephemeralClientFingerprint = server.fingerprintHex64
            _uiState.update {
                it.copy(
                    isReceiving = true,
                    boundPort = port,
                    fingerprintColonHex = server.fingerprintColonHex,
                    shortVerifyCode = LocalSendFingerprintFormatter.shortVerifyCode(server.fingerprintHex64),
                    isScanning = true
                )
            }
            ensureDiscoveryManager().start(
                localDto = buildLocalRegisterDto(),
                registerAsReceiver = true
            )
            resetIdleAutoStopTimer()
        }
    }

    fun stopReceiveMode() {
        idleAutoStopJob?.cancel()
        idleAutoStopJob = null
        pendingPromptDecision?.complete(false)
        pendingPromptDecision = null
        embeddedServer?.stop()
        discoveryManager?.stop()
        _uiState.update {
            it.copy(
                isReceiving = false,
                isScanning = false,
                pendingIncomingPrompt = null
            )
        }
    }

    fun startSendDiscovery() {
        if (failFastIfLocalNetworkDenied()) return
        _uiState.update { it.copy(isScanning = true) }
        val localDto = buildLocalRegisterDto()
        ensureDiscoveryManager().start(
            localDto = localDto,
            registerAsReceiver = _uiState.value.isReceiving
        )
    }

    fun stopSendDiscoveryIfIdle() {
        if (!_uiState.value.isReceiving && activeSendJob?.isActive != true) {
            discoveryManager?.stop()
            _uiState.update { it.copy(isScanning = false) }
        }
    }

    fun respondToIncomingPrompt(accept: Boolean) {
        pendingPromptDecision?.complete(accept)
        _uiState.update { it.copy(pendingIncomingPrompt = null) }
        resetIdleAutoStopTimer()
    }

    fun addManualPeer(hostPortRaw: String) {
        val cleaned = hostPortRaw.trim()
        if (cleaned.isEmpty()) return
        if (failFastIfLocalNetworkDenied()) return
        val ip = cleaned.substringBefore(':').trim()
        val port = cleaned.substringAfter(':', LOCALSEND_DEFAULT_PORT.toString()).trim()
            .toIntOrNull()?.takeIf { it in 1..65535 } ?: LOCALSEND_DEFAULT_PORT
        scope.launch {
            val validIp = runCatching {
                val addr = InetAddress.getByName(ip)
                LanNetworkInspector.isAllowedPeerAddress(addr, allowLoopbackForTesting)
            }.getOrDefault(false)
            if (!validIp) {
                _uiState.update {
                    it.copy(transferState = LocalSendTransferState.Failed("Address must be on your local Wi-Fi network."))
                }
                return@launch
            }
            runCatching {
                transferClient.queryPeerInfo(ip, port, preferHttps = true)
            }.onSuccess { peer ->
                upsertPeer(peer)
            }.onFailure { err ->
                _uiState.update {
                    it.copy(transferState = LocalSendTransferState.Failed(err.message ?: "Peer unreachable"))
                }
            }
        }
    }

    fun submitPinChallenge(pin: String) {
        val challenge = _uiState.value.pendingPinChallenge ?: return
        _uiState.update { it.copy(pendingPinChallenge = null) }
        sendUrisToPeer(
            peer = challenge.peer,
            uris = challenge.uris.map(Uri::parse),
            pin = pin
        )
    }

    fun sendUrisToPeer(peer: LocalSendPeer, uris: List<Uri>, pin: String? = null) {
        if (uris.isEmpty()) return
        if (failFastIfLocalNetworkDenied()) return
        activeSendJob?.cancel()
        activeSendJob = scope.launch {
            _uiState.update {
                it.copy(transferState = LocalSendTransferState.WaitingForReceiver(peer.alias))
            }
            val transferId = "localsend_out:${UUID.randomUUID()}"
            var trackedBytes = 0L
            try {
                val payloads = withContext(Dispatchers.IO) {
                    uris.mapIndexed { idx, uri -> resolvePayload(idx, uri) }
                }
                val totalBytes = payloads.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                unifiedTransferRegistry?.ledger?.getOrCreateTransfer(
                    explicitTransferId = transferId,
                    batchId = "localsend",
                    direction = TransferRecordDirection.UPLOAD,
                    mechanism = TransferMechanism.LAN_SHARE,
                    protocolLabel = "LocalSend",
                    title = if (payloads.size == 1) payloads.first().fileName else "${payloads.size} items -> ${peer.alias}",
                    sourceUri = uris.first().toString(),
                    destParentUri = "localsend://${peer.ipAddress}:${peer.port}",
                    destDisplayName = payloads.first().fileName,
                    totalBytes = totalBytes,
                    routeTierLabel = "Tier 1 LAN"
                )
                unifiedTransferRegistry?.ledger?.markActive(transferId, routeTierLabel = "Tier 1 LAN")
                when (
                    val outcome = transferClient.sendFiles(
                        peer = peer,
                        localInfo = buildLocalRegisterDto(),
                        payloads = payloads,
                        pin = pin,
                        onProgress = { fileName, pct ->
                            trackedBytes = if (totalBytes > 0L) (totalBytes * pct) / 100L else 0L
                            unifiedTransferRegistry?.updateLiveProgress(
                                transferId = transferId,
                                currentBytes = trackedBytes,
                                totalBytes = totalBytes,
                                routeTierLabel = "Tier 1 LAN",
                                state = ResumableTransferState.ACTIVE
                            )
                            _uiState.update {
                                it.copy(transferState = LocalSendTransferState.Sending(fileName, pct))
                            }
                        }
                    )
                ) {
                    is LocalSendUploadOutcome.Completed -> {
                        unifiedTransferRegistry?.clearLiveProgress(transferId)
                        unifiedTransferRegistry?.ledger?.markCompleted(transferId, totalBytes)
                        _uiState.update {
                            it.copy(transferState = LocalSendTransferState.Completed(outcome.fileCount))
                        }
                    }
                    LocalSendUploadOutcome.PinRequired -> {
                        unifiedTransferRegistry?.clearLiveProgress(transferId)
                        unifiedTransferRegistry?.ledger?.flushCheckpointOnStopOrDisconnect(
                            transferId, 0L, totalBytes,
                            newState = ResumableTransferState.DELAYED,
                            delayReason = TransferDelayReason.AUTH_OR_LOCKOUT_GUARD,
                            lastError = "PIN required"
                        )
                        _uiState.update {
                            it.copy(
                                pendingPinChallenge = LocalSendPinChallenge(
                                    peer = peer,
                                    uris = uris.map(Uri::toString),
                                    failedAttempt = pin != null
                                ),
                                transferState = LocalSendTransferState.Idle
                            )
                        }
                    }
                    LocalSendUploadOutcome.Declined -> {
                        unifiedTransferRegistry?.clearLiveProgress(transferId)
                        unifiedTransferRegistry?.ledger?.markFailed(transferId, "Declined by receiver")
                        _uiState.update {
                            it.copy(transferState = LocalSendTransferState.Declined)
                        }
                    }
                }
            } catch (t: Throwable) {
                val permDenied = LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(t)
                val errText = if (permDenied) {
                    context.getString(R.string.error_local_network_permission_required)
                } else {
                    t.message ?: "Transfer error"
                }
                unifiedTransferRegistry?.clearLiveProgress(transferId)
                unifiedTransferRegistry?.ledger?.markFailed(
                    transferId,
                    errText,
                    delayReason = when {
                        t is kotlinx.coroutines.CancellationException -> TransferDelayReason.PAUSED_BY_USER
                        permDenied -> TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED
                        else -> TransferDelayReason.CONNECTION_LOST_RETRYING
                    }
                )
                _uiState.update {
                    it.copy(
                        transferState = LocalSendTransferState.Failed(errText)
                    )
                }
            } finally {
                if (!_uiState.value.isReceiving) {
                    discoveryManager?.stop()
                    _uiState.update { it.copy(isScanning = false) }
                }
            }
        }
    }

    fun stopAll() {
        activeSendJob?.cancel()
        activeSendJob = null
        stopReceiveMode()
        _uiState.update {
            it.copy(
                pendingPinChallenge = null,
                nearbyPeers = emptyList(),
                transferState = LocalSendTransferState.Idle
            )
        }
    }

    override fun close() {
        stopAll()
        transferClient.shutdown()
        scope.cancel()
    }

    private fun resolvePayload(index: Int, uri: Uri): OutgoingLocalSendPayload {
        val resolver = context.contentResolver
        var displayName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "file_${index + 1}"
        var sizeBytes = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) c.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) sizeBytes = c.getLong(sizeIdx)
                }
            }
        }
        val mime = resolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
        return OutgoingLocalSendPayload(
            id = "f${index + 1}_${UUID.randomUUID().toString().take(6)}",
            fileName = LocalSendFilenameSanitizer.sanitizeOrReject(displayName),
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            mimeType = mime,
            openStream = {
                resolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot open selected file stream.")
            }
        )
    }

    private fun ensureDiscoveryManager(): LocalSendDiscoveryManager =
        discoveryManager ?: LocalSendDiscoveryManager(
            context = context,
            transferClient = transferClient,
            onPeerDiscovered = ::upsertPeer,
            allowLoopbackForTesting = allowLoopbackForTesting
        ).also { discoveryManager = it }

    private fun upsertPeer(peer: LocalSendPeer) {
        _uiState.update { cur ->
            val updated = cur.nearbyPeers.filterNot { it.id == peer.id || (it.ipAddress == peer.ipAddress && it.port == peer.port) } + peer
            cur.copy(nearbyPeers = updated.sortedBy { it.alias.lowercase() })
        }
    }

    private fun buildLocalRegisterDto(): LocalSendRegisterDto {
        val s = _uiState.value
        val server = embeddedServer
        val fp = server?.fingerprintHex64?.takeIf { it.isNotBlank() }
            ?: ephemeralClientFingerprint.ifBlank {
                UUID.randomUUID().toString().replace("-", "").repeat(2).also { ephemeralClientFingerprint = it }
            }
        return LocalSendRegisterDto(
            alias = s.deviceAlias.ifBlank { defaultAlias },
            deviceModel = Build.MODEL,
            deviceType = "mobile",
            fingerprint = fp,
            port = if (s.isReceiving) server?.boundPort ?: LOCALSEND_DEFAULT_PORT else LOCALSEND_DEFAULT_PORT,
            protocol = if (s.isReceiving) server?.protocol ?: "https" else "https",
            download = false
        )
    }

    private fun resetIdleAutoStopTimer() {
        idleAutoStopJob?.cancel()
        val minutes = _uiState.value.idleTimeoutMinutes
        idleAutoStopJob = scope.launch {
            delay(minutes * 60_000L)
            if (_uiState.value.isReceiving && _uiState.value.pendingIncomingPrompt == null) {
                stopReceiveMode()
            }
        }
    }
}
