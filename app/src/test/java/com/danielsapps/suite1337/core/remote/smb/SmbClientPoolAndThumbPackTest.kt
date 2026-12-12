package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.security.Security
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbClientPoolAndThumbPackTest {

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
    fun `HybridHardwareAesSecurityProvider uses hardware JCE first with BouncyCastle fallback without mutating global Security`() {
        com.danielsapps.suite1337.core.security.BouncyCastleInitializer.ensureInstalled()
        val beforeProviders = Security.getProviders().map { it.name }
        val provider = HybridHardwareAesSecurityProvider()

        val aesCipher = provider.getCipher("AES/CBC/NoPadding")
        val aesGcm = provider.getAEADBlockCipher("AES/GCM/NoPadding")
        val sha256 = provider.getDigest("SHA-256")
        val hmacSha256 = provider.getMac("HmacSHA256")
        val md4 = provider.getDigest("MD4")
        val hmacT64 = provider.getMac("HMACT64")
        val cmac = provider.getMac("AESCMAC")
        val ccm = provider.getAEADBlockCipher("AES/CCM/NoPadding")
        val kdf = provider.getDerivationFunction("KDF/Counter/HMACSHA256")

        assertNotNull(aesCipher)
        assertNotNull(aesGcm)
        assertNotNull(sha256)
        assertNotNull(hmacSha256)
        assertNotNull(md4)
        assertNotNull(hmacT64)
        assertNotNull(cmac)
        assertNotNull(ccm)
        assertNotNull(kdf)
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            provider.backendForAlgorithm("cipher:AES/CBC/NoPadding")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            provider.backendForAlgorithm("aead:AES/GCM/NoPadding")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            provider.backendForAlgorithm("digest:SHA-256")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            provider.backendForAlgorithm("mac:HmacSHA256")
        )
        assertTrue(provider.jceDispatchCount >= 4)

        // Deterministically simulate Android Conscrypt JCA (no global BC provider for MD4 / AESCMAC / AES-CCM)
        // even when test-only Apache MINA SSHD has registered "BC" in the shared Gradle worker JVM.
        val delegateJce = com.hierynomus.security.jce.JceSecurityProvider()
        val constrainedJce = object : com.hierynomus.security.SecurityProvider {
            override fun getDigest(name: String): com.hierynomus.security.MessageDigest {
                if (name.equals("MD4", ignoreCase = true)) {
                    throw java.security.NoSuchAlgorithmException("MD4")
                }
                return delegateJce.getDigest(name)
            }

            override fun getMac(name: String): com.hierynomus.security.Mac {
                if (name.equals("AESCMAC", ignoreCase = true)) {
                    throw java.security.NoSuchAlgorithmException("AESCMAC")
                }
                return delegateJce.getMac(name)
            }

            override fun getCipher(name: String) = delegateJce.getCipher(name)

            override fun getAEADBlockCipher(name: String): com.hierynomus.security.AEADBlockCipher {
                if (name.equals("AES/CCM/NoPadding", ignoreCase = true)) {
                    throw java.security.NoSuchAlgorithmException("AES/CCM/NoPadding")
                }
                return delegateJce.getAEADBlockCipher(name)
            }

            override fun getDerivationFunction(name: String) = delegateJce.getDerivationFunction(name)
        }

        val simulatedProvider = HybridHardwareAesSecurityProvider(jceProvider = constrainedJce)
        assertNotNull(simulatedProvider.getCipher("AES/CBC/NoPadding"))
        val fallbackMd4 = simulatedProvider.getDigest("MD4")
        assertNotNull(simulatedProvider.getMac("AESCMAC"))
        assertNotNull(simulatedProvider.getAEADBlockCipher("AES/CCM/NoPadding"))

        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.HARDWARE_JCE,
            simulatedProvider.backendForAlgorithm("cipher:AES/CBC/NoPadding")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            simulatedProvider.backendForAlgorithm("digest:MD4")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            simulatedProvider.backendForAlgorithm("mac:AESCMAC")
        )
        assertEquals(
            HybridHardwareAesSecurityProvider.CryptoBackend.BOUNCY_CASTLE,
            simulatedProvider.backendForAlgorithm("aead:AES/CCM/NoPadding")
        )
        assertEquals(1L, simulatedProvider.jceDispatchCount)
        assertEquals(3L, simulatedProvider.bouncyCastleFallbackCount)

        // Cached fallback fast-path increments bouncyCastleFallbackCount directly
        assertNotNull(simulatedProvider.getMac("AESCMAC"))
        assertEquals(4L, simulatedProvider.bouncyCastleFallbackCount)

        fallbackMd4.update(ByteArray(0))
        val emptyMd4Hex = fallbackMd4.digest().joinToString("") { "%02x".format(it) }
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", emptyMd4Hex)

        val afterProviders = Security.getProviders().map { it.name }
        assertEquals(beforeProviders, afterProviders)
    }

    @Test
    fun `SmbStorageClient reuses pooled sessions, performs CRUD and offset streaming, and updates quota`() = runBlocking {
        val root = tempFolder.newFolder("smb_rw")
        File(root, "Movies").mkdirs()
        val moviePayload = ByteArray(256 * 1024) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        File(root, "Movies/sample.bin").writeBytes(moviePayload)

        val serverConfig = LanServerConfig(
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
            config = serverConfig,
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/Suite1337",
                    username = "suite1337",
                    password = "smbPassword99",
                    domainOrShare = "Suite1337"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                configRepository = repo,
                hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
                endpointResolver = resolver,
                transferPolicy = policy,
                usageDao = usageDao,
                fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao)
            )
            val packCache = SmbThumbnailPackCache(
                cacheDir = tempFolder.newFolder("smb_cache"),
                configDir = tempFolder.newFolder("smb_cfg")
            )
            val client = SmbStorageClient(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = monitor,
                thumbPackCache = packCache
            )
            val fs = SmbExplorerFileSystem(client)
            val sync = SmbSyncStorageProvider(client)

            try {
                // 2-tier probe resolves LAN Tier 1
                val snap = resolver.resolve(RemoteServiceId.SMB)
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap.state)

                // List & stat
                val entries = fs.listDirectory("/Movies")
                assertEquals(1, entries.size)
                assertEquals("sample.bin", entries[0].name)
                assertEquals("smb://smb_primary/Movies/sample.bin", entries[0].uriString)
                assertEquals(1, client.sessionPool.activePoolCount())

                // Offset seek streaming rides SmbSessionLane.TRANSFER, isolated from INTERACTIVE listing
                val seekOffset = 98_765
                val slice = client.openInputStream("/Movies/sample.bin", offsetBytes = seekOffset.toLong()).use { it.readBytes() }
                assertArrayEquals(moviePayload.copyOfRange(seekOffset, moviePayload.size), slice)
                assertEquals(2, client.sessionPool.activePoolCount())

                // Create folder, atomic upload, rename, Sync listing, download, delete
                fs.createDirectory("/", "Uploads")
                val uploadBytes = "Hello SMB Sync Provider!".encodeToByteArray()
                val uploadRes = sync.uploadStream(
                    metadata = SyncUploadMetadata(targetParentPathOrId = "/Uploads", fileName = "note.txt", totalBytes = uploadBytes.size.toLong()),
                    input = ByteArrayInputStream(uploadBytes)
                )
                assertEquals("/Uploads/note.txt", uploadRes.item.path)

                val renamed = fs.rename("/Uploads/note.txt", "note_renamed.txt")
                assertEquals("/Uploads/note_renamed.txt", renamed.path)

                val page = sync.listChangesOrChildren(SyncListingRequest(parentPathOrId = "/Uploads"))
                assertEquals(listOf("note_renamed.txt"), page.items.map { it.name })

                val dlOut = ByteArrayOutputStream()
                sync.downloadStream("/Uploads/note_renamed.txt", dlOut)
                assertArrayEquals(uploadBytes, dlOut.toByteArray())

                // Quota published to ServiceQuotaMonitor
                val quota = fs.getStorageQuota()
                assertNotNull(quota)
                assertTrue(quota!!.totalBytes > 0L)
                val published = monitor.currentQuotasSnapshot().firstOrNull { it.serviceId == RemoteServiceId.SMB }
                assertNotNull(published)
                assertEquals(quota.totalBytes, published!!.totalBytes)

                assertTrue(fs.delete("/Uploads", recursive = true))
                assertNull(fs.stat("/Uploads/note_renamed.txt"))
                assertEquals(2, client.sessionPool.activePoolCount())
            } finally {
                client.sessionPool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `thumb pack codec validates CRC, coalesces 20 concurrent folder reads into 1 SMB read, and falls back locally on read-only share`() = runBlocking {
        // 1. Binary codec + CRC32 + mtime tolerance
        val cache = SmbThumbnailPackCache(
            cacheDir = tempFolder.newFolder("pack_cache"),
            configDir = tempFolder.newFolder("pack_cfg")
        )
        val thumbPayload = ByteArray(1024) { i -> (i and 0xFF).toByte() }
        val originalPack = SmbThumbnailPackCache.ParsedPack(
            generatedAtMs = 1_700_000_000_000L,
            entries = mapOf(
                "photo1.jpg" to SmbThumbnailPackCache.ThumbEntry(
                    fileName = "photo1.jpg",
                    sourceSizeBytes = 12_345L,
                    sourceLastModifiedMs = 1_700_000_000_000L,
                    width = 128,
                    height = 96,
                    format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                    encodedBytes = thumbPayload
                )
            )
        )
        val encoded = SmbThumbnailPackCache.encodePack(originalPack)
        val decoded = SmbThumbnailPackCache.decodePack(encoded)
        assertEquals(1, decoded.entries.size)
        assertArrayEquals(thumbPayload, decoded.entries["photo1.jpg"]?.encodedBytes)

        // Corrupt last payload byte -> CRC mismatch drops entry cleanly
        val corrupted = encoded.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x55).toByte() }
        val decodedCorrupt = SmbThumbnailPackCache.decodePack(corrupted)
        assertTrue(decodedCorrupt.entries.isEmpty())

        // 2. Single sequential read coalescing on live SMB share
        val rwRoot = tempFolder.newFolder("smb_pack_rw")
        val galleryDir = File(rwRoot, "Gallery").apply { mkdirs() }
        val packEntries = (1..20).associate { idx ->
            val name = "img_$idx.jpg"
            name to SmbThumbnailPackCache.ThumbEntry(
                fileName = name,
                sourceSizeBytes = 10_000L + idx,
                sourceLastModifiedMs = 1_700_000_000_000L,
                width = 64,
                height = 64,
                format = SmbThumbnailPackCache.ThumbFormat.JPEG,
                encodedBytes = "thumb-$idx".encodeToByteArray()
            )
        }
        File(galleryDir, SmbThumbnailPackCache.PACK_FILE_NAME).writeBytes(
            SmbThumbnailPackCache.encodePack(SmbThumbnailPackCache.ParsedPack(1_700_000_000_000L, packEntries))
        )

        val rwServer = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = rwRoot.absolutePath,
                smbPort = 0,
                smbShareName = "Media",
                readOnly = false,
                requireAuth = true,
                username = "u",
                password = "p",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(rwRoot, readOnly = false),
            events = noOpSink
        )
        rwServer.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${rwServer.boundPort}/Media",
                    username = "u",
                    password = "p",
                    domainOrShare = "Media"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val client = SmbStorageClient(repo, resolver, policy, monitor, thumbPackCache = cache)
            try {
                assertTrue(client.isFolderThumbPackEnabled("/Gallery"))
                client.setFolderThumbPackEnabled("/Gallery", false)
                assertFalse(client.isFolderThumbPackEnabled("/Gallery"))
                client.setFolderThumbPackEnabled("/Gallery", true)
                assertTrue(client.isFolderThumbPackEnabled("/Gallery"))

                val smbReadCount = AtomicInteger(0)
                val results = (1..20).map { idx ->
                    async {
                        cache.lookupThumbnail(
                            mountId = client.mountId,
                            folderPath = "/Gallery",
                            fileName = "img_$idx.jpg",
                            expectedSizeBytes = 10_000L + idx,
                            expectedLastModifiedMs = 1_700_000_001_500L, // within ±2000ms SMB tolerance
                            shareReader = { packPath ->
                                smbReadCount.incrementAndGet()
                                client.readSmallShareFile(packPath)
                            }
                        )
                    }
                }.awaitAll()

                assertEquals(1, smbReadCount.get())
                results.forEachIndexed { idx, res ->
                    assertNotNull(res)
                    assertEquals("thumb-${idx + 1}", res!!.entry.encodedBytes.decodeToString())
                }
            } finally {
                client.sessionPool.evictAll()
            }
        } finally {
            rwServer.stop()
        }

        // 3. Read-only share automatically falls back to local disk cache
        val roRoot = tempFolder.newFolder("smb_pack_ro")
        File(roRoot, "Photos").mkdirs()
        val roServer = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = roRoot.absolutePath,
                smbPort = 0,
                smbShareName = "ROShare",
                readOnly = true,
                requireAuth = true,
                username = "u",
                password = "p",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(roRoot, readOnly = true),
            events = noOpSink
        )
        roServer.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${roServer.boundPort}/ROShare",
                    username = "u",
                    password = "p",
                    domainOrShare = "ROShare",
                    smbThumbPackEnabled = true,
                    smbWriteThumbPackToShare = true
                )
            )
            val roCache = SmbThumbnailPackCache(
                cacheDir = tempFolder.newFolder("ro_cache"),
                configDir = tempFolder.newFolder("ro_cfg")
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val roClient = SmbStorageClient(repo, resolver, policy, monitor, thumbPackCache = roCache)
            try {
                val entry = SmbThumbnailPackCache.ThumbEntry(
                    fileName = "ro_pic.jpg",
                    sourceSizeBytes = 555L,
                    sourceLastModifiedMs = 1_700_000_000_000L,
                    width = 32,
                    height = 32,
                    format = SmbThumbnailPackCache.ThumbFormat.PNG,
                    encodedBytes = "ro-thumb-bytes".encodeToByteArray()
                )
                val persistedTo = roClient.persistThumbnailPackEntries("/Photos", listOf(entry))
                assertEquals(SmbThumbnailPackCache.PackSource.LOCAL_FALLBACK, persistedTo)
                assertFalse(File(roRoot, "Photos/${SmbThumbnailPackCache.PACK_FILE_NAME}").exists())

                // Drop in-memory LRU and confirm local fallback pack on disk serves the thumbnail
                roCache.invalidateFolder(roClient.mountId, "/Photos")
                val hit = roClient.lookupCachedThumbnail("/Photos", "ro_pic.jpg", 555L, 1_700_000_000_000L)
                assertNotNull(hit)
                assertEquals(SmbThumbnailPackCache.PackSource.LOCAL_FALLBACK, hit!!.source)
                assertEquals("ro-thumb-bytes", hit.entry.encodedBytes.decodeToString())
            } finally {
                roClient.sessionPool.evictAll()
            }
        } finally {
            roServer.stop()
        }
    }
}
