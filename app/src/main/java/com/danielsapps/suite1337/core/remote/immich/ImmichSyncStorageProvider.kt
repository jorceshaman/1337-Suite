package com.danielsapps.suite1337.core.remote.immich

import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.audiobookshelf.AudiobookshelfTransferExecutor
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpException
import com.danielsapps.suite1337.core.remote.jellyfin.JellyfinTransferExecutor
import com.danielsapps.suite1337.core.remote.navidrome.NavidromeTransferExecutor
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudQuotaExceededException
import com.danielsapps.suite1337.core.remote.provider.SyncChangeRecord
import com.danielsapps.suite1337.core.remote.provider.SyncChangeType
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutionResult
import com.danielsapps.suite1337.core.remote.transfer.RemoteTransferExecutor
import com.danielsapps.suite1337.core.storage.ExportDestinationManager
import com.danielsapps.suite1337.core.storage.ExportFilenameContext
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.data.local.RemoteTransferDirection
import com.danielsapps.suite1337.data.local.RemoteTransferEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale

/**
 * [SyncStorageProvider] implementation exposing a 2-tier Immich library to unified remote
 * workflows and `FolderSyncEngine`, supporting timeline/album listing, SHA-1 deduplicated uploads,
 * Range-resumable downloads, album folder creation, and live quota publication.
 */
class ImmichSyncStorageProvider(
    private val apiClient: ImmichApiClient
) : SyncStorageProvider {

    override val providerId: String = PROVIDER_ID
    override val displayName: String = "Immich Server"
    override val remoteServiceId: RemoteServiceId = RemoteServiceId.IMMICH

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage {
        val sinceMs = parseTimestampCursor(request.cursorOrChangeToken)
        if (sinceMs != null) {
            val page = request.pageToken?.toIntOrNull()?.coerceAtLeast(1) ?: 1
            val assets = apiClient.searchAssets(
                ImmichSearchFilter(
                    page = page,
                    pageSize = request.pageSize.coerceIn(1, 200)
                )
            )
            val maxObserved = assets.maxOfOrNull { maxOf(it.modifiedAtMs, it.createdAtMs) } ?: sinceMs
            val changed = assets.filter { maxOf(it.modifiedAtMs, it.createdAtMs) > sinceMs }
            val items = changed.map { toSyncItem(it, parentPath = "/") }
            val nextPage = if (assets.size >= request.pageSize.coerceIn(1, 200)) (page + 1).toString() else null
            return SyncListingPage(
                items = items,
                changes = items.map { item ->
                    SyncChangeRecord(
                        changeType = SyncChangeType.UPSERT,
                        remoteId = item.remoteId,
                        path = item.path,
                        item = item,
                        changedAtMs = item.lastModifiedMs
                    )
                },
                nextPageToken = nextPage,
                nextChangeToken = "ts:${maxOf(sinceMs, maxObserved)}",
                isDeltaResult = true
            )
        }

        val normPath = normalizeSyncPath(request.parentPathOrId)
        if (normPath.equals(ALBUMS_ROOT_PATH, ignoreCase = true)) {
            val albums = apiClient.listAlbums()
            val albumItems = albums.map(::toSyncAlbumItem)
            return SyncListingPage(items = albumItems)
        }

        if (normPath.startsWith("$ALBUMS_ROOT_PATH/", ignoreCase = true)) {
            val albumKey = normPath.substring(ALBUMS_ROOT_PATH.length + 1).trim('/')
            val album = resolveAlbumByKey(albumKey)
                ?: throw IOException("Immich album not found: $albumKey")
            val (_, assets) = apiClient.getAlbumAssets(album.id)
            val albumPath = "$ALBUMS_ROOT_PATH/${album.albumName}"
            return SyncListingPage(
                items = assets.map { toSyncItem(it, parentPath = albumPath) }
            )
        }

        val page = request.pageToken?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val pageSize = request.pageSize.coerceIn(1, 200)
        val assets = apiClient.searchAssets(ImmichSearchFilter(page = page, pageSize = pageSize))
        val items = buildList {
            if (page == 1) {
                add(
                    SyncRemoteItem(
                        providerId = providerId,
                        remoteId = ALBUMS_ROOT_PATH,
                        path = ALBUMS_ROOT_PATH,
                        name = "Albums",
                        kind = SyncItemKind.FOLDER,
                        mimeType = "inode/directory",
                        parentIdOrPath = "/"
                    )
                )
            }
            assets.forEach { add(toSyncItem(it, parentPath = "/")) }
        }
        val maxObserved = assets.maxOfOrNull { maxOf(it.modifiedAtMs, it.createdAtMs) } ?: 0L
        val nextPage = if (assets.size >= pageSize) (page + 1).toString() else null
        return SyncListingPage(
            items = items,
            nextPageToken = nextPage,
            nextChangeToken = "ts:$maxObserved",
            isDeltaResult = false
        )
    }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? {
        val norm = normalizeSyncPath(remotePathOrId)
        if (norm == "/" || norm.equals(ALBUMS_ROOT_PATH, ignoreCase = true)) {
            return SyncRemoteItem(
                providerId = providerId,
                remoteId = norm,
                path = norm,
                name = if (norm == "/") "Immich Library" else "Albums",
                kind = SyncItemKind.FOLDER,
                mimeType = "inode/directory"
            )
        }
        if (norm.startsWith("$ALBUMS_ROOT_PATH/", ignoreCase = true) && norm.count { it == '/' } == 2) {
            val key = norm.substringAfter("$ALBUMS_ROOT_PATH/").trim('/')
            return resolveAlbumByKey(key)?.let(::toSyncAlbumItem)
        }

        val candidateId = extractAssetIdCandidate(remotePathOrId)
        apiClient.getAssetDetails(candidateId)?.let { asset ->
            return toSyncItem(asset, parentPath = "/")
        }
        val byName = apiClient.searchAssets(ImmichSearchFilter(query = candidateId, pageSize = 25))
            .firstOrNull { it.originalFileName.equals(candidateId, ignoreCase = true) || it.id == candidateId }
        return byName?.let { toSyncItem(it, parentPath = "/") }
    }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long {
        val candidate = extractAssetIdCandidate(remotePathOrId)
        val asset = apiClient.getAssetDetails(candidate)
            ?: statRemote(remotePathOrId)?.takeIf { it.isFile }?.let {
                apiClient.getAssetDetails(it.remoteId)
            }
        val assetId = asset?.id ?: candidate
        val expectedBytes = asset?.fileSizeBytes ?: -1L
        return apiClient.downloadOriginalStream(
            assetId = assetId,
            output = output,
            offsetBytes = offsetBytes,
            expectedTotalBytes = expectedBytes,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult {
        val cleanName = ExplorerPathUtils.validateSingleName(metadata.fileName)
        val deviceAssetId = metadata.deviceAssetId?.takeIf { it.isNotBlank() }
            ?: "${cleanName}_${metadata.totalBytes}_${metadata.lastModifiedMs}"
        val targetAlbumName = extractTargetAlbumName(metadata.targetParentPathOrId)

        if (!metadata.sha1Hex.isNullOrBlank()) {
            val dupCheck = apiClient.checkBulkDuplicates(
                listOf(ImmichBulkCheckItem(localId = deviceAssetId, sha1Hex = metadata.sha1Hex))
            ).firstOrNull()
            if (dupCheck?.isDuplicate == true && !dupCheck.existingAssetId.isNullOrBlank()) {
                if (targetAlbumName != null) {
                    val album = apiClient.findOrCreateAlbumByName(targetAlbumName)
                    apiClient.addAssetsToAlbum(album.id, listOf(dupCheck.existingAssetId))
                }
                val existingAsset = apiClient.getAssetDetails(dupCheck.existingAssetId)
                val item = existingAsset?.let {
                    toSyncItem(it, parentPath = targetAlbumName?.let { a -> "$ALBUMS_ROOT_PATH/$a" } ?: "/")
                } ?: SyncRemoteItem(
                    providerId = providerId,
                    remoteId = dupCheck.existingAssetId,
                    path = "/$cleanName",
                    name = cleanName,
                    kind = SyncItemKind.FILE,
                    sizeBytes = metadata.totalBytes.coerceAtLeast(0L),
                    lastModifiedMs = metadata.lastModifiedMs,
                    createdAtMs = metadata.createdAtMs,
                    mimeType = metadata.mimeType,
                    checksumSha1 = metadata.sha1Hex
                )
                return SyncUploadResult(
                    item = item,
                    bytesUploaded = 0L,
                    wasDeduplicated = true,
                    activeTierLabel = "Deduplicated (SHA-1)"
                )
            }
        }

        val outcome = apiClient.uploadAssetStream(
            fileName = cleanName,
            mimeType = metadata.mimeType,
            fileBytes = metadata.totalBytes,
            input = input,
            deviceAssetId = deviceAssetId,
            createdAtMs = metadata.createdAtMs,
            modifiedAtMs = metadata.lastModifiedMs,
            sha1Hex = metadata.sha1Hex,
            isCancelled = isCancelled,
            onProgress = onProgress
        )

        if (targetAlbumName != null) {
            val album = apiClient.findOrCreateAlbumByName(targetAlbumName)
            apiClient.addAssetsToAlbum(album.id, listOf(outcome.assetId))
        }
        runCatching { apiClient.fetchAndPublishQuota() }

        val remoteAsset = runCatching { apiClient.getAssetDetails(outcome.assetId) }.getOrNull()
        val parentPath = targetAlbumName?.let { "$ALBUMS_ROOT_PATH/$it" } ?: "/"
        val syncItem = remoteAsset?.let { toSyncItem(it, parentPath) } ?: SyncRemoteItem(
            providerId = providerId,
            remoteId = outcome.assetId,
            path = "$parentPath/$cleanName".replace("//", "/"),
            name = cleanName,
            kind = SyncItemKind.FILE,
            sizeBytes = outcome.bytesTransferred,
            lastModifiedMs = metadata.lastModifiedMs,
            createdAtMs = metadata.createdAtMs,
            mimeType = metadata.mimeType,
            checksumSha1 = metadata.sha1Hex
        )
        return SyncUploadResult(
            item = syncItem,
            bytesUploaded = if (outcome.isDuplicate) 0L else outcome.bytesTransferred,
            wasDeduplicated = outcome.isDuplicate,
            activeTierLabel = outcome.tierState.label
        )
    }

    override suspend fun createRemoteFolder(
        parentPathOrId: String,
        folderName: String
    ): SyncRemoteItem {
        val cleanName = ExplorerPathUtils.validateSingleName(folderName)
        val album = apiClient.findOrCreateAlbumByName(cleanName)
        return toSyncAlbumItem(album)
    }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean {
        val candidate = extractAssetIdCandidate(remotePathOrId)
        val assetId = statRemote(remotePathOrId)?.takeIf { it.isFile }?.remoteId ?: candidate
        if (assetId.isBlank()) return false
        apiClient.deleteAssets(listOf(assetId), forcePermanent = permanent)
        return true
    }

    override suspend fun fetchQuota(): SyncProviderQuota {
        val stats = apiClient.fetchAndPublishQuota()
        val total = stats.userQuotaBytes ?: stats.serverDiskTotalBytes
        val used = if (stats.userQuotaBytes != null) stats.userUsedBytes else stats.serverDiskUsedBytes
        val avail = if (stats.userQuotaBytes != null && stats.userUsedBytes != null) {
            (stats.userQuotaBytes - stats.userUsedBytes).coerceAtLeast(0L)
        } else {
            stats.serverDiskAvailableBytes
        }
        return SyncProviderQuota(
            usedBytes = used,
            totalBytes = total,
            availableBytes = avail,
            note = stats.userName
        )
    }

    private suspend fun resolveAlbumByKey(key: String): ImmichAlbum? {
        val clean = key.trim()
        if (clean.isEmpty()) return null
        val albums = apiClient.listAlbums()
        return albums.firstOrNull { it.id == clean }
            ?: albums.firstOrNull { it.albumName.equals(clean, ignoreCase = true) }
    }

    private fun extractTargetAlbumName(rawParent: String): String? {
        val norm = normalizeSyncPath(rawParent).trim('/')
        if (norm.isEmpty()) return null
        val stripped = norm.removePrefix("Albums/").removePrefix("albums/").trim('/')
        if (stripped.equals("Albums", ignoreCase = true) || stripped.isEmpty()) return null
        return stripped.substringAfterLast('/').takeIf { it.isNotBlank() }
    }

    private fun extractAssetIdCandidate(rawPathOrId: String): String =
        rawPathOrId.trim()
            .removePrefix("immich://asset/")
            .trimEnd('/')
            .substringAfterLast('/')

    private fun normalizeSyncPath(raw: String): String {
        val clean = raw.trim().replace('\\', '/')
        if (clean.isEmpty() || clean == "/") return "/"
        return if (clean.startsWith("/")) clean.trimEnd('/') else "/${clean.trimEnd('/')}"
    }

    private fun parseTimestampCursor(raw: String?): Long? {
        val clean = raw?.trim().orEmpty()
        if (!clean.startsWith("ts:")) return null
        return clean.removePrefix("ts:").toLongOrNull()
    }

    private fun toSyncAlbumItem(album: ImmichAlbum): SyncRemoteItem =
        SyncRemoteItem(
            providerId = providerId,
            remoteId = album.id,
            path = "$ALBUMS_ROOT_PATH/${album.albumName}",
            name = album.albumName,
            kind = SyncItemKind.FOLDER,
            lastModifiedMs = album.updatedAtMs,
            createdAtMs = album.updatedAtMs,
            mimeType = "inode/directory",
            parentIdOrPath = ALBUMS_ROOT_PATH
        )

    private fun toSyncItem(asset: ImmichAsset, parentPath: String): SyncRemoteItem {
        val prefix = parentPath.trimEnd('/').ifEmpty { "" }
        return SyncRemoteItem(
            providerId = providerId,
            remoteId = asset.id,
            path = "$prefix/${asset.originalFileName}",
            name = asset.originalFileName,
            kind = SyncItemKind.FILE,
            sizeBytes = asset.fileSizeBytes,
            lastModifiedMs = asset.modifiedAtMs.takeIf { it > 0L } ?: asset.createdAtMs,
            createdAtMs = asset.createdAtMs,
            mimeType = asset.mimeType,
            checksumSha1 = asset.checksum,
            isFavorite = asset.isFavorite,
            isTrashed = asset.isTrashed,
            parentIdOrPath = parentPath
        )
    }

    companion object {
        const val PROVIDER_ID = "immich"
        const val ALBUMS_ROOT_PATH = "/Albums"
    }
}

/**
 * [RemoteTransferExecutor] backing queued Immich uploads, downloads, and export auto-uploads
 * inside [com.danielsapps.suite1337.core.remote.transfer.RemoteTransferQueue].
 */
class ImmichTransferExecutor(
    private val apiClient: ImmichApiClient,
    private val storage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager,
    private val downloadTempRoot: File
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        return when (task.directionEnum) {
            RemoteTransferDirection.DOWNLOAD -> executeDownload(task, isStopped, onCheckpoint)
            RemoteTransferDirection.UPLOAD,
            RemoteTransferDirection.SYNC -> executeUpload(task, isStopped, onCheckpoint)
        }
    }

    private suspend fun executeUpload(
        task: RemoteTransferEntity,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (Long, String?, Long) -> Unit
    ): RemoteTransferExecutionResult {
        val localUri = parseLocalUri(task.localUriOrPath)
        val totalBytes = task.totalBytes.takeIf { it > 0L }
            ?: storage.resolveFileSizeBytes(localUri)
            ?: -1L
        val displayName = storage.resolveDisplayName(localUri)
            .ifBlank { task.title.removePrefix("Auto-Upload: ").ifBlank { "media.bin" } }

        val sha1Hex = task.sha1Hex?.takeIf { it.isNotBlank() } ?: run {
            val stream = storage.openInputStream(localUri)
                ?: return RemoteTransferExecutionResult.Failed(
                    errorMessage = "Source file is no longer accessible: ${task.localUriOrPath}",
                    isRetryable = false
                )
            stream.use { input ->
                ImmichSha1Hasher.computeSha1Hex(input, isCancelled = isStopped).first
            }
        }

        if (isStopped()) {
            return RemoteTransferExecutionResult.Checkpointed(
                bytesTransferred = task.bytesTransferred,
                detail = "Paused before upload"
            )
        }

        val deviceAssetId = "suite1337_${sha1Hex.take(16)}_${totalBytes.coerceAtLeast(0L)}"
        val targetAlbumName = extractAlbumFolderFromRemotePath(task.remotePath)

        // Pre-flight SHA-1 deduplication check before streaming any file bytes
        val dupResult = runCatching {
            apiClient.checkBulkDuplicates(listOf(ImmichBulkCheckItem(deviceAssetId, sha1Hex)))
        }.getOrElse { err ->
            return mapExceptionToResult(err, task.bytesTransferred, isStopped)
        }.firstOrNull()

        if (dupResult?.isDuplicate == true && !dupResult.existingAssetId.isNullOrBlank()) {
            if (targetAlbumName != null) {
                runCatching {
                    val album = apiClient.findOrCreateAlbumByName(targetAlbumName)
                    apiClient.addAssetsToAlbum(album.id, listOf(dupResult.existingAssetId))
                }
            }
            return RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = 0L,
                outputUriString = "immich://asset/${dupResult.existingAssetId}",
                tierLabel = "Duplicate skipped (SHA-1)"
            )
        }

        var lastSent = 0L
        return try {
            val inputStream = storage.openInputStream(localUri)
                ?: return RemoteTransferExecutionResult.Failed(
                    errorMessage = "Unable to read local file for Immich upload.",
                    isRetryable = false
                )
            val outcome = inputStream.use { stream ->
                apiClient.uploadAssetStream(
                    fileName = displayName,
                    mimeType = task.mimeType,
                    fileBytes = totalBytes,
                    input = stream,
                    deviceAssetId = deviceAssetId,
                    createdAtMs = task.createdAtMs,
                    modifiedAtMs = task.updatedAtMs,
                    sha1Hex = sha1Hex,
                    isCancelled = isStopped,
                    onProgress = { sent, _ ->
                        lastSent = sent
                        onCheckpoint(sent, null, 0L)
                    }
                )
            }
            if (targetAlbumName != null) {
                runCatching {
                    val album = apiClient.findOrCreateAlbumByName(targetAlbumName)
                    apiClient.addAssetsToAlbum(album.id, listOf(outcome.assetId))
                }
            }
            runCatching { apiClient.fetchAndPublishQuota() }

            RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = if (outcome.isDuplicate) 0L else outcome.bytesTransferred,
                outputUriString = "immich://asset/${outcome.assetId}",
                tierLabel = if (outcome.isDuplicate) "Duplicate (Server)" else outcome.tierState.label
            )
        } catch (t: Throwable) {
            mapExceptionToResult(t, lastSent, isStopped)
        }
    }

    private suspend fun executeDownload(
        task: RemoteTransferEntity,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (Long, String?, Long) -> Unit
    ): RemoteTransferExecutionResult = withContext(Dispatchers.IO) {
        val assetId = task.remotePath.trim()
            .removePrefix("immich://asset/")
            .trim('/')
            .substringBefore('/')
        if (assetId.isBlank()) {
            return@withContext RemoteTransferExecutionResult.Failed(
                errorMessage = "Missing Immich asset ID for download.",
                isRetryable = false
            )
        }

        val details = runCatching { apiClient.getAssetDetails(assetId) }.getOrNull()
        val fileName = details?.originalFileName?.takeIf { it.isNotBlank() }
            ?: task.localUriOrPath.substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: task.title.takeIf { it.isNotBlank() }
            ?: "immich_${assetId.take(8)}.jpg"
        val mimeType = details?.mimeType?.takeIf { it.isNotBlank() } ?: task.mimeType
        val expectedBytes = details?.fileSizeBytes?.takeIf { it > 0L } ?: task.totalBytes.takeIf { it > 0L } ?: -1L

        val tmpDir = File(downloadTempRoot, "immich_transfer_tmp").apply { mkdirs() }
        val partFile = File(tmpDir, "${task.id}.part")
        var currentBytes = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L

        try {
            if (expectedBytes <= 0L || currentBytes < expectedBytes) {
                FileOutputStream(partFile, currentBytes > 0L).use { output ->
                    apiClient.downloadOriginalStream(
                        assetId = assetId,
                        output = output,
                        offsetBytes = currentBytes,
                        expectedTotalBytes = expectedBytes,
                        isCancelled = isStopped,
                        onProgress = { totalSoFar, _ ->
                            currentBytes = totalSoFar
                            onCheckpoint(totalSoFar, null, 0L)
                        }
                    )
                }
            }
            if (isStopped()) {
                return@withContext RemoteTransferExecutionResult.Checkpointed(
                    bytesTransferred = partFile.length(),
                    detail = "Download checkpointed at ${partFile.length()} bytes"
                )
            }
            val finalSize = partFile.length()
            val ext = fileName.substringAfterLast('.', "")
                .ifBlank { mimeType.substringAfter('/', "bin") }
            val exportedUri = exportDestinationManager.exportFile(
                sourceFile = partFile,
                extension = ext,
                mimeType = mimeType,
                filenameContext = ExportFilenameContext(
                    originalName = fileName,
                    tool = "immich"
                ),
                dateTakenMs = details?.createdAtMs?.takeIf { it > 0L },
                useDirectDisplayName = fileName,
                notifyCompletionHooks = false,
                recordInTransferRegistry = false
            )
            partFile.delete()
            runCatching { apiClient.fetchAndPublishQuota() }

            RemoteTransferExecutionResult.Succeeded(
                bytesTransferred = finalSize,
                outputUriString = exportedUri.toString(),
                tierLabel = "Immich Download"
            )
        } catch (t: Throwable) {
            mapExceptionToResult(t, if (partFile.exists()) partFile.length() else currentBytes, isStopped)
        }
    }

    private fun extractAlbumFolderFromRemotePath(remotePath: String): String? {
        val clean = remotePath.trim().replace('\\', '/').trim('/')
        if (!clean.contains('/')) return null
        val parent = clean.substringBeforeLast('/').trim('/')
        if (parent.isEmpty()) return null
        return parent.removePrefix("Albums/").removePrefix("albums/").substringAfterLast('/')
            .takeIf { it.isNotBlank() && !it.equals("Albums", ignoreCase = true) }
    }

    private fun parseLocalUri(raw: String): Uri {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("/")) {
            Uri.fromFile(File(trimmed))
        } else {
            Uri.parse(trimmed)
        }
    }

    private fun mapExceptionToResult(
        t: Throwable,
        bytesSoFar: Long,
        isStopped: () -> Boolean
    ): RemoteTransferExecutionResult {
        if (t is CancellationException || isStopped()) {
            return RemoteTransferExecutionResult.Checkpointed(
                bytesTransferred = bytesSoFar.coerceAtLeast(0L),
                detail = "Paused by WorkManager"
            )
        }
        return when (t) {
            is ImmichHttpException -> RemoteTransferExecutionResult.Failed(
                errorMessage = t.message,
                isRetryable = t.isRetryable,
                httpStatusCode = t.statusCode,
                retryAfterSeconds = t.retryAfterSeconds
            )
            is ImmichUnreachableException,
            is ImmichDeferredForTier1Exception -> RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: "Immich server unreachable",
                isRetryable = true
            )
            is ImmichNotConfiguredException -> RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: "Immich not configured",
                isRetryable = false
            )
            is IOException -> RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: "Network I/O error",
                isRetryable = true
            )
            else -> RemoteTransferExecutionResult.Failed(
                errorMessage = t.message ?: t.javaClass.simpleName,
                isRetryable = false
            )
        }
    }
}

/**
 * Composite [RemoteTransferExecutor] routing [RemoteServiceId.IMMICH] to [ImmichTransferExecutor]
 * and remaining services to any registered [SyncStorageProvider] in [SyncStorageProviderRegistry].
 */
class CompositeRemoteTransferExecutor(
    private val immichExecutor: ImmichTransferExecutor,
    private val providerRegistry: SyncStorageProviderRegistry,
    private val storage: ScopedMediaStorage,
    private val exportDestinationManager: ExportDestinationManager,
    private val tempRootDir: File,
    private val navidromeExecutor: NavidromeTransferExecutor? = null,
    private val jellyfinExecutor: JellyfinTransferExecutor? = null,
    private val audiobookshelfExecutor: AudiobookshelfTransferExecutor? = null,
    private val opdsExecutor: com.danielsapps.suite1337.core.remote.documents.OpdsTransferExecutor? = null
) : RemoteTransferExecutor {

    override suspend fun execute(
        task: RemoteTransferEntity,
        activeBaseUrl: String?,
        isStopped: () -> Boolean,
        onCheckpoint: suspend (bytesTransferred: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit
    ): RemoteTransferExecutionResult {
        val serviceId = RemoteServiceId.fromId(task.serviceId)
        if (serviceId == RemoteServiceId.IMMICH) {
            return immichExecutor.execute(task, activeBaseUrl, isStopped, onCheckpoint)
        }
        if (serviceId == RemoteServiceId.NAVIDROME && navidromeExecutor != null) {
            return navidromeExecutor.execute(task, activeBaseUrl, isStopped, onCheckpoint)
        }
        if (serviceId == RemoteServiceId.JELLYFIN && jellyfinExecutor != null) {
            return jellyfinExecutor.execute(task, activeBaseUrl, isStopped, onCheckpoint)
        }
        if (serviceId == RemoteServiceId.AUDIOBOOKSHELF && audiobookshelfExecutor != null) {
            return audiobookshelfExecutor.execute(task, activeBaseUrl, isStopped, onCheckpoint)
        }
        if (serviceId == RemoteServiceId.OPDS && opdsExecutor != null) {
            return opdsExecutor.execute(task, activeBaseUrl, isStopped, onCheckpoint)
        }

        val provider = serviceId?.let { providerRegistry.getByService(it) }
            ?: return RemoteTransferExecutionResult.Failed(
                errorMessage = "Remote protocol adapter for ${task.serviceId} is not yet attached in this build.",
                isRetryable = false
            )

        var latestSessionUri = task.resumableSessionUri
        var latestSessionCreatedAtMs = task.resumableSessionCreatedAtMs
        var latestBytesWritten = task.bytesTransferred.coerceAtLeast(0L)

        return try {
            if (task.directionEnum == RemoteTransferDirection.DOWNLOAD) {
                val tmpDir = File(tempRootDir, "remote_transfer_tmp").apply { mkdirs() }
                val partFile = File(tmpDir, "${task.id}.part")
                val offset = if (partFile.exists()) partFile.length().coerceAtLeast(0L) else 0L
                FileOutputStream(partFile, offset > 0L).use { output ->
                    provider.downloadStream(
                        remotePathOrId = task.remotePath,
                        output = output,
                        offsetBytes = offset,
                        isCancelled = isStopped,
                        onProgress = { bytesRead, _ ->
                            latestBytesWritten = bytesRead
                            onCheckpoint(bytesRead, null, 0L)
                        }
                    )
                }
                if (isStopped()) {
                    return RemoteTransferExecutionResult.Checkpointed(
                        bytesTransferred = partFile.length(),
                        detail = "Checkpointed"
                    )
                }
                val fileName = task.remotePath.substringAfterLast('/').ifBlank { task.title }
                val exportedUri = exportDestinationManager.exportFile(
                    sourceFile = partFile,
                    extension = fileName.substringAfterLast('.', "bin"),
                    mimeType = task.mimeType,
                    filenameContext = ExportFilenameContext(originalName = fileName),
                    useDirectDisplayName = fileName,
                    notifyCompletionHooks = false,
                    recordInTransferRegistry = false
                )
                val finalSize = partFile.length()
                partFile.delete()
                RemoteTransferExecutionResult.Succeeded(
                    bytesTransferred = finalSize,
                    outputUriString = exportedUri.toString()
                )
            } else {
                val uri = if (task.localUriOrPath.startsWith("/")) {
                    Uri.fromFile(File(task.localUriOrPath))
                } else {
                    Uri.parse(task.localUriOrPath)
                }
                val fileName = task.remotePath.substringAfterLast('/')
                    .ifBlank { storage.resolveDisplayName(uri) }
                val parentPath = task.remotePath.substringBeforeLast('/', "").ifBlank { "/" }
                val input = storage.openInputStream(uri)
                    ?: return RemoteTransferExecutionResult.Failed("Local file missing", isRetryable = false)
                val result = input.use { stream ->
                    provider.uploadStream(
                        metadata = SyncUploadMetadata(
                            targetParentPathOrId = parentPath,
                            fileName = fileName,
                            mimeType = task.mimeType,
                            totalBytes = task.totalBytes.takeIf { it > 0L } ?: storage.resolveFileSizeBytes(uri) ?: -1L,
                            sha1Hex = task.sha1Hex,
                            resumableSessionUri = task.resumableSessionUri,
                            resumeOffsetBytes = task.bytesTransferred.coerceAtLeast(0L),
                            onSessionCheckpoint = { written, sessionUri, sessionCreatedAtMs ->
                                latestBytesWritten = written
                                if (!sessionUri.isNullOrBlank()) {
                                    latestSessionUri = sessionUri
                                    if (sessionCreatedAtMs > 0L) {
                                        latestSessionCreatedAtMs = sessionCreatedAtMs
                                    }
                                }
                                onCheckpoint(written, latestSessionUri, latestSessionCreatedAtMs)
                            }
                        ),
                        input = stream,
                        isCancelled = isStopped,
                        onProgress = { written, _ ->
                            latestBytesWritten = written
                            onCheckpoint(written, latestSessionUri, latestSessionCreatedAtMs)
                        }
                    )
                }
                RemoteTransferExecutionResult.Succeeded(
                    bytesTransferred = result.bytesUploaded,
                    outputUriString = result.item.remoteId,
                    tierLabel = result.activeTierLabel
                )
            }
        } catch (ce: CancellationException) {
            RemoteTransferExecutionResult.Checkpointed(
                bytesTransferred = latestBytesWritten,
                resumableSessionUri = latestSessionUri,
                resumableSessionCreatedAtMs = latestSessionCreatedAtMs,
                detail = "Paused by WorkManager"
            )
        } catch (ncQuota: NextcloudQuotaExceededException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = ncQuota.message ?: "Nextcloud storage quota exceeded",
                isRetryable = false,
                httpStatusCode = 507
            )
        } catch (httpErr: CloudHttpException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = httpErr.message,
                isRetryable = httpErr.isRetryable,
                httpStatusCode = httpErr.statusCode,
                retryAfterSeconds = httpErr.retryAfterSeconds
            )
        } catch (io: IOException) {
            RemoteTransferExecutionResult.Failed(
                errorMessage = io.message ?: "Transfer I/O error",
                isRetryable = true
            )
        }
    }
}
