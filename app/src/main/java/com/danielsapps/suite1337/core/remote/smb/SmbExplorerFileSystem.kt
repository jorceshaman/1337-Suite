package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.transfer.ResumableLocalPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStat
import com.danielsapps.suite1337.core.remote.transfer.SmbResumableShareBackend
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.share.DiskShare
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [ExplorerFileSystem] implementation backed by [SmbStorageClient] so configured SMB2/SMB3 shares
 * mount seamlessly inside `ExplorerScreen` tabs.
 */
class SmbExplorerFileSystem(
    val client: SmbStorageClient,
    override val mountId: String = client.mountId,
    override val displayName: String = "SMB Share",
    override val rootPath: String = "/"
) : ExplorerFileSystem {

    override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
    override val supportsServerTrash: Boolean = true

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
        withContext(Dispatchers.IO) { client.listDirectory(path, includeHidden, onScanProgress = null) }

    override suspend fun listDirectory(
        path: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> =
        withContext(Dispatchers.IO) { client.listDirectory(path, includeHidden, onScanProgress = onScanProgress) }

    suspend fun listDirectoryStreaming(
        path: String,
        includeHidden: Boolean,
        onProgressiveBatch: (suspend (partialNodes: List<ExplorerNode>, scannedCount: Int) -> Unit)?,
        onScanProgress: ((foundCount: Int) -> Unit)? = null
    ): List<ExplorerNode> = withContext(Dispatchers.IO) {
        client.listDirectoryStreaming(path, includeHidden, onProgressiveBatch, onScanProgress)
    }

    override suspend fun stat(path: String): ExplorerNode? =
        withContext(Dispatchers.IO) { client.stat(path) }

    override suspend fun openInputStream(path: String): InputStream =
        withContext(Dispatchers.IO) { client.openInputStream(path, offsetBytes = 0L) }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) { client.openOutputStream(path, append = append) }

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
    ): ExplorerNode? = moveOnServerWithHint(
        sourceFs = sourceFs,
        sourcePath = sourcePath,
        targetParentPath = targetParentPath,
        targetName = targetName,
        overwrite = overwrite,
        sourceIsDirectory = null
    )

    override suspend fun moveOnServerWithHint(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean?
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcSmb = sourceFs as? SmbExplorerFileSystem ?: return@withContext null
        client.moveOnServer(
            sourceClient = srcSmb.client,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite,
            sourceIsDirectory = sourceIsDirectory
        )
    }

    override suspend fun copyOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcSmb = sourceFs as? SmbExplorerFileSystem ?: return@withContext null
        client.copyOnServer(
            sourceClient = srcSmb.client,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite,
            unlinkSourceAfterVerify = false,
            onProgress = onProgress
        )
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
        val srcSmb = sourceFs as? SmbExplorerFileSystem
            ?: return@withContext com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        client.moveOnServerWithStats(
            sourceClient = srcSmb.client,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite,
            sourceIsDirectory = sourceIsDirectory,
            sourceSizeBytesHint = sourceSizeBytesHint,
            onProgress = onProgress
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
        val srcSmb = sourceFs as? SmbExplorerFileSystem
            ?: return@withContext com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        client.copyOnServerWithStats(
            sourceClient = srcSmb.client,
            sourcePath = sourcePath,
            targetParentPath = targetParentPath,
            targetName = targetName,
            overwrite = overwrite,
            unlinkSourceAfterVerify = false,
            sourceSizeBytesHint = sourceSizeBytesHint,
            onProgress = onProgress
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
        if (srcNode != null && !srcNode.isDirectory) {
            val cleanName = com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils.validateSingleName(targetName ?: srcNode.name)
            val (uploadedNode, _) = sourceFs.openInputStream(sourcePath).use { input ->
                client.uploadAtomicFromStream(
                    targetParentVirtualPath = targetParentPath,
                    fileName = cleanName,
                    input = input,
                    totalBytesHint = srcNode.sizeBytes.coerceAtLeast(0L),
                    overwriteExisting = overwrite,
                    isCancelled = { false },
                    onProgress = { written, total -> onProgress(written, total) }
                )
            }
            if (move) {
                sourceFs.delete(sourcePath, recursive = false)
            }
            return@withContext uploadedNode
        }

        ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = this@SmbExplorerFileSystem,
            targetParentPath = targetParentPath,
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(path, recursive) }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) { client.getStorageQuota() }

    private val shareQuotaCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, ExplorerStorageQuota>>()

    suspend fun getStorageQuotaForPath(virtualPath: String): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) {
            val (rootSpec, _, _) = runCatching { client.resolveSpecAndTier() }.getOrNull() ?: return@withContext null
            val target = runCatching { SmbUriAndHostResolver.resolveShareTarget(rootSpec, virtualPath) }.getOrNull()
                ?: return@withContext null
            if (target.shareName.isBlank()) return@withContext null
            val cacheKey = "${mountId}::${target.shareName.lowercase(java.util.Locale.ROOT)}"
            val now = System.currentTimeMillis()
            shareQuotaCache[cacheKey]?.let { (cachedAtMs, cachedQuota) ->
                if ((now - cachedAtMs) in 0L until SHARE_QUOTA_CACHE_TTL_MS) {
                    return@withContext cachedQuota
                }
            }
            val quota = runCatching {
                client.withShareLease(
                    virtualPathForShare = virtualPath
                ) { lease, _, _ ->
                    val info = runCatching { lease.share.shareInformation }.getOrNull() ?: return@withShareLease null
                    val total = info.totalSpace.coerceAtLeast(0L)
                    if (total <= 0L) return@withShareLease null
                    val avail = info.callerFreeSpace.coerceAtLeast(0L).coerceAtMost(total)
                    ExplorerStorageQuota(totalBytes = total, usedBytes = (total - avail).coerceAtLeast(0L), availableBytes = avail)
                }
            }.getOrNull() ?: return@withContext null
            shareQuotaCache[cacheKey] = now to quota
            quota
        }

    companion object {
        private const val SHARE_QUOTA_CACHE_TTL_MS = 60_000L
    }

    /**
     * Exposes an SMB3 resumable-transfer backend reusing [SmbStorageClient.withShareLease] and
     * [SmbPipelinedTransferIo] without bloating `SmbStorageClient.kt`.
     */
    fun createResumableShareBackend(): SmbResumableShareBackend = object : SmbResumableShareBackend {
        override suspend fun statRemote(virtualPath: String): ResumableRemoteStat? =
            withContext(Dispatchers.IO) {
                val node = client.stat(virtualPath) ?: return@withContext null
                if (node.isDirectory) return@withContext null
                ResumableRemoteStat(
                    sizeBytes = node.sizeBytes.coerceAtLeast(0L),
                    lastModifiedMs = node.lastModifiedMs,
                    etag = node.etag
                )
            }

        override suspend fun downloadRangeToOutput(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            output: OutputStream,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long {
            var next = startOffsetBytes
            return downloadPositional(
                virtualPath, startOffsetBytes, totalBytes,
                SmbPositionalSink { fileOffset, buf, off, len ->
                    check(fileOffset == next) { "Out-of-order SMB chunk at $fileOffset (expected $next)" }
                    output.write(buf, off, len)
                    next += len
                },
                isCancelled, { output.flush() }, onProgress
            )
        }

        override suspend fun downloadRangeToSink(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            sink: ResumableLocalPartSink,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long = downloadPositional(
            virtualPath, startOffsetBytes, totalBytes,
            SmbPositionalSink { fileOffset, buf, off, len -> sink.writeAt(fileOffset, buf, off, len) },
            isCancelled, { sink.sync() }, onProgress
        )

        /**
         * Runs the pipelined engine inside a share lease. If the lease is re-run after a transport
         * failure (`withShareLease` evicts + re-acquires the pooled session once), the retry resumes
         * from the exact confirmed offset using sequential `256 KiB` reads.
         */
        private suspend fun downloadPositional(
            virtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            sink: SmbPositionalSink,
            isCancelled: () -> Boolean,
            flushSink: () -> Unit,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long = withContext(Dispatchers.IO) {
            val (rootSpec, _, _) = client.resolveSpecAndTier()
            var confirmedAbs = startOffsetBytes
            var attempts = 0
            var delivered = 0L
            client.withShareLease(
                direction = TransferDirection.DOWNLOAD,
                transferSizeBytes = (totalBytes - startOffsetBytes).coerceAtLeast(0L),
                virtualPathForShare = virtualPath
            ) { lease, _, _ ->
                val retryAttempt = attempts++ > 0
                val relPath = SmbUriAndHostResolver.resolveShareTarget(rootSpec, virtualPath).diskShareRelativePath
                SmbStreamAndThumbIoOps.openSmbFileForRead(lease.share, relPath).use { smbFile ->
                    delivered += SmbPipelinedTransferIo.downloadPipelinedToSink(
                        ops = SmbjAsyncFileOps(smbFile),
                        totalLengthBytes = totalBytes,
                        negotiatedMaxReadSize = lease.clampedReadBufferSize(),
                        sink = sink,
                        startOffsetBytes = if (retryAttempt) confirmedAbs else startOffsetBytes,
                        sequentialOnly = retryAttempt,
                        isCancelled = isCancelled,
                        flushSink = flushSink,
                        onProgress = { abs, total -> confirmedAbs = abs; onProgress(abs, total) }
                    )
                }
            }
            delivered
        }

        override suspend fun uploadRangeFromInput(
            partVirtualPath: String,
            targetVirtualPath: String,
            startOffsetBytes: Long,
            totalBytes: Long,
            overwriteExisting: Boolean,
            input: InputStream,
            isCancelled: () -> Boolean,
            onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
        ): Long = withContext(Dispatchers.IO) {
            val (rootSpec, _, _) = client.resolveSpecAndTier()
            client.withShareLease(
                direction = TransferDirection.UPLOAD,
                transferSizeBytes = (totalBytes - startOffsetBytes).coerceAtLeast(0L),
                virtualPathForShare = targetVirtualPath
            ) { lease, _, _ ->
                val targetRel = SmbUriAndHostResolver.resolveShareTarget(rootSpec, targetVirtualPath).diskShareRelativePath
                if (!overwriteExisting && lease.share.fileExists(targetRel)) {
                    throw java.io.IOException("Remote SMB file already exists: $targetVirtualPath")
                }
                val partRel = SmbUriAndHostResolver.resolveShareTarget(rootSpec, partVirtualPath).diskShareRelativePath
                ensureParentDirs(lease.share, partRel)
                val disposition = if (startOffsetBytes > 0L) {
                    SMB2CreateDisposition.FILE_OPEN_IF
                } else {
                    SMB2CreateDisposition.FILE_OVERWRITE_IF
                }
                lease.share.openFile(
                    partRel,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    disposition,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { partFile ->
                    SmbPipelinedTransferIo.uploadPipelined(
                        ops = SmbjAsyncFileOps(partFile),
                        input = input,
                        knownTotalBytes = totalBytes,
                        negotiatedMaxWriteSize = lease.clampedWriteBufferSize(),
                        startOffsetBytes = startOffsetBytes,
                        isCancelled = isCancelled,
                        onProgress = onProgress
                    )
                }
            }
        }

        override suspend fun renameRemotePart(
            partVirtualPath: String,
            targetVirtualPath: String,
            overwriteExisting: Boolean
        ) = withContext(Dispatchers.IO) {
            val (rootSpec, _, _) = client.resolveSpecAndTier()
            client.withShareLease(virtualPathForShare = targetVirtualPath) { lease, _, _ ->
                val partRel = SmbUriAndHostResolver.resolveShareTarget(rootSpec, partVirtualPath).diskShareRelativePath
                val targetRel = SmbUriAndHostResolver.resolveShareTarget(rootSpec, targetVirtualPath).diskShareRelativePath
                lease.share.openFile(
                    partRel,
                    EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { entry ->
                    entry.rename(targetRel, overwriteExisting)
                }
            }
        }

        override suspend fun deleteRemote(virtualPath: String): Boolean =
            withContext(Dispatchers.IO) { client.delete(virtualPath, recursive = false) }

        private fun ensureParentDirs(share: DiskShare, relPath: String) {
            val normalized = relPath.replace('/', '\\').trim('\\')
            val idx = normalized.lastIndexOf('\\')
            if (idx <= 0) return
            var current = ""
            for (seg in normalized.substring(0, idx).split('\\').filter { it.isNotBlank() }) {
                current = if (current.isEmpty()) seg else "$current\\$seg"
                if (!share.folderExists(current)) {
                    runCatching { share.mkdir(current) }
                }
            }
        }
    }
}
