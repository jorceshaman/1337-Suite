package com.danielsapps.suite1337.core.player

import com.danielsapps.suite1337.core.gallery.FolderMediaTag
import com.danielsapps.suite1337.data.local.AudiobookBookmarkDao
import com.danielsapps.suite1337.data.local.AudiobookBookmarkEntity
import com.danielsapps.suite1337.data.local.PlaybackProgressDao
import com.danielsapps.suite1337.data.local.PlaybackProgressEntity
import kotlinx.coroutines.flow.Flow

data class SmartRewindResult(
    val resumePositionMs: Long,
    val appliedSmartRewind: Boolean,
    val rewindAmountMs: Long
)

/**
 * Room-backed Audiobook & long-form session-resume store.
 *
 * - Automatically activates **Audiobook Mode** for `.m4b` files, tracks longer than **15 minutes**,
 *   or any folder tagged [FolderMediaTag.AUDIOBOOKS] (automatically or manually).
 * - Persists exact millisecond position every 5s and on `ON_STOP` / pause across app restarts and reboots.
 * - Remembers per-book playback speed (`0.5x`–`3.0x`).
 * - Applies **Smart Rewind** (stepping back 8 seconds after a pause longer than 10 minutes).
 * - Stores timestamped per-book **Bookmarks**.
 */
class PlaybackProgressStore(
    private val progressDao: PlaybackProgressDao,
    private val bookmarkDao: AudiobookBookmarkDao
) {

    fun observeProgress(mediaUri: String): Flow<PlaybackProgressEntity?> =
        progressDao.observeForMedia(mediaUri)

    suspend fun getProgress(mediaUri: String): PlaybackProgressEntity? =
        progressDao.getForMedia(mediaUri)

    suspend fun getLatestForBucket(bucketId: String): PlaybackProgressEntity? =
        progressDao.getLatestForBucket(bucketId)

    fun observeBookmarks(mediaUri: String): Flow<List<AudiobookBookmarkEntity>> =
        bookmarkDao.observeForMedia(mediaUri)

    suspend fun getBookmarks(mediaUri: String): List<AudiobookBookmarkEntity> =
        bookmarkDao.getForMedia(mediaUri)

    suspend fun saveProgress(
        mediaUri: String,
        bucketId: String,
        title: String,
        positionMs: Long,
        durationMs: Long,
        playbackSpeed: Float,
        isAudiobookMode: Boolean,
        markPausedNow: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        val existing = progressDao.getForMedia(mediaUri)
        val clampedSpeed = playbackSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        val lastPaused = if (markPausedNow) nowEpochMs else 0L
        progressDao.upsert(
            PlaybackProgressEntity(
                mediaUri = mediaUri,
                bucketId = bucketId,
                title = title,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                playbackSpeed = clampedSpeed,
                lastPausedAtEpochMs = lastPaused,
                isAudiobookMode = isAudiobookMode || (existing?.isAudiobookMode == true),
                updatedAtMs = nowEpochMs
            )
        )
    }

    suspend fun resolveResumePosition(
        mediaUri: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): SmartRewindResult {
        val saved = progressDao.getForMedia(mediaUri)
            ?: return SmartRewindResult(0L, appliedSmartRewind = false, rewindAmountMs = 0L)
        return computeSmartRewind(
            savedPositionMs = saved.positionMs,
            lastPausedAtEpochMs = saved.lastPausedAtEpochMs.takeIf { it > 0L } ?: saved.updatedAtMs,
            nowEpochMs = nowEpochMs
        )
    }

    suspend fun addBookmark(
        mediaUri: String,
        positionMs: Long,
        label: String,
        chapterTitle: String? = null
    ): Long {
        val cleanLabel = label.trim().ifBlank { formatBookmarkTime(positionMs) }
        return bookmarkDao.insert(
            AudiobookBookmarkEntity(
                mediaUri = mediaUri,
                positionMs = positionMs.coerceAtLeast(0L),
                label = cleanLabel,
                chapterTitle = chapterTitle?.takeIf { it.isNotBlank() }
            )
        )
    }

    suspend fun deleteBookmark(bookmarkId: Long) {
        bookmarkDao.deleteById(bookmarkId)
    }

    suspend fun saveDocumentPageProgress(
        documentKey: String,
        title: String,
        pageIndex: Int,
        pageCount: Int,
        bucketId: String = DOCUMENT_BUCKET_ID,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        val safePage = pageIndex.coerceAtLeast(0)
        val safeCount = pageCount.coerceAtLeast(safePage + 1)
        progressDao.upsert(
            PlaybackProgressEntity(
                mediaUri = documentKey,
                bucketId = bucketId,
                title = title,
                positionMs = safePage.toLong(),
                durationMs = safeCount.toLong(),
                playbackSpeed = 1f,
                lastPausedAtEpochMs = nowEpochMs,
                isAudiobookMode = false,
                updatedAtMs = nowEpochMs
            )
        )
    }

    suspend fun getDocumentPageProgress(documentKey: String): Pair<Int, Int>? {
        val entity = progressDao.getForMedia(documentKey) ?: return null
        return entity.positionMs.toInt().coerceAtLeast(0) to entity.durationMs.toInt().coerceAtLeast(0)
    }

    suspend fun saveEpubProgress(
        documentKey: String,
        title: String,
        spineIndex: Int,
        blockOffset: Int,
        spineCount: Int,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        val packedPos = encodeEpubPosition(spineIndex, blockOffset)
        progressDao.upsert(
            PlaybackProgressEntity(
                mediaUri = documentKey,
                bucketId = EPUB_BUCKET_ID,
                title = title,
                positionMs = packedPos,
                durationMs = spineCount.coerceAtLeast(1).toLong(),
                playbackSpeed = 1f,
                lastPausedAtEpochMs = nowEpochMs,
                isAudiobookMode = false,
                updatedAtMs = nowEpochMs
            )
        )
    }

    suspend fun getEpubProgress(documentKey: String): Pair<Int, Int>? {
        val entity = progressDao.getForMedia(documentKey) ?: return null
        return decodeEpubPosition(entity.positionMs)
    }

    companion object {
        const val DOCUMENT_BUCKET_ID = "suite_documents"
        const val EPUB_BUCKET_ID = "suite_epub_books"
        const val AUDIOBOOK_DURATION_THRESHOLD_MS = 15L * 60L * 1000L // 15 minutes

        fun encodeEpubPosition(spineIndex: Int, blockOffset: Int): Long {
            val s = spineIndex.coerceAtLeast(0).toLong()
            val b = blockOffset.coerceIn(0, 0xFFFFFF).toLong()
            return (s shl 24) or b
        }

        fun decodeEpubPosition(encoded: Long): Pair<Int, Int> {
            val safe = encoded.coerceAtLeast(0L)
            return (safe shr 24).toInt() to (safe and 0xFFFFFFL).toInt()
        }
        const val SMART_REWIND_PAUSE_THRESHOLD_MS = 10L * 60L * 1000L // 10 minutes
        const val SMART_REWIND_STEP_MS = 8_000L // 8 seconds
        const val PERSIST_INTERVAL_MS = 5_000L // 5 seconds
        const val SKIP_BACK_MS = -15_000L // -15s
        const val SKIP_FORWARD_MS = 30_000L // +30s
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 3.0f

        fun shouldActivateAudiobookMode(
            extension: String?,
            durationMs: Long,
            folderTags: Set<FolderMediaTag> = emptySet()
        ): Boolean {
            if (extension.equals("m4b", ignoreCase = true) || extension.equals("mka", ignoreCase = true)) return true
            if (durationMs > AUDIOBOOK_DURATION_THRESHOLD_MS) return true
            if (FolderMediaTag.AUDIOBOOKS in folderTags) return true
            return false
        }

        fun computeSmartRewind(
            savedPositionMs: Long,
            lastPausedAtEpochMs: Long,
            nowEpochMs: Long = System.currentTimeMillis()
        ): SmartRewindResult {
            val safeSaved = savedPositionMs.coerceAtLeast(0L)
            if (safeSaved <= 0L || lastPausedAtEpochMs <= 0L) {
                return SmartRewindResult(safeSaved, appliedSmartRewind = false, rewindAmountMs = 0L)
            }
            val pausedDurationMs = (nowEpochMs - lastPausedAtEpochMs).coerceAtLeast(0L)
            return if (pausedDurationMs > SMART_REWIND_PAUSE_THRESHOLD_MS) {
                val rewound = (safeSaved - SMART_REWIND_STEP_MS).coerceAtLeast(0L)
                SmartRewindResult(
                    resumePositionMs = rewound,
                    appliedSmartRewind = rewound < safeSaved,
                    rewindAmountMs = (safeSaved - rewound).coerceAtLeast(0L)
                )
            } else {
                SmartRewindResult(safeSaved, appliedSmartRewind = false, rewindAmountMs = 0L)
            }
        }

        internal fun formatBookmarkTime(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }
    }
}
