package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileEndOfFileInformation
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * SMB thumbnail/pack bounded I/O, v2 random-access slice read + EOF append/truncate, and
 * chunked stream/random-access wrappers extracted from [SmbStorageClient].
 */
internal object SmbStreamAndThumbIoOps {

    private const val OPEN_READ_MAX_RETRIES = 5
    private const val OPEN_READ_BACKOFF_MS = 250L

    fun openSmbFileForRead(share: DiskShare, smbRelPath: String): SmbFile =
        openReadWithSharingRetry(smbRelPath) { path, accessMask, attributes, shareAccess, disposition, options ->
            share.openFile(path, accessMask, attributes, shareAccess, disposition, options)
        }

    internal fun <T> openReadWithSharingRetry(
        smbRelPath: String,
        backoffMs: Long = OPEN_READ_BACKOFF_MS,
        opener: (
            path: String,
            accessMask: Set<AccessMask>,
            attributes: Set<FileAttributes>,
            shareAccess: Set<SMB2ShareAccess>,
            disposition: SMB2CreateDisposition,
            createOptions: Set<SMB2CreateOptions>
        ) -> T
    ): T {
        val accessMask = EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES)
        val attributes = EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL)
        val createOptions = EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
        var lastError: Throwable? = null
        for (attempt in 0 until OPEN_READ_MAX_RETRIES) {
            try {
                return opener(
                    smbRelPath,
                    accessMask,
                    attributes,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    createOptions
                )
            } catch (e: SMBApiException) {
                lastError = e
                val isSharingRetryable = e.status == NtStatus.STATUS_SHARING_VIOLATION ||
                    e.status == NtStatus.STATUS_LOCK_NOT_GRANTED ||
                    e.statusCode == 0xC0000043L ||
                    e.statusCode == 0xC0000054L
                if (!isSharingRetryable || attempt >= OPEN_READ_MAX_RETRIES - 1) throw e
                try {
                    Thread.sleep(backoffMs.coerceAtLeast(1L))
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw e
                }
            }
        }
        throw (lastError ?: IOException("Failed to open SMB file for read: $smbRelPath"))
    }

    suspend fun getFileLengthOrNull(
        client: SmbStorageClient,
        virtualPath: String
    ): Long? = withContext(Dispatchers.IO) {
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        client.withShareLease(virtualPathForShare = normPath) { lease, spec, _ ->
            val rel = client.resolveShareRelativePathInternal(spec, normPath)
            val info = try {
                lease.share.getFileInformation(rel)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status) ||
                    SmbServerCopyMoveOps.isAccessDeniedStatus(e)
                ) return@withShareLease null
                throw e
            }
            info.standardInformation.endOfFile.coerceAtLeast(0L)
        }
    }

    /**
     * Range-reads up to [length] bytes starting at [offsetBytes] from a remote SMB file
     * (used by `.1337thumbs.pack` v2 footer/index loads and on-demand WebP slice reads).
     */
    suspend fun readRangeBytes(
        client: SmbStorageClient,
        virtualPath: String,
        offsetBytes: Long,
        length: Int,
        isThumbnailRead: Boolean = true
    ): ByteArray? = withContext(Dispatchers.IO) {
        if (offsetBytes < 0L || length <= 0) return@withContext null
        if (isThumbnailRead) SmbTransferActivity.awaitQuiet(client.mountId)
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        val lane = if (isThumbnailRead) SmbSessionLane.THUMBNAIL else SmbSessionLane.INTERACTIVE
        client.withShareLease(virtualPathForShare = normPath, lane = lane) { lease, spec, _ ->
            val rel = client.resolveShareRelativePathInternal(spec, normPath)
            if (isThumbnailRead) {
                client.thumbOpenFileCallCount.incrementAndGet()
                client.testEventListener?.invoke("thumbOpenFile", normPath)
            }
            val smbFile = try {
                openSmbFileForRead(lease.share, rel)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status) ||
                    SmbServerCopyMoveOps.isAccessDeniedStatus(e)
                ) return@withShareLease null
                throw e
            }
            if (isThumbnailRead) {
                client.openThumbHandleCount.incrementAndGet()
                client.registerOpenThumbHandle(normPath, smbFile)
            }
            try {
                val fileLen = smbFile.getFileInformation(FileAllInformation::class.java)
                    .standardInformation.endOfFile
                if (offsetBytes >= fileLen) return@withShareLease null
                val wantTotal = min(length.toLong(), fileLen - offsetBytes).toInt()
                val out = ByteArray(wantTotal)
                val step = min(SmbThumbnailPackManager.DEFAULT_CHUNK_SIZE_BYTES, lease.clampedReadBufferSize())
                var filled = 0
                while (filled < wantTotal) {
                    coroutineContext.ensureActive()
                    if (isThumbnailRead) SmbTransferActivity.awaitQuiet(client.mountId)
                    val want = min(step, wantTotal - filled)
                    val read = smbFile.read(out, offsetBytes + filled, filled, want)
                    if (read <= 0) break
                    filled += read
                }
                if (filled == out.size) out else out.copyOf(filled)
            } finally {
                if (isThumbnailRead) client.unregisterOpenThumbHandle(normPath, smbFile)
                runCatching { smbFile.close() }
                if (isThumbnailRead) {
                    client.openThumbHandleCount.decrementAndGet()
                    client.closedThumbHandleCount.incrementAndGet()
                }
            }
        }
    }

    /**
     * Opens or creates [virtualPath] with `GENERIC_READ | GENERIC_WRITE` (`FILE_OPEN_IF`), writes
     * [bytes] at [offsetBytes], and truncates EOF when shrinking (`offset + bytes.size < curLen`).
     */
    suspend fun writeAtOffsetAndTruncate(
        client: SmbStorageClient,
        virtualPath: String,
        offsetBytes: Long,
        bytes: ByteArray,
        truncateToEnd: Boolean = true,
        onAccessDenied: (() -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (offsetBytes < 0L) return@withContext false
        SmbTransferActivity.awaitQuiet(client.mountId)
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        client.withShareLease(virtualPathForShare = normPath, lane = SmbSessionLane.THUMBNAIL) { lease, spec, _ ->
            val rel = client.resolveShareRelativePathInternal(spec, normPath)
            val chunk = min(SmbThumbnailPackManager.DEFAULT_CHUNK_SIZE_BYTES, lease.clampedWriteBufferSize())
            try {
                SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, rel)
                lease.share.openFile(
                    rel,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { file ->
                    var written = 0
                    while (written < bytes.size) {
                        coroutineContext.ensureActive()
                        val want = min(chunk, bytes.size - written)
                        val w = file.write(bytes, offsetBytes + written, written, want).toInt()
                        if (w <= 0) throw IOException("SMB short write ($w)")
                        written += w
                    }
                    val targetEnd = offsetBytes + bytes.size.toLong()
                    if (truncateToEnd) {
                        val curLen = runCatching {
                            file.getFileInformation(FileAllInformation::class.java).standardInformation.endOfFile
                        }.getOrDefault(targetEnd)
                        if (targetEnd < curLen) {
                            file.setFileInformation(FileEndOfFileInformation(targetEnd))
                        }
                    }
                    file.flush()
                }
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (SmbServerCopyMoveOps.hasAccessDeniedCause(t)) {
                    onAccessDenied?.invoke()
                }
                false
            }
        }
    }

    suspend fun readBoundedBytesCancellable(
        client: SmbStorageClient,
        virtualPath: String,
        maxBytes: Int,
        chunkBytes: Int,
        onBeforeOpen: suspend () -> Unit,
        onChunkCheck: suspend () -> Unit,
        isThumbnailRead: Boolean
    ): ByteArray? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        onBeforeOpen()
        if (isThumbnailRead) SmbTransferActivity.awaitQuiet(client.mountId)
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        val lane = if (isThumbnailRead) SmbSessionLane.THUMBNAIL else SmbSessionLane.INTERACTIVE
        client.withShareLease(virtualPathForShare = normPath, lane = lane) { lease, spec, _ ->
            coroutineContext.ensureActive()
            onBeforeOpen()
            val smbRelPath = client.resolveShareRelativePathInternal(spec, normPath)
            if (isThumbnailRead) {
                client.thumbOpenFileCallCount.incrementAndGet()
                client.testEventListener?.invoke("thumbOpenFile", normPath)
            }
            val smbFile = try {
                openSmbFileForRead(lease.share, smbRelPath)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status) ||
                    SmbServerCopyMoveOps.isAccessDeniedStatus(e)
                ) return@withShareLease null
                throw e
            }
            if (isThumbnailRead) {
                client.openThumbHandleCount.incrementAndGet()
                client.registerOpenThumbHandle(normPath, smbFile)
            }
            try {
                val len = smbFile.fileInformation.standardInformation.endOfFile
                if (len <= 0L || len > maxBytes.toLong()) return@withShareLease null
                val out = ByteArray(len.toInt())
                val step = min(chunkBytes.coerceAtLeast(16 * 1024), lease.clampedReadBufferSize())
                var offset = 0
                while (offset < out.size) {
                    coroutineContext.ensureActive()
                    onChunkCheck()
                    val want = min(step, out.size - offset)
                    val read = smbFile.read(out, offset.toLong(), offset, want)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == out.size) out else out.copyOf(offset)
            } finally {
                if (isThumbnailRead) client.unregisterOpenThumbHandle(normPath, smbFile)
                runCatching { smbFile.close() }
                if (isThumbnailRead) {
                    client.openThumbHandleCount.decrementAndGet()
                    client.closedThumbHandleCount.incrementAndGet()
                }
            }
        }
    }

    suspend fun <T> withThumbnailSmbFile(
        client: SmbStorageClient,
        virtualPath: String,
        onBeforeOpen: suspend () -> Unit,
        block: suspend (smbFile: SmbFile, fileLength: Long, maxReadStepBytes: Int) -> T
    ): T? = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        onBeforeOpen()
        SmbTransferActivity.awaitQuiet(client.mountId)
        val normPath = client.canonicalVirtualPathInternal(virtualPath)
        client.withShareLease(virtualPathForShare = normPath, lane = SmbSessionLane.THUMBNAIL) { lease, spec, _ ->
            coroutineContext.ensureActive()
            onBeforeOpen()
            val smbRelPath = client.resolveShareRelativePathInternal(spec, normPath)
            client.thumbOpenFileCallCount.incrementAndGet()
            client.testEventListener?.invoke("thumbOpenFile", normPath)
            val smbFile = try {
                openSmbFileForRead(lease.share, smbRelPath)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status) ||
                    SmbServerCopyMoveOps.isAccessDeniedStatus(e)
                ) return@withShareLease null
                throw e
            }
            client.openThumbHandleCount.incrementAndGet()
            client.registerOpenThumbHandle(normPath, smbFile)
            try {
                val len = smbFile.fileInformation.standardInformation.endOfFile
                if (len <= 0L) return@withShareLease null
                val maxReadStep = lease.clampedReadBufferSize()
                block(smbFile, len, maxReadStep)
            } finally {
                client.unregisterOpenThumbHandle(normPath, smbFile)
                runCatching { smbFile.close() }
                client.openThumbHandleCount.decrementAndGet()
                client.closedThumbHandleCount.incrementAndGet()
            }
        }
    }

    suspend fun writeThumbPackAtomic(
        client: SmbStorageClient,
        folderVirtualPath: String,
        packBytes: ByteArray,
        onBeforeCommitCheck: suspend () -> Unit,
        onAccessDenied: (() -> Unit)?
    ): Boolean = withContext(Dispatchers.IO) {
        SmbTransferActivity.awaitQuiet(client.mountId)
        val normFolder = client.canonicalVirtualPathInternal(folderVirtualPath)
        val targetVirtual = ExplorerPathUtils.joinPath(normFolder, SmbThumbnailPackCache.PACK_FILE_NAME)
        val tmpVirtual = ExplorerPathUtils.joinPath(normFolder, "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp")
        client.withShareLease(virtualPathForShare = targetVirtual, lane = SmbSessionLane.THUMBNAIL) { lease, spec, _ ->
            val targetRel = client.resolveShareRelativePathInternal(spec, targetVirtual)
            val tmpRel = client.resolveShareRelativePathInternal(spec, tmpVirtual)
            val chunk = min(SmbThumbnailPackManager.DEFAULT_CHUNK_SIZE_BYTES, lease.clampedWriteBufferSize())
            var wroteTmp = false
            try {
                SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, targetRel)
                client.testEventListener?.invoke("writeThumbPackTmpStart", tmpVirtual)
                lease.share.openFile(
                    tmpRel,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { tmpFile ->
                    wroteTmp = true
                    var offset = 0
                    while (offset < packBytes.size) {
                        coroutineContext.ensureActive()
                        onBeforeCommitCheck()
                        val toWrite = min(chunk, packBytes.size - offset)
                        val w = tmpFile.write(packBytes, offset.toLong(), offset, toWrite).toInt()
                        if (w <= 0) throw IOException("SMB short write ($w)")
                        offset += w
                    }
                    tmpFile.flush()
                }
                coroutineContext.ensureActive()
                onBeforeCommitCheck()
                lease.share.openFile(
                    tmpRel,
                    EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { entry ->
                    entry.rename(targetRel, true)
                }
                true
            } catch (ce: CancellationException) {
                if (wroteTmp) {
                    withContext(NonCancellable) {
                        runCatching { if (lease.share.fileExists(tmpRel)) lease.share.rm(tmpRel) }
                    }
                }
                throw ce
            } catch (t: Throwable) {
                if (wroteTmp) {
                    runCatching { if (lease.share.fileExists(tmpRel)) lease.share.rm(tmpRel) }
                }
                if (SmbServerCopyMoveOps.hasAccessDeniedCause(t)) {
                    onAccessDenied?.invoke()
                }
                false
            }
        }
    }

    suspend fun readSmallShareFile(
        client: SmbStorageClient,
        virtualPath: String,
        maxBytes: Int
    ): ByteArray? = withContext(Dispatchers.IO) {
        SmbTransferActivity.awaitQuiet(client.mountId)
        client.withShareLease(
            virtualPathForShare = client.canonicalVirtualPathInternal(virtualPath),
            lane = SmbSessionLane.THUMBNAIL
        ) { lease, spec, _ ->
            val smbRelPath = client.resolveShareRelativePathInternal(spec, client.canonicalVirtualPathInternal(virtualPath))
            val smbFile = try {
                openSmbFileForRead(lease.share, smbRelPath)
            } catch (e: SMBApiException) {
                if (SmbServerCopyMoveOps.isNotFoundStatus(e.status) ||
                    SmbServerCopyMoveOps.isAccessDeniedStatus(e)
                ) return@withShareLease null
                throw e
            }
            smbFile.use { file ->
                val len = file.fileInformation.standardInformation.endOfFile
                if (len <= 0L || len > maxBytes.toLong()) return@withShareLease null
                val out = ByteArray(len.toInt())
                val chunk = lease.clampedReadBufferSize()
                var offset = 0
                while (offset < out.size) {
                    val want = min(chunk, out.size - offset)
                    val read = file.read(out, offset.toLong(), offset, want)
                    if (read <= 0) break
                    offset += read
                }
                if (offset == out.size) out else out.copyOf(offset)
            }
        }
    }

    suspend fun writeSmallShareFile(
        client: SmbStorageClient,
        virtualPath: String,
        bytes: ByteArray
    ): Boolean = withContext(Dispatchers.IO) {
        SmbTransferActivity.awaitQuiet(client.mountId)
        client.withShareLease(
            virtualPathForShare = virtualPath,
            lane = SmbSessionLane.THUMBNAIL
        ) { lease, spec, _ ->
            val normPath = client.canonicalVirtualPathInternal(virtualPath)
            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val targetRelPath = client.resolveShareRelativePathInternal(spec, normPath)
            val tempRelPath = client.resolveShareRelativePathInternal(
                spec,
                ExplorerPathUtils.joinPath(parentVirtual, "suite1337_pack_${UUID.randomUUID().toString().take(8)}.tmp")
            )
            val chunk = lease.clampedWriteBufferSize()
            try {
                SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, targetRelPath)
                lease.share.openFile(
                    tempRelPath,
                    EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { tmpFile ->
                    var offset = 0
                    while (offset < bytes.size) {
                        val toWrite = min(chunk, bytes.size - offset)
                        val w = tmpFile.write(bytes, offset.toLong(), offset, toWrite).toInt()
                        if (w <= 0) throw IOException("SMB short write ($w)")
                        offset += w
                    }
                    tmpFile.flush()
                }
                lease.share.openFile(
                    tempRelPath,
                    EnumSet.of(AccessMask.DELETE, AccessMask.FILE_READ_ATTRIBUTES),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { entry ->
                    entry.rename(targetRelPath, true)
                }
                true
            } catch (_: Throwable) {
                runCatching { if (lease.share.fileExists(tempRelPath)) lease.share.rm(tempRelPath) }
                false
            }
        }
    }

    internal class SmbChunkedOutputStream(
        private val smbFile: SmbFile,
        private val lease: SmbSessionPool.ShareLease,
        private val permit: java.io.Closeable,
        initialOffsetBytes: Long,
        private val maxChunkSizeBytes: Int,
        private val onClosedBytes: (Long) -> Unit
    ) : OutputStream() {
        private var offset: Long = initialOffsetBytes
        private var warmupRemainingBytes: Int = SmbPipelinedTransferIo.WARMUP_BYTES
        private var stepDown: Boolean = false
        private val bytesWrittenTotal = AtomicLong(0L)
        private val closed = AtomicBoolean(false)

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            if (closed.get()) throw IOException("SMB output stream closed")
            var cursor = off
            var remaining = len
            while (remaining > 0) {
                val cap = if (warmupRemainingBytes > 0 || stepDown) {
                    min(maxChunkSizeBytes, SmbPipelinedTransferIo.CREDIT_UNIT_BYTES)
                } else {
                    maxChunkSizeBytes
                }
                var curWant = min(remaining, cap)
                var written = 0
                var attempt = 0
                while (true) {
                    try {
                        written = smbFile.write(b, offset, cursor, curWant).toInt()
                        break
                    } catch (t: Throwable) {
                        if (!SmbPipelinedTransferIo.isStepDownError(t) ||
                            attempt >= SmbPipelinedTransferIo.STEP_DOWN_MAX_RETRIES
                        ) {
                            throw IOException("SMB write failed at offset $offset", t)
                        }
                        stepDown = true
                        curWant = min(curWant, SmbPipelinedTransferIo.CREDIT_UNIT_BYTES)
                        try {
                            Thread.sleep(SmbPipelinedTransferIo.stepDownBackoffMs(attempt))
                        } catch (ie: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw IOException("SMB write interrupted during credit backoff at $offset", ie)
                        }
                        attempt++
                    }
                }
                if (written <= 0) throw IOException("SMB write returned $written bytes")
                offset += written
                cursor += written
                remaining -= written
                if (warmupRemainingBytes > 0) {
                    warmupRemainingBytes = (warmupRemainingBytes - written).coerceAtLeast(0)
                }
                bytesWrittenTotal.addAndGet(written.toLong())
            }
        }

        override fun flush() {
            if (!closed.get()) {
                runCatching { smbFile.flush() }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            val writtenBytes = bytesWrittenTotal.get()
            runCatching { smbFile.flush() }
            runCatching { smbFile.close() }
            runCatching { lease.close() }
            runCatching { permit.close() }
            if (writtenBytes > 0L) onClosedBytes(writtenBytes)
        }
    }

    internal class SmbExplorerRandomAccess(
        private val smbFile: SmbFile,
        private val lease: SmbSessionPool.ShareLease,
        private val permit: java.io.Closeable,
        override val length: Long,
        private val maxReadChunkBytes: Int
    ) : ExplorerRandomAccess {
        private var position: Long = 0L
        private val closed = AtomicBoolean(false)

        override fun seek(position: Long) {
            require(position >= 0L) { "Negative seek position $position" }
            this.position = position.coerceAtMost(length)
        }

        override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
            if (byteCount == 0) return 0
            if (closed.get()) throw IOException("RandomAccess closed")
            if (position >= length) return -1
            val maxReadable = (length - position).coerceAtMost(maxReadChunkBytes.toLong()).toInt()
            val want = min(byteCount, maxReadable)
            if (want <= 0) return -1
            val read = smbFile.read(buffer, position, offset, want)
            if (read <= 0) return -1
            position += read
            return read
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { smbFile.close() }
            runCatching { lease.close() }
            runCatching { permit.close() }
        }
    }

    suspend fun uploadAtomicFromStream(
        client: SmbStorageClient, targetParentVirtualPath: String, fileName: String, input: InputStream,
        totalBytesHint: Long, overwriteExisting: Boolean, isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): Pair<ExplorerNode, String?> = withContext(Dispatchers.IO) {
        val cleanName = ExplorerPathUtils.validateSingleName(fileName)
        val targetVirtualPath = ExplorerPathUtils.joinPath(targetParentVirtualPath, cleanName)
        val (rootSpec, _, _) = client.resolveSpecAndTier()
        client.withShareLease(TransferDirection.UPLOAD, totalBytesHint.coerceAtLeast(0L), virtualPathForShare = targetVirtualPath) { lease, _, _ ->
            val targetRelPath = client.resolveShareRelativePathInternal(rootSpec, targetVirtualPath)
            if (!overwriteExisting && lease.share.fileExists(targetRelPath)) {
                throw IOException("Remote SMB file already exists: $targetVirtualPath")
            }
            SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, targetRelPath)
            val tempRelPath = client.resolveShareRelativePathInternal(
                rootSpec,
                ExplorerPathUtils.joinPath(targetParentVirtualPath, "$cleanName.${UUID.randomUUID().toString().take(8)}.1337part")
            )
            var written = 0L
            try {
                lease.share.openFile(
                    tempRelPath, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OVERWRITE_IF, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                ).use { tmpFile ->
                    written = SmbPipelinedTransferIo.uploadPipelined(
                        SmbjAsyncFileOps(tmpFile), input, totalBytesHint, lease.clampedWriteBufferSize(), isCancelled = isCancelled, onProgress = onProgress
                    )
                    tmpFile.rename(targetRelPath, overwriteExisting)
                }
            } catch (renameErr: Throwable) {
                val tempExists = runCatching { lease.share.fileExists(tempRelPath) }.getOrDefault(false)
                if (tempExists && renameErr !is CancellationException) {
                    val renamed = runCatching {
                        SmbServerCopyMoveOps.executeDiskEntryRename(
                            adapter = SmbServerCopyMoveOps.SmbjDiskShareRenameAdapter(lease.share),
                            srcBackslashPath = tempRelPath,
                            dstBackslashPath = targetRelPath,
                            overwrite = overwriteExisting,
                            knownIsDirectory = false
                        )
                        true
                    }.getOrDefault(false)
                    if (!renamed) {
                        withContext(NonCancellable) { runCatching { lease.share.rm(tempRelPath) } }
                        throw renameErr
                    }
                } else {
                    withContext(NonCancellable) { runCatching { if (lease.share.fileExists(tempRelPath)) lease.share.rm(tempRelPath) } }
                    throw renameErr
                }
            }
            if (written > 0L) client.quotaMonitorInternal.recordTransferCompleted(RemoteServiceId.SMB, uploadedBytes = written)
            client.thumbPackCacheInternal.invalidateFolder(client.mountId, targetParentVirtualPath)
            val node = client.stat(targetVirtualPath) ?: ExplorerNode(
                mountId = client.mountId, providerType = ExplorerProviderType.SMB, path = targetVirtualPath, name = cleanName,
                kind = ExplorerNodeKind.FILE, sizeBytes = written, lastModifiedMs = System.currentTimeMillis(),
                mimeType = ExplorerPathUtils.guessMimeType(cleanName, false),
                extension = ExplorerPathUtils.splitStemAndExtension(cleanName, false).second,
                uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, client.mountId, targetVirtualPath), isHidden = cleanName.startsWith(".")
            )
            val tierLabel = if (client.endpointResolverInternal.getSnapshot(RemoteServiceId.SMB).state == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) "Tier 1" else "Tier 2"
            node to "$tierLabel • ${lease.dialect.name}"
        }
    }

    suspend fun getStorageQuota(client: SmbStorageClient, forceRefresh: Boolean): ExplorerStorageQuota? = withContext(Dispatchers.IO) {
        try {
            val (rootSpec, _, _) = client.resolveSpecAndTier()
            if (rootSpec.isWholeServerRoot) return@withContext null
            val cacheKey = "${client.mountId}::${rootSpec.shareName.lowercase(Locale.ROOT)}"
            if (!forceRefresh) {
                client.quotaCacheInternal[cacheKey]?.let { (cachedAtMs, cachedQuota) ->
                    if (client.clockMsInternal() - cachedAtMs in 0L until SmbStorageClient.QUOTA_CACHE_TTL_MS) return@withContext cachedQuota
                }
            }
            client.withShareLease { lease, spec, _ ->
                val shareInfo = runCatching { lease.share.shareInformation }.getOrNull() ?: return@withShareLease null
                val total = shareInfo.totalSpace.coerceAtLeast(0L)
                val avail = shareInfo.callerFreeSpace.coerceAtLeast(0L).let { if (total > 0L) min(it, total) else it }
                val used = (total - avail).coerceAtLeast(0L)
                runCatching {
                    client.quotaMonitorInternal.updateRemoteQuotaCache(
                        RemoteServiceId.SMB, total.takeIf { it > 0L }?.let { used }, total.takeIf { it > 0L }, avail,
                        "SMB ${lease.dialect.name} • ${spec.shareName}"
                    )
                }.onFailure { if (it is CancellationException) throw it }
                ExplorerStorageQuota(total, used, avail).also { client.quotaCacheInternal[cacheKey] = client.clockMsInternal() to it }
            }
        } catch (ce: CancellationException) { throw ce } catch (_: Throwable) { null }
    }

    fun isClosedOrTransportScanError(t: Throwable, lease: SmbSessionPool.ShareLease? = null): Boolean {
        if (lease != null && !runCatching { lease.isConnected() }.getOrDefault(false)) return true
        val rootChain = generateSequence(t) { cur ->
            (cur as? java.lang.reflect.InvocationTargetException)?.targetException ?: cur.cause?.takeIf { it !== cur }
        }
        return rootChain.any { err ->
            if (isRecoverableTransportError(err, null)) return@any true
            if (err is com.hierynomus.smbj.common.SMBRuntimeException) {
                val msg = err.message.orEmpty()
                msg.contains("already been closed", true) ||
                    msg.contains("closed", true) ||
                    msg.contains("disconnected", true)
            } else false
        }
    }

    fun isRecoverableTransportError(t: Throwable, lease: SmbSessionPool.ShareLease? = null): Boolean {
        if (LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(t)) return false
        if (lease != null && !runCatching { lease.isConnected() }.getOrDefault(false)) return true
        if (t is SMBApiException) {
            return t.status == NtStatus.STATUS_NETWORK_NAME_DELETED ||
                t.status == NtStatus.STATUS_USER_SESSION_DELETED ||
                t.status == NtStatus.STATUS_CONNECTION_DISCONNECTED ||
                t.status == NtStatus.STATUS_CONNECTION_RESET ||
                t.status == NtStatus.STATUS_NETWORK_SESSION_EXPIRED ||
                t.status == NtStatus.STATUS_FILE_CLOSED ||
                t.statusCode == 0xC0000008L
        }
        if (t is com.hierynomus.smbj.common.SMBRuntimeException) {
            val msg = t.message.orEmpty()
            if (msg.contains("already been closed", true) || msg.contains("closed", true)) return true
        }
        if (t is com.hierynomus.protocol.transport.TransportException ||
            t is java.net.SocketException || t is java.net.SocketTimeoutException ||
            t is java.net.ConnectException || t is java.net.NoRouteToHostException ||
            t is java.util.concurrent.TimeoutException || t is java.io.EOFException
        ) return true
        if (t is IOException) {
            val msg = t.message.orEmpty()
            if (msg.contains("STATUS_NETWORK_NAME_DELETED", true) || msg.contains("STATUS_USER_SESSION_DELETED", true) ||
                msg.contains("Connection reset", true) || msg.contains("Broken pipe", true) || msg.contains("closed", true)
            ) return true
        }
        return t.cause?.let { isRecoverableTransportError(it, null) } == true
    }
}
