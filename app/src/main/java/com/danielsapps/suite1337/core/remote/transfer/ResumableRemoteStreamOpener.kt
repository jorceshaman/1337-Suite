package com.danielsapps.suite1337.core.remote.transfer

import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorContentCrypto
import com.danielsapps.suite1337.core.explorer.crypto.CryptomatorExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.protocols.SftpStorageClient
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ResumableRemoteStreamOpener {
    private const val COPY_BUFFER_BYTES = 128 * 1024

    suspend fun downloadSmbResumable(
        backend: SmbResumableShareBackend,
        ledger: ResumableTransferLedger,
        transferId: String,
        sourceVirtualPath: String,
        sink: ResumableLocalPartSink,
        finalFileName: String,
        isMoveDeleteSource: Boolean,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val remoteStat = backend.statRemote(sourceVirtualPath)
            ?: throw IOException("Remote SMB file not found: $sourceVirtualPath")
        val existing = ledger.getById(transferId)
        val sameRemote = existing != null && ResumableTransferLedger.validatorsMatch(
            expectedModifiedMs = existing.validatorModifiedMs,
            expectedEtag = existing.validatorEtag,
            actualModifiedMs = remoteStat.lastModifiedMs,
            actualEtag = remoteStat.etag
        ) && (existing.totalBytes <= 0L || existing.totalBytes == remoteStat.sizeBytes)

        // resumeOffset = min(confirmedBytes, partFile.length()); every byte beyond it is unconfirmed and
        // is explicitly truncated away before new chunks are written at their exact offsets.
        val resumeOffset = if (sameRemote) {
            ResumableTransferLedger.computeSafeResumeOffset(existing!!.confirmedBytes, sink.currentLength)
        } else {
            0L
        }
        val restarted = !sameRemote && (existing?.confirmedBytes ?: 0L) > 0L
        if (sink.currentLength != resumeOffset) sink.truncate(resumeOffset)
        sink.seek(resumeOffset)
        onAttemptStartOffset(resumeOffset)
        ledger.recordContiguousProgress(
            transferId = transferId,
            confirmedBytes = resumeOffset,
            totalBytes = remoteStat.sizeBytes,
            partUriOrToken = sink.partUriOrPath,
            validatorModifiedMs = remoteStat.lastModifiedMs,
            validatorEtag = remoteStat.etag,
            force = true
        )

        var confirmed = resumeOffset
        try {
            var writtenBytes = 0L
            if (resumeOffset < remoteStat.sizeBytes) {
                writtenBytes = backend.downloadRangeToSink(
                    virtualPath = sourceVirtualPath,
                    startOffsetBytes = resumeOffset,
                    totalBytes = remoteStat.sizeBytes,
                    sink = sink,
                    isCancelled = isCancelled,
                    onProgress = { absBytes, total ->
                        confirmed = absBytes
                        ledger.recordContiguousProgress(
                            transferId = transferId,
                            confirmedBytes = confirmed,
                            totalBytes = total,
                            partUriOrToken = sink.partUriOrPath,
                            validatorModifiedMs = remoteStat.lastModifiedMs,
                            validatorEtag = remoteStat.etag
                        )
                        onProgress(confirmed, total)
                    }
                )
            }
            // Never rename a short / over-long part file: assert the byte count BEFORE commit.
            if (remoteStat.sizeBytes > 0L && (confirmed != remoteStat.sizeBytes ||
                    sink.currentLength != remoteStat.sizeBytes)
            ) {
                val actualLen = sink.currentLength
                sink.delete()
                throw TransferIntegrityException(
                    "Byte size mismatch: confirmed $confirmed / on-disk $actualLen of ${remoteStat.sizeBytes} bytes",
                    TransferIntegrityException.Kind.SIZE_MISMATCH
                )
            }
            val finalPath = sink.commitAtomic(finalFileName, remoteStat.sizeBytes)
            ledger.markCompleted(transferId, remoteStat.sizeBytes, destToken = finalPath)
            if (isMoveDeleteSource) {
                runCatching { backend.deleteRemote(sourceVirtualPath) }
            }
            ResumableStreamOutcome(finalPath, remoteStat.sizeBytes, resumeOffset, restarted)
        } catch (ce: CancellationException) {
            sink.sync()
            sink.close()
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId = transferId,
                confirmedBytes = confirmed,
                totalBytes = remoteStat.sizeBytes,
                partUriOrToken = sink.partUriOrPath,
                validatorModifiedMs = remoteStat.lastModifiedMs,
                validatorEtag = remoteStat.etag,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            throw ce
        } catch (t: Throwable) {
            persistInterruptedDownload(
                sink, ledger, transferId, confirmed, remoteStat.sizeBytes,
                remoteStat.lastModifiedMs, remoteStat.etag, t, stage = "downloadSmb"
            )
            throw t
        }
    }

    suspend fun uploadSmbResumable(
        backend: SmbResumableShareBackend,
        ledger: ResumableTransferLedger,
        transferId: String,
        targetParentVirtualPath: String,
        fileName: String,
        localTotalBytes: Long,
        localLastModifiedMs: Long,
        overwriteExisting: Boolean,
        openLocalInputAtOffset: suspend (Long) -> InputStream,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val partName = ResumableTransferLedger.hiddenPartFileName(fileName)
        val partVirtual = ExplorerPathUtils.joinPath(targetParentVirtualPath, partName)
        val targetVirtual = ExplorerPathUtils.joinPath(targetParentVirtualPath, fileName)
        val existing = ledger.getById(transferId)
        val localUnchanged = existing != null &&
            existing.validatorModifiedMs == localLastModifiedMs &&
            (existing.totalBytes <= 0L || existing.totalBytes == localTotalBytes)
        val remotePartLen = backend.statRemote(partVirtual)?.sizeBytes ?: 0L
        val resumeOffset = if (localUnchanged && existing != null && remotePartLen >= existing.confirmedBytes) {
            existing.confirmedBytes.coerceIn(0L, localTotalBytes)
        } else {
            0L
        }
        val restarted = !localUnchanged && (existing?.confirmedBytes ?: 0L) > 0L
        onAttemptStartOffset(resumeOffset)
        ledger.recordContiguousProgress(
            transferId = transferId,
            confirmedBytes = resumeOffset,
            totalBytes = localTotalBytes,
            partUriOrToken = partVirtual,
            validatorModifiedMs = localLastModifiedMs,
            force = true
        )

        var confirmed = resumeOffset
        try {
            if (resumeOffset < localTotalBytes) {
                openLocalInputAtOffset(resumeOffset).use { input ->
                    backend.uploadRangeFromInput(
                        partVirtualPath = partVirtual,
                        targetVirtualPath = targetVirtual,
                        startOffsetBytes = resumeOffset,
                        totalBytes = localTotalBytes,
                        overwriteExisting = overwriteExisting,
                        input = input,
                        isCancelled = isCancelled,
                        onProgress = { absBytes, total ->
                            confirmed = absBytes
                            ledger.recordContiguousProgress(
                                transferId = transferId,
                                confirmedBytes = confirmed,
                                totalBytes = total,
                                partUriOrToken = partVirtual,
                                validatorModifiedMs = localLastModifiedMs
                            )
                            onProgress(confirmed, total)
                        }
                    )
                }
            }
            backend.renameRemotePart(partVirtual, targetVirtual, overwriteExisting)
            ledger.markCompleted(transferId, localTotalBytes, destToken = targetVirtual)
            ResumableStreamOutcome(targetVirtual, localTotalBytes, resumeOffset, restarted)
        } catch (ce: CancellationException) {
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId = transferId,
                confirmedBytes = confirmed,
                totalBytes = localTotalBytes,
                partUriOrToken = partVirtual,
                validatorModifiedMs = localLastModifiedMs,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            throw ce
        } catch (t: Throwable) {
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId = transferId,
                confirmedBytes = confirmed,
                totalBytes = localTotalBytes,
                partUriOrToken = partVirtual,
                validatorModifiedMs = localLastModifiedMs,
                newState = ResumableTransferState.DELAYED,
                delayReason = TransferDelayReason.CONNECTION_LOST_RETRYING,
                lastError = TransferIntegrity.describeForLedger(t, "uploadSmb")
            )
            throw t
        }
    }

    suspend fun downloadSftpResumable(
        sftpClient: SftpStorageClient,
        ledger: ResumableTransferLedger,
        transferId: String,
        sourceVirtualPath: String,
        sink: ResumableLocalPartSink,
        finalFileName: String,
        isMoveDeleteSource: Boolean,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val node = sftpClient.stat(sourceVirtualPath)
            ?: throw IOException("Remote SFTP file not found: $sourceVirtualPath")
        val existing = ledger.getById(transferId)
        val sameRemote = existing != null &&
            ResumableTransferLedger.validatorsMatch(existing.validatorModifiedMs, existing.validatorEtag, node.lastModifiedMs, node.etag) &&
            (existing.totalBytes <= 0L || existing.totalBytes == node.sizeBytes)
        val resumeOffset = if (sameRemote) ResumableTransferLedger.computeSafeResumeOffset(existing!!.confirmedBytes, sink.currentLength) else 0L
        val restarted = !sameRemote && (existing?.confirmedBytes ?: 0L) > 0L
        if (resumeOffset == 0L && sink.currentLength > 0L) sink.truncate(0L)
        if (resumeOffset > 0L && sink.currentLength > resumeOffset) sink.truncate(resumeOffset)
        sink.seek(resumeOffset)
        onAttemptStartOffset(resumeOffset)

        var confirmed = resumeOffset
        try {
            if (resumeOffset < node.sizeBytes) {
                sftpClient.openInputStream(sourceVirtualPath, offsetBytes = resumeOffset).use { input ->
                    confirmed = copyStreamToSinkWithCheckpoints(
                        input = input,
                        sink = sink,
                        ledger = ledger,
                        transferId = transferId,
                        startOffset = resumeOffset,
                        totalBytes = node.sizeBytes,
                        validatorModifiedMs = node.lastModifiedMs,
                        validatorEtag = node.etag,
                        isCancelled = isCancelled,
                        onConfirmedUpdated = { confirmed = it },
                        onProgress = onProgress
                    )
                }
            }
            val finalPath = sink.commitAtomic(finalFileName, node.sizeBytes)
            ledger.markCompleted(transferId, node.sizeBytes, destToken = finalPath)
            if (isMoveDeleteSource) runCatching { sftpClient.delete(sourceVirtualPath, recursive = false) }
            ResumableStreamOutcome(finalPath, node.sizeBytes, resumeOffset, restarted)
        } catch (t: Throwable) {
            persistInterruptedDownload(sink, ledger, transferId, confirmed, node.sizeBytes, node.lastModifiedMs, node.etag, t)
            throw t
        }
    }

    suspend fun uploadSftpResumable(
        sftpClient: SftpStorageClient,
        ledger: ResumableTransferLedger,
        transferId: String,
        targetParentVirtualPath: String,
        fileName: String,
        localTotalBytes: Long,
        localLastModifiedMs: Long,
        overwriteExisting: Boolean,
        openLocalInputAtOffset: suspend (Long) -> InputStream,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val partVirtual = ExplorerPathUtils.joinPath(targetParentVirtualPath, ResumableTransferLedger.hiddenPartFileName(fileName))
        val targetVirtual = ExplorerPathUtils.joinPath(targetParentVirtualPath, fileName)
        val existing = ledger.getById(transferId)
        val localUnchanged = existing != null &&
            existing.validatorModifiedMs == localLastModifiedMs &&
            (existing.totalBytes <= 0L || existing.totalBytes == localTotalBytes)
        val remotePartLen = sftpClient.stat(partVirtual)?.sizeBytes ?: 0L
        val resumeOffset = if (localUnchanged && existing != null && remotePartLen >= existing.confirmedBytes) {
            existing.confirmedBytes.coerceIn(0L, localTotalBytes)
        } else {
            0L
        }
        val restarted = !localUnchanged && (existing?.confirmedBytes ?: 0L) > 0L
        onAttemptStartOffset(resumeOffset)

        var confirmed = resumeOffset
        try {
            if (resumeOffset < localTotalBytes) {
                openLocalInputAtOffset(resumeOffset).use { input ->
                    sftpClient.openOutputStreamAtOffset(partVirtual, resumeOffset).use { out ->
                        val buf = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            if (isCancelled()) throw CancellationException("SFTP upload paused")
                            val n = input.read(buf)
                            if (n < 0) break
                            if (n == 0) continue
                            out.write(buf, 0, n)
                            confirmed += n
                            ledger.recordContiguousProgress(
                                transferId = transferId,
                                confirmedBytes = confirmed,
                                totalBytes = localTotalBytes,
                                partUriOrToken = partVirtual,
                                validatorModifiedMs = localLastModifiedMs
                            )
                            onProgress(confirmed, localTotalBytes)
                        }
                        out.flush()
                    }
                }
            }
            sftpClient.renameWithOverwrite(partVirtual, targetVirtual, overwriteExisting)
            ledger.markCompleted(transferId, localTotalBytes, destToken = targetVirtual)
            ResumableStreamOutcome(targetVirtual, localTotalBytes, resumeOffset, restarted)
        } catch (ce: CancellationException) {
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId, confirmed, localTotalBytes, partVirtual, localLastModifiedMs,
                newState = ResumableTransferState.PAUSED_USER,
                delayReason = TransferDelayReason.PAUSED_BY_USER
            )
            throw ce
        } catch (t: Throwable) {
            ledger.flushCheckpointOnStopOrDisconnect(
                transferId, confirmed, localTotalBytes, partVirtual, localLastModifiedMs,
                newState = ResumableTransferState.DELAYED,
                delayReason = TransferDelayReason.CONNECTION_LOST_RETRYING,
                lastError = TransferIntegrity.describeForLedger(t, "uploadSftp")
            )
            throw t
        }
    }

    suspend fun downloadFtpsResumable(
        opener: FtpsRestartOpener,
        ledger: ResumableTransferLedger,
        transferId: String,
        sourceVirtualPath: String,
        sink: ResumableLocalPartSink,
        finalFileName: String,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val stat = opener.statRemote(sourceVirtualPath)
        val existing = ledger.getById(transferId)
        val sameRemote = existing != null && (stat == null || ResumableTransferLedger.validatorsMatch(
            existing.validatorModifiedMs, existing.validatorEtag, stat.lastModifiedMs, stat.etag
        ))
        var resumeOffset = if (sameRemote && existing != null) {
            ResumableTransferLedger.computeSafeResumeOffset(existing.confirmedBytes, sink.currentLength)
        } else {
            0L
        }
        var restarted = !sameRemote && (existing?.confirmedBytes ?: 0L) > 0L
        var opened = opener.openRetrieve(sourceVirtualPath, resumeOffset)
        if (resumeOffset > 0L && opened.restartReplyCode != 350) {
            opened.close()
            resumeOffset = 0L
            restarted = true
            sink.truncate(0L)
            opened = opener.openRetrieve(sourceVirtualPath, 0L)
        }
        val totalBytes = stat?.sizeBytes?.takeIf { it > 0L } ?: opened.totalBytes.coerceAtLeast(0L)
        if (resumeOffset == 0L && sink.currentLength > 0L) sink.truncate(0L)
        sink.seek(resumeOffset)
        onAttemptStartOffset(resumeOffset)
        var confirmed = resumeOffset
        try {
            opened.use { stream ->
                confirmed = copyStreamToSinkWithCheckpoints(
                    input = stream.input,
                    sink = sink,
                    ledger = ledger,
                    transferId = transferId,
                    startOffset = resumeOffset,
                    totalBytes = totalBytes,
                    validatorModifiedMs = stat?.lastModifiedMs ?: 0L,
                    validatorEtag = stat?.etag,
                    isCancelled = isCancelled,
                    onConfirmedUpdated = { confirmed = it },
                    onProgress = onProgress
                )
            }
            val finalPath = sink.commitAtomic(finalFileName, totalBytes.coerceAtLeast(0L))
            ledger.markCompleted(transferId, confirmed.coerceAtLeast(totalBytes), destToken = finalPath)
            ResumableStreamOutcome(finalPath, confirmed.coerceAtLeast(totalBytes), resumeOffset, restarted)
        } catch (t: Throwable) {
            persistInterruptedDownload(sink, ledger, transferId, confirmed, totalBytes, stat?.lastModifiedMs ?: 0L, stat?.etag, t)
            throw t
        }
    }

    suspend fun downloadHttpRangeResumable(
        transport: HttpRangeTransport,
        url: String,
        baseHeaders: Map<String, String> = emptyMap(),
        ledger: ResumableTransferLedger,
        transferId: String,
        sink: ResumableLocalPartSink,
        finalFileName: String,
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val existing = ledger.getById(transferId)
        var resumeOffset = existing?.let {
            ResumableTransferLedger.computeSafeResumeOffset(it.confirmedBytes, sink.currentLength)
        } ?: 0L
        val headers = LinkedHashMap(baseHeaders)
        if (resumeOffset > 0L) {
            headers["Range"] = "bytes=$resumeOffset-"
            val ifRangeVal = existing?.validatorEtag?.takeIf { it.isNotBlank() }
                ?: existing?.validatorModifiedMs?.takeIf { it > 0L }?.let { formatHttpDate(it) }
            if (!ifRangeVal.isNullOrBlank()) headers["If-Range"] = ifRangeVal
        }
        var restarted = false
        var response = transport.open(url, headers)
        if (response.statusCode == 401 || response.statusCode == 403) {
            val code = response.statusCode
            response.close()
            throw RemoteAuthRejectedException(code, "Authentication rejected (HTTP $code)")
        }
        if (response.statusCode == 429 || response.statusCode == 503) {
            val retryMs = parseRetryAfterMs(response.retryAfterHeader)
            val code = response.statusCode
            response.close()
            throw HttpRateLimitedException(code, retryMs, "Server rate limited (HTTP $code)")
        }
        if (response.statusCode == 416 && resumeOffset > 0L) {
            val totalFrom416 = parseContentRangeTotal(response.contentRangeHeader)
            response.close()
            if (totalFrom416 != null && totalFrom416 == resumeOffset) {
                val finalPath = sink.commitAtomic(finalFileName)
                ledger.markCompleted(transferId, totalFrom416, destToken = finalPath)
                return@withContext ResumableStreamOutcome(finalPath, totalFrom416, resumeOffset, restartedFromZero = false)
            }
            resumeOffset = 0L
            restarted = true
            sink.truncate(0L)
            response = transport.open(url, baseHeaders)
        } else if (resumeOffset > 0L && response.statusCode == 200) {
            resumeOffset = 0L
            restarted = true
            sink.truncate(0L)
        } else if (resumeOffset > 0L && response.statusCode == 206) {
            val parsed = parseContentRangeStartAndTotal(response.contentRangeHeader)
            if (parsed == null || parsed.first != resumeOffset) {
                response.close()
                resumeOffset = 0L
                restarted = true
                sink.truncate(0L)
                response = transport.open(url, baseHeaders)
            }
        }
        if (response.statusCode !in 200..299) {
            val code = response.statusCode
            response.close()
            throw IOException("HTTP download failed with status $code")
        }
        val contentRangeParsed = parseContentRangeStartAndTotal(response.contentRangeHeader)
        val totalBytes = contentRangeParsed?.second
            ?: if (response.contentLength >= 0L) resumeOffset + response.contentLength else existing?.totalBytes ?: 0L
        val etag = response.etag ?: existing?.validatorEtag
        val modMs = parseHttpDateMs(response.lastModifiedHeader) ?: existing?.validatorModifiedMs ?: 0L

        if (resumeOffset == 0L && sink.currentLength > 0L) sink.truncate(0L)
        sink.seek(resumeOffset)
        onAttemptStartOffset(resumeOffset)
        ledger.recordContiguousProgress(transferId, resumeOffset, totalBytes, sink.partUriOrPath, modMs, etag, force = true)
        var confirmed = resumeOffset
        try {
            response.use { resp ->
                confirmed = copyStreamToSinkWithCheckpoints(
                    input = resp.body,
                    sink = sink,
                    ledger = ledger,
                    transferId = transferId,
                    startOffset = resumeOffset,
                    totalBytes = totalBytes,
                    validatorModifiedMs = modMs,
                    validatorEtag = etag,
                    isCancelled = isCancelled,
                    onConfirmedUpdated = { confirmed = it },
                    onProgress = onProgress
                )
            }
            val finalPath = sink.commitAtomic(finalFileName)
            val resolvedTotal = maxOf(totalBytes, confirmed)
            ledger.markCompleted(transferId, resolvedTotal, destToken = finalPath)
            ResumableStreamOutcome(finalPath, resolvedTotal, resumeOffset, restarted)
        } catch (t: Throwable) {
            persistInterruptedDownload(sink, ledger, transferId, confirmed, totalBytes, modMs, etag, t)
            throw t
        }
    }

    suspend fun downloadCryptomatorResumable(
        vaultFs: CryptomatorExplorerFileSystem,
        virtualPath: String,
        ledger: ResumableTransferLedger,
        transferId: String,
        sink: ResumableLocalPartSink,
        finalFileName: String,
        openCiphertextAtOffset: suspend (physicalPath: String, ciphertextOffsetBytes: Long) -> InputStream = { path, off ->
            val raf = vaultFs.backingFs.openRandomAccess(path)
            raf.seek(off)
            object : InputStream() {
                override fun read(): Int {
                    val b = ByteArray(1)
                    return if (read(b, 0, 1) <= 0) -1 else b[0].toInt() and 0xFF
                }
                override fun read(b: ByteArray, offArr: Int, len: Int): Int = raf.read(b, offArr, len)
                override fun close() = raf.close()
            }
        },
        isCancelled: () -> Boolean,
        onAttemptStartOffset: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ResumableStreamOutcome = withContext(Dispatchers.IO) {
        val backing = vaultFs.resolveEncryptedFileBacking(virtualPath)
        val existing = ledger.getById(transferId)
        val sameRemote = existing != null &&
            ResumableTransferLedger.validatorsMatch(existing.validatorModifiedMs, existing.validatorEtag, backing.lastModifiedMs, null) &&
            (existing.totalBytes <= 0L || existing.totalBytes == backing.cleartextSizeBytes)
        val rawResume = if (sameRemote) ResumableTransferLedger.computeSafeResumeOffset(existing!!.confirmedBytes, sink.currentLength) else 0L
        val chunkIndex = rawResume / CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE.toLong()
        val alignedResume = chunkIndex * CryptomatorContentCrypto.CLEARTEXT_CHUNK_SIZE.toLong()
        val restarted = !sameRemote && (existing?.confirmedBytes ?: 0L) > 0L

        if (sink.currentLength != alignedResume) {
            if (alignedResume == 0L || sink.currentLength > alignedResume) sink.truncate(alignedResume)
        }
        sink.seek(alignedResume)
        onAttemptStartOffset(alignedResume)
        ledger.recordContiguousProgress(
            transferId, alignedResume, backing.cleartextSizeBytes, sink.partUriOrPath, backing.lastModifiedMs, null, force = true
        )

        var confirmed = alignedResume
        try {
            val headerBytes = ByteArray(CryptomatorContentCrypto.HEADER_SIZE)
            val headerRead = openCiphertextAtOffset(backing.physicalPath, 0L).use { hIn ->
                CryptomatorContentCrypto.readFully(hIn, headerBytes)
            }
            if (headerRead != CryptomatorContentCrypto.HEADER_SIZE) {
                throw IOException("Cryptomator file header truncated ($headerRead bytes)")
            }
            vaultFs.decryptHeaderBytes(headerBytes).use { header ->
                val cipherOffset = CryptomatorContentCrypto.HEADER_SIZE.toLong() +
                    chunkIndex * CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE.toLong()
                var currentChunk = chunkIndex
                val encBuf = ByteArray(CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE)
                openCiphertextAtOffset(backing.physicalPath, cipherOffset).use { cIn ->
                    while (true) {
                        if (isCancelled()) throw CancellationException("Cryptomator download paused")
                        val n = CryptomatorContentCrypto.readFully(cIn, encBuf)
                        if (n <= 0) break
                        val clearChunk = CryptomatorContentCrypto.decryptChunk(header, currentChunk, encBuf, n)
                        sink.write(clearChunk, 0, clearChunk.size)
                        confirmed += clearChunk.size
                        currentChunk++
                        ledger.recordContiguousProgress(
                            transferId = transferId,
                            confirmedBytes = confirmed,
                            totalBytes = backing.cleartextSizeBytes,
                            partUriOrToken = sink.partUriOrPath,
                            validatorModifiedMs = backing.lastModifiedMs
                        )
                        onProgress(confirmed, backing.cleartextSizeBytes)
                        if (n < CryptomatorContentCrypto.ENCRYPTED_CHUNK_SIZE) break
                    }
                }
            }
            val finalPath = sink.commitAtomic(finalFileName)
            ledger.markCompleted(transferId, backing.cleartextSizeBytes, destToken = finalPath)
            ResumableStreamOutcome(finalPath, backing.cleartextSizeBytes, alignedResume, restarted)
        } catch (t: Throwable) {
            persistInterruptedDownload(sink, ledger, transferId, confirmed, backing.cleartextSizeBytes, backing.lastModifiedMs, null, t)
            throw t
        }
    }

    private suspend fun copyStreamToSinkWithCheckpoints(
        input: InputStream,
        sink: ResumableLocalPartSink,
        ledger: ResumableTransferLedger,
        transferId: String,
        startOffset: Long,
        totalBytes: Long,
        validatorModifiedMs: Long,
        validatorEtag: String?,
        isCancelled: () -> Boolean,
        onConfirmedUpdated: (Long) -> Unit = {},
        onProgress: suspend (confirmedBytes: Long, totalBytes: Long) -> Unit
    ): Long {
        val buf = ByteArray(COPY_BUFFER_BYTES)
        var confirmed = startOffset
        while (true) {
            if (isCancelled()) throw CancellationException("Transfer paused")
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            sink.write(buf, 0, n)
            confirmed += n
            onConfirmedUpdated(confirmed)
            ledger.recordContiguousProgress(
                transferId = transferId,
                confirmedBytes = confirmed,
                totalBytes = totalBytes,
                partUriOrToken = sink.partUriOrPath,
                validatorModifiedMs = validatorModifiedMs,
                validatorEtag = validatorEtag
            )
            onProgress(confirmed, totalBytes)
        }
        return confirmed
    }

    private suspend fun persistInterruptedDownload(
        sink: ResumableLocalPartSink,
        ledger: ResumableTransferLedger,
        transferId: String,
        confirmed: Long,
        totalBytes: Long,
        validatorModifiedMs: Long,
        validatorEtag: String?,
        error: Throwable,
        stage: String = "download"
    ) {
        sink.sync()
        sink.close()
        val state = if (error is CancellationException) ResumableTransferState.PAUSED_USER else ResumableTransferState.DELAYED
        val reason = when (error) {
            is CancellationException -> TransferDelayReason.PAUSED_BY_USER
            is RemoteAuthRejectedException -> TransferDelayReason.AUTH_OR_LOCKOUT_GUARD
            is HttpRateLimitedException -> TransferDelayReason.SERVER_RATE_LIMITED
            else -> TransferDelayReason.CONNECTION_LOST_RETRYING
        }
        val nextRetry = if (error is HttpRateLimitedException) System.currentTimeMillis() + error.retryAfterMs else 0L
        ledger.flushCheckpointOnStopOrDisconnect(
            transferId = transferId,
            // A rejected (deleted) part file restarts from byte 0 on the next attempt.
            confirmedBytes = if (error is TransferIntegrityException) 0L else confirmed,
            totalBytes = totalBytes,
            partUriOrToken = sink.partUriOrPath,
            validatorModifiedMs = validatorModifiedMs,
            validatorEtag = validatorEtag,
            newState = state,
            delayReason = reason,
            lastError = TransferIntegrity.describeForLedger(error, stage),
            nextRetryAtMs = nextRetry
        )
    }

    fun parseContentRangeStartAndTotal(header: String?): Pair<Long, Long?>? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).find(header.trim())
            ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        return start to total
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE).find(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    private fun parseRetryAfterMs(header: String?): Long {
        val raw = header?.trim().orEmpty()
        raw.toLongOrNull()?.let { return (it.coerceIn(1L, 3600L)) * 1000L }
        val ms = parseHttpDateMs(raw) ?: return 30_000L
        return (ms - System.currentTimeMillis()).coerceIn(1_000L, 3_600_000L)
    }

    private fun formatHttpDate(epochMs: Long): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneOffset.UTC))

    private fun parseHttpDateMs(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        return runCatching {
            ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
