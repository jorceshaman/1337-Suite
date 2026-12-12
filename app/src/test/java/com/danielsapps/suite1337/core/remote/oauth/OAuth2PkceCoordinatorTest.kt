package com.danielsapps.suite1337.core.remote.oauth

import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class OAuth2PkceCoordinatorTest {

    @Test
    fun `PKCE generator matches RFC 7636 S256 test vector and MEGA is strictly excluded`() {
        val rfcVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val rfcChallenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(rfcChallenge, PkceGenerator.computeCodeChallengeS256(rfcVerifier))

        val generated = PkceGenerator.generateCodeVerifier()
        assertTrue(generated.length in 43..128)
        assertTrue(generated.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "-._~" })

        assertFalse(RemoteServiceId.entries.any { it.id.contains("mega", ignoreCase = true) })
        assertFalse(ExplorerProviderType.entries.any { it.name.contains("mega", ignoreCase = true) })
    }

    @Test
    fun `OAuth2 PKCE authorization code exchange, single-flight refresh, and revocation work end-to-end`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val cipher = JvmAesGcmTestCipher()
        val repo = ServerConfigRepository(vaultStore = vaultStore, cipher = cipher)
        val fakeClockMs = AtomicLong(1_700_000_000_000L)
        val refreshPostCount = AtomicInteger(0)
        val revokePostCount = AtomicInteger(0)
        var lastExchangeBody = ""
        var lastRevokeBody = ""

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/oauth/token") { ex ->
            val reqBody = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val json = if ("grant_type=authorization_code" in reqBody) {
                lastExchangeBody = reqBody
                """{"access_token":"access_initial_1","refresh_token":"refresh_tok_1","expires_in":120,"scope":"https://www.googleapis.com/auth/drive"}"""
            } else {
                val n = refreshPostCount.incrementAndGet()
                Thread.sleep(60L)
                """{"access_token":"access_refreshed_$n","refresh_token":"refresh_tok_2","expires_in":3600}"""
            }
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/oauth/revoke") { ex ->
            lastRevokeBody = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            revokePostCount.incrementAndGet()
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        server.start()

        try {
            val coordinator = OAuth2PkceCoordinator(
                serverConfigRepository = repo,
                applicationId = "com.danielsapps.suite1337",
                specResolver = { id, _ ->
                    OAuthProviderSpec(
                        serviceId = id,
                        authorizationEndpoint = "$baseUrl/oauth/authorize",
                        tokenEndpoint = "$baseUrl/oauth/token",
                        revocationEndpoint = "$baseUrl/oauth/revoke",
                        defaultScopes = "https://www.googleapis.com/auth/drive"
                    )
                },
                clockMs = { fakeClockMs.get() }
            )

            // 1. Prepare authorization launch with S256 PKCE
            val launch = coordinator.prepareAuthorizationRequest(
                serviceId = RemoteServiceId.GOOGLE_DRIVE,
                clientId = "client_123.apps.googleusercontent.com"
            )
            assertEquals("com.danielsapps.suite1337://oauth2redirect", launch.redirectUri)
            assertTrue(launch.authorizationUrl.contains("code_challenge_method=S256"))
            assertTrue(launch.authorizationUrl.contains("state=${launch.state}"))

            // 2. Mismatched CSRF state is rejected
            val badStateResult = coordinator.handleRedirectUri(
                "com.danielsapps.suite1337://oauth2redirect?code=abc&state=tampered_state"
            )
            assertTrue(badStateResult.isFailure)

            // 3. Valid redirect completes code exchange + encrypted vault persistence
            val okResult = coordinator.handleRedirectUri(
                "com.danielsapps.suite1337://oauth2redirect?code=auth_code_99&state=${launch.state}"
            )
            assertTrue(okResult.isSuccess)
            val saved = okResult.getOrThrow()
            assertTrue(saved.isEnabled)
            assertEquals("access_initial_1", saved.apiKeyOrToken)
            assertEquals("refresh_tok_1", saved.refreshToken)
            assertTrue(lastExchangeBody.contains("code=auth_code_99"))
            assertTrue(lastExchangeBody.contains("code_verifier="))

            // 4. Advance clock past expiry and verify single-flight deduplication across 8 concurrent callers
            fakeClockMs.addAndGet(110_000L)
            val tokens = (1..8).map {
                async { coordinator.getValidAccessToken(RemoteServiceId.GOOGLE_DRIVE) }
            }.awaitAll()
            assertEquals(1, refreshPostCount.get())
            assertTrue(tokens.all { it == "access_refreshed_1" })
            assertEquals("refresh_tok_2", repo.getConfig(RemoteServiceId.GOOGLE_DRIVE).refreshToken)

            // 5. Disconnect & revoke clears local tokens and hits revocation endpoint
            val revokeRes = coordinator.disconnectAndRevoke(RemoteServiceId.GOOGLE_DRIVE, clearClientCredentials = false)
            assertTrue(revokeRes.getOrNull() == true)
            assertEquals(1, revokePostCount.get())
            assertTrue(lastRevokeBody.contains("token=refresh_tok_2"))
            val cleared = repo.getConfig(RemoteServiceId.GOOGLE_DRIVE)
            assertEquals("", cleared.apiKeyOrToken)
            assertEquals("", cleared.refreshToken)
            assertEquals("client_123.apps.googleusercontent.com", cleared.oauthClientId)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun `SEC-5 SEC-6 onTokensUpdated re-entrant getValidAccessToken does not deadlock and rejectedAccessToken deduplicates 401 refresh`() = runBlocking {
        val vaultStore = InMemoryEncryptedVaultStore()
        val cipher = JvmAesGcmTestCipher()
        val repo = ServerConfigRepository(vaultStore = vaultStore, cipher = cipher)
        val clockMs = AtomicLong(1_700_000_000_000L)
        val refreshCount = AtomicInteger(0)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/oauth/token") { ex ->
            val n = refreshCount.incrementAndGet()
            Thread.sleep(40L)
            val json = """{"access_token":"tok_v$n","refresh_token":"ref_v$n","expires_in":3600}"""
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()

        try {
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.BOX,
                    isEnabled = true,
                    oauthClientId = "cid",
                    apiKeyOrToken = "tok_stale",
                    refreshToken = "ref_0",
                    accessTokenExpiresAtMs = clockMs.get() + 600_000L
                )
            )
            lateinit var coordinator: OAuth2PkceCoordinator
            var reentrantToken: String? = null
            coordinator = OAuth2PkceCoordinator(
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
                onTokensUpdated = { id ->
                    // Simulates AppContainer calling refreshQuota/endpoint resolve that re-enters getValidAccessToken
                    reentrantToken = coordinator.getValidAccessToken(id, forceRefresh = false)
                },
                clockMs = { clockMs.get() }
            )

            // 6 concurrent callers rejecting the exact same stale token must only trigger 1 refresh
            // and never deadlock with onTokensUpdated.
            val results = withTimeout(3_000L) {
                (1..6).map {
                    async {
                        coordinator.getValidAccessToken(
                            serviceId = RemoteServiceId.BOX,
                            forceRefresh = true,
                            rejectedAccessToken = "tok_stale"
                        )
                    }
                }.awaitAll()
            }
            assertEquals(1, refreshCount.get())
            assertTrue(results.all { it == "tok_v1" })
            assertEquals("tok_v1", reentrantToken)

            // A late 7th caller still carrying the old rejectedAccessToken also reuses tok_v1 without refreshing again.
            val lateToken = coordinator.getValidAccessToken(
                serviceId = RemoteServiceId.BOX,
                forceRefresh = true,
                rejectedAccessToken = "tok_stale"
            )
            assertEquals(1, refreshCount.get())
            assertEquals("tok_v1", lateToken)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
