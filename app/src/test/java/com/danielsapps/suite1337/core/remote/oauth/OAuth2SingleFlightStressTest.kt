package com.danielsapps.suite1337.core.remote.oauth

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.testing.StressSupport
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Real-thread single-flight guarantees of [OAuth2PkceCoordinator.getValidAccessToken]. */
class OAuth2SingleFlightStressTest {

    private val refreshCount = AtomicInteger(0)
    private val refreshRequestSeen = CountDownLatch(1)
    private val serverDelayMs = AtomicLong(40L)
    private val clockMs = AtomicLong(1_700_000_000_000L)
    private lateinit var repo: ServerConfigRepository
    private lateinit var server: HttpServer
    private lateinit var serverExecutor: java.util.concurrent.ExecutorService
    private lateinit var baseUrl: String

    @Before
    fun setUp() {
        repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        serverExecutor = Executors.newCachedThreadPool()
        server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = serverExecutor
        baseUrl = "http://127.0.0.1:${server.address.port}"
        server.createContext("/oauth/token") { ex ->
            ex.requestBody.readBytes()
            val n = refreshCount.incrementAndGet()
            refreshRequestSeen.countDown()
            Thread.sleep(serverDelayMs.get())
            val json = """{"access_token":"tok_v$n","refresh_token":"ref_v$n","expires_in":3600}"""
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        serverExecutor.shutdownNow()
    }

    private fun seedExpiredToken() = runBlocking {
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.BOX,
                isEnabled = true,
                oauthClientId = "cid",
                apiKeyOrToken = "tok_stale",
                refreshToken = "ref_0",
                accessTokenExpiresAtMs = clockMs.get() - 1_000L
            )
        )
    }

    private fun newCoordinator() = OAuth2PkceCoordinator(
        serverConfigRepository = repo,
        applicationId = "com.danielsapps.suite1337",
        specResolver = { id, _ ->
            OAuthProviderSpec(
                serviceId = id,
                authorizationEndpoint = "$baseUrl/oauth/authorize",
                tokenEndpoint = "$baseUrl/oauth/token",
                revocationEndpoint = "$baseUrl/oauth/revoke",
                defaultScopes = "root_readwrite"
            )
        },
        clockMs = { clockMs.get() }
    )

    @Test
    fun `sixteen real threads with an expired token trigger exactly one refresh`() {
        seedExpiredToken()
        val coordinator = newCoordinator()
        val tokens = ConcurrentLinkedQueue<String>()

        StressSupport.runOnThreads { _ ->
            tokens += runBlocking { coordinator.getValidAccessToken(RemoteServiceId.BOX) }
        }

        assertEquals(1, refreshCount.get())
        assertEquals(StressSupport.STRESS_THREADS, tokens.size)
        assertTrue(tokens.toList().toString(), tokens.all { it == "tok_v1" })
        assertEquals("ref_v1", runBlocking { repo.getConfig(RemoteServiceId.BOX).refreshToken })
    }

    @Test
    fun `sixteen threads rejecting the same 401 token trigger exactly one forced refresh`() {
        seedExpiredToken()
        runBlocking {
            repo.saveConfig(repo.getConfig(RemoteServiceId.BOX).copy(accessTokenExpiresAtMs = clockMs.get() + 600_000L))
        }
        val coordinator = newCoordinator()
        val tokens = ConcurrentLinkedQueue<String>()

        StressSupport.runOnThreads { _ ->
            repeat(3) {
                tokens += runBlocking {
                    coordinator.getValidAccessToken(
                        serviceId = RemoteServiceId.BOX,
                        forceRefresh = true,
                        rejectedAccessToken = "tok_stale"
                    )
                }
            }
        }

        assertEquals(1, refreshCount.get())
        assertTrue(tokens.toList().toString(), tokens.all { it == "tok_v1" })
    }

    @Test
    fun `cancelling one waiter does not cancel the shared refresh for the others`() = runBlocking {
        seedExpiredToken()
        serverDelayMs.set(300L)
        val coordinator = newCoordinator()

        withTimeout(10_000L) {
            val doomed = async(Dispatchers.Default) { coordinator.getValidAccessToken(RemoteServiceId.BOX) }
            val survivor = async(Dispatchers.Default) { coordinator.getValidAccessToken(RemoteServiceId.BOX) }
            check(refreshRequestSeen.await(5, TimeUnit.SECONDS)) { "refresh request never reached the server" }
            doomed.cancelAndJoin()
            assertEquals("tok_v1", survivor.await())
        }
        assertEquals(1, refreshCount.get())
        assertEquals("tok_v1", repo.getConfig(RemoteServiceId.BOX).apiKeyOrToken)
    }
}
