package com.danielsapps.suite1337.core.remote.localsend

import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.SelfSignedTlsCertificateManager
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLServerSocket

fun interface IncomingLocalSendFileSink {
    suspend fun saveStream(
        fileDto: LocalSendFileDto,
        sanitizedName: String,
        input: InputStream,
        expectedBytes: Long,
        onBytesRead: (Long) -> Unit
    )
}

/**
 * Ephemeral embedded LocalSend v2.1 HTTP/1.1 receiver (TLS via in-memory Bouncy Castle self-signed
 * certificate so the FTPS keystore in `SecretVault` is never touched). Bound strictly while
 * **Receive Mode** is active and closed deterministically on [stop].
 */
class LocalSendEmbeddedServer(
    private val aliasProvider: () -> String,
    private val deviceModel: String?,
    private val expectedPinProvider: () -> String?,
    private val incomingFileSink: IncomingLocalSendFileSink,
    private val onPeerRegistered: (peerIp: String, dto: LocalSendRegisterDto) -> Unit = { _, _ -> },
    private val onPromptIncoming: suspend (IncomingLocalSendPrompt) -> Boolean,
    private val onSessionCancelled: (sessionId: String) -> Unit = {},
    private val onTransferProgress: (fileName: String, percent: Int) -> Unit = { _, _ -> },
    private val onSessionCompleted: (fileCount: Int) -> Unit = {},
    private val onActivity: () -> Unit = {},
    private val allowLoopbackForTesting: Boolean = false
) {
    private data class ActiveSession(
        val sessionId: String,
        val filesById: Map<String, Pair<LocalSendFileDto, String>>,
        val tokensByFileId: Map<String, String>,
        val completedFileIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
    )

    private var serverSocket: ServerSocket? = null
    private var serverScope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private val activeSessions = ConcurrentHashMap<String, ActiveSession>()
    private val secureRandom = SecureRandom()

    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var boundPort: Int = LOCALSEND_DEFAULT_PORT
        private set

    @Volatile
    var protocol: String = "https"
        private set

    @Volatile
    var fingerprintHex64: String = ""
        private set

    @Volatile
    var fingerprintColonHex: String = ""
        private set

    @Synchronized
    fun start(
        preferredPort: Int = LOCALSEND_DEFAULT_PORT,
        useTls: Boolean = true,
        lanIpv4: String? = null
    ): Int {
        if (isRunning) return boundPort

        val socket: ServerSocket = if (useTls) {
            val tls = SelfSignedTlsCertificateManager.generateInMemory(lanIpv4 ?: "127.0.0.1")
            fingerprintColonHex = tls.summary.sha256Fingerprint
            fingerprintHex64 = LocalSendFingerprintFormatter.normalizeHex64(tls.summary.sha256Fingerprint)
            protocol = "https"
            val factory = tls.sslContext.serverSocketFactory
            bindWithFallback(preferredPort) { port ->
                (factory.createServerSocket() as SSLServerSocket).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            }
        } else {
            fingerprintColonHex = ""
            fingerprintHex64 = LocalSendFingerprintFormatter.bytesToLowerHex(ByteArray(32).also(secureRandom::nextBytes))
            protocol = "http"
            bindWithFallback(preferredPort) { port ->
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            }
        }

        serverSocket = socket
        boundPort = socket.localPort
        isRunning = true

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        serverScope = scope
        acceptJob = scope.launch {
            while (isRunning && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (!isRunning || socket.isClosed) break else continue
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, allowLoopbackForTesting)) {
                    runCatching { client.close() }
                    continue
                }
                scope.launch {
                    handleClient(client)
                }
            }
        }
        return boundPort
    }

    @Synchronized
    fun stop() {
        isRunning = false
        activeSessions.clear()
        runCatching { acceptJob?.cancel() }
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { serverScope?.cancel() }
        serverScope = null
    }

    private fun bindWithFallback(preferredPort: Int, creator: (Int) -> ServerSocket): ServerSocket {
        if (preferredPort > 0) {
            runCatching { return creator(preferredPort) }
        }
        return creator(0)
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = CLIENT_SO_TIMEOUT_MS
            val input = BufferedInputStream(sock.getInputStream(), IO_BUFFER_BYTES)
            val output = sock.getOutputStream()
            val peerIp = sock.inetAddress?.hostAddress.orEmpty()

            try {
                val requestLine = readAsciiLine(input) ?: return
                val parts = requestLine.split(' ')
                if (parts.size < 2) {
                    writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid request line"}""")
                    return
                }
                val method = parts[0].uppercase(Locale.US)
                val fullTarget = parts[1]
                val path = fullTarget.substringBefore('?')
                val queryParams = parseQueryParams(fullTarget.substringAfter('?', ""))

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val sep = line.indexOf(':')
                    if (sep > 0) {
                        headers[line.substring(0, sep).trim().lowercase(Locale.US)] =
                            line.substring(sep + 1).trim()
                    }
                }

                val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                val contentLength = headers["content-length"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L

                when {
                    method == "GET" && path == "/api/localsend/v2/info" -> {
                        val dto = buildLocalInfoDto()
                        writeJsonResponse(output, 200, "OK", dto.toJsonString())
                    }

                    method == "POST" && path == "/api/localsend/v2/register" -> {
                        val body = readBoundedBodyString(input, contentLength, isChunked, MAX_JSON_BODY_BYTES)
                        val dto = LocalSendRegisterDto.fromJsonString(body)
                        if (dto == null) {
                            writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid register payload"}""")
                        } else {
                            if (dto.fingerprint != fingerprintHex64) {
                                onPeerRegistered(peerIp, dto)
                            }
                            writeJsonResponse(output, 200, "OK", buildLocalInfoDto().toJsonString())
                        }
                    }

                    method == "POST" && path == "/api/localsend/v2/prepare-upload" -> {
                        handlePrepareUpload(peerIp, queryParams, input, contentLength, isChunked, output)
                    }

                    method == "POST" && path == "/api/localsend/v2/upload" -> {
                        handleUpload(queryParams, input, contentLength, isChunked, output)
                    }

                    method == "POST" && path == "/api/localsend/v2/cancel" -> {
                        val sessionId = queryParams["sessionId"].orEmpty()
                        if (sessionId.isNotEmpty()) {
                            activeSessions.remove(sessionId)
                            onSessionCancelled(sessionId)
                        }
                        writeJsonResponse(output, 200, "OK", "{}")
                    }

                    else -> {
                        writeJsonResponse(output, 404, "Not Found", """{"message":"Unknown endpoint"}""")
                    }
                }
            } catch (_: CancellationException) {
                // Server stopped
            } catch (_: Throwable) {
                runCatching {
                    writeJsonResponse(output, 500, "Internal Server Error", """{"message":"Transfer error"}""")
                }
            }
        }
    }

    private suspend fun handlePrepareUpload(
        peerIp: String,
        queryParams: Map<String, String>,
        input: InputStream,
        contentLength: Long,
        isChunked: Boolean,
        output: OutputStream
    ) {
        onActivity()
        val expectedPin = expectedPinProvider()?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedPin != null) {
            val suppliedPin = queryParams["pin"].orEmpty()
            if (!LocalSendFingerprintFormatter.constantTimeEquals(expectedPin, suppliedPin)) {
                writeJsonResponse(output, 401, "Unauthorized", """{"message":"PIN required"}""")
                return
            }
        }

        val rawBody = readBoundedBodyString(input, contentLength, isChunked, MAX_JSON_BODY_BYTES)
        val req = LocalSendPrepareUploadRequest.fromJsonString(rawBody)
        if (req == null) {
            writeJsonResponse(output, 400, "Bad Request", """{"message":"Invalid prepare-upload payload"}""")
            return
        }

        val sanitizedMap = LinkedHashMap<String, Pair<LocalSendFileDto, String>>()
        try {
            req.files.forEach { (key, dto) ->
                val safeName = LocalSendFilenameSanitizer.sanitizeOrReject(dto.fileName)
                sanitizedMap[key] = dto to safeName
            }
        } catch (se: SecurityException) {
            val msg = ImmichJson.stringify(ImmichJson.obj("message" to (se.message ?: "Invalid filename")))
            writeJsonResponse(output, 400, "Bad Request", msg)
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val prompt = IncomingLocalSendPrompt(
            sessionId = sessionId,
            senderAlias = req.info.alias,
            senderModel = req.info.deviceModel ?: req.info.deviceType,
            senderIp = peerIp,
            senderFingerprint = req.info.fingerprint,
            files = sanitizedMap.values.map { (dto, safeName) -> dto.copy(fileName = safeName) }
        )

        val accepted = withTimeoutOrNull(PROMPT_TIMEOUT_MS) {
            onPromptIncoming(prompt)
        } ?: false

        if (!accepted) {
            writeJsonResponse(output, 403, "Forbidden", """{"message":"Rejected by user"}""")
            return
        }

        val tokenMap = LinkedHashMap<String, String>()
        sanitizedMap.keys.forEach { fileId ->
            val tokenBytes = ByteArray(16).also(secureRandom::nextBytes)
            tokenMap[fileId] = LocalSendFingerprintFormatter.bytesToLowerHex(tokenBytes)
        }
        activeSessions[sessionId] = ActiveSession(
            sessionId = sessionId,
            filesById = sanitizedMap,
            tokensByFileId = tokenMap
        )
        onActivity()
        val response = LocalSendPrepareUploadResponse(sessionId = sessionId, files = tokenMap)
        writeJsonResponse(output, 200, "OK", response.toJsonString())
    }

    private suspend fun handleUpload(
        queryParams: Map<String, String>,
        input: InputStream,
        contentLength: Long,
        isChunked: Boolean,
        output: OutputStream
    ) {
        onActivity()
        val sessionId = queryParams["sessionId"].orEmpty()
        val fileId = queryParams["fileId"].orEmpty()
        val suppliedToken = queryParams["token"].orEmpty()

        val session = activeSessions[sessionId]
        val expectedToken = session?.tokensByFileId?.get(fileId)
        val fileEntry = session?.filesById?.get(fileId)
        if (session == null || expectedToken == null || fileEntry == null ||
            !LocalSendFingerprintFormatter.constantTimeEquals(expectedToken, suppliedToken)
        ) {
            writeJsonResponse(output, 403, "Forbidden", """{"message":"Invalid session token"}""")
            return
        }

        val (fileDto, safeName) = fileEntry
        val expectedBytes = fileDto.size.coerceAtLeast(0L)
        val bodyStream: InputStream = if (isChunked) {
            ChunkedTransferInputStream(input, expectedBytes + 1024L)
        } else {
            BoundedInputStream(input, contentLength.coerceAtMost(expectedBytes))
        }

        var lastPercent = -1
        incomingFileSink.saveStream(
            fileDto = fileDto,
            sanitizedName = safeName,
            input = bodyStream,
            expectedBytes = expectedBytes,
            onBytesRead = { read ->
                val pct = if (expectedBytes > 0L) ((read * 100L) / expectedBytes).toInt().coerceIn(0, 100) else 100
                if (pct != lastPercent) {
                    lastPercent = pct
                    onTransferProgress(safeName, pct)
                }
            }
        )
        onActivity()
        session.completedFileIds += fileId
        writeJsonResponse(output, 200, "OK", "{}")

        if (session.completedFileIds.size >= session.filesById.size) {
            activeSessions.remove(sessionId)
            onSessionCompleted(session.completedFileIds.size)
        }
    }

    private fun buildLocalInfoDto(): LocalSendInfoDto = LocalSendInfoDto(
        alias = aliasProvider().ifBlank { "1337 Suite" },
        version = LOCALSEND_PROTOCOL_VERSION,
        deviceModel = deviceModel,
        deviceType = "mobile",
        fingerprint = fingerprintHex64,
        download = false
    )

    private fun readAsciiLine(input: InputStream): String? {
        val out = ByteArrayOutputStream(128)
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString(StandardCharsets.ISO_8859_1.name())
            }
            if (b == '\n'.code) {
                val raw = out.toByteArray()
                val end = if (prev == '\r'.code && raw.isNotEmpty()) raw.size - 1 else raw.size
                return String(raw, 0, end, StandardCharsets.ISO_8859_1)
            }
            if (out.size() >= MAX_HEADER_LINE_BYTES) {
                throw IOException("HTTP header line too long")
            }
            out.write(b)
            prev = b
        }
    }

    private fun readBoundedBodyString(
        input: InputStream,
        contentLength: Long,
        isChunked: Boolean,
        maxBytes: Long
    ): String {
        val stream = if (isChunked) {
            ChunkedTransferInputStream(input, maxBytes)
        } else {
            if (contentLength > maxBytes) throw IOException("JSON payload too large")
            BoundedInputStream(input, contentLength)
        }
        val out = ByteArrayOutputStream(contentLength.coerceIn(0L, 65_536L).toInt())
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) throw IOException("JSON payload exceeded limit")
            out.write(buf, 0, n)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun writeJsonResponse(output: OutputStream, status: Int, reason: String, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.ISO_8859_1)
        output.write(header)
        output.write(bodyBytes)
        output.flush()
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val sep = pair.indexOf('=')
            val key = if (sep >= 0) pair.substring(0, sep) else pair
            val value = if (sep >= 0) pair.substring(sep + 1) else ""
            runCatching {
                result[URLDecoder.decode(key, StandardCharsets.UTF_8.name())] =
                    URLDecoder.decode(value, StandardCharsets.UTF_8.name())
            }
        }
        return result
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private var remaining: Long
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n > 0) remaining -= n.toLong()
            return n
        }
    }

    private class ChunkedTransferInputStream(
        private val delegate: InputStream,
        private val maxTotalBytes: Long
    ) : InputStream() {
        private var chunkRemaining = 0L
        private var finished = false
        private var totalRead = 0L

        override fun read(): Int {
            val single = ByteArray(1)
            return if (read(single, 0, 1) == 1) single[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (finished) return -1
            while (chunkRemaining <= 0L) {
                val sizeLine = readLineSimple() ?: run {
                    finished = true
                    return -1
                }
                val clean = sizeLine.substringBefore(';').trim()
                val size = clean.toLongOrNull(16) ?: throw IOException("Invalid chunk size")
                if (size == 0L) {
                    finished = true
                    return -1
                }
                chunkRemaining = size
            }
            val toRead = minOf(len.toLong(), chunkRemaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n <= 0) {
                finished = true
                return -1
            }
            chunkRemaining -= n.toLong()
            totalRead += n.toLong()
            if (totalRead > maxTotalBytes) throw IOException("Chunked stream exceeded limit")
            if (chunkRemaining == 0L) {
                // Consume trailing CRLF after chunk payload
                readLineSimple()
            }
            return n
        }

        private fun readLineSimple(): String? {
            val buf = ByteArrayOutputStream(32)
            while (true) {
                val c = delegate.read()
                if (c == -1) return if (buf.size() == 0) null else buf.toString(StandardCharsets.ISO_8859_1.name())
                if (c == '\n'.code) {
                    val arr = buf.toByteArray()
                    val end = if (arr.isNotEmpty() && arr.last() == '\r'.code.toByte()) arr.size - 1 else arr.size
                    return String(arr, 0, end, StandardCharsets.ISO_8859_1)
                }
                buf.write(c)
            }
        }
    }

    companion object {
        const val IO_BUFFER_BYTES = 64 * 1024
        private const val MAX_HEADER_LINE_BYTES = 8 * 1024
        private const val MAX_JSON_BODY_BYTES = 2 * 1024 * 1024L
        private const val CLIENT_SO_TIMEOUT_MS = 60_000
        private const val PROMPT_TIMEOUT_MS = 90_000L
    }
}
