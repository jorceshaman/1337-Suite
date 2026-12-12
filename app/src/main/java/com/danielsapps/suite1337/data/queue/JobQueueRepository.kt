package com.danielsapps.suite1337.data.queue

import android.content.Context
import android.net.Uri
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerBatchJobSpec
import com.danielsapps.suite1337.core.ai.enhancer.EnhancerExecutionBackend
import com.danielsapps.suite1337.core.ai.iopaint.IOPaintBatchJobSpec
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagCancellationRegistry
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagSpec
import com.danielsapps.suite1337.core.ai.tagging.LibraryAutoTagWorker
import com.danielsapps.suite1337.core.conversion.ConversionDomain
import com.danielsapps.suite1337.core.conversion.FormatConversionBatchSpec
import com.danielsapps.suite1337.core.explorer.archive.ArchiveJobSpec
import com.danielsapps.suite1337.core.worker.FormatConversionBatchWorker
import com.danielsapps.suite1337.core.worker.FormatConversionCancellationRegistry
import com.danielsapps.suite1337.core.media.MediaJob
import com.danielsapps.suite1337.core.scheduler.JobPriority
import com.danielsapps.suite1337.core.scheduler.ResourceLane
import com.danielsapps.suite1337.core.worker.AiEnhancerBatchWorker
import com.danielsapps.suite1337.core.worker.AiEnhancerJobCancellationRegistry
import com.danielsapps.suite1337.core.worker.AiStemAndSubtitleBatchWorker
import com.danielsapps.suite1337.core.worker.AiStemJobCancellationRegistry
import com.danielsapps.suite1337.core.ai.stems.StemAndSubtitleBatchJobSpec
import com.danielsapps.suite1337.core.worker.ArchiveJobCancellationRegistry
import com.danielsapps.suite1337.core.worker.ArchiveProcessingWorker
import com.danielsapps.suite1337.core.worker.IOPaintBatchWorker
import com.danielsapps.suite1337.core.worker.IOPaintJobCancellationRegistry
import com.danielsapps.suite1337.core.worker.MediaJobCancellationRegistry
import com.danielsapps.suite1337.core.worker.MediaProcessingWorker
import com.danielsapps.suite1337.core.worker.WorkflowBatchWorker
import com.danielsapps.suite1337.core.worker.WorkflowJobCancellationRegistry
import com.danielsapps.suite1337.core.workflow.WorkflowBatchJobSpec
import com.danielsapps.suite1337.data.local.ActivityCategory
import com.danielsapps.suite1337.data.local.ActivityHistoryRepository
import com.danielsapps.suite1337.data.local.ActivityRerunType
import com.danielsapps.suite1337.data.local.BatchJobDao
import com.danielsapps.suite1337.data.local.BatchJobEntity
import com.danielsapps.suite1337.data.local.BatchJobItemEntity
import com.danielsapps.suite1337.data.local.BatchJobWithItems
import com.danielsapps.suite1337.data.local.ExternalPayloadSpillStore
import com.danielsapps.suite1337.data.local.InMemoryBatchJobDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

// Retained strictly for one-time migration from legacy JSON Preferences DataStore into Room `batch_jobs`.
private val Context.queueDataStore by preferencesDataStore(
    name = "batch_job_queue_store",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

class JobQueueRepository(
    private val context: Context,
    private val activityHistoryRepository: ActivityHistoryRepository? = null,
    private val batchJobDaoProvider: () -> BatchJobDao = { InMemoryBatchJobDao() },
    private val spillDir: File = File(context.applicationContext.filesDir, "batch_specs"),
    private val clockMs: () -> Long = System::currentTimeMillis
) {

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }
    private val batchJobDao: BatchJobDao by lazy { batchJobDaoProvider.invoke() }
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobsKey = stringPreferencesKey("batch_jobs_json")
    private val writeMutex = Mutex()
    private val migrationMutex = Mutex()
    @Volatile
    private var legacyMigrated = false

    val jobsFlow: Flow<List<BatchJobRecord>> = flow {
        ensureLegacyMigrated()
        emitAll(
            batchJobDao.observeRecentWithItems().map { rows ->
                rows.map(::toDomain)
            }
        )
    }.flowOn(Dispatchers.IO)

    /**
     * Summary-only observer querying `batch_jobs` directly without `@Relation` item reloads,
     * avoiding O(items) DB + spill reads when only job counts or top-level status matter.
     */
    val jobSummariesFlow: Flow<List<BatchJobRecord>> = flow {
        ensureLegacyMigrated()
        emitAll(
            batchJobDao.observeRecentJobs().map { rows ->
                rows.map(::jobEntityToSummaryDomain)
            }
        )
    }.flowOn(Dispatchers.IO)

    private suspend fun ensureLegacyMigrated() {
        if (legacyMigrated) return
        migrationMutex.withLock {
            if (legacyMigrated) return
            runCatching {
                val raw = context.queueDataStore.data
                    .catch { err -> if (err is IOException) emit(emptyPreferences()) else throw err }
                    .first()[jobsKey]
                if (!raw.isNullOrBlank()) {
                    val decoded = decodeList(raw)
                    for (record in decoded) {
                        val existing = batchJobDao.getJob(record.id)
                        if (existing == null) {
                            insertRecordInternal(record)
                        }
                    }
                    context.queueDataStore.edit { prefs -> prefs.remove(jobsKey) }
                }
            }
            legacyMigrated = true
        }
    }

    fun enqueueJobAsync(job: MediaJob, displayName: String? = null) {
        repoScope.launch {
            enqueueJob(job, displayName)
        }
    }

    fun enqueueBatchAsync(
        batchTitle: String,
        items: List<Pair<String, MediaJob>>
    ) {
        repoScope.launch {
            enqueueBatch(batchTitle, items)
        }
    }

    suspend fun enqueueJob(
        job: MediaJob,
        displayName: String? = null,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        val label = displayName ?: job.summaryTitle
        return enqueueBatch(
            batchTitle = job.summaryTitle,
            items = listOf(label to job),
            priority = priority
        )
    }

    suspend fun enqueueBatch(
        batchTitle: String,
        items: List<Pair<String, MediaJob>>,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        require(items.isNotEmpty()) { "Cannot enqueue an empty batch." }
        ensureLegacyMigrated()
        val batchId = UUID.randomUUID().toString()
        val fileItems = items.map { (name, job) ->
            BatchFileItem(
                id = UUID.randomUUID().toString(),
                displayName = name,
                serializedJob = MediaJob.serialize(job),
                status = BatchItemStatus.Queued
            )
        }

        val request = OneTimeWorkRequestBuilder<MediaProcessingWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(MediaProcessingWorker.KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_MEDIA_BATCH)
            .build()

        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = batchTitle,
            serializedJob = fileItems.first().serializedJob,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = if (fileItems.size > 1) {
                context.getString(R.string.queue_status_queued_bg_multi, fileItems.size)
            } else {
                context.getString(R.string.queue_status_queued_bg)
            },
            items = fileItems,
            createdAtMs = now,
            lane = ResourceLane.HEAVY_LOCAL_COMPUTE,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }

        workManager.enqueueUniqueWork(
            UNIQUE_SERIAL_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    fun enqueueArchiveJobAsync(spec: ArchiveJobSpec) {
        repoScope.launch {
            enqueueArchiveJob(spec)
        }
    }

    suspend fun enqueueArchiveJob(
        spec: ArchiveJobSpec,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        ensureLegacyMigrated()
        val batchId = UUID.randomUUID().toString()
        val serialized = "$ARCHIVE_JOB_PREFIX${spec.toJsonString()}"
        val localizedTitle = spec.localizedSummaryTitle(context)
        val archiveEngineName = context.getString(R.string.archive_worker_engine_name)
        val fileItem = BatchFileItem(
            id = UUID.randomUUID().toString(),
            displayName = localizedTitle,
            serializedJob = serialized,
            status = BatchItemStatus.Queued,
            engineName = archiveEngineName
        )
        val request = OneTimeWorkRequestBuilder<ArchiveProcessingWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_ARCHIVE_BATCH)
            .build()

        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = localizedTitle,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = context.getString(R.string.archive_job_queued_detail),
            engineName = archiveEngineName,
            items = listOf(fileItem),
            createdAtMs = now,
            lane = ResourceLane.DISK_ARCHIVE_IO,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }

        workManager.enqueueUniqueWork(
            UNIQUE_ARCHIVE_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    suspend fun enqueueFormatConversionBatch(
        spec: FormatConversionBatchSpec,
        title: String,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        require(spec.sources.isNotEmpty()) { "Cannot enqueue an empty format conversion batch." }
        ensureLegacyMigrated()
        val batchId = spec.batchId.ifBlank { UUID.randomUUID().toString() }
        val effectiveSpec = spec.copy(batchId = batchId)
        val serialized = FormatConversionBatchWorker.persistSpecPayload(context, batchId, effectiveSpec)
        val engineName = context.getString(R.string.conversion_worker_engine)
        val fileItems = effectiveSpec.sources.mapIndexed { idx, src ->
            BatchFileItem(
                id = "${batchId}_$idx",
                displayName = src.displayName,
                serializedJob = src.toJson().toString(),
                status = BatchItemStatus.Queued,
                engineName = engineName
            )
        }
        val request = OneTimeWorkRequestBuilder<FormatConversionBatchWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_FORMAT_CONVERSION_BATCH)
            .build()

        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = title,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = context.getString(R.string.conversion_job_queued_detail),
            engineName = engineName,
            items = fileItems,
            createdAtMs = now,
            lane = ResourceLane.HEAVY_LOCAL_COMPUTE,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }
        workManager.enqueueUniqueWork(
            UNIQUE_FORMAT_CONVERSION_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    fun enqueueIOPaintBatchAsync(spec: IOPaintBatchJobSpec) {
        repoScope.launch {
            enqueueIOPaintBatch(spec)
        }
    }

    suspend fun enqueueIOPaintBatch(
        spec: IOPaintBatchJobSpec,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        ensureLegacyMigrated()
        val batchId = UUID.randomUUID().toString()
        val serialized = "$IOPAINT_JOB_PREFIX${spec.toJsonString()}"
        val iopaintEngineName = context.getString(R.string.queue_status_engine_iopaint)
        val fileItems = spec.items.map { item ->
            BatchFileItem(
                id = UUID.randomUUID().toString(),
                displayName = item.displayName,
                serializedJob = item.uriString,
                status = BatchItemStatus.Queued,
                engineName = iopaintEngineName
            )
        }
        val request = OneTimeWorkRequestBuilder<IOPaintBatchWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_IOPAINT_BATCH)
            .build()

        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = spec.summaryTitle,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = if (fileItems.size > 1) {
                context.getString(R.string.queue_status_queued_iopaint_multi, fileItems.size)
            } else {
                context.getString(R.string.queue_status_queued_iopaint)
            },
            engineName = iopaintEngineName,
            items = fileItems,
            createdAtMs = now,
            lane = ResourceLane.REMOTE_AI,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }

        workManager.enqueueUniqueWork(
            UNIQUE_IOPAINT_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    fun enqueueAiEnhancerBatchAsync(spec: EnhancerBatchJobSpec) {
        repoScope.launch {
            enqueueAiEnhancerBatch(spec)
        }
    }

    suspend fun enqueueStemAndSubtitleBatch(
        spec: StemAndSubtitleBatchJobSpec,
        title: String,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        require(spec.items.isNotEmpty()) { "Cannot enqueue an empty audio AI batch." }
        ensureLegacyMigrated()
        val batchId = UUID.randomUUID().toString()
        val serialized = "$AI_STEM_SUBTITLE_JOB_PREFIX${spec.toJsonString()}"
        val engineLabel = context.getString(R.string.feature_ai_subtitles_stems_title)
        val fileItems = spec.items.map { item ->
            BatchFileItem(
                id = UUID.randomUUID().toString(),
                displayName = item.displayName,
                serializedJob = item.uriString,
                status = BatchItemStatus.Queued,
                engineName = engineLabel
            )
        }
        val request = OneTimeWorkRequestBuilder<AiStemAndSubtitleBatchWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_STEM_SUBTITLE_BATCH)
            .build()
        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = title,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = if (fileItems.size > 1) {
                context.getString(R.string.queue_status_queued_bg_multi, fileItems.size)
            } else {
                context.getString(R.string.queue_status_queued_bg)
            },
            engineName = engineLabel,
            items = fileItems,
            createdAtMs = now,
            lane = ResourceLane.HEAVY_LOCAL_COMPUTE,
            priority = priority,
            updatedAtMs = now
        )
        writeMutex.withLock {
            insertRecordInternal(record)
        }
        workManager.enqueueUniqueWork(
            UNIQUE_STEM_SUBTITLE_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    suspend fun enqueueAiEnhancerBatch(
        spec: EnhancerBatchJobSpec,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        ensureLegacyMigrated()
        val batchId = UUID.randomUUID().toString()
        val serialized = persistEnhancerSpecPayload(batchId, spec)
        val fileItems = spec.items.map { item ->
            BatchFileItem(
                id = UUID.randomUUID().toString(),
                displayName = item.displayName,
                serializedJob = item.uriString,
                status = BatchItemStatus.Queued,
                engineName = spec.config.executionBackend.label
            )
        }
        val request = OneTimeWorkRequestBuilder<AiEnhancerBatchWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_AI_ENHANCER_BATCH)
            .build()

        val lane = if (spec.config.executionBackend == EnhancerExecutionBackend.REMOTE_2TIER_GPU) {
            ResourceLane.REMOTE_AI
        } else {
            ResourceLane.HEAVY_LOCAL_COMPUTE
        }
        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = spec.summaryTitle,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = if (fileItems.size > 1) {
                context.getString(R.string.queue_status_queued_enhancer_multi, fileItems.size)
            } else {
                context.getString(R.string.queue_status_queued_enhancer)
            },
            engineName = spec.config.executionBackend.label,
            items = fileItems,
            createdAtMs = now,
            lane = lane,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }
        workManager.enqueueUniqueWork(
            UNIQUE_ENHANCER_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    private fun persistEnhancerSpecPayload(batchId: String, spec: EnhancerBatchJobSpec): String {
        val jsonStr = spec.toJsonString()
        if (jsonStr.length <= 8_192) {
            return "$AI_ENHANCER_JOB_PREFIX$jsonStr"
        }
        if (!spillDir.exists()) spillDir.mkdirs()
        val specFile = File(spillDir, "enhancer_$batchId.json")
        specFile.writeText(jsonStr)
        return "$AI_ENHANCER_JOB_FILE_PREFIX${specFile.absolutePath}"
    }

    suspend fun enqueueWorkflowBatch(
        spec: WorkflowBatchJobSpec,
        priority: JobPriority = JobPriority.NORMAL
    ): String {
        require(spec.items.isNotEmpty()) { "Cannot enqueue an empty workflow batch." }
        ensureLegacyMigrated()
        val batchId = spec.batchId.ifBlank { UUID.randomUUID().toString() }
        val effectiveSpec = spec.copy(batchId = batchId)
        val serialized = WorkflowBatchWorker.persistSpecPayload(context, batchId, effectiveSpec)
        val fileItems = effectiveSpec.items.map { item ->
            BatchFileItem(
                id = item.itemId,
                displayName = item.displayName,
                serializedJob = item.uriString,
                status = BatchItemStatus.Queued,
                engineName = effectiveSpec.preset.name
            )
        }
        val request = OneTimeWorkRequestBuilder<WorkflowBatchWorker>()
            .setConstraints(Constraints.NONE)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_WORKFLOW_BATCH)
            .build()

        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = effectiveSpec.summaryTitle,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = if (fileItems.size > 1) {
                context.getString(R.string.queue_status_queued_workflow_multi, fileItems.size, effectiveSpec.preset.name)
            } else {
                context.getString(R.string.queue_status_queued_workflow, effectiveSpec.preset.name)
            },
            engineName = effectiveSpec.preset.name,
            items = fileItems,
            createdAtMs = now,
            lane = ResourceLane.HEAVY_LOCAL_COMPUTE,
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }
        workManager.enqueueUniqueWork(
            UNIQUE_WORKFLOW_QUEUE_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
        return batchId
    }

    suspend fun enqueueLibraryAutoTagBatch(
        spec: LibraryAutoTagSpec,
        priority: JobPriority = JobPriority.LOW_BACKGROUND
    ): String {
        ensureLegacyMigrated()
        val batchId = spec.batchId.ifBlank { UUID.randomUUID().toString() }
        val effectiveSpec = spec.copy(batchId = batchId)
        val rawJson = effectiveSpec.toJsonString()
        val serialized = "$LIBRARY_AUTO_TAG_JOB_PREFIX$rawJson"
        val target = effectiveSpec.executionTarget
        val constraints = Constraints.Builder()
            .setRequiresCharging(effectiveSpec.onlyWhileCharging)
            .setRequiredNetworkType(
                if (target == AiExecutionTarget.ON_DEVICE) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED
            )
            .build()
        val request = OneTimeWorkRequestBuilder<LibraryAutoTagWorker>()
            .setConstraints(constraints)
            .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
            .addTag(TAG_LIBRARY_AUTO_TAG)
            .build()

        val labelSuffix = effectiveSpec.displayLabel.ifBlank {
            if (effectiveSpec.isWholeLibrary) {
                context.getString(R.string.ai_autotag_title)
            } else {
                context.getString(R.string.ai_autotag_selected_folders_title, effectiveSpec.targetBucketIds.size)
            }
        }
        val title = if (effectiveSpec.isWholeLibrary) {
            context.getString(R.string.ai_autotag_title)
        } else {
            context.getString(R.string.ai_autotag_history_title, labelSuffix)
        }
        val detail = if (effectiveSpec.onlyWhileCharging) {
            context.getString(R.string.ai_autotag_queued_charging)
        } else {
            context.getString(R.string.ai_autotag_queued_detail)
        }
        val engineName = effectiveSpec.modelOverrideId ?: context.getString(target.labelRes)
        val now = clockMs()
        val record = BatchJobRecord(
            id = batchId,
            workRequestId = request.id.toString(),
            title = title,
            serializedJob = serialized,
            status = BatchJobStatus.QUEUED,
            progressPercent = 0,
            statusDetail = detail,
            engineName = engineName,
            items = listOf(
                BatchFileItem(
                    id = "$batchId:summary",
                    displayName = title,
                    serializedJob = rawJson,
                    status = BatchItemStatus.Queued,
                    engineName = engineName
                )
            ),
            createdAtMs = now,
            lane = if (target == AiExecutionTarget.ON_DEVICE) {
                ResourceLane.HEAVY_LOCAL_COMPUTE
            } else {
                ResourceLane.REMOTE_AI
            },
            priority = priority,
            updatedAtMs = now
        )

        writeMutex.withLock {
            insertRecordInternal(record)
        }
        workManager.enqueueUniqueWork(
            UNIQUE_LIBRARY_AUTO_TAG_QUEUE_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
        return batchId
    }

    suspend fun getActiveLibraryAutoTagJobIds(): List<String> {
        ensureLegacyMigrated()
        return jobsFlow.first()
            .filter {
                it.status.isActive && it.serializedJob.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX)
            }
            .map { it.id }
    }

    suspend fun getPausedOrActiveLibraryAutoTagJobId(): String? {
        ensureLegacyMigrated()
        val jobs = jobsFlow.first().filter {
            it.serializedJob.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX)
        }
        return jobs.firstOrNull { it.status == BatchJobStatus.PAUSED }?.id
            ?: jobs.firstOrNull { it.status == BatchJobStatus.QUEUED }?.id
            ?: jobs.firstOrNull { it.status == BatchJobStatus.RUNNING }?.id
    }

    suspend fun getRecord(batchId: String): BatchJobRecord? {
        ensureLegacyMigrated()
        return batchJobDao.getWithItems(batchId)?.let(::toDomain)
    }

    suspend fun updateRecord(batchId: String, transform: (BatchJobRecord) -> BatchJobRecord) {
        ensureLegacyMigrated()
        writeMutex.withLock {
            val currentWithItems = batchJobDao.getWithItems(batchId) ?: return@withLock
            val rawJobPayload = currentWithItems.job.serializedJobPayload
            val rawItemPayloads = currentWithItems.items.sortedBy { it.itemOrder }.map { it.serializedItemJob }
            val before = toDomain(currentWithItems, expandSpilledItemPayloads = false)
            val after = transform(before).copy(updatedAtMs = clockMs())
            val now = after.updatedAtMs
            val structureChanged =
                before.serializedJob != after.serializedJob ||
                    before.items.size != after.items.size ||
                    before.workRequestId != after.workRequestId ||
                    before.priority != after.priority ||
                    before.lane != after.lane

            if (structureChanged) {
                val restoredAfter = after.copy(
                    items = after.items.mapIndexed { idx, item ->
                        if (item.serializedJob.startsWith(ExternalPayloadSpillStore.FILE_POINTER_PREFIX) &&
                            idx < rawItemPayloads.size
                        ) {
                            item.copy(serializedJob = ExternalPayloadSpillStore.readPayload(rawItemPayloads[idx]))
                        } else {
                            item
                        }
                    }
                )
                replaceRecordInternal(restoredAfter, existingEntity = currentWithItems.job)
            } else {
                val joinedOutputs = after.outputUris.joinToString("\n") { it.toString() }
                val storedOutputs = ExternalPayloadSpillStore.writeOrInline(
                    dir = spillDir,
                    fileStem = "out_${after.id}",
                    payload = joinedOutputs
                )
                batchJobDao.updateJobSnapshot(
                    batchId = after.id,
                    status = after.status.name,
                    progressPercent = after.progressPercent,
                    statusDetail = after.statusDetail,
                    engineName = after.engineName,
                    wasRemuxed = after.wasRemuxed,
                    primaryOutputUri = after.outputUris.firstOrNull()?.toString(),
                    outputUrisPayload = storedOutputs,
                    errorMessage = after.errorMessage,
                    technicalDetails = after.technicalDetails,
                    updatedAtMs = now
                )
                val beforeById = before.items.associateBy { it.id }
                after.items.forEachIndexed { idx, item ->
                    val prev = beforeById[item.id]
                    if (prev == null || prev.status != item.status || prev.engineName != item.engineName) {
                        val fields = buildItemStatusUpdateColumns(after.id, idx, item)
                        batchJobDao.updateItemState(
                            batchId = after.id,
                            itemId = item.id,
                            status = fields.status,
                            progressPercent = fields.progressPercent,
                            outputUri = fields.outputUri,
                            allOutputsSerialized = fields.allOutputsSerialized,
                            wasRemuxed = fields.wasRemuxed,
                            warningMessage = fields.warningMessage,
                            errorReason = fields.errorReason,
                            technicalDetails = fields.technicalDetails,
                            engineName = item.engineName
                        )
                    }
                }
            }
            if (rawJobPayload.isBlank()) Unit // keep reference explicit
        }
    }

    suspend fun setJobPriority(batchId: String, priority: JobPriority) {
        ensureLegacyMigrated()
        writeMutex.withLock {
            batchJobDao.updateJobPriority(batchId, priority.weight, clockMs())
        }
    }

    suspend fun pauseBatchItem(batchId: String, itemId: String) {
        updateRecord(batchId) { rec ->
            val updatedItems = rec.items.map { item ->
                if (item.id == itemId && !item.status.isTerminal) {
                    item.copy(status = BatchItemStatus.Paused)
                } else item
            }
            rec.copy(items = updatedItems)
        }
    }

    suspend fun resumeBatchItem(batchId: String, itemId: String) {
        updateRecord(batchId) { rec ->
            val updatedItems = rec.items.map { item ->
                if (item.id == itemId && item.status is BatchItemStatus.Paused) {
                    item.copy(status = BatchItemStatus.Queued)
                } else item
            }
            rec.copy(items = updatedItems)
        }
        val current = getRecord(batchId)
        if (current != null && !current.status.isActive) {
            retryFailedItems(batchId)
        }
    }

    suspend fun cancelBatchItem(batchId: String, itemId: String) {
        updateRecord(batchId) { rec ->
            val updatedItems = rec.items.map { item ->
                if (item.id == itemId && !item.status.isTerminal) {
                    item.copy(status = BatchItemStatus.Cancelled)
                } else item
            }
            rec.copy(items = updatedItems)
        }
    }

    suspend fun retryBatchItem(batchId: String, itemId: String) {
        updateRecord(batchId) { rec ->
            val updatedItems = rec.items.map { item ->
                if (item.id == itemId && (item.status is BatchItemStatus.Failed || item.status is BatchItemStatus.Cancelled)) {
                    item.copy(status = BatchItemStatus.Queued)
                } else item
            }
            rec.copy(items = updatedItems)
        }
        val current = getRecord(batchId)
        if (current != null && !current.status.isActive) {
            retryFailedItems(batchId)
        }
    }

    suspend fun cancelJob(batchId: String) {
        ArchiveJobCancellationRegistry.cancel(batchId)
        FormatConversionCancellationRegistry.cancel(batchId)
        IOPaintJobCancellationRegistry.cancel(batchId)
        AiEnhancerJobCancellationRegistry.cancel(batchId)
        AiStemJobCancellationRegistry.cancel(batchId)
        WorkflowJobCancellationRegistry.cancel(batchId)
        LibraryAutoTagCancellationRegistry.cancel(batchId)
        MediaJobCancellationRegistry.cancel(batchId)
        val record = getRecord(batchId)
        record?.workRequestId?.let { uuidStr ->
            runCatching { UUID.fromString(uuidStr) }.getOrNull()?.let { uuid ->
                workManager.cancelWorkById(uuid)
            }
        }
        if (record?.serializedJob?.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX) == true) {
            LibraryAutoTagWorker.checkpointStore(context).delete(batchId)
        }
        updateRecord(batchId) { rec ->
            rec.copy(
                status = BatchJobStatus.CANCELLED,
                statusDetail = context.getString(R.string.queue_status_cancelled_by_user),
                items = rec.items.map { item ->
                    if (item.status is BatchItemStatus.Queued || item.status is BatchItemStatus.Running || item.status is BatchItemStatus.Paused) {
                        item.copy(status = BatchItemStatus.Cancelled)
                    } else item
                }
            )
        }
    }

    suspend fun pauseJob(batchId: String) {
        val record = getRecord(batchId) ?: return
        if (!record.status.isActive) return
        updateRecord(batchId) { rec ->
            rec.copy(
                status = BatchJobStatus.PAUSED,
                statusDetail = context.getString(R.string.queue_status_paused_pct, rec.progressPercent),
                items = rec.items.map { item ->
                    if (item.status is BatchItemStatus.Running) {
                        item.copy(status = BatchItemStatus.Paused)
                    } else item
                }
            )
        }
        ArchiveJobCancellationRegistry.cancel(batchId)
        FormatConversionCancellationRegistry.cancel(batchId)
        IOPaintJobCancellationRegistry.cancel(batchId)
        AiEnhancerJobCancellationRegistry.cancel(batchId)
        AiStemJobCancellationRegistry.cancel(batchId)
        WorkflowJobCancellationRegistry.cancel(batchId)
        LibraryAutoTagCancellationRegistry.cancel(batchId)
        MediaJobCancellationRegistry.cancel(batchId)
        record.workRequestId?.let { uuidStr ->
            runCatching { UUID.fromString(uuidStr) }.getOrNull()?.let { uuid ->
                workManager.cancelWorkById(uuid)
            }
        }
    }

    suspend fun resumeJob(batchId: String) = retryFailedItems(batchId)

    suspend fun rerunBatchPayload(
        title: String,
        serializedPayload: String,
        isArchive: Boolean
    ): String? {
        if (serializedPayload.isBlank()) return null
        if (isArchive || serializedPayload.startsWith(ARCHIVE_JOB_PREFIX)) {
            val cleanJson = serializedPayload.removePrefix(ARCHIVE_JOB_PREFIX)
            val spec = runCatching { ArchiveJobSpec.fromJsonString(cleanJson) }.getOrNull() ?: return null
            return enqueueArchiveJob(spec)
        }
        if (serializedPayload.startsWith(FORMAT_CONVERSION_JOB_PREFIX) ||
            serializedPayload.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX)
        ) {
            val spec = FormatConversionBatchWorker.loadSpec(serializedPayload) ?: return null
            return enqueueFormatConversionBatch(
                spec = spec.copy(batchId = UUID.randomUUID().toString()),
                title = title
            )
        }
        if (serializedPayload.startsWith(IOPAINT_JOB_PREFIX)) {
            val cleanJson = serializedPayload.removePrefix(IOPAINT_JOB_PREFIX)
            val spec = runCatching { IOPaintBatchJobSpec.fromJsonString(cleanJson) }.getOrNull() ?: return null
            return enqueueIOPaintBatch(spec)
        }
        if (serializedPayload.startsWith(AI_ENHANCER_JOB_PREFIX) ||
            serializedPayload.startsWith(AI_ENHANCER_JOB_FILE_PREFIX)
        ) {
            val spec = AiEnhancerBatchWorker.loadSpec(context, serializedPayload) ?: return null
            return enqueueAiEnhancerBatch(spec)
        }
        if (serializedPayload.startsWith(WORKFLOW_JOB_PREFIX) ||
            serializedPayload.startsWith(WORKFLOW_JOB_FILE_PREFIX)
        ) {
            val spec = WorkflowBatchWorker.loadSpec(context, serializedPayload) ?: return null
            return enqueueWorkflowBatch(spec.copy(batchId = UUID.randomUUID().toString()))
        }
        if (serializedPayload.startsWith(AI_STEM_SUBTITLE_JOB_PREFIX)) {
            val spec = StemAndSubtitleBatchJobSpec.fromJsonString(
                serializedPayload.removePrefix(AI_STEM_SUBTITLE_JOB_PREFIX)
            ) ?: return null
            return enqueueStemAndSubtitleBatch(
                spec = spec.copy(batchId = UUID.randomUUID().toString()),
                title = title
            )
        }
        if (serializedPayload.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX)) {
            val cleanJson = serializedPayload.removePrefix(LIBRARY_AUTO_TAG_JOB_PREFIX)
            val spec = LibraryAutoTagSpec.fromJsonString(cleanJson) ?: return null
            return enqueueLibraryAutoTagBatch(spec.copy(batchId = UUID.randomUUID().toString(), createdAtMs = clockMs()))
        }
        val items = runCatching {
            val arr = JSONArray(serializedPayload)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val displayName = obj.optString("name", "Media item")
                    val job = MediaJob.deserialize(obj.getString("job"))
                    add(displayName to job)
                }
            }
        }.getOrElse {
            runCatching { listOf(title to MediaJob.deserialize(serializedPayload)) }.getOrDefault(emptyList())
        }
        if (items.isEmpty()) return null
        return enqueueBatch(batchTitle = title, items = items)
    }

    fun formatCheckpointedDetail(completedCount: Int, total: Int): String =
        if (completedCount > 0) {
            context.getString(R.string.worker_checkpointed_progress, completedCount, total)
        } else {
            context.getString(R.string.worker_checkpointed_waiting)
        }

    suspend fun recordTerminalHistory(record: BatchJobRecord, durationMs: Long = 0L) {
        val repo = activityHistoryRepository ?: return
        val isArchive = record.serializedJob.startsWith(ARCHIVE_JOB_PREFIX)
        val isFormatConversion = record.serializedJob.startsWith(FORMAT_CONVERSION_JOB_PREFIX) ||
            record.serializedJob.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX)
        val isIOPaint = record.serializedJob.startsWith(IOPAINT_JOB_PREFIX)
        val isEnhancer = record.serializedJob.startsWith(AI_ENHANCER_JOB_PREFIX) ||
            record.serializedJob.startsWith(AI_ENHANCER_JOB_FILE_PREFIX)
        val isWorkflow = record.serializedJob.startsWith(WORKFLOW_JOB_PREFIX) ||
            record.serializedJob.startsWith(WORKFLOW_JOB_FILE_PREFIX)
        val isLibraryAutoTag = record.serializedJob.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX)
        val isStemSubtitle = record.serializedJob.startsWith(AI_STEM_SUBTITLE_JOB_PREFIX)
        val rerunPayload = if (isArchive || isFormatConversion || isIOPaint || isEnhancer || isWorkflow || isLibraryAutoTag || isStemSubtitle) {
            record.serializedJob
        } else {
            val arr = JSONArray()
            if (record.items.isNotEmpty()) {
                record.items.forEach { item ->
                    arr.put(
                        JSONObject().apply {
                            put("name", item.displayName)
                            put("job", item.serializedJob)
                        }
                    )
                }
            } else {
                arr.put(
                    JSONObject().apply {
                        put("name", record.title)
                        put("job", record.serializedJob)
                    }
                )
            }
            arr.toString()
        }
        repo.recordCompleted(
            id = "batch:${record.id}",
            category = when {
                isArchive -> ActivityCategory.ARCHIVE
                isFormatConversion -> {
                    val domain = FormatConversionBatchWorker.loadSpec(record.serializedJob)?.domain
                    if (domain == ConversionDomain.COMIC || domain == ConversionDomain.ARCHIVE) {
                        ActivityCategory.ARCHIVE
                    } else {
                        ActivityCategory.MEDIA_EDIT
                    }
                }
                isIOPaint || isEnhancer || isWorkflow || isLibraryAutoTag || isStemSubtitle -> ActivityCategory.LOCAL_AI
                else -> ActivityCategory.MEDIA_EDIT
            },
            title = record.title,
            subtitle = context.getString(
                R.string.queue_history_subtitle,
                record.status.label,
                record.batchSummaryLabel
            ),
            status = record.status.label,
            engineOrTierLabel = record.engineName,
            outputUriStrings = record.outputUris.map { it.toString() },
            rerunType = when {
                isArchive -> ActivityRerunType.ARCHIVE_JOB
                isFormatConversion -> ActivityRerunType.FORMAT_CONVERSION_BATCH
                isIOPaint -> ActivityRerunType.IOPAINT_BATCH
                isEnhancer -> ActivityRerunType.AI_ENHANCER_BATCH
                isWorkflow -> ActivityRerunType.WORKFLOW_BATCH
                isLibraryAutoTag -> ActivityRerunType.LIBRARY_AUTO_TAG_BATCH
                isStemSubtitle -> ActivityRerunType.AI_STEM_SUBTITLE_BATCH
                else -> ActivityRerunType.MEDIA_BATCH
            },
            rerunPayload = rerunPayload,
            durationMs = durationMs,
            errorMessage = record.errorMessage,
            completedAtMs = clockMs()
        )
    }

    suspend fun hydrateHistoryFromExistingJobs() {
        val repo = activityHistoryRepository ?: return
        val existingIds = repo.getExistingIds()
        jobsFlow.first()
            .filter { !it.status.isActive && "batch:${it.id}" !in existingIds }
            .forEach { record ->
                recordTerminalHistory(record)
            }
    }

    /**
     * Retries failed/paused items in a batch (keeping already-succeeded and user-cancelled items intact),
     * or retries the entire record if it is a single-item job.
     */
    suspend fun retryFailedItems(batchId: String) {
        val existing = getRecord(batchId) ?: return
        val isArchiveJob = existing.serializedJob.startsWith(ARCHIVE_JOB_PREFIX)
        val isFormatConversionJob = existing.serializedJob.startsWith(FORMAT_CONVERSION_JOB_PREFIX) ||
            existing.serializedJob.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX)
        val isIOPaintJob = existing.serializedJob.startsWith(IOPAINT_JOB_PREFIX)
        val isEnhancerJob = existing.serializedJob.startsWith(AI_ENHANCER_JOB_PREFIX) ||
            existing.serializedJob.startsWith(AI_ENHANCER_JOB_FILE_PREFIX)
        val isWorkflowJob = existing.serializedJob.startsWith(WORKFLOW_JOB_PREFIX) ||
            existing.serializedJob.startsWith(WORKFLOW_JOB_FILE_PREFIX)
        val isLibraryAutoTagJob = existing.serializedJob.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX)
        val isStemSubtitleJob = existing.serializedJob.startsWith(AI_STEM_SUBTITLE_JOB_PREFIX)
        val request = when {
            isArchiveJob -> OneTimeWorkRequestBuilder<ArchiveProcessingWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_ARCHIVE_BATCH)
                .build()
            isFormatConversionJob -> OneTimeWorkRequestBuilder<FormatConversionBatchWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_FORMAT_CONVERSION_BATCH)
                .build()
            isIOPaintJob -> OneTimeWorkRequestBuilder<IOPaintBatchWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_IOPAINT_BATCH)
                .build()
            isEnhancerJob -> OneTimeWorkRequestBuilder<AiEnhancerBatchWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_AI_ENHANCER_BATCH)
                .build()
            isWorkflowJob -> OneTimeWorkRequestBuilder<WorkflowBatchWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_WORKFLOW_BATCH)
                .build()
            isStemSubtitleJob -> OneTimeWorkRequestBuilder<AiStemAndSubtitleBatchWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_STEM_SUBTITLE_BATCH)
                .build()
            isLibraryAutoTagJob -> {
                val spec = LibraryAutoTagSpec.fromJsonString(
                    existing.serializedJob.removePrefix(LIBRARY_AUTO_TAG_JOB_PREFIX)
                )
                val target = spec?.executionTarget ?: AiExecutionTarget.ON_DEVICE
                val constraints = Constraints.Builder()
                    .setRequiresCharging(spec?.onlyWhileCharging == true)
                    .setRequiredNetworkType(
                        if (target == AiExecutionTarget.ON_DEVICE) NetworkType.NOT_REQUIRED else NetworkType.CONNECTED
                    )
                    .build()
                OneTimeWorkRequestBuilder<LibraryAutoTagWorker>()
                    .setConstraints(constraints)
                    .setInputData(workDataOf(KEY_BATCH_JOB_ID to batchId))
                    .addTag(TAG_LIBRARY_AUTO_TAG)
                    .build()
            }
            else -> OneTimeWorkRequestBuilder<MediaProcessingWorker>()
                .setConstraints(Constraints.NONE)
                .setInputData(workDataOf(MediaProcessingWorker.KEY_BATCH_JOB_ID to batchId))
                .addTag(TAG_MEDIA_BATCH)
                .build()
        }

        val updatedItems = if (existing.items.isNotEmpty()) {
            existing.items.map { item ->
                when (item.status) {
                    is BatchItemStatus.Succeeded,
                    BatchItemStatus.Cancelled -> item
                    else -> item.copy(status = BatchItemStatus.Queued)
                }
            }
        } else {
            emptyList()
        }

        val succeededOutputs = updatedItems
            .mapNotNull { it.status as? BatchItemStatus.Succeeded }
            .flatMap { it.allOutputs }

        val pendingCount = updatedItems.count {
            it.status !is BatchItemStatus.Succeeded && it.status !is BatchItemStatus.Cancelled
        }.coerceAtLeast(1)

        updateRecord(batchId) {
            it.copy(
                workRequestId = request.id.toString(),
                status = BatchJobStatus.QUEUED,
                progressPercent = if (updatedItems.isNotEmpty()) {
                    ((updatedItems.size - pendingCount) * 100) / updatedItems.size
                } else 0,
                statusDetail = if (updatedItems.size > 1) {
                    context.resources.getQuantityString(R.plurals.queue_status_retrying_items, pendingCount, pendingCount)
                } else {
                    context.getString(R.string.queue_status_requeued)
                },
                errorMessage = null,
                technicalDetails = null,
                outputUris = succeededOutputs,
                items = updatedItems
            )
        }

        workManager.enqueueUniqueWork(
            when {
                isArchiveJob -> UNIQUE_ARCHIVE_QUEUE_NAME
                isFormatConversionJob -> UNIQUE_FORMAT_CONVERSION_QUEUE_NAME
                isIOPaintJob -> UNIQUE_IOPAINT_QUEUE_NAME
                isEnhancerJob -> UNIQUE_ENHANCER_QUEUE_NAME
                isWorkflowJob -> UNIQUE_WORKFLOW_QUEUE_NAME
                isStemSubtitleJob -> UNIQUE_STEM_SUBTITLE_QUEUE_NAME
                isLibraryAutoTagJob -> UNIQUE_LIBRARY_AUTO_TAG_QUEUE_NAME
                else -> UNIQUE_SERIAL_QUEUE_NAME
            },
            if (isLibraryAutoTagJob) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    suspend fun retryJob(batchId: String) = retryFailedItems(batchId)

    suspend fun removeJob(batchId: String) {
        val record = getRecord(batchId)
        if (record?.status?.isActive == true) {
            cancelJob(batchId)
        } else if (record?.serializedJob?.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX) == true) {
            LibraryAutoTagWorker.checkpointStore(context).delete(batchId)
        }
        writeMutex.withLock {
            batchJobDao.getWithItems(batchId)?.let(::cleanupSpilledFilesForEntity)
            batchJobDao.deleteJobById(batchId)
        }
    }

    suspend fun clearFinishedJobs() {
        ensureLegacyMigrated()
        writeMutex.withLock {
            val terminal = batchJobDao.getTerminalJobs()
            for (job in terminal) {
                batchJobDao.getWithItems(job.id)?.let(::cleanupSpilledFilesForEntity)
            }
            batchJobDao.deleteTerminalJobs()
        }
    }

    suspend fun clearQueuedJobs() {
        ensureLegacyMigrated()
        val current = jobsFlow.first()
        val queued = current.filter { it.status == BatchJobStatus.QUEUED }
        queued.forEach { record ->
            record.workRequestId?.let { uuidStr ->
                runCatching { UUID.fromString(uuidStr) }.getOrNull()?.let { uuid ->
                    workManager.cancelWorkById(uuid)
                }
            }
        }
        writeMutex.withLock {
            for (record in queued) {
                batchJobDao.getWithItems(record.id)?.let(::cleanupSpilledFilesForEntity)
            }
            batchJobDao.deleteQueuedJobs()
        }
    }

    suspend fun pruneTerminalRetention(
        maxTerminalJobs: Int = 250,
        maxAgeMs: Long = 30L * 86_400_000L
    ): Int {
        ensureLegacyMigrated()
        val cutoff = clockMs() - maxAgeMs
        return writeMutex.withLock {
            val terminal = batchJobDao.getTerminalJobs().sortedByDescending { it.updatedAtMs }
            val toDelete = terminal.filterIndexed { idx, row ->
                idx >= maxTerminalJobs || row.updatedAtMs < cutoff
            }
            if (toDelete.isEmpty()) return@withLock 0
            toDelete.forEach { job ->
                batchJobDao.getWithItems(job.id)?.let(::cleanupSpilledFilesForEntity)
            }
            batchJobDao.deleteJobsByIdsChunked(toDelete.map { it.id })
            toDelete.size
        }
    }

    private suspend fun insertRecordInternal(record: BatchJobRecord) {
        val (entity, itemEntities) = toEntities(record)
        batchJobDao.insertBatchWithItems(entity, itemEntities)
    }

    private suspend fun replaceRecordInternal(record: BatchJobRecord, existingEntity: BatchJobEntity?) {
        existingEntity?.let { old ->
            ExternalPayloadSpillStore.deleteIfSpilled(old.outputUrisPayload)
        }
        val (entity, itemEntities) = toEntities(record)
        batchJobDao.replaceBatchWithItems(entity, itemEntities)
    }

    suspend fun getActiveReferencedSpillPaths(): Set<String> {
        ensureLegacyMigrated()
        val activeJobs = batchJobDao.getActiveJobs()
        if (activeJobs.isEmpty()) return emptySet()
        val referenced = HashSet<String>()
        fun recordPath(raw: String?) {
            if (raw.isNullOrBlank()) return
            val path = when {
                raw.startsWith(ExternalPayloadSpillStore.FILE_POINTER_PREFIX) ->
                    raw.removePrefix(ExternalPayloadSpillStore.FILE_POINTER_PREFIX)
                raw.startsWith(AI_ENHANCER_JOB_FILE_PREFIX) ->
                    raw.removePrefix(AI_ENHANCER_JOB_FILE_PREFIX)
                raw.startsWith(WORKFLOW_JOB_FILE_PREFIX) ->
                    raw.removePrefix(WORKFLOW_JOB_FILE_PREFIX)
                else -> return
            }
            if (path.isNotBlank()) {
                val f = File(path)
                referenced += f.absolutePath
                runCatching { f.canonicalPath }.getOrNull()?.let { referenced += it }
            }
        }
        activeJobs.forEach { job ->
            val withItems = batchJobDao.getWithItems(job.id)
            val entity = withItems?.job ?: job
            recordPath(entity.serializedJobPayload)
            recordPath(entity.outputUrisPayload)
            if (entity.jobKind == "IOPAINT") {
                val rawSpec = ExternalPayloadSpillStore.readPayload(entity.serializedJobPayload)
                if (rawSpec.startsWith(IOPAINT_JOB_PREFIX)) {
                    runCatching {
                        val maskPath = org.json.JSONObject(rawSpec.removePrefix(IOPAINT_JOB_PREFIX))
                            .optString("templateMaskFilePath", "")
                        if (maskPath.isNotBlank()) {
                            val f = File(maskPath)
                            referenced += f.absolutePath
                            runCatching { f.canonicalPath }.getOrNull()?.let { referenced += it }
                        }
                    }
                }
            }
            withItems?.items?.forEach { item ->
                recordPath(item.serializedItemJob)
                recordPath(item.allOutputsSerialized)
            }
        }
        return referenced
    }

    private fun cleanupSpilledFilesForEntity(withItems: BatchJobWithItems) {
        val rawJobPayload = runCatching {
            ExternalPayloadSpillStore.readPayload(withItems.job.serializedJobPayload)
        }.getOrDefault("")
        if (withItems.job.jobKind == "IOPAINT" || rawJobPayload.startsWith(IOPAINT_JOB_PREFIX)) {
            runCatching {
                val maskPath = org.json.JSONObject(rawJobPayload.removePrefix(IOPAINT_JOB_PREFIX))
                    .optString("templateMaskFilePath", "")
                if (maskPath.isNotBlank()) {
                    File(maskPath).delete()
                }
            }
        }
        ExternalPayloadSpillStore.deleteIfSpilled(withItems.job.serializedJobPayload)
        ExternalPayloadSpillStore.deleteIfSpilled(withItems.job.outputUrisPayload)
        withItems.items.forEach {
            ExternalPayloadSpillStore.deleteIfSpilled(it.serializedItemJob)
            ExternalPayloadSpillStore.deleteIfSpilled(it.allOutputsSerialized)
        }
        val payload = withItems.job.serializedJobPayload
        if (payload.startsWith(AI_ENHANCER_JOB_FILE_PREFIX)) {
            runCatching { File(payload.removePrefix(AI_ENHANCER_JOB_FILE_PREFIX)).delete() }
        } else if (payload.startsWith(WORKFLOW_JOB_FILE_PREFIX)) {
            runCatching { File(payload.removePrefix(WORKFLOW_JOB_FILE_PREFIX)).delete() }
        } else if (payload.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX)) {
            runCatching { File(payload.removePrefix(FORMAT_CONVERSION_JOB_FILE_PREFIX)).delete() }
        }
    }

    private fun toEntities(record: BatchJobRecord): Pair<BatchJobEntity, List<BatchJobItemEntity>> {
        val jobKind = when {
            record.serializedJob.startsWith(ARCHIVE_JOB_PREFIX) -> "ARCHIVE"
            record.serializedJob.startsWith(FORMAT_CONVERSION_JOB_PREFIX) ||
                record.serializedJob.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX) -> "FORMAT_CONVERSION"
            record.serializedJob.startsWith(IOPAINT_JOB_PREFIX) -> "IOPAINT"
            record.serializedJob.startsWith(AI_ENHANCER_JOB_PREFIX) ||
                record.serializedJob.startsWith(AI_ENHANCER_JOB_FILE_PREFIX) -> "AI_ENHANCER"
            record.serializedJob.startsWith(WORKFLOW_JOB_PREFIX) ||
                record.serializedJob.startsWith(WORKFLOW_JOB_FILE_PREFIX) -> "WORKFLOW"
            record.serializedJob.startsWith(LIBRARY_AUTO_TAG_JOB_PREFIX) -> "LIBRARY_AUTO_TAG"
            else -> "MEDIA"
        }
        val storedJobPayload = if (
            record.serializedJob.startsWith(AI_ENHANCER_JOB_FILE_PREFIX) ||
            record.serializedJob.startsWith(WORKFLOW_JOB_FILE_PREFIX) ||
            record.serializedJob.startsWith(FORMAT_CONVERSION_JOB_FILE_PREFIX)
        ) {
            record.serializedJob
        } else {
            ExternalPayloadSpillStore.writeOrInline(spillDir, "job_${record.id}", record.serializedJob)
        }
        val storedOutputs = ExternalPayloadSpillStore.writeOrInline(
            spillDir,
            "out_${record.id}",
            record.outputUris.joinToString("\n") { it.toString() }
        )
        val jobEntity = BatchJobEntity(
            id = record.id,
            workRequestId = record.workRequestId,
            jobKind = jobKind,
            lane = record.lane.name,
            priority = record.priority.weight,
            title = record.title,
            serializedJobPayload = storedJobPayload,
            status = record.status.name,
            progressPercent = record.progressPercent,
            statusDetail = record.statusDetail,
            engineName = record.engineName,
            wasRemuxed = record.wasRemuxed,
            primaryOutputUri = record.outputUris.firstOrNull()?.toString(),
            outputUrisPayload = storedOutputs,
            errorMessage = record.errorMessage,
            technicalDetails = record.technicalDetails,
            createdAtMs = record.createdAtMs,
            updatedAtMs = record.updatedAtMs
        )
        val itemEntities = record.items.mapIndexed { idx, item -> toItemEntity(record.id, idx, item) }
        return jobEntity to itemEntities
    }

    private fun toItemEntity(batchId: String, order: Int, item: BatchFileItem): BatchJobItemEntity {
        val storedItemJob = ExternalPayloadSpillStore.writeOrInline(
            spillDir,
            "item_${batchId}_$order",
            item.serializedJob
        )
        return when (val st = item.status) {
            BatchItemStatus.Queued -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "QUEUED",
                engineName = item.engineName
            )
            is BatchItemStatus.Running -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "RUNNING",
                progressPercent = st.percent,
                engineName = item.engineName
            )
            BatchItemStatus.Paused -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "PAUSED",
                engineName = item.engineName
            )
            BatchItemStatus.Cancelled -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "CANCELLED",
                engineName = item.engineName
            )
            is BatchItemStatus.Succeeded -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "SUCCEEDED",
                progressPercent = 100,
                outputUri = st.outputUri.toString(),
                allOutputsSerialized = ExternalPayloadSpillStore.writeOrInline(
                    spillDir,
                    "item_out_${batchId}_$order",
                    st.allOutputs.joinToString("\n") { it.toString() }
                ),
                wasRemuxed = st.wasRemuxed,
                warningMessage = st.warningMessage,
                engineName = item.engineName
            )
            is BatchItemStatus.Failed -> BatchJobItemEntity(
                batchId = batchId,
                itemId = item.id,
                itemOrder = order,
                displayName = item.displayName,
                serializedItemJob = storedItemJob,
                status = "FAILED",
                errorReason = st.reason,
                technicalDetails = st.technicalDetails,
                engineName = item.engineName
            )
        }
    }

    private data class ItemStatusUpdateColumns(
        val status: String,
        val progressPercent: Int,
        val outputUri: String?,
        val allOutputsSerialized: String,
        val wasRemuxed: Boolean,
        val warningMessage: String?,
        val errorReason: String?,
        val technicalDetails: String?
    )

    private fun buildItemStatusUpdateColumns(batchId: String, order: Int, item: BatchFileItem): ItemStatusUpdateColumns =
        when (val st = item.status) {
            BatchItemStatus.Queued -> ItemStatusUpdateColumns(
                status = "QUEUED", progressPercent = 0, outputUri = null, allOutputsSerialized = "",
                wasRemuxed = false, warningMessage = null, errorReason = null, technicalDetails = null
            )
            is BatchItemStatus.Running -> ItemStatusUpdateColumns(
                status = "RUNNING", progressPercent = st.percent, outputUri = null, allOutputsSerialized = "",
                wasRemuxed = false, warningMessage = null, errorReason = null, technicalDetails = null
            )
            BatchItemStatus.Paused -> ItemStatusUpdateColumns(
                status = "PAUSED", progressPercent = 0, outputUri = null, allOutputsSerialized = "",
                wasRemuxed = false, warningMessage = null, errorReason = null, technicalDetails = null
            )
            BatchItemStatus.Cancelled -> ItemStatusUpdateColumns(
                status = "CANCELLED", progressPercent = 0, outputUri = null, allOutputsSerialized = "",
                wasRemuxed = false, warningMessage = null, errorReason = null, technicalDetails = null
            )
            is BatchItemStatus.Succeeded -> ItemStatusUpdateColumns(
                status = "SUCCEEDED",
                progressPercent = 100,
                outputUri = st.outputUri.toString(),
                allOutputsSerialized = ExternalPayloadSpillStore.writeOrInline(
                    spillDir,
                    "item_out_${batchId}_$order",
                    st.allOutputs.joinToString("\n") { it.toString() }
                ),
                wasRemuxed = st.wasRemuxed,
                warningMessage = st.warningMessage,
                errorReason = null,
                technicalDetails = null
            )
            is BatchItemStatus.Failed -> ItemStatusUpdateColumns(
                status = "FAILED", progressPercent = 0, outputUri = null, allOutputsSerialized = "",
                wasRemuxed = false, warningMessage = null, errorReason = st.reason, technicalDetails = st.technicalDetails
            )
        }

    private fun jobEntityToSummaryDomain(job: BatchJobEntity): BatchJobRecord {
        val rawOutputs = ExternalPayloadSpillStore.readPayload(job.outputUrisPayload)
        val outUris = rawOutputs.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
            .ifEmpty {
                listOfNotNull(job.primaryOutputUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() })
            }
        return BatchJobRecord(
            id = job.id,
            workRequestId = job.workRequestId,
            title = job.title,
            serializedJob = "",
            status = runCatching { BatchJobStatus.valueOf(job.status) }.getOrDefault(BatchJobStatus.QUEUED),
            progressPercent = job.progressPercent,
            statusDetail = job.statusDetail,
            engineName = job.engineName,
            wasRemuxed = job.wasRemuxed,
            outputUris = outUris,
            errorMessage = job.errorMessage,
            technicalDetails = job.technicalDetails,
            items = emptyList(),
            createdAtMs = job.createdAtMs,
            lane = ResourceLane.fromName(job.lane),
            priority = JobPriority.fromWeight(job.priority),
            updatedAtMs = job.updatedAtMs
        )
    }

    private fun toDomain(
        withItems: BatchJobWithItems,
        expandSpilledItemPayloads: Boolean = true
    ): BatchJobRecord {
        val job = withItems.job
        val rawOutputs = ExternalPayloadSpillStore.readPayload(job.outputUrisPayload)
        val outUris = rawOutputs.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
            .ifEmpty {
                listOfNotNull(job.primaryOutputUri?.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() })
            }
        val domainItems = withItems.items
            .sortedBy { it.itemOrder }
            .map { row ->
                val status: BatchItemStatus = when (row.status) {
                    "RUNNING" -> BatchItemStatus.Running(row.progressPercent)
                    "PAUSED" -> BatchItemStatus.Paused
                    "CANCELLED" -> BatchItemStatus.Cancelled
                    "SUCCEEDED" -> {
                        val primary = row.outputUri?.let { Uri.parse(it) } ?: Uri.EMPTY
                        val all = ExternalPayloadSpillStore.readPayload(row.allOutputsSerialized)
                            .split('\n')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .map { Uri.parse(it) }
                            .ifEmpty { listOf(primary) }
                        BatchItemStatus.Succeeded(
                            outputUri = primary,
                            allOutputs = all,
                            wasRemuxed = row.wasRemuxed,
                            warningMessage = row.warningMessage
                        )
                    }
                    "FAILED" -> BatchItemStatus.Failed(
                        reason = row.errorReason ?: "Processing failed",
                        technicalDetails = row.technicalDetails
                    )
                    else -> BatchItemStatus.Queued
                }
                BatchFileItem(
                    id = row.itemId,
                    displayName = row.displayName,
                    serializedJob = if (expandSpilledItemPayloads || !ExternalPayloadSpillStore.isSpilled(row.serializedItemJob)) {
                        ExternalPayloadSpillStore.readPayload(row.serializedItemJob)
                    } else {
                        row.serializedItemJob
                    },
                    status = status,
                    engineName = row.engineName
                )
            }

        return BatchJobRecord(
            id = job.id,
            workRequestId = job.workRequestId,
            title = job.title,
            serializedJob = ExternalPayloadSpillStore.readPayload(job.serializedJobPayload),
            status = runCatching { BatchJobStatus.valueOf(job.status) }.getOrDefault(BatchJobStatus.QUEUED),
            progressPercent = job.progressPercent,
            statusDetail = job.statusDetail,
            engineName = job.engineName,
            wasRemuxed = job.wasRemuxed,
            outputUris = outUris,
            errorMessage = job.errorMessage,
            technicalDetails = job.technicalDetails,
            items = domainItems,
            createdAtMs = job.createdAtMs,
            lane = ResourceLane.fromName(job.lane),
            priority = JobPriority.fromWeight(job.priority),
            updatedAtMs = job.updatedAtMs
        )
    }

    private fun decodeList(raw: String): List<BatchJobRecord> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                add(BatchJobRecord.fromJson(arr.getJSONObject(i)))
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        const val ARCHIVE_JOB_PREFIX = "ARCHIVE_JOB::"
        const val FORMAT_CONVERSION_JOB_PREFIX = "FORMAT_CONVERSION_JOB::"
        const val FORMAT_CONVERSION_JOB_FILE_PREFIX = "FORMAT_CONVERSION_JOB_FILE::"
        const val IOPAINT_JOB_PREFIX = "IOPAINT_JOB::"
        const val AI_ENHANCER_JOB_PREFIX = "AI_ENHANCER_JOB::"
        const val AI_ENHANCER_JOB_FILE_PREFIX = "AI_ENHANCER_JOB_FILE::"
        const val WORKFLOW_JOB_PREFIX = "WORKFLOW_JOB::"
        const val WORKFLOW_JOB_FILE_PREFIX = "WORKFLOW_JOB_FILE::"
        const val LIBRARY_AUTO_TAG_JOB_PREFIX = "LIBRARY_AUTO_TAG:"
        const val AI_STEM_SUBTITLE_JOB_PREFIX = "AI_STEM_SUBTITLE_JOB::"
        const val KEY_BATCH_JOB_ID = "KEY_BATCH_JOB_ID"
        const val TAG_LIBRARY_AUTO_TAG = "library_auto_tag_batch_job"
        const val UNIQUE_LIBRARY_AUTO_TAG_QUEUE_NAME = "library_auto_tag_serial_queue"
        private const val UNIQUE_STEM_SUBTITLE_QUEUE_NAME = "offline_ai_stem_subtitle_serial_queue"
        private const val TAG_STEM_SUBTITLE_BATCH = "offline_ai_stem_subtitle_batch_job"
        private const val UNIQUE_SERIAL_QUEUE_NAME = "offline_hybrid_media_serial_queue"
        private const val UNIQUE_ARCHIVE_QUEUE_NAME = "offline_archive_serial_queue"
        private const val UNIQUE_FORMAT_CONVERSION_QUEUE_NAME = "format_conversion_serial_queue"
        private const val UNIQUE_IOPAINT_QUEUE_NAME = "remote_iopaint_serial_queue"
        private const val UNIQUE_ENHANCER_QUEUE_NAME = "offline_ai_enhancer_serial_queue"
        private const val UNIQUE_WORKFLOW_QUEUE_NAME = "multi_tier_workflow_serial_queue"
        private const val TAG_MEDIA_BATCH = "offline_media_batch_job"
        private const val TAG_ARCHIVE_BATCH = "offline_archive_batch_job"
        private const val TAG_FORMAT_CONVERSION_BATCH = "format_conversion_batch_job"
        private const val TAG_IOPAINT_BATCH = "remote_iopaint_batch_job"
        private const val TAG_AI_ENHANCER_BATCH = "offline_ai_enhancer_batch_job"
        private const val TAG_WORKFLOW_BATCH = "multi_tier_workflow_batch_job"
    }
}
