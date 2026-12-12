package com.danielsapps.suite1337.core.ai.local

import android.content.ComponentCallbacks2
import com.danielsapps.suite1337.testing.FakeOnnxRuntimeBackend
import com.danielsapps.suite1337.testing.FakeOnnxSession
import com.danielsapps.suite1337.testing.StressSupport
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real-thread (16 OS threads, barrier-released) stress tests for [OnnxSessionLeaseManager]
 * reference counting, eviction and session-in-use safety.
 */
class OnnxSessionLeaseManagerStressTest {

    private lateinit var tempDir: File
    private lateinit var models: List<File>

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("suite1337_onnx_stress").toFile()
        models = (0 until 4).map { i ->
            File(tempDir, "model_$i.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, i.toByte())) }
        }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `screen lease reference counting stays exact when closed concurrently and double-closed`() {
        val manager = OnnxSessionLeaseManager(
            runtimeBackend = FakeOnnxRuntimeBackend(),
            defaultIdleTtlMs = 60_000L
        )
        val perThread = 500
        val leases = ConcurrentLinkedQueue<OnnxSessionLeaseManager.OnnxLease>()

        StressSupport.runOnThreads { _ ->
            repeat(perThread) { leases += manager.acquireScreenLease("stress-screen", idleTtlMs = 60_000L) }
        }
        assertEquals(StressSupport.STRESS_THREADS * perThread, manager.activeLeaseCount)

        val snapshot = leases.toList()
        val negativeSeen = AtomicInteger(0)
        // Every lease is closed by two different threads at the same time: close() must be idempotent.
        StressSupport.runOnThreads { index ->
            val half = if (index % 2 == 0) snapshot else snapshot.asReversed()
            half.forEach { lease ->
                lease.close()
                if (manager.activeLeaseCount < 0) negativeSeen.incrementAndGet()
            }
        }
        assertEquals(0, negativeSeen.get())
        assertEquals(0, manager.activeLeaseCount)
    }

    @Test
    fun `sessions are never closed while an inference block is running and every session is closed exactly once`() {
        val backend = FakeOnnxRuntimeBackend()
        val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 60_000L)
        val closedWhileInUse = AtomicInteger(0)
        val inferences = AtomicInteger(0)
        val slots = listOf(
            OnnxSessionLeaseManager.SLOT_PRIMARY,
            OnnxSessionLeaseManager.SLOT_SECONDARY,
            OnnxSessionLeaseManager.SLOT_TERTIARY
        )

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(150) { iteration ->
                    when ((worker + iteration) % 6) {
                        0 -> manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                        1 -> manager.evictAllNow("stress_manual")
                        2 -> manager.acquireScreenLease("stress-$worker").close()
                        3 -> manager.withQueueLease("stress-queue-$worker", evictOnDrain = iteration % 2 == 0) {
                            manager.withHandleSession(models[iteration % models.size], slots[iteration % slots.size]) { _, session, _ ->
                                if ((session as FakeOnnxSession).closed.get()) closedWhileInUse.incrementAndGet()
                                inferences.incrementAndGet()
                            }
                        }
                        else -> manager.withHandleSession(
                            models[(worker + iteration) % models.size],
                            slots[iteration % slots.size]
                        ) { _, session, _ ->
                            if ((session as FakeOnnxSession).closed.get()) closedWhileInUse.incrementAndGet()
                            // Yield so evictions have a chance to interleave with in-flight inference.
                            Thread.yield()
                            if ((session as FakeOnnxSession).closed.get()) closedWhileInUse.incrementAndGet()
                            inferences.incrementAndGet()
                        }
                    }
                }
            }
        }

        assertEquals("session closed under a running inference", 0, closedWhileInUse.get())
        assertTrue("stress workload ran no inferences", inferences.get() > 0)

        runBlocking { manager.evictAllNow("stress_final") }
        assertEquals(0, manager.warmSessionCount)
        assertEquals(0, manager.activeLeaseCount)
        assertTrue(
            "leaked sessions: ${backend.openSessions().map { it.modelPath }}",
            backend.openSessions().isEmpty()
        )
        backend.createdSessions.forEach { session ->
            assertTrue("double-closed session for ${session.modelPath}", session.closeCalls.get() <= 1)
        }
    }

    @Test
    fun `concurrent first use of one model creates a single session and respects the three-slot residency cap`() {
        val backend = FakeOnnxRuntimeBackend(createDelayMs = 25L)
        val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 60_000L)

        StressSupport.runOnThreads { _ ->
            runBlocking {
                manager.withHandleSession(models[0]) { _, _, _ -> Unit }
            }
        }
        assertEquals("racing first-use must share one session", 1, backend.createdSessions.size)
        assertEquals(1, manager.warmSessionCount)

        // Different models on different slots can never push residency over MAX_RESIDENT_SLOTS.
        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(20) { i ->
                    manager.withHandleSession(
                        models[(worker + i) % models.size],
                        listOf("primary", "secondary", "tertiary", "quaternary")[(worker + i) % 4]
                    ) { _, _, _ -> Unit }
                    assertTrue(manager.warmSessionCount <= OnnxSessionLeaseManager.MAX_RESIDENT_SLOTS)
                }
            }
        }
        assertFalse(manager.warmSessionCount > OnnxSessionLeaseManager.MAX_RESIDENT_SLOTS)
        runBlocking { manager.evictAllNow("done") }
        assertTrue(backend.openSessions().isEmpty())
    }
}
