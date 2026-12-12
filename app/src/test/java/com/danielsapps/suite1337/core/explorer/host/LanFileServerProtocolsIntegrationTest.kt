package com.danielsapps.suite1337.core.explorer.host

import com.danielsapps.suite1337.core.explorer.host.protocols.FtpFtpsProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Md4Digest
import com.danielsapps.suite1337.core.explorer.host.protocols.NtlmAuthEngine
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.WebDavProtocolServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class LanFileServerProtocolsIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val noOpSink = object : HostServerEventSink {
        override fun onClientConnected(client: ConnectedClientInfo) = Unit
        override fun onClientUpdated(clientId: String, username: String?, bytesDelta: Long) = Unit
        override fun onClientDisconnected(clientId: String) = Unit
        override fun onTransferActivity(bytesDelta: Long) = Unit
        override fun onLog(protocol: LanProtocol, level: String, message: String) = Unit
    }

    @Test
    fun `MD4 matches RFC 1320 test vectors`() {
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", hex(Md4Digest.digest(ByteArray(0))))
        assertEquals("a448017aaf21d8525fc10ae87aa6729d", hex(Md4Digest.digest("abc".toByteArray(StandardCharsets.US_ASCII))))
    }

    @Test
    fun `FTP and Explicit FTPS server authenticates, upgrades TLS, lists, transfers, and enforces read-only`() {
        val root = tempFolder.newFolder("ftp_root")
        File(root, "hello.txt").writeText("Hello Explicit FTPS!")
        val tls = SelfSignedTlsCertificateManager.generateInMemory("127.0.0.1")
        assertTrue(tls.summary.sha256Fingerprint.contains(":"))

        val config = LanServerConfig(
            scopedRootPath = root.absolutePath,
            ftpPort = 0,
            requireFtpsTls = true,
            readOnly = true,
            requireAuth = true,
            username = "suite1337",
            password = "secret123",
            allowLoopbackForTesting = true
        )
        val server = FtpFtpsProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = config,
            hostFs = ScopedHostFileSystem(root, readOnly = true),
            sslContext = tls.sslContext,
            events = noOpSink
        )
        server.start()
        try {
            val port = server.boundPort
            Socket("127.0.0.1", port).use { raw ->
                var reader = BufferedReader(InputStreamReader(raw.getInputStream(), StandardCharsets.UTF_8))
                var writer = OutputStreamWriter(raw.getOutputStream(), StandardCharsets.UTF_8)

                fun cmd(line: String): String {
                    writer.write("$line\r\n")
                    writer.flush()
                    return reader.readLine()
                }

                assertTrue(reader.readLine().startsWith("220"))
                // Plain USER blocked when requireFtpsTls = true
                assertTrue(cmd("USER suite1337").startsWith("530"))

                // Upgrade via AUTH TLS
                assertTrue(cmd("AUTH TLS").startsWith("234"))
                val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                    override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                })
                val clientCtx = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
                val sslCtrl = clientCtx.socketFactory.createSocket(raw, "127.0.0.1", port, true) as SSLSocket
                sslCtrl.startHandshake()
                reader = BufferedReader(InputStreamReader(sslCtrl.getInputStream(), StandardCharsets.UTF_8))
                writer = OutputStreamWriter(sslCtrl.getOutputStream(), StandardCharsets.UTF_8)

                assertTrue(cmd("PBSZ 0").startsWith("200"))
                assertTrue(cmd("PROT P").startsWith("200"))
                assertTrue(cmd("USER suite1337").startsWith("331"))
                assertTrue(cmd("PASS wrong").startsWith("530"))
                assertTrue(cmd("USER suite1337").startsWith("331"))
                assertTrue(cmd("PASS secret123").startsWith("230"))

                // EPSV + RETR over TLS data channel
                val epsvResp = cmd("EPSV")
                assertTrue(epsvResp.startsWith("229"))
                val dataPort = epsvResp.substringAfter("|||").substringBefore("|").toInt()
                val dataSock = clientCtx.socketFactory.createSocket("127.0.0.1", dataPort) as SSLSocket
                writer.write("RETR hello.txt\r\n")
                writer.flush()
                assertTrue(reader.readLine().startsWith("150"))
                dataSock.startHandshake()
                val payload = dataSock.inputStream.readBytes().toString(StandardCharsets.UTF_8)
                dataSock.close()
                assertEquals("Hello Explicit FTPS!", payload)
                assertTrue(reader.readLine().startsWith("226"))

                // Read-only enforcement blocks STOR
                assertTrue(cmd("STOR new.txt").startsWith("550"))
                assertTrue(cmd("QUIT").startsWith("221"))
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `WebDAV and Browser server enforces Basic Auth, HTML index, PROPFIND 207, Range 206, MKCOL, PUT, and DELETE`() {
        val root = tempFolder.newFolder("dav_root")
        File(root, "clip.txt").writeText("0123456789ABCDEF")
        val config = LanServerConfig(
            scopedRootPath = root.absolutePath,
            webDavPort = 0,
            readOnly = false,
            requireAuth = true,
            username = "suite1337",
            password = "davPassword1",
            allowLoopbackForTesting = true
        )
        val server = WebDavProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = config,
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val base = "http://127.0.0.1:${server.boundPort}"
            val auth = "Basic " + Base64.getEncoder().encodeToString("suite1337:davPassword1".toByteArray(StandardCharsets.UTF_8))

            // 1. Unauthenticated rejected with 401
            val unauth = (URL("$base/").openConnection() as HttpURLConnection)
            assertEquals(401, unauth.responseCode)

            // 2. Authenticated browser HTML index
            val htmlConn = (URL("$base/").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", auth)
            }
            assertEquals(200, htmlConn.responseCode)
            val html = htmlConn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
            assertTrue(html.contains("clip.txt"))

            // 3. Partial Range GET
            val rangeConn = (URL("$base/clip.txt").openConnection() as HttpURLConnection).apply {
                setRequestProperty("Authorization", auth)
                setRequestProperty("Range", "bytes=4-9")
            }
            assertEquals(206, rangeConn.responseCode)
            assertEquals("456789", rangeConn.inputStream.readBytes().toString(StandardCharsets.UTF_8))

            // 4. WebDAV PROPFIND (Depth: 1) via raw socket
            Socket("127.0.0.1", server.boundPort).use { sock ->
                val w = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.US_ASCII)
                w.write("PROPFIND / HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: $auth\r\nDepth: 1\r\nContent-Length: 0\r\n\r\n")
                w.flush()
                val resp = sock.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
                assertTrue(resp.startsWith("HTTP/1.1 207 Multi-Status"))
                assertTrue(resp.contains("<D:displayname>clip.txt</D:displayname>"))
            }

            // 5. MKCOL, PUT, and DELETE
            Socket("127.0.0.1", server.boundPort).use { sock ->
                val w = OutputStreamWriter(sock.getOutputStream(), StandardCharsets.US_ASCII)
                w.write("MKCOL /Docs HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: $auth\r\nContent-Length: 0\r\n\r\n")
                w.flush()
                val resp = sock.getInputStream().readBytes().toString(StandardCharsets.UTF_8)
                assertTrue(resp.startsWith("HTTP/1.1 201 Created"))
            }

            val putConn = (URL("$base/Docs/note.txt").openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Authorization", auth)
                outputStream.use { it.write("Uploaded!".toByteArray(StandardCharsets.UTF_8)) }
            }
            assertEquals(201, putConn.responseCode)
            assertEquals("Uploaded!", File(root, "Docs/note.txt").readText())

            val delConn = (URL("$base/Docs/note.txt").openConnection() as HttpURLConnection).apply {
                requestMethod = "DELETE"
                setRequestProperty("Authorization", auth)
            }
            assertEquals(204, delConn.responseCode)
            assertTrue(!File(root, "Docs/note.txt").exists())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `SMB2 server completes Negotiate, NTLMv2 SessionSetup, TreeConnect, Create, QueryDir, Read, and Write`() {
        val root = tempFolder.newFolder("smb_root")
        File(root, "readme.txt").writeText("SMB2/3 Payload Data")
        val config = LanServerConfig(
            scopedRootPath = root.absolutePath,
            smbPort = 0,
            smbShareName = "Suite1337",
            readOnly = false,
            requireAuth = true,
            username = "suite1337",
            password = "smbPassword99",
            allowLoopbackForTesting = true
        )
        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = config,
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            Socket("127.0.0.1", server.boundPort).use { sock ->
                val input = DataInputStream(sock.getInputStream())
                val output = sock.getOutputStream()

                fun roundTrip(pkt: ByteArray): ByteArray {
                    val hdr = byteArrayOf(
                        0,
                        ((pkt.size ushr 16) and 0xFF).toByte(),
                        ((pkt.size ushr 8) and 0xFF).toByte(),
                        (pkt.size and 0xFF).toByte()
                    )
                    output.write(hdr)
                    output.write(pkt)
                    output.flush()
                    val rHdr = ByteArray(4)
                    input.readFully(rHdr)
                    val len = ((rHdr[1].toInt() and 0xFF) shl 16) or ((rHdr[2].toInt() and 0xFF) shl 8) or (rHdr[3].toInt() and 0xFF)
                    return ByteArray(len).also { input.readFully(it) }
                }

                // 1. NEGOTIATE (SMB 2.10)
                val negReq = buildSmb2Packet(0x0000, 0L, 0L, 0) { bb ->
                    bb.putShort(36) // StructureSize
                    bb.putShort(1)  // DialectCount
                    bb.putShort(1)  // SecurityMode
                    bb.putShort(0)  // Reserved
                    bb.putInt(0)    // Capabilities
                    bb.putLong(0L); bb.putLong(0L) // ClientGuid (16B)
                    bb.putLong(0L)  // ClientStartTime / NegotiateContext fields (8B) -> offset 36
                    bb.putShort(0x0210) // Dialect 2.1 at offset 64 + 36
                }
                val negResp = roundTrip(negReq)
                assertEquals(0, readLeInt(negResp, 8)) // STATUS_SUCCESS
                assertEquals(0x0210, readLeShort(negResp, 64 + 4))

                // 2. SESSION_SETUP NTLM Type 1
                val type1 = buildRawNtlmType1()
                val ss1Req = buildSmb2Packet(0x0001, 1L, 0L, 0) { bb ->
                    bb.putShort(25); bb.put(0); bb.put(1); bb.putInt(0); bb.putInt(0)
                    bb.putShort((64 + 24).toShort()); bb.putShort(type1.size.toShort()); bb.putLong(0L)
                    bb.put(type1)
                }
                val ss1Resp = roundTrip(ss1Req)
                assertEquals(0xC0000016.toInt(), readLeInt(ss1Resp, 8)) // STATUS_MORE_PROCESSING_REQUIRED
                val sessionId = readLeLong(ss1Resp, 40)
                val secOff = readLeShort(ss1Resp, 64 + 4)
                val secLen = readLeShort(ss1Resp, 64 + 6)
                val type2 = ss1Resp.copyOfRange(secOff, secOff + secLen)
                val challenge8 = type2.copyOfRange(24, 32)

                // 3. SESSION_SETUP NTLM Type 3
                val type3 = buildRawNtlmType3("suite1337", "SUITE1337", "smbPassword99", challenge8)
                val ss2Req = buildSmb2Packet(0x0001, 2L, sessionId, 0) { bb ->
                    bb.putShort(25); bb.put(0); bb.put(1); bb.putInt(0); bb.putInt(0)
                    bb.putShort((64 + 24).toShort()); bb.putShort(type3.size.toShort()); bb.putLong(0L)
                    bb.put(type3)
                }
                val ss2Resp = roundTrip(ss2Req)
                assertEquals(0, readLeInt(ss2Resp, 8)) // STATUS_SUCCESS

                // 4. TREE_CONNECT to \\127.0.0.1\Suite1337
                val uncBytes = "\\\\127.0.0.1\\Suite1337".toByteArray(StandardCharsets.UTF_16LE)
                val tcReq = buildSmb2Packet(0x0003, 3L, sessionId, 0) { bb ->
                    bb.putShort(9); bb.putShort(0); bb.putShort((64 + 8).toShort()); bb.putShort(uncBytes.size.toShort())
                    bb.put(uncBytes)
                }
                val tcResp = roundTrip(tcReq)
                assertEquals(0, readLeInt(tcResp, 8))
                val treeId = readLeInt(tcResp, 36)

                // 5. CREATE readme.txt (read)
                val nameBytes = "readme.txt".toByteArray(StandardCharsets.UTF_16LE)
                val createReq = buildSmb2Packet(0x0005, 4L, sessionId, treeId) { bb ->
                    bb.putShort(57); bb.put(0); bb.put(0); bb.putInt(2)
                    bb.putLong(0); bb.putLong(0); bb.putInt(0x00120089); bb.putInt(0x80)
                    bb.putInt(7); bb.putInt(1 /* FILE_OPEN */); bb.putInt(0x40 /* NON_DIR */)
                    bb.putShort((64 + 56).toShort()); bb.putShort(nameBytes.size.toShort())
                    bb.putInt(0); bb.putInt(0)
                    bb.put(nameBytes)
                }
                val createResp = roundTrip(createReq)
                assertEquals(0, readLeInt(createResp, 8))
                val fileIdPersist = readLeLong(createResp, 64 + 64)
                val fileIdVol = readLeLong(createResp, 64 + 72)

                // 6. READ readme.txt
                val readReq = buildSmb2Packet(0x0008, 5L, sessionId, treeId) { bb ->
                    bb.putShort(49); bb.put(0); bb.put(0); bb.putInt(64); bb.putLong(0L)
                    bb.putLong(fileIdPersist); bb.putLong(fileIdVol)
                    bb.putInt(1); bb.putInt(0); bb.putInt(0); bb.putShort(0); bb.putShort(0)
                }
                val readResp = roundTrip(readReq)
                assertEquals(0, readLeInt(readResp, 8))
                val dataOff = readResp[64 + 2].toInt() and 0xFF
                val dataLen = readLeInt(readResp, 64 + 4)
                assertArrayEquals(
                    "SMB2/3 Payload Data".toByteArray(StandardCharsets.UTF_8),
                    readResp.copyOfRange(dataOff, dataOff + dataLen)
                )

                // 7. CLOSE
                val closeReq = buildSmb2Packet(0x0006, 6L, sessionId, treeId) { bb ->
                    bb.putShort(24); bb.putShort(0); bb.putInt(0)
                    bb.putLong(fileIdPersist); bb.putLong(fileIdVol)
                }
                val closeResp = roundTrip(closeReq)
                assertEquals(0, readLeInt(closeResp, 8))

                // 8. CREATE root directory + QUERY_DIRECTORY
                val dirCreateReq = buildSmb2Packet(0x0005, 7L, sessionId, treeId) { bb ->
                    bb.putShort(57); bb.put(0); bb.put(0); bb.putInt(2)
                    bb.putLong(0); bb.putLong(0); bb.putInt(0x00100081); bb.putInt(0x10)
                    bb.putInt(7); bb.putInt(1 /* FILE_OPEN */); bb.putInt(0x01 /* FILE_DIRECTORY_FILE */)
                    bb.putShort((64 + 56).toShort()); bb.putShort(0)
                    bb.putInt(0); bb.putInt(0)
                }
                val dirCreateResp = roundTrip(dirCreateReq)
                assertEquals(0, readLeInt(dirCreateResp, 8))
                val dirPersist = readLeLong(dirCreateResp, 64 + 64)
                val dirVol = readLeLong(dirCreateResp, 64 + 72)

                val patternBytes = "*".toByteArray(StandardCharsets.UTF_16LE)
                val qdReq = buildSmb2Packet(0x000E, 8L, sessionId, treeId) { bb ->
                    bb.putShort(33); bb.put(0x25); bb.put(0x01); bb.putInt(0)
                    bb.putLong(dirPersist); bb.putLong(dirVol)
                    bb.putShort((64 + 32).toShort()); bb.putShort(patternBytes.size.toShort())
                    bb.putInt(4096)
                    bb.put(patternBytes)
                }
                val qdResp = roundTrip(qdReq)
                assertEquals(0, readLeInt(qdResp, 8))
                assertTrue(String(qdResp, StandardCharsets.UTF_16LE).contains("readme.txt"))

                val dirCloseReq = buildSmb2Packet(0x0006, 9L, sessionId, treeId) { bb ->
                    bb.putShort(24); bb.putShort(0); bb.putInt(0)
                    bb.putLong(dirPersist); bb.putLong(dirVol)
                }
                assertEquals(0, readLeInt(roundTrip(dirCloseReq), 8))

                // 9. CREATE uploaded.txt (FILE_OVERWRITE_IF) + WRITE + CLOSE
                val upName = "uploaded.txt".toByteArray(StandardCharsets.UTF_16LE)
                val upCreateReq = buildSmb2Packet(0x0005, 10L, sessionId, treeId) { bb ->
                    bb.putShort(57); bb.put(0); bb.put(0); bb.putInt(2)
                    bb.putLong(0); bb.putLong(0); bb.putInt(0x00120116); bb.putInt(0x80)
                    bb.putInt(7); bb.putInt(5 /* FILE_OVERWRITE_IF */); bb.putInt(0x40)
                    bb.putShort((64 + 56).toShort()); bb.putShort(upName.size.toShort())
                    bb.putInt(0); bb.putInt(0)
                    bb.put(upName)
                }
                val upCreateResp = roundTrip(upCreateReq)
                assertEquals(0, readLeInt(upCreateResp, 8))
                val upPersist = readLeLong(upCreateResp, 64 + 64)
                val upVol = readLeLong(upCreateResp, 64 + 72)

                val writePayload = "Written over SMB2".toByteArray(StandardCharsets.UTF_8)
                val writeReq = buildSmb2Packet(0x0009, 11L, sessionId, treeId) { bb ->
                    bb.putShort(49); bb.putShort((64 + 48).toShort()); bb.putInt(writePayload.size); bb.putLong(0L)
                    bb.putLong(upPersist); bb.putLong(upVol)
                    bb.putInt(0); bb.putInt(0); bb.putShort(0); bb.putShort(0); bb.putInt(0)
                    bb.put(writePayload)
                }
                val writeResp = roundTrip(writeReq)
                assertEquals(0, readLeInt(writeResp, 8))

                val upCloseReq = buildSmb2Packet(0x0006, 12L, sessionId, treeId) { bb ->
                    bb.putShort(24); bb.putShort(0); bb.putInt(0)
                    bb.putLong(upPersist); bb.putLong(upVol)
                }
                assertEquals(0, readLeInt(roundTrip(upCloseReq), 8))
                assertEquals("Written over SMB2", File(root, "uploaded.txt").readText())
            }
        } finally {
            server.stop()
        }
    }

    private fun buildSmb2Packet(
        command: Int,
        msgId: Long,
        sessionId: Long,
        treeId: Int,
        fillBody: (ByteBuffer) -> Unit
    ): ByteArray {
        val bodyBuf = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
        fillBody(bodyBuf)
        val bodyLen = bodyBuf.position()
        val pkt = ByteBuffer.allocate(64 + bodyLen).order(ByteOrder.LITTLE_ENDIAN)
        pkt.put(0xFE.toByte()); pkt.put('S'.code.toByte()); pkt.put('M'.code.toByte()); pkt.put('B'.code.toByte())
        pkt.putShort(64); pkt.putShort(0); pkt.putInt(0)
        pkt.putShort(command.toShort()); pkt.putShort(1)
        pkt.putInt(0); pkt.putInt(0)
        pkt.putLong(msgId); pkt.putInt(0); pkt.putInt(treeId); pkt.putLong(sessionId)
        pkt.putLong(0); pkt.putLong(0)
        pkt.put(bodyBuf.array(), 0, bodyLen)
        return pkt.array()
    }

    private fun buildRawNtlmType1(): ByteArray {
        val bb = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("NTLMSSP\u0000".toByteArray(StandardCharsets.US_ASCII))
        bb.putInt(1)
        bb.putInt(0x00088205) // UNICODE | NTLM | EXTENDED_SESSIONSECURITY | ALWAYS_SIGN | REQUEST_TARGET
        bb.putShort(0); bb.putShort(0); bb.putInt(0)
        bb.putShort(0); bb.putShort(0); bb.putInt(0)
        return bb.array()
    }

    private fun buildRawNtlmType3(
        user: String,
        domain: String,
        password: String,
        challenge8: ByteArray
    ): ByteArray {
        val clientBlob = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x00000101) // RespType=1, HiRespType=1
            putInt(0)
            putLong(System.currentTimeMillis() * 10_000L)
            putLong(0x1122334455667788L) // ClientChallenge
            putInt(0)
            putInt(0) // End AV pairs
        }.array()
        val (proof, _) = NtlmAuthEngine.computeNtlmv2ProofForClient(user, domain, password, challenge8, clientBlob)
        val ntResp = proof + clientBlob
        val userBytes = user.toByteArray(StandardCharsets.UTF_16LE)
        val domBytes = domain.toByteArray(StandardCharsets.UTF_16LE)

        val base = 64
        val domOff = base
        val userOff = domOff + domBytes.size
        val ntOff = userOff + userBytes.size
        val total = ntOff + ntResp.size

        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("NTLMSSP\u0000".toByteArray(StandardCharsets.US_ASCII))
            putInt(3)
            putShort(0); putShort(0); putInt(base) // LmResp
            putShort(ntResp.size.toShort()); putShort(ntResp.size.toShort()); putInt(ntOff)
            putShort(domBytes.size.toShort()); putShort(domBytes.size.toShort()); putInt(domOff)
            putShort(userBytes.size.toShort()); putShort(userBytes.size.toShort()); putInt(userOff)
            putShort(0); putShort(0); putInt(base) // Workstation
            putShort(0); putShort(0); putInt(base) // EncryptedRandomSessionKey
            putInt(0x00088205) // Flags
            put(domBytes); put(userBytes); put(ntResp)
        }.array()
    }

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
}
