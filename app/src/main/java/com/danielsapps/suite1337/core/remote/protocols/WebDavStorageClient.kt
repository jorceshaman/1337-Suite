package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerScanProgressThrottler
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter
import com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudLockedException
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.ensureRemoteParentDirs
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.executeHttp
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.executePropfind
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.executePropfindStream
import com.danielsapps.suite1337.core.remote.protocols.WebDavTransferAndChunkOps.ChunkedMidstreamAbortException
import com.danielsapps.suite1337.core.remote.protocols.WebDavTransferAndChunkOps.WebDavExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.protocols.WebDavTransferAndChunkOps.WebDavManagedInputStream
import com.danielsapps.suite1337.core.remote.protocols.WebDavTransferAndChunkOps.executeStreamingPut
import com.danielsapps.suite1337.core.remote.protocols.WebDavTransferAndChunkOps.tryNextcloudChunkedUpload
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.LOCK_EXCLUSIVE_WRITE_BODY
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.MAX_XML_BODY_BYTES
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.PROPFIND_LIST_BODY
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.PROPFIND_QUOTA_BODY
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildTargetUrl
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.decodeUrlPath
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.parseSpec
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.resolveNextcloudUploadsBaseUrl
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Pure-Kotlin WebDAV client supporting Nextcloud / OwnCloud / RFC 4918 WebDAV servers with
 * HTTP/TLS transport ([WebDavHttpTransport]), XXE-safe XML parsing ([WebDavXmlAndHelpers]),
 * and chunked/streaming transfers ([WebDavTransferAndChunkOps]).
 */
class WebDavStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val chunkUploadThresholdBytes: Long = ServiceTransferPolicy.WEBDAV_CHUNK_THRESHOLD_BYTES,
    private val chunkSizeBytes: Long = ServiceTransferPolicy.WEBDAV_CHUNK_SIZE_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID,
    private val configProvider: (suspend () -> RemoteServiceConfig?)? = null
) : RemoteProtocolStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.WEBDAV
    override val scheme: String = "webdav"
    override val providerType: ExplorerProviderType = ExplorerProviderType.WEBDAV
    override val defaultDisplayName: String = "WebDAV Server"

    data class RawDavResponse(
        val statusCode: Int,
        val headers: Map<String, List<String>>,
        val bodyBytes: ByteArray
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
        fun bodyText(): String = bodyBytes.toString(StandardCharsets.UTF_8)
    }

    data class DavPropEntry(
        val hrefPath: String,
        val displayName: String?,
        val isCollection: Boolean,
        val contentLength: Long,
        val lastModifiedMs: Long,
        val contentType: String?,
        val etag: String?,
        val quotaUsedBytes: Long?,
        val quotaAvailableBytes: Long?,
        val remoteFileId: String? = null,
        val ocSizeBytes: Long? = null,
        val permissions: String? = null,
        val isFavorite: Boolean = false,
        val tags: List<String> = emptyList(),
        val hasPreview: Boolean = false,
        val isEncrypted: Boolean = false,
        val trashbinFilename: String? = null,
        val trashbinOriginalLocation: String? = null,
        val trashbinDeletionTimeSec: Long = 0L,
        val checksumSha256: String? = null,
    )

    class DavHttpStatusException(
        val statusCode: Int,
        message: String
    ) : IOException(message)

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> =
        listDirectory(virtualPath, includeHidden, onScanProgress = null)

    override suspend fun listDirectory(
        virtualPath: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> = withDavEndpoint { resolved, spec ->
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val targetUrl = buildTargetUrl(spec, normPath, trailingSlash = true)
        val targetDecodedPath = decodeUrlPath(URI(targetUrl).rawPath ?: "/").trimEnd('/').ifEmpty { "/" }
        val sharedParentUri = ExplorerEntry.buildParentUri(providerType, mountId, normPath)
        val throttler = ExplorerScanProgressThrottler(onScanProgress)
        val hintsBuilder = ExplorerSidecarFilter.collectHintsBuilder()
        val result = ArrayList<ExplorerNode>(256)
        var hasNomedia = false
        executePropfindStream(
            url = targetUrl,
            depth = "1",
            xmlBody = PROPFIND_LIST_BODY,
            config = resolved.config,
            isLocalTier = resolved.isLocalTier
        ) { hrefPath, displayName, isCollection, contentLength, lastModifiedMs ->
            val entryDecodedPath = decodeUrlPath(hrefPath).trimEnd('/').ifEmpty { "/" }
            if (entryDecodedPath == targetDecodedPath) return@executePropfindStream
            val name = entryDecodedPath.substringAfterLast('/').ifBlank {
                displayName?.takeIf { it.isNotBlank() } ?: return@executePropfindStream
            }
            hintsBuilder.observe(name)
            if (name.equals(".nomedia", ignoreCase = true)) hasNomedia = true
            val hidden = name.startsWith(".")
            if (ExplorerSidecarFilter.shouldHideFromListing(name, includeHidden, hidden)) return@executePropfindStream
            result.add(
                ExplorerEntry.createListed(
                    parentUri = sharedParentUri,
                    parentPath = normPath,
                    mountId = mountId,
                    providerType = providerType,
                    name = name,
                    sizeBytes = if (isCollection) 0L else contentLength.coerceAtLeast(0L),
                    modifiedMs = lastModifiedMs.coerceAtLeast(0L),
                    isDirectory = isCollection,
                    isHidden = hidden
                )
            )
            throttler.onItemDiscovered(result.size)
        }
        if (hasNomedia) {
            for (i in result.indices) {
                val n = result[i]
                if (!n.isDirectory) result[i] = n.withNomediaSentinel(true)
            }
        }
        FolderAuxSidecarHintsRegistry.record(mountId, normPath, hintsBuilder.build())
        throttler.flushFinal(result.size)
        result
    }

    override suspend fun stat(virtualPath: String): ExplorerNode? = withDavEndpoint { resolved, spec ->
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val targetUrl = buildTargetUrl(spec, normPath, trailingSlash = normPath == "/")
        val entries = try {
            executePropfind(targetUrl, "0", PROPFIND_LIST_BODY, resolved.config, resolved.isLocalTier)
        } catch (e: DavHttpStatusException) {
            if (e.statusCode == 404 || e.statusCode == 410) return@withDavEndpoint null
            throw e
        }
        val entry = entries.firstOrNull() ?: return@withDavEndpoint null
        val name = if (normPath == "/") defaultDisplayName else normPath.substringAfterLast('/')
        RemoteEndpointHelper.toExplorerNode(
            mountId = mountId, scheme = scheme, providerType = providerType, virtualPath = normPath,
            name = name, isDirectory = entry.isCollection, sizeBytes = entry.contentLength,
            lastModifiedMs = entry.lastModifiedMs, mimeType = entry.contentType
        )
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream =
        withContext(Dispatchers.IO) {
            require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
            val resolved = RemoteEndpointHelper.resolveEndpoint(
                serviceId, serverConfigRepository, endpointResolver, configProvider = configProvider
            )
            val permit = transferPolicy.acquirePermit(serviceId, TransferDirection.DOWNLOAD, sessionKey = mountId)
            val spec = parseSpec(resolved.activeUrl, resolved.config, resolved.isLocalTier)
            val url = buildTargetUrl(spec, ExplorerPathUtils.normalizePath(virtualPath), trailingSlash = false)
            val headers = if (offsetBytes > 0L) mapOf("Range" to "bytes=$offsetBytes-") else emptyMap()
            openRawDavStream("GET", url, headers, resolved.config, resolved.isLocalTier, permit, offsetBytes)
        }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        require(!append) { "WebDAV does not support native append streams without full overwrite; buffer or use uploadFromStream." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val tempFile = File.createTempFile("dav_out_", ".tmp")
        object : OutputStream() {
            private val fileOut = tempFile.outputStream().buffered(512 * 1024)
            private val closed = AtomicBoolean(false)
            private val totalWritten = AtomicLong(0L)
            override fun write(b: Int) { fileOut.write(b); totalWritten.incrementAndGet() }
            override fun write(b: ByteArray, off: Int, len: Int) {
                fileOut.write(b, off, len)
                if (len > 0) totalWritten.addAndGet(len.toLong())
            }
            override fun flush() = fileOut.flush()
            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    fileOut.close()
                    val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
                    val name = normPath.substringAfterLast('/')
                    runBlocking(Dispatchers.IO) {
                        tempFile.inputStream().buffered().use { inStream ->
                            uploadFromStream(parent, name, mimeType, tempFile.length(), true, inStream)
                        }
                    }
                } finally {
                    runCatching { tempFile.delete() }
                }
            }
        }
    }

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("WebDAV file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot open directory as random access: $virtualPath")
            WebDavExplorerRandomAccess({ pos -> openInputStream(virtualPath, pos) }, node.sizeBytes.coerceAtLeast(0L))
        }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("WebDAV streaming file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot stream WebDAV directory: $virtualPath")
            val len = node.sizeBytes.coerceAtLeast(0L)
            object : RemoteRandomAccessSource {
                override val totalLengthBytes: Long = len
                override fun openStreamAt(offsetBytes: Long): InputStream =
                    runBlocking(Dispatchers.IO) { openInputStream(virtualPath, offsetBytes) }
                override fun close() = Unit
            }
        }

    override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode =
        withDavEndpoint { resolved, spec ->
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtualPath, name)
            ensureRemoteParentDirs(spec, targetVirtual, true, resolved.config, resolved.isLocalTier)
            RemoteEndpointHelper.toExplorerNode(
                mountId, scheme, providerType, targetVirtual, name, true, 0L, System.currentTimeMillis()
            )
        }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode =
        withDavEndpoint { resolved, spec ->
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
            val srcUrl = buildTargetUrl(spec, normPath, false)
            val dstUrl = buildTargetUrl(spec, targetVirtual, false)
            executeHttp("MOVE", srcUrl, mapOf("Destination" to dstUrl, "Overwrite" to "T"), null, resolved.config, resolved.isLocalTier).use { resp ->
                if (resp.statusCode !in 200..299) {
                    throw DavHttpStatusException(resp.statusCode, "WebDAV MOVE failed (${resp.statusCode})")
                }
            }
            stat(targetVirtual) ?: RemoteEndpointHelper.toExplorerNode(
                mountId, scheme, providerType, targetVirtual, cleanName, false, 0L, System.currentTimeMillis()
            )
        }

    override suspend fun moveOnServer(
        sourceClient: RemoteProtocolStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String?, overwrite: Boolean
    ): ExplorerNode? = davServerMoveOrCopyWithStats(sourceClient, sourcePath, targetParentPath, targetName, overwrite, false, null, 0L, null).node

    override suspend fun moveOnServerWithStats(
        sourceClient: RemoteProtocolStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String?, overwrite: Boolean, sourceIsDirectory: Boolean?, sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult =
        davServerMoveOrCopyWithStats(sourceClient, sourcePath, targetParentPath, targetName, overwrite, false, sourceIsDirectory, sourceSizeBytesHint, onProgress)

    override suspend fun copyOnServer(
        sourceClient: RemoteProtocolStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String?, overwrite: Boolean, onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = davServerMoveOrCopyWithStats(
        sourceClient, sourcePath, targetParentPath, targetName, overwrite, true, null, 0L
    ) { _, _, bytes, _ -> onProgress(bytes, 0L) }.node

    override suspend fun copyOnServerWithStats(
        sourceClient: RemoteProtocolStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String?, overwrite: Boolean, sourceIsDirectory: Boolean?, sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult =
        davServerMoveOrCopyWithStats(sourceClient, sourcePath, targetParentPath, targetName, overwrite, true, sourceIsDirectory, sourceSizeBytesHint, onProgress)

    private suspend fun davServerMoveOrCopyWithStats(
        sourceClient: RemoteProtocolStorageClient, sourcePath: String, targetParentPath: String,
        targetName: String?, overwrite: Boolean, isCopy: Boolean,
        sourceIsDirectory: Boolean?, sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult = withDavEndpoint { resolved, spec ->
        val unsupported = com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        if (sourceClient.mountId != mountId) return@withDavEndpoint unsupported
        val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
        val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return@withDavEndpoint unsupported }
        )
        val dstVirtual = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (!isCopy && normSrc == dstVirtual) {
            val node = stat(dstVirtual) ?: return@withDavEndpoint unsupported
            val bytes = if (node.isDirectory) 0L else maxOf(node.sizeBytes, sourceSizeBytesHint)
            return@withDavEndpoint com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(
                node, com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, if (node.isDirectory) 0 else 1, if (node.isDirectory) 1 else 0, bytes)
            )
        }
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtual)) {
            throw IOException("Cannot ${if (isCopy) "copy" else "move"} a folder into itself or a subfolder.")
        }
        val srcNode = runCatching { stat(normSrc) }.getOrNull()
        val srcIsDir = srcNode?.isDirectory ?: (sourceIsDirectory == true)
        val clockMs = { System.nanoTime() / 1_000_000L }
        val deadlineMs = clockMs() + 400L
        suspend fun walkDavBounded(root: String): Triple<Int, Long, Boolean> {
            var fc = 0; var bc = 0L; var trunc = false
            val q = ArrayDeque<String>().apply { addLast(root) }
            while (q.isNotEmpty()) {
                if (clockMs() >= deadlineMs) { trunc = true; break }
                val d = q.removeLast()
                val kids = runCatching { listDirectory(d, includeHidden = true) }.getOrNull() ?: run { trunc = true; break }
                var seen = 0
                for (k in kids) {
                    if (k.isDirectory) q.addLast(k.path) else { fc++; bc += k.sizeBytes.coerceAtLeast(0L) }
                    if ((++seen and 63) == 0 && clockMs() >= deadlineMs) { trunc = true; break }
                }
                if (trunc) break
            }
            return Triple(fc, bc, trunc)
        }
        if (!isCopy && overwrite && srcIsDir) {
            val dstNode = runCatching { stat(dstVirtual) }.getOrNull()
            if (dstNode?.isDirectory == true) {
                val stats = mergeMoveDirectoryWebDav(resolved, spec, normSrc, dstVirtual, deadlineMs, clockMs, onProgress)
                val node = RemoteEndpointHelper.toExplorerNode(
                    mountId, scheme, providerType, dstVirtual, cleanName, true, 0L, System.currentTimeMillis()
                )
                return@withDavEndpoint com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(node, stats)
            }
        }
        ensureRemoteParentDirs(spec, dstVirtual, false, resolved.config, resolved.isLocalTier)
        val srcUrl = buildTargetUrl(spec, normSrc, srcIsDir)
        val dstUrl = buildTargetUrl(spec, dstVirtual, srcIsDir)
        val headers = LinkedHashMap<String, String>().apply {
            put("Destination", dstUrl)
            put("Overwrite", if (overwrite) "T" else "F")
            if (isCopy) put("Depth", "infinity")
        }
        val method = if (isCopy) "COPY" else "MOVE"
        executeHttp(method, srcUrl, headers, null, resolved.config, resolved.isLocalTier).use { resp ->
            when {
                resp.statusCode in 200..299 -> Unit
                resp.statusCode == 405 || resp.statusCode == 501 -> return@withDavEndpoint unsupported
                else -> throw DavHttpStatusException(resp.statusCode, "WebDAV $method failed (${resp.statusCode})")
            }
        }
        val stats = if (srcIsDir) {
            val (fc, bc, trunc) = walkDavBounded(dstVirtual)
            onProgress?.invoke(fc, 1, bc, cleanName)
            com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, fc, 1, bc, trunc)
        } else {
            val bytes = maxOf(srcNode?.sizeBytes ?: 0L, sourceSizeBytesHint)
            onProgress?.invoke(1, 0, bytes, cleanName)
            com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, 1, 0, bytes)
        }
        val node = RemoteEndpointHelper.toExplorerNode(
            mountId, scheme, providerType, dstVirtual, cleanName, srcIsDir,
            if (srcIsDir) 0L else stats.logicalBytesProcessed, System.currentTimeMillis()
        )
        com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(node, stats)
    }

    private suspend fun mergeMoveDirectoryWebDav(
        resolved: ResolvedRemoteEndpoint,
        spec: WebDavEndpointSpec,
        srcRootVirtual: String,
        dstRootVirtual: String,
        deadlineMs: Long,
        clockMs: () -> Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats {
        data class Frame(val srcDir: String, val dstDir: String, val cleanup: Boolean)
        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(srcRootVirtual, dstRootVirtual, cleanup = false))
        var filesDone = 0; var bytesDone = 0L; var trunc = false; var lastEmitMs = clockMs()
        while (stack.isNotEmpty()) {
            val frame = stack.removeLast()
            if (frame.cleanup) {
                executeHttp("DELETE", buildTargetUrl(spec, frame.srcDir, true), emptyMap(), null, resolved.config, resolved.isLocalTier).use { resp ->
                    if (resp.statusCode !in 200..299 && resp.statusCode != 404) {
                        throw DavHttpStatusException(resp.statusCode, "WebDAV DELETE failed (${resp.statusCode})")
                    }
                }
                continue
            }
            ensureRemoteParentDirs(spec, frame.dstDir, true, resolved.config, resolved.isLocalTier)
            val srcChildren = listDirectory(frame.srcDir, includeHidden = true)
            val dstChildrenByName = listDirectory(frame.dstDir, includeHidden = true).associateBy { it.name }
            stack.addLast(Frame(frame.srcDir, frame.dstDir, cleanup = true))
            for (child in srcChildren) {
                val cSrc = ExplorerPathUtils.joinPath(frame.srcDir, child.name)
                val cDst = ExplorerPathUtils.joinPath(frame.dstDir, child.name)
                val existingDst = dstChildrenByName[child.name]
                if (child.isDirectory) {
                    when {
                        existingDst == null -> {
                            executeHttp("MOVE", buildTargetUrl(spec, cSrc, true), mapOf("Destination" to buildTargetUrl(spec, cDst, true), "Overwrite" to "F"), null, resolved.config, resolved.isLocalTier).use { resp ->
                                if (resp.statusCode !in 200..299) throw DavHttpStatusException(resp.statusCode, "WebDAV MOVE failed (${resp.statusCode})")
                            }
                            if (!trunc && clockMs() < deadlineMs) {
                                val q = ArrayDeque<String>().apply { addLast(cDst) }
                                while (q.isNotEmpty()) {
                                    if (clockMs() >= deadlineMs) { trunc = true; break }
                                    val kids = runCatching { listDirectory(q.removeLast(), includeHidden = true) }.getOrNull() ?: run { trunc = true; break }
                                    for (k in kids) if (k.isDirectory) q.addLast(k.path) else { filesDone++; bytesDone += k.sizeBytes.coerceAtLeast(0L) }
                                }
                            } else trunc = true
                        }
                        existingDst.isDirectory -> stack.addLast(Frame(cSrc, cDst, cleanup = false))
                        else -> {
                            executeHttp("MOVE", buildTargetUrl(spec, cSrc, true), mapOf("Destination" to buildTargetUrl(spec, cDst, false), "Overwrite" to "T"), null, resolved.config, resolved.isLocalTier).use { resp ->
                                if (resp.statusCode !in 200..299) throw DavHttpStatusException(resp.statusCode, "WebDAV MOVE failed (${resp.statusCode})")
                            }
                        }
                    }
                } else {
                    if (existingDst?.isDirectory == true) throw IOException("Cannot overwrite WebDAV folder with file: ${child.name}")
                    executeHttp("MOVE", buildTargetUrl(spec, cSrc, false), mapOf("Destination" to buildTargetUrl(spec, cDst, false), "Overwrite" to "T"), null, resolved.config, resolved.isLocalTier).use { resp ->
                        if (resp.statusCode !in 200..299) throw DavHttpStatusException(resp.statusCode, "WebDAV MOVE failed (${resp.statusCode})")
                    }
                    filesDone++; bytesDone += child.sizeBytes.coerceAtLeast(0L)
                    if (onProgress != null && clockMs() - lastEmitMs >= 300L) {
                        lastEmitMs = clockMs(); onProgress(filesDone, 1, bytesDone, child.name)
                    }
                }
            }
        }
        onProgress?.invoke(filesDone, 1, bytesDone, dstRootVirtual.substringAfterLast('/'))
        return com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, filesDone, 1, bytesDone, trunc)
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean =
        withDavEndpoint { resolved, spec ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            if (normPath == "/") return@withDavEndpoint false
            executeHttp("DELETE", buildTargetUrl(spec, normPath, false), emptyMap(), null, resolved.config, resolved.isLocalTier).use { resp ->
                when (resp.statusCode) {
                    in 200..299 -> true
                    404, 410 -> false
                    else -> throw DavHttpStatusException(resp.statusCode, "WebDAV DELETE failed (${resp.statusCode})")
                }
            }
        }

    override suspend fun uploadFromStream(
        targetParentVirtualPath: String, fileName: String, mimeType: String, totalBytesHint: Long,
        overwriteExisting: Boolean, input: InputStream, isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): RemoteUploadOutcome = uploadFromStreamWithMetadata(
        targetParentVirtualPath, fileName, mimeType, totalBytesHint, overwriteExisting, input, isCancelled, onProgress
    )

    override suspend fun uploadFromStreamWithMetadata(
        targetParentVirtualPath: String, fileName: String, mimeType: String, totalBytesHint: Long,
        overwriteExisting: Boolean, input: InputStream, isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit,
        lastModifiedMs: Long, resumableSessionUri: String?, resumeOffsetBytes: Long,
        onSessionCheckpoint: (suspend (bytesWritten: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit)?,
        ifMatchEtag: String?, lockToken: String?
    ): RemoteUploadOutcome = transferPolicy.withTransferPermit(
        serviceId, TransferDirection.UPLOAD, totalBytesHint.coerceAtLeast(0L), mountId
    ) {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId, serverConfigRepository, endpointResolver, configProvider = configProvider
        )
        val spec = parseSpec(resolved.activeUrl, resolved.config, resolved.isLocalTier)
        val cleanName = ExplorerPathUtils.validateSingleName(fileName)
        val targetVirtual = ExplorerPathUtils.joinPath(ExplorerPathUtils.normalizePath(targetParentVirtualPath), cleanName)
        val targetUrl = buildTargetUrl(spec, targetVirtual, false)
        if (!overwriteExisting && stat(targetVirtual) != null) {
            throw IOException("Remote WebDAV file already exists: $targetVirtual")
        }
        withContext(Dispatchers.IO) {
            ensureRemoteParentDirs(spec, targetVirtual, false, resolved.config, resolved.isLocalTier)
        }
        val ncBase = resolveNextcloudUploadsBaseUrl(spec)
        var uploadedBytes = 0L
        var usedChunked = false
        if (totalBytesHint > chunkUploadThresholdBytes && ncBase != null) {
            val chunkRes = runCatching {
                tryNextcloudChunkedUpload(
                    ncBase, targetUrl, totalBytesHint, chunkSizeBytes, mimeType, overwriteExisting,
                    input, resolved.config, resolved.isLocalTier, isCancelled, onProgress
                )
            }
            val bytesOrNull = chunkRes.getOrNull()
            if (bytesOrNull != null) {
                uploadedBytes = bytesOrNull
                usedChunked = true
            } else {
                val err = chunkRes.exceptionOrNull()
                if (err is CancellationException || (err is ChunkedMidstreamAbortException && err.bytesAlreadyConsumed > 0L)) {
                    throw err
                }
            }
        }
        if (!usedChunked) {
            uploadedBytes = withContext(Dispatchers.IO) {
                executeStreamingPut(
                    targetUrl, mimeType, totalBytesHint, overwriteExisting, input, resolved.config, resolved.isLocalTier,
                    isCancelled, onProgress,
                    extraHeaders = buildMap {
                        if (!ifMatchEtag.isNullOrBlank()) {
                            val cleanEtag = ifMatchEtag.trim()
                            put("If-Match", if (cleanEtag.startsWith("\"")) cleanEtag else "\"$cleanEtag\"")
                        }
                        if (!lockToken.isNullOrBlank()) put("If", formatLockIfHeader(lockToken))
                        if (lastModifiedMs > 0L) put("X-OC-MTime", (lastModifiedMs / 1000L).toString())
                    }
                )
            }
        }
        if (uploadedBytes > 0L) quotaMonitor.recordTransferCompleted(serviceId, uploadedBytes = uploadedBytes)
        val finalNode = stat(targetVirtual) ?: RemoteEndpointHelper.toExplorerNode(
            mountId, scheme, providerType, targetVirtual, cleanName, false, uploadedBytes, System.currentTimeMillis(), mimeType
        )
        RemoteUploadOutcome(finalNode, uploadedBytes, "${resolved.tierLabel} • WebDAV", usedChunked)
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withDavEndpoint { resolved, spec ->
        val rootUrl = buildTargetUrl(spec, "/", true)
        executeHttp(
            "PROPFIND", rootUrl,
            mapOf("Depth" to "0", "Content-Type" to "application/xml; charset=utf-8"),
            PROPFIND_QUOTA_BODY.toByteArray(StandardCharsets.UTF_8),
            resolved.config, resolved.isLocalTier
        ).use { resp ->
            if (resp.statusCode !in 200..299 && resp.statusCode != 207) return@withDavEndpoint null
            val headerUsed = resp.header("X-Quota-Used")?.toLongOrNull()
            val headerAvail = resp.header("X-Quota-Available")?.toLongOrNull()
            val headerTotal = resp.header("X-Quota-Limit")?.toLongOrNull() ?: resp.header("X-Quota-Total")?.toLongOrNull()
            val xmlBytes = resp.readAllBytesAndClose()
            val first = if (xmlBytes.isNotEmpty()) {
                runCatching { parseExtendedMultiStatusXml(xmlBytes) }.getOrDefault(emptyList()).firstOrNull()
            } else null
            val validAvail = (first?.quotaAvailableBytes ?: headerAvail)?.takeIf { it >= 0L }
            val validUsed = (first?.quotaUsedBytes ?: headerUsed)?.takeIf { it >= 0L }
            val total = when {
                headerTotal != null && headerTotal > 0L -> headerTotal
                validUsed != null && validAvail != null -> validUsed + validAvail
                else -> null
            }
            if (validUsed == null && validAvail == null && total == null) return@withDavEndpoint null
            quotaMonitor.updateRemoteQuotaCache(serviceId, validUsed, total, validAvail, "WebDAV Quota (${resolved.tierLabel})")
            ExplorerStorageQuota(total ?: ((validUsed ?: 0L) + (validAvail ?: 0L)), validUsed ?: 0L, validAvail ?: 0L)
        }
    }

    override fun evictConnections() = Unit

    override suspend fun acquireWriteLock(virtualPath: String, timeoutSeconds: Int): String? =
        withDavEndpoint { resolved, spec ->
            val url = buildTargetUrl(spec, ExplorerPathUtils.normalizePath(virtualPath), false)
            acquireExclusiveWriteLockUrl(url, timeoutSeconds, resolved.config, resolved.isLocalTier)
        }

    override suspend fun releaseWriteLock(virtualPath: String, lockToken: String) {
        runCatching {
            withDavEndpoint { resolved, spec ->
                val url = buildTargetUrl(spec, ExplorerPathUtils.normalizePath(virtualPath), false)
                releaseWriteLockUrl(url, lockToken, resolved.config, resolved.isLocalTier)
            }
        }
    }

    internal fun executeRawDavRequest(
        method: String, url: String, headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null, config: RemoteServiceConfig, isLocalTier: Boolean,
        maxResponseBytes: Int = MAX_XML_BODY_BYTES
    ): RawDavResponse = executeHttp(method, url, headers, bodyBytes, config, isLocalTier).use { resp ->
        RawDavResponse(resp.statusCode, resp.headers, resp.readAllBytesAndClose(maxResponseBytes))
    }

    internal fun openRawDavStream(
        method: String, url: String, headers: Map<String, String> = emptyMap(),
        config: RemoteServiceConfig, isLocalTier: Boolean,
        permit: ServiceTransferPolicy.TransferPermit, offsetBytes: Long = 0L
    ): InputStream {
        var head: WebDavHttpResponseHead? = null
        try {
            head = executeHttp(method, url, headers, null, config, isLocalTier)
            if (head.statusCode == 416 && offsetBytes > 0L) {
                head.close(); permit.close()
                return ByteArrayInputStream(ByteArray(0))
            }
            if (head.statusCode !in 200..299) {
                val code = head.statusCode
                val errBody = runCatching { head.readAllBytesAndClose(4096).decodeToString() }.getOrDefault("")
                throw DavHttpStatusException(code, "WebDAV $method failed ($code): $errBody")
            }
            if (offsetBytes > 0L && head.statusCode == 200) {
                var toSkip = offsetBytes
                val scratch = ByteArray(16 * 1024)
                while (toSkip > 0L) {
                    val n = head.bodyStream.read(scratch, 0, min(scratch.size.toLong(), toSkip).toInt())
                    if (n <= 0) break
                    toSkip -= n
                }
            }
            return WebDavManagedInputStream(head, permit) { downloaded ->
                if (downloaded > 0L) {
                    runBlocking(Dispatchers.IO) { quotaMonitor.recordTransferCompleted(serviceId, downloadedBytes = downloaded) }
                }
            }
        } catch (t: Throwable) {
            runCatching { head?.close() }
            runCatching { permit.close() }
            throw t
        }
    }

    internal fun acquireExclusiveWriteLockUrl(
        url: String, timeoutSeconds: Int, config: RemoteServiceConfig, isLocalTier: Boolean
    ): String? = executeHttp(
        "LOCK", url,
        mapOf("Content-Type" to "application/xml; charset=utf-8", "Timeout" to "Second-${timeoutSeconds.coerceIn(60, 7200)}", "Depth" to "0"),
        LOCK_EXCLUSIVE_WRITE_BODY.toByteArray(StandardCharsets.UTF_8), config, isLocalTier
    ).use { resp ->
        when (resp.statusCode) {
            in 200..299 -> {
                val headerToken = resp.header("Lock-Token")?.trim()?.removeSurrounding("<", ">")
                val bodyBytes = resp.readAllBytesAndClose(64 * 1024)
                headerToken?.takeIf { it.isNotBlank() } ?: extractLockTokenFromXml(bodyBytes)
            }
            423 -> throw NextcloudLockedException("File is locked by another editor (HTTP 423)")
            else -> null
        }
    }

    internal fun releaseWriteLockUrl(
        url: String, lockToken: String, config: RemoteServiceConfig, isLocalTier: Boolean
    ) {
        val clean = lockToken.trim().removeSurrounding("<", ">")
        if (clean.isEmpty()) return
        executeHttp("UNLOCK", url, mapOf("Lock-Token" to "<$clean>"), null, config, isLocalTier).close()
    }

    internal suspend fun executeStreamingPutWithHeaders(
        url: String, mimeType: String, totalBytesHint: Long, overwriteExisting: Boolean,
        input: InputStream, config: RemoteServiceConfig, isLocalTier: Boolean,
        extraHeaders: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long = executeStreamingPut(
        url, mimeType, totalBytesHint, overwriteExisting, input, config, isLocalTier, isCancelled, onProgress, extraHeaders
    )

    private suspend fun <T> withDavEndpoint(block: suspend (ResolvedRemoteEndpoint, WebDavEndpointSpec) -> T): T {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId, serverConfigRepository, endpointResolver, configProvider = configProvider
        )
        val spec = parseSpec(resolved.activeUrl, resolved.config, resolved.isLocalTier)
        return try {
            withContext(Dispatchers.IO) { block(resolved, spec) }
        } catch (t: Throwable) {
            if (t is CancellationException || t is DavHttpStatusException) throw t
            val refreshed = RemoteEndpointHelper.resolveEndpoint(
                serviceId, serverConfigRepository, endpointResolver, forceRefresh = true, configProvider = configProvider
            )
            val refreshedSpec = parseSpec(refreshed.activeUrl, refreshed.config, refreshed.isLocalTier)
            withContext(Dispatchers.IO) { block(refreshed, refreshedSpec) }
        }
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "webdav_primary"

        fun formatLockIfHeader(lockToken: String): String = WebDavXmlAndHelpers.formatLockIfHeader(lockToken)

        fun extractLockTokenFromXml(xmlBytes: ByteArray): String? = WebDavXmlAndHelpers.extractLockTokenFromXml(xmlBytes)

        fun parseExtendedMultiStatusXml(xmlBytes: ByteArray): List<DavPropEntry> =
            WebDavXmlAndHelpers.parseExtendedMultiStatusXml(xmlBytes)
    }
}
