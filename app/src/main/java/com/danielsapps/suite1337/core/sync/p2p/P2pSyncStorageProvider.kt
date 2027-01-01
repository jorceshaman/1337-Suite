package com.danielsapps.suite1337.core.sync.p2p

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * [SyncStorageProvider] communicating directly with a paired LAN peer over **mutual-TLS**
 * pinned to the peer's X.509 `SHA-256` fingerprint. Supports `FolderSyncEngine`'s 7 sync modes
 * and fast `Range` window reads for 2-tier `hashes.1337hash` duplicate/conflict verification.
 */
class P2pSyncStorageProvider(
    val peer: P2pPairedPeer,
    private val localIdentityProvider: suspend () -> P2pDeviceIdentity,
    private val socketBinder: LanAwareNetworkSocketBinder = LanAwareNetworkSocketBinder.Default
) : SyncStorageProvider {

    override val providerId: String = peer.providerId
    override val displayName: String = "${peer.deviceName} (P2P mTLS)"

    private suspend fun openPinnedSocket(): SSLSocket {
        val identity = localIdentityProvider()
        val sslCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(
            identity = identity,
            allowedPeerFingerprintsProvider = { setOf(peer.certSha256Hex) }
        )
        val addr = SmbNetBiosHostResolver.resolveInetAddressFast(peer.host)
        val tcp = socketBinder.connectTcpSocket(addr, peer.port, connectTimeoutMs = 5_000, tier = 1)
        val ssl = try {
            (sslCtx.socketFactory.createSocket(tcp, peer.host, peer.port, true) as SSLSocket).apply {
                soTimeout = 20_000
                startHandshake()
            }
        } catch (t: Throwable) {
            runCatching { tcp.close() }
            throw t
        }
        return ssl
    }

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage = withContext(Dispatchers.IO) {
        val startPath = ExplorerPathUtils.normalizePath(request.parentPathOrId)
        val collected = ArrayList<SyncRemoteItem>()
        val queue = ArrayDeque<String>()
        queue.addLast(startPath)
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            val encoded = URLEncoder.encode(dir, StandardCharsets.UTF_8.name())
            val (_, body) = simpleRequest("GET", "/p2p/v1/list?path=$encoded")
            val arr = ImmichJson.parseObjectOrNull(body)?.array("items") ?: continue
            for (o in arr.objects()) {
                val itemPath = o.nonBlankString("path") ?: continue
                val name = o.nonBlankString("name") ?: itemPath.substringAfterLast('/')
                val isDir = o.boolean("isDir") ?: false
                if (!request.includeHidden && name.startsWith(".")) continue
                val item = SyncRemoteItem(
                    providerId = providerId,
                    remoteId = itemPath,
                    path = itemPath,
                    name = name,
                    kind = if (isDir) SyncItemKind.FOLDER else SyncItemKind.FILE,
                    sizeBytes = o.long("size") ?: 0L,
                    lastModifiedMs = o.long("mtime") ?: 0L,
                    parentIdOrPath = dir
                )
                collected.add(item)
                if (request.recursive && isDir) queue.addLast(itemPath)
            }
        }
        SyncListingPage(items = collected)
    }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? = withContext(Dispatchers.IO) {
        val norm = ExplorerPathUtils.normalizePath(remotePathOrId)
        val encoded = URLEncoder.encode(norm, StandardCharsets.UTF_8.name())
        val (code, body) = simpleRequest("GET", "/p2p/v1/stat?path=$encoded")
        if (code == 404) return@withContext null
        val o = ImmichJson.parseObjectOrNull(body) ?: return@withContext null
        val isDir = o.boolean("isDir") ?: false
        SyncRemoteItem(
            providerId = providerId,
            remoteId = norm,
            path = norm,
            name = o.nonBlankString("name") ?: norm.substringAfterLast('/').ifBlank { "root" },
            kind = if (isDir) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = o.long("size") ?: 0L,
            lastModifiedMs = o.long("mtime") ?: 0L
        )
    }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val norm = ExplorerPathUtils.normalizePath(remotePathOrId)
        val encoded = URLEncoder.encode(norm, StandardCharsets.UTF_8.name())
        openPinnedSocket().use { sock ->
            val req = buildString {
                append("GET /p2p/v1/file?path=$encoded HTTP/1.1\r\n")
                append("Host: ${peer.host}\r\n")
                if (offsetBytes > 0L) append("Range: bytes=$offsetBytes-\r\n")
                append("Connection: close\r\n\r\n")
            }
            sock.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
            sock.outputStream.flush()
            val input = BufferedInputStream(sock.inputStream, 64 * 1024)
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty P2P response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 500
            val headers = readHeaders(input)
            if (code !in 200..299) throw IOException("P2P download failed: HTTP $code")
            val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
            val buf = ByteArray(64 * 1024)
            var readTotal = 0L
            while (!isCancelled()) {
                val n = input.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
                readTotal += n
                onProgress(readTotal + offsetBytes, if (contentLength >= 0L) contentLength + offsetBytes else -1L)
            }
            readTotal
        }
    }

    override suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean
    ): ByteArray = withContext(Dispatchers.IO) {
        if (length <= 0) return@withContext ByteArray(0)
        val norm = ExplorerPathUtils.normalizePath(remotePathOrId)
        val encoded = URLEncoder.encode(norm, StandardCharsets.UTF_8.name())
        val end = offsetBytes + length - 1L
        openPinnedSocket().use { sock ->
            val req = "GET /p2p/v1/file?path=$encoded HTTP/1.1\r\nHost: ${peer.host}\r\nRange: bytes=$offsetBytes-$end\r\nConnection: close\r\n\r\n"
            sock.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
            sock.outputStream.flush()
            val input = BufferedInputStream(sock.inputStream, 64 * 1024)
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty P2P response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 500
            readHeaders(input)
            if (code !in 200..299) throw IOException("P2P range read failed: HTTP $code")
            val out = ByteArrayOutputStream(length)
            val buf = ByteArray(minOf(length, 32 * 1024))
            while (!isCancelled() && out.size() < length) {
                val want = minOf(buf.size, length - out.size())
                val n = input.read(buf, 0, want)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = withContext(Dispatchers.IO) {
        val targetPath = ExplorerPathUtils.joinPath(
            ExplorerPathUtils.normalizePath(metadata.targetParentPathOrId),
            metadata.fileName
        )
        val encoded = URLEncoder.encode(targetPath, StandardCharsets.UTF_8.name())
        val bodyBytes = if (metadata.totalBytes < 0L) input.readBytes() else null
        val contentLen = bodyBytes?.size?.toLong() ?: metadata.totalBytes
        openPinnedSocket().use { sock ->
            val req = "PUT /p2p/v1/file?path=$encoded HTTP/1.1\r\nHost: ${peer.host}\r\nContent-Length: $contentLen\r\nConnection: close\r\n\r\n"
            val os = sock.outputStream
            os.write(req.toByteArray(StandardCharsets.US_ASCII))
            var written = 0L
            if (bodyBytes != null) {
                os.write(bodyBytes)
                written = bodyBytes.size.toLong()
                onProgress(written, contentLen)
            } else {
                val buf = ByteArray(64 * 1024)
                while (!isCancelled()) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    os.write(buf, 0, n)
                    written += n
                    onProgress(written, contentLen)
                }
            }
            os.flush()
            val respIn = BufferedInputStream(sock.inputStream, 8192)
            val statusLine = readAsciiLine(respIn) ?: throw IOException("Empty P2P upload response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 500
            readHeaders(respIn)
            val respBody = respIn.readBytes().toString(StandardCharsets.UTF_8)
            if (code !in 200..299) throw IOException("P2P upload failed: HTTP $code")
            val obj = ImmichJson.parseObjectOrNull(respBody)
            SyncUploadResult(
                item = SyncRemoteItem(
                    providerId = providerId,
                    remoteId = targetPath,
                    path = targetPath,
                    name = metadata.fileName,
                    kind = SyncItemKind.FILE,
                    sizeBytes = obj?.long("size") ?: written,
                    lastModifiedMs = obj?.long("mtime") ?: metadata.lastModifiedMs
                ),
                bytesUploaded = written,
                activeTierLabel = "P2P mTLS"
            )
        }
    }

    override suspend fun createRemoteFolder(parentPathOrId: String, folderName: String): SyncRemoteItem =
        withContext(Dispatchers.IO) {
            val target = ExplorerPathUtils.joinPath(ExplorerPathUtils.normalizePath(parentPathOrId), folderName)
            val encoded = URLEncoder.encode(target, StandardCharsets.UTF_8.name())
            val (code, _) = simpleRequest("POST", "/p2p/v1/mkdir?path=$encoded")
            if (code !in 200..299) throw IOException("P2P mkdir failed: HTTP $code")
            SyncRemoteItem(providerId, target, target, folderName, SyncItemKind.FOLDER)
        }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val norm = ExplorerPathUtils.normalizePath(remotePathOrId)
            val encoded = URLEncoder.encode(norm, StandardCharsets.UTF_8.name())
            val (code, _) = simpleRequest("DELETE", "/p2p/v1/file?path=$encoded")
            code in 200..299
        }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        val (code, body) = simpleRequest("GET", "/p2p/v1/quota")
        if (code !in 200..299) return@withContext null
        val o = ImmichJson.parseObjectOrNull(body) ?: return@withContext null
        val total = o.long("total")?.takeIf { it > 0L }
        val avail = o.long("available")?.takeIf { it >= 0L }
        val used = if (total != null && avail != null) (total - avail).coerceAtLeast(0L) else null
        SyncProviderQuota(usedBytes = used, totalBytes = total, availableBytes = avail)
    }

    private suspend fun simpleRequest(method: String, pathAndQuery: String): Pair<Int, String> {
        val sock = openPinnedSocket()
        return sock.use {
            val req = "$method $pathAndQuery HTTP/1.1\r\nHost: ${peer.host}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            it.outputStream.write(req.toByteArray(StandardCharsets.US_ASCII))
            it.outputStream.flush()
            val input = BufferedInputStream(it.inputStream, 16 * 1024)
            val statusLine = readAsciiLine(input) ?: throw IOException("Empty P2P response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 500
            readHeaders(input)
            val body = input.readBytes().toString(StandardCharsets.UTF_8)
            code to body
        }
    }

    private fun readHeaders(input: BufferedInputStream): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) map[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
        }
        return map
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder(64)
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) break
        }
        return sb.toString()
    }
}
