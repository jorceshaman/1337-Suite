package com.danielsapps.suite1337.core.ai.local

import android.content.Context
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionTaskKind
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.gallery.GalleryMediaFilter
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

data class AutoTagBatchProgress(
    val isRunning: Boolean = false,
    val processed: Int = 0,
    val total: Int = 0,
    val taggedCount: Int = 0,
    val detail: String = ""
)

object AutoTagWorkScheduler {
    const val KEY_BUCKET_ID = "bucket_id"
    const val KEY_BUCKET_NAME = "bucket_name"
    const val KEY_MODEL_OVERRIDE = "model_override"
    const val KEY_EXECUTION_TARGET = "execution_target"
    const val KEY_PROGRESS_PROCESSED = "processed"
    const val KEY_PROGRESS_TOTAL = "total"
    const val KEY_PROGRESS_TAGGED = "tagged"
    const val KEY_PROGRESS_DETAIL = "detail"
    const val TAG_BATCH_AUTO_TAG = "batch_auto_tag_work"
    private const val UNIQUE_CHARGING_AUTO_TAG = "charging_auto_tag_periodic"

    fun enqueueFolderAutoTag(
        context: Context,
        bucketId: String,
        bucketName: String,
        perJobOverrideModelId: String? = null,
        executionTargetId: String = AiExecutionTarget.ON_DEVICE.id
    ) {
        val request = OneTimeWorkRequestBuilder<BatchAutoTagWorker>()
            .setInputData(
                workDataOf(
                    KEY_BUCKET_ID to bucketId,
                    KEY_BUCKET_NAME to bucketName,
                    KEY_MODEL_OVERRIDE to perJobOverrideModelId,
                    KEY_EXECUTION_TARGET to executionTargetId
                )
            )
            .addTag(TAG_BATCH_AUTO_TAG)
            .addTag("auto_tag_bucket:$bucketId")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "auto_tag_folder_$bucketId",
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun observeFolderAutoTagProgress(context: Context, bucketId: String): Flow<AutoTagBatchProgress> {
        return WorkManager.getInstance(context)
            .getWorkInfosByTagFlow("auto_tag_bucket:$bucketId")
            .map { infos ->
                val active = infos.firstOrNull { !it.state.isFinished } ?: infos.firstOrNull()
                if (active == null) {
                    AutoTagBatchProgress()
                } else {
                    AutoTagBatchProgress(
                        isRunning = active.state == WorkInfo.State.RUNNING || active.state == WorkInfo.State.ENQUEUED,
                        processed = active.progress.getInt(KEY_PROGRESS_PROCESSED, 0),
                        total = active.progress.getInt(KEY_PROGRESS_TOTAL, 0),
                        taggedCount = active.progress.getInt(KEY_PROGRESS_TAGGED, 0),
                        detail = active.progress.getString(KEY_PROGRESS_DETAIL).orEmpty()
                    )
                }
            }
    }

    /**
     * Schedules or cancels the optional "Auto-Tag New Photos When Charging" background worker.
     */
    fun syncChargingAutoTagWorker(context: Context, enabled: Boolean) {
        val wm = WorkManager.getInstance(context)
        if (!enabled) {
            wm.cancelUniqueWork(UNIQUE_CHARGING_AUTO_TAG)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresBatteryNotLow(true)
            .build()

        val periodic = PeriodicWorkRequestBuilder<ChargingAutoTagWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .addTag("charging_auto_tag")
            .build()

        wm.enqueueUniquePeriodicWork(
            UNIQUE_CHARGING_AUTO_TAG,
            ExistingPeriodicWorkPolicy.UPDATE,
            periodic
        )
    }
}

/**
 * Manual "Auto-Tag Folder" worker strictly gated on an installed `AUTO_IMAGE_TAGGER` model.
 */
class BatchAutoTagWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val bucketId = inputData.getString(AutoTagWorkScheduler.KEY_BUCKET_ID)
            ?: return@withContext Result.failure()
        val bucketName = inputData.getString(AutoTagWorkScheduler.KEY_BUCKET_NAME).orEmpty()
            .ifBlank { "Folder" }
        val overrideModelId = inputData.getString(AutoTagWorkScheduler.KEY_MODEL_OVERRIDE)
        val executionTarget = AiExecutionTarget.fromId(
            inputData.getString(AutoTagWorkScheduler.KEY_EXECUTION_TARGET)
        ) ?: AiExecutionTarget.ON_DEVICE

        val container = (applicationContext as VideoEditorApplication).container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (executionTarget == AiExecutionTarget.ON_DEVICE &&
            !settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
        ) {
            return@withContext Result.failure(
                workDataOf(
                    AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(R.string.ai_autotag_err_disabled)
                )
            )
        }
        if (executionTarget != AiExecutionTarget.ON_DEVICE &&
            !settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO)
        ) {
            return@withContext Result.failure(
                workDataOf(
                    AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(R.string.ai_autotag_err_vision_disabled)
                )
            )
        }
        if (executionTarget == AiExecutionTarget.ON_DEVICE) {
            val repo = container.localAiModelRepository
            repo.refreshInstalledModels()
            if (repo.resolveModelStateForCapability(
                    capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                    excludedPipelineKinds = setOf(LocalAiPipelineKind.CLIP_TEXT_ENCODER)
                ) == null
            ) {
                return@withContext Result.failure(
                    workDataOf(
                        AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(R.string.ai_autotag_err_model_required)
                    )
                )
            }
        } else if (executionTarget.isExternalCloud && !settings.isExternalCloudByokPermitted) {
            return@withContext Result.failure(
                workDataOf(
                    AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to applicationContext.getString(R.string.ai_autotag_err_cloud_blocked)
                )
            )
        }

        val items = container.mediaStoreRepository
            .observeMediaInFolder(bucketId = bucketId, filter = GalleryMediaFilter.PHOTOS)
            .first()
            .filter { !it.isVideo && !it.isAudio }
        if (items.isEmpty()) {
            return@withContext Result.success()
        }

        val alreadyTagged = container.appDatabase.mediaTagDao()
            .getAiTaggedUrisInSubset(items.map { it.uri.toString() })
            .toHashSet()
        val notificationId = 7400 + (bucketId.hashCode() and 0x3FF)
        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        var fgsSessionId: String? = null
        var fgsExhaustedOrUnavailable = false
        var tagged = 0
        var skippedProtected = 0
        var haltedReason: String? = null
        var stoppedForRetry = false
        try {
            val promoteOrUpdateNotification: suspend (Int, String, Boolean) -> Unit = { pct, detail, forceCheck ->
                var canFgsNow = !fgsExhaustedOrUnavailable
                if (canFgsNow && (forceCheck || fgsSessionId == null)) {
                    canFgsNow = try {
                        container.foregroundServiceQuotaTracker.canStartForeground(fgsType)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (!canFgsNow && fgsSessionId != null) {
                        container.foregroundServiceQuotaTracker.endSession(fgsSessionId)
                        fgsSessionId = null
                        fgsExhaustedOrUnavailable = true
                    }
                }
                if (canFgsNow) {
                    val fgOk = try {
                        setForeground(
                            notificationHelper.createForegroundInfo(
                                workId = id,
                                notificationId = notificationId,
                                title = applicationContext.getString(R.string.ai_autotag_notif_folder_title, bucketName),
                                progressPercent = pct,
                                detailText = detail,
                                fgsType = fgsType
                            )
                        )
                        if (fgsSessionId == null) {
                            fgsSessionId = container.foregroundServiceQuotaTracker.startSession(
                                fgsType,
                                "BatchAutoTagWorker"
                            )
                        }
                        true
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    if (!fgOk) {
                        fgsExhaustedOrUnavailable = true
                    }
                }
                if (fgsExhaustedOrUnavailable || !canFgsNow) {
                    notificationHelper.notifyStandardProgress(
                        workId = id,
                        notificationId = notificationId,
                        title = applicationContext.getString(R.string.ai_autotag_notif_folder_title, bucketName),
                        progressPercent = pct,
                        detailText = detail
                    )
                }
            }

            // Promote to foreground once up front rather than hitting Room + NotificationManager per photo.
            promoteOrUpdateNotification(
                0,
                applicationContext.getString(R.string.ai_autotag_batch_status_preparing, items.size),
                true
            )

            val executeBatch: suspend () -> Unit = {
                var lastUiUpdateMs = 0L
                var lastQuotaCheckMs = System.currentTimeMillis()
                var lastUiPct = -10
                for (index in items.indices) {
                    if (isStopped) {
                        stoppedForRetry = true
                        break
                    }
                    val item = items[index]
                    if (item.uri.toString() in alreadyTagged) {
                        tagged++
                        continue
                    }
                    val processed = index + 1
                    val pct = ((processed * 100) / items.size.coerceAtLeast(1)).coerceIn(1, 100)
                    val detail = applicationContext.getString(
                        R.string.ai_autotag_batch_status_tagging,
                        processed,
                        items.size,
                        item.displayName
                    )
                    val nowMs = System.currentTimeMillis()
                    val shouldNotify = processed == 1 ||
                        processed == items.size ||
                        (pct - lastUiPct >= 5 && nowMs - lastUiUpdateMs >= 4_000L) ||
                        (nowMs - lastUiUpdateMs >= 15_000L)
                    if (shouldNotify) {
                        lastUiUpdateMs = nowMs
                        lastUiPct = pct
                        setProgress(
                            workDataOf(
                                AutoTagWorkScheduler.KEY_PROGRESS_PROCESSED to processed,
                                AutoTagWorkScheduler.KEY_PROGRESS_TOTAL to items.size,
                                AutoTagWorkScheduler.KEY_PROGRESS_TAGGED to tagged,
                                AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to detail
                            )
                        )
                        val shouldRecheckQuota = (nowMs - lastQuotaCheckMs) >= 30_000L
                        if (shouldRecheckQuota) {
                            lastQuotaCheckMs = nowMs
                        }
                        promoteOrUpdateNotification(pct, detail, shouldRecheckQuota)
                    }
                    if (executionTarget == AiExecutionTarget.ON_DEVICE) {
                        val result = container.localAiImageEngine.autoTagPhoto(
                            photoUri = item.uri,
                            perJobOverrideModelId = overrideModelId,
                            persistToRoom = true
                        )
                        if (result.isSuccess) tagged++
                    } else {
                        val coord = container.aiVisionAndCloudCoordinator
                        val itemPath = if (item.relativePath.isNotBlank()) {
                            "/storage/emulated/0/${item.relativePath.trim('/')}/${item.displayName}"
                        } else {
                            item.uri.toString()
                        }
                        val isPrivate = item.isHiddenFile || coord.privacyGuard.isProtectedMediaLocation(
                            localPathOrUri = itemPath,
                            bucketId = item.bucketId,
                            protectedBucketIds = settings.protectedBucketIds
                        )
                        if (executionTarget.isExternalCloud && isPrivate) {
                            // Cloud Privacy Guard always skips .nomedia / hidden / vault items during batch runs
                            skippedProtected++
                            continue
                        }
                        val sanitized = coord.prepareSanitizedImageFromUri(item.uri, preferPng = false) ?: continue
                        try {
                            coord.analyzeImage(
                                target = executionTarget,
                                image = sanitized,
                                taskKind = AiVisionTaskKind.FULL_ENRICHMENT,
                                modelOverride = overrideModelId,
                                sourcePathOrUri = itemPath,
                                bucketId = item.bucketId,
                                protectedBucketIds = settings.protectedBucketIds,
                                isBatchOrAutoUpload = true,
                                persistToGalleryDb = true
                            )
                            tagged++
                        } catch (_: RemoteAiPrivacyBlockedException) {
                            skippedProtected++
                        } catch (quotaEx: RemoteAiQuotaExceededException) {
                            haltedReason = quotaEx.message ?: "Quota ceiling reached"
                            break
                        } catch (_: Throwable) {
                            // Skip single bad item cleanly and continue batch
                        }
                    }
                }
            }
            if (executionTarget == AiExecutionTarget.ON_DEVICE) {
                container.onnxSessionPool.withQueueLease("BatchAutoTagWorker") {
                    executeBatch()
                }
            } else {
                executeBatch()
            }

            if (stoppedForRetry) {
                return@withContext Result.retry()
            }

            runCatching {
                val extraSkip = if (skippedProtected > 0) {
                    applicationContext.getString(R.string.ai_autotag_history_skipped_suffix, skippedProtected)
                } else ""
                val extraHalt = haltedReason?.let {
                    applicationContext.getString(R.string.ai_autotag_history_halted_suffix, it)
                }.orEmpty()
                container.activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.LOCAL_AI,
                    title = applicationContext.getString(R.string.ai_autotag_batch_history_title, bucketName),
                    subtitle = applicationContext.getString(
                        R.string.ai_autotag_history_subtitle,
                        tagged,
                        items.size,
                        extraSkip,
                        extraHalt
                    ),
                    status = if (haltedReason == null) {
                        applicationContext.getString(R.string.onnx_worker_status_completed)
                    } else {
                        applicationContext.getString(R.string.ai_autotag_status_stopped_quota)
                    },
                    serviceId = executionTarget.serviceId?.id,
                    engineOrTierLabel = if (executionTarget == AiExecutionTarget.ON_DEVICE) {
                        overrideModelId ?: applicationContext.getString(R.string.ai_cap_short_auto_tag)
                    } else {
                        applicationContext.getString(executionTarget.labelRes)
                    },
                    rerunType = ActivityRerunType.AUTO_TAG_FOLDER,
                    rerunPayload = listOf(bucketId, bucketName, overrideModelId.orEmpty()).joinToString("\u001F"),
                    durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                )
            }

            Result.success(
                workDataOf(
                    AutoTagWorkScheduler.KEY_PROGRESS_PROCESSED to items.size,
                    AutoTagWorkScheduler.KEY_PROGRESS_TOTAL to items.size,
                    AutoTagWorkScheduler.KEY_PROGRESS_TAGGED to tagged,
                    AutoTagWorkScheduler.KEY_PROGRESS_DETAIL to (
                        haltedReason?.let {
                            applicationContext.getString(R.string.ai_autotag_batch_done_halted, tagged, items.size, it)
                        } ?: if (skippedProtected > 0) {
                            applicationContext.getString(
                                R.string.ai_autotag_batch_done_skipped,
                                tagged,
                                items.size,
                                skippedProtected
                            )
                        } else {
                            applicationContext.getString(R.string.ai_autotag_batch_done, tagged, items.size)
                        }
                        )
                )
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { container.foregroundServiceQuotaTracker.endSession(fgsSessionId) }
                if (fgsSessionId == null) {
                    runCatching { notificationHelper.cancelNotification(notificationId) }
                }
            }
        }
    }
}

/**
 * Optional "Auto-Tag New Photos When Charging" periodic background worker.
 * Strictly checks both the user toggle and an installed `AUTO_IMAGE_TAGGER` ONNX model.
 */
class ChargingAutoTagWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val container = (applicationContext as VideoEditorApplication).container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.autoTagNewPhotosWhenCharging ||
            !settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING)
        ) {
            AutoTagWorkScheduler.syncChargingAutoTagWorker(applicationContext, false)
            return@withContext Result.success()
        }

        val repo = container.localAiModelRepository
        repo.refreshInstalledModels()
        if (repo.resolveModelStateForCapability(
                capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                excludedPipelineKinds = setOf(LocalAiPipelineKind.CLIP_TEXT_ENCODER)
            ) == null
        ) {
            return@withContext Result.success()
        }

        val candidatePhotos = container.mediaStoreRepository.loadAllVisibleMediaSnapshot()
            .filter { !it.isVideo && !it.isAudio }
        val alreadyTagged = container.appDatabase.mediaTagDao()
            .getAiTaggedUrisInSubset(candidatePhotos.map { it.uri.toString() })
            .toHashSet()
        val allPhotos = candidatePhotos
            .filter { it.uri.toString() !in alreadyTagged }
            .take(MAX_PHOTOS_PER_CHARGING_CYCLE)

        container.onnxSessionPool.withQueueLease("ChargingAutoTagWorker") {
            for (photo in allPhotos) {
                if (isStopped) break
                container.localAiImageEngine.autoTagPhoto(
                    photoUri = photo.uri,
                    persistToRoom = true
                )
            }
        }
        Result.success()
    }

    companion object {
        private const val MAX_PHOTOS_PER_CHARGING_CYCLE = 60
    }
}
