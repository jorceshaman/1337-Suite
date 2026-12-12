package com.danielsapps.suite1337.core.explorer.host.protocols

import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostEntry
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Pure-Kotlin / Java RFC 959 + RFC 4217 Explicit FTPS (`AUTH TLS`, `PBSZ 0`, `PROT P`)
 * server bound strictly to a LAN interface.
 */
class FtpFtpsProtocolServer(
    private val bindAddress: InetAddress,
    private val config: LanServerConfig,
    private val hostFs: ScopedHostFileSystem,
    private val sslContext: SSLContext?,
    private val events: HostServerEventSink
) : LanProtocolServer {

    override val protocol: LanProtocol = LanProtocol.FTP

    @Volatile
    override var boundPort: Int = config.ftpPort
        private set

    @Volatile
    private var running = false

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "LanFtpWorker").apply { isDaemon = true }
    }

    override fun start() {
        if (running) return
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, config.ftpPort))
        }
        serverSocket = ss
        boundPort = ss.localPort
        running = true
        events.onLog(
            LanProtocol.FTP,
            "INFO",
            "FTP${if (sslContext != null) "/FTPS" else ""} listening on ${bindAddress.hostAddress}:$boundPort"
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
                        LanProtocol.FTP,
                        "WARN",
                        "Rejected non-LAN peer ${client.inetAddress.hostAddress}"
                    )
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                workerPool.execute {
                    handleSession(client)
                }
            }
        }, "LanFtpAccept").apply {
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
        workerPool.shutdownNow()
        events.onLog(LanProtocol.FTP, "INFO", "FTP/FTPS server stopped.")
    }

    private fun handleSession(initialSocket: Socket) {
        val clientId = "ftp_${UUID.randomUUID().toString().take(8)}"
        val remoteIp = initialSocket.inetAddress?.hostAddress ?: "unknown"
        val now = System.currentTimeMillis()
        events.onClientConnected(
            ConnectedClientInfo(
                id = clientId,
                protocol = LanProtocol.FTP,
                remoteAddress = remoteIp,
                username = "(authenticating)",
                connectedAtMs = now,
                lastActivityMs = now
            )
        )

        var activeSocket: Socket = initialSocket
        var passiveListener: ServerSocket? = null

        try {
            activeSocket.soTimeout = 120_000
            var reader = BufferedReader(InputStreamReader(activeSocket.getInputStream(), StandardCharsets.UTF_8))
            var writer = BufferedWriter(OutputStreamWriter(activeSocket.getOutputStream(), StandardCharsets.UTF_8))

            fun send(line: String) {
                writer.write(line)
                writer.write("\r\n")
                writer.flush()
            }

            send("220 1337 Suite LAN FTP/FTPS Server Ready")

            var pendingUser: String? = null
            var authenticated = false
            var isAnonymousReadOnly = false
            var authenticatedUser = ""
            var currentDir = "/"
            var tlsActive = false
            var protPrivate = false
            var binaryType = true
            var restartOffset = 0L
            var renameFromPath: String? = null

            fun closePassive() {
                runCatching { passiveListener?.close() }
                passiveListener = null
            }

            fun isWriteAllowed(): Boolean = !hostFs.readOnly && !isAnonymousReadOnly

            fun resolveClientPath(arg: String): String {
                val cleanArg = arg.trim()
                val raw = if (cleanArg.startsWith("/")) {
                    cleanArg
                } else if (currentDir == "/") {
                    "/$cleanArg"
                } else {
                    "$currentDir/$cleanArg"
                }
                val parts = ArrayDeque<String>()
                for (seg in raw.replace('\\', '/').split('/')) {
                    when {
                        seg.isEmpty() || seg == "." -> Unit
                        seg == ".." -> if (parts.isNotEmpty()) parts.removeLast()
                        else -> parts.addLast(seg)
                    }
                }
                return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
            }

            fun openDataSocket(): Socket {
                val listener = passiveListener ?: throw IOException("No passive data socket open (use PASV/EPSV).")
                listener.soTimeout = 30_000
                val dataRaw = listener.accept()
                closePassive()
                if (!LanNetworkInspector.isAllowedPeerAddress(dataRaw.inetAddress, config.allowLoopbackForTesting) ||
                    dataRaw.inetAddress != activeSocket.inetAddress
                ) {
                    runCatching { dataRaw.close() }
                    throw SecurityException("Rejected non-LAN or peer-mismatched data connection.")
                }
                dataRaw.soTimeout = 60_000
                if (protPrivate) {
                    val ctx = sslContext ?: throw IOException("TLS unavailable for data channel.")
                    val sslData = ctx.socketFactory.createSocket(
                        dataRaw,
                        dataRaw.inetAddress.hostAddress,
                        dataRaw.port,
                        true
                    ) as SSLSocket
                    sslData.useClientMode = false
                    sslData.startHandshake()
                    return sslData
                }
                return dataRaw
            }

            while (running && !activeSocket.isClosed) {
                val rawLine = readBoundedControlLine(reader) ?: break
                val trimmed = rawLine.trimEnd('\r', '\n')
                if (trimmed.isEmpty()) continue
                val spaceIdx = trimmed.indexOf(' ')
                val cmd = (if (spaceIdx < 0) trimmed else trimmed.substring(0, spaceIdx)).uppercase(Locale.US)
                val arg = if (spaceIdx < 0) "" else trimmed.substring(spaceIdx + 1)
                events.onClientUpdated(clientId)

                when (cmd) {
                    "AUTH" -> {
                        val mech = arg.trim().uppercase(Locale.US)
                        if (mech != "TLS" && mech != "SSL") {
                            send("504 Unsupported AUTH mechanism.")
                        } else if (sslContext == null) {
                            send("421 TLS certificate unavailable.")
                        } else if (tlsActive) {
                            send("503 TLS already active.")
                        } else {
                            send("234 Proceed with TLS negotiation.")
                            val upgraded = sslContext.socketFactory.createSocket(
                                activeSocket,
                                activeSocket.inetAddress.hostAddress,
                                activeSocket.port,
                                true
                            ) as SSLSocket
                            upgraded.useClientMode = false
                            upgraded.soTimeout = 120_000
                            upgraded.startHandshake()
                            clientSockets.remove(activeSocket)
                            clientSockets.add(upgraded)
                            activeSocket = upgraded
                            reader = BufferedReader(InputStreamReader(activeSocket.getInputStream(), StandardCharsets.UTF_8))
                            writer = BufferedWriter(OutputStreamWriter(activeSocket.getOutputStream(), StandardCharsets.UTF_8))
                            tlsActive = true
                            events.onLog(LanProtocol.FTP, "INFO", "Client $remoteIp upgraded control channel to Explicit FTPS.")
                        }
                    }
                    "PBSZ" -> {
                        if (!tlsActive) {
                            send("503 PBSZ requires AUTH TLS.")
                        } else {
                            send("200 PBSZ=0")
                        }
                    }
                    "PROT" -> {
                        val level = arg.trim().uppercase(Locale.US)
                        when {
                            !tlsActive -> send("503 PROT requires AUTH TLS.")
                            level == "P" -> {
                                protPrivate = true
                                send("200 Protection level set to Private.")
                            }
                            level == "C" && !config.requireFtpsTls -> {
                                protPrivate = false
                                send("200 Protection level set to Clear.")
                            }
                            level == "C" -> send("534 Clear data channel blocked while FTPS is required.")
                            else -> send("536 Unsupported PROT level.")
                        }
                    }
                    "FEAT" -> {
                        writer.write("211-Extensions supported:\r\n")
                        writer.write(" UTF8\r\n")
                        writer.write(" SIZE\r\n")
                        writer.write(" MDTM\r\n")
                        writer.write(" REST STREAM\r\n")
                        writer.write(" MLST type*;size*;modify*;perm*;\r\n")
                        writer.write(" MLSD\r\n")
                        writer.write(" EPSV\r\n")
                        if (sslContext != null) {
                            writer.write(" AUTH TLS\r\n")
                            writer.write(" PBSZ\r\n")
                            writer.write(" PROT\r\n")
                        }
                        writer.write("211 End\r\n")
                        writer.flush()
                    }
                    "OPTS" -> {
                        if (arg.trim().uppercase(Locale.US).startsWith("UTF8")) {
                            send("200 UTF8 mode enabled.")
                        } else {
                            send("501 Option not supported.")
                        }
                    }
                    "SYST" -> send("215 UNIX Type: L8")
                    "NOOP" -> send("200 NOOP ok.")
                    "QUIT" -> {
                        send("221 Goodbye.")
                        break
                    }
                    "USER" -> {
                        if (config.requireFtpsTls && !tlsActive) {
                            send("530 Explicit FTPS required. Send AUTH TLS first.")
                        } else {
                            pendingUser = arg.trim()
                            authenticated = false
                            isAnonymousReadOnly = false
                            send("331 User name okay, need password.")
                        }
                    }
                    "PASS" -> {
                        if (config.requireFtpsTls && !tlsActive) {
                            send("530 Explicit FTPS required. Send AUTH TLS first.")
                        } else {
                            val user = pendingUser.orEmpty()
                            val pass = arg
                            val validCreds = LanAuthMatcher.verifyCredentials(
                                expectedUser = config.username,
                                expectedPass = config.password,
                                providedUser = user,
                                providedPass = pass
                            )
                            val allowAnon = !config.requireAuth &&
                                config.allowAnonymousRead &&
                                (user.equals("anonymous", ignoreCase = true) || user.equals("ftp", ignoreCase = true))
                            when {
                                validCreds -> {
                                    authenticated = true
                                    isAnonymousReadOnly = false
                                    authenticatedUser = user
                                    events.onClientUpdated(clientId, username = user)
                                    events.onLog(LanProtocol.FTP, "INFO", "FTP login succeeded for '$user' from $remoteIp")
                                    send("230 User logged in, proceed.")
                                }
                                allowAnon -> {
                                    authenticated = true
                                    isAnonymousReadOnly = true
                                    authenticatedUser = "anonymous (RO)"
                                    events.onClientUpdated(clientId, username = authenticatedUser)
                                    events.onLog(LanProtocol.FTP, "INFO", "FTP anonymous read-only login from $remoteIp")
                                    send("230 Anonymous read-only login granted.")
                                }
                                else -> {
                                    events.onLog(LanProtocol.FTP, "WARN", "FTP authentication failed for '$user' from $remoteIp")
                                    send("530 Login incorrect.")
                                }
                            }
                        }
                    }
                    else -> {
                        if (!authenticated) {
                            send("530 Please login with USER and PASS.")
                            continue
                        }
                        when (cmd) {
                            "PWD", "XPWD" -> send("257 \"${currentDir.replace("\"", "\"\"")}\" is current directory.")
                            "TYPE" -> {
                                val t = arg.trim().uppercase(Locale.US)
                                if (t.startsWith("I") || t.startsWith("A")) {
                                    binaryType = t.startsWith("I")
                                    send("200 Type set to $t.")
                                } else {
                                    send("504 Type not implemented.")
                                }
                            }
                            "MODE" -> if (arg.trim().equals("S", ignoreCase = true)) send("200 Mode S ok.") else send("504 Unsupported MODE.")
                            "STRU" -> if (arg.trim().equals("F", ignoreCase = true)) send("200 Structure F ok.") else send("504 Unsupported STRU.")
                            "CWD", "XCWD" -> {
                                val target = resolveClientPath(arg)
                                val entry = runCatching { hostFs.stat(target) }.getOrNull()
                                if (entry != null && entry.isDirectory) {
                                    currentDir = entry.virtualPath
                                    send("250 Directory changed to $currentDir")
                                } else {
                                    send("550 Directory not found.")
                                }
                            }
                            "CDUP", "XCUP" -> {
                                currentDir = if (currentDir == "/") "/" else {
                                    val idx = currentDir.lastIndexOf('/')
                                    if (idx <= 0) "/" else currentDir.substring(0, idx)
                                }
                                send("250 Directory changed to $currentDir")
                            }
                            "PASV" -> {
                                closePassive()
                                val ss = ServerSocket().apply {
                                    reuseAddress = true
                                    bind(InetSocketAddress(bindAddress, 0))
                                }
                                passiveListener = ss
                                val ipAddr = (bindAddress as? Inet4Address)?.hostAddress ?: "127.0.0.1"
                                val ipParts = ipAddr.split('.')
                                val p1 = (ss.localPort ushr 8) and 0xFF
                                val p2 = ss.localPort and 0xFF
                                send("227 Entering Passive Mode (${ipParts[0]},${ipParts[1]},${ipParts[2]},${ipParts[3]},$p1,$p2)")
                            }
                            "EPSV" -> {
                                closePassive()
                                val ss = ServerSocket().apply {
                                    reuseAddress = true
                                    bind(InetSocketAddress(bindAddress, 0))
                                }
                                passiveListener = ss
                                send("229 Entering Extended Passive Mode (|||${ss.localPort}|)")
                            }
                            "SIZE" -> {
                                val target = resolveClientPath(arg)
                                val entry = runCatching { hostFs.stat(target) }.getOrNull()
                                if (entry != null && !entry.isDirectory) {
                                    send("213 ${entry.sizeBytes}")
                                } else {
                                    send("550 File not found or is directory.")
                                }
                            }
                            "MDTM" -> {
                                val target = resolveClientPath(arg)
                                val entry = runCatching { hostFs.stat(target) }.getOrNull()
                                if (entry != null) {
                                    send("213 ${formatMlsdTime(entry.lastModifiedMs)}")
                                } else {
                                    send("550 File not found.")
                                }
                            }
                            "REST" -> {
                                val off = arg.trim().toLongOrNull()
                                if (off != null && off >= 0L) {
                                    restartOffset = off
                                    send("350 Restarting at $off.")
                                } else {
                                    send("501 Invalid REST offset.")
                                }
                            }
                            "MLST" -> {
                                val target = if (arg.isBlank()) currentDir else resolveClientPath(arg)
                                val entry = runCatching { hostFs.stat(target) }.getOrNull()
                                if (entry == null) {
                                    send("550 Not found.")
                                } else {
                                    writer.write("250-Listing $target\r\n")
                                    writer.write(" ${formatMlstLine(entry, isWriteAllowed())}\r\n")
                                    writer.write("250 End\r\n")
                                    writer.flush()
                                }
                            }
                            "LIST", "NLST", "MLSD" -> {
                                val target = if (arg.isBlank() || arg.trim().startsWith("-")) currentDir else resolveClientPath(arg)
                                val entries = runCatching {
                                    val statTarget = hostFs.stat(target)
                                    when {
                                        statTarget == null -> null
                                        statTarget.isDirectory -> hostFs.listDirectory(target)
                                        else -> listOf(statTarget)
                                    }
                                }.getOrNull()
                                if (entries == null) {
                                    send("550 Directory not found.")
                                } else {
                                    send("150 Opening data connection for directory listing.")
                                    try {
                                        openDataSocket().use { dataSocket ->
                                            BufferedWriter(OutputStreamWriter(dataSocket.getOutputStream(), StandardCharsets.UTF_8)).use { dOut ->
                                                for (e in entries) {
                                                    val line = when (cmd) {
                                                        "NLST" -> e.name
                                                        "MLSD" -> formatMlsdLine(e, isWriteAllowed())
                                                        else -> formatUnixListLine(e, isWriteAllowed())
                                                    }
                                                    dOut.write(line)
                                                    dOut.write("\r\n")
                                                }
                                                dOut.flush()
                                            }
                                        }
                                        send("226 Directory send OK.")
                                    } catch (t: Throwable) {
                                        send("426 Data transfer failed: ${t.message}")
                                    }
                                }
                            }
                            "RETR" -> {
                                val target = resolveClientPath(arg)
                                val entry = runCatching { hostFs.stat(target) }.getOrNull()
                                if (entry == null || entry.isDirectory) {
                                    restartOffset = 0L
                                    send("550 File unavailable.")
                                } else {
                                    val offset = restartOffset
                                    restartOffset = 0L
                                    send("150 Opening binary mode data connection for ${entry.name} (${entry.sizeBytes} bytes).")
                                    var totalSent = 0L
                                    try {
                                        openDataSocket().use { dataSocket ->
                                            hostFs.openRandomAccessRead(target).use { raf ->
                                                if (offset > 0L) raf.seek(offset)
                                                BufferedOutputStream(dataSocket.getOutputStream(), 64 * 1024).use { out ->
                                                    val buf = ByteArray(64 * 1024)
                                                    while (running) {
                                                        val r = raf.read(buf)
                                                        if (r < 0) break
                                                        if (r > 0) {
                                                            out.write(buf, 0, r)
                                                            totalSent += r
                                                            events.onTransferActivity(r.toLong())
                                                        }
                                                    }
                                                    out.flush()
                                                }
                                            }
                                        }
                                        events.onClientUpdated(clientId, bytesDelta = totalSent)
                                        events.onLog(LanProtocol.FTP, "INFO", "$authenticatedUser downloaded $target ($totalSent B)")
                                        send("226 Transfer complete.")
                                    } catch (t: Throwable) {
                                        send("426 Transfer aborted: ${t.message}")
                                    }
                                }
                            }
                            "STOR", "APPE" -> {
                                if (!isWriteAllowed()) {
                                    send("550 Read-only mode enabled.")
                                } else {
                                    val target = resolveClientPath(arg)
                                    val append = cmd == "APPE"
                                    val offset = if (!append) restartOffset else 0L
                                    restartOffset = 0L
                                    send("150 Ok to send data.")
                                    var totalRecv = 0L
                                    try {
                                        openDataSocket().use { dataSocket ->
                                            BufferedInputStream(dataSocket.getInputStream(), 64 * 1024).use { input ->
                                                if (offset > 0L) {
                                                    hostFs.openRandomAccessWrite(target, truncate = false).use { raf ->
                                                        raf.seek(offset)
                                                        val buf = ByteArray(64 * 1024)
                                                        while (running) {
                                                            val r = input.read(buf)
                                                            if (r < 0) break
                                                            if (r > 0) {
                                                                raf.write(buf, 0, r)
                                                                totalRecv += r
                                                                events.onTransferActivity(r.toLong())
                                                            }
                                                        }
                                                    }
                                                } else {
                                                    hostFs.openOutputStream(target, append = append).use { out ->
                                                        val buf = ByteArray(64 * 1024)
                                                        while (running) {
                                                            val r = input.read(buf)
                                                            if (r < 0) break
                                                            if (r > 0) {
                                                                out.write(buf, 0, r)
                                                                totalRecv += r
                                                                events.onTransferActivity(r.toLong())
                                                            }
                                                        }
                                                        out.flush()
                                                    }
                                                }
                                            }
                                        }
                                        events.onClientUpdated(clientId, bytesDelta = totalRecv)
                                        events.onLog(LanProtocol.FTP, "INFO", "$authenticatedUser uploaded $target ($totalRecv B)")
                                        send("226 Transfer complete.")
                                    } catch (t: Throwable) {
                                        send("550 Upload failed: ${t.message}")
                                    }
                                }
                            }
                            "MKD", "XMKD" -> {
                                if (!isWriteAllowed()) {
                                    send("550 Read-only mode enabled.")
                                } else {
                                    val target = resolveClientPath(arg)
                                    runCatching { hostFs.createDirectory(target) }
                                        .onSuccess {
                                            events.onLog(LanProtocol.FTP, "INFO", "$authenticatedUser created folder $target")
                                            send("257 \"$target\" created.")
                                        }
                                        .onFailure { send("550 ${it.message}") }
                                }
                            }
                            "DELE", "RMD", "XRMD" -> {
                                if (!isWriteAllowed()) {
                                    send("550 Read-only mode enabled.")
                                } else {
                                    val target = resolveClientPath(arg)
                                    runCatching { hostFs.delete(target) }
                                        .onSuccess { deleted ->
                                            if (deleted) {
                                                events.onLog(LanProtocol.FTP, "INFO", "$authenticatedUser deleted $target")
                                                send("250 Deleted $target.")
                                            } else {
                                                send("550 Delete failed.")
                                            }
                                        }
                                        .onFailure { send("550 ${it.message}") }
                                }
                            }
                            "RNFR" -> {
                                if (!isWriteAllowed()) {
                                    send("550 Read-only mode enabled.")
                                } else {
                                    val target = resolveClientPath(arg)
                                    if (runCatching { hostFs.stat(target) }.getOrNull() != null) {
                                        renameFromPath = target
                                        send("350 Ready for RNTO.")
                                    } else {
                                        send("550 Source not found.")
                                    }
                                }
                            }
                            "RNTO" -> {
                                val src = renameFromPath
                                renameFromPath = null
                                if (!isWriteAllowed() || src == null) {
                                    send("503 Bad sequence or read-only mode.")
                                } else {
                                    val dst = resolveClientPath(arg)
                                    runCatching { hostFs.rename(src, dst, overwrite = false) }
                                        .onSuccess {
                                            events.onLog(LanProtocol.FTP, "INFO", "$authenticatedUser renamed $src -> $dst")
                                            send("250 Rename successful.")
                                        }
                                        .onFailure { send("550 ${it.message}") }
                                }
                            }
                            else -> send("502 Command '$cmd' not implemented.")
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // Normal socket closure / timeout
        } finally {
            runCatching { passiveListener?.close() }
            clientSockets.remove(activeSocket)
            runCatching { activeSocket.close() }
            events.onClientDisconnected(clientId)
        }
    }

    private fun formatMlsdTime(ms: Long): String {
        val sdf = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(ms.coerceAtLeast(0L)))
    }

    private fun formatMlsdLine(entry: ScopedHostEntry, writable: Boolean): String {
        val type = if (entry.isDirectory) "dir" else "file"
        val perm = when {
            entry.isDirectory && writable && !entry.isReadOnly -> "elcmpdf"
            entry.isDirectory -> "el"
            writable && !entry.isReadOnly -> "radfw"
            else -> "r"
        }
        return "type=$type;size=${entry.sizeBytes};modify=${formatMlsdTime(entry.lastModifiedMs)};perm=$perm; ${entry.name}"
    }

    private fun formatMlstLine(entry: ScopedHostEntry, writable: Boolean): String =
        formatMlsdLine(entry, writable)

    private fun formatUnixListLine(entry: ScopedHostEntry, writable: Boolean): String {
        val perms = when {
            entry.isDirectory && writable && !entry.isReadOnly -> "drwxr-xr-x"
            entry.isDirectory -> "dr-xr-xr-x"
            writable && !entry.isReadOnly -> "-rw-r--r--"
            else -> "-r--r--r--"
        }
        val sdf = SimpleDateFormat("MMM dd HH:mm", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
        val ts = sdf.format(Date(entry.lastModifiedMs.coerceAtLeast(0L)))
        return "$perms 1 android android ${entry.sizeBytes} $ts ${entry.name}"
    }

    private fun readBoundedControlLine(reader: BufferedReader, maxChars: Int = 8192): String? {
        val sb = StringBuilder(128)
        while (true) {
            val ch = reader.read()
            if (ch < 0) {
                return if (sb.isEmpty()) null else sb.toString()
            }
            if (ch == '\n'.code) {
                return sb.toString()
            }
            if (sb.length >= maxChars) {
                throw IOException("FTP control line exceeded $maxChars characters.")
            }
            sb.append(ch.toChar())
        }
    }
}
