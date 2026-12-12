package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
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
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import java.io.File
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbThumbnailFolderSchedulerTest {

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
    fun `dualLane 6 photo plus 2 video never headOfLineBlocks photos behind slow videos and sweeps whole folder`() = runBlocking {
        val localCache = tempFolder.newFolder("dual_lane_cache")
        val nodes = buildList {
            // Indices 0..7: 8 slow videos
            repeat(8) { idx ->
                val name = "clip_${idx.toString().padStart(2, '0')}.mp4"
                add(
                    ExplorerNode(
                        mountId = "smb_test",
                        providerType = ExplorerProviderType.SMB,
                        path = "/Mixed/$name",
                        name = name,
                        kind = ExplorerNodeKind.FILE,
                        sizeBytes = 8L * 1024L * 1024L,
                        lastModifiedMs = 1_700_000_000_000L,
                        mimeType = "video/mp4",
                        extension = "mp4",
                        uriString = "smb://smb_test/Mixed/$name",
                        isHidden = false
                    )
                )
            }
            // Indices 8..27: 20 photos (8..15 visible, 16..27 off-screen Tier 2)
            repeat(20) { i ->
                val idx = 8 + i
                val name = "photo_${idx.toString().padStart(2, '0')}.jpg"
                add(
                    ExplorerNode(
                        mountId = "smb_test",
                        providerType = ExplorerProviderType.SMB,
                        path = "/Mixed/$name",
                        name = name,
                        kind = ExplorerNodeKind.FILE,
                        sizeBytes = 2L * 1024L * 1024L,
                        lastModifiedMs = 1_700_000_000_000L,
                        mimeType = "image/jpeg",
                        extension = "jpg",
                        uriString = "smb://smb_test/Mixed/$name",
                        isHidden = false
                    )
                )
            }
        }

        val twoVideosLatched = CompletableDeferred<Unit>()
        val releaseVideosLatch = CompletableDeferred<Unit>()
        val sixPhotosBarrier = CountDownLatch(6)
        val releaseFirstSixPhotos = CompletableDeferred<Unit>()
        val allPhotosDone = CompletableDeferred<Unit>()

        val inFlightVideos = AtomicInteger(0)
        val inFlightPhotos = AtomicInteger(0)
        val completedPhotos = CopyOnWriteArrayList<String>()
        val completedVideos = CopyOnWriteArrayList<String>()
        val packCommitCounts = CopyOnWriteArrayList<Int>()
        val packWriteInFlight = AtomicInteger(0)
        val maxPackWriteInFlight = AtomicInteger(0)

        val manager = SmbThumbnailPackManager(
            localThumbCacheDir = localCache,
            encoder = ThumbnailWebpEncoder { _, name, size, mtime, _ ->
                ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "p:$name".encodeToByteArray())
            },
            videoExtractor = VideoThumbnailWebpExtractor { _, name, size, mtime, _, checkActive ->
                checkActive()
                ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "v:$name".encodeToByteArray())
            }
        )
        assertEquals(6, manager.photoThumbPermits)
        assertEquals(2, manager.videoThumbPermits)

        val adapter = object : FolderThumbIoAdapter {
            override suspend fun readPackBytes(
                folderPath: String,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit
            ): ByteArray? = null

            override suspend fun readPhotoOrPreview(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit
            ): PhotoProbeResult {
                onBeforeOpen()
                val cur = inFlightPhotos.incrementAndGet()
                try {
                    if (sixPhotosBarrier.count > 0L) {
                        sixPhotosBarrier.countDown()
                        assertTrue(sixPhotosBarrier.await(5, TimeUnit.SECONDS))
                        releaseFirstSixPhotos.complete(Unit)
                    }
                    releaseFirstSixPhotos.await()
                    assertTrue("Photo lane exceeded 6: $cur", cur <= 6)
                    delay(10L)
                    onChunkCheck()
                    return PhotoProbeResult.RawSourceBytes(ByteArray(128))
                } finally {
                    inFlightPhotos.decrementAndGet()
                }
            }

            override suspend fun <T> withVideoSeekableSource(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit,
                checkActive: () -> Unit,
                block: suspend (SeekableThumbSource) -> T
            ): T {
                onBeforeOpen()
                val cur = inFlightVideos.incrementAndGet()
                try {
                    if (cur == 2 && !twoVideosLatched.isCompleted) {
                        twoVideosLatched.complete(Unit)
                    }
                    assertTrue("Video lane exceeded 2: $cur", cur <= 2)
                    releaseVideosLatch.await()
                    onChunkCheck()
                    checkActive()
                    val src = object : SeekableThumbSource {
                        override val sizeBytes: Long = 1024L
                        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = -1
                        override fun close() = Unit
                    }
                    return block(src)
                } finally {
                    inFlightVideos.decrementAndGet()
                }
            }

            override suspend fun writePackAtomic(
                folderPath: String,
                packBytes: ByteArray,
                onBeforeCommitCheck: suspend () -> Unit,
                onAccessDenied: () -> Unit
            ): Boolean {
                val active = packWriteInFlight.incrementAndGet()
                maxPackWriteInFlight.accumulateAndGet(active) { a, b -> maxOf(a, b) }
                try {
                    onBeforeCommitCheck()
                    delay(15L)
                    val decoded = SmbThumbnailPackCache.decodePack(packBytes)
                    packCommitCounts.add(decoded.entries.size)
                    return true
                } finally {
                    packWriteInFlight.decrementAndGet()
                }
            }
        }

        val epoch = manager.cancelAndAdvanceEpoch("tab1", "smb_test", "/Mixed")
        val sweepJob = launch(Dispatchers.IO) {
            manager.warmFolderThumbnails(
                requestEpoch = epoch,
                mountId = "smb_test",
                folderPath = "/Mixed",
                nodes = nodes,
                mode = ExplorerRemoteThumbMode.SHARED_PACK,
                visibleRange = 0..15,
                smbClient = null,
                tabId = "tab1",
                ioAdapter = adapter,
                onThumbCached = { node ->
                    if (node.isVideo) {
                        completedVideos.add(node.name)
                    } else {
                        completedPhotos.add(node.name)
                        if (completedPhotos.size == 20) allPhotosDone.complete(Unit)
                    }
                }
            )
        }

        withTimeout(10_000L) {
            // 2 videos block on the latch while all 6 photo workers run concurrently and drain all 20 photos!
            twoVideosLatched.await()
            allPhotosDone.await()
        }
        assertEquals(2, manager.maxActiveVideoConcurrency.get())
        assertEquals(6, manager.maxActivePhotoConcurrency.get())
        assertEquals(8, manager.maxActiveConcurrency.get())
        assertEquals(20, completedPhotos.size)
        assertEquals(0, completedVideos.size)
        assertTrue(releaseVideosLatch.isCompleted.not())
        nodes.drop(8).forEach { photo ->
            assertNotNull("Expected cached photo ${photo.name}", manager.getValidLocalThumbFile("smb_test", photo.path, photo.sizeBytes, photo.lastModifiedMs))
        }

        // Release slow video latch and verify all remaining videos drain across the whole folder with zero scroll events.
        releaseVideosLatch.complete(Unit)
        withTimeout(10_000L) { sweepJob.join() }

        assertEquals(8, completedVideos.size)
        assertTrue("Video lane exceeded 2", manager.maxActiveVideoConcurrency.get() <= 2)
        assertTrue("Photo lane exceeded 6", manager.maxActivePhotoConcurrency.get() <= 6)
        assertEquals(1, maxPackWriteInFlight.get())
        assertTrue("Expected periodic 25-item checkpoint + final drain commit, got $packCommitCounts", packCommitCounts.size >= 2)
        assertEquals(28, packCommitCounts.last())
        nodes.forEach { n ->
            assertNotNull(manager.getValidLocalThumbFile("smb_test", n.path, n.sizeBytes, n.lastModifiedMs))
        }
    }

    @Test
    fun `dynamicViewportReRanking singleFlightCoalescing and folderChangeHardAbort on live Smb2 server`() = runBlocking {
        val root = tempFolder.newFolder("smb_rerank_root")
        val albumDir = File(root, "Album").apply { mkdirs() }
        val payload = ByteArray(768 * 1024) { i -> ((i * 11 + 5) and 0xFF).toByte() }
        repeat(90) { idx ->
            File(albumDir, "img_${idx.toString().padStart(3, '0')}.jpg").writeBytes(payload)
        }
        val keptBytes = "kept-webp-entry".encodeToByteArray()
        val packFile = File(albumDir, SmbThumbnailPackCache.PACK_FILE_NAME).apply {
            writeBytes(
                SmbThumbnailPackCache.encodePack(
                    SmbThumbnailPackCache.ParsedPack(
                        generatedAtMs = 1_700_000_000_000L,
                        entries = mapOf(
                            "kept.jpg" to ThumbEntry("kept.jpg", 1024L, 1_700_000_000_000L, 256, 256, ThumbFormat.WEBP, keptBytes)
                        )
                    )
                )
            )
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
                    displayLabel = "NAS",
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
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            val openCounts = ConcurrentHashMap<String, AtomicInteger>()
            client.testEventListener = { evt, path ->
                if (evt == "thumbOpenFile") {
                    openCounts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                }
            }
            val fs = SmbExplorerFileSystem(client, displayName = "NAS")
            val localCache = tempFolder.newFolder("rerank_cache")

            val firstSixEntered = CountDownLatch(6)
            val releaseFirstSix = CompletableDeferred<Unit>()
            val eighteenDone = CompletableDeferred<Unit>()
            val completionIndices = CopyOnWriteArrayList<Int>()
            val encodeCount = AtomicInteger(0)

            val manager = SmbThumbnailPackManager(
                localThumbCacheDir = localCache,
                encoder = ThumbnailWebpEncoder { _, name, size, mtime, _ ->
                    val n = encodeCount.incrementAndGet()
                    if (n <= 6) {
                        firstSixEntered.countDown()
                        runBlocking { releaseFirstSix.await() }
                    } else if (n > 20) {
                        Thread.sleep(60L)
                    }
                    ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "w:$name".encodeToByteArray())
                }
            )
            try {
                val nodes = fs.listDirectory("/Album", includeHidden = false).sortedBy { it.name }
                assertEquals(90, nodes.size)
                val epoch = manager.cancelAndAdvanceEpoch("tab1", client.mountId, "/Album")

                val sweepJob = launch(Dispatchers.IO) {
                    manager.warmFolderThumbnails(
                        requestEpoch = epoch,
                        mountId = client.mountId,
                        folderPath = "/Album",
                        nodes = nodes,
                        mode = ExplorerRemoteThumbMode.SHARED_PACK,
                        visibleRange = 0..9,
                        smbClient = client,
                        tabId = "tab1",
                        onThumbCached = { node ->
                            val idx = node.name.removePrefix("img_").removeSuffix(".jpg").toIntOrNull()
                            if (idx != null) {
                                completionIndices.add(idx)
                                if (completionIndices.size >= 18) eighteenDone.complete(Unit)
                            }
                        }
                    )
                }

                // Wait until 6 initial workers are mid-decode (must NOT be cancelled on scroll).
                assertTrue(firstSixEntered.await(10, TimeUnit.SECONDS))

                // Join an in-flight item (img_000) AND a queued Tier 2 item (img_085) via Coil's exact seam.
                val inFlightJoin = async(Dispatchers.IO) {
                    manager.folderScheduler.awaitOrPromoteInFlight(client.mountId, "/Album/img_000.jpg")
                }
                val promotedJoin = async(Dispatchers.IO) {
                    manager.folderScheduler.awaitOrPromoteInFlight(client.mountId, "/Album/img_085.jpg")
                }
                // Give single-flight promotion a beat before releasing the 6 mid-decode items.
                delay(30L)
                // Fast-scroll viewport to 70..79 mid-sweep!
                manager.updateVisibleViewportRange("tab1", client.mountId, "/Album", 70..79)
                releaseFirstSix.complete(Unit)

                val res0 = withTimeout(10_000L) { inFlightJoin.await() }
                val res85 = withTimeout(10_000L) { promotedJoin.await() }
                assertTrue(res0.found)
                assertTrue(res85.found)
                assertArrayEquals("w:img_000.jpg".encodeToByteArray(), res0.bytes)
                assertArrayEquals("w:img_085.jpg".encodeToByteArray(), res85.bytes)
                assertEquals(1, openCounts["/Album/img_000.jpg"]?.get())
                assertEquals(1, openCounts["/Album/img_085.jpg"]?.get())
                // Cached file fast-path hits local disk immediately with 0 additional SMB opens.
                assertNotNull(manager.folderScheduler.getCachedThumbFileIfValid(client.mountId, "/Album/img_085.jpg"))
                assertEquals(1, openCounts["/Album/img_085.jpg"]?.get())

                withTimeout(10_000L) { eighteenDone.await() }
                // All 10 re-ranked Tier 0 items (70..79) must be prioritized ahead of unstarted Tier 2 items (40..55).
                assertTrue("Expected re-ranked 70..79 items to complete before 40..55: $completionIndices",
                    completionIndices.count { it in 70..79 } >= 8
                )
                assertTrue("Expected unstarted Tier 2 items (40..55) not to run before Tier 0 (70..79): $completionIndices",
                    completionIndices.none { it in 40..55 }
                )

                // Hard abort mid-sweep on folder change.
                manager.cancelAndAdvanceEpoch("tab1", client.mountId, "/Other")
                sweepJob.cancel()
                sweepJob.join()

                assertEquals(0, client.openThumbHandleCount.get())
                assertTrue(client.closedThumbHandleCount.get() >= 1)
                assertFalse(File(albumDir, "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp").exists())
                val decodedAfter = SmbThumbnailPackCache.decodePack(packFile.readBytes())
                assertArrayEquals(keptBytes, decodedAfter.entries["kept.jpg"]?.encodedBytes)
                assertTrue(localCache.listFiles()?.count { it.extension == "webp" } ?: 0 >= 10)
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `headerProbe64KiBFastPath localWebpReuse readOnlyFallback and creditShortageRetry`() = runBlocking {
        // 1. 64 KiB header probe fast-path on a 4 MiB RAW file with embedded JPEG preview inside first 64 KiB
        val roRoot = tempFolder.newFolder("smb_probe_ro")
        val galleryDir = File(roRoot, "Raw").apply { mkdirs() }
        val embeddedJpeg = ByteArray(1024).also { arr ->
            arr[0] = 0xFF.toByte(); arr[1] = 0xD8.toByte(); arr[2] = 0xFF.toByte(); arr[3] = 0xE0.toByte()
            for (i in 4 until arr.lastIndex - 1) arr[i] = 0x22
            arr[arr.lastIndex - 1] = 0xFF.toByte(); arr[arr.lastIndex] = 0xD9.toByte()
        }
        val raw4MiB = ByteArray(4 * 1024 * 1024) { 0x11 }
        raw4MiB[0] = 'I'.code.toByte(); raw4MiB[1] = 'I'.code.toByte(); raw4MiB[2] = 42; raw4MiB[3] = 0
        System.arraycopy(embeddedJpeg, 0, raw4MiB, 1024, embeddedJpeg.size)
        val rawFile = File(galleryDir, "shot.dng").apply { writeBytes(raw4MiB) }
        val cachedFile = File(galleryDir, "already.jpg").apply { writeBytes(ByteArray(128 * 1024) { 0x33 }) }

        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = roRoot.absolutePath,
                smbPort = 0,
                smbShareName = "ReadOnly",
                readOnly = true,
                requireAuth = true,
                username = "u",
                password = "p",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(roRoot, readOnly = true),
            events = noOpSink
        )
        server.start()
        try {
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/ReadOnly",
                    username = "u",
                    password = "p",
                    domainOrShare = "ReadOnly"
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val pool = SmbSessionPool()
            val client = SmbStorageClient(repo, resolver, policy, monitor, sessionPool = pool)
            val openCounts = ConcurrentHashMap<String, AtomicInteger>()
            client.testEventListener = { evt, path ->
                if (evt == "thumbOpenFile") openCounts.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
            }
            val fs = SmbExplorerFileSystem(client, displayName = "ReadOnly")
            val localCache = tempFolder.newFolder("probe_cache")
            val capturedSourceSizes = CopyOnWriteArrayList<Int>()
            val manager = SmbThumbnailPackManager(
                localThumbCacheDir = localCache,
                encoder = ThumbnailWebpEncoder { bytes, name, size, mtime, _ ->
                    capturedSourceSizes.add(bytes.size)
                    ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "enc:$name".encodeToByteArray())
                }
            )
            try {
                val nodes = fs.listDirectory("/Raw", includeHidden = false).sortedBy { it.name }
                assertEquals(2, nodes.size)
                val cachedNode = nodes.first { it.name == "already.jpg" }
                // Pre-populate local cache for already.jpg -> SHARED_PACK must reuse it with 0 SMB source reads.
                manager.writeLocalCachedThumb(
                    client.mountId, cachedNode.path, cachedNode.sizeBytes, cachedNode.lastModifiedMs,
                    "pre-cached-webp".encodeToByteArray()
                )
                val epoch = manager.cancelAndAdvanceEpoch("tab1", client.mountId, "/Raw")
                manager.warmFolderThumbnails(
                    requestEpoch = epoch,
                    mountId = client.mountId,
                    folderPath = "/Raw",
                    nodes = nodes,
                    mode = ExplorerRemoteThumbMode.SHARED_PACK,
                    visibleRange = 0..10,
                    smbClient = client,
                    tabId = "tab1"
                )
                assertEquals(0, openCounts["/Raw/already.jpg"]?.get() ?: 0)
                assertEquals(1, openCounts["/Raw/shot.dng"]?.get())
                assertEquals(1, manager.headerProbeHitCount.get())
                assertEquals(listOf(embeddedJpeg.size), capturedSourceSizes)
                assertTrue(manager.cacheHitCount.get() >= 1)
                // Read-only share STATUS_ACCESS_DENIED falls back silently without creating pack or tmp files.
                assertFalse(File(galleryDir, SmbThumbnailPackCache.PACK_FILE_NAME).exists())
                assertFalse(File(galleryDir, "${SmbThumbnailPackCache.PACK_FILE_NAME}.tmp").exists())
                assertNotNull(manager.getValidLocalThumbFile(client.mountId, "/Raw/shot.dng", rawFile.length(), nodes.first { it.name == "shot.dng" }.lastModifiedMs))
                assertNotNull(manager.getValidLocalThumbFile(client.mountId, "/Raw/already.jpg", cachedFile.length(), cachedNode.lastModifiedMs))

                // 2. Transient SMB2 credit-shortage retry succeeds once with brief backoff.
                var attempts = 0
                val result = manager.withSmbCreditRetry(backoffMs = 5L) {
                    attempts++
                    if (attempts == 1) {
                        throw RuntimeException("Not enough credits (0 available) to hand out 4 sequence numbers")
                    }
                    "recovered"
                }
                assertEquals("recovered", result)
                assertEquals(2, attempts)
                assertEquals(1, manager.creditRetryCount.get())
            } finally {
                pool.evictAll()
            }
        } finally {
            server.stop()
        }
    }
}
