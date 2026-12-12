package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.core.remote.auth.EncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.smb.SmbEndpointSpec
import com.danielsapps.suite1337.core.remote.smb.SmbNetBiosHostResolver
import com.danielsapps.suite1337.core.remote.smb.SmbServerAuthorityMatcher
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Saved `smb://` prefix + `displayName` (stored as `displayLabel`) authority transfer routing:
 * every SMB transfer probe is a raw TCP `:445` connect to the bare IP, bound to the
 * callback-tracked `TRANSPORT_WIFI` network, with zero DNS / HTTP probes.
 */
class SmbTransferRouteResolutionTest {

    private val wifiHandle = 4242L
    private val boundHandles = CopyOnWriteArrayList<Long>()
    private val connected = CopyOnWriteArrayList<InetSocketAddress>()

    private val smbConfig = RemoteServiceConfig(
        serviceId = RemoteServiceId.SMB,
        isEnabled = true,
        displayLabel = "KESTREL04",
        tier1LocalUrl = "smb://192.168.47.182",
        tier2HostedUrl = "",
        username = "mediauser",
        password = "p",
        domainOrShare = "Private"
    )

    @Before
    fun setUp() {
        CallbackNetworkRegistry.clear()
        boundHandles.clear()
        connected.clear()
        // Exactly what NetworkChangeMonitor's NetworkCallback publishes for the live wlan0 network.
        CallbackNetworkRegistry.upsert(
            BindableLanNetwork(
                handle = wifiHandle,
                transports = setOf(NetworkTransportKind.WIFI),
                linkSubnets = listOf(CidrSubnetPrefix.parseOrNull("192.168.47.0/24")!!),
                localIpv4Addresses = listOf("192.168.47.23"),
                isDefaultActive = true,
                bindTcp = { boundHandles += wifiHandle }
            )
        )
    }

    @After
    fun tearDown() {
        CallbackNetworkRegistry.clear()
    }

    private fun callbackBackedBinder() = LanAwareNetworkSocketBinder(
        networksProvider = { CallbackNetworkRegistry.snapshot() },
        permissionChecker = { true },
        permissionEnforcer = {},
        socketFactory = { Socket() },
        socketConnector = { _, addr, _ -> connected += addr }
    )

    private fun newResolver(repo: ServerConfigRepository, prober: DefaultNetworkEndpointProber) =
        TwoTierEndpointResolver(
            configRepository = repo,
            prober = prober,
            topologySignatureProvider = { "wifi|192.168.47.0/24" },
            localNetPermissionProvider = { true }
        )

    private fun assertConnectedToBareIp(addr: InetSocketAddress) {
        assertEquals("192.168.47.182", addr.address.hostAddress)
        assertEquals(445, addr.port)
    }

    @Test
    fun `smb prefix host and displayName authority resolve to bare IP 445 over TCP bound to the callback Wi-Fi network`() =
        runBlocking {
            // Authority forms used by copy/download URIs all map to the same canonical mount.
            val primary = mapOf(RemoteServiceId.SMB to smbConfig)
            for (authority in listOf(
                "KESTREL04", "kestrel04", "192.168.47.182",
                "smb://KESTREL04/Private/Release.apk", "smb://192.168.47.182:445/Private/Release.apk"
            )) {
                assertEquals(
                    "authority '$authority'", "smb_primary",
                    SmbServerAuthorityMatcher.resolveCanonicalMountId(authority, primary, emptyList())
                )
            }
            assertEquals("192.168.47.182", SmbUriAndHostResolver.extractCleanHost(smbConfig.tier1LocalUrl))
            assertEquals("192.168.47.182", SmbUriAndHostResolver.extractCleanHost("smb://192.168.47.182:445/Private"))

            SmbNetBiosHostResolver.resetLookupCountersForTest()
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(smbConfig)
            val prober = DefaultNetworkEndpointProber(socketBinder = callbackBackedBinder())
            val resolver = newResolver(repo, prober)

            val snap = resolver.resolveForServer("smb_primary", RemoteServiceId.SMB, smbConfig)
            assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap.state)
            assertEquals(1, connected.size)
            assertConnectedToBareIp(connected.single())
            assertEquals("bound to the callback-tracked Wi-Fi Network", listOf(wifiHandle), boundHandles.toList())
            assertEquals("raw TCP probe only (no HTTP)", 1, prober.tcpProbeCount.get())
            assertEquals("zero DNS lookups for the saved IP / smb:// prefix", 0, SmbNetBiosHostResolver.dnsLookupCount.get())
            val spec = SmbEndpointSpec.parse(snap.activeBaseUrl!!, smbConfig)
            assertEquals("192.168.47.182", spec.host)
            assertEquals(445, spec.port)
        }

    @Test
    fun `cold boot waits for the first DataStore snapshot before resolving and then probes bare IP 445`() = runBlocking {
        val seed = InMemoryEncryptedVaultStore()
        ServerConfigRepository(seed, JvmAesGcmTestCipher()).saveConfig(smbConfig)
        val gate = CompletableDeferred<Unit>()
        val gatedStore = object : EncryptedVaultStore {
            override val entriesFlow: Flow<Map<String, String>> = flow {
                gate.await()
                emitAll(seed.entriesFlow)
            }
            override suspend fun put(key: String, ciphertext: String) = seed.put(key, ciphertext)
            override suspend fun remove(key: String) = seed.remove(key)
            override suspend fun removeIfEquals(key: String, expectedCiphertext: String) =
                seed.removeIfEquals(key, expectedCiphertext)
        }
        val coldRepo = ServerConfigRepository(gatedStore, JvmAesGcmTestCipher())
        assertFalse(coldRepo.isInitialSnapshotLoaded)
        assertNull(withTimeoutOrNull(150) { coldRepo.awaitInitialSnapshot(timeoutMs = 60_000L) })

        val prober = DefaultNetworkEndpointProber(socketBinder = callbackBackedBinder())
        val resolver = newResolver(coldRepo, prober)
        val pending = async { resolver.resolveForServer("smb_primary", RemoteServiceId.SMB, smbConfig) }
        delay(200)
        assertFalse("resolution must wait for the DataStore snapshot", pending.isCompleted)
        assertTrue(connected.isEmpty())

        gate.complete(Unit)
        val snap = pending.await()
        assertTrue(coldRepo.isInitialSnapshotLoaded)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap.state)
        assertConnectedToBareIp(connected.single())
        assertEquals(listOf(wifiHandle), boundHandles.toList())
    }

    @Test
    fun `an already connected SmbSessionPool session skips the probe entirely`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(smbConfig)
        val prober = DefaultNetworkEndpointProber(socketBinder = callbackBackedBinder())
        val resolver = newResolver(repo, prober)
        resolver.openSmbSessionChecker = { serverId -> serverId == "smb_primary" }
        val snap = resolver.resolveForServer("smb_primary", RemoteServiceId.SMB, smbConfig)
        assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, snap.state)
        assertEquals(0, prober.tcpProbeCount.get())
        assertTrue(connected.isEmpty())
    }

    @Test
    fun `callback registry is authoritative and allNetworks only supplements missing networks`() {
        val callbackWifi = CallbackNetworkRegistry.snapshot().single()
        val duplicateFiltered = BindableLanNetwork(
            handle = wifiHandle, transports = setOf(NetworkTransportKind.OTHER), linkSubnets = emptyList()
        )
        val cellular = BindableLanNetwork(
            handle = 7L, transports = setOf(NetworkTransportKind.CELLULAR), linkSubnets = emptyList()
        )
        val merged = CallbackNetworkRegistry.mergeWithSupplement(listOf(callbackWifi), listOf(duplicateFiltered, cellular))
        assertEquals(listOf(wifiHandle, 7L), merged.map { it.handle })
        assertTrue(merged.first().isWifi)
        // Background state where getAllNetworks() is filtered to nothing: callbacks still provide wlan0.
        assertEquals(listOf(wifiHandle), CallbackNetworkRegistry.mergeWithSupplement(listOf(callbackWifi), emptyList()).map { it.handle })
        assertEquals(listOf(7L), CallbackNetworkRegistry.mergeWithSupplement(emptyList(), listOf(cellular)).map { it.handle })
        CallbackNetworkRegistry.remove(wifiHandle)
        assertTrue(CallbackNetworkRegistry.snapshot().isEmpty())
    }

    @Test
    fun `cold boot recovery resets transfers that failed from a pre-init unreachable resolution`() = runBlocking {
        val ledger = ResumableTransferLedger(InMemoryResumableTransferDao())
        suspend fun newRow(id: String) = ledger.getOrCreateTransfer(
            explicitTransferId = id,
            direction = TransferRecordDirection.DOWNLOAD,
            mechanism = TransferMechanism.FILE_BROWSER,
            protocolLabel = "SMB3",
            serverId = "smb_primary",
            title = "Release.apk",
            sourceUri = "smb://KESTREL04/Private/$id.apk",
            destParentUri = "/tmp",
            destDisplayName = "$id.apk",
            totalBytes = 216L * 1024 * 1024
        )
        newRow("cold")
        newRow("denied")
        ledger.markFailed("cold", "SMB server is not configured. [stage=resolveEndpoint IOException]")
        ledger.markFailed("denied", "Access denied [stage=openFile SMBApiException]")

        assertEquals(1, ledger.retryColdBootUnreachableFailures(nowMs = 1_000L))
        val cold = ledger.getById("cold")!!
        assertEquals(ResumableTransferState.DELAYED, cold.stateEnum)
        assertEquals(TransferDelayReason.SERVER_UNREACHABLE, cold.delayReasonEnum)
        assertEquals(1_000L, cold.nextRetryAtMs)
        assertNull(cold.lastError)
        assertEquals(ResumableTransferState.FAILED, ledger.getById("denied")!!.stateEnum)
        assertNotNull(ledger.getById("denied")!!.lastError)
        assertEquals(0, ledger.retryColdBootUnreachableFailures(nowMs = 2_000L))
    }
}
