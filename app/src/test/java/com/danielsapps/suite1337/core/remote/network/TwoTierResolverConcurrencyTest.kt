package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.testing.StressSupport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Multi-thread failover, single-flight and failure-recovery behaviour of [TwoTierEndpointResolver]. */
class TwoTierResolverConcurrencyTest {

    private val tier1Url = "http://192.168.1.42:2283"
    private val tier2Url = "https://immich.example.com"

    private fun newRepo(): ServerConfigRepository = runBlocking {
        ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()).also { repo ->
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.IMMICH,
                    isEnabled = true,
                    tier1LocalUrl = tier1Url,
                    tier2HostedUrl = tier2Url,
                    apiKeyOrToken = "key"
                )
            )
        }
    }

    private fun outcome(tier: Int, url: String, ok: Boolean) = TierProbeOutcome(
        tier = tier,
        targetUrl = url,
        reachable = ok,
        latencyMs = if (ok) 10L else null,
        message = if (ok) "OK" else "Down"
    )

    @Test
    fun `burst of concurrent resolves coalesces probes and every caller sees a settled consistent snapshot`() {
        val repo = newRepo()
        val probes = AtomicInteger(0)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                probes.incrementAndGet()
                delay(150L)
                outcome(tier, baseUrl, ok = true)
            }
        )
        val results = ConcurrentLinkedQueue<EndpointResolutionSnapshot>()

        StressSupport.runOnThreads { _ ->
            results += runBlocking { resolver.resolve(RemoteServiceId.IMMICH) }
        }

        assertEquals(StressSupport.STRESS_THREADS, results.size)
        results.forEach { snap ->
            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap.state)
            assertEquals(tier1Url, snap.activeBaseUrl)
        }
        // Serial probing would cost one probe per caller. Coalescing must beat that comfortably.
        assertTrue("expected coalesced probes, got ${probes.get()}", probes.get() in 1..6)
    }

    @Test
    fun `resolve after a completed resolve still re-probes so recovery is never masked`() = runBlocking {
        val repo = newRepo()
        val tier1Up = AtomicBoolean(false)
        val probes = AtomicInteger(0)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                probes.incrementAndGet()
                outcome(tier, baseUrl, ok = if (tier == 1) tier1Up.get() else true)
            }
        )
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, resolver.resolve(RemoteServiceId.IMMICH).state)
        tier1Up.set(true)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.IMMICH).state)
        assertEquals(3, probes.get())
    }

    @Test
    fun `flapping tiers under 16 threads never yield a snapshot whose url contradicts its state`() {
        val repo = newRepo()
        val tier1Up = AtomicBoolean(true)
        val tier2Up = AtomicBoolean(true)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                delay(2L)
                outcome(tier, baseUrl, ok = if (tier == 1) tier1Up.get() else tier2Up.get())
            }
        )
        val violations = ConcurrentLinkedQueue<String>()

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(40) { i ->
                    // Chaos: flip availability from every thread.
                    when ((worker * 7 + i) % 5) {
                        0 -> tier1Up.set(!tier1Up.get())
                        1 -> tier2Up.set(!tier2Up.get())
                    }
                    val snap = if (i % 4 == 3) {
                        resolver.recheckLocalTier1(RemoteServiceId.IMMICH)
                    } else {
                        resolver.resolve(RemoteServiceId.IMMICH)
                    }
                    when (snap.state) {
                        TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ->
                            if (snap.activeBaseUrl != tier1Url) violations += "T1 with ${snap.activeBaseUrl}"
                        TwoTierConnectionState.ACTIVE_TIER_2_HOSTED ->
                            if (snap.activeBaseUrl != tier2Url) violations += "T2 with ${snap.activeBaseUrl}"
                        TwoTierConnectionState.UNREACHABLE ->
                            if (snap.activeBaseUrl != null) violations += "UNREACHABLE with ${snap.activeBaseUrl}"
                        TwoTierConnectionState.CONNECTING -> violations += "resolve returned CONNECTING"
                    }
                }
            }
        }

        assertTrue(violations.toList().toString(), violations.isEmpty())
        val finalState = resolver.getSnapshot(RemoteServiceId.IMMICH).state
        assertNotEquals("state stuck on CONNECTING", TwoTierConnectionState.CONNECTING, finalState)
    }

    @Test
    fun `a throwing prober leaves the service unreachable instead of stuck on CONNECTING`() = runBlocking {
        val repo = newRepo()
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, _, _, _, _ -> throw IllegalStateException("prober exploded") }
        )
        val snap = resolver.resolve(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.UNREACHABLE, snap.state)
        assertNull(snap.activeBaseUrl)
        assertEquals(TwoTierConnectionState.UNREACHABLE, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        assertTrue("error text must not leak probe internals", snap.statusMessage?.contains("exploded") != true)
    }
}
