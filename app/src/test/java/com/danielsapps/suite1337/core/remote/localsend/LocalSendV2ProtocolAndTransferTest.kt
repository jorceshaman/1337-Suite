package com.danielsapps.suite1337.core.remote.localsend

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLPeerUnverifiedException

class LocalSendV2ProtocolAndTransferTest {

    @Test
    fun `DTO JSON codecs round-trip cleanly using ImmichJson`() {
        val fp = "AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99"
        val info = LocalSendInfoDto(alias = "Pixel 9", deviceModel = "Pixel", fingerprint = fp, download = false)
        val parsedInfo = LocalSendInfoDto.fromJsonString(info.toJsonString())
        assertNotNull(parsedInfo)
        assertEquals("Pixel 9", parsedInfo!!.alias)
        assertEquals(64, parsedInfo.fingerprint.length)

        val reg = LocalSendRegisterDto(alias = "Desktop", deviceModel = "Linux", fingerprint = fp, port = 53317, protocol = "https")
        val parsedReg = LocalSendRegisterDto.fromJsonString(reg.toJsonString())
        assertNotNull(parsedReg)
        assertEquals(53317, parsedReg!!.port)
        assertEquals("https", parsedReg.protocol)

        val mcast = LocalSendMulticastDto(alias = "Laptop", fingerprint = fp, port = 53317, announce = true)
        val parsedMcast = LocalSendMulticastDto.fromJsonString(mcast.toJsonString())
        assertNotNull(parsedMcast)
        assertTrue(parsedMcast!!.announce)

        val prepareReq = LocalSendPrepareUploadRequest(
            info = reg,
            files = mapOf("f1" to LocalSendFileDto("f1", "photo.jpg", 1234L, "image/jpeg"))
        )
        val parsedPrep = LocalSendPrepareUploadRequest.fromJsonString(prepareReq.toJsonString())
        assertNotNull(parsedPrep)
        assertEquals("photo.jpg", parsedPrep!!.files["f1"]?.fileName)

        val prepareResp = LocalSendPrepareUploadResponse(sessionId = "sess-1", files = mapOf("f1" to "tok-1"))
        val parsedResp = LocalSendPrepareUploadResponse.fromJsonString(prepareResp.toJsonString())
        assertEquals("sess-1", parsedResp?.sessionId)
        assertEquals("tok-1", parsedResp?.files?.get("f1"))
    }

    @Test
    fun `LocalSendFilenameSanitizer blocks traversal separators drive prefixes and control bytes`() {
        val badNames = listOf(
            "../secret.txt",
            "..\\secret.txt",
            "/etc/passwd",
            "sub/file.jpg",
            "C:\\Windows\\System32\\cmd.exe",
            "bad\u0000name.png",
            "   "
        )
        badNames.forEach { bad ->
            try {
                LocalSendFilenameSanitizer.sanitizeOrReject(bad)
                fail("Expected SecurityException for '$bad'")
            } catch (_: SecurityException) {
                // expected
            }
        }
        assertEquals("café_résumé.flac", LocalSendFilenameSanitizer.sanitizeOrReject("café_résumé.flac"))
    }

    @Test
    fun `LocalSendFingerprintFormatter normalizes hex colon format and short verify code`() {
        val colon = "A1:B2:C3:D4:E5:F6"
        assertEquals("a1b2c3d4e5f6", LocalSendFingerprintFormatter.normalizeHex64(colon))
        assertEquals("A1:B2:C3:D4:E5:F6", LocalSendFingerprintFormatter.formatColonHex("a1b2c3d4e5f6"))
        assertEquals("A1B2-C3D4", LocalSendFingerprintFormatter.shortVerifyCode(colon))
    }

    @Test
    fun `loopback TLS server and client verify fingerprint PIN challenge decline and byte-for-byte streaming`() = runBlocking {
        val receivedBytes = ConcurrentHashMap<String, ByteArray>()
        val pinHolder = AtomicReference<String?>("4821")
        val acceptPrompt = AtomicBoolean(true)

        val server = LocalSendEmbeddedServer(
            aliasProvider = { "ReceiverTest" },
            deviceModel = "JUnit",
            expectedPinProvider = { pinHolder.get() },
            incomingFileSink = IncomingLocalSendFileSink { _, sanitizedName, input, _, _ ->
                val out = ByteArrayOutputStream()
                input.copyTo(out)
                receivedBytes[sanitizedName] = out.toByteArray()
            },
            onPromptIncoming = { acceptPrompt.get() },
            allowLoopbackForTesting = true
        )
        val client = LocalSendTransferClient()
        try {
            val port = server.start(preferredPort = 0, useTls = true, lanIpv4 = "127.0.0.1")
            val peer = client.queryPeerInfo("127.0.0.1", port, preferHttps = true)
            assertEquals("ReceiverTest", peer.alias)
            assertTrue(peer.verifiedTls)
            assertEquals(server.fingerprintHex64, peer.fingerprint)

            val localInfo = LocalSendRegisterDto(
                alias = "SenderTest",
                fingerprint = "1".repeat(64),
                port = 53317,
                protocol = "https"
            )
            val data1 = ByteArray(150_000) { (it * 31).toByte() }
            val data2 = "Hello LocalSend v2.1!".toByteArray(Charsets.UTF_8)
            val payloads = listOf(
                OutgoingLocalSendPayload("a", "big.bin", data1.size.toLong(), "application/octet-stream") { ByteArrayInputStream(data1) },
                OutgoingLocalSendPayload("b", "note.txt", data2.size.toLong(), "text/plain") { ByteArrayInputStream(data2) }
            )

            // 1. Missing/wrong PIN -> 401 PinRequired
            assertEquals(
                LocalSendUploadOutcome.PinRequired,
                client.sendFiles(peer, localInfo, payloads, pin = "0000")
            )

            // 2. Valid PIN + Decline -> 403 Declined
            acceptPrompt.set(false)
            assertEquals(
                LocalSendUploadOutcome.Declined,
                client.sendFiles(peer, localInfo, payloads, pin = "4821")
            )

            // 3. Valid PIN + Accept -> byte-for-byte streaming success
            acceptPrompt.set(true)
            val ok = client.sendFiles(peer, localInfo, payloads, pin = "4821")
            assertEquals(LocalSendUploadOutcome.Completed(2), ok)
            assertArrayEquals(data1, receivedBytes["big.bin"])
            assertArrayEquals(data2, receivedBytes["note.txt"])

            // 4. Tampered peer TLS fingerprint -> SSLPeerUnverifiedException
            try {
                client.sendFiles(peer.copy(fingerprint = "f".repeat(64)), localInfo, payloads, pin = "4821")
                fail("Expected SSLPeerUnverifiedException for mismatched fingerprint")
            } catch (_: SSLPeerUnverifiedException) {
                // expected
            }
        } finally {
            server.stop()
            client.shutdown()
        }
    }
}
