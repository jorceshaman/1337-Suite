package com.danielsapps.suite1337.core.explorer.viewer

import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ephemeral `127.0.0.1:<port>` token-authenticated HTTP/1.1 `206 Partial Content` range server
 * allowing `LibVLC` fallback codecs to seek multi-GB videos over SMB/SFTP/FTPS/Cryptomator/Shizuku/
 * Root/Archive without downloading to disk. Immediately revokes tokens and closes sockets/handles
 * on page swipe or viewer exit.
 */
class LoopbackRangeStreamServer : Closeable {
    private data class StreamRegistration(
        val token: String,
        val fileName: String,
        val mimeType: String,
        val openHandle: () -> ExplorerRandomAccess,
        val activeSockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet(),
        val activeHandles: MutableSet<ExplorerRandomAccess> = ConcurrentHashMap.newKeySet(),
        val revoked: AtomicBoolean = AtomicBoolean(false)
    )

    private val random = SecureRandom()
    private val registrations = ConcurrentHashMap<String, StreamRegistration>()
    private val closed = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "1337-loopback-range").apply { isDaemon = true }
    }

    private val serverSocket: ServerSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = serverSocket.localPort

    private val acceptThread = Thread({
        while (!closed.get() && !serverSocket.isClosed) {
            val sock = try {
                serverSocket.accept()
            } catch (_: Throwable) {
                break
            }
            if (closed.get()) {
                runCatching { sock.close() }
                break
            }
            executor.execute { handleClient(sock) }
        }
    }, "1337-loopback-accept").apply {
        isDaemon = true
        start()
    }

    data class RegisteredStream(val token: String, val url: String)

    fun registerStream(
        fileName: String,
        mimeType: String = "application/octet-stream",
        openHandle: () -> ExplorerRandomAccess
    ): RegisteredStream {
        check(!closed.get()) { "LoopbackRangeStreamServer is closed" }
        val tokenBytes = ByteArray(32)
        random.nextBytes(tokenBytes)
        val token = buildString(64) {
            tokenBytes.forEach { b ->
                val v = b.toInt() and 0xFF
                append("0123456789abcdef"[v ushr 4])
                append("0123456789abcdef"[v and 0x0F])
            }
        }
        val safeName = URLEncoder.encode(fileName.ifBlank { "stream.bin" }, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        registrations[token] = StreamRegistration(token, fileName, mimeType, openHandle)
        return RegisteredStream(token, "http://127.0.0.1:$port/stream/$token/$safeName")
    }

    fun revokeToken(token: String?) {
        if (token.isNullOrBlank()) return
        val reg = registrations.remove(token) ?: return
        reg.revoked.set(true)
        reg.activeSockets.forEach { runCatching { it.close() } }
        reg.activeSockets.clear()
        reg.activeHandles.forEach { runCatching { it.close() } }
        reg.activeHandles.clear()
    }

    fun activeRegistrationCount(): Int = registrations.size

    private fun handleClient(socket: Socket) {
        var reg: StreamRegistration? = null
        var handle: ExplorerRandomAccess? = null
        try {
            socket.soTimeout = 30_000
            socket.tcpNoDelay = true
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
            val out = BufferedOutputStream(socket.getOutputStream(), STREAM_CHUNK_BYTES)
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeStatus(out, 400, "Bad Request")
                return
            }
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')
            var rangeHeader: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                }
            }
            if (method != "GET" && method != "HEAD") {
                writeStatus(out, 405, "Method Not Allowed")
                return
            }
            val segments = path.trimStart('/').split('/')
            val token = if (segments.size >= 2 && segments[0] == "stream") segments[1] else ""
            reg = registrations[token]
            if (reg == null || reg.revoked.get()) {
                writeStatus(out, 403, "Forbidden")
                return
            }
            reg.activeSockets.add(socket)
            handle = reg.openHandle()
            reg.activeHandles.add(handle)
            val totalLen = handle.length
            if (totalLen < 0L) {
                writeStatus(out, 500, "Internal Server Error")
                return
            }
            val range = parseRangeHeader(rangeHeader, totalLen)
            if (range == null && !rangeHeader.isNullOrBlank()) {
                out.write(
                    ("HTTP/1.1 416 Range Not Satisfiable\r\n" +
                        "Content-Range: bytes */$totalLen\r\n" +
                        "Connection: close\r\n\r\n").toByteArray(StandardCharsets.ISO_8859_1)
                )
                out.flush()
                return
            }
            val start = range?.first ?: 0L
            val endInclusive = range?.second ?: (totalLen - 1L).coerceAtLeast(0L)
            val contentLen = if (totalLen == 0L) 0L else (endInclusive - start + 1L)
            val statusLine = if (range != null) "HTTP/1.1 206 Partial Content" else "HTTP/1.1 200 OK"
            val headers = buildString {
                append("$statusLine\r\n")
                append("Content-Type: ${reg.mimeType}\r\n")
                append("Accept-Ranges: bytes\r\n")
                if (range != null) append("Content-Range: bytes $start-$endInclusive/$totalLen\r\n")
                append("Content-Length: $contentLen\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(StandardCharsets.ISO_8859_1))
            if (method == "GET" && contentLen > 0L) {
                handle.seek(start)
                val buf = ByteArray(STREAM_CHUNK_BYTES)
                var remaining = contentLen
                while (remaining > 0L && !closed.get() && !reg.revoked.get()) {
                    val want = minOf(buf.size.toLong(), remaining).toInt()
                    val n = handle.read(buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
            }
            out.flush()
        } catch (_: Throwable) {
            // Normal abort on client seek/close/revoke
        } finally {
            if (handle != null) {
                reg?.activeHandles?.remove(handle)
                runCatching { handle.close() }
            }
            reg?.activeSockets?.remove(socket)
            runCatching { socket.close() }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        registrations.keys.toList().forEach(::revokeToken)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
        acceptThread.interrupt()
    }

    private fun writeStatus(out: BufferedOutputStream, code: Int, reason: String) {
        out.write(
            ("HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                .toByteArray(StandardCharsets.ISO_8859_1)
        )
        out.flush()
    }

    companion object {
        const val STREAM_CHUNK_BYTES = 64 * 1024

        internal fun parseRangeHeader(header: String?, totalLength: Long): Pair<Long, Long>? {
            if (header.isNullOrBlank() || totalLength <= 0L) return null
            if (!header.startsWith("bytes=", ignoreCase = true)) return null
            val spec = header.substring(6).substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash < 0) return null
            val startStr = spec.substring(0, dash).trim()
            val endStr = spec.substring(dash + 1).trim()
            return if (startStr.isEmpty() && endStr.isNotEmpty()) {
                val suffix = endStr.toLongOrNull() ?: return null
                if (suffix <= 0L) return null
                val start = (totalLength - suffix).coerceAtLeast(0L)
                start to (totalLength - 1L)
            } else {
                val start = startStr.toLongOrNull() ?: return null
                if (start < 0L || start >= totalLength) return null
                val end = if (endStr.isEmpty()) totalLength - 1L
                else (endStr.toLongOrNull() ?: return null).coerceAtMost(totalLength - 1L)
                if (end < start) return null
                start to end
            }
        }
    }
}
