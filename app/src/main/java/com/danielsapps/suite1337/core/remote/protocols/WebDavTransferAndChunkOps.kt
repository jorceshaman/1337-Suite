package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.executeHttp
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.openSocketForUri
import com.danielsapps.suite1337.core.remote.protocols.WebDavHttpTransport.readHttpResponseHead
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.CRLF
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.USER_AGENT
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.applyAuthHeader
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildHostHeader
import com.danielsapps.suite1337.core.remote.protocols.WebDavXmlAndHelpers.buildRequestTarget
import java.io.BufferedOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Nextcloud Chunked Upload v2, streaming HTTP `PUT`, managed `InputStream`, and random-access
 * reader split out of [WebDavStorageClient].
 */
internal object WebDavTransferAndChunkOps {

    class ChunkedMidstreamAbortException(
        message: String,
        val bytesAlreadyConsumed: Long,
        cause: Throwable? = null
    ) : IOException(message, cause)

    suspend fun tryNextcloudChunkedUpload(
        uploadsBaseUrl: String,
        destinationUrl: String,
        totalBytesHint: Long,
        chunkSizeBytes: Long,
        mimeType: String,
        overwriteExisting: Boolean,
        input: InputStream,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit
    ): Long {
        val transferId = "suite1337-${UUID.randomUUID()}"
        val stagingUrl = "${uploadsBaseUrl.trimEnd('/')}/$transferId"

        withContext(Dispatchers.IO) {
            executeHttp(
                method = "MKCOL",
                url = stagingUrl,
                headers = mapOf("OCS-APIRequest" to "true"),
                bodyBytes = null,
                config = config,
                isLocalTier = isLocalTier
            ).use { mkcolResp ->
                if (mkcolResp.statusCode !in 200..299) {
                    throw UnsupportedOperationException("Nextcloud MKCOL unsupported (${mkcolResp.statusCode})")
                }
            }
        }

        var totalUploaded = 0L
        val safeChunkSize = chunkSizeBytes.coerceIn(256L * 1024L, 64L * 1024L * 1024L).toInt()
        val buf = ByteArray(safeChunkSize)
        var chunkIndex = 1L

        try {
            while (true) {
                if (isCancelled()) throw CancellationException("WebDAV chunked upload cancelled")
                var filled = 0
                while (filled < buf.size) {
                    val n = withContext(Dispatchers.IO) { input.read(buf, filled, buf.size - filled) }
                    if (n < 0) break
                    filled += n
                }
                if (filled == 0 && chunkIndex > 1L) break

                val chunkName = chunkIndex.toString().padStart(16, '0')
                val chunkUrl = "$stagingUrl/$chunkName"
                val chunkPayload = if (filled == buf.size) buf else buf.copyOf(filled)
                withContext(Dispatchers.IO) {
                    executeHttp(
                        method = "PUT",
                        url = chunkUrl,
                        headers = mapOf(
                            "Content-Type" to "application/octet-stream",
                            "Destination" to destinationUrl,
                            "OC-Total-Length" to totalBytesHint.coerceAtLeast(0L).toString()
                        ),
                        bodyBytes = chunkPayload,
                        config = config,
                        isLocalTier = isLocalTier
                    ).use { putResp ->
                        if (putResp.statusCode !in 200..299) {
                            throw ChunkedMidstreamAbortException(
                                "WebDAV chunk PUT failed (${putResp.statusCode})",
                                totalUploaded + filled
                            )
                        }
                    }
                }
                totalUploaded += filled
                chunkIndex++
                onProgress(totalUploaded, totalBytesHint)
                if (filled < buf.size) break
            }

            val assembleUrl = "$stagingUrl/.file"
            withContext(Dispatchers.IO) {
                executeHttp(
                    method = "MOVE",
                    url = assembleUrl,
                    headers = buildMap {
                        put("Destination", destinationUrl)
                        put("Overwrite", if (overwriteExisting) "T" else "F")
                        put("OC-Total-Length", totalUploaded.toString())
                        put("X-File-MimeType", mimeType)
                    },
                    bodyBytes = null,
                    config = config,
                    isLocalTier = isLocalTier
                ).use { moveResp ->
                    if (moveResp.statusCode !in 200..299) {
                        throw ChunkedMidstreamAbortException(
                            "WebDAV chunk assembly MOVE failed (${moveResp.statusCode})",
                            totalUploaded
                        )
                    }
                }
            }
            return totalUploaded
        } catch (t: Throwable) {
            runCatching {
                executeHttp(
                    method = "DELETE",
                    url = stagingUrl,
                    headers = emptyMap(),
                    bodyBytes = null,
                    config = config,
                    isLocalTier = isLocalTier
                ).close()
            }
            if (t is CancellationException || t is ChunkedMidstreamAbortException) throw t
            throw ChunkedMidstreamAbortException(t.message ?: "Chunked upload failed", totalUploaded, t)
        }
    }

    suspend fun executeStreamingPut(
        url: String,
        mimeType: String,
        totalBytesHint: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        config: RemoteServiceConfig,
        isLocalTier: Boolean,
        isCancelled: () -> Boolean,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long) -> Unit,
        extraHeaders: Map<String, String> = emptyMap()
    ): Long {
        val payloadUri = URI(url)
        val socket = openSocketForUri(payloadUri, config.pinnedHostFingerprint, isLocalTier, config.useClassicalTlsFallback)
        return try {
            val out = BufferedOutputStream(socket.getOutputStream(), 512 * 1024)
            val requestHeaders = LinkedHashMap<String, String>()
            requestHeaders["Host"] = buildHostHeader(payloadUri)
            applyAuthHeader(requestHeaders, config)
            requestHeaders["User-Agent"] = USER_AGENT
            requestHeaders["Connection"] = "close"
            requestHeaders["Content-Type"] = mimeType.ifBlank { "application/octet-stream" }
            if (!overwriteExisting) requestHeaders["If-None-Match"] = "*"
            extraHeaders.forEach { (k, v) -> requestHeaders[k] = v }

            val useKnownLength = totalBytesHint >= 0L
            if (useKnownLength) {
                requestHeaders["Content-Length"] = totalBytesHint.toString()
            } else {
                requestHeaders["Transfer-Encoding"] = "chunked"
            }

            val reqPath = buildRequestTarget(payloadUri)
            val headerBlock = buildString {
                append("PUT ").append(reqPath).append(" HTTP/1.1\r\n")
                requestHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("\r\n")
            }
            out.write(headerBlock.toByteArray(StandardCharsets.US_ASCII))

            val buf = ByteArray(512 * 1024)
            var written = 0L
            while (true) {
                if (isCancelled()) throw CancellationException("WebDAV PUT cancelled")
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                if (useKnownLength) {
                    out.write(buf, 0, n)
                } else {
                    out.write(Integer.toHexString(n).toByteArray(StandardCharsets.US_ASCII))
                    out.write(CRLF)
                    out.write(buf, 0, n)
                    out.write(CRLF)
                }
                written += n
                onProgress(written, totalBytesHint)
            }
            if (!useKnownLength) {
                out.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
            }
            out.flush()

            readHttpResponseHead(socket, method = "PUT").use { resp ->
                if (resp.statusCode !in 200..299) {
                    val body = runCatching { resp.readAllBytesAndClose(4096).decodeToString() }.getOrDefault("")
                    throw WebDavStorageClient.DavHttpStatusException(
                        resp.statusCode,
                        "WebDAV PUT failed (${resp.statusCode}): $body"
                    )
                }
            }
            written
        } finally {
            runCatching { socket.close() }
        }
    }

    class WebDavExplorerRandomAccess(
        private val openAt: suspend (Long) -> InputStream,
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
            if (closed.get()) throw IOException("WebDAV RandomAccess closed")
            if (position >= length) return -1
            if (currentStream == null || streamOffset != position) {
                runCatching { currentStream?.close() }
                currentStream = runBlocking(Dispatchers.IO) { openAt(position) }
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

    class WebDavManagedInputStream(
        private val head: WebDavHttpResponseHead,
        private val permit: ServiceTransferPolicy.TransferPermit,
        private val onClosedBytes: (Long) -> Unit
    ) : FilterInputStream(head.bodyStream) {
        private val bytesRead = AtomicLong(0L)
        private val closed = AtomicBoolean(false)

        override fun read(): Int {
            val v = super.read()
            if (v >= 0) bytesRead.incrementAndGet()
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) bytesRead.addAndGet(n.toLong())
            return n
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            val total = bytesRead.get()
            runCatching { head.close() }
            runCatching { permit.close() }
            if (total > 0L) onClosedBytes(total)
        }
    }
}
