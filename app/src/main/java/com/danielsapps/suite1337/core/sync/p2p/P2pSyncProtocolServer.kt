package com.danielsapps.suite1337.core.sync.p2p

import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

/**
 * Serverless mutual-TLS P2P folder-sync listener bound strictly to a LAN interface.
 * Requires client certificate authentication (`needClientAuth = true`) pinned by SHA-256
 * against paired devices — zero middleman NAS or cloud required.
 */
class P2pSyncProtocolServer(
    private val bindAddress: InetAddress,
    private val port: Int,
    private val identity: P2pDeviceIdentity,
    private val allowedPeerFingerprints: () -> Set<String>,
    private val hostFs: ScopedHostFileSystem,
    private val allowLoopbackForTesting: Boolean = false
) {
    @Volatile
    var boundPort: Int = port
        private set

    @Volatile
    var isRunning: Boolean = false
        private set

    private var serverSocket: SSLServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<SSLSocket>()
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "P2pMtlsSyncWorker").apply { isDaemon = true }
    }

    fun start() {
        if (isRunning) return
        if (!allowLoopbackForTesting) {
            LocalNetworkPermissionCoordinator.ensureLanPermissionOrThrow(bindAddress)
        }
        val sslCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(identity, allowedPeerFingerprints)
        val ss = sslCtx.serverSocketFactory.createServerSocket() as SSLServerSocket
        ss.reuseAddress = true
        ss.needClientAuth = true
        ss.bind(InetSocketAddress(bindAddress, port))
        serverSocket = ss
        boundPort = ss.localPort
        isRunning = true

        acceptThread = Thread({
            while (isRunning) {
                val client = try {
                    ss.accept() as SSLSocket
                } catch (_: Throwable) {
                    break
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, allowLoopbackForTesting)) {
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                workerPool.execute { handleClient(client) }
            }
        }, "P2pMtlsAccept").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        isRunning = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientSockets.forEach { runCatching { it.close() } }
        clientSockets.clear()
        workerPool.shutdownNow()
    }

    private fun handleClient(socket: SSLSocket) {
        try {
            socket.soTimeout = 30_000
            socket.startHandshake()
            val input = BufferedInputStream(socket.inputStream, 64 * 1024)
            val output = socket.outputStream

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeJson(output, 400, "Bad Request", ImmichJson.stringify(ImmichJson.obj("error" to "malformed")))
                return
            }
            val method = parts[0].trim().uppercase(Locale.US)
            val target = parts[1].trim()
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
                }
            }
            val pathOnly = target.substringBefore('?')
            val query = parseQuery(target.substringAfter('?', ""))
            val relPath = runCatching {
                ScopedHostFileSystem.normalizeVirtualPath(query["path"] ?: "/")
            }.getOrElse {
                writeJson(output, 400, "Bad Request", ImmichJson.stringify(ImmichJson.obj("error" to "invalid_path")))
                return
            }

            when {
                method == "GET" && pathOnly == "/p2p/v1/list" -> handleList(relPath, output)
                method == "GET" && pathOnly == "/p2p/v1/stat" -> handleStat(relPath, output)
                method == "GET" && pathOnly == "/p2p/v1/file" -> handleGetFile(relPath, headers, output)
                method == "PUT" && pathOnly == "/p2p/v1/file" -> handlePutFile(relPath, headers, input, output)
                method == "POST" && pathOnly == "/p2p/v1/mkdir" -> handleMkdir(relPath, output)
                method == "DELETE" && pathOnly == "/p2p/v1/file" -> handleDelete(relPath, output)
                method == "GET" && pathOnly == "/p2p/v1/quota" -> handleQuota(output)
                else -> writeJson(output, 404, "Not Found", ImmichJson.stringify(ImmichJson.obj("error" to "unknown_route")))
            }
        } catch (_: Throwable) {
            // Peer rejected by mTLS pinning or socket closed.
        } finally {
            clientSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun handleList(relPath: String, output: OutputStream) {
        val entries = runCatching { hostFs.listDirectory(relPath) }.getOrElse {
            writeJson(output, 404, "Not Found", ImmichJson.stringify(ImmichJson.obj("error" to (it.message ?: "missing"))))
            return
        }
        val payload = ImmichJson.obj(
            "items" to ImmichJson.arr(entries.map { e ->
                ImmichJson.obj(
                    "path" to e.virtualPath,
                    "name" to e.name,
                    "isDir" to e.isDirectory,
                    "size" to e.sizeBytes,
                    "mtime" to e.lastModifiedMs
                )
            })
        )
        writeJson(output, 200, "OK", ImmichJson.stringify(payload))
    }

    private fun handleStat(relPath: String, output: OutputStream) {
        val entry = runCatching { hostFs.stat(relPath) }.getOrNull()
        if (entry == null) {
            writeJson(output, 404, "Not Found", ImmichJson.stringify(ImmichJson.obj("error" to "not_found")))
            return
        }
        val payload = ImmichJson.obj(
            "path" to entry.virtualPath,
            "name" to entry.name,
            "isDir" to entry.isDirectory,
            "size" to entry.sizeBytes,
            "mtime" to entry.lastModifiedMs
        )
        writeJson(output, 200, "OK", ImmichJson.stringify(payload))
    }

    private fun handleGetFile(relPath: String, headers: Map<String, String>, output: OutputStream) {
        val entry = runCatching { hostFs.stat(relPath) }.getOrNull()
        if (entry == null || entry.isDirectory) {
            writeJson(output, 404, "Not Found", ImmichJson.stringify(ImmichJson.obj("error" to "not_found")))
            return
        }
        val total = entry.sizeBytes.coerceAtLeast(0L)
        var start = 0L
        var end = (total - 1L).coerceAtLeast(-1L)
        var partial = false
        val range = headers["range"]
        if (range != null && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',').trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val s = spec.substring(0, dash).toLongOrNull()
                val e = spec.substring(dash + 1).toLongOrNull()
                if (s != null && s in 0L until total) {
                    start = s
                    end = (e ?: (total - 1L)).coerceIn(start, total - 1L)
                    partial = true
                }
            }
        }
        val len = if (total == 0L) 0L else (end - start + 1L).coerceAtLeast(0L)
        val status = if (partial) "206 Partial Content" else "200 OK"
        val hdr = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: $len\r\n")
            if (partial) append("Content-Range: bytes $start-$end/$total\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        if (len > 0L) {
            hostFs.openRandomAccessRead(relPath).use { raf ->
                if (start > 0L) raf.seek(start)
                val buf = ByteArray(64 * 1024)
                var rem = len
                while (rem > 0L) {
                    val want = minOf(buf.size.toLong(), rem).toInt()
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                    rem -= n
                }
            }
        }
        output.flush()
    }

    private fun handlePutFile(relPath: String, headers: Map<String, String>, input: BufferedInputStream, output: OutputStream) {
        if (hostFs.readOnly) {
            writeJson(output, 403, "Forbidden", ImmichJson.stringify(ImmichJson.obj("error" to "read_only")))
            return
        }
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val parent = relPath.substringBeforeLast('/', "/").ifBlank { "/" }
        runCatching {
            if (parent != "/") hostFs.createDirectory(parent)
            val partPath = "$relPath.1337part"
            hostFs.openOutputStream(partPath, append = false).use { out ->
                val buf = ByteArray(64 * 1024)
                var remaining = if (contentLength >= 0L) contentLength else Long.MAX_VALUE
                while (remaining > 0L) {
                    val want = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    if (contentLength >= 0L) remaining -= n
                }
                out.flush()
            }
            hostFs.delete(relPath)
            hostFs.rename(partPath, relPath)
        }.onFailure { err ->
            runCatching { hostFs.delete("$relPath.1337part") }
            writeJson(output, 500, "Internal Server Error", ImmichJson.stringify(ImmichJson.obj("error" to (err.message ?: "write_failed"))))
            return
        }
        val stat = runCatching { hostFs.stat(relPath) }.getOrNull()
        writeJson(
            output,
            200,
            "OK",
            ImmichJson.stringify(
                ImmichJson.obj(
                    "path" to relPath,
                    "size" to (stat?.sizeBytes ?: contentLength.coerceAtLeast(0L)),
                    "mtime" to (stat?.lastModifiedMs ?: System.currentTimeMillis())
                )
            )
        )
    }

    private fun handleMkdir(relPath: String, output: OutputStream) {
        if (hostFs.readOnly) {
            writeJson(output, 403, "Forbidden", ImmichJson.stringify(ImmichJson.obj("error" to "read_only")))
            return
        }
        runCatching { hostFs.createDirectory(relPath) }.onFailure { err ->
            writeJson(output, 500, "Internal Server Error", ImmichJson.stringify(ImmichJson.obj("error" to (err.message ?: "mkdir_failed"))))
            return
        }
        writeJson(output, 200, "OK", ImmichJson.stringify(ImmichJson.obj("path" to relPath, "isDir" to true)))
    }

    private fun handleDelete(relPath: String, output: OutputStream) {
        if (hostFs.readOnly) {
            writeJson(output, 403, "Forbidden", ImmichJson.stringify(ImmichJson.obj("error" to "read_only")))
            return
        }
        val ok = runCatching { hostFs.delete(relPath) }.getOrDefault(false)
        writeJson(output, if (ok) 200 else 404, if (ok) "OK" else "Not Found", ImmichJson.stringify(ImmichJson.obj("deleted" to ok)))
    }

    private fun handleQuota(output: OutputStream) {
        val quota = runCatching { hostFs.getQuota() }.getOrNull()
        val total = quota?.totalBytes ?: 0L
        val avail = quota?.availableBytes ?: 0L
        writeJson(output, 200, "OK", ImmichJson.stringify(ImmichJson.obj("total" to total, "available" to avail)))
    }

    private fun writeJson(output: OutputStream, code: Int, reason: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun parseQuery(rawQuery: String): Map<String, String> =
        if (rawQuery.isBlank()) emptyMap()
        else rawQuery.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name()) to
                URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
        }.toMap()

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
