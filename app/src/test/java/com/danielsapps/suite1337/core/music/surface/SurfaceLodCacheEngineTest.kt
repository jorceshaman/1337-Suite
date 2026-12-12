package com.danielsapps.suite1337.core.music.surface

import com.danielsapps.suite1337.ui.music.surface.SurfaceLodTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class SurfaceLodCacheEngineTest {

    private data class FakeTile(
        val id: String,
        val bytes: Long,
        @Volatile var valid: Boolean = true
    )

    private suspend fun awaitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(5)
            }
        }
    }

    @Test
    fun `getBest respects tier preference and skips invalidated entries`() = runBlocking {
        val engine = SurfaceLodCacheEngine<FakeTile>(
            maxLowBytes = 100L,
            maxHighBytes = 500L,
            sizeOf = { it.bytes },
            isValid = { it.valid },
            dispatcher = Dispatchers.Default,
            decodeTile = { req, tier ->
                FakeTile("${req.albumKey}:${tier.px}", if (tier == SurfaceLodTier.LOW_64) 20L else 100L)
            }
        )
        try {
            val req = listOf(SurfaceTileRequest("a1", "file:///a1.jpg", isLocal = true))
            engine.requestVisibleTiles(req, SurfaceLodTier.LOW_64)
            awaitUntil { engine.getBest("a1", preferHigh = false)?.id == "a1:64" }

            // Fallback to LOW when HIGH is missing
            assertEquals("a1:64", engine.getBest("a1", preferHigh = true)?.id)

            engine.requestVisibleTiles(req, SurfaceLodTier.HIGH_256)
            awaitUntil { engine.getBest("a1", preferHigh = true)?.id == "a1:256" }

            // preferHigh=false favors LOW when both exist
            assertEquals("a1:64", engine.getBest("a1", preferHigh = false)?.id)

            // Invalidated HIGH falls back to LOW
            engine.getBest("a1", preferHigh = true)!!.valid = false
            assertEquals("a1:64", engine.getBest("a1", preferHigh = true)?.id)
        } finally {
            engine.dispose()
        }
    }

    @Test
    fun `byte bounded LRU evicts eldest entries on LOW and HIGH tiers`() = runBlocking {
        val engine = SurfaceLodCacheEngine<FakeTile>(
            maxLowBytes = 50L,
            maxHighBytes = 200L,
            sizeOf = { it.bytes },
            dispatcher = Dispatchers.Default,
            decodeTile = { req, tier ->
                FakeTile("${req.albumKey}:${tier.px}", if (tier == SurfaceLodTier.LOW_64) 20L else 100L)
            }
        )
        try {
            // Insert a1, a2 sequentially (total 40 <= 50), touch a1, then insert a3 -> a2 evicted
            engine.requestVisibleTiles(listOf(SurfaceTileRequest("a1", "file:///1", true)), SurfaceLodTier.LOW_64)
            awaitUntil { engine.lowKeys() == setOf("a1") }
            engine.requestVisibleTiles(
                listOf(SurfaceTileRequest("a1", "file:///1", true), SurfaceTileRequest("a2", "file:///2", true)),
                SurfaceLodTier.LOW_64
            )
            awaitUntil { engine.lowKeys() == setOf("a1", "a2") }
            // Touch a1 so a2 becomes eldest
            assertEquals("a1:64", engine.getBest("a1", preferHigh = false)?.id)
            engine.requestVisibleTiles(
                listOf(
                    SurfaceTileRequest("a1", "file:///1", true),
                    SurfaceTileRequest("a2", "file:///2", true),
                    SurfaceTileRequest("a3", "file:///3", true)
                ),
                SurfaceLodTier.LOW_64
            )
            awaitUntil { "a3" in engine.lowKeys() }
            assertEquals(setOf("a1", "a3"), engine.lowKeys())
            assertEquals(40L, engine.lowSizeBytes())

            // HIGH tier max 200 bytes with 100-byte tiles retains at most 2
            engine.requestVisibleTiles(listOf(SurfaceTileRequest("h1", "file:///1", true)), SurfaceLodTier.HIGH_256)
            awaitUntil { "h1" in engine.highKeys() }
            engine.requestVisibleTiles(
                listOf(SurfaceTileRequest("h1", "file:///1", true), SurfaceTileRequest("h2", "file:///2", true)),
                SurfaceLodTier.HIGH_256
            )
            awaitUntil { engine.highKeys() == setOf("h1", "h2") }
            engine.requestVisibleTiles(
                listOf(
                    SurfaceTileRequest("h1", "file:///1", true),
                    SurfaceTileRequest("h2", "file:///2", true),
                    SurfaceTileRequest("h3", "file:///3", true)
                ),
                SurfaceLodTier.HIGH_256
            )
            awaitUntil { "h3" in engine.highKeys() }
            assertEquals(setOf("h2", "h3"), engine.highKeys())
            assertEquals(200L, engine.highSizeBytes())
        } finally {
            engine.dispose()
        }
    }

    @Test
    fun `bounds concurrent decodes to semaphore limit and routes local vs remote`() = runBlocking {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val routed = CopyOnWriteArrayList<Pair<String, Boolean>>()
        val engine = SurfaceLodCacheEngine<FakeTile>(
            maxLowBytes = 10_000L,
            maxHighBytes = 10_000L,
            sizeOf = { it.bytes },
            maxConcurrentDecodes = 4,
            dispatcher = Dispatchers.Default,
            decodeTile = { req, _ ->
                routed += req.albumKey to req.isLocal
                val cur = active.incrementAndGet()
                maxActive.updateAndGet { maxOf(it, cur) }
                delay(35)
                active.decrementAndGet()
                FakeTile(req.albumKey, 10L)
            }
        )
        try {
            val reqs = (1..10).map { i ->
                SurfaceTileRequest("k$i", "file:///$i", isLocal = (i % 2 == 0))
            }
            engine.requestVisibleTiles(reqs, SurfaceLodTier.LOW_64)
            awaitUntil { engine.lowKeys().size == 10 && engine.inFlightCount() == 0 }
            assertTrue("Expected max concurrent decodes <= 4, got ${maxActive.get()}", maxActive.get() <= 4)
            assertEquals(5, routed.count { it.second })
            assertEquals(5, routed.count { !it.second })
        } finally {
            engine.dispose()
        }
    }

    @Test
    fun `evictOffScreen and TRIM_MEMORY handle frustum retention and cancelled decode safety`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val engine = SurfaceLodCacheEngine<FakeTile>(
            maxLowBytes = 10_000L,
            maxHighBytes = 10_000L,
            sizeOf = { it.bytes },
            dispatcher = Dispatchers.Default,
            decodeTile = { req, tier ->
                if (req.albumKey == "slow") {
                    started.complete(Unit)
                    gate.await()
                }
                FakeTile("${req.albumKey}:${tier.px}", 50L)
            }
        )
        try {
            val base = listOf(
                SurfaceTileRequest("vis", "file:///vis", true),
                SurfaceTileRequest("off", "file:///off", true)
            )
            engine.requestVisibleTiles(base, SurfaceLodTier.LOW_64)
            engine.requestVisibleTiles(base, SurfaceLodTier.HIGH_256)
            awaitUntil { engine.lowKeys().size == 2 && engine.highKeys().size == 2 }

            // Frustum culling drops off-screen HIGH while preserving LOW
            engine.evictOffScreen(setOf("vis"))
            assertEquals(setOf("vis"), engine.highKeys())
            assertEquals(setOf("vis", "off"), engine.lowKeys())

            // Start slow decode, then clear before it returns -> must NOT repopulate cache
            engine.requestVisibleTiles(
                listOf(SurfaceTileRequest("slow", "file:///slow", true)),
                SurfaceLodTier.HIGH_256
            )
            started.await()
            engine.onTrimMemory(SurfaceLodCacheEngine.TRIM_MEMORY_UI_HIDDEN_LEVEL)
            gate.complete(Unit)
            delay(40)
            // UI_HIDDEN keeps LOW and evicts HIGH + cancels in-flight
            assertEquals(setOf("vis", "off"), engine.lowKeys())
            assertTrue(engine.highKeys().isEmpty())
            assertNull(engine.getBest("slow", preferHigh = true))

            // Scroll back to "slow" after previous job was cancelled -> reloads cleanly (no stale inFlight key)
            engine.requestVisibleTiles(
                listOf(SurfaceTileRequest("slow", "file:///slow", true)),
                SurfaceLodTier.HIGH_256
            )
            awaitUntil { engine.getBest("slow", preferHigh = true)?.id == "slow:256" }

            // TRIM_MEMORY_BACKGROUND clears both tiers
            engine.onTrimMemory(SurfaceLodCacheEngine.TRIM_MEMORY_BACKGROUND_LEVEL)
            assertTrue(engine.lowKeys().isEmpty())
            assertTrue(engine.highKeys().isEmpty())
        } finally {
            engine.dispose()
        }
    }
}
