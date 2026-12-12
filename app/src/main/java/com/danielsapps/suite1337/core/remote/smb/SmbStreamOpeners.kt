package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.share.File as SmbFile
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Long-lived SMB stream handles (`openInputStream` / `openOutputStream` / random access) extracted
 * from [SmbStorageClient]. File-byte streams ride the dedicated [SmbSessionLane.TRANSFER] pooled
 * session behind a **suspending** transfer slot ([acquireSmbStreamPermit], re-entrant through
 * [SmbTransferSlotHeldToken]); viewer random access rides [SmbSessionLane.INTERACTIVE] with no slot.
 */
internal object SmbStreamOpeners {

    private enum class Kind { INPUT, OUTPUT, RANDOM_ACCESS }

    suspend fun openInputStream(client: SmbStorageClient, virtualPath: String, offsetBytes: Long): InputStream =
        withContext(Dispatchers.IO) {
            require(offsetBytes >= 0L) { "Negative offset $offsetBytes" }
            val cleanVirtual = client.canonicalVirtualPathInternal(virtualPath)
            val permit = client.transferPolicyInternal.acquireSmbStreamPermit(client.mountId, TransferDirection.DOWNLOAD)
            openWithRetry(client, cleanVirtual, permit, Kind.INPUT, "Failed to open SMB input stream.") { lease, smbRel, _ ->
                val smbFile = SmbStreamAndThumbIoOps.openSmbFileForRead(lease.share, smbRel)
                try {
                    val totalLength = smbFile.getFileInformation(FileAllInformation::class.java)
                        .standardInformation.endOfFile.coerceAtLeast(0L)
                    val closedResources = AtomicBoolean(false)
                    val closeAction: () -> Unit = {
                        if (closedResources.compareAndSet(false, true)) {
                            runCatching { smbFile.close() }; runCatching { lease.close() }; runCatching { permit.close() }
                        }
                    }
                    Opened(
                        stream = SmbPipelinedReadAheadInputStream(
                            ops = SmbjAsyncFileOps(smbFile), totalLengthBytes = totalLength,
                            initialOffsetBytes = offsetBytes.coerceAtMost(totalLength),
                            maxChunkSizeBytes = lease.clampedReadBufferSize(),
                            onCloseResources = closeAction,
                            onClosedBytes = { dl ->
                                if (dl > 0L) runBlocking(Dispatchers.IO) {
                                    client.quotaMonitorInternal.recordTransferCompleted(RemoteServiceId.SMB, downloadedBytes = dl)
                                }
                            }
                        ),
                        file = smbFile
                    )
                } catch (t: Throwable) {
                    runCatching { smbFile.close() }
                    throw t
                }
            } as InputStream
        }

    suspend fun openOutputStream(client: SmbStorageClient, virtualPath: String, append: Boolean): OutputStream =
        withContext(Dispatchers.IO) {
            val cleanVirtual = client.canonicalVirtualPathInternal(virtualPath)
            val permit = client.transferPolicyInternal.acquireSmbStreamPermit(client.mountId, TransferDirection.UPLOAD)
            openWithRetry(client, cleanVirtual, permit, Kind.OUTPUT, "Failed to open SMB output stream.") { lease, smbRel, _ ->
                SmbServerCopyMoveOps.ensureParentDirectoriesExist(lease.share, smbRel)
                val smbFile = lease.share.openFile(
                    smbRel, EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE),
                    EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL), SMB2ShareAccess.ALL,
                    if (append) SMB2CreateDisposition.FILE_OPEN_IF else SMB2CreateDisposition.FILE_OVERWRITE_IF,
                    EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)
                )
                try {
                    val startOffset = if (append) {
                        runCatching { smbFile.fileInformation.standardInformation.endOfFile }.getOrDefault(0L)
                    } else 0L
                    Opened(
                        stream = SmbStreamAndThumbIoOps.SmbChunkedOutputStream(
                            smbFile, lease, permit, startOffset.coerceAtLeast(0L), lease.clampedWriteBufferSize()
                        ) { up ->
                            if (up > 0L) runBlocking(Dispatchers.IO) {
                                client.quotaMonitorInternal.recordTransferCompleted(RemoteServiceId.SMB, uploadedBytes = up)
                            }
                        },
                        file = smbFile
                    )
                } catch (t: Throwable) {
                    runCatching { smbFile.close() }
                    throw t
                }
            } as OutputStream
        }

    suspend fun openExplorerRandomAccess(client: SmbStorageClient, virtualPath: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val cleanVirtual = client.canonicalVirtualPathInternal(virtualPath)
            val permit = SmbStreamPermitNoOp
            openWithRetry(client, cleanVirtual, permit, Kind.RANDOM_ACCESS, "Failed to open SMB random access handle.") { lease, smbRel, _ ->
                val smbFile = SmbStreamAndThumbIoOps.openSmbFileForRead(lease.share, smbRel)
                try {
                    val totalLength = smbFile.fileInformation.standardInformation.endOfFile.coerceAtLeast(0L)
                    Opened(
                        stream = SmbStreamAndThumbIoOps.SmbExplorerRandomAccess(
                            smbFile, lease, permit, totalLength, lease.clampedReadBufferSize()
                        ),
                        file = smbFile
                    )
                } catch (t: Throwable) {
                    runCatching { smbFile.close() }
                    throw t
                }
            } as ExplorerRandomAccess
        }

    suspend fun openRemoteRandomAccessSource(client: SmbStorageClient, virtualPath: String): RemoteRandomAccessSource =
        withContext(Dispatchers.IO) {
            val node = client.stat(virtualPath) ?: throw IOException("SMB streaming target not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot stream SMB directory: $virtualPath")
            object : RemoteRandomAccessSource {
                override val totalLengthBytes: Long = node.sizeBytes.coerceAtLeast(0L)
                override fun openStreamAt(offsetBytes: Long): InputStream =
                    runBlocking(Dispatchers.IO) { client.openInputStream(virtualPath, offsetBytes) }
                override fun close() = Unit
            }
        }

    private class Opened(val stream: Any, @Suppress("unused") val file: SmbFile)

    private object SmbStreamPermitNoOp : Closeable {
        override fun close() = Unit
    }

    /** Shared 2-attempt open loop: DFS referral retry, then evict + re-resolve on dead transport. */
    private suspend fun openWithRetry(
        client: SmbStorageClient,
        cleanVirtual: String,
        permit: Closeable,
        kind: Kind,
        failureMessage: String,
        open: suspend (SmbSessionPool.ShareLease, String, SmbEndpointSpec) -> Opened
    ): Any {
        val lane = if (kind == Kind.RANDOM_ACCESS) SmbSessionLane.INTERACTIVE else SmbSessionLane.TRANSFER
        val pool = client.sessionPool
        for (attempt in 0..1) {
            var lease: SmbSessionPool.ShareLease? = null
            var specForEvict: SmbEndpointSpec? = null
            try {
                val (rootSpec, isLocalTier, cfg) = client.resolveSpecAndTier(forceRefresh = attempt > 0)
                val (spec, _) = client.resolveTargetSpecAndPathInternal(rootSpec, cleanVirtual)
                if (spec.isWholeServerRoot) {
                    throw IOException(
                        if (kind == Kind.OUTPUT) "Select an SMB share before creating files."
                        else "Select an SMB share before reading files."
                    )
                }
                specForEvict = spec
                lease = pool.acquire(spec, cfg, isLocalTier, pool.isDfsRequiredFor(spec), client.mountId, lane)
                val rel = client.resolveShareRelativePathInternal(rootSpec, cleanVirtual)
                return open(lease, rel, spec).stream
            } catch (t: Throwable) {
                val evictSpec = specForEvict
                if (attempt == 0 && t !is CancellationException && evictSpec != null &&
                    !pool.isDfsRequiredFor(evictSpec) && SmbClientConfigFactory.isDfsReferralRequiredError(t)
                ) {
                    pool.markDfsRequired(evictSpec); lease?.invalidate(); runCatching { lease?.close() }; continue
                }
                if (attempt == 0 && t !is CancellationException &&
                    SmbStreamAndThumbIoOps.isRecoverableTransportError(t, lease)
                ) {
                    lease?.invalidate(); runCatching { lease?.close() }
                    client.endpointResolverInternal.invalidateServer(client.mountId)
                    evictSpec?.let { pool.evictHostAsync(it.host, it.port) }
                    continue
                }
                runCatching { lease?.close() }; runCatching { permit.close() }
                throw UserFriendlyErrorMapper.attachStageIfAbsent(t, "openFile")
            }
        }
        runCatching { permit.close() }
        throw UserFriendlyErrorMapper.attachStageIfAbsent(IOException(failureMessage), "openFile")
    }
}
