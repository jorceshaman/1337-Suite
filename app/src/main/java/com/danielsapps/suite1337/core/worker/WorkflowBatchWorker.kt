package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.workflow.WorkflowBatchInputItem
import com.danielsapps.suite1337.core.workflow.WorkflowBatchJobSpec
import com.danielsapps.suite1337.core.workflow.WorkflowItemOutcome
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object WorkflowJobCancellationRegistry {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeTokens = ConcurrentHashMap<String, RemoteAiCancellationToken>()

    fun register(batchJobId: String, job: Job, token: RemoteAiCancellationToken) {
        activeJobs[batchJobId] = job
        activeTokens[batchJobId] = token
    }

    fun cancel(batchJobId: String) {
        activeTokens[batchJobId]?.cancel()
        activeJobs[batchJobId]?.cancel()
    }

    fun unregister(batchJobId: String) {
        activeJobs.remove(batchJobId)
        activeTokens.remove(batchJobId)
    }
}

class WorkflowBatchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val workflowEngine = container.workflowExecutionEngine

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }

        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.WORKFLOW_BUILDER)) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.workflow_worker_disabled)
                )
            }
            return Result.success()
        }

        val initialSpec = loadSpec(applicationContext, initialRecord.serializedJob) ?: return Result.failure()
        var currentSpec = initialSpec
        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        val cancellationToken = RemoteAiCancellationToken()
        val workingItems = if (initialRecord.items.isNotEmpty()) {
            initialRecord.items.toMutableList()
        } else {
            initialSpec.items.map { item ->
                BatchFileItem(
                    id = item.itemId,
                    displayName = item.displayName,
                    serializedJob = item.uriString,
                    status = BatchItemStatus.Queued,
                    engineName = initialSpec.preset.name,
                )
            }.toMutableList()
        }

        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(5001)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "WorkflowBatchWorker"
        )

        return try {
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[Job]
            if (currentJob != null) {
                WorkflowJobCancellationRegistry.register(batchJobId, currentJob, cancellationToken)
            }
            fgsManager.updateProgress(0, applicationContext.getString(R.string.workflow_worker_starting, initialSpec.preset.name))
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    statusDetail = applicationContext.getString(R.string.workflow_worker_running, workingItems.size),
                    engineName = initialSpec.preset.name,
                )
            }
            container.onnxSessionPool.withQueueLease("WorkflowBatchWorker") {
            val totalCount = workingItems.size.coerceAtLeast(1)
            val stateMutex = Mutex()
            val specItems = workingItems.indices.map { index ->
                val batchItem = workingItems[index]
                currentSpec.items.getOrNull(index)
                    ?: currentSpec.items.firstOrNull { it.uriString == batchItem.serializedJob }
                    ?: WorkflowBatchInputItem(
                        itemId = batchItem.id,
                        uriString = batchItem.serializedJob,
                        displayName = batchItem.displayName,
                    )
            }

            var livePriority: JobPriority = initialRecord.priority

            suspend fun isStoppedOrSkipped(index: Int): Boolean {
                if (isStopped || cancellationToken.isCancelled) {
                    throw CancellationException("Workflow worker stopped")
                }
                val live = queueRepository.getRecord(batchJobId)
                if (live != null) {
                    if (live.status == BatchJobStatus.CANCELLED || live.status == BatchJobStatus.PAUSED) {
                        throw CancellationException("Workflow batch ${live.status.label.lowercase()}")
                    }
                    livePriority = live.priority
                    val liveStatus = live.items.getOrNull(index)?.status
                    if (liveStatus != null && liveStatus != workingItems[index].status) {
                        stateMutex.withLock {
                            workingItems[index] = workingItems[index].copy(status = liveStatus)
                        }
                    }
                }
                val s = stateMutex.withLock { workingItems[index].status }
                return s is BatchItemStatus.Succeeded || s is BatchItemStatus.Paused || s is BatchItemStatus.Cancelled
            }

            val pausedOutcome = workflowEngine.executeBatchPipelined(
                runId = batchJobId,
                preset = currentSpec.preset,
                items = specItems,
                priority = livePriority,
                maxInFlightItems = 3,
                shouldSkipItem = { idx, _ -> isStoppedOrSkipped(idx) },
                cancellationToken = cancellationToken,
                onItemStarted = { index, specItem ->
                    stateMutex.withLock {
                        val completedBefore = workingItems.count { it.status.isTerminal }
                        val basePct = (completedBefore * 100) / totalCount
                        workingItems[index] = workingItems[index].copy(status = BatchItemStatus.Running(0))
                        fgsManager.updateProgressAsync(basePct, "${index + 1}/$totalCount • ${specItem.displayName}")
                        queueRepository.updateRecord(batchJobId) {
                            it.copy(
                                status = BatchJobStatus.RUNNING,
                                progressPercent = basePct,
                                statusDetail = "${index + 1}/$totalCount • ${specItem.displayName}",
                                items = workingItems.toList(),
                            )
                        }
                    }
                },
                onItemStepProgress = { index, _, stepIdx, stepTotal, stepLabel ->
                    val stepFrac = ((stepIdx + 0.5f) / stepTotal.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                    stateMutex.withLock {
                        val completedBefore = workingItems.count { it.status.isTerminal }
                        val overallPct = (((completedBefore + stepFrac) * 100f) / totalCount)
                            .toInt()
                            .coerceIn(0, 99)
                        workingItems[index] = workingItems[index].copy(
                            status = BatchItemStatus.Running((stepFrac * 100).toInt()),
                        )
                        fgsManager.updateProgressAsync(overallPct, "${index + 1}/$totalCount • $stepLabel")
                    }
                },
                onItemFinished = { index, _, outcome ->
                    stateMutex.withLock {
                        val batchItem = workingItems[index]
                        when (outcome) {
                            is WorkflowItemOutcome.Succeeded -> {
                                val outUris = outcome.allOutputUris.map { android.net.Uri.parse(it) }
                                val primaryOut = android.net.Uri.parse(outcome.primaryOutputUriString)
                                workingItems[index] = batchItem.copy(
                                    status = BatchItemStatus.Succeeded(
                                        outputUri = primaryOut,
                                        allOutputs = outUris,
                                        warningMessage = outcome.warnings.firstOrNull(),
                                    ),
                                    engineName = outcome.engineSummary,
                                )
                            }

                            is WorkflowItemOutcome.PausedQueue -> {
                                workingItems[index] = batchItem.copy(status = BatchItemStatus.Queued)
                                val updatedSpecItems = currentSpec.items.mapIndexed { i, it ->
                                    if (i == index) it.copy(startStepIndex = outcome.pausedAtStepIndex) else it
                                }
                                currentSpec = currentSpec.copy(items = updatedSpecItems)
                            }

                            is WorkflowItemOutcome.Failed -> {
                                workingItems[index] = batchItem.copy(
                                    status = BatchItemStatus.Failed(
                                        reason = outcome.reason,
                                        technicalDetails = outcome.technicalDetails,
                                    ),
                                )
                            }
                        }

                        val processedNow = workingItems.count { it.status.isTerminal }
                        val pctNow = (processedNow * 100) / totalCount
                        val outputsSoFar = workingItems
                            .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                            .flatMap { it.allOutputs }
                        queueRepository.updateRecord(batchJobId) {
                            it.copy(
                                progressPercent = pctNow,
                                statusDetail = applicationContext.getString(
                                    R.string.workflow_worker_processed,
                                    processedNow,
                                    totalCount
                                ),
                                outputUris = outputsSoFar,
                                items = workingItems.toList(),
                            )
                        }
                    }
                },
            )

            if (pausedOutcome != null) {
                val updatedPayload = persistSpecPayload(applicationContext, batchJobId, currentSpec)
                val outputsSoFar = workingItems
                    .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                    .flatMap { it.allOutputs }
                val doneNow = workingItems.count { it.status is BatchItemStatus.Succeeded }
                val pctNow = (doneNow * 100) / totalCount
                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        serializedJob = updatedPayload,
                        status = BatchJobStatus.PAUSED,
                        progressPercent = pctNow,
                        statusDetail = applicationContext.getString(
                            R.string.workflow_worker_paused_at,
                            pausedOutcome.failedStepLabel,
                            pausedOutcome.reason
                        ),
                        outputUris = outputsSoFar,
                        items = workingItems.toList(),
                    )
                }
                return@withQueueLease Result.success()
            }

            val succeeded = workingItems.mapNotNull { it.status as? BatchItemStatus.Succeeded }
            val failed = workingItems.mapNotNull { it.status as? BatchItemStatus.Failed }
            val finalStatus = when {
                failed.isEmpty() -> BatchJobStatus.SUCCEEDED
                succeeded.isNotEmpty() -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }
            val finalDetail = when (finalStatus) {
                BatchJobStatus.SUCCEEDED ->
                    applicationContext.getString(R.string.workflow_worker_done_all, succeeded.size)
                BatchJobStatus.PARTIAL_SUCCESS ->
                    applicationContext.getString(R.string.workflow_worker_done_partial, succeeded.size, failed.size)
                else -> failed.firstOrNull()?.reason ?: applicationContext.getString(R.string.workflow_worker_failed)
            }

            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = finalStatus,
                        progressPercent = 100,
                        statusDetail = finalDetail,
                        errorMessage = failed.firstOrNull()?.reason,
                        outputUris = succeeded.flatMap { it.allOutputs },
                        items = workingItems.toList(),
                    )
                }
            }

            queueRepository.getRecord(batchJobId)?.let { doneRecord ->
                if (!doneRecord.status.isActive) {
                    queueRepository.recordTerminalHistory(
                        record = doneRecord,
                        durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
                    )
                }
            }

            if (finalStatus == BatchJobStatus.FAILED) Result.failure() else Result.success()
            }
        } catch (_: CancellationException) {
            WorkerCheckpointHelper.handleCancellationOrPreemption(
                queueRepository = queueRepository,
                batchJobId = batchJobId,
                workingItems = workingItems
            )
        } catch (t: Throwable) {
            val safeErr = SensitiveErrorSanitizer.sanitizeThrowableMessage(
                t,
                applicationContext.getString(R.string.workflow_worker_failed)
            )
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = safeErr,
                        errorMessage = safeErr,
                        items = workingItems.toList(),
                    )
                }
            }
            Result.failure()
        } finally {
            fgsManager.endSession()
            WorkflowJobCancellationRegistry.unregister(batchJobId)
        }
    }

    companion object {
        fun persistSpecPayload(context: Context, batchId: String, spec: WorkflowBatchJobSpec): String {
            val jsonStr = spec.toJsonString()
            if (jsonStr.length <= 16_384) {
                return "${JobQueueRepository.WORKFLOW_JOB_PREFIX}$jsonStr"
            }
            val dir = File(context.filesDir, "batch_specs").apply { mkdirs() }
            val specFile = File(dir, "workflow_$batchId.json")
            specFile.writeText(jsonStr)
            return "${JobQueueRepository.WORKFLOW_JOB_FILE_PREFIX}${specFile.absolutePath}"
        }

        fun loadSpec(context: Context, serializedJob: String): WorkflowBatchJobSpec? {
            return when {
                serializedJob.startsWith(JobQueueRepository.WORKFLOW_JOB_FILE_PREFIX) -> {
                    val path = serializedJob.removePrefix(JobQueueRepository.WORKFLOW_JOB_FILE_PREFIX)
                    val file = File(path)
                    if (!file.exists()) return null
                    runCatching { WorkflowBatchJobSpec.fromJsonString(file.readText()) }.getOrNull()
                }

                serializedJob.startsWith(JobQueueRepository.WORKFLOW_JOB_PREFIX) -> {
                    val raw = serializedJob.removePrefix(JobQueueRepository.WORKFLOW_JOB_PREFIX)
                    runCatching { WorkflowBatchJobSpec.fromJsonString(raw) }.getOrNull()
                }

                else -> null
            }
        }
    }
}
