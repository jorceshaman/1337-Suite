package com.danielsapps.suite1337.core.ai.remote

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.RemoteTlsPinning
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

data class RawAiTransportResponse(
    val statusCode: Int,
    val headers: Map<String, String>,
    val contentType: String?,
    val bodyBytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawAiTransportResponse) return false
        return statusCode == other.statusCode &&
            headers == other.headers &&
            contentType == other.contentType &&
            bodyBytes.contentEquals(other.bodyBytes)
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + headers.hashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        result = 31 * result + bodyBytes.contentHashCode()
        return result
    }
}

interface RemoteAiHttpTransport {
    suspend fun executeRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray? = null,
        contentType: String? = null,
        pinnedHostFingerprint: String = "",
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        bufferSizeBytes: Int = 64 * 1024,
        cancellationToken: RemoteAiCancellationToken? = null
    ): RawAiTransportResponse

    suspend fun executeMultipart(
        method: String = "POST",
        url: String,
        headers: Map<String, String>,
        parts: List<MultipartPart>,
        pinnedHostFingerprint: String = "",
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        bufferSizeBytes: Int = 64 * 1024,
        cancellationToken: RemoteAiCancellationToken? = null,
        onProgressBytes: suspend (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): RawAiTransportResponse
}

/**
 * Builds standard authorization headers from [RemoteServiceConfig] using `java.util.Base64`
 * so JVM unit tests run natively without Android framework stubs.
 */
object RemoteAiAuthHeaders {
    fun buildHeaders(config: RemoteServiceConfig): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        val token = config.apiKeyOrToken.trim()
        when (config.serviceId) {
            RemoteServiceId.GEMINI_CLOUD -> {
                if (token.isNotEmpty()) {
                    headers["x-goog-api-key"] = token
                }
            }
            RemoteServiceId.NEXTCLOUD -> {
                headers["OCS-APIRequest"] = "true"
                headers["Accept"] = "application/json"
                val secret = config.effectiveNextcloudSecret
                if (config.username.isNotBlank() && secret.isNotEmpty()) {
                    val creds = "${config.username}:$secret".toByteArray(StandardCharsets.UTF_8)
                    val encoded = Base64.getEncoder().encodeToString(creds)
                    headers["Authorization"] = "Basic $encoded"
                }
            }
            else -> {
                if (token.isNotEmpty()) {
                    headers["Authorization"] = "Bearer $token"
                } else if (!config.allowKeylessLocalAuth &&
                    (config.username.isNotBlank() || config.password.isNotBlank())
                ) {
                    val creds = "${config.username}:${config.password}".toByteArray(StandardCharsets.UTF_8)
                    val encoded = Base64.getEncoder().encodeToString(creds)
                    headers["Authorization"] = "Basic $encoded"
                }
            }
        }
        return headers
    }
}

class HttpUrlConnectionRemoteAiTransport(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : RemoteAiHttpTransport {

    override suspend fun executeRequest(
        method: String,
        url: String,
        headers: Map<String, String>,
        bodyBytes: ByteArray?,
        contentType: String?,
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        bufferSizeBytes: Int,
        cancellationToken: RemoteAiCancellationToken?
    ): RawAiTransportResponse = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        cancellationToken?.throwIfCancelled()

        var conn: HttpURLConnection? = null
        var cancelReg: AutoCloseable? = null
        var jobCancelHandle: kotlinx.coroutines.DisposableHandle? = null
        try {
            conn = openConnection(
                method = method,
                url = url,
                headers = headers,
                pinnedHostFingerprint = pinnedHostFingerprint,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs
            )
            val activeConn = conn
            cancelReg = cancellationToken?.onCancel { runCatching { activeConn.disconnect() } }
            jobCancelHandle = currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { activeConn.disconnect() }
            }

            if (bodyBytes != null) {
                activeConn.doOutput = true
                if (!contentType.isNullOrBlank()) {
                    activeConn.setRequestProperty("Content-Type", contentType)
                }
                activeConn.setFixedLengthStreamingMode(bodyBytes.size)
                activeConn.outputStream.use { out ->
                    writeBytesChunked(
                        bytes = bodyBytes,
                        out = out,
                        chunkSize = bufferSizeBytes.coerceIn(16 * 1024, 256 * 1024),
                        cancellationToken = cancellationToken
                    )
                }
            }

            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()

            val code = activeConn.responseCode
            val respBytes = readResponseBytes(
                conn = activeConn,
                statusCode = code,
                bufferSizeBytes = bufferSizeBytes,
                cancellationToken = cancellationToken
            )
            RawAiTransportResponse(
                statusCode = code,
                headers = extractHeaders(activeConn),
                contentType = activeConn.contentType,
                bodyBytes = respBytes
            )
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            throw io
        } finally {
            runCatching { jobCancelHandle?.dispose() }
            runCatching { cancelReg?.close() }
            runCatching { conn?.disconnect() }
        }
    }

    override suspend fun executeMultipart(
        method: String,
        url: String,
        headers: Map<String, String>,
        parts: List<MultipartPart>,
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        bufferSizeBytes: Int,
        cancellationToken: RemoteAiCancellationToken?,
        onProgressBytes: suspend (sentBytes: Long, totalBytes: Long) -> Unit
    ): RawAiTransportResponse = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        cancellationToken?.throwIfCancelled()

        val boundary = "----Suite1337RemoteAi${UUID.randomUUID().toString().replace("-", "")}"
        val encodedHeaders = ArrayList<ByteArray>(parts.size)
        var totalPayloadLength = 0L
        var allLengthsKnown = true
        var totalFileContentBytes = 0L

        for (part in parts) {
            val partHeader: ByteArray
            val bodyLen: Long
            when (part) {
                is MultipartPart.TextField -> {
                    val cleanName = sanitizeHeaderToken(part.name, "field")
                    val partText = buildString {
                        append("--").append(boundary).append("\r\n")
                        append("Content-Disposition: form-data; name=\"").append(cleanName).append("\"\r\n\r\n")
                        append(part.value).append("\r\n")
                    }
                    partHeader = partText.toByteArray(StandardCharsets.UTF_8)
                    bodyLen = 0L
                }
                is MultipartPart.BinaryFile -> {
                    val cleanField = sanitizeHeaderToken(part.fieldName, "file")
                    val cleanFile = sanitizeHeaderToken(part.fileName, "upload.bin")
                    val cleanMime = part.mimeType.replace("\r", "").replace("\n", "")
                        .ifBlank { "application/octet-stream" }
                    val partText = buildString {
                        append("--").append(boundary).append("\r\n")
                        append("Content-Disposition: form-data; name=\"").append(cleanField)
                            .append("\"; filename=\"").append(cleanFile).append("\"\r\n")
                        append("Content-Type: ").append(cleanMime).append("\r\n\r\n")
                    }
                    partHeader = partText.toByteArray(StandardCharsets.UTF_8)
                    bodyLen = part.bytes.size.toLong() + 2L // trailing CRLF
                    totalFileContentBytes += part.bytes.size.toLong()
                }
                is MultipartPart.StreamFile -> {
                    val cleanField = sanitizeHeaderToken(part.fieldName, "file")
                    val cleanFile = sanitizeHeaderToken(part.fileName, "upload.bin")
                    val cleanMime = part.mimeType.replace("\r", "").replace("\n", "")
                        .ifBlank { "application/octet-stream" }
                    val partText = buildString {
                        append("--").append(boundary).append("\r\n")
                        append("Content-Disposition: form-data; name=\"").append(cleanField)
                            .append("\"; filename=\"").append(cleanFile).append("\"\r\n")
                        append("Content-Type: ").append(cleanMime).append("\r\n\r\n")
                    }
                    partHeader = partText.toByteArray(StandardCharsets.UTF_8)
                    if (part.contentLength >= 0L) {
                        bodyLen = part.contentLength + 2L
                        totalFileContentBytes += part.contentLength
                    } else {
                        allLengthsKnown = false
                        bodyLen = 0L
                    }
                }
            }
            encodedHeaders += partHeader
            totalPayloadLength += partHeader.size.toLong() + bodyLen
        }

        val closingBoundary = "--$boundary--\r\n".toByteArray(StandardCharsets.UTF_8)
        totalPayloadLength += closingBoundary.size.toLong()
        val crlf = "\r\n".toByteArray(StandardCharsets.UTF_8)
        val chunkSize = bufferSizeBytes.coerceIn(16 * 1024, 256 * 1024)

        var conn: HttpURLConnection? = null
        var cancelReg: AutoCloseable? = null
        var jobCancelHandle: kotlinx.coroutines.DisposableHandle? = null
        try {
            conn = openConnection(
                method = method,
                url = url,
                headers = headers,
                pinnedHostFingerprint = pinnedHostFingerprint,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs
            )
            val activeConn = conn
            cancelReg = cancellationToken?.onCancel { runCatching { activeConn.disconnect() } }
            jobCancelHandle = currentCoroutineContext()[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { activeConn.disconnect() }
            }

            activeConn.doOutput = true
            activeConn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (allLengthsKnown) {
                activeConn.setFixedLengthStreamingMode(totalPayloadLength)
            } else {
                activeConn.setChunkedStreamingMode(chunkSize.coerceIn(16 * 1024, 128 * 1024))
            }

            var sentFileBytes = 0L
            var lastReportedBytes = 0L

            activeConn.outputStream.use { out ->
                parts.forEachIndexed { index, part ->
                    currentCoroutineContext().ensureActive()
                    cancellationToken?.throwIfCancelled()
                    out.write(encodedHeaders[index])

                    when (part) {
                        is MultipartPart.TextField -> Unit
                        is MultipartPart.BinaryFile -> {
                            sentFileBytes = writeBytesWithProgress(
                                bytes = part.bytes,
                                out = out,
                                chunkSize = chunkSize,
                                startingTotal = sentFileBytes,
                                lastReported = lastReportedBytes,
                                expectedTotal = totalFileContentBytes,
                                cancellationToken = cancellationToken
                            ) { reported ->
                                lastReportedBytes = reported
                                onProgressBytes(reported, totalFileContentBytes)
                            }
                            out.write(crlf)
                        }
                        is MultipartPart.StreamFile -> {
                            part.openStream().use { input ->
                                val buf = ByteArray(chunkSize)
                                var readFromPart = 0L
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    cancellationToken?.throwIfCancelled()
                                    val read = input.read(buf)
                                    if (read < 0) break
                                    if (read > 0) {
                                        out.write(buf, 0, read)
                                        readFromPart += read
                                        sentFileBytes += read
                                        if (sentFileBytes - lastReportedBytes >= PROGRESS_STEP_BYTES) {
                                            lastReportedBytes = sentFileBytes
                                            onProgressBytes(sentFileBytes, totalFileContentBytes)
                                        }
                                    }
                                }
                                if (part.contentLength >= 0L && readFromPart != part.contentLength) {
                                    throw IOException(
                                        "Multipart stream length mismatch for ${part.fileName}: " +
                                            "expected ${part.contentLength} bytes, read $readFromPart."
                                    )
                                }
                            }
                            out.write(crlf)
                        }
                    }
                }
                out.write(closingBoundary)
                out.flush()
            }

            onProgressBytes(sentFileBytes, totalFileContentBytes)
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()

            val code = activeConn.responseCode
            val respBytes = readResponseBytes(
                conn = activeConn,
                statusCode = code,
                bufferSizeBytes = bufferSizeBytes,
                cancellationToken = cancellationToken
            )
            RawAiTransportResponse(
                statusCode = code,
                headers = extractHeaders(activeConn),
                contentType = activeConn.contentType,
                bodyBytes = respBytes
            )
        } catch (io: IOException) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            throw io
        } finally {
            runCatching { jobCancelHandle?.dispose() }
            runCatching { cancelReg?.close() }
            runCatching { conn?.disconnect() }
        }
    }

    private fun openConnection(
        method: String,
        url: String,
        headers: Map<String, String>,
        pinnedHostFingerprint: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        useClassicalTlsFallback: Boolean = false
    ): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            if (this is HttpsURLConnection) {
                RemoteTlsPinning.applyToHttpsConnection(
                    conn = this,
                    pinnedFingerprint = pinnedHostFingerprint,
                    useClassicalTlsFallback = useClassicalTlsFallback
                )
            }
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json, image/png, image/jpeg, image/webp, */*")
            setRequestProperty("User-Agent", USER_AGENT)
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
    }

    private suspend fun writeBytesChunked(
        bytes: ByteArray,
        out: OutputStream,
        chunkSize: Int,
        cancellationToken: RemoteAiCancellationToken?
    ) {
        var offset = 0
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            val len = minOf(chunkSize, bytes.size - offset)
            out.write(bytes, offset, len)
            offset += len
        }
        out.flush()
    }

    private suspend fun writeBytesWithProgress(
        bytes: ByteArray,
        out: OutputStream,
        chunkSize: Int,
        startingTotal: Long,
        lastReported: Long,
        expectedTotal: Long,
        cancellationToken: RemoteAiCancellationToken?,
        onStep: suspend (Long) -> Unit
    ): Long {
        var offset = 0
        var totalSent = startingTotal
        var prevReported = lastReported
        while (offset < bytes.size) {
            currentCoroutineContext().ensureActive()
            cancellationToken?.throwIfCancelled()
            val len = minOf(chunkSize, bytes.size - offset)
            out.write(bytes, offset, len)
            offset += len
            totalSent += len
            if (totalSent - prevReported >= PROGRESS_STEP_BYTES || (expectedTotal > 0 && totalSent >= expectedTotal)) {
                prevReported = totalSent
                onStep(totalSent)
            }
        }
        return totalSent
    }

    private suspend fun readResponseBytes(
        conn: HttpURLConnection,
        statusCode: Int,
        bufferSizeBytes: Int,
        cancellationToken: RemoteAiCancellationToken?
    ): ByteArray {
        val stream: InputStream = if (statusCode in 200..299) {
            conn.inputStream ?: return ByteArray(0)
        } else {
            conn.errorStream ?: conn.inputStream ?: return ByteArray(0)
        }
        return stream.use { input ->
            val buf = ByteArray(bufferSizeBytes.coerceIn(16 * 1024, 256 * 1024))
            val out = ByteArrayOutputStream()
            while (true) {
                currentCoroutineContext().ensureActive()
                cancellationToken?.throwIfCancelled()
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) {
                    out.write(buf, 0, read)
                }
            }
            out.toByteArray()
        }
    }

    private fun extractHeaders(conn: HttpURLConnection): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        conn.headerFields?.forEach { (key, values) ->
            if (!key.isNullOrBlank() && !values.isNullOrEmpty()) {
                map[key.lowercase(Locale.US)] = values.firstOrNull().orEmpty()
            }
        }
        return map
    }

    private fun sanitizeHeaderToken(raw: String, fallback: String): String =
        raw.replace("\r", "")
            .replace("\n", "")
            .replace("\"", "_")
            .trim()
            .ifBlank { fallback }

    companion object {
        private const val USER_AGENT = "Suite1337-RemoteAi/1.0"
        private const val PROGRESS_STEP_BYTES = 128L * 1024L
    }
}
