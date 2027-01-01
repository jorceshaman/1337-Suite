package com.danielsapps.suite1337.core.media.booster

import android.annotation.SuppressLint
import android.app.PendingIntent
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
 * Quick Settings Tile for 1-tap Volume Booster toggle (`Off` vs. last non-zero boost percentage).
 * Opens `VolumeBoosterScreen` when the one-time hearing/speaker safety notice has not been accepted.
 */
class VolumeBoosterTileService : TileService() {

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

    override fun onClick() {
        super.onClick()
        val isVisible = container.appSettingsPreferences.settingsState.value
            .isFeatureVisible(AppFeature.VOLUME_BOOSTER)
        if (!isVisible) {
            syncTile(container.volumeBoosterEngine.state.value, featureVisible = false)
            return
        }
        val toggled = container.volumeBoosterEngine.toggleQuickBoost()
        if (!toggled) {
            val openIntent = Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "volume_booster")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    1006,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                runCatching { startActivityAndCollapse(pi) }
            } else {
                startTileActivityLegacy(openIntent)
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

    private fun syncTile(snap: VolumeBoosterRuntimeState, featureVisible: Boolean) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_volume_booster)
        tile.label = getString(R.string.booster_qs_tile_label)
        when {
            !featureVisible -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.booster_qs_tile_disabled)
            }
            snap.isActive -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(
                    R.string.booster_qs_tile_active_sub,
                    snap.boostPercent,
                    VolumeBoosterMath.formatGainDb(snap.effectiveGainMillibels)
                )
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.booster_qs_tile_off)
            }
        }
        tile.updateTile()
    }

    companion object {
        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, VolumeBoosterTileService::class.java)
                )
            }
        }
    }
}
