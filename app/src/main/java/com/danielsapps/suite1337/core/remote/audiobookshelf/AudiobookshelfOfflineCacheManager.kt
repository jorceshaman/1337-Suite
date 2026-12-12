package com.danielsapps.suite1337.core.remote.audiobookshelf

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutionResult
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutor
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.data.local.AudiobookshelfDao
import com.danielsapps.suite1337.data.local.AudiobookshelfPinnedBookEntity
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

data class AbsCacheStats(
    val usedBytes: Long = 0L,
    val capBytes: Long = 10L * GIB_BYTES,
    val pinnedCount: Int = 0
) {
    companion object {
        const val GIB_BYTES = 1024L * 1024L * 1024L
    }
}

/**
 * Manages offline-pinned Audiobookshelf books (single `.m4b` or multi-file audio folders)
 * inside `filesDir/abs_offline_cache/<serverId>/<itemHash>/`, enforces cache cap and disk
 * headroom via [LocalDiskSpaceProbe], enqueues jobs through [RemoteTransferQueue], and publishes
 * Used-vs-Available quota gauges into [ServiceQuotaMonitor].
 */
class AudiobookshelfOfflineCacheManager(
    private val context: Context,
    private val absDao: AudiobookshelfDao,
    private val settingsPreferences: AppSettingsPreferences,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val localSpaceProbe: LocalDiskSpaceProbe,
    private val remoteTransferQueueProvider: () -> RemoteTransferQueue,
    private val serverId: String = AudiobookshelfProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val appContext = context.applicationContext

    val cacheRootDir: File
        get() = File(appContext.filesDir, "abs_offline_cache/$serverId").apply { mkdirs() }

    fun observePinnedBooks() = absDao.observePinnedBooks(serverId)

    suspend fun getCacheStats(): AbsCacheStats = withContext(Dispatchers.IO) {
        val used = absDao.sumPinnedBytes(serverId).coerceAtLeast(0L)
        val count = absDao.countPinnedBooks(serverId)
        val capGb = settingsPreferences.awaitLoadedSettings().audiobookshelfOfflineCacheCapGb.coerceIn(1, 200)
        AbsCacheStats(
            usedBytes = used,
            capBytes = capGb * AbsCacheStats.GIB_BYTES,
            pinnedCount = count
        )
    }

    fun itemDirectoryFor(itemId: String): File =
        File(cacheRootDir, Hashing.sha256Hex(itemId, 12))

    fun trackFileFor(itemId: String, trackIndex: Int, ext: String): File {
        val safeExt = ext.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "m4b" }
        return File(itemDirectoryFor(itemId), "part_%04d.%s".format(Locale.US, trackIndex, safeExt))
    }

    suspend fun resolvePinnedTrackFile(itemId: String, trackIndex: Int): File? =
        withContext(Dispatchers.IO) {
            val row = absDao.getPinnedBook(serverId, itemId) ?: return@withContext null
            val tracks = AudiobookshelfJsonCodec.deserializeTracks(row.tracksJson, itemId)
            val match = tracks.firstOrNull { it.index == trackIndex } ?: tracks.getOrNull(trackIndex)
                ?: return@withContext null
            val file = trackFileFor(itemId, match.index, match.ext)
            if (file.isFile && file.length() > 0L) {
                runCatching { absDao.touchPinnedBook(serverId, itemId, clockMs()) }
                file
            } else {
                null
            }
        }

    suspend fun enqueuePinAudiobook(book: AudiobookshelfBookItem): Boolean = withContext(Dispatchers.IO) {
        val existing = absDao.getPinnedBook(serverId, book.id)
        if (existing != null && File(existing.localDirPath).isDirectory) {
            val hasAnyFile = File(existing.localDirPath).listFiles()?.any { it.isFile && it.length() > 0L } == true
            if (hasAnyFile) return@withContext false
        }
        val title = appContext.getString(R.string.abs_transfer_pin_title, book.title)
        val remotePath = "$MODE_PIN_PREFIX$serverId/${AudiobookshelfProtocol.urlEncode(book.id)}"
        val outcome = remoteTransferQueueProvider().enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.AUDIOBOOKSHELF,
                direction = RemoteTransferDirection.DOWNLOAD,
                title = title,
                localUriOrPath = itemDirectoryFor(book.id).absolutePath,
                remotePath = remotePath,
                mimeType = "audio/mp4",
                totalBytes = book.sizeBytes.coerceAtLeast(0L)
            )
        )
        outcome is TransferEnqueueOutcome.Enqueued
    }

    suspend fun ensureBudgetForIncomingBytes(itemId: String, incomingBytes: Long) = withContext(Dispatchers.IO) {
        val stats = getCacheStats()
        val existingSize = absDao.getPinnedBook(serverId, itemId)?.sizeBytes ?: 0L
        val projectedBytes = (stats.usedBytes - existingSize).coerceAtLeast(0L) + incomingBytes.coerceAtLeast(0L)
        if (projectedBytes > stats.capBytes) {
            throw AudiobookshelfCacheCapExceededException(
                usedFormatted = ServiceQuotaMonitor.formatBytes(stats.usedBytes),
                capFormatted = ServiceQuotaMonitor.formatBytes(stats.capBytes)
            )
        }
        val availableDisk = runCatching { localSpaceProbe.availableBytes(cacheRootDir.absolutePath) }
            .getOrNull() ?: Long.MAX_VALUE
        if (availableDisk < incomingBytes + (64L * 1024L * 1024L)) {
            throw IOException("Insufficient space left on device storage for offline audiobook.")
        }
    }

    suspend fun commitPinnedBook(
        book: AudiobookshelfBookItem,
        totalDownloadedBytes: Long
    ) = withContext(Dispatchers.IO) {
        val dir = itemDirectoryFor(book.id)
        val now = clockMs()
        absDao.upsertPinnedBook(
            AudiobookshelfPinnedBookEntity(
                serverId = serverId,
                itemId = book.id,
                libraryId = book.libraryId,
                title = book.title,
                subtitle = book.subtitle,
                authorName = book.authorName,
                narratorName = book.narratorName,
                seriesName = book.seriesName,
                seriesSequence = book.seriesSequence,
                description = book.description,
                durationMs = book.effectiveDurationMs,
                sizeBytes = totalDownloadedBytes.coerceAtLeast(0L),
                localDirPath = dir.absolutePath,
                tracksJson = AudiobookshelfJsonCodec.serializeTracks(book.tracks),
                chaptersJson = AudiobookshelfJsonCodec.serializeChapters(book.chapters),
                resumePositionMs = book.progress?.currentTimeMs ?: 0L,
                isFinished = book.progress?.isFinished ?: false,
                updatedAtMs = book.progress?.lastUpdateMs ?: now,
                pinnedAtMs = now,
                lastAccessedAtMs = now
            )
        )
        publishQuotaToMonitor()
    }

    suspend fun unpinBook(itemId: String) = withContext(Dispatchers.IO) {
        val row = absDao.getPinnedBook(serverId, itemId)
        runCatching {
            if (row != null) File(row.localDirPath).deleteRecursively()
            else itemDirectoryFor(itemId).deleteRecursively()
        }
        absDao.deletePinnedBook(serverId, itemId)
        publishQuotaToMonitor()
    }

    suspend fun clearPinnedCache() = withContext(Dispatchers.IO) {
        runCatching { cacheRootDir.deleteRecursively() }
        absDao.clearPinnedForServer(serverId)
        publishQuotaToMonitor()
    }

    suspend fun publishQuotaToMonitor() = withContext(Dispatchers.IO) {
        val stats = getCacheStats()
        val available = (stats.capBytes - stats.usedBytes).coerceAtLeast(0L)
        val note = appContext.resources.getQuantityString(
            R.plurals.abs_quota_note_books,
            stats.pinnedCount,
            stats.pinnedCount
        )
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.AUDIOBOOKSHELF,
            usedBytes = stats.usedBytes,
            totalBytes = stats.capBytes,
            availableBytes = available,
            note = note
        )
    }

    companion object {
        const val MODE_PIN_PREFIX = "abspin://"
    }
}

/**
 * [RemoteTransferExecutor] backing 1-tap **Pin Audiobook Offline** inside [RemoteTransferQueue]
 * with resumable multi-file / `.m4b` `Range` checkpoints.
 */
class AudiobookshelfTransferExecutor(
    private val apiClient: AudiobookshelfApiClient,
    private val offlineCacheManager: AudiobookshelfOfflineCacheManager
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        val rawBody = task.remotePath.removePrefix(AudiobookshelfOfflineCacheManager.MODE_PIN_PREFIX)
        val parts = rawBody.split('/')
        if (parts.size < 2) {
            return RemoteTransferExecutionResult.Failed(
                errorMessage = "Invalid Audiobookshelf transfer descriptor.",
                isRetryable = false
            )
        }
        val itemId = AudiobookshelfProtocol.urlDecode(parts[1])
        return try {
            val detail = apiClient.fetchBookDetail(itemId)
            val tracks = detail.tracks
            if (tracks.isEmpty()) {
                return RemoteTransferExecutionResult.Failed(
                    errorMessage = "Audiobook contains no playable audio tracks.",
                    isRetryable = false
                )
            }
            val expectedBytes = tracks.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                .takeIf { it > 0L } ?: detail.sizeBytes
            offlineCacheManager.ensureBudgetForIncomingBytes(itemId, expectedBytes)

            val bookDir = offlineCacheManager.itemDirectoryFor(itemId).apply { mkdirs() }
            var cumulativeBytes = 0L

            for (track in tracks) {
                if (isStopped()) {
                    return RemoteTransferExecutionResult.Checkpointed(
                        bytesTransferred = cumulativeBytes,
                        resumableSessionUri = null,
                        resumableSessionCreatedAtMs = 0L,
                        detail = "Paused"
                    )
                }
                val finalFile = offlineCacheManager.trackFileFor(itemId, track.index, track.ext)
                if (finalFile.isFile && track.sizeBytes > 0L && finalFile.length() == track.sizeBytes) {
                    cumulativeBytes += finalFile.length()
                    onCheckpoint(cumulativeBytes, null, 0L)
                    continue
                }
                val partFile = File(bookDir, "${finalFile.name}.part")
                val offset = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
                val baseBeforeTrack = cumulativeBytes
                var writtenForTrack = 0L
                apiClient.downloadAudioFile(
                    itemId = itemId,
                    fileIno = track.fileIno,
                    offsetBytes = offset
                ) { stream, _, isResumed ->
                    val startOffset = if (isResumed) offset else 0L
                    writtenForTrack = startOffset
                    FileOutputStream(partFile, isResumed).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var lastReported = writtenForTrack
                        while (true) {
                            if (isStopped()) break
                            val read = stream.read(buf)
                            if (read < 0) break
                            if (read > 0) {
                                out.write(buf, 0, read)
                                writtenForTrack += read
                                if (writtenForTrack - lastReported >= 512 * 1024) {
                                    lastReported = writtenForTrack
                                    onCheckpoint(baseBeforeTrack + writtenForTrack, null, 0L)
                                }
                            }
                        }
                    }
                }
                if (isStopped()) {
                    return RemoteTransferExecutionResult.Checkpointed(
                        bytesTransferred = baseBeforeTrack + writtenForTrack,
                        resumableSessionUri = null,
                        resumableSessionCreatedAtMs = 0L,
                        detail = "Paused"
                    )
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.inputStream().use { input ->
                        FileOutputStream(finalFile).use { output -> input.copyTo(output) }
                    }
                    partFile.delete()
                }
                cumulativeBytes += finalFile.length()
                onCheckpoint(cumulativeBytes, null, 0L)
            }

            offlineCacheManager.commitPinnedBook(detail, cumulativeBytes)
            RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = cumulativeBytes,
                outputUriString = offlineCacheManager.itemDirectoryFor(itemId).absolutePath,
                tierLabel = activeBaseUrl
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (cap: AudiobookshelfCacheCapExceededException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = cap.message ?: "Audiobookshelf offline cache limit reached.",
                isRetryable = false
            )
        } catch (t: Throwable) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: "Audiobookshelf download failed.",
                isRetryable = t !is AudiobookshelfHttpException || t.statusCode >= 500 || t.statusCode == 429
            )
        }
    }
}
