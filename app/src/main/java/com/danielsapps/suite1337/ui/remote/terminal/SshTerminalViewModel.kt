package com.danielsapps.suite1337.ui.remote.terminal

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.WakeOnLanEngine
import com.danielsapps.suite1337.core.remote.ssh.AuthorizedKeysPushOutcome
import com.danielsapps.suite1337.core.remote.ssh.InteractiveTerminalSession
import com.danielsapps.suite1337.core.remote.ssh.LocalProcessTerminalSession
import com.danielsapps.suite1337.core.remote.ssh.SshCommandMacro
import com.danielsapps.suite1337.core.remote.ssh.SshCommandMacroRepository
import com.danielsapps.suite1337.core.remote.ssh.SshInteractiveTerminalSession
import com.danielsapps.suite1337.core.remote.ssh.SshKeyAlgorithm
import com.danielsapps.suite1337.core.remote.ssh.SshKeygenAndVaultManager
import com.danielsapps.suite1337.core.remote.ssh.SshStoredKeyMeta
import com.danielsapps.suite1337.core.remote.ssh.TerminalBackendKind
import com.danielsapps.suite1337.core.remote.ssh.TerminalExtraKey
import com.danielsapps.suite1337.core.remote.ssh.TerminalScreenSnapshot
import com.danielsapps.suite1337.core.remote.ssh.Vt100TerminalEmulator
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TerminalSshProfileOption(
    val profileKey: String,
    val extraProfileId: String?,
    val label: String,
    val config: RemoteServiceConfig
)

data class MacroOutputRunState(
    val macroName: String,
    val isRunning: Boolean = false,
    val stdoutText: String = "",
    val stderrText: String = "",
    val exitCode: Int? = null,
    val durationMs: Long = 0L
)

data class SshTerminalUiState(
    val snapshot: TerminalScreenSnapshot = Vt100TerminalEmulator().snapshot(),
    val isConnected: Boolean = false,
    val isConnecting: Boolean = false,
    val activeLabel: String = "",
    val backendKind: TerminalBackendKind = TerminalBackendKind.LOCAL_SANDBOX_SH,
    val selectedProfileKey: String = "primary",
    val sshProfiles: List<TerminalSshProfileOption> = emptyList(),
    val rootAvailable: Boolean = false,
    val ctrlActive: Boolean = false,
    val altActive: Boolean = false,
    val fontSizeSp: Float = 13f,
    val scrollbackOffset: Int = 0,
    val storedKeys: List<SshStoredKeyMeta> = emptyList(),
    val macros: List<SshCommandMacro> = emptyList(),
    val macroOutput: MacroOutputRunState? = null,
    val statusMessage: UiText? = null
)

class SshTerminalViewModel(
    private val appContext: Context,
    private val serverConfigRepository: ServerConfigRepository,
    private val settingsPreferences: AppSettingsPreferences,
    private val rootPrivilegeManager: RootPrivilegeManager,
    private val keygenManager: SshKeygenAndVaultManager,
    private val macroRepository: SshCommandMacroRepository,
    initialProfileId: String? = null,
    initialMode: String? = null
) : ViewModel() {

    private val emulator = Vt100TerminalEmulator(initialCols = 80, initialRows = 28)
    private var activeSession: InteractiveTerminalSession? = null
    private var macroJob: Job? = null
    private val macroCancelled = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(SshTerminalUiState())
    val uiState: StateFlow<SshTerminalUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            keygenManager.loadKeys()
            macroRepository.loadMacros()
        }
        viewModelScope.launch {
            combine(
                serverConfigRepository.configsFlow,
                serverConfigRepository.extraProfilesFlow,
                settingsPreferences.settingsFlow,
                rootPrivilegeManager.status,
                keygenManager.keysFlow,
                macroRepository.macrosFlow
            ) { values ->
                @Suppress("UNCHECKED_CAST")
                val configs = values[0] as Map<RemoteServiceId, RemoteServiceConfig>
                @Suppress("UNCHECKED_CAST")
                val extras = values[1] as List<com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile>
                val settings = values[2] as com.danielsapps.suite1337.core.settings.AppSettings
                val rootStatus = values[3] as RootStatus
                @Suppress("UNCHECKED_CAST")
                val keys = values[4] as List<SshStoredKeyMeta>
                @Suppress("UNCHECKED_CAST")
                val macros = values[5] as List<SshCommandMacro>

                val profiles = buildList {
                    configs[RemoteServiceId.SFTP]?.takeIf { it.hasAnyEndpoint && it.username.isNotBlank() }?.let { cfg ->
                        add(TerminalSshProfileOption("primary", null, cfg.displayLabel.ifBlank { cfg.tier1LocalUrl }, cfg))
                    }
                    extras.filter { it.config.serviceId == RemoteServiceId.SFTP && it.config.hasAnyEndpoint }.forEach { p ->
                        add(TerminalSshProfileOption(p.profileId, p.profileId, p.config.displayLabel.ifBlank { p.config.tier1LocalUrl }, p.config))
                    }
                }
                val rootOk = settings.explorerEnableRoot && rootStatus == RootStatus.GRANTED
                Triple(profiles, rootOk, keys to macros)
            }.collect { (profiles, rootOk, keysAndMacros) ->
                _uiState.update { cur ->
                    val resolvedKey = when {
                        !initialProfileId.isNullOrBlank() && profiles.any { it.profileKey == initialProfileId } -> initialProfileId
                        profiles.any { it.profileKey == cur.selectedProfileKey } -> cur.selectedProfileKey
                        profiles.isNotEmpty() -> profiles.first().profileKey
                        else -> "primary"
                    }
                    val nextKind = when {
                        !initialProfileId.isNullOrBlank() && profiles.any { it.profileKey == initialProfileId } -> TerminalBackendKind.SSH_PROFILE
                        initialMode.equals("local", ignoreCase = true) -> TerminalBackendKind.LOCAL_SANDBOX_SH
                        else -> cur.backendKind
                    }
                    cur.copy(
                        sshProfiles = profiles,
                        selectedProfileKey = resolvedKey,
                        backendKind = if (cur.isConnected || cur.isConnecting) cur.backendKind else nextKind,
                        rootAvailable = rootOk,
                        storedKeys = keysAndMacros.first,
                        macros = keysAndMacros.second
                    )
                }
            }
        }
    }

    fun selectBackend(kind: TerminalBackendKind, sshProfileKey: String? = null) {
        _uiState.update {
            it.copy(
                backendKind = kind,
                selectedProfileKey = sshProfileKey ?: it.selectedProfileKey
            )
        }
    }

    fun activeSshProfile(): TerminalSshProfileOption? {
        val st = _uiState.value
        return st.sshProfiles.firstOrNull { it.profileKey == st.selectedProfileKey } ?: st.sshProfiles.firstOrNull()
    }

    fun connect() {
        disconnect()
        val st = _uiState.value
        when (st.backendKind) {
            TerminalBackendKind.SSH_PROFILE -> {
                val profile = activeSshProfile() ?: run {
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.terminal_status_no_ssh_hosts)) }
                    return
                }
                _uiState.update { it.copy(isConnecting = true, activeLabel = profile.label, statusMessage = UiText.StringResource(R.string.terminal_status_connecting, profile.label)) }
                val sess = SshInteractiveTerminalSession(
                    label = profile.label,
                    config = profile.config,
                    serverConfigRepository = serverConfigRepository,
                    initialCols = emulator.cols,
                    initialRows = emulator.rows,
                    onBytesReceived = ::onPtyBytes,
                    onClosed = ::onSessionClosed
                )
                activeSession = sess
                sess.startAsync(
                    onConnected = { _uiState.update { it.copy(isConnected = true, isConnecting = false) } },
                    onError = { err ->
                        emulator.feedText("\r\n[SSH error: ${err.message ?: "connection failed"}]\r\n")
                        _uiState.update {
                            it.copy(
                                isConnected = false,
                                isConnecting = false,
                                snapshot = emulator.snapshot(0),
                                statusMessage = UiText.DynamicString(err.message ?: "SSH connection failed")
                            )
                        }
                    }
                )
            }
            TerminalBackendKind.ROOT_SU_SHELL -> {
                if (!st.rootAvailable) {
                    _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.terminal_status_auth_required)) }
                    return
                }
                startLocalSession(appContext.getString(R.string.terminal_backend_root), "su")
            }
            TerminalBackendKind.LOCAL_SANDBOX_SH -> {
                startLocalSession(appContext.getString(R.string.terminal_backend_local_sh), "/system/bin/sh")
            }
        }
    }

    private fun startLocalSession(label: String, executable: String) {
        _uiState.update { it.copy(isConnecting = true, activeLabel = label) }
        val homeDir = File(appContext.filesDir, "terminal_home").apply { mkdirs() }
        val sess = LocalProcessTerminalSession(
            label = label,
            executable = executable,
            homeDir = homeDir,
            onBytesReceived = ::onPtyBytes,
            onClosed = ::onSessionClosed
        )
        activeSession = sess
        sess.startAsync(
            onConnected = { _uiState.update { it.copy(isConnected = true, isConnecting = false) } },
            onError = { err ->
                _uiState.update {
                    it.copy(
                        isConnected = false,
                        isConnecting = false,
                        statusMessage = UiText.DynamicString(err.message ?: "Shell failed to start")
                    )
                }
            }
        )
    }

    fun disconnect() {
        val prev = activeSession
        activeSession = null
        prev?.close()
        _uiState.update { it.copy(isConnected = false, isConnecting = false) }
    }

    fun onLifecycleStop() {
        disconnect()
        cancelRunningMacro()
    }

    fun sendLine(text: String) {
        val st = _uiState.value
        val sess = activeSession ?: return
        val bytes = if (st.ctrlActive || st.altActive) {
            text.flatMap { ch ->
                Vt100TerminalEmulator.encodeModifiedChar(ch, st.ctrlActive, st.altActive).toList()
            }.toByteArray() + byteArrayOf('\r'.code.toByte())
        } else {
            (text + "\n").toByteArray(StandardCharsets.UTF_8)
        }
        sess.writeInput(bytes)
        if (st.ctrlActive || st.altActive) {
            _uiState.update { it.copy(ctrlActive = false, altActive = false) }
        }
    }

    fun sendRawPaste(text: String) {
        activeSession?.writeInput(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun sendExtraKey(key: TerminalExtraKey) {
        val bytes = Vt100TerminalEmulator.encodeExtraKey(key, emulator.applicationCursorKeys)
        activeSession?.writeInput(bytes)
        _uiState.update { it.copy(ctrlActive = false, altActive = false, scrollbackOffset = 0, snapshot = emulator.snapshot(0)) }
    }

    fun toggleCtrl() = _uiState.update { it.copy(ctrlActive = !it.ctrlActive) }
    fun toggleAlt() = _uiState.update { it.copy(altActive = !it.altActive) }

    fun adjustFontSize(deltaScale: Float) {
        _uiState.update { it.copy(fontSizeSp = (it.fontSizeSp * deltaScale).coerceIn(8f, 28f)) }
    }

    fun resizeGrid(cols: Int, rows: Int) {
        if (cols == emulator.cols && rows == emulator.rows) return
        emulator.resize(cols, rows)
        activeSession?.resize(emulator.cols, emulator.rows)
        _uiState.update { it.copy(snapshot = emulator.snapshot(it.scrollbackOffset)) }
    }

    fun scrollLines(deltaLines: Int) {
        val maxOff = emulator.snapshot(0).scrollbackSize
        val next = (_uiState.value.scrollbackOffset + deltaLines).coerceIn(0, maxOff)
        _uiState.update { it.copy(scrollbackOffset = next, snapshot = emulator.snapshot(next)) }
    }

    fun clearScreen() {
        emulator.clearScreenAndScrollback()
        _uiState.update { it.copy(scrollbackOffset = 0, snapshot = emulator.snapshot(0)) }
    }

    fun getVisibleText(): String = emulator.getAllText(includeScrollback = true)

    fun generateKey(label: String, algo: SshKeyAlgorithm, passphraseChars: CharArray?) = viewModelScope.launch {
        runCatching { keygenManager.generateKeyPair(label, algo, passphraseChars) }
            .onSuccess { meta ->
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.terminal_keygen_created, meta.algorithm.label, meta.label)) }
            }
            .onFailure { err ->
                _uiState.update { it.copy(statusMessage = UiText.DynamicString(err.message ?: "Key generation failed")) }
            }
    }

    fun deleteKey(meta: SshStoredKeyMeta) = viewModelScope.launch {
        keygenManager.deleteKey(meta.keyId)
    }

    fun applyKeyToActiveProfile(meta: SshStoredKeyMeta) = viewModelScope.launch {
        val target = activeSshProfile() ?: return@launch
        val ok = keygenManager.applyKeyToProfile(meta.keyId, target.config, target.extraProfileId, null, serverConfigRepository)
        if (ok) {
            _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.terminal_keygen_applied, target.label)) }
        }
    }

    fun pushPublicKeyToActiveProfile(meta: SshStoredKeyMeta) = viewModelScope.launch {
        val target = activeSshProfile() ?: return@launch
        val res = keygenManager.pushPublicKeyToAuthorizedKeys(target.config, meta.publicKeyOpenSsh, serverConfigRepository)
        _uiState.update {
            it.copy(
                statusMessage = res.fold(
                    onSuccess = { outcome ->
                        val resId = if (outcome == AuthorizedKeysPushOutcome.ADDED) R.string.terminal_keygen_pushed
                        else R.string.terminal_keygen_push_exists
                        UiText.StringResource(resId, target.label)
                    },
                    onFailure = { err -> UiText.DynamicString(err.message ?: "Key push failed") }
                )
            )
        }
    }

    fun saveMacro(macro: SshCommandMacro) = viewModelScope.launch { macroRepository.upsertMacro(macro) }
    fun deleteMacro(macro: SshCommandMacro) = viewModelScope.launch { macroRepository.deleteMacro(macro.macroId) }

    fun runMacro(macro: SshCommandMacro) {
        val profile = _uiState.value.sshProfiles.firstOrNull { it.profileKey == macro.targetProfileKey }
            ?: activeSshProfile() ?: run {
                _uiState.update { it.copy(statusMessage = UiText.StringResource(R.string.terminal_status_no_ssh_hosts)) }
                return
            }
        cancelRunningMacro()
        macroCancelled.set(false)
        _uiState.update { it.copy(macroOutput = MacroOutputRunState(macroName = macro.name, isRunning = true)) }
        macroJob = viewModelScope.launch {
            val result = macroRepository.executeMacroStreaming(
                macro = macro,
                config = profile.config,
                serverConfigRepository = serverConfigRepository,
                onStdoutChunk = { chunk ->
                    _uiState.update { st ->
                        val out = st.macroOutput ?: return@update st
                        st.copy(macroOutput = out.copy(stdoutText = (out.stdoutText + chunk).takeLast(64_000)))
                    }
                },
                onStderrChunk = { chunk ->
                    _uiState.update { st ->
                        val out = st.macroOutput ?: return@update st
                        st.copy(macroOutput = out.copy(stderrText = (out.stderrText + chunk).takeLast(64_000)))
                    }
                },
                isCancelled = { macroCancelled.get() }
            )
            _uiState.update { st ->
                val out = st.macroOutput ?: return@update st
                st.copy(
                    macroOutput = out.copy(
                        isRunning = false,
                        exitCode = result.exitCode,
                        durationMs = result.durationMs,
                        stderrText = if (result.errorMessage != null && out.stderrText.isBlank()) result.errorMessage else out.stderrText
                    )
                )
            }
        }
    }

    fun cancelRunningMacro() {
        macroCancelled.set(true)
        macroJob?.cancel()
        macroJob = null
    }

    fun dismissMacroOutput() {
        cancelRunningMacro()
        _uiState.update { it.copy(macroOutput = null) }
    }

    fun wakeActiveProfile() = viewModelScope.launch {
        val target = activeSshProfile() ?: return@launch
        val res = WakeOnLanEngine.sendMagicPacket(target.config.wolMacAddress, target.config.wolBroadcastAddress, target.config.tier1LocalUrl)
        _uiState.update {
            it.copy(
                statusMessage = res.fold(
                    onSuccess = { out -> UiText.StringResource(R.string.wol_status_packet_sent, out.macNormalized, out.broadcastAddress) },
                    onFailure = { err -> UiText.StringResource(R.string.wol_error_send_failed, err.message.orEmpty()) }
                )
            )
        }
    }

    fun showStatus(msg: UiText) = _uiState.update { it.copy(statusMessage = msg) }
    fun clearStatus() = _uiState.update { it.copy(statusMessage = null) }

    private fun onPtyBytes(bytes: ByteArray, length: Int) {
        emulator.feed(bytes, 0, length)
        _uiState.update { cur ->
            val off = if (emulator.snapshot(0).isAlternateScreen) 0 else cur.scrollbackOffset
            cur.copy(snapshot = emulator.snapshot(off))
        }
    }

    private fun onSessionClosed(err: String?) {
        _uiState.update {
            it.copy(
                isConnected = false,
                isConnecting = false,
                statusMessage = err?.let { e -> UiText.DynamicString(e) } ?: UiText.StringResource(R.string.terminal_status_closed)
            )
        }
    }

    override fun onCleared() {
        disconnect()
        cancelRunningMacro()
        super.onCleared()
    }

    companion object {
        fun factory(
            context: Context,
            serverConfigRepository: ServerConfigRepository,
            settingsPreferences: AppSettingsPreferences,
            rootPrivilegeManager: RootPrivilegeManager,
            keygenManager: SshKeygenAndVaultManager,
            macroRepository: SshCommandMacroRepository,
            initialProfileId: String? = null,
            initialMode: String? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                SshTerminalViewModel(
                    appContext = context.applicationContext,
                    serverConfigRepository = serverConfigRepository,
                    settingsPreferences = settingsPreferences,
                    rootPrivilegeManager = rootPrivilegeManager,
                    keygenManager = keygenManager,
                    macroRepository = macroRepository,
                    initialProfileId = initialProfileId,
                    initialMode = initialMode
                ) as T
        }
    }
}
