package com.danielsapps.suite1337.core.system.appbackup

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper

/**
 * Constrained `WorkManager` worker executing single, batch, incremental, or auto-update APK
 * backups with `FOREGROUND_SERVICE_TYPE_DATA_SYNC` and automatic retry on transient remote faults.
 */
class AppBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.failure()
        val settings = app.container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.APP_MANAGER)) return Result.success()

        val mode = inputData.getString(KEY_MODE).orEmpty()
        val pkgs = inputData.getStringArray(KEY_PACKAGES).orEmpty().filter { it.isNotBlank() }
        val label = inputData.getString(KEY_JOB_LABEL)?.takeIf { it.isNotBlank() }
            ?: applicationContext.getString(R.string.app_backup_job_default_label)

        runCatching {
            setForeground(createForegroundInfo(label))
        }

        val summary = when (mode) {
            MODE_INCREMENTAL -> app.container.appBackupCoordinator.backUpIncrementalChangedOrMissing(
                includeSystemApps = inputData.getBoolean(KEY_INCLUDE_SYSTEM, false)
            )
            else -> app.container.appBackupCoordinator.backUpPackages(pkgs, jobLabel = label)
        }
        return if (summary.failedCount > 0 && summary.succeededCount == 0 && runAttemptCount < 2) {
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
            EditConversionNotificationController.APP_BACKUP_NOTIFICATION_ID,
            notif,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    companion object {
        const val KEY_MODE = "mode"
        const val KEY_PACKAGES = "packages"
        const val KEY_JOB_LABEL = "job_label"
        const val KEY_INCLUDE_SYSTEM = "include_system"
        const val MODE_PACKAGES = "packages"
        const val MODE_INCREMENTAL = "incremental"
    }
}

object AppBackupWorkScheduler {
    private const val TAG_AUTO = "app_auto_backup"
    private const val UNIQUE_PREFIX_AUTO = "app_auto_backup_"
    private const val UNIQUE_BATCH = "app_manual_backup_batch"

    fun enqueuePackagesBackup(
        context: Context,
        packageNames: List<String>,
        isRemoteDestination: Boolean,
        requireWifiForRemote: Boolean,
        jobLabel: String
    ) {
        if (packageNames.isEmpty()) return
        val data = Data.Builder()
            .putString(AppBackupWorker.KEY_MODE, AppBackupWorker.MODE_PACKAGES)
            .putStringArray(AppBackupWorker.KEY_PACKAGES, packageNames.toTypedArray())
            .putString(AppBackupWorker.KEY_JOB_LABEL, jobLabel)
            .build()
        val req = OneTimeWorkRequestBuilder<AppBackupWorker>()
            .setInputData(data)
            .setConstraints(buildConstraints(isRemoteDestination, requireWifiForRemote))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_BATCH, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun enqueueIncrementalBackup(
        context: Context,
        isRemoteDestination: Boolean,
        requireWifiForRemote: Boolean,
        includeSystemApps: Boolean = false,
        jobLabel: String = "Incremental App Backup"
    ) {
        val data = Data.Builder()
            .putString(AppBackupWorker.KEY_MODE, AppBackupWorker.MODE_INCREMENTAL)
            .putBoolean(AppBackupWorker.KEY_INCLUDE_SYSTEM, includeSystemApps)
            .putString(AppBackupWorker.KEY_JOB_LABEL, jobLabel)
            .build()
        val req = OneTimeWorkRequestBuilder<AppBackupWorker>()
            .setInputData(data)
            .setConstraints(buildConstraints(isRemoteDestination, requireWifiForRemote))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_BATCH, ExistingWorkPolicy.KEEP, req)
    }

    fun enqueueAutoBackupForPackage(
        context: Context,
        packageName: String,
        isRemoteDestination: Boolean,
        requireWifiForRemote: Boolean
    ) {
        if (packageName.isBlank()) return
        val data = Data.Builder()
            .putString(AppBackupWorker.KEY_MODE, AppBackupWorker.MODE_PACKAGES)
            .putStringArray(AppBackupWorker.KEY_PACKAGES, arrayOf(packageName))
            .putString(AppBackupWorker.KEY_JOB_LABEL, "Auto-Backup: $packageName")
            .build()
        val req = OneTimeWorkRequestBuilder<AppBackupWorker>()
            .setInputData(data)
            .addTag(TAG_AUTO)
            .setConstraints(buildConstraints(isRemoteDestination, requireWifiForRemote))
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("$UNIQUE_PREFIX_AUTO$packageName", ExistingWorkPolicy.REPLACE, req)
    }

    fun cancelAllAutoBackups(context: Context) {
        runCatching { WorkManager.getInstance(context).cancelAllWorkByTag(TAG_AUTO) }
    }

    private fun buildConstraints(isRemote: Boolean, requireWifiForRemote: Boolean): Constraints {
        val netType = when {
            isRemote && requireWifiForRemote -> NetworkType.UNMETERED
            isRemote -> NetworkType.CONNECTED
            else -> NetworkType.NOT_REQUIRED
        }
        return Constraints.Builder()
            .setRequiredNetworkType(netType)
            .build()
    }
}
