package com.danielsapps.suite1337.core.di

import android.content.Context
import com.danielsapps.suite1337.core.cast.UnifiedCastSessionController
import com.danielsapps.suite1337.core.radio.InternetRadioRepository
import com.danielsapps.suite1337.core.radio.RadioBrowserClient
import com.danielsapps.suite1337.core.radio.RadioDataUsageTracker
import com.danielsapps.suite1337.core.radio.alarm.RadioAlarmCoordinator
import com.danielsapps.suite1337.core.radio.dvr.LiveStreamDvrManager
import com.danielsapps.suite1337.core.radio.schedule.RadioScheduleCoordinator
import kotlinx.coroutines.CoroutineScope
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
        RadioBrowserClient(appVersionName = versionName)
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
