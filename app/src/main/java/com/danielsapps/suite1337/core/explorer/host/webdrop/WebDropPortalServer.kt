package com.danielsapps.suite1337.core.explorer.host.webdrop

import android.os.StatFs
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.LocalNetworkPermissionCoordinator
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Self-contained LAN HTTP Web-Drop portal server with:
 * - Ephemeral UUID path token + optional 6-digit PIN + TTL expiry
 * - Zero-install HTML5 drag-and-drop multi-file uploader streaming directly to `.1337part` files
 * - `StatFs` free-space checks (`507 Insufficient Storage`), filename sanitization, and Tab 1
 *   progress/completion tracking in [UnifiedTransferRegistry]
 * - Bidirectional UTF-8 clipboard exchange (capped at `256 KiB`)
 * - Immediate route/token revocation and socket teardown on [stop]
 */
class WebDropPortalServer(
    private val bindAddress: InetAddress,
    private val port: Int,
    private val destinationDir: File,
    private val requirePin: Boolean,
    private val ttlMs: Long = WebDropTokenAndPathGuard.DEFAULT_TTL_MS,
    private val unifiedTransferRegistry: UnifiedTransferRegistry? = null,
    private val allowLoopbackForTesting: Boolean = false,
    private val availableBytesProbe: (File) -> Long = ::queryAvailableBytes,
    private val onFileReceived: ((File) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "LanWebDropWorker").apply { isDaemon = true }
    }

    @Volatile
    var boundPort: Int = port
        private set

    @Volatile
    var sessionToken: WebDropSessionToken = WebDropTokenAndPathGuard.generateSessionToken(requirePin, ttlMs)
        private set

    @Volatile
    var isRunning: Boolean = false
        private set

    private val receivedCounter = AtomicInteger(0)
    private val _receivedCount = MutableStateFlow(0)
    val receivedCount: StateFlow<Int> = _receivedCount.asStateFlow()

    private val _clipboardText = MutableStateFlow("")
    val clipboardText: StateFlow<String> = _clipboardText.asStateFlow()

    val portalUrl: String
        get() = "http://${bindAddress.hostAddress}:$boundPort/drop/${sessionToken.tokenUuid}"

    fun start() {
        if (isRunning) return
        if (!allowLoopbackForTesting) {
            LocalNetworkPermissionCoordinator.ensureLanPermissionOrThrow(bindAddress)
        }
        destinationDir.mkdirs()
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, port))
        }
        serverSocket = ss
        boundPort = ss.localPort
        isRunning = true

        acceptThread = Thread({
            while (isRunning) {
                val client = try {
                    ss.accept()
                } catch (_: Throwable) {
                    break
                }
                if (!LanNetworkInspector.isAllowedPeerAddress(client.inetAddress, allowLoopbackForTesting)) {
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                workerPool.execute { handleConnection(client) }
            }
        }, "LanWebDropAccept").apply {
            isDaemon = true
            start()
        }
    }

    fun regenerateToken(requirePinOverride: Boolean = requirePin): WebDropSessionToken {
        sessionToken.revoke()
        val next = WebDropTokenAndPathGuard.generateSessionToken(requirePinOverride, ttlMs)
        sessionToken = next
        return next
    }

    fun setClipboardText(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        _clipboardText.value = if (bytes.size <= WebDropTokenAndPathGuard.MAX_CLIPBOARD_BYTES) {
            text
        } else {
            String(bytes, 0, WebDropTokenAndPathGuard.MAX_CLIPBOARD_BYTES, StandardCharsets.UTF_8)
        }
    }

    fun stop() {
        isRunning = false
        sessionToken.revoke()
        _clipboardText.value = ""
        runCatching { serverSocket?.close() }
        serverSocket = null
        clientSockets.forEach { runCatching { it.close() } }
        clientSockets.clear()
        workerPool.shutdownNow()
    }

    private fun handleConnection(socket: Socket) {
        try {
            socket.soTimeout = 60_000
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val output = socket.getOutputStream()
            val reqLine = readAsciiLine(input) ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) {
                writeText(output, 400, "Bad Request", "text/plain", "Malformed request.")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
                }
            }
            if (!isRunning) {
                writeText(output, 404, "Not Found", "text/plain", "Portal closed.")
                return
            }
            val pathOnly = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))
            if (!pathOnly.startsWith("/drop/")) {
                writeText(output, 404, "Not Found", "text/plain", "Not found.")
                return
            }
            val rest = pathOnly.removePrefix("/drop/")
            val tokenSeg = rest.substringBefore('/')
            val subRoute = if ('/' in rest) "/" + rest.substringAfter('/') else "/"
            val activeToken = sessionToken
            if (subRoute == "/" && method == "GET") {
                if (!activeToken.isValid(tokenSeg, candidatePin = activeToken.pinCode)) {
                    writeText(output, 403, "Forbidden", "text/plain", "Token expired or invalid.")
                    return
                }
                writeText(output, 200, "OK", "text/html; charset=utf-8", buildPortalHtml(tokenSeg, activeToken.pinCode != null))
                return
            }
            val candidatePin = headers["x-drop-pin"] ?: query["pin"]
            if (!activeToken.isValid(tokenSeg, candidatePin)) {
                writeText(output, 403, "Forbidden", "application/json", """{"error":"invalid_token_or_pin"}""")
                return
            }

            when {
                subRoute == "/upload" && (method == "PUT" || method == "POST") ->
                    handleUpload(query, headers, input, output)
                subRoute == "/clipboard" && method == "GET" ->
                    writeText(output, 200, "OK", "application/json", ImmichJson.stringify(ImmichJson.obj("text" to _clipboardText.value)))
                subRoute == "/clipboard" && method == "POST" -> {
                    val len = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, WebDropTokenAndPathGuard.MAX_CLIPBOARD_BYTES)
                    val buf = ByteArray(len)
                    var read = 0
                    while (read < len) {
                        val n = input.read(buf, read, len - read)
                        if (n <= 0) break
                        read += n
                    }
                    setClipboardText(String(buf, 0, read, StandardCharsets.UTF_8))
                    writeText(output, 200, "OK", "application/json", """{"ok":true}""")
                }
                else -> writeText(output, 404, "Not Found", "text/plain", "Not found.")
            }
        } catch (_: Throwable) {
            // Connection dropped or closed on stop.
        } finally {
            clientSockets.remove(socket)
            runCatching { socket.close() }
        }
    }

    private fun handleUpload(
        query: Map<String, String>,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream
    ) {
        val rawName = headers["x-file-name"] ?: query["name"]
        val safeName = WebDropTokenAndPathGuard.sanitizeUploadFileName(rawName)
            ?: run {
                writeText(output, 400, "Bad Request", "application/json", """{"error":"invalid_filename"}""")
                return
            }
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        val avail = availableBytesProbe(destinationDir)
        if (!WebDropTokenAndPathGuard.checkAvailableSpace(avail, contentLength)) {
            writeText(output, 507, "Insufficient Storage", "application/json", """{"error":"insufficient_storage"}""")
            return
        }
        val finalFile = WebDropTokenAndPathGuard.resolveCollisionFreeFile(destinationDir, safeName)
        val partFile = File(finalFile.parentFile, ".${finalFile.name}.1337part")
        val transferId = "webdrop_${UUID.randomUUID().toString().replace("-", "").take(12)}"

        unifiedTransferRegistry?.let { reg ->
            scope.launch {
                runCatching {
                    reg.ledger.getOrCreateTransfer(
                        explicitTransferId = transferId,
                        batchId = "webdrop",
                        direction = TransferRecordDirection.DOWNLOAD,
                        mechanism = TransferMechanism.LAN_SHARE,
                        protocolLabel = "LAN Web-Drop",
                        title = finalFile.name,
                        sourceUri = "http://lan-browser/${finalFile.name}",
                        destParentUri = destinationDir.absolutePath,
                        destDisplayName = finalFile.name,
                        partUriOrToken = partFile.absolutePath,
                        totalBytes = contentLength.coerceAtLeast(0L)
                    )
                    reg.ledger.markActive(transferId)
                }
            }
        }

        var written = 0L
        var lastReportMs = 0L
        try {
            FileOutputStream(partFile).use { out ->
                val buf = ByteArray(64 * 1024)
                var rem = if (contentLength >= 0L) contentLength else Long.MAX_VALUE
                while (rem > 0L) {
                    val want = minOf(buf.size.toLong(), rem).toInt()
                    val n = input.read(buf, 0, want)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    written += n
                    if (contentLength >= 0L) rem -= n
                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= 250L) {
                        lastReportMs = now
                        unifiedTransferRegistry?.updateLiveProgress(
                            transferId = transferId,
                            currentBytes = written,
                            totalBytes = contentLength.coerceAtLeast(written),
                            state = ResumableTransferState.ACTIVE
                        )
                    }
                }
                out.flush()
            }
            if (contentLength >= 0L && written != contentLength) {
                throw IllegalStateException("Incomplete upload ($written / $contentLength bytes)")
            }
            Files.move(
                partFile.toPath(),
                finalFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
            val count = receivedCounter.incrementAndGet()
            _receivedCount.value = count
            unifiedTransferRegistry?.let { reg ->
                reg.clearLiveProgress(transferId)
                scope.launch { runCatching { reg.ledger.markCompleted(transferId, written, finalFile.absolutePath) } }
            }
            onFileReceived?.invoke(finalFile)
            writeText(
                output,
                200,
                "OK",
                "application/json",
                ImmichJson.stringify(ImmichJson.obj("saved" to finalFile.name, "bytes" to written))
            )
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            unifiedTransferRegistry?.let { reg ->
                reg.clearLiveProgress(transferId)
                scope.launch { runCatching { reg.ledger.markFailed(transferId, t.message ?: "Upload failed") } }
            }
            writeText(output, 500, "Internal Server Error", "application/json", """{"error":"write_failed"}""")
        }
    }

    private fun buildPortalHtml(token: String, requirePin: Boolean): String = """
        <!doctype html>
        <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>1337 Suite Web-Drop</title>
        <style>
        body{font-family:system-ui,sans-serif;background:#0b0e14;color:#e6edf3;margin:0;padding:24px;max-width:680px;margin-inline:auto}
        .card{background:#151b26;border:1px solid #2b3446;border-radius:14px;padding:18px;margin-bottom:16px}
        .drop{border:2px dashed #29b6f6;border-radius:12px;padding:34px;text-align:center;cursor:pointer}
        input,textarea,button{font:inherit;border-radius:8px;padding:10px 12px;border:1px solid #354156;background:#0f141d;color:#e6edf3}
        button{background:#0288d1;border:none;color:#fff;cursor:pointer;font-weight:600}
        textarea{width:100%;box-sizing:border-box;min-height:96px;margin:8px 0}
        .status{font-size:.9rem;color:#98c379;white-space:pre-wrap;margin-top:8px}
        </style></head><body>
        <div class="card"><h2>1337 Suite LAN Web-Drop</h2>
        ${if (requirePin) """<p><label>PIN: <input id="pin" maxlength="6" inputmode="numeric" placeholder="6-digit PIN"></label></p>""" else ""}
        <div id="drop" class="drop">Drop files here or click to select<br><input id="picker" type="file" multiple style="display:none"></div>
        <div id="status" class="status"></div></div>
        <div class="card"><h3>Shared Clipboard</h3>
        <textarea id="clip" placeholder="Paste text to send to phone…"></textarea>
        <button onclick="pushClip()">Send Clipboard</button> <button onclick="pullClip()">Refresh from Phone</button></div>
        <script>
        const base='/drop/$token';
        const pinHdr=()=>document.getElementById('pin')?{'X-Drop-Pin':document.getElementById('pin').value.trim()}:{};
        const st=m=>document.getElementById('status').textContent=m;
        const drop=document.getElementById('drop'),picker=document.getElementById('picker');
        drop.onclick=()=>picker.click();
        drop.ondragover=e=>{e.preventDefault();};
        drop.ondrop=e=>{e.preventDefault();uploadAll(e.dataTransfer.files);};
        picker.onchange=()=>uploadAll(picker.files);
        async function uploadAll(files){
          for(const f of files){
            st('Uploading '+f.name+'…');
            const r=await fetch(base+'/upload?name='+encodeURIComponent(f.name),{method:'PUT',headers:pinHdr(),body:f});
            st(r.ok?'Saved '+f.name:'Failed '+f.name+' ('+r.status+')');
          }
        }
        async function pushClip(){
          const r=await fetch(base+'/clipboard',{method:'POST',headers:pinHdr(),body:document.getElementById('clip').value});
          st(r.ok?'Clipboard sent.':'Clipboard failed ('+r.status+')');
        }
        async function pullClip(){
          const r=await fetch(base+'/clipboard',{headers:pinHdr()});
          if(r.ok){const j=await r.json();document.getElementById('clip').value=j.text||'';st('Clipboard refreshed.');}
          else st('PIN/token rejected ('+r.status+')');
        }
        </script></body></html>
    """.trimIndent()

    private fun writeText(output: OutputStream, code: Int, reason: String, contentType: String, body: String) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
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

    companion object {
        const val DEFAULT_WEBDROP_PORT: Int = 8088

        private fun queryAvailableBytes(dir: File): Long =
            runCatching { StatFs(dir.absolutePath).availableBytes }.getOrElse { dir.usableSpace }
    }
}
