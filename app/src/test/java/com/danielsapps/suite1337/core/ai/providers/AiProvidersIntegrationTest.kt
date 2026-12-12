package com.danielsapps.suite1337.core.ai.providers

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot
import com.danielsapps.suite1337.core.ai.privacy.SanitizedOutboundImage
import com.danielsapps.suite1337.core.ai.quota.CloudAiQuotaManager
import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.RawAiTransportResponse
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpTransport
import com.danielsapps.suite1337.core.ai.remote.RemoteAiPrivacyBlockedException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiQuotaExceededException
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.charset.StandardCharsets

class AiProvidersIntegrationTest {

    private class RecordedHttpCall(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val bodyText: String,
        val parts: List<MultipartPart> = emptyList()
    )

    private class FakeTransport(
        private val handler: (method: String, url: String, body: String, parts: List<MultipartPart>) -> RawAiTransportResponse
    ) : RemoteAiHttpTransport {
        val calls = mutableListOf<RecordedHttpCall>()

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
            val bodyStr = bodyBytes?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            calls += RecordedHttpCall(method, url, headers, bodyStr)
            return handler(method, url, bodyStr, emptyList())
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
        ): RawAiTransportResponse {
            calls += RecordedHttpCall(method, url, headers, "", parts)
            return handler(method, url, "", parts)
        }
    }

    private fun jsonReply(statusCode: Int, json: String) = RawAiTransportResponse(
        statusCode = statusCode,
        headers = emptyMap(),
        contentType = "application/json",
        bodyBytes = json.toByteArray(StandardCharsets.UTF_8)
    )

    private fun sampleSanitizedImage() = SanitizedOutboundImage(
        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
        mimeType = "image/jpeg",
        width = 4,
        height = 4,
        exifMetadataStripped = true,
        removedMetadataSegments = 1,
        wasDownscaled = false
    )

    @Test
    fun `disabled or hard-blocked Cloud BYOK emits ZERO probes and ZERO HTTP transport calls`() = runBlocking {
        var policy = CloudByokPolicySnapshot(allowByokCloudAi = false, hardBlockCloudAi = false)
        val probeCount = mutableListOf<String>()
        val prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
            probeCount += baseUrl
            TierProbeOutcome(tier, baseUrl, reachable = true, latencyMs = 5L, statusCode = 200, message = "OK")
        }
        val transport = FakeTransport { _, _, _, _ -> jsonReply(200, "{}") }

        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                isEnabled = true,
                apiKeyOrToken = "AIza-key"
            )
        )

        val resolver = TwoTierEndpointResolver(configRepo, prober = prober)
        val usageDao = InMemoryServiceUsageDao()
        val policyMgr = ServiceTransferPolicy()
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policyMgr,
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao)
        )
        val guard = CloudAiPrivacyGuard(policyProvider = { policy })
        val client = RemoteAiClient(configRepo, resolver, policyMgr, quotaMonitor, guard, transport)
        val quotaManager = CloudAiQuotaManager(usageDao, configRepo)
        val gemini = GeminiCloudByokAdapter(client, configRepo, quotaManager)

        // Strictly OFF by default -> throws before ANY probe or HTTP call
        try {
            gemini.analyzeImage(sampleSanitizedImage())
            fail("Expected RemoteAiPrivacyBlockedException when allowByokCloudAi=false")
        } catch (_: RemoteAiPrivacyBlockedException) {
            assertEquals(0, probeCount.size)
            assertEquals(0, transport.calls.size)
        }

        // Kill switch also blocks even when allowByokCloudAi = true
        policy = CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = true)
        try {
            gemini.analyzeImage(sampleSanitizedImage())
            fail("Expected RemoteAiPrivacyBlockedException when hardBlockCloudAi=true")
        } catch (_: RemoteAiPrivacyBlockedException) {
            assertEquals(0, probeCount.size)
            assertEquals(0, transport.calls.size)
        }
    }

    @Test
    fun `SelfHostedVisionLlmAdapter handles 2-tier failover, Ollama api fallback, vision JSON, batch rename, and prompt refine`() = runBlocking {
        val nowMs = 50_000_000L
        val prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
            if (tier == 1) {
                TierProbeOutcome(1, baseUrl, reachable = false, latencyMs = null, message = "LAN timeout")
            } else {
                TierProbeOutcome(2, baseUrl, reachable = true, latencyMs = 15L, statusCode = 200, message = "Hosted OK")
            }
        }
        val transport = FakeTransport { _, url, body, _ ->
            when {
                url.endsWith("/v1/models") -> jsonReply(404, """{"detail":"not found"}""")
                url.endsWith("/api/tags") -> jsonReply(200, """{"models":[{"name":"qwen2.5vl:7b"}]}""")
                url.endsWith("/v1/chat/completions") && body.contains("suggested_stem") ->
                    jsonReply(
                        200,
                        """{"choices":[{"message":{"content":"```json\n[{\"id\":\"1\",\"suggested_stem\":\"golden_sunset_beach\",\"reason\":\"Beach sunset\"}]\n```"}}],"usage":{"prompt_tokens":45,"completion_tokens":20,"total_tokens":65}}"""
                    )
                url.endsWith("/v1/chat/completions") && body.contains("refined_prompt") ->
                    jsonReply(
                        200,
                        """{"choices":[{"message":{"content":"{\"refined_prompt\":\"cinematic alpine lake at twilight, crisp reflection\",\"negative_prompt\":\"blurry, washed out\",\"notes\":\"Added lighting\"}"}}],"usage":{"prompt_tokens":30,"completion_tokens":25,"total_tokens":55}}"""
                    )
                url.endsWith("/v1/chat/completions") -> jsonReply(404, """{"error":"v1 disabled"}""")
                url.endsWith("/api/chat") ->
                    jsonReply(
                        200,
                        """{"message":{"content":"{\"tags\":[\"Mountain\",\"Sunset\"],\"description\":\"Golden alpine ridge at dusk.\",\"ocr_text\":\"TRAIL 42\",\"suggested_filename\":\"alpine_ridge_dusk\"}"},"prompt_eval_count":110,"eval_count":42}"""
                    )
                else -> jsonReply(200, "{}")
            }
        }

        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher(), clockMs = { nowMs })
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SELF_HOSTED_LLM,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.90:11434",
                tier2HostedUrl = "https://ollama.example.com",
                modelName = "qwen2.5vl:7b",
                allowKeylessLocalAuth = true
            )
        )
        val resolver = TwoTierEndpointResolver(configRepo, prober = prober, clockMs = { nowMs })
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy { nowMs }
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }),
            clockMs = { nowMs }
        )
        val guard = CloudAiPrivacyGuard(
            policyProvider = { CloudByokPolicySnapshot(allowByokCloudAi = false, hardBlockCloudAi = true) }
        )
        val client = RemoteAiClient(configRepo, resolver, policy, quotaMonitor, guard, transport, clockMs = { nowMs })
        val quotaManager = CloudAiQuotaManager(usageDao, configRepo, clockMs = { nowMs })
        val adapter = SelfHostedVisionLlmAdapter(client, configRepo, quotaManager)

        // 1. /v1/models 404 falls back cleanly to Ollama /api/tags
        val models = adapter.listModels()
        assertEquals(listOf("qwen2.5vl:7b"), models.map { it.id })

        // 2. /v1/chat/completions 404 falls back cleanly to Ollama /api/chat and parses JSON
        val analysis = adapter.analyzeImage(sampleSanitizedImage(), AiVisionTaskKind.FULL_ENRICHMENT)
        assertEquals(listOf("mountain", "sunset"), analysis.tags)
        assertEquals("Golden alpine ridge at dusk.", analysis.description)
        assertEquals("TRAIL 42", analysis.ocrText)
        assertEquals("alpine_ridge_dusk", analysis.suggestedFilenameStem)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, analysis.resolvedTier)
        assertEquals(110L, analysis.tokenUsage.promptTokens)
        assertEquals(42L, analysis.tokenUsage.outputTokens)

        // 3. Prompt refine
        val refined = adapter.refineDiffusionPrompt("mountain dusk")
        assertEquals("cinematic alpine lake at twilight, crisp reflection", refined.positivePrompt)
        assertEquals("blurry, washed out", refined.negativePrompt)

        // 4. Batch rename
        val (renames, _) = adapter.suggestBatchRename(
            listOf(AiBatchRenameInput(id = "1", currentFileName = "IMG_001.jpg"))
        )
        assertEquals("golden_sunset_beach", renames.single().suggestedStem)
    }

    @Test
    fun `GeminiCloudByokAdapter and OpenAiCompatibleByokAdapter parse vision, Nano Banana, Imagen, and mask PNG edits and enforce hard caps`() = runBlocking {
        val nowMs = 90_000_000L
        val generatedBytes = byteArrayOf(1, 2, 3, 4, 5, 6)
        val generatedB64 = Base64Codec.encode(generatedBytes)
        val prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
            TierProbeOutcome(tier, baseUrl, reachable = true, latencyMs = 10L, statusCode = 200, message = "OK")
        }
        val transport = FakeTransport { _, url, body, parts ->
            when {
                url.contains("generativelanguage.googleapis.com") && url.contains(":predict") ->
                    jsonReply(200, """{"predictions":[{"bytesBase64Encoded":"$generatedB64","mimeType":"image/png"}]}""")
                url.contains("generativelanguage.googleapis.com") && url.contains("gemini-2.5-flash-image:generateContent") ->
                    jsonReply(
                        200,
                        """{"candidates":[{"content":{"parts":[{"text":"Edited cleanly"},{"inlineData":{"mimeType":"image/png","data":"$generatedB64"}}]}}],"usageMetadata":{"promptTokenCount":80,"candidatesTokenCount":40,"totalTokenCount":120}}"""
                    )
                url.contains("generativelanguage.googleapis.com") && url.contains(":generateContent") ->
                    jsonReply(
                        200,
                        """{"candidates":[{"content":{"parts":[{"text":"{\"tags\":[\"cat\",\"indoor\"],\"description\":\"Tabby cat on sofa.\",\"ocr_text\":\"\"}"}]}}],"usageMetadata":{"promptTokenCount":50,"candidatesTokenCount":25,"totalTokenCount":75}}"""
                    )
                url.contains("/v1/images/edits") -> {
                    assertTrue(parts.any { it is MultipartPart.BinaryFile && it.fieldName == "mask" })
                    jsonReply(
                        200,
                        """{"data":[{"b64_json":"$generatedB64","revised_prompt":"Clean openAI edit"}],"usage":{"input_tokens":70,"output_tokens":30,"total_tokens":100}}"""
                    )
                }
                else -> jsonReply(200, """{"choices":[]}""")
            }
        }

        val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher(), clockMs = { nowMs })
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.GEMINI_CLOUD,
                isEnabled = true,
                apiKeyOrToken = "AIza-gemini",
                dailyRequestCap = 3,
                dailyImageCallCap = 2
            )
        )
        configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                isEnabled = true,
                tier2HostedUrl = "https://api.openai.com",
                apiKeyOrToken = "sk-openai"
            )
        )
        val resolver = TwoTierEndpointResolver(configRepo, prober = prober, clockMs = { nowMs })
        val usageDao = InMemoryServiceUsageDao()
        val policy = ServiceTransferPolicy { nowMs }
        val quotaMonitor = ServiceQuotaMonitor(
            configRepository = configRepo,
            hiddenFeatureIdsFlow = MutableStateFlow(emptySet()),
            endpointResolver = resolver,
            transferPolicy = policy,
            usageDao = usageDao,
            fgsQuotaTracker = ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }),
            clockMs = { nowMs }
        )
        val guard = CloudAiPrivacyGuard(
            policyProvider = { CloudByokPolicySnapshot(allowByokCloudAi = true, hardBlockCloudAi = false) }
        )
        val client = RemoteAiClient(configRepo, resolver, policy, quotaMonitor, guard, transport, clockMs = { nowMs })
        val quotaManager = CloudAiQuotaManager(usageDao, configRepo, clockMs = { nowMs })

        val gemini = GeminiCloudByokAdapter(client, configRepo, quotaManager)
        val openAi = OpenAiCompatibleByokAdapter(client, configRepo, quotaManager)

        // 1. Gemini Vision
        val visionRes = gemini.analyzeImage(sampleSanitizedImage(), AiVisionTaskKind.FULL_ENRICHMENT)
        assertEquals(listOf("cat", "indoor"), visionRes.tags)
        assertEquals("Tabby cat on sofa.", visionRes.description)

        // 2. Gemini Nano Banana image gen
        val nanoRes = gemini.generateOrEditImage(prompt = "Watercolor cottage", modelOverride = "gemini-2.5-flash-image")
        assertArrayEquals(generatedBytes, nanoRes.imageBytes)
        assertEquals("Edited cleanly", nanoRes.textNote)

        // 3. Gemini Imagen masked edit
        val maskPng = OpenAiMaskPngEncoder.encodeOpaqueMaskPng(floatArrayOf(1f, 0f, 1f, 0f), 2, 2)
        val imagenRes = gemini.generateOrEditImage(
            prompt = "Replace background with ocean",
            sourceImage = sampleSanitizedImage(),
            maskPngBytes = maskPng,
            modelOverride = "imagen-3.0-capability-001"
        )
        assertArrayEquals(generatedBytes, imagenRes.imageBytes)

        // 4. Fourth Gemini request exceeds dailyRequestCap = 3 and blocks BEFORE transport
        val callsBeforeCap = transport.calls.size
        try {
            gemini.analyzeImage(sampleSanitizedImage())
            fail("Expected RemoteAiQuotaExceededException after 3rd request")
        } catch (expected: RemoteAiQuotaExceededException) {
            assertEquals(callsBeforeCap, transport.calls.size)
        }

        // 5. OpenAI masked edit with pure-Kotlin transparent-mask PNG encoder
        val openAiMask = OpenAiMaskPngEncoder.encodeOpenAiInpaintMaskPng(floatArrayOf(1f, 0f, 0f, 1f), 2, 2)
        // Verify PNG magic signature
        assertEquals(0x89.toByte(), openAiMask[0])
        assertEquals(0x50.toByte(), openAiMask[1])
        val oaiEdit = openAi.editImage(
            prompt = "Add hat",
            sourcePngOrImage = sampleSanitizedImage(),
            openAiMaskPngBytes = openAiMask
        )
        assertArrayEquals(generatedBytes, oaiEdit.imageBytes)
        assertEquals(1, quotaManager.getSummary(RemoteServiceId.OPENAI_COMPATIBLE).rolling24hImageCalls)
    }
}
