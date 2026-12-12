package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.network.LanAwareNetworkSocketBinder
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.USER_AGENT
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.applyAuthHeader
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildHostHeader
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildRequestTarget
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildTargetUrl
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.isIpLiteral
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.security.SensitiveErrorSanitizer
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import kotlin.math.min

/**
 * Low-level HTTP/1.1 + TLS framing for WebDAV verbs (`PROPFIND`, `MKCOL`, `MOVE`, `COPY`, `LOCK`).
 */
internal object WebDavHttpTransport {

    fun executePropfindStream(
        url: String,
        depth: String,
        xmlBody: String,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        onResponse: (hrefPath: String, displayName: String?, isCollection: Boolean, contentLength: Long, lastModifiedMs: Long) -> Unit
    ) {
        executeHttp(
            method = "PROPFIND",
            url = url,
            headers = mapOf(
                "Depth" to depth,
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            bodyBytes = xmlBody.toByteArray(StandardCharsets.UTF_8),
            config = config,
            isLocalTier = isLocalTier
        ).use { resp ->
            if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
                val errBody = runCatching { resp.readAllBytesAndClose(4096).decodeToString() }.getOrDefault("")
                val safeErr = SensitiveErrorSanitizer.sanitizeMessage(errBody).orEmpty()
                throw WebDavStorageClient.DavHttpStatusException(
                    resp.statusCode,
                    "WebDAV PROPFIND failed (${resp.statusCode}): $safeErr"
                )
            }
            WebDavXmlAndHelpers.parseMultiStatusStream(resp.bodyStream, onResponse)
        }
    }

    fun executePropfind(
        url: String,
        depth: String,
        xmlBody: String,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        onEntryParsed: ((Int) -> Unit)? = null
    ): List<WebDavStorageClient.DavPropEntry> {
        executeHttp(
            method = "PROPFIND",
            url = url,
            headers = mapOf(
                "Depth" to depth,
                "Content-Type" to "application/xml; charset=utf-8"
            ),
            bodyBytes = xmlBody.toByteArray(StandardCharsets.UTF_8),
            config = config,
            isLocalTier = isLocalTier
        ).use { resp ->
            if (resp.statusCode != 207 && resp.statusCode !in 200..299) {
                val errBody = runCatching { resp.readAllBytesAndClose(4096).decodeToString() }.getOrDefault("")
                val safeErr = SensitiveErrorSanitizer.sanitizeMessage(errBody).orEmpty()
                throw WebDavStorageClient.DavHttpStatusException(
                    resp.statusCode,
                    "WebDAV PROPFIND failed (${resp.statusCode}): $safeErr"
                )
            }
            val xml = resp.readAllBytesAndClose()
            return WebDavXmlAndHelpers.parseExtendedMultiStatusXml(xml, onEntryParsed = onEntryParsed)
        }
    }

    fun executeHttp(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        redirectsRemaining: Int = 3,
        includeConfigAuth: Boolean = true
    ): WebDavHttpResponseHead {
        val uri = URI(url)
        val socket = openSocketForUri(uri, config.pinnedHostFingerprint, isLocalTier, config.useClassicalTlsFallback)
        try {
            val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
            val reqHeaders = LinkedHashMap<String, String>()
            reqHeaders["Host"] = buildHostHeader(uri)
            if (includeConfigAuth) {
                applyAuthHeader(reqHeaders, config)
            }
            reqHeaders["User-Agent"] = USER_AGENT
            reqHeaders["Connection"] = "close"
            headers.forEach { (k, v) -> reqHeaders[k] = v }
            if (bodyBytes != null) {
                reqHeaders["Content-Length"] = bodyBytes.size.toString()
            } else if (method.equals("PUT", ignoreCase = true) || method.equals("POST", ignoreCase = true)) {
                reqHeaders.putIfAbsent("Content-Length", "0")
            }

            val reqHead = buildString {
                append(method).append(' ').append(buildRequestTarget(uri)).append(" HTTP/1.1\r\n")
                reqHeaders.forEach { (k, v) ->
                    append(k).append(": ").append(v).append("\r\n")
                }
                append("\r\n")
            }
            out.write(reqHead.toByteArray(StandardCharsets.US_ASCII))
            if (bodyBytes != null && bodyBytes.isNotEmpty()) {
                out.write(bodyBytes)
            }
            out.flush()

            val head = readHttpResponseHead(socket, method = method)
            if (head.statusCode in setOf(301, 302, 307, 308) && redirectsRemaining > 0) {
                val location = head.header("Location")
                head.close()
                if (!location.isNullOrBlank()) {
                    val resolvedRedirectUri = uri.resolve(location)
                    val resolvedRedirect = resolvedRedirectUri.toString()
                    val originScheme = uri.scheme?.lowercase(Locale.US).orEmpty()
                    val targetScheme = resolvedRedirectUri.scheme?.lowercase(Locale.US).orEmpty()
                    if ((originScheme == "https" || originScheme == "davs") &&
                        targetScheme != "https" && targetScheme != "davs"
                    ) {
                        throw IOException("Blocked unsafe HTTPS to HTTP redirect downgrade on WebDAV")
                    }
                    val originPort = uri.port.takeIf { it > 0 } ?: if (originScheme == "https" || originScheme == "davs") 443 else 80
                    val targetPort = resolvedRedirectUri.port.takeIf { it > 0 } ?: if (targetScheme == "https" || targetScheme == "davs") 443 else 80
                    val sameOrigin = originScheme == targetScheme &&
                        uri.host != null &&
                        resolvedRedirectUri.host != null &&
                        uri.host.equals(resolvedRedirectUri.host, ignoreCase = true) &&
                        originPort == targetPort
                    val safeForwardHeaders = if (sameOrigin) {
                        headers
                    } else {
                        headers.filterKeys {
                            !it.equals("Authorization", ignoreCase = true) &&
                                !it.equals("Cookie", ignoreCase = true)
                        }
                    }
                    return executeHttp(
                        method = method,
                        url = resolvedRedirect,
                        headers = safeForwardHeaders,
                        bodyBytes = bodyBytes,
                        config = config,
                        isLocalTier = isLocalTier,
                        redirectsRemaining = redirectsRemaining - 1,
                        includeConfigAuth = includeConfigAuth && sameOrigin
                    )
                }
            }
            return head
        } catch (t: Throwable) {
            runCatching { socket.close() }
            throw t
        }
    }

    fun ensureRemoteParentDirs(
        spec: WebDavEndpointSpec,
        virtualPath: String,
        includeTarget: Boolean,
        config: RemoteServiceConfig,
        isLocalTier: Boolean
    ) {
        val norm = ExplorerPathUtils.normalizePath(virtualPath).trim('/')
        if (norm.isBlank()) return
        val segments = norm.split('/').filter { it.isNotBlank() }
        val count = if (includeTarget) segments.size else (segments.size - 1).coerceAtLeast(0)
        var running = ""
        for (i in 0 until count) {
            running += "/${segments[i]}"
            val colUrl = buildTargetUrl(spec, running, trailingSlash = true)
            executeHttp(
                method = "MKCOL",
                url = colUrl,
                headers = emptyMap(),
                bodyBytes = null,
                config = config,
                isLocalTier = isLocalTier
            ).use { resp ->
                if (resp.statusCode !in 200..299 && resp.statusCode != 405) {
                    if (resp.statusCode == 403 || resp.statusCode == 409) {
                        throw WebDavStorageClient.DavHttpStatusException(
                            resp.statusCode,
                            "MKCOL failed (${resp.statusCode}) at $running"
                        )
                    }
                }
            }
        }
    }

    fun openSocketForUri(
        uri: URI,
        pinnedFingerprint: String,
        isLocalTier: Boolean,
        useClassicalTlsFallback: Boolean = false
    ): Socket {
        val scheme = uri.scheme?.lowercase().orEmpty()
        val isTls = scheme == "https" || scheme == "davs"
        val host = RemoteEndpointHelper.extractUriHost(uri.toString())
            ?: throw IOException("Missing host in WebDAV URI.")
        val port = when {
            uri.port in 1..65535 -> uri.port
            isTls -> 443
            else -> 80
        }
        val connectTimeoutMs = if (isLocalTier) 4_000 else 10_000
        val readTimeoutMs = if (isLocalTier) 20_000 else 35_000

        val targetAddr = SmbNetBiosHostResolver.resolveInetAddressFast(host)
        val tcpSocket = LanAwareNetworkSocketBinder.Default.connectTcpSocket(
            targetAddress = targetAddr,
            port = port,
            connectTimeoutMs = connectTimeoutMs,
            tier = if (isLocalTier) 1 else 2
        )
        tcpSocket.soTimeout = readTimeoutMs
        if (!isTls) return tcpSocket

        val pin = pinnedFingerprint.trim()
        val sslFactory = RemoteTlsPinning.buildSslSocketFactory(
            pinnedFingerprint = pin,
            allowUnverifiedSelfSigned = false,
            useClassicalTlsFallback = useClassicalTlsFallback
        )
        val sslSocket = sslFactory.createSocket(tcpSocket, host, port, true) as SSLSocket
        try {
            val params = sslSocket.sslParameters
            if (!isIpLiteral(host)) {
                runCatching { params.serverNames = listOf(SNIHostName(host)) }
            }
            if (pin.isEmpty()) {
                params.endpointIdentificationAlgorithm = "HTTPS"
            }
            sslSocket.sslParameters = params
            sslSocket.soTimeout = readTimeoutMs
            sslSocket.startHandshake()

            if (pin.isNotEmpty()) {
                val verifier = RemoteTlsPinning.buildHostnameVerifier(pin)
                if (verifier != null && !verifier.verify(host, sslSocket.session)) {
                    throw IOException("WebDAV pinned certificate verification failed for $host")
                }
            } else {
                val verified = HttpsURLConnection.getDefaultHostnameVerifier().verify(host, sslSocket.session)
                if (!verified) {
                    throw IOException("WebDAV TLS hostname verification failed for $host")
                }
            }
            return sslSocket
        } catch (t: Throwable) {
            runCatching { sslSocket.close() }
            throw t
        }
    }

    fun readHttpResponseHead(socket: Socket, method: String): WebDavHttpResponseHead {
        val rawIn = BufferedInputStream(socket.getInputStream(), 32 * 1024)
        val statusLine = readAsciiLine(rawIn)
            ?: throw EOFException("Unexpected EOF waiting for HTTP status line from WebDAV server")
        val parts = statusLine.split(' ', limit = 3)
        val statusCode = parts.getOrNull(1)?.toIntOrNull()
            ?: throw IOException("Malformed HTTP status line: $statusLine")

        val headers = LinkedHashMap<String, MutableList<String>>()
        while (true) {
            val line = readAsciiLine(rawIn) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim()
                val valStr = line.substring(colon + 1).trim()
                headers.getOrPut(key.lowercase(Locale.US)) { mutableListOf() }.add(valStr)
            }
        }

        val noBody = method.equals("HEAD", ignoreCase = true) ||
            statusCode == 204 ||
            statusCode == 304 ||
            statusCode in 100..199
        val transferEncoding = headers["transfer-encoding"]?.joinToString(",")?.lowercase(Locale.US).orEmpty()
        val contentLength = headers["content-length"]?.firstOrNull()?.toLongOrNull()

        val bodyStream: InputStream = when {
            noBody -> ByteArrayInputStream(ByteArray(0))
            transferEncoding.contains("chunked") -> ChunkedHttpInputStream(rawIn)
            contentLength != null -> FixedLengthInputStream(rawIn, contentLength.coerceAtLeast(0L))
            else -> rawIn
        }
        return WebDavHttpResponseHead(statusCode, headers, bodyStream, socket)
    }

    private fun readAsciiLine(input: InputStream): String? {
        val sb = StringBuilder()
        var b = input.read()
        if (b < 0) return null
        while (b >= 0) {
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            b = input.read()
        }
        return sb.toString()
    }

    private class FixedLengthInputStream(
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
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            val want = min(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, want)
            if (n > 0) remaining -= n
            return n
        }

        override fun close() = delegate.close()
    }

    private class ChunkedHttpInputStream(
        private val delegate: InputStream
    ) : InputStream() {
        private var currentChunkRemaining = 0L
        private var finished = false

        override fun read(): Int {
            val single = ByteArray(1)
            val n = read(single, 0, 1)
            return if (n <= 0) -1 else single[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (finished) return -1
            while (currentChunkRemaining <= 0L) {
                val sizeLine = readLineAscii() ?: run { finished = true; return -1 }
                val hexPart = sizeLine.substringBefore(';').trim()
                val nextSize = hexPart.toLongOrNull(16)
                    ?: throw IOException("Invalid HTTP chunk size '$sizeLine'")
                if (nextSize == 0L) {
                    while (true) {
                        val trailer = readLineAscii() ?: break
                        if (trailer.isEmpty()) break
                    }
                    finished = true
                    return -1
                }
                currentChunkRemaining = nextSize
            }
            val want = min(len.toLong(), currentChunkRemaining).toInt()
            val n = delegate.read(b, off, want)
            if (n < 0) {
                finished = true
                return -1
            }
            currentChunkRemaining -= n
            if (currentChunkRemaining == 0L) readLineAscii()
            return n
        }

        private fun readLineAscii(): String? {
            val sb = StringBuilder()
            var b = delegate.read()
            if (b < 0) return null
            while (b >= 0) {
                if (b == '\n'.code) break
                if (b != '\r'.code) sb.append(b.toChar())
                b = delegate.read()
            }
            return sb.toString()
        }

        override fun close() = delegate.close()
    }
}
