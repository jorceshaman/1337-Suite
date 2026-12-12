package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.explorer.archive.ArchiveCompletionEvent
import com.danielsapps.suite1337.core.explorer.archive.ArchiveJobSpec
import com.danielsapps.suite1337.core.explorer.archive.ArchiveProgress
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlin.math.abs

/**
 * Coordinates instant cancellation of in-flight archive jobs when cancelled from
 * `JobQueueScreen` or the Explorer active transfer banner.
 */
object ArchiveJobCancellationRegistry {
    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun register(batchId: String, job: Job) {
        activeJobs[batchId] = job
    }

    fun unregister(batchId: String) {
        activeJobs.remove(batchId)
    }

    fun cancel(batchId: String) {
        activeJobs[batchId]?.cancel()
    }
}

class ArchiveProcessingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val archiveManager = container.archiveManager

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.ARCHIVE_TOOLS)) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.archive_worker_disabled)
                )
            }
            return Result.success()
        }
        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }

        val rawSerialized = initialRecord.serializedJob
        if (!rawSerialized.startsWith(JobQueueRepository.ARCHIVE_JOB_PREFIX)) {
            return Result.failure()
        }
        val specJson = rawSerialized.removePrefix(JobQueueRepository.ARCHIVE_JOB_PREFIX)
        val spec = runCatching { ArchiveJobSpec.fromJsonString(specJson) }
            .getOrElse { return Result.failure() }

        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(2001)
        val workingItem = initialRecord.items.firstOrNull() ?: BatchFileItem(
            id = "${batchJobId}_0",
            displayName = initialRecord.title,
            serializedJob = rawSerialized,
            status = BatchItemStatus.Queued
        )
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "ArchiveProcessingWorker"
        )

        var lastNotifiedPct = -5
        var lastNotifiedAtMs = 0L

        fun handleProgressCallback(prog: ArchiveProgress) {
            if (isStopped) {
                throw CancellationException("Archive worker stopped by WorkManager")
            }
            if (abs(prog.percent - lastNotifiedPct) >= 4 || (System.currentTimeMillis() - lastNotifiedAtMs) >= 450L) {
                lastNotifiedPct = prog.percent
                lastNotifiedAtMs = System.currentTimeMillis()
                val detail = applicationContext.getString(
                    R.string.archive_worker_progress_pct_entry,
                    prog.percent,
                    prog.currentEntryName
                )
                fgsManager.updateProgressAsync(prog.percent, detail)
            }
        }

        val engineLabel = applicationContext.getString(R.string.archive_worker_engine_name)
        return try {
            val currentCoroJob = currentCoroutineContext()[Job]
            if (currentCoroJob != null) {
                ArchiveJobCancellationRegistry.register(batchJobId, currentCoroJob)
            }
            fgsManager.updateProgress(0, applicationContext.getString(R.string.archive_worker_preparing))
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    progressPercent = 0,
                    statusDetail = applicationContext.getString(R.string.archive_worker_preparing_short),
                    engineName = engineLabel,
                    errorMessage = null,
                    technicalDetails = null,
                    items = listOf(workingItem.copy(status = BatchItemStatus.Running(0)))
                )
            }
            val opResult = container.multiLaneJobScheduler.withDiskIoPermit(
                priority = initialRecord.priority,
                label = initialRecord.title
            ) {
                when (spec) {
                    is ArchiveJobSpec.Create -> archiveManager.createArchive(spec.request, ::handleProgressCallback)
                    is ArchiveJobSpec.Extract -> archiveManager.extractArchive(spec.request, ::handleProgressCallback)
                }
            }

            if (isStopped) {
                throw CancellationException("Worker stopped before completion")
            }

            val outUri = if (opResult.outputUriString.startsWith("/")) {
                Uri.fromFile(File(opResult.outputUriString))
            } else {
                Uri.parse(opResult.outputUriString)
            }
            val targetMountId = when (spec) {
                is ArchiveJobSpec.Create -> spec.request.targetMountId
                is ArchiveJobSpec.Extract -> spec.request.targetMountId
            }
            val targetParent = when (spec) {
                is ArchiveJobSpec.Create -> spec.request.targetParentPath
                is ArchiveJobSpec.Extract -> spec.request.targetParentPath
            }
            val targetFs = container.mountRegistry.getFileSystem(targetMountId)
            if (targetFs?.providerType == ExplorerProviderType.LOCAL_DIRECT && opResult.createdPaths.isNotEmpty()) {
                runCatching {
                    MediaScannerConnection.scanFile(
                        applicationContext,
                        opResult.createdPaths.toTypedArray(),
                        null,
                        null
                    )
                    container.mediaStoreRepository.refresh()
                }
            }
            runCatching { container.mountRegistry.refreshQuotas() }

            val doneText = applicationContext.resources.getQuantityString(
                R.plurals.archive_worker_completed_count,
                opResult.processedEntryCount,
                opResult.processedEntryCount
            )
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.SUCCEEDED,
                        progressPercent = 100,
                        statusDetail = doneText,
                        engineName = engineLabel,
                        outputUris = listOf(outUri),
                        errorMessage = null,
                        technicalDetails = null,
                        items = listOf(
                            workingItem.copy(
                                status = BatchItemStatus.Succeeded(
                                    outputUri = outUri,
                                    allOutputs = listOf(outUri)
                                ),
                                engineName = engineLabel
                            )
                        )
                    )
                }
            }

            queueRepository.getRecord(batchJobId)?.let { doneRecord ->
                if (!doneRecord.status.isActive) {
                    runCatching {
                        queueRepository.recordTerminalHistory(
                            record = doneRecord,
                            durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                        )
                    }
                }
            }

            archiveManager.notifyJobCompleted(
                ArchiveCompletionEvent(
                    batchId = batchJobId,
                    affectedMountPaths = setOf(targetMountId to targetParent, targetMountId to opResult.primaryOutputPath),
                    result = opResult,
                    errorMessage = null,
                    cancelled = false
                )
            )
            Result.success()
        } catch (_: CancellationException) {
            val outcome = WorkerCheckpointHelper.handleCancellationOrPreemption(
                queueRepository = queueRepository,
                batchJobId = batchJobId,
                workingItems = listOf(workingItem.copy(status = BatchItemStatus.Running(lastNotifiedPct.coerceAtLeast(0))))
            )
            val currentAfter = queueRepository.getRecord(batchJobId)
            if (currentAfter?.status == BatchJobStatus.CANCELLED) {
                archiveManager.notifyJobCompleted(
                    ArchiveCompletionEvent(
                        batchId = batchJobId,
                        affectedMountPaths = emptySet(),
                        result = null,
                        errorMessage = null,
                        cancelled = true
                    )
                )
            }
            outcome
        } catch (t: Throwable) {
            val friendlyReason = UserFriendlyErrorMapper.map(t).asString(applicationContext)
            val safeTech = SensitiveErrorSanitizer.sanitizeMessage(t.stackTraceToString(), maxLen = 2000)
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = applicationContext.getString(R.string.queue_status_failed),
                        errorMessage = friendlyReason,
                        technicalDetails = safeTech,
                        items = listOf(
                            workingItem.copy(
                                status = BatchItemStatus.Failed(
                                    reason = friendlyReason,
                                    technicalDetails = safeTech
                                )
                            )
                        )
                    )
                }
            }
            queueRepository.getRecord(batchJobId)?.let { failedRecord ->
                if (!failedRecord.status.isActive) {
                    runCatching {
                        queueRepository.recordTerminalHistory(
                            record = failedRecord,
                            durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                        )
                    }
                }
            }
            archiveManager.notifyJobCompleted(
                ArchiveCompletionEvent(
                    batchId = batchJobId,
                    affectedMountPaths = emptySet(),
                    result = null,
                    errorMessage = friendlyReason,
                    cancelled = false
                )
            )
            Result.failure()
        } finally {
            fgsManager.endSession()
            ArchiveJobCancellationRegistry.unregister(batchJobId)
            spec.passwordSessionKey?.let { pwdKey ->
                if (pwdKey.startsWith("job_pwd_")) {
                    archiveManager.passwordStore.removePassword(pwdKey)
                }
            }
        }
    }
}
