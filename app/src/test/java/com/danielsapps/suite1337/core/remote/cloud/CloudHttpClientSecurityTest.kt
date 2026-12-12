package com.danielsapps.suite1337.core.remote.cloud

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.oauth.OAuth2PkceCoordinator
import com.danielsapps.suite1337.core.remote.oauth.OAuthProviderSpec
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CloudHttpClientSecurityTest {

    @Test
    fun `SEC-8 redirects convert POST on 302 to bodyless GET and preserve POST on 308`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val coordinator = OAuth2PkceCoordinator(repo, "com.danielsapps.suite1337")

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        var methodAt302Target = ""
        var bodyAt302Target = "UNSET"
        var contentTypeAt302Target: String? = "UNSET"

        var methodAt308Target = ""
        var bodyAt308Target = ""

        server.createContext("/redir-302") { ex ->
            ex.requestBody.readBytes()
            ex.responseHeaders.add("Location", "$baseUrl/target-302")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
        server.createContext("/target-302") { ex ->
            methodAt302Target = ex.requestMethod
            bodyAt302Target = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            contentTypeAt302Target = ex.requestHeaders.getFirst("Content-Type")
            val ok = "ok-302".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, ok.size.toLong())
            ex.responseBody.use { it.write(ok) }
        }
        server.createContext("/redir-308") { ex ->
            ex.requestBody.readBytes()
            ex.responseHeaders.add("Location", "$baseUrl/target-308")
            ex.sendResponseHeaders(308, -1)
            ex.close()
        }
        server.createContext("/target-308") { ex ->
            methodAt308Target = ex.requestMethod
            bodyAt308Target = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val ok = "ok-308".toByteArray(StandardCharsets.UTF_8)
            ex.sendResponseHeaders(200, ok.size.toLong())
            ex.responseBody.use { it.write(ok) }
        }
        server.start()

        try {
            val client = CloudHttpClient(repo, coordinator)
            val r302 = client.requestBytes(
                serviceId = RemoteServiceId.BOX,
                method = "POST",
                url = "$baseUrl/redir-302",
                headers = mapOf("Content-Type" to "application/json"),
                bodyBytes = """{"secret":"payload"}""".toByteArray(StandardCharsets.UTF_8),
                includeBearerAuth = false
            )
            assertEquals(200, r302.statusCode)
            assertEquals("ok-302", String(r302.bodyBytes, StandardCharsets.UTF_8))
            assertEquals("GET", methodAt302Target)
            assertEquals("", bodyAt302Target)
            assertNull(contentTypeAt302Target)

            val r308 = client.requestBytes(
                serviceId = RemoteServiceId.BOX,
                method = "POST",
                url = "$baseUrl/redir-308",
                headers = mapOf("Content-Type" to "application/json"),
                bodyBytes = """{"keep":"body"}""".toByteArray(StandardCharsets.UTF_8),
                includeBearerAuth = false
            )
            assertEquals(200, r308.statusCode)
            assertEquals("ok-308", String(r308.bodyBytes, StandardCharsets.UTF_8))
            assertEquals("POST", methodAt308Target)
            assertEquals("""{"keep":"body"}""", bodyAt308Target)
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    @Test
    fun `SEC-6 concurrent 401 and 429 retries refresh single-flight once without sticky forceRefresh`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val refreshCount = AtomicInteger(0)
        val dataCalls = AtomicInteger(0)

        val executor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
        server.executor = executor
        val baseUrl = "http://127.0.0.1:${server.address.port}"

        server.createContext("/oauth/token") { ex ->
            val n = refreshCount.incrementAndGet()
            Thread.sleep(30L)
            val json = """{"access_token":"fresh_tok_$n","refresh_token":"ref_$n","expires_in":3600}"""
            val bytes = json.toByteArray(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/data") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            val n = dataCalls.incrementAndGet()
            when {
                auth == "Bearer stale_tok" -> {
                    ex.sendResponseHeaders(401, -1)
                    ex.close()
                }
                n == 2 -> {
                    ex.responseHeaders.add("Retry-After", "0")
                    ex.sendResponseHeaders(429, -1)
                    ex.close()
                }
                else -> {
                    val bytes = "ok:$auth".toByteArray(StandardCharsets.UTF_8)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.start()

        try {
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.ONEDRIVE,
                    isEnabled = true,
                    oauthClientId = "cid",
                    apiKeyOrToken = "stale_tok",
                    refreshToken = "ref_0",
                    accessTokenExpiresAtMs = Long.MAX_VALUE / 2
                )
            )
            val coordinator = OAuth2PkceCoordinator(
                serverConfigRepository = repo,
                applicationId = "com.danielsapps.suite1337",
                specResolver = { id, _ ->
                    OAuthProviderSpec(
                        serviceId = id,
                        authorizationEndpoint = "$baseUrl/oauth/auth",
                        tokenEndpoint = "$baseUrl/oauth/token",
                        revocationEndpoint = "$baseUrl/oauth/revoke",
                        defaultScopes = "Files.ReadWrite"
                    )
                }
            )
            val client = CloudHttpClient(repo, coordinator)
            val responses = (1..3).map {
                async {
                    client.requestBytes(
                        serviceId = RemoteServiceId.ONEDRIVE,
                        method = "GET",
                        url = "$baseUrl/data"
                    )
                }
            }.awaitAll()

            assertEquals(1, refreshCount.get())
            responses.forEach {
                assertEquals(200, it.statusCode)
                assertEquals("ok:Bearer fresh_tok_1", String(it.bodyBytes, StandardCharsets.UTF_8))
            }
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
