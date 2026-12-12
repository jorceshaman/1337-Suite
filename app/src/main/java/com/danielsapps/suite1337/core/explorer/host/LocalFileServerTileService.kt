package com.danielsapps.suite1337.core.explorer.host

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Optional Android Quick Settings Tile allowing 1-tap toggle of the on-device LAN File Server.
 * Long-pressing the tile opens `DeviceHostServerScreen` via `ACTION_QS_TILE_PREFERENCES`.
 */
class LocalFileServerTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenJob: Job? = null

    private val controller: LocalFileServerController
        get() = (application as VideoEditorApplication).container.localFileServerController

    private val settingsPreferences
        get() = (application as VideoEditorApplication).container.appSettingsPreferences

    override fun onStartListening() {
        super.onStartListening()
        listenJob?.cancel()
        listenJob = scope.launch {
            combine(controller.state, settingsPreferences.settingsFlow) { snap, settings ->
                snap to settings.isFeatureVisible(AppFeature.LAN_FILE_SERVER)
            }.collectLatest { (snap, visible) ->
                syncTile(snap, visible)
            }
        }
    }

    override fun onStopListening() {
        listenJob?.cancel()
        listenJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val isVisible = settingsPreferences.settingsState.value.isFeatureVisible(AppFeature.LAN_FILE_SERVER)
        if (!isVisible) {
            syncTile(controller.state.value, featureVisible = false)
            return
        }
        val current = controller.state.value
        if (current.isRunning) {
            controller.requestStopServer()
        } else {
            val started = controller.requestStartServer()
            if (!started) {
                val openIntent = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_OPEN_ROUTE, "device_host_server")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = android.app.PendingIntent.getActivity(
                        this,
                        1003,
                        openIntent,
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                    )
                    runCatching { startActivityAndCollapse(pi) }
                } else {
                    startTileActivityLegacy(openIntent)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startTileActivityLegacy(intent: Intent) {
        runCatching { startActivityAndCollapse(intent) }
    }

    override fun onDestroy() {
        listenJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun syncTile(snap: LanServerState, featureVisible: Boolean) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_lan_server)
        tile.label = getString(R.string.lan_server_tile_label)
        if (!featureVisible) {
            tile.state = Tile.STATE_UNAVAILABLE
            tile.subtitle = getString(R.string.lan_host_tile_disabled)
        } else if (snap.isRunning) {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = snap.activeLanInterface?.ipv4Address ?: getString(R.string.lan_host_tile_running)
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = if (snap.availableInterfaces.isNotEmpty()) {
                getString(R.string.lan_host_tile_off_ready)
            } else {
                getString(R.string.lan_host_tile_off)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, LocalFileServerTileService::class.java)
                )
            }
        }
    }
}
