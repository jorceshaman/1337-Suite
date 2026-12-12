package com.danielsapps.suite1337.core.remote.provider

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * [SyncStorageProvider] adapter backed by any [ExplorerFileSystem] (or directly by a local [File] root),
 * enabling uniform sync, streaming resume, atomic temp-sibling staging, and delta scanning.
 */
class LocalStorageSyncProvider(
    private val fileSystem: ExplorerFileSystem,
    override val providerId: String = "local:${fileSystem.mountId}",
    override val displayName: String = fileSystem.displayName
) : SyncStorageProvider {

    constructor(
        rootDir: File,
        providerId: String = "local:${rootDir.name.ifBlank { "root" }}",
        displayName: String = rootDir.name.ifBlank { "Local Folder" }
    ) : this(
        fileSystem = LocalDirectFileSystem(
            mountId = providerId,
            displayName = displayName,
            rootDir = rootDir,
            enforceRootBoundary = true
        ),
        providerId = providerId,
        displayName = displayName
    )

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage =
        withContext(Dispatchers.IO) {
            val targetFsPath = resolveFsPath(request.parentPathOrId)
            val targetNode = fileSystem.stat(targetFsPath)
                ?: throw FileNotFoundException("Local sync path not found: ${request.parentPathOrId}")
            if (!targetNode.isDirectory) {
                throw IOException("Cannot list non-directory path: ${request.parentPathOrId}")
            }

            val collected = collectNodes(
                startFsPath = targetFsPath,
                includeHidden = request.includeHidden,
                recursive = request.recursive
            ).map(::toSyncItem)
                .sortedWith(compareBy<SyncRemoteItem>({ !it.isFolder }, { it.path.lowercase(Locale.US) }))

            val nonEmptyFolderPaths = HashSet<String>()
            for (item in collected) {
                var ancestor = ExplorerPathUtils.parentPath(item.path, "/")
                while (!ancestor.isNullOrEmpty() && ancestor != "/" && nonEmptyFolderPaths.add(ancestor)) {
                    ancestor = ExplorerPathUtils.parentPath(ancestor, "/")
                }
            }
            val deltaTrackable = collected.filter { it.isFile || it.path !in nonEmptyFolderPaths }
            val maxObservedTs = deltaTrackable.maxOfOrNull { it.lastModifiedMs } ?: 0L
            val sinceMs = parseTimestampCursor(request.cursorOrChangeToken)
            val safePageSize = request.pageSize.coerceIn(1, 5_000)
            val offset = request.pageToken?.toIntOrNull()?.coerceAtLeast(0) ?: 0

            if (sinceMs != null) {
                val changedItems = deltaTrackable.filter { it.lastModifiedMs > sinceMs }
                val pageSlice = changedItems.drop(offset).take(safePageSize)
                val nextOffset = offset + pageSlice.size
                val nextPageToken = if (nextOffset < changedItems.size) nextOffset.toString() else null
                val nextCursor = "ts:${maxOf(sinceMs, maxObservedTs)}"
                return@withContext SyncListingPage(
                    items = pageSlice,
                    changes = pageSlice.map { item ->
                        SyncChangeRecord(
                            changeType = SyncChangeType.UPSERT,
                            remoteId = item.remoteId,
                            path = item.path,
                            item = item,
                            changedAtMs = item.lastModifiedMs
                        )
                    },
                    nextPageToken = nextPageToken,
                    nextChangeToken = nextCursor,
                    isDeltaResult = true
                )
            }

            val pageSlice = collected.drop(offset).take(safePageSize)
            val nextOffset = offset + pageSlice.size
            val nextPageToken = if (nextOffset < collected.size) nextOffset.toString() else null
            SyncListingPage(
                items = pageSlice,
                nextPageToken = nextPageToken,
                nextChangeToken = "ts:$maxObservedTs",
                isDeltaResult = false
            )
        }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? =
        withContext(Dispatchers.IO) {
            val fsPath = resolveFsPath(remotePathOrId)
            fileSystem.stat(fsPath)?.let(::toSyncItem)
        }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        if (isCancelled()) throw CancellationException("Download cancelled")
        val fsPath = resolveFsPath(remotePathOrId)
        val node = fileSystem.stat(fsPath)
            ?: throw FileNotFoundException("File not found: $remotePathOrId")
        if (node.isDirectory) {
            throw IOException("Cannot download a directory as a stream: $remotePathOrId")
        }

        val totalBytes = node.sizeBytes.coerceAtLeast(0L)
        val safeOffset = offsetBytes.coerceAtLeast(0L)
        if (safeOffset > 0L && totalBytes > 0L && safeOffset >= totalBytes) {
            onProgress(totalBytes, totalBytes)
            return@withContext 0L
        }

        var bytesCopied = 0L
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        if (safeOffset > 0L) {
            fileSystem.openRandomAccess(fsPath).use { raf ->
                raf.seek(safeOffset)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Download cancelled")
                    val read = raf.read(buffer, 0, buffer.size)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    bytesCopied += read
                    onProgress(safeOffset + bytesCopied, totalBytes)
                }
            }
        } else {
            fileSystem.openInputStream(fsPath).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Download cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        output.write(buffer, 0, read)
                        bytesCopied += read
                        onProgress(bytesCopied, totalBytes)
                    }
                }
            }
        }
        output.flush()
        bytesCopied
    }

    override suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean
    ): ByteArray = withContext(Dispatchers.IO) {
        if (length <= 0 || isCancelled()) return@withContext ByteArray(0)
        val fsPath = resolveFsPath(remotePathOrId)
        val buf = ByteArray(length)
        var filled = 0
        fileSystem.openRandomAccess(fsPath).use { raf ->
            raf.seek(offsetBytes.coerceAtLeast(0L))
            while (filled < length) {
                currentCoroutineContext().ensureActive()
                if (isCancelled()) throw CancellationException("Window read cancelled")
                val n = raf.read(buf, filled, length - filled)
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
        if (isCancelled()) throw CancellationException("Upload cancelled")
        val cleanName = ExplorerPathUtils.validateSingleName(metadata.fileName)
        val parentFsPath = ensureFolderHierarchy(metadata.targetParentPathOrId)
        val targetFsPath = ExplorerPathUtils.joinPath(parentFsPath, cleanName)

        val existing = fileSystem.stat(targetFsPath)
        if (existing != null) {
            if (!metadata.overwriteExisting) {
                throw IOException("Destination file already exists: $cleanName")
            }
            if (existing.isDirectory) {
                throw IOException("Cannot overwrite folder '$cleanName' with a file.")
            }
        }

        val tempName = ".sync_tmp_${UUID.randomUUID().toString().take(8)}_$cleanName"
        val tempFsPath = ExplorerPathUtils.joinPath(parentFsPath, tempName)
        val sha1Digest = if (!metadata.sha1Hex.isNullOrBlank()) {
            MessageDigest.getInstance("SHA-1")
        } else null

        var bytesWritten = 0L
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        try {
            fileSystem.openOutputStream(
                path = tempFsPath,
                mimeType = metadata.mimeType.ifBlank { "application/octet-stream" },
                append = false
            ).use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (isCancelled()) throw CancellationException("Upload cancelled")
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read > 0) {
                        output.write(buffer, 0, read)
                        sha1Digest?.update(buffer, 0, read)
                        bytesWritten += read
                        onProgress(bytesWritten, metadata.totalBytes)
                    }
                }
                output.flush()
            }

            if (metadata.totalBytes >= 0L && bytesWritten != metadata.totalBytes) {
                throw IOException(
                    "Stream length mismatch for $cleanName: expected ${metadata.totalBytes}, wrote $bytesWritten."
                )
            }

            val computedSha1 = sha1Digest?.digest()?.joinToString("") { "%02x".format(it) }
            val expectedSha1 = metadata.sha1Hex?.trim()?.lowercase(Locale.US)
            if (!expectedSha1.isNullOrBlank() && computedSha1 != expectedSha1) {
                throw IOException(
                    "SHA-1 checksum mismatch for $cleanName: expected $expectedSha1, got $computedSha1."
                )
            }

            if (existing != null) {
                if (!fileSystem.delete(targetFsPath, recursive = false)) {
                    throw IOException("Failed to replace existing destination file: $cleanName")
                }
            }
            val committedNode = fileSystem.rename(tempFsPath, cleanName)
            if (metadata.lastModifiedMs > 0L && committedNode.uriString.startsWith("file://")) {
                val localFile = File(committedNode.uriString.removePrefix("file://"))
                if (localFile.exists()) {
                    runCatching { localFile.setLastModified(metadata.lastModifiedMs) }
                }
            }
            val finalNode = fileSystem.stat(targetFsPath) ?: committedNode
            val item = toSyncItem(finalNode).copy(checksumSha1 = computedSha1)
            SyncUploadResult(
                item = item,
                bytesUploaded = bytesWritten,
                wasDeduplicated = false,
                activeTierLabel = "Local Storage"
            )
        } catch (t: Throwable) {
            runCatching { fileSystem.delete(tempFsPath, recursive = false) }
            throw t
        }
    }

    override suspend fun createRemoteFolder(
        parentPathOrId: String,
        folderName: String
    ): SyncRemoteItem = withContext(Dispatchers.IO) {
        val segments = folderName.trim()
            .replace('\\', '/')
            .trim('/')
            .split('/')
            .filter { it.isNotBlank() }
        require(segments.isNotEmpty()) { "Folder name cannot be empty." }
        val cleanSegments = segments.map { ExplorerPathUtils.validateSingleName(it) }

        var currentFsPath = ensureFolderHierarchy(parentPathOrId)
        var lastNode: ExplorerNode? = null
        for (cleanSeg in cleanSegments) {
            val nextFsPath = ExplorerPathUtils.joinPath(currentFsPath, cleanSeg)
            val existing = fileSystem.stat(nextFsPath)
            val dirNode = when {
                existing == null -> fileSystem.createDirectory(currentFsPath, cleanSeg)
                existing.isDirectory -> existing
                else -> throw IOException("Path component is a file, not a directory: $nextFsPath")
            }
            currentFsPath = dirNode.path
            lastNode = dirNode
        }
        val resolvedNode = lastNode
            ?: fileSystem.stat(currentFsPath)
            ?: throw IOException("Failed to resolve created folder: $currentFsPath")
        toSyncItem(resolvedNode)
    }

    override suspend fun deleteRemote(
        remotePathOrId: String,
        permanent: Boolean
    ): Boolean = withContext(Dispatchers.IO) {
        val fsPath = resolveFsPath(remotePathOrId)
        if (ExplorerPathUtils.normalizePath(fsPath) == ExplorerPathUtils.normalizePath(fileSystem.rootPath)) {
            throw IOException("Cannot delete sync storage root.")
        }
        fileSystem.delete(fsPath, recursive = true)
    }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        fileSystem.getStorageQuota()?.let { quota ->
            SyncProviderQuota(
                usedBytes = quota.usedBytes,
                totalBytes = quota.totalBytes,
                availableBytes = quota.availableBytes,
                note = displayName
            )
        }
    }

    private suspend fun ensureFolderHierarchy(rawParent: String): String {
        val targetFsPath = resolveFsPath(rawParent)
        val rootNorm = ExplorerPathUtils.normalizePath(fileSystem.rootPath)
        if (targetFsPath == rootNorm) {
            val rootNode = fileSystem.stat(rootNorm)
            if (rootNode == null || !rootNode.isDirectory) {
                throw IOException("Sync root folder does not exist: $rootNorm")
            }
            return rootNorm
        }
        val rel = toVirtualRelativePath(targetFsPath).trim('/')
        var current = rootNorm
        for (segment in rel.split('/').filter { it.isNotBlank() }) {
            val cleanSeg = ExplorerPathUtils.validateSingleName(segment)
            val next = ExplorerPathUtils.joinPath(current, cleanSeg)
            val existing = fileSystem.stat(next)
            current = when {
                existing == null -> fileSystem.createDirectory(current, cleanSeg).path
                existing.isDirectory -> existing.path
                else -> throw IOException("Path component is a file, not a directory: $next")
            }
        }
        return current
    }

    private suspend fun collectNodes(
        startFsPath: String,
        includeHidden: Boolean,
        recursive: Boolean
    ): List<ExplorerNode> {
        val results = ArrayList<ExplorerNode>()
        val queue = ArrayDeque<String>()
        queue.addLast(startFsPath)
        var visitedDirs = 0

        while (queue.isNotEmpty() && visitedDirs < MAX_RECURSIVE_DIRS) {
            currentCoroutineContext().ensureActive()
            val dirPath = queue.removeFirst()
            visitedDirs++
            val children = fileSystem.listDirectory(dirPath, includeHidden = includeHidden)
            for (child in children) {
                if (com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger.isStagingPartFileName(child.name)) {
                    continue
                }
                if (!includeHidden && (child.isHidden || child.hasNomediaSentinel)) {
                    continue
                }
                results += child
                if (recursive && child.isDirectory) {
                    queue.addLast(child.path)
                }
            }
            if (!recursive) break
        }
        return results
    }

    private fun resolveFsPath(rawPathOrId: String): String {
        val trimmed = rawPathOrId.trim()
        val rootNorm = ExplorerPathUtils.normalizePath(fileSystem.rootPath)
        if (trimmed.isEmpty() || trimmed == "/") {
            return rootNorm
        }
        val normalized = ExplorerPathUtils.normalizePath(trimmed)
        if (ExplorerPathUtils.isSameOrDescendantPath(rootNorm, normalized)) {
            return normalized
        }
        val virtual = ExplorerPathUtils.normalizeVirtualPath(normalized)
        if (virtual == "/") return rootNorm
        val rel = virtual.trimStart('/')
        val joined = if (rootNorm.endsWith("/")) "$rootNorm$rel" else "$rootNorm/$rel"
        val finalPath = ExplorerPathUtils.normalizePath(joined)
        require(ExplorerPathUtils.isSameOrDescendantPath(rootNorm, finalPath)) {
            "Path escapes sync storage root: $rawPathOrId"
        }
        return finalPath
    }

    private fun toVirtualRelativePath(fsPath: String): String {
        val rootNorm = ExplorerPathUtils.normalizePath(fileSystem.rootPath)
        val norm = ExplorerPathUtils.normalizePath(fsPath)
        if (norm == rootNorm) return "/"
        val prefix = if (rootNorm.endsWith("/")) rootNorm else "$rootNorm/"
        val rel = norm.removePrefix(prefix).trimStart('/')
        return if (rel.isEmpty()) "/" else "/$rel"
    }

    private fun toSyncItem(node: ExplorerNode): SyncRemoteItem {
        val virtualPath = toVirtualRelativePath(node.path)
        val parentVirtual = ExplorerPathUtils.parentPath(virtualPath, "/")
        return SyncRemoteItem(
            providerId = providerId,
            remoteId = virtualPath,
            path = virtualPath,
            name = node.name,
            kind = if (node.isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = if (node.isDirectory) 0L else node.sizeBytes.coerceAtLeast(0L),
            lastModifiedMs = node.lastModifiedMs,
            createdAtMs = node.lastModifiedMs,
            mimeType = node.mimeType.ifBlank {
                ExplorerPathUtils.guessMimeType(node.name, node.isDirectory)
            },
            parentIdOrPath = parentVirtual
        )
    }

    private fun parseTimestampCursor(raw: String?): Long? {
        val clean = raw?.trim().orEmpty()
        if (!clean.startsWith("ts:")) return null
        return clean.removePrefix("ts:").toLongOrNull()
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val MAX_RECURSIVE_DIRS = 4_096
    }
}
