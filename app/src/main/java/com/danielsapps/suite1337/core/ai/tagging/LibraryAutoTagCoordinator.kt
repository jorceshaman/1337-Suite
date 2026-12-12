package com.danielsapps.suite1337.core.ai.tagging

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.settings.PrivacyLockManager
import com.danielsapps.suite1337.data.local.MediaTagDao
import com.danielsapps.suite1337.data.queue.BatchJobStatus
import com.danielsapps.suite1337.data.queue.JobQueueRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Coordinates whole-library and multi-folder photo auto-tagging across UI entry points
 * (`GalleryScreen`, `SearchScreen`, `SettingsScreen`, `AutoTagLibrarySheet`) and WorkManager.
 */
class LibraryAutoTagCoordinator(
    private val appContext: Context,
    private val mediaStoreRepository: MediaStoreRepository,
    private val mediaTagDao: MediaTagDao,
    private val appSettingsPreferences: AppSettingsPreferences,
    private val privacyLockManager: PrivacyLockManager,
    private val cloudAiPrivacyGuard: CloudAiPrivacyGuard,
    private val jobQueueRepository: JobQueueRepository
) {
    private val workProgressFlow: Flow<Map<String, WorkInfo>> = runCatching {
        WorkManager.getInstance(appContext)
            .getWorkInfosByTagFlow(JobQueueRepository.TAG_LIBRARY_AUTO_TAG)
            .map { infos ->
                infos.associateBy { it.id.toString() }
            }
    }.getOrElse { flowOf(emptyMap()) }

    val liveProgressFlow: Flow<LibraryAutoTagLiveProgress> = combine(
        jobQueueRepository.jobsFlow,
        workProgressFlow
    ) { jobs, workInfoById ->
        val autoTagJobs = jobs.filter {
            it.serializedJob.startsWith(JobQueueRepository.LIBRARY_AUTO_TAG_JOB_PREFIX)
        }
        val activeJob = autoTagJobs.firstOrNull { it.status.isActive }
        val latest = activeJob ?: autoTagJobs.maxByOrNull { it.updatedAtMs }
            ?: return@combine LibraryAutoTagLiveProgress()

        val spec = LibraryAutoTagSpec.fromJsonString(
            latest.serializedJob.removePrefix(JobQueueRepository.LIBRARY_AUTO_TAG_JOB_PREFIX)
        )
        val checkpoint = LibraryAutoTagWorker.checkpointStore(appContext).load(latest.id)
        val workInfo = latest.workRequestId?.let { workInfoById[it] }
        val workProgress = workInfo?.progress

        val processed = workProgress?.getInt(LibraryAutoTagWorker.KEY_PROGRESS_PROCESSED, -1)
            ?.takeIf { it >= 0 }
            ?: checkpoint?.completedUris?.size
            ?: 0
        val total = workProgress?.getInt(LibraryAutoTagWorker.KEY_PROGRESS_TOTAL, -1)
            ?.takeIf { it >= 0 }
            ?: checkpoint?.totalDiscovered
            ?: 0
        val tagged = workProgress?.getInt(LibraryAutoTagWorker.KEY_PROGRESS_TAGGED, -1)
            ?.takeIf { it >= 0 }
            ?: checkpoint?.taggedCount
            ?: 0
        val skipped = workProgress?.getInt(LibraryAutoTagWorker.KEY_PROGRESS_SKIPPED, -1)
            ?.takeIf { it >= 0 }
            ?: checkpoint?.skippedPrivateCount
            ?: 0
        val failed = workProgress?.getInt(LibraryAutoTagWorker.KEY_PROGRESS_FAILED, -1)
            ?.takeIf { it >= 0 }
            ?: checkpoint?.failedCount
            ?: 0
        val engine = workProgress?.getString(LibraryAutoTagWorker.KEY_PROGRESS_ENGINE)
            ?.takeIf { it.isNotBlank() }
            ?: latest.engineName.orEmpty()
        val detail = workProgress?.getString(LibraryAutoTagWorker.KEY_PROGRESS_DETAIL)
            ?.takeIf { it.isNotBlank() }
            ?: latest.statusDetail.orEmpty()

        val waitingForCharging = latest.status == BatchJobStatus.QUEUED &&
            spec?.onlyWhileCharging == true &&
            workInfo?.state == WorkInfo.State.ENQUEUED

        LibraryAutoTagLiveProgress(
            batchId = latest.id,
            isActive = latest.status.isActive,
            isRunning = latest.status == BatchJobStatus.RUNNING,
            isPaused = latest.status == BatchJobStatus.PAUSED,
            isWaitingForCharging = waitingForCharging,
            isCompleted = latest.status == BatchJobStatus.SUCCEEDED,
            processed = processed,
            total = total,
            tagged = tagged,
            skippedPrivate = skipped,
            failed = failed,
            detail = detail,
            engineLabel = engine,
            errorMessage = latest.errorMessage
        )
    }

    suspend fun computeLibraryPhotoCounts(
        includeHiddenFolders: Boolean,
        targetBucketIds: Set<String>? = null
    ): LibraryPhotoTagCounts = withContext(Dispatchers.IO) {
        val settings = appSettingsPreferences.awaitLoadedSettings()
        val unlocked = privacyLockManager.isUnlocked.value
        val hiddenPermitted = includeHiddenFolders &&
            settings.isHiddenFoldersFeatureEnabled &&
            (!settings.requirePrivacyAuth || unlocked)
        val protectedBuckets = settings.protectedBucketIds

        val allUris = ArrayList<String>()
        var hiddenCount = 0
        mediaStoreRepository.enumerateLibraryPhotosPaged(
            includeHiddenFolders = hiddenPermitted,
            targetBucketIds = targetBucketIds,
            pageSize = 350
        ) { page ->
            for (item in page) {
                allUris.add(item.uri.toString())
                val isHiddenOrProtected = item.isHiddenFile ||
                    item.bucketId.startsWith("hidden:", ignoreCase = true) ||
                    item.bucketId in protectedBuckets ||
                    (item.relativePath.isNotBlank() &&
                        cloudAiPrivacyGuard.isProtectedMediaLocation(
                            localPathOrUri = "/storage/emulated/0/${item.relativePath.trim('/')}/${item.displayName}",
                            bucketId = item.bucketId,
                            protectedBucketIds = protectedBuckets
                        ))
                if (isHiddenOrProtected) hiddenCount++
            }
        }
        val taggedSet = UntaggedPhotoDiffCalculator.computeExistingTaggedUris(allUris) { chunk ->
            mediaTagDao.getAiTaggedUrisInSubset(chunk)
        }
        val total = allUris.size
        val tagged = allUris.count { it in taggedSet }
        LibraryPhotoTagCounts(
            totalPhotos = total,
            taggedPhotos = tagged,
            untaggedPhotos = (total - tagged).coerceAtLeast(0),
            hiddenPhotosCount = hiddenCount
        )
    }

    suspend fun startOrReplaceAutoTag(spec: LibraryAutoTagSpec): String {
        val existingActive = jobQueueRepository.getActiveLibraryAutoTagJobIds()
        existingActive.forEach { oldId ->
            jobQueueRepository.cancelJob(oldId)
            LibraryAutoTagWorker.checkpointStore(appContext).delete(oldId)
        }
        return jobQueueRepository.enqueueLibraryAutoTagBatch(spec)
    }

    suspend fun pauseActive() {
        jobQueueRepository.getActiveLibraryAutoTagJobIds().forEach { id ->
            jobQueueRepository.pauseJob(id)
        }
    }

    suspend fun resumeActive() {
        val pausedId = jobQueueRepository.getPausedOrActiveLibraryAutoTagJobId() ?: return
        jobQueueRepository.resumeJob(pausedId)
    }

    suspend fun cancelActive() {
        jobQueueRepository.getActiveLibraryAutoTagJobIds().forEach { id ->
            jobQueueRepository.cancelJob(id)
            LibraryAutoTagWorker.checkpointStore(appContext).delete(id)
        }
    }
}
