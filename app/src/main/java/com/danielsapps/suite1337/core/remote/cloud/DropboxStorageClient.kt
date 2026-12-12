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
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-HTTP Dropbox API v2 client supporting `/files/list_folder` + cursor delta sync,
 * chunked `upload_session` (`start` / `append_v2` / `finish`) for large media, `Range`
 * streaming downloads, and `users/get_space_usage` quota telemetry.
 */
class DropboxStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    oauthCoordinator: OAuth2PkceCoordinator,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val chunkThresholdBytes: Long = ServiceTransferPolicy.DROPBOX_CHUNK_THRESHOLD_BYTES,
    private val chunkSizeBytes: Long = ServiceTransferPolicy.DROPBOX_CHUNK_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID
) : CloudDriveStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.DROPBOX
    override val scheme: String = "dropbox"
    override val providerType: ExplorerProviderType = ExplorerProviderType.DROPBOX
    override val defaultDisplayName: String = "Dropbox"

    private val httpClient = CloudHttpClient(serverConfigRepository, oauthCoordinator)
    private val nodeCache = CloudNodeCache()

    private suspend fun apiBaseUrl(): String {
        val cfg = serverConfigRepository.getConfig(serviceId)
        return cfg.effectiveTier2Url.ifBlank { serviceId.defaultHostedUrl }.trimEnd('/')
    }

    private suspend fun contentBaseUrl(): String {
        val api = apiBaseUrl()
        return when {
            "api.dropboxapi.com" in api -> "https://content.dropboxapi.com/2"
            api.endsWith("/2") -> api.removeSuffix("/2") + "/content/2"
            else -> "$api/content/2"
        }
    }

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val dbxPath = if (normPath == "/") "" else normPath
        val apiBase = apiBaseUrl()
        val (entries, _) = listFolderAllPages(apiBase, dbxPath, recursive = false)
        val hasNomedia = entries.any { it.name == ".nomedia" }
        val result = ArrayList<ExplorerNode>(entries.size)
        for (entry in entries) {
            if (entry.tag == "deleted") continue
            val hidden = entry.name.startsWith(".")
            if (!includeHidden && hidden) continue
            val childPath = ExplorerPathUtils.joinPath(normPath, entry.name)
            val node = entry.toExplorerNode(mountId, scheme, providerType, childPath, hasNomedia && !entry.isFolder)
            nodeCache.put(childPath, CachedCloudNode(node, entry.id.ifBlank { childPath }))
            result += node
        }
        return result
    }

    override suspend fun stat(virtualPath: String): ExplorerNode? {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/") {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = "/",
                name = defaultDisplayName,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        nodeCache.get(normPath)?.let { return it.node }
        val apiBase = apiBaseUrl()
        val payload = ImmichJson.stringify(ImmichJson.obj("path" to normPath))
            .toByteArray(StandardCharsets.UTF_8)
        val resp = try {
            httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files/get_metadata",
                bodyBytes = payload
            )
        } catch (e: CloudHttpException) {
            if (e.statusCode == 409 || e.statusCode == 404) return null
            throw e
        }
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val entry = parseMetadata(obj)
        if (entry.tag == "deleted") return null
        val node = entry.toExplorerNode(mountId, scheme, providerType, normPath)
        nodeCache.put(normPath, CachedCloudNode(node, entry.id.ifBlank { normPath }))
        return node
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream {
        require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val contentBase = contentBaseUrl()
        val permit = transferPolicy.acquirePermit(
            serviceId = serviceId,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = mountId
        )
        var resp: CloudHttpStreamResponse? = null
        try {
            val apiArg = encodeDropboxApiArg(ImmichJson.stringify(ImmichJson.obj("path" to normPath)))
            val headers = LinkedHashMap<String, String>()
            headers["Dropbox-API-Arg"] = apiArg
            if (offsetBytes > 0L) {
                headers["Range"] = "bytes=$offsetBytes-"
            }
            resp = httpClient.openStream(
                serviceId = serviceId,
                method = "POST",
                url = "$contentBase/files/download",
                headers = headers,
                bodyBytes = null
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
        require(!append) { "Dropbox does not support append output streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        return CloudSpoolingOutputStream("dropbox_out_") { tempFile ->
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
        val node = stat(virtualPath) ?: throw IOException("Dropbox file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot open folder as random access: $virtualPath")
        return CloudRangeExplorerRandomAccess(node.sizeBytes) { off -> openInputStream(virtualPath, off) }
    }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        val node = stat(virtualPath) ?: throw IOException("Dropbox file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream Dropbox folder: $virtualPath")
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
        val targetPath = ExplorerPathUtils.joinPath(normParent, cleanName)
        val apiBase = apiBaseUrl()
        val payload = ImmichJson.stringify(
            ImmichJson.obj("path" to targetPath, "autorename" to false)
        ).toByteArray(StandardCharsets.UTF_8)
        val created = try {
            val resp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files/create_folder_v2",
                bodyBytes = payload
            )
            val meta = ImmichJson.parseObjectOrNull(resp.bodyText())?.obj("metadata")
            meta?.let(::parseMetadata)
        } catch (e: CloudHttpException) {
            if (e.statusCode == 409 && "conflict" in e.responseBody.lowercase()) {
                null
            } else throw e
        }
        val node = created?.toExplorerNode(mountId, scheme, providerType, targetPath)
            ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = targetPath,
                name = cleanName,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        nodeCache.put(targetPath, CachedCloudNode(node, created?.id ?: targetPath))
        return node
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val destPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
        val apiBase = apiBaseUrl()
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "from_path" to normPath,
                "to_path" to destPath,
                "allow_shared_folder" to true,
                "autorename" to false
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "POST",
            url = "$apiBase/files/move_v2",
            bodyBytes = payload
        )
        nodeCache.invalidatePath(normPath)
        val meta = ImmichJson.parseObjectOrNull(resp.bodyText())?.obj("metadata")?.let(::parseMetadata)
        val node = meta?.toExplorerNode(mountId, scheme, providerType, destPath)
            ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        nodeCache.put(destPath, CachedCloudNode(node, meta?.id ?: destPath))
        return node
    }

    override suspend fun moveOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = dropboxServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)

    override suspend fun copyOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = dropboxServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = true)

    private suspend fun dropboxServerMoveOrCopy(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        isCopy: Boolean
    ): ExplorerNode? {
        if (sourceClient.mountId != mountId) return null
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
        if (normSrc == "/") return null
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return null }
        )
        val destPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (!isCopy && normSrc == destPath) return stat(destPath)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, destPath)) {
            throw IOException("Cannot ${if (isCopy) "copy" else "move"} a folder into itself or a subfolder.")
        }
        if (overwrite) {
            if (stat(destPath) != null) delete(destPath, recursive = true)
        } else if (stat(destPath) != null) {
            throw IOException("Target already exists: $cleanName")
        }
        val apiBase = apiBaseUrl()
        val endpoint = if (isCopy) "$apiBase/files/copy_v2" else "$apiBase/files/move_v2"
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "from_path" to normSrc,
                "to_path" to destPath,
                "allow_shared_folder" to true,
                "autorename" to false
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "POST",
            url = endpoint,
            bodyBytes = payload
        )
        if (!isCopy) nodeCache.invalidatePath(normSrc)
        val meta = ImmichJson.parseObjectOrNull(resp.bodyText())?.obj("metadata")?.let(::parseMetadata)
        val node = meta?.toExplorerNode(mountId, scheme, providerType, destPath)
            ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        nodeCache.put(destPath, CachedCloudNode(node, meta?.id ?: destPath))
        return node
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/") return false
        val apiBase = apiBaseUrl()
        val payload = ImmichJson.stringify(ImmichJson.obj("path" to normPath))
            .toByteArray(StandardCharsets.UTF_8)
        return try {
            httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files/delete_v2",
                bodyBytes = payload
            )
            nodeCache.invalidatePath(normPath)
            true
        } catch (e: CloudHttpException) {
            if (e.statusCode == 409 || e.statusCode == 404) {
                nodeCache.invalidatePath(normPath)
                false
            } else throw e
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
        val syncRes = uploadInternal(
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
        val targetPath = ExplorerPathUtils.joinPath(normParent, fileName)
        val node = RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = targetPath,
            name = fileName,
            isDirectory = false,
            sizeBytes = syncRes.item.sizeBytes,
            lastModifiedMs = syncRes.item.lastModifiedMs,
            mimeType = mimeType
        )
        return RemoteUploadOutcome(
            node = node,
            bytesUploaded = syncRes.bytesUploaded,
            activeTierLabel = syncRes.activeTierLabel ?: "Dropbox",
            wasChunked = syncRes.bytesUploaded > chunkThresholdBytes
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
        val targetPath = ExplorerPathUtils.joinPath(normParent, cleanName)
        val contentBase = contentBaseUrl()
        val mode = if (metadata.overwriteExisting) "overwrite" else "add"

        val totalBytes = metadata.totalBytes
        var uploadedBytes = 0L
        val uploadedMeta: DropboxEntry?

        if (totalBytes in 0L..chunkThresholdBytes) {
            val payload = input.readBytes()
            uploadedBytes = payload.size.toLong()
            val argJson = ImmichJson.stringify(
                ImmichJson.obj(
                    "path" to targetPath,
                    "mode" to mode,
                    "autorename" to !metadata.overwriteExisting,
                    "mute" to false
                )
            )
            val resp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$contentBase/files/upload",
                headers = mapOf(
                    "Content-Type" to "application/octet-stream",
                    "Dropbox-API-Arg" to encodeDropboxApiArg(argJson)
                ),
                bodyBytes = payload,
                readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, uploadedBytes).toInt()
            )
            onProgress(uploadedBytes, uploadedBytes)
            uploadedMeta = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseMetadata)
        } else {
            val safeChunk = chunkSizeBytes.coerceIn(256L * 1024L, 64L * 1024L * 1024L).toInt()
            val buf = ByteArray(safeChunk)
            var sessionId: String? = null
            while (true) {
                if (isCancelled()) throw CancellationException("Dropbox upload cancelled")
                val filled = CloudStreamHelpers.readChunk(input, buf)
                if (filled == 0) break
                val chunkBytes = if (filled == buf.size) buf else buf.copyOf(filled)
                if (sessionId == null) {
                    val startArg = encodeDropboxApiArg(ImmichJson.stringify(ImmichJson.obj("close" to false)))
                    val startResp = httpClient.requestBytes(
                        serviceId = serviceId,
                        method = "POST",
                        url = "$contentBase/files/upload_session/start",
                        headers = mapOf(
                            "Content-Type" to "application/octet-stream",
                            "Dropbox-API-Arg" to startArg
                        ),
                        bodyBytes = chunkBytes,
                        readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, filled.toLong()).toInt()
                    )
                    sessionId = ImmichJson.parseObjectOrNull(startResp.bodyText())?.nonBlankString("session_id")
                        ?: throw IOException("Dropbox upload_session/start missing session_id")
                } else {
                    val appendArg = encodeDropboxApiArg(
                        ImmichJson.stringify(
                            ImmichJson.obj(
                                "cursor" to ImmichJson.obj(
                                    "session_id" to sessionId,
                                    "offset" to uploadedBytes
                                ),
                                "close" to false
                            )
                        )
                    )
                    httpClient.requestBytes(
                        serviceId = serviceId,
                        method = "POST",
                        url = "$contentBase/files/upload_session/append_v2",
                        headers = mapOf(
                            "Content-Type" to "application/octet-stream",
                            "Dropbox-API-Arg" to appendArg
                        ),
                        bodyBytes = chunkBytes,
                        readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, filled.toLong()).toInt()
                    )
                }
                uploadedBytes += filled
                onProgress(uploadedBytes, if (totalBytes > 0L) totalBytes else uploadedBytes)
                metadata.onSessionCheckpoint?.invoke(uploadedBytes, sessionId, System.currentTimeMillis())
                if (filled < buf.size) break
            }

            if (sessionId == null) {
                val startArg = encodeDropboxApiArg(ImmichJson.stringify(ImmichJson.obj("close" to false)))
                val startResp = httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "POST",
                    url = "$contentBase/files/upload_session/start",
                    headers = mapOf(
                        "Content-Type" to "application/octet-stream",
                        "Dropbox-API-Arg" to startArg
                    ),
                    bodyBytes = ByteArray(0)
                )
                sessionId = ImmichJson.parseObjectOrNull(startResp.bodyText())?.nonBlankString("session_id")
                    ?: throw IOException("Dropbox upload_session/start missing session_id")
            }

            val finishArg = encodeDropboxApiArg(
                ImmichJson.stringify(
                    ImmichJson.obj(
                        "cursor" to ImmichJson.obj(
                            "session_id" to sessionId,
                            "offset" to uploadedBytes
                        ),
                        "commit" to ImmichJson.obj(
                            "path" to targetPath,
                            "mode" to mode,
                            "autorename" to !metadata.overwriteExisting,
                            "mute" to false
                        )
                    )
                )
            )
            val finishResp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$contentBase/files/upload_session/finish",
                headers = mapOf(
                    "Content-Type" to "application/octet-stream",
                    "Dropbox-API-Arg" to finishArg
                ),
                bodyBytes = ByteArray(0)
            )
            uploadedMeta = ImmichJson.parseObjectOrNull(finishResp.bodyText())?.let(::parseMetadata)
        }

        if (uploadedBytes > 0L) {
            quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = uploadedBytes)
        }
        val item = uploadedMeta?.toSyncItem(serviceId.id, normParent) ?: SyncRemoteItem(
            providerId = serviceId.id,
            remoteId = targetPath,
            path = targetPath,
            name = cleanName,
            kind = SyncItemKind.FILE,
            sizeBytes = uploadedBytes,
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = metadata.mimeType,
            parentIdOrPath = normParent
        )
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
                    mimeType = metadata.mimeType
                ),
                remoteId = item.remoteId
            )
        )
        SyncUploadResult(
            item = item,
            bytesUploaded = uploadedBytes,
            activeTierLabel = if (uploadedBytes > chunkThresholdBytes) "Dropbox (Chunked Session)" else "Dropbox"
        )
    }

    override suspend fun listSyncChangesOrChildren(request: SyncListingRequest): SyncListingPage {
        val apiBase = apiBaseUrl()
        val cursor = request.cursorOrChangeToken?.takeIf { it.isNotBlank() }
        if (cursor != null) {
            val (entries, nextCursor) = continueListFolderAll(apiBase, cursor)
            val items = ArrayList<SyncRemoteItem>(entries.size)
            val changes = ArrayList<SyncChangeRecord>(entries.size)
            for (e in entries) {
                if (e.tag == "deleted") {
                    changes += SyncChangeRecord(
                        changeType = SyncChangeType.DELETED,
                        remoteId = e.id.ifBlank { e.pathDisplay },
                        path = e.pathDisplay.ifBlank { "/${e.name}" },
                        item = null,
                        changedAtMs = e.modifiedMs
                    )
                } else {
                    val parent = ExplorerPathUtils.parentPath(e.pathDisplay.ifBlank { "/${e.name}" }, "/") ?: "/"
                    val item = e.toSyncItem(serviceId.id, parent)
                    items += item
                    changes += SyncChangeRecord(
                        changeType = SyncChangeType.UPSERT,
                        remoteId = item.remoteId,
                        path = item.path,
                        item = item,
                        changedAtMs = item.lastModifiedMs
                    )
                }
            }
            return SyncListingPage(
                items = items,
                changes = changes,
                nextChangeToken = nextCursor,
                isDeltaResult = true
            )
        }

        val normParent = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
        val dbxPath = if (normParent == "/") "" else normParent
        val (entries, nextCursor) = listFolderAllPages(apiBase, dbxPath, recursive = request.recursive)
        val items = entries.filter { it.tag != "deleted" && (request.includeHidden || !it.name.startsWith(".")) }
            .map { e ->
                val parent = ExplorerPathUtils.parentPath(e.pathDisplay.ifBlank { ExplorerPathUtils.joinPath(normParent, e.name) }, "/") ?: "/"
                e.toSyncItem(serviceId.id, parent)
            }
        return SyncListingPage(
            items = items,
            nextChangeToken = nextCursor,
            isDeltaResult = false
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val apiBase = apiBaseUrl()
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "POST",
            url = "$apiBase/users/get_space_usage",
            headers = mapOf("Content-Type" to "application/json"),
            bodyBytes = "null".toByteArray(StandardCharsets.UTF_8)
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val used = obj.long("used") ?: 0L
        val allocated = obj.obj("allocation")?.long("allocated")?.takeIf { it > 0L }
        val available = allocated?.let { (it - used).coerceAtLeast(0L) }
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = serviceId,
            usedBytes = used,
            totalBytes = allocated,
            availableBytes = available,
            note = "Dropbox Quota"
        )
        return ExplorerStorageQuota(
            totalBytes = allocated ?: used,
            usedBytes = used,
            availableBytes = available ?: 0L
        )
    }

    override fun evictConnections() {
        nodeCache.clear()
    }

    private suspend fun listFolderAllPages(
        apiBase: String,
        dbxPath: String,
        recursive: Boolean
    ): Pair<List<DropboxEntry>, String?> {
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "path" to dbxPath,
                "recursive" to recursive,
                "include_deleted" to false,
                "limit" to 2000
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val firstResp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "POST",
            url = "$apiBase/files/list_folder",
            bodyBytes = payload
        )
        val firstObj = ImmichJson.parseObjectOrNull(firstResp.bodyText())
            ?: throw IOException("Invalid Dropbox list_folder response")
        val collected = mutableListOf<DropboxEntry>()
        firstObj.array("entries")?.objects()?.forEach { collected += parseMetadata(it) }
        var cursor = firstObj.nonBlankString("cursor")
        var hasMore = firstObj.boolean("has_more") == true
        while (hasMore && !cursor.isNullOrBlank()) {
            val contResp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files/list_folder/continue",
                bodyBytes = ImmichJson.stringify(ImmichJson.obj("cursor" to cursor)).toByteArray(StandardCharsets.UTF_8)
            )
            val contObj = ImmichJson.parseObjectOrNull(contResp.bodyText()) ?: break
            contObj.array("entries")?.objects()?.forEach { collected += parseMetadata(it) }
            cursor = contObj.nonBlankString("cursor") ?: cursor
            hasMore = contObj.boolean("has_more") == true
        }
        return collected to cursor
    }

    private suspend fun continueListFolderAll(
        apiBase: String,
        initialCursor: String
    ): Pair<List<DropboxEntry>, String> {
        val collected = mutableListOf<DropboxEntry>()
        var cursor = initialCursor
        var hasMore = true
        while (hasMore) {
            val resp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$apiBase/files/list_folder/continue",
                bodyBytes = ImmichJson.stringify(ImmichJson.obj("cursor" to cursor)).toByteArray(StandardCharsets.UTF_8)
            )
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                ?: throw IOException("Invalid Dropbox list_folder/continue response")
            obj.array("entries")?.objects()?.forEach { collected += parseMetadata(it) }
            cursor = obj.nonBlankString("cursor") ?: cursor
            hasMore = obj.boolean("has_more") == true
        }
        return collected to cursor
    }

    private data class DropboxEntry(
        val tag: String,
        val id: String,
        val name: String,
        val pathDisplay: String,
        val sizeBytes: Long,
        val modifiedMs: Long,
        val rev: String?,
        val contentHash: String?
    ) {
        val isFolder: Boolean get() = tag == "folder"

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
            lastModifiedMs = modifiedMs,
            hasNomediaSentinel = hasNomediaSentinel
        )

        fun toSyncItem(providerId: String, parentPath: String): SyncRemoteItem {
            val cleanPath = pathDisplay.takeIf { it.startsWith("/") }
                ?: ExplorerPathUtils.joinPath(parentPath, name)
            return SyncRemoteItem(
                providerId = providerId,
                remoteId = id.ifBlank { cleanPath },
                path = cleanPath,
                name = name,
                kind = if (isFolder) SyncItemKind.FOLDER else SyncItemKind.FILE,
                sizeBytes = if (isFolder) 0L else sizeBytes,
                lastModifiedMs = modifiedMs,
                createdAtMs = modifiedMs,
                mimeType = ExplorerPathUtils.guessMimeType(name, isFolder),
                checksumSha256 = contentHash,
                etagOrRevision = rev,
                parentIdOrPath = parentPath
            )
        }
    }

    private fun parseMetadata(obj: ImmichJsonObject): DropboxEntry {
        val tag = obj.nonBlankString(".tag") ?: "file"
        val pathDisplay = obj.nonBlankString("path_display") ?: obj.nonBlankString("path_lower").orEmpty()
        val name = obj.nonBlankString("name") ?: pathDisplay.substringAfterLast('/')
        val modified = ImmichJson.parseIsoTimestampMs(obj.string("server_modified"))
            .takeIf { it > 0L }
            ?: ImmichJson.parseIsoTimestampMs(obj.string("client_modified"))
        return DropboxEntry(
            tag = tag,
            id = obj.nonBlankString("id").orEmpty(),
            name = name,
            pathDisplay = pathDisplay,
            sizeBytes = obj.long("size") ?: 0L,
            modifiedMs = modified,
            rev = obj.nonBlankString("rev"),
            contentHash = obj.nonBlankString("content_hash")
        )
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "dropbox_primary"

        /**
         * Dropbox requires `Dropbox-API-Arg` header JSON to contain strict 7-bit printable ASCII,
         * escaping any character `>= 0x7F` or `< 0x20` as `\uXXXX`.
         */
        fun encodeDropboxApiArg(json: String): String = buildString(json.length) {
            for (ch in json) {
                if (ch.code < 0x20 || ch.code > 0x7E) {
                    append("\\u%04x".format(ch.code))
                } else {
                    append(ch)
                }
            }
        }
    }
}
