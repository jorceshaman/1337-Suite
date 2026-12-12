package com.danielsapps.suite1337.core.remote.network

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.resolveExplorerErrorCardActions
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.smb.FakeSmbNetwork
import com.danielsapps.suite1337.core.remote.smb.HybridHardwareAesSecurityProvider
import com.danielsapps.suite1337.core.remote.smb.SmbClientConfigFactory
import com.danielsapps.suite1337.core.remote.smb.SmbEndpointSpec
import com.danielsapps.suite1337.core.remote.smb.SmbSessionPool
import com.danielsapps.suite1337.core.remote.smb.SmbShareTransport
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.remote.smb.SmbTransportFactory
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.danielsapps.suite1337.data.local.TransferDelayReason
import com.danielsapps.suite1337.data.local.TransferMechanism
import com.danielsapps.suite1337.data.local.TransferRecordDirection
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Android17LocalNetworkAndSocketBinderTest {

    @After
    fun tearDown() {
        LocalNetworkPermissionCoordinator.resetForTesting()
        LanAwareNetworkSocketBinder.resetForTesting()
    }

    @Test
    fun `manifest declares ACCESS_LOCAL_NETWORK permission`() {
        assertEquals(
            "android.permission.ACCESS_LOCAL_NETWORK",
            LocalNetworkPermissionCoordinator.PERMISSION_ACCESS_LOCAL_NETWORK
        )
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml")
        ).firstOrNull { it.isFile }
        assertTrue("Expected AndroidManifest.xml to exist", manifest != null)
        val text = manifest!!.readText()
        assertTrue(
            "Expected ACCESS_LOCAL_NETWORK uses-permission in AndroidManifest.xml",
            text.contains("""<uses-permission android:name="android.permission.ACCESS_LOCAL_NETWORK" />""")
        )
    }

    @Test
    fun `requiresRuntimeGrant and isGranted enforce strictly at API 37 targetSdk 37`() {
        assertFalse(LocalNetworkPermissionCoordinator.requiresRuntimeGrant(31, 37))
        assertFalse(LocalNetworkPermissionCoordinator.requiresRuntimeGrant(36, 37))
        assertFalse(LocalNetworkPermissionCoordinator.requiresRuntimeGrant(37, 36))
        assertTrue(LocalNetworkPermissionCoordinator.requiresRuntimeGrant(37, 37))

        LocalNetworkPermissionCoordinator.installTestOverride(
            LocalNetworkTestPermissionOverride(sdkInt = 36, targetSdk = 37, grantedProvider = { false })
        )
        assertTrue(LocalNetworkPermissionCoordinator.isGranted())

        LocalNetworkPermissionCoordinator.installTestOverride(
            LocalNetworkTestPermissionOverride(sdkInt = 37, targetSdk = 36, grantedProvider = { false })
        )
        assertTrue(LocalNetworkPermissionCoordinator.isGranted())

        val granted = AtomicBoolean(false)
        LocalNetworkPermissionCoordinator.installTestOverride(
            LocalNetworkTestPermissionOverride(sdkInt = 37, targetSdk = 37, grantedProvider = { granted.get() })
        )
        assertFalse(LocalNetworkPermissionCoordinator.isGranted())
        // Loopback remains permitted even when LAN permission is denied.
        LocalNetworkPermissionCoordinator.ensureLanPermissionOrThrow(InetAddress.getByName("127.0.0.1"))

        granted.set(true)
        assertTrue(LocalNetworkPermissionCoordinator.isGranted())
    }

    @Test
    fun `ungranted API 37 fails fast without waiting for TCP connect timeout`() = runBlocking {
        LocalNetworkPermissionCoordinator.installTestOverride(
            LocalNetworkTestPermissionOverride(sdkInt = 37, targetSdk = 37, grantedProvider = { false })
        )
        val connectAttempts = AtomicInteger(0)
        val binder = LanAwareNetworkSocketBinder(
            networksProvider = { listOf(wifiNetwork(handle = 1L, ipv4 = "192.168.47.25/24")) },
            socketConnector = { _, _, _ ->
                connectAttempts.incrementAndGet()
                Thread.sleep(4_000L)
            }
        )

        val startNs = System.nanoTime()
        try {
            binder.connectTcpSocket(InetAddress.getByName("192.168.47.182"), 445, connectTimeoutMs = 4_000)
            fail("Expected LocalNetworkPermissionRequiredException")
        } catch (_: LocalNetworkPermissionRequiredException) {
            // expected
        }
        val binderElapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected fail-fast < 250ms, got ${binderElapsedMs}ms", binderElapsedMs < 250L)
        assertEquals(0, connectAttempts.get())

        val factoryStartNs = System.nanoTime()
        try {
            SmbClientConfigFactory.DirectLiteralSmbSocketFactory(
                connectTimeoutMs = 4_000,
                socketBinder = binder,
                tier = 1
            ).createSocket("192.168.47.182", 445)
            fail("Expected LocalNetworkPermissionRequiredException from SMB socket factory")
        } catch (_: LocalNetworkPermissionRequiredException) {
            // expected
        }
        val factoryElapsedMs = (System.nanoTime() - factoryStartNs) / 1_000_000L
        assertTrue("Expected factory fail-fast < 250ms, got ${factoryElapsedMs}ms", factoryElapsedMs < 250L)
        assertEquals(0, connectAttempts.get())

        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.47.182/media",
                username = "mediauser",
                password = "secret"
            )
        )
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                TierProbeOutcome(
                    tier = tier,
                    targetUrl = baseUrl,
                    reachable = false,
                    latencyMs = 0L,
                    message = "Permission denied",
                    localNetPermissionDenied = true
                )
            }
        )
        val fakeNetwork = FakeSmbNetwork()
        val pool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = System::currentTimeMillis,
            transportFactory = fakeNetwork
        )
        val policy = ServiceTransferPolicy()
        val usageDao = InMemoryServiceUsageDao()
        val client = SmbStorageClient(
            serverConfigRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = ServiceQuotaMonitor(
                repo,
                MutableStateFlow(emptySet()),
                resolver,
                policy,
                usageDao,
                ForegroundServiceQuotaTracker(usageDao)
            ),
            sessionPool = pool
        )

        val smbStartNs = System.nanoTime()
        val caught = try {
            client.listDirectory("/")
            null
        } catch (t: Throwable) {
            t
        }
        val smbElapsedMs = (System.nanoTime() - smbStartNs) / 1_000_000L
        assertTrue(LocalNetworkPermissionCoordinator.isLocalNetworkPermissionError(caught))
        assertTrue("Expected SMB fail-fast < 250ms, got ${smbElapsedMs}ms", smbElapsedMs < 250L)
        assertEquals(0, fakeNetwork.connectAttempts.get())

        val mapped = UserFriendlyErrorMapper.map(caught!!)
        assertEquals(UiText.StringResource(R.string.error_local_network_permission_required), mapped)
        val actions = resolveExplorerErrorCardActions(
            mountId = SmbStorageClient.DEFAULT_MOUNT_ID,
            currentPath = "/",
            mount = null,
            errorMessage = mapped
        )
        assertTrue(actions.showAllowLocalNetwork)
    }

    @Test
    fun `denied to granted transition invalidates resolver evicts SMB pool and wakes waiting transfers`() = runBlocking {
        val granted = AtomicBoolean(false)
        LocalNetworkPermissionCoordinator.installTestOverride(
            LocalNetworkTestPermissionOverride(sdkInt = 37, targetSdk = 37, grantedProvider = { granted.get() })
        )
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182/media",
            username = "mediauser",
            password = "secret"
        )
        repo.saveConfig(cfg)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                TierProbeOutcome(tier, baseUrl, reachable = true, latencyMs = 4L, message = "OK")
            },
            topologySignatureProvider = { "WIFI|192.168.47.0/24" },
            localNetPermissionProvider = { true }
        )
        val fakeNetwork = FakeSmbNetwork()
        val pool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = System::currentTimeMillis,
            transportFactory = fakeNetwork,
            topologySignatureProvider = { "WIFI|192.168.47.0/24" }
        )
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val registry = UnifiedTransferRegistry(
            ledger = ResumableTransferLedger(InMemoryResumableTransferDao()),
            scope = testScope,
            ownsScope = false
        )
        val registration = LocalNetworkPermissionCoordinator.bindInvalidationTargets(
            resolver = resolver,
            sessionPool = pool,
            onExtraInvalidate = { runBlocking { registry.onLocalNetworkPermissionGranted() } }
        )
        try {
            // Prime resolver cache, SMB pool (while temporarily granted), and delayed transfer.
            resolver.resolveForServer("smb", RemoteServiceId.SMB, cfg)
            assertEquals(1, resolver.cachedServerEntryCountForTest())

            granted.set(true)
            assertTrue(LocalNetworkPermissionCoordinator.isGranted())
            val spec = SmbEndpointSpec.parse("smb://192.168.47.182/media", cfg)
            pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb").use { }
            assertEquals(1, pool.activePoolCount())

            registry.ledger.getOrCreateTransfer(
                explicitTransferId = "tx_lan_perm",
                batchId = "b1",
                direction = TransferRecordDirection.DOWNLOAD,
                mechanism = TransferMechanism.LAN_SHARE,
                protocolLabel = "SMB",
                title = "sample.bin",
                sourceUri = "smb://192.168.47.182/media/sample.bin",
                destParentUri = "/tmp",
                destDisplayName = "sample.bin",
                totalBytes = 100L
            )
            registry.ledger.updateDelay(
                transferId = "tx_lan_perm",
                state = ResumableTransferState.DELAYED,
                delayReason = TransferDelayReason.LOCAL_NETWORK_PERMISSION_REQUIRED,
                lastError = "denied"
            )

            // Flip denied -> observe denied -> flip granted -> trigger ON_RESUME check.
            granted.set(false)
            assertFalse(LocalNetworkPermissionCoordinator.isGranted())
            granted.set(true)
            assertTrue(LocalNetworkPermissionCoordinator.recheckOnResume())

            assertEquals(0, resolver.cachedServerEntryCountForTest())
            assertEquals(0, pool.activePoolCount())
            val updated = registry.ledger.getById("tx_lan_perm")!!
            assertEquals(ResumableTransferState.QUEUED, updated.stateEnum)
            assertEquals(null, updated.delayReasonEnum)
        } finally {
            registration.close()
            pool.evictAll()
            registry.close()
            testScope.cancel()
        }
    }

    @Test
    fun `socket binder binds non-VPN LAN to wifi preserves remote VPN and falls back on home VPN hairpin timeout`() {
        val target = InetAddress.getByName("192.168.47.182")

        // Case A: VPN off, Wi-Fi + Cellular active -> binds Wi-Fi first; falls back to unbound if bound fails.
        val boundCallsA = AtomicInteger(0)
        val connectCallsA = AtomicInteger(0)
        val wifiNetA = wifiNetwork(
            handle = 10L,
            ipv4 = "192.168.47.25/24",
            onBindTcp = { boundCallsA.incrementAndGet() }
        )
        val cellNetA = BindableLanNetwork(
            handle = 11L,
            transports = setOf(NetworkTransportKind.CELLULAR),
            linkSubnets = emptyList(),
            isDefaultActive = true
        )
        val binderA = LanAwareNetworkSocketBinder(
            networksProvider = { listOf(wifiNetA, cellNetA) },
            permissionChecker = { true },
            permissionEnforcer = {},
            socketConnector = { _, _, _ ->
                if (connectCallsA.incrementAndGet() == 1) throw IOException("bound failed")
            }
        )
        assertEquals(
            listOf(SocketBoundMode.WIFI, SocketBoundMode.DEFAULT),
            binderA.planSocketRoutes(target).map { it.boundMode }
        )
        binderA.connectTcpSocket(target, 445, connectTimeoutMs = 1_500).close()
        assertEquals(1, boundCallsA.get())
        assertEquals(2, connectCallsA.get())

        // Case B: VPN on, away from home (non-matching Wi-Fi subnet 172.20.10.5/20) -> preserves VPN only.
        val untrustedWifiBinds = AtomicInteger(0)
        val vpnAwayNetworks = listOf(
            BindableLanNetwork(handle = 20L, transports = setOf(NetworkTransportKind.VPN), linkSubnets = emptyList(), isDefaultActive = true),
            BindableLanNetwork(handle = 21L, transports = setOf(NetworkTransportKind.CELLULAR), linkSubnets = emptyList()),
            wifiNetwork(handle = 22L, ipv4 = "172.20.10.5/20", onBindTcp = { untrustedWifiBinds.incrementAndGet() })
        )
        val binderB = LanAwareNetworkSocketBinder(
            networksProvider = { vpnAwayNetworks },
            permissionChecker = { true },
            permissionEnforcer = {}
        )
        val awayRoutes = binderB.planSocketRoutes(target)
        assertEquals(listOf(SocketBoundMode.VPN), awayRoutes.map { it.boundMode })
        assertEquals(null, awayRoutes.first().network)
        assertEquals(0, untrustedWifiBinds.get())

        // Case C: VPN on, home Wi-Fi matches target subnet -> tries VPN, falls back to on-link Wi-Fi on timeout.
        val homeWifiBinds = AtomicInteger(0)
        val homeAttempts = AtomicInteger(0)
        val vpnHomeNetworks = listOf(
            BindableLanNetwork(handle = 30L, transports = setOf(NetworkTransportKind.VPN), linkSubnets = emptyList(), isDefaultActive = true),
            wifiNetwork(handle = 31L, ipv4 = "192.168.47.25/24", onBindTcp = { homeWifiBinds.incrementAndGet() })
        )
        val binderC = LanAwareNetworkSocketBinder(
            networksProvider = { vpnHomeNetworks },
            permissionChecker = { true },
            permissionEnforcer = {},
            socketConnector = { _, _, _ ->
                if (homeAttempts.incrementAndGet() == 1) throw SocketTimeoutException("hairpin VPN timeout")
            }
        )
        assertEquals(
            listOf(SocketBoundMode.VPN, SocketBoundMode.WIFI),
            binderC.planSocketRoutes(target).map { it.boundMode }
        )
        binderC.connectTcpSocket(target, 445, connectTimeoutMs = 1_500).close()
        assertEquals(2, homeAttempts.get())
        assertEquals(1, homeWifiBinds.get())
    }

    @Test
    fun `DirectLiteralSmbSocketFactory sets tcpNoDelay and keepAlive after connect with no pre-connect buffer overrides`() {
        val events = ArrayList<String>()
        class RecordingSocket : Socket() {
            override fun setReceiveBufferSize(size: Int) {
                events += "rcvbuf"
                super.setReceiveBufferSize(size)
            }

            override fun setSendBufferSize(size: Int) {
                events += "sndbuf"
                super.setSendBufferSize(size)
            }

            override fun connect(endpoint: SocketAddress?, timeout: Int) {
                events += "connect"
                super.connect(endpoint, timeout)
            }

            override fun setTcpNoDelay(on: Boolean) {
                events += "tcpNoDelay:$on"
                super.setTcpNoDelay(on)
            }

            override fun setKeepAlive(on: Boolean) {
                events += "keepAlive:$on"
                super.setKeepAlive(on)
            }
        }
        val binder = LanAwareNetworkSocketBinder(
            networksProvider = { emptyList() },
            permissionChecker = { true },
            permissionEnforcer = {},
            socketFactory = { RecordingSocket() }
        )
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { ss ->
            val factory = SmbClientConfigFactory.DirectLiteralSmbSocketFactory(
                connectTimeoutMs = 2_000,
                socketBinder = binder,
                tier = 1
            )
            factory.createSocket("127.0.0.1", ss.localPort).use { sock ->
                assertTrue(sock.tcpNoDelay)
                assertTrue(sock.keepAlive)
            }
        }
        assertFalse("Unexpected pre-connect receiveBufferSize override", "rcvbuf" in events)
        assertFalse("Unexpected pre-connect sendBufferSize override", "sndbuf" in events)
        val connectIdx = events.indexOf("connect")
        assertTrue(connectIdx >= 0)
        assertTrue(events.indexOf("tcpNoDelay:true") > connectIdx)
        assertTrue(events.indexOf("keepAlive:true") > connectIdx)
    }

    @Test
    fun `resolver cache keys by topology and permission pool evicts on topology change and SMB retries Tier 1 once`() = runBlocking {
        val nowMs = AtomicLong(1_000L)
        val topology = AtomicReference("WIFI|192.168.47.0/24")
        val permGranted = AtomicBoolean(true)
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182/media",
            username = "mediauser",
            password = "secret"
        )
        repo.saveConfig(cfg)
        val resolver = TwoTierEndpointResolver(
            configRepository = repo,
            prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                TierProbeOutcome(tier, baseUrl, reachable = true, latencyMs = 5L, message = "OK")
            },
            clockMs = { nowMs.get() },
            topologySignatureProvider = { topology.get() },
            localNetPermissionProvider = { permGranted.get() }
        )

        resolver.resolveForServer("smb", RemoteServiceId.SMB, cfg)
        assertEquals(1, resolver.probeInvocationCount.get())
        nowMs.addAndGet(30_000L)
        resolver.resolveForServer("smb", RemoteServiceId.SMB, cfg)
        assertEquals(1, resolver.probeInvocationCount.get())

        // Topology change misses cache and triggers a fresh probe.
        topology.set("WIFI|192.168.55.0/24")
        resolver.resolveForServer("smb", RemoteServiceId.SMB, cfg)
        assertEquals(2, resolver.probeInvocationCount.get())

        // Permission flip misses cache and triggers a fresh probe.
        permGranted.set(false)
        resolver.resolveForServer("smb", RemoteServiceId.SMB, cfg)
        assertEquals(3, resolver.probeInvocationCount.get())

        // Pool evicts stale pooled handle on topology change.
        permGranted.set(true)
        val fakeNetwork = FakeSmbNetwork()
        val poolTopology = AtomicReference("WIFI|192.168.47.0/24")
        val pool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = { nowMs.get() },
            transportFactory = fakeNetwork,
            topologySignatureProvider = { poolTopology.get() }
        )
        val spec = SmbEndpointSpec.parse("smb://192.168.47.182/media", cfg)
        pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb").use { }
        assertEquals(1, fakeNetwork.connectAttempts.get())
        poolTopology.set("WIFI|192.168.55.0/24")
        pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb").use { }
        assertEquals(2, fakeNetwork.connectAttempts.get())
        pool.evictAll()

        // SmbStorageClient retries Tier 1 fresh once on SocketTimeoutException during acquire.
        val retryAttempts = AtomicInteger(0)
        val timeoutOnceFactory = object : SmbTransportFactory {
            override fun connect(
                key: SmbSessionPool.PoolKey,
                spec: SmbEndpointSpec,
                config: RemoteServiceConfig
            ): SmbShareTransport {
                val n = retryAttempts.incrementAndGet()
                if (n == 1) throw SocketTimeoutException("first tier1 timeout")
                throw SocketTimeoutException("second tier1 timeout")
            }
        }
        val retryPool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = { nowMs.get() },
            transportFactory = timeoutOnceFactory,
            topologySignatureProvider = { topology.get() }
        )
        resolver.resetProbeCounterForTest()
        val retryPolicy = ServiceTransferPolicy()
        val retryUsageDao = InMemoryServiceUsageDao()
        val client = SmbStorageClient(
            serverConfigRepository = repo,
            endpointResolver = resolver,
            transferPolicy = retryPolicy,
            quotaMonitor = ServiceQuotaMonitor(
                repo,
                MutableStateFlow(emptySet()),
                resolver,
                retryPolicy,
                retryUsageDao,
                ForegroundServiceQuotaTracker(retryUsageDao)
            ),
            sessionPool = retryPool
        )
        try {
            client.listDirectory("/")
            fail("Expected SocketTimeoutException after single retry")
        } catch (_: SocketTimeoutException) {
            // expected
        }
        assertEquals("Expected exactly 1 initial attempt + 1 fresh Tier 1 retry", 2, retryAttempts.get())
        assertEquals("Expected resolver re-probe on Tier 1 retry", 2, resolver.probeInvocationCount.get())
    }

    @Test
    fun `diagnostic redactor emits localNetPerm tier nets bound and subnet tags without raw IPv4 leaks`() {
        val rawIpv4Regex = Regex("""\b\d{1,3}(?:\.\d{1,3}){3}\b""")

        val sameSubnetErr = SocketTimeoutException("Failed to connect to 192.168.47.182:445 from 192.168.47.25")
        RemoteSocketDiagnosticTag(
            RemoteSocketDiagnosticSnapshot(
                localNetPermGranted = true,
                tierLabel = "T1",
                netsSummary = "wifi+cell",
                boundMode = SocketBoundMode.WIFI,
                localIpv4 = "192.168.47.25",
                localPrefixLen = 24,
                targetIpv4 = "192.168.47.182"
            )
        ).attachTo(sameSubnetErr)
        val sameLine = UserFriendlyErrorMapper.formatRedactedTechnicalDetails(sameSubnetErr, defaultStage = "connectShare")
        assertTrue(sameLine, sameLine.contains("localNetPerm=granted"))
        assertTrue(sameLine, sameLine.contains("tier=T1"))
        assertTrue(sameLine, sameLine.contains("nets=wifi+cell"))
        assertTrue(sameLine, sameLine.contains("bound=wifi"))
        assertTrue(sameLine, sameLine.contains("[lan-A:host1] -> [lan-A:host2]"))
        assertFalse("Raw IPv4 leaked in: $sameLine", rawIpv4Regex.containsMatchIn(sameLine))

        val crossSubnetErr = LocalNetworkPermissionRequiredException("Blocked 192.168.99.40:445")
        RemoteSocketDiagnosticTag(
            RemoteSocketDiagnosticSnapshot(
                localNetPermGranted = false,
                tierLabel = "T2",
                netsSummary = "wifi+vpn",
                boundMode = SocketBoundMode.VPN,
                localIpv4 = "192.168.47.25",
                localPrefixLen = 24,
                targetIpv4 = "192.168.99.40"
            )
        ).attachTo(crossSubnetErr)
        val crossLine = UserFriendlyErrorMapper.formatRedactedTechnicalDetails(crossSubnetErr, defaultStage = "resolveEndpoint")
        assertTrue(crossLine, crossLine.contains("localNetPerm=denied"))
        assertTrue(crossLine, crossLine.contains("tier=T2"))
        assertTrue(crossLine, crossLine.contains("nets=wifi+vpn"))
        assertTrue(crossLine, crossLine.contains("bound=vpn"))
        assertTrue(crossLine, crossLine.contains("[lan-A:host1] -> [lan-B:host1]"))
        assertFalse("Raw IPv4 leaked in: $crossLine", rawIpv4Regex.containsMatchIn(crossLine))
    }

    private fun wifiNetwork(
        handle: Long,
        ipv4: String,
        onBindTcp: (Socket) -> Unit = {}
    ): BindableLanNetwork {
        val prefix = CidrSubnetPrefix.parseOrNull(ipv4)!!
        return BindableLanNetwork(
            handle = handle,
            transports = setOf(NetworkTransportKind.WIFI),
            linkSubnets = listOf(prefix),
            localIpv4Addresses = listOf(ipv4.substringBefore('/')),
            bindTcp = onBindTcp
        )
    }
}
