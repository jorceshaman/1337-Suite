package com.danielsapps.suite1337.core.explorer.host

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.protocols.FtpFtpsProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.LanProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.WebDavProtocolServer
import com.danielsapps.suite1337.core.explorer.host.webdrop.WebDropPortalManager
import com.danielsapps.suite1337.core.explorer.host.webdrop.WebDropPortalServer
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.remote.dlna.DlnaHttpRangeServer
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.security.SecretVault
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

data class LanCredentials(
    val username: String,
    val password: String
)

/**
 * Central coordinator for the on-device LAN File Server Host (`FTP/FTPS`, `WebDAV`, `SMB2/3`),
 * Keystore credential management, TLS certificate lifecycle, Wi-Fi/LAN network monitor,
 * idle auto-shutoff timer, and Android 15/16 rolling 24h `dataSync` FGS runtime tracking.
 */
class LocalFileServerController(
    private val context: Context,
    private val settingsPreferences: AppSettingsPreferences,
    private val secretVault: SecretVault,
    private val rootPrivilegeManager: RootPrivilegeManager,
    private val foregroundServiceQuotaTracker: ForegroundServiceQuotaTracker? = null,
    private val unifiedTransferRegistryProvider: () -> UnifiedTransferRegistry? = { null }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val tlsManager = SelfSignedTlsCertificateManager(context, secretVault)
    private val portForwarder = RootPortForwarder(rootPrivilegeManager.daemon)
    private val secureRandom = SecureRandom()

    val dlnaHttpRangeServer = DlnaHttpRangeServer()

    fun stopDlnaCastRangeServer() {
        dlnaHttpRangeServer.stop()
    }

    private val webDropManager by lazy {
        WebDropPortalManager(
            context = context,
            scope = scope,
            settingsPreferences = settingsPreferences,
            unifiedTransferRegistryProvider = unifiedTransferRegistryProvider,
            updateState = { transform -> _state.update(transform) },
            onLog = { level, msg -> appendLog(LanProtocol.WEBDAV, level, msg) }
        )
    }

    fun startWebDropPortal(
        requirePin: Boolean = true,
        port: Int = WebDropPortalServer.DEFAULT_WEBDROP_PORT
    ): Result<String> = webDropManager.start(requirePin, port)

    fun stopWebDropPortal() = webDropManager.stop()

    fun regenerateWebDropToken(requirePin: Boolean) = webDropManager.regenerateToken(requirePin)

    fun setWebDropClipboardText(text: String) = webDropManager.setClipboardText(text)

    private val _state = MutableStateFlow(
        LanServerState(
            availableInterfaces = LanNetworkInspector.discoverLanInterfaces(),
            fgsUsedLast24hMs = computeRolling24hFgsUsedMs()
        )
    )
    val state: StateFlow<LanServerState> = _state.asStateFlow()

    private val _credentials = MutableStateFlow<LanCredentials?>(null)
    val credentials: StateFlow<LanCredentials?> = _credentials.asStateFlow()

    private val activeServers = mutableListOf<LanProtocolServer>()
    private val clientsMap = ConcurrentHashMap<String, ConnectedClientInfo>()
    private val logBuffer = ArrayDeque<LanServerLogEntry>(MAX_LOG_ENTRIES + 4)

    private var idleMonitorJob: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var activeSessionStartedAtMs: Long? = null
    @Volatile
    private var lastActivityMs: Long = 0L

    private val eventSink = object : HostServerEventSink {
        override fun onClientConnected(client: ConnectedClientInfo) {
            clientsMap[client.id] = client
            touchIdleClock()
            publishClientState()
        }

        override fun onClientUpdated(clientId: String, username: String?, bytesDelta: Long) {
            val existing = clientsMap[clientId] ?: return
            clientsMap[clientId] = existing.copy(
                username = username ?: existing.username,
                lastActivityMs = System.currentTimeMillis(),
                bytesTransferred = existing.bytesTransferred + bytesDelta
            )
            touchIdleClock()
            publishClientState()
        }

        override fun onClientDisconnected(clientId: String) {
            clientsMap.remove(clientId)
            publishClientState()
        }

        override fun onTransferActivity(bytesDelta: Long) {
            touchIdleClock()
        }

        override fun onLog(protocol: LanProtocol, level: String, message: String) {
            appendLog(protocol, level, message)
        }
    }

    init {
        scope.launch {
            val loaded = runCatching { settingsPreferences.awaitLoadedSettings() }
                .getOrDefault(settingsPreferences.settingsState.value)
            if (loaded.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) {
                ensureCredentialsInitialized()
                refreshTlsSummaryPreview()
                refreshInterfaces()
            }
            settingsPreferences.settingsFlow
                .collect { settings ->
                    val enabledFeature = settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)
                    if (!enabledFeature) {
                        stopWebDropPortal()
                        if (_state.value.isRunning || _state.value.status == LanServerStatus.STARTING) {
                            stopServersInternal(reason = context.getString(R.string.lan_host_ctrl_stopped_disabled))
                            LocalFileServerService.stop(context)
                        }
                        LocalFileServerTileService.requestTileRefresh(context)
                    } else {
                        if (_credentials.value == null) {
                            ensureCredentialsInitialized()
                            refreshTlsSummaryPreview()
                            refreshInterfaces()
                        }
                        LocalFileServerTileService.requestTileRefresh(context)
                    }
                }
        }
    }

    suspend fun ensureCredentialsInitialized(): LanCredentials {
        _credentials.value?.let { return it }
        val storedUser = secretVault.getSecret(VAULT_KEY_USERNAME)?.takeIf { it.isNotBlank() }
        val storedPass = secretVault.getSecret(VAULT_KEY_PASSWORD)?.takeIf { it.isNotBlank() }
        val creds = if (storedUser != null && storedPass != null) {
            LanCredentials(storedUser, storedPass)
        } else {
            val user = storedUser ?: DEFAULT_USERNAME
            val pass = storedPass ?: generateRandomPassword()
            secretVault.putSecret(VAULT_KEY_USERNAME, user)
            secretVault.putSecret(VAULT_KEY_PASSWORD, pass)
            LanCredentials(user, pass)
        }
        _credentials.value = creds
        return creds
    }

    suspend fun updateCredentials(username: String, password: String): LanCredentials {
        val cleanUser = username.trim().ifBlank { DEFAULT_USERNAME }
        val cleanPass = password.ifBlank { generateRandomPassword() }
        secretVault.putSecret(VAULT_KEY_USERNAME, cleanUser)
        secretVault.putSecret(VAULT_KEY_PASSWORD, cleanPass)
        val updated = LanCredentials(cleanUser, cleanPass)
        _credentials.value = updated
        return updated
    }

    suspend fun randomizePassword(): LanCredentials {
        val current = ensureCredentialsInitialized()
        val newPass = generateRandomPassword()
        secretVault.putSecret(VAULT_KEY_PASSWORD, newPass)
        val updated = current.copy(password = newPass)
        _credentials.value = updated
        return updated
    }

    fun refreshInterfaces(): List<LanNetworkInterfaceInfo> {
        val list = LanNetworkInspector.discoverLanInterfaces()
        _state.value = _state.value.copy(
            availableInterfaces = list,
            activeLanInterface = _state.value.activeLanInterface ?: list.firstOrNull(),
            fgsUsedLast24hMs = computeRolling24hFgsUsedMs()
        )
        return list
    }

    suspend fun refreshTlsSummaryPreview(): TlsCertificateSummary {
        val lanIp = LanNetworkInspector.discoverLanInterfaces().firstOrNull()?.ipv4Address
        val material = tlsManager.getOrCreateTlsMaterial(lanIp)
        _state.value = _state.value.copy(tlsCertificate = material.summary)
        return material.summary
    }

    suspend fun regenerateTlsCertificate(): TlsCertificateSummary {
        val lanIp = _state.value.activeLanInterface?.ipv4Address
            ?: LanNetworkInspector.discoverLanInterfaces().firstOrNull()?.ipv4Address
        val material = tlsManager.regenerateCertificate(lanIp)
        _state.value = _state.value.copy(tlsCertificate = material.summary)
        appendLog(
            LanProtocol.FTP,
            "INFO",
            context.getString(R.string.lan_host_ctrl_cert_regen_log, material.summary.sha256Fingerprint.take(23))
        )
        return material.summary
    }

    fun clearEventLog() {
        synchronized(logBuffer) {
            logBuffer.clear()
        }
        _state.value = _state.value.copy(eventLog = emptyList())
    }

    fun resolveDefaultSafeRoot(): File {
        return runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            ?.takeIf { it.exists() && it.isDirectory }
            ?: File("/storage/emulated/0")
    }

    fun validateSharedRootPath(rawPath: String): Result<File> = runCatching {
        val settings = settingsPreferences.settingsState.value
        val candidate = if (rawPath.isBlank()) resolveDefaultSafeRoot() else File(rawPath)
        val protectedPaths = settings.protectedBucketIds.mapNotNull { id ->
            // Protected buckets in settings may carry path suffixes or bucket IDs; resolved paths also filtered
            id.takeIf { it.startsWith("/") }
        }.toSet()
        ScopedHostFileSystem.validateCandidateRoot(
            candidate = candidate,
            disallowedPrivateRoots = listOfNotNull(
                context.filesDir,
                context.cacheDir,
                context.noBackupFilesDir,
                context.dataDir
            ),
            protectedFolderPaths = protectedPaths
        )
    }

    fun requestStartServer(): Boolean {
        if (!settingsPreferences.settingsState.value.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) {
            _state.value = _state.value.copy(
                status = LanServerStatus.STOPPED,
                errorMessage = context.getString(R.string.lan_host_ctrl_hidden)
            )
            return false
        }
        if (!LocalNetworkPermissionCoordinator.isGranted(context)) {
            _state.value = _state.value.copy(
                status = LanServerStatus.ERROR,
                errorMessage = context.getString(R.string.error_local_network_permission_required)
            )
            return false
        }
        val interfaces = refreshInterfaces()
        if (interfaces.isEmpty()) {
            _state.value = _state.value.copy(
                status = LanServerStatus.ERROR,
                errorMessage = context.getString(R.string.lan_host_ctrl_no_wifi)
            )
            return false
        }
        _state.value = _state.value.copy(status = LanServerStatus.STARTING, errorMessage = null)
        // The quota pre-flight reads the DB (currentSummary) rather than the possibly-empty in-memory
        // cache, so it runs asynchronously; failures surface through [state].
        scope.launch {
            val freshUsedMs: Long? = try {
                foregroundServiceQuotaTracker?.currentSummary()?.dataSync?.usedMs
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            val fgsUsed = freshUsedMs ?: currentRollingDataSyncUsedMs()
            if (fgsUsed >= ForegroundServiceQuotaTracker.SAFE_FGS_BUDGET_CEILING_MS) {
                val formatted = ForegroundServiceQuotaTracker.formatDurationCompact(fgsUsed)
                _state.value = _state.value.copy(
                    status = LanServerStatus.ERROR,
                    fgsUsedLast24hMs = fgsUsed,
                    errorMessage = context.getString(R.string.lan_host_ctrl_bg_limit, formatted)
                )
                return@launch
            }
            runCatching {
                LocalFileServerService.start(context)
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    status = LanServerStatus.ERROR,
                    errorMessage = UserFriendlyErrorMapper.map(err).asString(context)
                )
            }
        }
        return true
    }

    fun requestStopServer() {
        scope.launch {
            stopServersInternal(reason = context.getString(R.string.lan_host_ctrl_stopped_user))
            LocalFileServerService.stop(context)
        }
    }

    /**
     * Used by [LocalFileServerService] teardown paths (`onTimeout` / `onDestroy`): the service has
     * already stopped itself synchronously, so only the server cleanup is handed to this controller's
     * own scope (never tied to the service lifecycle).
     */
    internal fun requestStopServersAfterServiceTeardown(reason: String) {
        scope.launch { stopServersInternal(reason = reason) }
    }

    internal suspend fun startServersFromService(): Result<LanServerState> = lifecycleMutex.withLock {
        stopServersLocked(recordUsage = false)
        val settings = runCatching { settingsPreferences.awaitLoadedSettings() }
            .getOrDefault(settingsPreferences.settingsState.value)
        if (!settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) {
            return@withLock Result.failure(IllegalStateException(context.getString(R.string.lan_host_ctrl_hidden)))
        }
        if (!LocalNetworkPermissionCoordinator.isGranted(context)) {
            return@withLock failStart(context.getString(R.string.error_local_network_permission_required))
        }

        val interfaces = LanNetworkInspector.discoverLanInterfaces()
        val chosenIface = interfaces.firstOrNull()
            ?: return@withLock failStart(context.getString(R.string.lan_host_ctrl_no_lan_iface))

        if (!settings.lanServerEnableFtp && !settings.lanServerEnableWebDav && !settings.lanServerEnableSmb) {
            return@withLock failStart(context.getString(R.string.lan_host_ctrl_no_protocol))
        }

        val fgsUsed = foregroundServiceQuotaTracker?.currentSummary()?.dataSync?.usedMs
            ?: currentRollingDataSyncUsedMs()
        if (fgsUsed >= ForegroundServiceQuotaTracker.SAFE_FGS_BUDGET_CEILING_MS) {
            return@withLock failStart(
                context.getString(
                    R.string.lan_host_ctrl_bg_limit,
                    ForegroundServiceQuotaTracker.formatDurationCompact(fgsUsed)
                )
            )
        }

        val creds = ensureCredentialsInitialized()
        val rootDirResult = validateSharedRootPath(settings.lanServerScopedRootPath)
        val rootDir = rootDirResult.getOrElse { err ->
            return@withLock failStart(UserFriendlyErrorMapper.map(err).asString(context))
        }

        val protectedPaths = settings.protectedBucketIds.mapNotNull { id ->
            id.takeIf { it.startsWith("/") }
        }.toSet()
        val config = buildConfig(settings, creds, rootDir.absolutePath)
        val hostFs = runCatching {
            ScopedHostFileSystem(
                rootDirectory = rootDir,
                readOnly = config.readOnly,
                disallowedPrivateRoots = listOfNotNull(
                    context.filesDir,
                    context.cacheDir,
                    context.noBackupFilesDir,
                    context.dataDir
                ),
                protectedFolderPaths = protectedPaths
            )
        }.getOrElse { err ->
            return@withLock failStart(UserFriendlyErrorMapper.map(err).asString(context))
        }

        val tlsMaterial = runCatching {
            tlsManager.getOrCreateTlsMaterial(chosenIface.ipv4Address)
        }.getOrNull()

        val startedServers = mutableListOf<LanProtocolServer>()
        try {
            if (config.enableFtp) {
                val ftp = FtpFtpsProtocolServer(
                    bindAddress = chosenIface.address,
                    config = config,
                    hostFs = hostFs,
                    sslContext = tlsMaterial?.sslContext,
                    events = eventSink
                )
                ftp.start()
                startedServers += ftp
            }
            if (config.enableWebDav) {
                val dav = WebDavProtocolServer(
                    bindAddress = chosenIface.address,
                    config = config,
                    hostFs = hostFs,
                    events = eventSink
                )
                dav.start()
                startedServers += dav
            }
            if (config.enableSmb) {
                val smb = Smb2ProtocolServer(
                    bindAddress = chosenIface.address,
                    config = config,
                    hostFs = hostFs,
                    events = eventSink
                )
                smb.start()
                startedServers += smb
            }
        } catch (t: Throwable) {
            startedServers.forEach { runCatching { it.stop() } }
            return@withLock failStart(context.getString(R.string.lan_host_ctrl_bind_failed, chosenIface.ipv4Address))
        }

        activeServers.addAll(startedServers)

        var forwardingActive = false
        if (config.rootPortForwarding &&
            settings.explorerEnableRoot &&
            rootPrivilegeManager.status.value == RootStatus.GRANTED
        ) {
            val ftpPort = startedServers.firstOrNull { it.protocol == LanProtocol.FTP }?.boundPort
            val davPort = startedServers.firstOrNull { it.protocol == LanProtocol.WEBDAV }?.boundPort
            val smbPort = startedServers.firstOrNull { it.protocol == LanProtocol.SMB }?.boundPort
            portForwarder.applyForwards(
                lanIpv4 = chosenIface.ipv4Address,
                ftpRedirect = ftpPort?.let { LanProtocol.FTP.privilegedPort to it },
                webDavRedirect = davPort?.let { LanProtocol.WEBDAV.privilegedPort to it },
                smbRedirect = smbPort?.let { LanProtocol.SMB.privilegedPort to it }
            ).onSuccess { applied ->
                forwardingActive = applied
                if (applied) {
                    appendLog(null, "INFO", context.getString(R.string.lan_host_ctrl_port_fwd_active))
                }
            }.onFailure { _ ->
                appendLog(null, "WARN", context.getString(R.string.lan_host_ctrl_port_fwd_skipped))
            }
        }

        val now = System.currentTimeMillis()
        activeSessionStartedAtMs = now
        lastActivityMs = now
        val idleAt = if (config.idleTimeoutMinutes > 0) {
            now + config.idleTimeoutMinutes * 60_000L
        } else {
            null
        }

        val ip = chosenIface.ipv4Address
        val ftpBound = startedServers.firstOrNull { it.protocol == LanProtocol.FTP }?.boundPort
        val davBound = startedServers.firstOrNull { it.protocol == LanProtocol.WEBDAV }?.boundPort
        val smbBound = startedServers.firstOrNull { it.protocol == LanProtocol.SMB }?.boundPort

        val newState = LanServerState(
            status = LanServerStatus.RUNNING,
            activeLanInterface = chosenIface,
            availableInterfaces = interfaces,
            ftpUrl = ftpBound?.let { "ftp://$ip:${if (forwardingActive) 21 else it}" },
            ftpsUrl = ftpBound?.takeIf { tlsMaterial != null }?.let { "ftpes://$ip:${if (forwardingActive) 21 else it}" },
            webDavUrl = davBound?.let { "http://$ip:${if (forwardingActive) 80 else it}/" },
            smbUrl = smbBound?.let { "smb://$ip:${if (forwardingActive) 445 else it}/${config.smbShareName}" },
            tlsCertificate = tlsMaterial?.summary,
            connectedClients = emptyList(),
            eventLog = snapshotLogs(),
            startedAtMs = now,
            idleShutdownAtMs = idleAt,
            fgsUsedLast24hMs = computeRolling24hFgsUsedMs(),
            rootPortForwardingActive = forwardingActive,
            errorMessage = null
        )
        _state.value = newState
        startNetworkMonitor()
        startIdleWatchdog(config.idleTimeoutMinutes)
        LocalFileServerTileService.requestTileRefresh(context)
        appendLog(
            null,
            "INFO",
            context.getString(
                R.string.lan_host_ctrl_started_log,
                ip,
                if (config.readOnly) context.getString(R.string.lan_host_chip_readonly) else context.getString(R.string.lan_host_chip_readwrite),
                rootDir.absolutePath
            )
        )
        Result.success(newState)
    }

    internal suspend fun stopServersInternal(reason: String? = null) = lifecycleMutex.withLock {
        stopServersLocked(recordUsage = true, reason = reason)
        LocalFileServerTileService.requestTileRefresh(context)
    }

    private suspend fun stopServersLocked(recordUsage: Boolean, reason: String? = null) {
        idleMonitorJob?.cancel()
        idleMonitorJob = null
        stopNetworkMonitor()
        stopWebDropPortal()

        activeServers.forEach { runCatching { it.stop() } }
        activeServers.clear()
        clientsMap.clear()
        runCatching { portForwarder.clearForwards() }

        if (recordUsage) {
            val started = activeSessionStartedAtMs
            if (started != null) {
                val ended = System.currentTimeMillis()
                recordFgsRuntimeSegment(started, ended)
            }
        }
        activeSessionStartedAtMs = null

        if (!reason.isNullOrBlank()) {
            appendLog(null, "INFO", reason)
        }

        _state.value = _state.value.copy(
            status = LanServerStatus.STOPPED,
            ftpUrl = null,
            ftpsUrl = null,
            webDavUrl = null,
            smbUrl = null,
            connectedClients = emptyList(),
            startedAtMs = null,
            idleShutdownAtMs = null,
            fgsUsedLast24hMs = computeRolling24hFgsUsedMs(),
            rootPortForwardingActive = false,
            eventLog = snapshotLogs()
        )
    }

    private fun failStart(message: String): Result<LanServerState> {
        appendLog(null, "ERROR", message)
        _state.value = _state.value.copy(
            status = LanServerStatus.ERROR,
            errorMessage = message,
            eventLog = snapshotLogs()
        )
        LocalFileServerTileService.requestTileRefresh(context)
        return Result.failure(IllegalStateException(message))
    }

    private fun startIdleWatchdog(timeoutMinutes: Int) {
        idleMonitorJob?.cancel()
        val timeoutMs = if (timeoutMinutes > 0) timeoutMinutes * 60_000L else Long.MAX_VALUE
        idleMonitorJob = scope.launch {
            while (isActive) {
                delay(10_000L)
                val now = System.currentTimeMillis()
                val usedMs = currentRollingDataSyncUsedMs(activeSessionStartedAtMs)
                if (usedMs >= ForegroundServiceQuotaTracker.SAFE_FGS_BUDGET_CEILING_MS) {
                    appendLog(null, "WARN", context.getString(R.string.lan_host_ctrl_bg_limit_proactive))
                    stopServersInternal(
                        reason = context.getString(
                            R.string.lan_host_ctrl_bg_limit_stopped,
                            ForegroundServiceQuotaTracker.formatDurationCompact(usedMs)
                        )
                    )
                    LocalFileServerService.stop(context)
                    break
                }
                val elapsed = now - lastActivityMs
                if (timeoutMinutes > 0 && elapsed >= timeoutMs) {
                    val idleMsg = context.getString(R.string.lan_host_ctrl_stopped_idle, timeoutMinutes)
                    appendLog(null, "INFO", idleMsg)
                    stopServersInternal(reason = idleMsg)
                    LocalFileServerService.stop(context)
                    break
                } else {
                    _state.value = _state.value.copy(
                        idleShutdownAtMs = if (timeoutMinutes > 0) lastActivityMs + timeoutMs else null,
                        fgsUsedLast24hMs = usedMs
                    )
                }
            }
        }
    }

    private fun touchIdleClock() {
        val now = System.currentTimeMillis()
        lastActivityMs = now
        val timeoutMin = settingsPreferences.settingsState.value.lanServerIdleTimeoutMinutes
        if (timeoutMin > 0 && _state.value.isRunning) {
            _state.value = _state.value.copy(idleShutdownAtMs = now + timeoutMin * 60_000L)
        }
    }

    private fun startNetworkMonitor() {
        stopNetworkMonitor()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                val activeIp = _state.value.activeLanInterface?.ipv4Address ?: return
                val stillPresent = LanNetworkInspector.discoverLanInterfaces().any { it.ipv4Address == activeIp }
                if (!stillPresent && _state.value.isRunning) {
                    scope.launch {
                        val lostMsg = context.getString(R.string.lan_host_ctrl_stopped_lan_lost, activeIp)
                        appendLog(null, "WARN", lostMsg)
                        stopServersInternal(reason = lostMsg)
                        LocalFileServerService.stop(context)
                    }
                }
            }
        }
        runCatching {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private fun stopNetworkMonitor() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun publishClientState() {
        val list = clientsMap.values.sortedByDescending { it.lastActivityMs }
        _state.value = _state.value.copy(connectedClients = list)
        LocalFileServerService.updateNotificationIfRunning(context, _state.value)
    }

    private fun appendLog(protocol: LanProtocol?, level: String, message: String) {
        val entry = LanServerLogEntry(
            timestampMs = System.currentTimeMillis(),
            protocol = protocol,
            level = level,
            message = message
        )
        val snap = synchronized(logBuffer) {
            logBuffer.addFirst(entry)
            while (logBuffer.size > MAX_LOG_ENTRIES) {
                logBuffer.removeLast()
            }
            logBuffer.toList()
        }
        _state.value = _state.value.copy(eventLog = snap)
    }

    private fun snapshotLogs(): List<LanServerLogEntry> = synchronized(logBuffer) { logBuffer.toList() }

    private fun buildConfig(settings: AppSettings, creds: LanCredentials, rootPath: String): LanServerConfig {
        val requireAuth = settings.lanServerRequireAuth || !settings.lanServerAllowAnonymousRead
        return LanServerConfig(
            scopedRootPath = rootPath,
            enableFtp = settings.lanServerEnableFtp,
            ftpPort = settings.lanServerFtpPort,
            requireFtpsTls = settings.lanServerRequireFtpsTls,
            enableWebDav = settings.lanServerEnableWebDav,
            webDavPort = settings.lanServerWebDavPort,
            enableSmb = settings.lanServerEnableSmb,
            smbPort = settings.lanServerSmbPort,
            smbShareName = settings.lanServerSmbShareName,
            readOnly = settings.lanServerReadOnly,
            requireAuth = requireAuth,
            allowAnonymousRead = !requireAuth && settings.lanServerAllowAnonymousRead,
            username = creds.username,
            password = creds.password,
            idleTimeoutMinutes = settings.lanServerIdleTimeoutMinutes,
            rootPortForwarding = settings.lanServerRootPortForwarding
        )
    }

    private fun generateRandomPassword(): String {
        val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"
        return buildString(12) {
            repeat(12) { append(alphabet[secureRandom.nextInt(alphabet.length)]) }
        }
    }

    // ---- Android 15/16 Rolling 24h dataSync FGS Runtime Budget Tracking ----

    private fun currentRollingDataSyncUsedMs(activeStartMs: Long? = activeSessionStartedAtMs): Long {
        val tracker = foregroundServiceQuotaTracker
        if (tracker != null) {
            return tracker.latestSummarySnapshot().dataSync.usedMs
        }
        return computeRolling24hFgsUsedMs(activeStartMs)
    }

    private fun recordFgsRuntimeSegment(startMs: Long, endMs: Long) {
        if (foregroundServiceQuotaTracker != null) return
        if (endMs <= startMs) return
        val file = File(context.filesDir, FGS_BUDGET_FILE)
        val now = System.currentTimeMillis()
        val cutoff = now - TWENTY_FOUR_HOURS_MS
        val arr = JSONArray()

        if (file.exists()) {
            runCatching {
                val existing = JSONArray(file.readText())
                for (i in 0 until existing.length()) {
                    val obj = existing.getJSONObject(i)
                    val s = obj.optLong("start", 0L)
                    val e = obj.optLong("end", 0L)
                    if (e > cutoff && e > s) {
                        arr.put(obj)
                    }
                }
            }
        }
        arr.put(JSONObject().apply {
            put("start", startMs)
            put("end", endMs)
        })
        runCatching { file.writeText(arr.toString()) }
    }

    private fun computeRolling24hFgsUsedMs(activeStartMs: Long? = activeSessionStartedAtMs): Long {
        foregroundServiceQuotaTracker?.summaryFlow?.value?.dataSync?.usedMs?.let { return it }
        val now = System.currentTimeMillis()
        val cutoff = now - TWENTY_FOUR_HOURS_MS
        var total = 0L
        val file = File(context.filesDir, FGS_BUDGET_FILE)
        if (file.exists()) {
            runCatching {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val s = maxOf(obj.optLong("start", 0L), cutoff)
                    val e = obj.optLong("end", 0L)
                    if (e > s) total += (e - s)
                }
            }
        }
        if (activeStartMs != null) {
            val s = maxOf(activeStartMs, cutoff)
            if (now > s) total += (now - s)
        }
        return total.coerceAtLeast(0L)
    }

    companion object {
        private const val VAULT_KEY_USERNAME = "lan_host_username"
        private const val VAULT_KEY_PASSWORD = "lan_host_password"
        private const val DEFAULT_USERNAME = "suite1337"
        private const val MAX_LOG_ENTRIES = 200
        private const val FGS_BUDGET_FILE = "datasync_fgs_runtime_24h.json"
        private const val TWENTY_FOUR_HOURS_MS = 24L * 60L * 60L * 1000L
    }
}
