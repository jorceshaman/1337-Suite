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
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.ui.explorer.ExplorerViewModel
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbFastBrowsingAndThumbCancellationTest {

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
    fun `warmSessionSubfolderTraversal performs zero probes zero DNS zero connectShare zero stat and 1MiB buffers`() = runBlocking {
        // 1. Verify numeric IPv4/IPv6 fast-path and 1 MiB SMB3 buffer config
        SmbNetBiosHostResolver.resetLookupCountersForTest()
        val parsedV4 = SmbNetBiosHostResolver.parseNumericInetAddressOrNull("192.168.47.182")
        assertNotNull(parsedV4)
        assertEquals("192.168.47.182", parsedV4!!.hostAddress)
        assertEquals("192.168.47.182", parsedV4.hostName) // 2-arg getByAddress skips PTR reverse-DNS
        assertEquals("192.168.47.182", SmbNetBiosHostResolver.resolveConnectHost("192.168.47.182"))
        val parsedV6 = SmbNetBiosHostResolver.parseNumericInetAddressOrNull("[::1]")
        assertNotNull(parsedV6)
        assertEquals(0, SmbNetBiosHostResolver.dnsLookupCount.get())
        assertEquals(0, SmbNetBiosHostResolver.netBiosLookupCount.get())

        val smbConfig = SmbClientConfigFactory.buildSmbConfig(
            securityProvider = HybridHardwareAesSecurityProvider(),
            isLocalTier = true
        )
        assertEquals(1024 * 1024, SmbClientConfigFactory.SMB_BUFFER_SIZE_BYTES)
        assertEquals(1024 * 1024, smbConfig.readBufferSize)
        assertEquals(1024 * 1024, smbConfig.writeBufferSize)
        assertEquals(262_144, smbConfig.transactBufferSize)
        assertEquals(0, smbConfig.soTimeout)

        // 2. Spin up loopback SMB2/3 server with 3 folder levels and 200 items in Level3
        val root = tempFolder.newFolder("smb_fast_root")
        val level1 = File(root, "Level1").apply { mkdirs() }
        val level2 = File(level1, "Level2").apply { mkdirs() }
        val level3 = File(level2, "Level3").apply { mkdirs() }
        repeat(200) { idx ->
            File(level3, "item_${idx.toString().padStart(3, '0')}.bin").writeBytes(byteArrayOf(idx.toByte()))
        }

        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = root.absolutePath,
                smbPort = 0,
                smbShareName = "Media",
                readOnly = false,
                requireAuth = true,
                username = "mediauser",
                password = "secret",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(root, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val clockNow = AtomicLong(1_000_000L)
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    displayLabel = "KESTREL04",
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/Media",
                    username = "mediauser",
                    password = "secret",
                    domainOrShare = "Media"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo, clockMs = { clockNow.get() })
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val pool = SmbSessionPool(clockMs = { clockNow.get() })
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            val fs = SmbExplorerFileSystem(client, displayName = "KESTREL04")
            try {
                // Warm session once at root
                val rootEntries = fs.listDirectory("/", includeHidden = true)
                assertEquals(1, rootEntries.size)
                assertEquals("Level1", rootEntries.first().name)
                // Warm quota once too (verifying 60s TTL throttling)
                val q1 = client.getStorageQuota()
                assertNotNull(q1)
                val q2 = client.getStorageQuota()
                assertEquals(q1, q2)

                // Reset all counters and traverse 3 nested subfolder levels (200 items in Level3)
                resolver.resetProbeCounterForTest()
                SmbNetBiosHostResolver.resetLookupCountersForTest()
                pool.resetConnectShareCountForTest()
                client.resetDiagnosticCountersForTest()
                server.resetMetrics()

                val snap1 = ExplorerViewModel.loadDirectorySnapshot(fs, "/Level1", includeHidden = true, smbClient = null)
                val snap2 = ExplorerViewModel.loadDirectorySnapshot(fs, "/Level1/Level2", includeHidden = true, smbClient = null)
                val snap3 = ExplorerViewModel.loadDirectorySnapshot(fs, "/Level1/Level2/Level3", includeHidden = true, smbClient = null)

                assertEquals(1, snap1.rawNodes.size)
                assertEquals(1, snap2.rawNodes.size)
                assertEquals(200, snap3.rawNodes.size)

                // Zero pre-flight TCP probes, zero DNS/NetBIOS lookups, zero extra connectShare calls, zero stat() calls!
                assertEquals(0, resolver.probeInvocationCount.get())
                assertEquals(0, SmbNetBiosHostResolver.dnsLookupCount.get())
                assertEquals(0, SmbNetBiosHostResolver.netBiosLookupCount.get())
                assertEquals(0, pool.connectShareCallCount.get())
                assertEquals(0, client.statCallCount.get())
                assertEquals(0, server.queryFileInfoCalls.get())
                assertEquals(0, client.thumbOpenFileCallCount.get())

                // Verify 32-folder LRU cache serves parent rows synchronously in 0 ms on ↑ and evicts oldest past 32
                val lru = com.danielsapps.suite1337.ui.explorer.ExplorerDirectoryLruCache()
                lru.put(client.mountId, "/Level1", true, com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries(snap1.rawNodes, snap1.hasNomediaSentinel, null, 1L))
                lru.put(client.mountId, "/Level1/Level2", true, com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries(snap2.rawNodes, snap2.hasNomediaSentinel, null, 2L))
                lru.put(client.mountId, "/Level1/Level2/Level3", true, com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries(snap3.rawNodes, snap3.hasNomediaSentinel, null, 3L))
                val rpcBeforeUp = client.listDirectoryCallCount.get()
                assertEquals(snap2.rawNodes, lru.get(client.mountId, "/Level1/Level2", true)?.rawNodes)
                assertEquals(snap1.rawNodes, lru.get(client.mountId, "/Level1", true)?.rawNodes)
                assertEquals(rpcBeforeUp, client.listDirectoryCallCount.get())
                repeat(40) { i ->
                    lru.put(client.mountId, "/CapTest/$i", true, com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries(emptyList(), false, null, i.toLong()))
                }
                assertEquals(32, lru.size())
                assertEquals(null, lru.get(client.mountId, "/CapTest/0", true))
                assertNotNull(lru.get(client.mountId, "/CapTest/39", true))

                // After TTL expires (> 60s), invalidation/refresh probes again
                assertEquals(60_000L, TwoTierEndpointResolver.RESOLVED_ENDPOINT_TTL_MS)
                clockNow.addAndGet(TwoTierEndpointResolver.RESOLVED_ENDPOINT_TTL_MS + 1L)
                resolver.invalidateServer(client.mountId)
                assertNotNull(client.resolveSpecAndTier())
                assertTrue(resolver.probeInvocationCount.get() >= 1)
                assertEquals(32, ExplorerViewModel.MAX_DIRECTORY_LRU_ENTRIES)
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `listStrictlyBeforeThumbnails settleDelaySkipsRapidHops and midBatchCancelPreservesPackAndClosesHandles`() = runBlocking {
        val root = tempFolder.newFolder("smb_thumb_root")
        val folderA = File(root, "FolderA").apply { mkdirs() }
        val folderB = File(root, "FolderB").apply { mkdirs() }
        val folderC = File(root, "FolderC").apply { mkdirs() }
        val folderD = File(root, "FolderD").apply { mkdirs() }

        val jpegPayload = ByteArray(1_536 * 1024) { i -> ((i * 7 + 13) and 0xFF).toByte() }
        File(folderA, "a1.jpg").writeBytes(jpegPayload.copyOf(256 * 1024))
        File(folderB, "b1.jpg").writeBytes(jpegPayload.copyOf(256 * 1024))
        repeat(6) { idx ->
            File(folderC, "img_$idx.jpg").writeBytes(jpegPayload)
        }
        File(folderD, "doc.txt").writeText("hello folder D")

        // Pre-populate FolderC/.1337thumbs.pack with an intact existing entry
        val existingThumbBytes = "existing-webp-bytes-123".encodeToByteArray()
        val existingPackBytes = SmbThumbnailPackCache.encodePack(
            SmbThumbnailPackCache.ParsedPack(
                generatedAtMs = 1_700_000_000_000L,
                entries = mapOf(
                    "existing.jpg" to SmbThumbnailPackCache.ThumbEntry(
                        fileName = "existing.jpg",
                        sourceSizeBytes = 4096L,
                        sourceLastModifiedMs = 1_700_000_000_000L,
                        width = 256,
                        height = 256,
                        format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                        encodedBytes = existingThumbBytes
                    )
                )
            )
        )
        val existingPackFile = File(folderC, SmbThumbnailPackCache.PACK_FILE_NAME).apply {
            writeBytes(existingPackBytes)
        }

        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = root.absolutePath,
                smbPort = 0,
                smbShareName = "Photos",
                readOnly = false,
                requireAuth = true,
                username = "mediauser",
                password = "secret",
                allowLoopbackForTesting = true
            ),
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
                    displayLabel = "KESTREL04",
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/Photos",
                    username = "mediauser",
                    password = "secret",
                    domainOrShare = "Photos"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val pool = SmbSessionPool()
            val localThumbCacheDir = tempFolder.newFolder("smb_thumb_cache")
            val events = CopyOnWriteArrayList<String>()
            val firstEncoded = CompletableDeferred<Unit>()
            val secondStarted = AtomicBoolean(false)

            val thumbManager = SmbThumbnailPackManager(
                localThumbCacheDir = localThumbCacheDir,
                encoder = ThumbnailWebpEncoder { _, name, size, mtime, _ ->
                    if (name != "img_0.jpg") {
                        secondStarted.set(true)
                        Thread.sleep(150L)
                    }
                    SmbThumbnailPackCache.ThumbEntry(
                        fileName = name,
                        sourceSizeBytes = size,
                        sourceLastModifiedMs = mtime,
                        width = 256,
                        height = 256,
                        format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                        encodedBytes = "webp:$name".encodeToByteArray()
                    )
                },
                maxConcurrentJobs = 2,
                chunkSizeBytes = 256 * 1024
            )
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            client.testEventListener = { evt, path -> events.add("$evt:$path") }
            val fs = SmbExplorerFileSystem(client, displayName = "KESTREL04")
            try {
                // Phase 1: listDirectory() emits all rows BEFORE any .1337thumbs.pack or thumb openFile
                val snapA = ExplorerViewModel.loadDirectorySnapshot(fs, "/FolderA", true)
                assertEquals(1, snapA.rawNodes.size)
                assertEquals(0, client.thumbOpenFileCallCount.get())
                assertTrue(events.none { it.startsWith("thumbOpenFile:") })

                // Rapid < 120 ms hops: FolderA -> FolderB -> FolderC with 35 ms dwell in A and B
                var activeThumbJob: Job? = null
                val tabId = "tab1"

                suspend fun navigateTwoPhase(folder: String) {
                    val epoch = thumbManager.cancelAndAdvanceEpoch(tabId, client.mountId, folder)
                    activeThumbJob?.cancel()
                    val snap = ExplorerViewModel.loadDirectorySnapshot(fs, folder, true)
                    // At list emission, zero thumbnail opens for this folder!
                    assertEquals(0, events.count { it == "thumbOpenFile:$folder/.1337thumbs.pack" })
                    activeThumbJob = launch(Dispatchers.IO) {
                        delay(ExplorerViewModel.THUMBNAIL_SETTLE_DELAY_MS)
                        thumbManager.warmFolderThumbnails(
                            requestEpoch = epoch,
                            mountId = client.mountId,
                            folderPath = folder,
                            nodes = snap.rawNodes,
                            mode = ExplorerRemoteThumbMode.SHARED_PACK,
                            visibleRange = 0..15,
                            smbClient = client,
                            onThumbCached = { node ->
                                if (folder == "/FolderC" && node.name == "img_0.jpg") {
                                    firstEncoded.complete(Unit)
                                }
                            }
                        )
                    }
                }

                navigateTwoPhase("/FolderA")
                delay(35L)
                navigateTwoPhase("/FolderB")
                delay(35L)
                navigateTwoPhase("/FolderC")

                // Wait until FolderC has generated img_0.jpg and is working on subsequent items
                firstEncoded.await()
                assertEquals(0, events.count { it.contains("/FolderA/") && it.startsWith("thumbOpenFile:") })
                assertEquals(0, events.count { it.contains("/FolderB/") && it.startsWith("thumbOpenFile:") })

                // Now hop to FolderD mid-batch: must cancel immediately, close SMB handles, leave existing pack intact
                val cancelEpoch = thumbManager.cancelAndAdvanceEpoch(tabId, client.mountId, "/FolderD")
                val jobToCancel = activeThumbJob
                jobToCancel?.cancel()
                val folderDSnap = ExplorerViewModel.loadDirectorySnapshot(fs, "/FolderD", true)
                assertEquals(1, folderDSnap.rawNodes.size)
                assertEquals("doc.txt", folderDSnap.rawNodes.first().name)
                jobToCancel?.join()

                assertEquals(0, client.openThumbHandleCount.get())
                assertTrue(client.closedThumbHandleCount.get() >= 1)
                assertFalse(File(folderC, "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp").exists())
                val decodedAfter = SmbThumbnailPackCache.decodePack(existingPackFile.readBytes())
                assertArrayEquals(existingThumbBytes, decodedAfter.entries["existing.jpg"]?.encodedBytes)

                // Incremental WebP cache retained already-completed img_0.jpg
                val cachedFiles = localThumbCacheDir.listFiles()?.filter { it.extension == "webp" }.orEmpty()
                assertTrue("Expected at least 1 incrementally cached WebP thumb", cachedFiles.isNotEmpty())

                // Also verify atomic .1337thumbs.pack.tmp cleanup when writeThumbPackAtomic is cancelled mid-write
                val tempWriteStarted = CompletableDeferred<Unit>()
                val checkCount = AtomicInteger(0)
                val atomicWriteJob = launch(Dispatchers.IO) {
                    client.writeThumbPackAtomic(
                        folderVirtualPath = "/FolderC",
                        packBytes = ByteArray(1_024 * 1024) { 0x42 },
                        onBeforeCommitCheck = {
                            val n = checkCount.incrementAndGet()
                            if (n == 1) tempWriteStarted.complete(Unit)
                            if (n >= 2) throw CancellationException("Simulated mid-write cancel")
                        }
                    )
                }
                tempWriteStarted.await()
                atomicWriteJob.join()
                assertFalse(File(folderC, "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp").exists())
                val decodedStillIntact = SmbThumbnailPackCache.decodePack(existingPackFile.readBytes())
                assertArrayEquals(existingThumbBytes, decodedStillIntact.entries["existing.jpg"]?.encodedBytes)
                assertTrue(cancelEpoch > 0L)
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }
}
