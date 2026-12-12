package com.danielsapps.suite1337.core.remote.transfer

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class ResumableRemoteStat(
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val etag: String? = null
)

data class ResumableStreamOutcome(
    val finalOutputPathOrUri: String,
    val totalBytes: Long,
    val startOffsetBytes: Long,
    val restartedFromZero: Boolean
)

class HttpRateLimitedException(
    val statusCode: Int,
    val retryAfterMs: Long,
    message: String
) : IOException(message)

class RemoteAuthRejectedException(
    val statusCode: Int = 401,
    message: String
) : IOException(message)

interface SmbResumableShareBackend {
    suspend fun statRemote(virtualPath: String): ResumableRemoteStat?
    suspend fun downloadRangeToOutput(
        virtualPath: String,
        startOffsetBytes: Long,
        totalBytes: Long,
        output: OutputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
    ): Long

    /**
     * Positional download straight into a local part sink (exact-offset `FileChannel.write`). The
     * default adapts [downloadRangeToOutput] through [PartSinkOutputStream]; the production SMB
     * backend overrides it with the pipelined short-read-safe engine.
     */
    suspend fun downloadRangeToSink(
        virtualPath: String,
        startOffsetBytes: Long,
        totalBytes: Long,
        sink: ResumableLocalPartSink,
        isCancelled: () -> Boolean,
        onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
    ): Long = downloadRangeToOutput(
        virtualPath = virtualPath,
        startOffsetBytes = startOffsetBytes,
        totalBytes = totalBytes,
        output = PartSinkOutputStream(sink, startOffsetBytes),
        isCancelled = isCancelled,
        onProgress = onProgress
    )

    suspend fun uploadRangeFromInput(
        partVirtualPath: String,
        targetVirtualPath: String,
        startOffsetBytes: Long,
        totalBytes: Long,
        overwriteExisting: Boolean,
        input: InputStream,
        isCancelled: () -> Boolean,
        onProgress: suspend (absoluteBytes: Long, totalBytes: Long) -> Unit
    ): Long
    suspend fun renameRemotePart(partVirtualPath: String, targetVirtualPath: String, overwriteExisting: Boolean)
    suspend fun deleteRemote(virtualPath: String): Boolean
}

/**
 * [OutputStream] adapter that writes every byte at its exact absolute file offset through
 * [ResumableLocalPartSink.writeAt] (never relying on an implicit stream position).
 */
class PartSinkOutputStream(
    private val sink: ResumableLocalPartSink,
    startOffsetBytes: Long
) : OutputStream() {
    private var position: Long = startOffsetBytes

    override fun write(b: Int) {
        write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        sink.writeAt(position, b, off, len)
        position += len
    }

    override fun flush() = sink.sync()
}

interface FtpsRestartOpener {
    data class OpenedRetrieve(
        val input: InputStream,
        val restartReplyCode: Int,
        val totalBytes: Long = -1L,
        private val onClose: () -> Unit = {}
    ) : java.io.Closeable {
        override fun close() {
            runCatching { input.close() }
            runCatching { onClose() }
        }
    }

    suspend fun statRemote(virtualPath: String): ResumableRemoteStat?
    suspend fun openRetrieve(virtualPath: String, restartOffsetBytes: Long): OpenedRetrieve
}

data class HttpRangeResponse(
    val statusCode: Int,
    val body: InputStream,
    val contentLength: Long,
    val contentRangeHeader: String? = null,
    val etag: String? = null,
    val lastModifiedHeader: String? = null,
    val retryAfterHeader: String? = null,
    private val onClose: () -> Unit = {}
) : java.io.Closeable {
    override fun close() {
        runCatching { body.close() }
        runCatching { onClose() }
    }
}

interface HttpRangeTransport {
    suspend fun open(url: String, headers: Map<String, String>): HttpRangeResponse
}

class OkHttpRangeTransport(
    private val client: OkHttpClient
) : HttpRangeTransport {
    override suspend fun open(url: String, headers: Map<String, String>): HttpRangeResponse =
        withContext(Dispatchers.IO) {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.header(k, v) }
            val response = client.newCall(builder.build()).execute()
            val body = response.body
            HttpRangeResponse(
                statusCode = response.code,
                body = body.byteStream(),
                contentLength = body.contentLength(),
                contentRangeHeader = response.header("Content-Range"),
                etag = response.header("ETag"),
                lastModifiedHeader = response.header("Last-Modified"),
                retryAfterHeader = response.header("Retry-After"),
                onClose = { runCatching { response.close() } }
            )
        }
}

class HttpUrlConnectionRangeTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 30_000
) : HttpRangeTransport {
    override suspend fun open(url: String, headers: Map<String, String>): HttpRangeResponse =
        withContext(Dispatchers.IO) {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = true
                requestMethod = "GET"
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else (conn.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)))
            HttpRangeResponse(
                statusCode = code,
                body = stream,
                contentLength = conn.contentLengthLong,
                contentRangeHeader = conn.getHeaderField("Content-Range"),
                etag = conn.getHeaderField("ETag"),
                lastModifiedHeader = conn.getHeaderField("Last-Modified"),
                retryAfterHeader = conn.getHeaderField("Retry-After"),
                onClose = { runCatching { conn.disconnect() } }
            )
        }
}
