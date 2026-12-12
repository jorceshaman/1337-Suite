package com.danielsapps.suite1337.core.audiobook.readalong

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.ReadAlongBookSyncWorker
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry

/**
 * Pure-JVM chapter-checkpoint resumption planner shared by [ReadAlongBookSyncWorker] and tests.
 */
object ChapterCheckpointResumptionPlanner {

    fun remainingNarrativeChapters(
        chapters: List<ReadAlongChapterDescriptor>,
        completedChapterIndices: Set<Int>,
        forceRealign: Boolean = false
    ): List<ReadAlongChapterDescriptor> {
        val narrative = chapters.filter { it.isNarrativeBody && it.wordCount > 0 }.sortedBy { it.chapterIndex }
        if (forceRealign) return narrative
        return narrative.filter { it.chapterIndex !in completedChapterIndices }
    }

    fun computePercent(completedCount: Int, totalCount: Int): Int {
        if (totalCount <= 0) return 100
        return ((completedCount.coerceIn(0, totalCount) * 100) / totalCount).coerceIn(0, 100)
    }
}

data class ReadAlongBookSyncRequest(
    val bookKey: String,
    val bookTitle: String,
    val companion: CompanionDescriptor,
    val audioTrackUris: List<String>,
    val audioTrackDurationsMs: List<Long>,
    val engineChoice: ReadAlongAsrEngineChoice = ReadAlongAsrEngineChoice.AUTO,
    val onlyWhileCharging: Boolean = false,
    val exportTranscriptFormat: ReadAlongTranscriptFormat = ReadAlongTranscriptFormat.NONE,
    val exportSmil: Boolean = false,
    val forceRealign: Boolean = false,
    val bucketId: String = "",
    val isHiddenNomedia: Boolean = false
)

/**
 * Enqueues resumable chapter-checkpointed full-book Read-Along pre-sync jobs into WorkManager
 * and surfaces them on `TransfersQueueScreen` **Tab 2: Edits & Conversions**.
 */
class ReadAlongBookSyncManager(
    private val context: Context,
    private val editConversionRegistry: UnifiedEditConversionRegistry
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    fun enqueueFullBookPreSync(request: ReadAlongBookSyncRequest): String {
        val jobId = jobIdForBook(request.bookKey, request.companion.companionId)
        val uniqueWorkName = "read_along_sync_${request.bookKey.hashCode().toUInt().toString(16)}"

        val inputData = Data.Builder()
            .putString(KEY_JOB_ID, jobId)
            .putString(KEY_BOOK_KEY, request.bookKey)
            .putString(KEY_BOOK_TITLE, request.bookTitle)
            .putString(KEY_COMPANION_ID, request.companion.companionId)
            .putString(KEY_COMPANION_URI, request.companion.uriOrPath)
            .putString(KEY_COMPANION_MOUNT_ID, request.companion.mountId)
            .putString(KEY_COMPANION_PATH, request.companion.path)
            .putString(KEY_COMPANION_NAME, request.companion.displayName)
            .putString(KEY_COMPANION_FORMAT, request.companion.formatExtension)
            .putStringArray(KEY_AUDIO_TRACK_URIS, request.audioTrackUris.toTypedArray())
            .putLongArray(KEY_AUDIO_TRACK_DURATIONS_MS, request.audioTrackDurationsMs.toLongArray())
            .putString(KEY_ENGINE_ID, request.engineChoice.id)
            .putBoolean(KEY_ONLY_WHILE_CHARGING, request.onlyWhileCharging)
            .putString(KEY_EXPORT_TRANSCRIPT_EXT, request.exportTranscriptFormat.extension)
            .putBoolean(KEY_EXPORT_SMIL, request.exportSmil)
            .putBoolean(KEY_FORCE_REALIGN, request.forceRealign)
            .putString(KEY_BUCKET_ID, request.bucketId)
            .putBoolean(KEY_IS_HIDDEN_NOMEDIA, request.isHiddenNomedia)
            .build()

        val needsNetwork = request.engineChoice == ReadAlongAsrEngineChoice.FASTER_WHISPER ||
            request.engineChoice == ReadAlongAsrEngineChoice.CLOUD_BYOK
        val constraints = Constraints.Builder()
            .setRequiresCharging(request.onlyWhileCharging)
            .setRequiredNetworkType(if (needsNetwork) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<ReadAlongBookSyncWorker>()
            .setInputData(inputData)
            .setConstraints(constraints)
            .addTag(WORK_TAG)
            .addTag(jobId)
            .build()

        editConversionRegistry.register(
            item = EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC,
                rootLabel = request.bookTitle.ifBlank { request.companion.displayName },
                state = EditConversionJobState.QUEUED,
                delayReason = EditConversionDelayReason.NONE
            ),
            jobActions = object : EditConversionJobActions {
                override fun pause() {
                    workManager.cancelUniqueWork(uniqueWorkName)
                    editConversionRegistry.get(jobId)?.let { cur ->
                        editConversionRegistry.publish(
                            cur.copy(
                                state = EditConversionJobState.PAUSED,
                                delayReason = EditConversionDelayReason.USER_PAUSED
                            )
                        )
                    }
                }

                override fun resume() {
                    enqueueFullBookPreSync(request.copy(forceRealign = false))
                }

                override fun cancel() {
                    workManager.cancelUniqueWork(uniqueWorkName)
                    editConversionRegistry.get(jobId)?.let { cur ->
                        editConversionRegistry.publish(
                            cur.copy(state = EditConversionJobState.CANCELLED, delayReason = EditConversionDelayReason.NONE)
                        )
                    }
                }

                override fun retry() {
                    enqueueFullBookPreSync(request.copy(forceRealign = false))
                }
            }
        )

        workManager.enqueueUniqueWork(uniqueWorkName, ExistingWorkPolicy.REPLACE, workRequest)
        return jobId
    }

    companion object {
        const val WORK_TAG = "read_along_book_sync"
        const val KEY_JOB_ID = "ra_job_id"
        const val KEY_BOOK_KEY = "ra_book_key"
        const val KEY_BOOK_TITLE = "ra_book_title"
        const val KEY_COMPANION_ID = "ra_companion_id"
        const val KEY_COMPANION_URI = "ra_companion_uri"
        const val KEY_COMPANION_MOUNT_ID = "ra_companion_mount_id"
        const val KEY_COMPANION_PATH = "ra_companion_path"
        const val KEY_COMPANION_NAME = "ra_companion_name"
        const val KEY_COMPANION_FORMAT = "ra_companion_format"
        const val KEY_AUDIO_TRACK_URIS = "ra_audio_uris"
        const val KEY_AUDIO_TRACK_DURATIONS_MS = "ra_audio_durations_ms"
        const val KEY_ENGINE_ID = "ra_engine_id"
        const val KEY_ONLY_WHILE_CHARGING = "ra_only_charging"
        const val KEY_EXPORT_TRANSCRIPT_EXT = "ra_export_transcript_ext"
        const val KEY_EXPORT_SMIL = "ra_export_smil"
        const val KEY_FORCE_REALIGN = "ra_force_realign"
        const val KEY_BUCKET_ID = "ra_bucket_id"
        const val KEY_IS_HIDDEN_NOMEDIA = "ra_is_hidden_nomedia"

        fun jobIdForBook(bookKey: String, companionId: String): String =
            "read_along:${bookKey.hashCode().toUInt().toString(16)}_${companionId.hashCode().toUInt().toString(16)}"
    }
}
