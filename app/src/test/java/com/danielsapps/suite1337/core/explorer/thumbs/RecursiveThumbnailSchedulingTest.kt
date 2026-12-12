package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.SmbTransferActivity
import com.danielsapps.suite1337.core.remote.smb.ThumbnailLane
import com.danielsapps.suite1337.core.worker.EditConversionDelayReason
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionNotificationController
import com.danielsapps.suite1337.core.worker.EditConversionNotificationSink
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Interactive priority, single-flight sharing, SMB transfer yielding, network parking and the Tab 2
 * Pause -> Resume / Cancel behaviour of [RecursiveThumbnailJobManager].
 */
class RecursiveThumbnailSchedulingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        SmbTransferActivity.resetForTest()
        scope.cancel()
    }

    private class Env(val root: File, val thumbsRoot: File, val store: MirroredThumbDbStore)

    private fun env(files: List<String>): Env {
        val root = tmp.newFolder()
        val thumbsRoot = tmp.newFolder()
        files.forEach { root.writeTestMedia(it) }
        return Env(root, thumbsRoot, testStore(thumbsRoot, tmp.newFolder()))
    }

    private suspend fun awaitTrue(timeoutMs: Long = 15_000L, cond: () -> Boolean) {
        withTimeout(timeoutMs) { while (!cond()) delay(15) }
    }

    @Test
    fun `recursive items yield to interactive Tier 0 demand then resume with zero duplicate decodes`() = runBlocking {
        val e = env(listOf("a.jpg", "b.jpg", "sub/c.jpg"))
        val backend = DiskTreeBackend(e.thumbsRoot)
        val demand = AtomicBoolean(true)
        val gen = RecursiveFolderThumbnailGenerator(
            store = e.store, backend = backend, hasInteractiveDemand = { demand.get() },
            photoWorkers = 2, videoWorkers = 1
        )
        val job = async(Dispatchers.IO) { gen.run(listOf(backend.node(e.root))) }
        delay(350)
        assertEquals("interactive demand must hold back every recursive decode", 0, backend.decodedPaths.size)
        demand.set(false)
        withTimeout(15_000) { job.await() }
        assertEquals(3, backend.decodedPaths.size)
        assertEquals(3, backend.decodedPaths.toSet().size)
        assertEquals(2, e.store.entryCountFor(backend, e.root))
        assertEquals(1, e.store.entryCountFor(backend, File(e.root, "sub")))
    }

    @Test
    fun `background permit acquisition yields to real SmbThumbnailFolderScheduler interactive demand`() = runBlocking {
        val manager = SmbThumbnailPackManager(tmp.newFolder("smb_cache"))
        val scheduler = manager.folderScheduler
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val interactive = scope.async {
            scheduler.runSingleFlightStandalone("m", "/f/visible.jpg") {
                started.complete(Unit)
                release.await()
                byteArrayOf(1)
            }
        }
        started.await()
        assertTrue(scheduler.hasInteractiveDemand())
        val ran = AtomicBoolean(false)
        val background = scope.async {
            withContext(BackgroundThumbWork()) {
                manager.withLanePermit(ThumbnailLane.PHOTO, 0L, "m", "/f", false) { ran.set(true) }
            }
        }
        delay(250)
        assertFalse("background work must wait while Tier 0 is pending", ran.get())
        release.complete(Unit)
        interactive.await()
        withTimeout(5_000) { background.await() }
        assertTrue(ran.get())
        assertFalse(scheduler.hasInteractiveDemand())
    }

    @Test
    fun `overlapping folder is decoded once and thumbs db stays valid when interactive and recursive race`() = runBlocking {
        val e = env(listOf("x.jpg", "y.jpg", "z.jpg"))
        val manager = SmbThumbnailPackManager(tmp.newFolder("smb_cache2"))
        val scheduler = manager.folderScheduler
        val yStarted = CompletableDeferred<Unit>()
        val yRelease = CompletableDeferred<Unit>()
        val backend = DiskTreeBackend(e.thumbsRoot, beforeDecode = { n ->
            if (n.name == "y.jpg") { yStarted.complete(Unit); yRelease.await() }
        })
        val spec = backend.specFor(backend.path(e.root))
        val gen = RecursiveFolderThumbnailGenerator(
            store = e.store, backend = backend, singleFlight = SchedulerRecursiveSingleFlight(scheduler),
            hasInteractiveDemand = scheduler::hasInteractiveDemand, photoWorkers = 3, videoWorkers = 1, flushBatchSize = 1
        )
        val job = scope.async { gen.run(listOf(backend.node(e.root))) }
        withTimeout(10_000) { yStarted.await() }
        // Recursive flights never count as interactive demand ...
        assertFalse(scheduler.hasInteractiveDemand())
        // ... and an interactive Coil request for the same file joins the in-flight decode instead of decoding again.
        val yNode = backend.node(File(e.root, "y.jpg"))
        val joined = scope.async {
            scheduler.runSingleFlightStandalone(DiskTreeBackend.MOUNT, yNode.path) { backend.decodeWebp(yNode, ThumbnailLane.PHOTO) }
        }
        delay(150)
        yRelease.complete(Unit)
        val joinedBytes = withTimeout(10_000) { joined.await() }
        withTimeout(15_000) { job.await() }
        assertNotNull(joinedBytes)
        assertEquals("y.jpg decoded exactly once", 1, backend.decodeCount("y.jpg"))
        assertEquals(3, backend.decodedPaths.size)
        assertEquals(3, e.store.entryCountFor(backend, e.root))
        val stored = e.store.readThumbnailWebpSync(spec, "y.jpg", yNode.sizeBytes, yNode.lastModifiedMs)
        assertArrayEquals(joinedBytes, stored)
    }

    @Test
    fun `active SMB transfer on the same serverId pauses recursive reads and they auto-resume afterwards`() = runBlocking {
        val e = env(listOf("a.jpg", "b.jpg"))
        val other = env(listOf("o.jpg"))
        val backend = DiskTreeBackend(e.thumbsRoot, serverId = "KESTREL04")
        val unrelated = DiskTreeBackend(other.thumbsRoot, serverId = "KESTREL05")
        SmbTransferActivity.begin("KESTREL04")
        val gen = RecursiveFolderThumbnailGenerator(e.store, backend, photoWorkers = 2, videoWorkers = 1)
        val otherGen = RecursiveFolderThumbnailGenerator(other.store, unrelated, photoWorkers = 1, videoWorkers = 1)
        val job = scope.async { gen.run(listOf(backend.node(e.root))) }
        val otherJob = scope.async { otherGen.run(listOf(unrelated.node(other.root))) }
        withTimeout(10_000) { otherJob.await() }
        assertEquals("a different serverId is never paused", 1, unrelated.decodedPaths.size)
        delay(400)
        assertEquals(0, backend.decodedPaths.size)
        assertEquals(RecursiveThumbStatus.PAUSED_FOR_TRANSFER, gen.progress.value.status)
        SmbTransferActivity.end("KESTREL04")
        withTimeout(15_000) { job.await() }
        assertEquals(2, backend.decodedPaths.size)
        assertEquals(RecursiveThumbStatus.COMPLETED, gen.progress.value.status)
    }

    @Test
    fun `network drop parks the sweep and it continues when the network returns`() = runBlocking {
        val e = env(listOf("a.jpg", "b.jpg"))
        val backend = DiskTreeBackend(e.thumbsRoot, serverId = null)
        val online = AtomicBoolean(false)
        val gen = RecursiveFolderThumbnailGenerator(
            e.store, backend, photoWorkers = 2, videoWorkers = 1,
            network = RecursiveThumbNetwork(isAvailable = { online.get() }, awaitAvailable = { while (!online.get()) delay(10) })
        )
        val job = scope.async { gen.run(listOf(backend.node(e.root))) }
        awaitTrue { gen.progress.value.status == RecursiveThumbStatus.WAITING_FOR_NETWORK }
        assertEquals(0, backend.decodedPaths.size)
        online.set(true)
        withTimeout(15_000) { job.await() }
        assertEquals(2, backend.decodedPaths.size)
    }

    private fun newManager(
        e: Env,
        backend: DiskTreeBackend,
        registry: UnifiedEditConversionRegistry,
        capture: (RecursiveFolderThumbnailGenerator) -> Unit
    ) = RecursiveThumbnailJobManager(
        scope = scope,
        registry = registry,
        publishIntervalMs = 10L,
        generatorFactory = { spec, control, _ ->
            RecursiveFolderThumbnailGenerator(
                store = e.store, backend = backend, options = spec.options, control = control,
                photoWorkers = 2, videoWorkers = 1, flushBatchSize = 5
            ).also(capture)
        }
    )

    private fun spec(e: Env, backend: DiskTreeBackend) = RecursiveThumbJobSpec(
        jobId = "recursive_thumbs:test", mountId = DiskTreeBackend.MOUNT, providerTypeName = "LOCAL_DIRECT",
        rootLabel = "Lib", roots = listOf(RecursiveThumbRoot(backend.path(e.root), "Lib")), options = RecursiveThumbOptions()
    )

    @Test
    fun `Tab 2 Pause then Resume continues from the last completed thumbnail`() = runBlocking {
        val names = (1..40).map { "img_%02d.jpg".format(it) }
        val e = env(names)
        val backend = DiskTreeBackend(e.thumbsRoot, decodeDelayMs = 20L)
        val registry = UnifiedEditConversionRegistry()
        val generator = AtomicReference<RecursiveFolderThumbnailGenerator?>(null)
        val manager = newManager(e, backend, registry) { generator.set(it) }
        val spec = spec(e, backend)
        manager.enqueue(spec)
        awaitTrue { backend.decodedPaths.size >= 6 }

        registry.pause(spec.jobId)
        awaitTrue { generator.get()?.progress?.value?.status == RecursiveThumbStatus.PAUSED }
        assertEquals(EditConversionJobState.PAUSED, registry.get(spec.jobId)?.state)
        val decodedAtPause = backend.decodedPaths.size
        val flushedAtPause = e.store.entryCountFor(backend, e.root)
        assertEquals("pause flushes every in-flight item to thumbs.1337db", decodedAtPause, flushedAtPause)
        delay(300)
        assertEquals("nothing decodes while paused", decodedAtPause, backend.decodedPaths.size)

        registry.resume(spec.jobId)
        awaitTrue { registry.get(spec.jobId)?.state == EditConversionJobState.COMPLETED }
        assertEquals("every file is decoded exactly once across pause/resume", 40, backend.decodedPaths.size)
        assertEquals(40, backend.decodedPaths.toSet().size)
        assertEquals(40, e.store.entryCountFor(backend, e.root))
        assertEquals(100, registry.get(spec.jobId)?.percent)
    }

    @Test
    fun `Tab 2 Cancel preserves flushed thumbnails and removes tmp artifacts`() = runBlocking {
        val names = (1..60).map { "img_%02d.jpg".format(it) }
        val e = env(names)
        val backend = DiskTreeBackend(e.thumbsRoot, decodeDelayMs = 20L)
        val registry = UnifiedEditConversionRegistry()
        val generator = AtomicReference<RecursiveFolderThumbnailGenerator?>(null)
        val manager = newManager(e, backend, registry) { generator.set(it) }
        val spec = spec(e, backend)
        manager.enqueue(spec)
        awaitTrue { backend.decodedPaths.size >= 8 }

        registry.pause(spec.jobId)
        awaitTrue { generator.get()?.progress?.value?.status == RecursiveThumbStatus.PAUSED }
        val flushed = e.store.entryCountFor(backend, e.root)
        assertTrue(flushed >= 8)
        val dbFile = e.store.dbFileFor(backend, e.root)!!
        val staleTmp = File(dbFile.parentFile, MirroredThumbDbStore.DB_TMP_FILE_NAME).also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(staleTmp.isFile)

        registry.cancel(spec.jobId)
        awaitTrue { registry.get(spec.jobId)?.state == EditConversionJobState.CANCELLED }
        assertFalse("cancel removes .tmp artifacts", staleTmp.exists())
        assertTrue(dbFile.isFile)
        assertEquals("all previously flushed thumbnails survive a cancel", flushed, e.store.entryCountFor(backend, e.root))
        assertTrue(backend.decodedPaths.size < 60)
        assertEquals(0, e.store.cachedIndexCount())
        assertTrue(manager.activeViews.value.isEmpty())
    }

    @Test
    fun `single-slot notification uses one null-tagged id and cancels on completion`() = runBlocking {
        val e = env(listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"))
        val backend = DiskTreeBackend(e.thumbsRoot, decodeDelayMs = 15L)
        val registry = UnifiedEditConversionRegistry()
        val clock = AtomicLong(1_000L)
        val events = CopyOnWriteArrayList<Triple<String?, Int, String>>()
        val cancelledIds = CopyOnWriteArrayList<Pair<String?, Int>>()
        val controller = EditConversionNotificationController(
            context = null,
            elapsedClockMs = { clock.addAndGet(600L) },
            throttleIntervalMs = 500L,
            notificationSink = object : EditConversionNotificationSink {
                override fun notify(
                    tag: String?, notificationId: Int, sessionId: String,
                    title: String, percent: Int, detail: String, isForeground: Boolean
                ) {
                    events += Triple(tag, notificationId, sessionId)
                }
                override fun cancel(tag: String?, notificationId: Int) {
                    cancelledIds += tag to notificationId
                }
            }
        )
        val manager = RecursiveThumbnailJobManager(
            scope = scope,
            registry = registry,
            publishIntervalMs = 10L,
            notificationController = controller,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(e.store, backend, spec.options, control, photoWorkers = 2, videoWorkers = 1, flushBatchSize = 2)
            }
        )
        val spec = spec(e, backend)
        val outcome = manager.runJob(spec)
        assertEquals(RecursiveThumbRunOutcome.COMPLETED, outcome)
        assertTrue("at least one notification update must emit", events.isNotEmpty())
        assertTrue("all notifications must have tag = null", events.all { it.first == null })
        val uniqueIds = events.map { it.second }.toSet()
        assertEquals("must reuse one notificationId (no duplicate 0% wrapper)", 1, uniqueIds.size)
        assertEquals(listOf(null to uniqueIds.first()), cancelledIds.toList())
    }

    @Test
    fun `saturated photo permit is handed to interactive waiter ahead of queued background work`() = runBlocking {
        val manager = SmbThumbnailPackManager(tmp.newFolder(), photoThumbPermits = 1, videoThumbPermits = 1)
        val order = CopyOnWriteArrayList<String>()
        val holderStarted = CompletableDeferred<Unit>()
        val releaseHolder = CompletableDeferred<Unit>()
        val holder = scope.async {
            withContext(BackgroundThumbWork()) {
                manager.withLanePermit(ThumbnailLane.PHOTO, 0L, "m", "/f", false) {
                    order += "A"
                    holderStarted.complete(Unit)
                    releaseHolder.await()
                }
            }
        }
        withTimeout(5_000) { holderStarted.await() }
        val queuedBackground = scope.async {
            withContext(BackgroundThumbWork()) {
                manager.withLanePermit(ThumbnailLane.PHOTO, 0L, "m", "/f", false) {
                    order += "B"
                }
            }
        }
        delay(60)
        val interactive = scope.async {
            manager.withLanePermit(ThumbnailLane.PHOTO, 0L, "m", "/f", false) {
                order += "C"
            }
        }
        awaitTrue { manager.hasInteractiveWaiters(ThumbnailLane.PHOTO) }
        releaseHolder.complete(Unit)
        withTimeout(5_000) {
            holder.await()
            interactive.await()
            queuedBackground.await()
        }
        assertEquals(listOf("A", "C", "B"), order.toList())
    }

    @Test
    fun `FGS timeout checkpoint flushes in-RAM batch while user cancel discards un-flushed items`() = runBlocking {
        // 1. FGS timeout (isExternalUserCancel = false): flushes decoded items & marks DELAYED/FGS_TIMEOUT_CHECKPOINT
        val e1 = env(listOf("f1.jpg", "f2.jpg", "f3.jpg", "f4.jpg"))
        val gate1 = CompletableDeferred<Unit>()
        val block1 = CompletableDeferred<Unit>()
        val backend1 = DiskTreeBackend(e1.thumbsRoot, beforeDecode = { n ->
            if (n.name == "f4.jpg") { gate1.complete(Unit); block1.await() }
        })
        val reg1 = UnifiedEditConversionRegistry()
        val mgr1 = RecursiveThumbnailJobManager(
            scope = scope,
            registry = reg1,
            publishIntervalMs = 10L,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(e1.store, backend1, spec.options, control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 50)
            }
        )
        val spec1 = spec(e1, backend1).copy(jobId = "recursive_thumbs:ckpt")
        val run1 = scope.async { mgr1.runJob(spec1, isExternalUserCancel = { false }) }
        try {
            withTimeout(10_000) { gate1.await() }
        } catch (t: Throwable) {
            block1.complete(Unit)
            throw AssertionError("gate1 wait failed; decoded=${backend1.decodedPaths} item=${reg1.get(spec1.jobId)}", t)
        }
        run1.cancel()
        runCatching { run1.await() }
        awaitTrue { reg1.get(spec1.jobId)?.state == EditConversionJobState.DELAYED }
        assertEquals(EditConversionDelayReason.FGS_TIMEOUT_CHECKPOINT, reg1.get(spec1.jobId)?.delayReason)
        assertEquals("FGS timeout must flush the 3 completed items", 3, e1.store.entryCountFor(backend1, e1.root))

        // 2. User cancel (isExternalUserCancel = true): drops un-flushed batch & marks CANCELLED
        val e2 = env(listOf("u1.jpg", "u2.jpg", "u3.jpg", "u4.jpg"))
        val gate2 = CompletableDeferred<Unit>()
        val block2 = CompletableDeferred<Unit>()
        val backend2 = DiskTreeBackend(e2.thumbsRoot, beforeDecode = { n ->
            if (n.name == "u4.jpg") { gate2.complete(Unit); block2.await() }
        })
        val reg2 = UnifiedEditConversionRegistry()
        val mgr2 = RecursiveThumbnailJobManager(
            scope = scope,
            registry = reg2,
            publishIntervalMs = 10L,
            generatorFactory = { spec, control, _ ->
                RecursiveFolderThumbnailGenerator(e2.store, backend2, spec.options, control, photoWorkers = 1, videoWorkers = 0, flushBatchSize = 50)
            }
        )
        val externalCancel = AtomicBoolean(false)
        val spec2 = spec(e2, backend2).copy(jobId = "recursive_thumbs:usercancel")
        val run2 = scope.async { mgr2.runJob(spec2, isExternalUserCancel = { externalCancel.get() }) }
        try {
            withTimeout(10_000) { gate2.await() }
        } catch (t: Throwable) {
            block2.complete(Unit)
            throw AssertionError("gate2 wait failed; decoded=${backend2.decodedPaths} item=${reg2.get(spec2.jobId)}", t)
        }
        externalCancel.set(true)
        run2.cancel()
        runCatching { run2.await() }
        awaitTrue { reg2.get(spec2.jobId)?.state == EditConversionJobState.CANCELLED }
        assertEquals("user cancel must discard un-flushed items", 0, e2.store.entryCountFor(backend2, e2.root))
    }
}
