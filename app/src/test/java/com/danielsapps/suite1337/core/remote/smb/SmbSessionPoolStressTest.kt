package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.testing.StressSupport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * 16-thread stress suite for [SmbSessionPool]. The pool runs against [FakeSmbNetwork], an in-memory
 * transport with configurable connect latency, dropped sessions and stale-handle errors, so every
 * test can assert the invariants that matter in production: single-flight reconnects, no leaked
 * handles, no double close, no use-after-close, and no deadlocks (each test is bounded by
 * [StressSupport.DEFAULT_TIMEOUT_SECONDS]).
 */
class SmbSessionPoolStressTest {

    private val clock = AtomicLong(1_000_000L)

    private val config = RemoteServiceConfig(
        serviceId = RemoteServiceId.SMB,
        isEnabled = true,
        username = "tester",
        password = "pool-stress-secret"
    )

    private fun specFor(share: String = "media") =
        SmbEndpointSpec(host = "nas.test", port = 445, shareName = share, rootSubPath = "")

    private fun newPool(network: FakeSmbNetwork, idleTtlMs: Long = 60_000L) = SmbSessionPool(
        securityProvider = HybridHardwareAesSecurityProvider(),
        idleTtlMs = idleTtlMs,
        clockMs = { clock.get() },
        transportFactory = network
    )

    private fun assertNoLeaksAfterTeardown(pool: SmbSessionPool, network: FakeSmbNetwork) {
        pool.evictAll()
        assertEquals("leaked live handles", 0, network.liveHandleCount)
        assertEquals("opened vs closed handles", network.opened.get(), network.closed.get())
        assertEquals("handles closed twice", 0, network.doubleCloses.get())
        assertEquals("handles used after close", 0, network.useAfterClose.get())
        assertEquals(0, pool.activePoolCount())
    }

    @Test
    fun `sixteen threads share one warm connection and the first connect is single-flight`() {
        val network = FakeSmbNetwork().apply { connectLatencyMs = 25L }
        val pool = newPool(network)
        val iterations = 150

        StressSupport.runOnThreads {
            runBlocking {
                repeat(iterations) {
                    pool.acquire(specFor(), config, isLocalTier = false).use { lease ->
                        network.simulateRead(lease)
                    }
                }
            }
        }

        assertEquals("one connect for 2400 acquires", 1, network.connectAttempts.get())
        assertEquals(1, network.opened.get())
        assertEquals(1, network.maxConcurrentConnectsForOneKey.get())
        assertEquals(1, pool.activePoolCount())
        assertNoLeaksAfterTeardown(pool, network)
    }

    @Test
    fun `dropped sessions and stale handles are evicted and recovered without leaking handles`() {
        val network = FakeSmbNetwork().apply { connectLatencyMs = 2L }
        val pool = newPool(network)
        val perWorker = 120
        val completed = AtomicInteger(0)
        val stop = AtomicBoolean(false)
        val forcedMidRunDrop = AtomicBoolean(false)
        val chaos = thread(name = "smb-chaos", isDaemon = true) {
            while (!stop.get()) {
                Thread.sleep(4L)
                network.dropAllSessions()
            }
        }

        try {
            StressSupport.runOnThreads {
                runBlocking {
                    repeat(perWorker) {
                        var attempts = 0
                        while (true) {
                            val lease = pool.acquire(specFor(), config, isLocalTier = false)
                            try {
                                network.simulateRead(lease)
                                val doneNow = completed.incrementAndGet()
                                if (doneNow >= StressSupport.STRESS_THREADS * (perWorker / 2) &&
                                    forcedMidRunDrop.compareAndSet(false, true)
                                ) {
                                    network.dropAllSessions()
                                }
                                break
                            } catch (_: IOException) {
                                // Same recovery the storage client uses: poison the lease, then reconnect.
                                lease.invalidate()
                                check(++attempts <= 200) { "pool never recovered from dropped sessions" }
                            } finally {
                                lease.close()
                            }
                        }
                    }
                }
            }
        } finally {
            stop.set(true)
            chaos.join(5_000L)
        }

        assertEquals(StressSupport.STRESS_THREADS * perWorker, completed.get())
        assertTrue("expected reconnects after drops, opened=${network.opened.get()}", network.opened.get() > 1)
        assertEquals("reconnects for one key must never overlap", 1, network.maxConcurrentConnectsForOneKey.get())
        assertNoLeaksAfterTeardown(pool, network)
    }

    @Test
    fun `sixteen simultaneous acquires after a drop trigger exactly one reconnect`() {
        val network = FakeSmbNetwork().apply { connectLatencyMs = 30L }
        val pool = newPool(network)
        runBlocking { pool.acquire(specFor(), config, isLocalTier = false).close() }
        assertEquals(1, network.opened.get())

        network.dropAllSessions()
        val attemptsBefore = network.connectAttempts.get()

        StressSupport.runOnThreads {
            runBlocking {
                pool.acquire(specFor(), config, isLocalTier = false).use { lease ->
                    network.simulateRead(lease)
                }
            }
        }

        assertEquals("reconnect must be single-flight", 1, network.connectAttempts.get() - attemptsBefore)
        assertEquals(2, network.opened.get())
        assertEquals("dead handle must be torn down on eviction", 1, network.closed.get())
        assertEquals(1, network.liveHandleCount)
        assertNoLeaksAfterTeardown(pool, network)
    }

    @Test
    fun `concurrent idle teardown closes each idle connection once and spares leased ones`() {
        val network = FakeSmbNetwork()
        val pool = newPool(network, idleTtlMs = 10_000L)
        val held = runBlocking { pool.acquire(specFor("held"), config, isLocalTier = false) }

        // One connection per worker, each released straight away so all 16 go idle.
        StressSupport.runOnThreads { worker ->
            runBlocking {
                pool.acquire(specFor("share$worker"), config, isLocalTier = false).use { lease ->
                    network.simulateRead(lease)
                }
            }
        }
        assertEquals(StressSupport.STRESS_THREADS + 1, pool.activePoolCount())

        clock.addAndGet(20_000L)
        val closedTotal = AtomicInteger(0)
        StressSupport.runOnThreads {
            closedTotal.addAndGet(pool.evictIdleConnections())
        }

        assertEquals("each idle connection torn down exactly once", StressSupport.STRESS_THREADS, closedTotal.get())
        assertEquals("leased connection must survive idle eviction", 1, pool.activePoolCount())
        assertEquals(1, network.liveHandleCount)
        network.simulateRead(held)

        held.close()
        clock.addAndGet(20_000L)
        assertEquals(1, pool.evictIdleConnections())
        assertEquals(0, network.liveHandleCount)
        assertNoLeaksAfterTeardown(pool, network)
    }

    @Test
    fun `refused connects surface to exactly one caller each and never wedge the pool`() {
        val network = FakeSmbNetwork().apply {
            connectLatencyMs = 3L
            failNextConnects.set(5)
        }
        val pool = newPool(network)
        val perWorker = 20
        val ok = AtomicInteger(0)
        val refused = AtomicInteger(0)

        StressSupport.runOnThreads {
            runBlocking {
                repeat(perWorker) {
                    try {
                        pool.acquire(specFor(), config, isLocalTier = false).use { lease ->
                            network.simulateRead(lease)
                        }
                        ok.incrementAndGet()
                    } catch (_: IOException) {
                        refused.incrementAndGet()
                    }
                }
            }
        }

        assertEquals(5, refused.get())
        assertEquals(StressSupport.STRESS_THREADS * perWorker - 5, ok.get())
        assertEquals("failed connects must not leave handles behind", 1, network.opened.get())
        assertEquals(1, network.maxConcurrentConnectsForOneKey.get())
        assertNoLeaksAfterTeardown(pool, network)
    }

    @Test
    fun `credential churn on one share keeps lease reference counts exact`() {
        val network = FakeSmbNetwork().apply { connectLatencyMs = 1L }
        val pool = newPool(network)
        val configs = listOf(config, config.copy(password = "rotated-secret"))
        val perWorker = 80
        val completed = AtomicInteger(0)

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(perWorker) { i ->
                    val cfg = configs[(worker + i) % configs.size]
                    pool.acquire(specFor(), cfg, isLocalTier = false).use { lease ->
                        network.simulateRead(lease)
                        completed.incrementAndGet()
                    }
                }
            }
        }

        assertEquals(StressSupport.STRESS_THREADS * perWorker, completed.get())
        assertEquals("handles closed under an active lease", 0, network.useAfterClose.get())
        assertTrue("churn should have reconnected, opened=${network.opened.get()}", network.opened.get() >= 2)
        assertNoLeaksAfterTeardown(pool, network)
    }
}
