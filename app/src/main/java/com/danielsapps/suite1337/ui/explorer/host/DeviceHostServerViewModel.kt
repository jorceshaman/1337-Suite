package com.danielsapps.suite1337.ui.explorer.host

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanCredentials
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerState
import com.danielsapps.suite1337.core.explorer.host.LocalFileServerController
import com.danielsapps.suite1337.core.explorer.privileged.RootPrivilegeManager
import com.danielsapps.suite1337.core.explorer.privileged.RootStatus
import com.danielsapps.suite1337.core.media.photo.ColorPaletteAndQrEngine
import com.danielsapps.suite1337.core.settings.AppSettings
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class SafeRootPreset(
    val label: UiText,
    val path: String
)

data class DeviceHostServerUiState(
    val serverState: LanServerState = LanServerState(),
    val settings: AppSettings = AppSettings(),
    val credentials: LanCredentials = LanCredentials("suite1337", ""),
    val effectiveSharedRootPath: String = "/storage/emulated/0",
    val rootPresets: List<SafeRootPreset> = emptyList(),
    val isRootBackendGranted: Boolean = false,
    val selectedQrProtocol: LanProtocol = LanProtocol.WEBDAV,
    val qrBitmap: Bitmap? = null,
    val qrUrl: String? = null,
    val webDropQrBitmap: Bitmap? = null,
    val statusMessage: UiText? = null
)

class DeviceHostServerViewModel(
    private val appContext: Context,
    private val controller: LocalFileServerController,
    private val settingsPreferences: AppSettingsPreferences,
    private val rootPrivilegeManager: RootPrivilegeManager
) : ViewModel() {

    private val selectedQrProtocolFlow = MutableStateFlow(LanProtocol.WEBDAV)
    private val qrBitmapFlow = MutableStateFlow<Pair<String?, Bitmap?>>(null to null)
    private val webDropQrBitmapFlow = MutableStateFlow<Pair<String?, Bitmap?>>(null to null)
    private val statusMessageFlow = MutableStateFlow<UiText?>(null)

    private val rootPresets: List<SafeRootPreset> by lazy { buildSafeRootPresets() }

    val uiState: StateFlow<DeviceHostServerUiState> = combine(
        combine(controller.state, controller.credentials, settingsPreferences.settingsFlow) { srv, creds, settings ->
            Triple(srv, creds ?: LanCredentials("suite1337", ""), settings)
        },
        combine(rootPrivilegeManager.status, selectedQrProtocolFlow, qrBitmapFlow, webDropQrBitmapFlow, statusMessageFlow) { rootStat, qrProto, qrPair, dropQrPair, msg ->
            Quint(rootStat, qrProto, qrPair, dropQrPair, msg)
        }
    ) { left, right ->
        val srv = left.first
        val creds = left.second
        val settings = left.third
        val effectiveRoot = settings.lanServerScopedRootPath.takeIf { it.isNotBlank() }
            ?: controller.resolveDefaultSafeRoot().absolutePath

        val activeProto = resolveDisplayedProtocol(right.b, srv)
        val url = when (activeProto) {
            LanProtocol.WEBDAV -> srv.webDavUrl
            LanProtocol.FTP -> if (settings.lanServerRequireFtpsTls) (srv.ftpsUrl ?: srv.ftpUrl) else (srv.ftpUrl ?: srv.ftpsUrl)
            LanProtocol.SMB -> srv.smbUrl
        }
        val bmp = if (url != null && right.c.first == url) right.c.second else null
        val dropBmp = if (srv.webDropUrl != null && right.d.first == srv.webDropUrl) right.d.second else null

        DeviceHostServerUiState(
            serverState = srv,
            settings = settings,
            credentials = creds,
            effectiveSharedRootPath = effectiveRoot,
            rootPresets = rootPresets,
            isRootBackendGranted = settings.explorerEnableRoot && right.a == RootStatus.GRANTED,
            selectedQrProtocol = activeProto,
            qrBitmap = bmp,
            qrUrl = url,
            webDropQrBitmap = dropBmp,
            statusMessage = right.e
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DeviceHostServerUiState())

    init {
        viewModelScope.launch {
            controller.ensureCredentialsInitialized()
            controller.refreshInterfaces()
            controller.refreshTlsSummaryPreview()
        }
        viewModelScope.launch {
            combine(controller.state, selectedQrProtocolFlow, settingsPreferences.settingsFlow) { srv, proto, settings ->
                val resolved = resolveDisplayedProtocol(proto, srv)
                when (resolved) {
                    LanProtocol.WEBDAV -> srv.webDavUrl
                    LanProtocol.FTP -> if (settings.lanServerRequireFtpsTls) (srv.ftpsUrl ?: srv.ftpUrl) else (srv.ftpUrl ?: srv.ftpsUrl)
                    LanProtocol.SMB -> srv.smbUrl
                }
            }.collect { url ->
                if (url.isNullOrBlank()) {
                    qrBitmapFlow.value = null to null
                } else if (qrBitmapFlow.value.first != url) {
                    val bmp = withContext(Dispatchers.Default) {
                        runCatching { ColorPaletteAndQrEngine.generateQrBitmap(url, sizePx = 512) }.getOrNull()
                    }
                    qrBitmapFlow.value = url to bmp
                }
            }
        }
        viewModelScope.launch {
            controller.state.collect { srv ->
                val dropUrl = srv.webDropUrl.takeIf { srv.webDropActive }
                if (dropUrl.isNullOrBlank()) {
                    webDropQrBitmapFlow.value = null to null
                } else if (webDropQrBitmapFlow.value.first != dropUrl) {
                    val bmp = withContext(Dispatchers.Default) {
                        runCatching { ColorPaletteAndQrEngine.generateQrBitmap(dropUrl, sizePx = 512) }.getOrNull()
                    }
                    webDropQrBitmapFlow.value = dropUrl to bmp
                }
            }
        }
    }

    fun toggleWebDrop(enable: Boolean, requirePin: Boolean) {
        if (enable) {
            controller.startWebDropPortal(requirePin = requirePin).onFailure { err ->
                statusMessageFlow.value = UserFriendlyErrorMapper.map(err)
            }
        } else {
            controller.stopWebDropPortal()
        }
    }

    fun regenerateWebDropToken(requirePin: Boolean) {
        controller.regenerateWebDropToken(requirePin)
    }

    fun pushWebDropClipboard(text: String) {
        controller.setWebDropClipboardText(text)
    }

    fun toggleServer(enable: Boolean) {
        if (enable) {
            controller.requestStartServer()
        } else {
            controller.requestStopServer()
        }
    }

    fun refreshInterfaces() {
        val list = controller.refreshInterfaces()
        statusMessageFlow.value = if (list.isEmpty()) {
            UiText.StringResource(R.string.lan_host_vm_no_lan)
        } else {
            UiText.StringResource(
                R.string.lan_host_vm_detected_iface,
                list.first().displayLabel,
                list.first().ipv4Address
            )
        }
    }

    fun selectQrProtocol(protocol: LanProtocol) {
        selectedQrProtocolFlow.value = protocol
    }

    fun setScopedRootPath(path: String) {
        controller.validateSharedRootPath(path)
            .onSuccess { validated ->
                viewModelScope.launch {
                    settingsPreferences.setLanServerScopedRootPath(validated.absolutePath)
                    statusMessageFlow.value = if (controller.state.value.isRunning) {
                        UiText.StringResource(R.string.lan_host_vm_root_restart)
                    } else {
                        UiText.StringResource(R.string.lan_host_vm_root_set, validated.name)
                    }
                }
            }
            .onFailure { err ->
                statusMessageFlow.value = UserFriendlyErrorMapper.map(err)
            }
    }

    fun handlePickedTreeUri(treeUri: Uri) {
        val resolved = resolveLocalPathFromDocumentTree(treeUri)
        if (resolved == null) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_root_invalid)
            return
        }
        setScopedRootPath(resolved.absolutePath)
    }

    fun setReadOnly(readOnly: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerReadOnly(readOnly)
        if (controller.state.value.isRunning) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_restart_readonly)
        }
    }

    fun setAllowAnonymousRead(allow: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerAllowAnonymousRead(allow)
        if (controller.state.value.isRunning) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_restart_auth)
        }
    }

    fun saveCredentials(username: String, password: String) = viewModelScope.launch {
        controller.updateCredentials(username, password)
        statusMessageFlow.value = if (controller.state.value.isRunning) {
            UiText.StringResource(R.string.lan_host_vm_creds_restart)
        } else {
            UiText.StringResource(R.string.lan_host_vm_creds_saved)
        }
    }

    fun randomizePassword() = viewModelScope.launch {
        controller.randomizePassword()
        statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_password_generated)
    }

    fun setEnableFtp(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerEnableFtp(enabled)
    }

    fun setFtpPort(rawPort: String) {
        val port = rawPort.trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_port_range)
            return
        }
        viewModelScope.launch { settingsPreferences.setLanServerFtpPort(port) }
    }

    fun setRequireFtpsTls(requireTls: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerRequireFtpsTls(requireTls)
    }

    fun setEnableWebDav(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerEnableWebDav(enabled)
    }

    fun setWebDavPort(rawPort: String) {
        val port = rawPort.trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_port_range)
            return
        }
        viewModelScope.launch { settingsPreferences.setLanServerWebDavPort(port) }
    }

    fun setEnableSmb(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerEnableSmb(enabled)
    }

    fun setSmbPort(rawPort: String) {
        val port = rawPort.trim().toIntOrNull()
        if (port == null || port !in 1024..65535) {
            statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_port_range)
            return
        }
        viewModelScope.launch { settingsPreferences.setLanServerSmbPort(port) }
    }

    fun setSmbShareName(name: String) = viewModelScope.launch {
        settingsPreferences.setLanServerSmbShareName(name)
    }

    fun setIdleTimeoutMinutes(minutes: Int) = viewModelScope.launch {
        settingsPreferences.setLanServerIdleTimeoutMinutes(minutes)
    }

    fun setRootPortForwarding(enabled: Boolean) = viewModelScope.launch {
        settingsPreferences.setLanServerRootPortForwarding(enabled)
    }

    fun regenerateTlsCertificate() = viewModelScope.launch {
        controller.regenerateTlsCertificate()
        statusMessageFlow.value = UiText.StringResource(R.string.lan_host_vm_cert_generated)
    }

    fun clearLog() {
        controller.clearEventLog()
    }

    fun showMessage(msg: UiText) {
        statusMessageFlow.value = msg
    }

    fun clearMessage() {
        statusMessageFlow.value = null
    }

    private fun resolveDisplayedProtocol(preferred: LanProtocol, srv: LanServerState): LanProtocol {
        val available = listOfNotNull(
            LanProtocol.WEBDAV.takeIf { srv.webDavUrl != null },
            LanProtocol.FTP.takeIf { srv.ftpUrl != null || srv.ftpsUrl != null },
            LanProtocol.SMB.takeIf { srv.smbUrl != null }
        )
        return if (preferred in available) preferred else (available.firstOrNull() ?: preferred)
    }

    private fun buildSafeRootPresets(): List<SafeRootPreset> {
        val primary = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            ?: File("/storage/emulated/0")
        val candidates = listOf(
            UiText.StringResource(R.string.common_internal_storage) to primary,
            UiText.StringResource(R.string.lan_host_preset_download) to File(primary, "Download"),
            UiText.StringResource(R.string.lan_host_preset_dcim) to File(primary, "DCIM"),
            UiText.StringResource(R.string.lan_host_preset_pictures) to File(primary, "Pictures"),
            UiText.StringResource(R.string.lan_host_preset_music) to File(primary, "Music"),
            UiText.StringResource(R.string.lan_host_preset_documents) to File(primary, "Documents")
        )
        return candidates.mapNotNull { (label, dir) ->
            controller.validateSharedRootPath(dir.absolutePath).getOrNull()?.let { valid ->
                SafeRootPreset(label = label, path = valid.absolutePath)
            }
        }
    }

    private fun resolveLocalPathFromDocumentTree(treeUri: Uri): File? {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val colon = docId.indexOf(':')
        if (colon < 0) return null
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trimStart('/')
        if (volume.equals("primary", ignoreCase = true)) {
            val primary = Environment.getExternalStorageDirectory()
            return if (rel.isEmpty()) primary else File(primary, rel)
        }
        return null
    }

    private data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

    companion object {
        fun factory(
            context: Context,
            controller: LocalFileServerController,
            settingsPreferences: AppSettingsPreferences,
            rootPrivilegeManager: RootPrivilegeManager
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DeviceHostServerViewModel(
                    appContext = context.applicationContext,
                    controller = controller,
                    settingsPreferences = settingsPreferences,
                    rootPrivilegeManager = rootPrivilegeManager
                ) as T
            }
        }
    }
}
