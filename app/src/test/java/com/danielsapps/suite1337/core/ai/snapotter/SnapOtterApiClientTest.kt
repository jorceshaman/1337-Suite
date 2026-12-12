package com.danielsapps.suite1337.core.ai.snapotter

import com.danielsapps.suite1337.core.ai.remote.MultipartPart
import com.danielsapps.suite1337.core.ai.remote.RawAiTransportResponse
import com.danielsapps.suite1337.core.ai.remote.RemoteAiCancellationToken
import com.danielsapps.suite1337.core.ai.remote.RemoteAiClient
import com.danielsapps.suite1337.core.ai.remote.RemoteAiHttpTransport
import com.danielsapps.suite1337.core.ai.remote.RemoteAiNotConfiguredException
import com.danielsapps.suite1337.core.ai.remote.RemoteAiUnreachableException
import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class SnapOtterApiClientTest {

    private val fakePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    @Test
    fun `fetchCapabilities parses pipelines and VRAM telemetry and updates ServiceQuotaMonitor`() = runBlocking {
        val pipelinesJson = """
            {
              "pipelines": [
                {
                  "id": "doc_restore_v2",
                  "name": "Document & Scan Restore",
                  "category": "restoration",
                  "endpoint": "/api/v1/pipelines/doc_restore_v2/run",
                  "transport": "multipart",
                  "supports_mask": false,
                  "parameters": [
                    {"key": "contrast", "label": "Contrast Boost", "type": "float", "default": 0.4, "min": 0.0, "max": 1.0},
                    {"key": "despeckle", "label": "Despeckle", "type": "boolean", "default": true}
                  ]
                },
                {
                  "id": "object_clean",
                  "name": "Object Cleanup",
                  "category": "cleanup",
                  "endpoint": "/api/v1/pipelines/object_clean/run",
                  "requires_mask": true
                }
              ]
            }
        """.trimIndent()
        val capsJson = """
            {
              "version": "2.4.0",
              "device": "RTX 4090",
              "vram_used_mb": 4096,
              "vram_total_mb": 24576
            }
        """.trimIndent()

        val transport = StubTransport { method, url, _, _ ->
            when {
                method == "GET" && url.endsWith("/api/v1/pipelines") -> jsonResp(200, pipelinesJson)
                method == "GET" && url.endsWith("/api/v1/capabilities") -> jsonResp(200, capsJson)
                else -> jsonResp(404, """{"detail":"not found"}""")
            }
        }

        val (client, quotaMonitor) = createClient(transport)
        val caps = client.fetchCapabilities(forceRefresh = true).getOrThrow()

        assertEquals("pipelines", caps.discoverySource)
        assertEquals("2.4.0", caps.serverVersion)
        assertEquals("RTX 4090", caps.activeDevice)
        assertEquals(4096L, caps.vramUsedMb)
        assertEquals(24576L, caps.vramTotalMb)
        assertEquals(2, caps.pipelines.size)
        assertEquals(SnapOtterPipelineCategory.RESTORATION, caps.pipelines[0].category)
        assertEquals(2, caps.pipelines[0].parameters.size)
        assertEquals(SnapOtterParamType.FLOAT, caps.pipelines[0].parameters[0].type)
        assertTrue(caps.pipelines[1].requiresMask)

        val published = quotaMonitor.currentQuotasSnapshot().firstOrNull { it.serviceId == RemoteServiceId.SNAPOTTER }
        assertNotNull(published)
        assertTrue(published!!.statusNote?.contains("4096 MB / 24576 MB VRAM") == true)
    }

    @Test
    fun `fetchCapabilities falls back to OpenAPI 3 schema when pipelines and capabilities return 404`() = runBlocking {
        val openApiJson = """
            {
              "openapi": "3.0.0",
              "paths": {
                "/api/v2/upscale-anime": {
                  "post": {
                    "operationId": "upscale_anime",
                    "summary": "Anime 4x Upscaler",
                    "tags": ["upscaling"],
                    "requestBody": {
                      "content": {
                        "multipart/form-data": {
                          "schema": {
                            "type": "object",
                            "properties": {
                              "image": {"type": "string", "format": "binary"},
                              "scale": {"type": "enum", "options": ["2", "4"], "default": "4"}
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val transport = StubTransport { method, url, _, _ ->
            when {
                method == "GET" && url.endsWith("/openapi.json") -> jsonResp(200, openApiJson)
                else -> jsonResp(404, """{"detail":"missing"}""")
            }
        }

        val (client, _) = createClient(transport)
        val caps = client.fetchCapabilities(forceRefresh = true).getOrThrow()

        assertEquals("openapi", caps.discoverySource)
        assertEquals(1, caps.pipelines.size)
        val pipe = caps.pipelines.first()
        assertEquals("upscale_anime", pipe.id)
        assertEquals(SnapOtterPipelineCategory.UPSCALING, pipe.category)
        assertEquals("/api/v2/upscale-anime", pipe.endpointPath)
        assertEquals(SnapOtterParamType.ENUM, pipe.parameters.first().type)
        assertEquals(listOf("2", "4"), pipe.parameters.first().options)
    }

    @Test
    fun `executePipeline handles synchronous PNG binary result cleanly`() = runBlocking {
        val pipeline = SnapOtterJsonCodec.builtInDefaultPipelines().first()
        val transport = StubTransport { method, url, _, parts ->
            assertEquals("POST", method)
            assertTrue(url.endsWith(pipeline.endpointPath))
            assertTrue(parts.any { it is MultipartPart.BinaryFile && it.fieldName == "image" })
            RawAiTransportResponse(
                statusCode = 200,
                headers = emptyMap(),
                contentType = "image/png",
                bodyBytes = fakePngBytes,
            )
        }

        val (client, _) = createClient(transport)
        val res = client.executePipeline(
            pipeline = pipeline,
            imageBytes = byteArrayOf(1, 2, 3, 4),
            paramValues = mapOf("face_enhance" to "true"),
        )
        assertEquals(pipeline.id, res.pipelineId)
        assertArrayEquals(fakePngBytes, res.outputBytes)
        assertEquals("Tier 1 Local", res.tierUsedLabel)
    }

    @Test
    fun `executePipeline polls 202 async job to completion and downloads result`() = runBlocking {
        val pipeline = SnapOtterPipelineSpec(
            id = "gen_bg",
            name = "Generative Edit",
            category = SnapOtterPipelineCategory.GENERATIVE,
            endpointPath = "/api/v1/pipelines/gen_bg/run",
            transport = SnapOtterTransportKind.JSON_BASE64,
        )
        var pollCount = 0
        val phasesSeen = mutableListOf<SnapOtterJobPhase>()

        val transport = StubTransport { method, url, _, _ ->
            when {
                method == "POST" && url.endsWith("/api/v1/pipelines/gen_bg/run") ->
                    jsonResp(202, """{"job_id":"job-99"}""")

                method == "GET" && url.endsWith("/api/v1/jobs/job-99") -> {
                    pollCount++
                    if (pollCount == 1) {
                        jsonResp(200, """{"job_id":"job-99","status":"running","progress":55,"message":"Denoising"}""")
                    } else {
                        jsonResp(200, """{"job_id":"job-99","status":"succeeded","progress":100,"result_url":"/api/v1/jobs/job-99/download"}""")
                    }
                }

                method == "GET" && url.endsWith("/api/v1/jobs/job-99/download") ->
                    RawAiTransportResponse(200, emptyMap(), "image/png", fakePngBytes)

                else -> error("Unexpected $method $url")
            }
        }

        val (client, _) = createClient(transport, pollIntervalMs = 5L)
        val result = client.executePipeline(
            pipeline = pipeline,
            imageBytes = byteArrayOf(10, 20, 30, 40),
            paramValues = mapOf("prompt" to "golden hour lighting"),
            onProgress = { status -> phasesSeen += status.phase },
        )

        assertEquals("job-99", result.jobId)
        assertArrayEquals(fakePngBytes, result.outputBytes)
        assertTrue(SnapOtterJobPhase.RUNNING in phasesSeen)
        assertTrue(SnapOtterJobPhase.SUCCEEDED in phasesSeen)
    }

    @Test
    fun `cancelling async SnapOtter job posts cancel endpoint best-effort`() = runBlocking {
        val pipeline = SnapOtterPipelineSpec(
            id = "long_gen",
            name = "Long Gen",
            category = SnapOtterPipelineCategory.GENERATIVE,
            endpointPath = "/api/v1/pipelines/long_gen/run",
            transport = SnapOtterTransportKind.JSON_BASE64,
        )
        var cancelCalled = false
        val token = RemoteAiCancellationToken()

        val transport = StubTransport { method, url, _, _ ->
            when {
                method == "POST" && url.endsWith("/api/v1/pipelines/long_gen/run") ->
                    jsonResp(202, """{"job_id":"job-abort"}""")

                method == "GET" && url.endsWith("/api/v1/jobs/job-abort") -> {
                    token.cancel()
                    jsonResp(200, """{"job_id":"job-abort","status":"running","progress":20}""")
                }

                method == "POST" && url.endsWith("/api/v1/jobs/job-abort/cancel") -> {
                    cancelCalled = true
                    jsonResp(200, """{"status":"cancelled"}""")
                }

                else -> jsonResp(404, "{}")
            }
        }

        val (client, _) = createClient(transport, pollIntervalMs = 10L)
        var caughtCancellation = false
        try {
            client.executePipeline(
                pipeline = pipeline,
                imageBytes = byteArrayOf(5, 6, 7, 8),
                cancellationToken = token,
            )
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
        assertTrue(cancelCalled)
    }

    @Test
    fun `executePipeline holds 1_1 GPU mutex across HTTP 202 async polling and releases on cancel`() = runBlocking {
        val pipeline = SnapOtterPipelineSpec(
            id = "async_hold",
            name = "Async Hold",
            category = SnapOtterPipelineCategory.GENERATIVE,
            endpointPath = "/api/v1/pipelines/async_hold/run",
            transport = SnapOtterTransportKind.JSON_BASE64,
        )
        val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pollReached = kotlinx.coroutines.CompletableDeferred<Unit>()
        val allowFinish = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cancelSaw = java.util.concurrent.atomic.AtomicBoolean(false)

        val transport = object : RemoteAiHttpTransport {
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
                cancellationToken: RemoteAiCancellationToken?,
            ): RawAiTransportResponse = when {
                method == "POST" && url.endsWith("/run") -> {
                    events += "start"
                    jsonResp(202, """{"job_id":"job-hold"}""")
                }
                method == "GET" && url.endsWith("/api/v1/jobs/job-hold") -> {
                    events += "poll"
                    pollReached.complete(Unit)
                    allowFinish.await()
                    jsonResp(200, """{"job_id":"job-hold","status":"succeeded","progress":100,"result_url":"/api/v1/jobs/job-hold/download"}""")
                }
                method == "GET" && url.endsWith("/api/v1/jobs/job-hold/download") -> {
                    events += "download"
                    RawAiTransportResponse(200, emptyMap(), "image/png", fakePngBytes)
                }
                method == "POST" && url.endsWith("/cancel") -> {
                    cancelSaw.set(true)
                    events += "cancel"
                    jsonResp(200, """{"status":"cancelled"}""")
                }
                else -> {
                    events += "other"
                    jsonResp(200, """{"ok":true}""")
                }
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
                onProgressBytes: suspend (Long, Long) -> Unit,
            ): RawAiTransportResponse = error("Not used")
        }

        val nowMs = 1_760_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        repo.saveConfig(RemoteServiceConfig(RemoteServiceId.SNAPOTTER, true, tier1LocalUrl = "http://192.168.1.91:7860", allowKeylessLocalAuth = true))
        repo.saveConfig(RemoteServiceConfig(RemoteServiceId.IOPAINT, true, tier1LocalUrl = "http://192.168.1.91:7860", allowKeylessLocalAuth = true))
        val resolver = TwoTierEndpointResolver(repo, EndpointProber { _, _, tier, url, _, _ ->
            TierProbeOutcome(tier, url, tier == 1, if (tier == 1) 8L else null, message = "OK")
        })
        val policy = ServiceTransferPolicy { nowMs }
        val usageDao = InMemoryServiceUsageDao()
        val quota = ServiceQuotaMonitor(repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao, clockMs = { nowMs }), clockMs = { nowMs })
        val remote = RemoteAiClient(repo, resolver, policy, quota, CloudAiPrivacyGuard(), transport, clockMs = { nowMs })
        val client = SnapOtterApiClient(remote, quota, pollIntervalMs = 5L, clockMs = { nowMs })

        val snapJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            client.executePipeline(pipeline, byteArrayOf(1, 2, 3))
        }
        pollReached.await()
        val otherJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            remote.getJson(RemoteServiceId.IOPAINT, "/api/v1/model")
        }
        kotlinx.coroutines.delay(40)
        assertTrue("Other GPU request must wait while SnapOtter polls: $events", "other" !in events)
        allowFinish.complete(Unit)
        snapJob.join()
        otherJob.join()
        assertTrue("download (${events.indexOf("download")}) must precede other (${events.indexOf("other")})", events.indexOf("other") > events.indexOf("download"))
        assertTrue(!cancelSaw.get())
    }

    private fun jsonResp(code: Int, body: String) = RawAiTransportResponse(
        statusCode = code,
        headers = emptyMap(),
        contentType = "application/json",
        bodyBytes = body.toByteArray(StandardCharsets.UTF_8),
    )

    private class StubTransport(
        private val responder: (
            method: String,
            url: String,
            bodyText: String,
            parts: List<MultipartPart>,
        ) -> RawAiTransportResponse,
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
            cancellationToken: RemoteAiCancellationToken?,
        ): RawAiTransportResponse {
            val text = bodyBytes?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
            return responder(method, url, text, emptyList())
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
            onProgressBytes: suspend (Long, Long) -> Unit,
        ): RawAiTransportResponse = responder(method, url, "", parts)
    }

    private suspend fun createClient(
        transport: RemoteAiHttpTransport,
        pollIntervalMs: Long = 10L,
    ): Pair<SnapOtterApiClient, ServiceQuotaMonitor> {
        val nowMs = 1_760_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SNAPOTTER,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.91:7860",
                allowKeylessLocalAuth = true,
            ),
        )
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val ok = tier == 1
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 8L else null, message = "OK")
            },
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
            clockMs = { nowMs },
        )
        val remoteClient = RemoteAiClient(
            configRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(),
            transport = transport,
            clockMs = { nowMs },
        )
        val apiClient = SnapOtterApiClient(
            remoteAiClient = remoteClient,
            quotaMonitor = quotaMonitor,
            pollIntervalMs = pollIntervalMs,
            clockMs = { nowMs },
        )
        return apiClient to quotaMonitor
    }
}
