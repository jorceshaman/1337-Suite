package com.danielsapps.suite1337.core.remote.jellyfin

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
import com.danielsapps.suite1337.data.local.JellyfinDao
import com.danielsapps.suite1337.data.local.JellyfinPinnedItemEntity
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

data class JellyfinCacheStats(
    val usedBytes: Long = 0L,
    val capBytes: Long = 10L * GIB_BYTES,
    val pinnedCount: Int = 0
) {
    companion object {
        const val GIB_BYTES = 1024L * 1024L * 1024L
    }
}

/**
 * Manages offline-pinned Jellyfin/Emby videos + external subtitle sidecars inside
 * `filesDir/jellyfin_offline_cache/<serverId>/`, enforces `jellyfinOfflineCacheCapGb` and disk
 * headroom via [LocalDiskSpaceProbe], enqueues jobs through [RemoteTransferQueue], and publishes
 * Used-vs-Available gauges into [ServiceQuotaMonitor].
 */
class JellyfinOfflineDownloadManager(
    private val context: Context,
    private val jellyfinDao: JellyfinDao,
    private val settingsPreferences: AppSettingsPreferences,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val localSpaceProbe: LocalDiskSpaceProbe,
    private val remoteTransferQueueProvider: () -> RemoteTransferQueue,
    private val serverId: String = JellyfinProtocol.DEFAULT_SERVER_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val appContext = context.applicationContext

    val cacheRootDir: File
        get() = File(appContext.filesDir, "jellyfin_offline_cache/$serverId").apply { mkdirs() }

    fun observePinnedItems() = jellyfinDao.observePinnedItems(serverId)

    suspend fun getCacheStats(): JellyfinCacheStats = withContext(Dispatchers.IO) {
        val used = jellyfinDao.sumPinnedBytes(serverId).coerceAtLeast(0L)
        val count = jellyfinDao.countPinnedItems(serverId)
        val capGb = settingsPreferences.awaitLoadedSettings().jellyfinOfflineCacheCapGb.coerceIn(1, 200)
        JellyfinCacheStats(
            usedBytes = used,
            capBytes = capGb * JellyfinCacheStats.GIB_BYTES,
            pinnedCount = count
        )
    }

    suspend fun resolvePinnedEntry(targetServerId: String, itemId: String): JellyfinPinnedItemEntity? =
        withContext(Dispatchers.IO) {
            val row = jellyfinDao.getPinnedItem(targetServerId, itemId) ?: return@withContext null
            val file = File(row.localFilePath)
            if (file.isFile && file.length() > 0L) {
                runCatching { jellyfinDao.touchPinnedItem(targetServerId, itemId, clockMs()) }
                row
            } else {
                runCatching { jellyfinDao.deletePinnedItem(targetServerId, itemId) }
                null
            }
        }

    fun targetFileFor(itemId: String, container: String): File {
        val hash = Hashing.sha256Hex(itemId, 12)
        val ext = container.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "").ifBlank { "mp4" }
        return File(cacheRootDir, "$hash.$ext")
    }

    suspend fun enqueuePinOffline(item: JellyfinMediaItem): Boolean = withContext(Dispatchers.IO) {
        val existing = jellyfinDao.getPinnedItem(serverId, item.id)
        if (existing != null && File(existing.localFilePath).isFile) return@withContext false
        val ms = item.mediaSources.firstOrNull()
        val ext = ms?.container?.lowercase(Locale.US)?.ifBlank { "mp4" } ?: "mp4"
        val msId = ms?.id ?: item.id
        val title = appContext.getString(R.string.jellyfin_transfer_pin_title, item.name)
        val remotePath = "$MODE_PIN_PREFIX$serverId/${JellyfinProtocol.urlEncode(item.id)}/${JellyfinProtocol.urlEncode(msId)}/$ext"
        val outcome = remoteTransferQueueProvider().enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.JELLYFIN,
                direction = RemoteTransferDirection.DOWNLOAD,
                title = title,
                localUriOrPath = cacheRootDir.absolutePath,
                remotePath = remotePath,
                mimeType = ExplorerPathUtils.guessMimeType("video.$ext", false),
                totalBytes = ms?.sizeBytes?.coerceAtLeast(0L) ?: 0L
            )
        )
        outcome is TransferEnqueueOutcome.Enqueued
    }

    suspend fun enqueueDownloadToGallery(item: JellyfinMediaItem): Boolean = withContext(Dispatchers.IO) {
        val ms = item.mediaSources.firstOrNull()
        val ext = ms?.container?.lowercase(Locale.US)?.ifBlank { "mp4" } ?: "mp4"
        val msId = ms?.id ?: item.id
        val safeStem = ExplorerPathUtils.validateSingleName(item.name.ifBlank { item.id })
        val fileName = if (safeStem.endsWith(".$ext", ignoreCase = true)) safeStem else "$safeStem.$ext"
        val title = appContext.getString(R.string.jellyfin_transfer_export_title, item.name)
        val remotePath = "$MODE_EXPORT_PREFIX$serverId/${JellyfinProtocol.urlEncode(item.id)}/${JellyfinProtocol.urlEncode(msId)}/${JellyfinProtocol.urlEncode(fileName)}"
        val outcome = remoteTransferQueueProvider().enqueueTransfer(
            RemoteTransferRequest(
                serviceId = RemoteServiceId.JELLYFIN,
                direction = RemoteTransferDirection.DOWNLOAD,
                title = title,
                localUriOrPath = appContext.cacheDir.absolutePath,
                remotePath = remotePath,
                mimeType = ExplorerPathUtils.guessMimeType(fileName, false),
                totalBytes = ms?.sizeBytes?.coerceAtLeast(0L) ?: 0L
            )
        )
        outcome is TransferEnqueueOutcome.Enqueued
    }

    suspend fun commitPinnedFile(
        item: JellyfinMediaItem,
        mediaSourceId: String,
        container: String,
        tempFile: File,
        subtitleEntries: List<Pair<String, File>> = emptyList()
    ): File = withContext(Dispatchers.IO) {
        val stats = getCacheStats()
        val incomingSize = tempFile.length().coerceAtLeast(0L)
        val existingSize = jellyfinDao.getPinnedItem(serverId, item.id)?.sizeBytes ?: 0L
        val projectedBytes = (stats.usedBytes - existingSize).coerceAtLeast(0L) + incomingSize
        if (projectedBytes > stats.capBytes) {
            runCatching { tempFile.delete() }
            subtitleEntries.forEach { runCatching { it.second.delete() } }
            throw JellyfinCacheCapExceededException(
                usedFormatted = ServiceQuotaMonitor.formatBytes(stats.usedBytes),
                capFormatted = ServiceQuotaMonitor.formatBytes(stats.capBytes)
            )
        }
        val availableDisk = runCatching { localSpaceProbe.availableBytes(cacheRootDir.absolutePath) }.getOrNull() ?: Long.MAX_VALUE
        if (availableDisk < incomingSize + (64L * 1024L * 1024L)) {
            runCatching { tempFile.delete() }
            subtitleEntries.forEach { runCatching { it.second.delete() } }
            throw IOException("Insufficient space left on device storage for offline video.")
        }

        val target = targetFileFor(item.id, container)
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!tempFile.renameTo(target)) {
            tempFile.inputStream().use { input ->
                FileOutputStream(target).use { out -> input.copyTo(out) }
            }
            tempFile.delete()
        }
        val serializedSubs = serializeSubtitleFiles(subtitleEntries)
        val now = clockMs()
        jellyfinDao.upsertPinnedItem(
            JellyfinPinnedItemEntity(
                serverId = serverId,
                itemId = item.id,
                mediaSourceId = mediaSourceId,
                title = item.name,
                seriesName = item.seriesName,
                seasonNumber = item.seasonNumber,
                episodeNumber = item.episodeNumber,
                itemType = item.type,
                overview = item.overview,
                localFilePath = target.absolutePath,
                subtitlePathsSerialized = serializedSubs,
                mimeType = ExplorerPathUtils.guessMimeType("video.$container", false),
                container = container.uppercase(Locale.US),
                sizeBytes = target.length() + subtitleEntries.sumOf { it.second.length().coerceAtLeast(0L) },
                durationTicks = item.runTimeTicks,
                resumePositionTicks = item.playbackPositionTicks,
                isPlayed = item.isPlayed,
                imageTag = item.posterImageTag,
                pinnedAtMs = now,
                lastAccessedAtMs = now
            )
        )
        publishQuotaToMonitor()
        target
    }

    suspend fun unpinItem(itemId: String) = withContext(Dispatchers.IO) {
        val row = jellyfinDao.getPinnedItem(serverId, itemId) ?: return@withContext
        runCatching { File(row.localFilePath).delete() }
        parseSubtitleFiles(row.subtitlePathsSerialized).forEach { runCatching { it.second.delete() } }
        jellyfinDao.deletePinnedItem(serverId, itemId)
        publishQuotaToMonitor()
    }

    suspend fun clearPinnedCache() = withContext(Dispatchers.IO) {
        val all = jellyfinDao.getAllPinnedItems(serverId)
        all.forEach { row ->
            runCatching { File(row.localFilePath).delete() }
            parseSubtitleFiles(row.subtitlePathsSerialized).forEach { runCatching { it.second.delete() } }
        }
        runCatching { cacheRootDir.deleteRecursively() }
        jellyfinDao.clearPinnedForServer(serverId)
        publishQuotaToMonitor()
    }

    suspend fun publishQuotaToMonitor() = withContext(Dispatchers.IO) {
        val stats = getCacheStats()
        val available = (stats.capBytes - stats.usedBytes).coerceAtLeast(0L)
        val note = appContext.getString(R.string.jellyfin_quota_note_counts, stats.pinnedCount)
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = RemoteServiceId.JELLYFIN,
            usedBytes = stats.usedBytes,
            totalBytes = stats.capBytes,
            availableBytes = available,
            note = note
        )
    }

    fun serializeSubtitleFiles(entries: List<Pair<String, File>>): String =
        entries.joinToString("\n") { (label, file) ->
            "${label.replace('\t', ' ').replace('\n', ' ')}\t${file.absolutePath}"
        }

    fun parseSubtitleFiles(serialized: String): List<Pair<String, File>> {
        if (serialized.isBlank()) return emptyList()
        return serialized.lineSequence().mapNotNull { line ->
            val sep = line.indexOf('\t')
            if (sep <= 0) return@mapNotNull null
            val label = line.substring(0, sep)
            val file = File(line.substring(sep + 1))
            if (file.isFile && file.length() > 0L) label to file else null
        }.toList()
    }

    companion object {
        const val MODE_PIN_PREFIX = "pin://"
        const val MODE_EXPORT_PREFIX = "export://"
    }
}

/**
 * [RemoteTransferExecutor] backing Jellyfin offline pin and **Save to DCIM/1337 Suite** downloads
 * inside [RemoteTransferQueue] with resumable `Range` checkpoints.
 */
class JellyfinTransferExecutor(
    private val apiClient: JellyfinApiClient,
    private val offlineDownloadManager: JellyfinOfflineDownloadManager,
    private val exportDestinationManager: ExportDestinationManager,
    private val tempRootDir: File
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        val isPin = task.remotePath.startsWith(JellyfinOfflineDownloadManager.MODE_PIN_PREFIX)
        val rawBody = if (isPin) {
            task.remotePath.removePrefix(JellyfinOfflineDownloadManager.MODE_PIN_PREFIX)
        } else {
            task.remotePath.removePrefix(JellyfinOfflineDownloadManager.MODE_EXPORT_PREFIX)
        }
        val parts = rawBody.split('/')
        if (parts.size < 4) {
            return RemoteTransferExecutionResult.Failed(
                errorMessage = "Invalid Jellyfin transfer descriptor.",
                isRetryable = false
            )
        }
        val itemId = JellyfinProtocol.urlDecode(parts[1])
        val mediaSourceId = JellyfinProtocol.urlDecode(parts[2])
        val extOrFileName = JellyfinProtocol.urlDecode(parts[3])
        val ext = if (isPin) extOrFileName else extOrFileName.substringAfterLast('.', "mp4")

        val tmpDir = File(tempRootDir, "jellyfin_transfer_tmp").apply { mkdirs() }
        val partFile = File(tmpDir, "${task.id}.part")
        val offset = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L

        return try {
            val written = FileOutputStream(partFile, offset > 0L).use { output ->
                apiClient.downloadDirectStream(
                    itemId = itemId,
                    mediaSourceId = mediaSourceId,
                    container = ext,
                    output = output,
                    offsetBytes = offset,
                    isCancelled = isStopped,
                    onProgress = { bytes, _ -> onCheckpoint(bytes, null, 0L) }
                )
            }
            if (isStopped()) {
                return RemoteTransferExecutionResult.Checkpointed(
                    bytesTransferred = written,
                    detail = "Checkpointed"
                )
            }
            if (isPin) {
                val itemDetails = runCatching { apiClient.getItemDetails(itemId) }.getOrNull()
                    ?: JellyfinMediaItem(id = itemId, name = task.title, type = "Movie")
                val target = apiClient.resolveTarget()
                val subtitleFiles = mutableListOf<Pair<String, File>>()
                val ms = itemDetails.mediaSources.firstOrNull { it.id == mediaSourceId }
                    ?: itemDetails.mediaSources.firstOrNull()
                if (ms != null) {
                    val extSubs = JellyfinPlaybackSelector.resolveExternalSubtitles(target.baseUrl, itemId, ms)
                    extSubs.forEach { sub ->
                        runCatching {
                            val bytes = apiClient.downloadSubtitleBytes(sub.url)
                            val subFile = File(
                                offlineDownloadManager.cacheRootDir,
                                "${itemId.take(10)}_sub_${sub.streamIndex}.${sub.extension}"
                            )
                            subFile.writeBytes(bytes)
                            subtitleFiles += sub.label to subFile
                        }
                    }
                }
                val committed = offlineDownloadManager.commitPinnedFile(
                    item = itemDetails,
                    mediaSourceId = mediaSourceId,
                    container = ext,
                    tempFile = partFile,
                    subtitleEntries = subtitleFiles
                )
                RemoteTransferExecutionResult.Succeeded(
                    bytesTransferred = committed.length(),
                    outputUriString = committed.toURI().toString(),
                    tierLabel = "Pinned offline"
                )
            } else {
                val exportedUri = exportDestinationManager.exportFile(
                    sourceFile = partFile,
                    extension = ext,
                    mimeType = task.mimeType.ifBlank { "video/mp4" },
                    filenameContext = ExportFilenameContext(originalName = extOrFileName),
                    useDirectDisplayName = extOrFileName,
                    recordInTransferRegistry = false
                )
                runCatching { partFile.delete() }
                RemoteTransferExecutionResult.Succeeded(
                    bytesTransferred = written,
                    outputUriString = exportedUri.toString(),
                    tierLabel = "Saved to DCIM/1337 Suite"
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (cap: JellyfinCacheCapExceededException) {
            runCatching { partFile.delete() }
            RemoteTransferExecutionResult.Failed(errorMessage = cap.message ?: "Offline cache full", isRetryable = false)
        } catch (t: Throwable) {
            val retryable = t !is JellyfinHttpException || t.statusCode >= 500 || t.statusCode == 429
            RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: "Jellyfin download failed",
                isRetryable = retryable
            )
        }
    }
}
