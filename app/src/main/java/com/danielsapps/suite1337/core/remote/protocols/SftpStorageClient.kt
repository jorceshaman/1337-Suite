package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException

/**
 * Pooled SFTP storage client built on `com.hierynomus:sshj:0.50.0` + BouncyCastle 1.87.
 */
class SftpStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    override val mountId: String = DEFAULT_MOUNT_ID,
    private val configProvider: (suspend () -> RemoteServiceConfig?)? = null
) : RemoteProtocolStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.SFTP
    override val scheme: String = "sftp"
    override val providerType: ExplorerProviderType = ExplorerProviderType.SFTP
    override val defaultDisplayName: String = "SFTP Server"
    override val supportsServerTrash: Boolean = true

    private class PooledSshSession(
        val key: SftpPoolKey,
        val spec: SftpEndpointSpec,
        val client: SSHClient,
        val activeLeases: AtomicInteger = AtomicInteger(0)
    ) {
        @Volatile
        var lastUsedAtMs: Long = System.currentTimeMillis()
        @Volatile
        var invalidated: Boolean = false
        private val closed = AtomicBoolean(false)

        fun isHealthy(
            nowMs: Long = System.currentTimeMillis(),
            idleTtlMs: Long = DEFAULT_IDLE_TTL_MS
        ): Boolean {
            if (invalidated || closed.get()) return false
            if (activeLeases.get() == 0 && (nowMs - lastUsedAtMs) > idleTtlMs) return false
            return runCatching { client.isConnected && client.isAuthenticated }.getOrDefault(false)
        }

        fun closeQuietly() {
            if (!closed.compareAndSet(false, true)) return
            invalidated = true
            runCatching { client.disconnect() }
            runCatching { client.close() }
        }
    }

    private inner class SftpSessionLease(
        private val pooled: PooledSshSession,
        val endpoint: ResolvedRemoteEndpoint
    ) : java.io.Closeable {
        private val closed = AtomicBoolean(false)
        val spec: SftpEndpointSpec get() = pooled.spec
        val client: SSHClient get() = pooled.client

        fun invalidate() {
            pooled.invalidated = true
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            pooled.lastUsedAtMs = System.currentTimeMillis()
            val rem = pooled.activeLeases.decrementAndGet().coerceAtLeast(0)
            if (pooled.invalidated && rem == 0) {
                sessions.remove(pooled.key, pooled)
                pooled.closeQuietly()
            }
        }
    }

    private val sessions = ConcurrentHashMap<SftpPoolKey, PooledSshSession>()
    private val keyMutexes = ConcurrentHashMap<SftpPoolKey, Mutex>()

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> =
        listDirectory(virtualPath, includeHidden, onScanProgress = null)

    override suspend fun listDirectory(
        virtualPath: String,
        includeHidden: Boolean,
        onScanProgress: ((foundCount: Int) -> Unit)?
    ): List<ExplorerNode> =
        withSftpClient { sftp, lease ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val remoteDir = toRemotePath(lease.spec.basePath, normPath)
            val entries = try {
                sftp.ls(remoteDir)
            } catch (e: SFTPException) {
                if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) {
                    throw IOException("SFTP folder not found: $normPath", e)
                }
                throw IOException("SFTP list failed for $normPath: ${SensitiveErrorSanitizer.sanitizeThrowableMessage(e)}", e)
            }

            val throttler = com.danielsapps.suite1337.core.explorer.fs.ExplorerScanProgressThrottler(onScanProgress)
            val sharedParentUri = ExplorerEntry.buildParentUri(providerType, mountId, normPath)
            val hintsBuilder = com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.collectHintsBuilder()
            var hasNomedia = false
            val result = ArrayList<ExplorerNode>(entries.size)
            for (entry in entries) {
                val name = entry.name ?: continue
                if (name == "." || name == "..") continue
                hintsBuilder.observe(name)
                if (name.equals(".nomedia", ignoreCase = true)) hasNomedia = true
                val hidden = name.startsWith(".")
                if (com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter.shouldHideFromListing(name, includeHidden, hidden)) {
                    continue
                }
                val attrs = entry.attributes
                val isDir = SftpAuthAndHostKeySupport.isEntryDirectory(sftp, remoteDir, name, attrs)
                val rwxBits = attrs.mode.permissionsMask and 0xFFF
                result.add(
                    ExplorerEntry.createListed(
                        parentUri = sharedParentUri,
                        parentPath = normPath,
                        mountId = mountId,
                        providerType = providerType,
                        name = name,
                        sizeBytes = if (isDir) 0L else attrs.size.coerceAtLeast(0L),
                        modifiedMs = attrs.mtime.coerceAtLeast(0L) * 1000L,
                        isDirectory = isDir,
                        isHidden = hidden,
                        rwxModeBits = rwxBits
                    )
                )
                throttler.onItemDiscovered(result.size)
            }
            if (hasNomedia) {
                for (i in result.indices) {
                    val n = result[i]
                    if (!n.isDirectory) result[i] = n.withNomediaSentinel(true)
                }
            }
            com.danielsapps.suite1337.core.explorer.thumbs.FolderAuxSidecarHintsRegistry.record(
                mountId = mountId,
                folderPath = normPath,
                hints = hintsBuilder.build()
            )
            throttler.flushFinal(result.size)
            result
        }

    override suspend fun stat(virtualPath: String): ExplorerNode? =
        withSftpClient { sftp, lease ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val remotePath = toRemotePath(lease.spec.basePath, normPath)
            val attrs = try {
                sftp.stat(remotePath)
            } catch (e: SFTPException) {
                if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) return@withSftpClient null
                throw IOException("SFTP stat failed for $normPath: ${SensitiveErrorSanitizer.sanitizeThrowableMessage(e)}", e)
            }
            val name = normPath.substringAfterLast('/').ifBlank { defaultDisplayName }
            RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = normPath,
                name = name,
                isDirectory = attrs.type == FileMode.Type.DIRECTORY,
                sizeBytes = attrs.size,
                lastModifiedMs = attrs.mtime.coerceAtLeast(0L) * 1000L,
                permissionsLabel = SftpAuthAndHostKeySupport.formatPermissions(attrs),
                modeOctal = attrs.mode.permissionsMask and 0xFFF
            )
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
            val permit = transferPolicy.acquirePermit(
                serviceId = serviceId,
                direction = TransferDirection.DOWNLOAD,
                sessionKey = mountId
            )
            var lease: SftpSessionLease? = null
            var sftp: SFTPClient? = null
            var remoteFile: RemoteFile? = null
            var rawStream: InputStream? = null
            try {
                lease = acquireLease(resolved)
                val openedSftp = lease.client.newSFTPClient()
                sftp = openedSftp
                val normPath = ExplorerPathUtils.normalizePath(virtualPath)
                val remotePath = toRemotePath(lease.spec.basePath, normPath)
                val totalLen = openedSftp.stat(remotePath).size.coerceAtLeast(0L)
                val startOff = offsetBytes.coerceAtMost(totalLen)
                val rf = openedSftp.open(remotePath, EnumSet.of(OpenMode.READ))
                remoteFile = rf
                rawStream = if (startOff == 0L) {
                    rf.ReadAheadRemoteFileInputStream(16)
                } else {
                    rf.ReadAheadRemoteFileInputStream(16, startOff)
                }
                SftpManagedInputStream(
                    delegate = rawStream,
                    remoteFile = rf,
                    sftp = openedSftp,
                    closeLease = { lease.close() },
                    closePermit = { permit.close() },
                    onClosedBytes = { readBytes ->
                        if (readBytes > 0L) {
                            runBlocking(Dispatchers.IO) {
                                quotaMonitor.recordTransferCompleted(serviceId = serviceId, downloadedBytes = readBytes)
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                runCatching { rawStream?.close() }
                runCatching { remoteFile?.close() }
                runCatching { sftp?.close() }
                runCatching { lease?.close() }
                runCatching { permit.close() }
                throw t
            }
        }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = openOutputStreamInternal(
        virtualPath = virtualPath,
        modes = if (append) {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.APPEND)
        } else {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        },
        explicitOffset = if (append) null else 0L
    )

    /**
     * Opens a remote file for exact-offset random writes using `WRITE | CREAT` (never `APPEND`,
     * which forces EOF writes on OpenSSH SFTP servers) so resumable `.1337part` uploads seek cleanly.
     */
    suspend fun openOutputStreamAtOffset(
        virtualPath: String,
        offsetBytes: Long
    ): OutputStream {
        require(offsetBytes >= 0L) { "Negative SFTP write offset: $offsetBytes" }
        val modes = if (offsetBytes == 0L) {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        } else {
            EnumSet.of(OpenMode.WRITE, OpenMode.CREAT)
        }
        return openOutputStreamInternal(
            virtualPath = virtualPath,
            modes = modes,
            explicitOffset = offsetBytes
        )
    }

    private suspend fun openOutputStreamInternal(
        virtualPath: String,
        modes: EnumSet<OpenMode>,
        explicitOffset: Long?
    ): OutputStream = withContext(Dispatchers.IO) {
        val resolved = RemoteEndpointHelper.resolveEndpoint(
            serviceId = serviceId,
            serverConfigRepository = serverConfigRepository,
            endpointResolver = endpointResolver,
            configProvider = configProvider
        )
        val permit = transferPolicy.acquirePermit(
            serviceId = serviceId,
            direction = TransferDirection.UPLOAD,
            sessionKey = mountId
        )
        var lease: SftpSessionLease? = null
        var sftp: SFTPClient? = null
        var remoteFile: RemoteFile? = null
        var rawStream: OutputStream? = null
        try {
            lease = acquireLease(resolved)
            val openedSftp = lease.client.newSFTPClient()
            sftp = openedSftp
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val remotePath = toRemotePath(lease.spec.basePath, normPath)
            SftpAuthAndHostKeySupport.ensureRemoteParentDirs(openedSftp, remotePath)
            val rf = openedSftp.open(remotePath, modes)
            remoteFile = rf
            val startOffset = explicitOffset ?: runCatching { rf.length() }.getOrDefault(0L)
            rawStream = rf.RemoteFileOutputStream(startOffset, 16)
            SftpManagedOutputStream(
                delegate = rawStream,
                remoteFile = rf,
                sftp = openedSftp,
                closeLease = { lease.close() },
                closePermit = { permit.close() },
                onClosedBytes = { writtenBytes ->
                    if (writtenBytes > 0L) {
                        runBlocking(Dispatchers.IO) {
                            quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = writtenBytes)
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            runCatching { rawStream?.close() }
            runCatching { remoteFile?.close() }
            runCatching { sftp?.close() }
            runCatching { lease?.close() }
            runCatching { permit.close() }
            throw t
        }
    }

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("SFTP file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot open directory as random access: $virtualPath")
            SftpExplorerRandomAccess(node.sizeBytes.coerceAtLeast(0L)) { offset ->
                openInputStream(virtualPath, offsetBytes = offset)
            }
        }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("SFTP streaming file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot stream SFTP directory: $virtualPath")
            val lengthBytes = node.sizeBytes.coerceAtLeast(0L)
            object : RemoteRandomAccessSource {
                override val totalLengthBytes: Long = lengthBytes
                override fun openStreamAt(offsetBytes: Long): InputStream = runBlocking(Dispatchers.IO) {
                    openInputStream(virtualPath, offsetBytes)
                }
                override fun close() = Unit
            }
        }

    override suspend fun createDirectory(parentVirtualPath: String, name: String): ExplorerNode =
        withSftpClient { sftp, lease ->
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtualPath, name)
            val remotePath = toRemotePath(lease.spec.basePath, targetVirtual)
            SftpAuthAndHostKeySupport.ensureRemoteDirsRecursive(sftp, remotePath)
            RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = targetVirtual,
                name = name,
                isDirectory = true,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        }

    override suspend fun rename(virtualPath: String, newName: String): ExplorerNode =
        withSftpClient { sftp, lease ->
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
            val srcRemote = toRemotePath(lease.spec.basePath, normPath)
            val dstRemote = toRemotePath(lease.spec.basePath, targetVirtual)
            sftp.rename(srcRemote, dstRemote)
            stat(targetVirtual) ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = targetVirtual,
                name = cleanName,
                isDirectory = false,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        }

    suspend fun renameWithOverwrite(sourceVirtualPath: String, targetVirtualPath: String, overwrite: Boolean = true) {
        withSftpClient { sftp, lease ->
            val srcRemote = toRemotePath(lease.spec.basePath, ExplorerPathUtils.normalizePath(sourceVirtualPath))
            val dstRemote = toRemotePath(lease.spec.basePath, ExplorerPathUtils.normalizePath(targetVirtualPath))
            SftpAuthAndHostKeySupport.ensureRemoteParentDirs(sftp, dstRemote)
            SftpAuthAndHostKeySupport.moveSftpWithDirectoryMerge(sftp, srcRemote, dstRemote, overwrite)
        }
    }

    override suspend fun moveOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = moveOnServerWithStats(sourceClient, sourcePath, targetParentPath, targetName, overwrite).node

    override suspend fun moveOnServerWithStats(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        sourceIsDirectory: Boolean?,
        sourceSizeBytesHint: Long,
        onProgress: com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback?
    ): com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult {
        if (sourceClient.mountId != mountId) return com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
        return withSftpClient { sftp, lease ->
            val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
            val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
            val cleanName = ExplorerPathUtils.validateSingleName(
                targetName ?: normSrc.substringAfterLast('/').ifBlank {
                    return@withSftpClient com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
                }
            )
            val dstVirtual = ExplorerPathUtils.joinPath(normDstParent, cleanName)
            if (normSrc == dstVirtual) {
                val node = stat(dstVirtual) ?: return@withSftpClient com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult.UNSUPPORTED
                val bytes = if (node.isDirectory) 0L else maxOf(node.sizeBytes, sourceSizeBytesHint)
                return@withSftpClient com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(
                    node, com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats(true, if (node.isDirectory) 0 else 1, if (node.isDirectory) 1 else 0, bytes)
                )
            }
            if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtual)) {
                throw IOException("Cannot move a folder into itself or a subfolder.")
            }
            val srcRemote = toRemotePath(lease.spec.basePath, normSrc)
            val dstRemote = toRemotePath(lease.spec.basePath, dstVirtual)
            SftpAuthAndHostKeySupport.ensureRemoteParentDirs(sftp, dstRemote)
            val attrs = sftp.lstat(srcRemote)
            val isDir = attrs.type == FileMode.Type.DIRECTORY
            val stats = SftpAuthAndHostKeySupport.moveSftpWithDirectoryMerge(
                sftp = sftp, srcRemote = srcRemote, dstRemote = dstRemote, overwrite = overwrite,
                sourceSizeBytesHint = sourceSizeBytesHint, onProgress = onProgress
            )
            val node = RemoteEndpointHelper.toExplorerNode(
                mountId = mountId, scheme = scheme, providerType = providerType,
                virtualPath = dstVirtual, name = cleanName, isDirectory = isDir,
                sizeBytes = if (isDir) 0L else maxOf(attrs.size.coerceAtLeast(0L), sourceSizeBytesHint),
                lastModifiedMs = attrs.mtime * 1000L
            )
            com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult(node, stats)
        }
    }

    override suspend fun moveToServerTrash(virtualPath: String, epochMs: Long): ExplorerNode? =
        withSftpClient { sftp, lease ->
            val normSrc = ExplorerPathUtils.normalizePath(virtualPath)
            if (normSrc == "/" || normSrc.startsWith("/.1337trash/", ignoreCase = true) || normSrc.equals("/.1337trash", ignoreCase = true)) {
                return@withSftpClient null
            }
            val sourceName = normSrc.substringAfterLast('/').ifBlank { return@withSftpClient null }
            val srcRemote = toRemotePath(lease.spec.basePath, normSrc)
            val trashDirRemote = toRemotePath(lease.spec.basePath, "/.1337trash")
            SftpAuthAndHostKeySupport.ensureRemoteDirsRecursive(sftp, trashDirRemote)
            val dstVirtual = "/.1337trash/${epochMs}_$sourceName"
            val dstRemote = toRemotePath(lease.spec.basePath, dstVirtual)
            val attrs = sftp.lstat(srcRemote)
            val isDir = attrs.type == FileMode.Type.DIRECTORY
            sftp.rename(srcRemote, dstRemote)
            RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = dstVirtual,
                name = "${epochMs}_$sourceName",
                isDirectory = isDir,
                sizeBytes = if (isDir) 0L else attrs.size.coerceAtLeast(0L),
                lastModifiedMs = System.currentTimeMillis()
            )
        }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean =
        withSftpClient { sftp, lease ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            if (normPath == "/") return@withSftpClient false
            val remotePath = toRemotePath(lease.spec.basePath, normPath)
            val attrs = try {
                sftp.lstat(remotePath)
            } catch (e: SFTPException) {
                if (e.statusCode == Response.StatusCode.NO_SUCH_FILE) return@withSftpClient false
                throw IOException("SFTP delete failed for $normPath: ${e.message}", e)
            }
            if (attrs.type == FileMode.Type.DIRECTORY) {
                SftpAuthAndHostKeySupport.deleteDirectoryRecursive(sftp, remotePath, recursive)
            } else {
                sftp.rm(remotePath)
            }
            true
        }

    override suspend fun uploadFromStream(
        targetParentVirtualPath: String,
        fileName: String,
        mimeType: String,
        totalBytesHint: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): RemoteUploadOutcome = withSftpClient(
        direction = TransferDirection.UPLOAD,
        transferSizeBytes = totalBytesHint.coerceAtLeast(0L)
    ) { sftp, lease ->
        val cleanName = ExplorerPathUtils.validateSingleName(fileName)
        val parentVirtual = ExplorerPathUtils.normalizePath(targetParentVirtualPath)
        val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
        val targetRemote = toRemotePath(lease.spec.basePath, targetVirtual)
        if (!overwriteExisting) {
            if (runCatching { sftp.lstat(targetRemote) }.isSuccess) {
                throw IOException("Remote SFTP file already exists: $targetVirtual")
            }
        }
        SftpAuthAndHostKeySupport.ensureRemoteParentDirs(sftp, targetRemote)
        val tempRemote = toRemotePath(
            lease.spec.basePath,
            ExplorerPathUtils.joinPath(parentVirtual, "${cleanName}.${UUID.randomUUID().toString().take(8)}.1337part")
        )
        var written = 0L
        try {
            sftp.open(tempRemote, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { rf ->
                rf.RemoteFileOutputStream(0L, 16).use { out ->
                    val buf = ByteArray(512 * 1024)
                    while (true) {
                        if (isCancelled()) throw CancellationException("SFTP upload cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        out.write(buf, 0, n)
                        written += n
                        onProgress(written, totalBytesHint)
                    }
                    out.flush()
                }
            }
            SftpAuthAndHostKeySupport.renameSftpWithOverwrite(sftp, tempRemote, targetRemote, overwriteExisting)
        } catch (t: Throwable) {
            runCatching { sftp.rm(tempRemote) }
            throw t
        }
        if (written > 0L) {
            quotaMonitor.recordTransferCompleted(serviceId = serviceId, uploadedBytes = written)
        }
        val finalNode = stat(targetVirtual) ?: RemoteEndpointHelper.toExplorerNode(
            mountId = mountId,
            scheme = scheme,
            providerType = providerType,
            virtualPath = targetVirtual,
            name = cleanName,
            isDirectory = false,
            sizeBytes = written,
            lastModifiedMs = System.currentTimeMillis(),
            mimeType = mimeType
        )
        RemoteUploadOutcome(
            node = finalNode,
            bytesUploaded = written,
            activeTierLabel = "${lease.endpoint.tierLabel} • SFTP"
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? =
        withSftpClient { sftp, lease ->
            val quota = runCatching {
                val engine = sftp.sftpEngine
                val req = engine.newExtendedRequest("statvfs@openssh.com").putString(lease.spec.basePath)
                val resp = engine.request(req).retrieve(engine.timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                if (resp.type != PacketType.EXTENDED_REPLY) return@runCatching null
                val blockSize = resp.readUInt64()
                val fragSize = resp.readUInt64()
                val blocks = resp.readUInt64()
                val freeBlocks = resp.readUInt64()
                val availBlocks = resp.readUInt64()
                val unit = fragSize.takeIf { it > 0L } ?: blockSize.takeIf { it > 0L } ?: return@runCatching null
                if (blocks <= 0L) return@runCatching null
                val total = blocks * unit
                val avail = (availBlocks.takeIf { it >= 0L } ?: freeBlocks).coerceAtLeast(0L) * unit
                val cappedAvail = min(avail, total)
                val used = (total - cappedAvail).coerceAtLeast(0L)
                ExplorerStorageQuota(totalBytes = total, usedBytes = used, availableBytes = cappedAvail)
            }.getOrNull() ?: return@withSftpClient null

            quotaMonitor.updateRemoteQuotaCache(
                serviceId = serviceId,
                usedBytes = quota.usedBytes,
                totalBytes = quota.totalBytes,
                availableBytes = quota.availableBytes,
                note = "SFTP statVFS (${lease.endpoint.tierLabel})"
            )
            quota
        }

    override fun evictConnections() {
        sessions.entries.toList().forEach { (k, entry) ->
            if (sessions.remove(k, entry)) entry.closeQuietly()
        }
    }

    fun evictIdleConnections(nowMs: Long = System.currentTimeMillis(), idleTtlMs: Long = DEFAULT_IDLE_TTL_MS): Int {
        var closedCount = 0
        sessions.entries.toList().forEach { (k, entry) ->
            val idleExpired = entry.activeLeases.get() == 0 && (
                (nowMs - entry.lastUsedAtMs) >= idleTtlMs || !entry.isHealthy(nowMs, idleTtlMs)
                )
            if (idleExpired && sessions.remove(k, entry)) {
                entry.closeQuietly()
                closedCount++
            }
        }
        return closedCount
    }

    private suspend fun <T> withSftpClient(
        direction: TransferDirection? = null,
        transferSizeBytes: Long = 0L,
        block: suspend (SFTPClient, SftpSessionLease) -> T
    ): T = withContext(Dispatchers.IO) {
        val runBlock: suspend () -> T = {
            var resolved = RemoteEndpointHelper.resolveEndpoint(
                serviceId = serviceId,
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                configProvider = configProvider
            )
            var lease = acquireLease(resolved)
            try {
                executeWithSftp(lease, block)
            } catch (t: Throwable) {
                if (t is CancellationException || SftpAuthAndHostKeySupport.isHostKeyMismatch(t)) throw t
                if (isRecoverableSessionError(t, lease)) {
                    lease.invalidate()
                    lease.close()
                    resolved = RemoteEndpointHelper.resolveEndpoint(
                        serviceId = serviceId,
                        serverConfigRepository = serverConfigRepository,
                        endpointResolver = endpointResolver,
                        forceRefresh = true,
                        configProvider = configProvider
                    )
                    lease = acquireLease(resolved)
                    executeWithSftp(lease, block)
                } else {
                    throw t
                }
            } finally {
                runCatching { lease.close() }
            }
        }

        if (direction != null) {
            transferPolicy.withTransferPermit(
                serviceId = serviceId,
                direction = direction,
                sizeBytes = transferSizeBytes,
                sessionKey = mountId
            ) { runBlock() }
        } else {
            runBlock()
        }
    }

    private suspend fun <T> executeWithSftp(
        lease: SftpSessionLease,
        block: suspend (SFTPClient, SftpSessionLease) -> T
    ): T = withContext(Dispatchers.IO) {
        val sftp = lease.client.newSFTPClient()
        try {
            block(sftp, lease)
        } finally {
            runCatching { sftp.close() }
        }
    }

    private suspend fun acquireLease(resolved: ResolvedRemoteEndpoint): SftpSessionLease =
        withContext(Dispatchers.IO) {
            val spec = SftpAuthAndHostKeySupport.parseSpec(resolved.activeUrl, resolved.config, DEFAULT_SFTP_PORT)
            val key = SftpAuthAndHostKeySupport.buildPoolKey(spec, resolved.config, resolved.isLocalTier)
            val mutex = keyMutexes.computeIfAbsent(key) { Mutex() }
            mutex.withLock {
                val nowMs = System.currentTimeMillis()
                evictIdleConnections(nowMs = nowMs)
                val existing = sessions[key]
                if (existing != null && existing.isHealthy(nowMs)) {
                    existing.activeLeases.incrementAndGet()
                    existing.lastUsedAtMs = nowMs
                    return@withLock SftpSessionLease(existing, resolved)
                }
                if (existing != null) {
                    sessions.remove(key, existing)
                    if (existing.activeLeases.get() == 0) existing.closeQuietly()
                }
                sessions.entries.toList().forEach { (otherKey, otherEntry) ->
                    if (otherKey != key && sessions.remove(otherKey, otherEntry) && otherEntry.activeLeases.get() == 0) {
                        otherEntry.closeQuietly()
                    }
                }
                val client = SftpAuthAndHostKeySupport.connectSshClient(
                    spec = spec,
                    config = resolved.config,
                    isLocalTier = resolved.isLocalTier,
                    serverConfigRepository = serverConfigRepository
                )
                val pooled = PooledSshSession(key = key, spec = spec, client = client).apply {
                    activeLeases.incrementAndGet()
                }
                sessions[key] = pooled
                SftpSessionLease(pooled, resolved)
            }
        }

    private fun toRemotePath(basePath: String, virtualPath: String): String =
        RemoteEndpointHelper.combineBaseAndVirtualPath(basePath, virtualPath)

    private fun isRecoverableSessionError(t: Throwable, lease: SftpSessionLease): Boolean {
        if (t is IOException && !lease.client.isConnected) return true
        val msg = t.message.orEmpty().lowercase()
        return msg.contains("session is down") ||
            msg.contains("socket closed") ||
            msg.contains("connection reset") ||
            msg.contains("channel is not open") ||
            msg.contains("transport") ||
            !lease.client.isConnected
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "sftp_primary"
        const val DEFAULT_SFTP_PORT = 22
        const val DEFAULT_IDLE_TTL_MS = 3 * 60 * 1000L
    }
}
