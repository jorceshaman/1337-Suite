package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.security.Hashing
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSessionContext
import javax.net.ssl.SSLSocket
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient

/**
 * Pooled Explicit/Implicit FTPS & LAN FTP storage client built on Apache Commons Net:
 * - Explicit FTPS (`ftps://`, `AUTH TLS`, `PBSZ 0`, `PROT P`) & Implicit FTPS (`ftpsi://` / port `990` / `ftpsImplicitTls`)
 * - TLS session reuse propagation onto PASV/EPSV data sockets ([SessionReusingFtpsClient])
 * - Passive-mode NAT IP substitution (`PASV` private/unroutable IP -> control remote IP) + `EPSV`
 * - Optional SHA-256 certificate fingerprint pinning ([RemoteTlsPinning])
 * - `REST` byte-offset seeking & Media3 random-access streaming
 */
class FtpsStorageClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val endpointResolver: TwoTierEndpointResolver,
    private val transferPolicy: ServiceTransferPolicy,
    private val quotaMonitor: ServiceQuotaMonitor,
    override val mountId: String = DEFAULT_MOUNT_ID,
    private val configProvider: (suspend () -> RemoteServiceConfig?)? = null
) : RemoteProtocolStorageClient {

    override val serviceId: RemoteServiceId = RemoteServiceId.FTPS
    override val scheme: String = "ftps"
    override val providerType: ExplorerProviderType = ExplorerProviderType.FTPS
    override val defaultDisplayName: String = "FTPS Server"

    private data class FtpsEndpointSpec(
        val host: String,
        val port: Int,
        val basePath: String,
        val useTls: Boolean,
        val isImplicitTls: Boolean
    )

    private data class PoolKey(
        val host: String,
        val port: Int,
        val useTls: Boolean,
        val isImplicitTls: Boolean,
        val username: String,
        val passwordDigestHex: String,
        val pinnedFingerprint: String,
        val useClassicalTlsFallback: Boolean = false
    )

    private class PooledFtpClient(
        val key: PoolKey,
        val spec: FtpsEndpointSpec,
        val client: FTPClient
    ) {
        val lastUsedAtMs = AtomicLong(System.currentTimeMillis())

        fun disconnectQuietly() {
            runCatching {
                if (client.isConnected) {
                    client.disconnect()
                }
            }
        }
    }

    /**
     * Subclass of [FTPSClient] that propagates the authenticated control connection's [SSLSession]
     * into the client [SSLSessionContext] before opening each TLS data socket so servers enforcing
     * TLS session reuse (`vsftpd` `require_ssl_reuse=YES`, FileZilla Server, ProFTPD) accept data channels.
     */
    class SessionReusingFtpsClient(
        isImplicit: Boolean,
        sslContext: SSLContext
    ) : FTPSClient(isImplicit, sslContext) {

        val preparedDataSocketCount = AtomicInteger(0)
        val propagatedSessionCount = AtomicInteger(0)

        override fun _prepareDataSocket_(socket: Socket?) {
            if (socket is SSLSocket) {
                preparedDataSocketCount.incrementAndGet()
                val controlSslSocket = _socket_ as? SSLSocket
                val controlSession: SSLSession? = controlSslSocket?.session
                if (controlSession != null && controlSession.isValid) {
                    val host = socket.inetAddress?.hostAddress ?: socket.inetAddress?.hostName
                    val port = socket.port
                    if (!host.isNullOrBlank() && port > 0) {
                        if (propagateSslSessionToContext(controlSession, host, port)) {
                            propagatedSessionCount.incrementAndGet()
                        }
                    }
                }
            }
            super._prepareDataSocket_(socket)
        }

        private fun propagateSslSessionToContext(
            session: SSLSession,
            host: String,
            port: Int
        ): Boolean {
            val ctx: SSLSessionContext = session.sessionContext ?: return false
            return runCatching {
                // Conscrypt / Android / some JSSE ClientSessionContext: putSession(SSLSession)
                val putMethod = ctx.javaClass.methods.firstOrNull {
                    (it.name == "putSession" || it.name == "put") && it.parameterTypes.size == 1
                }
                if (putMethod != null && putMethod.parameterTypes[0].isAssignableFrom(SSLSession::class.java)) {
                    putMethod.isAccessible = true
                    putMethod.invoke(ctx, session)
                    return true
                }
                // OpenJDK SSLSessionContextImpl host/port cache map
                val field = ctx.javaClass.getDeclaredField("sessionHostPortCache")
                field.isAccessible = true
                val cache = field.get(ctx)
                val cachePut = cache?.javaClass?.methods?.firstOrNull {
                    it.name == "put" && it.parameterTypes.size == 2
                }
                if (cachePut != null) {
                    cachePut.isAccessible = true
                    cachePut.invoke(cache, "${host.lowercase()}:$port", session)
                    return true
                }
                false
            }.getOrDefault(false)
        }
    }

    private val idlePools = ConcurrentHashMap<PoolKey, ConcurrentLinkedDeque<PooledFtpClient>>()

    override suspend fun listDirectory(virtualPath: String, includeHidden: Boolean): List<ExplorerNode> =
        withPooledClient { pooled, resolved ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val remoteDir = toRemotePath(pooled.spec.basePath, normPath)
            val entries = listRawDirectory(pooled.client, remoteDir)
            val hasNomedia = entries.any { it.name == ".nomedia" }
            val result = ArrayList<ExplorerNode>(entries.size)
            for (file in entries) {
                val name = file.name ?: continue
                if (name == "." || name == "..") continue
                val hidden = name.startsWith(".")
                if (!includeHidden && hidden) continue
                val isDir = resolveIsDirectory(pooled.client, remoteDir, file)
                val childVirtual = ExplorerPathUtils.joinPath(normPath, name)
                val mtimeMs = file.timestampInstant?.toEpochMilli()
                    ?: file.timestamp?.timeInMillis
                    ?: 0L
                result += RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = childVirtual,
                    name = name,
                    isDirectory = isDir,
                    sizeBytes = file.size,
                    lastModifiedMs = mtimeMs,
                    hasNomediaSentinel = hasNomedia
                )
            }
            if (result.isEmpty()) {
                // Verify target directory actually exists (distinguish empty dir vs 550 missing path)
                if (remoteDir != "/" && !pooled.client.changeWorkingDirectory(remoteDir)) {
                    throw IOException("FTPS directory not found: $normPath (${pooled.client.replyString.trim()})")
                }
                if (remoteDir != "/") {
                    pooled.client.changeWorkingDirectory("/")
                }
            }
            result
        }

    override suspend fun stat(virtualPath: String): ExplorerNode? =
        withPooledClient { pooled, _ ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            if (normPath == "/") {
                return@withPooledClient RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = "/",
                    name = defaultDisplayName,
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L
                )
            }

            val remotePath = toRemotePath(pooled.spec.basePath, normPath)
            val mlist = runCatching { pooled.client.mlistFile(remotePath) }.getOrNull()
            if (mlist != null && mlist.isValid) {
                val name = normPath.substringAfterLast('/')
                val mtimeMs = mlist.timestampInstant?.toEpochMilli() ?: mlist.timestamp?.timeInMillis ?: 0L
                return@withPooledClient RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = normPath,
                    name = name,
                    isDirectory = mlist.isDirectory,
                    sizeBytes = mlist.size,
                    lastModifiedMs = mtimeMs
                )
            }

            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val name = normPath.substringAfterLast('/')
            val parentRemote = toRemotePath(pooled.spec.basePath, parentVirtual)
            val parentEntries = runCatching { listRawDirectory(pooled.client, parentRemote) }.getOrDefault(emptyList())
            val matched = parentEntries.firstOrNull { it.name == name }
            if (matched != null) {
                val isDir = resolveIsDirectory(pooled.client, parentRemote, matched)
                val mtimeMs = matched.timestampInstant?.toEpochMilli() ?: matched.timestamp?.timeInMillis ?: 0L
                return@withPooledClient RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = normPath,
                    name = name,
                    isDirectory = isDir,
                    sizeBytes = matched.size,
                    lastModifiedMs = mtimeMs
                )
            }

            // Fallback probe for servers restricting parent listing: check CWD or SIZE
            if (pooled.client.changeWorkingDirectory(remotePath)) {
                pooled.client.changeWorkingDirectory("/")
                return@withPooledClient RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = normPath,
                    name = name,
                    isDirectory = true,
                    sizeBytes = 0L,
                    lastModifiedMs = 0L
                )
            }
            val sizeReply = pooled.client.sendCommand("SIZE", remotePath)
            if (FTPReply.isPositiveCompletion(sizeReply)) {
                val sizeVal = pooled.client.replyString?.trim()?.substringAfter(' ')?.trim()?.toLongOrNull() ?: 0L
                return@withPooledClient RemoteEndpointHelper.toExplorerNode(
                    mountId = mountId,
                    scheme = scheme,
                    providerType = providerType,
                    virtualPath = normPath,
                    name = name,
                    isDirectory = false,
                    sizeBytes = sizeVal,
                    lastModifiedMs = 0L
                )
            }
            null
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
            var pooled: PooledFtpClient? = null
            var rawStream: InputStream? = null
            try {
                pooled = borrowClient(resolved)
                val normPath = ExplorerPathUtils.normalizePath(virtualPath)
                val remotePath = toRemotePath(pooled.spec.basePath, normPath)
                pooled.client.setFileType(FTP.BINARY_FILE_TYPE)
                pooled.client.restartOffset = offsetBytes
                rawStream = pooled.client.retrieveFileStream(remotePath)
                if (rawStream == null) {
                    val reply = pooled.client.replyString?.trim().orEmpty()
                    throw IOException("FTPS RETR failed for $normPath: $reply")
                }
                FtpsManagedInputStream(
                    delegate = rawStream,
                    pooled = pooled,
                    permit = permit,
                    onCompleteRecycle = { poolClient -> releaseClient(poolClient, dirty = false) },
                    onDirtyDiscard = { poolClient -> releaseClient(poolClient, dirty = true) },
                    onClosedBytes = { downloaded ->
                        if (downloaded > 0L) {
                            runBlocking(Dispatchers.IO) {
                                quotaMonitor.recordTransferCompleted(
                                    serviceId = serviceId,
                                    downloadedBytes = downloaded
                                )
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                runCatching { rawStream?.close() }
                pooled?.let { releaseClient(it, dirty = true) }
                runCatching { permit.close() }
                throw t
            }
        }

    override suspend fun openOutputStream(
        virtualPath: String,
        mimeType: String,
        append: Boolean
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
        var pooled: PooledFtpClient? = null
        var rawStream: OutputStream? = null
        try {
            pooled = borrowClient(resolved)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val remotePath = toRemotePath(pooled.spec.basePath, normPath)
            ensureRemoteParentDirs(pooled.client, remotePath)
            pooled.client.setFileType(FTP.BINARY_FILE_TYPE)
            rawStream = if (append) {
                pooled.client.appendFileStream(remotePath)
            } else {
                pooled.client.storeFileStream(remotePath)
            }
            if (rawStream == null) {
                val reply = pooled.client.replyString?.trim().orEmpty()
                throw IOException("FTPS STOR failed for $normPath: $reply")
            }
            FtpsManagedOutputStream(
                delegate = rawStream,
                pooled = pooled,
                permit = permit,
                onFinishRecycle = { poolClient, ok -> releaseClient(poolClient, dirty = !ok) },
                onClosedBytes = { uploaded ->
                    if (uploaded > 0L) {
                        runBlocking(Dispatchers.IO) {
                            quotaMonitor.recordTransferCompleted(
                                serviceId = serviceId,
                                uploadedBytes = uploaded
                            )
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            runCatching { rawStream?.close() }
            pooled?.let { releaseClient(it, dirty = true) }
            runCatching { permit.close() }
            throw t
        }
    }

    override suspend fun openExplorerRandomAccess(virtualPath: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("FTPS file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot open directory as random access: $virtualPath")
            FtpsExplorerRandomAccess(virtualPath, node.sizeBytes.coerceAtLeast(0L))
        }

    override suspend fun openRemoteRandomAccessSource(virtualPath: String): RemoteRandomAccessSource =
        withContext(Dispatchers.IO) {
            val node = stat(virtualPath) ?: throw IOException("FTPS streaming file not found: $virtualPath")
            if (node.isDirectory) throw IOException("Cannot stream FTPS directory: $virtualPath")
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
        withPooledClient { pooled, _ ->
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtualPath, name)
            val remotePath = toRemotePath(pooled.spec.basePath, targetVirtual)
            ensureRemoteDirsRecursive(pooled.client, remotePath)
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
        withPooledClient { pooled, _ ->
            val cleanName = ExplorerPathUtils.validateSingleName(newName)
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            val parentVirtual = ExplorerPathUtils.parentPath(normPath, "/") ?: "/"
            val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
            val srcRemote = toRemotePath(pooled.spec.basePath, normPath)
            val dstRemote = toRemotePath(pooled.spec.basePath, targetVirtual)
            if (!pooled.client.rename(srcRemote, dstRemote)) {
                throw IOException("FTPS rename failed: ${pooled.client.replyString?.trim()}")
            }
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

    override suspend fun moveOnServer(
        sourceClient: RemoteProtocolStorageClient,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? {
        if (sourceClient.mountId != mountId) return null
        return withPooledClient { pooled, _ ->
            val normSrc = ExplorerPathUtils.normalizePath(sourcePath)
            val normDstParent = ExplorerPathUtils.normalizePath(targetParentPath)
            val cleanName = ExplorerPathUtils.validateSingleName(
                targetName ?: normSrc.substringAfterLast('/').ifBlank { return@withPooledClient null }
            )
            val dstVirtual = ExplorerPathUtils.joinPath(normDstParent, cleanName)
            if (normSrc == dstVirtual) return@withPooledClient stat(dstVirtual)
            if (ExplorerPathUtils.isSameOrDescendantPath(normSrc, dstVirtual)) {
                throw IOException("Cannot move a folder into itself or a subfolder.")
            }
            val srcRemote = toRemotePath(pooled.spec.basePath, normSrc)
            val dstRemote = toRemotePath(pooled.spec.basePath, dstVirtual)
            ensureRemoteParentDirs(pooled.client, dstRemote)
            if (overwrite) {
                val existing = stat(dstVirtual)
                if (existing != null && !existing.isDirectory) {
                    runCatching { pooled.client.deleteFile(dstRemote) }
                }
            }
            if (!pooled.client.rename(srcRemote, dstRemote)) {
                return@withPooledClient null
            }
            stat(dstVirtual) ?: RemoteEndpointHelper.toExplorerNode(
                mountId = mountId,
                scheme = scheme,
                providerType = providerType,
                virtualPath = dstVirtual,
                name = cleanName,
                isDirectory = false,
                sizeBytes = 0L,
                lastModifiedMs = System.currentTimeMillis()
            )
        }
    }

    override suspend fun delete(virtualPath: String, recursive: Boolean): Boolean =
        withPooledClient { pooled, _ ->
            val normPath = ExplorerPathUtils.normalizePath(virtualPath)
            if (normPath == "/") return@withPooledClient false
            val remotePath = toRemotePath(pooled.spec.basePath, normPath)
            val targetStat = stat(normPath) ?: return@withPooledClient false
            if (targetStat.isDirectory) {
                deleteDirectoryRecursive(pooled.client, remotePath, recursive)
            } else {
                pooled.client.deleteFile(remotePath)
            }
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
    ): RemoteUploadOutcome = withPooledClient(
        direction = TransferDirection.UPLOAD,
        transferSizeBytes = totalBytesHint.coerceAtLeast(0L)
    ) { pooled, resolved ->
        val cleanName = ExplorerPathUtils.validateSingleName(fileName)
        val parentVirtual = ExplorerPathUtils.normalizePath(targetParentVirtualPath)
        val targetVirtual = ExplorerPathUtils.joinPath(parentVirtual, cleanName)
        val targetRemote = toRemotePath(pooled.spec.basePath, targetVirtual)
        if (!overwriteExisting && stat(targetVirtual) != null) {
            throw IOException("Remote FTPS file already exists: $targetVirtual")
        }

        ensureRemoteParentDirs(pooled.client, targetRemote)
        val tempRemote = toRemotePath(
            pooled.spec.basePath,
            ExplorerPathUtils.joinPath(parentVirtual, "${cleanName}.${UUID.randomUUID().toString().take(8)}.1337part")
        )

        var written = 0L
        pooled.client.setFileType(FTP.BINARY_FILE_TYPE)
        val rawOut = pooled.client.storeFileStream(tempRemote)
            ?: throw IOException("FTPS upload init failed: ${pooled.client.replyString?.trim()}")
        var transferCompletedOk = false
        try {
            rawOut.use { out ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    if (isCancelled()) throw CancellationException("FTPS upload cancelled")
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    out.write(buf, 0, n)
                    written += n
                    onProgress(written, totalBytesHint)
                }
                out.flush()
            }
            if (!pooled.client.completePendingCommand()) {
                throw IOException("FTPS upload completion failed: ${pooled.client.replyString?.trim()}")
            }
            transferCompletedOk = true
            if (overwriteExisting) {
                runCatching { pooled.client.deleteFile(targetRemote) }
            }
            if (!pooled.client.rename(tempRemote, targetRemote)) {
                throw IOException("FTPS atomic rename failed: ${pooled.client.replyString?.trim()}")
            }
        } catch (t: Throwable) {
            if (!transferCompletedOk) {
                runCatching { pooled.client.abort() }
            }
            runCatching { pooled.client.deleteFile(tempRemote) }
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
            activeTierLabel = "${resolved.tierLabel} • ${if (pooled.spec.useTls) "FTPS" else "FTP"}"
        )
    }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? =
        withPooledClient { pooled, resolved ->
            val code = runCatching { pooled.client.sendCommand("AVBL", pooled.spec.basePath) }.getOrNull()
                ?: return@withPooledClient null
            if (!FTPReply.isPositiveCompletion(code)) return@withPooledClient null
            val avail = pooled.client.replyString
                ?.trim()
                ?.substringAfter(' ')
                ?.trim()
                ?.toLongOrNull()
                ?: return@withPooledClient null
            quotaMonitor.updateRemoteQuotaCache(
                serviceId = serviceId,
                usedBytes = null,
                totalBytes = null,
                availableBytes = avail,
                note = "FTPS AVBL (${resolved.tierLabel})"
            )
            ExplorerStorageQuota(totalBytes = 0L, usedBytes = 0L, availableBytes = avail)
        }

    override fun evictConnections() {
        idlePools.values.forEach { queue ->
            while (true) {
                val item = queue.poll() ?: break
                item.disconnectQuietly()
            }
        }
        idlePools.clear()
    }

    fun evictIdleConnections(
        nowMs: Long = System.currentTimeMillis(),
        idleTtlMs: Long = DEFAULT_IDLE_TTL_MS
    ): Int {
        var closedCount = 0
        idlePools.entries.toList().forEach { (key, queue) ->
            val kept = ArrayList<PooledFtpClient>()
            while (true) {
                val item = queue.pollFirst() ?: break
                val expired = (nowMs - item.lastUsedAtMs.get()) >= idleTtlMs || !item.client.isConnected
                if (expired) {
                    item.disconnectQuietly()
                    closedCount++
                } else {
                    kept += item
                }
            }
            kept.asReversed().forEach { queue.offerFirst(it) }
            if (queue.isEmpty()) {
                idlePools.remove(key, queue)
            }
        }
        return closedCount
    }

    private suspend fun <T> withPooledClient(
        direction: TransferDirection? = null,
        transferSizeBytes: Long = 0L,
        block: suspend (PooledFtpClient, ResolvedRemoteEndpoint) -> T
    ): T = withContext(Dispatchers.IO) {
        val runBlock: suspend () -> T = {
            val resolved = RemoteEndpointHelper.resolveEndpoint(
                serviceId = serviceId,
                serverConfigRepository = serverConfigRepository,
                endpointResolver = endpointResolver,
                configProvider = configProvider
            )
            val pooled = borrowClient(resolved)
            var dirty = false
            try {
                block(pooled, resolved)
            } catch (t: Throwable) {
                dirty = t !is CancellationException && isConnectionLevelFailure(t)
                if (!dirty) throw t
                releaseClient(pooled, dirty = true)
                val retryResolved = RemoteEndpointHelper.resolveEndpoint(
                    serviceId = serviceId,
                    serverConfigRepository = serverConfigRepository,
                    endpointResolver = endpointResolver,
                    forceRefresh = true,
                    configProvider = configProvider
                )
                val retryPooled = borrowClient(retryResolved)
                var retryDirty = false
                try {
                    block(retryPooled, retryResolved)
                } catch (retryErr: Throwable) {
                    retryDirty = true
                    throw retryErr
                } finally {
                    releaseClient(retryPooled, dirty = retryDirty)
                }
            } finally {
                if (!dirty) {
                    releaseClient(pooled, dirty = false)
                }
            }
        }

        if (direction != null) {
            transferPolicy.withTransferPermit(
                serviceId = serviceId,
                direction = direction,
                sizeBytes = transferSizeBytes,
                sessionKey = mountId
            ) {
                runBlock()
            }
        } else {
            runBlock()
        }
    }

    private suspend fun borrowClient(resolved: ResolvedRemoteEndpoint): PooledFtpClient =
        withContext(Dispatchers.IO) {
            val spec = parseSpec(resolved.activeUrl, resolved.config, resolved.isLocalTier)
            val key = PoolKey(
                host = spec.host.lowercase(),
                port = spec.port,
                useTls = spec.useTls,
                isImplicitTls = spec.isImplicitTls,
                username = resolved.config.username.trim(),
                passwordDigestHex = Hashing.sha256Hex(resolved.config.password),
                pinnedFingerprint = resolved.config.pinnedHostFingerprint.trim(),
                useClassicalTlsFallback = resolved.config.useClassicalTlsFallback
            )
            // Evict mismatched pool keys when config/tier changed
            idlePools.keys.toList().forEach { otherKey ->
                if (otherKey != key) {
                    idlePools.remove(otherKey)?.forEach { it.disconnectQuietly() }
                }
            }
            val nowMs = System.currentTimeMillis()
            val queue = idlePools.computeIfAbsent(key) { ConcurrentLinkedDeque() }
            while (true) {
                val candidate = queue.pollFirst() ?: break
                if ((nowMs - candidate.lastUsedAtMs.get()) > DEFAULT_IDLE_TTL_MS) {
                    candidate.disconnectQuietly()
                    continue
                }
                val alive = runCatching {
                    candidate.client.isConnected && candidate.client.sendNoOp()
                }.getOrDefault(false)
                if (alive) {
                    runCatching { candidate.client.restartOffset = 0L }
                    return@withContext candidate
                }
                candidate.disconnectQuietly()
            }
            val created = connectFtpClient(spec, resolved.config, resolved.isLocalTier)
            PooledFtpClient(key = key, spec = spec, client = created)
        }

    private fun releaseClient(pooled: PooledFtpClient, dirty: Boolean) {
        if (dirty || !pooled.client.isConnected) {
            pooled.disconnectQuietly()
            return
        }
        runCatching { pooled.client.restartOffset = 0L }
        pooled.lastUsedAtMs.set(System.currentTimeMillis())
        val queue = idlePools.computeIfAbsent(pooled.key) { ConcurrentLinkedDeque() }
        if (queue.size < ServiceTransferPolicy.FTPS_SESSION_SLOTS) {
            queue.offerFirst(pooled)
        } else {
            pooled.disconnectQuietly()
        }
    }

    private fun connectFtpClient(
        spec: FtpsEndpointSpec,
        config: RemoteServiceConfig,
        isLocalTier: Boolean
    ): FTPClient {
        val connectTimeoutMs = if (isLocalTier) 4_000 else 10_000
        val dataTimeoutMs = if (isLocalTier) 20_000 else 35_000
        val pin = config.pinnedHostFingerprint.trim()

        val client: FTPClient = if (spec.useTls) {
            val sslContext = RemoteTlsPinning.buildSslContext(
                pinnedFingerprint = pin,
                allowUnverifiedSelfSigned = false
            )
            SessionReusingFtpsClient(spec.isImplicitTls, sslContext).apply {
                if (config.useClassicalTlsFallback) {
                    setSocketFactory(RemoteTlsPinning.ClassicalTlsFallbackSocketFactory(sslContext.socketFactory))
                }
                if (pin.isNotEmpty()) {
                    hostnameVerifier = RemoteTlsPinning.buildHostnameVerifier(pin)
                    isEndpointCheckingEnabled = false
                } else {
                    isEndpointCheckingEnabled = true
                }
            }
        } else {
            FTPClient()
        }

        try {
            client.controlEncoding = "UTF-8"
            client.connectTimeout = connectTimeoutMs
            client.setDefaultTimeout(dataTimeoutMs)
            client.setDataTimeout(Duration.ofMillis(dataTimeoutMs.toLong()))
            client.autodetectUTF8 = true

            client.connect(spec.host, spec.port)
            val reply = client.replyCode
            if (!FTPReply.isPositiveCompletion(reply)) {
                val safeReply = SensitiveErrorSanitizer.sanitizeMessage(client.replyString?.trim()).orEmpty()
                throw IOException("FTPS server rejected connection ($reply): $safeReply")
            }

            if (client is FTPSClient) {
                client.execPBSZ(0)
                client.execPROT("P")
            }

            val (user, pass) = when {
                config.username.isNotBlank() -> config.username.trim() to config.password
                config.allowKeylessLocalAuth -> "anonymous" to config.password.ifBlank { "anonymous@suite1337.local" }
                else -> throw IllegalStateException("FTPS username required (or enable Guest/Anonymous mode).")
            }
            if (!client.login(user, pass)) {
                val safeReply = SensitiveErrorSanitizer.sanitizeMessage(client.replyString?.trim()).orEmpty()
                throw IOException("FTPS authentication failed: $safeReply")
            }

            client.enterLocalPassiveMode()
            client.isUseEPSVwithIPv4 = true
            client.setFileType(FTP.BINARY_FILE_TYPE)
            client.setPassiveNatWorkaroundStrategy { pasvHost ->
                resolvePassiveNatAddress(pasvHost, client.remoteAddress?.hostAddress)
            }
            return client
        } catch (t: Throwable) {
            runCatching { client.disconnect() }
            throw t
        }
    }

    private fun parseSpec(
        rawUrl: String,
        config: RemoteServiceConfig,
        isLocalTier: Boolean
    ): FtpsEndpointSpec {
        val raw = rawUrl.trim()
        val uri = URI(raw)
        val schemeLower = uri.scheme?.lowercase().orEmpty()
        val useTls = when (schemeLower) {
            "ftps", "ftpsi" -> true
            "ftp" -> {
                require(isLocalTier) {
                    "Plaintext ftp:// is not allowed on Tier 2 remote connections; use ftps://."
                }
                false
            }
            else -> throw IllegalArgumentException("Unsupported FTPS/FTP scheme '$schemeLower'")
        }
        val host = RemoteEndpointHelper.extractUriHost(raw)
            ?: throw IllegalArgumentException("Missing host in FTPS endpoint URL.")
        val isImplicit = schemeLower == "ftpsi" || uri.port == IMPLICIT_FTPS_PORT || config.ftpsImplicitTls
        val defaultPort = if (isImplicit) IMPLICIT_FTPS_PORT else DEFAULT_FTP_PORT
        val port = if (uri.port in 1..65535) uri.port else defaultPort
        val urlPath = uri.path?.takeIf { it.isNotBlank() && it != "/" }.orEmpty()
        val basePath = RemoteEndpointHelper.combineBaseAndVirtualPath(urlPath, config.remoteRootPath)
        return FtpsEndpointSpec(
            host = host,
            port = port,
            basePath = basePath,
            useTls = useTls,
            isImplicitTls = isImplicit
        )
    }

    private fun toRemotePath(basePath: String, virtualPath: String): String =
        RemoteEndpointHelper.combineBaseAndVirtualPath(basePath, virtualPath)

    private fun listRawDirectory(client: FTPClient, remoteDir: String): List<FTPFile> {
        val mlst = runCatching { client.mlistDir(remoteDir) }.getOrNull()
        if (mlst != null && mlst.isNotEmpty()) {
            return mlst.filterNotNull()
        }
        return (client.listFiles(remoteDir) ?: emptyArray()).filterNotNull()
    }

    private fun resolveIsDirectory(client: FTPClient, parentRemoteDir: String, file: FTPFile): Boolean {
        if (file.isDirectory) return true
        if (!file.isSymbolicLink) return false
        val targetPath = if (parentRemoteDir == "/") "/${file.name}" else "$parentRemoteDir/${file.name}"
        val isDir = runCatching {
            val ok = client.changeWorkingDirectory(targetPath)
            if (ok) client.changeWorkingDirectory("/")
            ok
        }.getOrDefault(false)
        return isDir
    }

    private fun ensureRemoteParentDirs(client: FTPClient, remoteFilePath: String) {
        val idx = remoteFilePath.lastIndexOf('/')
        if (idx <= 0) return
        ensureRemoteDirsRecursive(client, remoteFilePath.substring(0, idx))
    }

    private fun ensureRemoteDirsRecursive(client: FTPClient, remoteDirPath: String) {
        val segments = remoteDirPath.split('/').filter { it.isNotBlank() }
        var cur = ""
        for (seg in segments) {
            cur += "/$seg"
            val exists = runCatching {
                val ok = client.changeWorkingDirectory(cur)
                if (ok) client.changeWorkingDirectory("/")
                ok
            }.getOrDefault(false)
            if (!exists) {
                client.makeDirectory(cur)
            }
        }
    }

    private fun deleteDirectoryRecursive(client: FTPClient, remoteDir: String, recursive: Boolean): Boolean {
        val children = listRawDirectory(client, remoteDir)
            .filter { it.name != null && it.name != "." && it.name != ".." }
        if (!recursive && children.isNotEmpty()) {
            throw IOException("FTPS directory not empty: $remoteDir")
        }
        for (child in children) {
            val childPath = if (remoteDir == "/") "/${child.name}" else "$remoteDir/${child.name}"
            if (resolveIsDirectory(client, remoteDir, child)) {
                deleteDirectoryRecursive(client, childPath, recursive = true)
            } else {
                client.deleteFile(childPath)
            }
        }
        return client.removeDirectory(remoteDir)
    }

    private fun isConnectionLevelFailure(t: Throwable): Boolean =
        t is org.apache.commons.net.ftp.FTPConnectionClosedException ||
            t is java.net.SocketException ||
            t is java.io.EOFException

    private inner class FtpsExplorerRandomAccess(
        private val virtualPath: String,
        override val length: Long
    ) : ExplorerRandomAccess {
        private var position: Long = 0L
        private var streamOffset: Long = -1L
        private var currentStream: InputStream? = null
        private val closed = AtomicBoolean(false)

        override fun seek(position: Long) {
            require(position >= 0L) { "Negative seek position $position" }
            this.position = position.coerceAtMost(length)
        }

        override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
            if (byteCount == 0) return 0
            if (closed.get()) throw IOException("FTPS RandomAccess closed")
            if (position >= length) return -1
            if (currentStream == null || streamOffset != position) {
                runCatching { currentStream?.close() }
                currentStream = runBlocking(Dispatchers.IO) { openInputStream(virtualPath, offsetBytes = position) }
                streamOffset = position
            }
            val n = currentStream!!.read(buffer, offset, min(byteCount.toLong(), length - position).toInt())
            if (n > 0) {
                position += n
                streamOffset = position
            } else if (n < 0) {
                streamOffset = -1L
            }
            return n
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { currentStream?.close() }
                currentStream = null
            }
        }
    }

    private class FtpsManagedInputStream(
        delegate: InputStream,
        private val pooled: PooledFtpClient,
        private val permit: ServiceTransferPolicy.TransferPermit,
        private val onCompleteRecycle: (PooledFtpClient) -> Unit,
        private val onDirtyDiscard: (PooledFtpClient) -> Unit,
        private val onClosedBytes: (Long) -> Unit
    ) : FilterInputStream(delegate) {
        private val bytesRead = AtomicLong(0L)
        private val eofReached = AtomicBoolean(false)
        private val closed = AtomicBoolean(false)

        override fun read(): Int {
            val v = super.read()
            if (v >= 0) bytesRead.incrementAndGet() else eofReached.set(true)
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                bytesRead.addAndGet(n.toLong())
            } else if (n < 0) {
                eofReached.set(true)
            }
            return n
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            val total = bytesRead.get()
            var recycleOk = false
            try {
                runCatching { super.close() }
                if (eofReached.get()) {
                    recycleOk = runCatching { pooled.client.completePendingCommand() }.getOrDefault(false)
                } else {
                    runCatching { pooled.client.abort() }
                    recycleOk = false
                }
            } finally {
                if (recycleOk) {
                    onCompleteRecycle(pooled)
                } else {
                    onDirtyDiscard(pooled)
                }
                runCatching { permit.close() }
                if (total > 0L) onClosedBytes(total)
            }
        }
    }

    private class FtpsManagedOutputStream(
        delegate: OutputStream,
        private val pooled: PooledFtpClient,
        private val permit: ServiceTransferPolicy.TransferPermit,
        private val onFinishRecycle: (PooledFtpClient, Boolean) -> Unit,
        private val onClosedBytes: (Long) -> Unit
    ) : FilterOutputStream(delegate) {
        private val bytesWritten = AtomicLong(0L)
        private val closed = AtomicBoolean(false)

        override fun write(b: Int) {
            out.write(b)
            bytesWritten.incrementAndGet()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            if (len > 0) bytesWritten.addAndGet(len.toLong())
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            val total = bytesWritten.get()
            var ok = false
            try {
                runCatching { out.flush() }
                runCatching { out.close() }
                ok = runCatching { pooled.client.completePendingCommand() }.getOrDefault(false)
            } finally {
                onFinishRecycle(pooled, ok)
                runCatching { permit.close() }
                if (total > 0L) onClosedBytes(total)
            }
        }
    }

    companion object {
        const val DEFAULT_MOUNT_ID = "ftps_primary"
        const val DEFAULT_FTP_PORT = 21
        const val IMPLICIT_FTPS_PORT = 990
        const val DEFAULT_IDLE_TTL_MS = 3 * 60 * 1000L

        /**
         * Passive-mode NAT IP substitution: if the FTP server responds to `PASV` with an
         * unroutable/private/unspecified IP while the control connection is connected to a
         * different reachable remote IP, substitutes the control remote IP cleanly.
         */
        fun resolvePassiveNatAddress(pasvHost: String, controlRemoteHost: String?): String {
            if (controlRemoteHost.isNullOrBlank()) return pasvHost
            if (pasvHost == controlRemoteHost) return pasvHost
            val pasvAddr = runCatching { InetAddress.getByName(pasvHost) }.getOrNull() ?: return controlRemoteHost
            val controlAddr = runCatching { InetAddress.getByName(controlRemoteHost) }.getOrNull() ?: return pasvHost
            val pasvUnroutable = pasvAddr.isAnyLocalAddress ||
                (pasvAddr.isSiteLocalAddress && !controlAddr.isSiteLocalAddress) ||
                (pasvAddr.isLoopbackAddress && !controlAddr.isLoopbackAddress)
            return if (pasvUnroutable) controlRemoteHost else pasvHost
        }
    }
}
