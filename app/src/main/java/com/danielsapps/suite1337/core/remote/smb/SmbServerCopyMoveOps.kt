package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.share.DiskEntry
import com.hierynomus.smbj.share.DiskShare
import java.io.Closeable
import java.io.IOException
import java.util.EnumSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Server-side trash, rename/move, `FSCTL_SRV_COPYCHUNK` copy, and recursive delete helpers
 * extracted from [SmbStorageClient] to keep every SMB file strictly `< 800` lines.
 */
internal object SmbServerCopyMoveOps {

    suspend fun moveToServerTrash(
        client: SmbStorageClient,
        virtualPath: String,
        epochMs: Long
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        if (normPath == "/") return@withContext null
        val (rootSpec, _, _) = client.resolveSpecAndTier()
        client.withShareLease(virtualPathForShare = normPath) { lease, spec, _ ->
            val srcRel = client.resolveShareRelativePathInternal(rootSpec, normPath)
            if (srcRel.isEmpty()) return@withShareLease null
            val sourceName = normPath.substringAfterLast('/').ifBlank { return@withShareLease null }
            if (normPath.startsWith("/.1337trash/", ignoreCase = true) || normPath.equals("/.1337trash", ignoreCase = true)) {
                return@withShareLease null
            }
            val trashDirRel = ".1337trash"
            if (!lease.share.folderExists(trashDirRel)) {
                runCatching { lease.share.mkdir(trashDirRel) }
            }
            val dstRel = "$trashDirRel\\${epochMs}_$sourceName"
            val info = try {
                lease.share.getFileInformation(srcRel)
            } catch (e: SMBApiException) {
                if (isNotFoundStatus(e.status)) return@withShareLease null
                throw e
            }
            val isDir = info.standardInformation.isDirectory ||
                (info.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            client.serverTrashCallCount.incrementAndGet()
            client.testEventListener?.invoke("moveToServerTrash", normPath)
            openDiskEntryForRename(lease.share, srcRel, isDir).use { entry ->
                entry.rename(dstRel, false)
            }
            val parent = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            client.thumbPackCache.invalidateFolder(client.mountId, parent)
            client.thumbPackCache.invalidateFolder(client.mountId, normPath)
            val trashVirtual = if (rootSpec.isWholeServerRoot) {
                "/${spec.shareName}/.1337trash/${epochMs}_$sourceName"
            } else {
                "/.1337trash/${epochMs}_$sourceName"
            }
            ExplorerNode(
                mountId = client.mountId,
                providerType = ExplorerProviderType.SMB,
                path = trashVirtual,
                name = "${epochMs}_$sourceName",
                kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                sizeBytes = if (isDir) 0L else info.standardInformation.endOfFile.coerceAtLeast(0L),
                lastModifiedMs = System.currentTimeMillis(),
                mimeType = ExplorerPathUtils.guessMimeType(sourceName, isDir),
                extension = ExplorerPathUtils.splitStemAndExtension(sourceName, isDir).second,
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, client.mountId, trashVirtual),
                isHidden = true
            )
        }
    }

    internal interface SmbRenameHandle : Closeable {
        fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean)
        fun queryOpenFileSizeOrZero(): Long = 0L
    }

    internal interface SmbDiskShareRenameAdapter {
        fun folderExists(path: String): Boolean
        fun fileExists(path: String): Boolean
        fun mkdir(path: String)
        fun rm(path: String)
        fun rmdir(path: String, recursive: Boolean)
        fun openDirectoryForRename(path: String): SmbRenameHandle
        fun openFileForRename(path: String): SmbRenameHandle
        fun queryIsDirectoryOrNull(path: String): Boolean?
        fun queryFileSizeOrZero(path: String): Long
        fun listDirectoryChildren(dirBackslashPath: String): List<SmbServerMergeAndOverwriteOps.SmbDirChildEntry> = emptyList()
        fun clearReadOnlyAttributeIfSet(path: String): Boolean = false
        fun copyOrStreamOverwriteFile(srcPath: String, dstPath: String): Long {
            throw IOException("Server copy/stream fallback unavailable for $srcPath -> $dstPath")
        }
    }

    internal fun SmbjDiskShareRenameAdapter(
        share: DiskShare,
        writeChunkSizeBytes: Int = 64 * 1024
    ): SmbDiskShareRenameAdapter = com.danielsapps.suite1337.core.remote.smb.SmbjDiskShareRenameAdapter(share, writeChunkSizeBytes)

    internal fun formatDiskShareBackslashPath(rawPath: String): String {
        val segs = rawPath.replace('\\', '/')
            .split('/')
            .map { SmbUriAndHostResolver.sanitizeNdrString(SmbUriAndHostResolver.decodeSingleUriSegment(it)) }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
        return segs.joinToString("\\")
    }

    internal fun executeDiskEntryRename(
        adapter: SmbDiskShareRenameAdapter,
        srcBackslashPath: String,
        dstBackslashPath: String,
        overwrite: Boolean,
        knownIsDirectory: Boolean? = null,
        sharingRetryBackoffMs: Long = 120L
    ): Boolean = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
        adapter = adapter,
        srcBackslashPath = srcBackslashPath,
        dstBackslashPath = dstBackslashPath,
        overwrite = overwrite,
        knownIsDirectory = knownIsDirectory,
        sharingRetryBackoffMs = sharingRetryBackoffMs
    ).movedIsDirectory

    suspend fun moveOnServer(
        targetClient: SmbStorageClient,
        sourceClient: SmbStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean? = null,
        targetUriIsFullCandidate: Boolean = false
    ): ExplorerNode? = moveOnServerWithStats(
        targetClient = targetClient,
        sourceClient = sourceClient,
        sourcePath = sourcePath,
        targetParentPath = targetParentPath,
        targetName = targetName,
        overwrite = overwrite,
        sourceIsDirectory = sourceIsDirectory,
        targetUriIsFullCandidate = targetUriIsFullCandidate
    ).node

    suspend fun moveOnServerWithStats(
        targetClient: SmbStorageClient,
        sourceClient: SmbStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean? = null,
        targetUriIsFullCandidate: Boolean = false,
        sourceSizeBytesHint: Long = 0L,
        onProgress: ServerTransferProgressCallback? = null
    ): ServerTransferResult = withContext(Dispatchers.IO) {
        val normSrc = sourceClient.canonicalVirtualPathInternal(sourcePath)
        val normDstParent = targetClient.canonicalVirtualPathInternal(targetParentPath)
        val (srcRootSpec, _, srcCfg) = sourceClient.resolveSpecAndTier()
        val (dstRootSpec, _, dstCfg) = targetClient.resolveSpecAndTier()
        val (srcSpec, _) = sourceClient.resolveTargetSpecAndPathInternal(srcRootSpec, normSrc)
        val (dstParentSpec, _) = targetClient.resolveTargetSpecAndPathInternal(dstRootSpec, normDstParent)
        if (srcSpec.isWholeServerRoot || dstParentSpec.isWholeServerRoot) return@withContext ServerTransferResult.UNSUPPORTED
        if (!targetClient.isSameSmbServerInternal(srcSpec, srcCfg, dstParentSpec, dstCfg)) return@withContext ServerTransferResult.UNSUPPORTED

        val sourceEntryName = normSrc.substringAfterLast('/').ifBlank { return@withContext ServerTransferResult.UNSUPPORTED }
        val (dstVirtualPath, cleanName) = if (targetUriIsFullCandidate && targetName == null) {
            normDstParent to (normDstParent.substringAfterLast('/').ifBlank { sourceEntryName })
        } else {
            val validated = ExplorerPathUtils.validateSingleName(targetName ?: sourceEntryName)
            ExplorerPathUtils.joinPath(normDstParent, validated) to validated
        }

        val srcRelPre = formatDiskShareBackslashPath(
            sourceClient.resolveShareRelativePathInternal(srcRootSpec, normSrc)
        )
        val dstRelPre = formatDiskShareBackslashPath(
            targetClient.resolveShareRelativePathInternal(dstRootSpec, dstVirtualPath)
        )
        val sameShare = srcSpec.shareName.equals(dstParentSpec.shareName, ignoreCase = true)

        // Exact-case self-move guard: instant no-op without touching the server
        if (SmbServerMergeAndOverwriteOps.isExactCaseSelfMove(
                sameServer = true,
                srcShareName = srcSpec.shareName,
                dstShareName = dstParentSpec.shareName,
                srcBackslashPath = srcRelPre,
                dstBackslashPath = dstRelPre
            )
        ) {
            val node = targetClient.stat(dstVirtualPath)
                ?: buildNodeFallback(targetClient.mountId, dstVirtualPath, cleanName, sourceIsDirectory == true, sourceSizeBytesHint)
            return@withContext ServerTransferResult(
                node = node,
                stats = ServerTransferStats(
                    supported = true,
                    filesProcessed = if (node.isDirectory) 0 else 1,
                    foldersProcessed = if (node.isDirectory) 1 else 0,
                    logicalBytesProcessed = if (node.isDirectory) 0L else maxOf(node.sizeBytes, sourceSizeBytesHint)
                )
            )
        }
        // Only block strict descendants; allow case-only renames (img.jpg -> IMG.jpg, clips -> CLIPS)
        if (sameShare && SmbServerMergeAndOverwriteOps.isStrictDescendantBackslashPath(srcRelPre, dstRelPre)) {
            throw IOException("Cannot move a folder into itself or a subfolder.")
        }

        if (sameShare) {
            // Close any open in-app thumbnail handles before renaming/merging
            sourceClient.closeOpenThumbnailHandlesUnder(listOf(normSrc, dstVirtualPath))
            if (targetClient !== sourceClient) {
                targetClient.closeOpenThumbnailHandlesUnder(listOf(normSrc, dstVirtualPath))
            }
            val renameResult = try {
                targetClient.withShareLease(
                    virtualPathForShare = dstVirtualPath,
                    lane = SmbSessionLane.TRANSFER
                ) { lease, _, _ ->
                    if (srcRelPre.isEmpty() || dstRelPre.isEmpty()) return@withShareLease null
                    val adapter = SmbjDiskShareRenameAdapter(
                        share = lease.share,
                        writeChunkSizeBytes = lease.clampedWriteBufferSize()
                    )
                    val sizeHint = if (sourceIsDirectory == true) 0L else {
                        if (sourceSizeBytesHint > 0L) sourceSizeBytesHint else adapter.queryFileSizeOrZero(srcRelPre)
                    }
                    targetClient.serverMoveCallCount.incrementAndGet()
                    targetClient.testEventListener?.invoke("moveOnServer.rename", "$normSrc->$dstVirtualPath")
                    val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
                        adapter = adapter,
                        srcBackslashPath = srcRelPre,
                        dstBackslashPath = dstRelPre,
                        overwrite = overwrite,
                        knownIsDirectory = sourceIsDirectory,
                        targetUriIsFullCandidate = targetUriIsFullCandidate && targetName == null,
                        srcVirtualPath = normSrc,
                        dstVirtualPath = dstVirtualPath,
                        sourceSizeBytesHint = sizeHint,
                        onProgress = onProgress
                    )
                    val effectiveFileSize = if (outcome.movedIsDirectory) 0L else maxOf(sizeHint, outcome.logicalBytesProcessed)
                    if (outcome.exactSelfNoOp) {
                        val node = buildNodeFallback(
                            targetClient.mountId, dstVirtualPath, cleanName, outcome.movedIsDirectory, effectiveFileSize
                        )
                        return@withShareLease ServerTransferResult(
                            node = node,
                            stats = ServerTransferStats(
                                supported = true,
                                filesProcessed = if (outcome.movedIsDirectory) 0 else 1,
                                foldersProcessed = if (outcome.movedIsDirectory) 1 else 0,
                                logicalBytesProcessed = effectiveFileSize
                            )
                        )
                    }
                    val effectiveDstVirtual = if (targetUriIsFullCandidate && targetName == null &&
                        outcome.finalDstBackslashPath != dstRelPre
                    ) {
                        ExplorerPathUtils.joinPath(dstVirtualPath, sourceEntryName)
                    } else dstVirtualPath
                    val effectiveDstName = effectiveDstVirtual.substringAfterLast('/').ifBlank { cleanName }
                    val effectiveDstParent = ExplorerPathUtils.parentPath(effectiveDstVirtual, "/") ?: "/"

                    sourceClient.thumbPackCache.invalidateFolder(
                        sourceClient.mountId,
                        ExplorerPathUtils.parentPath(normSrc, "/") ?: "/"
                    )
                    targetClient.thumbPackCache.invalidateFolder(targetClient.mountId, effectiveDstParent)
                    migrateThumbAndHashEntriesAfterMove(
                        sourceClient = sourceClient,
                        targetClient = targetClient,
                        srcVirtual = normSrc,
                        dstVirtual = effectiveDstVirtual,
                        movedIsDir = outcome.movedIsDirectory,
                        sizeHint = effectiveFileSize,
                        migrations = outcome.thumbMigrations
                    )
                    val node = buildNodeFallback(
                        targetClient.mountId,
                        effectiveDstVirtual,
                        effectiveDstName,
                        outcome.movedIsDirectory,
                        effectiveFileSize
                    )
                    ServerTransferResult(
                        node = node,
                        stats = ServerTransferStats(
                            supported = true,
                            filesProcessed = outcome.filesProcessed,
                            foldersProcessed = outcome.foldersProcessed,
                            logicalBytesProcessed = outcome.logicalBytesProcessed.coerceAtLeast(effectiveFileSize),
                            countTruncatedByBudget = outcome.countTruncatedByBudget
                        )
                    )
                }
            } catch (e: SMBApiException) {
                if (isRenameUnsupportedCrossDeviceStatus(e)) {
                    null // explicit server refusal -> allow cross-share/streaming fallback
                } else {
                    throw com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
                        .attachStageIfAbsent(e, "moveOnServer")
                }
            }
            if (renameResult != null) return@withContext renameResult
        }

        copyOnServerWithStats(
            targetClient = targetClient,
            sourceClient = sourceClient,
            sourcePath = normSrc,
            targetParentPath = normDstParent,
            targetName = cleanName,
            overwrite = overwrite,
            unlinkSourceAfterVerify = true,
            sourceSizeBytesHint = sourceSizeBytesHint,
            onProgress = onProgress
        )
    }

    private suspend fun migrateThumbAndHashEntriesAfterMove(
        sourceClient: SmbStorageClient,
        targetClient: SmbStorageClient,
        srcVirtual: String,
        dstVirtual: String,
        movedIsDir: Boolean,
        sizeHint: Long,
        migrations: List<SmbServerMergeAndOverwriteOps.ThumbMigrationRecord>
    ) {
        val store = targetClient.mirroredThumbDbStoreProvider?.invoke()
            ?: sourceClient.mirroredThumbDbStoreProvider?.invoke()
            ?: return
        val srcServer = sourceClient.serverLabelForThumbs()
        val dstServer = targetClient.serverLabelForThumbs()
        runCatching {
            if (migrations.isNotEmpty()) {
                for (m in migrations) {
                    val sSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                        mountId = sourceClient.mountId,
                        providerType = ExplorerProviderType.SMB,
                        folderPath = m.srcParentVirtual,
                        serverLabelOrHost = srcServer
                    )
                    val dSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                        mountId = targetClient.mountId,
                        providerType = ExplorerProviderType.SMB,
                        folderPath = m.dstParentVirtual,
                        serverLabelOrHost = dstServer
                    )
                    store.migrateThumbnailOnMoveOrRename(
                        srcSpec = sSpec,
                        dstSpec = dSpec,
                        srcName = m.srcName,
                        dstName = m.dstName,
                        newSizeBytes = m.sizeBytes,
                        newModifiedMs = m.modifiedMs,
                        isDirectory = m.isDirectory
                    )
                }
            } else {
                val sParent = ExplorerPathUtils.parentPath(srcVirtual, "/") ?: "/"
                val dParent = ExplorerPathUtils.parentPath(dstVirtual, "/") ?: "/"
                val sSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                    mountId = sourceClient.mountId,
                    providerType = ExplorerProviderType.SMB,
                    folderPath = sParent,
                    serverLabelOrHost = srcServer
                )
                val dSpec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                    mountId = targetClient.mountId,
                    providerType = ExplorerProviderType.SMB,
                    folderPath = dParent,
                    serverLabelOrHost = dstServer
                )
                store.migrateThumbnailOnMoveOrRename(
                    srcSpec = sSpec,
                    dstSpec = dSpec,
                    srcName = srcVirtual.substringAfterLast('/'),
                    dstName = dstVirtual.substringAfterLast('/'),
                    newSizeBytes = sizeHint,
                    newModifiedMs = -1L,
                    isDirectory = movedIsDir
                )
            }
        }
    }

    suspend fun copyOnServer(
        targetClient: SmbStorageClient,
        sourceClient: SmbStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        unlinkSourceAfterVerify: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = copyOnServerWithStats(
        targetClient = targetClient,
        sourceClient = sourceClient,
        sourcePath = sourcePath,
        targetParentPath = targetParentPath,
        targetName = targetName,
        overwrite = overwrite,
        unlinkSourceAfterVerify = unlinkSourceAfterVerify,
        onProgress = { _, _, bytes, _ -> onProgress(bytes, 0L) }
    ).node

    suspend fun copyOnServerWithStats(
        targetClient: SmbStorageClient,
        sourceClient: SmbStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        unlinkSourceAfterVerify: Boolean,
        sourceSizeBytesHint: Long = 0L,
        onProgress: ServerTransferProgressCallback? = null
    ): ServerTransferResult = withContext(Dispatchers.IO) {
        val normSrc = sourceClient.canonicalVirtualPathInternal(sourcePath)
        val normDstParent = targetClient.canonicalVirtualPathInternal(targetParentPath)
        val (srcRootSpec, srcLocal, srcCfg) = sourceClient.resolveSpecAndTier()
        val (dstRootSpec, dstLocal, dstCfg) = targetClient.resolveSpecAndTier()
        val (srcSpec, _) = sourceClient.resolveTargetSpecAndPathInternal(srcRootSpec, normSrc)
        val (dstParentSpec, _) = targetClient.resolveTargetSpecAndPathInternal(dstRootSpec, normDstParent)
        if (srcSpec.isWholeServerRoot || dstParentSpec.isWholeServerRoot) return@withContext ServerTransferResult.UNSUPPORTED
        if (!targetClient.isSameSmbServerInternal(srcSpec, srcCfg, dstParentSpec, dstCfg)) return@withContext ServerTransferResult.UNSUPPORTED

        val cleanName = ExplorerPathUtils.validateSingleName(
            targetName ?: normSrc.substringAfterLast('/').ifBlank { return@withContext ServerTransferResult.UNSUPPORTED }
        )
        val dstVirtualPath = ExplorerPathUtils.joinPath(normDstParent, cleanName)
        if (sourceClient.mountId == targetClient.mountId && ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtualPath)) {
            throw IOException("Cannot copy a folder into itself or a subfolder.")
        }

        val sameShare = srcSpec.shareName.equals(dstParentSpec.shareName, ignoreCase = true)
        targetClient.transferPolicyInternal.withSmbTransferSlot(
            sessionKey = targetClient.mountId,
            direction = com.danielsapps.suite1337.core.remote.policy.TransferDirection.UPLOAD
        ) {
            val srcLease = sourceClient.sessionPool.acquire(
                spec = srcSpec,
                config = srcCfg,
                isLocalTier = srcLocal,
                dfsEnabled = sourceClient.sessionPool.isDfsRequiredFor(srcSpec),
                serverId = sourceClient.mountId,
                lane = SmbSessionLane.TRANSFER
            )
            val dstLease = if (sameShare && sourceClient.mountId == targetClient.mountId) {
                srcLease
            } else {
                targetClient.sessionPool.acquire(
                    spec = dstParentSpec,
                    config = dstCfg,
                    isLocalTier = dstLocal,
                    dfsEnabled = targetClient.sessionPool.isDfsRequiredFor(dstParentSpec),
                    serverId = targetClient.mountId,
                    lane = SmbSessionLane.TRANSFER
                )
            }
            try {
                val srcRel = sourceClient.resolveShareRelativePathInternal(srcRootSpec, normSrc)
                val dstRel = targetClient.resolveShareRelativePathInternal(dstRootSpec, dstVirtualPath)
                if (srcRel.isEmpty() || dstRel.isEmpty()) return@withSmbTransferSlot ServerTransferResult.UNSUPPORTED
                ensureParentDirectoriesExist(dstLease.share, dstRel)

                val srcInfo = srcLease.share.getFileInformation(srcRel)
                val isDir = srcInfo.standardInformation.isDirectory ||
                    (srcInfo.basicInformation.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L

                targetClient.serverCopyCallCount.incrementAndGet()
                targetClient.testEventListener?.invoke("copyOnServer.copyChunk", "$normSrc->$dstVirtualPath")
                val copyStats = try {
                    if (isDir) {
                        val acc = DirCopyAccumulator()
                        copyDirectoryRemoteChunk(srcLease.share, srcRel, dstLease.share, dstRel, overwrite, acc, onProgress)
                        onProgress?.invoke(acc.filesCopied, 1, acc.bytesCopied, cleanName)
                        ServerTransferStats(true, acc.filesCopied, 1, acc.bytesCopied)
                    } else {
                        val sz = copyFileRemoteChunk(srcLease.share, srcRel, dstLease.share, dstRel, overwrite)
                        val eff = maxOf(sz, sourceSizeBytesHint)
                        onProgress?.invoke(1, 0, eff, cleanName)
                        ServerTransferStats(true, 1, 0, eff)
                    }
                } catch (t: Throwable) {
                    if (isCopyChunkUnsupportedError(t) || SmbPipelinedTransferIo.isStepDownError(t)) {
                        runCatching { if (!isDir && dstLease.share.fileExists(dstRel)) dstLease.share.rm(dstRel) }
                        return@withSmbTransferSlot ServerTransferResult.UNSUPPORTED
                    }
                    throw t
                }

                if (unlinkSourceAfterVerify) {
                    if (isDir) {
                        deleteDirectoryRecursive(srcLease.share, srcRel, recursive = true)
                    } else {
                        srcLease.share.rm(srcRel)
                    }
                    sourceClient.thumbPackCache.invalidateFolder(
                        sourceClient.mountId,
                        ExplorerPathUtils.parentPath(normSrc, "/") ?: "/"
                    )
                }
                targetClient.thumbPackCache.invalidateFolder(targetClient.mountId, normDstParent)
                val node = buildNodeFallback(
                    targetClient.mountId, dstVirtualPath, cleanName, isDir,
                    if (isDir) 0L else copyStats.logicalBytesProcessed
                )
                ServerTransferResult(node = node, stats = copyStats)
            } finally {
                if (dstLease !== srcLease) {
                    runCatching { dstLease.close() }
                }
                runCatching { srcLease.close() }
            }
        }
    }

    suspend fun deleteDirectoryRecursive(share: DiskShare, smbDirPath: String, recursive: Boolean) {
        val childFiles = ArrayList<String>()
        val childDirs = ArrayList<String>()
        share.openDirectory(
            smbDirPath,
            EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE)
        ).use { dir ->
            val iter = dir.iterator(FileIdBothDirectoryInformation::class.java, null)
            while (iter.hasNext()) {
                val child = iter.next() ?: continue
                val childName = SmbUriAndHostResolver.sanitizeNdrString(child.fileName)
                if (childName.isEmpty() || childName == "." || childName == "..") continue
                if (!recursive) {
                    throw IOException("Directory is not empty: $smbDirPath")
                }
                val childPath = "$smbDirPath\\$childName"
                val isDir = (child.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                if (isDir) childDirs += childPath else childFiles += childPath
            }
        }
        if (childFiles.size <= 1) {
            childFiles.forEach { share.rm(it) }
        } else {
            val deleteSemaphore = Semaphore(4)
            coroutineScope {
                childFiles.map { filePath ->
                    async(Dispatchers.IO) {
                        deleteSemaphore.withPermit { share.rm(filePath) }
                    }
                }.awaitAll()
            }
        }
        for (dirPath in childDirs) {
            deleteDirectoryRecursive(share, dirPath, true)
        }
        share.rmdir(smbDirPath, false)
    }

    fun openDiskEntryForRename(share: DiskShare, smbRelPath: String, isDir: Boolean): DiskEntry =
        if (isDir) {
            share.openDirectory(
                smbRelPath,
                EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
        } else {
            share.openFile(
                smbRelPath,
                EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
        }

    fun ensureParentDirectoriesExist(share: DiskShare, smbRelPath: String) {
        SmbServerMergeAndOverwriteOps.ensureParentDirectoriesExist(SmbjDiskShareRenameAdapter(share), smbRelPath)
    }

    internal fun isRenameUnsupportedCrossDeviceStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_NOT_SUPPORTED ||
            e.status == NtStatus.STATUS_NOT_SAME_DEVICE ||
            e.statusCode == 0xC00000BBL || /* STATUS_NOT_SUPPORTED */
            e.statusCode == 0xC00000D4L /* STATUS_NOT_SAME_DEVICE */

    internal fun isOverwriteCollisionOrDeniedStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_ACCESS_DENIED ||
            e.status == NtStatus.STATUS_OBJECT_NAME_COLLISION ||
            e.statusCode == 0xC0000022L ||
            e.statusCode == 0xC0000035L

    internal fun isFileIsADirectoryStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_FILE_IS_A_DIRECTORY ||
            e.statusCode == 0xC00000BAL

    internal fun isSharingViolationStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_SHARING_VIOLATION ||
            e.statusCode == 0xC0000043L

    fun isNotFoundStatus(status: NtStatus?): Boolean =
        status == NtStatus.STATUS_OBJECT_NAME_NOT_FOUND ||
            status == NtStatus.STATUS_OBJECT_PATH_NOT_FOUND ||
            status == NtStatus.STATUS_OBJECT_NAME_INVALID ||
            status == NtStatus.STATUS_NOT_FOUND

    fun isAccessDeniedStatus(e: SMBApiException): Boolean =
        e.status == NtStatus.STATUS_ACCESS_DENIED ||
            e.statusCode == 0xC00000A2L /* STATUS_MEDIA_WRITE_PROTECTED */ ||
            e.statusCode == 0xC0000022L /* STATUS_ACCESS_DENIED */

    fun hasAccessDeniedCause(t: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var cur: Throwable? = t
        while (cur != null && seen.add(cur)) {
            if (cur is SMBApiException && isAccessDeniedStatus(cur)) return true
            cur = cur.cause
        }
        return false
    }

    internal fun copyFileRemoteChunk(
        srcShare: DiskShare,
        srcRel: String,
        dstShare: DiskShare,
        dstRel: String,
        overwrite: Boolean
    ): Long {
        if (!overwrite && dstShare.fileExists(dstRel)) {
            throw IOException("Target already exists: ${dstRel.substringAfterLast('\\')}")
        }
        val disposition = if (overwrite) SMB2CreateDisposition.FILE_OVERWRITE_IF else SMB2CreateDisposition.FILE_CREATE
        var createdTarget = false
        try {
            return SmbStreamAndThumbIoOps.openSmbFileForRead(srcShare, srcRel).use { srcFile ->
                val srcSize = srcFile.fileInformation.standardInformation.endOfFile.coerceAtLeast(0L)
                dstShare.openFile(
                    dstRel,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    disposition,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { dstFile ->
                    createdTarget = true
                    if (srcSize > 0L) srcFile.remoteCopyTo(dstFile)
                    val dstSize = dstFile.fileInformation.standardInformation.endOfFile.coerceAtLeast(0L)
                    if (dstSize != srcSize) {
                        throw IOException("Server-side copy size mismatch: expected $srcSize, got $dstSize")
                    }
                    dstSize
                }
            }
        } catch (t: Throwable) {
            if (createdTarget && isCopyChunkUnsupportedError(t)) {
                runCatching { if (dstShare.fileExists(dstRel)) dstShare.rm(dstRel) }
            }
            throw t
        }
    }

    private class DirCopyAccumulator(
        var filesCopied: Int = 0,
        var bytesCopied: Long = 0L,
        var lastEmitMs: Long = SmbServerMergeAndOverwriteOps.defaultElapsedMs()
    )

    private fun copyDirectoryRemoteChunk(
        srcShare: DiskShare,
        srcRel: String,
        dstShare: DiskShare,
        dstRel: String,
        overwrite: Boolean,
        acc: DirCopyAccumulator,
        onProgress: ServerTransferProgressCallback?
    ) {
        if (!dstShare.folderExists(dstRel)) dstShare.mkdir(dstRel)
        srcShare.openDirectory(
            srcRel,
            EnumSet.of(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_DIRECTORY),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_DIRECTORY_FILE)
        ).use { dir ->
            val iter = dir.iterator(FileIdBothDirectoryInformation::class.java, null)
            while (iter.hasNext()) {
                val child = iter.next() ?: continue
                val childName = SmbUriAndHostResolver.sanitizeNdrString(child.fileName)
                if (childName.isEmpty() || childName == "." || childName == "..") continue
                val isDir = (child.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                val childSrc = if (srcRel.isEmpty()) childName else "$srcRel\\$childName"
                val childDst = if (dstRel.isEmpty()) childName else "$dstRel\\$childName"
                if (isDir) {
                    copyDirectoryRemoteChunk(srcShare, childSrc, dstShare, childDst, overwrite, acc, onProgress)
                } else {
                    val copied = copyFileRemoteChunk(srcShare, childSrc, dstShare, childDst, overwrite)
                    acc.filesCopied++
                    acc.bytesCopied += copied
                    val now = SmbServerMergeAndOverwriteOps.defaultElapsedMs()
                    if (onProgress != null && now - acc.lastEmitMs >= SmbServerMergeAndOverwriteOps.PROGRESS_THROTTLE_MS) {
                        acc.lastEmitMs = now
                        onProgress(acc.filesCopied, 1, acc.bytesCopied, childName)
                    }
                }
            }
        }
    }

    private fun isCopyChunkUnsupportedError(throwable: Throwable): Boolean {
        val seen = HashSet<Throwable>()
        var cur: Throwable? = throwable
        while (cur != null && seen.add(cur)) {
            if (cur is SMBApiException) {
                if (cur.status == NtStatus.STATUS_NOT_SUPPORTED ||
                    cur.status == NtStatus.STATUS_ACCESS_DENIED ||
                    cur.statusCode == 0xC00000BBL ||
                    cur.statusCode == 0xC0000010L ||
                    cur.statusCode == 0xC0000022L
                ) return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun buildNodeFallback(
        mountId: String,
        virtualPath: String,
        name: String,
        isDir: Boolean,
        sizeBytes: Long
    ): ExplorerNode = ExplorerNode(
        mountId = mountId,
        providerType = ExplorerProviderType.SMB,
        path = virtualPath,
        name = name,
        kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
        sizeBytes = sizeBytes.coerceAtLeast(0L),
        lastModifiedMs = System.currentTimeMillis(),
        mimeType = ExplorerPathUtils.guessMimeType(name, isDir),
        extension = ExplorerPathUtils.splitStemAndExtension(name, isDir).second,
        uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, mountId, virtualPath),
        isHidden = name.startsWith("."),
        isReadable = true,
        isWritable = true
    )
}
