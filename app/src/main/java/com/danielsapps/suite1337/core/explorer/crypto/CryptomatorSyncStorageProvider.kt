package com.danielsapps.suite1337.core.explorer.crypto

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.Executors

/**
 * Exposes any unlocked [CryptomatorExplorerFileSystem] as a [SyncStorageProvider] for all 7
 * `FolderSyncEngine` modes (Two-Way, Upload/Download Only, Offloads, and Mirrors).
 */
class CryptomatorSyncStorageProvider(
    val cryptoFs: CryptomatorExplorerFileSystem,
    override val remoteServiceId: RemoteServiceId? = null
) : SyncStorageProvider {

    override val providerId: String
        get() = cryptoFs.mountId

    override val displayName: String
        get() = cryptoFs.displayName

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage =
        withContext(Dispatchers.IO) {
            val startPath = ExplorerPathUtils.normalizePath(request.parentPathOrId.ifBlank { "/" })
            val items = ArrayList<SyncRemoteItem>()
            if (!request.recursive) {
                cryptoFs.listDirectory(startPath, includeHidden = request.includeHidden).forEach { node ->
                    items += node.toSyncRemoteItem(startPath)
                }
            } else {
                val queue = ArrayDeque<String>()
                queue.addLast(startPath)
                var visited = 0
                while (queue.isNotEmpty() && visited < MAX_RECURSIVE_DIRS) {
                    val dir = queue.removeFirst()
                    visited++
                    val children = cryptoFs.listDirectory(dir, includeHidden = request.includeHidden)
                    for (node in children) {
                        items += node.toSyncRemoteItem(dir)
                        if (node.isDirectory) {
                            queue.addLast(node.path)
                        }
                    }
                }
            }
            SyncListingPage(items = items)
        }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? =
        withContext(Dispatchers.IO) {
            val norm = ExplorerPathUtils.normalizePath(remotePathOrId.ifBlank { "/" })
            cryptoFs.stat(norm)?.toSyncRemoteItem(ExplorerPathUtils.parentPath(norm, "/") ?: "/")
        }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val norm = ExplorerPathUtils.normalizePath(remotePathOrId)
        val total = cryptoFs.stat(norm)?.sizeBytes?.coerceAtLeast(0L) ?: 0L
        var readTotal = 0L
        val buf = ByteArray(32 * 1024)
        cryptoFs.openInputStream(norm).use { input ->
            var skipRemaining = offsetBytes.coerceAtLeast(0L)
            while (skipRemaining > 0L) {
                if (isCancelled()) throw CancellationException("Download cancelled.")
                val skipped = input.skip(skipRemaining)
                if (skipped > 0L) {
                    skipRemaining -= skipped
                } else {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), skipRemaining).toInt())
                    if (n <= 0) break
                    skipRemaining -= n.toLong()
                }
            }
            while (true) {
                if (isCancelled()) throw CancellationException("Download cancelled.")
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    output.write(buf, 0, n)
                    readTotal += n.toLong()
                    onProgress(readTotal, total)
                }
            }
            output.flush()
        }
        readTotal
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = withContext(Dispatchers.IO) {
        val parent = ExplorerPathUtils.normalizePath(metadata.targetParentPathOrId.ifBlank { "/" })
        ensureFolderHierarchy(parent)
        val cleanName = ExplorerPathUtils.validateSingleName(metadata.fileName)
        val targetPath = ExplorerPathUtils.joinPath(parent, cleanName)
        var written = 0L
        val buf = ByteArray(32 * 1024)
        cryptoFs.openOutputStream(targetPath, mimeType = metadata.mimeType, append = false).use { out ->
            while (true) {
                if (isCancelled()) throw CancellationException("Upload cancelled.")
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) {
                    out.write(buf, 0, n)
                    written += n.toLong()
                    onProgress(written, metadata.totalBytes.coerceAtLeast(written))
                }
            }
            out.flush()
        }
        val item = cryptoFs.stat(targetPath)?.toSyncRemoteItem(parent)
            ?: SyncRemoteItem(
                providerId = providerId,
                remoteId = targetPath,
                path = targetPath,
                name = cleanName,
                kind = SyncItemKind.FILE,
                sizeBytes = written,
                lastModifiedMs = metadata.lastModifiedMs,
                mimeType = metadata.mimeType,
                parentIdOrPath = parent
            )
        SyncUploadResult(item = item, bytesUploaded = written)
    }

    override suspend fun createRemoteFolder(parentPathOrId: String, folderName: String): SyncRemoteItem =
        withContext(Dispatchers.IO) {
            val parent = ExplorerPathUtils.normalizePath(parentPathOrId.ifBlank { "/" })
            ensureFolderHierarchy(parent)
            val created = cryptoFs.createDirectory(parent, folderName)
            created.toSyncRemoteItem(parent)
        }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            cryptoFs.delete(ExplorerPathUtils.normalizePath(remotePathOrId), recursive = true)
        }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        val q = cryptoFs.getStorageQuota() ?: return@withContext null
        SyncProviderQuota(usedBytes = q.usedBytes, totalBytes = q.totalBytes, availableBytes = q.availableBytes)
    }

    private suspend fun ensureFolderHierarchy(path: String) {
        val norm = ExplorerPathUtils.normalizePath(path)
        if (norm == "/") return
        var cur = "/"
        for (seg in norm.split('/').filter { it.isNotEmpty() }) {
            val next = ExplorerPathUtils.joinPath(cur, seg)
            if (cryptoFs.stat(next) == null) {
                cryptoFs.createDirectory(cur, seg)
            }
            cur = next
        }
    }

    private fun ExplorerNode.toSyncRemoteItem(parentPath: String): SyncRemoteItem = SyncRemoteItem(
        providerId = providerId,
        remoteId = path,
        path = path,
        name = name,
        kind = if (isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
        sizeBytes = sizeBytes,
        lastModifiedMs = lastModifiedMs,
        mimeType = mimeType,
        parentIdOrPath = parentPath
    )

    companion object {
        private const val MAX_RECURSIVE_DIRS = 500

        /**
         * Wraps **any** raw [SyncStorageProvider] directly in a Cryptomator Format 8 vault layer.
         */
        suspend fun openOverSyncProvider(
            vaultMountId: String,
            displayName: String,
            backingProvider: SyncStorageProvider,
            vaultRootPath: String,
            password: CharArray
        ): CryptomatorSyncStorageProvider {
            val adaptedFs = SyncProviderBackedExplorerFileSystem(backingProvider)
            val cryptoFs = CryptomatorExplorerFileSystem.openVault(
                mountId = vaultMountId,
                displayName = displayName,
                backingFs = adaptedFs,
                vaultRootPath = vaultRootPath,
                password = password
            )
            return CryptomatorSyncStorageProvider(cryptoFs, backingProvider.remoteServiceId)
        }
    }
}

/**
 * Adapts any [SyncStorageProvider] into an [ExplorerFileSystem] so even standalone sync providers
 * can back a [CryptomatorExplorerFileSystem].
 */
class SyncProviderBackedExplorerFileSystem(
    private val provider: SyncStorageProvider,
    override val providerType: ExplorerProviderType = ExplorerProviderType.WEBDAV
) : ExplorerFileSystem {

    override val mountId: String get() = "syncwrap_${provider.providerId}"
    override val displayName: String get() = provider.displayName
    override val rootPath: String = "/"

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> {
        val norm = ExplorerPathUtils.normalizePath(path)
        val page = provider.listChangesOrChildren(
            SyncListingRequest(parentPathOrId = norm, includeHidden = includeHidden, recursive = false)
        )
        return page.items.map { it.toExplorerNode(mountId, providerType) }
    }

    override suspend fun stat(path: String): ExplorerNode? {
        val norm = ExplorerPathUtils.normalizePath(path)
        return provider.statRemote(norm)?.toExplorerNode(mountId, providerType)
    }

    override suspend fun openInputStream(path: String): InputStream = withContext(Dispatchers.IO) {
        val norm = ExplorerPathUtils.normalizePath(path)
        val out = ByteArrayOutputStream()
        provider.downloadStream(norm, out)
        ByteArrayInputStream(out.toByteArray())
    }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream {
        val norm = ExplorerPathUtils.normalizePath(path)
        val parent = ExplorerPathUtils.parentPath(norm, "/") ?: "/"
        val fileName = norm.substringAfterLast('/')
        val pipedOut = PipedOutputStream()
        val pipedIn = PipedInputStream(pipedOut, 64 * 1024)
        val executor = Executors.newSingleThreadExecutor()
        val uploadFuture = executor.submit<Unit> {
            try {
                runBlocking(Dispatchers.IO) {
                    provider.uploadStream(
                        metadata = SyncUploadMetadata(
                            targetParentPathOrId = parent,
                            fileName = fileName,
                            mimeType = mimeType,
                            overwriteExisting = true
                        ),
                        input = pipedIn
                    )
                }
            } finally {
                runCatching { pipedIn.close() }
                executor.shutdown()
            }
        }
        return object : OutputStream() {
            override fun write(b: Int) = pipedOut.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) = pipedOut.write(b, off, len)
            override fun flush() = pipedOut.flush()
            override fun close() {
                try {
                    pipedOut.close()
                } finally {
                    uploadFuture.get()
                }
            }
        }
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess {
        val norm = ExplorerPathUtils.normalizePath(path)
        val out = ByteArrayOutputStream()
        provider.downloadStream(norm, out)
        val bytes = out.toByteArray()
        return object : ExplorerRandomAccess {
            override val length: Long = bytes.size.toLong()
            private var pos = 0
            override fun seek(position: Long) {
                pos = position.coerceIn(0L, bytes.size.toLong()).toInt()
            }
            override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
                if (pos >= bytes.size) return -1
                val n = minOf(byteCount, bytes.size - pos)
                System.arraycopy(bytes, pos, buffer, offset, n)
                pos += n
                return n
            }
            override fun close() {
                bytes.fill(0)
            }
        }
    }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode {
        val normParent = ExplorerPathUtils.normalizePath(parentPath)
        val created = provider.createRemoteFolder(normParent, name)
        return created.toExplorerNode(mountId, providerType)
    }

    override suspend fun rename(path: String, newName: String): ExplorerNode {
        val norm = ExplorerPathUtils.normalizePath(path)
        val parent = ExplorerPathUtils.parentPath(norm, "/") ?: "/"
        val existing = stat(norm) ?: throw IOException("Path not found: $norm")
        val moved = copyMoveStream(
            sourceFs = this,
            sourcePath = norm,
            targetParentPath = parent,
            targetName = newName,
            move = true,
            overwrite = false
        )
        if (existing.isDirectory) {
            runCatching { delete(norm, recursive = true) }
        }
        return moved
    }

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode = ExplorerStreamTransfer.copyMoveBetweenFileSystems(
        sourceFs = sourceFs,
        sourcePath = sourcePath,
        targetFs = this,
        targetParentPath = targetParentPath,
        targetName = targetName,
        move = move,
        overwrite = overwrite,
        onProgress = onProgress
    )

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        provider.deleteRemote(ExplorerPathUtils.normalizePath(path), permanent = true)

    override suspend fun getStorageQuota(): ExplorerStorageQuota? {
        val q = provider.fetchQuota() ?: return null
        val total = q.totalBytes ?: return null
        val used = q.usedBytes ?: 0L
        val avail = q.effectiveAvailableBytes ?: (total - used).coerceAtLeast(0L)
        return ExplorerStorageQuota(totalBytes = total, usedBytes = used, availableBytes = avail)
    }

    private fun SyncRemoteItem.toExplorerNode(mId: String, pType: ExplorerProviderType): ExplorerNode {
        val norm = ExplorerPathUtils.normalizePath(path)
        val isDir = isFolder
        return ExplorerNode(
            mountId = mId,
            providerType = pType,
            path = norm,
            name = name,
            kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            mimeType = mimeType.ifBlank { ExplorerPathUtils.guessMimeType(name, isDir) },
            extension = if (isDir) "" else ExplorerPathUtils.splitStemAndExtension(name, false).second,
            uriString = "cryptomator-backing://$mId$norm",
            isHidden = name.startsWith("."),
            isReadable = true,
            isWritable = true
        )
    }
}
