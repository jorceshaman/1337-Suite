package com.danielsapps.suite1337.core.system.maid

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.MainActivity
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Scheduled `WorkManager` maintenance worker for **System Maid & Cleaner**.
 * - Default mode (`SCAN_NOTIFY_ONLY`) scans enabled modules and posts a summary notification
 *   without deleting any file.
 * - `AUTO_CLEAN_SAFE_RULES` cleans ONLY user-selected safe `SystemCleaner` built-in rules
 *   while honoring all exclusions & `MaidSafetyGuard` invariants and pruning `thumbs.1337db`
 *   + `hashes.1337hash`.
 * - Every run reports live progress and terminal outcome into `UnifiedEditConversionRegistry`
 *   so **Transfers, Activity & Quotas Tabs 2 & 3** always show scheduled maintenance activity.
 */
class SystemMaidSchedulerWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? VideoEditorApplication ?: return Result.failure()
        val container = app.container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.FILE_EXPLORER) ||
            !settings.isFeatureVisible(AppFeature.SYSTEM_MAID)
        ) {
            return Result.success()
        }

        val config = container.systemMaidConfigRepository.awaitLoadedConfig()
        val primaryStorage = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()
        val jobId = "system_maid_sched_${UUID.randomUUID().toString().take(8)}"
        val cancelled = AtomicBoolean(false)
        val registry = container.unifiedEditConversionRegistry
        val notifController = container.editConversionNotificationController
        val jobLabel = applicationContext.getString(R.string.system_maid_sched_job_label)
        val totalSteps = config.schedule.enabledModules.size.coerceAtLeast(1)
        var doneSteps = 0

        notifController.startOrAdoptSession(
            sessionId = jobId,
            title = applicationContext.getString(R.string.system_maid_job_title, jobLabel),
            preferredNotificationId = EditConversionNotificationController.SYSTEM_MAID_NOTIFICATION_ID,
            onCancel = { cancelled.set(true) }
        )
        registry.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.SYSTEM_MAID,
                rootLabel = jobLabel,
                activePath = applicationContext.getString(R.string.system_maid_status_scanning),
                state = EditConversionJobState.RUNNING,
                percent = 5,
                unitsDone = 0,
                unitsTotal = totalSteps
            ),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() { cancelled.set(true) }
                override fun retry() {}
            }
        )

        val protectedContext = MaidProtectedContext(
            thumbnailsRootPath = settings.thumbnailsRootFolderPath,
            apkBackupFolderPath = settings.apkBackupFolderPath,
            recycleBinDirPath = File(applicationContext.filesDir, "recycle_bin").absolutePath,
            exclusions = config.exclusions
        )

        var foundItems = 0
        var reclaimableBytes = 0L
        var cleanedCount = 0
        var cleanedBytes = 0L

        return try {
            if (primaryStorage != null && primaryStorage.isDirectory) {
                runCatching {
                    StorageForecastEngine.recordDailyInternalSnapshot(
                        dao = container.appDatabase.storageSnapshotDao(),
                        storageDir = primaryStorage
                    )
                }
            }

            if (MaidModuleId.CORPSE_FINDER in config.schedule.enabledModules && !cancelled.get()) {
                val corpses = container.corpseFinderScanner.scan(
                    protectedContext = protectedContext,
                    includeShizuku = settings.explorerEnableShizuku,
                    includeRoot = settings.explorerEnableRoot
                )
                foundItems += corpses.size
                reclaimableBytes += corpses.sumOf { it.sizeBytes }
                doneSteps++
                publishProgress(registry, notifController, jobId, jobLabel, doneSteps, totalSteps)
            }

            if (MaidModuleId.APP_CLEANER in config.schedule.enabledModules && !cancelled.get()) {
                val caches = container.appCacheCleanerEngine.scan(protectedContext = protectedContext)
                foundItems += caches.size
                reclaimableBytes += caches.sumOf { it.displayBytes }
                doneSteps++
                publishProgress(registry, notifController, jobId, jobLabel, doneSteps, totalSteps)
            }

            if (MaidModuleId.SYSTEM_CLEANER in config.schedule.enabledModules && !cancelled.get()) {
                val roots = listOfNotNull(primaryStorage?.takeIf { it.isDirectory })
                val safeRules = if (config.schedule.mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES) {
                    config.schedule.autoCleanSafeRules.filter { it.safeForAutoClean }.toSet()
                } else {
                    config.enabledBuiltInRules
                }
                val findings = container.systemFilterCleanerEngine.scan(
                    roots = roots,
                    enabledBuiltInRules = safeRules,
                    customRules = if (config.schedule.mode == MaidScheduleMode.SCAN_NOTIFY_ONLY) {
                        config.customRules
                    } else emptyList(),
                    protectedContext = protectedContext
                )
                if (config.schedule.mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES && !cancelled.get()) {
                    val toClean = findings.filter { it.builtInRuleId in safeRules }
                    val thumbStore = if (container.isRemoteStorageCoordinatorInitialized) {
                        container.remoteStorageCoordinator.mirroredThumbDbStore
                    } else null
                    val summary = container.systemFilterCleanerEngine.cleanSelected(
                        selectedFindings = toClean,
                        protectedContext = protectedContext,
                        thumbDbStore = thumbStore
                    )
                    cleanedCount += summary.deletedCount
                    cleanedBytes += summary.reclaimedBytes
                } else {
                    foundItems += findings.size
                    reclaimableBytes += findings.sumOf { it.sizeBytes }
                }
                doneSteps++
                publishProgress(registry, notifController, jobId, jobLabel, doneSteps, totalSteps)
            }

            if (MaidModuleId.SQLITE_VACUUM in config.schedule.enabledModules && !cancelled.get()) {
                val folders = config.customSqliteFolders.map(::File).filter { it.isDirectory }
                val dbs = container.sqliteVacuumOptimizer.scanDatabases(
                    localFolders = folders,
                    protectedContext = protectedContext,
                    includeRootAppDatabases = config.includeRootSqliteDatabases && settings.explorerEnableRoot
                )
                foundItems += dbs.count { it.reclaimableBytes > 0L }
                reclaimableBytes += dbs.sumOf { it.reclaimableBytes }
                doneSteps++
                publishProgress(registry, notifController, jobId, jobLabel, doneSteps, totalSteps)
            }

            val summaryText = if (config.schedule.mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES) {
                applicationContext.getString(
                    R.string.system_maid_sched_summary_cleaned,
                    cleanedCount,
                    Formatter.formatShortFileSize(applicationContext, cleanedBytes)
                )
            } else {
                applicationContext.getString(
                    R.string.system_maid_sched_summary_found,
                    foundItems,
                    Formatter.formatShortFileSize(applicationContext, reclaimableBytes)
                )
            }

            container.systemMaidConfigRepository.updateSchedule(
                config.schedule.copy(
                    lastRunAtMs = System.currentTimeMillis(),
                    lastRunSummary = summaryText
                )
            )

            registry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.SYSTEM_MAID,
                    rootLabel = jobLabel,
                    activePath = summaryText,
                    state = if (cancelled.get()) EditConversionJobState.CANCELLED else EditConversionJobState.COMPLETED,
                    percent = 100,
                    unitsDone = doneSteps,
                    unitsTotal = totalSteps,
                    itemsDone = if (config.schedule.mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES) cleanedCount else foundItems,
                    itemsTotal = if (config.schedule.mode == MaidScheduleMode.AUTO_CLEAN_SAFE_RULES) cleanedCount else foundItems
                )
            )
            notifController.endSession(jobId)
            if (!cancelled.get()) {
                postSummaryNotification(summaryText)
            }
            Result.success()
        } catch (t: Throwable) {
            val errMsg = t.message ?: t.javaClass.simpleName
            registry.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.SYSTEM_MAID,
                    rootLabel = jobLabel,
                    activePath = errMsg,
                    state = EditConversionJobState.FAILED,
                    errorDetail = errMsg,
                    unitsDone = doneSteps,
                    unitsTotal = totalSteps
                )
            )
            notifController.endSession(jobId)
            Result.success()
        }
    }

    private fun publishProgress(
        registry: com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry,
        notifController: EditConversionNotificationController,
        jobId: String,
        label: String,
        done: Int,
        total: Int
    ) {
        val pct = ((done * 100) / total.coerceAtLeast(1)).coerceIn(5, 95)
        val text = applicationContext.getString(R.string.system_maid_job_progress, done, total)
        registry.publish(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.SYSTEM_MAID,
                rootLabel = label,
                activePath = text,
                state = EditConversionJobState.RUNNING,
                percent = pct,
                unitsDone = done,
                unitsTotal = total
            )
        )
        notifController.recordAndNotify(
            sessionId = jobId,
            percent = pct,
            detail = text,
            isForeground = false
        )
    }

    private fun postSummaryNotification(summary: String) {
        runCatching {
            MediaNotificationHelper(applicationContext).ensureChannelCreated()
            val launchIntent = Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_OPEN_ROUTE, "system_maid")
            }
            val pi = PendingIntent.getActivity(
                applicationContext,
                EditConversionNotificationController.SYSTEM_MAID_NOTIFICATION_ID,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(applicationContext, MediaNotificationHelper.CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle(applicationContext.getString(R.string.system_maid_sched_notif_title))
                .setContentText(summary)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                androidx.core.content.ContextCompat.checkSelfPermission(
                    applicationContext,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                return
            }
            NotificationManagerCompat.from(applicationContext)
                .notify(null, EditConversionNotificationController.SYSTEM_MAID_NOTIFICATION_ID, notif)
        }
    }
}

object SystemMaidWorkScheduler {
    const val UNIQUE_PERIODIC_WORK = "system_maid_periodic_maintenance"
    const val UNIQUE_RUN_NOW_WORK = "system_maid_run_now_maintenance"

    fun syncSchedule(context: Context, schedule: MaidScheduleConfig, isFeatureVisible: Boolean) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        if (!isFeatureVisible || schedule.frequency == MaidScheduleFrequency.OFF) {
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresCharging(schedule.requiresCharging)
            .setRequiresDeviceIdle(schedule.requiresDeviceIdle)
            .build()
        val req = PeriodicWorkRequestBuilder<SystemMaidSchedulerWorker>(
            schedule.frequency.intervalDays.coerceAtLeast(1L),
            TimeUnit.DAYS
        )
            .setConstraints(constraints)
            .build()
        wm.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            req
        )
    }

    fun runNowOnce(context: Context) {
        val wm = runCatching { WorkManager.getInstance(context) }.getOrNull() ?: return
        val req = OneTimeWorkRequestBuilder<SystemMaidSchedulerWorker>().build()
        wm.enqueueUniqueWork(UNIQUE_RUN_NOW_WORK, ExistingWorkPolicy.KEEP, req)
    }

    fun cancel(context: Context) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
            wm.cancelUniqueWork(UNIQUE_RUN_NOW_WORK)
        }
    }
}
