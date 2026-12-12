package com.danielsapps.suite1337.core.remote.streaming

import android.net.TestUriSupport
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.SelfSignedTlsCertificateManager
import com.danielsapps.suite1337.core.explorer.host.protocols.FtpFtpsProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.explorer.host.protocols.WebDavProtocolServer
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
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

class RingBufferedRemoteDataSourceTest {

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
    fun `RemoteStreamUri round-trips underscore mount IDs, spaces, Unicode, and strips non-remote URIs`() {
        val pairs = listOf(
            ExplorerProviderType.SMB to "smb_primary",
            ExplorerProviderType.SFTP to "sftp_primary",
            ExplorerProviderType.FTPS to "ftps_primary",
            ExplorerProviderType.WEBDAV to "webdav_primary"
        )
        val path = "/Anime Movies/4K HDR [2025]/Spirited Away (千と千尋).mkv"

        pairs.forEach { (provider, mountId) ->
            val built = RemoteStreamUri.build(provider, mountId, path)
            val parsed = RemoteStreamUri.parse(built)
            assertNotNull("Failed to parse $built", parsed)
            assertEquals(provider, parsed!!.providerType)
            assertEquals(mountId, parsed.mountId)
            assertEquals(path, parsed.virtualPath)
            assertFalse(built.contains("@"))
        }

        assertNull(RemoteStreamUri.parse("file:///storage/emulated/0/movie.mp4"))
        assertNull(RemoteStreamUri.parse("content://media/external/video/1"))
        assertNull(RemoteStreamUri.parse("https://example.com/stream.mp4"))
    }

    @Test
    fun `SlidingRingBuffer serves EOF tail cache and in-window seeks without reopening upstream`() {
        val totalSize = 1024 * 1024
        val data = ByteArray(totalSize) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val opens = AtomicInteger(0)

        val source = object : RemoteRandomAccessSource {
            override val totalLengthBytes: Long = totalSize.toLong()
            override fun openStreamAt(offsetBytes: Long): InputStream {
                opens.incrementAndGet()
                val off = offsetBytes.toInt().coerceIn(0, totalSize)
                return ByteArrayInputStream(data, off, totalSize - off)
            }
            override fun close() = Unit
        }

        SlidingRingBuffer(
            source = source,
            capacityBytes = 256 * 1024,
            retainBehindBytes = 64 * 1024,
            tailCacheCapacityBytes = 32 * 1024
        ).use { ring ->
            // 1. Container tail probe (MP4 moov / MKV Cues at EOF) hits tail cache independently
            val tailOff = totalSize - 16 * 1024
            val tailDest = ByteArray(16 * 1024)
            val tailRead = readFully(ring, tailOff.toLong(), tailDest)
            assertEquals(16 * 1024, tailRead)
            assertArrayEquals(data.copyOfRange(tailOff, totalSize), tailDest)
            assertEquals(1, ring.tailFetchCountForDiagnostics)
            assertEquals(0, ring.streamOpenCountForDiagnostics) // Main producer stream wasn't opened solely for tail probe
            assertEquals(1, opens.get())

            // Second tail probe serves from RAM tail cache with 0 extra tail fetches
            val tailSlice = ByteArray(4096)
            val tailRead2 = readFully(ring, (totalSize - 8192).toLong(), tailSlice)
            assertEquals(4096, tailRead2)
            assertArrayEquals(data.copyOfRange(totalSize - 8192, totalSize - 4096), tailSlice)
            assertEquals(1, ring.tailFetchCountForDiagnostics)
            assertEquals(0, ring.streamOpenCountForDiagnostics)

            // 2. Sequential read from offset 0 opens 1 upstream stream
            val firstBlock = ByteArray(128 * 1024)
            assertEquals(128 * 1024, readFully(ring, 0L, firstBlock))
            assertArrayEquals(data.copyOfRange(0, 128 * 1024), firstBlock)
            val opensAfterSeq = opens.get()
            assertEquals(1, ring.streamOpenCountForDiagnostics)
            assertEquals(2, opensAfterSeq)

            // 3. Backward seek inside retainBehindBytes (128 KiB -> 96 KiB) serves from circular buffer without reopening
            val backSlice = ByteArray(16 * 1024)
            assertEquals(16 * 1024, readFully(ring, 96 * 1024L, backSlice))
            assertArrayEquals(data.copyOfRange(96 * 1024, 112 * 1024), backSlice)
            assertEquals(1, ring.streamOpenCountForDiagnostics)
            assertEquals(opensAfterSeq, opens.get())

            // 4. Forward jump beyond window forces clean reopen & exact read
            val jumpOff = 700_000
            val jumpBuf = ByteArray(24_000)
            assertEquals(24_000, readFully(ring, jumpOff.toLong(), jumpBuf))
            assertArrayEquals(data.copyOfRange(jumpOff, jumpOff + 24_000), jumpBuf)
            assertTrue(ring.streamOpenCountForDiagnostics >= 2)
            assertTrue(opens.get() >= 3)
        }
    }

    @Test
    fun `RingBufferedRemoteDataSource seeks and streams media directly over live SMB, SFTP, FTPS, and WebDAV servers`() = runBlocking {
        val totalLen = 512 * 1024
        val mediaBytes = ByteArray(totalLen) { i -> ((i * 37 + 13) and 0xFF).toByte() }

        // Prepare live servers for all 4 protocols
        val smbRoot = tempFolder.newFolder("stream_smb").also { File(it, "movie.mkv").writeBytes(mediaBytes) }
        val sftpRoot = tempFolder.newFolder("stream_sftp").also { File(it, "movie.mkv").writeBytes(mediaBytes) }
        val ftpsRoot = tempFolder.newFolder("stream_ftps").also { File(it, "movie.mkv").writeBytes(mediaBytes) }
        val davRoot = tempFolder.newFolder("stream_dav").also { File(it, "movie.mkv").writeBytes(mediaBytes) }

        val smbServer = Smb2ProtocolServer(
            InetAddress.getByName("127.0.0.1"),
            LanServerConfig(scopedRootPath = smbRoot.absolutePath, smbPort = 0, smbShareName = "StreamShare", readOnly = true, requireAuth = true, username = "u", password = "p", allowLoopbackForTesting = true),
            ScopedHostFileSystem(smbRoot, readOnly = true),
            noOpSink
        ).apply { start() }

        val sshd = SshServer.setUpDefaultServer().apply {
            host = "127.0.0.1"
            port = 0
            keyPairProvider = SimpleGeneratorHostKeyProvider(File(tempFolder.newFolder("stream_sshd_key"), "host.ser").toPath())
            subsystemFactories = listOf(SftpSubsystemFactory())
            fileSystemFactory = VirtualFileSystemFactory(sftpRoot.toPath())
            passwordAuthenticator = PasswordAuthenticator { u, p, _ -> u == "u" && p == "p" }
        }.apply { start() }

        val ftpsTls = SelfSignedTlsCertificateManager.generateInMemory("127.0.0.1")
        val ftpsServer = FtpFtpsProtocolServer(
            InetAddress.getByName("127.0.0.1"),
            LanServerConfig(scopedRootPath = ftpsRoot.absolutePath, ftpPort = 0, requireFtpsTls = true, readOnly = true, requireAuth = true, username = "u", password = "p", allowLoopbackForTesting = true),
            ScopedHostFileSystem(ftpsRoot, readOnly = true),
            ftpsTls.sslContext,
            noOpSink
        ).apply { start() }

        val davServer = WebDavProtocolServer(
            InetAddress.getByName("127.0.0.1"),
            LanServerConfig(scopedRootPath = davRoot.absolutePath, webDavPort = 0, readOnly = true, requireAuth = true, username = "u", password = "p", allowLoopbackForTesting = true),
            ScopedHostFileSystem(davRoot, readOnly = true),
            noOpSink
        ).apply { start() }

        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val policy = ServiceTransferPolicy()
        val resolver = TwoTierEndpointResolver(repo)
        val usageDao = InMemoryServiceUsageDao()
        val monitor = ServiceQuotaMonitor(
            repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
        )
        val coordinator = RemoteStorageCoordinator(
            serverConfigRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = monitor,
            appContext = null,
            installStreamRegistry = false
        )

        try {
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${smbServer.boundPort}/StreamShare",
                    username = "u",
                    password = "p",
                    domainOrShare = "StreamShare"
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SFTP,
                    isEnabled = true,
                    tier1LocalUrl = "sftp://127.0.0.1:${sshd.port}",
                    username = "u",
                    password = "p"
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.FTPS,
                    isEnabled = true,
                    tier1LocalUrl = "ftps://127.0.0.1:${ftpsServer.boundPort}",
                    username = "u",
                    password = "p",
                    pinnedHostFingerprint = ftpsTls.summary.sha256Fingerprint
                )
            )
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.WEBDAV,
                    isEnabled = true,
                    tier1LocalUrl = "http://127.0.0.1:${davServer.boundPort}",
                    username = "u",
                    password = "p"
                )
            )

            val streamUris = listOf(
                RemoteStreamUri.build(ExplorerProviderType.SMB, "smb_primary", "/movie.mkv"),
                RemoteStreamUri.build(ExplorerProviderType.SFTP, "sftp_primary", "/movie.mkv"),
                RemoteStreamUri.build(ExplorerProviderType.FTPS, "ftps_primary", "/movie.mkv"),
                RemoteStreamUri.build(ExplorerProviderType.WEBDAV, "webdav_primary", "/movie.mkv")
            )

            val dataSource = RingBufferedRemoteDataSource(coordinator.streamSessionManager)

            streamUris.forEach { rawUri ->
                val androidUri = TestUriSupport.create(rawUri)

                // 1. Header probe at offset 0
                verifyRangeRead(dataSource, androidUri, mediaBytes, offset = 0L, length = 4096)

                // 2. Container EOF metadata tail probe (Cues / moov)
                verifyRangeRead(dataSource, androidUri, mediaBytes, offset = (totalLen - 8192).toLong(), length = 8192)

                // 3. Mid-stream arbitrary seek read
                verifyRangeRead(dataSource, androidUri, mediaBytes, offset = 222_222L, length = 32_768)
            }
        } finally {
            coordinator.streamSessionManager.evictAll()
            coordinator.smbSessionPool.evictAll()
            coordinator.sftpClient.evictConnections()
            coordinator.ftpsClient.evictConnections()
            smbServer.stop()
            sshd.stop(true)
            ftpsServer.stop()
            davServer.stop()
        }
    }

    private fun verifyRangeRead(
        ds: RingBufferedRemoteDataSource,
        uri: android.net.Uri,
        expectedFullBytes: ByteArray,
        offset: Long,
        length: Int
    ) {
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setPosition(offset)
            .setLength(length.toLong())
            .build()
        val openedLen = ds.open(spec)
        try {
            assertEquals(length.toLong(), openedLen)
            val actual = ByteArray(length)
            var filled = 0
            while (filled < length) {
                val n = ds.read(actual, filled, length - filled)
                if (n == C.RESULT_END_OF_INPUT || n <= 0) break
                filled += n
            }
            assertEquals("Short read from $uri at $offset", length, filled)
            assertArrayEquals(
                "Byte mismatch for $uri at offset $offset",
                expectedFullBytes.copyOfRange(offset.toInt(), offset.toInt() + length),
                actual
            )
        } finally {
            ds.close()
        }
    }

    private fun readFully(ring: SlidingRingBuffer, pos: Long, out: ByteArray): Int {
        var filled = 0
        while (filled < out.size) {
            val n = ring.readAt(pos + filled, out, filled, out.size - filled)
            if (n < 0) break
            filled += n
        }
        return filled
    }
}
