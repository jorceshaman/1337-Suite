package com.danielsapps.suite1337.core.remote.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

object FolderSyncWorkScheduler {
    const val KEY_PROFILE_ID = "KEY_PROFILE_ID"
    const val KEY_PROFILE_NAME = "KEY_PROFILE_NAME"
    const val KEY_CELLULAR_OVERRIDE = "KEY_CELLULAR_OVERRIDE"
    const val KEY_APPROVE_CIRCUIT_BREAKER = "KEY_APPROVE_CIRCUIT_BREAKER"
    const val KEY_IS_PERIODIC = "KEY_IS_PERIODIC"

    const val KEY_PROGRESS_COMPLETED = "completed_items"
    const val KEY_PROGRESS_TOTAL = "total_items"
    const val KEY_PROGRESS_BYTES = "bytes_transferred"
    const val KEY_PROGRESS_TOTAL_BYTES = "total_bytes"
    const val KEY_PROGRESS_DETAIL = "detail"
    const val KEY_PROGRESS_PROFILE_ID = "profile_id"
    const val KEY_PROGRESS_PROFILE_NAME = "profile_name"

    const val TAG_FOLDER_SYNC = "suite1337_folder_sync"
    const val TAG_IMMEDIATE_SYNC = "suite1337_folder_sync_immediate"
    const val TAG_PROFILE_PREFIX = "folder_sync_profile:"

    fun profileTag(profileId: String): String = "$TAG_PROFILE_PREFIX$profileId"

    fun uniqueImmediateWorkName(profileId: String): String = "folder_sync_now_$profileId"

    fun uniquePeriodicWorkName(profileId: String): String = "folder_sync_periodic_$profileId"

    fun buildConstraints(
        profile: SyncProfile,
        globalAllowMobileData: Boolean,
        forceCellularOverride: Boolean = false
    ): Constraints {
        val allowMobile = forceCellularOverride || (profile.allowMobileData && globalAllowMobileData)
        val networkType = if (allowMobile) NetworkType.CONNECTED else NetworkType.UNMETERED
        return Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresCharging(profile.requiresCharging)
            .setRequiresBatteryNotLow(profile.requiresBatteryNotLow)
            .setRequiresStorageNotLow(true)
            .build()
    }

    fun syncProfilePeriodicWork(
        context: Context,
        profile: SyncProfile,
        globalAllowMobileData: Boolean
    ) {
        val wm = WorkManager.getInstance(context)
        val workName = uniquePeriodicWorkName(profile.profileId)
        if (!profile.isEnabled || profile.scheduleIntervalMinutes < 15) {
            wm.cancelUniqueWork(workName)
            return
        }

        val intervalMinutes = profile.scheduleIntervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<FolderSyncWorker>(intervalMinutes, TimeUnit.MINUTES)
            .setConstraints(buildConstraints(profile, globalAllowMobileData))
            .setInputData(
                workDataOf(
                    KEY_PROFILE_ID to profile.profileId,
                    KEY_PROFILE_NAME to profile.name,
                    KEY_IS_PERIODIC to true
                )
            )
            .addTag(TAG_FOLDER_SYNC)
            .addTag(TAG_IMMEDIATE_SYNC)
            .addTag(profileTag(profile.profileId))
            .build()

        wm.enqueueUniquePeriodicWork(
            workName,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun buildImmediateConstraints(
        profile: SyncProfile,
        globalAllowMobileData: Boolean,
        forceCellularOverride: Boolean = false,
        respectPowerConstraints: Boolean = false
    ): Constraints {
        if (respectPowerConstraints) {
            return buildConstraints(
                profile = profile,
                globalAllowMobileData = globalAllowMobileData,
                forceCellularOverride = forceCellularOverride
            )
        }
        return Constraints.Builder()
            .setRequiredNetworkType(
                if (forceCellularOverride || (profile.allowMobileData && globalAllowMobileData)) {
                    NetworkType.CONNECTED
                } else {
                    NetworkType.UNMETERED
                }
            )
            .setRequiresStorageNotLow(true)
            .build()
    }

    fun enqueueImmediateSync(
        context: Context,
        profile: SyncProfile,
        globalAllowMobileData: Boolean,
        forceCellularOverride: Boolean = false,
        approveCircuitBreakerOnce: Boolean = false,
        isManualTrigger: Boolean = true
    ): String {
        val wm = WorkManager.getInstance(context)
        val respectPower = !isManualTrigger && !approveCircuitBreakerOnce
        val constraints = buildImmediateConstraints(
            profile = profile,
            globalAllowMobileData = globalAllowMobileData,
            forceCellularOverride = forceCellularOverride,
            respectPowerConstraints = respectPower
        )

        val request = OneTimeWorkRequestBuilder<FolderSyncWorker>()
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    KEY_PROFILE_ID to profile.profileId,
                    KEY_PROFILE_NAME to profile.name,
                    KEY_CELLULAR_OVERRIDE to forceCellularOverride,
                    KEY_APPROVE_CIRCUIT_BREAKER to approveCircuitBreakerOnce,
                    KEY_IS_PERIODIC to false
                )
            )
            .addTag(TAG_FOLDER_SYNC)
            .addTag(TAG_IMMEDIATE_SYNC)
            .addTag(profileTag(profile.profileId))
            .build()

        wm.enqueueUniqueWork(
            uniqueImmediateWorkName(profile.profileId),
            ExistingWorkPolicy.REPLACE,
            request
        )
        return request.id.toString()
    }

    fun cancelProfileSync(context: Context, profileId: String) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(uniqueImmediateWorkName(profileId))
        wm.cancelUniqueWork(uniquePeriodicWorkName(profileId))
    }

    fun cancelImmediateSync(context: Context, profileId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueImmediateWorkName(profileId))
    }

    fun resyncAllPeriodicWorks(
        context: Context,
        profiles: List<SyncProfile>,
        globalAllowMobileData: Boolean
    ) {
        profiles.forEach { profile ->
            syncProfilePeriodicWork(context, profile, globalAllowMobileData)
        }
    }
}

/**
 * Standard constrained `WorkManager` worker running [FolderSyncEngine] without promoting to a
 * `dataSync` foreground service, preserving Android 15/16's 6-hour rolling 24h FGS budget and
 * honoring `isStopped` checkpointing.
 */
class FolderSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val profileId = inputData.getString(FolderSyncWorkScheduler.KEY_PROFILE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure()
        val forceCellular = inputData.getBoolean(FolderSyncWorkScheduler.KEY_CELLULAR_OVERRIDE, false)
        val approveCircuitBreaker = inputData.getBoolean(FolderSyncWorkScheduler.KEY_APPROVE_CIRCUIT_BREAKER, false)
        val isPeriodic = inputData.getBoolean(FolderSyncWorkScheduler.KEY_IS_PERIODIC, false)

        val container = (applicationContext as VideoEditorApplication).container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val configs = runCatching { container.serverConfigRepository.awaitLoadedConfigs() }
            .getOrDefault(emptyMap())
        if (!settings.isFeatureVisible(AppFeature.FOLDER_SYNC)) {
            FolderSyncWorkScheduler.cancelProfileSync(applicationContext, profileId)
            return@withContext Result.success()
        }

        val entity = container.appDatabase.folderSyncDao().getProfileById(profileId)
            ?: return@withContext Result.failure()
        val profile = entity.toDomain()
        val svc = profile.remoteServiceId
        val cfg = svc?.let { configs[it] }
        if (svc != null && (cfg == null || !cfg.isActivelyConfigured(settings))) {
            if (isPeriodic) {
                WorkManager.getInstance(applicationContext).cancelUniqueWork(
                    FolderSyncWorkScheduler.uniquePeriodicWorkName(profile.profileId)
                )
            }
            return@withContext Result.success()
        }
        if (isPeriodic && !profile.isEnabled) {
            return@withContext Result.success()
        }

        val effectiveAllowCellular = forceCellular || (profile.allowMobileData && settings.allowMobileDataTransfers)

        setProgress(
            workDataOf(
                FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_ID to profile.profileId,
                FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_NAME to profile.name,
                FolderSyncWorkScheduler.KEY_PROGRESS_COMPLETED to 0,
                FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL to 0,
                FolderSyncWorkScheduler.KEY_PROGRESS_BYTES to 0L,
                FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL_BYTES to 0L,
                FolderSyncWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(
                    R.string.sync_worker_scanning_profile,
                    profile.name
                )
            )
        )

        val vaultContext = PrivacyVaultContext(
            requirePrivacyAuth = settings.requirePrivacyAuth,
            isPrivacyUnlocked = container.privacyLockManager.isAccessGranted(settings),
            protectedBucketIds = settings.protectedBucketIds,
            appPrivateBlockedPaths = container.blockedAppPrivatePaths
        )

        val summary = coroutineScope {
            val progressJob = launch {
                container.folderSyncEngine.activeProgressFlow.collectLatest { progress ->
                    if (progress != null && progress.profileId == profileId) {
                        setProgressAsync(
                            workDataOf(
                                FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_ID to progress.profileId,
                                FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_NAME to progress.profileName,
                                FolderSyncWorkScheduler.KEY_PROGRESS_COMPLETED to progress.completedItems,
                                FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL to progress.totalItems,
                                FolderSyncWorkScheduler.KEY_PROGRESS_BYTES to progress.bytesTransferred,
                                FolderSyncWorkScheduler.KEY_PROGRESS_TOTAL_BYTES to progress.totalBytes,
                                FolderSyncWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(
                                    R.string.sync_banner_progress_detail,
                                    progress.currentActionLabel,
                                    progress.currentRelativePath
                                )
                            )
                        )
                    }
                }
            }
            try {
                if (profile.remoteProviderId.startsWith("p2p:")) {
                    runCatching { container.p2pSyncController.refreshRegisteredProviders() }
                }
                if (svc != null && cfg != null && cfg.wolAutoWakeBeforeJobs && cfg.hasWolMacAddress) {
                    runCatching { container.twoTierEndpointResolver.ensureAwakeIfConfigured(svc, cfg) }
                }
                container.folderSyncEngine.executeSync(
                    profile = profile,
                    vaultContext = vaultContext,
                    forceCellularOverride = effectiveAllowCellular,
                    approveCircuitBreakerOnce = approveCircuitBreaker,
                    isStopped = { isStopped },
                    isInteractiveManualRun = false
                )
            } finally {
                progressJob.cancel()
            }
        }

        val needsConflictHoldNotif =
            profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY &&
                summary.conflictsFlaggedCount > 0
        if (summary.status == FolderSyncRunStatus.FAILED ||
            summary.status == FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED ||
            needsConflictHoldNotif
        ) {
            runCatching {
                val nm = applicationContext.getSystemService(android.app.NotificationManager::class.java)
                if (nm != null && com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController.canPostNotifications(applicationContext)) {
                    com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController.ensureChannel(applicationContext)
                    val openPi = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkRouter.buildPendingIntent(
                        context = applicationContext,
                        target = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
                            .FolderSyncScreenTarget(
                                focusProfileId = profile.profileId,
                                openConflictSheet = needsConflictHoldNotif
                            )
                    )
                    val notifTitle = if (needsConflictHoldNotif) {
                        applicationContext.getString(R.string.sync_hash_notif_conflict_title, profile.name)
                    } else {
                        profile.name
                    }
                    val notifText = if (needsConflictHoldNotif) {
                        applicationContext.resources.getQuantityString(
                            R.plurals.sync_hash_notif_conflict_text,
                            summary.conflictsFlaggedCount,
                            summary.conflictsFlaggedCount
                        )
                    } else {
                        summary.summaryMessage
                    }
                    val notif = androidx.core.app.NotificationCompat.Builder(
                        applicationContext,
                        com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController.CHANNEL_ID
                    )
                        .setSmallIcon(R.drawable.ic_qs_sync_now)
                        .setContentTitle(notifTitle)
                        .setContentText(notifText)
                        .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(notifText))
                        .setCategory(
                            if (needsConflictHoldNotif) {
                                androidx.core.app.NotificationCompat.CATEGORY_STATUS
                            } else {
                                androidx.core.app.NotificationCompat.CATEGORY_ERROR
                            }
                        )
                        .setContentIntent(openPi)
                        .setAutoCancel(true)
                        .setOnlyAlertOnce(true)
                        .setSilent(true)
                        .build()
                    val notifId = 0x13900 + (profile.profileId.hashCode() and 0x0FFF)
                    nm.notify(null, notifId, notif)
                }
            }
        }

        when {
            summary.wasCheckpointed -> Result.retry()
            summary.status == FolderSyncRunStatus.DEFERRED_TIER1 ||
                summary.status == FolderSyncRunStatus.WAITING_WIFI -> Result.success()
            summary.status == FolderSyncRunStatus.FAILED && isPeriodic -> Result.retry()
            summary.status == FolderSyncRunStatus.FAILED -> Result.failure(
                workDataOf(FolderSyncWorkScheduler.KEY_PROGRESS_DETAIL to summary.summaryMessage)
            )
            else -> Result.success(
                workDataOf(
                    FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_ID to profile.profileId,
                    FolderSyncWorkScheduler.KEY_PROGRESS_PROFILE_NAME to profile.name,
                    FolderSyncWorkScheduler.KEY_PROGRESS_DETAIL to summary.summaryMessage
                )
            )
        }
    }
}
