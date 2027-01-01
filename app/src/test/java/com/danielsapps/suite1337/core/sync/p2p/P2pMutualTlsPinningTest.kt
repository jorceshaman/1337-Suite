package com.danielsapps.suite1337.core.sync.p2p

import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class P2pMutualTlsPinningTest {

    @Test
    fun pairingUriRoundTripsAndRejectsBadFingerprint() {
        val id = P2pIdentityAndTlsFactory.generateInMemoryIdentity("dev-a", "KESTREL04", preferEd25519 = false)
        val payload = P2pPairingPayload(
            peerId = id.deviceId,
            deviceName = id.deviceName,
            host = "192.168.47.182",
            port = 8447,
            certSha256Hex = id.certSha256Hex,
            sharedRootLabel = "Photos"
        )
        val parsed = P2pPairingPayload.parseOrNull(payload.toPairingUri())
        assertNotNull(parsed)
        assertEquals(payload.peerId, parsed!!.peerId)
        assertEquals(payload.host, parsed.host)
        assertEquals(payload.port, parsed.port)
        assertEquals(payload.certSha256Hex, parsed.certSha256Hex)

        assertNull(P2pPairingPayload.parseOrNull("suite1337p2p://pair?id=x&host=192.168.47.182&port=8447&fp=not-hex"))
    }

    @Test
    fun mutualTlsSucceedsWhenBothCertificatesArePinned() {
        val serverId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("srv", "KESTREL04", preferEd25519 = false)
        val clientId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("cli", "PIXEL-TEST", preferEd25519 = false)

        val serverCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(serverId) { setOf(clientId.certSha256Hex) }
        val clientCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(clientId) { setOf(serverId.certSha256Hex) }

        val srvSock = (serverCtx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            needClientAuth = true
            bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        }
        val pool = Executors.newSingleThreadExecutor()
        val serverErr = AtomicReference<Throwable?>(null)
        try {
            val fut = pool.submit {
                try {
                    (srvSock.accept() as SSLSocket).use { s ->
                        s.startHandshake()
                        s.outputStream.write("OK".toByteArray(Charsets.UTF_8))
                        s.outputStream.flush()
                    }
                } catch (t: Throwable) {
                    serverErr.set(t)
                }
            }
            (clientCtx.socketFactory.createSocket() as SSLSocket).use { c ->
                c.soTimeout = 5_000
                c.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), srvSock.localPort), 5_000)
                c.startHandshake()
                val reply = c.inputStream.readBytes().toString(Charsets.UTF_8)
                assertEquals("OK", reply)
            }
            fut.get(5, TimeUnit.SECONDS)
            assertNull("Server handshake failed: ${serverErr.get()}", serverErr.get())
        } finally {
            runCatching { srvSock.close() }
            pool.shutdownNow()
        }
    }

    @Test
    fun mutualTlsRejectsServerFingerprintMismatch() {
        val serverId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("srv", "KESTREL04", preferEd25519 = false)
        val decoyId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("decoy", "OTHER", preferEd25519 = false)
        val clientId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("cli", "PIXEL-TEST", preferEd25519 = false)

        val serverCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(serverId) { setOf(clientId.certSha256Hex) }
        // Client pins decoy fingerprint instead of real server fingerprint!
        val clientCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(clientId) { setOf(decoyId.certSha256Hex) }

        val srvSock = (serverCtx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            needClientAuth = true
            bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                runCatching {
                    (srvSock.accept() as SSLSocket).use { it.startHandshake() }
                }
            }
            try {
                (clientCtx.socketFactory.createSocket() as SSLSocket).use { c ->
                    c.soTimeout = 5_000
                    c.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), srvSock.localPort), 5_000)
                    c.startHandshake()
                }
                fail("Expected SSLHandshakeException on mismatched server fingerprint pin")
            } catch (expected: SSLHandshakeException) {
                assertTrue(expected.message != null)
            }
        } finally {
            runCatching { srvSock.close() }
            pool.shutdownNow()
        }
    }

    @Test
    fun mutualTlsRejectsUnpinnedClientCertificate() {
        val serverId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("srv", "KESTREL04", preferEd25519 = false)
        val allowedClientId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("cli-ok", "GOOD", preferEd25519 = false)
        val rogueClientId = P2pIdentityAndTlsFactory.generateInMemoryIdentity("cli-bad", "ROGUE", preferEd25519 = false)

        val serverCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(serverId) { setOf(allowedClientId.certSha256Hex) }
        val rogueCtx = P2pIdentityAndTlsFactory.createMutualTlsContext(rogueClientId) { setOf(serverId.certSha256Hex) }

        val srvSock = (serverCtx.serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
            reuseAddress = true
            needClientAuth = true
            bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        }
        val pool = Executors.newSingleThreadExecutor()
        val serverRejected = AtomicReference<Throwable?>(null)
        try {
            val fut = pool.submit {
                try {
                    (srvSock.accept() as SSLSocket).use { s ->
                        s.soTimeout = 5_000
                        s.startHandshake()
                        s.inputStream.read()
                    }
                } catch (t: Throwable) {
                    serverRejected.set(t)
                }
            }
            val clientThrew = runCatching {
                (rogueCtx.socketFactory.createSocket() as SSLSocket).use { c ->
                    c.soTimeout = 5_000
                    c.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), srvSock.localPort), 5_000)
                    c.startHandshake()
                    val n = c.inputStream.read()
                    if (n >= 0) fail("Unpinned client unexpectedly received bytes")
                }
            }.exceptionOrNull()
            fut.get(5, TimeUnit.SECONDS)
            assertTrue(
                "Server must reject unpinned client cert (server=${serverRejected.get()}, client=$clientThrew)",
                serverRejected.get() is SSLHandshakeException || clientThrew is SSLHandshakeException
            )
        } finally {
            runCatching { srvSock.close() }
            pool.shutdownNow()
        }
    }
}
