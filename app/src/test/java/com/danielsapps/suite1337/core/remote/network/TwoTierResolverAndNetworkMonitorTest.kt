package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class TwoTierResolverAndNetworkMonitorTest {

    @Test
    fun `EndpointUrlValidator allows http on Tier 1 LAN and requires https on Tier 2 Hosted`() {
        val t1Http = EndpointUrlValidator.validate(RemoteServiceId.IMMICH, 1, "http://192.168.1.50:2283/")
        assertTrue(t1Http is EndpointValidationResult.Valid)
        assertEquals("http://192.168.1.50:2283", (t1Http as EndpointValidationResult.Valid).normalizedUrl)

        val t2HttpRejected = EndpointUrlValidator.validate(RemoteServiceId.IMMICH, 2, "http://photos.example.com")
        assertTrue(t2HttpRejected is EndpointValidationResult.Invalid)

        val t2HttpsAccepted = EndpointUrlValidator.validate(RemoteServiceId.IMMICH, 2, "https://photos.example.com/")
        assertTrue(t2HttpsAccepted is EndpointValidationResult.Valid)
        assertEquals("https://photos.example.com", (t2HttpsAccepted as EndpointValidationResult.Valid).normalizedUrl)

        val smbTier1 = EndpointUrlValidator.validate(RemoteServiceId.SMB, 1, "192.168.1.90:445")
        assertTrue(smbTier1 is EndpointValidationResult.Valid)
        assertEquals("smb://192.168.1.90:445", (smbTier1 as EndpointValidationResult.Valid).normalizedUrl)
    }

    @Test
    fun `resolve probes Tier 1 first with 1_5s-2_5s timeouts then cascades to Tier 2 with 5s-8s timeouts`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.42:2283",
                tier2HostedUrl = "https://immich.example.com",
                apiKeyOrToken = "key"
            )
        )

        val tier1Reachable = AtomicBoolean(true)
        val tier2Reachable = AtomicBoolean(true)
        val recordedCalls = mutableListOf<Triple<Int, Int, Int>>() // (tier, connectMs, readMs)

        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, connectMs, readMs ->
                recordedCalls += Triple(tier, connectMs, readMs)
                val ok = if (tier == 1) tier1Reachable.get() else tier2Reachable.get()
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = ok,
                    latencyMs = if (ok) (if (tier == 1) 12L else 88L) else null,
                    message = if (ok) "HTTP 200" else "Timeout"
                )
            }
        )

        // Case 1: Tier 1 reachable -> stops immediately without probing Tier 2
        val snap1 = resolver.resolve(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap1.state)
        assertEquals("http://192.168.1.42:2283", snap1.activeBaseUrl)
        assertEquals(listOf(Triple(1, 1_500, 2_500)), recordedCalls)

        // Case 2: Tier 1 unreachable -> cascades to Tier 2 with 5s/8s timeouts
        recordedCalls.clear()
        tier1Reachable.set(false)
        val snap2 = resolver.resolve(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, snap2.state)
        assertEquals("https://immich.example.com", snap2.activeBaseUrl)
        assertEquals(
            listOf(
                Triple(1, 1_500, 2_500),
                Triple(2, 5_000, 8_000)
            ),
            recordedCalls
        )

        // Case 3: Re-check Local IP while on Tier 2 preserves Tier 2 if Tier 1 fails, upgrades if Tier 1 recovers
        val stillTier2 = resolver.recheckLocalTier1(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, stillTier2.state)

        tier1Reachable.set(true)
        val upgraded = resolver.recheckLocalTier1(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, upgraded.state)

        // Case 4: Test 2-Tier Connection probes BOTH tiers and reports per-tier latency
        val diag = resolver.testTwoTierConnection(repo.getConfig(RemoteServiceId.IMMICH))
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, diag.resolvedState)
        assertNotNull(diag.tier1Outcome)
        assertNotNull(diag.tier2Outcome)
        assertEquals(12L, diag.tier1Outcome!!.latencyMs)
        assertEquals(88L, diag.tier2Outcome!!.latencyMs)

        // Case 5: Both tiers down -> UNREACHABLE
        tier1Reachable.set(false)
        tier2Reachable.set(false)
        val unreachable = resolver.resolve(RemoteServiceId.IMMICH)
        assertEquals(TwoTierConnectionState.UNREACHABLE, unreachable.state)
        assertNull(unreachable.activeBaseUrl)
    }

    @Test
    fun `NetworkChangeMonitor debounces burst callbacks and auto-upgrades Tier 2 to Tier 1 on Wi-Fi reconnect`() = runBlocking {
        assertEquals(800L, NetworkChangeMonitor.DEFAULT_DEBOUNCE_MS)

        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.42:2283",
                tier2HostedUrl = "https://immich.example.com",
                apiKeyOrToken = "key"
            )
        )

        val tier1Reachable = AtomicBoolean(false)
        val tier2Reachable = AtomicBoolean(true)
        val probeCount = AtomicInteger(0)

        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                probeCount.incrementAndGet()
                val ok = if (tier == 1) tier1Reachable.get() else tier2Reachable.get()
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 15L else null, message = if (ok) "OK" else "Fail")
            }
        )

        // Start active on Tier 2 (cellular only)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, resolver.resolve(RemoteServiceId.IMMICH).state)
        probeCount.set(0)

        val monitor = NetworkChangeMonitor(
            context = null,
            configRepository = repo,
            resolver = resolver,
            debounceMs = 60L
        )
        val queueWakeCount = AtomicInteger(0)
        monitor.registerWakeQueueListener { queueWakeCount.incrementAndGet() }

        // Fire rapid burst of ConnectivityManager callbacks when Wi-Fi connects
        tier1Reachable.set(true)
        monitor.onNetworkAvailable(101L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
        monitor.onNetworkCapabilitiesChanged(101L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
        monitor.onNetworkLinkPropertiesChanged(101L, listOf("192.168.1.120"))

        // Before debounce window expires, no probe should have run yet
        assertEquals(0, probeCount.get())

        // Wait past debounce interval
        delay(180L)

        // Coalesced into a single Tier 1 upgrade probe and woke transfer queue
        assertEquals(1, probeCount.get())
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        assertEquals(1, queueWakeCount.get())

        // Dropping Wi-Fi while on Cellular should fail over cleanly to Tier 2
        tier1Reachable.set(false)
        monitor.onNetworkLost(101L)
        monitor.onNetworkAvailable(102L, setOf(NetworkTransportKind.CELLULAR), isUnmetered = false, listOf("10.1.2.3"))
        delay(180L)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_2_HOSTED, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        monitor.close()
    }

    @Test
    fun `cancelled resolve restores prior snapshot instead of sticking at CONNECTING and NetworkChangeMonitor re-runs dirty events`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.IMMICH,
                isEnabled = true,
                tier1LocalUrl = "http://192.168.1.42:2283",
                tier2HostedUrl = "https://immich.example.com",
                apiKeyOrToken = "key"
            )
        )

        val probeStarted = CompletableDeferred<Unit>()
        val probeGate = CompletableDeferred<Unit>()
        val tier1Reachable = AtomicBoolean(true)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                if (tier == 1) {
                    probeStarted.complete(Unit)
                    probeGate.await()
                }
                val ok = if (tier == 1) tier1Reachable.get() else true
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 10L else null, message = if (ok) "OK" else "Fail")
            }
        )

        val job = launch { resolver.resolve(RemoteServiceId.IMMICH) }
        probeStarted.await()
        assertEquals(TwoTierConnectionState.CONNECTING, resolver.getSnapshot(RemoteServiceId.IMMICH).state)
        job.cancel()
        job.join()

        // Must revert from CONNECTING back to previous UNREACHABLE snapshot
        assertEquals(TwoTierConnectionState.UNREACHABLE, resolver.getSnapshot(RemoteServiceId.IMMICH).state)

        // Verify NetworkChangeMonitor does not cancel an active probe and coalesces mid-probe topology change
        val secondProbeStarted = CompletableDeferred<Unit>()
        val secondProbeRelease = CompletableDeferred<Unit>()
        val monitorProbes = AtomicInteger(0)
        val resolver2 = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                val count = monitorProbes.incrementAndGet()
                if (count == 1) {
                    secondProbeStarted.complete(Unit)
                    secondProbeRelease.await()
                }
                val ok = if (tier == 1) tier1Reachable.get() else true
                TierProbeOutcome(tier, baseUrl, ok, if (ok) 10L else null, message = if (ok) "OK" else "Fail")
            }
        )
        val monitor = NetworkChangeMonitor(null, repo, resolver2, debounceMs = 20L)
        monitor.onNetworkAvailable(1L, setOf(NetworkTransportKind.WIFI), isUnmetered = true, listOf("10.0.0.2"))
        secondProbeStarted.await()
        // Mid-probe topology change should mark dirty without cancelling in-flight probe
        monitor.onNetworkLinkPropertiesChanged(1L, listOf("10.0.0.3"))
        secondProbeRelease.complete(Unit)
        delay(120L)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver2.getSnapshot(RemoteServiceId.IMMICH).state)
        assertTrue(monitorProbes.get() >= 2)
        monitor.close()
    }
}
