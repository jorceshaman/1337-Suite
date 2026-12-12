package com.danielsapps.suite1337.core.worker

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.VideoEditorApplication
import com.danielsapps.suite1337.core.audiobook.AudiobookBookTimeline
import com.danielsapps.suite1337.core.audiobook.AudiobookTimelineTrack
import com.danielsapps.suite1337.core.audiobook.readalong.ChapterCheckpointResumptionPlanner
import com.danielsapps.suite1337.core.audiobook.readalong.CompanionDescriptor
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongAsrEngineChoice
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongBookSyncManager
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongSidecarExporter
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongTier0AndLookaheadAligner
import com.danielsapps.suite1337.core.audiobook.readalong.ReadAlongTranscriptFormat
import com.danielsapps.suite1337.data.local.FgsQuotaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Resumable chapter-checkpointed WorkManager job executing **"Pre-Sync Entire Book (Self-Corrected)"**
 * with single-slot `500 ms` throttled foreground notification updates, Android 15/16 FGS `onTimeout()`
 * checkpointing, and optional book-corrected `.srt`/`.vtt`/`.lrc` & `.smil` export via
 * [com.danielsapps.suite1337.core.storage.ExportDestinationManager].
 */
class ReadAlongBookSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? VideoEditorApplication)?.container ?: return Result.failure()
        val jobId = inputData.getString(ReadAlongBookSyncManager.KEY_JOB_ID) ?: return Result.failure()
        val bookKey = inputData.getString(ReadAlongBookSyncManager.KEY_BOOK_KEY) ?: return Result.failure()
        val bookTitle = inputData.getString(ReadAlongBookSyncManager.KEY_BOOK_TITLE).orEmpty().ifBlank { "Audiobook" }
        val companion = CompanionDescriptor(
            companionId = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_ID) ?: return Result.failure(),
            bookKey = bookKey,
            displayName = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_NAME).orEmpty(),
            formatExtension = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_FORMAT).orEmpty(),
            uriOrPath = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_URI) ?: return Result.failure(),
            mountId = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_MOUNT_ID).orEmpty(),
            path = inputData.getString(ReadAlongBookSyncManager.KEY_COMPANION_PATH).orEmpty()
        )
        val trackUris = inputData.getStringArray(ReadAlongBookSyncManager.KEY_AUDIO_TRACK_URIS)?.toList().orEmpty()
        val trackDurs = inputData.getLongArray(ReadAlongBookSyncManager.KEY_AUDIO_TRACK_DURATIONS_MS)?.toList().orEmpty()
        val engineChoice = ReadAlongAsrEngineChoice.fromId(inputData.getString(ReadAlongBookSyncManager.KEY_ENGINE_ID))
        val transcriptFormat = ReadAlongTranscriptFormat.fromExtension(inputData.getString(ReadAlongBookSyncManager.KEY_EXPORT_TRANSCRIPT_EXT))
        val exportSmil = inputData.getBoolean(ReadAlongBookSyncManager.KEY_EXPORT_SMIL, false)
        val forceRealign = inputData.getBoolean(ReadAlongBookSyncManager.KEY_FORCE_REALIGN, false)
        val bucketId = inputData.getString(ReadAlongBookSyncManager.KEY_BUCKET_ID).orEmpty()
        val isHiddenNomedia = inputData.getBoolean(ReadAlongBookSyncManager.KEY_IS_HIDDEN_NOMEDIA, false)

        val registry = container.unifiedEditConversionRegistry
        val notificationHelper = MediaNotificationHelper(applicationContext, container.editConversionNotificationController)
        val fgsManager = WorkerFgsSessionManager(
            worker = this,
            helper = notificationHelper,
            fgsTracker = container.foregroundServiceQuotaTracker,
            fgsType = FgsQuotaType.MEDIA_PROCESSING,
            notificationId = NOTIFICATION_ID_BASE + (jobId.hashCode() and 0x0FFF),
            title = applicationContext.getString(R.string.read_along_sync_job_title, bookTitle),
            sourceTag = "read_along_sync",
            sessionId = jobId,
            batchId = jobId
        )

        val adapter = try {
            container.loadReadAlongDocumentAdapter(companion)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            publishState(registry, jobId, bookTitle, EditConversionJobState.FAILED, error = t.message)
            fgsManager.endSession()
            return Result.failure()
        } ?: run {
            publishState(registry, jobId, bookTitle, EditConversionJobState.FAILED, error = "Companion document unavailable.")
            fgsManager.endSession()
            return Result.failure()
        }

        val store = container.readAlongPersistenceStore
        val aligner = container.readAlongSyncController.chapterAligner
        var completedChapters = 0
        var totalNarrative = 0

        return try {
            if (forceRealign) {
                store.clearBookAlignment(bookKey, companion.companionId)
            }
            val narrative = adapter.chapters.filter { it.isNarrativeBody && it.wordCount > 0 }
            totalNarrative = narrative.size.coerceAtLeast(1)
            val existingDone = store.getCheckpointsForBook(bookKey, companion.companionId)
                .map { it.chapterIndex }
                .toSet()
            completedChapters = existingDone.count { idx -> narrative.any { it.chapterIndex == idx } }
            val remaining = ChapterCheckpointResumptionPlanner.remainingNarrativeChapters(
                chapters = adapter.chapters,
                completedChapterIndices = existingDone,
                forceRealign = forceRealign
            )

            val timeline = AudiobookBookTimeline.buildFromTracks(
                bookKey = bookKey,
                displayTitle = bookTitle,
                bucketId = bucketId,
                rawTracks = trackUris.mapIndexed { idx, uri ->
                    AudiobookTimelineTrack(
                        uri = uri,
                        title = uri.substringAfterLast('/'),
                        durationMs = trackDurs.getOrElse(idx) { 0L }
                    )
                },
                sortNaturally = false
            )
            val totalAudioMs = timeline.totalDurationMs.coerceAtLeast(1_000L)
            val windows = ReadAlongTier0AndLookaheadAligner.computeChapterAudioWindows(
                chapters = adapter.chapters,
                totalAudioDurationMs = totalAudioMs,
                audioChapterBounds = if (timeline.tracks.size == narrative.size) {
                    timeline.tracks.map { it.startOffsetMs to it.endOffsetMs }
                } else {
                    emptyList()
                }
            )
            val charNotes = container.appDatabase.audiobookDao().getNotesForBook(bookKey)

            for (ch in remaining) {
                if (isStopped) {
                    return checkpointAndRetry(registry, jobId, bookTitle, completedChapters, totalNarrative)
                }
                val win = windows.firstOrNull { it.chapterIndex == ch.chapterIndex } ?: continue
                val pct = ChapterCheckpointResumptionPlanner.computePercent(completedChapters, totalNarrative)
                val detail = applicationContext.getString(
                    R.string.read_along_sync_job_detail,
                    completedChapters + 1,
                    totalNarrative
                )
                fgsManager.updateProgress(pct, detail)
                publishState(
                    registry = registry,
                    jobId = jobId,
                    bookTitle = bookTitle,
                    state = EditConversionJobState.RUNNING,
                    detail = detail,
                    percent = pct,
                    unitsDone = completedChapters,
                    unitsTotal = totalNarrative
                )
                val (trackIdx, localStartMs) = timeline.globalToTrackOffset(win.startMs)
                val audioUri = timeline.tracks.getOrNull(trackIdx)?.uri ?: trackUris.firstOrNull() ?: break
                aligner.alignAndPersistChapter(
                    bookKey = bookKey,
                    companionId = companion.companionId,
                    chapter = ch,
                    segments = adapter.segmentsForChapter(ch.chapterIndex),
                    audioSourceUriOrPath = audioUri,
                    audioMountId = "",
                    chapterAudioStartMs = localStartMs,
                    chapterAudioDurationMs = win.durationMs.coerceAtLeast(1_000L),
                    baseGlobalOffsetMs = win.startMs,
                    characterNotes = charNotes,
                    requestedEngine = engineChoice,
                    bucketId = bucketId,
                    isHiddenNomedia = isHiddenNomedia
                )
                completedChapters++
            }

            if (transcriptFormat != ReadAlongTranscriptFormat.NONE || exportSmil) {
                val allAnchors = store.getAnchorsForBook(bookKey, companion.companionId)
                val lookup = adapter.allSegments().associate {
                    (it.chapterIndex to it.segmentIndex) to it.rawText.ifBlank { it.normalizedText }
                }
                ReadAlongSidecarExporter.exportViaDestinationManager(
                    context = applicationContext,
                    exportDestinationManager = container.exportDestinationManager,
                    bookTitle = bookTitle,
                    audioFileNameOrHref = trackUris.firstOrNull()?.substringAfterLast('/').orEmpty().ifBlank { "$bookTitle.m4b" },
                    textFileNameOrHref = companion.displayName.ifBlank { "$bookTitle.xhtml" },
                    anchors = allAnchors,
                    segmentTextLookup = lookup,
                    transcriptFormat = transcriptFormat,
                    exportSmil = exportSmil
                )
            }

            publishState(
                registry = registry,
                jobId = jobId,
                bookTitle = bookTitle,
                state = EditConversionJobState.COMPLETED,
                detail = applicationContext.getString(R.string.read_along_sync_job_done, totalNarrative),
                percent = 100,
                unitsDone = totalNarrative,
                unitsTotal = totalNarrative
            )
            Result.success()
        } catch (ce: CancellationException) {
            if (isStopped) {
                checkpointAndRetry(registry, jobId, bookTitle, completedChapters, totalNarrative)
            } else {
                throw ce
            }
        } catch (t: Throwable) {
            publishState(registry, jobId, bookTitle, EditConversionJobState.FAILED, error = t.message ?: t.javaClass.simpleName)
            Result.failure()
        } finally {
            withContext(NonCancellable) {
                runCatching { adapter.close() }
                runCatching { container.onnxSessionPool.releaseAll() }
                fgsManager.endSession()
            }
        }
    }

    private fun checkpointAndRetry(
        registry: UnifiedEditConversionRegistry,
        jobId: String,
        bookTitle: String,
        done: Int,
        total: Int
    ): Result {
        val pct = ChapterCheckpointResumptionPlanner.computePercent(done, total)
        publishState(
            registry = registry,
            jobId = jobId,
            bookTitle = bookTitle,
            state = EditConversionJobState.DELAYED,
            delayReason = EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT,
            detail = applicationContext.getString(R.string.read_along_sync_job_detail, done, total),
            percent = pct,
            unitsDone = done,
            unitsTotal = total
        )
        return Result.retry()
    }

    private fun publishState(
        registry: UnifiedEditConversionRegistry,
        jobId: String,
        bookTitle: String,
        state: EditConversionJobState,
        delayReason: EditConversionDelayReason = EditConversionDelayReason.NONE,
        detail: String = "",
        percent: Int = 0,
        unitsDone: Int = 0,
        unitsTotal: Int = 0,
        error: String? = null
    ) {
        val existing = registry.get(jobId)
        registry.publish(
            (existing ?: EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.AUDIOBOOK_READ_ALONG_SYNC,
                rootLabel = bookTitle
            )).copy(
                activePath = detail,
                state = state,
                delayReason = delayReason,
                percent = percent,
                unitsDone = unitsDone,
                unitsTotal = unitsTotal,
                itemsDone = unitsDone,
                itemsTotal = unitsTotal,
                errorDetail = error
            )
        )
    }

    companion object {
        private const val NOTIFICATION_ID_BASE = 84_000
    }
}
