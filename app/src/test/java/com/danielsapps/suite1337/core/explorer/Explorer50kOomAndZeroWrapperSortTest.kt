package com.danielsapps.suite1337.core.explorer

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntryFlags
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRowDisplayPrecomputer
import com.danielsapps.suite1337.core.explorer.thumbs.BackgroundThumbWork
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbReadyRegistry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveFolderThumbnailGenerator
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbBackend
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbRoot
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbnailLocationQueueCoordinator
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.FolderThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.PhotoProbeResult
import com.danielsapps.suite1337.core.remote.smb.SeekableThumbSource
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.remote.smb.ThumbnailWebpEncoder
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries
import com.danielsapps.suite1337.ui.explorer.ExplorerDirectoryLruCache
import java.io.File
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Explorer50kOomAndZeroWrapperSortTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        ExplorerMediaGalleryBridge.clearAllForTest()
    }

    private fun settleUsedHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        repeat(4) {
            System.gc()
            Thread.sleep(25L)
        }
        return rt.totalMemory() - rt.freeMemory()
    }

    @Test
    fun `50k entries share single parentUri, sort in-place naturally, format on demand, and retain under 28 MiB`() {
        val baselineBytes = settleUsedHeapBytes()
        val mountId = "smb_kestrel04"
        val parentPath = "/Photos/Mega50k"
        val sharedParentUri = ExplorerEntry.buildParentUri(ExplorerProviderType.SMB, mountId, parentPath)

        val entries = ArrayList<ExplorerEntry>(50_000)
        // Reverse order with mixed case, dotfiles, and subfolders
        for (i in 49_990 downTo 1) {
            val name = if (i % 2 == 0) "img_$i.jpg" else "IMG_$i.JPG"
            entries.add(
                ExplorerEntry.createListed(
                    parentUri = sharedParentUri,
                    parentPath = parentPath,
                    mountId = mountId,
                    providerType = ExplorerProviderType.SMB,
                    name = name,
                    sizeBytes = (1024L * i),
                    modifiedMs = 1_768_467_907_000L,
                    isDirectory = false,
                    isHidden = false
                )
            )
        }
        // Add 5 dotfiles + 5 subfolders
        listOf(".nomedia", ".hidden_b.jpg", ".hidden_a.txt", ".alpha.png", ".z.bin").forEach { name ->
            entries.add(
                ExplorerEntry.createListed(
                    parentUri = sharedParentUri,
                    parentPath = parentPath,
                    mountId = mountId,
                    providerType = ExplorerProviderType.SMB,
                    name = name,
                    sizeBytes = 128L,
                    modifiedMs = 1_768_467_907_000L,
                    isDirectory = false,
                    isHidden = true
                )
            )
        }
        listOf("z_sub", "Alpha_sub", "sub_10", "sub_2", "sub_1").forEach { name ->
            entries.add(
                ExplorerEntry.createListed(
                    parentUri = sharedParentUri,
                    parentPath = parentPath,
                    mountId = mountId,
                    providerType = ExplorerProviderType.SMB,
                    name = name,
                    sizeBytes = 0L,
                    modifiedMs = 1_768_467_907_000L,
                    isDirectory = true,
                    isHidden = false
                )
            )
        }
        assertEquals(50_000, entries.size)

        // Sort strictly once in-place with zero SortKey wrappers / lowercase copies
        val sortConfig = ExplorerSortConfig(ExplorerSortField.NATURAL_NUMERIC, ascending = true, foldersFirst = true)
        val sortedRef = ExplorerSortEngine.sortInPlace(entries, sortConfig)
        assertSame(entries, sortedRef)

        val retainedBytes = settleUsedHeapBytes() - baselineBytes
        val maxBytes = 28L * 1024L * 1024L
        assertTrue(
            "Retained heap delta for 50k ExplorerEntry list exceeded 28 MiB: ${retainedBytes / (1024.0 * 1024.0)} MiB",
            retainedBytes < maxBytes
        )

        // All 50,000 entries share the exact same parentUri String instance (===)
        for (i in sortedRef.indices) {
            assertSame("Entry $i did not share parentUri instance", sharedParentUri, sortedRef[i].parentUri)
        }

        // Exact directory-first, case-insensitive natural ordering
        assertEquals(listOf("Alpha_sub", "sub_1", "sub_2", "sub_10", "z_sub"), sortedRef.take(5).map { it.name })
        assertEquals(listOf(".alpha.png", ".hidden_a.txt", ".hidden_b.jpg", ".nomedia", ".z.bin"), sortedRef.subList(5, 10).map { it.name })
        assertEquals("IMG_1.JPG", sortedRef[10].name)
        assertEquals("img_2.jpg", sortedRef[11].name)
        assertEquals("IMG_9.JPG", sortedRef[18].name)
        assertEquals("img_10.jpg", sortedRef[19].name)
        assertEquals("img_49990.jpg", sortedRef.last().name)

        // Verify on-demand URI and zero-regex packed subtitle formatting
        val sample = sortedRef[10]
        assertTrue(sample.isVisualMedia)
        assertFalse(sample.isVideo)
        assertEquals("$sharedParentUri/IMG_1.JPG", sample.uri)
        val localPacked = ExplorerEntry.createListed(
            parentUri = "file:///storage/emulated/0/DCIM",
            parentPath = "/storage/emulated/0/DCIM",
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            name = "shot.jpg",
            sizeBytes = 2048L,
            modifiedMs = 1_768_467_907_000L,
            isDirectory = false,
            isHidden = false,
            rwxModeBits = 0b010_111_101_000
        )
        assertTrue(ExplorerEntryFlags.hasRwxMode(localPacked.packedFlags))
        val sub = ExplorerRowDisplayPrecomputer.formatPackedSubtitle(
            localPacked.modifiedMs, localPacked.sizeBytes, localPacked.packedFlags, zoneId = ZoneOffset.UTC
        )
        assertEquals("15 Jan 26 09:05:07  2.00KB  rwxr-s---", sub)

        // Keep reference live across GC check
        assertEquals(50_000, sortedRef.size)
    }

    @Test
    fun `weighted ExplorerDirectoryLruCache enforces 30k cap, skips mega-folders over 20k, and clears on trim`() {
        val cache = ExplorerDirectoryLruCache(maxFolders = 32, maxTotalCachedEntries = 30_000, megaFolderSkipThreshold = 20_000)
        fun fakeList(count: Int): List<ExplorerEntry> = List(count) { idx ->
            ExplorerEntry.createListed(
                parentUri = "file:///d",
                parentPath = "/d",
                mountId = "local_primary",
                providerType = ExplorerProviderType.LOCAL_DIRECT,
                name = "f_$idx.jpg",
                sizeBytes = 10L,
                modifiedMs = 1L,
                isDirectory = false,
                isHidden = false
            )
        }

        // Insert 3 x 12,000 = 36,000 -> oldest 12,000 must be evicted so total <= 30,000
        cache.put("m", "/a", false, CachedDirectoryEntries(fakeList(12_000), false, null, 1L))
        cache.put("m", "/b", false, CachedDirectoryEntries(fakeList(12_000), false, null, 2L))
        assertEquals(24_000, cache.totalCachedEntries())
        cache.put("m", "/c", false, CachedDirectoryEntries(fakeList(12_000), false, null, 3L))
        assertNull(cache.get("m", "/a", false))
        assertNotNull(cache.get("m", "/b", false))
        assertNotNull(cache.get("m", "/c", false))
        assertEquals(24_000, cache.totalCachedEntries())

        // Mega-folder (> 20,000 entries) is skipped from background LRU retention
        cache.put("m", "/mega", false, CachedDirectoryEntries(fakeList(20_001), false, null, 4L))
        assertNull(cache.get("m", "/mega", false))
        assertEquals(24_000, cache.totalCachedEntries())

        // TRIM_MEMORY_UI_HIDDEN (20) clears immediately
        cache.onTrimMemory(20)
        assertEquals(0, cache.size())
        assertEquals(0, cache.totalCachedEntries())
    }

    @Test
    fun `BitSet thumbnail cursor, IntArray gallery bridge, and ThumbnailLocationQueueCoordinator cooperate cleanly`() = runBlocking {
        // 1. IntArray ExplorerMediaGalleryBridge retains exact folder reference with 0 copied wrappers
        ExplorerMediaGalleryBridge.uriParserOverrideForTest = TestUriSupport::parse
        val sharedParent = "smb://smb_test/Mega"
        val mixed = ArrayList<ExplorerEntry>(50_000)
        repeat(49_990) { i ->
            mixed.add(ExplorerEntry.createListed(sharedParent, "/Mega", "smb_test", ExplorerProviderType.SMB, "p_$i.jpg", 500L, 1_000L, false, false))
        }
        repeat(10) { i ->
            mixed.add(ExplorerEntry.createListed(sharedParent, "/Mega", "smb_test", ExplorerProviderType.SMB, "doc_$i.txt", 100L, 1_000L, false, false))
        }
        val session = ExplorerMediaGalleryBridge.createSession("t1", "smb_test", "/Mega", mixed, mixed[42_000], hasNomediaSentinel = false)
        assertNotNull(session)
        assertSame(mixed, session!!.folderEntries)
        assertEquals(49_990, session.visualIndices.size)
        assertEquals(42_000, session.initialIndex)
        assertEquals("p_42000.jpg", ExplorerMediaGalleryBridge.pageKeyOrNull(session.lazyMediaItems, 42_000))
        ExplorerMediaGalleryBridge.releaseSession(session.sessionId)

        // 2. Lazy ExplorerThumbReadyRegistry does not pre-populate keys on folder-wide seed
        val ready = ExplorerThumbReadyRegistry()
        ready.markFolderSeeded("smb_test", "/Mega")
        assertEquals(0, ready.trackedEntryCount())
        assertEquals(1, ready.versionOf("smb_test", "/Mega", "p_0.jpg"))
        ready.markReadyEntry("smb_test", "/Mega", "p_0.jpg")
        assertEquals(1, ready.trackedEntryCount())
        assertEquals(2, ready.versionOf("smb_test", "/Mega", "p_0.jpg"))
        assertEquals(1, ready.versionOf("smb_test", "/Mega", "p_1.jpg"))

        // 3. SmbThumbnailFolderScheduler BitSet cursor completes a sweep cleanly
        val thumbsDir = tempFolder.newFolder("sched_cache")
        val manager = SmbThumbnailPackManager(
            localThumbCacheDir = thumbsDir,
            encoder = ThumbnailWebpEncoder { _, name, size, mtime, _ ->
                ThumbEntry(name, size, mtime, 256, 256, ThumbFormat.WEBP, "w:$name".encodeToByteArray())
            }
        )
        val subset = mixed.take(60)
        val completedNames = CopyOnWriteArrayList<String>()
        val ioAdapter = object : FolderThumbIoAdapter {
            override suspend fun readPackBytes(folderPath: String, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): ByteArray? = null
            override suspend fun readPhotoOrPreview(node: ExplorerNode, onBeforeOpen: suspend () -> Unit, onChunkCheck: suspend () -> Unit): PhotoProbeResult {
                onBeforeOpen(); onChunkCheck()
                return PhotoProbeResult.RawSourceBytes(ByteArray(64))
            }
            override suspend fun <T> withVideoSeekableSource(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit,
                checkActive: () -> Unit,
                block: suspend (SeekableThumbSource) -> T
            ): T? = null
            override suspend fun writePackAtomic(folderPath: String, packBytes: ByteArray, onBeforeCommitCheck: suspend () -> Unit, onAccessDenied: () -> Unit): Boolean = false
        }
        val ep = manager.cancelAndAdvanceEpoch("t1", "smb_test", "/Mega")
        manager.warmFolderThumbnails(
            requestEpoch = ep,
            mountId = "smb_test",
            folderPath = "/Mega",
            nodes = subset,
            mode = ExplorerRemoteThumbMode.LOCAL_CACHE,
            visibleRange = 0..11,
            smbClient = null,
            tabId = "t1",
            ioAdapter = ioAdapter,
            onThumbCached = { completedNames.add(it.name) }
        )
        assertEquals(60, completedNames.distinct().size)

        // 4. RecursiveFolderThumbnailGenerator + ThumbnailLocationQueueCoordinator serialize per location with BitSet sweep
        val thumbsRoot = tempFolder.newFolder("rec_thumbs")
        val fbRoot = tempFolder.newFolder("rec_fb")
        val store = MirroredThumbDbStore(configuredRootProvider = { thumbsRoot.absolutePath }, fallbackRootProvider = { fbRoot })
        val decodedCount = AtomicInteger(0)
        val backend = object : RecursiveThumbBackend {
            override val mountId = "local_primary"
            override val providerType = ExplorerProviderType.LOCAL_DIRECT
            override suspend fun listDirectory(path: String): List<ExplorerNode> = when (path) {
                "/A" -> List(4) { i -> ExplorerEntry.createListed("file:///A", "/A", mountId, providerType, "a_$i.jpg", 100L, 1000L, false, false) }
                "/B" -> List(4) { i -> ExplorerEntry.createListed("file:///B", "/B", mountId, providerType, "b_$i.jpg", 100L, 1000L, false, false) }
                else -> emptyList()
            }
            override fun specFor(folderPath: String) = MirroredThumbFolderSpec(mountId, providerType, folderPath)
            override suspend fun decodeWebp(node: ExplorerNode, lane: ThumbnailLane): ByteArray {
                decodedCount.incrementAndGet()
                return byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x10, 0, 0, 0, 0x57, 0x45, 0x42, 0x50)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val registry = UnifiedEditConversionRegistry()
            val coordinator = ThumbnailLocationQueueCoordinator()
            val jobMgr = RecursiveThumbnailJobManager(
                scope = scope,
                registry = registry,
                publishIntervalMs = 10L,
                locationQueueCoordinator = coordinator,
                generatorFactory = { spec, control, _ ->
                    RecursiveFolderThumbnailGenerator(
                        store = store, backend = backend, options = spec.options, control = control,
                        photoWorkers = 2, videoWorkers = 0, flushBatchSize = 2,
                        locationKeyId = BackgroundThumbWork.DEFAULT_LOCATION_KEY
                    )
                }
            )
            jobMgr.enqueueWithResult(RecursiveThumbJobSpec("j1", "local_primary", "LOCAL_DIRECT", "A", listOf(RecursiveThumbRoot("/A", "A")), RecursiveThumbOptions()))
            jobMgr.enqueueWithResult(RecursiveThumbJobSpec("j2", "local_primary", "LOCAL_DIRECT", "B", listOf(RecursiveThumbRoot("/B", "B")), RecursiveThumbOptions()))
            withTimeout(10_000L) {
                while (registry.get("j1")?.state != EditConversionJobState.COMPLETED ||
                    registry.get("j2")?.state != EditConversionJobState.COMPLETED
                ) delay(15L)
            }
            assertEquals(8, decodedCount.get())
            assertEquals(0, store.cachedIndexCount())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AndroidManifest declares android largeHeap true`() {
        val repoRoot = generateSequence(File(".").absoluteFile) { it.parentFile }
            .first { File(it, "app/src/main/AndroidManifest.xml").isFile }
        val manifest = File(repoRoot, "app/src/main/AndroidManifest.xml").readText()
        assertTrue("Expected android:largeHeap=\"true\" in AndroidManifest.xml", manifest.contains("android:largeHeap=\"true\""))
    }
}
