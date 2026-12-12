package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbFormat
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbThumbnailViewportPreemptionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `scrollSettlePreemptsOffScreenTier2DemotesCancelledFastScrollAndCompletes150Thumbnails`() = runBlocking {
        val localCache = tempFolder.newFolder("preempt_150_cache")
        val nodes = buildList {
            for (idx in 0 until 150) {
                val isVideo = idx in 6..7 || idx in 126..127 || (idx > 7 && idx < 120 && idx % 19 == 0)
                val ext = if (isVideo) "mp4" else "jpg"
                val mime = if (isVideo) "video/mp4" else "image/jpeg"
                val name = "item_${idx.toString().padStart(3, '0')}.$ext"
                add(
                    ExplorerNode(
                        mountId = "smb_p",
                        providerType = ExplorerProviderType.SMB,
                        path = "/Huge/$name",
                        name = name,
                        kind = ExplorerNodeKind.FILE,
                        sizeBytes = if (isVideo) 12L * 1024L * 1024L else 2L * 1024L * 1024L,
                        lastModifiedMs = 1_700_000_000_000L,
                        mimeType = mime,
                        extension = ext,
                        uriString = "smb://smb_p/Huge/$name",
                        isHidden = false
                    )
                )
            }
        }
        val pathByIndex = nodes.associate { nodes.indexOf(it) to it.path }
        val indexByPath = nodes.withIndex().associate { (i, n) -> n.path to i }

        val initialEightEntered = CountDownLatch(8)
        val releaseInitialEight = CompletableDeferred<Unit>()
        val settledPreemptedCount = AtomicInteger(0)
        val closedHandlesCount = AtomicInteger(0)
        val completionOrder = CopyOnWriteArrayList<Int>()
        val settledTargetDone = CompletableDeferred<Unit>()
        val initialPreemptAllowed = AtomicBoolean(true)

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
                val idx = indexByPath.getValue(node.path)
                return try {
                    if (idx in 0..5 && initialPreemptAllowed.get()) {
                        initialEightEntered.countDown()
                        try {
                            releaseInitialEight.await()
                        } catch (ce: CancellationException) {
                            settledPreemptedCount.incrementAndGet()
                            throw ce
                        }
                    } else if (idx in 120..127) {
                        onChunkCheck()
                    } else {
                        delay(8L)
                        onChunkCheck()
                    }
                    PhotoProbeResult.RawSourceBytes(ByteArray(128))
                } finally {
                    closedHandlesCount.incrementAndGet()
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
                val idx = indexByPath.getValue(node.path)
                return try {
                    if (idx in 6..7 && initialPreemptAllowed.get()) {
                        initialEightEntered.countDown()
                        try {
                            releaseInitialEight.await()
                        } catch (ce: CancellationException) {
                            settledPreemptedCount.incrementAndGet()
                            throw ce
                        }
                    } else if (idx !in 120..127) {
                        delay(8L)
                    }
                    onChunkCheck()
                    checkActive()
                    val src = object : SeekableThumbSource {
                        override val sizeBytes: Long = 1024L
                        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = -1
                        override fun close() = Unit
                    }
                    block(src)
                } finally {
                    closedHandlesCount.incrementAndGet()
                }
            }

            override suspend fun writePackAtomic(
                folderPath: String,
                packBytes: ByteArray,
                onBeforeCommitCheck: suspend () -> Unit,
                onAccessDenied: () -> Unit
            ): Boolean = true
        }

        val epoch = manager.cancelAndAdvanceEpoch("tab1", "smb_p", "/Huge")
        val sweepJob = launch(Dispatchers.IO) {
            manager.warmFolderThumbnails(
                requestEpoch = epoch,
                mountId = "smb_p",
                folderPath = "/Huge",
                nodes = nodes,
                mode = ExplorerRemoteThumbMode.LOCAL_CACHE,
                visibleRange = 0..7,
                smbClient = null,
                tabId = "tab1",
                ioAdapter = adapter,
                initialVisiblePaths = (0..7).mapNotNull { pathByIndex[it] }.toSet(),
                initialViewportGeneration = 1L,
                onThumbCached = { cached ->
                    val idx = indexByPath.getValue(cached.path)
                    completionOrder.add(idx)
                    if ((120..127).all { it in completionOrder }) {
                        settledTargetDone.complete(Unit)
                    }
                }
            )
        }

        // Wait until 6 photo workers (0..5) and 2 video workers (6..7) are all busy reading SMB I/O.
        assertTrue(initialEightEntered.await(10, TimeUnit.SECONDS))

        // Simulate fast scroll through 20..90: AsyncImage mounts then immediately cancels!
        val fastScrollJobs = (20..90).map { idx ->
            async(Dispatchers.IO) {
                manager.folderScheduler.awaitOrPromoteInFlight("smb_p", pathByIndex.getValue(idx))
            }
        }
        delay(25L)
        fastScrollJobs.forEach { it.cancel() }
        fastScrollJobs.forEach { runCatching { it.join() } }

        // Every cancelled fast-scroll item must have coilWaiterCount == 0 and demote out of Tier -1
        // (indices 20..31 sit inside visibleRange 0..7's +24 forward lookahead -> Tier 1; 32..90 -> Tier 2).
        for (idx in 20..90) {
            val path = pathByIndex.getValue(idx)
            assertEquals("Expected coilWaiterCount==0 for $path", 0, manager.folderScheduler.activeCoilWaiterCountFor("smb_p", path))
            val expectedPreSettleTier = if (idx <= 7 + SmbThumbnailFolderScheduler.LOOKAHEAD_AFTER) 1 else 2
            assertEquals("Expected demotion out of Tier -1 for $path", expectedPreSettleTier, manager.folderScheduler.priorityTierFor("smb_p", path))
        }

        // Settle on 120..127 (6 photos 120..125 + 2 videos 126..127) with higher viewportGeneration.
        initialPreemptAllowed.set(false)
        manager.updateVisibleViewport(
            tabId = "tab1",
            mountId = "smb_p",
            folderPath = "/Huge",
            visibleRange = 120..127,
            visiblePaths = (120..127).mapNotNull { pathByIndex[it] }.toSet(),
            generation = 5L
        )

        // Newly visible 120..127 must preempt 0..7 immediately and finish NEXT before any 8..119 items!
        withTimeout(10_000L) { settledTargetDone.await() }
        assertEquals("folderEpoch must NOT advance on preemption", epoch, manager.currentEpochForFolder("smb_p", "/Huge"))
        assertEquals("All 8 off-screen Tier 2 workers should have been preempted", 8, settledPreemptedCount.get())

        val firstEightCompleted = completionOrder.take(8)
        assertEquals(
            "Expected 120..127 to finish immediately ahead of any 8..119 items, got $completionOrder",
            (120..127).toSet(),
            firstEightCompleted.toSet()
        )
        assertTrue(
            "No item from 8..119 may complete before 120..127: $firstEightCompleted",
            firstEightCompleted.none { it in 8..119 }
        )

        // Release latch so even if anything raced it could finish, then verify full 150-item drain!
        releaseInitialEight.complete(Unit)
        withTimeout(15_000L) { sweepJob.join() }

        assertEquals(150, completionOrder.distinct().size)
        assertTrue("All preempted handles must close cleanly", closedHandlesCount.get() >= 158)
        nodes.forEach { n ->
            assertNotNull("Missing cached thumb for ${n.name}", manager.getValidLocalThumbFile("smb_p", n.path, n.sizeBytes, n.lastModifiedMs))
        }
    }

    @Test
    fun `resolveMountedViewportSnapshotMapsListAndGridKeysIgnoringHeadersAndFolders`() {
        val entries = (0..19).map { idx ->
            val isDir = idx < 3
            val name = if (isDir) "folder_$idx" else "photo_$idx.jpg"
            ExplorerNode(
                mountId = "smb_a",
                providerType = ExplorerProviderType.SMB,
                path = "/Pics/$name",
                name = name,
                kind = if (isDir) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                sizeBytes = if (isDir) 0L else 1024L,
                lastModifiedMs = 1_700_000_000_000L,
                mimeType = if (isDir) "inode/directory" else "image/jpeg",
                extension = if (isDir) "" else "jpg",
                uriString = "smb://smb_a/Pics/$name",
                isHidden = false
            )
        }
        val visibleKeysAndIndices = listOf(
            "header_banner" to 0,
            "smb_a::/Pics/photo_10.jpg" to 1,
            "smb_a::/Pics/photo_11.jpg" to 2,
            "smb_a::/Pics/photo_12.jpg" to 3
        )
        val snap = resolveMountedViewportSnapshot(
            visibleKeysAndIndices = visibleKeysAndIndices,
            displayedNodes = entries.drop(3),
            folderEntries = entries,
            generation = 42L
        )
        assertEquals(42L, snap.generation)
        assertEquals(10..12, snap.visibleRange)
        assertEquals(
            setOf("/Pics/photo_10.jpg", "/Pics/photo_11.jpg", "/Pics/photo_12.jpg"),
            snap.visiblePaths
        )
    }
}
