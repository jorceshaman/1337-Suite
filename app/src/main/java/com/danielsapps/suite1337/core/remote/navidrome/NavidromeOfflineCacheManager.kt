package com.danielsapps.suite1337.core.remote.navidrome

import com.danielsapps.suite1337.core.security.Hashing
import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.transfer.LocalDiskSpaceProbe
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutionResult
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutor
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferRequest
import com.danielsapps.suite1337.core.remote.transfer.TransferEnqueueOutcome
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.ui.SubsonicApiException
import com.danielsapps.suite1337.data.local.MusicLibraryDao
import com.danielsapps.suite1337.data.local.MusicTrackEntity
import com.danielsapps.suite1337.data.local.NavidromeDao
import com.danielsapps.suite1337.data.local.NavidromePinnedTrackEntity
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

data class NavidromeCacheStats(
    val usedBytes: Long = 0L,
    val capBytes: Long = 5L * GIB_BYTES,
    val pinnedTrackCount: Int = 0
) {
    companion object {
        const val GIB_BYTES = 1024L * 1024L * 1024L
    }
}

/**
 * Manages pinned offline Navidrome audio files under `filesDir/navidrome_offline_cache/<serverId>/`,
 * enforces the user GB cap and `StatFs` free space probe, enqueues Pin Offline and Download to
 * `Music/1337 Suite` jobs via [RemoteTransferQueue] (`3` concurrent slots), and publishes cache &
 * library counts to [ServiceQuotaMonitor].
 */
class NavidromeOfflineCacheManager(
    private val context: Context,
    private val navidromeDao: NavidromeDao,
    private val musicLibraryDao: MusicLibraryDao,
    private val settingsPreferences: AppSettingsPreferences,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val localSpaceProbe: LocalDiskSpaceProbe,
    private val remoteTransferQueueProvider: () -> RemoteTransferQueue,
    private val serverId: String = NavidromeProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val appContext = context.applicationContext

    val cacheRootDir: File
        get() = File(appContext.filesDir, "navidrome_offline_cache/$serverId").apply { mkdirs() }

    fun observePinnedTracks() = navidromeDao.observePinnedTracks(serverId)

    suspend fun getCacheStats(): NavidromeCacheStats = withContext(Dispatchers.IO) {
        val used = navidromeDao.sumPinnedBytes(serverId).coerceAtLeast(0L)
        val count = navidromeDao.countPinnedTracks(serverId)
        val capGb = settingsPreferences.awaitLoadedSettings().navidromeOfflineCacheCapGb.coerceIn(1, 100)
        NavidromeCacheStats(
            usedBytes = used,
            capBytes = capGb * NavidromeCacheStats.GIB_BYTES,
            pinnedTrackCount = count
        )
    }

    suspend fun resolvePinnedFile(targetServerId: String, songId: String): File? =
        withContext(Dispatchers.IO) {
            val row = navidromeDao.getPinnedTrack(targetServerId, songId) ?: return@withContext null
            val file = File(row.localFilePath)
            if (file.isFile && file.length() > 0L) {
                runCatching { navidromeDao.touchPinnedTrack(targetServerId, songId, clockMs()) }
                file
            } else {
                // Clean stale database row if file disappeared externally.
                runCatching { navidromeDao.deletePinnedTrack(targetServerId, songId) }
                null
            }
        }

    fun targetFileFor(songId: String, format: String): File {
        val hash = Hashing.sha256Hex(songId, 16)
        val ext = format.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "audio" }
        return File(cacheRootDir, "$hash.$ext")
    }

    suspend fun enqueuePinOffline(tracks: List<MusicTrackEntity>): Int = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext 0
        val queue = remoteTransferQueueProvider()
        var queued = 0
        for (track in tracks) {
            val (srv, songId) = NavidromeUriCodec.parseTrackUri(track.trackUri) ?: continue
            if (srv != serverId) continue
            val existing = navidromeDao.getPinnedTrack(srv, songId)
            if (existing != null && File(existing.localFilePath).isFile) continue
            val title = appContext.getString(R.string.navidrome_transfer_pin_title, track.title)
            val remotePath = "$MODE_PIN_PREFIX$srv/$songId"
            val outcome = queue.enqueueTransfer(
                RemoteTransferRequest(
                    serviceId = RemoteServiceId.NAVIDROME,
                    direction = RemoteTransferDirection.DOWNLOAD,
                    title = title,
                    localUriOrPath = cacheRootDir.absolutePath,
                    remotePath = remotePath,
                    mimeType = track.mimeType.ifBlank { "audio/*" },
                    totalBytes = track.sizeBytes.coerceAtLeast(0L)
                )
            )
            if (outcome is TransferEnqueueOutcome.Enqueued) {
                queued++
            }
        }
        queued
    }

    suspend fun enqueueDownloadToMusicSuite(tracks: List<MusicTrackEntity>): Int =
        withContext(Dispatchers.IO) {
            if (tracks.isEmpty()) return@withContext 0
            val queue = remoteTransferQueueProvider()
            var queued = 0
            for (track in tracks) {
                val (srv, songId) = NavidromeUriCodec.parseTrackUri(track.trackUri) ?: continue
                if (srv != serverId) continue
                val ext = track.format.lowercase(Locale.US).ifBlank {
                    ExplorerPathUtils.guessMimeType(track.title, false).substringAfterLast('/', "mp3")
                }
                val safeStem = ExplorerPathUtils.validateSingleName(track.title.ifBlank { songId })
                val fileName = if (safeStem.endsWith(".$ext", true)) safeStem else "$safeStem.$ext"
                val title = appContext.getString(R.string.navidrome_transfer_download_title, track.title)
                val remotePath = "$MODE_EXPORT_PREFIX$srv/$songId/$fileName"
                val outcome = queue.enqueueTransfer(
                    RemoteTransferRequest(
                        serviceId = RemoteServiceId.NAVIDROME,
                        direction = RemoteTransferDirection.DOWNLOAD,
                        title = title,
                        localUriOrPath = appContext.cacheDir.absolutePath,
                        remotePath = remotePath,
                        mimeType = track.mimeType.ifBlank { "audio/*" },
                        totalBytes = track.sizeBytes.coerceAtLeast(0L)
                    )
                )
                if (outcome is TransferEnqueueOutcome.Enqueued) {
                    queued++
                }
            }
            queued
        }

    suspend fun commitPinnedFile(
        songId: String,
        track: MusicTrackEntity?,
        tempFile: File,
        fallbackMime: String
    ): File = withContext(Dispatchers.IO) {
        val stats = getCacheStats()
        val incomingSize = tempFile.length().coerceAtLeast(0L)
        val existingRow = navidromeDao.getPinnedTrack(serverId, songId)
        val existingSize = existingRow?.sizeBytes ?: 0L
        val projectedBytes = (stats.usedBytes - existingSize).coerceAtLeast(0L) + incomingSize
        if (projectedBytes > stats.capBytes) {
            runCatching { tempFile.delete() }
            throw NavidromeCacheCapExceededException(
                usedFormatted = ServiceQuotaMonitor.formatBytes(stats.usedBytes),
                capFormatted = ServiceQuotaMonitor.formatBytes(stats.capBytes)
            )
        }
        val availableDisk = runCatching { localSpaceProbe.availableBytes(cacheRootDir.absolutePath) }.getOrNull() ?: Long.MAX_VALUE
        if (availableDisk < incomingSize + (32L * 1024L * 1024L)) {
            runCatching { tempFile.delete() }
            throw IOException("Insufficient space left on device storage for offline pin.")
        }

        val ext = track?.format?.takeIf { it.isNotBlank() }
            ?: fallbackMime.substringAfterLast('/', "audio")
        val target = targetFileFor(songId, ext)
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!tempFile.renameTo(target)) {
            tempFile.inputStream().use { input ->
                FileOutputStream(target).use { out -> input.copyTo(out) }
            }
            tempFile.delete()
        }
        val now = clockMs()
        navidromeDao.upsertPinnedTrack(
            NavidromePinnedTrackEntity(
                serverId = serverId,
                songId = songId,
                trackUri = track?.trackUri ?: NavidromeUriCodec.buildTrackUri(serverId, songId),
                title = track?.title ?: songId,
                artist = track?.artist.orEmpty(),
                album = track?.album.orEmpty(),
                localFilePath = target.absolutePath,
                mimeType = track?.mimeType?.ifBlank { fallbackMime } ?: fallbackMime,
                format = ext.uppercase(Locale.US),
                sizeBytes = target.length(),
                pinnedAtMs = now,
                lastAccessedAtMs = now
            )
        )
        publishQuotaToMonitor()
        target
    }

    suspend fun unpinTrack(targetServerId: String, songId: String) = withContext(Dispatchers.IO) {
        val row = navidromeDao.getPinnedTrack(targetServerId, songId)
        if (row != null) {
            runCatching { File(row.localFilePath).delete() }
            navidromeDao.deletePinnedTrack(targetServerId, songId)
            publishQuotaToMonitor()
        }
    }

    suspend fun clearPinnedCache(targetServerId: String = serverId) = withContext(Dispatchers.IO) {
        val rows = navidromeDao.getAllPinnedTracks(targetServerId)
        rows.forEach { row -> runCatching { File(row.localFilePath).delete() } }
        val dir = File(appContext.filesDir, "navidrome_offline_cache/$targetServerId")
        runCatching { dir.deleteRecursively() }
        navidromeDao.clearPinnedForServer(targetServerId)
        publishQuotaToMonitor()
    }

    suspend fun publishQuotaToMonitor() = withContext(Dispatchers.IO) {
        val sourceType = NavidromeUriCodec.sourceTypeFor(serverId)
        val stats = getCacheStats()
        val artists = musicLibraryDao.countDistinctArtistsBySource(sourceType)
        val albums = musicLibraryDao.countDistinctAlbumsBySource(sourceType)
        val tracks = musicLibraryDao.countTracksBySource(sourceType)
        val available = (stats.capBytes - stats.usedBytes).coerceAtLeast(0L)
        val note = appContext.getString(
            R.string.navidrome_quota_note_counts,
            artists,
            albums,
            tracks,
            stats.pinnedTrackCount
        )
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.NAVIDROME,
            usedBytes = stats.usedBytes,
            totalBytes = stats.capBytes,
            availableBytes = available,
            note = note
        )
    }

    companion object {
        const val MODE_PIN_PREFIX = "navidrome_pin:"
        const val MODE_EXPORT_PREFIX = "navidrome_export:"
    }
}

/**
 * [RemoteTransferExecutor] handling both managed **Pin Offline** cache writes and permanent
 * **Download to `Music/1337 Suite`** exports via [ExportDestinationManager], halting immediately
 * (non-retryable) if Subsonic Error `40`/`44` trips the lockout circuit breaker.
 */
class NavidromeTransferExecutor(
    private val apiClient: NavidromeApiClient,
    private val offlineCacheManager: NavidromeOfflineCacheManager,
    private val musicLibraryDao: MusicLibraryDao,
    private val exportDestinationManager: ExportDestinationManager,
    private val tempRootDir: File
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        if (task.directionEnum != RemoteTransferDirection.DOWNLOAD) {
            return RemoteTransferExecutionResult.Failed(
                errorMessage = "Navidrome supports downloads and offline pinning only.",
                isRetryable = false
            )
        }
        val rawPath = task.remotePath
        val isPin = rawPath.startsWith(NavidromeOfflineCacheManager.MODE_PIN_PREFIX)
        val isExport = rawPath.startsWith(NavidromeOfflineCacheManager.MODE_EXPORT_PREFIX)
        if (!isPin && !isExport) {
            return RemoteTransferExecutionResult.Failed(
                errorMessage = "Unrecognized Navidrome transfer path.",
                isRetryable = false
            )
        }
        val trimmed = rawPath
            .removePrefix(NavidromeOfflineCacheManager.MODE_PIN_PREFIX)
            .removePrefix(NavidromeOfflineCacheManager.MODE_EXPORT_PREFIX)
        val parts = trimmed.split('/')
        if (parts.size < 2) {
            return RemoteTransferExecutionResult.Failed(
                errorMessage = "Missing Navidrome track identifier.",
                isRetryable = false
            )
        }
        val serverId = parts[0]
        val songId = parts[1]
        val exportFileName = if (isExport && parts.size >= 3) {
            parts.subList(2, parts.size).joinToString("_")
        } else {
            task.title
        }

        val trackUri = NavidromeUriCodec.buildTrackUri(serverId, songId)
        val track = runCatching { musicLibraryDao.getTrackByUri(trackUri) }.getOrNull()
        val tmpDir = File(tempRootDir, "navidrome_transfer_tmp").apply { mkdirs() }
        val partFile = File(tmpDir, "${task.id}.part")
        var bytesSoFar = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L

        return try {
            val (writtenDelta, tierState) = FileOutputStream(partFile, bytesSoFar > 0L).use { out ->
                apiClient.downloadSongStream(
                    songId = songId,
                    output = out,
                    offsetBytes = bytesSoFar,
                    isCancelled = isStopped,
                    onProgress = { written, _ ->
                        bytesSoFar = written
                        onCheckpoint(written, null, 0L)
                    }
                )
            }
            if (isStopped()) {
                return RemoteTransferExecutionResult.Checkpointed(
                    bytesTransferred = partFile.length(),
                    detail = "Paused"
                )
            }
            val finalSize = partFile.length().coerceAtLeast(writtenDelta)
            val outputUriStr = if (isPin) {
                val savedFile = offlineCacheManager.commitPinnedFile(
                    songId = songId,
                    track = track,
                    tempFile = partFile,
                    fallbackMime = task.mimeType.ifBlank { "audio/*" }
                )
                "file://${savedFile.absolutePath}"
            } else {
                val ext = exportFileName.substringAfterLast('.', track?.format?.lowercase(Locale.US) ?: "mp3")
                val safeName = ExplorerPathUtils.validateSingleName(exportFileName.ifBlank { "$songId.$ext" })
                val exportedUri = exportDestinationManager.exportFile(
                    sourceFile = partFile,
                    extension = ext,
                    mimeType = task.mimeType.ifBlank { "audio/*" },
                    filenameContext = ExportFilenameContext(originalName = safeName),
                    useDirectDisplayName = safeName,
                    notifyCompletionHooks = false,
                    recordInTransferRegistry = false
                )
                runCatching { partFile.delete() }
                exportedUri.toString()
            }
            RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = finalSize,
                outputUriString = outputUriStr,
                tierLabel = tierState.label
            )
        } catch (ce: CancellationException) {
            RemoteTransferExecutionResult.Checkpointed(
                bytesTransferred = bytesSoFar,
                detail = "Paused"
            )
        } catch (paused: NavidromeAuthPausedException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = paused.message,
                isRetryable = false
            )
        } catch (sub: SubsonicApiException) {
            val isLockout = sub.errorCode == 40 || sub.errorCode == 44
            RemoteTransferExecutionResult.Failed(
                errorMessage = sub.message ?: "Subsonic error ${sub.errorCode}",
                isRetryable = !isLockout && sub.errorCode != 70
            )
        } catch (cap: NavidromeCacheCapExceededException) {
            runCatching { partFile.delete() }
            RemoteTransferExecutionResult.Failed(
                errorMessage = cap.message,
                isRetryable = false
            )
        } catch (http: NavidromeHttpException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = http.message,
                isRetryable = http.isRetryable,
                httpStatusCode = http.statusCode,
                retryAfterSeconds = http.retryAfterSeconds
            )
        } catch (io: IOException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = io.message ?: "Navidrome download I/O error",
                isRetryable = true
            )
        }
    }
}
