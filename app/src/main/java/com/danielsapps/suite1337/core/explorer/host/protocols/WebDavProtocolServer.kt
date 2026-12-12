package com.danielsapps.suite1337.core.explorer.host.protocols

import java.util.Base64
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostEntry
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Pure-Kotlin / Java RFC 4918 WebDAV (Class 1 & 2) + browser-friendly HTML5 directory server
 * bound strictly to a LAN interface. Supports HTTP Basic Auth, Range streaming (`206 Partial Content`),
 * browser uploads, `PROPFIND`, `PUT`, `MKCOL`, `DELETE`, `COPY`, `MOVE`, `LOCK`, and `UNLOCK`.
 */
class WebDavProtocolServer(
    private val bindAddress: InetAddress,
    private val config: LanServerConfig,
    private val hostFs: ScopedHostFileSystem,
    private val events: HostServerEventSink
) : LanProtocolServer {

    override val protocol: LanProtocol = LanProtocol.WEBDAV

    @Volatile
    override var boundPort: Int = config.webDavPort
        private set

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private val activeLocks = ConcurrentHashMap<String, String>()
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "LanWebDavWorker").apply { isDaemon = true }
    }

    override fun start() {
        if (running) return
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, config.webDavPort))
        }
        serverSocket = ss
        boundPort = ss.localPort
        running = true
        events.onLog(
            LanProtocol.WEBDAV,
            "INFO",
            "WebDAV & Browser server listening on http://${bindAddress.hostAddress}:$boundPort/"
        )

        acceptThread = Thread({
            while (running) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, config.allowLoopbackForTesting)) {
                    events.onLog(
                        LanProtocol.WEBDAV,
                        "WARN",
                        "Rejected non-LAN peer ${client.inetAddress.hostAddress}"
                    )
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                workerPool.execute { handleHttpConnection(client) }
            }
        }, "LanWebDavAccept").apply {
            isDaemon = true
            start()
        }
    }

    override fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientSockets.forEach { runCatching { it.close() } }
        clientSockets.clear()
        activeLocks.clear()
        workerPool.shutdownNow()
        events.onLog(LanProtocol.WEBDAV, "INFO", "WebDAV server stopped.")
    }

    private fun handleHttpConnection(socket: Socket) {
        val clientId = "dav_${UUID.randomUUID().toString().take(8)}"
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val now = System.currentTimeMillis()
        events.onClientConnected(
            ConnectedClientInfo(
                id = clientId,
                protocol = LanProtocol.WEBDAV,
                remoteAddress = remoteIp,
                username = "(http)",
                connectedAtMs = now,
                lastActivityMs = now
            )
        )

        try {
            socket.soTimeout = 60_000
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val output = socket.getOutputStream()

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeSimpleResponse(output, 400, "Bad Request", "Malformed HTTP request line.")
                return
            }
            val method = parts[0].trim().uppercase(Locale.US)
            val rawTarget = parts[1].trim()
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val key = line.substring(0, colon).trim().lowercase(Locale.US)
                    val value = line.substring(colon + 1).trim()
                    headers[key] = value
                }
            }

            // Auth check
            val authResult = checkAuth(headers["authorization"])
            val isReadMethod = method in setOf("GET", "HEAD", "OPTIONS", "PROPFIND")
            val effectiveUser = when {
                authResult.authenticated -> authResult.username
                !config.requireAuth && config.allowAnonymousRead && isReadMethod -> "anonymous (RO)"
                else -> null
            }
            if (effectiveUser == null) {
                if (!config.requireAuth && config.allowAnonymousRead && !isReadMethod) {
                    events.onLog(LanProtocol.WEBDAV, "WARN", "Blocked anonymous write $method from $remoteIp")
                }
                writeUnauthorized(output)
                return
            }

            val isAnonymousRead = !authResult.authenticated && config.allowAnonymousRead
            val writable = !hostFs.readOnly && !isAnonymousRead
            events.onClientUpdated(clientId, username = effectiveUser)

            val requestPathRaw = rawTarget.substringBefore('?')
            val virtualPath = runCatching {
                ScopedHostFileSystem.normalizeVirtualPath(urlDecodePath(requestPathRaw))
            }.getOrElse {
                writeSimpleResponse(output, 400, "Bad Request", "Invalid request path.")
                return
            }

            if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
                output.flush()
            }

            when (method) {
                "OPTIONS" -> {
                    val resp = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("DAV: 1, 2\r\n")
                        append("MS-Author-Via: DAV\r\n")
                        append("Allow: OPTIONS, GET, HEAD, POST, PUT, DELETE, PROPFIND, PROPPATCH, MKCOL, COPY, MOVE, LOCK, UNLOCK\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Content-Length: 0\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    output.write(resp.toByteArray(StandardCharsets.US_ASCII))
                    output.flush()
                }
                "GET", "HEAD" -> handleGetOrHead(method, virtualPath, headers, writable, output, clientId, effectiveUser)
                "POST" -> handleBrowserPost(virtualPath, headers, input, writable, output, clientId, effectiveUser)
                "PROPFIND" -> handlePropfind(virtualPath, headers, input, output)
                "PROPPATCH" -> handleProppatch(virtualPath, headers, input, output)
                "MKCOL" -> handleMkcol(virtualPath, writable, output, effectiveUser)
                "PUT" -> handlePut(virtualPath, headers, input, writable, output, clientId, effectiveUser)
                "DELETE" -> handleDelete(virtualPath, writable, output, effectiveUser)
                "COPY", "MOVE" -> handleCopyOrMove(method == "MOVE", virtualPath, headers, writable, output, effectiveUser)
                "LOCK" -> handleLock(virtualPath, headers, input, writable, output)
                "UNLOCK" -> handleUnlock(headers, output)
                else -> writeSimpleResponse(output, 405, "Method Not Allowed", "Unsupported HTTP/WebDAV method: $method")
            }
        } catch (_: Throwable) {
            // Connection interrupted or timed out
        } finally {
            clientSockets.remove(socket)
            runCatching { socket.close() }
            events.onClientDisconnected(clientId)
        }
    }

    private fun handleGetOrHead(
        method: String,
        virtualPath: String,
        headers: Map<String, String>,
        writable: Boolean,
        output: OutputStream,
        clientId: String,
        username: String
    ) {
        val entry = runCatching { hostFs.stat(virtualPath) }.getOrNull()
        if (entry == null) {
            writeSimpleResponse(output, 404, "Not Found", "Path not found: $virtualPath")
            return
        }

        if (entry.isDirectory) {
            val children = runCatching { hostFs.listDirectory(virtualPath) }.getOrElse {
                writeSimpleResponse(output, 403, "Forbidden", it.message ?: "Access denied")
                return
            }
            val html = buildDirectoryHtml(virtualPath, children, writable).toByteArray(StandardCharsets.UTF_8)
            val hdr = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/html; charset=utf-8\r\n")
                append("Content-Length: ${html.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
            if (method != "HEAD") {
                output.write(html)
            }
            output.flush()
            return
        }

        val totalLen = entry.sizeBytes.coerceAtLeast(0L)
        val rangeHeader = headers["range"]
        var start = 0L
        var end = (totalLen - 1L).coerceAtLeast(-1L)
        var partial = false

        if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalLen > 0L) {
            val spec = rangeHeader.substring(6).trim().substringBefore(',')
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val left = spec.substring(0, dash).trim()
                val right = spec.substring(dash + 1).trim()
                if (left.isEmpty() && right.isNotEmpty()) {
                    val suffix = right.toLongOrNull() ?: 0L
                    start = (totalLen - suffix).coerceAtLeast(0L)
                    end = totalLen - 1L
                    partial = true
                } else if (left.isNotEmpty()) {
                    start = left.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    end = (right.toLongOrNull() ?: (totalLen - 1L)).coerceAtMost(totalLen - 1L)
                    partial = true
                }
            }
        }

        if (partial && (start >= totalLen || start > end)) {
            val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalLen\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
            output.flush()
            return
        }

        val contentLen = if (totalLen == 0L) 0L else (end - start + 1L).coerceAtLeast(0L)
        val hdr = buildString {
            append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${entry.mimeType}\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Last-Modified: ${formatRfc1123(entry.lastModifiedMs)}\r\n")
            append("ETag: ${buildEtag(entry)}\r\n")
            if (partial) {
                append("Content-Range: bytes $start-$end/$totalLen\r\n")
            }
            append("Content-Length: $contentLen\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        if (method == "HEAD" || contentLen == 0L) {
            output.flush()
            return
        }

        var sent = 0L
        hostFs.openRandomAccessRead(virtualPath).use { raf ->
            raf.seek(start)
            val buf = ByteArray(64 * 1024)
            var remaining = contentLen
            while (running && remaining > 0L) {
                val toRead = minOf(remaining, buf.size.toLong()).toInt()
                val r = raf.read(buf, 0, toRead)
                if (r < 0) break
                if (r > 0) {
                    output.write(buf, 0, r)
                    remaining -= r
                    sent += r
                    events.onTransferActivity(r.toLong())
                }
            }
        }
        output.flush()
        events.onClientUpdated(clientId, bytesDelta = sent)
        events.onLog(LanProtocol.WEBDAV, "INFO", "$username served $virtualPath ($sent B)")
    }

    private fun handlePropfind(
        virtualPath: String,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream
    ) {
        drainBodyIfPresent(headers, input)
        val rootEntry = runCatching { hostFs.stat(virtualPath) }.getOrNull()
        if (rootEntry == null) {
            writeSimpleResponse(output, 404, "Not Found", "Path not found: $virtualPath")
            return
        }

        val depthHeader = headers["depth"]?.trim()?.lowercase(Locale.US) ?: "1"
        val responses = mutableListOf<ScopedHostEntry>()
        responses += rootEntry
        if (rootEntry.isDirectory && depthHeader != "0") {
            val maxDepth = if (depthHeader == "infinity") 8 else 1
            collectPropfindEntries(virtualPath, 1, maxDepth, responses)
        }

        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
            append("<D:multistatus xmlns:D=\"DAV:\">\n")
            for (item in responses) {
                val href = buildHref(item.virtualPath, item.isDirectory)
                append("  <D:response>\n")
                append("    <D:href>").append(escapeXml(href)).append("</D:href>\n")
                append("    <D:propstat>\n")
                append("      <D:prop>\n")
                append("        <D:displayname>").append(escapeXml(item.name)).append("</D:displayname>\n")
                append("        <D:getlastmodified>").append(formatRfc1123(item.lastModifiedMs)).append("</D:getlastmodified>\n")
                append("        <D:creationdate>").append(formatIso8601(item.lastModifiedMs)).append("</D:creationdate>\n")
                append("        <D:getetag>").append(escapeXml(buildEtag(item))).append("</D:getetag>\n")
                if (item.isDirectory) {
                    append("        <D:resourcetype><D:collection/></D:resourcetype>\n")
                    append("        <D:getcontenttype>httpd/unix-directory</D:getcontenttype>\n")
                } else {
                    append("        <D:resourcetype/>\n")
                    append("        <D:getcontentlength>").append(item.sizeBytes).append("</D:getcontentlength>\n")
                    append("        <D:getcontenttype>").append(escapeXml(item.mimeType)).append("</D:getcontenttype>\n")
                }
                append("        <D:supportedlock><D:lockentry><D:lockscope><D:exclusive/></D:lockscope><D:locktype><D:write/></D:locktype></D:lockentry></D:supportedlock>\n")
                append("      </D:prop>\n")
                append("      <D:status>HTTP/1.1 200 OK</D:status>\n")
                append("    </D:propstat>\n")
                append("  </D:response>\n")
            }
            append("</D:multistatus>\n")
        }.toByteArray(StandardCharsets.UTF_8)

        val hdr = buildString {
            append("HTTP/1.1 207 Multi-Status\r\n")
            append("Content-Type: application/xml; charset=utf-8\r\n")
            append("Content-Length: ${xml.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.write(xml)
        output.flush()
    }

    private fun collectPropfindEntries(
        dirPath: String,
        depth: Int,
        maxDepth: Int,
        out: MutableList<ScopedHostEntry>
    ) {
        if (depth > maxDepth || out.size >= 4000) return
        val children = runCatching { hostFs.listDirectory(dirPath) }.getOrDefault(emptyList())
        for (child in children) {
            out += child
            if (out.size >= 4000) break
            if (child.isDirectory && depth < maxDepth) {
                collectPropfindEntries(child.virtualPath, depth + 1, maxDepth, out)
            }
        }
    }

    private fun handleProppatch(
        virtualPath: String,
        headers: Map<String, String>,
        input: InputStream,
        output: OutputStream
    ) {
        drainBodyIfPresent(headers, input)
        val entry = runCatching { hostFs.stat(virtualPath) }.getOrNull()
        if (entry == null) {
            writeSimpleResponse(output, 404, "Not Found", "Path not found.")
            return
        }
        val href = buildHref(entry.virtualPath, entry.isDirectory)
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>${escapeXml(href)}</D:href>
                <D:propstat>
                  <D:prop/>
                  <D:status>HTTP/1.1 200 OK</D:status>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val hdr = "HTTP/1.1 207 Multi-Status\r\nContent-Type: application/xml; charset=utf-8\r\nContent-Length: ${xml.size}\r\nConnection: close\r\n\r\n"
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.write(xml)
        output.flush()
    }

    private fun handleMkcol(virtualPath: String, writable: Boolean, output: OutputStream, username: String) {
        if (!writable) {
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val existing = runCatching { hostFs.stat(virtualPath) }.getOrNull()
        if (existing != null) {
            writeSimpleResponse(output, 405, "Method Not Allowed", "Resource already exists.")
            return
        }
        runCatching { hostFs.createDirectory(virtualPath) }
            .onSuccess {
                events.onLog(LanProtocol.WEBDAV, "INFO", "$username MKCOL $virtualPath")
                writeSimpleResponse(output, 201, "Created", "")
            }
            .onFailure { err ->
                writeSimpleResponse(output, 409, "Conflict", err.message ?: "Unable to create directory.")
            }
    }

    private fun handlePut(
        virtualPath: String,
        headers: Map<String, String>,
        input: InputStream,
        writable: Boolean,
        output: OutputStream,
        clientId: String,
        username: String
    ) {
        if (!writable) {
            drainBodyIfPresent(headers, input)
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val existed = runCatching { hostFs.stat(virtualPath) != null }.getOrDefault(false)
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toLongOrNull()
        val bodyStream: InputStream = when {
            isChunked -> ChunkedBodyInputStream(input)
            contentLength != null -> BoundedInputStream(input, contentLength)
            else -> BoundedInputStream(input, 0L)
        }

        val countingStream = object : InputStream() {
            var total = 0L
            override fun read(): Int {
                val b = bodyStream.read()
                if (b >= 0) {
                    total++
                    events.onTransferActivity(1L)
                }
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val r = bodyStream.read(b, off, len)
                if (r > 0) {
                    total += r
                    events.onTransferActivity(r.toLong())
                }
                return r
            }
        }

        runCatching {
            hostFs.writeStreamAtomically(virtualPath, countingStream, if (!isChunked) contentLength else null)
        }.onSuccess {
            events.onClientUpdated(clientId, bytesDelta = countingStream.total)
            events.onLog(LanProtocol.WEBDAV, "INFO", "$username PUT $virtualPath (${countingStream.total} B)")
            if (existed) {
                writeSimpleResponse(output, 204, "No Content", "")
            } else {
                writeSimpleResponse(output, 201, "Created", "")
            }
        }.onFailure { err ->
            writeSimpleResponse(output, 500, "Internal Server Error", err.message ?: "Write failed.")
        }
    }

    private fun handleDelete(virtualPath: String, writable: Boolean, output: OutputStream, username: String) {
        if (!writable) {
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val exists = runCatching { hostFs.stat(virtualPath) != null }.getOrDefault(false)
        if (!exists) {
            writeSimpleResponse(output, 404, "Not Found", "Not found.")
            return
        }
        runCatching { hostFs.delete(virtualPath) }
            .onSuccess { ok ->
                if (ok) {
                    events.onLog(LanProtocol.WEBDAV, "INFO", "$username DELETE $virtualPath")
                    writeSimpleResponse(output, 204, "No Content", "")
                } else {
                    writeSimpleResponse(output, 403, "Forbidden", "Could not delete resource.")
                }
            }
            .onFailure { err ->
                writeSimpleResponse(output, 403, "Forbidden", err.message ?: "Delete failed.")
            }
    }

    private fun handleCopyOrMove(
        move: Boolean,
        sourcePath: String,
        headers: Map<String, String>,
        writable: Boolean,
        output: OutputStream,
        username: String
    ) {
        if (!writable) {
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val destHeader = headers["destination"]
        if (destHeader.isNullOrBlank()) {
            writeSimpleResponse(output, 400, "Bad Request", "Missing Destination header.")
            return
        }
        val destRawPath = extractPathFromUrl(destHeader)
        val destPath = runCatching {
            ScopedHostFileSystem.normalizeVirtualPath(urlDecodePath(destRawPath))
        }.getOrElse {
            writeSimpleResponse(output, 400, "Bad Request", "Invalid Destination path.")
            return
        }
        val overwrite = !headers["overwrite"].equals("F", ignoreCase = true)
        val existed = runCatching { hostFs.stat(destPath) != null }.getOrDefault(false)

        runCatching {
            if (move) {
                hostFs.rename(sourcePath, destPath, overwrite = overwrite)
            } else {
                hostFs.copy(sourcePath, destPath, overwrite = overwrite)
            }
        }.onSuccess {
            val op = if (move) "MOVE" else "COPY"
            events.onLog(LanProtocol.WEBDAV, "INFO", "$username $op $sourcePath -> $destPath")
            if (existed) {
                writeSimpleResponse(output, 204, "No Content", "")
            } else {
                writeSimpleResponse(output, 201, "Created", "")
            }
        }.onFailure { err ->
            writeSimpleResponse(output, 412, "Precondition Failed", err.message ?: "Copy/Move failed.")
        }
    }

    private fun handleLock(
        virtualPath: String,
        headers: Map<String, String>,
        input: InputStream,
        writable: Boolean,
        output: OutputStream
    ) {
        drainBodyIfPresent(headers, input)
        if (!writable) {
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val token = "urn:uuid:${UUID.randomUUID()}"
        activeLocks[token] = virtualPath
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:prop xmlns:D="DAV:">
              <D:lockdiscovery>
                <D:activelock>
                  <D:locktype><D:write/></D:locktype>
                  <D:lockscope><D:exclusive/></D:lockscope>
                  <D:depth>0</D:depth>
                  <D:timeout>Second-600</D:timeout>
                  <D:locktoken><D:href>$token</D:href></D:locktoken>
                </D:activelock>
              </D:lockdiscovery>
            </D:prop>
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/xml; charset=utf-8\r\n")
            append("Lock-Token: <$token>\r\n")
            append("Content-Length: ${xml.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.write(xml)
        output.flush()
    }

    private fun handleUnlock(headers: Map<String, String>, output: OutputStream) {
        val raw = headers["lock-token"]?.trim()?.trim('<', '>') ?: ""
        activeLocks.remove(raw)
        writeSimpleResponse(output, 204, "No Content", "")
    }

    private fun handleBrowserPost(
        virtualPath: String,
        headers: Map<String, String>,
        input: InputStream,
        writable: Boolean,
        output: OutputStream,
        clientId: String,
        username: String
    ) {
        if (!writable) {
            drainBodyIfPresent(headers, input)
            writeSimpleResponse(output, 403, "Forbidden", "Server is in Read-Only mode.")
            return
        }
        val contentType = headers["content-type"].orEmpty()
        val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
        val bounded = BoundedInputStream(input, contentLength)

        if (contentType.contains("multipart/form-data", ignoreCase = true)) {
            val boundary = extractMultipartBoundary(contentType)
            if (boundary.isNullOrBlank()) {
                writeSimpleResponse(output, 400, "Bad Request", "Missing multipart boundary.")
                return
            }
            val uploaded = parseAndSaveMultipartUploads(virtualPath, boundary, bounded, clientId, username)
            events.onLog(LanProtocol.WEBDAV, "INFO", "$username uploaded $uploaded file(s) via browser to $virtualPath")
            redirectBackToDirectory(virtualPath, output)
            return
        }

        if (contentType.contains("application/x-www-form-urlencoded", ignoreCase = true)) {
            if (contentLength > 64L * 1024L) {
                writeSimpleResponse(output, 413, "Payload Too Large", "Form body too large.")
                return
            }
            val formBounded = BoundedInputStream(bounded, 64L * 1024L)
            val rawForm = formBounded.readBytes().toString(StandardCharsets.UTF_8)
            val fields = parseFormUrlEncoded(rawForm)
            val newFolder = fields["mkdir"]?.trim().orEmpty()
            if (newFolder.isNotEmpty()) {
                val target = ScopedHostFileSystem.virtualChildPath(virtualPath, newFolder)
                runCatching { hostFs.createDirectory(target) }
                    .onSuccess { events.onLog(LanProtocol.WEBDAV, "INFO", "$username browser mkdir $target") }
            }
            redirectBackToDirectory(virtualPath, output)
            return
        }

        drainBodyIfPresent(headers, bounded)
        redirectBackToDirectory(virtualPath, output)
    }

    private fun parseAndSaveMultipartUploads(
        dirVirtualPath: String,
        boundary: String,
        input: InputStream,
        clientId: String,
        username: String
    ): Int {
        // Streaming boundary parser: reads chunks from `input`, finds `\r\n--<boundary>`, writes file payload to disk.
        val delimiter = "--$boundary".toByteArray(StandardCharsets.US_ASCII)
        val rawStream = BufferedInputStream(input, 64 * 1024)
        var uploadedCount = 0

        // Advance past preamble to first boundary
        if (!skipUntilSequence(rawStream, delimiter)) return 0

        while (true) {
            val b1 = rawStream.read()
            val b2 = rawStream.read()
            if (b1 < 0 || b2 < 0) break
            if (b1 == '-'.code && b2 == '-'.code) break // closing `--`

            // Consume CRLF after boundary line
            if (b1 != '\r'.code || b2 != '\n'.code) {
                while (true) {
                    val c = rawStream.read()
                    if (c < 0 || c == '\n'.code) break
                }
            }

            // Read part headers until blank line
            val partHeaders = mutableListOf<String>()
            while (true) {
                val hLine = readAsciiLine(rawStream) ?: break
                if (hLine.isEmpty()) break
                partHeaders += hLine
            }

            val disp = partHeaders.firstOrNull { it.startsWith("Content-Disposition:", ignoreCase = true) }.orEmpty()
            val rawFilename = Regex("filename=\"([^\"]*)\"").find(disp)?.groupValues?.getOrNull(1)
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                ?.trim()

            val nextBoundaryToken = "\r\n--$boundary".toByteArray(StandardCharsets.US_ASCII)
            if (!rawFilename.isNullOrBlank()) {
                val safeName = rawFilename.replace(Regex("[\u0000/\\\\]"), "_")
                val target = ScopedHostFileSystem.virtualChildPath(dirVirtualPath, safeName)
                var partBytes = 0L
                val partReader = BoundaryDelimitedInputStream(rawStream, nextBoundaryToken)
                val tracked = object : InputStream() {
                    override fun read(): Int {
                        val v = partReader.read()
                        if (v >= 0) {
                            partBytes++
                            events.onTransferActivity(1L)
                        }
                        return v
                    }

                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        val r = partReader.read(b, off, len)
                        if (r > 0) {
                            partBytes += r
                            events.onTransferActivity(r.toLong())
                        }
                        return r
                    }
                }
                hostFs.writeStreamAtomically(target, tracked)
                events.onClientUpdated(clientId, bytesDelta = partBytes)
                events.onLog(LanProtocol.WEBDAV, "INFO", "$username uploaded $target ($partBytes B)")
                uploadedCount++
            } else {
                // Drain non-file form part until boundary
                val partReader = BoundaryDelimitedInputStream(rawStream, nextBoundaryToken)
                val buf = ByteArray(4096)
                while (partReader.read(buf) >= 0) { /* discard */ }
            }
        }
        return uploadedCount
    }

    private fun redirectBackToDirectory(virtualPath: String, output: OutputStream) {
        val location = buildHref(virtualPath, isDirectory = true)
        val hdr = "HTTP/1.1 303 See Other\r\nLocation: $location\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.flush()
    }

    private fun buildDirectoryHtml(
        virtualPath: String,
        entries: List<ScopedHostEntry>,
        writable: Boolean
    ): String {
        val quota = hostFs.getQuota()
        val availText = formatHumanBytes(quota.availableBytes)
        val totalText = formatHumanBytes(quota.totalBytes)
        val actionHref = escapeXml(buildHref(virtualPath, isDirectory = true))
        val breadcrumbsHtml = buildString {
            append("<a href=\"/\">Root</a>")
            var acc = ""
            virtualPath.trim('/').split('/').filter { it.isNotEmpty() }.forEach { seg ->
                acc += "/$seg"
                append(" / <a href=\"").append(escapeXml(buildHref(acc, true))).append("\">")
                append(escapeXml(seg)).append("</a>")
            }
        }
        val rowsHtml = buildString {
            if (virtualPath != "/") {
                val parent = virtualPath.substringBeforeLast('/').ifEmpty { "/" }
                append("<tr><td colspan=\"3\"><a href=\"")
                append(escapeXml(buildHref(parent, true)))
                append("\">.. (Parent Directory)</a></td></tr>\n")
            }
            for (e in entries) {
                val href = escapeXml(buildHref(e.virtualPath, e.isDirectory))
                val icon = if (e.isDirectory) "&#128193;" else "&#128196;"
                val sizeLabel = if (e.isDirectory) "Folder" else formatHumanBytes(e.sizeBytes)
                val dateLabel = formatIso8601(e.lastModifiedMs).replace('T', ' ').removeSuffix("Z")
                append("<tr>")
                append("<td>$icon <a href=\"$href\">${escapeXml(e.name)}</a></td>")
                append("<td class=\"num\">$sizeLabel</td>")
                append("<td class=\"num\">$dateLabel</td>")
                append("</tr>\n")
            }
            if (entries.isEmpty()) {
                append("<tr><td colspan=\"3\" class=\"empty\">This directory is empty.</td></tr>\n")
            }
        }
        val uploadFormsHtml = if (writable) {
            """
            <div class="toolbar">
              <form method="post" action="$actionHref" enctype="multipart/form-data">
                <label>Upload files: <input type="file" name="file" multiple required /></label>
                <button type="submit">Upload</button>
              </form>
              <form method="post" action="$actionHref">
                <input type="text" name="mkdir" placeholder="New folder name" required />
                <button type="submit">Create Folder</button>
              </form>
            </div>
            """.trimIndent()
        } else {
            "<div class=\"badge\">Read-Only Mode Enabled</div>"
        }

        return """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>1337 Suite LAN Explorer - ${escapeXml(virtualPath)}</title>
              <style>
                :root { color-scheme: light dark; font-family: system-ui, -apple-system, sans-serif; }
                body { max-width: 960px; margin: 0 auto; padding: 16px; line-height: 1.45; }
                header { display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px; align-items: baseline; border-bottom: 1px solid #8884; padding-bottom: 10px; }
                .crumbs { margin: 12px 0; font-size: 0.95rem; word-break: break-all; }
                .toolbar { display: flex; flex-wrap: wrap; gap: 12px; margin: 12px 0; padding: 10px; border: 1px solid #8884; border-radius: 8px; }
                .badge { display: inline-block; padding: 4px 10px; border-radius: 6px; border: 1px solid #8884; margin: 8px 0; font-size: 0.85rem; }
                table { width: 100%; border-collapse: collapse; margin-top: 8px; }
                th, td { text-align: left; padding: 8px 6px; border-bottom: 1px solid #8883; }
                td.num, th.num { text-align: right; white-space: nowrap; font-variant-numeric: tabular-nums; }
                a { color: #2b7de9; text-decoration: none; }
                a:hover { text-decoration: underline; }
                .empty { text-align: center; opacity: 0.7; padding: 24px; }
              </style>
            </head>
            <body>
              <header>
                <strong>1337 Suite LAN File Host</strong>
                <span>$availText free / $totalText</span>
              </header>
              <div class="crumbs">$breadcrumbsHtml</div>
              $uploadFormsHtml
              <table>
                <thead><tr><th>Name</th><th class="num">Size</th><th class="num">Modified (UTC)</th></tr></thead>
                <tbody>$rowsHtml</tbody>
              </table>
            </body>
            </html>
        """.trimIndent()
    }

    private data class BasicAuthCheck(val authenticated: Boolean, val username: String)

    private fun checkAuth(authHeader: String?): BasicAuthCheck {
        if (authHeader.isNullOrBlank() || !authHeader.startsWith("Basic ", ignoreCase = true)) {
            return BasicAuthCheck(false, "")
        }
        val decoded = runCatching {
            String(Base64.getDecoder().decode(authHeader.substring(6).trim()), StandardCharsets.UTF_8)
        }.getOrNull() ?: return BasicAuthCheck(false, "")
        val colon = decoded.indexOf(':')
        if (colon < 0) return BasicAuthCheck(false, "")
        val user = decoded.substring(0, colon)
        val pass = decoded.substring(colon + 1)
        val ok = LanAuthMatcher.verifyCredentials(
            expectedUser = config.username,
            expectedPass = config.password,
            providedUser = user,
            providedPass = pass
        )
        return BasicAuthCheck(ok, if (ok) user else "")
    }

    private fun writeUnauthorized(output: OutputStream) {
        val body = "Authentication required.".toByteArray(StandardCharsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 401 Unauthorized\r\n")
            append("WWW-Authenticate: Basic realm=\"1337 Suite LAN Server\"\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun writeSimpleResponse(output: OutputStream, code: Int, reason: String, message: String) {
        val body = message.toByteArray(StandardCharsets.UTF_8)
        val hdr = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun drainBodyIfPresent(headers: Map<String, String>, input: InputStream) {
        val len = headers["content-length"]?.toLongOrNull() ?: 0L
        if (len <= 0L) return
        val buf = ByteArray(4096)
        var rem = minOf(len, 256L * 1024L)
        while (rem > 0L) {
            val r = input.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
            if (r <= 0) break
            rem -= r
        }
    }

    private fun buildHref(virtualPath: String, isDirectory: Boolean): String {
        if (virtualPath == "/") return "/"
        val encoded = virtualPath.trim('/').split('/').joinToString("/") { seg ->
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
        }
        return if (isDirectory) "/$encoded/" else "/$encoded"
    }

    private fun urlDecodePath(rawPath: String): String {
        // Preserve literal '+' signs in filenames by encoding '+' as '%2B' before URLDecoder
        return URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
    }

    private fun extractPathFromUrl(rawDest: String): String {
        val trimmed = rawDest.trim()
        val schemeIdx = trimmed.indexOf("://")
        return if (schemeIdx >= 0) {
            val slashIdx = trimmed.indexOf('/', schemeIdx + 3)
            if (slashIdx >= 0) trimmed.substring(slashIdx) else "/"
        } else {
            trimmed
        }
    }

    private fun buildEtag(entry: ScopedHostEntry): String =
        "\"${entry.sizeBytes}-${entry.lastModifiedMs}\""

    private fun formatRfc1123(ms: Long): String {
        val sdf = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        return sdf.format(Date(ms.coerceAtLeast(0L)))
    }

    private fun formatIso8601(ms: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(ms.coerceAtLeast(0L)))
    }

    private fun escapeXml(raw: String): String = buildString(raw.length) {
        for (c in raw) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(c)
            }
        }
    }

    private fun formatHumanBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576L -> String.format(Locale.US, "%.2f MB", b / 1_048_576.0)
            b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> "$b B"
        }
    }

    private fun extractMultipartBoundary(contentType: String): String? {
        val match = Regex("boundary=(\"([^\"]+)\"|([^;\\s]+))", RegexOption.IGNORE_CASE)
            .find(contentType) ?: return null
        return match.groupValues[2].ifEmpty { match.groupValues[3] }
    }

    private fun parseFormUrlEncoded(raw: String): Map<String, String> {
        if (raw.isBlank()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) null else {
                val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                k to v
            }
        }.toMap()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b < 0) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 16 * 1024) throw IOException("HTTP line too long.")
        }
        return baos.toString(StandardCharsets.UTF_8.name())
    }

    private fun skipUntilSequence(input: InputStream, seq: ByteArray): Boolean {
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) return false
            val target = seq[matched].toInt() and 0xFF
            if (b == target) {
                matched++
                if (matched == seq.size) return true
            } else {
                matched = if (b == (seq[0].toInt() and 0xFF)) 1 else 0
            }
        }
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
            val r = delegate.read(b, off, toRead)
            if (r > 0) remaining -= r
            return r
        }
    }

    private class ChunkedBodyInputStream(
        private val delegate: InputStream
    ) : InputStream() {
        private var chunkRemaining = 0L
        private var finished = false

        override fun read(): Int {
            val one = ByteArray(1)
            val r = read(one, 0, 1)
            return if (r < 0) -1 else (one[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (finished) return -1
            if (chunkRemaining <= 0L) {
                if (!readNextChunkSize()) return -1
            }
            val toRead = minOf(len.toLong(), chunkRemaining).toInt()
            val r = delegate.read(b, off, toRead)
            if (r > 0) {
                chunkRemaining -= r
                if (chunkRemaining == 0L) {
                    // Consume trailing CRLF after chunk payload
                    readCrLf()
                }
            } else if (r < 0) {
                finished = true
            }
            return r
        }

        private fun readNextChunkSize(): Boolean {
            val line = buildString {
                while (length < 4096) {
                    val ch = delegate.read()
                    if (ch < 0) break
                    if (ch == '\n'.code) break
                    if (ch != '\r'.code) append(ch.toChar())
                }
            }.substringBefore(';').trim()
            val size = line.toLongOrNull(16) ?: -1L
            if (size <= 0L) {
                finished = true
                return false
            }
            chunkRemaining = size
            return true
        }

        private fun readCrLf() {
            val c1 = delegate.read()
            if (c1 == '\r'.code) delegate.read()
        }
    }

    /**
     * Streams multipart part bytes cleanly until `delimiter` is encountered, leaving the
     * underlying stream positioned immediately after `delimiter` for subsequent parts.
     */
    private class BoundaryDelimitedInputStream(
        private val input: BufferedInputStream,
        private val delimiter: ByteArray
    ) : InputStream() {
        private val lookahead = ByteArray(delimiter.size)
        private var lookaheadLen = 0
        private var eof = false

        override fun read(): Int {
            if (eof && lookaheadLen == 0) return -1
            while (lookaheadLen < delimiter.size && !eof) {
                val b = input.read()
                if (b < 0) {
                    eof = true
                    break
                }
                lookahead[lookaheadLen++] = b.toByte()
            }
            if (lookaheadLen == delimiter.size && matchesDelimiter()) {
                lookaheadLen = 0
                eof = true
                return -1
            }
            if (lookaheadLen == 0) return -1
            val out = lookahead[0].toInt() and 0xFF
            System.arraycopy(lookahead, 1, lookahead, 0, lookaheadLen - 1)
            lookaheadLen--
            return out
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (eof && lookaheadLen == 0) return -1
            var written = 0
            while (written < len) {
                val next = read()
                if (next < 0) {
                    return if (written == 0) -1 else written
                }
                b[off + written] = next.toByte()
                written++
            }
            return written
        }

        private fun matchesDelimiter(): Boolean {
            for (i in delimiter.indices) {
                if (lookahead[i] != delimiter[i]) return false
            }
            return true
        }
    }
}
