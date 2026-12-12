package com.danielsapps.suite1337.core.worker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchJobSpec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchOperation
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintExifAndBitmapCodec
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintInpaintParams
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintPluginKind
import com.danielsapps.suite1337.core.ai.local.LocalAiExportFormat
import com.danielsapps.suite1337.core.ai.masking.MaskOperation
import com.danielsapps.suite1337.core.ai.masking.RasterCombineMode
import com.danielsapps.suite1337.core.ai.masking.UnifiedMaskHistoryState
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext

/**
 * Coordinates instant cancellation of in-flight IOPaint batch WorkManager jobs and their active
 * [RemoteAiCancellationToken] socket calls when cancelled from [ActivityHubScreen].
 */
object IOPaintJobCancellationRegistry {
    private data class ActiveEntry(
        val job: Job,
        val token: RemoteAiCancellationToken
    )

    private val active = ConcurrentHashMap<String, ActiveEntry>()

    fun register(batchId: String, job: Job, token: RemoteAiCancellationToken) {
        active[batchId] = ActiveEntry(job, token)
    }

    fun unregister(batchId: String) {
        active.remove(batchId)
    }

    fun cancel(batchId: String) {
        active[batchId]?.let { entry ->
            entry.token.cancel()
            entry.job.cancel()
        }
    }
}

class IOPaintBatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result {
        val batchJobId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID) ?: return Result.failure()
        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val iopaintClient = container.iopaintApiClient

        val initialRecord = queueRepository.getRecord(batchJobId) ?: return Result.failure()
        if (initialRecord.status == BatchJobStatus.CANCELLED ||
            initialRecord.status == BatchJobStatus.PAUSED
        ) {
            return Result.success()
        }

        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val configs = runCatching { container.serverConfigRepository.awaitLoadedConfigs() }
            .getOrDefault(emptyMap())
        if (!settings.isFeatureVisible(AppFeature.IOPAINT_STUDIO) ||
            configs[RemoteServiceId.IOPAINT]?.isActivelyConfigured(settings) != true
        ) {
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.CANCELLED,
                    statusDetail = applicationContext.getString(R.string.iopaint_worker_disabled)
                )
            }
            return Result.success()
        }

        val rawSerialized = initialRecord.serializedJob
        if (!rawSerialized.startsWith(JobQueueRepository.IOPAINT_JOB_PREFIX)) {
            return Result.failure()
        }
        val spec = runCatching {
            IOPaintBatchJobSpec.fromJsonString(rawSerialized.removePrefix(JobQueueRepository.IOPAINT_JOB_PREFIX))
        }.getOrElse { return Result.failure() }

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
            spec.items.mapIndexed { idx, item ->
                BatchFileItem(
                    id = "${batchJobId}_$idx",
                    displayName = item.displayName,
                    serializedJob = item.uriString,
                    status = BatchItemStatus.Queued,
                    engineName = applicationContext.getString(R.string.iopaint_engine_default)
                )
            }.toMutableList()
        }
        val totalCount = workingItems.size.coerceAtLeast(1)
        val notificationId = (batchJobId.hashCode() and 0x7FFFFFFF).coerceAtLeast(3001)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = notificationId,
            title = initialRecord.title,
            sourceTag = "IOPaintBatchWorker"
        )

        val exportFormat = runCatching { LocalAiExportFormat.valueOf(spec.exportFormatName) }
            .getOrDefault(LocalAiExportFormat.PNG)
        val templateMask = if (spec.operation == IOPaintBatchOperation.OBJECT_REMOVAL) {
            loadTemplateMask(spec.templateMaskFilePath)
        } else null
        var lastTierLabel = applicationContext.getString(R.string.iopaint_engine_default)

        try {
            currentCoroutineContext()[Job]?.let { job ->
                IOPaintJobCancellationRegistry.register(batchJobId, job, cancellationToken)
            }
            fgsManager.updateProgress(0, applicationContext.getString(R.string.iopaint_worker_connecting))
            queueRepository.updateRecord(batchJobId) {
                it.copy(
                    status = BatchJobStatus.RUNNING,
                    progressPercent = 0,
                    statusDetail = applicationContext.getString(R.string.iopaint_worker_preparing, spec.operation.label),
                    engineName = applicationContext.getString(R.string.iopaint_engine_default),
                    errorMessage = null,
                    technicalDetails = null,
                    items = workingItems.toList()
                )
            }
            if (!spec.modelName.isNullOrBlank() && spec.operation == IOPaintBatchOperation.OBJECT_REMOVAL) {
                runCatching { iopaintClient.switchModel(spec.modelName, cancellationToken) }
            }

            val exportedPaths = mutableListOf<String>()
            for (index in workingItems.indices) {
                if (isStopped) throw CancellationException("WorkManager stopped IOPaint batch")
                cancellationToken.throwIfCancelled()

                val item = workingItems[index]
                if (item.status is BatchItemStatus.Succeeded) continue

                val completedBefore = workingItems.count {
                    it.status is BatchItemStatus.Succeeded || it.status is BatchItemStatus.Failed
                }
                val startPct = ((completedBefore * 100) / totalCount).coerceIn(0, 99)

                workingItems[index] = item.copy(status = BatchItemStatus.Running(startPct))
                fgsManager.updateProgress(startPct, "${index + 1}/$totalCount • ${item.displayName}")
                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        status = BatchJobStatus.RUNNING,
                        progressPercent = startPct,
                        statusDetail = applicationContext.getString(
                            R.string.iopaint_worker_item_status,
                            completedBefore,
                            totalCount,
                            item.displayName
                        ),
                        items = workingItems.toList()
                    )
                }

                try {
                    val itemUri = Uri.parse(item.serializedJob)
                    val srcBmp = container.localAiImageEngine.loadBitmapFromUri(itemUri, maxEdgePx = 4096)
                        ?: throw IOException("Unable to decode ${item.displayName}")

                    val outBmp: Bitmap
                    try {
                        val response = when (spec.operation) {
                            IOPaintBatchOperation.OBJECT_REMOVAL -> {
                                val mask = templateMask
                                    ?: throw IOException("Template mask is missing for batch object removal.")
                                val history = UnifiedMaskHistoryState(
                                    operations = listOf(
                                        MaskOperation.RasterMask(
                                            width = mask.first,
                                            height = mask.second,
                                            alpha = mask.third,
                                            combineMode = RasterCombineMode.REPLACE,
                                            sourceLabel = "Batch Mask"
                                        )
                                    )
                                )
                                iopaintClient.inpaintBitmap(
                                    sourceBitmap = srcBmp,
                                    maskHistory = history,
                                    params = IOPaintInpaintParams(
                                        hdStrategy = spec.hdStrategy,
                                        hdResizeLimit = spec.hdResizeLimit,
                                        hdCropMargin = spec.hdCropMargin,
                                        hdCropTriggerSize = spec.hdCropTriggerSize
                                    ),
                                    sourcePathOrUri = itemUri.toString(),
                                    isBatch = true,
                                    cancellationToken = cancellationToken
                                )
                            }
                            IOPaintBatchOperation.UPSCALE_REALESRGAN -> {
                                iopaintClient.runPluginGenImage(
                                    pluginName = spec.pluginName ?: IOPaintPluginKind.REALESRGAN.defaultApiName,
                                    sourceBitmap = srcBmp,
                                    scale = spec.upscaleFactor,
                                    sourcePathOrUri = itemUri.toString(),
                                    isBatch = true,
                                    cancellationToken = cancellationToken
                                )
                            }
                            IOPaintBatchOperation.REMOVE_BG -> {
                                iopaintClient.runPluginGenImage(
                                    pluginName = spec.pluginName ?: IOPaintPluginKind.REMOVE_BG.defaultApiName,
                                    sourceBitmap = srcBmp,
                                    sourcePathOrUri = itemUri.toString(),
                                    isBatch = true,
                                    cancellationToken = cancellationToken
                                )
                            }
                            IOPaintBatchOperation.FACE_RESTORE -> {
                                iopaintClient.runPluginGenImage(
                                    pluginName = spec.pluginName ?: IOPaintPluginKind.GFPGAN.defaultApiName,
                                    sourceBitmap = srcBmp,
                                    sourcePathOrUri = itemUri.toString(),
                                    isBatch = true,
                                    cancellationToken = cancellationToken
                                )
                            }
                        }
                        lastTierLabel = "IOPaint • ${response.resolvedTier.label}"
                        outBmp = IOPaintExifAndBitmapCodec.decodeImageBytesToBitmap(response.imageBytes)
                            ?: throw IOException("IOPaint returned invalid image bytes for ${item.displayName}")
                    } finally {
                        if (!srcBmp.isRecycled) srcBmp.recycle()
                    }

                    val exportedUri = try {
                        val toolTag = when (spec.operation) {
                            IOPaintBatchOperation.OBJECT_REMOVAL -> "iopaint_erase"
                            IOPaintBatchOperation.UPSCALE_REALESRGAN -> "iopaint_upscale"
                            IOPaintBatchOperation.REMOVE_BG -> "iopaint_removebg"
                            IOPaintBatchOperation.FACE_RESTORE -> "iopaint_face"
                        }
                        IOPaintExifAndBitmapCodec.exportIOPaintBitmapNonDestructively(
                            context = applicationContext,
                            exportDestinationManager = container.exportDestinationManager,
                            bitmap = outBmp,
                            sourceUri = itemUri,
                            originalName = item.displayName,
                            format = exportFormat,
                            toolLabel = toolTag,
                            preserveExif = spec.preserveExifMetadata
                        )
                    } finally {
                        if (!outBmp.isRecycled) outBmp.recycle()
                    }

                    if (exportedUri.scheme == "file" && !exportedUri.path.isNullOrBlank()) {
                        exportedPaths += exportedUri.path!!
                    }
                    workingItems[index] = item.copy(
                        status = BatchItemStatus.Succeeded(outputUri = exportedUri),
                        engineName = lastTierLabel
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val safeMsg = SensitiveErrorSanitizer.sanitizeThrowableMessage(t, t.javaClass.simpleName)
                    workingItems[index] = item.copy(
                        status = BatchItemStatus.Failed(
                            reason = safeMsg,
                            technicalDetails = SensitiveErrorSanitizer.sanitizeMessage(t.stackTraceToString(), maxLen = 1500)
                        ),
                        engineName = lastTierLabel
                    )
                }

                val processedNow = workingItems.count {
                    it.status is BatchItemStatus.Succeeded || it.status is BatchItemStatus.Failed
                }
                val pctNow = ((processedNow * 100) / totalCount).coerceIn(0, 100)
                val outputsSoFar = workingItems
                    .mapNotNull { it.status as? BatchItemStatus.Succeeded }
                    .flatMap { it.allOutputs }

                queueRepository.updateRecord(batchJobId) {
                    it.copy(
                        progressPercent = pctNow,
                        statusDetail = applicationContext.getString(
                            R.string.iopaint_worker_processed,
                            processedNow,
                            totalCount
                        ),
                        engineName = lastTierLabel,
                        outputUris = outputsSoFar,
                        items = workingItems.toList()
                    )
                }
            }

            if (exportedPaths.isNotEmpty()) {
                runCatching {
                    MediaScannerConnection.scanFile(applicationContext, exportedPaths.toTypedArray(), null, null)
                }
            }
            runCatching { container.mediaStoreRepository.refresh() }

            val succeeded = workingItems.mapNotNull { it.status as? BatchItemStatus.Succeeded }
            val failed = workingItems.mapNotNull { it.status as? BatchItemStatus.Failed }
            val finalStatus = when {
                failed.isEmpty() -> BatchJobStatus.SUCCEEDED
                succeeded.isNotEmpty() -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.FAILED
            }
            val summary = if (failed.isEmpty()) {
                applicationContext.getString(R.string.iopaint_worker_done_all, succeeded.size)
            } else {
                applicationContext.getString(R.string.iopaint_worker_done_partial, succeeded.size, failed.size)
            }

            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = finalStatus,
                        progressPercent = 100,
                        statusDetail = summary,
                        engineName = lastTierLabel,
                        outputUris = succeeded.flatMap { it.allOutputs },
                        errorMessage = failed.firstOrNull()?.reason,
                        technicalDetails = failed.firstOrNull()?.technicalDetails,
                        items = workingItems.toList()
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

            return if (finalStatus == BatchJobStatus.FAILED) Result.failure() else Result.success()
        } catch (_: CancellationException) {
            return WorkerCheckpointHelper.handleCancellationOrPreemption(
                queueRepository = queueRepository,
                batchJobId = batchJobId,
                workingItems = workingItems
            )
        } catch (t: Throwable) {
            val msg = SensitiveErrorSanitizer.sanitizeThrowableMessage(t, t.javaClass.simpleName)
            queueRepository.updateRecord(batchJobId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = applicationContext.getString(R.string.iopaint_worker_failed),
                        errorMessage = msg,
                        technicalDetails = SensitiveErrorSanitizer.sanitizeMessage(t.stackTraceToString(), maxLen = 1500),
                        items = workingItems.toList()
                    )
                }
            }
            return Result.failure()
        } finally {
            fgsManager.endSession()
            IOPaintJobCancellationRegistry.unregister(batchJobId)
        }
    }

    private data class PreparedIOPaintInput(
        val itemUri: Uri,
        val srcBitmap: Bitmap
    )

    private data class ComputedIOPaintOutput(
        val itemUri: Uri,
        val outBitmap: Bitmap,
        val tierLabel: String
    )

    private fun loadTemplateMask(maskPath: String?): Triple<Int, Int, FloatArray>? {
        val path = maskPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val alpha = FloatArray(w * h) { i ->
                val p = pixels[i]
                (Color.red(p) * 0.299f + Color.green(p) * 0.587f + Color.blue(p) * 0.114f) / 255f
            }
            Triple(w, h, alpha)
        } finally {
            bmp.recycle()
        }
    }
}
