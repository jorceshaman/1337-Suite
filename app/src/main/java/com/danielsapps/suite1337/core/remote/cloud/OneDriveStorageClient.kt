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
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure-HTTP Microsoft OneDrive (Graph API v1.0) client supporting Personal & Business drives
 * (`/me/drive` + `/me/drives`), `@odata.deltaLink` incremental changes, resumable
 * `createUploadSession` 320 KiB-aligned chunked uploads, `Range` streaming, and drive quota reporting.
 */
class OneDriveStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    oauthCoordinator: OAuth2PkceCoordinator,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val chunkThresholdBytes: Long = ServiceTransferPolicy.ONEDRIVE_CHUNK_THRESHOLD_BYTES,
    private val chunkSizeBytes: Long = ServiceTransferPolicy.ONEDRIVE_CHUNK_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID
) : CloudDriveStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.ONEDRIVE
    override val scheme: String = "onedrive"
    override val providerType: ExplorerProviderType = ExplorerProviderType.ONEDRIVE
    override val defaultDisplayName: String = "Microsoft OneDrive"

    private val httpClient = CloudHttpClient(serverConfigRepository, oauthCoordinator)
    private val nodeCache = CloudNodeCache()

    private suspend fun apiBaseUrl(): String {
        val cfg = serverConfigRepository.getConfig(serviceId)
        return cfg.effectiveTier2Url.ifBlank { serviceId.defaultHostedUrl }.trimEnd('/')
    }

    private data class DriveTarget(
        val drivePrefix: String,
        val driveId: String?,
        val innerPath: String
    )

    private data class DriveDescriptor(
        val id: String,
        val name: String,
        val driveType: String?
    )

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()

        if (normPath == "/$DRIVES_DIR") {
            return fetchAllDrives(apiBase).map { drive ->
                val childPath = "/$DRIVES_DIR/${drive.name}"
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
                nodeCache.put(childPath, CachedCloudNode(node, drive.id, driveId = drive.id))
                node
            }
        }

        val target = resolveDriveTarget(apiBase, normPath)
            ?: throw IOException("OneDrive path not found: $normPath")

        val listUrl = if (target.innerPath == "/") {
            "$apiBase${target.drivePrefix}/root/children?\$top=200"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(target.innerPath)
            "$apiBase${target.drivePrefix}/root:/$enc:/children?\$top=200"
        }

        val items = fetchAllChildren(listUrl)
        val hasNomedia = items.any { it.name == ".nomedia" }
        val result = ArrayList<ExplorerNode>(items.size + 1)
        for (item in items) {
            if (item.isDeleted) continue
            val hidden = item.name.startsWith(".")
            if (!includeHidden && hidden) continue
            val childPath = ExplorerPathUtils.joinPath(normPath, item.name)
            val node = item.toExplorerNode(mountId, scheme, providerType, childPath, hasNomedia && !item.isFolder)
            sha256ByPath[childPath] = item.sha256Hex.orEmpty()
            nodeCache.put(
                childPath,
                CachedCloudNode(
                    node = node,
                    remoteId = item.id,
                    driveId = target.driveId ?: item.driveId,
                    etag = item.eTag,
                    sha1 = item.sha1Hex
                )
            )
            result += node
        }

        if (normPath == "/") {
            val allDrives = runCatching { fetchAllDrives(apiBase) }.getOrDefault(emptyList())
            if (allDrives.size > 1 && result.none { it.name == DRIVES_DIR }) {
                result += RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = "/$DRIVES_DIR",
                    name = DRIVES_DIR,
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
        if (normPath == "/$DRIVES_DIR") {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = DRIVES_DIR,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        nodeCache.get(normPath)?.let { return it.node }
        val apiBase = apiBaseUrl()
        val target = resolveDriveTarget(apiBase, normPath) ?: return null
        if (target.innerPath == "/" && target.driveId != null) {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = normPath.substringAfterLast('/'),
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        val url = if (target.innerPath == "/") {
            "$apiBase${target.drivePrefix}/root"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(target.innerPath)
            "$apiBase${target.drivePrefix}/root:/$enc"
        }
        val resp = try {
            httpClient.requestBytes(serviceId, "GET", url)
        } catch (e: CloudHttpException) {
            if (e.statusCode == 404) return null
            throw e
        }
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val item = parseDriveItem(obj)
        val node = item.toExplorerNode(mountId, scheme, providerType, normPath)
        sha256ByPath[normPath] = item.sha256Hex.orEmpty()
        nodeCache.put(
            normPath,
            CachedCloudNode(node, item.id, target.driveId ?: item.driveId, item.eTag, item.sha1Hex)
        )
        return node
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream {
        require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val target = resolveDriveTarget(apiBase, normPath)
            ?: throw IOException("OneDrive file not found: $virtualPath")
        val permit = transferPolicy.acquirePermit(
            serviceId = serviceId,
            direction = TransferDirection.DOWNLOAD,
            sessionKey = mountId
        )
        var resp: CloudHttpStreamResponse? = null
        try {
            val cached = nodeCache.get(normPath)
            val contentUrl = if (cached != null && cached.remoteId.isNotBlank() && !cached.node.isDirectory) {
                "$apiBase${target.drivePrefix}/items/${CloudStreamHelpers.percentEncode(cached.remoteId)}/content"
            } else {
                val enc = CloudStreamHelpers.encodePathSegments(target.innerPath)
                "$apiBase${target.drivePrefix}/root:/$enc:/content"
            }
            val headers = if (offsetBytes > 0L) {
                mapOf("Range" to "bytes=$offsetBytes-")
            } else emptyMap()
            resp = httpClient.openStream(
                serviceId = serviceId,
                method = "GET",
                url = contentUrl,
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
        require(!append) { "OneDrive does not support append output streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        return CloudSpoolingOutputStream("onedrive_out_") { tempFile ->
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
        val node = stat(virtualPath) ?: throw IOException("OneDrive file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot open folder as random access: $virtualPath")
        return CloudRangeExplorerRandomAccess(node.sizeBytes) { off -> openInputStream(virtualPath, off) }
    }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        val node = stat(virtualPath) ?: throw IOException("OneDrive file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream OneDrive folder: $virtualPath")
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
        var target = resolveDriveTarget(apiBase, normParent)
        if (target == null && normParent != "/") {
            val grandParent = ExplorerPathUtils.parentPath(normParent, "/") ?: "/"
            val parentName = normParent.substringAfterLast('/')
            if (parentName.isNotBlank()) {
                createDirectory(grandParent, parentName)
                target = resolveDriveTarget(apiBase, normParent)
            }
        }
        val resolvedTarget = target
            ?: throw IOException("OneDrive parent folder not found: $normParent")
        val createUrl = if (resolvedTarget.innerPath == "/") {
            "$apiBase${resolvedTarget.drivePrefix}/root/children"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(resolvedTarget.innerPath)
            "$apiBase${resolvedTarget.drivePrefix}/root:/$enc:/children"
        }
        val payload = ImmichJson.stringify(
            ImmichJson.obj(
                "name" to cleanName,
                "folder" to ImmichJsonObject(emptyMap()),
                "@microsoft.graph.conflictBehavior" to "replace"
            )
        ).toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(serviceId, "POST", createUrl, bodyBytes = payload)
        val item = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveItem)
            ?: throw IOException("Invalid OneDrive folder creation response")
        val node = item.toExplorerNode(mountId, scheme, providerType, targetPath)
        nodeCache.put(targetPath, CachedCloudNode(node, item.id, resolvedTarget.driveId ?: item.driveId))
        return node
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val apiBase = apiBaseUrl()
        val target = resolveDriveTarget(apiBase, normPath)
            ?: throw IOException("OneDrive item not found: $virtualPath")
        val cached = nodeCache.get(normPath)
        val url = if (cached != null && cached.remoteId.isNotBlank()) {
            "$apiBase${target.drivePrefix}/items/${CloudStreamHelpers.percentEncode(cached.remoteId)}"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(target.innerPath)
            "$apiBase${target.drivePrefix}/root:/$enc"
        }
        val payload = ImmichJson.stringify(ImmichJson.obj("name" to cleanName))
            .toByteArray(StandardCharsets.UTF_8)
        val resp = httpClient.requestBytes(serviceId, "PATCH", url, bodyBytes = payload)
        nodeCache.invalidatePath(normPath)
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val newPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
        val item = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveItem)
        val node = item?.toExplorerNode(mountId, scheme, providerType, newPath)
            ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = newPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        nodeCache.put(newPath, CachedCloudNode(node, item?.id ?: cached?.remoteId.orEmpty(), target.driveId))
        return node
    }

    override suspend fun moveOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = oneDriveServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)

    override suspend fun copyOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = oneDriveServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = true)

    private suspend fun oneDriveServerMoveOrCopy(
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
        if (normSrc == "/" || normSrc == "/$DRIVES_DIR") return null
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return null }
        )
        val destPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (!isCopy && normSrc == destPath) return stat(destPath)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, destPath)) {
            throw IOException("Cannot ${if (isCopy) "copy" else "move"} a folder into itself or a subfolder.")
        }
        val apiBase = apiBaseUrl()
        val srcTarget = resolveDriveTarget(apiBase, normSrc) ?: return null
        val dstTarget = resolveDriveTarget(apiBase, normDstParent) ?: return null
        val dstParentUrl = if (dstTarget.innerPath == "/") {
            "$apiBase${dstTarget.drivePrefix}/root?\$select=id"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(dstTarget.innerPath)
            "$apiBase${dstTarget.drivePrefix}/root:/$enc?\$select=id"
        }
        val dstParentResp = httpClient.requestBytes(serviceId, "GET", dstParentUrl)
        val dstParentId = ImmichJson.parseObjectOrNull(dstParentResp.bodyText())?.string("id")
            ?.takeIf { it.isNotBlank() } ?: return null
        val cachedSrc = nodeCache.get(normSrc)
        val srcItemUrl = if (cachedSrc != null && cachedSrc.remoteId.isNotBlank()) {
            "$apiBase${srcTarget.drivePrefix}/items/${CloudStreamHelpers.percentEncode(cachedSrc.remoteId)}"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(srcTarget.innerPath)
            "$apiBase${srcTarget.drivePrefix}/root:/$enc"
        }
        val conflictBehavior = if (overwrite) "replace" else "fail"
        val parentRef = ImmichJson.obj("id" to dstParentId)
        val bodyMap = if (isCopy) {
            ImmichJson.obj("parentReference" to parentRef, "name" to cleanName)
        } else {
            ImmichJson.obj(
                "parentReference" to parentRef,
                "name" to cleanName,
                "@microsoft.graph.conflictBehavior" to conflictBehavior
            )
        }
        val payload = ImmichJson.stringify(bodyMap).toByteArray(StandardCharsets.UTF_8)
        if (isCopy) {
            val resp = httpClient.requestBytes(
                serviceId = serviceId,
                method = "POST",
                url = "$srcItemUrl/copy?@microsoft.graph.conflictBehavior=$conflictBehavior",
                bodyBytes = payload,
                acceptedStatuses = setOf(200, 201, 202)
            )
            // Poll once briefly if server returned async 202 monitor Location, otherwise proceed.
            if (resp.statusCode == 202) {
                resp.header("Location")?.takeIf { it.isNotBlank() }?.let { monitorUrl ->
                    runCatching {
                        httpClient.requestBytes(serviceId, "GET", monitorUrl, includeBearerAuth = false)
                    }
                }
            }
            return stat(destPath) ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = cachedSrc?.node?.isDirectory ?: false,
                sizeBytes = cachedSrc?.node?.sizeBytes ?: 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        } else {
            val resp = httpClient.requestBytes(serviceId, "PATCH", srcItemUrl, bodyBytes = payload)
            nodeCache.invalidatePath(normSrc)
            val item = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveItem)
            val node = item?.toExplorerNode(mountId, scheme, providerType, destPath)
                ?: RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = destPath,
                    name = cleanName,
                    isDirectory = cachedSrc?.node?.isDirectory ?: false,
                    sizeBytes = cachedSrc?.node?.sizeBytes ?: 0L,
                    lastModifiedMs = System.currentTimeMillis()
                )
            nodeCache.put(destPath, CachedCloudNode(node, item?.id ?: cachedSrc?.remoteId.orEmpty(), dstTarget.driveId))
            return node
        }
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/" || normPath == "/$DRIVES_DIR") return false
        val apiBase = apiBaseUrl()
        val target = resolveDriveTarget(apiBase, normPath) ?: return false
        val cached = nodeCache.get(normPath)
        val url = if (cached != null && cached.remoteId.isNotBlank()) {
            "$apiBase${target.drivePrefix}/items/${CloudStreamHelpers.percentEncode(cached.remoteId)}"
        } else {
            val enc = CloudStreamHelpers.encodePathSegments(target.innerPath)
            "$apiBase${target.drivePrefix}/root:/$enc"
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
            activeTierLabel = syncRes.activeTierLabel ?: "OneDrive",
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
        val target = resolveDriveTarget(apiBase, targetPath)
            ?: throw IOException("Invalid OneDrive target path: $targetPath")
        val encTarget = CloudStreamHelpers.encodePathSegments(target.innerPath)

        var spooledFile: File? = null
        val knownTotalBytes: Long
        val activeInput: InputStream
        if (metadata.totalBytes >= 0L) {
            knownTotalBytes = metadata.totalBytes
            activeInput = input
        } else {
            val tmp = withContext(Dispatchers.IO) {
                File.createTempFile("onedrive_up_", ".tmp").also { f ->
                    f.outputStream().buffered().use { out -> input.copyTo(out) }
                }
            }
            spooledFile = tmp
            knownTotalBytes = tmp.length()
            activeInput = tmp.inputStream().buffered()
        }

        try {
            var uploadedBytes = 0L
            var createdItem: OneDriveItem? = null

            if (knownTotalBytes == 0L || (knownTotalBytes <= chunkThresholdBytes && metadata.resumableSessionUri.isNullOrBlank())) {
                val payload = if (knownTotalBytes == 0L) ByteArray(0) else withContext(Dispatchers.IO) { activeInput.readBytes() }
                uploadedBytes = payload.size.toLong()
                val conflictQuery = if (metadata.overwriteExisting) "" else "?@microsoft.graph.conflictBehavior=fail"
                val putUrl = "$apiBase${target.drivePrefix}/root:/$encTarget:/content$conflictQuery"
                val resp = httpClient.requestBytes(
                    serviceId = serviceId,
                    method = "PUT",
                    url = putUrl,
                    headers = mapOf("Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" }),
                    bodyBytes = payload,
                    readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, uploadedBytes).toInt()
                )
                onProgress(uploadedBytes, uploadedBytes)
                createdItem = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveItem)
            } else {
                var uploadUrl = metadata.resumableSessionUri?.takeIf { it.isNotBlank() }
                var sessionCreatedAtMs = if (uploadUrl != null) System.currentTimeMillis() else 0L
                var offset = 0L

                if (uploadUrl != null) {
                    val probe = runCatching {
                        httpClient.requestBytes(
                            serviceId = serviceId,
                            method = "GET",
                            url = uploadUrl!!,
                            includeBearerAuth = false
                        )
                    }.getOrNull()
                    if (probe != null) {
                        val ranges = ImmichJson.parseObjectOrNull(probe.bodyText())
                            ?.array("nextExpectedRanges")?.strings().orEmpty()
                        val nextStart = ranges.firstOrNull()?.substringBefore('-')?.toLongOrNull()
                        if (nextStart != null && nextStart > 0L) {
                            offset = nextStart
                            CloudStreamHelpers.skipExact(activeInput, offset)
                        }
                    } else {
                        uploadUrl = null
                    }
                }

                if (uploadUrl == null) {
                    val conflictBehavior = if (metadata.overwriteExisting) "replace" else "fail"
                    val sessionBody = ImmichJson.stringify(
                        ImmichJson.obj(
                            "item" to ImmichJson.obj(
                                "@microsoft.graph.conflictBehavior" to conflictBehavior,
                                "name" to cleanName
                            )
                        )
                    ).toByteArray(StandardCharsets.UTF_8)
                    val createUrl = "$apiBase${target.drivePrefix}/root:/$encTarget:/createUploadSession"
                    val sessionResp = httpClient.requestBytes(
                        serviceId = serviceId,
                        method = "POST",
                        url = createUrl,
                        bodyBytes = sessionBody
                    )
                    uploadUrl = ImmichJson.parseObjectOrNull(sessionResp.bodyText())?.nonBlankString("uploadUrl")
                        ?: throw IOException("OneDrive createUploadSession missing uploadUrl")
                    sessionCreatedAtMs = System.currentTimeMillis()
                    metadata.onSessionCheckpoint?.invoke(0L, uploadUrl, sessionCreatedAtMs)
                }

                val alignedChunk = alignTo320KiB(chunkSizeBytes).toInt()
                val buf = ByteArray(alignedChunk)
                while (offset < knownTotalBytes) {
                    if (isCancelled()) throw CancellationException("OneDrive upload cancelled")
                    val filled = CloudStreamHelpers.readChunk(activeInput, buf)
                    if (filled == 0) break
                    val chunkBytes = if (filled == buf.size) buf else buf.copyOf(filled)
                    val endByte = offset + filled - 1
                    val resp = httpClient.requestBytes(
                        serviceId = serviceId,
                        method = "PUT",
                        url = uploadUrl!!,
                        headers = mapOf(
                            "Content-Range" to "bytes $offset-$endByte/$knownTotalBytes",
                            "Content-Type" to "application/octet-stream"
                        ),
                        bodyBytes = chunkBytes,
                        includeBearerAuth = false,
                        acceptedStatuses = setOf(200, 201, 202),
                        readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, filled.toLong()).toInt()
                    )
                    offset += filled
                    onProgress(offset, knownTotalBytes)
                    metadata.onSessionCheckpoint?.invoke(offset, uploadUrl, sessionCreatedAtMs)
                    if (resp.statusCode in 200..201) {
                        createdItem = ImmichJson.parseObjectOrNull(resp.bodyText())?.let(::parseDriveItem)
                        break
                    }
                }
                uploadedBytes = offset
            }

            if (uploadedBytes > 0L) {
                quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = uploadedBytes)
            }
            val item = createdItem?.toSyncItem(serviceId.id, normParent) ?: SyncRemoteItem(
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
                        mimeType = item.mimeType
                    ),
                    remoteId = item.remoteId,
                    driveId = target.driveId
                )
            )
            SyncUploadResult(
                item = item,
                bytesUploaded = uploadedBytes,
                activeTierLabel = if (uploadedBytes > chunkThresholdBytes) "OneDrive (Upload Session)" else "OneDrive"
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
            var nextUrl: String? = if (cursor.startsWith("http://", true) || cursor.startsWith("https://", true)) {
                cursor
            } else {
                "$apiBase${if (cursor.startsWith("/")) cursor else "/$cursor"}"
            }
            var deltaLink: String? = null
            val items = mutableListOf<SyncRemoteItem>()
            val changes = mutableListOf<SyncChangeRecord>()

            while (!nextUrl.isNullOrBlank()) {
                val resp = httpClient.requestBytes(serviceId, "GET", nextUrl)
                val obj = ImmichJson.parseObjectOrNull(resp.bodyText())
                    ?: throw IOException("Invalid OneDrive delta response")
                obj.array("value")?.objects()?.forEach { rawItem ->
                    val parsed = parseDriveItem(rawItem)
                    if (parsed.isDeleted) {
                        changes += SyncChangeRecord(
                            changeType = SyncChangeType.DELETED,
                            remoteId = parsed.id,
                            path = "/${parsed.name.ifBlank { parsed.id }}",
                            item = null,
                            changedAtMs = parsed.lastModifiedMs
                        )
                    } else {
                        val parentPath = parsed.parentPath.ifBlank { "/" }
                        val syncItem = parsed.toSyncItem(serviceId.id, parentPath)
                        items += syncItem
                        changes += SyncChangeRecord(
                            changeType = SyncChangeType.UPSERT,
                            remoteId = parsed.id,
                            path = syncItem.path,
                            item = syncItem,
                            changedAtMs = syncItem.lastModifiedMs
                        )
                    }
                }
                deltaLink = obj.nonBlankString("@odata.deltaLink") ?: deltaLink
                nextUrl = obj.nonBlankString("@odata.nextLink")
            }

            return SyncListingPage(
                items = items,
                changes = changes,
                nextChangeToken = deltaLink ?: cursor,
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
        val deltaToken = runCatching {
            val resp = httpClient.requestBytes(serviceId, "GET", "$apiBase/me/drive/root/delta?token=latest")
            ImmichJson.parseObjectOrNull(resp.bodyText())?.nonBlankString("@odata.deltaLink")
        }.getOrNull()

        return SyncListingPage(
            items = collected,
            nextChangeToken = deltaToken,
            isDeltaResult = false
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val apiBase = apiBaseUrl()
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "GET",
            url = "$apiBase/me/drive?\$select=id,name,driveType,quota"
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return null
        val quotaObj = obj.obj("quota") ?: return null
        val used = quotaObj.long("used") ?: 0L
        val total = quotaObj.long("total")?.takeIf { it > 0L }
        val remaining = quotaObj.long("remaining")?.takeIf { it >= 0L }
            ?: total?.let { (it - used).coerceAtLeast(0L) }
        val driveType = obj.nonBlankString("driveType")?.let { " ($it)" }.orEmpty()
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = serviceId,
            usedBytes = used,
            totalBytes = total,
            availableBytes = remaining,
            note = "OneDrive Quota$driveType"
        )
        return ExplorerStorageQuota(
            totalBytes = total ?: used,
            usedBytes = used,
            availableBytes = remaining ?: 0L
        )
    }

    override fun evictConnections() {
        nodeCache.clear()
    }

    private suspend fun fetchAllDrives(apiBase: String): List<DriveDescriptor> {
        val resp = httpClient.requestBytes(
            serviceId = serviceId,
            method = "GET",
            url = "$apiBase/me/drives?\$select=id,name,driveType"
        )
        val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: return emptyList()
        return obj.array("value")?.objects()?.mapNotNull { d ->
            val id = d.nonBlankString("id") ?: return@mapNotNull null
            val name = d.nonBlankString("name") ?: id
            DriveDescriptor(id = id, name = name, driveType = d.nonBlankString("driveType"))
        }.orEmpty()
    }

    private suspend fun fetchAllChildren(initialUrl: String): List<OneDriveItem> {
        val list = mutableListOf<OneDriveItem>()
        var nextUrl: String? = initialUrl
        while (!nextUrl.isNullOrBlank()) {
            val resp = httpClient.requestBytes(serviceId, "GET", nextUrl)
            val obj = ImmichJson.parseObjectOrNull(resp.bodyText()) ?: break
            obj.array("value")?.objects()?.forEach { list += parseDriveItem(it) }
            nextUrl = obj.nonBlankString("@odata.nextLink")
        }
        return list
    }

    private suspend fun resolveDriveTarget(apiBase: String, normPath: String): DriveTarget? {
        if (normPath == "/" || !normPath.startsWith("/$DRIVES_DIR/")) {
            return DriveTarget(drivePrefix = "/me/drive", driveId = null, innerPath = normPath)
        }
        val remainder = normPath.removePrefix("/$DRIVES_DIR/")
        val driveName = remainder.substringBefore('/')
        val inner = remainder.substringAfter('/', "").let { if (it.isBlank()) "/" else "/$it" }
        val driveId = nodeCache.get("/$DRIVES_DIR/$driveName")?.driveId
            ?: fetchAllDrives(apiBase).firstOrNull { it.name == driveName }?.id
            ?: return null
        return DriveTarget(drivePrefix = "/drives/${CloudStreamHelpers.percentEncode(driveId)}", driveId = driveId, innerPath = inner)
    }

    private data class OneDriveItem(
        val id: String,
        val name: String,
        val isFolder: Boolean,
        val isDeleted: Boolean,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val createdAtMs: Long,
        val mimeType: String,
        val eTag: String?,
        val sha1Hex: String?,
        val sha256Hex: String? = null,
        val driveId: String?,
        val parentPath: String
    ) {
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
            lastModifiedMs = lastModifiedMs.takeIf { it > 0L } ?: createdAtMs,
            mimeType = if (isFolder) "inode/directory" else mimeType,
            hasNomediaSentinel = hasNomediaSentinel
        )

        fun toSyncItem(providerId: String, parentDir: String): SyncRemoteItem {
            val cleanParent = ExplorerPathUtils.normalizePath(parentDir)
            val fullPath = ExplorerPathUtils.joinPath(cleanParent, name)
            return SyncRemoteItem(
                providerId = providerId,
                remoteId = id.ifBlank { fullPath },
                path = fullPath,
                name = name,
                kind = if (isFolder) SyncItemKind.FOLDER else SyncItemKind.FILE,
                sizeBytes = if (isFolder) 0L else sizeBytes,
                lastModifiedMs = lastModifiedMs.takeIf { it > 0L } ?: createdAtMs,
                createdAtMs = createdAtMs,
                mimeType = if (isFolder) "inode/directory" else mimeType,
                checksumSha1 = sha1Hex,
                checksumSha256 = sha256Hex,
                etagOrRevision = eTag,
                parentIdOrPath = cleanParent
            )
        }
    }

    private fun parseDriveItem(obj: ImmichJsonObject): OneDriveItem {
        val name = obj.nonBlankString("name") ?: "item"
        val isFolder = obj.obj("folder") != null
        val isDeleted = obj.obj("deleted") != null
        val fileObj = obj.obj("file")
        val mime = fileObj?.nonBlankString("mimeType") ?: ExplorerPathUtils.guessMimeType(name, isFolder)
        val hashesObj = fileObj?.obj("hashes")
        val sha1 = hashesObj?.nonBlankString("sha1Hash")
        val sha256 = com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
            .normalizeSha256HexOrNull(hashesObj?.nonBlankString("sha256Hash"))
        val parentRef = obj.obj("parentReference")
        val driveId = parentRef?.nonBlankString("driveId")
        val rawParentPath = parentRef?.nonBlankString("path").orEmpty()
        val parentRel = if (":/" in rawParentPath) {
            "/" + rawParentPath.substringAfter(":/").trim('/')
        } else {
            "/"
        }
        return OneDriveItem(
            id = obj.nonBlankString("id").orEmpty(),
            name = name,
            isFolder = isFolder,
            isDeleted = isDeleted,
            sizeBytes = obj.long("size") ?: 0L,
            lastModifiedMs = ImmichJson.parseIsoTimestampMs(obj.string("lastModifiedDateTime")),
            createdAtMs = ImmichJson.parseIsoTimestampMs(obj.string("createdDateTime")),
            mimeType = mime,
            eTag = obj.nonBlankString("eTag"),
            sha1Hex = sha1,
            sha256Hex = sha256,
            driveId = driveId,
            parentPath = parentRel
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
            checksumSha256 = sha256ByPath[path],
            parentIdOrPath = parentPath
        )

    private val sha256ByPath = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun alignTo320KiB(requestedBytes: Long): Long {
        val unit = 320L * 1024L
        val mult = (requestedBytes / unit).coerceAtLeast(1L)
        return mult * unit
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "onedrive_primary"
        private const val DRIVES_DIR = "Drives"
    }
}
