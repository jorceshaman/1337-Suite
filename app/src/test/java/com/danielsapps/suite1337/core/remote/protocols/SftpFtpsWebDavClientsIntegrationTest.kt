package com.danielsapps.suite1337.core.remote.protocols

import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.SelfSignedTlsCertificateManager
import com.danielsapps.suite1337.core.explorer.host.protocols.FtpFtpsProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.WebDavProtocolServer
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import java.io.StringWriter
import java.security.KeyPairGenerator
import net.schmizz.sshj.common.Buffer as SshjBuffer
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.common.util.buffer.ByteArrayBuffer
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.apache.sshd.sftp.server.SftpSubsystemFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SftpFtpsWebDavClientsIntegrationTest {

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
    fun `SftpStorageClient authenticates with password and Ed25519 key, enforces TOFU host pinning, seeks, and runs CRUD`() = runBlocking {
        val sftpRoot = tempFolder.newFolder("sftp_root")
        File(sftpRoot, "Audio").mkdirs()
        val samplePayload = ByteArray(180 * 1024) { i -> ((i * 13 + 5) and 0xFF).toByte() }
        File(sftpRoot, "Audio/track.flac").writeBytes(samplePayload)

        // Generate an Ed25519 client keypair via BouncyCastle 1.87 (PKCS#8 PEM supported natively by SSHJ 0.50.0)
        BouncyCastleInitializer.ensureInstalled()
        val edKeyPair = KeyPairGenerator.getInstance("Ed25519", "BC").generateKeyPair()
        val edPrivatePem = StringWriter().use { sw ->
            JcaPEMWriter(sw).use { writer -> writer.writeObject(edKeyPair.private) }
            sw.toString()
        }
        val expectedPubKeyBlob = SshjBuffer.PlainBuffer().putPublicKey(edKeyPair.public).compactData

        val hostKeyFile = File(tempFolder.newFolder("sshd_keys"), "hostkey.ser")
        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(hostKeyFile.toPath())
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(sftpRoot.toPath())
            passwordAuthenticator = PasswordAuthenticator { user, pass, _ ->
                user == "nasuser" && pass == "sshPass42!"
            }
            publickeyAuthenticator = PublickeyAuthenticator { user, key, _ ->
                if (user != "nasuser") return@PublickeyAuthenticator false
                val encodedBlob = ByteArrayBuffer().apply { putRawPublicKey(key) }.compactData
                MessageDigest.isEqual(encodedBlob, expectedPubKeyBlob)
            }
        }
        sshd.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val client = SftpStorageClient(repo, resolver, policy, monitor)
            val fs = ProtocolExplorerFileSystem(client)
            val sync = ProtocolSyncStorageProvider(client)

            try {
                // 1. Password auth + blank pinnedHostFingerprint triggers TOFU auto-pinning
                repo.saveConfig(
                    RemoteServiceConfig(
                        serviceId = RemoteServiceId.SFTP,
                        isEnabled = true,
                        tier1LocalUrl = "sftp://127.0.0.1:${sshd.port}",
                        username = "nasuser",
                        password = "sshPass42!"
                    )
                )
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.SFTP).state)
                val initialList = fs.listDirectory("/Audio")
                assertEquals(1, initialList.size)
                assertEquals("sftp://sftp_primary/Audio/track.flac", initialList[0].uriString)

                val tofuPin = repo.getConfig(RemoteServiceId.SFTP).pinnedHostFingerprint
                assertTrue("Expected TOFU pin, got: $tofuPin", tofuPin.startsWith("SHA256:"))

                // 2. Ed25519 key auth (clear password, keep TOFU pin) + offset streaming + CRUD
                client.evictConnections()
                repo.saveConfig(
                    RemoteServiceConfig(
                        serviceId = RemoteServiceId.SFTP,
                        isEnabled = true,
                        tier1LocalUrl = "sftp://127.0.0.1:${sshd.port}",
                        username = "nasuser",
                        password = "",
                        sshPrivateKeyPem = edPrivatePem,
                        pinnedHostFingerprint = tofuPin
                    )
                )

                val seekOff = 44_321
                val readTail = client.openInputStream("/Audio/track.flac", offsetBytes = seekOff.toLong()).use { it.readBytes() }
                assertArrayEquals(samplePayload.copyOfRange(seekOff, samplePayload.size), readTail)

                fs.createDirectory("/", "SyncDir")
                val upBytes = "SFTP Ed25519 Uploaded!".encodeToByteArray()
                val uploaded = sync.uploadStream(
                    SyncUploadMetadata(targetParentPathOrId = "/SyncDir", fileName = "msg.txt", totalBytes = upBytes.size.toLong()),
                    ByteArrayInputStream(upBytes)
                )
                assertEquals("/SyncDir/msg.txt", uploaded.item.path)

                fs.rename("/SyncDir/msg.txt", "msg2.txt")
                assertEquals(listOf("msg2.txt"), sync.listChangesOrChildren(SyncListingRequest("/SyncDir")).items.map { it.name })
                val dl = ByteArrayOutputStream()
                sync.downloadStream("/SyncDir/msg2.txt", dl)
                assertArrayEquals(upBytes, dl.toByteArray())
                assertTrue(fs.delete("/SyncDir", recursive = true))
                assertNull(fs.stat("/SyncDir/msg2.txt"))

                // 3. Pinned host-key mismatch must fail loudly
                client.evictConnections()
                repo.saveConfig(
                    repo.getConfig(RemoteServiceId.SFTP).copy(
                        pinnedHostFingerprint = "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
                    )
                )
                var rejected = false
                try {
                    fs.listDirectory("/")
                } catch (_: Throwable) {
                    rejected = true
                }
                assertTrue("Mismatched SSH host key must be rejected", rejected)
            } finally {
                client.evictConnections()
            }
        } finally {
            sshd.stop(true)
        }
    }

    @Test
    fun `FtpsStorageClient completes Explicit FTPS, cert pinning, REST offset streaming, NAT helper, and CRUD`() = runBlocking {
        // Verify passive-mode NAT IP workaround helper directly
        assertEquals("203.0.113.42", FtpsStorageClient.resolvePassiveNatAddress("10.0.0.5", "203.0.113.42"))
        assertEquals("127.0.0.1", FtpsStorageClient.resolvePassiveNatAddress("127.0.0.1", "127.0.0.1"))

        val root = tempFolder.newFolder("ftps_root")
        File(root, "Videos").mkdirs()
        val videoData = ByteArray(150 * 1024) { i -> ((i * 29 + 11) and 0xFF).toByte() }
        File(root, "Videos/clip.mp4").writeBytes(videoData)

        val tls = SelfSignedTlsCertificateManager.generateInMemory("127.0.0.1")
        val server = FtpFtpsProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = root.absolutePath,
                ftpPort = 0,
                requireFtpsTls = true,
                readOnly = false,
                requireAuth = true,
                username = "ftpuser",
                password = "ftpSecret88",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            sslContext = tls.sslContext,
            events = noOpSink
        )
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.FTPS,
                    isEnabled = true,
                    tier1LocalUrl = "ftps://127.0.0.1:${server.boundPort}",
                    username = "ftpuser",
                    password = "ftpSecret88",
                    pinnedHostFingerprint = tls.summary.sha256Fingerprint
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val client = FtpsStorageClient(repo, resolver, policy, monitor)
            val fs = ProtocolExplorerFileSystem(client)
            val sync = ProtocolSyncStorageProvider(client)

            try {
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.FTPS).state)

                val listing = fs.listDirectory("/Videos")
                assertEquals(listOf("clip.mp4"), listing.map { it.name })
                assertEquals("ftps://ftps_primary/Videos/clip.mp4", listing[0].uriString)

                // REST offset seek read
                val offset = 64_123
                val restSlice = client.openInputStream("/Videos/clip.mp4", offsetBytes = offset.toLong()).use { it.readBytes() }
                assertArrayEquals(videoData.copyOfRange(offset, videoData.size), restSlice)

                fs.createDirectory("/", "Exports")
                val payload = "FTPS TLS Uploaded Content".encodeToByteArray()
                val res = sync.uploadStream(
                    SyncUploadMetadata(targetParentPathOrId = "/Exports", fileName = "out.bin", totalBytes = payload.size.toLong()),
                    ByteArrayInputStream(payload)
                )
                assertEquals("/Exports/out.bin", res.item.path)

                fs.rename("/Exports/out.bin", "out_final.bin")
                val dl = ByteArrayOutputStream()
                sync.downloadStream("/Exports/out_final.bin", dl)
                assertArrayEquals(payload, dl.toByteArray())
                assertTrue(fs.delete("/Exports", recursive = true))
                assertNull(fs.stat("/Exports/out_final.bin"))

                // Certificate pin mismatch rejection
                client.evictConnections()
                repo.saveConfig(
                    repo.getConfig(RemoteServiceId.FTPS).copy(
                        pinnedHostFingerprint = "00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF:00:11:22:33:44:55:66:77:88:99:AA:BB:CC:DD:EE:FF"
                    )
                )
                var certRejected = false
                try {
                    fs.listDirectory("/")
                } catch (_: Throwable) {
                    certRejected = true
                }
                assertTrue("Mismatched FTPS cert pin must reject connection", certRejected)
            } finally {
                client.evictConnections()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `WebDavStorageClient executes PROPFIND, MKCOL, Range 206, DELETE, Nextcloud chunked upload v2, and RFC 4331 quota`() = runBlocking {
        // Part A: Live WebDavProtocolServer CRUD + PROPFIND + Range 206
        val davRoot = tempFolder.newFolder("dav_root")
        File(davRoot, "Docs").mkdirs()
        val docBytes = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".encodeToByteArray()
        File(davRoot, "Docs/alpha.txt").writeBytes(docBytes)

        val davServer = WebDavProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = davRoot.absolutePath,
                webDavPort = 0,
                readOnly = false,
                requireAuth = true,
                username = "davuser",
                password = "davPass77",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(davRoot, readOnly = false),
            events = noOpSink
        )
        davServer.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.WEBDAV,
                    isEnabled = true,
                    tier1LocalUrl = "http://127.0.0.1:${davServer.boundPort}",
                    username = "davuser",
                    password = "davPass77"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val client = WebDavStorageClient(repo, resolver, policy, monitor)
            val fs = ProtocolExplorerFileSystem(client)
            val sync = ProtocolSyncStorageProvider(client)

            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.WEBDAV).state)
            val entries = fs.listDirectory("/Docs")
            assertEquals(listOf("alpha.txt"), entries.map { it.name })
            assertEquals("webdav://webdav_primary/Docs/alpha.txt", entries[0].uriString)

            val tailSlice = client.openInputStream("/Docs/alpha.txt", offsetBytes = 10L).use { it.readBytes() }
            assertArrayEquals(docBytes.copyOfRange(10, docBytes.size), tailSlice)

            fs.createDirectory("/", "Inbox")
            val putPayload = "Uploaded over WebDAV PUT!".encodeToByteArray()
            val upRes = sync.uploadStream(
                SyncUploadMetadata(targetParentPathOrId = "/Inbox", fileName = "hello.txt", totalBytes = putPayload.size.toLong()),
                ByteArrayInputStream(putPayload)
            )
            assertFalse(upRes.item.isFolder)
            assertArrayEquals(putPayload, File(davRoot, "Inbox/hello.txt").readBytes())
            assertTrue(fs.delete("/Inbox/hello.txt"))
            assertFalse(File(davRoot, "Inbox/hello.txt").exists())
        } finally {
            davServer.stop()
        }

        // Part B: Nextcloud Chunked Upload v2 + MOVE + RFC 4331 PROPFIND quota headers
        val ncRoot = tempFolder.newFolder("nc_mock")
        val stagingChunks = ConcurrentHashMap<String, ByteArray>()
        val finalFiles = ConcurrentHashMap<String, ByteArray>()
        val executor = Executors.newCachedThreadPool()
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.executor = executor
        http.createContext("/") { ex: HttpExchange ->
            val method = ex.requestMethod.uppercase()
            val path = ex.requestURI.rawPath
            val reqBytes = ex.requestBody.readBytes()
            when {
                method == "OPTIONS" -> {
                    ex.responseHeaders.add("DAV", "1, 2")
                    ex.sendResponseHeaders(200, -1)
                }
                method == "PROPFIND" && path.endsWith("/remote.php/dav/files/alice/") -> {
                    val xml = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>/remote.php/dav/files/alice/</d:href>
    <d:propstat>
      <d:prop>
        <d:resourcetype><d:collection/></d:resourcetype>
        <d:quota-used-bytes>2147483648</d:quota-used-bytes>
        <d:quota-available-bytes>8589934592</d:quota-available-bytes>
      </d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
</d:multistatus>""".encodeToByteArray()
                    ex.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
                    ex.sendResponseHeaders(207, xml.size.toLong())
                    ex.responseBody.use { it.write(xml) }
                }
                method == "PROPFIND" -> {
                    val key = path.substringAfter("/remote.php/dav/files/alice")
                    val bytes = finalFiles[key]
                    if (bytes == null) {
                        ex.sendResponseHeaders(404, -1)
                    } else {
                        val xml = """<?xml version="1.0"?>
<d:multistatus xmlns:d="DAV:">
  <d:response>
    <d:href>$path</d:href>
    <d:propstat>
      <d:prop>
        <d:displayname>${key.substringAfterLast('/')}</d:displayname>
        <d:getcontentlength>${bytes.size}</d:getcontentlength>
      </d:prop>
      <d:status>HTTP/1.1 200 OK</d:status>
    </d:propstat>
  </d:response>
</d:multistatus>""".encodeToByteArray()
                        ex.responseHeaders.add("Content-Type", "application/xml; charset=utf-8")
                        ex.sendResponseHeaders(207, xml.size.toLong())
                        ex.responseBody.use { it.write(xml) }
                    }
                }
                method == "MKCOL" -> {
                    ex.sendResponseHeaders(201, -1)
                }
                method == "PUT" && path.contains("/remote.php/dav/uploads/alice/") -> {
                    stagingChunks[path] = reqBytes
                    ex.sendResponseHeaders(201, -1)
                }
                method == "MOVE" && path.endsWith("/.file") -> {
                    val destHeader = ex.requestHeaders.getFirst("Destination") ?: ""
                    val destKey = java.net.URI(destHeader).rawPath.substringAfter("/remote.php/dav/files/alice")
                    val stagingPrefix = path.removeSuffix(".file")
                    val assembled = ByteArrayOutputStream()
                    stagingChunks.keys.filter { it.startsWith(stagingPrefix) }.sorted().forEach { chunkPath ->
                        assembled.write(stagingChunks.remove(chunkPath)!!)
                    }
                    finalFiles[destKey] = assembled.toByteArray()
                    ex.sendResponseHeaders(201, -1)
                }
                else -> ex.sendResponseHeaders(404, -1)
            }
            ex.close()
        }
        http.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.WEBDAV,
                    isEnabled = true,
                    tier1LocalUrl = "http://127.0.0.1:${http.address.port}/remote.php/dav/files/alice",
                    username = "alice",
                    password = "app-password-token"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            // Use small chunk threshold (64 KiB) + 256 KiB chunks so test exercises 3-chunk v2 upload quickly
            val ncClient = WebDavStorageClient(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = monitor,
                chunkUploadThresholdBytes = 64 * 1024L,
                chunkSizeBytes = 256 * 1024L
            )

            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.WEBDAV).state)

            val quota = ncClient.getStorageQuota()
            assertNotNull(quota)
            assertEquals(2L * 1024 * 1024 * 1024, quota!!.usedBytes)
            assertEquals(8L * 1024 * 1024 * 1024, quota.availableBytes)
            val publishedQuota = monitor.currentQuotasSnapshot().firstOrNull { it.serviceId == RemoteServiceId.WEBDAV }
            assertNotNull(publishedQuota)
            assertEquals(10L * 1024 * 1024 * 1024, publishedQuota!!.totalBytes)

            val bigPayload = ByteArray(600 * 1024) { i -> ((i * 7 + 19) and 0xFF).toByte() }
            val outcome = ncClient.uploadFromStream(
                targetParentVirtualPath = "/",
                fileName = "chunked_video.mkv",
                totalBytesHint = bigPayload.size.toLong(),
                input = ByteArrayInputStream(bigPayload)
            )
            assertTrue("Expected Nextcloud chunked upload v2 to engage", outcome.wasChunked)
            assertEquals(bigPayload.size.toLong(), outcome.bytesUploaded)
            assertArrayEquals(bigPayload, finalFiles["/chunked_video.mkv"])
        } finally {
            http.stop(0)
            executor.shutdownNow()
            ncRoot.deleteRecursively()
        }
    }
}
