package com.danielsapps.suite1337.core.remote.cloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonObject
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.RemoteUploadOutcome
import com.danielsapps.suite1337.core.remote.provider.SyncChangeRecord
import com.danielsapps.suite1337.core.remote.provider.SyncChangeType
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-HTTP Google Drive REST API v3 client supporting My Drive & Shared Drives browsing,
 * `/changes` delta cursors, `uploadType=resumable` 8 MiB chunked uploads with 7-day session URI
 * checkpointing, HTTP `Range` streaming, and `about?fields=storageQuota` telemetry.
 */
class GoogleDriveStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    oauthCoordinator: OAuth2PkceCoordinator,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val chunkThresholdBytes: Long = ServiceTransferPolicy.DRIVE_CHUNK_THRESHOLD_BYTES,
    private val resumableChunkBytes: Long = ServiceTransferPolicy.DRIVE_RESUMABLE_CHUNK_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID
) : CloudDriveStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.GOOGLE_DRIVE
    override val scheme: String = "gdrive"
    override val providerType: ExplorerProviderType = ExplorerProviderType.GOOGLE_DRIVE
    override val defaultDisplayName: String = "Google Drive"

    private val httpClient = CloudHttpClient(serverConfigRepository, oauthCoordinator)
    private val nodeCache = CloudNodeCache()

    private suspend fun apiBaseUrl(): String {
        val cfg = serverConfigRepository.getConfig(serviceId)
        return cfg.effectiveTier2Url.ifBlank { serviceId.defaultHostedUrl }.trimEnd('/')
    }

    private suspend fun uploadBaseUrl(): String {
        val api = apiBaseUrl()
        return if (api.endsWith("/drive/v3", ignoreCase = true)) {
            api.removeSuffix("/drive/v3") + "/upload/drive/v3"
        } else {
            "$api/upload"
        }
    }

    private data class ResolvedDriveFolder(
        val folderId: String,
        val driveId: String? = null
    )

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()

        if (normPath == "/$SHARED_DRIVES_DIR") {
            return listSharedDrives(apiBase).map { drive ->
                val childPath = "/$SHARED_DRIVES_DIR/${drive.name}"
                val node = RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = childPath,
                    name = drive.name,
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L
                )
                nodeCache.put(childPath, CachedCloudNode(node = node, remoteId = drive.id, driveId = drive.id))
                node
            }
        }

        val effectivePath = if (normPath == "/$MY_DRIVE_ALIAS" || normPath.startsWith("/$MY_DRIVE_ALIAS/")) {
            normPath.removePrefix("/$MY_DRIVE_ALIAS").ifBlank { "/" }
        } else {
            normPath
        }

        val resolvedFolder = resolveFolder(apiBase, effectivePath)
            ?: throw IOException("Google Drive folder not found: $normPath")

        val files = fetchFolderChildren(
            apiBase = apiBase,
            folderId = resolvedFolder.folderId,
            driveId = resolvedFolder.driveId
        )

        val hasNomedia = files.any { it.name == ".nomedia" }
        val result = ArrayList<ExplorerNode>(files.size + 1)
        for (file in files) {
            val hidden = file.name.startsWith(".")
            if (!includeHidden && hidden) continue
            val childPath = ExplorerPathUtils.joinPath(normPath, file.name)
            val node = file.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = childPath,
                hasNomediaSentinel = hasNomedia && !file.isFolder
            )
            nodeCache.put(
                childPath,
                CachedCloudNode(
                    node = node,
                    remoteId = file.id,
                    driveId = resolvedFolder.driveId,
                    sha1 = file.sha1Checksum
                )
            )
            result += node
        }

        if (normPath == "/") {
            val sharedDrives = runCatching { listSharedDrives(apiBase) }.getOrDefault(emptyList())
            if (sharedDrives.isNotEmpty() && result.none { it.name == SHARED_DRIVES_DIR }) {
                result += RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = "/$SHARED_DRIVES_DIR",
                    name = SHARED_DRIVES_DIR,
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L
                )
            }
        }
        return result
    }

    override suspend fun stat(virtualPath: String): ExplorerNode? {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/" || normPath == "/$MY_DRIVE_ALIAS") {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = defaultDisplayName,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        if (normPath == "/$SHARED_DRIVES_DIR") {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = SHARED_DRIVES_DIR,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        nodeCache.get(normPath)?.let { cached ->
            return cached.node
        }
        val apiBase = apiBaseUrl()
        val resolved = resolveEntry(apiBase, normPath) ?: return null
        return resolved.node
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream {
        require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
        val apiBase = apiBaseUrl()
        val entry = resolveEntry(apiBase, ExplorerPathUtils.normalizePath(virtualPath))
            ?: throw IOException("Google Drive file not found: $virtualPath")
        if (entry.node.isDirectory) {
            throw IOException("Cannot stream Google Drive folder: $virtualPath")
        }

        val permit = transferPolicy.acquirePermit(
            serviceId = serviceId,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = mountId
        )
        var resp: CloudHttpStreamResponse? = null
        try {
            val url = "$apiBase/files/${CloudStreamHelpers.percentEncode(entry.remoteId)}?alt=media&supportsAllDrives=true"
            val headers = if (offsetBytes > 0L) {
                mapOf("Range" to "bytes=$offsetBytes-")
            } else emptyMap()
            resp = httpClient.openStream(
                serviceId = serviceId,
                method = "GET",
                url = url,
                headers = headers
            )
            if (offsetBytes > 0L && resp.statusCode == 200) {
                CloudStreamHelpers.skipExact(resp.bodyStream, offsetBytes)
            }
            return CloudManagedInputStream(
                response = resp,
                permit = permit,
                onClosedBytes = { bytes ->
                    runBlocking {
                        quotaMonitor.recordTransferCompleted(serviceId = serviceId, downloadedBytes = bytes)
                    }
                }
            )
        } catch (e: CloudHttpException) {
            runCatching { resp?.close() }
            runCatching { permit.close() }
            if (e.statusCode == 416 && offsetBytes > 0L) {
                return ByteArrayInputStream(ByteArray(0))
            }
            throw e
        } catch (t: Throwable) {
            runCatching { resp?.close() }
            runCatching { permit.close() }
            throw t
        }
    }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
    ): OutputStream {
        require(!append) { "Google Drive does not support append output streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        return CloudSpoolingOutputStream("gdrive_out_") { tempFile ->
            tempFile.inputStream().buffered().use { input ->
                uploadFromStream(
                    targetParentVirtualPath = parent,
                    fileName = fileName,
                    mimeType = mimeType,
                    totalBytesHint = tempFile.length(),
                    overwriteExisting = true,
                    input = input
                )
            }
        }
    }

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess {
        val node = stat(virtualPath) ?: throw IOException("Google Drive file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot open folder as random access: $virtualPath")
        return CloudRangeExplorerRandomAccess(node.sizeBytes) { off ->
            openInputStream(virtualPath, off)
        }
    }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        val node = stat(virtualPath) ?: throw IOException("Google Drive file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream Google Drive folder: $virtualPath")
        return object : RemoteRandomAccessSource {
            override val totalLengthBytes: Long = node.sizeBytes.coerceAtLeast(0L)
            override fun openStreamAt(offsetBytes: Long): InputStream = runBlocking {
                openInputStream(virtualPath, offsetBytes)
            }
            override fun close() = Unit
        }
    }

    override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(name)
        val normParent = ExplorerPathUtils.normalizePath(parentVirtualPath)
        val apiBase = apiBaseUrl()
        val parentFolder = ensureFolderChain(apiBase, normParent)
        val existing = findDirectChild(apiBase, parentFolder.folderId, parentFolder.driveId, cleanName)
        val created = if (existing != null && existing.isFolder) {
            existing
        } else {
            val payload = ImmichJson.stringify(
                ImmichJson.obj(
                    "name" to cleanName,
                    "mimeType" to FOLDER_MIME_TYPE,
                    "parents" to listOf(parentFolder.folderId)
                )
            ).toByteArray(StandardCharsets.UTF_8)
            val resp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files?supportsAllDrives=true&fields=$FILE_FIELDS",
                bodyBytes = payload
            )
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                ?: throw IOException("Invalid Google Drive folder creation response")
            parseDriveFile(obj)
        }
        val childPath = ExplorerPathUtils.joinPath(normParent, cleanName)
        val node = created.toExplorerNode(mountId, scheme, providerType, childPath)
        nodeCache.put(childPath, CachedCloudNode(node, created.id, parentFolder.driveId, sha1 = created.sha1Checksum))
        return node
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val existing = resolveEntry(apiBase, normPath)
            ?: throw IOException("Google Drive entry not found: $virtualPath")
        val payload = ImmichJson.stringify(ImmichJson.obj("name" to cleanName))
            .toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "PATCH",
            url = "$apiBase/files/${CloudStreamHelpers.percentEncode(existing.remoteId)}?supportsAllDrives=true&fields=$FILE_FIELDS",
            bodyBytes = payload
        )
        val updated = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveFile)
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val newPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
        nodeCache.invalidatePath(normPath)
        val node = updated?.toExplorerNode(mountId, scheme, providerType, newPath)
            ?: existing.node.copy(path = newPath, name = cleanName)
        nodeCache.put(newPath, CachedCloudNode(node, existing.remoteId, existing.driveId))
        return node
    }

    override suspend fun moveOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? {
        if (sourceClient.mountId != mountId) return null
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
        if (normSrc == "/" || normSrc == "/$SHARED_DRIVES_DIR") return null
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return null }
        )
        val destPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (normSrc == destPath) return stat(destPath)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, destPath)) {
            throw IOException("Cannot move a folder into itself or a subfolder.")
        }
        val apiBase = apiBaseUrl()
        val existing = resolveEntry(apiBase, normSrc) ?: return null
        val srcParentPath = ExplorerPathUtils.parentPath(normSrc, "/") ?: "/"
        val srcParent = resolveFolder(apiBase, srcParentPath) ?: return null
        val dstParent = resolveFolder(apiBase, normDstParent) ?: return null
        if (overwrite) {
            resolveEntry(apiBase, destPath)?.let { delete(destPath, recursive = true) }
        } else if (resolveEntry(apiBase, destPath) != null) {
            throw IOException("Target already exists: $cleanName")
        }
        val payload = ImmichJson.stringify(ImmichJson.obj("name" to cleanName))
            .toByteArray(StandardCharsets.UTF_8)
        val query = buildString {
            append("supportsAllDrives=true&fields=").append(FILE_FIELDS)
            if (dstParent.folderId != srcParent.folderId) {
                append("&addParents=").append(CloudStreamHelpers.percentEncode(dstParent.folderId))
                append("&removeParents=").append(CloudStreamHelpers.percentEncode(srcParent.folderId))
            }
        }
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "PATCH",
            url = "$apiBase/files/${CloudStreamHelpers.percentEncode(existing.remoteId)}?$query",
            bodyBytes = payload
        )
        val updated = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveFile)
        nodeCache.invalidatePath(normSrc)
        val node = updated?.toExplorerNode(mountId, scheme, providerType, destPath)
            ?: existing.node.copy(path = destPath, name = cleanName)
        nodeCache.put(destPath, CachedCloudNode(node, existing.remoteId, dstParent.driveId ?: existing.driveId))
        return node
    }

    override suspend fun copyOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? {
        if (sourceClient.mountId != mountId) return null
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
        if (normSrc == "/" || normSrc == "/$SHARED_DRIVES_DIR") return null
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return null }
        )
        val destPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, destPath)) {
            throw IOException("Cannot copy a folder into itself or a subfolder.")
        }
        val apiBase = apiBaseUrl()
        val existing = resolveEntry(apiBase, normSrc) ?: return null
        val dstParent = resolveFolder(apiBase, normDstParent) ?: return null
        if (overwrite) {
            resolveEntry(apiBase, destPath)?.let { delete(destPath, recursive = true) }
        } else if (resolveEntry(apiBase, destPath) != null) {
            throw IOException("Target already exists: $cleanName")
        }
        if (existing.node.isDirectory) {
            val createdDir = createDirectory(normDstParent, cleanName)
            for (child in listDirectory(normSrc, includeHidden = true)) {
                copyOnServer(sourceClient, child.path, createdDir.path, child.name, overwrite, onProgress)
            }
            return createdDir
        }
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "name" to cleanName,
                "parents" to listOf(dstParent.folderId)
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "POST",
            url = "$apiBase/files/${CloudStreamHelpers.percentEncode(existing.remoteId)}/copy?supportsAllDrives=true&fields=$FILE_FIELDS",
            bodyBytes = payload
        )
        val copied = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveFile)
        val node = copied?.toExplorerNode(mountId, scheme, providerType, destPath)
            ?: existing.node.copy(path = destPath, name = cleanName)
        nodeCache.put(destPath, CachedCloudNode(node, copied?.id ?: "", dstParent.driveId))
        onProgress(node.sizeBytes, node.sizeBytes)
        return node
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/" || normPath == "/$SHARED_DRIVES_DIR") return false
        val apiBase = apiBaseUrl()
        val existing = resolveEntry(apiBase, normPath) ?: return false
        val payload = ImmichJson.stringify(ImmichJson.obj("trashed" to true))
            .toByteArray(StandardCharsets.UTF_8)
        return try {
            httpClient.requestBytes(
                serviceId = serviceId,
                method = "PATCH",
                url = "$apiBase/files/${CloudStreamHelpers.percentEncode(existing.remoteId)}?supportsAllDrives=true",
                bodyBytes = payload
            )
            nodeCache.invalidatePath(normPath)
            true
        } catch (e: CloudHttpException) {
            if (e.statusCode == 404) {
                nodeCache.invalidatePath(normPath)
                false
            } else {
                // Fall back to permanent DELETE if trash patch isn't supported
                httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "DELETE",
                    url = "$apiBase/files/${CloudStreamHelpers.percentEncode(existing.remoteId)}?supportsAllDrives=true"
                )
                nodeCache.invalidatePath(normPath)
                true
            }
        }
    }

    override suspend fun uploadFromStream(
        targetParentVirtualPath: String,
        fileName: String,
        mimeType: String,
        totalBytesHint: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): RemoteUploadOutcome {
        val res = uploadInternal(
            metadata = SyncUploadMetadata(
                targetParentPathOrId = targetParentVirtualPath,
                fileName = fileName,
                mimeType = mimeType,
                totalBytes = totalBytesHint,
                overwriteExisting = overwriteExisting
            ),
            input = input,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
        val normParent = ExplorerPathUtils.normalizePath(targetParentVirtualPath)
        val node = RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = ExplorerPathUtils.joinPath(normParent, fileName),
            name = fileName,
            isDirectory = false,
            sizeBytes = res.item.sizeBytes,
            lastModifiedMs = res.item.lastModifiedMs,
            mimeType = res.item.mimeType
        )
        return RemoteUploadOutcome(
            node = node,
            bytesUploaded = res.bytesUploaded,
            activeTierLabel = res.activeTierLabel ?: "Google Drive",
            wasChunked = res.bytesUploaded > chunkThresholdBytes
        )
    }

    override suspend fun uploadSyncStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = uploadInternal(metadata, input, isCancelled, onProgress)

    private suspend fun uploadInternal(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = transferPolicy.withTransferPermit(
        serviceId = serviceId,
        direction = TransferDirection.UPLOAD,
        sizeBytes = metadata.totalBytes.coerceAtLeast(0L),
        sessionKey = mountId
    ) {
        val cleanName = ExplorerPathUtils.validateSingleName(metadata.fileName)
        val normParent = ExplorerPathUtils.normalizePath(metadata.targetParentPathOrId.ifBlank { "/" })
        val apiBase = apiBaseUrl()
        val uploadBase = uploadBaseUrl()
        val targetPath = ExplorerPathUtils.joinPath(normParent, cleanName)
        val parentFolder = ensureFolderChain(apiBase, normParent)

        val existingFile = if (metadata.overwriteExisting) {
            findDirectChild(apiBase, parentFolder.folderId, parentFolder.driveId, cleanName)?.takeIf { !it.isFolder }
        } else {
            val conflict = findDirectChild(apiBase, parentFolder.folderId, parentFolder.driveId, cleanName)
            if (conflict != null) throw IOException("Google Drive file already exists: $targetPath")
            null
        }

        val totalBytes = metadata.totalBytes
        var sessionUri = metadata.resumableSessionUri?.takeIf { it.isNotBlank() }
        var sessionCreatedAtMs = if (sessionUri != null) System.currentTimeMillis() else 0L
        var offset = 0L

        if (sessionUri != null && totalBytes > 0L) {
            val probeResp = runCatching {
                httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "PUT",
                    url = sessionUri!!,
                    headers = mapOf(
                        "Content-Length" to "0",
                        "Content-Range" to "bytes */$totalBytes"
                    ),
                    bodyBytes = ByteArray(0),
                    acceptedStatuses = setOf(200, 201, 308)
                )
            }.getOrNull()

            if (probeResp != null && probeResp.statusCode in 200..201) {
                val doneObj = ImmichJson.parseObjectOrNull(probeResp.bodyText())?.let(::parseDriveFile)
                val syncItem = doneObj?.toSyncItem(providerId = serviceId.id, parentPath = normParent)
                    ?: fallbackSyncItem(cleanName, normParent, totalBytes, metadata.mimeType, metadata.sha1Hex)
                return@withTransferPermit SyncUploadResult(
                    item = syncItem,
                    bytesUploaded = 0L,
                    activeTierLabel = "Google Drive (Resumed)"
                )
            } else if (probeResp != null && probeResp.statusCode == 308) {
                offset = parseRangeEndOffset(probeResp.header("Range"))
                if (offset > 0L) {
                    CloudStreamHelpers.skipExact(input, offset)
                }
            } else {
                sessionUri = null
            }
        } else {
            sessionUri = null
        }

        if (sessionUri == null) {
            val initMethod = if (existingFile != null) "PATCH" else "POST"
            val initUrl = if (existingFile != null) {
                "$uploadBase/files/${CloudStreamHelpers.percentEncode(existingFile.id)}?uploadType=resumable&supportsAllDrives=true&fields=$FILE_FIELDS"
            } else {
                "$uploadBase/files?uploadType=resumable&supportsAllDrives=true&fields=$FILE_FIELDS"
            }
            val metaBody = if (existingFile != null) {
                ImmichJson.stringify(ImmichJson.obj("name" to cleanName, "mimeType" to metadata.mimeType))
            } else {
                ImmichJson.stringify(
                    ImmichJson.obj(
                        "name" to cleanName,
                        "mimeType" to metadata.mimeType,
                        "parents" to listOf(parentFolder.folderId)
                    )
                )
            }.toByteArray(StandardCharsets.UTF_8)

            val initHeaders = LinkedHashMap<String, String>()
            initHeaders["Content-Type"] = "application/json; charset=utf-8"
            initHeaders["X-Upload-Content-Type"] = metadata.mimeType.ifBlank { "application/octet-stream" }
            if (totalBytes >= 0L) {
                initHeaders["X-Upload-Content-Length"] = totalBytes.toString()
            }
            val initResp = httpClient.requestBytes(
                serviceId = serviceId,
                method = initMethod,
                url = initUrl,
                headers = initHeaders,
                bodyBytes = metaBody
            )
            sessionUri = initResp.header("Location")
                ?: throw IOException("Google Drive resumable upload initiation missing Location header.")
            sessionCreatedAtMs = System.currentTimeMillis()
            metadata.onSessionCheckpoint?.invoke(0L, sessionUri, sessionCreatedAtMs)
        }

        val effectiveChunkSize = resumableChunkBytes.coerceIn(256L * 1024L, 16L * 1024L * 1024L).toInt()
        val buf = ByteArray(effectiveChunkSize)
        var finalDriveFile: DriveFileRecord? = null
        val activeSessionUri = sessionUri!!

        if (totalBytes == 0L) {
            val putResp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "PUT",
                url = activeSessionUri,
                headers = mapOf(
                    "Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" },
                    "Content-Range" to "bytes */0"
                ),
                bodyBytes = ByteArray(0),
                acceptedStatuses = setOf(200, 201)
            )
            finalDriveFile = ImmichJson.parseObjectOrNull(putResp.bodyText())?.let(::parseDriveFile)
        } else {
            while (true) {
                if (isCancelled()) throw CancellationException("Google Drive upload cancelled")
                val filled = CloudStreamHelpers.readChunk(input, buf)
                if (filled == 0) {
                    if (offset == 0L) {
                        val putResp = httpClient.requestBytes(
                            serviceId = serviceId,
                            method = "PUT",
                            url = activeSessionUri,
                            headers = mapOf(
                                "Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" },
                                "Content-Range" to "bytes */0"
                            ),
                            bodyBytes = ByteArray(0),
                            acceptedStatuses = setOf(200, 201)
                        )
                        finalDriveFile = ImmichJson.parseObjectOrNull(putResp.bodyText())?.let(::parseDriveFile)
                    }
                    break
                }
                val chunkPayload = if (filled == buf.size) buf else buf.copyOf(filled)
                val endByte = offset + filled - 1
                val isLastKnown = (totalBytes > 0L && offset + filled >= totalBytes) || filled < buf.size
                val totalLabel = when {
                    totalBytes > 0L -> totalBytes.toString()
                    isLastKnown -> (offset + filled).toString()
                    else -> "*"
                }
                val contentRange = "bytes $offset-$endByte/$totalLabel"
                val chunkResp = httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "PUT",
                    url = activeSessionUri,
                    headers = mapOf(
                        "Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" },
                        "Content-Range" to contentRange
                    ),
                    bodyBytes = chunkPayload,
                    acceptedStatuses = setOf(200, 201, 308),
                    readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, filled.toLong()).toInt()
                )
                offset += filled
                onProgress(offset, if (totalBytes > 0L) totalBytes else offset)
                metadata.onSessionCheckpoint?.invoke(offset, activeSessionUri, sessionCreatedAtMs)

                if (chunkResp.statusCode in 200..201) {
                    finalDriveFile = ImmichJson.parseObjectOrNull(chunkResp.bodyText())?.let(::parseDriveFile)
                    break
                }
                if (filled < buf.size) break
            }
        }

        if (offset > 0L) {
            quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = offset)
        }
        val item = finalDriveFile?.toSyncItem(providerId = serviceId.id, parentPath = normParent)
            ?: fallbackSyncItem(cleanName, normParent, offset, metadata.mimeType, metadata.sha1Hex)
        nodeCache.put(
            targetPath,
            CachedCloudNode(
                node = RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = targetPath,
                    name = cleanName,
                    isDirectory = false,
                    sizeBytes = item.sizeBytes,
                    lastModifiedMs = item.lastModifiedMs,
                    mimeType = item.mimeType
                ),
                remoteId = item.remoteId,
                driveId = parentFolder.driveId,
                sha1 = item.checksumSha1
            )
        )
        SyncUploadResult(
            item = item,
            bytesUploaded = offset,
            activeTierLabel = "Google Drive (Resumable)"
        )
    }

    override suspend fun listSyncChangesOrChildren(request: SyncListingRequest): SyncListingPage {
        val apiBase = apiBaseUrl()
        val cursor = request.cursorOrChangeToken?.takeIf { it.isNotBlank() }
        if (cursor != null) {
            val pageSize = request.pageSize.coerceIn(1, 500)
            val pageToken = request.pageToken?.takeIf { it.isNotBlank() } ?: cursor
            val url = "$apiBase/changes?pageToken=${CloudStreamHelpers.percentEncode(pageToken)}" +
                "&pageSize=$pageSize&includeItemsFromAllDrives=true&supportsAllDrives=true" +
                "&fields=nextPageToken,newStartPageToken,changes(fileId,removed,time,file($FILE_FIELDS))"
            val resp = httpClient.requestBytes(serviceId, "GET", url)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                ?: throw IOException("Invalid Google Drive changes response")
            val nextPage = obj.nonBlankString("nextPageToken")
            val newStartToken = obj.nonBlankString("newStartPageToken")
            val changesArr = obj.array("changes")?.objects().orEmpty()
            val items = ArrayList<SyncRemoteItem>(changesArr.size)
            val records = ArrayList<SyncChangeRecord>(changesArr.size)
            for (chg in changesArr) {
                val fileId = chg.nonBlankString("fileId") ?: continue
                val removed = chg.boolean("removed") == true
                val fileObj = chg.obj("file")
                val trashed = fileObj?.boolean("trashed") == true
                val changedAtMs = ImmichJson.parseIsoTimestampMs(chg.string("time"))
                if (removed || trashed || fileObj == null) {
                    records += SyncChangeRecord(
                        changeType = SyncChangeType.DELETED,
                        remoteId = fileId,
                        path = "/$fileId",
                        item = null,
                        changedAtMs = changedAtMs
                    )
                } else {
                    val rec = parseDriveFile(fileObj)
                    val item = rec.toSyncItem(providerId = serviceId.id, parentPath = "/")
                    items += item
                    records += SyncChangeRecord(
                        changeType = SyncChangeType.UPSERT,
                        remoteId = rec.id,
                        path = item.path,
                        item = item,
                        changedAtMs = maxOf(changedAtMs, item.lastModifiedMs)
                    )
                }
            }
            return SyncListingPage(
                items = items,
                changes = records,
                nextPageToken = nextPage,
                nextChangeToken = newStartToken ?: nextPage ?: cursor,
                isDeltaResult = true
            )
        }

        val normParent = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
        val children = listDirectory(normParent, includeHidden = request.includeHidden)
        val collected = ArrayList<SyncRemoteItem>(children.size)
        children.forEach { node ->
            collected += node.toSyncRemoteItem(normParent)
        }
        if (request.recursive) {
            val queue = ArrayDeque<ExplorerNode>()
            children.filter { it.isDirectory }.forEach(queue::addLast)
            var visited = 0
            while (queue.isNotEmpty() && visited < 512) {
                visited++
                val dir = queue.removeFirst()
                val sub = listDirectory(dir.path, includeHidden = request.includeHidden)
                sub.forEach { child ->
                    collected += child.toSyncRemoteItem(dir.path)
                    if (child.isDirectory) queue.addLast(child)
                }
            }
        }
        val startToken = runCatching { fetchStartChangeToken(apiBase) }.getOrNull()
        return SyncListingPage(
            items = collected,
            nextChangeToken = startToken,
            isDeltaResult = false
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val apiBase = apiBaseUrl()
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "GET",
            url = "$apiBase/about?fields=user(displayName,emailAddress),storageQuota(limit,usage,usageInDrive)"
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val quotaObj = obj.obj("storageQuota") ?: return null
        val used = quotaObj.long("usage") ?: quotaObj.long("usageInDrive") ?: 0L
        val limit = quotaObj.long("limit")?.takeIf { it > 0L }
        val available = limit?.let { (it - used).coerceAtLeast(0L) }
        val email = obj.obj("user")?.nonBlankString("emailAddress")
        val note = if (email != null) "Google Drive ($email)" else "Google Drive Quota"
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = serviceId,
            usedBytes = used,
            totalBytes = limit,
            availableBytes = available,
            note = note
        )
        return ExplorerStorageQuota(
            totalBytes = limit ?: used,
            usedBytes = used,
            availableBytes = available ?: 0L
        )
    }

    override fun evictConnections() {
        nodeCache.clear()
    }

    private suspend fun fetchStartChangeToken(apiBase: String): String? {
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "GET",
            url = "$apiBase/changes/startPageToken?supportsAllDrives=true"
        )
        return ImmichJson.parseObjectOrNull(resp.bodyText())?.nonBlankString("startPageToken")
    }

    private suspend fun listSharedDrives(apiBase: String): List<SharedDriveRecord> {
        val drives = mutableListOf<SharedDriveRecord>()
        var pageToken: String? = null
        while (true) {
            val url = buildString {
                append(apiBase).append("/drives?pageSize=100")
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=").append(CloudStreamHelpers.percentEncode(pageToken))
                }
            }
            val resp = httpClient.requestBytes(serviceId, "GET", url)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: break
            obj.array("drives")?.objects()?.forEach { d ->
                val id = d.nonBlankString("id")
                val name = d.nonBlankString("name")
                if (id != null && name != null) {
                    drives += SharedDriveRecord(id, name)
                }
            }
            pageToken = obj.nonBlankString("nextPageToken") ?: break
        }
        return drives
    }

    private suspend fun fetchFolderChildren(
        apiBase: String,
        folderId: String,
        driveId: String?
    ): List<DriveFileRecord> {
        val items = mutableListOf<DriveFileRecord>()
        var pageToken: String? = null
        val q = "'${escapeDriveQuery(folderId)}' in parents and trashed = false"
        while (true) {
            val url = buildString {
                append(apiBase).append("/files?")
                append("q=").append(CloudStreamHelpers.percentEncode(q))
                append("&pageSize=200")
                append("&supportsAllDrives=true&includeItemsFromAllDrives=true")
                if (!driveId.isNullOrBlank()) {
                    append("&corpora=drive&driveId=").append(CloudStreamHelpers.percentEncode(driveId))
                }
                append("&fields=").append(CloudStreamHelpers.percentEncode("nextPageToken,files($FILE_FIELDS)"))
                if (!pageToken.isNullOrBlank()) {
                    append("&pageToken=").append(CloudStreamHelpers.percentEncode(pageToken))
                }
            }
            val resp = httpClient.requestBytes(serviceId, "GET", url)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: break
            obj.array("files")?.objects()?.forEach { fileObj ->
                items += parseDriveFile(fileObj)
            }
            pageToken = obj.nonBlankString("nextPageToken") ?: break
        }
        return items
    }

    private suspend fun findDirectChild(
        apiBase: String,
        parentId: String,
        driveId: String?,
        name: String
    ): DriveFileRecord? {
        val q = "'${escapeDriveQuery(parentId)}' in parents and name = '${escapeDriveQuery(name)}' and trashed = false"
        val url = buildString {
            append(apiBase).append("/files?")
            append("q=").append(CloudStreamHelpers.percentEncode(q))
            append("&pageSize=10&supportsAllDrives=true&includeItemsFromAllDrives=true")
            if (!driveId.isNullOrBlank()) {
                append("&corpora=drive&driveId=").append(CloudStreamHelpers.percentEncode(driveId))
            }
            append("&fields=").append(CloudStreamHelpers.percentEncode("files($FILE_FIELDS)"))
        }
        val resp = httpClient.requestBytes(serviceId, "GET", url)
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        return obj.array("files")?.objects()?.map(::parseDriveFile)?.firstOrNull { it.name == name }
    }

    private suspend fun resolveFolder(apiBase: String, normPath: String): ResolvedDriveFolder? {
        if (normPath == "/" || normPath == "/$MY_DRIVE_ALIAS") {
            return ResolvedDriveFolder(folderId = "root", driveId = null)
        }
        nodeCache.get(normPath)?.takeIf { it.node.isDirectory }?.let { cached ->
            return ResolvedDriveFolder(cached.remoteId, cached.driveId)
        }
        val segments = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return ResolvedDriveFolder("root", null)

        var startIndex = 0
        var currentFolderId = "root"
        var activeDriveId: String? = null
        var runningPath = ""

        if (segments[0] == SHARED_DRIVES_DIR) {
            if (segments.size < 2) return null
            val drive = listSharedDrives(apiBase).firstOrNull { it.name == segments[1] } ?: return null
            currentFolderId = drive.id
            activeDriveId = drive.id
            runningPath = "/$SHARED_DRIVES_DIR/${drive.name}"
            startIndex = 2
        } else if (segments[0] == MY_DRIVE_ALIAS) {
            startIndex = 1
        }

        for (i in startIndex until segments.size) {
            val seg = segments[i]
            runningPath = if (runningPath.isEmpty()) "/$seg" else "$runningPath/$seg"
            val cached = nodeCache.get(runningPath)?.takeIf { it.node.isDirectory }
            if (cached != null) {
                currentFolderId = cached.remoteId
                activeDriveId = cached.driveId ?: activeDriveId
                continue
            }
            val found = findDirectChild(apiBase, currentFolderId, activeDriveId, seg)
                ?.takeIf { it.isFolder }
                ?: return null
            currentFolderId = found.id
            nodeCache.put(
                runningPath,
                CachedCloudNode(
                    node = found.toExplorerNode(mountId, scheme, providerType, runningPath),
                    remoteId = found.id,
                    driveId = activeDriveId
                )
            )
        }
        return ResolvedDriveFolder(currentFolderId, activeDriveId)
    }

    private suspend fun ensureFolderChain(apiBase: String, normPath: String): ResolvedDriveFolder {
        if (normPath == "/" || normPath == "/$MY_DRIVE_ALIAS") {
            return ResolvedDriveFolder("root", null)
        }
        resolveFolder(apiBase, normPath)?.let { return it }

        val segments = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var startIndex = 0
        var currentFolderId = "root"
        var activeDriveId: String? = null
        var runningPath = ""

        if (segments.isNotEmpty() && segments[0] == SHARED_DRIVES_DIR) {
            if (segments.size < 2) throw IOException("Cannot create items directly inside /Shared Drives.")
            val drive = listSharedDrives(apiBase).firstOrNull { it.name == segments[1] }
                ?: throw IOException("Shared Drive not found: ${segments[1]}")
            currentFolderId = drive.id
            activeDriveId = drive.id
            runningPath = "/$SHARED_DRIVES_DIR/${drive.name}"
            startIndex = 2
        } else if (segments.isNotEmpty() && segments[0] == MY_DRIVE_ALIAS) {
            startIndex = 1
        }

        for (i in startIndex until segments.size) {
            val seg = segments[i]
            val parentPath = runningPath.ifBlank { "/" }
            runningPath = if (runningPath.isEmpty()) "/$seg" else "$runningPath/$seg"
            val existing = resolveFolder(apiBase, runningPath)
            if (existing != null) {
                currentFolderId = existing.folderId
                activeDriveId = existing.driveId ?: activeDriveId
            } else {
                val created = createDirectory(parentPath, seg)
                currentFolderId = nodeCache.get(runningPath)?.remoteId
                    ?: findDirectChild(apiBase, currentFolderId, activeDriveId, seg)?.id
                    ?: throw IOException("Created folder missing ID for $runningPath")
                if (!created.isDirectory) throw IOException("Expected folder at $runningPath")
            }
        }
        return ResolvedDriveFolder(currentFolderId, activeDriveId)
    }

    private suspend fun resolveEntry(apiBase: String, normPath: String): CachedCloudNode? {
        nodeCache.get(normPath)?.let { return it }
        if (normPath == "/$SHARED_DRIVES_DIR") return null
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        if (parentPath == "/$SHARED_DRIVES_DIR") {
            val driveName = normPath.substringAfterLast('/')
            val drive = listSharedDrives(apiBase).firstOrNull { it.name == driveName } ?: return null
            val node = RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = drive.name,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
            return CachedCloudNode(node, drive.id, drive.id).also { nodeCache.put(normPath, it) }
        }
        val parentFolder = resolveFolder(apiBase, parentPath) ?: return null
        val name = normPath.substringAfterLast('/')
        val child = findDirectChild(apiBase, parentFolder.folderId, parentFolder.driveId, name) ?: return null
        val node = child.toExplorerNode(mountId, scheme, providerType, normPath)
        return CachedCloudNode(node, child.id, parentFolder.driveId, sha1 = child.sha1Checksum).also {
            nodeCache.put(normPath, it)
        }
    }

    private data class SharedDriveRecord(val id: String, val name: String)

    private data class DriveFileRecord(
        val id: String,
        val name: String,
        val mimeType: String,
        val sizeBytes: Long,
        val modifiedTimeMs: Long,
        val createdTimeMs: Long,
        val sha1Checksum: String?,
        val sha256Checksum: String?
    ) {
        val isFolder: Boolean get() = mimeType == FOLDER_MIME_TYPE

        fun toExplorerNode(
            mountId: String,
            scheme: String,
            providerType: ExplorerProviderType,
            virtualPath: String,
            hasNomediaSentinel: Boolean = false
        ): ExplorerNode = RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = virtualPath,
            name = name,
            isDirectory = isFolder,
            sizeBytes = sizeBytes,
            lastModifiedMs = modifiedTimeMs.takeIf { it > 0L } ?: createdTimeMs,
            mimeType = if (isFolder) "inode/directory" else mimeType,
            hasNomediaSentinel = hasNomediaSentinel
        )

        fun toSyncItem(providerId: String, parentPath: String): SyncRemoteItem {
            val prefix = parentPath.trimEnd('/').ifEmpty { "" }
            return SyncRemoteItem(
                providerId = providerId,
                remoteId = id,
                path = "$prefix/$name",
                name = name,
                kind = if (isFolder) SyncItemKind.FOLDER else SyncItemKind.FILE,
                sizeBytes = if (isFolder) 0L else sizeBytes,
                lastModifiedMs = modifiedTimeMs.takeIf { it > 0L } ?: createdTimeMs,
                createdAtMs = createdTimeMs,
                mimeType = if (isFolder) "inode/directory" else mimeType,
                checksumSha1 = sha1Checksum,
                checksumSha256 = sha256Checksum,
                parentIdOrPath = parentPath
            )
        }
    }

    private fun parseDriveFile(obj: ImmichJsonObject): DriveFileRecord {
        return DriveFileRecord(
            id = obj.nonBlankString("id").orEmpty(),
            name = obj.nonBlankString("name") ?: "untitled",
            mimeType = obj.nonBlankString("mimeType") ?: "application/octet-stream",
            sizeBytes = obj.long("size") ?: 0L,
            modifiedTimeMs = ImmichJson.parseIsoTimestampMs(obj.string("modifiedTime")),
            createdTimeMs = ImmichJson.parseIsoTimestampMs(obj.string("createdTime")),
            sha1Checksum = obj.nonBlankString("sha1Checksum"),
            sha256Checksum = obj.nonBlankString("sha256Checksum")
        )
    }

    private fun ExplorerNode.toSyncRemoteItem(parentPath: String): SyncRemoteItem =
        SyncRemoteItem(
            providerId = serviceId.id,
            remoteId = nodeCache.get(path)?.remoteId ?: path,
            path = path,
            name = name,
            kind = if (isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            createdAtMs = lastModifiedMs,
            mimeType = mimeType,
            checksumSha1 = nodeCache.get(path)?.sha1,
            parentIdOrPath = parentPath
        )

    private fun fallbackSyncItem(
        fileName: String,
        parentPath: String,
        sizeBytes: Long,
        mimeType: String,
        sha1: String?
    ): SyncRemoteItem {
        val prefix = parentPath.trimEnd('/').ifEmpty { "" }
        return SyncRemoteItem(
            providerId = serviceId.id,
            remoteId = "$prefix/$fileName",
            path = "$prefix/$fileName",
            name = fileName,
            kind = SyncItemKind.FILE,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = mimeType,
            checksumSha1 = sha1,
            parentIdOrPath = parentPath
        )
    }

    private fun parseRangeEndOffset(rangeHeader: String?): Long {
        val raw = rangeHeader?.trim().orEmpty()
        if (!raw.startsWith("bytes=", ignoreCase = true)) return 0L
        val endStr = raw.substringAfter('-').trim()
        val endByte = endStr.toLongOrNull() ?: return 0L
        return (endByte + 1L).coerceAtLeast(0L)
    }

    private fun escapeDriveQuery(raw: String): String =
        raw.replace("\\", "\\\\").replace("'", "\\'")

    companion object {
        const val DEFAULT_MOUNT_ID = "gdrive_primary"
        private const val SHARED_DRIVES_DIR = "Shared Drives"
        private const val MY_DRIVE_ALIAS = "My Drive"
        private const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
        private const val FILE_FIELDS = "id,name,mimeType,size,modifiedTime,createdTime,trashed,sha1Checksum,sha256Checksum,parents"
    }
}
