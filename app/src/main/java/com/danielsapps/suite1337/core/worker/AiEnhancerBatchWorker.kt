package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.enhancer.AiImageEnhancerEngine
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerBatchJobSpec
import com.danielsapps.suite1337.core.scheduler.CrossStagePipeline
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppFeature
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
import kotlin.math.roundToInt

object AiEnhancerJobCancellationRegistry {
    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun register(batchJobId: String, job: Job) {
        activeJobs[batchJobId] = job
    }

    fun cancel(batchJobId: String) {
        activeJobs[batchJobId]?.cancel()
    }

    fun unregister(batchJobId: String) {
        activeJobs.remove(batchJobId)
    }
}

class AiEnhancerBatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val enhancerEngine = container.aiImageEnhancerEngine

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }

        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.AI_IMAGE_ENHANCER)) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.enhancer_worker_disabled)
                )
            }
            return Result.success()
        }

        val spec = loadSpec(applicationContext, initialRecord.serializedJob) ?: return Result.failure()
        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }

        val workingItems = if (initialRecord.items.isNotEmpty()) {
            initialRecord.items.toMutableList()
        } else {
            spec.items.map { item ->
                BatchFileItem(
                    id = UUID.randomUUID().toString(),
                    displayName = item.displayName,
                    serializedJob = item.uriString,
                    status = BatchItemStatus.Queued,
                    engineName = applicationContext.getString(R.string.enhancer_worker_engine_default)
                )
            }.toMutableList()
        }

        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(4001)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "AiEnhancerBatchWorker"
        )

        return try {
            val currentJob = kotlinx.coroutines.currentCoroutineContext()[Job]
            if (currentJob != null) {
                AiEnhancerJobCancellationRegistry.register(batchJobId, currentJob)
            }
            fgsManager.updateProgress(0, applicationContext.getString(R.string.enhancer_worker_preparing))
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    progressPercent = 0,
                    statusDetail = applicationContext.getString(R.string.enhancer_worker_init, workingItems.size),
                    engineName = applicationContext.getString(spec.config.executionBackend.labelRes)
                )
            }
            container.onnxSessionPool.withQueueLease("AiEnhancerBatchWorker") {
            val totalCount = workingItems.size.coerceAtLeast(1)
            val stateMutex = Mutex()
            val scheduler = container.multiLaneJobScheduler
            var livePriority: JobPriority = initialRecord.priority
            var lastNotifyElapsedMs = 0L
            var lastReportedPct = -1

            suspend fun isBatchStoppedOrItemSkipped(index: Int): Boolean {
                if (isStopped) throw CancellationException("WorkManager stop signal")
                val live = queueRepository.getRecord(batchJobId)
                if (live != null) {
                    if (live.status == BatchJobStatus.CANCELLED || live.status == BatchJobStatus.PAUSED) {
                        throw CancellationException("Batch ${live.status.label.lowercase()}")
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

            CrossStagePipeline.executeThreeStage(
                items = workingItems.toList(),
                prefetchBuffer = 1,
                commitBuffer = 1,
                shouldSkipItem = { idx, _ -> isBatchStoppedOrItemSkipped(idx) },
                cleanupPrepared = { it.close() },
                cleanupComputed = { it.close() },
                stage1Prefetch = { index, item ->
                    val photoUri = Uri.parse(item.serializedJob)
                    scheduler.withDiskIoPermit(
                        priority = livePriority,
                        label = "Decode ${item.displayName}"
                    ) {
                        enhancerEngine.prepareEnhancerInput(
                            photoUri = photoUri,
                            config = spec.config,
                            displayNameOverride = item.displayName
                        )
                    }
                },
                stage2Execute = { index, item, prepared ->
                    stateMutex.withLock {
                        if (workingItems[index].status !is BatchItemStatus.Running) {
                            workingItems[index] = workingItems[index].copy(status = BatchItemStatus.Running(0))
                        }
                    }
                    enhancerEngine.executeEnhancerComputePasses(
                        prepared = prepared,
                        priority = livePriority
                    ) { tilePct, tileMsg ->
                        val now = SystemClock.elapsedRealtime()
                        val completedBefore = workingItems.count {
                            it.status is BatchItemStatus.Succeeded ||
                                it.status is BatchItemStatus.Failed ||
                                it.status is BatchItemStatus.Cancelled
                        }
                        val overallPct = ((completedBefore + (tilePct.coerceIn(0, 100) / 100f)) * 100f / totalCount)
                            .roundToInt()
                            .coerceIn(0, 99)
                        if (now - lastNotifyElapsedMs >= 400L || kotlin.math.abs(overallPct - lastReportedPct) >= 4) {
                            lastNotifyElapsedMs = now
                            lastReportedPct = overallPct
                            fgsManager.updateProgressAsync(overallPct, "${index + 1}/$totalCount • $tileMsg")
                        }
                    }
                },
                stage3Commit = { index, item, computed ->
                    scheduler.withDiskIoPermit(
                        priority = livePriority,
                        label = "Export ${item.displayName}"
                    ) {
                        enhancerEngine.commitEnhancerOutput(
                            computed = computed,
                            createPreviewBitmap = false
                        )
                    }
                },
                onItemError = { index, _, _, t ->
                    stateMutex.withLock {
                        val safeErr = SensitiveErrorSanitizer.sanitizeThrowableMessage(t, t::class.java.simpleName)
                        workingItems[index] = workingItems[index].copy(
                            status = BatchItemStatus.Failed(
                                reason = safeErr,
                                technicalDetails = SensitiveErrorSanitizer.sanitizeMessage(t.stackTraceToString(), maxLen = 1000)
                            )
                        )
                        val processedNow = workingItems.count { it.status.isTerminal }
                        val pctNow = (processedNow * 100) / totalCount
                        val outputsSoFar = workingItems
                            .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                            .flatMap { it.allOutputs }
                        fgsManager.updateProgress(
                            pctNow,
                            applicationContext.getString(R.string.enhancer_worker_processed, processedNow, totalCount)
                        )
                        queueRepository.updateRecord(batchJobId) {
                            it.copy(
                                progressPercent = pctNow,
                                statusDetail = applicationContext.getString(
                                    R.string.enhancer_worker_enhanced,
                                    processedNow,
                                    totalCount
                                ),
                                outputUris = outputsSoFar,
                                items = workingItems.toList()
                            )
                        }
                    }
                },
                onItemCompleted = { index, _, runRes ->
                    stateMutex.withLock {
                        workingItems[index] = workingItems[index].copy(
                            status = BatchItemStatus.Succeeded(outputUri = runRes.exportedUri),
                            engineName = runRes.engineSummary
                        )
                        val processedNow = workingItems.count { it.status.isTerminal }
                        val pctNow = (processedNow * 100) / totalCount
                        val outputsSoFar = workingItems
                            .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                            .flatMap { it.allOutputs }
                        fgsManager.updateProgress(
                            pctNow,
                            applicationContext.getString(R.string.enhancer_worker_processed, processedNow, totalCount)
                        )
                        queueRepository.updateRecord(batchJobId) {
                            it.copy(
                                progressPercent = pctNow,
                                statusDetail = applicationContext.getString(
                                    R.string.enhancer_worker_enhanced,
                                    processedNow,
                                    totalCount
                                ),
                                outputUris = outputsSoFar,
                                items = workingItems.toList()
                            )
                        }
                    }
                }
            )

            val succeeded = workingItems.mapNotNull { it.status as? BatchItemStatus.Succeeded }
            val failed = workingItems.mapNotNull { it.status as? BatchItemStatus.Failed }
            val finalStatus = when {
                failed.isEmpty() -> BatchJobStatus.SUCCEEDED
                succeeded.isNotEmpty() -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }
            val finalDetail = when (finalStatus) {
                BatchJobStatus.SUCCEEDED ->
                    applicationContext.getString(R.string.enhancer_worker_done_all, succeeded.size)
                BatchJobStatus.PARTIAL_SUCCESS ->
                    applicationContext.getString(R.string.enhancer_worker_done_partial, succeeded.size, failed.size)
                else ->
                    failed.firstOrNull()?.reason ?: applicationContext.getString(R.string.enhancer_worker_failed)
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
                        items = workingItems.toList()
                    )
                }
            }

            queueRepository.getRecord(batchJobId)?.let { doneRecord ->
                if (!doneRecord.status.isActive) {
                    queueRepository.recordTerminalHistory(
                        record = doneRecord,
                        durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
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
                applicationContext.getString(R.string.enhancer_worker_failed)
            )
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = safeErr,
                        errorMessage = safeErr,
                        items = workingItems.toList()
                    )
                }
            }
            Result.failure()
        } finally {
            fgsManager.endSession()
            AiEnhancerJobCancellationRegistry.unregister(batchJobId)
        }
    }

    companion object {
        fun loadSpec(context: Context, serializedJob: String): EnhancerBatchJobSpec? {
            return when {
                serializedJob.startsWith(JobQueueRepository.AI_ENHANCER_JOB_FILE_PREFIX) -> {
                    val path = serializedJob.removePrefix(JobQueueRepository.AI_ENHANCER_JOB_FILE_PREFIX)
                    val file = File(path)
                    if (!file.exists()) return null
                    runCatching { EnhancerBatchJobSpec.fromJsonString(file.readText()) }.getOrNull()
                }
                serializedJob.startsWith(JobQueueRepository.AI_ENHANCER_JOB_PREFIX) -> {
                    val raw = serializedJob.removePrefix(JobQueueRepository.AI_ENHANCER_JOB_PREFIX)
                    runCatching { EnhancerBatchJobSpec.fromJsonString(raw) }.getOrNull()
                }
                else -> null
            }
        }
    }
}
