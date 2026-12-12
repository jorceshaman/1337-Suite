package com.danielsapps.suite1337.core.ai.local

import com.danielsapps.suite1337.testing.StressSupport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OnnxModelDownloadQueueGateTest {

    private class ConcurrencyProbe {
        val current = AtomicInteger(0)
        val peak = AtomicInteger(0)
        fun enter() {
            val now = current.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
        }
        fun exit() { current.decrementAndGet() }
    }

    @Test
    fun `never more than two distinct downloads run at once and every one completes`() {
        val pool = StressSupport.newPool(namePrefix = "gate")
        try {
            runBlocking(StressSupport.dispatcherOf(pool)) {
                val probe = ConcurrencyProbe()
                withTimeout(30_000) {
                    (1..24).map { i ->
                        async {
                            OnnxModelDownloadQueueGate.withSlot("model-$i") {
                                probe.enter()
                                delay(5)
                                probe.exit()
                            }
                        }
                    }.awaitAll()
                }
                assertTrue("peak concurrency ${probe.peak.get()} exceeded the 2-download ceiling", probe.peak.get() <= 2)
                assertEquals(0, OnnxModelDownloadQueueGate.activeCountForTest())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * WorkManager `REPLACE` re-enqueues the same model id while the cancelled worker is still unwinding. The gate used to
     * key slots by model id, so duplicates skipped the queue entirely and the ceiling was exceeded.
     */
    @Test
    fun `duplicate model ids queue behind the ceiling instead of bypassing it`() {
        val pool = StressSupport.newPool(namePrefix = "gate-dup")
        try {
            runBlocking(StressSupport.dispatcherOf(pool)) {
                val probe = ConcurrencyProbe()
                withTimeout(30_000) {
                    (1..12).map {
                        async {
                            OnnxModelDownloadQueueGate.withSlot("same-model") {
                                probe.enter()
                                delay(5)
                                probe.exit()
                            }
                        }
                    }.awaitAll()
                }
                assertTrue("duplicates ran ${probe.peak.get()} at once", probe.peak.get() <= 2)
                assertEquals(0, OnnxModelDownloadQueueGate.activeCountForTest())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `cancelling queued and running downloads releases every slot`() {
        val pool = StressSupport.newPool(namePrefix = "gate-cancel")
        try {
            runBlocking(StressSupport.dispatcherOf(pool)) {
                val gateOpen = CompletableDeferred<Unit>()
                val running = AtomicInteger(0)
                val jobs: List<Job> = (1..8).map { i ->
                    launch {
                        OnnxModelDownloadQueueGate.withSlot("cancel-$i") {
                            running.incrementAndGet()
                            gateOpen.await()
                        }
                    }
                }
                withTimeout(10_000) { while (running.get() < 2) delay(2) }
                assertEquals("only two may hold a slot", 2, running.get())

                jobs.forEach { it.cancelAndJoin() }
                assertEquals("cancelled workers leaked a slot", 0, OnnxModelDownloadQueueGate.activeCountForTest())
                assertTrue(OnnxModelDownloadQueueGate.queuePositionsFlow.value.isEmpty())

                // The gate must still be fully usable (two fresh downloads run concurrently).
                val probe = ConcurrencyProbe()
                withTimeout(10_000) {
                    (1..4).map { i ->
                        async {
                            OnnxModelDownloadQueueGate.withSlot("after-$i") {
                                probe.enter(); delay(20); probe.exit()
                            }
                        }
                    }.awaitAll()
                }
                assertEquals(2, probe.peak.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
