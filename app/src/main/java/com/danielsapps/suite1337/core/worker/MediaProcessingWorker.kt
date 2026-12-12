package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.media.MediaErrorMapper
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.media.MediaProgress
import com.danielsapps.suite1337.core.media.VideoCodecOption
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.LocalComputeKind
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlin.math.abs

object MediaJobCancellationRegistry {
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

class MediaProcessingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }
        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }

        val workingItems = if (initialRecord.items.isNotEmpty()) {
            initialRecord.items.toMutableList()
        } else {
            mutableListOf(
                BatchFileItem(
                    id = "${batchJobId}_0",
                    displayName = initialRecord.title,
                    serializedJob = initialRecord.serializedJob,
                    status = BatchItemStatus.Queued
                )
            )
        }

        val totalCount = workingItems.size
        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(1001)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "MediaProcessingWorker"
        )

        var lastEngineName: String? = initialRecord.engineName
        var anyRemuxed = initialRecord.wasRemuxed
        var lastNotifiedPct = -5
        var lastNotifiedAtMs = 0L

        try {
            currentCoroutineContext()[Job]?.let { currentJob ->
                MediaJobCancellationRegistry.register(batchJobId, currentJob)
            }
            fgsManager.updateProgress(
                percent = 0,
                detail = if (totalCount > 1) {
                    "Starting batch (0 / $totalCount)…"
                } else {
                    "Starting offline media pipeline…"
                }
            )
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    statusDetail = if (totalCount > 1) "0 / $totalCount processed" else "Processing…",
                    errorMessage = null,
                    technicalDetails = null,
                    items = workingItems.toList()
                )
            }
            var livePriority: JobPriority = initialRecord.priority
            for (index in workingItems.indices) {
                if (isStopped) {
                    throw CancellationException("WorkManager stopped worker")
                }
                val liveRecord = queueRepository.getRecord(batchJobId)
                if (liveRecord != null) {
                    if (liveRecord.status == BatchJobStatus.CANCELLED || liveRecord.status == BatchJobStatus.PAUSED) {
                        throw CancellationException("Media job ${liveRecord.status.label.lowercase()}")
                    }
                    livePriority = liveRecord.priority
                    val liveStatus = liveRecord.items.getOrNull(index)?.status
                    if (liveStatus != null && liveStatus != workingItems[index].status) {
                        workingItems[index] = workingItems[index].copy(status = liveStatus)
                    }
                }
                val item = workingItems[index]
                // Skip items that already succeeded, paused, or were cancelled by user control
                if (item.status is BatchItemStatus.Succeeded ||
                    item.status is BatchItemStatus.Paused ||
                    item.status is BatchItemStatus.Cancelled
                ) continue

                val completedBefore = workingItems.count { it.status.isTerminal }

                // Isolated per-file execution: a single bad/corrupt file never aborts the batch
                try {
                    val mediaJob = MediaJob.deserialize(item.serializedJob)

                    workingItems[index] = item.copy(status = BatchItemStatus.Running(0))
                    val startAggregatePct = ((completedBefore * 100) / totalCount).coerceIn(0, 99)

                    fgsManager.updateProgress(
                        percent = startAggregatePct,
                        detail = if (totalCount > 1) {
                            "Processing ${index + 1} / $totalCount: ${item.displayName}"
                        } else {
                            "Processing ${item.displayName}…"
                        }
                    )

                    queueRepository.updateRecord(batchJobId) {
                        it.copy(
                            status = BatchJobStatus.RUNNING,
                            progressPercent = startAggregatePct,
                            statusDetail = if (totalCount > 1) {
                                "$completedBefore / $totalCount processed • ${item.displayName}"
                            } else {
                                "Processing…"
                            },
                            items = workingItems.toList()
                        )
                    }

                    var itemTerminalHandled = false
                    val computeKind = classifyLocalComputeKind(mediaJob)

                    container.multiLaneJobScheduler.withLocalComputePermit(
                        kind = computeKind,
                        priority = livePriority,
                        label = item.displayName
                    ) {
                        container.mediaJobRouter.execute(mediaJob).collect { progress ->
                        when (progress) {
                            is MediaProgress.Queued -> Unit

                            is MediaProgress.Running -> {
                                lastEngineName = progress.engine.displayName
                                val now = System.currentTimeMillis()
                                val aggregatePct = (((completedBefore * 100) + progress.percent) / totalCount)
                                    .coerceIn(0, 99)
                                val shouldEmitUpdate = abs(aggregatePct - lastNotifiedPct) >= 3 ||
                                    (now - lastNotifiedAtMs) >= 450L

                                if (shouldEmitUpdate) {
                                    lastNotifiedPct = aggregatePct
                                    lastNotifiedAtMs = now
                                    workingItems[index] = workingItems[index].copy(
                                        status = BatchItemStatus.Running(progress.percent),
                                        engineName = progress.engine.displayName
                                    )
                                    val detail = if (totalCount > 1) {
                                        "${index + 1}/$totalCount (${progress.percent}%) • ${item.displayName}"
                                    } else {
                                        "${progress.percent}% • ${progress.statusMessage ?: progress.engine.displayName}"
                                    }

                                    fgsManager.updateProgressAsync(aggregatePct, detail)

                                    queueRepository.updateRecord(batchJobId) {
                                        it.copy(
                                            status = BatchJobStatus.RUNNING,
                                            progressPercent = aggregatePct,
                                            statusDetail = detail,
                                            engineName = progress.engine.displayName,
                                            wasRemuxed = progress.isRemuxing || anyRemuxed,
                                            items = workingItems.toList()
                                        )
                                    }
                                }
                            }

                            is MediaProgress.Success -> {
                                itemTerminalHandled = true
                                lastEngineName = progress.engineUsed.displayName
                                if (progress.wasRemuxed) anyRemuxed = true
                                workingItems[index] = workingItems[index].copy(
                                    status = BatchItemStatus.Succeeded(
                                        outputUri = progress.outputUri,
                                        allOutputs = progress.allOutputs,
                                        wasRemuxed = progress.wasRemuxed,
                                        warningMessage = progress.warningMessage
                                    ),
                                    engineName = progress.engineUsed.displayName
                                )
                            }

                            is MediaProgress.Error -> {
                                itemTerminalHandled = true
                                lastEngineName = progress.engineAttempted.displayName
                                val mapped = MediaErrorMapper.map(progress.throwable)
                                workingItems[index] = workingItems[index].copy(
                                    status = BatchItemStatus.Failed(
                                        reason = mapped.reason,
                                        technicalDetails = mapped.technicalDetails
                                    ),
                                    engineName = progress.engineAttempted.displayName
                                )
                            }
                        }
                    }
                    }

                    if (!itemTerminalHandled) {
                        workingItems[index] = workingItems[index].copy(
                            status = BatchItemStatus.Failed(
                                reason = "Processing ended without producing an output file"
                            )
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val mapped = MediaErrorMapper.map(t)
                    workingItems[index] = workingItems[index].copy(
                        status = BatchItemStatus.Failed(
                            reason = mapped.reason,
                            technicalDetails = mapped.technicalDetails
                        )
                    )
                }

                // Persist per-file completion immediately so UI stays responsive
                val processedNow = workingItems.count {
                    it.status is BatchItemStatus.Succeeded || it.status is BatchItemStatus.Failed
                }
                val aggregatePct = ((processedNow * 100) / totalCount).coerceIn(0, 100)
                val allOutputsSoFar = workingItems
                    .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                    .flatMap { it.allOutputs }

                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        progressPercent = aggregatePct,
                        statusDetail = if (totalCount > 1) "$processedNow / $totalCount processed" else it.statusDetail,
                        engineName = lastEngineName,
                        wasRemuxed = anyRemuxed,
                        outputUris = allOutputsSoFar,
                        items = workingItems.toList()
                    )
                }
            }

            val succeededItems = workingItems.mapNotNull { it.status as? BatchItemStatus.Succeeded }
            val failedItems = workingItems.mapNotNull { it.status as? BatchItemStatus.Failed }
            val allOutputs = succeededItems.flatMap { it.allOutputs }

            val finalStatus = when {
                failedItems.isEmpty() -> BatchJobStatus.SUCCEEDED
                succeededItems.isNotEmpty() -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }

            val summaryText = when {
                totalCount > 1 && failedItems.isNotEmpty() ->
                    "${succeededItems.size} succeeded, ${failedItems.size} failed"
                totalCount > 1 ->
                    "${succeededItems.size} succeeded"
                finalStatus == BatchJobStatus.SUCCEEDED ->
                    if (anyRemuxed) "Completed (Lossless Remux)" else "Completed"
                else ->
                    "Failed"
            }

            val topError = failedItems.firstOrNull()?.reason
            val topDetails = failedItems.firstOrNull()?.technicalDetails

            if (isStopped) {
                throw CancellationException("WorkManager stopped worker before completion")
            }

            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = finalStatus,
                        progressPercent = 100,
                        statusDetail = summaryText,
                        engineName = lastEngineName,
                        wasRemuxed = anyRemuxed,
                        outputUris = allOutputs,
                        errorMessage = if (finalStatus == BatchJobStatus.SUCCEEDED) null else topError,
                        technicalDetails = if (finalStatus == BatchJobStatus.SUCCEEDED) null else topDetails,
                        items = workingItems.toList()
                    )
                }
            }

            queueRepository.getRecord(batchJobId)?.let { finishedRecord ->
                if (!finishedRecord.status.isActive) {
                    runCatching {
                        queueRepository.recordTerminalHistory(
                            record = finishedRecord,
                            durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                        )
                    }
                }
            }

            return if (finalStatus == BatchJobStatus.FAILED) Result.failure() else Result.success()
        } catch (_: CancellationException) {
            return WorkerCheckpointHelper.handleCancellationOrPreemption(
                queueRepository = queueRepository,
                batchJobId = batchJobId,
                workingItems = workingItems
            )
        } catch (t: Throwable) {
            val mapped = MediaErrorMapper.map(t)
            val safeReason = SensitiveErrorSanitizer.sanitizeMessage(mapped.reason) ?: mapped.reason
            val safeTech = SensitiveErrorSanitizer.sanitizeMessage(mapped.technicalDetails, maxLen = 1200)
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = "Failed",
                        errorMessage = safeReason,
                        technicalDetails = safeTech,
                        items = workingItems.toList()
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
            return Result.failure()
        } finally {
            fgsManager.endSession()
            MediaJobCancellationRegistry.unregister(batchJobId)
        }
    }

    private fun classifyLocalComputeKind(job: MediaJob): LocalComputeKind = when (job) {
        is MediaJob.ExtractAudio,
        is MediaJob.AudioEnhance,
        is MediaJob.NormalizeAudio,
        is MediaJob.RemoveSilence,
        is MediaJob.EditMetadataTags,
        is MediaJob.StripExif,
        is MediaJob.StripTracks,
        is MediaJob.ShiftAudioSync,
        is MediaJob.Split,
        is MediaJob.RepairMedia -> LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX

        is MediaJob.TrimConvert -> {
            if (!job.hasVisualTransforms && job.videoCodec == VideoCodecOption.MATCH_SOURCE) {
                LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX
            } else {
                LocalComputeKind.FFMPEG_HEAVY_VIDEO
            }
        }

        is MediaJob.StudioExport -> {
            if (job.isAudioOnlyOutput ||
                (!job.hasVisualFilters && job.videoCodec == VideoCodecOption.MATCH_SOURCE)
            ) {
                LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX
            } else {
                LocalComputeKind.FFMPEG_HEAVY_VIDEO
            }
        }

        else -> LocalComputeKind.FFMPEG_HEAVY_VIDEO
    }

    companion object {
        const val KEY_BATCH_JOB_ID = "KEY_BATCH_JOB_ID"
    }
}
