package com.danielsapps.suite1337.core.ai.local

import android.content.ComponentCallbacks2
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.danielsapps.suite1337.testing.FakeOnnxRuntimeBackend
import com.danielsapps.suite1337.testing.FakeOnnxSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class OnnxSessionLeaseManagerTest {

    private suspend fun awaitCondition(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    @Test
    fun `startup allocates zero onnx environment or sessions until first inference request`() = runBlocking {
        val backend = FakeOnnxRuntimeBackend()
        val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 80L)

        assertFalse(manager.isEnvironmentInitialized)
        assertEquals(0, backend.envInitCount.get())
        assertEquals(0, manager.warmSessionCount)
        assertEquals(0, manager.activeLeaseCount)
        assertEquals(0, manager.cachedVocabularyCount)
    }

    @Test
    fun `screen lease loads session by file path and deterministically closes after idle ttl`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_onnx_ttl").toFile()
        try {
            val modelFile = File(tempDir, "model.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val backend = FakeOnnxRuntimeBackend()
            val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 80L)
            val evictionCallbackCount = AtomicInteger(0)
            manager.registerEvictionListener { evictionCallbackCount.incrementAndGet() }

            val lease = manager.acquireScreenLease("LocalAiStudio", idleTtlMs = 80L)
            assertEquals(1, manager.activeLeaseCount)

            val provider = manager.withHandleSession(modelFile) { _, _, label -> label }
            assertEquals("NNAPI", provider)
            assertTrue(manager.isEnvironmentInitialized)
            assertEquals(1, backend.createdSessions.size)
            assertEquals(modelFile.absolutePath, backend.createdSessions.single().modelPath)
            assertEquals(1, manager.warmSessionCount)
            assertFalse(backend.createdSessions.single().closed.get())

            // Closing the screen lease keeps session briefly warm until TTL expires, then closes deterministically.
            lease.close()
            assertEquals(0, manager.activeLeaseCount)

            awaitCondition {
                manager.warmSessionCount == 0 &&
                    backend.createdSessions.single().closed.get() &&
                    manager.lastEvictionReason == "idle_ttl"
            }
            assertEquals("idle_ttl", manager.lastEvictionReason)
            assertTrue(evictionCallbackCount.get() >= 1)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `queue lease immediately evicts sessions and tagger vocabularies on queue drain`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_onnx_queue").toFile()
        try {
            val modelFile = File(tempDir, "tagger.onnx").apply { writeBytes(byteArrayOf(9, 8, 7)) }
            val labelsFile = File(tempDir, "selected_tags.csv").apply {
                writeText("tag_id,name\n0,portrait\n1,outdoor\n")
            }
            val backend = FakeOnnxRuntimeBackend()
            val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 5_000L)

            val tagsLoaded = manager.withQueueLease("EnhancerBatch", evictOnDrain = true) {
                manager.withHandleSession(modelFile) { _, _, _ -> Unit }
                val tags = manager.getOrLoadWdVitLabels("wd_vit", labelsFile)
                assertEquals(1, manager.warmSessionCount)
                assertEquals(1, manager.cachedVocabularyCount)
                tags
            }

            assertEquals(listOf("portrait", "outdoor"), tagsLoaded)
            assertEquals(0, manager.warmSessionCount)
            assertEquals(0, manager.cachedVocabularyCount)
            assertTrue(backend.createdSessions.single().closed.get())
            assertEquals("queue_drained", manager.lastEvictionReason)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `onTrimMemory ignores minor hints and evicts warm sessions on UI_HIDDEN or BACKGROUND`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_onnx_trim").toFile()
        try {
            val modelFile = File(tempDir, "upscale.onnx").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
            val backend = FakeOnnxRuntimeBackend()
            val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 60_000L)

            val lease = manager.acquireScreenLease("AiEnhancer", idleTtlMs = 60_000L)
            manager.withHandleSession(modelFile) { _, _, _ -> Unit }
            assertEquals(1, manager.warmSessionCount)

            // Levels below TRIM_MEMORY_UI_HIDDEN (20) must not disrupt warm sessions.
            manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN - 5)
            delay(40L)
            assertEquals(1, manager.warmSessionCount)
            assertFalse(backend.createdSessions.single().closed.get())

            // TRIM_MEMORY_UI_HIDDEN (20) / TRIM_MEMORY_BACKGROUND (40) deterministically close active native handles.
            manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            awaitCondition {
                manager.warmSessionCount == 0 && backend.createdSessions.single().closed.get()
            }

            // Re-warm and verify TRIM_MEMORY_BACKGROUND also evicts cleanly.
            manager.withHandleSession(modelFile) { _, _, _ -> Unit }
            assertEquals(2, backend.createdSessions.size)
            assertEquals(1, manager.warmSessionCount)

            manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            awaitCondition {
                manager.warmSessionCount == 0 && backend.createdSessions[1].closed.get()
            }
            lease.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `standalone withHandleSession schedules idle eviction and failed hardware EP blacklists cleanly without CPU retry thrash`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_onnx_ep").toFile()
        try {
            val modelFile = File(tempDir, "sam.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

            // 1. Standalone withHandleSession (zero screen/queue leases) evicts after idle TTL (AI-3)
            val idleBackend = FakeOnnxRuntimeBackend()
            val idleMgr = OnnxSessionLeaseManager(runtimeBackend = idleBackend, defaultIdleTtlMs = 60L)
            idleMgr.withHandleSession(modelFile) { _, _, _ -> Unit }
            assertEquals(1, idleMgr.warmSessionCount)
            awaitCondition {
                idleMgr.warmSessionCount == 0 && idleBackend.createdSessions.single().closed.get()
            }

            // 2. Hardware EP OrtException falls back to CPU once, blacklists HW EP, and does NOT re-run CPU failures (AI-4)
            val createdLabels = mutableListOf<String>()
            val invocations = AtomicInteger(0)
            val epBackend = object : OnnxRuntimeBackend {
                override val isEnvironmentInitialized: Boolean = true
                override fun obtainEnvironment(): Any = "Env"
                override fun createSession(modelFile: File, tryHardwareEp: Boolean): Pair<AutoCloseable, String> {
                    val label = if (tryHardwareEp) "NNAPI" else "CPU"
                    createdLabels += label
                    return FakeOnnxSession(modelFile.absolutePath) to label
                }
            }
            val epMgr = OnnxSessionLeaseManager(runtimeBackend = epBackend, defaultIdleTtlMs = 10_000L)
            val res = epMgr.withHandleSession(modelFile, tryHardwareEp = true) { _, _, provider ->
                if (provider == "NNAPI") throw ai.onnxruntime.OrtException("NNAPI unsupported")
                provider
            }
            assertEquals("CPU", res)
            // Subsequent call with tryHardwareEp = true must reuse CPU without recreating NNAPI
            val res2 = epMgr.withHandleSession(modelFile, tryHardwareEp = true) { _, _, provider -> provider }
            assertEquals("CPU", res2)
            assertEquals(listOf("NNAPI", "CPU"), createdLabels)

            // Exception already on CPU must NOT retry block
            var threw = false
            try {
                epMgr.withHandleSession(modelFile, tryHardwareEp = true) { _, _, _ ->
                    invocations.incrementAndGet()
                    throw ai.onnxruntime.OrtException("CPU op failure")
                }
            } catch (_: ai.onnxruntime.OrtException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(1, invocations.get())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `active queue lease stays warm on TRIM_MEMORY_UI_HIDDEN and evicts on TRIM_MEMORY_BACKGROUND or drain`() = runBlocking {
        val tempDir = Files.createTempDirectory("suite1337_onnx_queue_trim").toFile()
        try {
            val modelFile = File(tempDir, "clip_tagger.onnx").apply { writeBytes(byteArrayOf(4, 3, 2, 1)) }
            val backend = FakeOnnxRuntimeBackend()
            val manager = OnnxSessionLeaseManager(runtimeBackend = backend, defaultIdleTtlMs = 60_000L)

            manager.withQueueLease("LibraryAutoTagWorker", evictOnDrain = true) {
                manager.withHandleSession(modelFile) { _, _, _ -> Unit }
                assertEquals(1, manager.warmSessionCount)

                // Leaving the app UI while a background tagging batch runs must keep the session warm.
                manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                delay(40L)
                assertEquals(1, manager.warmSessionCount)
                assertFalse(backend.createdSessions.single().closed.get())

                // Stronger memory pressure (TRIM_MEMORY_BACKGROUND) must still evict promptly.
                manager.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                awaitCondition {
                    manager.warmSessionCount == 0 && backend.createdSessions.single().closed.get()
                }

                // Re-warm inside the same lease and verify drain closes cleanly too.
                manager.withHandleSession(modelFile) { _, _, _ -> Unit }
                assertEquals(2, backend.createdSessions.size)
                assertEquals(1, manager.warmSessionCount)
            }

            assertEquals(0, manager.warmSessionCount)
            assertTrue(backend.createdSessions[1].closed.get())
            assertEquals("queue_drained", manager.lastEvictionReason)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
