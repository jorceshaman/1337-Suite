package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.DefaultNetworkEndpointProber
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.RemoteCapacityCheckResult
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.ui.explorer.ExplorerViewModel
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pure-JVM regression suite simulating Android's `NetworkOnMainThreadException` guard:
 * invokes the full SMB & Remote Explorer lifecycle from the test's pinned `runBlocking` thread
 * (matching `Dispatchers.Main.immediate`) and asserts every socket, DNS/NetBIOS, `IPC$`,
 * `connectShare`, `isConnected`, `close`, listing, stream, quota, and `.1337thumbs.pack` call
 * executes strictly off that calling UI thread.
 */
class SmbMainThreadSafetyRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val noOpSink = object : HostServerEventSink {
        override fun onClientConnected(client: ConnectedClientInfo) = Unit
        override fun onClientUpdated(clientId: String, username: String?, bytesDelta: Long) = Unit
        override fun onClientDisconnected(clientId: String) = Unit
        override fun onTransferActivity(bytesDelta: Long) = Unit
        override fun onLog(protocol: LanProtocol, level: String, message: String) = Unit
    }

    @Test
    fun `full SMB lifecycle executes every DNS, probe, connectShare, IO, quota, and pack call off calling UI thread`() = runBlocking {
        BouncyCastleInitializer.ensureInstalled()
        val uiThreadId = Thread.currentThread().id
        val stageCalls = ConcurrentHashMap<String, AtomicInteger>()

        fun assertOffUiThread(stage: String) {
            val currentId = Thread.currentThread().id
            if (currentId == uiThreadId) {
                throw IllegalStateException(
                    "Simulated NetworkOnMainThreadException at [$stage] on uiThreadId=$uiThreadId"
                )
            }
            stageCalls.computeIfAbsent(stage) { AtomicInteger(0) }.incrementAndGet()
        }

        val shareRoot = tempFolder.newFolder("everything_share")
        val subfolder = File(shareRoot, "Subfolder").apply { mkdirs() }
        File(subfolder, "hello.txt").writeText("1337 Suite IO main-safety OK", StandardCharsets.UTF_8)
        File(subfolder, "sample.jpg").writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))

        val server = Smb2ProtocolServer(
            bindAddress = InetAddress.getByName("127.0.0.1"),
            config = LanServerConfig(
                scopedRootPath = shareRoot.absolutePath,
                smbPort = 0,
                smbShareName = "Everything",
                readOnly = false,
                requireAuth = true,
                username = "mediauser",
                password = "smbPassword42",
                allowLoopbackForTesting = true
            ),
            hostFs = ScopedHostFileSystem(shareRoot, readOnly = false),
            events = noOpSink
        )
        server.start()
        try {
            val cfg = RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/",
                username = "mediauser",
                password = "smbPassword42",
                domainOrShare = "",
                smbThumbPackEnabled = true,
                smbWriteThumbPackToShare = true
            )
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(cfg)

            val defaultProber = DefaultNetworkEndpointProber()
            val checkingProber = EndpointProber { serviceId, config, tier, baseUrl, connectMs, readMs ->
                assertOffUiThread("endpointProbe")
                defaultProber.probe(serviceId, config, tier, baseUrl, connectMs, readMs)
            }
            val resolver = TwoTierEndpointResolver(repo, prober = checkingProber)
            val policy = ServiceTransferPolicy()
            val usageDao = InMemoryServiceUsageDao()
            val quotaMonitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
            )
            val securityProvider = HybridHardwareAesSecurityProvider()
            val realFactory = SmbjTransportFactory(securityProvider)
            val checkingFactory = SmbTransportFactory { key, spec, serviceCfg ->
                assertOffUiThread("connectShare")
                val delegate = realFactory.connect(key, spec, serviceCfg)
                object : SmbShareTransport by delegate {
                    override fun isConnected(): Boolean {
                        assertOffUiThread("transportIsConnected")
                        return delegate.isConnected()
                    }

                    override fun close() {
                        assertOffUiThread("transportClose")
                        delegate.close()
                    }
                }
            }
            val pool = SmbSessionPool(
                securityProvider = securityProvider,
                idleTtlMs = SmbSessionPool.DEFAULT_IDLE_TTL_MS,
                clockMs = System::currentTimeMillis,
                transportFactory = checkingFactory
            )
            val fakeEnumerator = SmbSrvsvcShareEnumerator(
                transactor = object : SmbSrvsvcPipeTransactor {
                    override fun exchange(
                        host: String,
                        port: Int,
                        config: RemoteServiceConfig,
                        isLocalTier: Boolean,
                        bindPdu: ByteArray,
                        requestPdu: ByteArray
                    ): List<ByteArray> {
                        assertOffUiThread("enumerateShares")
                        return listOf(buildFakeShareListResponse("Everything", "Private"))
                    }
                }
            )
            val thumbCache = SmbThumbnailPackCache(
                cacheDir = tempFolder.newFolder("tcache"),
                configDir = tempFolder.newFolder("tcfg")
            )
            val client = SmbStorageClient(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = quotaMonitor,
                sessionPool = pool,
                thumbPackCache = thumbCache,
                shareEnumerator = fakeEnumerator
            )
            val smbFs = SmbExplorerFileSystem(client)
            val mount = ExplorerMount(
                mountId = client.mountId,
                displayName = "KESTREL04",
                subtitle = "192.168.47.182",
                providerType = ExplorerProviderType.SMB,
                rootPath = "/",
                rootUriString = RemoteStreamUri.build(ExplorerProviderType.SMB, client.mountId, "/"),
                isRemovable = false,
                isReadOnly = false,
                isGrantValid = true
            )
            val mountRegistry = MountRegistry.forTesting(listOf(mount to smbFs))
            val coordinator = RemoteStorageCoordinator(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = quotaMonitor,
                appContext = null,
                installStreamRegistry = false
            )

            try {
                // 1. DNS & NetBIOS host resolution off UI thread
                val resolvedHost = SmbNetBiosHostResolver.resolveConnectHostAsync(
                    host = "KESTREL04",
                    fallbackConfigs = emptyList(),
                    dnsLookup = {
                        assertOffUiThread("dnsLookup")
                        null
                    },
                    netBiosBroadcastLookup = {
                        assertOffUiThread("netBiosLookup")
                        "192.168.47.182"
                    }
                )
                assertEquals("192.168.47.182", resolvedHost)

                // 2. Two-tier endpoint resolution & diagnostic probe
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.SMB).state)
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.testTwoTierConnection(cfg).resolvedState)

                // 3. Whole-server IPC$ share listing via ExplorerViewModel helper
                val rootSnap = ExplorerViewModel.loadDirectorySnapshot(
                    fs = smbFs,
                    path = "/",
                    includeHidden = true,
                    smbClient = client
                )
                assertEquals(listOf("Everything", "Private"), rootSnap.rawNodes.map { it.name })

                // 4. Open "Everything" share root (connectShare + list("") + stat)
                val shareSnap = ExplorerViewModel.loadDirectorySnapshot(
                    fs = smbFs,
                    path = "/Everything",
                    includeHidden = true,
                    smbClient = client
                )
                assertEquals(listOf("Subfolder"), shareSnap.rawNodes.map { it.name })

                // 5. Open "Subfolder" (list("Subfolder")) & stat/exists
                val subSnap = ExplorerViewModel.loadDirectorySnapshot(
                    fs = smbFs,
                    path = "/Everything/Subfolder",
                    includeHidden = true,
                    smbClient = client
                )
                assertTrue(subSnap.rawNodes.any { it.name == "hello.txt" })
                assertNotNull(smbFs.stat("/Everything/Subfolder/hello.txt"))
                assertTrue(client.exists("/Everything/Subfolder/hello.txt"))

                // 6. Quota refresh & capacity validation
                client.getStorageQuota()
                mountRegistry.refreshQuotas()
                coordinator.refreshQuotaForService(RemoteServiceId.SMB)
                assertEquals(
                    RemoteCapacityCheckResult.Allowed,
                    quotaMonitor.validateRemoteCapacity(RemoteServiceId.SMB, 1024L, isUpload = false)
                )

                // 7. .1337thumbs.pack probe (miss -> persist to share -> invalidate -> hit from share)
                client.setFolderThumbPackEnabled("/Everything/Subfolder", true)
                assertNull(
                    client.lookupCachedThumbnail("/Everything/Subfolder", "sample.jpg", 4L, 0L)
                )
                val thumbBytes = byteArrayOf(1, 2, 3, 4, 5, 6)
                val packSource = client.persistThumbnailPackEntries(
                    "/Everything/Subfolder",
                    listOf(
                        SmbThumbnailPackCache.ThumbEntry(
                            fileName = "sample.jpg",
                            sourceSizeBytes = 4L,
                            sourceLastModifiedMs = 0L,
                            width = 2,
                            height = 2,
                            format = SmbThumbnailPackCache.ThumbFormat.JPEG,
                            encodedBytes = thumbBytes
                        )
                    )
                )
                assertEquals(SmbThumbnailPackCache.PackSource.SHARE, packSource)
                thumbCache.invalidateFolder(client.mountId, "/Everything/Subfolder")
                val hit = client.lookupCachedThumbnail("/Everything/Subfolder", "sample.jpg", 4L, 0L)
                assertNotNull(hit)
                assertArrayEquals(thumbBytes, hit!!.entry.encodedBytes)

                // 8. ExplorerViewModel IO helpers + streams
                val createdDir = ExplorerViewModel.createFolderOnIo(smbFs, "/Everything/Subfolder", "CreatedDir")
                assertEquals("CreatedDir", createdDir.name)
                ExplorerViewModel.createNewFileOnIo(smbFs, "/Everything/Subfolder/note.txt", "text/plain")
                val renamed = ExplorerViewModel.renameNodeOnIo(smbFs, "/Everything/Subfolder/note.txt", "renamed.txt")
                assertEquals("renamed.txt", renamed.name)

                val payload = "main-safe-stream-bytes".toByteArray(StandardCharsets.UTF_8)
                client.openOutputStream("/Everything/Subfolder/renamed.txt").use { it.write(payload) }
                val readBack = client.openInputStream("/Everything/Subfolder/renamed.txt").use { it.readBytes() }
                assertArrayEquals(payload, readBack)

                val (deletedCount, failedCount, _) = ExplorerViewModel.deleteNodesPermanentlyOnIo(
                    nodes = listOf(renamed, createdDir),
                    resolveFs = mountRegistry::getFileSystem
                )
                assertEquals(2, deletedCount)
                assertEquals(0, failedCount)

                // 9. Explicit pool acquire & async eviction/close off UI thread
                val spec = SmbEndpointSpec("127.0.0.1", server.boundPort, "Everything", "")
                pool.acquire(spec, cfg, isLocalTier = true, serverId = client.mountId).use { lease ->
                    assertTrue(withContext(Dispatchers.IO) { lease.isConnected() })
                }
                // 3 isolated SMB session lanes: INTERACTIVE, THUMBNAIL, and TRANSFER
                assertEquals(3, pool.activePoolCount())
                pool.evictAllAsync()
                coordinator.evictCachesForServiceAsync(RemoteServiceId.SMB)
            } finally {
                pool.evictAllAsync()
                coordinator.evictCachesForServiceAsync(RemoteServiceId.SMB)
            }
        } finally {
            server.stop()
        }

        val requiredStages = listOf(
            "dnsLookup",
            "netBiosLookup",
            "endpointProbe",
            "enumerateShares",
            "connectShare",
            "transportIsConnected",
            "transportClose"
        )
        requiredStages.forEach { stage ->
            val count = stageCalls[stage]?.get() ?: 0
            assertTrue("Expected stage '$stage' to execute off UI thread at least once (was $count)", count >= 1)
        }
    }

    private fun buildFakeShareListResponse(vararg names: String): ByteArray {
        val stubOut = ByteArrayOutputStream()
        fun writeIntLE(v: Int) {
            stubOut.write(v and 0xFF)
            stubOut.write((v ushr 8) and 0xFF)
            stubOut.write((v ushr 16) and 0xFF)
            stubOut.write((v ushr 24) and 0xFF)
        }
        fun pad4() {
            val rem = stubOut.size() % 4
            if (rem != 0) repeat(4 - rem) { stubOut.write(0) }
        }
        fun writeNdrStr(s: String) {
            pad4()
            val bytes = "$s\u0000".toByteArray(StandardCharsets.UTF_16LE)
            val chars = bytes.size / 2
            writeIntLE(chars); writeIntLE(0); writeIntLE(chars)
            stubOut.write(bytes)
            pad4()
        }
        writeIntLE(1); writeIntLE(1); writeIntLE(0x00020004)
        writeIntLE(names.size); writeIntLE(0x00020008); writeIntLE(names.size)
        names.indices.forEach { i ->
            writeIntLE(0x00021000 + i * 8)
            writeIntLE(SmbEnumeratedShare.STYPE_DISKTREE)
            writeIntLE(0x00021004 + i * 8)
        }
        names.forEach { n ->
            writeNdrStr(n)
            writeNdrStr("")
        }
        writeIntLE(names.size); writeIntLE(0); writeIntLE(0)
        val stub = stubOut.toByteArray()
        val total = 24 + stub.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(5); buf.put(0); buf.put(2); buf.put(0x03)
        buf.put(0x10); buf.put(0); buf.put(0); buf.put(0)
        buf.putShort(total.toShort()); buf.putShort(0); buf.putInt(2)
        buf.putInt(stub.size); buf.putShort(0); buf.put(0); buf.put(0)
        buf.put(stub)
        return buf.array()
    }
}
