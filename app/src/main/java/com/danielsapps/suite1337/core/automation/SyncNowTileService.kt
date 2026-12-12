package com.danielsapps.suite1337.core.automation

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.remote.sync.FolderSyncWorkScheduler
import com.danielsapps.suite1337.core.remote.sync.toDomain
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Quick Settings Tile triggering immediate constrained `WorkManager` execution of all enabled
 * Folder Sync pairs (or opening Folder Sync when none exist).
 */
class SyncNowTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenJob: Job? = null

    private val container
        get() = (application as VideoEditorApplication).container

    override fun onStartListening() {
        super.onStartListening()
        listenJob?.cancel()
        listenJob = scope.launch {
            combine(
                container.appSettingsPreferences.settingsFlow,
                container.appDatabase.folderSyncDao().observeProfiles(),
                container.folderSyncEngine.activeProgressFlow
            ) { settings, profiles, progress ->
                Triple(
                    settings.isFeatureVisible(AppFeature.FOLDER_SYNC),
                    profiles.count { it.isEnabled },
                    progress != null
                )
            }.collectLatest { (visible, enabledCount, isRunning) ->
                syncTile(visible, enabledCount, isRunning)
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
        val settings = container.appSettingsPreferences.settingsState.value
        if (!settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) {
            syncTile(featureVisible = false, enabledCount = 0, isRunning = false)
            return
        }
        scope.launch {
            val enabledProfiles = withContext(Dispatchers.IO) {
                container.appDatabase.folderSyncDao().getAllProfiles()
                    .map { it.toDomain() }
                    .filter { it.isEnabled }
            }
            if (enabledProfiles.isEmpty()) {
                openFolderSyncScreen()
            } else {
                enabledProfiles.forEach { profile ->
                    FolderSyncWorkScheduler.enqueueImmediateSync(
                        context = this@SyncNowTileService,
                        profile = profile,
                        globalAllowMobileData = settings.allowMobileDataTransfers,
                        isManualTrigger = true
                    )
                }
                syncTile(featureVisible = true, enabledCount = enabledProfiles.size, isRunning = true)
            }
        }
    }

    private fun openFolderSyncScreen() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(MainActivity.EXTRA_OPEN_ROUTE, "folder_sync")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                1004,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            runCatching { startActivityAndCollapse(pi) }
        } else {
            startTileActivityLegacy(openIntent)
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startTileActivityLegacy(intent: Intent) {
        runCatching { startActivityAndCollapse(intent) }
    }

    private fun syncTile(featureVisible: Boolean, enabledCount: Int, isRunning: Boolean) {
        val tile = qsTile ?: return
        tile.icon = Icon.createWithResource(this, R.drawable.ic_qs_sync_now)
        tile.label = getString(R.string.qs_tile_sync_now_label)
        when {
            !featureVisible -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.subtitle = getString(R.string.qs_tile_sync_now_disabled)
            }
            isRunning -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = getString(R.string.qs_tile_sync_now_running)
            }
            enabledCount == 0 -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_sync_now_no_pairs)
            }
            else -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = getString(R.string.qs_tile_sync_now_ready)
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
