package com.danielsapps.suite1337.core.scheduler

import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.TransferDirection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MultiLaneJobSchedulerAndPipelineTest {

    @Test
    fun `four independent resource lanes execute concurrently without blocking unrelated lanes`() = runBlocking {
        withTimeout(10_000L) {
            val policy = ServiceTransferPolicy()
            val ramGate = AvailableRamGate(
                snapshotProvider = {
                    MemorySnapshot(
                        availableSystemRamMb = 4_096L,
                        totalSystemRamMb = 8_192L,
                        jvmFreeHeapMb = 256L,
                        isSystemLowMemory = false
                    )
                }
            )
            val scheduler = MultiLaneJobScheduler(policy, ramGate)

            val heavyStarted = CompletableDeferred<Unit>()
            val peersFinished = CompletableDeferred<Unit>()
            val completedLanes = Collections.synchronizedSet(HashSet<ResourceLane>())

            coroutineScope {
                val heavyJob = launch(Dispatchers.Default) {
                    scheduler.withLocalComputePermit(
                        kind = LocalComputeKind.ONNX_HEAVY_TILED,
                        priority = JobPriority.NORMAL,
                        label = "Heavy ONNX"
                    ) {
                        heavyStarted.complete(Unit)
                        peersFinished.await()
                        completedLanes += ResourceLane.HEAVY_LOCAL_COMPUTE
                    }
                }

                heavyStarted.await()

                val diskJob = async(Dispatchers.Default) {
                    scheduler.withDiskIoPermit(label = "Zip Extract") {
                        completedLanes += ResourceLane.DISK_ARCHIVE_IO
                    }
                }
                val netJob = async(Dispatchers.Default) {
                    scheduler.withNetworkPermit(
                        serviceId = RemoteServiceId.GOOGLE_DRIVE,
                        direction = TransferDirection.UPLOAD
                    ) {
                        completedLanes += ResourceLane.NETWORK_TRANSFER
                    }
                }
                val remoteAiJob = async(Dispatchers.Default) {
                    scheduler.withRemoteAiPermit(
                        serviceId = RemoteServiceId.IOPAINT
                    ) {
                        completedLanes += ResourceLane.REMOTE_AI
                    }
                }

                diskJob.await()
                netJob.await()
                remoteAiJob.await()

                // All three unrelated lanes finished while HEAVY_LOCAL_COMPUTE remained blocked on peersFinished.
                assertEquals(
                    setOf(ResourceLane.DISK_ARCHIVE_IO, ResourceLane.NETWORK_TRANSFER, ResourceLane.REMOTE_AI),
                    completedLanes
                )
                peersFinished.complete(Unit)
                heavyJob.join()
            }

            assertEquals(ResourceLane.entries.toSet(), completedLanes)
        }
    }

    @Test
    fun `available ram gate serializes heavy jobs, orders waiters by priority, and gates light tasks by headroom`() = runBlocking {
        withTimeout(10_000L) {
            var currentSnapshot = MemorySnapshot(
                availableSystemRamMb = 4_096L,
                totalSystemRamMb = 8_192L,
                jvmFreeHeapMb = 256L,
                isSystemLowMemory = false
            )
            val gate = AvailableRamGate(snapshotProvider = { currentSnapshot })

            // 1. Heavy ONNX / FFmpeg never overlap and dispatch STRICT priority order.
            val activeHeavy = AtomicInteger(0)
            val maxHeavyObserved = AtomicInteger(0)
            val blocker = CompletableDeferred<Unit>()
            val blockerEntered = CompletableDeferred<Unit>()
            val dispatchOrder = Collections.synchronizedList(mutableListOf<JobPriority>())

            coroutineScope {
                val first = launch(Dispatchers.Default) {
                    gate.withComputePermit(LocalComputeKind.ONNX_HEAVY_TILED, JobPriority.NORMAL, label = "Initial Heavy") {
                        val cur = activeHeavy.incrementAndGet()
                        maxHeavyObserved.accumulateAndGet(cur, ::maxOf)
                        blockerEntered.complete(Unit)
                        blocker.await()
                        activeHeavy.decrementAndGet()
                    }
                }
                blockerEntered.await()

                val lowWaiter = launch(Dispatchers.Default) {
                    gate.withComputePermit(LocalComputeKind.FFMPEG_HEAVY_VIDEO, JobPriority.LOW_BACKGROUND, label = "Low") {
                        val cur = activeHeavy.incrementAndGet()
                        maxHeavyObserved.accumulateAndGet(cur, ::maxOf)
                        dispatchOrder += JobPriority.LOW_BACKGROUND
                        delay(15L)
                        activeHeavy.decrementAndGet()
                    }
                }
                val normalWaiter = launch(Dispatchers.Default) {
                    delay(10L)
                    gate.withComputePermit(LocalComputeKind.FFMPEG_HEAVY_VIDEO, JobPriority.NORMAL, label = "Normal") {
                        val cur = activeHeavy.incrementAndGet()
                        maxHeavyObserved.accumulateAndGet(cur, ::maxOf)
                        dispatchOrder += JobPriority.NORMAL
                        delay(15L)
                        activeHeavy.decrementAndGet()
                    }
                }
                val interactiveWaiter = launch(Dispatchers.Default) {
                    delay(20L)
                    gate.withComputePermit(LocalComputeKind.ONNX_HEAVY_TILED, JobPriority.INTERACTIVE, label = "Interactive") {
                        val cur = activeHeavy.incrementAndGet()
                        maxHeavyObserved.accumulateAndGet(cur, ::maxOf)
                        dispatchOrder += JobPriority.INTERACTIVE
                        delay(15L)
                        activeHeavy.decrementAndGet()
                    }
                }

                while (gate.stateFlow.value.waitingCount < 3) {
                    delay(10L)
                }
                blocker.complete(Unit)
                first.join()
                lowWaiter.join()
                normalWaiter.join()
                interactiveWaiter.join()
            }

            assertEquals(1, maxHeavyObserved.get())
            assertEquals(
                listOf(JobPriority.INTERACTIVE, JobPriority.NORMAL, JobPriority.LOW_BACKGROUND),
                dispatchOrder
            )

            // 2. Light audio/remux runs alongside heavy pass when RAM headroom is ample, but defers when tight/lowMemory.
            val heavyHold = CompletableDeferred<Unit>()
            val heavyReady = CompletableDeferred<Unit>()
            coroutineScope {
                val heavy = launch(Dispatchers.Default) {
                    gate.withComputePermit(LocalComputeKind.ONNX_HEAVY_TILED, JobPriority.NORMAL, estimatedRamMb = 640L) {
                        heavyReady.complete(Unit)
                        heavyHold.await()
                    }
                }
                heavyReady.await()

                val lightAmple = async(Dispatchers.Default) {
                    gate.withComputePermit(LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX, JobPriority.NORMAL, estimatedRamMb = 128L) {
                        "ran_concurrently"
                    }
                }
                assertEquals("ran_concurrently", lightAmple.await())

                // Tighten RAM below (640 + 128 + 512) and check light task waits for heavy completion.
                currentSnapshot = MemorySnapshot(
                    availableSystemRamMb = 700L,
                    totalSystemRamMb = 2_048L,
                    jvmFreeHeapMb = 64L,
                    isSystemLowMemory = true
                )
                val lightBlocked = async(Dispatchers.Default) {
                    gate.withComputePermit(LocalComputeKind.MEDIA_LIGHT_AUDIO_REMUX, JobPriority.NORMAL, estimatedRamMb = 128L) {
                        "ran_after_heavy"
                    }
                }
                delay(60L)
                assertFalse(lightBlocked.isCompleted)

                heavyHold.complete(Unit)
                heavy.join()
                assertEquals("ran_after_heavy", lightBlocked.await())
            }
        }
    }

    @Test
    fun `service transfer policy reentrant permit context avoids self-deadlock on 1_1 GPU slot`() = runBlocking {
        withTimeout(5_000L) {
            val policy = ServiceTransferPolicy()
            val result = policy.withTransferPermit(
                serviceId = RemoteServiceId.IOPAINT,
                direction = TransferDirection.AI_REQUEST,
                sessionKey = "http://192.168.1.50:8080"
            ) {
                policy.withTransferPermit(
                    serviceId = RemoteServiceId.IOPAINT,
                    direction = TransferDirection.AI_REQUEST,
                    sessionKey = "http://192.168.1.50:8080"
                ) {
                    "reentered_cleanly"
                }
            }
            assertEquals("reentered_cleanly", result)
        }
    }

    @Test
    fun `three-stage pipeline overlaps prefetch compute commit and isolates failing items`() = runBlocking {
        withTimeout(10_000L) {
            val items = listOf("img0", "img1_fail", "img2", "img3")
            val stage1PrefetchedSecond = CompletableDeferred<Unit>()
            val stage2StartedFirst = CompletableDeferred<Unit>()
            val cleanedPrepared = Collections.synchronizedList(mutableListOf<String>())
            val erroredItems = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
            val completedOutputs = ConcurrentHashMap<String, String>()

            CrossStagePipeline.executeThreeStage(
                items = items,
                prefetchBuffer = 1,
                commitBuffer = 1,
                cleanupPrepared = { prepared: String -> cleanedPrepared += prepared },
                stage1Prefetch = { idx, item ->
                    if (idx == 1) {
                        // Wait until item 0 enters Stage 2 to verify Stage 1 prefetches item 1 concurrently.
                        stage2StartedFirst.await()
                        stage1PrefetchedSecond.complete(Unit)
                    }
                    "decoded:$item"
                },
                stage2Execute = { idx, item, prepared ->
                    if (idx == 0) {
                        stage2StartedFirst.complete(Unit)
                        stage1PrefetchedSecond.await()
                    }
                    if (item == "img1_fail") {
                        error("Simulated NPU tensor error on $item")
                    }
                    "computed:$prepared"
                },
                stage3Commit = { _, item, computed ->
                    "exported:$item($computed)"
                },
                onItemError = { _, item, stage, _ ->
                    erroredItems += (item to stage)
                },
                onItemCompleted = { _, item, output ->
                    completedOutputs[item] = output
                }
            )

            assertEquals(listOf("img1_fail" to 2), erroredItems)
            assertTrue("decoded:img1_fail" in cleanedPrepared)
            assertEquals(3, completedOutputs.size)
            assertTrue(completedOutputs.containsKey("img0"))
            assertTrue(completedOutputs.containsKey("img2"))
            assertTrue(completedOutputs.containsKey("img3"))
            assertFalse(completedOutputs.containsKey("img1_fail"))
        }
    }
}
