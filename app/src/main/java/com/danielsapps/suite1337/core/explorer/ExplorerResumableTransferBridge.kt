package com.danielsapps.suite1337.core.explorer

import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.remote.nextcloud.NextcloudCapabilitiesDecorator
import com.danielsapps.suite1337.core.remote.protocols.ProtocolExplorerFileSystem
import com.danielsapps.suite1337.core.remote.protocols.SftpStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.transfer.FileChannelPartSink
import com.danielsapps.suite1337.core.remote.transfer.ResumableRemoteStreamOpener
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferEntity
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Routes single-file Explorer remote<->local transfers through `.1337part` / chunked resume
 * engines while keeping multi-file batch orchestration in [ExplorerTransferQueueManager].
 */
internal object ExplorerResumableTransferBridge {

    suspend fun tryResumableSingleFileTransfer(
        sourceFs: ExplorerFileSystem,
        sourceNode: ExplorerNode,
        targetFs: ExplorerFileSystem,
        targetDirPath: String,
        targetName: String,
        isMove: Boolean,
        overwrite: Boolean,
        registry: UnifiedTransferRegistry,
        trackedEntity: ResumableTransferEntity,
        isCancelled: () -> Boolean,
        notificationController: TransferProgressNotificationController? = null,
        notificationSessionId: String? = null,
        onProgress: suspend (copiedBytes: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        if (sourceNode.isDirectory) return@withContext null

        val isDownloadToLocal = targetFs is LocalDirectFileSystem && !sourceFs.providerType.isLocal
        val isUploadFromLocal = sourceFs is LocalDirectFileSystem && !targetFs.providerType.isLocal
        if (!isDownloadToLocal && !isUploadFromLocal) return@withContext null

        val ledger = registry.ledger
        val transferId = trackedEntity.transferId

        if (isDownloadToLocal) {
            val localTargetFs = targetFs as LocalDirectFileSystem
            val localDir = localTargetFs.resolvePhysicalFile(targetDirPath)
            val partFile = File(localDir, ResumableTransferLedger.hiddenPartFileName(targetName))
            val sink = FileChannelPartSink(partFile, localDir)
            val cleanupKey = partFile.absolutePath
            if (notificationController != null && !notificationSessionId.isNullOrBlank()) {
                notificationController.registerTempCleanup(notificationSessionId, cleanupKey) {
                    runCatching { partFile.delete() }
                }
            }
            val outcome = try {
                when {
                    sourceFs is SmbExplorerFileSystem -> ResumableRemoteStreamOpener.downloadSmbResumable(
                        backend = sourceFs.createResumableShareBackend(),
                        ledger = ledger,
                        transferId = transferId,
                        sourceVirtualPath = sourceNode.path,
                        sink = sink,
                        finalFileName = targetName,
                        isMoveDeleteSource = isMove,
                        isCancelled = isCancelled,
                        onProgress = { abs, total ->
                            registry.updateLiveProgress(transferId, abs, total, state = ResumableTransferState.ACTIVE)
                            onProgress(abs, total)
                        }
                    )
                    sourceFs is ProtocolExplorerFileSystem && sourceFs.client is SftpStorageClient ->
                        ResumableRemoteStreamOpener.downloadSftpResumable(
                            sftpClient = sourceFs.client,
                            ledger = ledger,
                            transferId = transferId,
                            sourceVirtualPath = sourceNode.path,
                            sink = sink,
                            finalFileName = targetName,
                            isMoveDeleteSource = isMove,
                            isCancelled = isCancelled,
                            onProgress = { abs, total ->
                                registry.updateLiveProgress(transferId, abs, total, state = ResumableTransferState.ACTIVE)
                                onProgress(abs, total)
                            }
                        )
                    sourceFs is CryptomatorExplorerFileSystem ->
                        ResumableRemoteStreamOpener.downloadCryptomatorResumable(
                            vaultFs = sourceFs,
                            virtualPath = sourceNode.path,
                            ledger = ledger,
                            transferId = transferId,
                            sink = sink,
                            finalFileName = targetName,
                            isCancelled = isCancelled,
                            onProgress = { abs, total ->
                                registry.updateLiveProgress(transferId, abs, total, state = ResumableTransferState.ACTIVE)
                                onProgress(abs, total)
                            }
                        )
                    sourceFs is ProtocolExplorerFileSystem -> downloadGenericProtocolWithPart(
                        sourceFs = sourceFs,
                        sourceNode = sourceNode,
                        sink = sink,
                        finalFileName = targetName,
                        isMove = isMove,
                        registry = registry,
                        trackedEntity = trackedEntity,
                        isCancelled = isCancelled,
                        onProgress = onProgress
                    )
                    else -> {
                        sink.close()
                        return@withContext null
                    }
                }
            } finally {
                if (notificationController != null && !notificationSessionId.isNullOrBlank()) {
                    notificationController.unregisterTempCleanup(notificationSessionId, cleanupKey)
                }
            }
            val finalVirtual = ExplorerPathUtils.joinPath(targetDirPath, targetName)
            return@withContext targetFs.stat(finalVirtual) ?: targetFs.stat(outcome.finalOutputPathOrUri)
        }

        // LocalDirectFileSystem -> Remote upload
        val localSourceFs = sourceFs as LocalDirectFileSystem
        val localFile = localSourceFs.resolvePhysicalFile(sourceNode.path)
        if (!localFile.isFile) throw IOException("Local source file missing: ${sourceNode.path}")
        val totalBytes = localFile.length().coerceAtLeast(0L)
        val localMtime = localFile.lastModified().coerceAtLeast(0L)
        val openAtOffset: suspend (Long) -> FileInputStream = { offset ->
            FileInputStream(localFile).also { fis ->
                if (offset > 0L) fis.channel.position(offset)
            }
        }

        when {
            targetFs is SmbExplorerFileSystem -> {
                ResumableRemoteStreamOpener.uploadSmbResumable(
                    backend = targetFs.createResumableShareBackend(),
                    ledger = ledger,
                    transferId = transferId,
                    targetParentVirtualPath = targetDirPath,
                    fileName = targetName,
                    localTotalBytes = totalBytes,
                    localLastModifiedMs = localMtime,
                    overwriteExisting = overwrite,
                    openLocalInputAtOffset = openAtOffset,
                    isCancelled = isCancelled,
                    onProgress = { abs, total ->
                        registry.updateLiveProgress(transferId, abs, total, state = ResumableTransferState.ACTIVE)
                        onProgress(abs, total)
                    }
                )
                if (isMove) runCatching { sourceFs.delete(sourceNode.path, recursive = false) }
                targetFs.stat(ExplorerPathUtils.joinPath(targetDirPath, targetName))
            }
            targetFs is ProtocolExplorerFileSystem && targetFs.client is SftpStorageClient -> {
                ResumableRemoteStreamOpener.uploadSftpResumable(
                    sftpClient = targetFs.client,
                    ledger = ledger,
                    transferId = transferId,
                    targetParentVirtualPath = targetDirPath,
                    fileName = targetName,
                    localTotalBytes = totalBytes,
                    localLastModifiedMs = localMtime,
                    overwriteExisting = overwrite,
                    openLocalInputAtOffset = openAtOffset,
                    isCancelled = isCancelled,
                    onProgress = { abs, total ->
                        registry.updateLiveProgress(transferId, abs, total, state = ResumableTransferState.ACTIVE)
                        onProgress(abs, total)
                    }
                )
                if (isMove) runCatching { sourceFs.delete(sourceNode.path, recursive = false) }
                targetFs.stat(ExplorerPathUtils.joinPath(targetDirPath, targetName))
            }
            targetFs is ProtocolExplorerFileSystem && targetFs.client is NextcloudCapabilitiesDecorator -> {
                val existingUuid = ledger.getById(transferId)?.partUriOrToken
                val outcome = openAtOffset(0L).use { input ->
                    targetFs.client.uploadFromStreamWithMetadata(
                        targetParentVirtualPath = targetDirPath,
                        fileName = targetName,
                        mimeType = sourceNode.mimeType.ifBlank { "application/octet-stream" },
                        totalBytesHint = totalBytes,
                        overwriteExisting = overwrite,
                        input = input,
                        isCancelled = isCancelled,
                        onProgress = { written, total ->
                            registry.updateLiveProgress(transferId, written, total, state = ResumableTransferState.ACTIVE)
                            onProgress(written, total)
                        },
                        lastModifiedMs = localMtime,
                        resumableSessionUri = existingUuid,
                        onSessionCheckpoint = { written, uuid, _ ->
                            ledger.recordContiguousProgress(
                                transferId = transferId,
                                confirmedBytes = written,
                                totalBytes = totalBytes,
                                partUriOrToken = uuid,
                                validatorModifiedMs = localMtime,
                                force = true
                            )
                        }
                    )
                }
                ledger.markCompleted(transferId, outcome.bytesUploaded, destToken = outcome.node.uriString)
                if (isMove) runCatching { sourceFs.delete(sourceNode.path, recursive = false) }
                outcome.node
            }
            else -> null
        }
    }

    private suspend fun downloadGenericProtocolWithPart(
        sourceFs: ProtocolExplorerFileSystem,
        sourceNode: ExplorerNode,
        sink: FileChannelPartSink,
        finalFileName: String,
        isMove: Boolean,
        registry: UnifiedTransferRegistry,
        trackedEntity: ResumableTransferEntity,
        isCancelled: () -> Boolean,
        onProgress: suspend (Long, Long) -> Unit
    ): com.danielsapps.suite1337.core.remote.transfer.ResumableStreamOutcome {
        val ledger = registry.ledger
        val transferId = trackedEntity.transferId
        val remoteStat = sourceFs.stat(sourceNode.path) ?: sourceNode
        val existing = ledger.getById(transferId)
        val sameRemote = existing != null &&
            ResumableTransferLedger.validatorsMatch(existing.validatorModifiedMs, existing.validatorEtag, remoteStat.lastModifiedMs, remoteStat.etag) &&
            (existing.totalBytes <= 0L || existing.totalBytes == remoteStat.sizeBytes)
        val resumeOffset = if (sameRemote) {
            ResumableTransferLedger.computeSafeResumeOffset(existing!!.confirmedBytes, sink.currentLength)
        } else 0L
        val restarted = !sameRemote && (existing?.confirmedBytes ?: 0L) > 0L
        if (resumeOffset == 0L && sink.currentLength > 0L) sink.truncate(0L)
        if (resumeOffset > 0L && sink.currentLength > resumeOffset) sink.truncate(resumeOffset)
        sink.seek(resumeOffset)
        var confirmed = resumeOffset
        try {
            if (resumeOffset < remoteStat.sizeBytes || remoteStat.sizeBytes <= 0L) {
                sourceFs.client.openInputStream(sourceNode.path, offsetBytes = resumeOffset).use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        if (isCancelled()) throw CancellationException("Transfer paused")
                        val n = input.read(buf)
                        if (isCancelled()) throw CancellationException("Transfer paused")
                        if (n < 0) break
                        if (n == 0) continue
                        sink.write(buf, 0, n)
                        confirmed += n
                        registry.updateLiveProgress(transferId, confirmed, remoteStat.sizeBytes, attemptStartOffsetBytes = resumeOffset, state = ResumableTransferState.ACTIVE)
                        ledger.recordContiguousProgress(transferId, confirmed, remoteStat.sizeBytes, sink.partUriOrPath, remoteStat.lastModifiedMs, remoteStat.etag)
                        onProgress(confirmed, remoteStat.sizeBytes)
                    }
                }
            }
            val finalPath = sink.commitAtomic(finalFileName)
            val resolvedBytes = maxOf(remoteStat.sizeBytes, confirmed)
            ledger.markCompleted(transferId, resolvedBytes, destToken = finalPath)
            if (isMove) runCatching { sourceFs.delete(sourceNode.path, recursive = false) }
            return com.danielsapps.suite1337.core.remote.transfer.ResumableStreamOutcome(finalPath, resolvedBytes, resumeOffset, restarted)
        } catch (ce: CancellationException) {
            sink.sync()
            sink.close()
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId, confirmed, remoteStat.sizeBytes, sink.partUriOrPath,
                remoteStat.lastModifiedMs, remoteStat.etag,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            throw ce
        } catch (t: Throwable) {
            sink.sync()
            sink.close()
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId, confirmed, remoteStat.sizeBytes, sink.partUriOrPath,
                remoteStat.lastModifiedMs, remoteStat.etag,
                newState = ResumableTransferState.DELAYED,
                delayReason = when {
                    UnifiedTransferRegistry.isLocalNetworkPermissionError(t) ->
                        TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED
                    UnifiedTransferRegistry.isAuthRejectionError(t) ->
                        TransferDelayReason.AUTH_OR_LOCKOUT_GUARD
                    else -> TransferDelayReason.CONNECTION_LOST_RETRYING
                },
                lastError = com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
                    .describeForLedger(t, "download")
            )
            throw t
        }
    }
}
