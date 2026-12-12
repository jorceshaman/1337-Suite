package com.danielsapps.suite1337.core.explorer.thumbs

import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplorerThumbnailProgressTest {

    private class FakeClock(var now: Long = 1_000L) : () -> Long {
        override fun invoke(): Long = now
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun hub(clock: FakeClock, holdMs: Long = 40L) =
        ExplorerThumbnailProgressHub(scope, clock, throttleMs = 150L, completionHoldMs = holdMs)

    @Test
    fun `fully cached warm folder stays IDLE with zero progress chrome`() {
        val clock = FakeClock()
        val hub = hub(clock)
        val sink = hub.openSession("tab1", totalEligible = 500)
        clock.now += 20
        sink.onSeeding(500)
        sink.onPlanned(alreadyCachedCount = 500) // missingCount == 0
        sink.onItemsProcessed()
        sink.onSweepComplete()
        assertTrue(hub.states.value.isEmpty())
    }

    @Test
    fun `thumbnails OFF or no eligible items never leave IDLE`() {
        val clock = FakeClock()
        val hub = hub(clock)
        val sink = hub.openSession("tab1", totalEligible = 0)
        clock.now += 500
        sink.onSeeding(0)
        sink.onPlanned(0)
        sink.onItemsProcessed(5)
        sink.onSweepComplete()
        assertTrue(hub.states.value.isEmpty())
        assertEquals(ExplorerThumbnailProgressPhase.IDLE, ExplorerThumbnailProgressState.IDLE.phase)
    }

    @Test
    fun `uncached folder emits seeding then monotonic throttled generating updates`() {
        val clock = FakeClock()
        val emissions = ArrayList<ExplorerThumbnailProgressState>()
        val tracker = ExplorerThumbnailProgressTracker(20_000, clock, 150L) { emissions += it }

        clock.now += 200 // seeding is slow enough to deserve chrome
        tracker.onSeeding(420)
        val seeding = emissions.single()
        assertEquals(ExplorerThumbnailProgressPhase.SEEDING_PREMADE, seeding.phase)
        assertEquals(420, seeding.completedCount)
        assertEquals(20_000, seeding.totalEligibleCount)
        assertEquals(2, seeding.percent)

        tracker.onPlanned(420)
        assertEquals(ExplorerThumbnailProgressPhase.GENERATING, emissions.last().phase)
        val afterPlan = emissions.size

        repeat(1_000) {
            clock.now += 1
            tracker.onItemsProcessed()
        }
        val generating = emissions.drop(afterPlan)
        // ~1 s of 1 ms ticks at a 150 ms throttle -> at most a handful of UI updates.
        assertTrue("expected throttled emissions, was ${generating.size}", generating.size in 1..10)
        assertTrue(generating.all { it.phase == ExplorerThumbnailProgressPhase.GENERATING })
        val counts = emissions.map { it.completedCount }
        assertEquals(counts.sorted(), counts)
        val last = emissions.last()
        assertEquals(ExplorerThumbnailProgressState.percentOf(last.completedCount, 20_000), last.percent)
        assertTrue(last.completedCount <= 420 + 1_000)
    }

    @Test
    fun `yielding to an SMB transfer reports PAUSED_FOR_TRANSFER and resumes`() {
        val clock = FakeClock()
        val emissions = ArrayList<ExplorerThumbnailProgressState>()
        val tracker = ExplorerThumbnailProgressTracker(100, clock, 150L) { emissions += it }
        tracker.onPlanned(alreadyCachedCount = 10)
        tracker.onTransferPause(true)
        tracker.onTransferPause(true) // second worker
        assertEquals(ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER, emissions.last().phase)
        assertEquals(10, emissions.last().completedCount)
        tracker.onTransferPause(false)
        assertEquals(ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER, emissions.last().phase)
        tracker.onTransferPause(false)
        assertEquals(ExplorerThumbnailProgressPhase.GENERATING, emissions.last().phase)
    }

    @Test
    fun `completion shows Thumbnails ready flash then returns to IDLE`() = runBlocking {
        val clock = FakeClock()
        val hub = hub(clock, holdMs = 40L)
        val sink = hub.openSession("tab1", totalEligible = 3)
        sink.onPlanned(0)
        assertEquals(ExplorerThumbnailProgressPhase.GENERATING, hub.states.value["tab1"]?.phase)
        sink.onItemsProcessed(3)
        val flash = hub.states.value["tab1"]
        assertTrue(flash != null && flash.isCompleteFlash && flash.percent == 100 && flash.isVisible)
        withTimeout(2_000) { while (hub.states.value.isNotEmpty()) delay(10) }
        assertNull(hub.states.value["tab1"])
    }

    @Test
    fun `Stop tap resets to IDLE invokes cancel handler and silences the sweep`() {
        val clock = FakeClock()
        val hub = hub(clock)
        var stopped = false
        val sink = hub.openSession("tab1", 10) { stopped = true }
        sink.onPlanned(0)
        assertTrue(hub.states.value.containsKey("tab1"))
        hub.requestStop("tab1")
        assertTrue(stopped)
        assertTrue(sink.isStopRequested())
        assertTrue(hub.states.value.isEmpty())
        sink.onItemsProcessed(5)
        sink.onSweepComplete()
        assertTrue(hub.states.value.isEmpty())
    }

    @Test
    fun `folder change resets immediately and ignores stale sweep updates`() {
        val clock = FakeClock()
        val hub = hub(clock)
        val stale = hub.openSession("tab1", 10)
        stale.onPlanned(0)
        hub.reset("tab1")
        assertTrue(hub.states.value.isEmpty())
        stale.onItemsProcessed(5)
        assertTrue(hub.states.value.isEmpty())

        val fresh = hub.openSession("tab1", 20)
        fresh.onPlanned(2)
        assertEquals(2, hub.states.value["tab1"]?.completedCount)
        // Opening a new session for the same tab supersedes the previous one.
        val next = hub.openSession("tab1", 30)
        assertTrue(hub.states.value.isEmpty())
        fresh.onItemsProcessed(5)
        assertTrue(hub.states.value.isEmpty())
        next.onPlanned(0)
        assertEquals(30, hub.states.value["tab1"]?.totalEligibleCount)
        assertFalse(hub.states.value["tab1"]!!.isCompleteFlash)
    }
}
