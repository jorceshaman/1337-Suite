package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.speech.SpeechSubtitleCoordinator
import com.danielsapps.suite1337.core.ai.speech.SpeechTranscriptionProgress
import com.danielsapps.suite1337.core.ai.speech.SpeechTranscriptionRequest
import com.danielsapps.suite1337.core.ai.speech.SubtitleAndLrcFormatter
import com.danielsapps.suite1337.core.ai.stems.StemAndSubtitleBatchJobSpec
import com.danielsapps.suite1337.core.ai.stems.StemOrSubtitleTaskKind
import com.danielsapps.suite1337.core.ai.stems.StemSeparationProgress
import com.danielsapps.suite1337.core.ai.stems.StemSeparationRequest
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object AiStemJobCancellationRegistry {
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

class AiStemAndSubtitleBatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()

        if (initialRecord.status == BatchJobStatus.CANCELLED || initialRecord.status == BatchJobStatus.PAUSED) {
            return Result.success()
        }

        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.AI_SUBTITLES_STEMS)) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.feature_ai_subtitles_stems_title)
                )
            }
            return Result.success()
        }

        val spec = StemAndSubtitleBatchJobSpec.fromJsonString(
            initialRecord.serializedJob.removePrefix(JobQueueRepository.AI_STEM_SUBTITLE_JOB_PREFIX)
        ) ?: return Result.failure()

        val workingItems = if (initialRecord.items.isNotEmpty()) {
            initialRecord.items.toMutableList()
        } else {
            spec.items.map { item ->
                BatchFileItem(
                    id = UUID.randomUUID().toString(),
                    displayName = item.displayName,
                    serializedJob = item.uriString,
                    status = BatchItemStatus.Queued,
                    engineName = applicationContext.getString(R.string.feature_ai_subtitles_stems_title)
                )
            }.toMutableList()
        }

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(6101)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "AiStemAndSubtitleBatchWorker"
        )
        val startedAtMs = System.currentTimeMillis()
        val allOutputs = ArrayList<Uri>()

        return try {
            kotlinx.coroutines.currentCoroutineContext()[Job]?.let { AiStemJobCancellationRegistry.register(batchJobId, it) }
            queueRepository.updateRecord(batchJobId) {
                it.copy(status = BatchJobStatus.RUNNING, progressPercent = 0)
            }

            val total = workingItems.size.coerceAtLeast(1)
            for (index in workingItems.indices) {
                if (isStopped) throw CancellationException("WorkManager stop signal")
                val live = queueRepository.getRecord(batchJobId)
                if (live?.status == BatchJobStatus.CANCELLED || live?.status == BatchJobStatus.PAUSED) {
                    throw CancellationException("Batch ${live.status.label.lowercase()}")
                }
                val item = workingItems[index]
                if (item.status is BatchItemStatus.Succeeded || item.status is BatchItemStatus.Cancelled) {
                    (item.status as? BatchItemStatus.Succeeded)?.allOutputs?.let { allOutputs += it }
                    continue
                }
                val specItem = spec.items.getOrNull(index)
                workingItems[index] = item.copy(status = BatchItemStatus.Running(0))
                val basePct = (index * 100) / total
                queueRepository.updateRecord(batchJobId) {
                    it.copy(progressPercent = basePct, items = workingItems.toList())
                }
                fgsManager.updateProgress(basePct, item.displayName)

                try {
                    val itemOutputs = if (spec.taskKind == StemOrSubtitleTaskKind.STEM_SEPARATION) {
                        var exported: List<Uri> = emptyList()
                        container.stemSeparationCoordinator.process(
                            StemSeparationRequest(
                                sourceUriString = item.serializedJob,
                                displayName = item.displayName,
                                preset = spec.stemPreset,
                                vocalGainDb = spec.vocalGainDb,
                                backgroundGainDb = spec.backgroundGainDb,
                                preferRemoteGpu = spec.preferRemoteGpu,
                                preferredModelId = spec.preferredModelId
                            )
                        ).collect { progress ->
                            if (progress is StemSeparationProgress.SeparatingChunk) {
                                val sub = ((progress.chunkIndex * 100) / progress.totalChunks.coerceAtLeast(1))
                                val overall = (basePct + (sub / total)).coerceIn(0, 99)
                                fgsManager.updateProgress(overall, item.displayName)
                            } else if (progress is StemSeparationProgress.Completed) {
                                exported = progress.result.exportedUriStrings.map(Uri::parse)
                            }
                        }
                        exported
                    } else {
                        val exported = ArrayList<Uri>()
                        container.speechSubtitleCoordinator.transcribe(
                            SpeechTranscriptionRequest(
                                sourceUriString = item.serializedJob,
                                displayName = item.displayName,
                                backend = spec.speechBackend,
                                skipSilentPauses = spec.skipSilentPauses,
                                languageCode = spec.languageCode,
                                preferredModelId = spec.preferredModelId,
                                isHiddenNomedia = specItem?.isHiddenNomedia ?: false
                            )
                        ).collect { progress ->
                            if (progress is SpeechTranscriptionProgress.Transcribing) {
                                val overall = (basePct + (progress.percent / total)).coerceIn(0, 99)
                                fgsManager.updateProgress(overall, item.displayName)
                            } else if (progress is SpeechTranscriptionProgress.Completed) {
                                val srt = SubtitleAndLrcFormatter.formatSrt(progress.result.cues)
                                val baseName = item.displayName.substringBeforeLast('.').ifBlank { "captions" }
                                val tmp = File(applicationContext.cacheDir, "${baseName}_auto.srt")
                                tmp.writeText(srt, StandardCharsets.UTF_8)
                                try {
                                    val saved = container.exportDestinationManager.exportFile(
                                        sourceFile = tmp,
                                        extension = "srt",
                                        mimeType = "application/x-subrip",
                                        filenameContext = ExportFilenameContext(
                                            originalName = item.displayName,
                                            tool = "captions"
                                        ),
                                        useDirectDisplayName = tmp.name
                                    )
                                    exported += saved
                                } finally {
                                    runCatching { tmp.delete() }
                                }
                            }
                        }
                        exported
                    }

                    if (itemOutputs.isNotEmpty()) {
                        allOutputs += itemOutputs
                        workingItems[index] = item.copy(
                            status = BatchItemStatus.Succeeded(
                                outputUri = itemOutputs.first(),
                                allOutputs = itemOutputs
                            )
                        )
                    } else {
                        workingItems[index] = item.copy(
                            status = BatchItemStatus.Failed(
                                reason = applicationContext.getString(R.string.ai_speech_no_speech_detected)
                            )
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val safeMsg = SensitiveErrorSanitizer.sanitizeMessage(t.message)
                        ?: t.javaClass.simpleName
                    workingItems[index] = item.copy(
                        status = BatchItemStatus.Failed(reason = safeMsg)
                    )
                }
            }

            val succeededCount = workingItems.count { it.status is BatchItemStatus.Succeeded }
            val failedCount = workingItems.count { it.status is BatchItemStatus.Failed }
            val finalStatus = when {
                succeededCount == workingItems.size -> BatchJobStatus.SUCCEEDED
                succeededCount > 0 -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = finalStatus,
                    progressPercent = 100,
                    statusDetail = if (spec.taskKind == StemOrSubtitleTaskKind.STEM_SEPARATION) {
                        applicationContext.getString(R.string.ai_stems_done_msg, allOutputs.size)
                    } else {
                        applicationContext.getString(R.string.ai_stems_done_msg, succeededCount)
                    },
                    outputUris = allOutputs,
                    items = workingItems.toList()
                )
            }
            queueRepository.getRecord(batchJobId)?.let { finalRec ->
                queueRepository.recordTerminalHistory(
                    record = finalRec,
                    durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(1L)
                )
            }
            if (failedCount == workingItems.size) Result.failure() else Result.success()
        } catch (_: CancellationException) {
            queueRepository.getRecord(batchJobId)?.let { cur ->
                if (cur.status == BatchJobStatus.RUNNING || cur.status == BatchJobStatus.QUEUED) {
                    val completedCount = workingItems.count { it.status is BatchItemStatus.Succeeded }
                    queueRepository.updateRecord(batchJobId) {
                        it.copy(
                            status = BatchJobStatus.PAUSED,
                            statusDetail = queueRepository.formatCheckpointedDetail(completedCount, workingItems.size),
                            outputUris = allOutputs,
                            items = workingItems.toList()
                        )
                    }
                }
            }
            Result.success()
        } finally {
            AiStemJobCancellationRegistry.unregister(batchJobId)
            fgsManager.endSession()
        }
    }
}
