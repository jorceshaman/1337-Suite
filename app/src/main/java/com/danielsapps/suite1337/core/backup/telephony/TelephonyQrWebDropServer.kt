package com.danielsapps.suite1337.core.backup.telephony

import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.SecureRandom
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Ephemeral LAN-only HTTP/1.1 QR Web-Drop server serving selected backup archives under a
 * random 128-bit `/drop/<token>/` route for 10 minutes with deterministic [close] teardown.
 */
class TelephonyQrWebDropServer(
    private val filesToServe: List<File>,
    private val allowLoopbackForTesting: Boolean = false
) : Closeable {
    private var serverSocket: ServerSocket? = null
    private var scope: CoroutineScope? = null
    private var acceptJob: Job? = null
    private var autoStopJob: Job? = null
    private val token: String = generateTokenHex()
    private val filesByName = filesToServe.filter { it.isFile }.associateBy { it.name }

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var activeUrl: String = ""
        private set

    @Synchronized
    fun start(lanIpv4: String? = null): String {
        if (serverSocket != null) return activeUrl
        val host = lanIpv4?.takeIf { it.isNotBlank() }
            ?: LanNetworkInspector.discoverLanInterfaces().firstOrNull()?.ipv4Address
            ?: "127.0.0.1"
        val sock = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(0))
        }
        serverSocket = sock
        boundPort = sock.localPort
        activeUrl = "http://$host:$boundPort/drop/$token/"

        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s
        acceptJob = s.launch {
            while (!sock.isClosed) {
                val client = try {
                    sock.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    if (sock.isClosed) break else continue
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, allowLoopbackForTesting)) {
                    runCatching { client.close() }
                    continue
                }
                s.launch { handleClient(client) }
            }
        }
        autoStopJob = s.launch {
            delay(AUTO_STOP_TIMEOUT_MS)
            close()
        }
        return activeUrl
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val inp = BufferedInputStream(sock.getInputStream(), 8192)
            val out = sock.getOutputStream()
            val reqLine = readAsciiLine(inp) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2 || parts[0].uppercase(Locale.US) != "GET") {
                out.write("HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val rawPath = parts[1].substringBefore('?')
            val prefix = "/drop/$token/"
            if (!rawPath.startsWith(prefix)) {
                out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val requested = rawPath.removePrefix(prefix)
            if (requested.isEmpty()) {
                val html = buildIndexHtml()
                val bytes = html.toByteArray(Charsets.UTF_8)
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        .toByteArray()
                )
                out.write(bytes)
                out.flush()
                return
            }
            val file = filesByName[requested]
            if (file == null || !file.isFile) {
                out.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val header = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Length: ${file.length()}\r\n" +
                "Content-Disposition: attachment; filename=\"${file.name.replace("\"", "_")}\"\r\n" +
                "Connection: close\r\n\r\n"
            out.write(header.toByteArray(Charsets.UTF_8))
            FileInputStream(file).use { fis ->
                fis.copyTo(out, TelephonyBackupRules.STREAM_BUFFER_BYTES)
            }
            out.flush()
        }
    }

    private fun buildIndexHtml(): String = buildString {
        append("<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
        append("<title>1337 Suite Backup Drop</title><style>body{font-family:system-ui,sans-serif;padding:24px;max-width:520px;margin:0 auto}")
        append("a{display:block;padding:14px;margin:10px 0;background:#0f172a;color:#fff;border-radius:10px;text-decoration:none}</style></head><body>")
        append("<h2>SMS &amp; Call Log Backups</h2>")
        filesByName.values.forEach { f ->
            append("<a href=\"/drop/").append(token).append('/').append(f.name).append("\">")
                .append(f.name).append(" (").append(f.length() / 1024L).append(" KB)</a>")
        }
        append("</body></html>")
    }

    private fun readAsciiLine(inp: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 4096) {
            val b = inp.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return sb.toString()
    }

    @Synchronized
    override fun close() {
        runCatching { autoStopJob?.cancel() }
        runCatching { acceptJob?.cancel() }
        runCatching { serverSocket?.close() }
        runCatching { scope?.cancel() }
        autoStopJob = null
        acceptJob = null
        serverSocket = null
        scope = null
    }

    companion object {
        private const val AUTO_STOP_TIMEOUT_MS = 10L * 60L * 1000L

        private fun generateTokenHex(): String {
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun encodeQrMatrix(content: String, sizePx: Int = 512): BooleanArray {
            val dim = sizePx.coerceIn(128, 1024)
            val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, dim, dim)
            val pixels = BooleanArray(dim * dim)
            for (y in 0 until dim) {
                for (x in 0 until dim) {
                    pixels[y * dim + x] = bitMatrix.get(x, y)
                }
            }
            return pixels
        }
    }
}
