package com.danielsapps.suite1337.core.remote.s3

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.cloud.CloudDriveStorageClient
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpBytesResponse
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpException
import com.danielsapps.suite1337.core.remote.cloud.CloudHttpStreamResponse
import com.danielsapps.suite1337.core.remote.cloud.CloudManagedInputStream
import com.danielsapps.suite1337.core.remote.cloud.CloudRangeExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.cloud.CloudSpoolingOutputStream
import com.danielsapps.suite1337.core.remote.cloud.CloudStreamHelpers
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.RemoteUploadOutcome
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-HTTP AWS Signature Version 4 S3-compatible object storage client supporting MinIO (2-tier LAN),
 * Cloudflare R2, Backblaze B2, and Amazon S3 endpoints:
 * - `ListObjectsV2` paginated directory & prefix listing + `.nomedia` detection
 * - Streaming `GET` with HTTP `Range: bytes=<offset>-` seeking for Media3 / LibVLC / Hex viewer
 * - Single `PUT` and S3 Multipart Uploads (`?uploads`, part `PUT`s, `CompleteMultipartUpload`, `AbortMultipartUpload`)
 * - Server-side copy (`x-amz-copy-source`) rename & recursive prefix delete
 * - Configurable bucket/prefix quota aggregation published to [ServiceQuotaMonitor]
 */
class S3StorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    private val multipartThresholdBytes: Long = ServiceTransferPolicy.S3_MULTIPART_THRESHOLD_BYTES,
    private val multipartPartBytes: Long = ServiceTransferPolicy.S3_MULTIPART_PART_BYTES,
    override val mountId: String = DEFAULT_MOUNT_ID,
    private val configProvider: (suspend () -> RemoteServiceConfig?)? = null
) : CloudDriveStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.S3
    override val scheme: String = "s3"
    override val providerType: ExplorerProviderType = ExplorerProviderType.S3
    override val defaultDisplayName: String = "S3 Object Storage"

    private data class S3ObjectEntry(
        val key: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val etag: String?
    )

    private data class ListObjectsV2Page(
        val objects: List<S3ObjectEntry>,
        val commonPrefixes: List<String>,
        val isTruncated: Boolean,
        val nextContinuationToken: String?,
        val keyCount: Int
    )

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> =
        withContext(Dispatchers.IO) {
            val resolved = RemoteEndpointHelper.resolveEndpoint(
                serviceId = serviceId,
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                configProvider = configProvider
            )
            val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val dirPrefix = spec.toObjectKey(normPath, isDirectory = true)

            val nodes = LinkedHashMap<String, ExplorerNode>()
            var continuationToken: String? = null
            var hasNomedia = false

            while (true) {
                val query = mutableListOf(
                    "list-type" to "2",
                    "delimiter" to "/",
                    "max-keys" to "1000"
                )
                if (dirPrefix.isNotEmpty()) {
                    query += "prefix" to dirPrefix
                }
                if (!continuationToken.isNullOrBlank()) {
                    query += "continuation-token" to continuationToken
                }
                val page = executeListObjectsV2(spec, resolved.config, query)

                for (prefix in page.commonPrefixes) {
                    val rel = prefix.removePrefix(dirPrefix).trim('/')
                    if (rel.isEmpty() || '/' in rel) continue
                    val hidden = rel.startsWith(".")
                    if (!includeHidden && hidden) continue
                    val childPath = ExplorerPathUtils.joinPath(normPath, rel)
                    nodes[childPath] = RemoteEndpointHelper.toExplorerNode(
                        mountId = mountId,
                        scheme = scheme,
                        providerType = providerType,
                        virtualPath = childPath,
                        name = rel,
                        isDirectory = true,
                        sizeBytes = 0L,
                        lastModifiedMs = 0L
                    )
                }

                for (obj in page.objects) {
                    val rel = obj.key.removePrefix(dirPrefix)
                    if (rel.isEmpty() || rel == "/") continue
                    if (rel.endsWith("/") && obj.sizeBytes == 0L) {
                        val dirName = rel.trimEnd('/')
                        if (dirName.isNotEmpty() && '/' !in dirName) {
                            val hidden = dirName.startsWith(".")
                            if (!includeHidden && hidden) continue
                            val childPath = ExplorerPathUtils.joinPath(normPath, dirName)
                            nodes.putIfAbsent(
                                childPath,
                                RemoteEndpointHelper.toExplorerNode(
                                    mountId = mountId,
                                    scheme = scheme,
                                    providerType = providerType,
                                    virtualPath = childPath,
                                    name = dirName,
                                    isDirectory = true,
                                    sizeBytes = 0L,
                                    lastModifiedMs = obj.lastModifiedMs
                                )
                            )
                        }
                        continue
                    }
                    if ('/' in rel) continue
                    if (rel == ".nomedia") hasNomedia = true
                    val hidden = rel.startsWith(".")
                    if (!includeHidden && hidden) continue
                    val childPath = ExplorerPathUtils.joinPath(normPath, rel)
                    nodes[childPath] = RemoteEndpointHelper.toExplorerNode(
                        mountId = mountId,
                        scheme = scheme,
                        providerType = providerType,
                        virtualPath = childPath,
                        name = rel,
                        isDirectory = false,
                        sizeBytes = obj.sizeBytes,
                        lastModifiedMs = obj.lastModifiedMs
                    )
                }

                if (!page.isTruncated || page.nextContinuationToken.isNullOrBlank()) break
                continuationToken = page.nextContinuationToken
            }

            if (hasNomedia) {
                nodes.values.map { n -> if (n.isDirectory) n else n.copy(hasNomediaSentinel = true) }
            } else {
                nodes.values.toList()
            }
        }

    override suspend fun stat(virtualPath: String): ExplorerNode? = withContext(Dispatchers.IO) {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/") {
            return@withContext RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = "/",
                name = resolved.config.displayLabel.ifBlank { spec.bucket },
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        }

        val fileKey = spec.toObjectKey(normPath, isDirectory = false)
        val fileTarget = spec.buildTarget(fileKey)
        val headResp = runCatching {
            executeSignedBytes(
                method = "HEAD",
                target = fileTarget,
                spec = spec,
                config = resolved.config,
                acceptedStatuses = setOf(200, 404)
            )
        }.getOrNull()

        val name = normPath.substringAfterLast('/')
        if (headResp != null && headResp.statusCode == 200) {
            val size = headResp.header("Content-Length")?.toLongOrNull() ?: 0L
            val mime = headResp.header("Content-Type")
            val modified = parseHttpDateMs(headResp.header("Last-Modified"))
            return@withContext RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = name,
                isDirectory = false,
                sizeBytes = size,
                lastModifiedMs = modified,
                mimeType = mime
            )
        }

        val dirPrefix = spec.toObjectKey(normPath, isDirectory = true)
        val listPage = executeListObjectsV2(
            spec = spec,
            config = resolved.config,
            queryParams = listOf(
                "list-type" to "2",
                "prefix" to dirPrefix,
                "max-keys" to "1"
            )
        )
        if (listPage.keyCount > 0 || listPage.objects.isNotEmpty() || listPage.commonPrefixes.isNotEmpty()) {
            RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = name,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = 0L
            )
        } else null
    }

    override suspend fun openInputStream(virtualPath: String, offsetBytes: Long): InputStream =
        withContext(Dispatchers.IO) {
            require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
            val resolved = RemoteEndpointHelper.resolveEndpoint(
                serviceId = serviceId,
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                configProvider = configProvider
            )
            val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
            val objectKey = spec.toObjectKey(virtualPath, isDirectory = false)
            val target = spec.buildTarget(objectKey)
            val extraHeaders = if (offsetBytes > 0L) mapOf("Range" to "bytes=$offsetBytes-") else emptyMap()

            val permit = transferPolicy.acquirePermit(
                serviceId = serviceId,
                direction = TransferDirection.DOWNLOAD,
                sessionKey = mountId
            )
            var streamResp: CloudHttpStreamResponse? = null
            try {
                streamResp = openSignedStream(
                    method = "GET",
                    target = target,
                    spec = spec,
                    config = resolved.config,
                    extraHeaders = extraHeaders
                )
                if (streamResp.statusCode == 416 && offsetBytes > 0L) {
                    streamResp.close()
                    permit.close()
                    return@withContext ByteArrayInputStream(ByteArray(0))
                }
                if (streamResp.statusCode !in 200..299 && streamResp.statusCode != 206) {
                    val errBody = runCatching { streamResp.bodyStream.readBytes().decodeToString() }.getOrDefault("")
                    throw CloudHttpException(
                        statusCode = streamResp.statusCode,
                        message = "S3 GET failed (HTTP ${streamResp.statusCode}): ${errBody.take(240)}",
                        responseBody = errBody
                    )
                }
                if (offsetBytes > 0L && streamResp.statusCode == 200) {
                    CloudStreamHelpers.skipExact(streamResp.bodyStream, offsetBytes)
                }
                CloudManagedInputStream(
                    response = streamResp,
                    permit = permit,
                    onClosedBytes = { bytes ->
                        runBlocking(Dispatchers.IO) {
                            quotaMonitor.recordTransferCompleted(serviceId = serviceId, downloadedBytes = bytes)
                        }
                    }
                )
            } catch (t: Throwable) {
                runCatching { streamResp?.close() }
                runCatching { permit.close() }
                throw t
            }
        }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        require(!append) { "S3 does not support native append streams." }
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        CloudSpoolingOutputStream("s3_out_") { tempFile ->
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

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("S3 object not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot open S3 folder as random access: $virtualPath")
            CloudRangeExplorerRandomAccess(node.sizeBytes) { off -> openInputStream(virtualPath, off) }
        }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource {
        val node = stat(virtualPath) ?: throw IOException("S3 object not found: $virtualPath")
        if (node.isDirectory) throw IOException("Cannot stream S3 folder: $virtualPath")
        return object : RemoteRandomAccessSource {
            override val totalLengthBytes: Long = node.sizeBytes.coerceAtLeast(0L)
            override fun openStreamAt(offsetBytes: Long): InputStream = runBlocking(Dispatchers.IO) {
                openInputStream(virtualPath, offsetBytes)
            }
            override fun close() = Unit
        }
    }

    override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(name)
        val normParent = ExplorerPathUtils.normalizePath(parentVirtualPath)
        val targetPath = ExplorerPathUtils.joinPath(normParent, cleanName)
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val dirKey = spec.toObjectKey(targetPath, isDirectory = true)
        executeSignedBytes(
            method = "PUT",
            target = spec.buildTarget(dirKey),
            spec = spec,
            config = resolved.config,
            extraHeaders = mapOf("Content-Type" to "application/x-directory"),
            bodyBytes = ByteArray(0)
        )
        return RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = targetPath,
            name = cleanName,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = System.currentTimeMillis()
        )
    }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode {
        val cleanName = ExplorerPathUtils.validateSingleName(newName)
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parentPath = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val destPath = ExplorerPathUtils.joinPath(parentPath, cleanName)
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val existingNode = stat(normPath) ?: throw IOException("S3 object not found: $virtualPath")

        if (existingNode.isDirectory) {
            val srcPrefix = spec.toObjectKey(normPath, isDirectory = true)
            val dstPrefix = spec.toObjectKey(destPath, isDirectory = true)
            val keys = listAllKeysUnderPrefix(spec, resolved.config, srcPrefix)
            if (keys.isEmpty()) {
                copyObjectServerSide(spec, resolved.config, srcPrefix, dstPrefix)
                executeSignedBytes("DELETE", spec.buildTarget(srcPrefix), spec, resolved.config)
            } else {
                for (entry in keys) {
                    val rel = entry.key.removePrefix(srcPrefix)
                    val targetKey = "$dstPrefix$rel"
                    copyObjectServerSide(spec, resolved.config, entry.key, targetKey)
                    executeSignedBytes("DELETE", spec.buildTarget(entry.key), spec, resolved.config)
                }
            }
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        } else {
            val srcKey = spec.toObjectKey(normPath, isDirectory = false)
            val dstKey = spec.toObjectKey(destPath, isDirectory = false)
            copyObjectServerSide(spec, resolved.config, srcKey, dstKey)
            executeSignedBytes("DELETE", spec.buildTarget(srcKey), spec, resolved.config)
            return stat(destPath) ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = existingNode.sizeBytes,
                lastModifiedMs = System.currentTimeMillis()
            )
        }
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        if (normPath == "/") return false
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val existing = stat(normPath) ?: return false

        if (existing.isDirectory) {
            val dirPrefix = spec.toObjectKey(normPath, isDirectory = true)
            val all = listAllKeysUnderPrefix(spec, resolved.config, dirPrefix)
            if (!recursive && all.any { it.key != dirPrefix }) {
                throw IOException("S3 folder is not empty: $normPath")
            }
            val keysToDelete = (all.map { it.key } + dirPrefix).distinct()
            deleteObjectKeysBatched(spec, resolved.config, keysToDelete)
            return true
        }

        val key = spec.toObjectKey(normPath, isDirectory = false)
        executeSignedBytes("DELETE", spec.buildTarget(key), spec, resolved.config)
        return true
    }

    /**
     * Batches deletions across `<= 1,000`-key `POST /<bucket>?delete` (`DeleteObjects`) requests
     * with Base64 `Content-MD5` + SigV4 signing (falling back to per-key `DELETE` only on HTTP `501`).
     */
    suspend fun deletePathsBatched(
        virtualPaths: List<String>,
        recursive: Boolean = true
    ): Int {
        if (virtualPaths.isEmpty()) return 0
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val keys = LinkedHashSet<String>()
        var count = 0
        for (rawPath in virtualPaths) {
            val normPath = ExplorerPathUtils.normalizePath(rawPath)
            if (normPath == "/") continue
            val existing = stat(normPath)
            if (existing?.isDirectory == true) {
                val dirPrefix = spec.toObjectKey(normPath, isDirectory = true)
                val all = listAllKeysUnderPrefix(spec, resolved.config, dirPrefix)
                if (!recursive && all.any { it.key != dirPrefix }) continue
                all.forEach { keys.add(it.key) }
                keys.add(dirPrefix)
            } else {
                keys.add(spec.toObjectKey(normPath, isDirectory = false))
            }
            count++
        }
        if (keys.isNotEmpty()) {
            deleteObjectKeysBatched(spec, resolved.config, keys.toList())
        }
        return count
    }

    private suspend fun deleteObjectKeysBatched(
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        keys: List<String>
    ) {
        if (keys.isEmpty()) return
        for (batch in keys.chunked(MAX_DELETE_OBJECTS_BATCH)) {
            val xml = buildString {
                append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
                append("<Delete><Quiet>true</Quiet>")
                for (key in batch) {
                    append("<Object><Key>")
                    append(escapeXml(key))
                    append("</Key></Object>")
                }
                append("</Delete>")
            }
            val bodyBytes = xml.toByteArray(StandardCharsets.UTF_8)
            val contentMd5 = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("MD5").digest(bodyBytes)
            )
            val resp = executeSignedBytes(
                method = "POST",
                target = spec.buildTarget(objectKey = "", queryParams = listOf("delete" to "")),
                spec = spec,
                config = config,
                extraHeaders = mapOf(
                    "Content-Type" to "application/xml",
                    "Content-MD5" to contentMd5
                ),
                bodyBytes = bodyBytes,
                acceptedStatuses = setOf(200, 204, 501)
            )
            if (resp.statusCode == 501) {
                for (key in batch) {
                    executeSignedBytes("DELETE", spec.buildTarget(key), spec, config)
                }
            } else if (resp.bodyText().contains("<Error>", ignoreCase = true)) {
                throw CloudHttpException(
                    statusCode = resp.statusCode,
                    message = "S3 DeleteObjects reported errors: ${resp.bodyText().take(280)}",
                    responseBody = resp.bodyText()
                )
            }
        }
    }

    override suspend fun moveOnServer(
        sourceClient: com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? {
        if (sourceClient.mountId != mountId) return null
        val copied = copyOnServer(sourceClient, sourcePath, targetParentPath, targetName, overwrite) ?: return null
        delete(sourcePath, recursive = true)
        return copied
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
        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return null }
        )
        val destPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, destPath)) {
            throw IOException("Cannot copy an S3 folder into itself or a subfolder.")
        }
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val existingNode = stat(normSrc) ?: return null
        if (!overwrite && stat(destPath) != null) {
            throw IOException("Target already exists: $cleanName")
        }
        if (existingNode.isDirectory) {
            val srcPrefix = spec.toObjectKey(normSrc, isDirectory = true)
            val dstPrefix = spec.toObjectKey(destPath, isDirectory = true)
            val keys = listAllKeysUnderPrefix(spec, resolved.config, srcPrefix)
            if (keys.isEmpty()) {
                copyObjectServerSide(spec, resolved.config, srcPrefix, dstPrefix)
            } else {
                for (entry in keys) {
                    val rel = entry.key.removePrefix(srcPrefix)
                    copyObjectServerSide(spec, resolved.config, entry.key, "$dstPrefix$rel")
                }
            }
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        } else {
            val srcKey = spec.toObjectKey(normSrc, isDirectory = false)
            val dstKey = spec.toObjectKey(destPath, isDirectory = false)
            copyObjectServerSide(spec, resolved.config, srcKey, dstKey)
            onProgress(existingNode.sizeBytes, existingNode.sizeBytes)
            return RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = destPath,
                name = cleanName,
                isDirectory = false,
                sizeBytes = existingNode.sizeBytes,
                lastModifiedMs = System.currentTimeMillis()
            )
        }
    }

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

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
            activeTierLabel = syncRes.activeTierLabel ?: "S3",
            wasChunked = syncRes.bytesUploaded > multipartThresholdBytes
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
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        if (!metadata.overwriteExisting && stat(targetPath) != null) {
            throw IOException("S3 object already exists: $targetPath")
        }

        val objectKey = spec.toObjectKey(targetPath, isDirectory = false)
        val partLimit = multipartPartBytes.coerceIn(MIN_TESTABLE_PART_BYTES, MAX_PART_BYTES).toInt()
        val firstChunkBuf = ByteArray(partLimit)
        val firstLen = CloudStreamHelpers.readChunk(input, firstChunkBuf)
        val firstBytes = if (firstLen == firstChunkBuf.size) firstChunkBuf else firstChunkBuf.copyOf(firstLen)

        val shouldUseMultipart = (metadata.totalBytes > multipartThresholdBytes && firstLen > 0) ||
            (firstLen == partLimit)

        var uploadedBytes = 0L
        var etagResult: String? = null

        if (!shouldUseMultipart) {
            if (isCancelled()) throw CancellationException("S3 upload cancelled")
            val payload = if (metadata.totalBytes in 0L..multipartThresholdBytes && firstLen < partLimit) {
                firstBytes
            } else {
                val tail = withContext(Dispatchers.IO) { input.readBytes() }
                if (tail.isEmpty()) firstBytes else firstBytes + tail
            }
            uploadedBytes = payload.size.toLong()
            val putResp = executeSignedBytes(
                method = "PUT",
                target = spec.buildTarget(objectKey),
                spec = spec,
                config = resolved.config,
                extraHeaders = mapOf("Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" }),
                bodyBytes = payload,
                readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, uploadedBytes).toInt()
            )
            etagResult = putResp.header("ETag")
            onProgress(uploadedBytes, uploadedBytes)
        } else {
            val initResp = executeSignedBytes(
                method = "POST",
                target = spec.buildTarget(objectKey, queryParams = listOf("uploads" to "")),
                spec = spec,
                config = resolved.config,
                extraHeaders = mapOf("Content-Type" to metadata.mimeType.ifBlank { "application/octet-stream" }),
                bodyBytes = ByteArray(0)
            )
            val uploadId = parseUploadIdXml(initResp.bodyBytes)
                ?: throw IOException("S3 InitiateMultipartUpload missing UploadId")
            metadata.onSessionCheckpoint?.invoke(0L, uploadId, System.currentTimeMillis())

            val completedParts = mutableListOf<Pair<Int, String>>()
            var partNumber = 1
            try {
                var currentBytes: ByteArray? = firstBytes
                while (currentBytes != null && currentBytes.isNotEmpty()) {
                    if (isCancelled()) throw CancellationException("S3 multipart upload cancelled")
                    val partResp = executeSignedBytes(
                        method = "PUT",
                        target = spec.buildTarget(
                            objectKey,
                            queryParams = listOf("partNumber" to partNumber.toString(), "uploadId" to uploadId)
                        ),
                        spec = spec,
                        config = resolved.config,
                        extraHeaders = mapOf("Content-Type" to "application/octet-stream"),
                        bodyBytes = currentBytes,
                        readTimeoutMs = ServiceTransferPolicy.readTimeoutMs(serviceId, currentBytes.size.toLong()).toInt()
                    )
                    val partEtag = partResp.header("ETag") ?: "\"part-$partNumber\""
                    completedParts += partNumber to partEtag
                    uploadedBytes += currentBytes.size
                    onProgress(uploadedBytes, if (metadata.totalBytes > 0L) metadata.totalBytes else uploadedBytes)
                    metadata.onSessionCheckpoint?.invoke(uploadedBytes, uploadId, System.currentTimeMillis())

                    if (currentBytes.size < partLimit) break
                    partNumber++
                    val nextBuf = ByteArray(partLimit)
                    val nextLen = CloudStreamHelpers.readChunk(input, nextBuf)
                    currentBytes = if (nextLen <= 0) null else nextBuf.copyOf(nextLen)
                }

                val completeXml = buildCompleteMultipartXml(completedParts)
                val completeResp = executeSignedBytes(
                    method = "POST",
                    target = spec.buildTarget(objectKey, queryParams = listOf("uploadId" to uploadId)),
                    spec = spec,
                    config = resolved.config,
                    extraHeaders = mapOf("Content-Type" to "application/xml; charset=utf-8"),
                    bodyBytes = completeXml.toByteArray(StandardCharsets.UTF_8)
                )
                etagResult = validateCompleteMultipartResponse(completeResp.bodyBytes)
            } catch (t: Throwable) {
                runCatching {
                    executeSignedBytes(
                        method = "DELETE",
                        target = spec.buildTarget(objectKey, queryParams = listOf("uploadId" to uploadId)),
                        spec = spec,
                        config = resolved.config
                    )
                }
                throw t
            }
        }

        if (uploadedBytes > 0L) {
            quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = uploadedBytes)
        }
        val item = SyncRemoteItem(
            providerId = serviceId.id,
            remoteId = objectKey,
            path = targetPath,
            name = cleanName,
            kind = SyncItemKind.FILE,
            sizeBytes = uploadedBytes,
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = metadata.mimeType,
            etagOrRevision = etagResult,
            parentIdOrPath = normParent
        )
        SyncUploadResult(
            item = item,
            bytesUploaded = uploadedBytes,
            activeTierLabel = "${resolved.tierLabel} • S3"
        )
    }

    override suspend fun listSyncChangesOrChildren(request: SyncListingRequest): SyncListingPage {
        val normParent = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
        if (!request.recursive) {
            val children = listDirectory(normParent, includeHidden = request.includeHidden)
            return SyncListingPage(
                items = children.map { child ->
                    SyncRemoteItem(
                        providerId = serviceId.id,
                        remoteId = child.path,
                        path = child.path,
                        name = child.name,
                        kind = if (child.isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
                        sizeBytes = child.sizeBytes,
                        lastModifiedMs = child.lastModifiedMs,
                        createdAtMs = child.lastModifiedMs,
                        mimeType = child.mimeType,
                        parentIdOrPath = normParent
                    )
                }
            )
        }
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val prefix = spec.toObjectKey(normParent, isDirectory = true)
        val entries = listAllKeysUnderPrefix(spec, resolved.config, prefix)
        val items = entries.mapNotNull { entry ->
            if (entry.key.endsWith("/") && entry.sizeBytes == 0L) return@mapNotNull null
            val vPath = spec.fromObjectKeyToVirtualPath(entry.key)
            val name = vPath.substringAfterLast('/')
            if (!request.includeHidden && name.startsWith(".")) return@mapNotNull null
            val parent = ExplorerPathUtils.parentPath(vPath, "/") ?: "/"
            SyncRemoteItem(
                providerId = serviceId.id,
                remoteId = entry.key,
                path = vPath,
                name = name,
                kind = SyncItemKind.FILE,
                sizeBytes = entry.sizeBytes,
                lastModifiedMs = entry.lastModifiedMs,
                createdAtMs = entry.lastModifiedMs,
                mimeType = ExplorerPathUtils.guessMimeType(name, isDirectory = false),
                etagOrRevision = entry.etag,
                parentIdOrPath = parent
            )
        }
        return SyncListingPage(items = items)
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val spec = S3EndpointSpec.fromConfig(resolved.activeUrl, resolved.config)
        val prefix = spec.toObjectKey("/", isDirectory = true)
        val allObjects = listAllKeysUnderPrefix(spec, resolved.config, prefix)
        val usedBytes = allObjects.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val configuredTotal = resolved.config.s3QuotaLimitBytes.takeIf { it > 0L }
        val availableBytes = configuredTotal?.let { (it - usedBytes).coerceAtLeast(0L) }
        val prefixLabel = if (spec.keyPrefix.isNotBlank()) "${spec.bucket}/${spec.keyPrefix}" else spec.bucket
        quotaMonitor.updateRemoteQuotaCache(
            serviceId = serviceId,
            usedBytes = usedBytes,
            totalBytes = configuredTotal,
            availableBytes = availableBytes,
            note = "S3 ($prefixLabel • ${resolved.tierLabel})"
        )
        ExplorerStorageQuota(
            totalBytes = configuredTotal ?: usedBytes,
            usedBytes = usedBytes,
            availableBytes = availableBytes ?: 0L
        )
    }

    override fun evictConnections() = Unit

    private suspend fun copyObjectServerSide(
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        sourceKey: String,
        destKey: String
    ) {
        val encodedSource = "/" + AwsSigV4Signer.uriEncode(spec.bucket, encodeSlash = true) +
            "/" + AwsSigV4Signer.uriEncode(sourceKey, encodeSlash = false)
        executeSignedBytes(
            method = "PUT",
            target = spec.buildTarget(destKey),
            spec = spec,
            config = config,
            extraHeaders = mapOf("x-amz-copy-source" to encodedSource),
            bodyBytes = ByteArray(0)
        )
    }

    private suspend fun listAllKeysUnderPrefix(
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        prefix: String
    ): List<S3ObjectEntry> {
        val collected = mutableListOf<S3ObjectEntry>()
        var token: String? = null
        while (true) {
            val query = mutableListOf("list-type" to "2", "max-keys" to "1000")
            if (prefix.isNotEmpty()) query += "prefix" to prefix
            if (!token.isNullOrBlank()) query += "continuation-token" to token
            val page = executeListObjectsV2(spec, config, query)
            collected += page.objects
            if (!page.isTruncated || page.nextContinuationToken.isNullOrBlank()) break
            token = page.nextContinuationToken
        }
        return collected
    }

    private suspend fun executeListObjectsV2(
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        queryParams: List<Pair<String, String>>
    ): ListObjectsV2Page {
        val target = spec.buildTarget(objectKey = "", queryParams = queryParams)
        val resp = executeSignedBytes("GET", target, spec, config)
        return parseListObjectsV2Xml(resp.bodyBytes)
    }

    private suspend fun executeSignedBytes(
        method: String,
        target: S3RequestTarget,
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        extraHeaders: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        acceptedStatuses: Set<Int> = emptySet(),
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 60_000
    ): CloudHttpBytesResponse = withContext(Dispatchers.IO) {
        val payload = bodyBytes ?: ByteArray(0)
        val payloadHash = if (payload.isEmpty()) {
            AwsSigV4Signer.EMPTY_PAYLOAD_SHA256
        } else {
            AwsSigV4Signer.sha256Hex(payload)
        }

        var attempt = 0
        while (true) {
            val signed = AwsSigV4Signer.signRequest(
                method = method,
                hostHeader = target.hostHeader,
                canonicalUriPath = target.canonicalUriPath,
                queryParams = target.queryParams,
                additionalHeaders = extraHeaders,
                payloadSha256Hex = payloadHash,
                accessKeyId = spec.accessKeyId,
                secretAccessKey = spec.secretAccessKey,
                region = spec.region,
                sessionToken = spec.sessionToken.takeIf { it.isNotBlank() }
            )
            var conn: HttpURLConnection? = null
            val resp = try {
                conn = openConfiguredConnection(
                    method = method,
                    url = target.fullUrl,
                    headers = signed.headers,
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs
                )
                if (bodyBytes != null || method.equals("PUT", true) || method.equals("POST", true)) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(payload.size)
                    conn.outputStream.use { out ->
                        if (payload.isNotEmpty()) out.write(payload)
                    }
                }
                val code = conn.responseCode
                val hdrs = normalizeHeaders(conn.headerFields)
                val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                CloudHttpBytesResponse(code, hdrs, bytes)
            } finally {
                runCatching { conn?.disconnect() }
            }

            if (resp.statusCode in acceptedStatuses || resp.statusCode in 200..299) {
                return@withContext resp
            }

            val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()
            if ((resp.statusCode == 429 || resp.statusCode == 503) && attempt < 2) {
                val delayMs = ServiceTransferPolicy.computeBackoffDelayMs(
                    serviceId = serviceId,
                    attempt = attempt,
                    httpStatusCode = resp.statusCode,
                    retryAfterSeconds = retryAfter
                )
                attempt++
                delay(delayMs.coerceAtMost(15_000L))
                continue
            }

            throw CloudHttpException(
                statusCode = resp.statusCode,
                message = "S3 $method failed (HTTP ${resp.statusCode}): ${resp.bodyText().take(280)}",
                responseBody = resp.bodyText(),
                retryAfterSeconds = retryAfter
            )
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private suspend fun openSignedStream(
        method: String,
        target: S3RequestTarget,
        spec: S3EndpointSpec,
        config: RemoteServiceConfig,
        extraHeaders: Map<String, String> = emptyMap(),
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 120_000
    ): CloudHttpStreamResponse = withContext(Dispatchers.IO) {
        val signed = AwsSigV4Signer.signRequest(
            method = method,
            hostHeader = target.hostHeader,
            canonicalUriPath = target.canonicalUriPath,
            queryParams = target.queryParams,
            additionalHeaders = extraHeaders,
            payloadSha256Hex = AwsSigV4Signer.EMPTY_PAYLOAD_SHA256,
            accessKeyId = spec.accessKeyId,
            secretAccessKey = spec.secretAccessKey,
            region = spec.region,
            sessionToken = spec.sessionToken.takeIf { it.isNotBlank() }
        )
        val conn = openConfiguredConnection(
            method = method,
            url = target.fullUrl,
            headers = signed.headers,
            pinnedFingerprint = config.pinnedHostFingerprint,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs
        )
        try {
            val code = conn.responseCode
            val hdrs = normalizeHeaders(conn.headerFields)
            val stream = if (code in 200..299 || code == 206) {
                conn.inputStream ?: ByteArrayInputStream(ByteArray(0))
            } else {
                conn.errorStream ?: conn.inputStream ?: ByteArrayInputStream(ByteArray(0))
            }
            CloudHttpStreamResponse(
                statusCode = code,
                headers = hdrs,
                bodyStream = stream,
                closeHandle = Closeable { runCatching { conn.disconnect() } }
            )
        } catch (t: Throwable) {
            runCatching { conn.disconnect() }
            throw t
        }
    }

    private fun parseListObjectsV2Xml(xmlBytes: ByteArray): ListObjectsV2Page {
        val root = parseXmlDocument(xmlBytes)
        val objects = mutableListOf<S3ObjectEntry>()
        val prefixes = mutableListOf<String>()
        var isTruncated = false
        var nextToken: String? = null
        var keyCount = 0

        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            when (localName(node)) {
                "IsTruncated" -> isTruncated = node.textContent.trim().equals("true", ignoreCase = true)
                "NextContinuationToken" -> nextToken = node.textContent.trim().takeIf { it.isNotEmpty() }
                "KeyCount" -> keyCount = node.textContent.trim().toIntOrNull() ?: 0
                "CommonPrefixes" -> {
                    childText(node, "Prefix")?.let { prefixes += it }
                }
                "Contents" -> {
                    val key = childText(node, "Key") ?: continue
                    val size = childText(node, "Size")?.toLongOrNull() ?: 0L
                    val modified = ImmichJson.parseIsoTimestampMs(childText(node, "LastModified"))
                    val etag = childText(node, "ETag")
                    objects += S3ObjectEntry(key, size, modified, etag)
                }
            }
        }
        return ListObjectsV2Page(
            objects = objects,
            commonPrefixes = prefixes,
            isTruncated = isTruncated,
            nextContinuationToken = nextToken,
            keyCount = keyCount
        )
    }

    private fun parseUploadIdXml(xmlBytes: ByteArray): String? {
        val root = parseXmlDocument(xmlBytes)
        return childText(root, "UploadId")
    }

    private fun validateCompleteMultipartResponse(xmlBytes: ByteArray): String? {
        val root = parseXmlDocument(xmlBytes)
        if (localName(root) == "Error") {
            val msg = childText(root, "Message") ?: childText(root, "Code") ?: "CompleteMultipartUpload failed"
            throw IOException("S3 CompleteMultipartUpload error: $msg")
        }
        return childText(root, "ETag")
    }

    private fun buildCompleteMultipartXml(parts: List<Pair<Int, String>>): String = buildString {
        append("<CompleteMultipartUpload>")
        for ((num, etag) in parts) {
            val escapedEtag = etag.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            append("<Part><PartNumber>").append(num).append("</PartNumber><ETag>")
            append(escapedEtag).append("</ETag></Part>")
        }
        append("</CompleteMultipartUpload>")
    }

    private fun parseXmlDocument(xmlBytes: ByteArray): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            isXIncludeAware = false
            runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        return doc.documentElement
    }

    private fun localName(node: Node): String =
        (node.localName ?: node.nodeName).substringAfter(':')

    private fun childText(parent: Element, tagName: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val el = children.item(i) as? Element ?: continue
            if (localName(el) == tagName) {
                return el.textContent?.trim()?.takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun parseHttpDateMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            java.time.ZonedDateTime.parse(raw.trim(), java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                .toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "s3_primary"
        private const val MAX_DELETE_OBJECTS_BATCH = 1_000
        private const val MIN_TESTABLE_PART_BYTES = 64L * 1024L
        private const val MAX_PART_BYTES = 64L * 1024L * 1024L

        fun probeEndpoint(
            config: RemoteServiceConfig,
            tier: Int,
            baseUrl: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int
        ): TierProbeOutcome {
            val startedNs = System.nanoTime()
            var conn: HttpURLConnection? = null
            return try {
                val spec = S3EndpointSpec.fromConfig(baseUrl, config)
                val query = mutableListOf("list-type" to "2", "max-keys" to "1")
                if (spec.keyPrefix.isNotEmpty()) {
                    query += "prefix" to "${spec.keyPrefix}/"
                }
                val target = spec.buildTarget(objectKey = "", queryParams = query)
                val signed = AwsSigV4Signer.signRequest(
                    method = "GET",
                    hostHeader = target.hostHeader,
                    canonicalUriPath = target.canonicalUriPath,
                    queryParams = target.queryParams,
                    payloadSha256Hex = AwsSigV4Signer.EMPTY_PAYLOAD_SHA256,
                    accessKeyId = spec.accessKeyId,
                    secretAccessKey = spec.secretAccessKey,
                    region = spec.region,
                    sessionToken = spec.sessionToken.takeIf { it.isNotBlank() }
                )
                var recorder: RemoteTlsPinning.SessionRecordingSslSocketFactory? = null
                conn = openConfiguredConnection(
                    method = "GET",
                    url = target.fullUrl,
                    headers = signed.headers,
                    pinnedFingerprint = config.pinnedHostFingerprint,
                    useClassicalTlsFallback = config.useClassicalTlsFallback,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    onSslRecorder = { recorder = it }
                )
                val statusCode = conn.responseCode
                val tlsSummary = if (conn is HttpsURLConnection) {
                    recorder?.describeNegotiatedTls()
                        ?: runCatching { conn.cipherSuite }.getOrNull()?.takeIf { it.isNotBlank() }?.let { "TLS • $it" }
                } else null
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                when {
                    statusCode in 200..299 -> TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = true,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "S3 bucket reachable (${elapsedMs}ms)",
                        negotiatedSecuritySummary = tlsSummary
                    )
                    statusCode == 401 || statusCode == 403 -> TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = false,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "HTTP $statusCode — Check S3 keys, region, or bucket permissions",
                        negotiatedSecuritySummary = tlsSummary
                    )
                    else -> TierProbeOutcome(
                        tier = tier,
                        targetUrl = baseUrl,
                        reachable = false,
                        latencyMs = elapsedMs,
                        statusCode = statusCode,
                        message = "HTTP $statusCode",
                        negotiatedSecuritySummary = tlsSummary
                    )
                }
            } catch (t: Throwable) {
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = false,
                    latencyMs = null,
                    message = t.message ?: t.javaClass.simpleName
                )
            } finally {
                runCatching { conn?.disconnect() }
            }
        }

        private fun openConfiguredConnection(
            method: String,
            url: String,
            headers: Map<String, String>,
            pinnedFingerprint: String,
            useClassicalTlsFallback: Boolean = false,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            onSslRecorder: ((RemoteTlsPinning.SessionRecordingSslSocketFactory) -> Unit)? = null
        ): HttpURLConnection {
            return (URL(url).openConnection() as HttpURLConnection).apply {
                if (this is HttpsURLConnection) {
                    val baseFactory = RemoteTlsPinning.buildSslSocketFactory(
                        pinnedFingerprint = pinnedFingerprint,
                        useClassicalTlsFallback = useClassicalTlsFallback
                    )
                    if (onSslRecorder != null) {
                        val rec = RemoteTlsPinning.SessionRecordingSslSocketFactory(baseFactory)
                        sslSocketFactory = rec
                        onSslRecorder(rec)
                    } else if (pinnedFingerprint.isNotBlank() || useClassicalTlsFallback) {
                        sslSocketFactory = baseFactory
                    }
                    RemoteTlsPinning.buildHostnameVerifier(pinnedFingerprint)?.let {
                        hostnameVerifier = it
                    }
                }
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                setRequestProperty("User-Agent", "Suite1337-S3SigV4/1.0")
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
        }

        private fun normalizeHeaders(raw: Map<String?, List<String>>): Map<String, List<String>> {
            val out = LinkedHashMap<String, List<String>>(raw.size)
            raw.forEach { (k, v) ->
                if (!k.isNullOrBlank()) out[k] = v
            }
            return out
        }
    }
}
