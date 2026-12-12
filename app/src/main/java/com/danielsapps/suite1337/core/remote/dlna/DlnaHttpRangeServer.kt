package com.danielsapps.suite1337.core.remote.dlna

import android.content.Context
import android.net.Uri
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamResolverRegistry
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

interface DlnaByteRangeSource {
    val contentType: String
    val displayFileName: String
    val totalLengthBytes: Long
    fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?>
}

data class DlnaRegisteredToken(
    val tokenUuid: String,
    val safeFileName: String,
    val source: DlnaByteRangeSource,
    val expiresAtMs: Long
) {
    val routePath: String
        get() = "/dlna/$tokenUuid/$safeFileName"
}

/**
 * Pure-Kotlin registry minting expiring, single-file, cryptographically random UUID routes for
 * DLNA / UPnP streaming. Calling [revokeAll] immediately invalidates every active cast URL.
 */
class DlnaCastTokenRegistry(
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val defaultTtlMs: Long = DEFAULT_TOKEN_TTL_MS
) {
    private val tokens = ConcurrentHashMap<String, DlnaRegisteredToken>()

    fun register(source: DlnaByteRangeSource, ttlMs: Long = defaultTtlMs): DlnaRegisteredToken {
        purgeExpired()
        val tokenUuid = UUID.randomUUID().toString()
        val safeName = sanitizeSegment(source.displayFileName)
        val entry = DlnaRegisteredToken(
            tokenUuid = tokenUuid,
            safeFileName = safeName,
            source = source,
            expiresAtMs = clockMs() + ttlMs.coerceAtLeast(30_000L)
        )
        tokens[tokenUuid] = entry
        return entry
    }

    fun resolve(tokenUuid: String): DlnaRegisteredToken? {
        val entry = tokens[tokenUuid] ?: return null
        if (clockMs() > entry.expiresAtMs) {
            tokens.remove(tokenUuid, entry)
            return null
        }
        return entry
    }

    fun revoke(tokenUuid: String) {
        tokens.remove(tokenUuid)
    }

    fun revokeAll() {
        tokens.clear()
    }

    fun activeCount(): Int {
        purgeExpired()
        return tokens.size
    }

    private fun purgeExpired() {
        val now = clockMs()
        tokens.entries.removeIf { it.value.expiresAtMs < now }
    }

    companion object {
        const val DEFAULT_TOKEN_TTL_MS = 4L * 60L * 60L * 1000L // 4 hours max per cast session

        fun sanitizeSegment(raw: String): String {
            val cleaned = raw
                .substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .trim('_')
            return cleaned.ifBlank { "media.bin" }.take(80)
        }
    }
}

/**
 * Pure-Kotlin ephemeral HTTP/1.1 `Range` server strictly serving registered single-file random-UUID
 * paths (`/dlna/<uuid>/<filename>`). Stays completely stopped until DLNA casting starts and stops
 * immediately when casting ends. Never exposes directory listings or credentials.
 */
class DlnaHttpRangeServer(
    val tokenRegistry: DlnaCastTokenRegistry = DlnaCastTokenRegistry(),
    private val allowLoopbackForTesting: Boolean = false
) {
    @Volatile
    private var running = false

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var boundAddress: InetAddress? = null
        private set

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private var workerPool: ExecutorService? = null

    val isRunning: Boolean get() = running

    @Synchronized
    fun start(bindIp: InetAddress, requestedPort: Int = 0): Int {
        if (running && boundAddress == bindIp) return boundPort
        stop()
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindIp, requestedPort))
        }
        serverSocket = ss
        boundAddress = bindIp
        boundPort = ss.localPort
        running = true
        val pool = Executors.newCachedThreadPool { r ->
            Thread(r, "DlnaRangeWorker").apply { isDaemon = true }
        }
        workerPool = pool

        acceptThread = Thread({
            while (running) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, allowLoopbackForTesting)) {
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                pool.execute { handleClient(client) }
            }
        }, "DlnaRangeAccept").apply {
            isDaemon = true
            start()
        }
        return boundPort
    }

    @Synchronized
    fun stop() {
        running = false
        tokenRegistry.revokeAll()
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientSockets.forEach { runCatching { it.close() } }
        clientSockets.clear()
        workerPool?.shutdownNow()
        workerPool = null
        boundPort = 0
        boundAddress = null
    }

    fun urlFor(token: DlnaRegisteredToken): String {
        val host = boundAddress?.hostAddress ?: "127.0.0.1"
        return "http://$host:$boundPort${token.routePath}"
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val output = socket.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeSimple(output, 400, "Bad Request")
                return
            }
            val method = parts[0].trim().uppercase(Locale.US)
            val rawPath = parts[1].trim().substringBefore('?')
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
            }

            if (method == "OPTIONS") {
                val resp = "HTTP/1.1 200 OK\r\n" +
                    CORS_HEADER_BLOCK +
                    "Allow: GET, HEAD, OPTIONS\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(resp.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                return
            }
            if (method != "GET" && method != "HEAD") {
                writeSimple(output, 405, "Method Not Allowed")
                return
            }

            // Route format strictly `/dlna/<uuid>/<safeFileName>`
            val match = ROUTE_REGEX.matchEntire(rawPath)
            if (match == null) {
                writeSimple(output, 404, "Not Found")
                return
            }
            val uuid = match.groupValues[1]
            val token = tokenRegistry.resolve(uuid)
            if (token == null) {
                writeSimple(output, 404, "Not Found")
                return
            }
            serveToken(method, headers, token, output)
        } catch (_: Throwable) {
            // Peer closed or read timed out
        } finally {
            clientSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun serveToken(
        method: String,
        headers: Map<String, String>,
        token: DlnaRegisteredToken,
        output: OutputStream
    ) {
        val totalLen = token.source.totalLengthBytes
        val rangeHeader = headers["range"]
        var start = 0L
        var end: Long? = if (totalLen > 0L) totalLen - 1L else null
        var isPartial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalLen > 0L) {
            val spec = rangeHeader.substringAfter('=').substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val startStr = spec.substring(0, dash).trim()
                val endStr = spec.substring(dash + 1).trim()
                if (startStr.isEmpty() && endStr.isNotEmpty()) {
                    val suffix = endStr.toLongOrNull()
                    if (suffix != null && suffix > 0L) {
                        start = (totalLen - suffix).coerceAtLeast(0L)
                        end = totalLen - 1L
                        isPartial = true
                    }
                } else {
                    val parsedStart = startStr.toLongOrNull()
                    val parsedEnd = endStr.toLongOrNull()
                    if (parsedStart != null) {
                        start = parsedStart
                        end = (parsedEnd ?: (totalLen - 1L)).coerceAtMost(totalLen - 1L)
                        isPartial = true
                    }
                }
            }
            if (isPartial && (start < 0L || start >= totalLen || (end != null && end < start))) {
                val resp = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    CORS_HEADER_BLOCK +
                    "Content-Range: bytes */$totalLen\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
                output.write(resp.toByteArray(StandardCharsets.US_ASCII))
                output.flush()
                return
            }
        }

        val contentLen = if (end != null && totalLen > 0L) (end - start + 1L) else -1L
        val statusLine = if (isPartial) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
        val headerBlock = buildString {
            append(statusLine).append("\r\n")
            append(CORS_HEADER_BLOCK)
            append("Content-Type: ").append(token.source.contentType).append("\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("transferMode.dlna.org: Streaming\r\n")
            append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n")
            if (isPartial && end != null && totalLen > 0L) {
                append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(totalLen).append("\r\n")
            }
            if (contentLen >= 0L) {
                append("Content-Length: ").append(contentLen).append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(headerBlock.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
        if (method == "HEAD") return

        val (stream, extraCloseable) = token.source.openRange(start, end)
        try {
            stream.use { input ->
                val buf = ByteArray(64 * 1024)
                var remaining = if (contentLen >= 0L) contentLen else Long.MAX_VALUE
                while (remaining > 0L && running) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val read = input.read(buf, 0, toRead)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                }
                output.flush()
            }
        } finally {
            runCatching { extraCloseable?.close() }
        }
    }

    private fun writeSimple(output: OutputStream, statusCode: Int, reason: String) {
        val resp = "HTTP/1.1 $statusCode $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(resp.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val ch = input.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.deleteCharAt(sb.length - 1)
                return sb.toString()
            }
            sb.append(ch.toChar())
        }
        return sb.toString()
    }

    companion object {
        private val ROUTE_REGEX = Regex("^/dlna/([0-9a-fA-F\\-]{36})/([^/]+)$")
        const val CORS_HEADER_BLOCK =
            "Access-Control-Allow-Origin: *\r\n" +
                "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                "Access-Control-Allow-Headers: Range, Content-Type, Origin, Accept\r\n" +
                "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n"
    }
}

// ---- Concrete Byte-Range Sources ----

class FileRangeSource(
    private val file: File,
    override val contentType: String,
    override val displayFileName: String = file.name
) : DlnaByteRangeSource {
    override val totalLengthBytes: Long get() = file.length()

    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val raf = RandomAccessFile(file, "r")
        raf.seek(startInclusive.coerceAtLeast(0L))
        val stream = object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) == 1) b[0].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int = raf.read(b, off, len)

            override fun close() = raf.close()
        }
        return stream to raf
    }
}

class ContentUriRangeSource(
    private val context: Context,
    private val uri: Uri,
    override val contentType: String,
    override val displayFileName: String,
    knownSizeBytes: Long
) : DlnaByteRangeSource {
    override val totalLengthBytes: Long = if (knownSizeBytes > 0L) {
        knownSizeBytes
    } else {
        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
    }

    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open local media stream.")
        if (startInclusive > 0L) {
            var remaining = startInclusive
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    if (stream.read() == -1) break
                    remaining -= 1L
                }
            }
        }
        return stream to null
    }
}

class RemoteMountRangeSource(
    private val remoteUri: String,
    override val contentType: String,
    override val displayFileName: String,
    override val totalLengthBytes: Long
) : DlnaByteRangeSource {
    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val stream = RemoteStreamResolverRegistry.openDirectInputStream(remoteUri, startInclusive)
            ?: throw IOException("Unable to open remote share stream for DLNA.")
        return stream to null
    }
}

class AuthenticatedHttpProxyRangeSource(
    private val remoteUrl: String,
    private val headers: Map<String, String>,
    override val contentType: String,
    override val displayFileName: String,
    knownSizeBytes: Long = -1L
) : DlnaByteRangeSource {
    @Volatile
    private var discoveredLen: Long = knownSizeBytes

    override val totalLengthBytes: Long
        get() = discoveredLen

    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val conn = (URL(remoteUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 8_000
            readTimeout = 30_000
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (startInclusive > 0L || endInclusive != null) {
                val range = if (endInclusive != null) "bytes=$startInclusive-$endInclusive" else "bytes=$startInclusive-"
                setRequestProperty("Range", range)
            }
        }
        val code = conn.responseCode
        if (code !in setOf(200, 206)) {
            runCatching { conn.disconnect() }
            throw IOException("Upstream proxy stream returned HTTP $code")
        }
        val contentRange = conn.getHeaderField("Content-Range")
        if (!contentRange.isNullOrBlank() && '/' in contentRange) {
            contentRange.substringAfterLast('/').toLongOrNull()?.let { discoveredLen = it }
        } else if (code == 200 && conn.contentLengthLong > 0L) {
            discoveredLen = conn.contentLengthLong
        }
        val closer = Closeable { runCatching { conn.disconnect() } }
        return conn.inputStream to closer
    }
}

class ByteArrayRangeSource(
    private val bytes: ByteArray,
    override val contentType: String,
    override val displayFileName: String
) : DlnaByteRangeSource {
    override val totalLengthBytes: Long get() = bytes.size.toLong()

    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val start = startInclusive.coerceIn(0L, bytes.size.toLong()).toInt()
        val endExcl = ((endInclusive ?: (bytes.size - 1L)) + 1L).coerceIn(start.toLong(), bytes.size.toLong()).toInt()
        val len = (endExcl - start).coerceAtLeast(0)
        return ByteArrayInputStream(bytes, start, len) to null
    }
}

class ExplorerRandomAccessRangeSource(
    private val openHandle: () -> ExplorerRandomAccess,
    override val contentType: String,
    override val displayFileName: String,
    knownSizeBytes: Long = -1L
) : DlnaByteRangeSource {
    @Volatile
    private var discoveredLen: Long = knownSizeBytes

    override val totalLengthBytes: Long
        get() = discoveredLen

    override fun openRange(startInclusive: Long, endInclusive: Long?): Pair<InputStream, Closeable?> {
        val handle = openHandle()
        if (handle.length >= 0L) discoveredLen = handle.length
        handle.seek(startInclusive.coerceAtLeast(0L))
        val stream = object : InputStream() {
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) == 1) b[0].toInt() and 0xFF else -1
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int = handle.read(b, off, len)

            override fun close() {
                runCatching { handle.close() }
            }
        }
        return stream to Closeable { runCatching { handle.close() } }
    }
}
