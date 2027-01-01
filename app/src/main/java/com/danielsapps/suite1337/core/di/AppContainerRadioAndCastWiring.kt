package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.media.booster.LiveLevelerConfig
import com.danielsapps.suite1337.core.media.booster.LiveLevelerMode
import com.danielsapps.suite1337.core.media.booster.VolumeBoostCurve
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterConfig
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterEngine
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterMath
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterService
import com.danielsapps.suite1337.core.media.booster.VolumeBoosterTileService
import com.danielsapps.suite1337.core.media.dsp.AudioOutputRouteMonitor
import com.danielsapps.suite1337.core.player.isCurrentTrackVideo
import com.danielsapps.suite1337.core.player.syncLiveLevelerToPlayer
import com.danielsapps.suite1337.ui.music.booster.MediaLevelerTileService
import com.danielsapps.suite1337.core.radio.InternetRadioRepository
import com.danielsapps.suite1337.core.radio.RadioBrowserClient
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
import com.danielsapps.suite1337.core.radio.RadioFacetDiskCache
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import com.danielsapps.suite1337.core.radio.dvr.LiveStreamDvrManager
import com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator
import com.danielsapps.suite1337.core.settings.AppFeature
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class AppContainerRadioAndCastWiring(
    private val appContext: Context,
    private val maintenanceScope: CoroutineScope,
    private val host: AppContainer
) {
    val radioBrowserClientLazy = lazy {
        val versionName = runCatching {
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "1.0"
        RadioBrowserClient(
            appVersionName = versionName,
            facetCacheFile = File(appContext.filesDir, RadioFacetDiskCache.DEFAULT_FILE_NAME)
        )
    }
    val radioBrowserClient: RadioBrowserClient get() = radioBrowserClientLazy.value
    val radioUserAgent: String get() = radioBrowserClient.userAgent

    val radioDataUsageTrackerLazy = lazy {
        RadioDataUsageTracker(
            usageDao = host.appDatabase.serviceUsageDao(),
            transportProvider = RadioDataUsageTracker.androidTransportProvider(appContext),
            scope = maintenanceScope
        ).also { tracker ->
            maintenanceScope.launch {
                if (appContext.getDatabasePath(com.danielsapps.suite1337.data.local.AppDatabase.DB_NAME).exists()) {
                    runCatching { tracker.hydrateFromDao() }
                }
            }
        }
    }
    val radioDataUsageTracker: RadioDataUsageTracker get() = radioDataUsageTrackerLazy.value

    val internetRadioRepository: InternetRadioRepository by lazy {
        InternetRadioRepository(
            radioDao = host.appDatabase.internetRadioDao(),
            radioBrowserClient = radioBrowserClient,
            navidromeDao = host.appDatabase.navidromeDao()
        )
    }

    val liveStreamDvrManagerLazy = lazy {
        LiveStreamDvrManager(
            context = appContext,
            editConversionRegistry = host.unifiedEditConversionRegistry
        )
    }
    val liveStreamDvrManager: LiveStreamDvrManager get() = liveStreamDvrManagerLazy.value
    val isLiveStreamDvrManagerInitialized: Boolean get() = liveStreamDvrManagerLazy.isInitialized()

    val radioScheduleCoordinatorLazy = lazy {
        RadioScheduleCoordinator(
            context = appContext,
            radioDao = host.appDatabase.internetRadioDao()
        )
    }
    val radioScheduleCoordinator: RadioScheduleCoordinator get() = radioScheduleCoordinatorLazy.value
    val isRadioScheduleCoordinatorInitialized: Boolean get() = radioScheduleCoordinatorLazy.isInitialized()

    val radioAlarmCoordinatorLazy = lazy {
        RadioAlarmCoordinator(
            context = appContext,
            radioDao = host.appDatabase.internetRadioDao()
        )
    }
    val radioAlarmCoordinator: RadioAlarmCoordinator get() = radioAlarmCoordinatorLazy.value
    val isRadioAlarmCoordinatorInitialized: Boolean get() = radioAlarmCoordinatorLazy.isInitialized()

    val unifiedCastSessionControllerLazy = lazy {
        UnifiedCastSessionController(
            context = appContext,
            dlnaController = host.dlnaCastSessionController
        )
    }
    val unifiedCastSessionController: UnifiedCastSessionController get() = unifiedCastSessionControllerLazy.value
    val isUnifiedCastSessionControllerInitialized: Boolean get() = unifiedCastSessionControllerLazy.isInitialized()

    private var inAppRouteMonitor: AudioOutputRouteMonitor? = null
    private var inAppRouteMonitorJob: Job? = null

    val volumeBoosterEngineLazy = lazy {
        VolumeBoosterEngine(
            ownPackageName = appContext.packageName,
            onPersistConfig = { cfg ->
                maintenanceScope.launch {
                    runCatching {
                        host.appSettingsPreferences.saveVolumeBoosterConfig(
                            boostPercent = cfg.boostPercent,
                            maxCapPercent = cfg.maxAllowedBoostPercent,
                            curveName = cfg.curve.name,
                            boostExternalApps = cfg.boostExternalApps,
                            antiClipLimiterEnabled = cfg.antiClipLimiterEnabled,
                            autoResetOnHeadsetConnect = cfg.autoResetOnHeadsetConnect,
                            perOutputBoostMemoryEnabled = cfg.perOutputBoostMemoryEnabled,
                            savedPerOutputJson = VolumeBoosterMath.serializePerOutputMap(cfg.savedBoostByOutputRoute),
                            safetyWarningAccepted = cfg.safetyWarningAccepted,
                            highCapWarningAccepted = cfg.highCapWarningAccepted,
                            lastNonZeroBoostPercent = cfg.lastNonZeroBoostPercent,
                            levelerMode = cfg.levelerMode.name,
                            lastActiveLevelerMode = cfg.lastActiveLevelerMode.name,
                            levelerStrengthPercent = cfg.levelerStrengthPercent,
                            voiceClarityLift = cfg.voiceClarityLift,
                            autoEnableLevelerForInAppVideos = cfg.autoEnableLevelerForInAppVideos,
                            levelerExcludedPackages = cfg.levelerExcludedPackages
                        )
                    }
                }
            },
            onSyncService = { shouldRun ->
                VolumeBoosterService.syncRunning(appContext, shouldRun)
                val snap = volumeBoosterEngine.state.value
                syncInAppRouteMonitor(
                    shouldRun = !shouldRun && (snap.boostPercent > 0 || snap.inViewerBoostPercent > 0)
                )
            },
            onTileRefresh = {
                VolumeBoosterTileService.requestTileRefresh(appContext)
                MediaLevelerTileService.requestTileRefresh(appContext)
            },
            onUnifiedStateChanged = { snap ->
                val isFolderVideo = host.folderAudioSessionController.isCurrentTrackVideo()
                val effMode = when {
                    snap.levelerMode != LiveLevelerMode.OFF -> snap.levelerMode
                    isFolderVideo && snap.config.autoEnableLevelerForInAppVideos ->
                        snap.config.lastActiveLevelerMode.takeIf { it != LiveLevelerMode.OFF }
                            ?: LiveLevelerMode.MOVIE_NIGHT
                    else -> LiveLevelerMode.OFF
                }
                host.playbackAudioEffectsController.syncExternalLevelerAndBoost(
                    mode = effMode,
                    strengthPercent = snap.config.levelerStrengthPercent,
                    voiceClarityLift = snap.config.voiceClarityLift,
                    boostGainMb = snap.effectiveGainMillibels,
                    antiClipEnabled = snap.config.antiClipLimiterEnabled
                )
                host.folderAudioSessionController.syncLiveLevelerToPlayer(
                    config = LiveLevelerConfig(
                        mode = effMode,
                        strengthPercent = snap.config.levelerStrengthPercent,
                        voiceClarityLift = snap.config.voiceClarityLift
                    ),
                    hardwareDpActive = host.playbackAudioEffectsController.state.value.isAttachedToHardwareSession
                )
            }
        ).also { engine ->
            val (curSessionId, curPlaying) = host.playbackAudioEffectsController.currentSessionSnapshot()
            if (curPlaying && curSessionId > 0) {
                engine.attachInAppSession(
                    sourceTag = "folder_audio_session",
                    sessionId = curSessionId,
                    isPlaying = true,
                    isVideo = host.folderAudioSessionController.isCurrentTrackVideo(),
                    delegatedToPlaybackEffects = true
                )
            }
            maintenanceScope.launch {
                val s = runCatching { host.appSettingsPreferences.awaitLoadedSettings() }
                    .getOrDefault(host.appSettingsPreferences.settingsState.value)
                engine.hydrateConfig(
                    hydrated = VolumeBoosterConfig(
                        boostPercent = s.volumeBoosterBoostPercent,
                        maxAllowedBoostPercent = s.volumeBoosterMaxCapPercent,
                        curve = VolumeBoostCurve.fromStored(s.volumeBoosterCurve),
                        boostExternalApps = s.volumeBoosterExternalApps,
                        antiClipLimiterEnabled = s.volumeBoosterAntiClipEnabled,
                        autoResetOnHeadsetConnect = s.volumeBoosterAutoResetHeadset,
                        perOutputBoostMemoryEnabled = s.volumeBoosterPerOutputMemory,
                        savedBoostByOutputRoute = VolumeBoosterMath.deserializePerOutputMap(s.volumeBoosterSavedPerOutputJson),
                        safetyWarningAccepted = s.volumeBoosterSafetyAccepted,
                        highCapWarningAccepted = s.volumeBoosterHighCapAccepted,
                        lastNonZeroBoostPercent = s.volumeBoosterLastNonZeroPercent,
                        levelerMode = LiveLevelerMode.fromStored(s.volumeBoosterLevelerMode),
                        lastActiveLevelerMode = LiveLevelerMode.fromStored(s.volumeBoosterLastActiveLevelerMode)
                            .takeIf { it != LiveLevelerMode.OFF } ?: LiveLevelerMode.MOVIE_NIGHT,
                        levelerStrengthPercent = s.volumeBoosterLevelerStrengthPercent,
                        voiceClarityLift = s.volumeBoosterVoiceClarityLift,
                        autoEnableLevelerForInAppVideos = s.volumeBoosterAutoVideoLeveler,
                        levelerExcludedPackages = s.volumeBoosterExcludedPackages
                    ),
                    isFeatureVisible = s.isFeatureVisible(AppFeature.VOLUME_BOOSTER)
                )
            }
        }
    }
    val volumeBoosterEngine: VolumeBoosterEngine get() = volumeBoosterEngineLazy.value
    val isVolumeBoosterEngineInitialized: Boolean get() = volumeBoosterEngineLazy.isInitialized()

    fun onPlaybackAudioSessionChanged(sessionId: Int, isPlaying: Boolean) {
        val s = host.appSettingsPreferences.settingsState.value
        val needsWake = isVolumeBoosterEngineInitialized ||
            s.volumeBoosterBoostPercent > 0 ||
            !s.volumeBoosterLevelerMode.equals("OFF", ignoreCase = true) ||
            s.volumeBoosterAutoVideoLeveler
        if (!needsWake) return
        volumeBoosterEngine.attachInAppSession(
            sourceTag = "folder_audio_session",
            sessionId = sessionId,
            isPlaying = isPlaying,
            isVideo = host.folderAudioSessionController.isCurrentTrackVideo(),
            delegatedToPlaybackEffects = true
        )
    }

    fun syncVolumeBoosterFeatureVisibility(visible: Boolean) {
        MediaLevelerTileService.setComponentEnabled(appContext, visible)
        if (!visible) {
            disableHiddenVolumeBooster()
        } else if (isVolumeBoosterEngineInitialized) {
            volumeBoosterEngine.setFeatureVisible(true)
        }
        VolumeBoosterTileService.requestTileRefresh(appContext)
        MediaLevelerTileService.requestTileRefresh(appContext)
    }

    fun disableHiddenVolumeBooster() {
        MediaLevelerTileService.setComponentEnabled(appContext, false)
        if (isVolumeBoosterEngineInitialized) {
            volumeBoosterEngine.setFeatureVisible(false)
        } else {
            VolumeBoosterService.syncRunning(appContext, false)
        }
        syncInAppRouteMonitor(shouldRun = false)
    }

    private fun syncInAppRouteMonitor(shouldRun: Boolean) {
        if (!shouldRun) {
            inAppRouteMonitorJob?.cancel()
            inAppRouteMonitorJob = null
            inAppRouteMonitor?.stop()
            inAppRouteMonitor = null
            return
        }
        if (inAppRouteMonitor != null) return
        val monitor = AudioOutputRouteMonitor(appContext)
        monitor.start()
        inAppRouteMonitor = monitor
        inAppRouteMonitorJob = maintenanceScope.launch {
            monitor.activeRoute.collectLatest { route ->
                if (isVolumeBoosterEngineInitialized) {
                    volumeBoosterEngine.onOutputRouteChanged(route.type)
                }
            }
        }
    }

    suspend fun cancelDisabledRadioFeatures() {
        if (isLiveStreamDvrManagerInitialized) liveStreamDvrManager.stopAllRecordings()
        if (isRadioAlarmCoordinatorInitialized || host.isAppDatabaseInitialized) {
            runCatching { radioAlarmCoordinator.cancelAllAlarms() }
        }
        if (isRadioScheduleCoordinatorInitialized || host.isAppDatabaseInitialized) {
            runCatching { radioScheduleCoordinator.cancelAllScheduled() }
        }
    }

    fun onAppStopped(cryptomatorWasUnlocked: Boolean) {
        if (isUnifiedCastSessionControllerInitialized) {
            unifiedCastSessionController.onAppStopped(lockPrivateStreams = cryptomatorWasUnlocked)
        }
    }
}
