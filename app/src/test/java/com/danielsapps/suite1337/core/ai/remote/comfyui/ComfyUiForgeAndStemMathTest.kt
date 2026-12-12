package com.danielsapps.suite1337.core.ai.remote.comfyui

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.remote.HttpUrlConnectionRemoteAiTransport
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.stems.StemOverlapWindowMath
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class ComfyUiForgeAndStemMathTest {

    @Test(expected = IllegalArgumentException::class)
    fun `ComfyUiWorkflowNodeBinder rejects UI graph JSON containing nodes array`() {
        val uiGraphJson = """{"nodes":[{"id":1,"type":"KSampler"}],"links":[]}"""
        ComfyUiWorkflowNodeBinder.bind(
            rawTemplateJson = uiGraphJson,
            request = ComfyUiBindRequest(positivePrompt = "cat")
        )
    }

    @Test
    fun `ComfyUiWorkflowNodeBinder traces KSampler links and distinguishes source vs mask LoadImage`() {
        val apiJson = """
            {
              "1": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": "old.safetensors"}},
              "2": {"class_type": "CLIPTextEncode", "inputs": {"text": "old pos", "clip": ["1", 1]}},
              "3": {"class_type": "ConditioningSetAreaStrength", "inputs": {"conditioning": ["2", 0], "strength": 1.0}},
              "4": {"class_type": "CLIPTextEncode", "inputs": {"text": "old neg", "clip": ["1", 1]}},
              "5": {"class_type": "LoadImage", "inputs": {"image": "orig.png"}},
              "6": {"class_type": "LoadImage", "inputs": {"image": "orig_mask.png"}},
              "7": {"class_type": "VAEEncodeForInpaint", "inputs": {"pixels": ["5", 0], "mask": ["6", 0]}},
              "8": {"class_type": "EmptyLatentImage", "inputs": {"width": 512, "height": 512, "batch_size": 1}},
              "9": {
                "class_type": "KSampler",
                "inputs": {
                  "seed": 1,
                  "steps": 10,
                  "cfg": 5.0,
                  "denoise": 0.5,
                  "positive": ["3", 0],
                  "negative": ["4", 0],
                  "latent_image": ["7", 0]
                }
              }
            }
        """.trimIndent()

        val bound = ComfyUiWorkflowNodeBinder.bind(
            rawTemplateJson = apiJson,
            request = ComfyUiBindRequest(
                positivePrompt = "sunny mountain",
                negativePrompt = "blurry watermark",
                sourceImageName = "upload_src.png",
                maskImageName = "upload_mask.png",
                seed = 42L,
                steps = 28,
                cfgScale = 7.5f,
                denoiseStrength = 0.85f,
                width = 1024,
                height = 768,
                checkpointName = "flux_dev.safetensors"
            )
        )
        val obj = ImmichJson.parseObjectOrNull(bound.promptObjectJson)
        assertNotNull(obj)
        assertEquals("flux_dev.safetensors", obj!!.obj("1")?.obj("inputs")?.string("ckpt_name"))
        assertEquals("sunny mountain", obj.obj("2")?.obj("inputs")?.string("text"))
        assertEquals("blurry watermark", obj.obj("4")?.obj("inputs")?.string("text"))
        assertEquals("upload_src.png", obj.obj("5")?.obj("inputs")?.string("image"))
        assertEquals("upload_mask.png", obj.obj("6")?.obj("inputs")?.string("image"))
        assertEquals(1024, obj.obj("8")?.obj("inputs")?.int("width"))
        assertEquals(768, obj.obj("8")?.obj("inputs")?.int("height"))
        assertEquals(42L, obj.obj("9")?.obj("inputs")?.long("seed"))
        assertEquals(28, obj.obj("9")?.obj("inputs")?.int("steps"))
        assertEquals(7.5, obj.obj("9")?.obj("inputs")?.double("cfg") ?: 0.0, 0.01)
        assertEquals(0.85, obj.obj("9")?.obj("inputs")?.double("denoise") ?: 0.0, 0.01)
    }

    @Test
    fun `ComfyUI and Forge parsers extract VRAM telemetry and model lists`() {
        val comfyStats = ComfyUiApiClient.parseSystemStats(
            """
                {
                  "system": {"comfyui_version": "0.3.10"},
                  "devices": [{"name": "RTX 4090", "vram_total": 25769803776, "vram_free": 17179869184}]
                }
            """.trimIndent()
        )
        assertEquals("0.3.10", comfyStats.comfyVersion)
        assertEquals("RTX 4090", comfyStats.deviceName)
        assertEquals(25_769_803_776L, comfyStats.vramTotalBytes)
        assertEquals(17_179_869_184L, comfyStats.vramFreeBytes)

        val forgeMem = SdWebUiForgeApiClient.parseMemoryStats(
            """{"cuda":{"system":{"total":17179869184,"free":12884901888}}}"""
        )
        assertEquals(17_179_869_184L, forgeMem.vramTotalBytes)
        assertEquals(4_294_967_296L, forgeMem.vramUsedBytes)

        val forgeModels = SdWebUiForgeApiClient.parseModels(
            """[{"title":"sdxl_base.safetensors [abc]","model_name":"sdxl_base"}]"""
        )
        assertEquals(1, forgeModels.size)
        assertEquals("sdxl_base", forgeModels[0].modelName)
    }

    @Test
    fun `ServiceTransferPolicy shares a single GPU mutex key across all self-hosted AI engines`() {
        val host = "http://192.168.1.50:8188"
        val services = listOf(
            RemoteServiceId.IOPAINT,
            RemoteServiceId.SNAPOTTER,
            RemoteServiceId.COMFYUI,
            RemoteServiceId.SD_WEBUI_FORGE,
            RemoteServiceId.SELF_HOSTED_LLM,
            RemoteServiceId.FASTER_WHISPER
        )
        val keys = services.map { ServiceTransferPolicy.canonicalGpuHostKey(it, host) }.toSet()
        assertEquals("All GPU AI services on same host must share 1/1 mutex key", 1, keys.size)
        assertTrue(keys.first().startsWith("gpu_host:"))
    }

    @Test
    fun `StemOverlapWindowMath achieves unity-gain reconstruction across chunk borders`() {
        val totalSamples = 20_000
        val input = FloatArray(totalSamples) { i -> ((i % 300) - 150) / 150f }
        val windows = StemOverlapWindowMath.planChunks(
            totalSamples = totalSamples,
            chunkSamples = 6_000,
            overlapFraction = 0.25f
        )
        assertTrue(windows.size >= 3)

        val reconstructed = StemOverlapWindowMath.overlapAddConstantRam(totalSamples, windows) { w ->
            FloatArray(w.validSamples) { i -> input[w.startSample + i] }
        }
        var maxErr = 0f
        for (i in 0 until totalSamples) {
            val err = abs(reconstructed[i] - input[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("Overlap-add reconstruction error $maxErr must be < 1e-4", maxErr < 1e-4f)
    }

    @Test
    fun `ComfyUiApiClient parseHistoryError extracts execution_error details`() {
        val errorJson = """
            {
              "pid-1": {
                "status": {
                  "status_str": "error",
                  "messages": [
                    ["execution_start", {}],
                    ["execution_error", {"exception_message": "CUDA out of memory"}]
                  ]
                }
              }
            }
        """.trimIndent()
        assertEquals("CUDA out of memory", ComfyUiApiClient.parseHistoryError(errorJson, "pid-1"))
        assertNull(ComfyUiApiClient.parseHistoryError("""{"pid-1":{"status":{"status_str":"success"}}}""", "pid-1"))
    }

    @Test
    fun `ComfyUiApiClient holds GPU mutex across entire workflow and posts interrupt on cancellation`() = runBlocking {
        val events = CopyOnWriteArrayList<String>()
        val historyCalls = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ws") { ex ->
            ex.sendResponseHeaders(404, 0)
            ex.responseBody.close()
        }
        server.createContext("/upload/image") { ex ->
            events += "upload"
            ex.requestBody.readBytes()
            val body = """{"name":"up.png"}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/prompt") { ex ->
            events += "prompt"
            ex.requestBody.readBytes()
            val body = """{"prompt_id":"p123"}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/history/p123") { ex ->
            val n = historyCalls.incrementAndGet()
            events += "history_$n"
            val body = if (n < 2) {
                "{}".toByteArray(StandardCharsets.UTF_8)
            } else {
                """{"p123":{"outputs":{"9":{"images":[{"filename":"out.png","subfolder":"","type":"output"}]}}}}"""
                    .toByteArray(StandardCharsets.UTF_8)
            }
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/view") { ex ->
            events += "view"
            val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            ex.responseHeaders.add("Content-Type", "image/png")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/api/v1/model") { ex ->
            events += "iopaint"
            val body = """{"name":"lama"}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.createContext("/interrupt") { ex ->
            events += "interrupt"
            ex.requestBody.readBytes()
            val body = "{}".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val nowMs = 1_760_000_000_000L
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
            repo.saveConfig(RemoteServiceConfig(RemoteServiceId.COMFYUI, true, tier1LocalUrl = baseUrl, allowKeylessLocalAuth = true))
            repo.saveConfig(RemoteServiceConfig(RemoteServiceId.IOPAINT, true, tier1LocalUrl = baseUrl, allowKeylessLocalAuth = true))
            val resolver = TwoTierEndpointResolver(repo, EndpointProber { _, _, tier, url, _, _ ->
                TierProbeOutcome(tier, url, reachable = (tier == 1), latencyMs = if (tier == 1) 5L else null, message = "OK")
            })
            val policy = ServiceTransferPolicy { nowMs }
            val usageDao = InMemoryServiceUsageDao()
            val fgs = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs })
            val quota = ServiceQuotaMonitor(repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, fgs, clockMs = { nowMs })
            val remote = RemoteAiClient(repo, resolver, policy, quota, CloudAiPrivacyGuard(), HttpUrlConnectionRemoteAiTransport(), clockMs = { nowMs })
            val comfy = ComfyUiApiClient(remote, quota)
            val apiJson = """
                {
                  "1": {"class_type": "CLIPTextEncode", "inputs": {"text": "old"}},
                  "2": {"class_type": "LoadImage", "inputs": {"image": "src.png"}},
                  "3": {"class_type": "KSampler", "inputs": {"seed": 1, "steps": 10, "cfg": 5.0, "denoise": 0.5, "positive": ["1", 0]}}
                }
            """.trimIndent()

            // Valid 1x1 transparent PNG so CloudAiPrivacyGuard EXIF stripper accepts & sanitizes cleanly
            val validPng = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
            )
            // 1) Concurrent IOPaint call on the SAME host must wait until ComfyUI finishes /view
            val comfyJob = async(Dispatchers.IO) {
                comfy.executeWorkflow(
                    workflowTemplateJson = apiJson,
                    sourceImagePngBytes = validPng,
                    maskImagePngBytes = null,
                    requestParams = ComfyUiBindRequest(positivePrompt = "mountain")
                )
            }
            while (!events.contains("prompt")) {
                delay(10)
            }
            val iopaintJob = async(Dispatchers.IO) {
                remote.getJson(RemoteServiceId.IOPAINT, "/api/v1/model")
            }
            val result = withTimeout(10_000L) { comfyJob.await() }
            withTimeout(10_000L) { iopaintJob.await() }
            assertEquals("p123", result.promptId)
            val viewIdx = events.indexOf("view")
            val iopaintIdx = events.indexOf("iopaint")
            assertTrue("Expected iopaint ($iopaintIdx) after ComfyUI view ($viewIdx): $events", iopaintIdx > viewIdx)

            // 2) Cancel mid-poll -> posts /interrupt and releases mutex
            events.clear()
            historyCalls.set(-100) // keep returning {} so /history polls
            val cancelJob = async(Dispatchers.IO) {
                comfy.executeWorkflow(
                    workflowTemplateJson = apiJson,
                    sourceImagePngBytes = null,
                    maskImagePngBytes = null,
                    requestParams = ComfyUiBindRequest(positivePrompt = "cancel-me")
                )
            }
            val waitDeadline = System.currentTimeMillis() + 5_000L
            while (events.none { it.startsWith("history_") } && System.currentTimeMillis() < waitDeadline) {
                delay(15)
            }
            assertTrue("Expected ComfyUI to reach /history poll before cancel", events.any { it.startsWith("history_") })
            cancelJob.cancel()
            var cancelled = false
            try {
                cancelJob.await()
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertTrue("Expected /interrupt on ComfyUI cancel, saw $events", "interrupt" in events)
            val after = withTimeout(3_000L) { remote.getJson(RemoteServiceId.IOPAINT, "/api/v1/model") }
            assertEquals(200, after.statusCode)
        } finally {
            server.stop(0)
        }
    }
}
