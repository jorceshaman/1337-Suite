package com.danielsapps.suite1337.core.explorer.host.protocols

import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanNetworkInspector
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostEntry
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin / Java user-space SMB2 / SMB3 (`2.0.2`, `2.1`, `3.0`, `3.0.2`, `3.1.1`) share
 * server bound strictly to a LAN interface on unprivileged port (`4445` default).
 */
class Smb2ProtocolServer(
    private val bindAddress: InetAddress,
    private val config: LanServerConfig,
    private val hostFs: ScopedHostFileSystem,
    private val events: HostServerEventSink
) : LanProtocolServer {

    override val protocol: LanProtocol = LanProtocol.SMB

    @Volatile
    override var boundPort: Int = config.smbPort
        private set

    @Volatile
    private var running = false

    @Volatile
    var copyChunkSupported: Boolean = true

    val clientReadBytes = AtomicLong(0L)
    val clientWriteBytes = AtomicLong(0L)
    val copyChunkCalls = AtomicInteger(0)
    val renameCalls = AtomicInteger(0)
    val queryDirectoryCalls = AtomicInteger(0)
    val queryFileInfoCalls = AtomicInteger(0)
    val openFilePaths = java.util.concurrent.CopyOnWriteArrayList<String>()

    fun resetMetrics() {
        clientReadBytes.set(0L)
        clientWriteBytes.set(0L)
        copyChunkCalls.set(0)
        renameCalls.set(0)
        queryDirectoryCalls.set(0)
        queryFileInfoCalls.set(0)
        openFilePaths.clear()
    }

    private val serverGuid = UUID.randomUUID()
    private val secureRandom = SecureRandom()
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val clientSockets = CopyOnWriteArraySet<Socket>()
    private val workerPool: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "LanSmb2Worker").apply { isDaemon = true }
    }

    override fun start() {
        if (running) return
        val ss = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bindAddress, config.smbPort))
        }
        serverSocket = ss
        boundPort = ss.localPort
        running = true
        events.onLog(
            LanProtocol.SMB,
            "INFO",
            "SMB2/SMB3 share '${config.smbShareName}' listening on ${bindAddress.hostAddress}:$boundPort"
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
                        LanProtocol.SMB,
                        "WARN",
                        "Rejected non-LAN SMB peer ${client.inetAddress.hostAddress}"
                    )
                    runCatching { client.close() }
                    continue
                }
                clientSockets += client
                workerPool.execute { handleConnection(client) }
            }
        }, "LanSmb2Accept").apply {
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
        events.onLog(LanProtocol.SMB, "INFO", "SMB2/SMB3 server stopped.")
    }

    private data class OpenHandle(
        val fileIdPersistent: Long,
        val fileIdVolatile: Long,
        val virtualPath: String,
        val isDirectory: Boolean,
        val isIpc: Boolean,
        val isWriteAccess: Boolean,
        val deleteOnClose: Boolean,
        val raf: RandomAccessFile? = null,
        var dirCursorReset: Boolean = true,
        var dirSnapshot: List<ScopedHostEntry>? = null
    ) {
        fun closeQuietly() {
            runCatching { raf?.close() }
        }
    }

    private inner class SmbConnectionState(
        val clientId: String,
        val remoteIp: String
    ) {
        var dialect: Int = 0x0202
        var preauthHash: ByteArray = ByteArray(64)
        var serverChallenge: ByteArray? = null
        var sessionId: Long = 0L
        var authenticated: Boolean = false
        var isGuestReadOnly: Boolean = false
        var username: String = ""
        var signingKey: ByteArray? = null
        var signingRequired: Boolean = false
        var shareTreeId: Int = 0
        var ipcTreeId: Int = 0
        var nextHandleCounter: Long = 1L
        var lastCreatedFileId: Pair<Long, Long>? = null
        val openHandles = ConcurrentHashMap<Long, OpenHandle>()

        fun closeAllHandles() {
            openHandles.values.forEach { it.closeQuietly() }
            openHandles.clear()
        }
    }

    private fun handleConnection(socket: Socket) {
        val clientId = "smb_${UUID.randomUUID().toString().take(8)}"
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"
        val now = System.currentTimeMillis()
        events.onClientConnected(
            ConnectedClientInfo(
                id = clientId,
                protocol = LanProtocol.SMB,
                remoteAddress = remoteIp,
                username = "(negotiating)",
                connectedAtMs = now,
                lastActivityMs = now
            )
        )

        val state = SmbConnectionState(clientId, remoteIp)

        try {
            socket.soTimeout = 120_000
            socket.tcpNoDelay = true
            val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 64 * 1024))
            val output = socket.getOutputStream()

            while (running && !socket.isClosed) {
                val frame = readNetBiosFrame(input) ?: break
                events.onClientUpdated(clientId)
                if (frame.size >= 4 &&
                    frame[0] == 0xFF.toByte() &&
                    frame[1] == 'S'.code.toByte() &&
                    frame[2] == 'M'.code.toByte() &&
                    frame[3] == 'B'.code.toByte()
                ) {
                    val reply = handleSmb1MultiProtocolNegotiate(frame, state)
                    writeNetBiosFrame(output, reply)
                    continue
                }

                val compoundReply = processSmb2Compound(frame, state)
                if (compoundReply.isNotEmpty()) {
                    writeNetBiosFrame(output, compoundReply)
                }
            }
        } catch (_: Throwable) {
            // Client closed or reset
        } finally {
            state.closeAllHandles()
            clientSockets.remove(socket)
            runCatching { socket.close() }
            events.onClientDisconnected(clientId)
        }
    }

    private fun readNetBiosFrame(input: DataInputStream): ByteArray? {
        val hdr = ByteArray(4)
        try {
            input.readFully(hdr)
        } catch (_: EOFException) {
            return null
        }
        val length = ((hdr[1].toInt() and 0xFF) shl 16) or
            ((hdr[2].toInt() and 0xFF) shl 8) or
            (hdr[3].toInt() and 0xFF)
        if (length <= 0 || length > MAX_SMB_FRAME_BYTES) {
            throw IOException("Invalid SMB frame length: $length")
        }
        val payload = ByteArray(length)
        input.readFully(payload)
        return payload
    }

    private fun writeNetBiosFrame(output: OutputStream, payload: ByteArray) {
        val hdr = byteArrayOf(
            0x00,
            ((payload.size ushr 16) and 0xFF).toByte(),
            ((payload.size ushr 8) and 0xFF).toByte(),
            (payload.size and 0xFF).toByte()
        )
        synchronized(output) {
            output.write(hdr)
            output.write(payload)
            output.flush()
        }
    }

    private fun handleSmb1MultiProtocolNegotiate(frame: ByteArray, state: SmbConnectionState): ByteArray {
        val text = String(frame, StandardCharsets.US_ASCII)
        val hasSmb2Wildcard = text.contains("SMB 2.???")
        state.dialect = if (hasSmb2Wildcard) 0x02FF else 0x0202
        return buildNegotiateResponse(
            messageId = 0L,
            selectedDialect = state.dialect,
            state = state
        )
    }

    private fun processSmb2Compound(frame: ByteArray, state: SmbConnectionState): ByteArray {
        val responses = mutableListOf<ByteArray>()
        var offset = 0
        while (offset + 64 <= frame.size) {
            val nextCmd = readLeInt(frame, offset + 20)
            val pktLen = if (nextCmd > 0 && offset + nextCmd <= frame.size) {
                nextCmd
            } else {
                frame.size - offset
            }
            val single = frame.copyOfRange(offset, offset + pktLen)
            val reply = processSingleSmb2Packet(single, state)
            responses += reply
            if (nextCmd <= 0) break
            offset += nextCmd
        }

        if (responses.size == 1) return responses[0]
        val out = ByteArrayOutputStream()
        responses.forEachIndexed { idx, resp ->
            val paddedLen = if (idx < responses.lastIndex) ((resp.size + 7) and 7.inv()) else resp.size
            val mutable = resp.copyOf(paddedLen)
            if (idx < responses.lastIndex) {
                putLeInt(mutable, 20, paddedLen)
            }
            // Sign after setting NextCommand
            signIfNeeded(mutable, state)
            out.write(mutable)
        }
        return out.toByteArray()
    }

    private fun processSingleSmb2Packet(pkt: ByteArray, state: SmbConnectionState): ByteArray {
        if (pkt.size < 64 ||
            pkt[0] != 0xFE.toByte() ||
            pkt[1] != 'S'.code.toByte() ||
            pkt[2] != 'M'.code.toByte() ||
            pkt[3] != 'B'.code.toByte()
        ) {
            throw IOException("Invalid SMB2 magic header")
        }

        val command = readLeShort(pkt, 12)
        val creditsReq = readLeShort(pkt, 14).coerceAtLeast(1)
        val flags = readLeInt(pkt, 16)
        val messageId = readLeLong(pkt, 24)
        val treeId = readLeInt(pkt, 36)
        val sessionId = readLeLong(pkt, 40)

        val reply = when (command) {
            CMD_NEGOTIATE -> handleNegotiate(pkt, messageId, state)
            CMD_SESSION_SETUP -> handleSessionSetup(pkt, messageId, sessionId, state)
            CMD_LOGOFF -> {
                state.closeAllHandles()
                state.authenticated = false
                buildSimpleStatusResponse(CMD_LOGOFF, STATUS_SUCCESS, messageId, sessionId, treeId, creditsReq)
            }
            CMD_TREE_CONNECT -> {
                if (!state.authenticated || sessionId != state.sessionId) {
                    buildErrorResponse(CMD_TREE_CONNECT, STATUS_USER_SESSION_DELETED, messageId, sessionId, treeId)
                } else {
                    handleTreeConnect(pkt, messageId, sessionId, creditsReq, state)
                }
            }
            CMD_TREE_DISCONNECT -> {
                if (!state.authenticated || sessionId != state.sessionId) {
                    buildErrorResponse(CMD_TREE_DISCONNECT, STATUS_USER_SESSION_DELETED, messageId, sessionId, treeId)
                } else {
                    buildSimpleStatusResponse(CMD_TREE_DISCONNECT, STATUS_SUCCESS, messageId, sessionId, treeId, creditsReq)
                }
            }
            CMD_CREATE -> requireTreeAuth(pkt, CMD_CREATE, messageId, sessionId, treeId, state) {
                handleCreate(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_CLOSE -> requireTreeAuth(pkt, CMD_CLOSE, messageId, sessionId, treeId, state) {
                handleClose(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_FLUSH -> requireTreeAuth(pkt, CMD_FLUSH, messageId, sessionId, treeId, state) {
                handleFlush(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_READ -> requireTreeAuth(pkt, CMD_READ, messageId, sessionId, treeId, state) {
                handleRead(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_WRITE -> requireTreeAuth(pkt, CMD_WRITE, messageId, sessionId, treeId, state) {
                handleWrite(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_QUERY_DIRECTORY -> requireTreeAuth(pkt, CMD_QUERY_DIRECTORY, messageId, sessionId, treeId, state) {
                handleQueryDirectory(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_QUERY_INFO -> requireTreeAuth(pkt, CMD_QUERY_INFO, messageId, sessionId, treeId, state) {
                handleQueryInfo(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_SET_INFO -> requireTreeAuth(pkt, CMD_SET_INFO, messageId, sessionId, treeId, state) {
                handleSetInfo(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_IOCTL -> requireTreeAuth(pkt, CMD_IOCTL, messageId, sessionId, treeId, state) {
                handleIoctl(pkt, messageId, sessionId, treeId, creditsReq, state)
            }
            CMD_ECHO -> buildSimpleStatusResponse(CMD_ECHO, STATUS_SUCCESS, messageId, sessionId, treeId, creditsReq)
            CMD_CANCEL -> buildErrorResponse(CMD_CANCEL, STATUS_CANCELLED, messageId, sessionId, treeId)
            else -> buildErrorResponse(command, STATUS_NOT_SUPPORTED, messageId, sessionId, treeId)
        }

        // Only sign single responses directly (compound responses re-sign after NextCommand padding)
        if (readLeInt(pkt, 20) == 0 && (flags and SMB2_FLAGS_SIGNED) != 0 || state.signingRequired) {
            if (command != CMD_NEGOTIATE) {
                signIfNeeded(reply, state)
            }
        }
        return reply
    }

    private fun requireTreeAuth(
        pkt: ByteArray,
        cmd: Int,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        state: SmbConnectionState,
        block: () -> ByteArray
    ): ByteArray {
        if (!state.authenticated || sessionId != state.sessionId) {
            return buildErrorResponse(cmd, STATUS_USER_SESSION_DELETED, messageId, sessionId, treeId)
        }
        if (treeId == 0 || (treeId != state.shareTreeId && treeId != state.ipcTreeId)) {
            return buildErrorResponse(cmd, STATUS_NETWORK_NAME_DELETED, messageId, sessionId, treeId)
        }
        return block()
    }

    private fun handleNegotiate(pkt: ByteArray, messageId: Long, state: SmbConnectionState): ByteArray {
        if (pkt.size < 64 + 36) {
            return buildErrorResponse(CMD_NEGOTIATE, STATUS_INVALID_PARAMETER, messageId, 0L, 0)
        }
        val dialectCount = readLeShort(pkt, 64 + 2)
        val clientDialects = mutableListOf<Int>()
        for (i in 0 until dialectCount) {
            val dOff = 64 + 36 + i * 2
            if (dOff + 2 <= pkt.size) {
                clientDialects += readLeShort(pkt, dOff)
            }
        }
        val selected = listOf(0x0311, 0x0302, 0x0300, 0x0210, 0x0202).firstOrNull { it in clientDialects } ?: 0x0202
        state.dialect = selected
        if (selected == 0x0311) {
            state.preauthHash = NtlmAuthEngine.updatePreauthHash(ByteArray(64), pkt)
        }
        val resp = buildNegotiateResponse(messageId, selected, state)
        if (selected == 0x0311) {
            state.preauthHash = NtlmAuthEngine.updatePreauthHash(state.preauthHash, resp)
        }
        return resp
    }

    private fun buildNegotiateResponse(
        messageId: Long,
        selectedDialect: Int,
        state: SmbConnectionState
    ): ByteArray {
        val secBlob = NtlmAuthEngine.buildNegHintsSpnego()
        val bodyOffset = 64
        val secBufOffset = bodyOffset + 64
        val negotiateContextBytes = if (selectedDialect == 0x0311) {
            buildPreauthNegotiateContext()
        } else {
            ByteArray(0)
        }
        val secPad = if (negotiateContextBytes.isNotEmpty()) {
            val unaligned = secBufOffset + secBlob.size
            (8 - (unaligned % 8)) % 8
        } else {
            0
        }
        val negCtxOffset = secBufOffset + secBlob.size + secPad
        val totalLen = negCtxOffset + negotiateContextBytes.size

        val bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_NEGOTIATE, STATUS_SUCCESS, messageId, 0L, 0, credits = 1)
        // SMB2 NEGOTIATE Response (StructureSize = 65)
        bb.putShort(65)
        bb.putShort(0x0001) // SecurityMode: SigningEnabled
        bb.putShort(selectedDialect.toShort())
        bb.putShort(if (negotiateContextBytes.isNotEmpty()) 1 else 0) // NegotiateContextCount
        bb.putLong(serverGuid.mostSignificantBits)
        bb.putLong(serverGuid.leastSignificantBits)
        val caps = if (selectedDialect >= 0x0300) 0x00000005 else 0x00000001 // DFS=0, MultiCredit/Leasing/LargeMtu
        bb.putInt(caps)
        val negotiatedMax = if (selectedDialect >= 0x0210) MAX_READ_WRITE_BYTES else 65536
        bb.putInt(negotiatedMax) // MaxTransactSize
        bb.putInt(negotiatedMax) // MaxReadSize
        bb.putInt(negotiatedMax) // MaxWriteSize
        val ft = unixMsToFiletime(System.currentTimeMillis())
        bb.putLong(ft) // SystemTime
        bb.putLong(ft) // ServerStartTime
        bb.putShort(secBufOffset.toShort())
        bb.putShort(secBlob.size.toShort())
        bb.putInt(if (negotiateContextBytes.isNotEmpty()) negCtxOffset else 0)
        bb.put(secBlob)
        repeat(secPad) { bb.put(0) }
        if (negotiateContextBytes.isNotEmpty()) {
            bb.put(negotiateContextBytes)
        }
        return bb.array()
    }

    private fun buildPreauthNegotiateContext(): ByteArray {
        val salt = ByteArray(32).also { secureRandom.nextBytes(it) }
        // ContextType=1 (PREAUTH_INTEGRITY_CAPABILITIES), DataLength = 38
        val bb = ByteBuffer.allocate(8 + 38).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(1) // ContextType
        bb.putShort(38) // DataLength
        bb.putInt(0) // Reserved
        bb.putShort(1) // HashAlgorithmCount
        bb.putShort(32) // SaltLength
        bb.putShort(1) // HashAlgorithm = SHA-512 (0x0001)
        bb.put(salt)
        return bb.array()
    }

    private fun handleSessionSetup(
        pkt: ByteArray,
        messageId: Long,
        incomingSessionId: Long,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 24) {
            return buildErrorResponse(CMD_SESSION_SETUP, STATUS_INVALID_PARAMETER, messageId, incomingSessionId, 0)
        }
        val secBufOff = readLeShort(pkt, 64 + 12)
        val secBufLen = readLeShort(pkt, 64 + 14)
        val secBlob = if (secBufLen > 0 && secBufOff >= 64 && secBufOff + secBufLen <= pkt.size) {
            pkt.copyOfRange(secBufOff, secBufOff + secBufLen)
        } else {
            ByteArray(0)
        }

        if (state.dialect == 0x0311) {
            state.preauthHash = NtlmAuthEngine.updatePreauthHash(state.preauthHash, pkt)
        }

        if (NtlmAuthEngine.isNtlmType1(secBlob)) {
            val challenge = ByteArray(8).also { secureRandom.nextBytes(it) }
            state.serverChallenge = challenge
            if (state.sessionId == 0L) {
                state.sessionId = (secureRandom.nextLong() and 0x7FFF_FFFF_FFFF_FFFFL).coerceAtLeast(1L)
            }
            val respToken = NtlmAuthEngine.buildChallengeResponse(secBlob, challenge, "SUITE1337")
            val bodyLen = 8 + respToken.size
            val bb = ByteBuffer.allocate(64 + bodyLen).order(ByteOrder.LITTLE_ENDIAN)
            writeSmb2Header(bb, CMD_SESSION_SETUP, STATUS_MORE_PROCESSING_REQUIRED, messageId, state.sessionId, 0, credits = 4)
            bb.putShort(9) // StructureSize
            bb.putShort(0) // SessionFlags
            bb.putShort(72) // SecurityBufferOffset
            bb.putShort(respToken.size.toShort())
            bb.put(respToken)
            val arr = bb.array()
            if (state.dialect == 0x0311) {
                state.preauthHash = NtlmAuthEngine.updatePreauthHash(state.preauthHash, arr)
            }
            return arr
        }

        val challenge = state.serverChallenge
            ?: return buildErrorResponse(CMD_SESSION_SETUP, STATUS_LOGON_FAILURE, messageId, incomingSessionId, 0)

        val outcome = NtlmAuthEngine.authenticateType3(
            incomingBlob = secBlob,
            serverChallenge8 = challenge,
            expectedUsername = config.username,
            expectedPassword = config.password,
            allowAnonymousRead = !config.requireAuth && config.allowAnonymousRead
        )

        if (!outcome.authenticated) {
            events.onLog(LanProtocol.SMB, "WARN", "SMB logon failure for '${outcome.username}' from ${state.remoteIp}")
            return buildErrorResponse(CMD_SESSION_SETUP, STATUS_LOGON_FAILURE, messageId, incomingSessionId, 0)
        }

        state.authenticated = true
        state.isGuestReadOnly = outcome.isGuestReadOnly
        state.username = outcome.username
        if (outcome.sessionKey16 != null && !outcome.isGuestReadOnly) {
            state.signingKey = NtlmAuthEngine.deriveSmbSigningKey(
                dialect = state.dialect,
                sessionKey16 = outcome.sessionKey16,
                preauthIntegrityHash64 = state.preauthHash
            )
            state.signingRequired = true
        } else {
            state.signingKey = null
            state.signingRequired = false
        }

        events.onClientUpdated(state.clientId, username = outcome.username)
        events.onLog(LanProtocol.SMB, "INFO", "SMB session authenticated for '${outcome.username}' from ${state.remoteIp}")

        val respToken = outcome.responseToken
        val bb = ByteBuffer.allocate(64 + 8 + respToken.size).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_SESSION_SETUP, STATUS_SUCCESS, messageId, state.sessionId, 0, credits = 32)
        bb.putShort(9)
        bb.putShort(if (outcome.isGuestReadOnly) 0x0001 else 0x0000) // SMB2_SESSION_FLAG_IS_GUEST
        bb.putShort(if (respToken.isNotEmpty()) 72 else 0)
        bb.putShort(respToken.size.toShort())
        bb.put(respToken)
        return bb.array()
    }

    private fun handleTreeConnect(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 8) {
            return buildErrorResponse(CMD_TREE_CONNECT, STATUS_INVALID_PARAMETER, messageId, sessionId, 0)
        }
        val pathOff = readLeShort(pkt, 64 + 4)
        val pathLen = readLeShort(pkt, 64 + 6)
        val uncPath = if (pathLen > 0 && pathOff >= 64 && pathOff + pathLen <= pkt.size) {
            String(pkt, pathOff, pathLen, StandardCharsets.UTF_16LE).trimEnd('\u0000')
        } else {
            ""
        }
        val shareName = uncPath.trimEnd('\\').substringAfterLast('\\')
        val isIpc = shareName.equals("IPC$", ignoreCase = true)
        val isDataShare = shareName.equals(config.smbShareName, ignoreCase = true) || shareName.equals("shared", ignoreCase = true)

        if (!isIpc && !isDataShare) {
            return buildErrorResponse(CMD_TREE_CONNECT, STATUS_BAD_NETWORK_NAME, messageId, sessionId, 0)
        }

        val assignedTreeId = if (isIpc) {
            if (state.ipcTreeId == 0) state.ipcTreeId = 2
            state.ipcTreeId
        } else {
            if (state.shareTreeId == 0) state.shareTreeId = 1
            state.shareTreeId
        }

        val bb = ByteBuffer.allocate(64 + 16).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_TREE_CONNECT, STATUS_SUCCESS, messageId, sessionId, assignedTreeId, credits = credits.coerceAtLeast(8))
        bb.putShort(16) // StructureSize
        bb.put(if (isIpc) 0x02 else 0x01) // ShareType: PIPE vs DISK
        bb.put(0) // Reserved
        bb.putInt(0x00000000) // ShareFlags
        bb.putInt(0x00000000) // Capabilities
        bb.putInt(if (isIpc || hostFs.readOnly || state.isGuestReadOnly) 0x00120089 else 0x001F01FF) // MaximalAccess
        return bb.array()
    }

    private fun handleCreate(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 56) {
            return buildErrorResponse(CMD_CREATE, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val desiredAccess = readLeInt(pkt, 64 + 24)
        val createDisposition = readLeInt(pkt, 64 + 36)
        val createOptions = readLeInt(pkt, 64 + 40)
        val nameOff = readLeShort(pkt, 64 + 44)
        val nameLen = readLeShort(pkt, 64 + 46)
        val rawName = if (nameLen > 0 && nameOff >= 64 && nameOff + nameLen <= pkt.size) {
            String(pkt, nameOff, nameLen, StandardCharsets.UTF_16LE).trimEnd('\u0000')
        } else {
            ""
        }

        if (treeId == state.ipcTreeId) {
            // Minimal IPC$ pipe/root open acknowledgment
            if (state.openHandles.size >= MAX_OPEN_HANDLES_PER_CONNECTION) {
            return buildErrorResponse(CMD_CREATE, STATUS_INSUFFICIENT_RESOURCES, messageId, sessionId, treeId)
        }
        val id = state.nextHandleCounter++
            val handle = OpenHandle(id, id, "/", isDirectory = true, isIpc = true, isWriteAccess = false, deleteOnClose = false)
            state.openHandles[id] = handle
            state.lastCreatedFileId = id to id
            return buildCreateResponse(messageId, sessionId, treeId, credits, id, id, isDirectory = true, sizeBytes = 0L, modifiedMs = System.currentTimeMillis(), action = 1)
        }

        val virtualPath = runCatching {
            ScopedHostFileSystem.normalizeVirtualPath(rawName.replace('\\', '/'))
        }.getOrElse {
            return buildErrorResponse(CMD_CREATE, STATUS_OBJECT_NAME_INVALID, messageId, sessionId, treeId)
        }

        val isDirOption = (createOptions and FILE_DIRECTORY_FILE) != 0
        val isNonDirOption = (createOptions and FILE_NON_DIRECTORY_FILE) != 0
        val deleteOnClose = (createOptions and FILE_DELETE_ON_CLOSE) != 0
        val writeRequested = createDisposition != FILE_OPEN ||
            deleteOnClose ||
            (desiredAccess and (FILE_WRITE_DATA or FILE_APPEND_DATA or DELETE_ACCESS)) != 0
        val serverWritable = !hostFs.readOnly && !state.isGuestReadOnly

        if (writeRequested && !serverWritable) {
            return buildErrorResponse(CMD_CREATE, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
        }

        val existing = runCatching { hostFs.stat(virtualPath) }.getOrNull()
        var createAction = FILE_OPENED

        if (existing != null) {
            if (isDirOption && !existing.isDirectory) {
                return buildErrorResponse(CMD_CREATE, STATUS_NOT_A_DIRECTORY, messageId, sessionId, treeId)
            }
            if (isNonDirOption && existing.isDirectory) {
                return buildErrorResponse(CMD_CREATE, STATUS_FILE_IS_A_DIRECTORY, messageId, sessionId, treeId)
            }
            when (createDisposition) {
                FILE_CREATE -> return buildErrorResponse(CMD_CREATE, STATUS_OBJECT_NAME_COLLISION, messageId, sessionId, treeId)
                FILE_SUPERSEDE -> {
                    if (!serverWritable) return buildErrorResponse(CMD_CREATE, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
                    createAction = FILE_SUPERSEDED
                }
                FILE_OVERWRITE, FILE_OVERWRITE_IF -> {
                    if (!serverWritable) return buildErrorResponse(CMD_CREATE, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
                    createAction = FILE_OVERWRITTEN
                }
                else -> createAction = FILE_OPENED
            }
        } else {
            if (createDisposition == FILE_OPEN || createDisposition == FILE_OVERWRITE) {
                return buildErrorResponse(CMD_CREATE, STATUS_OBJECT_NAME_NOT_FOUND, messageId, sessionId, treeId)
            }
            if (!serverWritable) {
                return buildErrorResponse(CMD_CREATE, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
            }
            if (isDirOption) {
                val createdDir = runCatching { hostFs.createDirectory(virtualPath) }.getOrElse {
                    return buildErrorResponse(CMD_CREATE, STATUS_ACCESS_DENIED, messageId, sessionId, treeId)
                }
                if (state.openHandles.size >= MAX_OPEN_HANDLES_PER_CONNECTION) {
            return buildErrorResponse(CMD_CREATE, STATUS_INSUFFICIENT_RESOURCES, messageId, sessionId, treeId)
        }
        val id = state.nextHandleCounter++
                val handle = OpenHandle(id, id, createdDir.virtualPath, isDirectory = true, isIpc = false, isWriteAccess = true, deleteOnClose = deleteOnClose)
                state.openHandles[id] = handle
                state.lastCreatedFileId = id to id
                return buildCreateResponse(messageId, sessionId, treeId, credits, id, id, true, 0L, createdDir.lastModifiedMs, FILE_CREATED)
            }
            createAction = FILE_CREATED
        }

        val entryAfter = if (existing != null && !existing.isDirectory && (createAction == FILE_OVERWRITTEN || createAction == FILE_SUPERSEDED)) {
            hostFs.openRandomAccessWrite(virtualPath, truncate = true).close()
            hostFs.stat(virtualPath) ?: existing
        } else if (existing == null) {
            hostFs.openRandomAccessWrite(virtualPath, truncate = true).close()
            hostFs.stat(virtualPath) ?: return buildErrorResponse(CMD_CREATE, STATUS_ACCESS_DENIED, messageId, sessionId, treeId)
        } else {
            existing
        }

        val raf = if (!entryAfter.isDirectory) {
            if (writeRequested && serverWritable) {
                hostFs.openRandomAccessWrite(entryAfter.virtualPath, truncate = false)
            } else {
                hostFs.openRandomAccessRead(entryAfter.virtualPath)
            }
        } else {
            null
        }

        if (state.openHandles.size >= MAX_OPEN_HANDLES_PER_CONNECTION) {
            return buildErrorResponse(CMD_CREATE, STATUS_INSUFFICIENT_RESOURCES, messageId, sessionId, treeId)
        }
        val id = state.nextHandleCounter++
        val handle = OpenHandle(
            fileIdPersistent = id,
            fileIdVolatile = id,
            virtualPath = entryAfter.virtualPath,
            isDirectory = entryAfter.isDirectory,
            isIpc = false,
            isWriteAccess = writeRequested && serverWritable,
            deleteOnClose = deleteOnClose,
            raf = raf
        )
        state.openHandles[id] = handle
        state.lastCreatedFileId = id to id
        if (!entryAfter.isDirectory) {
            openFilePaths.add(entryAfter.virtualPath)
        }

        return buildCreateResponse(
            messageId = messageId,
            sessionId = sessionId,
            treeId = treeId,
            credits = credits,
            persistentId = id,
            volatileId = id,
            isDirectory = entryAfter.isDirectory,
            sizeBytes = entryAfter.sizeBytes,
            modifiedMs = entryAfter.lastModifiedMs,
            action = createAction
        )
    }

    private fun buildCreateResponse(
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        persistentId: Long,
        volatileId: Long,
        isDirectory: Boolean,
        sizeBytes: Long,
        modifiedMs: Long,
        action: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(64 + 88).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_CREATE, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(89) // StructureSize = 89
        bb.put(0) // OplockLevel = NONE
        bb.put(0) // Flags
        bb.putInt(action)
        val ft = unixMsToFiletime(modifiedMs)
        bb.putLong(ft) // CreationTime
        bb.putLong(ft) // LastAccessTime
        bb.putLong(ft) // LastWriteTime
        bb.putLong(ft) // ChangeTime
        val allocSize = if (isDirectory) 0L else ((sizeBytes + 4095L) / 4096L) * 4096L
        bb.putLong(allocSize)
        bb.putLong(if (isDirectory) 0L else sizeBytes)
        val attrs = when {
            isDirectory && hostFs.readOnly -> ATTR_DIRECTORY or ATTR_READONLY
            isDirectory -> ATTR_DIRECTORY
            hostFs.readOnly -> ATTR_ARCHIVE or ATTR_READONLY
            else -> ATTR_ARCHIVE
        }
        bb.putInt(attrs)
        bb.putInt(0) // Reserved2
        bb.putLong(persistentId)
        bb.putLong(volatileId)
        bb.putInt(0) // CreateContextsOffset
        bb.putInt(0) // CreateContextsLength
        return bb.array()
    }

    private fun handleClose(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 24) {
            return buildErrorResponse(CMD_CLOSE, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val handle = resolveFileHandle(pkt, 64 + 8, state)
            ?: return buildErrorResponse(CMD_CLOSE, STATUS_FILE_CLOSED, messageId, sessionId, treeId)

        val closeFlags = readLeShort(pkt, 64 + 2)
        state.openHandles.remove(handle.fileIdPersistent)
        val finalStat = runCatching { hostFs.stat(handle.virtualPath) }.getOrNull()
        handle.closeQuietly()

        if (handle.deleteOnClose && !hostFs.readOnly && !state.isGuestReadOnly && handle.virtualPath != "/") {
            runCatching { hostFs.delete(handle.virtualPath) }
        }

        val bb = ByteBuffer.allocate(64 + 60).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_CLOSE, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(60)
        bb.putShort(closeFlags.toShort())
        bb.putInt(0) // Reserved
        val ft = unixMsToFiletime(finalStat?.lastModifiedMs ?: 0L)
        val sz = finalStat?.sizeBytes ?: 0L
        bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft)
        bb.putLong(((sz + 4095L) / 4096L) * 4096L)
        bb.putLong(sz)
        bb.putInt(if (handle.isDirectory) ATTR_DIRECTORY else ATTR_ARCHIVE)
        return bb.array()
    }

    private fun handleFlush(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        val handle = resolveFileHandle(pkt, 64 + 8, state)
            ?: return buildErrorResponse(CMD_FLUSH, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
        runCatching { handle.raf?.fd?.sync() }
        return buildSimpleStatusResponse(CMD_FLUSH, STATUS_SUCCESS, messageId, sessionId, treeId, credits)
    }

    private fun handleRead(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 48) {
            return buildErrorResponse(CMD_READ, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val length = readLeInt(pkt, 64 + 4).coerceIn(0, MAX_READ_WRITE_BYTES)
        val offset = readLeLong(pkt, 64 + 8).coerceAtLeast(0L)
        val handle = resolveFileHandle(pkt, 64 + 16, state)
            ?: return buildErrorResponse(CMD_READ, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
        val raf = handle.raf
            ?: return buildErrorResponse(CMD_READ, STATUS_INVALID_DEVICE_REQUEST, messageId, sessionId, treeId)

        val fileLen = raf.length()
        if (offset >= fileLen || length == 0) {
            return buildErrorResponse(CMD_READ, STATUS_END_OF_FILE, messageId, sessionId, treeId)
        }

        val toRead = minOf(length.toLong(), fileLen - offset).toInt()
        val buf = ByteArray(toRead)
        synchronized(raf) {
            raf.seek(offset)
            val read = raf.read(buf)
            if (read <= 0) {
                return buildErrorResponse(CMD_READ, STATUS_END_OF_FILE, messageId, sessionId, treeId)
            }
            clientReadBytes.addAndGet(read.toLong())
            events.onTransferActivity(read.toLong())
            events.onClientUpdated(state.clientId, bytesDelta = read.toLong())
            val bb = ByteBuffer.allocate(64 + 16 + read).order(ByteOrder.LITTLE_ENDIAN)
            writeSmb2Header(bb, CMD_READ, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
            bb.putShort(17) // StructureSize
            bb.put(80) // DataOffset (64 + 16)
            bb.put(0)
            bb.putInt(read)
            bb.putInt(0) // DataRemaining
            bb.putInt(0)
            bb.put(buf, 0, read)
            return bb.array()
        }
    }

    private fun handleWrite(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (hostFs.readOnly || state.isGuestReadOnly) {
            return buildErrorResponse(CMD_WRITE, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
        }
        if (pkt.size < 64 + 48) {
            return buildErrorResponse(CMD_WRITE, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val dataOffset = readLeShort(pkt, 64 + 2)
        val length = readLeInt(pkt, 64 + 4)
        val offset = readLeLong(pkt, 64 + 8)
        if (length < 0 || dataOffset < 64 || dataOffset + length > pkt.size) {
            return buildErrorResponse(CMD_WRITE, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val handle = resolveFileHandle(pkt, 64 + 16, state)
            ?: return buildErrorResponse(CMD_WRITE, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
        val raf = handle.raf
        if (!handle.isWriteAccess || raf == null) {
            return buildErrorResponse(CMD_WRITE, STATUS_ACCESS_DENIED, messageId, sessionId, treeId)
        }

        synchronized(raf) {
            raf.seek(offset)
            raf.write(pkt, dataOffset, length)
        }
        clientWriteBytes.addAndGet(length.toLong())
        events.onTransferActivity(length.toLong())
        events.onClientUpdated(state.clientId, bytesDelta = length.toLong())

        val bb = ByteBuffer.allocate(64 + 16).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_WRITE, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(17)
        bb.putShort(0)
        bb.putInt(length)
        bb.putInt(0) // Remaining
        bb.putShort(0)
        bb.putShort(0)
        return bb.array()
    }

    private fun handleQueryDirectory(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 32) {
            return buildErrorResponse(CMD_QUERY_DIRECTORY, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val infoClass = pkt[64 + 2].toInt() and 0xFF
        val flags = pkt[64 + 3].toInt() and 0xFF
        val handle = resolveFileHandle(pkt, 64 + 8, state)
            ?: return buildErrorResponse(CMD_QUERY_DIRECTORY, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
        if (!handle.isDirectory) {
            return buildErrorResponse(CMD_QUERY_DIRECTORY, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }

        val nameOff = readLeShort(pkt, 64 + 24)
        val nameLen = readLeShort(pkt, 64 + 26)
        val maxOutput = readLeInt(pkt, 64 + 28).coerceIn(512, MAX_READ_WRITE_BYTES)
        val searchPattern = if (nameLen > 0 && nameOff >= 64 && nameOff + nameLen <= pkt.size) {
            String(pkt, nameOff, nameLen, StandardCharsets.UTF_16LE).trimEnd('\u0000')
        } else {
            "*"
        }

        val restart = (flags and SMB2_RESTART_SCANS) != 0 || (flags and SMB2_REOPEN) != 0
        if (restart || handle.dirCursorReset) {
            queryDirectoryCalls.incrementAndGet()
            handle.dirCursorReset = false
            val raw = runCatching { hostFs.listDirectory(handle.virtualPath) }.getOrDefault(emptyList())
            val curStat = runCatching { hostFs.stat(handle.virtualPath) }.getOrNull()
            val dotTs = curStat?.lastModifiedMs ?: System.currentTimeMillis()
            val syntheticDots = if (searchPattern == "*" || searchPattern == "*.*") {
                listOf(
                    ScopedHostEntry(handle.virtualPath, ".", true, 0L, dotTs, "inode/directory", hostFs.readOnly),
                    ScopedHostEntry(handle.virtualPath, "..", true, 0L, dotTs, "inode/directory", hostFs.readOnly)
                )
            } else {
                emptyList()
            }
            val matched = (syntheticDots + raw).filter { matchesWildcard(it.name, searchPattern) }
            handle.dirSnapshot = matched
        }

        val pending = handle.dirSnapshot.orEmpty()
        if (pending.isEmpty()) {
            return buildErrorResponse(CMD_QUERY_DIRECTORY, STATUS_NO_MORE_FILES, messageId, sessionId, treeId)
        }

        val singleOnly = (flags and SMB2_RETURN_SINGLE_ENTRY) != 0
        val outBuf = ByteArrayOutputStream()
        var consumed = 0
        var lastEntryStart = -1

        for (entry in pending) {
            val encoded = encodeDirectoryEntry(infoClass, entry, consumed + 1L)
                ?: return buildErrorResponse(CMD_QUERY_DIRECTORY, STATUS_INVALID_INFO_CLASS, messageId, sessionId, treeId)
            val alignedSize = (encoded.size + 7) and 7.inv()
            if (outBuf.size() > 0 && outBuf.size() + alignedSize > maxOutput) break
            putLeInt(encoded, 0, alignedSize)
            lastEntryStart = outBuf.size()
            outBuf.write(encoded)
            val pad = alignedSize - encoded.size
            repeat(pad) { outBuf.write(0) }
            consumed++
            if (singleOnly) break
        }

        handle.dirSnapshot = pending.drop(consumed)
        val payload = outBuf.toByteArray()
        // Last entry NextEntryOffset must be 0
        if (lastEntryStart >= 0 && lastEntryStart + 4 <= payload.size) {
            putLeInt(payload, lastEntryStart, 0)
        }

        val bb = ByteBuffer.allocate(64 + 8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_QUERY_DIRECTORY, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(9) // StructureSize
        bb.putShort(72) // OutputBufferOffset
        bb.putInt(payload.size)
        bb.put(payload)
        return bb.array()
    }

    private fun encodeDirectoryEntry(infoClass: Int, entry: ScopedHostEntry, fileId: Long): ByteArray? {
        val nameBytes = entry.name.toByteArray(StandardCharsets.UTF_16LE)
        val ft = unixMsToFiletime(entry.lastModifiedMs)
        val allocSize = if (entry.isDirectory) 0L else ((entry.sizeBytes + 4095L) / 4096L) * 4096L
        val attrs = if (entry.isDirectory) ATTR_DIRECTORY else ATTR_ARCHIVE

        return when (infoClass) {
            0x01 -> { // FileDirectoryInformation (64 + name)
                val bb = ByteBuffer.allocate(64 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putInt(64 + nameBytes.size) // NextEntryOffset
                bb.putInt(0) // FileIndex
                bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft)
                bb.putLong(if (entry.isDirectory) 0L else entry.sizeBytes)
                bb.putLong(allocSize)
                bb.putInt(attrs)
                bb.putInt(nameBytes.size)
                bb.put(nameBytes)
                bb.array()
            }
            0x02 -> { // FileFullDirectoryInformation (68 + name)
                val bb = ByteBuffer.allocate(68 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putInt(68 + nameBytes.size)
                bb.putInt(0)
                bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft)
                bb.putLong(if (entry.isDirectory) 0L else entry.sizeBytes)
                bb.putLong(allocSize)
                bb.putInt(attrs)
                bb.putInt(nameBytes.size)
                bb.putInt(0) // EaSize
                bb.put(nameBytes)
                bb.array()
            }
            0x03 -> { // FileBothDirectoryInformation (94 + name)
                val bb = ByteBuffer.allocate(94 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putInt(94 + nameBytes.size)
                bb.putInt(0)
                bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft)
                bb.putLong(if (entry.isDirectory) 0L else entry.sizeBytes)
                bb.putLong(allocSize)
                bb.putInt(attrs)
                bb.putInt(nameBytes.size)
                bb.putInt(0) // EaSize
                bb.put(0) // ShortNameLength
                bb.put(0) // Reserved1
                bb.put(ByteArray(24)) // ShortName
                bb.put(nameBytes)
                bb.array()
            }
            0x0C -> { // FileNamesInformation (12 + name)
                val bb = ByteBuffer.allocate(12 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putInt(12 + nameBytes.size)
                bb.putInt(0)
                bb.putInt(nameBytes.size)
                bb.put(nameBytes)
                bb.array()
            }
            0x25 -> { // FileIdBothDirectoryInformation (104 + name)
                val bb = ByteBuffer.allocate(104 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                bb.putInt(104 + nameBytes.size)
                bb.putInt(0)
                bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft)
                bb.putLong(if (entry.isDirectory) 0L else entry.sizeBytes)
                bb.putLong(allocSize)
                bb.putInt(attrs)
                bb.putInt(nameBytes.size)
                bb.putInt(0) // EaSize
                bb.put(0) // ShortNameLength
                bb.put(0) // Reserved1
                bb.put(ByteArray(24)) // ShortName
                bb.putShort(0) // Reserved2
                bb.putLong(fileId) // FileId
                bb.put(nameBytes)
                bb.array()
            }
            else -> null
        }
    }

    private fun handleQueryInfo(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 40) {
            return buildErrorResponse(CMD_QUERY_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val infoType = pkt[64 + 2].toInt() and 0xFF
        val infoClass = pkt[64 + 3].toInt() and 0xFF
        val handle = resolveFileHandle(pkt, 64 + 24, state)
            ?: return buildErrorResponse(CMD_QUERY_INFO, STATUS_FILE_CLOSED, messageId, sessionId, treeId)

        val payload: ByteArray = when (infoType) {
            0x01 -> {
                queryFileInfoCalls.incrementAndGet()
                encodeFileInfo(infoClass, handle)
                    ?: return buildErrorResponse(CMD_QUERY_INFO, STATUS_INVALID_INFO_CLASS, messageId, sessionId, treeId)
            }
            0x02 -> encodeFsInfo(infoClass)
                ?: return buildErrorResponse(CMD_QUERY_INFO, STATUS_INVALID_INFO_CLASS, messageId, sessionId, treeId)
            else -> return buildErrorResponse(CMD_QUERY_INFO, STATUS_NOT_SUPPORTED, messageId, sessionId, treeId)
        }

        val bb = ByteBuffer.allocate(64 + 8 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, CMD_QUERY_INFO, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(9) // StructureSize
        bb.putShort(72) // OutputBufferOffset
        bb.putInt(payload.size)
        bb.put(payload)
        return bb.array()
    }

    private fun encodeFileInfo(infoClass: Int, handle: OpenHandle): ByteArray? {
        val entry = runCatching { hostFs.stat(handle.virtualPath) }.getOrNull()
        val ft = unixMsToFiletime(entry?.lastModifiedMs ?: System.currentTimeMillis())
        val size = entry?.sizeBytes ?: 0L
        val alloc = if (handle.isDirectory) 0L else ((size + 4095L) / 4096L) * 4096L
        val attrs = if (handle.isDirectory) ATTR_DIRECTORY else ATTR_ARCHIVE
        val nameBytes = handle.virtualPath.replace('/', '\\').toByteArray(StandardCharsets.UTF_16LE)

        return when (infoClass) {
            0x04 -> { // FileBasicInformation (40 bytes)
                ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(ft); putLong(ft); putLong(ft); putLong(ft)
                    putInt(attrs); putInt(0)
                }.array()
            }
            0x05 -> { // FileStandardInformation (24 bytes)
                ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(alloc); putLong(size); putInt(1)
                    put(if (handle.deleteOnClose) 1 else 0)
                    put(if (handle.isDirectory) 1 else 0)
                    putShort(0)
                }.array()
            }
            0x06 -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(handle.fileIdPersistent).array() // FileInternalInformation
            0x07 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array() // FileEaInformation
            0x08 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0x001F01FF).array() // FileAccessInformation
            0x0E -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0L).array() // FilePositionInformation
            0x10 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array() // FileModeInformation
            0x11 -> ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0).array() // FileAlignmentInformation
            0x12 -> { // FileAllInformation
                val bb = ByteBuffer.allocate(100 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN)
                // Basic (40)
                bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putLong(ft); bb.putInt(attrs); bb.putInt(0)
                // Standard (24)
                bb.putLong(alloc); bb.putLong(size); bb.putInt(1)
                bb.put(0); bb.put(if (handle.isDirectory) 1 else 0); bb.putShort(0)
                // Internal (8) + Ea (4) + Access (4) + Pos (8) + Mode (4) + Align (4)
                bb.putLong(handle.fileIdPersistent); bb.putInt(0); bb.putInt(0x001F01FF); bb.putLong(0L); bb.putInt(0); bb.putInt(0)
                // NameInformation (4 + name)
                bb.putInt(nameBytes.size); bb.put(nameBytes)
                bb.array()
            }
            0x22 -> { // FileNetworkOpenInformation (56 bytes)
                ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(ft); putLong(ft); putLong(ft); putLong(ft)
                    putLong(alloc); putLong(size); putInt(attrs); putInt(0)
                }.array()
            }
            0x23 -> ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(attrs).putInt(0).array() // FileAttributeTagInformation
            0x30 -> ByteBuffer.allocate(4 + nameBytes.size).order(ByteOrder.LITTLE_ENDIAN).putInt(nameBytes.size).put(nameBytes).array() // FileNormalizedNameInformation
            else -> null
        }
    }

    private fun encodeFsInfo(infoClass: Int): ByteArray? {
        val quota = hostFs.getQuota()
        val sectorSize = 512
        val sectorsPerCluster = 8
        val clusterBytes = (sectorSize * sectorsPerCluster).toLong()
        val totalUnits = (quota.totalBytes / clusterBytes).coerceAtLeast(1L)
        val availUnits = (quota.availableBytes / clusterBytes).coerceAtLeast(0L)

        return when (infoClass) {
            0x01 -> { // FileFsVolumeInformation
                val label = config.smbShareName.toByteArray(StandardCharsets.UTF_16LE)
                ByteBuffer.allocate(18 + label.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(0L) // VolumeCreationTime
                    putInt(0x1337BEEF) // VolumeSerialNumber
                    putInt(label.size)
                    put(0); put(0)
                    put(label)
                }.array()
            }
            0x03 -> { // FileFsSizeInformation (24 bytes)
                ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(totalUnits)
                    putLong(availUnits)
                    putInt(sectorsPerCluster)
                    putInt(sectorSize)
                }.array()
            }
            0x05 -> { // FileFsAttributeInformation
                val fsName = "NTFS".toByteArray(StandardCharsets.UTF_16LE)
                ByteBuffer.allocate(12 + fsName.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putInt(0x0000000F) // CaseSensitiveSearch | CasePreserved | Unicode | PersistentAcls=0
                    putInt(255)
                    putInt(fsName.size)
                    put(fsName)
                }.array()
            }
            0x07 -> { // FileFsFullSizeInformation (32 bytes)
                ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putLong(totalUnits)
                    putLong(availUnits)
                    putLong(availUnits)
                    putInt(sectorsPerCluster)
                    putInt(sectorSize)
                }.array()
            }
            0x08 -> ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).array() // FileFsObjectIdInformation
            else -> null
        }
    }

    private fun handleSetInfo(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (hostFs.readOnly || state.isGuestReadOnly) {
            return buildErrorResponse(CMD_SET_INFO, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
        }
        if (pkt.size < 64 + 32) {
            return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val infoType = pkt[64 + 2].toInt() and 0xFF
        val infoClass = pkt[64 + 3].toInt() and 0xFF
        val bufLen = readLeInt(pkt, 64 + 4)
        val bufOff = readLeShort(pkt, 64 + 8)
        val handle = resolveFileHandle(pkt, 64 + 16, state)
            ?: return buildErrorResponse(CMD_SET_INFO, STATUS_FILE_CLOSED, messageId, sessionId, treeId)

        if (infoType != 0x01 || bufOff < 64 || bufOff + bufLen > pkt.size) {
            return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }

        when (infoClass) {
            0x04 -> { // FileBasicInformation
                if (bufLen >= 32) {
                    val lastWriteFt = readLeLong(pkt, bufOff + 16)
                    if (lastWriteFt > 0L) {
                        val ms = filetimeToUnixMs(lastWriteFt)
                        runCatching { hostFs.setLastModified(handle.virtualPath, ms) }
                    }
                }
            }
            0x0A -> { // FileRenameInformation
                if (bufLen < 20) {
                    return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
                }
                val replaceIfExists = pkt[bufOff] != 0.toByte()
                val nameLen = readLeInt(pkt, bufOff + 16)
                if (nameLen <= 0 || bufOff + 20 + nameLen > pkt.size) {
                    return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
                }
                val rawNewPath = String(pkt, bufOff + 20, nameLen, StandardCharsets.UTF_16LE).trimEnd('\u0000')
                val targetPath = runCatching {
                    ScopedHostFileSystem.normalizeVirtualPath(rawNewPath.replace('\\', '/'))
                }.getOrElse {
                    return buildErrorResponse(CMD_SET_INFO, STATUS_ACCESS_DENIED, messageId, sessionId, treeId)
                }
                handle.closeQuietly()
                renameCalls.incrementAndGet()
                runCatching { hostFs.rename(handle.virtualPath, targetPath, overwrite = replaceIfExists) }
                    .onFailure {
                        return buildErrorResponse(CMD_SET_INFO, STATUS_ACCESS_DENIED, messageId, sessionId, treeId)
                    }
            }
            0x0D, 0x40 -> { // FileDispositionInformation / Ex
                val delFlag = if (infoClass == 0x0D) {
                    bufLen >= 1 && pkt[bufOff] != 0.toByte()
                } else {
                    bufLen >= 4 && (readLeInt(pkt, bufOff) and 1) != 0
                }
                if (delFlag) {
                    state.openHandles[handle.fileIdPersistent] = handle.copy(deleteOnClose = true)
                }
            }
            0x14 -> { // FileEndOfFileInformation
                if (bufLen < 8) return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
                val newLen = readLeLong(pkt, bufOff).coerceAtLeast(0L)
                handle.raf?.setLength(newLen)
            }
            else -> return buildErrorResponse(CMD_SET_INFO, STATUS_INVALID_INFO_CLASS, messageId, sessionId, treeId)
        }

        return buildSimpleStatusResponse(CMD_SET_INFO, STATUS_SUCCESS, messageId, sessionId, treeId, credits)
    }

    private fun handleIoctl(
        pkt: ByteArray,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int,
        state: SmbConnectionState
    ): ByteArray {
        if (pkt.size < 64 + 56) {
            return buildErrorResponse(CMD_IOCTL, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
        }
        val ctlCode = readLeInt(pkt, 64 + 4)
        val inputOff = readLeInt(pkt, 64 + 24)
        val inputLen = readLeInt(pkt, 64 + 28)
        val targetHandle = resolveFileHandle(pkt, 64 + 8, state)

        fun buildIoctlOk(outPayload: ByteArray): ByteArray {
            val bb = ByteBuffer.allocate(64 + 48 + outPayload.size).order(ByteOrder.LITTLE_ENDIAN)
            writeSmb2Header(bb, CMD_IOCTL, STATUS_SUCCESS, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
            bb.putShort(49) // StructureSize
            bb.putShort(0)
            bb.putInt(ctlCode)
            bb.putLong(targetHandle?.fileIdPersistent ?: 0L)
            bb.putLong(targetHandle?.fileIdVolatile ?: 0L)
            bb.putInt(0); bb.putInt(0) // InputOffset/Length
            bb.putInt(64 + 48) // OutputOffset
            bb.putInt(outPayload.size) // OutputLength
            bb.putInt(0) // Flags
            bb.putInt(0) // Reserved2
            bb.put(outPayload)
            return bb.array()
        }

        if (ctlCode == FSCTL_VALIDATE_NEGOTIATE_INFO) {
            val outPayload = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(if (state.dialect >= 0x0300) 0x00000005 else 0x00000001)
                putLong(serverGuid.mostSignificantBits)
                putLong(serverGuid.leastSignificantBits)
                putShort(0x0001)
                putShort(state.dialect.toShort())
            }.array()
            return buildIoctlOk(outPayload)
        }
        if (ctlCode == FSCTL_SRV_REQUEST_RESUME_KEY) {
            if (!copyChunkSupported) {
                return buildErrorResponse(CMD_IOCTL, STATUS_NOT_SUPPORTED, messageId, sessionId, treeId)
            }
            val src = targetHandle
                ?: return buildErrorResponse(CMD_IOCTL, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
            val outPayload = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
                putLong(src.fileIdPersistent)
                putLong(src.fileIdVolatile)
                putLong(0x13375245534B4559L)
                putInt(0) // ContextLength
                putInt(0) // Context
            }.array()
            return buildIoctlOk(outPayload)
        }
        if (ctlCode == FSCTL_SRV_COPYCHUNK || ctlCode == FSCTL_SRV_COPYCHUNK_WRITE) {
            if (!copyChunkSupported) {
                return buildErrorResponse(CMD_IOCTL, STATUS_NOT_SUPPORTED, messageId, sessionId, treeId)
            }
            if (hostFs.readOnly || state.isGuestReadOnly) {
                return buildErrorResponse(CMD_IOCTL, STATUS_MEDIA_WRITE_PROTECTED, messageId, sessionId, treeId)
            }
            val dst = targetHandle
                ?: return buildErrorResponse(CMD_IOCTL, STATUS_FILE_CLOSED, messageId, sessionId, treeId)
            val dstRaf = dst.raf
                ?: return buildErrorResponse(CMD_IOCTL, STATUS_INVALID_DEVICE_REQUEST, messageId, sessionId, treeId)
            if (inputLen < 32 || inputOff < 64 || inputOff + inputLen > pkt.size) {
                return buildErrorResponse(CMD_IOCTL, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
            }
            val sourcePersistentId = readLeLong(pkt, inputOff)
            val src = state.openHandles[sourcePersistentId]
                ?: return buildErrorResponse(CMD_IOCTL, STATUS_OBJECT_NAME_NOT_FOUND, messageId, sessionId, treeId)
            val srcRaf = src.raf
                ?: return buildErrorResponse(CMD_IOCTL, STATUS_INVALID_DEVICE_REQUEST, messageId, sessionId, treeId)
            val chunkCount = readLeInt(pkt, inputOff + 24)
            if (chunkCount < 0 || inputLen < 32 + chunkCount * 24) {
                return buildErrorResponse(CMD_IOCTL, STATUS_INVALID_PARAMETER, messageId, sessionId, treeId)
            }
            copyChunkCalls.incrementAndGet()
            var chunksWritten = 0
            var totalWritten = 0L
            for (i in 0 until chunkCount) {
                val base = inputOff + 32 + i * 24
                val srcOff = readLeLong(pkt, base).coerceAtLeast(0L)
                val dstOff = readLeLong(pkt, base + 8).coerceAtLeast(0L)
                val len = readLeInt(pkt, base + 16).coerceAtLeast(0)
                val buf = ByteArray(len)
                val readCount = synchronized(srcRaf) {
                    if (srcOff >= srcRaf.length()) 0 else {
                        srcRaf.seek(srcOff)
                        val maxLen = minOf(len.toLong(), srcRaf.length() - srcOff).toInt()
                        srcRaf.read(buf, 0, maxLen).coerceAtLeast(0)
                    }
                }
                if (readCount > 0) {
                    synchronized(dstRaf) {
                        dstRaf.seek(dstOff)
                        dstRaf.write(buf, 0, readCount)
                    }
                    totalWritten += readCount.toLong()
                }
                chunksWritten++
            }
            val outPayload = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(chunksWritten)
                putInt(0) // ChunkBytesWritten
                putInt(totalWritten.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }.array()
            return buildIoctlOk(outPayload)
        }
        return buildErrorResponse(CMD_IOCTL, STATUS_NOT_SUPPORTED, messageId, sessionId, treeId)
    }

    private fun resolveFileHandle(pkt: ByteArray, fileIdOffset: Int, state: SmbConnectionState): OpenHandle? {
        if (fileIdOffset + 16 > pkt.size) return null
        val persistent = readLeLong(pkt, fileIdOffset)
        val volatileId = readLeLong(pkt, fileIdOffset + 8)
        if (persistent == -1L && volatileId == -1L) {
            val last = state.lastCreatedFileId ?: return null
            return state.openHandles[last.first]
        }
        return state.openHandles[persistent]
    }

    private fun signIfNeeded(packet: ByteArray, state: SmbConnectionState) {
        val key = state.signingKey ?: return
        if (!state.signingRequired || packet.size < 64) return
        val existingFlags = readLeInt(packet, 16)
        putLeInt(packet, 16, existingFlags or SMB2_FLAGS_SIGNED)
        val sig = NtlmAuthEngine.signSmb2Packet(state.dialect, key, packet)
        System.arraycopy(sig, 0, packet, 48, 16)
    }

    private fun buildSimpleStatusResponse(
        command: Int,
        status: Int,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(64 + 4).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, command, status, messageId, sessionId, treeId, credits = credits.coerceAtLeast(4))
        bb.putShort(4)
        bb.putShort(0)
        return bb.array()
    }

    private fun buildErrorResponse(
        command: Int,
        status: Int,
        messageId: Long,
        sessionId: Long,
        treeId: Int
    ): ByteArray {
        val bb = ByteBuffer.allocate(64 + 9).order(ByteOrder.LITTLE_ENDIAN)
        writeSmb2Header(bb, command, status, messageId, sessionId, treeId, credits = 4)
        bb.putShort(9) // StructureSize
        bb.put(0) // ErrorContextCount
        bb.put(0) // Reserved
        bb.putInt(0) // ByteCount
        bb.put(0) // ErrorData (1 byte minimum)
        return bb.array()
    }

    private fun writeSmb2Header(
        bb: ByteBuffer,
        command: Int,
        status: Int,
        messageId: Long,
        sessionId: Long,
        treeId: Int,
        credits: Int
    ) {
        bb.put(0xFE.toByte()); bb.put('S'.code.toByte()); bb.put('M'.code.toByte()); bb.put('B'.code.toByte())
        bb.putShort(64) // StructureSize
        bb.putShort(0) // CreditCharge
        bb.putInt(status)
        bb.putShort(command.toShort())
        bb.putShort(credits.toShort())
        bb.putInt(SMB2_FLAGS_SERVER_TO_REDIR)
        bb.putInt(0) // NextCommand
        bb.putLong(messageId)
        bb.putInt(0) // Reserved
        bb.putInt(treeId)
        bb.putLong(sessionId)
        bb.putLong(0L); bb.putLong(0L) // Signature (16 bytes)
    }

    private fun matchesWildcard(name: String, pattern: String): Boolean {
        if (pattern == "*" || pattern == "*.*" || pattern.isEmpty()) return true
        val regexStr = buildString {
            append('^')
            for (c in pattern) {
                when (c) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    '.', '(', ')', '[', ']', '{', '}', '+', '^', '$', '|', '\\' -> append('\\').append(c)
                    else -> append(c)
                }
            }
            append('$')
        }
        return Regex(regexStr, RegexOption.IGNORE_CASE).matches(name)
    }

    private fun unixMsToFiletime(ms: Long): Long =
        if (ms <= 0L) 0L else (ms + 11_644_473_600_000L) * 10_000L

    private fun filetimeToUnixMs(ft: Long): Long =
        if (ft <= 0L) 0L else (ft / 10_000L) - 11_644_473_600_000L

    private fun readLeShort(arr: ByteArray, off: Int): Int =
        (arr[off].toInt() and 0xFF) or ((arr[off + 1].toInt() and 0xFF) shl 8)

    private fun readLeInt(arr: ByteArray, off: Int): Int =
        (arr[off].toInt() and 0xFF) or
            ((arr[off + 1].toInt() and 0xFF) shl 8) or
            ((arr[off + 2].toInt() and 0xFF) shl 16) or
            ((arr[off + 3].toInt() and 0xFF) shl 24)

    private fun readLeLong(arr: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) {
            v = v or ((arr[off + i].toLong() and 0xFFL) shl (8 * i))
        }
        return v
    }

    private fun putLeInt(arr: ByteArray, off: Int, value: Int) {
        arr[off] = (value and 0xFF).toByte()
        arr[off + 1] = ((value ushr 8) and 0xFF).toByte()
        arr[off + 2] = ((value ushr 16) and 0xFF).toByte()
        arr[off + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    companion object {
        private const val MAX_SMB_FRAME_BYTES = 16 * 1024 * 1024
        private const val MAX_READ_WRITE_BYTES = 1024 * 1024
        private const val MAX_OPEN_HANDLES_PER_CONNECTION = 256
        private const val STATUS_INSUFFICIENT_RESOURCES = 0xC000009A.toInt()

        private const val SMB2_FLAGS_SERVER_TO_REDIR = 0x00000001
        private const val SMB2_FLAGS_SIGNED = 0x00000008

        private const val CMD_NEGOTIATE = 0x0000
        private const val CMD_SESSION_SETUP = 0x0001
        private const val CMD_LOGOFF = 0x0002
        private const val CMD_TREE_CONNECT = 0x0003
        private const val CMD_TREE_DISCONNECT = 0x0004
        private const val CMD_CREATE = 0x0005
        private const val CMD_CLOSE = 0x0006
        private const val CMD_FLUSH = 0x0007
        private const val CMD_READ = 0x0008
        private const val CMD_WRITE = 0x0009
        private const val CMD_IOCTL = 0x000B
        private const val CMD_CANCEL = 0x000C
        private const val CMD_ECHO = 0x000D
        private const val CMD_QUERY_DIRECTORY = 0x000E
        private const val CMD_QUERY_INFO = 0x0010
        private const val CMD_SET_INFO = 0x0011

        private const val STATUS_SUCCESS = 0x00000000
        private const val STATUS_MORE_PROCESSING_REQUIRED = 0xC0000016.toInt()
        private const val STATUS_END_OF_FILE = 0xC0000011.toInt()
        private const val STATUS_NO_MORE_FILES = 0x80000006.toInt()
        private const val STATUS_INVALID_INFO_CLASS = 0xC0000003.toInt()
        private const val STATUS_INVALID_PARAMETER = 0xC000000D.toInt()
        private const val STATUS_INVALID_DEVICE_REQUEST = 0xC0000010.toInt()
        private const val STATUS_ACCESS_DENIED = 0xC0000022.toInt()
        private const val STATUS_OBJECT_NAME_INVALID = 0xC0000033.toInt()
        private const val STATUS_OBJECT_NAME_NOT_FOUND = 0xC0000034.toInt()
        private const val STATUS_OBJECT_NAME_COLLISION = 0xC0000035.toInt()
        private const val STATUS_LOGON_FAILURE = 0xC000006D.toInt()
        private const val STATUS_MEDIA_WRITE_PROTECTED = 0xC00000A2.toInt()
        private const val STATUS_NOT_A_DIRECTORY = 0xC0000103.toInt()
        private const val STATUS_FILE_IS_A_DIRECTORY = 0xC00000BA.toInt()
        private const val STATUS_NOT_SUPPORTED = 0xC00000BB.toInt()
        private const val STATUS_BAD_NETWORK_NAME = 0xC00000CC.toInt()
        private const val STATUS_NETWORK_NAME_DELETED = 0xC00000C9.toInt()
        private const val STATUS_USER_SESSION_DELETED = 0xC0000203.toInt()
        private const val STATUS_FILE_CLOSED = 0xC0000128.toInt()
        private const val STATUS_CANCELLED = 0xC0000120.toInt()

        private const val FILE_SUPERSEDE = 0
        private const val FILE_OPEN = 1
        private const val FILE_CREATE = 2
        private const val FILE_OVERWRITE = 4
        private const val FILE_OVERWRITE_IF = 5

        private const val FILE_SUPERSEDED = 0
        private const val FILE_OPENED = 1
        private const val FILE_CREATED = 2
        private const val FILE_OVERWRITTEN = 3

        private const val FILE_DIRECTORY_FILE = 0x00000001
        private const val FILE_NON_DIRECTORY_FILE = 0x00000040
        private const val FILE_DELETE_ON_CLOSE = 0x00001000

        private const val FILE_WRITE_DATA = 0x00000002
        private const val FILE_APPEND_DATA = 0x00000004
        private const val DELETE_ACCESS = 0x00010000

        private const val SMB2_RESTART_SCANS = 0x01
        private const val SMB2_RETURN_SINGLE_ENTRY = 0x02
        private const val SMB2_REOPEN = 0x10

        private const val ATTR_READONLY = 0x00000001
        private const val ATTR_DIRECTORY = 0x00000010
        private const val ATTR_ARCHIVE = 0x00000020

        private const val FSCTL_VALIDATE_NEGOTIATE_INFO = 0x00140204
        private const val FSCTL_SRV_REQUEST_RESUME_KEY = 0x00140078
        private const val FSCTL_SRV_COPYCHUNK = 0x001440F2
        private const val FSCTL_SRV_COPYCHUNK_WRITE = 0x001480F2
    }
}
