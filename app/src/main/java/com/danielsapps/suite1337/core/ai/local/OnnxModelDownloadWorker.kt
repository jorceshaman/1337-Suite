package com.danielsapps.suite1337.core.ai.local

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URL

data class ModelDownloadStatus(
    val modelId: String,
    val state: WorkInfo.State,
    val progressPercent: Int,
    val detail: String,
    val errorMessage: String? = null,
    val waitingForWifi: Boolean = false,
    val queuePosition: Int? = null
)

/**
 * Enforces the 2-concurrent FIFO queue ceiling across ONNX model downloads and publishes
 * live 1-based queue positions (`Queued (#N)`) so the UI never spins beyond 2 concurrent streams.
 */
object OnnxModelDownloadQueueGate {
    const val MAX_CONCURRENT_DOWNLOADS = 2

    /**
     * One ticket per `withSlot` call. Slots are tracked by ticket identity rather than by model id: with
     * `ExistingWorkPolicy.REPLACE` the cancelled old worker and its replacement briefly share a model id, and
     * keying slots by id let the replacement run slot-less (then the old worker's `finally` freed a slot it did
     * not own), so a third download could start and the 2-stream ceiling was broken.
     */
    private class Ticket(val modelId: String)

    private val lock = Any()
    private val activeTickets = ArrayList<Ticket>()
    private val waiters = ArrayDeque<Pair<Ticket, CompletableDeferred<Unit>>>()
    private val _queuePositions = MutableStateFlow<Map<String, Int>>(emptyMap())
    val queuePositionsFlow: StateFlow<Map<String, Int>> = _queuePositions.asStateFlow()

    suspend fun <T> withSlot(
        modelId: String,
        onQueued: suspend (position: Int) -> Unit = {},
        block: suspend () -> T
    ): T {
        val ticket = Ticket(modelId)
        val deferred = synchronized(lock) {
            if (waiters.isEmpty() && activeTickets.size < MAX_CONCURRENT_DOWNLOADS) {
                activeTickets.add(ticket)
                null
            } else {
                val d = CompletableDeferred<Unit>()
                waiters.addLast(ticket to d)
                publishPositionsLocked()
                d
            }
        }
        if (deferred != null) {
            val pos = synchronized(lock) {
                val idx = waiters.indexOfFirst { it.first === ticket }
                if (idx >= 0) idx + 1 else 1
            }
            try {
                onQueued(pos)
                deferred.await()
            } catch (t: Throwable) {
                synchronized(lock) {
                    val stillWaiting = waiters.removeAll { it.second === deferred }
                    // Cancelled after dispatch already granted us a slot: hand it back, or it leaks forever.
                    if (!stillWaiting) activeTickets.remove(ticket)
                    dispatchLocked()
                    publishPositionsLocked()
                }
                throw t
            }
        }
        return try {
            block()
        } finally {
            synchronized(lock) {
                activeTickets.remove(ticket)
                dispatchLocked()
                publishPositionsLocked()
            }
        }
    }

    private fun dispatchLocked() {
        while (activeTickets.size < MAX_CONCURRENT_DOWNLOADS && waiters.isNotEmpty()) {
            val (nextTicket, nextDeferred) = waiters.removeFirst()
            if (!nextDeferred.isActive) continue
            activeTickets.add(nextTicket)
            if (!nextDeferred.complete(Unit)) {
                activeTickets.remove(nextTicket)
            }
        }
    }

    private fun publishPositionsLocked() {
        _queuePositions.value = if (waiters.isEmpty()) {
            emptyMap()
        } else {
            buildMap {
                waiters.forEachIndexed { index, (ticket, _) ->
                    putIfAbsent(ticket.modelId, index + 1)
                }
            }
        }
    }

    /** Test hook: number of downloads currently holding a slot. */
    internal fun activeCountForTest(): Int = synchronized(lock) { activeTickets.size }
}
/**
 * WorkManager helper for scheduling, cancelling, and observing user-initiated ONNX model downloads.
 * Respects `AppSettings.allowMobileDataTransfers` (`NetworkType.CONNECTED` when allowed, or
 * `NetworkType.UNMETERED` with a 1-tap `forceMobileData = true` override).
 */
object OnnxModelDownloadScheduler {
    const val TAG_ALL_MODEL_DOWNLOADS = "onnx_model_download"
    const val KEY_MODEL_ID = "model_id"
    const val KEY_ALLOW_MOBILE_OVERRIDE = "allow_mobile_override"
    const val KEY_PROGRESS = "progress_percent"
    const val KEY_DETAIL = "detail"
    const val KEY_ERROR = "error"

    fun uniqueWorkName(modelId: String): String = "onnx_download_$modelId"

    fun enqueueDownload(
        context: Context,
        modelId: String,
        allowMobileDataSetting: Boolean,
        forceMobileDataOverride: Boolean = false
    ) {
        val networkType = if (allowMobileDataSetting || forceMobileDataOverride) {
            NetworkType.CONNECTED
        } else {
            NetworkType.UNMETERED
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(networkType)
            .setRequiresStorageNotLow(true)
            .build()

        val request = OneTimeWorkRequestBuilder<OnnxModelDownloadWorker>()
            .setConstraints(constraints)
            .setInputData(
                workDataOf(
                    KEY_MODEL_ID to modelId,
                    KEY_ALLOW_MOBILE_OVERRIDE to forceMobileDataOverride
                )
            )
            .addTag(TAG_ALL_MODEL_DOWNLOADS)
            .addTag(modelTag(modelId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(modelId),
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun enqueueBatchDownloads(
        context: Context,
        modelIds: Collection<String>,
        allowMobileDataSetting: Boolean,
        forceMobileDataOverride: Boolean = false
    ) {
        modelIds.distinct().forEach { id ->
            enqueueDownload(
                context = context,
                modelId = id,
                allowMobileDataSetting = allowMobileDataSetting,
                forceMobileDataOverride = forceMobileDataOverride
            )
        }
    }

    fun cancelDownload(context: Context, modelId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(modelId))
    }

    fun cancelAllDownloads(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_ALL_MODEL_DOWNLOADS)
    }

    fun observeDownloadStatuses(context: Context): Flow<Map<String, ModelDownloadStatus>> {
        return combine(
            WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG_ALL_MODEL_DOWNLOADS),
            OnnxModelDownloadQueueGate.queuePositionsFlow
        ) { infos, queuePositions ->
            var fallbackPos = queuePositions.values.maxOrNull() ?: 0
            buildMap {
                infos.sortedBy { it.id.toString() }.forEach { info ->
                    val modelId = info.tags
                        .firstOrNull { it.startsWith("onnx_model:") }
                        ?.removePrefix("onnx_model:")
                        ?: return@forEach
                    val progress = info.progress.getInt(KEY_PROGRESS, 0)
                    val detail = info.progress.getString(KEY_DETAIL).orEmpty()
                    val error = info.outputData.getString(KEY_ERROR)
                    val waitingForWifi = info.state == WorkInfo.State.ENQUEUED
                    val gatePos = queuePositions[modelId]
                    val resolvedPos = when {
                        gatePos != null -> gatePos
                        info.state == WorkInfo.State.RUNNING && progress <= 0 && detail.startsWith("Queued") -> ++fallbackPos
                        else -> null
                    }
                    put(
                        modelId,
                        ModelDownloadStatus(
                            modelId = modelId,
                            state = info.state,
                            progressPercent = progress,
                            detail = detail,
                            errorMessage = error,
                            waitingForWifi = waitingForWifi,
                            queuePosition = resolvedPos
                        )
                    )
                }
            }
        }
    }

    private fun modelTag(modelId: String): String = "onnx_model:$modelId"
}

/**
 * Background WorkManager downloader for catalog `.onnx` model packs and sidecar tables.
 * Uses [OnnxModelPackDownloader] for atomic `.part` staging, per-file byte-size & SHA-256
 * verification, GitHub 302 redirect handling, and ONNX Runtime graph validation.
 */
class OnnxModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val modelId = inputData.getString(OnnxModelDownloadScheduler.KEY_MODEL_ID)
            ?: return@withContext Result.failure(
                workDataOf(OnnxModelDownloadScheduler.KEY_ERROR to applicationContext.getString(R.string.onnx_worker_err_missing_id))
            )

        val spec = LocalAiModelRegistry.findCatalogById(modelId)
            ?: return@withContext Result.failure(
                workDataOf(
                    OnnxModelDownloadScheduler.KEY_ERROR to applicationContext.getString(
                        R.string.onnx_worker_err_unknown_model,
                        modelId
                    )
                )
            )

        if (spec.isBundled || spec.artifacts.isEmpty()) {
            return@withContext Result.success()
        }

        val container = (applicationContext as VideoEditorApplication).container
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        if (!settings.isFeatureVisible(AppFeature.LOCAL_AI_MODEL_MANAGER)) {
            return@withContext Result.failure(
                workDataOf(
                    OnnxModelDownloadScheduler.KEY_ERROR to applicationContext.getString(R.string.onnx_worker_err_disabled)
                )
            )
        }
        val repository = container.localAiModelRepository
        val downloadManager = container.onnxModelDownloadManager
        val sessionPool = container.onnxSessionPool
        val notificationId = 7200 + (modelId.hashCode() and 0x3FF)
        val startedAtMs = System.currentTimeMillis()
        val fgsType = FgsQuotaType.DATA_SYNC
        var fgsSessionId: String? = null
        val allowFgs = container.foregroundServiceQuotaTracker.canStartForeground(fgsType)

        var downloadedCumulative = 0L
        var lastPartPath: String? = null
        var validationHeaderSent = false
        val allArtifactsPinned = spec.artifacts.all { !it.sha256.isNullOrBlank() }
        val totalSpecBytes = spec.files.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val primaryUrl = spec.files.firstOrNull()?.downloadUrl.orEmpty()

        try {
            downloadManager?.enqueueOrStart(
                modelId = modelId,
                title = spec.name,
                downloadUrl = primaryUrl,
                totalBytes = totalSpecBytes,
                partFilePath = spec.files.firstOrNull()?.let {
                    "${repository.modelsRootDir.absolutePath}/${modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_")}/${it.assetName}.part"
                }
            )
            val packResult = OnnxModelDownloadQueueGate.withSlot(
                modelId = modelId,
                onQueued = { position ->
                    updateStatus(
                        notificationId = notificationId,
                        title = applicationContext.getString(R.string.onnx_worker_title_queued, spec.name),
                        percent = 0,
                        detail = applicationContext.getString(R.string.onnx_worker_queued_pos, position),
                        useForeground = false
                    )
                }
            ) {
                val fgStarted = updateStatus(
                    notificationId = notificationId,
                    title = applicationContext.getString(R.string.onnx_worker_title_downloading, spec.name),
                    percent = 1,
                    detail = applicationContext.getString(R.string.onnx_worker_detail_connecting),
                    useForeground = allowFgs
                )
                if (fgStarted && allowFgs) {
                    fgsSessionId = runCatching {
                        container.foregroundServiceQuotaTracker.startSession(fgsType, "OnnxModelDownloadWorker")
                    }.getOrNull()
                }

                OnnxModelPackDownloader.downloadModelPackAtomically(
                    spec = spec,
                    modelsRootDir = repository.modelsRootDir,
                    httpClient = sharedHttpClient,
                    allowLoopbackHttpForTests = false,
                    preservePartOnInterrupt = true,
                    isCancelled = { isStopped },
                    onnxValidator = { onnxFile ->
                        if (!validationHeaderSent) {
                            validationHeaderSent = true
                            val canVerifyFgs = fgsSessionId != null &&
                                container.foregroundServiceQuotaTracker.canStartForeground(fgsType)
                            updateStatus(
                                notificationId = notificationId,
                                title = applicationContext.getString(R.string.onnx_worker_title_verifying, spec.name),
                                percent = 97,
                                detail = applicationContext.getString(
                                    if (allArtifactsPinned) {
                                        R.string.onnx_worker_detail_verifying_pinned
                                    } else {
                                        R.string.onnx_worker_detail_verifying_unpinned
                                    }
                                ),
                                useForeground = canVerifyFgs
                            )
                        }
                        val probe = sessionPool.probeModelMetadata(onnxFile)
                        if (probe.inputNames.isEmpty() || probe.outputNames.isEmpty()) {
                            throw IOException(
                                applicationContext.getString(
                                    R.string.onnx_worker_err_corrupt_graph,
                                    onnxFile.name
                                )
                            )
                        }
                    },
                    onPartCheckpoint = { partPath, confirmed, total, etag ->
                        lastPartPath = partPath
                        downloadedCumulative = confirmed
                        downloadManager?.reportProgress(modelId, partPath, confirmed, total, etag)
                    },
                    onProgress = { fileIndex, fileCount, cumulativeBytes, totalBytes ->
                        downloadedCumulative = cumulativeBytes
                        val pct = ((cumulativeBytes * 95L) / totalBytes.coerceAtLeast(1L))
                            .toInt()
                            .coerceIn(1, 95)
                        val stepLabel = if (fileCount > 1) {
                            applicationContext.getString(
                                R.string.onnx_worker_detail_file_step,
                                fileIndex + 1,
                                fileCount,
                                pct
                            )
                        } else {
                            "${LocalAiModelRegistry.formatFileSize(cumulativeBytes)} / ${LocalAiModelRegistry.formatFileSize(totalBytes)}"
                        }
                        val canContinueFgs = fgsSessionId != null &&
                            container.foregroundServiceQuotaTracker.canStartForeground(fgsType)
                        updateStatus(
                            notificationId = notificationId,
                            title = applicationContext.getString(R.string.onnx_worker_title_downloading, spec.name),
                            percent = pct,
                            detail = stepLabel,
                            useForeground = canContinueFgs
                        )
                    }
                )
            }

            downloadedCumulative = packResult.totalBytes
            downloadManager?.markCompleted(modelId, downloadedCumulative)

            repository.registerDownloadedModel(
                modelId = modelId,
                filesByRole = packResult.filesByRole,
                primarySha256 = packResult.primarySha256,
                sha256ByRole = packResult.sha256ByRole
            )
            updateStatus(
                notificationId = notificationId,
                title = applicationContext.getString(R.string.onnx_worker_title_installed, spec.name),
                percent = 100,
                detail = applicationContext.getString(R.string.onnx_worker_detail_ready),
                useForeground = false
            )
            val integrityLabel = applicationContext.getString(integritySummaryRes(allArtifactsPinned))
            runCatching {
                container.activityHistoryRepository.recordCompleted(
                    category = ActivityCategory.REMOTE_TRANSFER,
                    title = applicationContext.getString(R.string.onnx_worker_history_title, spec.name),
                    subtitle = applicationContext.getString(
                        R.string.onnx_worker_history_subtitle,
                        LocalAiModelRegistry.formatFileSize(downloadedCumulative),
                        integrityLabel
                    ),
                    status = applicationContext.getString(R.string.onnx_worker_status_completed),
                    engineOrTierLabel = applicationContext.getString(R.string.onnx_worker_engine_label),
                    rerunType = ActivityRerunType.NONE,
                    bytesProcessed = downloadedCumulative,
                    durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                )
            }
            Result.success()
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                downloadManager?.markInterrupted(
                    modelId = modelId,
                    confirmedBytes = downloadedCumulative,
                    totalBytes = totalSpecBytes,
                    partPath = lastPartPath,
                    userPaused = true
                )
            }
            throw ce
        } catch (t: Throwable) {
            val safeError = t.message ?: applicationContext.getString(R.string.onnx_worker_err_failed)
            withContext(NonCancellable) {
                downloadManager?.markInterrupted(
                    modelId = modelId,
                    confirmedBytes = downloadedCumulative,
                    totalBytes = totalSpecBytes,
                    partPath = lastPartPath,
                    userPaused = isStopped,
                    errorMessage = safeError
                )
            }
            if (!isStopped) {
                runCatching {
                    container.activityHistoryRepository.recordCompleted(
                        category = ActivityCategory.REMOTE_TRANSFER,
                        title = applicationContext.getString(R.string.onnx_worker_history_title, spec.name),
                        subtitle = applicationContext.getString(R.string.onnx_worker_history_interrupted),
                        status = applicationContext.getString(R.string.onnx_worker_status_failed),
                        engineOrTierLabel = applicationContext.getString(R.string.onnx_worker_engine_label),
                        rerunType = ActivityRerunType.ONNX_MODEL_DOWNLOAD,
                        rerunPayload = modelId,
                        errorMessage = safeError,
                        bytesProcessed = downloadedCumulative,
                        durationMs = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                    )
                }
            }
            Result.failure(
                workDataOf(
                    OnnxModelDownloadScheduler.KEY_ERROR to safeError
                )
            )
        } finally {
            withContext(NonCancellable) {
                runCatching { container.foregroundServiceQuotaTracker.endSession(fgsSessionId) }
                if (fgsSessionId == null) {
                    notificationHelper.cancelNotification(notificationId)
                }
            }
        }
    }

    private suspend fun updateStatus(
        notificationId: Int,
        title: String,
        percent: Int,
        detail: String,
        useForeground: Boolean
    ): Boolean {
        setProgress(
            workDataOf(
                OnnxModelDownloadScheduler.KEY_PROGRESS to percent,
                OnnxModelDownloadScheduler.KEY_DETAIL to detail
            )
        )
        if (useForeground) {
            val fgOk = runCatching {
                setForeground(
                    notificationHelper.createForegroundInfo(
                        workId = id,
                        notificationId = notificationId,
                        title = title,
                        progressPercent = percent,
                        detailText = detail,
                        fgsType = FgsQuotaType.DATA_SYNC
                    )
                )
                true
            }.getOrDefault(false)
            if (fgOk) return true
        }
            notificationHelper.notifyStandardProgress(
                workId = id,
                notificationId = notificationId,
                title = title,
                progressPercent = percent,
                detailText = detail,
                ongoing = percent < 100
            )
        return false
    }

    companion object {
        private val sharedHttpClient: OkHttpClient by lazy {
            OnnxModelPackDownloader.buildHttpClient(allowLoopbackHttpForTests = false)
        }

        internal fun resolveSafeHttpsUrl(
            baseUrl: String?,
            location: String,
            allowLoopbackHttpForTests: Boolean = false
        ): String {
            val resolved = if (baseUrl.isNullOrBlank()) URL(location) else URL(URL(baseUrl), location)
            val isHttps = resolved.protocol.equals("https", ignoreCase = true)
            val isLoopbackHttp = allowLoopbackHttpForTests &&
                resolved.protocol.equals("http", ignoreCase = true) &&
                resolved.host in setOf("127.0.0.1", "localhost", "::1")
            if (!isHttps && !isLoopbackHttp) {
                throw IOException("Blocked non-HTTPS model download URL or redirect: ${resolved.protocol}")
            }
            return resolved.toString()
        }

        internal fun integritySummaryRes(allArtifactsPinned: Boolean): Int =
            if (allArtifactsPinned) {
                R.string.onnx_worker_integrity_verified
            } else {
                R.string.onnx_worker_integrity_unpinned
            }

        internal fun integritySummaryLabel(allArtifactsPinned: Boolean): String =
            if (allArtifactsPinned) {
                "SHA-256 verified"
            } else {
                "Unpinned catalog digest (hash computed)"
            }
    }
}
