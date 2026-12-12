package com.danielsapps.suite1337.core.ai.tagging

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.ai.local.LocalAiCapability
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionTaskKind
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.scheduler.LocalComputeKind
import com.danielsapps.suite1337.core.settings.AppFeature
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.core.worker.MediaNotificationHelper
import com.danielsapps.suite1337.core.worker.WorkerFgsSessionManager
import com.danielsapps.suite1337.data.local.FgsQuotaType
import com.danielsapps.suite1337.data.local.MediaTagEntity
import com.danielsapps.suite1337.data.queue.BatchFileItem
import com.danielsapps.suite1337.data.queue.BatchItemStatus
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object LibraryAutoTagCancellationRegistry {
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()

    fun cancel(batchId: String) {
        if (batchId.isNotBlank()) cancelledIds.add(batchId)
    }

    fun isCancelled(batchId: String): Boolean = batchId in cancelledIds

    fun clear(batchId: String) {
        cancelledIds.remove(batchId)
    }
}

/**
 * Resumable whole-library (or multi-folder) photo auto-tagging worker routed through
 * [com.danielsapps.suite1337.core.scheduler.MultiLaneJobScheduler].
 *
 * Memory & Android 15/16 FGS safety:
 * - Holds a single warm [com.danielsapps.suite1337.core.ai.local.OnnxSessionLeaseManager] queue lease
 *   across the on-device batch (evicts immediately on drain or `TRIM_MEMORY_BACKGROUND`).
 * - Decodes subsampled bitmaps directly to model input dimensions and recycles per frame.
 * - Batch-upserts AI tags in `@Transaction` blocks every 32 photos using `<900`-param chunked deletes.
 * - Checkpoints progress cooperatively via [LibraryAutoTagCheckpointStore] on pause, stop, or memory trim.
 * - Keeps exactly 1 summary [BatchFileItem] inside `BatchJobRecord` so Room stays compact.
 */
class LibraryAutoTagWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationHelper = MediaNotificationHelper(appContext)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val batchId = inputData.getString(JobQueueRepository.KEY_BATCH_JOB_ID)
            ?: return@withContext Result.failure()

        val container = (applicationContext as VideoEditorApplication).container
        val queueRepository = container.jobQueueRepository
        val record = queueRepository.getRecord(batchId) ?: return@withContext Result.success()
        if (record.status == BatchJobStatus.CANCELLED) {
            checkpointStore(applicationContext).delete(batchId)
            return@withContext Result.success()
        }
        if (record.status == BatchJobStatus.PAUSED) {
            return@withContext Result.success()
        }

        val rawJson = record.serializedJob.removePrefix(JobQueueRepository.LIBRARY_AUTO_TAG_JOB_PREFIX)
        val spec = LibraryAutoTagSpec.fromJsonString(rawJson) ?: run {
            queueRepository.updateRecord(batchId) {
                it.copy(
                    status = BatchJobStatus.FAILED,
                    statusDetail = applicationContext.getString(R.string.ai_autotag_err_disabled),
                    errorMessage = applicationContext.getString(R.string.ai_autotag_err_disabled)
                )
            }
            return@withContext Result.failure()
        }

        val executionTarget = spec.executionTarget
        val settings = container.appSettingsPreferences.awaitLoadedSettings()
        val gateError: String? = when {
            executionTarget == AiExecutionTarget.ON_DEVICE &&
                !settings.isFeatureVisible(AppFeature.LOCAL_AI_AUTO_TAGGING) ->
                applicationContext.getString(R.string.ai_autotag_err_disabled)
            executionTarget != AiExecutionTarget.ON_DEVICE &&
                !settings.isFeatureVisible(AppFeature.AI_VISION_LLM_STUDIO) ->
                applicationContext.getString(R.string.ai_autotag_err_vision_disabled)
            executionTarget.isExternalCloud && !settings.isExternalCloudByokPermitted ->
                applicationContext.getString(R.string.ai_autotag_err_cloud_blocked)
            executionTarget == AiExecutionTarget.ON_DEVICE -> {
                container.localAiModelRepository.refreshInstalledModels()
                if (container.localAiModelRepository.resolveModelStateForCapability(
                        capability = LocalAiCapability.AUTO_IMAGE_TAGGER,
                        excludedPipelineKinds = setOf(com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind.CLIP_TEXT_ENCODER)
                    ) == null
                ) {
                    applicationContext.getString(R.string.ai_autotag_err_model_required)
                } else {
                    null
                }
            }
            else -> null
        }

        if (gateError != null) {
            queueRepository.updateRecord(batchId) {
                it.copy(
                    status = BatchJobStatus.FAILED,
                    statusDetail = gateError,
                    errorMessage = gateError,
                    items = listOf(summaryItem(batchId, it.title, rawJson, BatchItemStatus.Failed(gateError), it.engineName))
                )
            }
            return@withContext Result.failure(workDataOf(KEY_PROGRESS_DETAIL to gateError))
        }

        val engineLabel = if (executionTarget == AiExecutionTarget.ON_DEVICE) {
            spec.modelOverrideId?.let { id ->
                container.localAiModelRepository.installedModels.value.firstOrNull { it.spec.id == id }?.spec?.name
            } ?: container.localAiModelRepository.installedModelsForCapability(LocalAiCapability.AUTO_IMAGE_TAGGER)
                .firstOrNull { it.spec.pipelineKind != com.danielsapps.suite1337.core.ai.local.LocalAiPipelineKind.CLIP_TEXT_ENCODER }
                ?.spec?.name
                ?: applicationContext.getString(executionTarget.labelRes)
        } else {
            applicationContext.getString(executionTarget.labelRes)
        }

        val checkpoints = checkpointStore(applicationContext)
        val existingCheckpoint = checkpoints.load(batchId)
        val completedUris = HashSet<String>(existingCheckpoint?.completedUris.orEmpty())
        var taggedCount = existingCheckpoint?.taggedCount ?: 0
        var skippedPrivateCount = existingCheckpoint?.skippedPrivateCount ?: 0
        var failedCount = existingCheckpoint?.failedCount ?: 0

        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            FgsQuotaType.MEDIA_PROCESSING
        } else {
            FgsQuotaType.DATA_SYNC
        }
        val title = applicationContext.getString(R.string.ai_autotag_notif_title)
        val fgsSession = WorkerFgsSessionManager(
            worker = this@LibraryAutoTagWorker,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = fgsType,
            notificationId = NOTIFICATION_ID,
            title = title,
            sourceTag = "LibraryAutoTagWorker"
        )

        val lowMemoryStopRequested = AtomicBoolean(false)
        val trimCallback = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                    lowMemoryStopRequested.set(true)
                }
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() {
                lowMemoryStopRequested.set(true)
            }
        }
        applicationContext.registerComponentCallbacks(trimCallback)

        val pendingProcessedUris = ArrayList<String>(UntaggedPhotoDiffCalculator.TAG_UPSERT_BATCH_SIZE)
        val pendingTagEntities = ArrayList<MediaTagEntity>(UntaggedPhotoDiffCalculator.TAG_UPSERT_BATCH_SIZE * 8)
        val mediaTagDao = container.appDatabase.mediaTagDao()
        var totalPlanned = existingCheckpoint?.totalDiscovered ?: 0
        var haltedReason: String? = null
        val startedAtMs = System.currentTimeMillis()
        var lastUiUpdateMs = 0L

        suspend fun flushPendingBatch() {
            if (pendingProcessedUris.isEmpty()) return
            val urisToFlush = pendingProcessedUris.toList()
            val tagsToFlush = pendingTagEntities.toList()
            pendingProcessedUris.clear()
            pendingTagEntities.clear()
            withContext(NonCancellable) {
                mediaTagDao.replaceAiTagsForBatch(urisToFlush, tagsToFlush)
                completedUris.addAll(urisToFlush)
                checkpoints.appendCompletedBatch(
                    batchId = batchId,
                    processedUris = urisToFlush,
                    totalDiscovered = totalPlanned,
                    taggedCount = taggedCount,
                    skippedPrivateCount = skippedPrivateCount,
                    failedCount = failedCount
                )
            }
        }

        suspend fun publishProgress(
            processed: Int,
            total: Int,
            detail: String,
            force: Boolean = false
        ) {
            val nowMs = System.currentTimeMillis()
            if (!force && nowMs - lastUiUpdateMs < 2_500L) return
            lastUiUpdateMs = nowMs
            val safeTotal = total.coerceAtLeast(1)
            val pct = if (total > 0) ((processed * 100) / safeTotal).coerceIn(0, 100) else 0
            setProgress(
                workDataOf(
                    KEY_PROGRESS_BATCH_ID to batchId,
                    KEY_PROGRESS_PROCESSED to processed,
                    KEY_PROGRESS_TOTAL to total,
                    KEY_PROGRESS_TAGGED to taggedCount,
                    KEY_PROGRESS_SKIPPED to skippedPrivateCount,
                    KEY_PROGRESS_FAILED to failedCount,
                    KEY_PROGRESS_DETAIL to detail,
                    KEY_PROGRESS_ENGINE to engineLabel
                )
            )
            fgsSession.updateProgress(pct, detail)
            queueRepository.updateRecord(batchId) { current ->
                if (!current.status.isActive || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.RUNNING,
                        progressPercent = pct,
                        statusDetail = detail,
                        engineName = engineLabel,
                        items = listOf(summaryItem(batchId, current.title, rawJson, BatchItemStatus.Running(pct), engineLabel))
                    )
                }
            }
        }

        fun shouldStop(): Boolean =
            isStopped ||
                lowMemoryStopRequested.get() ||
                LibraryAutoTagCancellationRegistry.isCancelled(batchId)

        try {
            queueRepository.updateRecord(batchId) { current ->
                if (current.status == BatchJobStatus.CANCELLED || current.status == BatchJobStatus.PAUSED) {
                    current
                } else {
                    current.copy(
                        status = BatchJobStatus.RUNNING,
                        statusDetail = applicationContext.getString(R.string.ai_autotag_progress_preparing),
                        engineName = engineLabel,
                        items = listOf(summaryItem(batchId, current.title, rawJson, BatchItemStatus.Running(0), engineLabel))
                    )
                }
            }
            fgsSession.updateProgress(0, applicationContext.getString(R.string.ai_autotag_progress_preparing))

            val unlocked = container.privacyLockManager.isUnlocked.value
            val hiddenPermitted = spec.includeHiddenFolders &&
                settings.isHiddenFoldersFeatureEnabled &&
                (!settings.requirePrivacyAuth || unlocked)
            val targetBuckets = spec.targetBucketIds.takeIf { it.isNotEmpty() }?.toSet()
            val privacyGuard = container.cloudAiPrivacyGuard
            val protectedBuckets = settings.protectedBucketIds

            val workQueue = ArrayList<LibraryAutoTagCandidate>()
            container.mediaStoreRepository.enumerateLibraryPhotosPaged(
                includeHiddenFolders = hiddenPermitted,
                targetBucketIds = targetBuckets,
                pageSize = 250
            ) { page ->
                if (shouldStop()) return@enumerateLibraryPhotosPaged
                val pageCandidates = page.map { item ->
                    LibraryAutoTagCandidate(
                        uriString = item.uri.toString(),
                        displayName = item.displayName,
                        bucketId = item.bucketId,
                        relativePath = item.relativePath,
                        isHiddenFile = item.isHiddenFile
                    )
                }
                val alreadyTagged = if (spec.scopeMode == AutoTagScopeMode.UNTAGGED_ONLY) {
                    UntaggedPhotoDiffCalculator.computeExistingTaggedUris(
                        uris = pageCandidates.map { it.uriString }
                    ) { chunk ->
                        mediaTagDao.getAiTaggedUrisInSubset(chunk)
                    }
                } else {
                    emptySet()
                }
                val scoped = UntaggedPhotoDiffCalculator.filterToProcess(
                    candidates = pageCandidates,
                    alreadyTaggedUris = alreadyTagged,
                    scopeMode = spec.scopeMode
                )
                val privacyFiltered = UntaggedPhotoDiffCalculator.filterBatchForPrivacyGuard(
                    candidates = scoped,
                    executionTarget = executionTarget,
                    includeHiddenFolders = spec.includeHiddenFolders,
                    hiddenPermittedByLock = hiddenPermitted,
                    protectedBucketIds = protectedBuckets,
                    isProtectedLocation = { candidate ->
                        if (!executionTarget.isExternalCloud && !candidate.isHiddenFile) {
                            false
                        } else {
                            val probePath = if (candidate.relativePath.isNotBlank()) {
                                "/storage/emulated/0/${candidate.relativePath.trim('/')}/${candidate.displayName}"
                            } else {
                                candidate.uriString
                            }
                            privacyGuard.isProtectedMediaLocation(
                                localPathOrUri = probePath,
                                bucketId = candidate.bucketId,
                                protectedBucketIds = protectedBuckets
                            )
                        }
                    }
                )
                skippedPrivateCount += privacyFiltered.skippedPrivate.size
                for (allowed in privacyFiltered.allowed) {
                    if (allowed.uriString !in completedUris) {
                        workQueue.add(allowed)
                    }
                }
            }

            if (shouldStop()) {
                return@withContext handleStopResult(
                    batchId = batchId,
                    rawJson = rawJson,
                    engineLabel = engineLabel,
                    processed = completedUris.size,
                    total = totalPlanned.coerceAtLeast(completedUris.size + workQueue.size),
                    queueRepository = queueRepository,
                    checkpoints = checkpoints
                )
            }

            totalPlanned = (completedUris.size + workQueue.size).coerceAtLeast(completedUris.size)
            checkpoints.saveHeader(
                batchId = batchId,
                totalDiscovered = totalPlanned,
                taggedCount = taggedCount,
                skippedPrivateCount = skippedPrivateCount,
                failedCount = failedCount
            )

            if (workQueue.isEmpty()) {
                val summary = formatDoneSummary(
                    taggedCount = taggedCount,
                    total = totalPlanned,
                    skippedPrivate = skippedPrivateCount,
                    haltedReason = null
                )
                checkpoints.delete(batchId)
                queueRepository.updateRecord(batchId) {
                    it.copy(
                        status = BatchJobStatus.SUCCEEDED,
                        progressPercent = 100,
                        statusDetail = summary,
                        engineName = engineLabel,
                        items = listOf(summaryItem(batchId, it.title, rawJson, BatchItemStatus.Succeeded(Uri.EMPTY), engineLabel))
                    )
                }
                queueRepository.getRecord(batchId)?.let { completedRecord ->
                    queueRepository.recordTerminalHistory(completedRecord, System.currentTimeMillis() - startedAtMs)
                }
                return@withContext Result.success()
            }

            publishProgress(
                processed = completedUris.size,
                total = totalPlanned,
                detail = applicationContext.getString(
                    R.string.ai_autotag_progress_tagged_of,
                    taggedCount,
                    totalPlanned
                ),
                force = true
            )

            var processedInThisRun = 0
            val runLoop: suspend () -> Unit = {
                for (candidate in workQueue) {
                    if (shouldStop()) break
                    val processedSoFar = completedUris.size + pendingProcessedUris.size + 1
                    val detail = applicationContext.getString(
                        R.string.ai_autotag_notif_detail,
                        taggedCount,
                        totalPlanned,
                        candidate.displayName
                    )
                    publishProgress(
                        processed = processedSoFar,
                        total = totalPlanned,
                        detail = detail,
                        force = processedInThisRun == 0
                    )

                    val uri = runCatching { Uri.parse(candidate.uriString) }.getOrNull()
                    if (uri == null) {
                        failedCount++
                        pendingProcessedUris.add(candidate.uriString)
                        processedInThisRun++
                        continue
                    }

                    if (executionTarget == AiExecutionTarget.ON_DEVICE) {
                        val outcome = container.localAiImageEngine.autoTagPhoto(
                            photoUri = uri,
                            perJobOverrideModelId = spec.modelOverrideId,
                            persistToRoom = false
                        )
                        val result = outcome.getOrNull()
                        if (result != null) {
                            val nowMs = System.currentTimeMillis()
                            for (scored in result.tags) {
                                pendingTagEntities.add(
                                    MediaTagEntity(
                                        uri = candidate.uriString,
                                        tag = scored.tag,
                                        confidence = scored.confidence,
                                        source = MediaTagEntity.SOURCE_AI,
                                        createdAtMs = nowMs,
                                        modelId = result.modelId
                                    )
                                )
                            }
                            taggedCount++
                        } else {
                            failedCount++
                        }
                        pendingProcessedUris.add(candidate.uriString)
                    } else {
                        val coord = container.aiVisionAndCloudCoordinator
                        val serviceId = executionTarget.serviceId
                        val probePath = if (candidate.relativePath.isNotBlank()) {
                            "/storage/emulated/0/${candidate.relativePath.trim('/')}/${candidate.displayName}"
                        } else {
                            candidate.uriString
                        }
                        val sanitized = coord.prepareSanitizedImageFromUri(uri, preferPng = false)
                        if (sanitized == null) {
                            failedCount++
                            pendingProcessedUris.add(candidate.uriString)
                            processedInThisRun++
                            continue
                        }
                        try {
                            val analysis = if (serviceId != null) {
                                container.multiLaneJobScheduler.withRemoteAiPermit(
                                    serviceId = serviceId,
                                    sizeBytes = sanitized.bytes.size.toLong(),
                                    sessionKey = "library_autotag_${serviceId.id}"
                                ) {
                                    coord.analyzeImage(
                                        target = executionTarget,
                                        image = sanitized,
                                        taskKind = AiVisionTaskKind.AUTO_TAGS,
                                        modelOverride = spec.modelOverrideId,
                                        sourcePathOrUri = probePath,
                                        bucketId = candidate.bucketId,
                                        protectedBucketIds = protectedBuckets,
                                        isBatchOrAutoUpload = true,
                                        persistToGalleryDb = false
                                    )
                                }
                            } else {
                                coord.analyzeImage(
                                    target = executionTarget,
                                    image = sanitized,
                                    taskKind = AiVisionTaskKind.AUTO_TAGS,
                                    modelOverride = spec.modelOverrideId,
                                    sourcePathOrUri = probePath,
                                    bucketId = candidate.bucketId,
                                    protectedBucketIds = protectedBuckets,
                                    isBatchOrAutoUpload = true,
                                    persistToGalleryDb = false
                                )
                            }
                            val nowMs = System.currentTimeMillis()
                            for (tag in analysis.tags) {
                                pendingTagEntities.add(
                                    MediaTagEntity(
                                        uri = candidate.uriString,
                                        tag = tag,
                                        confidence = 0.92f,
                                        source = MediaTagEntity.SOURCE_AI,
                                        createdAtMs = nowMs,
                                        modelId = analysis.modelUsed
                                    )
                                )
                            }
                            taggedCount++
                            pendingProcessedUris.add(candidate.uriString)
                        } catch (_: RemoteAiPrivacyBlockedException) {
                            skippedPrivateCount++
                        } catch (quotaEx: RemoteAiQuotaExceededException) {
                            haltedReason = quotaEx.message?.takeIf { it.isNotBlank() }
                                ?: applicationContext.getString(R.string.ai_autotag_err_cloud_blocked)
                            break
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            failedCount++
                            pendingProcessedUris.add(candidate.uriString)
                        }
                    }

                    processedInThisRun++
                    if (pendingProcessedUris.size >= UntaggedPhotoDiffCalculator.TAG_UPSERT_BATCH_SIZE) {
                        flushPendingBatch()
                    }
                }
            }

            if (executionTarget == AiExecutionTarget.ON_DEVICE) {
                container.multiLaneJobScheduler.withLocalComputePermit(
                    kind = LocalComputeKind.ONNX_LIGHT,
                    label = title
                ) {
                    container.onnxSessionPool.withQueueLease(
                        owner = "LibraryAutoTagWorker",
                        evictOnDrain = true
                    ) {
                        runLoop()
                    }
                }
            } else {
                runLoop()
            }

            flushPendingBatch()

            if (shouldStop()) {
                return@withContext handleStopResult(
                    batchId = batchId,
                    rawJson = rawJson,
                    engineLabel = engineLabel,
                    processed = completedUris.size,
                    total = totalPlanned,
                    queueRepository = queueRepository,
                    checkpoints = checkpoints
                )
            }

            val finalSummary = formatDoneSummary(
                taggedCount = taggedCount,
                total = totalPlanned,
                skippedPrivate = skippedPrivateCount,
                haltedReason = haltedReason
            )
            val finalStatus = when {
                haltedReason != null && taggedCount == 0 -> BatchJobStatus.FAILED
                haltedReason != null -> BatchJobStatus.PARTIAL_SUCCESS
                failedCount > 0 && taggedCount == 0 -> BatchJobStatus.FAILED
                failedCount > 0 -> BatchJobStatus.PARTIAL_SUCCESS
                else -> BatchJobStatus.SUCCEEDED
            }
            val itemStatus: BatchItemStatus = when (finalStatus) {
                BatchJobStatus.FAILED -> BatchItemStatus.Failed(haltedReason ?: finalSummary)
                else -> BatchItemStatus.Succeeded(
                    outputUri = Uri.EMPTY,
                    warningMessage = if (finalStatus == BatchJobStatus.PARTIAL_SUCCESS) finalSummary else null
                )
            }
            checkpoints.delete(batchId)
            queueRepository.updateRecord(batchId) {
                it.copy(
                    status = finalStatus,
                    progressPercent = 100,
                    statusDetail = finalSummary,
                    engineName = engineLabel,
                    errorMessage = if (finalStatus == BatchJobStatus.FAILED) haltedReason ?: finalSummary else null,
                    items = listOf(summaryItem(batchId, it.title, rawJson, itemStatus, engineLabel))
                )
            }
            queueRepository.getRecord(batchId)?.let { finishedRecord ->
                queueRepository.recordTerminalHistory(finishedRecord, System.currentTimeMillis() - startedAtMs)
            }
            Result.success(
                workDataOf(
                    KEY_PROGRESS_BATCH_ID to batchId,
                    KEY_PROGRESS_PROCESSED to completedUris.size,
                    KEY_PROGRESS_TOTAL to totalPlanned,
                    KEY_PROGRESS_TAGGED to taggedCount,
                    KEY_PROGRESS_SKIPPED to skippedPrivateCount,
                    KEY_PROGRESS_FAILED to failedCount,
                    KEY_PROGRESS_DETAIL to finalSummary,
                    KEY_PROGRESS_ENGINE to engineLabel
                )
            )
        } catch (ce: CancellationException) {
            flushPendingBatch()
            handleStopResult(
                batchId = batchId,
                rawJson = rawJson,
                engineLabel = engineLabel,
                processed = completedUris.size,
                total = totalPlanned,
                queueRepository = queueRepository,
                checkpoints = checkpoints
            )
        } catch (t: Throwable) {
            flushPendingBatch()
            val friendly = UserFriendlyErrorMapper.map(t).asString(applicationContext)
            withContext(NonCancellable) {
                checkpoints.saveHeader(
                    batchId = batchId,
                    totalDiscovered = totalPlanned,
                    taggedCount = taggedCount,
                    skippedPrivateCount = skippedPrivateCount,
                    failedCount = failedCount
                )
                queueRepository.updateRecord(batchId) {
                    it.copy(
                        status = BatchJobStatus.FAILED,
                        statusDetail = friendly,
                        engineName = engineLabel,
                        errorMessage = friendly,
                        items = listOf(summaryItem(batchId, it.title, rawJson, BatchItemStatus.Failed(friendly), engineLabel))
                    )
                }
            }
            Result.failure(workDataOf(KEY_PROGRESS_DETAIL to friendly))
        } finally {
            runCatching { applicationContext.unregisterComponentCallbacks(trimCallback) }
            LibraryAutoTagCancellationRegistry.clear(batchId)
            fgsSession.endSession()
        }
    }

    private suspend fun handleStopResult(
        batchId: String,
        rawJson: String,
        engineLabel: String,
        processed: Int,
        total: Int,
        queueRepository: JobQueueRepository,
        checkpoints: LibraryAutoTagCheckpointStore
    ): Result = withContext(NonCancellable) {
        val current = queueRepository.getRecord(batchId)
        val pct = if (total > 0) ((processed * 100) / total).coerceIn(0, 99) else 0
        when (current?.status) {
            BatchJobStatus.CANCELLED -> {
                checkpoints.delete(batchId)
                Result.success()
            }
            BatchJobStatus.PAUSED -> {
                queueRepository.updateRecord(batchId) { rec ->
                    rec.copy(
                        progressPercent = pct,
                        statusDetail = applicationContext.getString(R.string.ai_autotag_progress_paused, processed, total),
                        engineName = engineLabel,
                        items = listOf(summaryItem(batchId, rec.title, rawJson, BatchItemStatus.Paused, engineLabel))
                    )
                }
                Result.success()
            }
            else -> {
                queueRepository.updateRecord(batchId) { rec ->
                    rec.copy(
                        status = BatchJobStatus.QUEUED,
                        progressPercent = pct,
                        statusDetail = queueRepository.formatCheckpointedDetail(processed, total.coerceAtLeast(processed)),
                        engineName = engineLabel,
                        items = listOf(summaryItem(batchId, rec.title, rawJson, BatchItemStatus.Queued, engineLabel))
                    )
                }
                Result.retry()
            }
        }
    }

    private fun formatDoneSummary(
        taggedCount: Int,
        total: Int,
        skippedPrivate: Int,
        haltedReason: String?
    ): String = when {
        haltedReason != null -> applicationContext.getString(
            R.string.ai_autotag_batch_done_halted,
            taggedCount,
            total,
            haltedReason
        )
        skippedPrivate > 0 -> applicationContext.getString(
            R.string.ai_autotag_batch_done_skipped,
            taggedCount,
            total,
            skippedPrivate
        )
        else -> applicationContext.getString(
            R.string.ai_autotag_batch_done,
            taggedCount,
            total
        )
    }

    private fun summaryItem(
        batchId: String,
        title: String,
        rawSpecJson: String,
        status: BatchItemStatus,
        engineName: String?
    ): BatchFileItem = BatchFileItem(
        id = "$batchId:summary",
        displayName = title,
        serializedJob = rawSpecJson,
        status = status,
        engineName = engineName
    )

    companion object {
        const val NOTIFICATION_ID = 7490
        const val KEY_PROGRESS_BATCH_ID = "batch_id"
        const val KEY_PROGRESS_PROCESSED = "processed"
        const val KEY_PROGRESS_TOTAL = "total"
        const val KEY_PROGRESS_TAGGED = "tagged"
        const val KEY_PROGRESS_SKIPPED = "skipped"
        const val KEY_PROGRESS_FAILED = "failed"
        const val KEY_PROGRESS_DETAIL = "detail"
        const val KEY_PROGRESS_ENGINE = "engine"

        fun checkpointStore(context: Context): LibraryAutoTagCheckpointStore =
            LibraryAutoTagCheckpointStore(File(context.applicationContext.filesDir, "auto_tag_checkpoints"))
    }
}
