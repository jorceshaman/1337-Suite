package com.danielsapps.suite1337.core.remote.cloud

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStreamTransfer
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.remote.protocols.RemoteProtocolStorageClient
import com.danielsapps.suite1337.core.remote.protocols.RemoteUploadOutcome
import com.danielsapps.suite1337.core.remote.provider.SyncItemKind
import com.danielsapps.suite1337.core.remote.provider.SyncListingPage
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncProviderQuota
import com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.core.remote.streaming.RemoteRandomAccessSource
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import kotlin.math.min

class CloudHttpException(
    val statusCode: Int,
    override val message: String,
    val responseBody: String = "",
    val retryAfterSeconds: Long? = null
) : IOException(message) {
    val isRetryable: Boolean
        get() = statusCode == 408 || statusCode == 429 || statusCode in 500..599
}

data class CloudHttpBytesResponse(
    val statusCode: Int,
    val headers: Map<String, List<String>>,
    val bodyBytes: ByteArray
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    fun bodyText(): String = bodyBytes.toString(StandardCharsets.UTF_8)
}

class CloudHttpStreamResponse(
    val statusCode: Int,
    val headers: Map<String, List<String>>,
    val bodyStream: InputStream,
    private val closeHandle: Closeable
) : Closeable {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()

    override fun close() {
        runCatching { bodyStream.close() }
        runCatching { closeHandle.close() }
    }
}

/**
 * Pure-Kotlin HTTP/1.1 + TLS client supporting OAuth2 bearer injection, single-flight 401 refresh
 * retry, `429`/`503` `Retry-After` backoff, cross-host redirect handling, and native `PATCH` via
 * raw sockets (avoiding OpenJDK `HttpURLConnection`'s `ProtocolException` on `PATCH`).
 */
class CloudHttpClient(
    private val serverConfigRepository: ServerConfigRepository,
    private val oauthCoordinator: OAuth2PkceCoordinator
) {
    suspend fun requestBytes(
        serviceId: RemoteServiceId,
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        includeBearerAuth: Boolean = true,
        acceptedStatuses: Set<Int> = emptySet(),
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 60_000
    ): CloudHttpBytesResponse = withContext(Dispatchers.IO) {
        var forceRefreshNext = false
        var rejectedToken: String? = null
        var refreshedAfter401 = false
        var attempt = 0
        while (true) {
            val cfg = serverConfigRepository.getConfig(serviceId)
            val token = if (includeBearerAuth) {
                oauthCoordinator.getValidAccessToken(
                    serviceId = serviceId,
                    forceRefresh = forceRefreshNext,
                    rejectedAccessToken = rejectedToken
                )
            } else null
            forceRefreshNext = false
            rejectedToken = null

            val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
            mergedHeaders.putAll(headers)
            if (token != null) {
                mergedHeaders["Authorization"] = "Bearer $token"
            }

            val resp = executeSingleBytes(
                method = method,
                url = url,
                headers = mergedHeaders,
                bodyBytes = bodyBytes,
                pinnedFingerprint = cfg.pinnedHostFingerprint,
                useClassicalTlsFallback = cfg.useClassicalTlsFallback,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs
            )

            if (resp.statusCode == 401 && includeBearerAuth && !refreshedAfter401 && cfg.refreshToken.isNotBlank()) {
                refreshedAfter401 = true
                forceRefreshNext = true
                rejectedToken = token
                continue
            }

            if (resp.statusCode in acceptedStatuses || resp.statusCode in 200..299) {
                return@withContext resp
            }

            val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()
            if ((resp.statusCode == 429 || resp.statusCode == 503) && attempt < MAX_RETRIES) {
                val delayMs = ServiceTransferPolicy.computeBackoffDelayMs(
                    serviceId = serviceId,
                    attempt = attempt,
                    httpStatusCode = resp.statusCode,
                    retryAfterSeconds = retryAfter
                )
                attempt++
                delay(delayMs.coerceAtMost(15_000L))
                continue
            }

            val safeDetail = SensitiveErrorSanitizer.sanitizeMessage(resp.bodyText()).orEmpty()
            throw CloudHttpException(
                statusCode = resp.statusCode,
                message = "${serviceId.displayName} $method failed (HTTP ${resp.statusCode}): $safeDetail",
                responseBody = resp.bodyText(),
                retryAfterSeconds = retryAfter
            )
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    suspend fun openStream(
        serviceId: RemoteServiceId,
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        bodyBytes: ByteArray? = null,
        includeBearerAuth: Boolean = true,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 120_000
    ): CloudHttpStreamResponse = withContext(Dispatchers.IO) {
        var forceRefreshNext = false
        var rejectedToken: String? = null
        var refreshedAfter401 = false
        var attempt = 0
        while (true) {
            val cfg = serverConfigRepository.getConfig(serviceId)
            val token = if (includeBearerAuth) {
                oauthCoordinator.getValidAccessToken(
                    serviceId = serviceId,
                    forceRefresh = forceRefreshNext,
                    rejectedAccessToken = rejectedToken
                )
            } else null
            forceRefreshNext = false
            rejectedToken = null

            val mergedHeaders = LinkedHashMap<String, String>(headers.size + 2)
            mergedHeaders.putAll(headers)
            if (token != null) {
                mergedHeaders["Authorization"] = "Bearer $token"
            }

            val streamResp = executeStreamFollowingRedirects(
                method = method,
                initialUrl = url,
                headers = mergedHeaders,
                bodyBytes = bodyBytes,
                pinnedFingerprint = cfg.pinnedHostFingerprint,
                useClassicalTlsFallback = cfg.useClassicalTlsFallback,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs
            )

            if (streamResp.statusCode == 401 && includeBearerAuth && !refreshedAfter401 && cfg.refreshToken.isNotBlank()) {
                streamResp.close()
                refreshedAfter401 = true
                forceRefreshNext = true
                rejectedToken = token
                continue
            }

            if (streamResp.statusCode in 200..299 || streamResp.statusCode == 206) {
                return@withContext streamResp
            }

            val retryAfter = streamResp.header("Retry-After")?.trim()?.toLongOrNull()
            val errBody = runCatching {
                streamResp.use { s ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < 16 * 1024) {
                        val n = s.bodyStream.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toString(StandardCharsets.UTF_8.name())
                }
            }.getOrDefault("")

            if ((streamResp.statusCode == 429 || streamResp.statusCode == 503) && attempt < MAX_RETRIES) {
                val delayMs = ServiceTransferPolicy.computeBackoffDelayMs(
                    serviceId = serviceId,
                    attempt = attempt,
                    httpStatusCode = streamResp.statusCode,
                    retryAfterSeconds = retryAfter
                )
                attempt++
                delay(delayMs.coerceAtMost(15_000L))
                continue
            }

            val safeDetail = SensitiveErrorSanitizer.sanitizeMessage(errBody).orEmpty()
            throw CloudHttpException(
                statusCode = streamResp.statusCode,
                message = "${serviceId.displayName} stream $method failed (HTTP ${streamResp.statusCode}): $safeDetail",
                responseBody = errBody,
                retryAfterSeconds = retryAfter
            )
        }
        @Suppress("UNREACHABLE_CODE")
        error("Unreachable")
    }

    private fun executeSingleBytes(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): CloudHttpBytesResponse {
        if (method.equals("PATCH", ignoreCase = true)) {
            return executeRawSocketRequest(
                method = "PATCH",
                url = url,
                headers = headers,
                bodyBytes = bodyBytes,
                pinnedFingerprint = pinnedFingerprint,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                useClassicalTlsFallback = useClassicalTlsFallback
            )
        }

        var currentMethod = method.uppercase(Locale.US)
        var currentBody = bodyBytes
        var currentUrl = url
        var redirects = 0
        var activeHeaders = headers
        while (true) {
            var conn: HttpURLConnection? = null
            try {
                conn = openUrlConnection(
                    method = currentMethod,
                    url = currentUrl,
                    headers = activeHeaders,
                    bodyBytes = currentBody,
                    pinnedFingerprint = pinnedFingerprint,
                    connectTimeoutMs = connectTimeoutMs,
                    readTimeoutMs = readTimeoutMs,
                    useClassicalTlsFallback = useClassicalTlsFallback
                )
                if (currentBody != null || currentMethod == "POST" || currentMethod == "PUT") {
                    val payload = currentBody ?: ByteArray(0)
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(payload.size)
                    conn.outputStream.use { out ->
                        if (payload.isNotEmpty()) out.write(payload)
                    }
                }
                val code = conn.responseCode
                val respHeaders = normalizeHeaders(conn.headerFields)
                if (code in setOf(301, 302, 303, 307, 308) && redirects < MAX_REDIRECTS) {
                    val location = respHeaders.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()
                    if (!location.isNullOrBlank()) {
                        val nextUrl = URI(currentUrl).resolve(location).toString()
                        activeHeaders = stripAuthIfCrossHost(currentUrl, nextUrl, activeHeaders)
                        if (code in setOf(301, 302, 303) && currentMethod !in setOf("GET", "HEAD")) {
                            currentMethod = "GET"
                            currentBody = null
                            activeHeaders = activeHeaders.filterKeys {
                                !it.equals("Content-Length", true) && !it.equals("Content-Type", true)
                            }
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                }
                val stream = if (code < 400) {
                    runCatching { conn.inputStream }.getOrNull()
                } else {
                    conn.errorStream
                }
                val bytes = stream?.use { HttpWireReaders.readAllCapped(it) } ?: ByteArray(0)
                return CloudHttpBytesResponse(code, respHeaders, bytes)
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
    }

    private fun executeStreamFollowingRedirects(
        method: String,
        initialUrl: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        pinnedFingerprint: String,
        useClassicalTlsFallback: Boolean = false,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): CloudHttpStreamResponse {
        var currentUrl = initialUrl
        var currentMethod = method.uppercase(Locale.US)
        var currentBody = bodyBytes
        var activeHeaders = headers
        var redirects = 0

        while (true) {
            val conn = openUrlConnection(
                method = currentMethod,
                url = currentUrl,
                headers = activeHeaders,
                bodyBytes = currentBody,
                pinnedFingerprint = pinnedFingerprint,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                useClassicalTlsFallback = useClassicalTlsFallback
            )
            try {
                if (currentBody != null || currentMethod == "POST" || currentMethod == "PUT") {
                    val payload = currentBody ?: ByteArray(0)
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(payload.size)
                    conn.outputStream.use { out ->
                        if (payload.isNotEmpty()) out.write(payload)
                    }
                }
                val code = conn.responseCode
                val respHeaders = normalizeHeaders(conn.headerFields)
                if (code in setOf(301, 302, 303, 307, 308) && redirects < MAX_REDIRECTS) {
                    val location = respHeaders.entries.firstOrNull { it.key.equals("Location", true) }?.value?.firstOrNull()
                    if (!location.isNullOrBlank()) {
                        val nextUrl = URI(currentUrl).resolve(location).toString()
                        runCatching { conn.disconnect() }
                        activeHeaders = stripAuthIfCrossHost(currentUrl, nextUrl, activeHeaders)
                        if (code in setOf(301, 302, 303) && currentMethod !in setOf("GET", "HEAD")) {
                            currentMethod = "GET"
                            currentBody = null
                            activeHeaders = activeHeaders.filterKeys {
                                !it.equals("Content-Length", true) && !it.equals("Content-Type", true)
                            }
                        }
                        currentUrl = nextUrl
                        redirects++
                        continue
                    }
                }
                val stream = if (code < 400) {
                    runCatching { conn.inputStream }.getOrNull() ?: java.io.ByteArrayInputStream(ByteArray(0))
                } else {
                    conn.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0))
                }
                return CloudHttpStreamResponse(
                    statusCode = code,
                    headers = respHeaders,
                    bodyStream = stream,
                    closeHandle = Closeable { runCatching { conn.disconnect() } }
                )
            } catch (t: Throwable) {
                runCatching { conn.disconnect() }
                throw t
            }
        }
    }

    private fun openUrlConnection(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = pinnedFingerprint,
                    useClassicalTlsFallback = useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (bodyBytes != null && headers.keys.none { it.equals("Content-Type", true) }) {
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
    }

    private fun executeRawSocketRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): CloudHttpBytesResponse {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase(Locale.US) ?: "https"
        val host = uri.host ?: throw IOException("Missing host in remote $scheme URL")
        val port = uri.port.takeIf { it > 0 } ?: if (scheme == "https") 443 else 80
        val socket = openRawSocket(scheme, host, port, pinnedFingerprint, connectTimeoutMs, readTimeoutMs, useClassicalTlsFallback)
        return try {
            val out = BufferedOutputStream(socket.getOutputStream(), 16 * 1024)
            val pathPart = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") +
                (uri.rawQuery?.let { "?$it" }.orEmpty())
            val reqHeaders = LinkedHashMap<String, String>()
            reqHeaders["Host"] = if (uri.port > 0) "$host:${uri.port}" else host
            reqHeaders["User-Agent"] = USER_AGENT
            reqHeaders["Connection"] = "close"
            headers.forEach { (k, v) -> reqHeaders[k] = v }
            val payload = bodyBytes ?: ByteArray(0)
            reqHeaders["Content-Length"] = payload.size.toString()
            if (payload.isNotEmpty() && reqHeaders.keys.none { it.equals("Content-Type", true) }) {
                reqHeaders["Content-Type"] = "application/json; charset=utf-8"
            }

            val headBlock = buildString {
                append(method).append(' ').append(pathPart).append(" HTTP/1.1\r\n")
                reqHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("\r\n")
            }
            out.write(headBlock.toByteArray(StandardCharsets.US_ASCII))
            if (payload.isNotEmpty()) {
                out.write(payload)
            }
            out.flush()

            val rawIn = BufferedInputStream(socket.getInputStream(), 16 * 1024)
            val statusLine = HttpWireReaders.readAsciiLine(rawIn) ?: throw EOFException("Empty HTTP response for $method")
            val statusCode = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("Malformed HTTP status line: $statusLine")
            val respHeaders = LinkedHashMap<String, MutableList<String>>()
            while (true) {
                val line = HttpWireReaders.readAsciiLine(rawIn) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim()
                    val value = line.substring(colon + 1).trim()
                    respHeaders.getOrPut(key) { mutableListOf() }.add(value)
                }
            }
            val transferEnc = respHeaders.entries.firstOrNull { it.key.equals("Transfer-Encoding", true) }
                ?.value?.joinToString(",")?.lowercase(Locale.US).orEmpty()
            val contentLength = respHeaders.entries.firstOrNull { it.key.equals("Content-Length", true) }
                ?.value?.firstOrNull()?.toLongOrNull()
            val respBytes = when {
                statusCode == 204 || statusCode == 304 -> ByteArray(0)
                "chunked" in transferEnc -> HttpWireReaders.readChunkedBody(rawIn)
                contentLength != null -> HttpWireReaders.readExactLength(rawIn, contentLength)
                else -> HttpWireReaders.readAllCapped(rawIn)
            }
            CloudHttpBytesResponse(statusCode, respHeaders, respBytes)
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun openRawSocket(
        scheme: String,
        host: String,
        port: Int,
        pinnedFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): Socket {
        val raw = Socket()
        raw.soTimeout = readTimeoutMs
        raw.connect(InetSocketAddress(host, port), connectTimeoutMs)
        if (scheme != "https") return raw

        val rawSsl = RemoteTlsPinning.buildSslSocketFactory(
            pinnedFingerprint = pinnedFingerprint,
            allowUnverifiedSelfSigned = false,
            useClassicalTlsFallback = useClassicalTlsFallback
        )
        return try {
            val sslSocket = rawSsl.createSocket(raw, host, port, true) as SSLSocket
            sslSocket.soTimeout = readTimeoutMs
            val params = sslSocket.sslParameters
            if (host.none { it == ':' } && !host.all { it.isDigit() || it == '.' }) {
                params.serverNames = listOf(SNIHostName(host))
            }
            if (pinnedFingerprint.isBlank()) {
                params.endpointIdentificationAlgorithm = "HTTPS"
            }
            sslSocket.sslParameters = params
            sslSocket.startHandshake()
            if (pinnedFingerprint.isNotBlank()) {
                val pinVerifier = RemoteTlsPinning.buildHostnameVerifier(pinnedFingerprint)
                if (pinVerifier != null && !pinVerifier.verify(host, sslSocket.session)) {
                    throw javax.net.ssl.SSLPeerUnverifiedException("Pinned TLS certificate verification failed for $host")
                }
            } else if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sslSocket.session)) {
                throw javax.net.ssl.SSLPeerUnverifiedException("TLS hostname verification failed for $host")
            }
            sslSocket
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
    }

    private fun stripAuthIfCrossHost(
        previousUrl: String,
        nextUrl: String,
        headers: Map<String, String>
    ): Map<String, String> = stripSensitiveHeadersOnRedirect(previousUrl, nextUrl, headers)

    private fun normalizeHeaders(raw: Map<String?, List<String>>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>(raw.size)
        raw.forEach { (k, v) ->
            if (!k.isNullOrBlank()) {
                out[k] = v
            }
        }
        return out
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_RETRIES = 2

        private const val USER_AGENT = "Suite1337-CloudClient/1.0"

        internal fun stripSensitiveHeadersOnRedirect(
            previousUrl: String,
            nextUrl: String,
            headers: Map<String, String>
        ): Map<String, String> {
            val prevUri = runCatching { URI(previousUrl) }.getOrNull()
            val nextUri = runCatching { URI(nextUrl) }.getOrNull()
            val prevScheme = prevUri?.scheme?.lowercase(Locale.US)
            val nextScheme = nextUri?.scheme?.lowercase(Locale.US)
            val hasSensitiveHeaders = headers.keys.any {
                it.equals("Authorization", ignoreCase = true) ||
                    it.equals("Cookie", ignoreCase = true) ||
                    it.equals("x-api-key", ignoreCase = true)
            }
            if (hasSensitiveHeaders && prevScheme == "https" && nextScheme != "https") {
                throw IOException("Blocked unsafe HTTPS to HTTP redirect downgrade.")
            }
            val prevHost = prevUri?.host
            val nextHost = nextUri?.host
            val prevPort = prevUri?.port?.takeIf { it > 0 } ?: if (prevScheme == "https") 443 else 80
            val nextPort = nextUri?.port?.takeIf { it > 0 } ?: if (nextScheme == "https") 443 else 80
            val isSameOrigin = prevScheme != null &&
                prevScheme == nextScheme &&
                prevHost != null &&
                nextHost != null &&
                prevHost.equals(nextHost, ignoreCase = true) &&
                prevPort == nextPort
            if (isSameOrigin) return headers
            return headers.filterKeys { key ->
                !key.equals("Authorization", ignoreCase = true) &&
                    !key.equals("Cookie", ignoreCase = true) &&
                    !key.equals("x-api-key", ignoreCase = true)
            }
        }
    }
}

class CloudManagedInputStream(
    private val response: CloudHttpStreamResponse,
    private val permit: ServiceTransferPolicy.TransferPermit,
    private val onClosedBytes: (Long) -> Unit
) : FilterInputStream(response.bodyStream) {

    private val bytesRead = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    override fun read(): Int {
        val b = super.read()
        if (b >= 0) bytesRead.incrementAndGet()
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) bytesRead.addAndGet(n.toLong())
        return n
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            runCatching { super.close() }
            runCatching { response.close() }
        } finally {
            runCatching { permit.close() }
            val total = bytesRead.get()
            if (total > 0L) {
                runCatching { onClosedBytes(total) }
            }
        }
    }
}

class CloudSpoolingOutputStream(
    prefix: String,
    private val onCommitFile: suspend (File) -> Unit
) : OutputStream() {

    private val tempFile: File = File.createTempFile(prefix, ".tmp")
    private val fileOut = tempFile.outputStream().buffered()
    private val closed = AtomicBoolean(false)

    override fun write(b: Int) {
        fileOut.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        fileOut.write(b, off, len)
    }

    override fun flush() {
        fileOut.flush()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            fileOut.close()
            runBlocking(Dispatchers.IO) { onCommitFile(tempFile) }
        } finally {
            runCatching { tempFile.delete() }
        }
    }
}

class CloudRangeExplorerRandomAccess(
    override val length: Long,
    private val opener: suspend (offsetBytes: Long) -> InputStream
) : ExplorerRandomAccess {

    private var position = 0L

    override fun seek(position: Long) {
        this.position = position.coerceIn(0L, length.coerceAtLeast(0L))
    }

    override fun read(buffer: ByteArray, offset: Int, byteCount: Int): Int {
        if (byteCount <= 0 || position >= length) return -1
        val stream = runBlocking(Dispatchers.IO) { opener(position) }
        return stream.use { input ->
            var readTotal = 0
            while (readTotal < byteCount) {
                val n = input.read(buffer, offset + readTotal, byteCount - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            if (readTotal <= 0) -1 else {
                position += readTotal
                readTotal
            }
        }
    }

    override fun close() = Unit
}

data class CachedCloudNode(
    val node: ExplorerNode,
    val remoteId: String,
    val driveId: String? = null,
    val etag: String? = null,
    val sha1: String? = null
)

class CloudNodeCache {
    private val entries = ConcurrentHashMap<String, CachedCloudNode>()

    fun put(virtualPath: String, entry: CachedCloudNode) {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        if (entries.size > MAX_ENTRIES) {
            entries.clear()
        }
        entries[norm] = entry
    }

    fun get(virtualPath: String): CachedCloudNode? =
        entries[ExplorerPathUtils.normalizePath(virtualPath)]

    fun invalidatePath(virtualPath: String) {
        val norm = ExplorerPathUtils.normalizePath(virtualPath)
        val prefix = if (norm == "/") "/" else "$norm/"
        entries.keys.removeIf { k -> k == norm || k.startsWith(prefix) }
    }

    fun clear() {
        entries.clear()
    }

    companion object {
        private const val MAX_ENTRIES = 8_192
    }
}

object CloudStreamHelpers {

    fun percentEncode(raw: String): String {
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 'A'.code..'Z'.code) ||
                (c in 'a'.code..'z'.code) ||
                (c in '0'.code..'9'.code) ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (unreserved) {
                sb.append(c.toChar())
            } else {
                sb.append('%')
                sb.append(HEX[(c ushr 4) and 0x0F])
                sb.append(HEX[c and 0x0F])
            }
        }
        return sb.toString()
    }

    fun encodePathSegments(path: String): String {
        val clean = path.trim('/')
        if (clean.isEmpty()) return ""
        return clean.split('/').filter { it.isNotEmpty() }.joinToString("/") { percentEncode(it) }
    }

    suspend fun readChunk(input: InputStream, target: ByteArray): Int {
        var filled = 0
        while (filled < target.size) {
            val n = withContext(Dispatchers.IO) {
                input.read(target, filled, target.size - filled)
            }
            if (n < 0) break
            if (n == 0) continue
            filled += n
        }
        return filled
    }

    suspend fun skipExact(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip.coerceAtLeast(0L)
        val scratch = ByteArray(64 * 1024)
        while (remaining > 0L) {
            val toRead = min(scratch.size.toLong(), remaining).toInt()
            val n = withContext(Dispatchers.IO) { input.read(scratch, 0, toRead) }
            if (n < 0) break
            remaining -= n
        }
    }

    private val HEX = "0123456789ABCDEF".toCharArray()
}

interface CloudDriveStorageClient : RemoteProtocolStorageClient {
    suspend fun listSyncChangesOrChildren(request: SyncListingRequest): SyncListingPage

    suspend fun uploadSyncStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): SyncUploadResult
}

class CloudExplorerFileSystem(
    val client: CloudDriveStorageClient,
    override val mountId: String = client.mountId,
    override val displayName: String = client.defaultDisplayName,
    override val rootPath: String = "/"
) : ExplorerFileSystem {

    override val providerType: ExplorerProviderType = client.providerType

    override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
        withContext(Dispatchers.IO) { client.listDirectory(path, includeHidden) }

    override suspend fun stat(path: String): ExplorerNode? =
        withContext(Dispatchers.IO) { client.stat(path) }

    override suspend fun openInputStream(path: String): InputStream =
        withContext(Dispatchers.IO) { client.openInputStream(path, offsetBytes = 0L) }

    override suspend fun openOutputStream(
        path: String,
        mimeType: String,
        append: Boolean
    ): OutputStream = withContext(Dispatchers.IO) {
        client.openOutputStream(path, mimeType = mimeType, append = append)
    }

    override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
        withContext(Dispatchers.IO) { client.openExplorerRandomAccess(path) }

    override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
        withContext(Dispatchers.IO) { client.createDirectory(parentPath, name) }

    override suspend fun rename(path: String, newName: String): ExplorerNode =
        withContext(Dispatchers.IO) { client.rename(path, newName) }

    override suspend fun moveOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcCloud = sourceFs as? CloudExplorerFileSystem ?: return@withContext null
        client.moveOnServer(srcCloud.client, sourcePath, targetParentPath, targetName, overwrite)
    }

    override suspend fun copyOnServer(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode? = withContext(Dispatchers.IO) {
        val srcCloud = sourceFs as? CloudExplorerFileSystem ?: return@withContext null
        client.copyOnServer(srcCloud.client, sourcePath, targetParentPath, targetName, overwrite, onProgress)
    }

    override suspend fun copyMoveStream(
        sourceFs: ExplorerFileSystem,
        sourcePath: String,
        targetParentPath: String,
        targetName: String?,
        move: Boolean,
        overwrite: Boolean,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit
    ): ExplorerNode = withContext(Dispatchers.IO) {
        val fastPath = if (move) {
            moveOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite)
        } else {
            copyOnServer(sourceFs, sourcePath, targetParentPath, targetName, overwrite, onProgress)
        }
        if (fastPath != null) return@withContext fastPath

        ExplorerStreamTransfer.copyMoveBetweenFileSystems(
            sourceFs = sourceFs,
            sourcePath = sourcePath,
            targetFs = this@CloudExplorerFileSystem,
            targetParentPath = targetParentPath,
            targetName = targetName,
            move = move,
            overwrite = overwrite,
            onProgress = onProgress
        )
    }

    override suspend fun delete(path: String, recursive: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(path, recursive) }

    override suspend fun deleteBatch(paths: List<String>, recursive: Boolean): Int =
        withContext(Dispatchers.IO) {
            val s3 = client as? com.danielsapps.suite1337.core.remote.s3.S3StorageClient
            if (s3 != null) {
                s3.deletePathsBatched(paths, recursive)
            } else {
                var ok = 0
                for (p in paths) {
                    if (client.delete(p, recursive)) ok++
                }
                ok
            }
        }

    override suspend fun getStorageQuota(): ExplorerStorageQuota? =
        withContext(Dispatchers.IO) { client.getStorageQuota() }
}

class CloudSyncStorageProvider(
    private val client: CloudDriveStorageClient,
    override val providerId: String = client.serviceId.id,
    override val displayName: String = client.defaultDisplayName
) : SyncStorageProvider {

    override val remoteServiceId: RemoteServiceId = client.serviceId

    override suspend fun listChangesOrChildren(request: SyncListingRequest): SyncListingPage =
        withContext(Dispatchers.IO) { client.listSyncChangesOrChildren(request) }

    override suspend fun statRemote(remotePathOrId: String): SyncRemoteItem? =
        withContext(Dispatchers.IO) {
            val node = client.stat(remotePathOrId) ?: return@withContext null
            val parent = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
            node.toSyncItem(parent)
        }

    override suspend fun downloadStream(
        remotePathOrId: String,
        output: OutputStream,
        offsetBytes: Long,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesRead: Long, totalBytes: Long) -> Unit
    ): Long = withContext(Dispatchers.IO) {
        val total = client.stat(remotePathOrId)?.sizeBytes ?: -1L
        var downloaded = offsetBytes.coerceAtLeast(0L)
        client.openInputStream(remotePathOrId, offsetBytes = offsetBytes).use { input ->
            val buf = ByteArray(512 * 1024)
            while (true) {
                if (isCancelled()) throw CancellationException("${client.serviceId.displayName} download cancelled")
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                output.write(buf, 0, n)
                downloaded += n
                onProgress(downloaded, total)
            }
            output.flush()
        }
        downloaded
    }

    override suspend fun readWindowBytes(
        remotePathOrId: String,
        offsetBytes: Long,
        length: Int,
        isCancelled: () -> Boolean
    ): ByteArray = withContext(Dispatchers.IO) {
        if (length <= 0 || isCancelled()) return@withContext ByteArray(0)
        val buf = ByteArray(length)
        var filled = 0
        client.openInputStream(remotePathOrId, offsetBytes = offsetBytes.coerceAtLeast(0L)).use { input ->
            while (filled < length) {
                if (isCancelled()) throw CancellationException("${client.serviceId.displayName} window read cancelled")
                val n = input.read(buf, filled, length - filled)
                if (n <= 0) break
                filled += n
            }
        }
        if (filled == buf.size) buf else buf.copyOf(filled)
    }

    override suspend fun uploadStream(
        metadata: SyncUploadMetadata,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): SyncUploadResult = withContext(Dispatchers.IO) {
        client.uploadSyncStream(
            metadata = metadata,
            input = input,
            isCancelled = isCancelled,
            onProgress = onProgress
        )
    }

    override suspend fun createRemoteFolder(parentPathOrId: String, folderName: String): SyncRemoteItem =
        withContext(Dispatchers.IO) {
            val parentPath = ExplorerPathUtils.normalizePath(parentPathOrId.ifBlank { "/" })
            val node = client.createDirectory(parentPath, folderName)
            node.toSyncItem(parentPath)
        }

    override suspend fun deleteRemote(remotePathOrId: String, permanent: Boolean): Boolean =
        withContext(Dispatchers.IO) { client.delete(remotePathOrId, recursive = true) }

    override suspend fun fetchQuota(): SyncProviderQuota? = withContext(Dispatchers.IO) {
        val q = client.getStorageQuota() ?: return@withContext null
        SyncProviderQuota(
            usedBytes = q.usedBytes,
            totalBytes = q.totalBytes,
            availableBytes = q.availableBytes,
            note = "${client.serviceId.displayName} Quota"
        )
    }

    private fun ExplorerNode.toSyncItem(parentPath: String): SyncRemoteItem =
        SyncRemoteItem(
            providerId = providerId,
            remoteId = path,
            path = path,
            name = name,
            kind = if (isDirectory) SyncItemKind.FOLDER else SyncItemKind.FILE,
            sizeBytes = sizeBytes,
            lastModifiedMs = lastModifiedMs,
            createdAtMs = lastModifiedMs,
            mimeType = mimeType,
            parentIdOrPath = parentPath
        )
}
