package com.danielsapps.suite1337.core.backup.telephony

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import java.util.concurrent.TimeUnit

/**
 * Scheduled & immediate `WorkManager` worker executing SMS, MMS, RCS & Call Log backups
 * under `FOREGROUND_SERVICE_TYPE_DATA_SYNC`, checking `hiddenFeatureIds` before executing.
 */
class TelephonyBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.failure()
        val settings = app.container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.SMS_CALL_BACKUP)
        ) {
            return Result.success()
        }
        val title = applicationContext.getString(R.string.telephony_backup_job_default_title)
        runCatching {
            setForeground(createForegroundInfo(title))
        }
        val summary = app.container.telephonyBackupCoordinator.runScheduledBackup()
        return if (summary.targetsFailed > 0 && summary.targetsUploaded == 0 && runAttemptCount < 2) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    private fun createForegroundInfo(title: String): ForegroundInfo {
        MediaNotificationHelper(applicationContext).ensureChannelCreated()
        val notif = NotificationCompat.Builder(applicationContext, MediaNotificationHelper.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, 0, true)
            .build()
        return ForegroundInfo(
            EditConversionNotificationController.TELEPHONY_BACKUP_NOTIFICATION_ID,
            notif,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }
}

object TelephonyBackupWorkScheduler {
    private const val UNIQUE_PERIODIC = "telephony_backup_periodic"
    private const val UNIQUE_NOW = "telephony_backup_run_now"

    fun syncSchedule(
        context: Context,
        config: TelephonyBackupConfig,
        isFeatureVisible: Boolean
    ) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!isFeatureVisible || config.scheduleCadence == TelephonyScheduleCadence.OFF) {
            runCatching { wm.cancelUniqueWork(UNIQUE_PERIODIC) }
            return
        }
        val intervalHours = when (config.scheduleCadence) {
            TelephonyScheduleCadence.EVERY_N_HOURS -> config.scheduleIntervalHours.coerceIn(1, 168).toLong()
            TelephonyScheduleCadence.DAILY -> 24L
            TelephonyScheduleCadence.WEEKLY -> 168L
            TelephonyScheduleCadence.OFF -> return
        }
        val req = PeriodicWorkRequestBuilder<TelephonyBackupWorker>(intervalHours, TimeUnit.HOURS)
            .setConstraints(buildConstraints(config))
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun enqueueRunNow(context: Context, config: TelephonyBackupConfig) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val req = OneTimeWorkRequestBuilder<TelephonyBackupWorker>()
            .setConstraints(buildConstraints(config))
            .build()
        wm.enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel(context: Context) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(UNIQUE_PERIODIC)
            wm.cancelUniqueWork(UNIQUE_NOW)
        }
    }

    private fun buildConstraints(config: TelephonyBackupConfig): Constraints {
        val netType = when {
            config.hasRemoteTarget && config.requireWifiForRemote -> NetworkType.UNMETERED
            config.hasRemoteTarget -> NetworkType.CONNECTED
            else -> NetworkType.NOT_REQUIRED
        }
        return Constraints.Builder()
            .setRequiredNetworkType(netType)
            .setRequiresCharging(config.requireCharging)
            .build()
    }
}
