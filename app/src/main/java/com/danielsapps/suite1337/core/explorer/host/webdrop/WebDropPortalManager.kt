package com.danielsapps.suite1337.core.explorer.host.webdrop

import android.content.Context
import android.os.Environment
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.LanServerState
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Lifecycle manager for the opt-in [WebDropPortalServer], keeping socket creation,
 * token rotation, clipboard sync, and teardown neatly decoupled from `LocalFileServerController`.
 */
class WebDropPortalManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val settingsPreferences: AppSettingsPreferences,
    private val unifiedTransferRegistryProvider: () -> UnifiedTransferRegistry?,
    private val updateState: ((LanServerState) -> LanServerState) -> Unit,
    private val onLog: (level: String, message: String) -> Unit
) {
    @Volatile
    private var server: WebDropPortalServer? = null
    private var receivedJob: Job? = null
    private var clipboardJob: Job? = null

    fun start(
        requirePin: Boolean = true,
        port: Int = WebDropPortalServer.DEFAULT_WEBDROP_PORT
    ): Result<String> = runCatching {
        val settings = settingsPreferences.settingsState.value
        check(settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)) {
            context.getString(R.string.lan_host_ctrl_hidden)
        }
        check(LocalNetworkPermissionCoordinator.isGranted(context)) {
            context.getString(R.string.error_local_network_permission_required)
        }
        val iface = LanNetworkInspector.discoverLanInterfaces().firstOrNull()
            ?: error(context.getString(R.string.lan_host_ctrl_no_lan_iface))

        stop()

        val destDir = resolveDropDestination(settings.lanServerScopedRootPath)
        val portal = WebDropPortalServer(
            bindAddress = iface.address,
            port = port,
            destinationDir = destDir,
            requirePin = requirePin,
            unifiedTransferRegistry = unifiedTransferRegistryProvider()
        )
        portal.start()
        server = portal

        receivedJob = scope.launch(Dispatchers.IO) {
            portal.receivedCount.collectLatest { count ->
                updateState { it.copy(webDropReceivedCount = count) }
            }
        }
        clipboardJob = scope.launch(Dispatchers.IO) {
            portal.clipboardText.collectLatest { text ->
                updateState { it.copy(webDropClipboardText = text) }
            }
        }

        val token = portal.sessionToken
        updateState {
            it.copy(
                webDropActive = true,
                webDropUrl = portal.portalUrl,
                webDropPin = token.pinCode,
                webDropExpiresAtMs = token.expiresAtMs,
                webDropReceivedCount = 0,
                webDropClipboardText = "",
                errorMessage = null
            )
        }
        onLog("INFO", "Web-Drop portal active on ${iface.ipv4Address}:${portal.boundPort}")
        portal.portalUrl
    }.onFailure { err ->
        updateState {
            it.copy(
                webDropActive = false,
                webDropUrl = null,
                webDropPin = null,
                webDropExpiresAtMs = null,
                errorMessage = UserFriendlyErrorMapper.map(err).asString(context)
            )
        }
    }

    fun regenerateToken(requirePin: Boolean) {
        val active = server ?: return
        val next = active.regenerateToken(requirePinOverride = requirePin)
        updateState {
            it.copy(
                webDropUrl = active.portalUrl,
                webDropPin = next.pinCode,
                webDropExpiresAtMs = next.expiresAtMs
            )
        }
        onLog("INFO", "Web-Drop ephemeral token rotated")
    }

    fun setClipboardText(text: String) {
        val active = server ?: return
        active.setClipboardText(text)
        updateState { it.copy(webDropClipboardText = active.clipboardText.value) }
    }

    fun stop() {
        receivedJob?.cancel()
        receivedJob = null
        clipboardJob?.cancel()
        clipboardJob = null
        val active = server
        server = null
        if (active != null) {
            runCatching { active.stop() }
            onLog("INFO", "Web-Drop portal closed")
        }
        updateState {
            it.copy(
                webDropActive = false,
                webDropUrl = null,
                webDropPin = null,
                webDropExpiresAtMs = null,
                webDropReceivedCount = 0,
                webDropClipboardText = ""
            )
        }
    }

    private fun resolveDropDestination(configuredRoot: String): File {
        val base = configuredRoot.takeIf { it.isNotBlank() }?.let(::File)
            ?.takeIf { it.exists() && it.isDirectory }
            ?: runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }.getOrNull()
            ?: runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
            ?: File(context.filesDir, "webdrop")
        val target = if (base.name.equals("Download", ignoreCase = true)) {
            File(base, "1337 WebDrop")
        } else {
            File(base, "WebDrop")
        }
        return if (target.mkdirs() || target.exists()) target else base
    }
}
