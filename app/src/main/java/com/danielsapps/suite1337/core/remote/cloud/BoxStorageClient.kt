package com.danielsapps.suite1337.core.remote.cloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.immich.ImmichJsonElement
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

/**
 * Pure-HTTP Box REST API v2.0 client supporting paginated `/folders/{id}/items` browsing,
 * chunked `/files/upload_sessions` (`part_size`, SHA-1 `Digest` headers, `commit`, `abort`),
 * `/events` stream-position deltas, `Range` streaming downloads, and `/users/me` quota meters.
 */
class BoxStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    oauthCoordinator: OAuth2PkceCoordinator,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val chunkThresholdBytes: Long = ServiceTransferPolicy.BOX_CHUNK_THRESHOLD_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID
) : CloudDriveStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.BOX
    override val scheme: String = "box"
    override val providerType: ExplorerProviderType = ExplorerProviderType.BOX
    override val defaultDisplayName: String = "Box"

    private val httpClient = CloudHttpClient(serverConfigRepository, oauthCoordinator)
    private val nodeCache = CloudNodeCache()

    private suspend fun apiBaseUrl(): String {
        val cfg = serverConfigRepository.getConfig(serviceId)
        return cfg.effectiveTier2Url.ifBlank { serviceId.defaultHostedUrl }.trimEnd('/')
    }

    private suspend fun uploadBaseUrl(): String {
        val api = apiBaseUrl()
        return when {
            "api.box.com" in api -> "https://upload.box.com/api/2.0"
            api.endsWith("/2.0") -> api.removeSuffix("/2.0") + "/upload/2.0"
            else -> "$api/upload/2.0"
        }
    }

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val folderId = resolveFolderId(apiBase, normPath)
            ?: throw IOException("Box folder not found: $normPath")
        val entries = fetchFolderItemsPaginated(apiBase, folderId)
        val hasNomedia = entries.any { it.name == ".nomedia" }
        val result = ArrayList<ExplorerNode>(entries.size)
        for (entry in entries) {
            val hidden = entry.name.startsWith(".")
            if (!includeHidden && hidden) continue
            val childPath = ExplorerPathUtils.joinPath(normPath, entry.name)
            val node = entry.toExplorerNode(mountId, scheme, providerType, childPath, hasNomedia && !entry.isFolder)
            nodeCache.put(childPath, CachedCloudNode(node, entry.id, etag = entry.etag, sha1 = entry.sha1))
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
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val parentId = resolveFolderId(apiBase, parentPath) ?: return null
        val targetName = normPath.substringAfterLast('/')
        val match = fetchFolderItemsPaginated(apiBase, parentId).firstOrNull { it.name == targetName }
            ?: return null
        val node = match.toExplorerNode(mountId, scheme, providerType, normPath)
        nodeCache.put(normPath, CachedCloudNode(node, match.id, etag = match.etag, sha1 = match.sha1))
        return node
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream {
        require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val cached = resolveCachedEntry(apiBase, normPath)
            ?: throw IOException("Box file not found: $virtualPath")
        if (cached.node.isDirectory) {
            throw IOException("Cannot stream Box folder: $virtualPath")
        }
        val permit = transferPolicy.acquirePermit(
            serviceId = serviceId,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = mountId
        )
        var resp: CloudHttpStreamResponse? = null
        try {
            val url = "$apiBase/files/${CloudStreamHelpers.percentEncode(cached.remoteId)}/content"
            val headers = if (offsetBytes > 0L) {
                mapOf("Range" to "bytes=$offsetBytes-")
            } else emptyMap()
            resp = httpClient.openStream(serviceId, "GET", url, headers = headers)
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
        require(!append) { "Box does not support append output streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        return CloudSpoolingOutputStream("box_out_") { tempFile ->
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
        val node = stat(virtualPath) ?: throw IOException("Box file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot open folder as random access: $virtualPath")
        return CloudRangeExplorerRandomAccess(node.sizeBytes) { off -> openInputStream(virtualPath, off) }
    }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        val node = stat(virtualPath) ?: throw IOException("Box file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream Box folder: $virtualPath")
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
        val parentId = ensureFolderChain(apiBase, normParent)
        val existing = fetchFolderItemsPaginated(apiBase, parentId).firstOrNull { it.name == cleanName && it.isFolder }
        val created = existing ?: run {
            val body = ImmichJson.stringify(
                ImmichJson.obj(
                    "name" to cleanName,
                    "parent" to ImmichJson.obj("id" to parentId)
                )
            ).toByteArray(StandardCharsets.UTF_8)
            val resp = httpClient.requestBytes(serviceId, "POST", "$apiBase/folders", bodyBytes = body)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                ?: throw IOException("Invalid Box folder creation response")
            parseBoxItem(obj)
        }
        val node = created.toExplorerNode(mountId, scheme, providerType, targetPath)
        nodeCache.put(targetPath, CachedCloudNode(node, created.id, etag = created.etag))
        return node
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val entry = resolveCachedEntry(apiBase, normPath)
            ?: throw IOException("Box item not found: $virtualPath")
        val endpoint = if (entry.node.isDirectory) {
            "$apiBase/folders/${CloudStreamHelpers.percentEncode(entry.remoteId)}"
        } else {
            "$apiBase/files/${CloudStreamHelpers.percentEncode(entry.remoteId)}"
        }
        val payload = ImmichJson.stringify(ImmichJson.obj("name" to cleanName))
            .toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(serviceId, "PUT", endpoint, bodyBytes = payload)
        nodeCache.invalidatePath(normPath)
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val newPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
        val updated = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseBoxItem)
        val node = updated?.toExplorerNode(mountId, scheme, providerType, newPath)
            ?: entry.node.copy(path = newPath, name = cleanName)
        nodeCache.put(newPath, CachedCloudNode(node, updated?.id ?: entry.remoteId, etag = updated?.etag))
        return node
    }

    override suspend fun moveOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = boxServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)

    override suspend fun copyOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = boxServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = true)

    private suspend fun boxServerMoveOrCopy(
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
        val apiBase = apiBaseUrl()
        val entry = resolveCachedEntry(apiBase, normSrc) ?: return null
        val dstParentId = resolveFolderId(apiBase, normDstParent) ?: return null
        if (overwrite) {
            resolveCachedEntry(apiBase, destPath)?.let { delete(destPath, recursive = true) }
        } else if (resolveCachedEntry(apiBase, destPath) != null) {
            throw IOException("Target already exists: $cleanName")
        }
        val kindSegment = if (entry.node.isDirectory) "folders" else "files"
        val endpoint = if (isCopy) {
            "$apiBase/$kindSegment/${CloudStreamHelpers.percentEncode(entry.remoteId)}/copy"
        } else {
            "$apiBase/$kindSegment/${CloudStreamHelpers.percentEncode(entry.remoteId)}"
        }
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "name" to cleanName,
                "parent" to ImmichJson.obj("id" to dstParentId)
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = if (isCopy) "POST" else "PUT",
            url = endpoint,
            bodyBytes = payload
        )
        if (!isCopy) nodeCache.invalidatePath(normSrc)
        val updated = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseBoxItem)
        val node = updated?.toExplorerNode(mountId, scheme, providerType, destPath)
            ?: entry.node.copy(path = destPath, name = cleanName)
        nodeCache.put(destPath, CachedCloudNode(node, updated?.id ?: entry.remoteId, etag = updated?.etag))
        return node
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/") return false
        val apiBase = apiBaseUrl()
        val entry = resolveCachedEntry(apiBase, normPath) ?: return false
        val url = if (entry.node.isDirectory) {
            "$apiBase/folders/${CloudStreamHelpers.percentEncode(entry.remoteId)}?recursive=$recursive"
        } else {
            "$apiBase/files/${CloudStreamHelpers.percentEncode(entry.remoteId)}"
        }
        return try {
            httpClient.requestBytes(serviceId, "DELETE", url)
            nodeCache.invalidatePath(normPath)
            true
        } catch (e: CloudHttpException) {
            if (e.statusCode == 404) {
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
            activeTierLabel = syncRes.activeTierLabel ?: "Box",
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
        val apiBase = apiBaseUrl()
        val uploadBase = uploadBaseUrl()
        val parentFolderId = ensureFolderChain(apiBase, normParent)

        val existing = fetchFolderItemsPaginated(apiBase, parentFolderId).firstOrNull { it.name == cleanName }
        if (existing != null && !metadata.overwriteExisting) {
            throw IOException("Box file already exists: $targetPath")
        }
        val existingFileId = existing?.takeIf { !it.isFolder }?.id

        var spooledFile: File? = null
        val knownTotalBytes: Long
        val activeInput: InputStream
        if (metadata.totalBytes >= 0L) {
            knownTotalBytes = metadata.totalBytes
            activeInput = input
        } else {
            val tmp = withContext(Dispatchers.IO) {
                File.createTempFile("box_up_", ".tmp").also { f ->
                    f.outputStream().buffered().use { out -> input.copyTo(out) }
                }
            }
            spooledFile = tmp
            knownTotalBytes = tmp.length()
            activeInput = tmp.inputStream().buffered()
        }

        try {
            var uploadedBytes = 0L
            val uploadedBoxItem: BoxItem?

            if (knownTotalBytes <= chunkThresholdBytes) {
                val payload = withContext(Dispatchers.IO) { activeInput.readBytes() }
                uploadedBytes = payload.size.toLong()
                val boundary = "----Suite1337Box${UUID.randomUUID().toString().replace("-", "")}"
                val attributesJson = ImmichJson.stringify(
                    ImmichJson.obj(
                        "name" to cleanName,
                        "parent" to ImmichJson.obj("id" to parentFolderId)
                    )
                )
                val bodyOut = ByteArrayOutputStream()
                bodyOut.write("--$boundary\r\n".toByteArray(StandardCharsets.US_ASCII))
                bodyOut.write("Content-Disposition: form-data; name=\"attributes\"\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                bodyOut.write(attributesJson.toByteArray(StandardCharsets.UTF_8))
                bodyOut.write("\r\n--$boundary\r\n".toByteArray(StandardCharsets.US_ASCII))
                val escapedName = cleanName.replace("\"", "_")
                val partMime = metadata.mimeType.ifBlank { "application/octet-stream" }
                bodyOut.write(
                    "Content-Disposition: form-data; name=\"file\"; filename=\"$escapedName\"\r\nContent-Type: $partMime\r\n\r\n"
                        .toByteArray(StandardCharsets.UTF_8)
                )
                bodyOut.write(payload)
                bodyOut.write("\r\n--$boundary--\r\n".toByteArray(StandardCharsets.US_ASCII))

                val url = if (existingFileId != null) {
                    "$uploadBase/files/${CloudStreamHelpers.percentEncode(existingFileId)}/content"
                } else {
                    "$uploadBase/files/content"
                }
                val resp = httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "POST",
                    url = url,
                    headers = mapOf("Content-Type" to "multipart/form-data; boundary=$boundary"),
                    bodyBytes = bodyOut.toByteArray(),
                    readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, uploadedBytes).toInt()
                )
                onProgress(uploadedBytes, uploadedBytes)
                uploadedBoxItem = ImmichJson.parseObjectOrNull(resp.bodyText())
                    ?.array("entries")?.objects()?.firstOrNull()?.let(::parseBoxItem)
            } else {
                val sessionCreateUrl = if (existingFileId != null) {
                    "$uploadBase/files/${CloudStreamHelpers.percentEncode(existingFileId)}/upload_sessions"
                } else {
                    "$uploadBase/files/upload_sessions"
                }
                val createBody = if (existingFileId != null) {
                    ImmichJson.stringify(ImmichJson.obj("file_size" to knownTotalBytes, "file_name" to cleanName))
                } else {
                    ImmichJson.stringify(
                        ImmichJson.obj(
                            "folder_id" to parentFolderId,
                            "file_size" to knownTotalBytes,
                            "file_name" to cleanName
                        )
                    )
                }.toByteArray(StandardCharsets.UTF_8)

                val createResp = httpClient.requestBytes(serviceId, "POST", sessionCreateUrl, bodyBytes = createBody)
                val sessionObj = ImmichJson.parseObjectOrNull(createResp.bodyText())
                    ?: throw IOException("Invalid Box upload session response")
                val sessionId = sessionObj.nonBlankString("id")
                    ?: throw IOException("Box upload session missing id")
                val partSize = (sessionObj.long("part_size") ?: DEFAULT_BOX_PART_SIZE)
                    .coerceIn(256L * 1024L, 64L * 1024L * 1024L).toInt()
                val endpoints = sessionObj.obj("session_endpoints")
                val uploadPartUrl = endpoints?.nonBlankString("upload_part")
                    ?: "$uploadBase/files/upload_sessions/$sessionId"
                val commitUrl = endpoints?.nonBlankString("commit")
                    ?: "$uploadBase/files/upload_sessions/$sessionId/commit"
                val abortUrl = endpoints?.nonBlankString("abort")
                    ?: "$uploadBase/files/upload_sessions/$sessionId"

                val fullFileDigest = MessageDigest.getInstance("SHA-1")
                val uploadedParts = mutableListOf<ImmichJsonElement>()
                val buf = ByteArray(partSize)
                var offset = 0L

                try {
                    while (offset < knownTotalBytes) {
                        if (isCancelled()) throw CancellationException("Box upload cancelled")
                        val filled = CloudStreamHelpers.readChunk(activeInput, buf)
                        if (filled == 0) break
                        val partBytes = if (filled == buf.size) buf else buf.copyOf(filled)
                        fullFileDigest.update(partBytes)
                        val partSha1Base64 = Base64.getEncoder().encodeToString(
                            MessageDigest.getInstance("SHA-1").digest(partBytes)
                        )
                        val endByte = offset + filled - 1
                        val partResp = httpClient.requestBytes(
                            serviceId = serviceId,
                            method = "PUT",
                            url = uploadPartUrl,
                            headers = mapOf(
                                "Content-Type" to "application/octet-stream",
                                "Content-Range" to "bytes $offset-$endByte/$knownTotalBytes",
                                "Digest" to "sha=$partSha1Base64"
                            ),
                            bodyBytes = partBytes,
                            readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, filled.toLong()).toInt()
                        )
                        val partObj = ImmichJson.parseObjectOrNull(partResp.bodyText())?.obj("part")
                            ?: ImmichJson.obj(
                                "part_id" to uploadedParts.size.toString(),
                                "offset" to offset,
                                "size" to filled,
                                "sha1" to partSha1Base64
                            )
                        uploadedParts += partObj
                        offset += filled
                        onProgress(offset, knownTotalBytes)
                        metadata.onSessionCheckpoint?.invoke(offset, sessionId, System.currentTimeMillis())
                    }

                    val fullSha1Base64 = Base64.getEncoder().encodeToString(fullFileDigest.digest())
                    val commitBody = ImmichJson.stringify(ImmichJson.obj("parts" to uploadedParts))
                        .toByteArray(StandardCharsets.UTF_8)
                    val commitResp = httpClient.requestBytes(
                        serviceId = serviceId,
                        method = "POST",
                        url = commitUrl,
                        headers = mapOf(
                            "Content-Type" to "application/json",
                            "Digest" to "sha=$fullSha1Base64"
                        ),
                        bodyBytes = commitBody
                    )
                    uploadedBytes = offset
                    uploadedBoxItem = ImmichJson.parseObjectOrNull(commitResp.bodyText())
                        ?.array("entries")?.objects()?.firstOrNull()?.let(::parseBoxItem)
                } catch (t: Throwable) {
                    runCatching { httpClient.requestBytes(serviceId, "DELETE", abortUrl) }
                    throw t
                }
            }

            if (uploadedBytes > 0L) {
                quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = uploadedBytes)
            }
            val item = uploadedBoxItem?.toSyncItem(serviceId.id, normParent) ?: SyncRemoteItem(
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
                    remoteId = item.remoteId,
                    sha1 = item.checksumSha1
                )
            )
            SyncUploadResult(
                item = item,
                bytesUploaded = uploadedBytes,
                activeTierLabel = if (uploadedBytes > chunkThresholdBytes) "Box (Chunked Session)" else "Box"
            )
        } finally {
            if (spooledFile != null) {
                runCatching { activeInput.close() }
                runCatching { spooledFile.delete() }
            }
        }
    }

    override suspend fun listSyncChangesOrChildren(request: SyncListingRequest): SyncListingPage {
        val apiBase = apiBaseUrl()
        val cursor = request.cursorOrChangeToken?.takeIf { it.isNotBlank() }
        if (cursor != null) {
            val url = "$apiBase/events?stream_type=changes&stream_position=${CloudStreamHelpers.percentEncode(cursor)}&limit=${request.pageSize.coerceIn(1, 500)}"
            val resp = httpClient.requestBytes(serviceId, "GET", url)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                ?: throw IOException("Invalid Box events response")
            val nextPos = obj.nonBlankString("next_stream_position")
                ?: obj.long("next_stream_position")?.toString()
                ?: cursor
            val entries = obj.array("entries")?.objects().orEmpty()
            val items = mutableListOf<SyncRemoteItem>()
            val changes = mutableListOf<SyncChangeRecord>()
            for (evt in entries) {
                val eventType = evt.nonBlankString("event_type").orEmpty()
                val source = evt.obj("source") ?: continue
                val parsed = parseBoxItem(source)
                val changedAt = ImmichJson.parseIsoTimestampMs(evt.string("created_at"))
                    .takeIf { it > 0L } ?: parsed.modifiedAtMs
                if (eventType.contains("DELETE", true) || eventType.contains("TRASH", true)) {
                    changes += SyncChangeRecord(
                        changeType = SyncChangeType.DELETED,
                        remoteId = parsed.id,
                        path = "/${parsed.name}",
                        item = null,
                        changedAtMs = changedAt
                    )
                } else {
                    val syncItem = parsed.toSyncItem(serviceId.id, "/")
                    items += syncItem
                    changes += SyncChangeRecord(
                        changeType = SyncChangeType.UPSERT,
                        remoteId = parsed.id,
                        path = syncItem.path,
                        item = syncItem,
                        changedAtMs = changedAt
                    )
                }
            }
            return SyncListingPage(
                items = items,
                changes = changes,
                nextChangeToken = nextPos,
                isDeltaResult = true
            )
        }

        val normParent = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
        val children = listDirectory(normParent, includeHidden = request.includeHidden)
        val collected = ArrayList<SyncRemoteItem>(children.size)
        children.forEach { collected += it.toSyncRemoteItem(normParent) }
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
        val streamPos = runCatching {
            val resp = httpClient.requestBytes(serviceId, "GET", "$apiBase/events?stream_position=now")
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
            obj?.nonBlankString("next_stream_position") ?: obj?.long("next_stream_position")?.toString()
        }.getOrNull()

        return SyncListingPage(
            items = collected,
            nextChangeToken = streamPos,
            isDeltaResult = false
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val apiBase = apiBaseUrl()
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "GET",
            url = "$apiBase/users/me?fields=id,name,login,space_amount,space_used"
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val used = obj.long("space_used") ?: 0L
        val rawAmount = obj.long("space_amount")
        val total = rawAmount?.takeIf { it in 1L until UNLIMITED_SENTINEL_BYTES }
        val available = total?.let { (it - used).coerceAtLeast(0L) }
        val login = obj.nonBlankString("login")
        val note = if (login != null) "Box ($login)" else "Box Quota"
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = serviceId,
            usedBytes = used,
            totalBytes = total,
            availableBytes = available,
            note = note
        )
        return ExplorerStorageQuota(
            totalBytes = total ?: used,
            usedBytes = used,
            availableBytes = available ?: 0L
        )
    }

    override fun evictConnections() {
        nodeCache.clear()
    }

    private suspend fun fetchFolderItemsPaginated(apiBase: String, folderId: String): List<BoxItem> {
        val items = mutableListOf<BoxItem>()
        var offset = 0
        val limit = 1000
        while (true) {
            val url = "$apiBase/folders/${CloudStreamHelpers.percentEncode(folderId)}/items" +
                "?fields=id,type,name,size,modified_at,created_at,sha1,etag&limit=$limit&offset=$offset"
            val resp = httpClient.requestBytes(serviceId, "GET", url)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: break
            val entries = obj.array("entries")?.objects().orEmpty()
            entries.forEach { items += parseBoxItem(it) }
            val totalCount = obj.int("total_count") ?: items.size
            offset += entries.size
            if (entries.isEmpty() || offset >= totalCount) break
        }
        return items
    }

    private suspend fun resolveFolderId(apiBase: String, normPath: String): String? {
        if (normPath == "/") return ROOT_FOLDER_ID
        nodeCache.get(normPath)?.takeIf { it.node.isDirectory }?.let { return it.remoteId }
        val segments = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var currentId = ROOT_FOLDER_ID
        var running = ""
        for (seg in segments) {
            running = "$running/$seg"
            val cached = nodeCache.get(running)?.takeIf { it.node.isDirectory }
            if (cached != null) {
                currentId = cached.remoteId
                continue
            }
            val found = fetchFolderItemsPaginated(apiBase, currentId)
                .firstOrNull { it.name == seg && it.isFolder }
                ?: return null
            currentId = found.id
            nodeCache.put(
                running,
                CachedCloudNode(found.toExplorerNode(mountId, scheme, providerType, running), found.id, etag = found.etag)
            )
        }
        return currentId
    }

    private suspend fun ensureFolderChain(apiBase: String, normPath: String): String {
        if (normPath == "/") return ROOT_FOLDER_ID
        resolveFolderId(apiBase, normPath)?.let { return it }
        val segments = normPath.trim('/').split('/').filter { it.isNotEmpty() }
        var currentId = ROOT_FOLDER_ID
        var running = ""
        for (seg in segments) {
            val parentPath = running.ifBlank { "/" }
            running = "$running/$seg"
            val existing = resolveFolderId(apiBase, running)
            if (existing != null) {
                currentId = existing
            } else {
                createDirectory(parentPath, seg)
                currentId = nodeCache.get(running)?.remoteId
                    ?: resolveFolderId(apiBase, running)
                    ?: throw IOException("Box folder missing after create: $running")
            }
        }
        return currentId
    }

    private suspend fun resolveCachedEntry(apiBase: String, normPath: String): CachedCloudNode? {
        nodeCache.get(normPath)?.let { return it }
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val parentId = resolveFolderId(apiBase, parentPath) ?: return null
        val targetName = normPath.substringAfterLast('/')
        val found = fetchFolderItemsPaginated(apiBase, parentId).firstOrNull { it.name == targetName }
            ?: return null
        val node = found.toExplorerNode(mountId, scheme, providerType, normPath)
        return CachedCloudNode(node, found.id, etag = found.etag, sha1 = found.sha1).also {
            nodeCache.put(normPath, it)
        }
    }

    private data class BoxItem(
        val id: String,
        val type: String,
        val name: String,
        val sizeBytes: Long,
        val modifiedAtMs: Long,
        val createdAtMs: Long,
        val sha1: String?,
        val etag: String?
    ) {
        val isFolder: Boolean get() = type == "folder"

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
            lastModifiedMs = modifiedAtMs.takeIf { it > 0L } ?: createdAtMs,
            hasNomediaSentinel = hasNomediaSentinel
        )

        fun toSyncItem(providerId: String, parentPath: String): SyncRemoteItem {
            val fullPath = ExplorerPathUtils.joinPath(parentPath, name)
            return SyncRemoteItem(
                providerId = providerId,
                remoteId = id.ifBlank { fullPath },
                path = fullPath,
                name = name,
                kind = if (isFolder) SyncItemKind.FOLDER else SyncItemKind.FILE,
                sizeBytes = if (isFolder) 0L else sizeBytes,
                lastModifiedMs = modifiedAtMs.takeIf { it > 0L } ?: createdAtMs,
                createdAtMs = createdAtMs,
                mimeType = ExplorerPathUtils.guessMimeType(name, isFolder),
                checksumSha1 = sha1,
                etagOrRevision = etag,
                parentIdOrPath = parentPath
            )
        }
    }

    private fun parseBoxItem(obj: ImmichJsonObject): BoxItem {
        return BoxItem(
            id = obj.nonBlankString("id").orEmpty(),
            type = obj.nonBlankString("type") ?: "file",
            name = obj.nonBlankString("name") ?: "item",
            sizeBytes = obj.long("size") ?: 0L,
            modifiedAtMs = ImmichJson.parseIsoTimestampMs(obj.string("modified_at")),
            createdAtMs = ImmichJson.parseIsoTimestampMs(obj.string("created_at")),
            sha1 = obj.nonBlankString("sha1"),
            etag = obj.nonBlankString("etag")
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

    companion object {
        const val DEFAULT_MOUNT_ID = "box_primary"
        private const val ROOT_FOLDER_ID = "0"
        private const val DEFAULT_BOX_PART_SIZE = 8L * 1024L * 1024L
        private const val UNLIMITED_SENTINEL_BYTES = 100_000_000_000_000_000L
    }
}
