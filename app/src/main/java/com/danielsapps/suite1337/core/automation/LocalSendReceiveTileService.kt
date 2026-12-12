package com.danielsapps.suite1337.core.automation

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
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
 * Quick Settings Tile toggling ephemeral **LocalSend v2.1 Receive Mode** without keeping any LAN
 * socket open when idle or at cold start.
 */
class LocalSendReceiveTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenJob: Job? = null

    private val container
        get() = (application as VideoEditorApplication).container

    override fun onStartListening() {
        super.onStartListening()
        listenJob?.cancel()
        listenJob = scope.launch {
            if (container.isLocalSendControllerInitialized) {
                combine(
                    container.appSettingsPreferences.settingsFlow,
                    container.localSendController.uiState
                ) { settings, ls ->
                    settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP) to ls.isReceiving
                }.collectLatest { (visible, receiving) ->
                    syncTile(visible, receiving)
                }
            } else {
                container.appSettingsPreferences.settingsFlow.collectLatest { settings ->
                    val receiving = container.isLocalSendControllerInitialized &&
                        container.localSendController.uiState.value.isReceiving
                    syncTile(settings.isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP), receiving)
                }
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
        val visible = container.appSettingsPreferences.settingsState.value
            .isFeatureVisible(AppFeature.LOCALSEND_LAN_DROP)
        if (!visible) {
            syncTile(featureVisible = false, isReceiving = false)
            return
        }
        val controller = container.localSendController
        val nextReceiving = !controller.uiState.value.isReceiving
        controller.setReceiveModeEnabled(nextReceiving)
        syncTile(featureVisible = true, isReceiving = nextReceiving)
        if (listenJob != null) {
            onStartListening()
        }
    }

    private fun syncTile(featureVisible: Boolean, isReceiving: Boolean) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_localsend_receive)
        tile.label = getString(R.string.qs_tile_localsend_label)
        when {
            !featureVisible -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.qs_tile_localsend_disabled)
            }
            isReceiving -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.qs_tile_localsend_on)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_localsend_off)
            }
        }
        tile.updateTile()
    }

    override fun onDestroy() {
        listenJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
