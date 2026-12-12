package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.conversion.FormatConversionBatchSpec
import com.danielsapps.suite1337.core.conversion.FormatConversionCompletionEvent
import com.danielsapps.suite1337.core.conversion.FormatConversionRegistry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object FormatConversionCancellationRegistry {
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

class FormatConversionBatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val executor = container.formatConversionExecutor

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }

        val spec = loadSpec(initialRecord.serializedJob) ?: return Result.failure()
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val target = FormatConversionRegistry.targetById(spec.targetId)
        if (target == null || !target.isVisible(settings)) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.conversion_worker_disabled)
                )
            }
            return Result.success()
        }

        val secretKey = spec.options.ephemeralSecretKey
        if (spec.options.encryptArchiveAes256 && secretKey != null &&
            !container.archiveManager.passwordStore.hasPassword(secretKey)
        ) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.FAILED,
                    errorMessage = applicationContext.getString(R.string.conversion_worker_password_expired)
                )
            }
            return Result.failure()
        }

        val startedAtMs = System.currentTimeMillis()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        val engineLabel = applicationContext.getString(R.string.conversion_worker_engine)
        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(6001)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "FormatConversionBatchWorker",
            sessionId = "fmt_conv:$batchJobId",
            batchId = batchJobId,
            deepLinkTarget = com.danielsapps.suite1337.core.navigation.NotificationDeepLinkTarget
                .EditsConversionsTab2(focusJobId = "fmt_conv:$batchJobId")
        )

        val workingItems = initialRecord.items.ifEmpty {
            spec.sources.mapIndexed { idx, src ->
                BatchFileItem(
                    id = "${batchJobId}_$idx",
                    displayName = src.displayName,
                    serializedJob = src.toJson().toString(),
                    status = BatchItemStatus.Queued,
                    engineName = engineLabel
                )
            }
        }.toMutableList()

        val affectedMountPaths = LinkedHashSet<Pair<String, String>>()
        val allOutputUris = mutableListOf<Uri>()
        var succeeded = 0
        var failed = 0

        val editRegistry = container.unifiedEditConversionRegistry
        val editJobId = "fmt_conv:$batchJobId"
        val totalSources = spec.sources.size.coerceAtLeast(1)
        fun publishTab2(state: EditConversionJobState, pct: Int, done: Int, detail: String = "", error: String? = null) {
            editRegistry.publish(
                EditConversionJobItem(
                    jobId = editJobId,
                    kind = EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                    rootLabel = initialRecord.title,
                    activePath = detail,
                    state = state,
                    percent = pct.coerceIn(0, 100),
                    unitsDone = done,
                    unitsTotal = totalSources,
                    itemsDone = done,
                    itemsTotal = totalSources,
                    errorDetail = error
                )
            )
        }
        editRegistry.register(
            item = EditConversionJobItem(
                jobId = editJobId,
                kind = EditConversionKind.DOCUMENT_TOOLKIT_EXPORT,
                rootLabel = initialRecord.title,
                state = EditConversionJobState.RUNNING,
                unitsTotal = totalSources,
                itemsTotal = totalSources
            ),
            jobActions = object : EditConversionJobActions {
                override fun pause() = Unit
                override fun resume() = Unit
                override fun cancel() = FormatConversionCancellationRegistry.cancel(batchJobId)
                override fun retry() = Unit
            }
        )

        return try {
            val job = currentCoroutineContext()[Job]
            if (job != null) FormatConversionCancellationRegistry.register(batchJobId, job)

            fgsManager.updateProgress(0, applicationContext.getString(R.string.conversion_worker_preparing))
            publishTab2(EditConversionJobState.RUNNING, 0, 0, applicationContext.getString(R.string.conversion_worker_preparing))
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    progressPercent = 0,
                    statusDetail = applicationContext.getString(R.string.conversion_worker_preparing),
                    engineName = engineLabel,
                    items = workingItems.toList()
                )
            }

            spec.sources.forEachIndexed { idx, source ->
                if (isStopped) throw CancellationException("Format conversion worker stopped")
                val existingStatus = workingItems.getOrNull(idx)?.status
                if (existingStatus is BatchItemStatus.Succeeded) {
                    succeeded++
                    allOutputUris += existingStatus.allOutputs
                    return@forEachIndexed
                }
                if (existingStatus is BatchItemStatus.Cancelled) {
                    return@forEachIndexed
                }

                val itemDetail = applicationContext.getString(
                    R.string.conversion_worker_item_progress,
                    idx + 1,
                    spec.sources.size,
                    source.displayName
                )
                val basePct = (idx * 100) / spec.sources.size.coerceAtLeast(1)
                fgsManager.updateProgress(basePct, itemDetail)
                publishTab2(EditConversionJobState.RUNNING, basePct, idx, itemDetail)
                workingItems[idx] = workingItems[idx].copy(status = BatchItemStatus.Running(0))
                queueRepository.updateRecord(batchJobId) {
                    it.copy(progressPercent = basePct, statusDetail = itemDetail, items = workingItems.toList())
                }

                try {
                    val result = container.multiLaneJobScheduler.withDiskIoPermit(
                        priority = initialRecord.priority,
                        label = source.displayName
                    ) {
                        executor.convertSingleSource(
                            source = source,
                            target = target,
                            options = spec.options,
                            parentNotificationSessionId = "fmt_conv:$batchJobId",
                            batchId = batchJobId
                        ) { itemPct ->
                            val overall = (((idx * 100) + itemPct) / spec.sources.size.coerceAtLeast(1)).coerceIn(0, 99)
                            fgsManager.updateProgressAsync(overall, itemDetail)
                            publishTab2(EditConversionJobState.RUNNING, overall, idx, itemDetail)
                        }
                    }
                    val primaryUri = toUri(result.primaryOutputUriString)
                    val extras = result.extraOutputUris.map(::toUri)
                    allOutputUris += primaryUri
                    allOutputUris += extras
                    if (result.outputMountId != null && result.outputPath != null) {
                        val root = container.mountRegistry.getFileSystem(result.outputMountId)?.rootPath ?: "/"
                        val parent = ExplorerPathUtils.parentPath(result.outputPath, root) ?: result.outputPath
                        affectedMountPaths += result.outputMountId to parent
                    }
                    if (source.mountId != null && source.path != null) {
                        val root = container.mountRegistry.getFileSystem(source.mountId)?.rootPath ?: "/"
                        val parent = ExplorerPathUtils.parentPath(source.path, root) ?: source.path
                        affectedMountPaths += source.mountId to parent
                    }
                    succeeded++
                    workingItems[idx] = workingItems[idx].copy(
                        status = BatchItemStatus.Succeeded(
                            outputUri = primaryUri,
                            allOutputs = listOf(primaryUri) + extras
                        ),
                        engineName = engineLabel
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    failed++
                    val userError = UserFriendlyErrorMapper.map(t).asString(applicationContext)
                    workingItems[idx] = workingItems[idx].copy(
                        status = BatchItemStatus.Failed(
                            reason = userError,
                            technicalDetails = SensitiveErrorSanitizer.sanitizeMessage(t.message)
                        )
                    )
                }
            }

            val finalStatus = when {
                succeeded > 0 && failed == 0 -> BatchJobStatus.SUCCEEDED
                succeeded > 0 && failed > 0 -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }
            val finalDetail = if (failed == 0) {
                applicationContext.resources.getQuantityString(R.plurals.conversion_worker_completed, succeeded, succeeded)
            } else {
                applicationContext.getString(R.string.conversion_worker_partial, succeeded, failed)
            }
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = finalStatus,
                        progressPercent = 100,
                        statusDetail = finalDetail,
                        engineName = engineLabel,
                        outputUris = allOutputUris.toList(),
                        items = workingItems.toList()
                    )
                }
            }
            queueRepository.getRecord(batchJobId)?.let { done ->
                if (!done.status.isActive) {
                    runCatching {
                        queueRepository.recordTerminalHistory(
                            record = done,
                            durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                        )
                    }
                }
            }
            executor.notifyCompletion(
                FormatConversionCompletionEvent(
                    batchId = batchJobId,
                    affectedMountPaths = affectedMountPaths,
                    succeededCount = succeeded,
                    failedCount = failed,
                    cancelled = false
                )
            )
            publishTab2(
                state = if (succeeded > 0 || finalStatus == BatchJobStatus.SUCCEEDED) EditConversionJobState.COMPLETED else EditConversionJobState.FAILED,
                pct = 100,
                done = succeeded,
                detail = finalDetail,
                error = if (succeeded == 0 && failed > 0) finalDetail else null
            )
            if (succeeded > 0 || finalStatus == BatchJobStatus.SUCCEEDED) Result.success() else Result.failure()
        } catch (_: CancellationException) {
            publishTab2(EditConversionJobState.CANCELLED, ((succeeded * 100) / totalSources).coerceIn(0, 100), succeeded)
            val outcome = WorkerCheckpointHelper.handleCancellationOrPreemption(
                queueRepository = queueRepository,
                batchJobId = batchJobId,
                workingItems = workingItems
            )
            executor.notifyCompletion(
                FormatConversionCompletionEvent(
                    batchId = batchJobId,
                    affectedMountPaths = affectedMountPaths,
                    succeededCount = succeeded,
                    failedCount = failed,
                    cancelled = true
                )
            )
            outcome
        } finally {
            FormatConversionCancellationRegistry.unregister(batchJobId)
            secretKey?.let { container.archiveManager.passwordStore.removePassword(it) }
            fgsManager.endSession()
        }
    }

    private fun toUri(raw: String): Uri =
        if (raw.startsWith("/")) Uri.fromFile(File(raw)) else Uri.parse(raw)

    companion object {
        fun persistSpecPayload(context: Context, batchId: String, spec: FormatConversionBatchSpec): String {
            val json = spec.toJsonString()
            if (json.length <= 8_192) {
                return "${JobQueueRepository.FORMAT_CONVERSION_JOB_PREFIX}$json"
            }
            val dir = File(context.filesDir, "batch_specs").apply { mkdirs() }
            val file = File(dir, "conv_$batchId.json")
            file.writeText(json)
            return "${JobQueueRepository.FORMAT_CONVERSION_JOB_FILE_PREFIX}${file.absolutePath}"
        }

        fun loadSpec(serialized: String): FormatConversionBatchSpec? {
            return runCatching {
                when {
                    serialized.startsWith(JobQueueRepository.FORMAT_CONVERSION_JOB_PREFIX) ->
                        FormatConversionBatchSpec.fromJsonString(
                            serialized.removePrefix(JobQueueRepository.FORMAT_CONVERSION_JOB_PREFIX)
                        )
                    serialized.startsWith(JobQueueRepository.FORMAT_CONVERSION_JOB_FILE_PREFIX) -> {
                        val file = File(serialized.removePrefix(JobQueueRepository.FORMAT_CONVERSION_JOB_FILE_PREFIX))
                        if (!file.isFile) return null
                        FormatConversionBatchSpec.fromJsonString(file.readText())
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
}
