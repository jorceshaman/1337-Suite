package com.danielsapps.suite1337.core.remote.nextcloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient
import com.danielsapps.suite1337.core.remote.protocols.RemoteUploadOutcome
import com.danielsapps.suite1337.core.remote.protocols.ResolvedRemoteEndpoint
import com.danielsapps.suite1337.core.remote.protocols.WebDavStorageClient
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.data.local.NextcloudDao
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Decorates [WebDavStorageClient] with Nextcloud ecosystem capabilities while leaving generic
 * RFC 4918 WebDAV mounts untouched.
 */
class NextcloudCapabilitiesDecorator(
    private val delegate: WebDavStorageClient,
    val ocsClient: NextcloudOcsClient,
    private val serverConfigRepository: ServerConfigRepository,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val nextcloudDao: NextcloudDao,
    private val chunkUploadThresholdBytes: Long = ServiceTransferPolicy.NEXTCLOUD_CHUNK_THRESHOLD_BYTES,
    private val chunkSizeBytes: Long = ServiceTransferPolicy.NEXTCLOUD_CHUNK_SIZE_BYTES,
    private val isNextcloudActiveProvider: suspend () -> Boolean = {
        val cfg = serverConfigRepository.getConfig(RemoteServiceId.NEXTCLOUD)
        cfg.isEnabled && cfg.hasSavedCredentials
    },
    override val mountId: String = DEFAULT_MOUNT_ID,
    private val clockMs: () -> Long = System::currentTimeMillis
) : RemoteProtocolStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.NEXTCLOUD
    override val scheme: String = "nextcloud"
    override val providerType: ExplorerProviderType = ExplorerProviderType.NEXTCLOUD
    override val defaultDisplayName: String = "Nextcloud"

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> =
        listDirectory(virtualPath, includeHidden, onScanProgress = null)

    override suspend fun listDirectory(
        virtualPath: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> {
        if (!isNextcloudActiveProvider()) return delegate.listDirectory(virtualPath, includeHidden, onScanProgress)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        return withNextcloudDav { resolved, userId ->
            val targetUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, normPath, trailingSlash = true)
            val resp = delegate.executeRawDavRequest(
                method = "PROPFIND",
                url = targetUrl,
                headers = mapOf(
                    "Depth" to "1",
                    "OCS-APIRequest" to "true",
                    "Content-Type" to "application/xml; charset=utf-8"
                ),
                bodyBytes = NextcloudDavExtensions.PROPFIND_NEXTCLOUD_BODY.toByteArray(StandardCharsets.UTF_8),
                config = resolved.config,
                isLocalTier = resolved.isLocalTier
            )
            if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
                NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud PROPFIND failed (${resp.statusCode})")
            }
            val entries = WebDavStorageClient.parseExtendedMultiStatusXml(resp.bodyBytes)
            val targetDecodedPath = NextcloudDavExtensions.decodeUrlPath(URI(targetUrl).rawPath ?: "/").trimEnd('/').ifEmpty { "/" }
            val result = ArrayList<ExplorerNode>(entries.size + 1)
            for (entry in entries) {
                val entryDecodedPath = NextcloudDavExtensions.decodeUrlPath(entry.hrefPath).trimEnd('/').ifEmpty { "/" }
                if (entryDecodedPath == targetDecodedPath) continue
                val name = entryDecodedPath.substringAfterLast('/').ifBlank {
                    entry.displayName?.takeIf { it.isNotBlank() } ?: continue
                }
                if (!includeHidden && name.startsWith(".")) continue
                result += toExplorerNodeFromEntry(entry, ExplorerPathUtils.joinPath(normPath, name), name)
                if (onScanProgress != null && (result.size % 200) == 0) onScanProgress(result.size)
            }
            if (normPath == "/" && result.none { it.name.equals("Photos", ignoreCase = true) && it.isDirectory }) {
                result += RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT,
                    name = "Photos",
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L,
                    isWritable = true
                )
            }
            onScanProgress?.invoke(result.size)
            result
        }
    }

    override suspend fun stat(virtualPath: String): ExplorerNode? {
        if (!isNextcloudActiveProvider()) return delegate.stat(virtualPath)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT) {
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT,
                name = "Photos",
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }
        return withNextcloudDav { resolved, userId ->
            val targetUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, normPath, trailingSlash = normPath == "/")
            val resp = delegate.executeRawDavRequest(
                method = "PROPFIND",
                url = targetUrl,
                headers = mapOf(
                    "Depth" to "0",
                    "OCS-APIRequest" to "true",
                    "Content-Type" to "application/xml; charset=utf-8"
                ),
                bodyBytes = NextcloudDavExtensions.PROPFIND_NEXTCLOUD_BODY.toByteArray(StandardCharsets.UTF_8),
                config = resolved.config,
                isLocalTier = resolved.isLocalTier
            )
            if (resp.statusCode == 404 || resp.statusCode == 410) return@withNextcloudDav null
            if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
                NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud stat failed (${resp.statusCode})")
            }
            val entry = WebDavStorageClient.parseExtendedMultiStatusXml(resp.bodyBytes).firstOrNull()
                ?: return@withNextcloudDav null
            val name = if (normPath == "/") defaultDisplayName else normPath.substringAfterLast('/')
            toExplorerNodeFromEntry(entry, normPath, name)
        }
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream {
        require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
        if (!isNextcloudActiveProvider()) return delegate.openInputStream(virtualPath, offsetBytes)
        val resolved = ocsClient.resolveServerEndpoint(forceRefresh = false)
        val userId = ocsClient.resolveUserId()
        val permit = transferPolicy.acquirePermit(serviceId, TransferDirection.DOWNLOAD, sessionKey = mountId)
        val url = buildDavUrlForVirtualPath(
            resolved.activeUrl,
            userId,
            resolved.config.remoteRootPath,
            ExplorerPathUtils.normalizePath(virtualPath),
            trailingSlash = false
        )
        val headers = LinkedHashMap<String, String>()
        headers["OCS-APIRequest"] = "true"
        if (offsetBytes > 0L) headers["Range"] = "bytes=$offsetBytes-"
        return withContext(Dispatchers.IO) {
            delegate.openRawDavStream(
                method = "GET",
                url = url,
                headers = headers,
                config = resolved.config,
                isLocalTier = resolved.isLocalTier,
                permit = permit,
                offsetBytes = offsetBytes
            )
        }
    }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
    ): OutputStream {
        if (!isNextcloudActiveProvider()) return delegate.openOutputStream(virtualPath, mimeType, append)
        require(!append) { "Nextcloud WebDAV does not support native append streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val tempFile = java.io.File.createTempFile("nc_out_", ".tmp")
        return object : OutputStream() {
            private val fileOut = tempFile.outputStream().buffered()
            private val closed = AtomicBoolean(false)

            override fun write(b: Int) = fileOut.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = fileOut.write(b, off, len)
            override fun flush() = fileOut.flush()

            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    fileOut.close()
                    val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
                    val name = normPath.substringAfterLast('/')
                    runBlocking {
                        tempFile.inputStream().buffered().use { input ->
                            uploadFromStreamWithMetadata(parent, name, mimeType, tempFile.length(), true, input, lastModifiedMs = clockMs())
                        }
                    }
                } finally {
                    runCatching { tempFile.delete() }
                }
            }
        }
    }

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess {
        if (!isNextcloudActiveProvider()) return delegate.openExplorerRandomAccess(virtualPath)
        val node = stat(virtualPath) ?: throw IOException("Nextcloud file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot open directory as random access: $virtualPath")
        return object : ExplorerRandomAccess {
            override val length: Long = node.sizeBytes.coerceAtLeast(0L)
            private var position = 0L
            private var streamOffset = -1L
            private var currentStream: InputStream? = null
            private val closed = AtomicBoolean(false)

            override fun seek(position: Long) {
                require(position >= 0L) { "Negative seek position $position" }
                this.position = position.coerceAtMost(length)
            }

            override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                if (byteCount == 0) return 0
                if (closed.get()) throw IOException("Nextcloud RandomAccess closed")
                if (position >= length) return -1
                if (currentStream == null || streamOffset != position) {
                    runCatching { currentStream?.close() }
                    currentStream = runBlocking { openInputStream(virtualPath, offsetBytes = position) }
                    streamOffset = position
                }
                val n = currentStream!!.read(buffer, offset, min(byteCount.toLong(), length - position).toInt())
                if (n > 0) {
                    position += n
                    streamOffset = position
                } else if (n < 0) {
                    streamOffset = -1L
                }
                return n
            }

            override fun close() {
                if (closed.compareAndSet(false, true)) {
                    runCatching { currentStream?.close() }
                    currentStream = null
                }
            }
        }
    }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        if (!isNextcloudActiveProvider()) return delegate.openRemoteRandomAccessSource(virtualPath)
        val node = stat(virtualPath) ?: throw IOException("Nextcloud streaming file not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream Nextcloud directory: $virtualPath")
        return object : RemoteRandomAccessSource {
            override val totalLengthBytes: Long = node.sizeBytes.coerceAtLeast(0L)
            override fun openStreamAt(offsetBytes: Long): InputStream = runBlocking { openInputStream(virtualPath, offsetBytes) }
            override fun close() = Unit
        }
    }

    override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode {
        if (!isNextcloudActiveProvider()) return delegate.createDirectory(parentVirtualPath, name)
        return withNextcloudDav { resolved, userId ->
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtualPath, name)
            ensureRemoteDirs(resolved, userId, targetVirtual, includeTarget = true)
            RemoteEndpointHelper.toExplorerNode(mountId, scheme, providerType, targetVirtual, name, true, 0L, clockMs())
        }
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        if (!isNextcloudActiveProvider()) return delegate.rename(virtualPath, newName)
        return withNextcloudDav { resolved, userId ->
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
            val srcUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, normPath, trailingSlash = false)
            val dstUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, targetVirtual, trailingSlash = false)
            val resp = delegate.executeRawDavRequest(
                method = "MOVE",
                url = srcUrl,
                headers = mapOf("OCS-APIRequest" to "true", "Destination" to dstUrl, "Overwrite" to "T"),
                bodyBytes = null,
                config = resolved.config,
                isLocalTier = resolved.isLocalTier
            )
            if (resp.statusCode !in 200..299) {
                NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud rename failed (${resp.statusCode})")
            }
            stat(targetVirtual) ?: RemoteEndpointHelper.toExplorerNode(mountId, scheme, providerType, targetVirtual, cleanName, false, 0L, clockMs())
        }
    }

    override suspend fun moveOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = nextcloudServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = false)

    override suspend fun copyOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = nextcloudServerMoveOrCopy(sourceClient, sourcePath, targetParentPath, targetName, overwrite, isCopy = true)

    private suspend fun nextcloudServerMoveOrCopy(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        isCopy: Boolean
    ): ExplorerNode? {
        if (!isNextcloudActiveProvider()) {
            return if (isCopy) delegate.copyOnServer(sourceClient, sourcePath, targetParentPath, targetName, overwrite)
            else delegate.moveOnServer(sourceClient, sourcePath, targetParentPath, targetName, overwrite)
        }
        if (sourceClient.mountId != mountId) return null
        return withNextcloudDav { resolved, userId ->
            val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
            val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
            val cleanName = ExplorerPathUtils.validateSingleName(
                targetName ?: normSrc.substringAfterLast('/').ifBlank { return@withNextcloudDav null }
            )
            val dstVirtual = ExplorerPathUtils.joinPath(normDstParent, cleanName)
            if (!isCopy && normSrc == dstVirtual) return@withNextcloudDav stat(dstVirtual)
            if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtual)) {
                throw IOException("Cannot ${if (isCopy) "copy" else "move"} a folder into itself or a subfolder.")
            }
            ensureRemoteDirs(resolved, userId, dstVirtual, includeTarget = false)
            val srcUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, normSrc, trailingSlash = false)
            val dstUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, dstVirtual, trailingSlash = false)
            val headers = LinkedHashMap<String, String>().apply {
                put("OCS-APIRequest", "true")
                put("Destination", dstUrl)
                put("Overwrite", if (overwrite) "T" else "F")
                if (isCopy) put("Depth", "infinity")
            }
            val method = if (isCopy) "COPY" else "MOVE"
            val resp = delegate.executeRawDavRequest(method, srcUrl, headers, null, resolved.config, resolved.isLocalTier)
            if (resp.statusCode == 405 || resp.statusCode == 501) return@withNextcloudDav null
            if (resp.statusCode !in 200..299) {
                NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud $method failed (${resp.statusCode})")
            }
            RemoteEndpointHelper.toExplorerNode(mountId, scheme, providerType, dstVirtual, cleanName, false, 0L, clockMs())
        }
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        if (!isNextcloudActiveProvider()) return delegate.delete(virtualPath, recursive)
        return withNextcloudDav { resolved, userId ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            if (normPath == "/" || normPath == NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT) return@withNextcloudDav false
            val targetUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, normPath, trailingSlash = false)
            val resp = delegate.executeRawDavRequest("DELETE", targetUrl, mapOf("OCS-APIRequest" to "true"), null, resolved.config, resolved.isLocalTier)
            when (resp.statusCode) {
                in 200..299 -> true
                404, 410 -> false
                else -> NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud DELETE failed (${resp.statusCode})")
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
    ): RemoteUploadOutcome = uploadFromStreamWithMetadata(
        targetParentVirtualPath, fileName, mimeType, totalBytesHint, overwriteExisting, input, isCancelled, onProgress
    )

    override suspend fun uploadFromStreamWithMetadata(
        targetParentVirtualPath: String,
        fileName: String,
        mimeType: String,
        totalBytesHint: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit,
        lastModifiedMs: Long,
        resumableSessionUri: String?,
        resumeOffsetBytes: Long,
        onSessionCheckpoint: (suspend (bytesWritten: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit)?,
        ifMatchEtag: String?,
        lockToken: String?
    ): RemoteUploadOutcome {
        if (!isNextcloudActiveProvider()) {
            return delegate.uploadFromStreamWithMetadata(
                targetParentVirtualPath, fileName, mimeType, totalBytesHint, overwriteExisting, input,
                isCancelled, onProgress, lastModifiedMs, resumableSessionUri, resumeOffsetBytes,
                onSessionCheckpoint, ifMatchEtag, lockToken
            )
        }
        return transferPolicy.withTransferPermit(
            serviceId = serviceId,
            direction = TransferDirection.UPLOAD,
            sizeBytes = totalBytesHint.coerceAtLeast(0L),
            sessionKey = mountId
        ) {
            val resolved = ocsClient.resolveServerEndpoint(forceRefresh = false)
            val userId = ocsClient.resolveUserId()
            val caps = runCatching { ocsClient.fetchCapabilities(forceRefresh = false) }.getOrNull()
            val cleanName = ExplorerPathUtils.validateSingleName(fileName)
            val parentVirtual = ExplorerPathUtils.normalizePath(targetParentVirtualPath)
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
            val destUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, targetVirtual, trailingSlash = false)
            withContext(Dispatchers.IO) { ensureRemoteDirs(resolved, userId, targetVirtual, includeTarget = false) }
            val useChunked = (caps?.supportsChunkingV2 ?: true) &&
                (totalBytesHint > chunkUploadThresholdBytes || totalBytesHint < 0L)
            val uploadedBytes: Long
            val wasChunked: Boolean
            if (useChunked) {
                uploadedBytes = NextcloudChunkedUploadEngine.executeChunkedUploadV2(
                    delegate = delegate,
                    nextcloudDao = nextcloudDao,
                    chunkSizeBytes = chunkSizeBytes,
                    clockMs = clockMs,
                    resolved = resolved,
                    userId = userId,
                    destinationVirtualPath = targetVirtual,
                    destinationUrl = destUrl,
                    mimeType = mimeType,
                    totalBytesHint = totalBytesHint,
                    lastModifiedMs = lastModifiedMs,
                    overwriteExisting = overwriteExisting,
                    input = input,
                    resumableSessionUuid = resumableSessionUri,
                    isCancelled = isCancelled,
                    onProgress = onProgress,
                    onSessionCheckpoint = onSessionCheckpoint,
                    ifMatchEtag = ifMatchEtag,
                    lockToken = lockToken
                )
                wasChunked = true
            } else {
                val payload = readAllWithDigest(input, isCancelled)
                uploadedBytes = payload.bytes.size.toLong()
                val extraHeaders = buildFinalHeaders(mimeType, lastModifiedMs, payload.sha256Hex, ifMatchEtag, lockToken) +
                    mapOf("OCS-APIRequest" to "true")
                withContext(Dispatchers.IO) {
                    delegate.executeStreamingPutWithHeaders(
                        destUrl, mimeType, uploadedBytes, overwriteExisting, ByteArrayInputStream(payload.bytes),
                        resolved.config, resolved.isLocalTier, extraHeaders, isCancelled, onProgress
                    )
                }
                wasChunked = false
            }
            if (uploadedBytes > 0L) quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = uploadedBytes)
            val finalNode = runCatching { stat(targetVirtual) }.getOrNull()
                ?: RemoteEndpointHelper.toExplorerNode(
                    mountId, scheme, providerType, targetVirtual, cleanName, false, uploadedBytes,
                    if (lastModifiedMs > 0L) lastModifiedMs else clockMs(), mimeType = mimeType
                )
            RemoteUploadOutcome(finalNode, uploadedBytes, "${resolved.tierLabel} • Nextcloud", wasChunked)
        }
    }

    suspend fun abortChunkUploadByUuid(transferUuid: String): Boolean {
        if (!isNextcloudActiveProvider()) return false
        return runCatching {
            withNextcloudDav { resolved, userId ->
                NextcloudChunkedUploadEngine.abortChunkUploadByUuid(delegate, nextcloudDao, resolved, userId, transferUuid)
            }
        }.getOrDefault(false)
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        if (!isNextcloudActiveProvider()) return delegate.getStorageQuota()
        val quota = ocsClient.fetchUserAndPublishQuota()
        return if (quota.isUnlimited) {
            ExplorerStorageQuota(totalBytes = 0L, usedBytes = quota.usedBytes, availableBytes = Long.MAX_VALUE)
        } else {
            val total = quota.totalBytes ?: (quota.usedBytes + (quota.freeBytes ?: 0L))
            val free = quota.freeBytes ?: (total - quota.usedBytes).coerceAtLeast(0L)
            ExplorerStorageQuota(totalBytes = total, usedBytes = quota.usedBytes, availableBytes = free)
        }
    }

    override fun evictConnections() {
        delegate.evictConnections()
        ocsClient.clearSessionCache()
    }

    suspend fun setFavorite(virtualPath: String, favorite: Boolean): Boolean = withNextcloudDav { resolved, userId ->
        val targetUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, ExplorerPathUtils.normalizePath(virtualPath), false)
        val resp = delegate.executeRawDavRequest(
            "PROPPATCH", targetUrl,
            mapOf("OCS-APIRequest" to "true", "Content-Type" to "application/xml; charset=utf-8"),
            NextcloudDavExtensions.buildProppatchFavoriteXml(favorite).toByteArray(StandardCharsets.UTF_8),
            resolved.config, resolved.isLocalTier
        )
        if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
            NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud favorite update failed (${resp.statusCode})")
        }
        true
    }

    suspend fun setTags(virtualPath: String, tags: List<String>): Boolean = withNextcloudDav { resolved, userId ->
        val targetUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, ExplorerPathUtils.normalizePath(virtualPath), false)
        val resp = delegate.executeRawDavRequest(
            "PROPPATCH", targetUrl,
            mapOf("OCS-APIRequest" to "true", "Content-Type" to "application/xml; charset=utf-8"),
            NextcloudDavExtensions.buildProppatchTagsXml(tags).toByteArray(StandardCharsets.UTF_8),
            resolved.config, resolved.isLocalTier
        )
        if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
            NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud tag update failed (${resp.statusCode})")
        }
        true
    }

    override suspend fun searchIndexed(scopePath: String, query: String, includeHidden: Boolean, limit: Int): List<ExplorerNode>? {
        if (!isNextcloudActiveProvider()) return null
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        return runCatching {
            withNextcloudDav { resolved, userId ->
                NextcloudDavExtensions.searchIndexed(
                    delegate, resolved, userId, scopePath, trimmed, includeHidden, limit,
                    ::buildFilesHrefScope, ::toExplorerNodeFromEntry
                )
            }
        }.getOrNull()
    }

    suspend fun listTrashbin(): List<NextcloudTrashItem> = withNextcloudDav { resolved, userId ->
        NextcloudDavExtensions.listTrashbin(delegate, resolved, userId)
    }

    suspend fun restoreTrashItem(item: NextcloudTrashItem): Boolean = withNextcloudDav { resolved, userId ->
        val srcUrl = "${NextcloudUrlUtils.davTrashbinUrl(resolved.activeUrl, userId)}${NextcloudUrlUtils.encodeSegment(item.trashFileName)}"
        val dstUrl = NextcloudUrlUtils.davTrashbinRestoreUrl(resolved.activeUrl, userId, item.trashFileName)
        val resp = delegate.executeRawDavRequest(
            "MOVE", srcUrl, mapOf("OCS-APIRequest" to "true", "Destination" to dstUrl, "Overwrite" to "T"),
            null, resolved.config, resolved.isLocalTier
        )
        if (resp.statusCode !in 200..299) NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Trashbin restore failed (${resp.statusCode})")
        true
    }

    suspend fun deleteTrashItemPermanently(item: NextcloudTrashItem): Boolean = withNextcloudDav { resolved, userId ->
        val url = "${NextcloudUrlUtils.davTrashbinUrl(resolved.activeUrl, userId)}${NextcloudUrlUtils.encodeSegment(item.trashFileName)}"
        val resp = delegate.executeRawDavRequest("DELETE", url, mapOf("OCS-APIRequest" to "true"), null, resolved.config, resolved.isLocalTier)
        resp.statusCode in 200..299 || resp.statusCode == 404
    }

    suspend fun emptyTrashbin(): Boolean = withNextcloudDav { resolved, userId ->
        val resp = delegate.executeRawDavRequest(
            "DELETE", NextcloudUrlUtils.davTrashbinUrl(resolved.activeUrl, userId),
            mapOf("OCS-APIRequest" to "true"), null, resolved.config, resolved.isLocalTier
        )
        resp.statusCode in 200..299 || resp.statusCode == 204
    }

    suspend fun listFileVersions(fileId: String): List<NextcloudFileVersion> = withNextcloudDav { resolved, userId ->
        NextcloudDavExtensions.listFileVersions(delegate, resolved, userId, fileId)
    }

    suspend fun openVersionInputStream(version: NextcloudFileVersion): InputStream =
        NextcloudDavExtensions.openVersionInputStream(delegate, ocsClient, transferPolicy, mountId, version)

    suspend fun rollbackToVersion(version: NextcloudFileVersion): Boolean = withNextcloudDav { resolved, userId ->
        val srcUrl = "${NextcloudUrlUtils.davVersionsCollectionUrl(resolved.activeUrl, userId, version.fileId)}${NextcloudUrlUtils.encodeSegment(version.versionId)}"
        val dstUrl = NextcloudUrlUtils.davVersionsRestoreUrl(resolved.activeUrl, userId)
        val resp = delegate.executeRawDavRequest(
            "MOVE", srcUrl, mapOf("OCS-APIRequest" to "true", "Destination" to dstUrl, "Overwrite" to "T"),
            null, resolved.config, resolved.isLocalTier
        )
        if (resp.statusCode !in 200..299) NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Version restore failed (${resp.statusCode})")
        true
    }

    override suspend fun acquireWriteLock(virtualPath: String, timeoutSeconds: Int): String? {
        if (!isNextcloudActiveProvider()) return delegate.acquireWriteLock(virtualPath, timeoutSeconds)
        return withNextcloudDav { resolved, userId ->
            val url = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, ExplorerPathUtils.normalizePath(virtualPath), false)
            delegate.acquireExclusiveWriteLockUrl(url, timeoutSeconds, resolved.config, resolved.isLocalTier)
        }
    }

    override suspend fun releaseWriteLock(virtualPath: String, lockToken: String) {
        if (!isNextcloudActiveProvider()) {
            delegate.releaseWriteLock(virtualPath, lockToken)
            return
        }
        runCatching {
            withNextcloudDav { resolved, userId ->
                val url = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, ExplorerPathUtils.normalizePath(virtualPath), false)
                delegate.releaseWriteLockUrl(url, lockToken, resolved.config, resolved.isLocalTier)
            }
        }
    }

    private suspend fun <T> withNextcloudDav(block: suspend (ResolvedRemoteEndpoint, userId: String) -> T): T {
        val resolved = ocsClient.resolveServerEndpoint(forceRefresh = false)
        val userId = ocsClient.resolveUserId()
        return try {
            withContext(Dispatchers.IO) { block(resolved, userId) }
        } catch (t: Throwable) {
            if (t is CancellationException ||
                t is NextcloudEtagConflictException ||
                t is NextcloudLockedException ||
                t is NextcloudQuotaExceededException ||
                t is WebDavStorageClient.DavHttpStatusException
            ) {
                throw t
            }
            val refreshed = ocsClient.resolveServerEndpoint(forceRefresh = true)
            withContext(Dispatchers.IO) { block(refreshed, userId) }
        }
    }

    private fun ensureRemoteDirs(resolved: ResolvedRemoteEndpoint, userId: String, virtualPath: String, includeTarget: Boolean) {
        val norm = ExplorerPathUtils.normalizePath(virtualPath).trim('/')
        if (norm.isBlank()) return
        val segments = norm.split('/').filter { it.isNotBlank() }
        val count = if (includeTarget) segments.size else (segments.size - 1).coerceAtLeast(0)
        var running = ""
        for (i in 0 until count) {
            running += "/${segments[i]}"
            if (running.equals(NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT, ignoreCase = true)) continue
            val colUrl = buildDavUrlForVirtualPath(resolved.activeUrl, userId, resolved.config.remoteRootPath, running, trailingSlash = true)
            val resp = delegate.executeRawDavRequest("MKCOL", colUrl, mapOf("OCS-APIRequest" to "true"), null, resolved.config, resolved.isLocalTier, 16 * 1024)
            if (resp.statusCode == 507) throw NextcloudQuotaExceededException()
            if (resp.statusCode !in 200..299 && resp.statusCode != 405 && (resp.statusCode == 403 || resp.statusCode == 409)) {
                NextcloudDavExtensions.throwDavStatus(resp.statusCode, "Nextcloud MKCOL failed (${resp.statusCode}) at $running")
            }
        }
    }

    private fun toExplorerNodeFromEntry(entry: WebDavStorageClient.DavPropEntry, virtualPath: String, name: String): ExplorerNode {
        val isWritable = entry.permissions?.let { perms ->
            perms.contains('W', true) || perms.contains('C', true) || perms.contains('M', true) || perms.contains('G', true)
        } ?: true
        val effectiveSize = if (entry.isCollection) (entry.ocSizeBytes ?: 0L).coerceAtLeast(0L) else (entry.ocSizeBytes ?: entry.contentLength).coerceAtLeast(0L)
        return RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = virtualPath,
            name = name,
            isDirectory = entry.isCollection,
            sizeBytes = effectiveSize,
            lastModifiedMs = entry.lastModifiedMs,
            mimeType = entry.contentType,
            permissionsLabel = entry.permissions,
            remoteFileId = entry.remoteFileId,
            etag = entry.etag?.trim('"'),
            isFavorite = entry.isFavorite,
            tags = entry.tags,
            hasRemotePreview = entry.hasPreview,
            isEncrypted = entry.isEncrypted,
            nextcloudPermissions = entry.permissions,
            isWritable = isWritable
        )
    }

    private fun buildDavUrlForVirtualPath(rootUrl: String, userId: String, configuredSubfolder: String, virtualPath: String, trailingSlash: Boolean): String {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        val isPhotos = norm == NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT || norm.startsWith("${NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT}/")
        val base = if (isPhotos) {
            val relPhotos = norm.removePrefix(NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT).trim('/')
            val encodedRel = NextcloudUrlUtils.encodeDavPath(relPhotos)
            val basePhotos = NextcloudUrlUtils.davPhotosBaseUrl(rootUrl, userId)
            if (encodedRel.isEmpty()) basePhotos else "$basePhotos/$encodedRel"
        } else {
            val combined = RemoteEndpointHelper.combineBaseAndVirtualPath(configuredSubfolder, norm)
            val encoded = NextcloudUrlUtils.encodeDavPath(combined)
            val baseFiles = NextcloudUrlUtils.davFilesBaseUrl(rootUrl, userId)
            if (encoded.isEmpty()) baseFiles else "$baseFiles/$encoded"
        }
        return if (trailingSlash && !base.endsWith("/")) "$base/" else base
    }

    private fun buildFilesHrefScope(userId: String, configuredSubfolder: String, scopePath: String): String {
        val norm = ExplorerPathUtils.normalizePath(scopePath)
        if (norm == NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT || norm.startsWith("${NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT}/")) {
            val rel = norm.removePrefix(NextcloudUrlUtils.PHOTOS_VIRTUAL_ROOT).trim('/')
            return if (rel.isEmpty()) "/photos/$userId" else "/photos/$userId/$rel"
        }
        val combined = RemoteEndpointHelper.combineBaseAndVirtualPath(configuredSubfolder, norm).trim('/')
        return if (combined.isEmpty()) "/files/$userId" else "/files/$userId/$combined"
    }

    private data class DigestedBytes(val bytes: ByteArray, val sha256Hex: String)

    private fun readAllWithDigest(input: InputStream, isCancelled: () -> Boolean): DigestedBytes {
        val out = ByteArrayOutputStream()
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        while (true) {
            if (isCancelled()) throw CancellationException("Upload cancelled")
            val n = input.read(buf)
            if (n < 0) break
            if (n > 0) {
                out.write(buf, 0, n)
                digest.update(buf, 0, n)
            }
        }
        return DigestedBytes(out.toByteArray(), digest.digest().joinToString("") { "%02x".format(it) })
    }

    private fun buildFinalHeaders(mimeType: String, lastModifiedMs: Long, sha256Hex: String, ifMatchEtag: String?, lockToken: String?): Map<String, String> =
        buildMap {
            put("X-File-MimeType", mimeType)
            if (lastModifiedMs > 0L) put("X-OC-MTime", (lastModifiedMs / 1000L).toString())
            put("OC-Checksum", "SHA256:$sha256Hex")
            if (!ifMatchEtag.isNullOrBlank()) {
                val clean = ifMatchEtag.trim()
                put("If-Match", if (clean.startsWith("\"")) clean else "\"$clean\"")
            }
            if (!lockToken.isNullOrBlank()) put("If", WebDavStorageClient.formatLockIfHeader(lockToken))
        }

    companion object {
        const val DEFAULT_MOUNT_ID = "nextcloud_primary"

        fun buildChunkSessionKey(destinationPath: String, totalBytes: Long, lastModifiedMs: Long): String =
            NextcloudChunkedUploadEngine.buildChunkSessionKey(destinationPath, totalBytes, lastModifiedMs)

        fun buildProppatchFavoriteXml(favorite: Boolean): String = NextcloudDavExtensions.buildProppatchFavoriteXml(favorite)
        fun buildProppatchTagsXml(tags: List<String>): String = NextcloudDavExtensions.buildProppatchTagsXml(tags)
        fun buildBasicSearchXml(hrefScope: String, query: String, limit: Int = 200): String =
            NextcloudDavExtensions.buildBasicSearchXml(hrefScope, query, limit)
    }
}
