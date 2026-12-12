package com.danielsapps.suite1337.core.music.podcasts

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import java.util.concurrent.TimeUnit

/**
 * Constrained background `WorkManager` worker (never a background `dataSync` FGS) that:
 * 1. Runs optional gPodder / Nextcloud gPodder Sync when configured.
 * 2. Refreshes subscribed RSS feeds with conditional ETag headers.
 * 3. Auto-downloads new episodes if enabled.
 * 4. Prunes played episode downloads past the user's configured retention window.
 */
class PodcastAutoSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.failure()
        val container = app.container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.PODCASTS)) {
            PodcastWorkScheduler.cancel(applicationContext)
            return Result.success()
        }
        val subscribed = runCatching { container.appDatabase.podcastDao().getSubscribedShows() }
            .getOrDefault(emptyList())
        if (subscribed.isEmpty()) return Result.success()

        if (!isStopped) {
            runCatching { container.gpodderSyncEngine.syncNow() }
        }
        if (!isStopped) {
            runCatching { container.podcastRepository.refreshAllShows(isStopped = { isStopped }) }
        }
        if (!isStopped && settings.podcastAutoDownloadOnWifi) {
            runCatching { container.podcastRepository.autoDownloadNewEpisodes(isStopped = { isStopped }) }
        }
        if (!isStopped) {
            runCatching { container.podcastRepository.prunePlayedDownloads() }
        }
        return Result.success()
    }
}

object PodcastWorkScheduler {
    const val PERIODIC_WORK_NAME = "suite1337_podcast_auto_sync"

    fun syncPeriodicSchedule(
        context: Context,
        enabled: Boolean,
        intervalHours: Int,
        allowMobileData: Boolean,
        requiresCharging: Boolean
    ) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!enabled || intervalHours <= 0) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (allowMobileData) NetworkType.CONNECTED else NetworkType.UNMETERED)
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(requiresCharging)
            .build()
        val request = PeriodicWorkRequestBuilder<PodcastAutoSyncWorker>(
            intervalHours.toLong().coerceIn(1L, 24L),
            TimeUnit.HOURS
        )
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun cancel(context: Context) {
        runCatching { WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME) }
    }
}
