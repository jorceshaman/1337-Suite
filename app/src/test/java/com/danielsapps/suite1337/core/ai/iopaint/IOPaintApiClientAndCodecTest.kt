package com.danielsapps.suite1337.core.ai.iopaint

import com.danielsapps.suite1337.core.ai.remote.HttpUrlConnectionRemoteAiTransport
import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.RawAiTransportResponse
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpTransport
import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.immich.ImmichJson
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class IOPaintApiClientAndCodecTest {

    @Test
    fun `fetchServerCapabilities parses models, families, plugins, samplers, VRAM, and publishes quota metadata`() = runBlocking {
        val serverConfigJson = """
            {
              "plugins": [
                {"name": "RemoveBG", "support_gen_image": true, "support_gen_mask": true},
                {"name": "RealESRGAN", "support_gen_image": true, "support_gen_mask": false},
                {"name": "GFPGAN", "support_gen_image": true, "support_gen_mask": false},
                {"name": "RestoreFormer", "support_gen_image": true, "support_gen_mask": false},
                {"name": "InteractiveSeg", "support_gen_image": false, "support_gen_mask": true}
              ],
              "modelInfos": [
                {"name": "lama", "path": "lama", "model_type": "inpaint", "need_prompt": false},
                {"name": "mat", "path": "mat", "model_type": "inpaint", "need_prompt": false},
                {"name": "cv2", "path": "cv2", "model_type": "inpaint", "need_prompt": false},
                {"name": "Sanster/PowerPaint-V2-1", "path": "Sanster/PowerPaint-V2-1", "model_type": "diffusers_sd", "need_prompt": true, "support_powerpaint_v2": true, "support_outpainting": true},
                {"name": "runwayml/stable-diffusion-inpainting", "path": "sd", "model_type": "diffusers_sd", "need_prompt": true, "support_outpainting": true},
                {"name": "diffusers/stable-diffusion-xl-1.0-inpainting-0.1", "path": "sdxl", "model_type": "diffusers_sdxl", "need_prompt": true, "support_outpainting": true},
                {"name": "black-forest-labs/FLUX.1-Fill-dev", "path": "flux", "model_type": "flux", "need_prompt": true, "support_outpainting": true}
              ],
              "samplers": ["DPM++ 2M Karras", "Euler a", "UniPC"],
              "removeBGModel": "briaai/RMBG-1.4",
              "removeBGModels": ["u2net", "briaai/RMBG-1.4"],
              "realesrganModel": "realesr-general-x4v3",
              "realesrganModels": ["realesr-general-x4v3", "RealESRGAN_x4plus"],
              "device": "cuda",
              "vram_used": 2147483648,
              "vram_total": 8589934592
            }
        """.trimIndent()

        val currentModelJson = """
            {"name": "Sanster/PowerPaint-V2-1", "model_type": "diffusers_sd", "need_prompt": true, "support_powerpaint_v2": true, "support_outpainting": true}
        """.trimIndent()

        val transport = StubTransport { method, url, _ ->
            when {
                method == "GET" && url.endsWith("/api/v1/server-config") -> jsonResponse(serverConfigJson)
                method == "GET" && url.endsWith("/api/v1/model") -> jsonResponse(currentModelJson)
                else -> error("Unexpected $method $url")
            }
        }

        val (apiClient, quotaMonitor, _) = createClient(transport)
        val caps = apiClient.fetchServerCapabilities()

        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, caps.resolvedTier)
        assertEquals("Sanster/PowerPaint-V2-1", caps.activeModel?.name)
        assertEquals(IOPaintModelFamily.POWERPAINT, caps.activeModel?.family)
        assertEquals(7, caps.availableModels.size)
        assertEquals(IOPaintModelFamily.ERASE_INPAINT, caps.availableModels.first { it.name == "lama" }.family)
        assertEquals(IOPaintModelFamily.DIFFUSION_SDXL, caps.availableModels.first { it.name.contains("xl", true) }.family)
        assertEquals(IOPaintModelFamily.DIFFUSION_FLUX, caps.availableModels.first { it.name.contains("FLUX", true) }.family)
        assertTrue(caps.hasRemoveBg)
        assertTrue(caps.hasRealEsrgan)
        assertTrue(caps.hasGfpgan)
        assertTrue(caps.hasRestoreFormer)
        assertTrue(caps.hasInteractiveSeg)
        assertEquals(listOf("DPM++ 2M Karras", "Euler a", "UniPC"), caps.samplers)
        assertEquals(2147483648L, caps.vramUsedBytes)

        val published = quotaMonitor.currentQuotasSnapshot().first { it.serviceId == RemoteServiceId.IOPAINT }
        assertTrue(published.statusNote?.contains("Sanster/PowerPaint-V2-1") == true)
    }

    @Test
    fun `switchModel falls back from name key to model key on 422 and parses response`() = runBlocking {
        var calls = 0
        val seenBodies = mutableListOf<String>()
        val transport = StubTransport { _, _, body ->
            seenBodies += body
            calls++
            if (calls == 1) {
                RawAiTransportResponse(
                    statusCode = 422,
                    headers = emptyMap(),
                    contentType = "application/json",
                    bodyBytes = """{"detail":"field model required"}""".toByteArray(StandardCharsets.UTF_8)
                )
            } else {
                jsonResponse("""{"name":"lama","model_type":"inpaint","need_prompt":false}""")
            }
        }

        val (apiClient, _, _) = createClient(transport)
        val switched = apiClient.switchModel("lama")

        assertEquals("lama", switched.name)
        assertEquals(IOPaintModelFamily.ERASE_INPAINT, switched.family)
        assertEquals(2, calls)
        assertTrue(seenBodies[0].contains("\"name\":\"lama\""))
        assertTrue(seenBodies[1].contains("\"model\":\"lama\""))
    }

    @Test
    fun `inpaintRaw, plugin requests, interactive seg clicks, extender geometry, and batch spec round-trip`() = runBlocking {
        val postedPathsAndBodies = mutableListOf<Pair<String, String>>()
        val transport = StubTransport { _, url, body ->
            postedPathsAndBodies += url.substringAfter(":8080") to body
            RawAiTransportResponse(
                statusCode = 200,
                headers = mapOf("x-seed" to "424242"),
                contentType = "image/png",
                bodyBytes = byteArrayOf(-119, 80, 78, 71)
            )
        }

        val (apiClient, _, _) = createClient(transport)

        // 1) Inpaint with prompt, negative prompt, seed, steps, CFG, and extender geometry
        val padding = OutpaintPadding(topPx = 64, bottomPx = 64, leftPx = 128, rightPx = 128)
        val ext = padding.toExtenderGeometry(sourceWidth = 1000, sourceHeight = 800)
        assertEquals(-128, ext.extenderX)
        assertEquals(-64, ext.extenderY)
        assertEquals(1256, ext.extenderWidth)
        assertEquals(928, ext.extenderHeight)

        val inpaintResp = apiClient.inpaintRaw(
            imagePngBytes = byteArrayOf(1, 2, 3),
            maskPngBytes = byteArrayOf(4, 5, 6),
            params = IOPaintInpaintParams(
                prompt = "modern studio background",
                negativePrompt = "blurry, watermark",
                seed = 12345L,
                steps = 30,
                guidanceScale = 8.0f,
                hdStrategy = IOPaintHdStrategy.CROP,
                powerPaintTask = IOPaintPowerPaintTask.OUTPAINT,
                useExtender = true,
                extenderX = ext.extenderX,
                extenderY = ext.extenderY,
                extenderWidth = ext.extenderWidth,
                extenderHeight = ext.extenderHeight
            )
        )
        assertEquals(424242L, inpaintResp.usedSeed)
        assertEquals("image/png", inpaintResp.mimeType)

        val inpaintJson = ImmichJson.parseObjectOrNull(postedPathsAndBodies.last().second)!!
        assertEquals("modern studio background", inpaintJson.nonBlankString("prompt"))
        assertEquals("blurry, watermark", inpaintJson.nonBlankString("negative_prompt"))
        assertEquals(12345L, inpaintJson.long("sd_seed"))
        assertEquals(30L, inpaintJson.long("sd_steps"))
        assertEquals("outpaint", inpaintJson.nonBlankString("powerpaint_task"))
        assertEquals(1256L, inpaintJson.long("extender_width"))

        // 2) RealESRGAN plugin request
        apiClient.runPluginGenImageRaw(
            pluginName = "RealESRGAN",
            imagePngBytes = byteArrayOf(9, 8, 7),
            scale = 4.0f,
            modelName = "RealESRGAN_x4plus"
        )
        val pluginJson = ImmichJson.parseObjectOrNull(postedPathsAndBodies.last().second)!!
        assertEquals("RealESRGAN", pluginJson.nonBlankString("name"))
        assertEquals("RealESRGAN_x4plus", pluginJson.nonBlankString("model"))
        assertEquals(4.0, pluginJson.double("scale") ?: 0.0, 0.01)

        // 3) InteractiveSeg positive & negative clicks serialization
        apiClient.runInteractiveSegMaskRaw(
            pluginName = "InteractiveSeg",
            imagePngBytes = byteArrayOf(5, 5),
            clicks = listOf(
                IOPaintInteractiveClick(120, 240, isPositive = true),
                IOPaintInteractiveClick(40, 80, isPositive = false)
            )
        )
        val segJsonText = postedPathsAndBodies.last().second
        assertTrue(segJsonText.contains("[120,240,1]"))
        assertTrue(segJsonText.contains("[40,80,0]"))

        // 4) Batch job spec JSON serialization round-trip
        val spec = IOPaintBatchJobSpec(
            items = listOf(
                IOPaintBatchItemSpec("content://media/1", "photo_1"),
                IOPaintBatchItemSpec("content://media/2", "photo_2")
            ),
            operation = IOPaintBatchOperation.OBJECT_REMOVAL,
            modelName = "lama",
            upscaleFactor = 2.0f,
            templateMaskFilePath = "/data/user/0/app/files/mask_1.png",
            hdStrategy = IOPaintHdStrategy.RESIZE,
            preserveExifMetadata = false
        )
        val decodedSpec = IOPaintBatchJobSpec.fromJsonString(spec.toJsonString())
        assertEquals(2, decodedSpec.items.size)
        assertEquals(IOPaintBatchOperation.OBJECT_REMOVAL, decodedSpec.operation)
        assertEquals("lama", decodedSpec.modelName)
        assertEquals(IOPaintHdStrategy.RESIZE, decodedSpec.hdStrategy)
        assertFalse(decodedSpec.preserveExifMetadata)
    }

    private fun jsonResponse(body: String): RawAiTransportResponse =
        RawAiTransportResponse(
            statusCode = 200,
            headers = emptyMap(),
            contentType = "application/json",
            bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        )

    private class StubTransport(
        private val responder: (method: String, url: String, bodyText: String) -> RawAiTransportResponse
    ) : RemoteAiHttpTransport {
        override suspend fun executeRequest(
            method: String,
            url: String,
            headers: Map<String, String>,
            bodyBytes: ByteArray?,
            contentType: String?,
            pinnedHostFingerprint: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            bufferSizeBytes: Int,
            cancellationToken: RemoteAiCancellationToken?
        ): RawAiTransportResponse {
            val bodyText = bodyBytes?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            return responder(method, url, bodyText)
        }

        override suspend fun executeMultipart(
            method: String,
            url: String,
            headers: Map<String, String>,
            parts: List<MultipartPart>,
            pinnedHostFingerprint: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            bufferSizeBytes: Int,
            cancellationToken: RemoteAiCancellationToken?,
            onProgressBytes: suspend (Long, Long) -> Unit
        ): RawAiTransportResponse = error("Not used")
    }

    private suspend fun createClient(
        transport: RemoteAiHttpTransport
    ): Triple<IOPaintApiClient, ServiceQuotaMonitor, ServerConfigRepository> {
        val nowMs = 1_760_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IOPAINT,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.90:8080",
                allowKeylessLocalAuth = true
            )
        )
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val ok = tier == 1
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 12L else null, message = "OK")
            }
        )
        val policy = ServiceTransferPolicy { nowMs }
        val usageDao = InMemoryServiceUsageDao()
        val fgsTracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs })
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = repo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = fgsTracker,
            clockMs = { nowMs }
        )
        val remoteClient = RemoteAiClient(
            configRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            transport = transport,
            clockMs = { nowMs }
        )
        val apiClient = IOPaintApiClient(
            remoteAiClient = remoteClient,
            quotaMonitor = quotaMonitor,
            clockMs = { nowMs }
        )
        return Triple(apiClient, quotaMonitor, repo)
    }
}
