package com.danielsapps.suite1337.ui.music.booster

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterRuntimeState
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
 * Quick Settings Tile toggling the Live Multi-Band Media Leveler (`Off` <-> last active preset)
 * directly over any playing video or streaming app from Android's Quick Settings shade.
 *
 * Pruned cleanly via `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)` whenever
 * `AppFeature.VOLUME_BOOSTER` is hidden in `hiddenFeatureIds`.
 */
class MediaLevelerTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenJob: Job? = null

    private val container
        get() = (application as VideoEditorApplication).container

    override fun onStartListening() {
        super.onStartListening()
        listenJob?.cancel()
        listenJob = scope.launch {
            combine(
                container.volumeBoosterEngine.state,
                container.appSettingsPreferences.settingsFlow
            ) { snap, settings ->
                snap to settings.isFeatureVisible(AppFeature.VOLUME_BOOSTER)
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

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val isVisible = container.appSettingsPreferences.settingsState.value
            .isFeatureVisible(AppFeature.VOLUME_BOOSTER)
        if (!isVisible) {
            syncTile(container.volumeBoosterEngine.state.value, featureVisible = false)
            return
        }
        container.volumeBoosterEngine.toggleQuickLeveler()
        syncTile(container.volumeBoosterEngine.state.value, featureVisible = true)
    }

    override fun onDestroy() {
        listenJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun syncTile(snap: VolumeBoosterRuntimeState, featureVisible: Boolean) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_media_leveler)
        tile.label = getString(R.string.leveler_qs_tile_label)
        when {
            !featureVisible -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.leveler_qs_tile_disabled)
            }
            snap.levelerMode != LiveLevelerMode.OFF -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(snap.levelerMode.shortLabelRes)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.leveler_qs_tile_off)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MediaLevelerTileService::class.java)
                )
            }
        }

        fun setComponentEnabled(context: Context, enabled: Boolean) {
            val appCtx = context.applicationContext
            val component = ComponentName(appCtx, MediaLevelerTileService::class.java)
            val targetState = if (enabled) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            runCatching {
                if (appCtx.packageManager.getComponentEnabledSetting(component) != targetState) {
                    appCtx.packageManager.setComponentEnabledSetting(
                        component,
                        targetState,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
        }
    }
}
