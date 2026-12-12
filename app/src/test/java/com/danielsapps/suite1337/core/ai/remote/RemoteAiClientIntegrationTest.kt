package com.danielsapps.suite1337.core.ai.remote

import com.danielsapps.suite1337.core.remote.auth.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class RemoteAiClientIntegrationTest {

    @Test
    fun `RemoteAiTierLimits clamps image dimensions cleanly to 4096 Tier 1 and 2048 Tier 2 caps`() {
        val t1Cap = RemoteAiTierLimits.maxImageEdgeForTier(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL)
        val t2Cap = RemoteAiTierLimits.maxImageEdgeForTier(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED)
        assertEquals(4096, t1Cap)
        assertEquals(2048, t2Cap)

        // 8000x4000 (2:1) -> Tier 1: 4096x2048; Tier 2: 2048x1024
        assertEquals(4096 to 2048, RemoteAiTierLimits.computeClampedDimensions(8000, 4000, t1Cap))
        assertEquals(2048 to 1024, RemoteAiTierLimits.computeClampedDimensions(8000, 4000, t2Cap))
        // Portrait already within Tier 1 (3000x4000) -> untouched on Tier 1, clamped on Tier 2
        assertEquals(3000 to 4000, RemoteAiTierLimits.computeClampedDimensions(3000, 4000, t1Cap))
        assertEquals(1536 to 2048, RemoteAiTierLimits.computeClampedDimensions(3000, 4000, t2Cap))
    }

    @Test
    fun `real loopback HttpServer exercises Tier 1 probe, GET JSON, POST JSON, and multipart upload`() = runBlocking {
        var capturedMultipartBody = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/server-config") { ex ->
            val payload = """{"plugins":[],"modelInfos":[{"name":"lama"}]}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.createContext("/api/v1/echo-multipart") { ex ->
            val rawReq = ex.requestBody.readBytes()
            capturedMultipartBody = String(rawReq, StandardCharsets.UTF_8)
            val reply = """{"received":${rawReq.size}}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, reply.size.toLong())
            ex.responseBody.use { it.write(reply) }
        }
        server.start()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val harness = createHarness(
                prober = com.danielsapps.suite1337.core.remote.network.DefaultNetworkEndpointProber()
            )
            harness.configRepo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.IOPAINT,
                    isEnabled = true,
                    tier1LocalUrl = baseUrl,
                    allowKeylessLocalAuth = true
                )
            )

            val jsonResp = harness.client.getJson(
                serviceId = RemoteServiceId.IOPAINT,
                path = "/api/v1/server-config"
            )
            assertEquals(200, jsonResp.statusCode)
            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, jsonResp.resolvedTier)
            assertTrue(jsonResp.bodyText.contains("lama"))

            val mpResp = harness.client.executeMultipart(
                serviceId = RemoteServiceId.IOPAINT
            ) { endpoint ->
                assertEquals(RemoteAiTierLimits.TIER_1_MAX_IMAGE_EDGE_PX, endpoint.maxImageEdgePx)
                PreparedMultipartPayload(
                    path = "/api/v1/echo-multipart",
                    parts = listOf(
                        MultipartPart.TextField("prompt", "clean sky"),
                        MultipartPart.BinaryFile("image", "sample.png", "image/png", byteArrayOf(1, 2, 3, 4))
                    )
                )
            }
            assertEquals(200, mpResp.statusCode)
            assertTrue(capturedMultipartBody.contains("name=\"prompt\""))
            assertTrue(capturedMultipartBody.contains("clean sky"))
            assertTrue(capturedMultipartBody.contains("filename=\"sample.png\""))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `fails over cleanly from Tier 1 to Tier 2, re-clamping payload edge limits`() = runBlocking {
        val tier1ProbesReachable = AtomicBoolean(true)
        val observedEdgeCaps = CopyOnWriteArrayList<Int>()
        val observedUrls = CopyOnWriteArrayList<String>()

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
                cancellationToken: RemoteAiCancellationToken?
            ): RawAiTransportResponse {
                observedUrls += url
                if (url.startsWith("http://192.168.1.77")) {
                    // Simulate sudden LAN disconnect right during request -> resolver flips to Tier 2
                    tier1ProbesReachable.set(false)
                    throw IOException("LAN socket dropped")
                }
                return RawAiTransportResponse(
                    statusCode = 200,
                    headers = emptyMap(),
                    contentType = "application/json",
                    bodyBytes = """{"ok":true}""".toByteArray(StandardCharsets.UTF_8)
                )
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

        val harness = createHarness(
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val ok = if (tier == 1) tier1ProbesReachable.get() else true
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 15L else null, message = if (ok) "OK" else "Down")
            },
            transport = transport
        )
        harness.configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IOPAINT,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.77:8080",
                tier2HostedUrl = "https://iopaint.example.com",
                apiKeyOrToken = "secret-token"
            )
        )

        val resp = harness.client.executeJsonOrBinary(RemoteServiceId.IOPAINT) { endpoint ->
            observedEdgeCaps += endpoint.maxImageEdgePx
            PreparedAiPayload(
                path = "/api/v1/inpaint",
                method = "POST",
                bodyBytes = "{}".toByteArray(StandardCharsets.UTF_8),
                contentType = "application/json"
            )
        }

        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, resp.resolvedTier)
        assertEquals("https://iopaint.example.com", resp.resolvedBaseUrl)
        assertEquals(listOf(4096, 2048), observedEdgeCaps.toList())
        assertEquals(
            listOf(
                "http://192.168.1.77:8080/api/v1/inpaint",
                "https://iopaint.example.com/api/v1/inpaint"
            ),
            observedUrls.toList()
        )
    }

    @Test
    fun `enforces 1_1 GPU mutex, Tier 2 payload ceiling, 429 Retry-After backoff, cancellation, and nomedia guard`() = runBlocking {
        val concurrentInFlight = AtomicInteger(0)
        val maxConcurrentObserved = AtomicInteger(0)
        val rateLimitAttempts = AtomicInteger(0)
        var tier1Online = false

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
                cancellationToken: RemoteAiCancellationToken?
            ): RawAiTransportResponse {
                if (url.endsWith("/rate-limited") && rateLimitAttempts.getAndIncrement() == 0) {
                    return RawAiTransportResponse(
                        statusCode = 429,
                        headers = mapOf("retry-after" to "1"),
                        contentType = "application/json",
                        bodyBytes = """{"detail":"Slow down"}""".toByteArray(StandardCharsets.UTF_8)
                    )
                }
                val cur = concurrentInFlight.incrementAndGet()
                maxConcurrentObserved.updateAndGet { maxOf(it, cur) }
                Thread.sleep(25)
                concurrentInFlight.decrementAndGet()
                return RawAiTransportResponse(
                    statusCode = 200,
                    headers = emptyMap(),
                    contentType = "application/json",
                    bodyBytes = """{"ok":true}""".toByteArray(StandardCharsets.UTF_8)
                )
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

        val harness = createHarness(
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val ok = if (tier == 1) tier1Online else true
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 20L else null, message = if (ok) "OK" else "LAN down")
            },
            transport = transport
        )

        harness.configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IOPAINT,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.88:8080",
                tier2HostedUrl = "https://iopaint.example.com",
                apiKeyOrToken = "iopaint-secret"
            )
        )
        harness.configRepo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.89:11434",
                tier2HostedUrl = "https://llm.example.com",
                apiKeyOrToken = "openai-secret"
            )
        )

        // 1) 1/1 GPU Mutex serialization under concurrent IOPaint calls
        (1..4).map {
            async {
                harness.client.getJson(RemoteServiceId.IOPAINT, "/api/v1/model")
            }
        }.awaitAll()
        assertEquals(1, maxConcurrentObserved.get())

        // 2) Tier 2 20 MiB payload ceiling blocks 21 MiB Tier 2 upload when Tier 1 is unreachable
        try {
            harness.client.executeJsonOrBinary(RemoteServiceId.IOPAINT) {
                PreparedAiPayload(
                    path = "/api/v1/inpaint",
                    bodyBytes = ByteArray(21 * 1024 * 1024),
                    contentType = "application/octet-stream"
                )
            }
            fail("Expected RemoteAiPayloadTooLargeException on Tier 2 >20 MiB payload")
        } catch (ex: RemoteAiPayloadTooLargeException) {
            assertEquals(ServiceTransferPolicy.GPU_TIER_2_CEILING_BYTES, ex.ceilingBytes)
        }

        // 3) 429 Retry-After recovers automatically on retry
        val retryResp = harness.client.getJson(RemoteServiceId.IOPAINT, "/rate-limited")
        assertEquals(200, retryResp.statusCode)
        assertEquals(2, rateLimitAttempts.get())

        // 4) Cancelled token aborts before transport invocation
        val cancelToken = RemoteAiCancellationToken().also { it.cancel() }
        try {
            harness.client.getJson(RemoteServiceId.IOPAINT, "/api/v1/model", cancellationToken = cancelToken)
            fail("Expected CancellationException when token already cancelled")
        } catch (_: CancellationException) {
            // Expected
        }

        // 5) CloudAiPrivacyGuard blocks .nomedia items on Tier 2 Hosted OpenAI-Compatible, allows Tier 1 LAN
        try {
            harness.client.postJson(
                serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
                path = "/v1/chat/completions",
                jsonBody = "{}",
                sourcePathOrUri = "/storage/emulated/0/Private/.nomedia/secret.jpg"
            )
            fail("Expected RemoteAiPrivacyBlockedException for .nomedia folder on Tier 2")
        } catch (_: RemoteAiPrivacyBlockedException) {
            // Expected
        }

        tier1Online = true
        harness.resolver.recheckLocalTier1(RemoteServiceId.OPENAI_COMPATIBLE)
        val tier1PrivateResp = harness.client.postJson(
            serviceId = RemoteServiceId.OPENAI_COMPATIBLE,
            path = "/v1/chat/completions",
            jsonBody = "{}",
            sourcePathOrUri = "/storage/emulated/0/Private/.nomedia/secret.jpg"
        )
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, tier1PrivateResp.resolvedTier)
    }

    @Test
    fun `coroutine Job cancellation aborts slow loopback request without Tier 2 failover and releases GPU mutex`() = runBlocking {
        val requestStarted = AtomicBoolean(false)
        val tier2Hits = AtomicInteger(0)
        val releaseSlow = java.util.concurrent.CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/slow") { ex ->
            requestStarted.set(true)
            releaseSlow.await(3, java.util.concurrent.TimeUnit.SECONDS)
            val reply = """{"ok":true}""".toByteArray(StandardCharsets.UTF_8)
            runCatching {
                ex.sendResponseHeaders(200, reply.size.toLong())
                ex.responseBody.use { it.write(reply) }
            }
        }
        server.createContext("/fast") { ex ->
            val reply = """{"ok":true,"fast":true}""".toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, reply.size.toLong())
            ex.responseBody.use { it.write(reply) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val harness = createHarness(
                prober = EndpointProber { _, _, tier, url, _, _ ->
                    if (tier == 2) tier2Hits.incrementAndGet()
                    TierProbeOutcome(tier, url, reachable = (tier == 1), latencyMs = if (tier == 1) 5L else null, message = "OK")
                }
            )
            harness.configRepo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.IOPAINT,
                    isEnabled = true,
                    tier1LocalUrl = baseUrl,
                    tier2HostedUrl = "https://should-not-hit.example.com",
                    allowKeylessLocalAuth = true
                )
            )
            val job = async(kotlinx.coroutines.Dispatchers.IO) {
                harness.client.getJson(RemoteServiceId.IOPAINT, "/slow", cancellationToken = null)
            }
            val deadline = System.currentTimeMillis() + 2_000L
            while (!requestStarted.get() && System.currentTimeMillis() < deadline) {
                delay(10)
            }
            assertTrue("Expected /slow request to reach loopback server", requestStarted.get())
            job.cancel()
            var cancelled = false
            try {
                job.await()
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                releaseSlow.countDown()
            }
            assertTrue("Expected CancellationException on coroutine Job.cancel()", cancelled)
            assertEquals("Cancelled request must not fail over to Tier 2", 0, tier2Hits.get())

            // GPU mutex must be released immediately so next request succeeds without deadlock
            val followUp = kotlinx.coroutines.withTimeout(3_000L) {
                harness.client.getJson(RemoteServiceId.IOPAINT, "/fast")
            }
            assertEquals(200, followUp.statusCode)
            assertTrue(followUp.bodyText.contains("fast"))
        } finally {
            releaseSlow.countDown()
            server.stop(0)
        }
    }

    private data class Harness(
        val configRepo: ServerConfigRepository,
        val resolver: TwoTierEndpointResolver,
        val policy: ServiceTransferPolicy,
        val quotaMonitor: ServiceQuotaMonitor,
        val client: RemoteAiClient
    )

    private fun createHarness(
        prober: EndpointProber,
        transport: RemoteAiHttpTransport = HttpUrlConnectionRemoteAiTransport()
    ): Harness {
        val nowMs = 1_760_000_000_000L
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
        val resolver = TwoTierEndpointResolver(configRepository = repo, prober = prober)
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
        val client = RemoteAiClient(
            configRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = quotaMonitor,
            privacyGuard = CloudAiPrivacyGuard(
                policyProvider = {
                    com.danielsapps.suite1337.core.ai.privacy.CloudByokPolicySnapshot(allowByokCloudAi = true)
                }
            ),
            transport = transport,
            clockMs = { nowMs }
        )
        return Harness(repo, resolver, policy, quotaMonitor, client)
    }
}
