package com.danielsapps.suite1337.core.remote.policy

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.testing.StressSupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Real-thread lane-limit (semaphore) enforcement for [ServiceTransferPolicy]. */
class ServiceTransferPolicyStressTest {

    private class LaneProbe {
        private val inFlight = AtomicInteger(0)
        val maxObserved = AtomicInteger(0)
        val completed = AtomicInteger(0)

        suspend fun enter() {
            val now = inFlight.incrementAndGet()
            maxObserved.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            // Hold the lane briefly so overlapping transfers actually collide.
            delay(2L)
            inFlight.decrementAndGet()
            completed.incrementAndGet()
        }
    }

    @Test
    fun `drive upload, immich small and large upload and per-host smb lanes never exceed their slot limits`() {
        val policy = ServiceTransferPolicy()
        val drive = LaneProbe()
        val immichSmall = LaneProbe()
        val immichLarge = LaneProbe()
        val smbByHost = ConcurrentHashMap<String, LaneProbe>()
        val perWorker = 40

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(perWorker) { i ->
                    when ((worker + i) % 4) {
                        0 -> policy.withTransferPermit(RemoteServiceId.GOOGLE_DRIVE, TransferDirection.UPLOAD) { drive.enter() }
                        1 -> policy.withTransferPermit(
                            RemoteServiceId.IMMICH, TransferDirection.UPLOAD, sizeBytes = 1L * 1024L * 1024L
                        ) { immichSmall.enter() }
                        2 -> policy.withTransferPermit(
                            RemoteServiceId.IMMICH, TransferDirection.UPLOAD,
                            sizeBytes = ServiceTransferPolicy.IMMICH_LARGE_THRESHOLD_BYTES
                        ) { immichLarge.enter() }
                        else -> {
                            val host = "smb://nas-${worker % 2}/share"
                            val probe = smbByHost.getOrPut(host) { LaneProbe() }
                            policy.withTransferPermit(
                                RemoteServiceId.SMB, TransferDirection.DOWNLOAD, sessionKey = host
                            ) { probe.enter() }
                        }
                    }
                }
            }
        }

        assertTrue("drive upload lane exceeded: ${drive.maxObserved.get()}", drive.maxObserved.get() <= ServiceTransferPolicy.DRIVE_UPLOAD_SLOTS)
        assertTrue("immich small lane exceeded: ${immichSmall.maxObserved.get()}", immichSmall.maxObserved.get() <= ServiceTransferPolicy.IMMICH_SMALL_UPLOAD_SLOTS)
        assertEquals("immich >=50MB must be strictly serial", 1, immichLarge.maxObserved.get())
        smbByHost.forEach { (host, probe) ->
            assertTrue("smb session lane exceeded for $host: ${probe.maxObserved.get()}", probe.maxObserved.get() <= ServiceTransferPolicy.SMB_SESSION_SLOTS)
        }
        val totalExpected = StressSupport.STRESS_THREADS * perWorker
        val totalDone = drive.completed.get() + immichSmall.completed.get() + immichLarge.completed.get() +
            smbByHost.values.sumOf { it.completed.get() }
        assertEquals(totalExpected, totalDone)
    }

    @Test
    fun `cancelling queued and running transfers never leaks a permit or leaves the active slot gauge non-zero`() {
        val policy = ServiceTransferPolicy()
        val liveJobs = ConcurrentHashMap.newKeySet<Job>()

        StressSupport.runOnThreads { worker ->
            runBlocking {
                val scope = CoroutineScope(Job())
                repeat(30) { i ->
                    val job = scope.launch {
                        try {
                            policy.withTransferPermit(RemoteServiceId.GOOGLE_DRIVE, TransferDirection.UPLOAD) {
                                delay(5L)
                            }
                        } catch (_: CancellationException) {
                            // expected for cancelled waiters / holders
                        }
                    }
                    liveJobs += job
                    // Cancel roughly half of them at arbitrary points: queued, holding, or releasing.
                    if ((worker + i) % 2 == 0) job.cancel()
                }
                scope.coroutineContext[Job]!!.children.toList().forEach { it.join() }
            }
        }

        // Both Drive upload slots must still be acquirable after the storm...
        runBlocking {
            withTimeout(5_000L) {
                val a = policy.acquirePermit(RemoteServiceId.GOOGLE_DRIVE, TransferDirection.UPLOAD)
                val b = policy.acquirePermit(RemoteServiceId.GOOGLE_DRIVE, TransferDirection.UPLOAD)
                assertEquals(ServiceTransferPolicy.DRIVE_UPLOAD_SLOTS, policy.activeSlotsFlow.value[RemoteServiceId.GOOGLE_DRIVE]!!.activeSlots)
                a.close()
                b.close()
            }
        }
        // ...and the gauge must return to zero.
        assertEquals(0, policy.activeSlotsFlow.value[RemoteServiceId.GOOGLE_DRIVE]!!.activeSlots)
    }
}
