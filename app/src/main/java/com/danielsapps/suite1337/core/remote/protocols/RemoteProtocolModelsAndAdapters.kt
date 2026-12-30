package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionRequiredException
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RemoteEntryMeta(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val permissionsLabel: String? = null,
    val modeOctal: Int? = null,
    val etag: String? = null,
    val isSymlink: Boolean = false
)

data class RemoteUploadOutcome(
    val node: ExplorerNode,
    val bytesUploaded: Long,
    val activeTierLabel: String,
    val wasChunked: Boolean = false
)

data class ResolvedRemoteEndpoint(
    val config: RemoteServiceConfig,
    val activeUrl: String,
    val isLocalTier: Boolean,
    val tierLabel: String
)

interface RemoteProtocolStorageClient {
    val serviceId: RemoteServiceId
    val mountId: String
    val scheme: String
    val providerType: ExplorerProviderType
    val defaultDisplayName: String

    suspend fun listDirectory(virtualPath: String, includeHidden: Boolean = true): List<ExplorerNode>

    suspend fun listDirectory(
        virtualPath: String,
        includeHidden: Boolean = true,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> = listDirectory(virtualPath, includeHidden).also { onScanProgress?.invoke(it.size) }
    suspend fun stat(virtualPath: String): ExplorerNode?
    suspend fun openInputStream(virtualPath: String, offsetBytes: Long = 0L): InputStream
    suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String = "application/octet-stream",
        append: Boolean = false
    ): OutputStream

    suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess
    suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource
    suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode
    suspend fun rename(virtualPath: String, newName: String): ExplorerNode
    suspend fun delete(virtualPath: String, recursive: Boolean = true): Boolean
    val supportsServerTrash: Boolean get() = false

    suspend fun moveOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false
    ): ExplorerNode? = null

    suspend fun moveOnServerWithStats(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null,
        sourceSizeBytesHint: Long = 0L,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback? = null
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult {
        val preSize = if (sourceIsDirectory != true && sourceSizeBytesHint <= 0L) {
            runCatching { sourceClient.stat(sourcePath)?.sizeBytes ?: 0L }.getOrDefault(0L)
        } else 0L
        val node = moveOnServer(sourceClient, sourcePath, targetParentPath, targetName, overwrite)
            ?: return com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        val bytes = if (node.isDirectory) maxOf(node.sizeBytes, sourceSizeBytesHint).coerceAtLeast(0L)
        else maxOf(node.sizeBytes, sourceSizeBytesHint, preSize).coerceAtLeast(0L)
        val files = if (node.isDirectory) 0 else 1
        val folders = if (node.isDirectory) 1 else 0
        onProgress?.invoke(files, folders, bytes, node.name)
        return com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(
            node, com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, files, folders, bytes)
        )
    }

    suspend fun copyOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExplorerNode? = null

    suspend fun copyOnServerWithStats(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String? = null,
        overwrite: Boolean = false,
        sourceIsDirectory: Boolean? = null,
        sourceSizeBytesHint: Long = 0L,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback? = null
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult {
        val preSize = if (sourceIsDirectory != true && sourceSizeBytesHint <= 0L) {
            runCatching { sourceClient.stat(sourcePath)?.sizeBytes ?: 0L }.getOrDefault(0L)
        } else 0L
        var lastCopied = 0L
        val node = copyOnServer(sourceClient, sourcePath, targetParentPath, targetName, overwrite) { copied, _ ->
            if (copied > lastCopied) lastCopied = copied
            onProgress?.invoke(if (sourceIsDirectory == true) 0 else 1, if (sourceIsDirectory == true) 1 else 0, lastCopied, targetName ?: sourcePath.substringAfterLast('/'))
        } ?: return com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        val bytes = maxOf(lastCopied, node.sizeBytes, sourceSizeBytesHint, preSize).coerceAtLeast(0L)
        val isDir = node.isDirectory
        return com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(
            node, com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, if (isDir) 0 else 1, if (isDir) 1 else 0, bytes)
        )
    }

    suspend fun moveToServerTrash(
        virtualPath: String,
        epochMs: Long = System.currentTimeMillis()
    ): ExplorerNode? = null
    suspend fun uploadFromStream(
        targetParentVirtualPath: String,
        fileName: String,
        mimeType: String = "application/octet-stream",
        totalBytesHint: Long = -1L,
        overwriteExisting: Boolean = true,
        input: InputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): RemoteUploadOutcome

    suspend fun uploadFromStreamWithMetadata(
        targetParentVirtualPath: String,
        fileName: String,
        mimeType: String = "application/octet-stream",
        totalBytesHint: Long = -1L,
        overwriteExisting: Boolean = true,
        input: InputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> },
        lastModifiedMs: Long = 0L,
        resumableSessionUri: String? = null,
        resumeOffsetBytes: Long = 0L,
        onSessionCheckpoint: (suspend (bytesWritten: Long, sessionUri: String?, sessionCreatedAtMs: Long) -> Unit)? = null,
        ifMatchEtag: String? = null,
        lockToken: String? = null
    ): RemoteUploadOutcome = uploadFromStream(
        targetParentVirtualPath = targetParentVirtualPath,
        fileName = fileName,
        mimeType = mimeType,
        totalBytesHint = totalBytesHint,
        overwriteExisting = overwriteExisting,
        input = input,
        isCancelled = isCancelled,
        onProgress = onProgress
    )

    suspend fun getStorageQuota(): ExplorerStorageQuota?
    fun evictConnections()

    suspend fun searchIndexed(
        scopePath: String,
        query: String,
        includeHidden: Boolean = false,
        limit: Int = 300
    ): List<ExplorerNode>? = null

    suspend fun acquireWriteLock(virtualPath: String, timeoutSeconds: Int = 1800): String? = null

    suspend fun releaseWriteLock(virtualPath: String, lockToken: String) = Unit

    suspend fun saveWithLockAndEtag(
        virtualPath: String,
        mimeType: String,
        totalBytes: Long,
        input: InputStream,
        lockToken: String? = null,
        ifMatchEtag: String? = null
    ) {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
        val fileName = normPath.substringAfterLast('/')
        uploadFromStreamWithMetadata(
            targetParentVirtualPath = parent,
            fileName = fileName,
            mimeType = mimeType,
            totalBytesHint = totalBytes,
            overwriteExisting = true,
            input = input,
            ifMatchEtag = ifMatchEtag,
            lockToken = lockToken
        )
    }
}

internal object RemoteEndpointHelper {

    suspend fun resolveEndpoint(
        serviceId: RemoteServiceId,
        serverConfigRepository: ServerConfigRepository,
        endpointResolver: TwoTierEndpointResolver,
        forceRefresh: Boolean = false,
        configProvider: (suspend () -> RemoteServiceConfig?)? = null
    ): ResolvedRemoteEndpoint = withContext(Dispatchers.IO) {
        val cfg = if (configProvider != null) {
            configProvider() ?: throw IOException("${serviceId.displayName} profile not found.")
        } else {
            val configs = serverConfigRepository.awaitLoadedConfigs()
            configs[serviceId] ?: throw IOException("${serviceId.displayName} is not configured.")
        }
        if (!cfg.isEnabled || !cfg.hasAnyEndpoint) {
            throw IOException("${serviceId.displayName} is disabled or missing a server address.")
        }

        if (configProvider != null) {
            val diag = endpointResolver.testTwoTierConnection(cfg)
            if (!diag.resolvedState.isReachable && diag.tier1Outcome?.localNetPermissionDenied == true) {
                throw LocalNetworkPermissionRequiredException()
            }
            val endpointUrl = diag.activeBaseUrl
                ?: cfg.tier1LocalUrl.takeIf { it.isNotBlank() }
                ?: cfg.effectiveTier2Url.takeIf { it.isNotBlank() }
                ?: throw IOException("${serviceId.displayName} endpoint unreachable.")
            val isLocalTier = diag.resolvedState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
                (cfg.tier1LocalUrl.isNotBlank() &&
                    endpointUrl.trimEnd('/').equals(cfg.tier1LocalUrl.trimEnd('/'), ignoreCase = true))
            val tierLabel = if (isLocalTier) "Tier 1" else "Tier 2"
            return@withContext ResolvedRemoteEndpoint(
                config = cfg,
                activeUrl = endpointUrl,
                isLocalTier = isLocalTier,
                tierLabel = tierLabel
            )
        }

        val cached = endpointResolver.getSnapshot(serviceId)
        val snapshot = if (!forceRefresh &&
            cached.state.isReachable &&
            !cached.activeBaseUrl.isNullOrBlank()
        ) {
            cached
        } else {
            endpointResolver.resolve(serviceId, configOverride = cfg)
        }

        if (!snapshot.state.isReachable && snapshot.requiresLocalNetworkPermission) {
            throw LocalNetworkPermissionRequiredException()
        }

        val endpointUrl = snapshot.activeBaseUrl
            ?: cfg.tier1LocalUrl.takeIf { it.isNotBlank() }
            ?: cfg.effectiveTier2Url.takeIf { it.isNotBlank() }
            ?: throw IOException(snapshot.statusMessage ?: "${serviceId.displayName} endpoint unreachable.")

        val isLocalTier = snapshot.state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
            (cfg.tier1LocalUrl.isNotBlank() &&
                endpointUrl.trimEnd('/').equals(cfg.tier1LocalUrl.trimEnd('/'), ignoreCase = true))
        val tierLabel = if (isLocalTier) "Tier 1" else "Tier 2"
        ResolvedRemoteEndpoint(
            config = cfg,
            activeUrl = endpointUrl,
            isLocalTier = isLocalTier,
            tierLabel = tierLabel
        )
    }

    fun combineBaseAndVirtualPath(basePath: String, virtualPath: String): String {
        val cleanBase = basePath.replace('\\', '/').trim().trim('/')
        val cleanVirtual = virtualPath.replace('\\', '/').trim().trim('/')
        val parts = ArrayList<String>()
        if (cleanBase.isNotEmpty()) {
            cleanBase.split('/').filter { it.isNotBlank() && it != "." && it != ".." }.forEach(parts::add)
        }
        if (cleanVirtual.isNotEmpty()) {
            cleanVirtual.split('/').filter { it.isNotBlank() }.forEach { seg ->
                require(seg != "." && seg != "..") { "Invalid relative path segment '$seg'" }
                parts += seg
            }
        }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    fun extractUriHost(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull()
        val parsedHost = uri?.host?.takeIf { it.isNotBlank() }
            ?: uri?.rawAuthority
                ?.substringAfter('@')
                ?.substringBeforeLast(':')
                ?.removeSurrounding("[", "]")
                ?.takeIf { it.isNotBlank() }
        return parsedHost ?: com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
            .extractCleanHost(rawUrl)
            .takeIf { it.isNotBlank() }
    }

    fun toExplorerNode(
        mountId: String,
        scheme: String,
        providerType: ExplorerProviderType,
        virtualPath: String,
        name: String,
        isDirectory: Boolean,
        sizeBytes: Long,
        lastModifiedMs: Long,
        mimeType: String? = null,
        permissionsLabel: String? = null,
        modeOctal: Int? = null,
        hasNomediaSentinel: Boolean = false,
        remoteFileId: String? = null,
        etag: String? = null,
        isFavorite: Boolean = false,
        tags: List<String> = emptyList(),
        hasRemotePreview: Boolean = false,
        isEncrypted: Boolean = false,
        nextcloudPermissions: String? = null,
        isWritable: Boolean = true
    ): ExplorerNode {
        val normPath = ExplorerPathUtils.normalizePath(virtualPath)
        val (_, ext) = ExplorerPathUtils.splitStemAndExtension(name, isDirectory)
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() }
            ?: ExplorerPathUtils.guessMimeType(name, isDirectory)
        return ExplorerNode(
            mountId = mountId,
            providerType = providerType,
            path = normPath,
            name = name,
            kind = if (isDirectory) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = if (isDirectory) 0L else sizeBytes.coerceAtLeast(0L),
            lastModifiedMs = lastModifiedMs.coerceAtLeast(0L),
            mimeType = resolvedMime,
            extension = ext,
            uriString = RemoteStreamUri.build(providerType, mountId, normPath),
            isHidden = name.startsWith("."),
            hasNomediaSentinel = if (isDirectory) false else hasNomediaSentinel,
            isReadable = true,
            isWritable = isWritable,
            permissionsLabel = permissionsLabel,
            modeOctal = modeOctal,
            remoteFileId = remoteFileId,
            etag = etag,
            isFavorite = isFavorite,
            tags = tags,
            hasRemotePreview = hasRemotePreview,
            isEncrypted = isEncrypted,
            nextcloudPermissions = nextcloudPermissions
        )
    }
}

class ProtocolExplorerFileSystem(
    val client: RemoteProtocolStorageClient,
    override val mountId: String = client.mountId,
    override val displayName: String = client.defaultDisplayName,
    override val rootPath: String = "/"
) : ExplorerFileSystem {

    override val providerType: ExplorerProviderType = client.providerType
    override val supportsServerTrash: Boolean
        get() = client.supportsServerTrash

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
        listDirectory(path, includeHidden, onScanProgress = null)

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> =
        withContext(Dispatchers.IO) {
            val throttler = com.danielsapps.suite1337.core.explorer.fs.ExplorerScanProgressThrottler(onScanProgress)
            val raw = client.listDirectory(path, includeHidden = includeHidden, onScanProgress = onScanProgress)
            val hintsBuilder = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.collectHintsBuilder()
            val normFolder = ExplorerPathUtils.normalizePath(path)
            val needsFilter = raw.any {
                hintsBuilder.observe(it.name)
                com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(
                    it.name, includeHidden, it.isHidden || it.name.startsWith(".")
                )
            }
            val result = if (!needsFilter) {
                raw
            } else {
                val filtered = if (raw is MutableList<ExplorerNode>) raw else ArrayList(raw)
                filtered.removeAll { node ->
                    com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(
                        node.name, includeHidden, node.isHidden || node.name.startsWith(".")
                    )
                }
                filtered
            }
            throttler.flushFinal(result.size)
            com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry.record(
                mountId = mountId,
                folderPath = normFolder,
                hints = hintsBuilder.build()
            )
            result
        }

    override suspend fun stat(path: String): ExplorerNode? =
        withContext(Dispatchers.IO) { client.stat(path) }

    override suspend fun openInputStream(path: String): InputStream =
        withContext(Dispatchers.IO) { client.openInputStream(path, offsetBytes = 0L) }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        client.openOutputStream(path, mimeType = mimeType, append = append)
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) { client.openExplorerRandomAccess(path) }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        withContext(Dispatchers.IO) { client.createDirectory(parentPath, name) }

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        withContext(Dispatchers.IO) { client.rename(path, newName) }

    override suspend fun moveOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcProtocol = sourceFs as? ProtocolExplorerFileSystem ?: return@withContext null
        client.moveOnServer(srcProtocol.client, sourcePath, targetParentPath, targetName, overwrite)
    }

    override suspend fun copyOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcProtocol = sourceFs as? ProtocolExplorerFileSystem ?: return@withContext null
        client.copyOnServer(srcProtocol.client, sourcePath, targetParentPath, targetName, overwrite, onProgress)
    }

    override suspend fun moveOnServerWithStats(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean?,
        sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult = withContext(Dispatchers.IO) {
        val srcProtocol = sourceFs as? ProtocolExplorerFileSystem
            ?: return@withContext com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        client.moveOnServerWithStats(
            srcProtocol.client, sourcePath, targetParentPath, targetName, overwrite,
            sourceIsDirectory, sourceSizeBytesHint, onProgress
        )
    }

    override suspend fun copyOnServerWithStats(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean?,
        sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult = withContext(Dispatchers.IO) {
        val srcProtocol = sourceFs as? ProtocolExplorerFileSystem
            ?: return@withContext com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        client.copyOnServerWithStats(
            srcProtocol.client, sourcePath, targetParentPath, targetName, overwrite,
            sourceIsDirectory, sourceSizeBytesHint, onProgress
        )
    }

    override suspend fun moveToServerTrash(path: String, epochMs: Long): ExplorerNode? =
        withContext(Dispatchers.IO) { client.moveToServerTrash(path, epochMs) }

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode = withContext(Dispatchers.IO) {
        val fastPath = if (move) {
            moveOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite)
        } else {
            copyOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite, onProgress)
        }
        if (fastPath != null) return@withContext fastPath

        val srcNode = sourceFs.stat(sourcePath)
            ?: throw IOException("Source item not found: $sourcePath")
        if (!srcNode.isDirectory) {
            val destName = ExplorerPathUtils.validateSingleName(targetName ?: srcNode.name)
            val total = srcNode.sizeBytes.coerceAtLeast(0L)
            val uploaded = sourceFs.openInputStream(sourcePath).use { input ->
                client.uploadFromStreamWithMetadata(
                    targetParentVirtualPath = targetParentPath,
                    fileName = destName,
                    mimeType = srcNode.mimeType,
                    totalBytesHint = if (total >= 0L) total else -1L,
                    overwriteExisting = overwrite,
                    input = input,
                    onProgress = { written, hint -> onProgress(written, hint) },
                    lastModifiedMs = srcNode.lastModifiedMs
                )
            }
            if (move) {
                sourceFs.delete(sourcePath, recursive = false)
            }
            uploaded.node
        } else {
            ExplorerStreamTransfer.copyMoveBetweenFileSystems(
                sourceFs = sourceFs,
                sourcePath = sourcePath,
                targetFs = this@ProtocolExplorerFileSystem,
                targetParentPath = targetParentPath,
                targetName = targetName,
                move = move,
                overwrite = overwrite,
                onProgress = onProgress
            )
        }
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(path, recursive) }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) { client.getStorageQuota() }

    override suspend fun searchIndexed(
        scopePath: String,
        query: String,
        includeHidden: Boolean,
        limit: Int
    ): List<ExplorerNode>? = withContext(Dispatchers.IO) {
        client.searchIndexed(scopePath, query, includeHidden, limit)
    }

    override suspend fun acquireWriteLock(path: String, timeoutSeconds: Int): String? =
        withContext(Dispatchers.IO) { client.acquireWriteLock(path, timeoutSeconds) }

    override suspend fun releaseWriteLock(path: String, lockToken: String) =
        withContext(Dispatchers.IO) { client.releaseWriteLock(path, lockToken) }

    override suspend fun saveWithLockAndEtag(
        path: String,
        mimeType: String,
        totalBytes: Long,
        input: InputStream,
        lockToken: String?,
        ifMatchEtag: String?
    ) = withContext(Dispatchers.IO) {
        client.saveWithLockAndEtag(path, mimeType, totalBytes, input, lockToken, ifMatchEtag)
    }
}

class ProtocolSyncStorageProvider(
    private val client: RemoteProtocolStorageClient,
    override val providerId: String = client.serviceId.id,
    override val displayName: String = client.defaultDisplayName
) : SyncStorageProvider {

    override val remoteServiceId: RemoteServiceId = client.serviceId

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage =
        withContext(Dispatchers.IO) {
            val parentPath = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
            val collected = ArrayList<SyncRemoteItem>()
            if (request.recursive) {
                val queue = ArrayDeque<String>()
                queue.addLast(parentPath)
                while (queue.isNotEmpty()) {
                    val current = queue.removeFirst()
                    val children = client.listDirectory(current, includeHidden = request.includeHidden)
                    for (child in children) {
                        collected += child.toSyncRemoteItem(current)
                        if (child.isDirectory) {
                            queue.addLast(child.path)
                        }
                    }
                }
            } else {
                val children = client.listDirectory(parentPath, includeHidden = request.includeHidden)
                children.forEach { child ->
                    collected += child.toSyncRemoteItem(parentPath)
                }
            }
            SyncListingPage(items = collected)
        }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? =
        withContext(Dispatchers.IO) {
            val node = client.stat(remotePathOrId) ?: return@withContext null
            val parent = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
            node.toSyncRemoteItem(parent)
        }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val total = client.stat(remotePathOrId)?.sizeBytes ?: -1L
        var downloaded = 0L
        client.openInputStream(remotePathOrId, offsetBytes = offsetBytes).use { input ->
            val buf = ByteArray(512 * 1024)
            while (true) {
                if (isCancelled()) throw CancellationException("${client.serviceId.displayName} download cancelled")
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                output.write(buf, 0, n)
                downloaded += n
                onProgress(downloaded, total)
            }
            output.flush()
        }
        downloaded
    }

    override suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean
    ): ByteArray = withContext(Dispatchers.IO) {
        if (length <= 0 || isCancelled()) return@withContext ByteArray(0)
        val buf = ByteArray(length)
        var filled = 0
        client.openInputStream(remotePathOrId, offsetBytes = offsetBytes.coerceAtLeast(0L)).use { input ->
            while (filled < length) {
                if (isCancelled()) throw CancellationException("${client.serviceId.displayName} window read cancelled")
                val n = input.read(buf, filled, length - filled)
                if (n <= 0) break
                filled += n
            }
        }
        if (filled == buf.size) buf else buf.copyOf(filled)
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = withContext(Dispatchers.IO) {
        val parentPath = ExplorerPathUtils.normalizePath(metadata.targetParentPathOrId.ifBlank { "/" })
        val outcome = client.uploadFromStreamWithMetadata(
            targetParentVirtualPath = parentPath,
            fileName = metadata.fileName,
            mimeType = metadata.mimeType,
            totalBytesHint = metadata.totalBytes,
            overwriteExisting = metadata.overwriteExisting,
            input = input,
            isCancelled = isCancelled,
            onProgress = onProgress,
            lastModifiedMs = metadata.lastModifiedMs,
            resumableSessionUri = metadata.resumableSessionUri,
            resumeOffsetBytes = metadata.resumeOffsetBytes,
            onSessionCheckpoint = metadata.onSessionCheckpoint
        )
        SyncUploadResult(
            item = outcome.node.toSyncRemoteItem(parentPath),
            bytesUploaded = outcome.bytesUploaded,
            wasDeduplicated = false,
            activeTierLabel = outcome.activeTierLabel
        )
    }

    override suspend fun createRemoteFolder(
        parentPathOrId: String,
        folderName: String
    ): SyncRemoteItem = withContext(Dispatchers.IO) {
        val parentPath = ExplorerPathUtils.normalizePath(parentPathOrId.ifBlank { "/" })
        val node = client.createDirectory(parentPath, folderName)
        node.toSyncRemoteItem(parentPath)
    }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(remotePathOrId, recursive = true) }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        val q = client.getStorageQuota() ?: return@withContext null
        SyncProviderQuota(
            usedBytes = q.usedBytes,
            totalBytes = q.totalBytes,
            availableBytes = q.availableBytes,
            note = "${client.serviceId.displayName} Quota"
        )
    }

    private fun ExplorerNode.toSyncRemoteItem(parentPath: String): SyncRemoteItem =
        SyncRemoteItem(
            providerId = providerId,
            remoteId = path,
            path = path,
            name = name,
            kind = if (isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            createdAtMs = lastModifiedMs,
            mimeType = mimeType,
            parentIdOrPath = parentPath
        )
}
