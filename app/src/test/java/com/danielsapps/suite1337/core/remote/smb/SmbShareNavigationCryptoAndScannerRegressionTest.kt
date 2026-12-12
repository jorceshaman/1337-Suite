package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.host.ConnectedClientInfo
import com.danielsapps.suite1337.core.explorer.host.LanProtocol
import com.danielsapps.suite1337.core.explorer.host.LanServerConfig
import com.danielsapps.suite1337.core.explorer.host.ScopedHostFileSystem
import com.danielsapps.suite1337.core.explorer.host.protocols.HostServerEventSink
import com.danielsapps.suite1337.core.explorer.host.protocols.Smb2ProtocolServer
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.discovery.LanServerScanner
import com.danielsapps.suite1337.core.remote.discovery.LanSubnetTargetGenerator
import com.danielsapps.suite1337.core.remote.network.NetworkTopologySnapshot
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.protocols.RemoteEndpointHelper
import com.danielsapps.suite1337.core.security.BouncyCastleInitializer
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.core.ui.UserFriendlyErrorMapper
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.transport.TransportException
import com.hierynomus.security.Cipher
import com.hierynomus.security.jce.derivationfunction.CounterDerivationParameters
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.security.Security
import java.util.concurrent.ExecutionException
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbShareNavigationCryptoAndScannerRegressionTest {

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
    fun `HybridHardwareAesSecurityProvider executes every algorithm live under BC 1_87 without com_hierynomus_security_bc`() {
        BouncyCastleInitializer.ensureInstalled()
        val beforeProviders = Security.getProviders().map { it.name }
        val provider = HybridHardwareAesSecurityProvider()

        // Zero references to com.hierynomus.security.bc.* on provider class fields/constructors
        HybridHardwareAesSecurityProvider::class.java.declaredFields.forEach { field ->
            assertFalse(
                "Unexpected bc field ${field.name}: ${field.type.name}",
                field.type.name.startsWith("com.hierynomus.security.bc.")
            )
        }
        HybridHardwareAesSecurityProvider::class.java.constructors.forEach { ctor ->
            ctor.parameterTypes.forEach { p ->
                assertFalse(
                    "Unexpected bc ctor param: ${p.name}",
                    p.name.startsWith("com.hierynomus.security.bc.")
                )
            }
        }

        val sample = "1337 Suite SMB3 payload test!!".toByteArray(StandardCharsets.UTF_8)
        val block32 = ByteArray(32) { (it * 7 + 1).toByte() }
        val key16 = ByteArray(16) { (it + 1).toByte() }
        val key8 = ByteArray(8) { (it + 0x11).toByte() }
        val key7 = ByteArray(7) { (it + 0x21).toByte() }

        // Digests
        val md4Empty = provider.getDigest("MD4").let { d ->
            d.update(ByteArray(0))
            d.digest().toHex()
        }
        assertEquals("31d6cfe0d16ae931b73c59d7e0c089c0", md4Empty)

        val md5Empty = provider.getDigest("MD5").let { d ->
            d.update(ByteArray(0))
            d.digest().toHex()
        }
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", md5Empty)

        val sha256Empty = provider.getDigest("SHA-256").let { d ->
            d.update(ByteArray(0))
            d.digest().toHex()
        }
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", sha256Empty)

        val sha512Len = provider.getDigest("SHA-512").let { d ->
            d.update(sample)
            d.digest().size
        }
        assertEquals(64, sha512Len)

        // MACs
        assertEquals(16, provider.getMac("HmacMD5").let { m -> m.init(key16); m.update(sample); m.doFinal().size })
        assertEquals(32, provider.getMac("HmacSHA256").let { m -> m.init(key16); m.update(sample); m.doFinal().size })
        assertEquals(64, provider.getMac("HmacSHA512").let { m -> m.init(key16); m.update(sample); m.doFinal().size })

        // HMACT64: short key (<64B) zero-padded, long key (>64B) truncated to 64B (NOT hashed)
        val longKey80 = ByteArray(80) { (it * 3 + 5).toByte() }
        val t64Long = provider.getMac("HMACT64").let { m -> m.init(longKey80); m.update(sample); m.doFinal() }
        val t64Trunc = provider.getMac("HMACT64").let { m -> m.init(longKey80.copyOf(64)); m.update(sample); m.doFinal() }
        val hmacMd5Long = provider.getMac("HmacMD5").let { m -> m.init(longKey80); m.update(sample); m.doFinal() }
        assertArrayEquals(t64Trunc, t64Long)
        assertFalse(t64Long.contentEquals(hmacMd5Long))
        assertEquals(16, provider.getMac("HMACT64").let { m -> m.init(key16); m.update(sample); m.doFinal().size })

        // RFC 4493 AES-CMAC empty message test vector
        val cmacKey = hexToBytes("2b7e151628aed2a6abf7158809cf4f3c")
        val cmacEmpty = provider.getMac("AESCMAC").let { m ->
            m.init(cmacKey)
            m.update(ByteArray(0))
            m.doFinal().toHex()
        }
        assertEquals("bb1d6929e95937287fa37d129b756746", cmacEmpty)

        // AEAD round-trips (AES/CCM/NoPadding & AES/GCM/NoPadding)
        listOf("AES/CCM/NoPadding" to 11, "AES/GCM/NoPadding" to 12).forEach { (alg, nonceLen) ->
            val nonce = ByteArray(nonceLen) { (it + 0x05).toByte() }
            val aad = "smb3-hdr".toByteArray(StandardCharsets.UTF_8)
            val enc = provider.getAEADBlockCipher(alg)
            enc.init(Cipher.CryptMode.ENCRYPT, key16, GCMParameterSpec(128, nonce))
            enc.updateAAD(aad, 0, aad.size)
            val ct = enc.update(sample, 0, sample.size) + enc.doFinal(ByteArray(0), 0, 0)
            assertEquals(sample.size + 16, ct.size)

            val dec = provider.getAEADBlockCipher(alg)
            dec.init(Cipher.CryptMode.DECRYPT, key16, GCMParameterSpec(128, nonce))
            dec.updateAAD(aad, 0, aad.size)
            val pt = dec.update(ct, 0, ct.size) + dec.doFinal(ByteArray(0), 0, 0)
            assertArrayEquals(sample, pt)
        }

        // Stream & block cipher round-trips
        listOf("RC4", "AES/CBC/NoPadding", "AES/CTR/NoPadding", "AES/ECB/NoPadding").forEach { alg ->
            val input = if (alg == "RC4" || alg == "AES/CTR/NoPadding") sample else block32
            val outEnc = ByteArray(input.size + 16)
            val enc = provider.getCipher(alg)
            enc.init(Cipher.CryptMode.ENCRYPT, key16)
            val n1 = enc.update(input, 0, input.size, outEnc, 0)
            val n2 = enc.doFinal(outEnc, n1)
            val ct = outEnc.copyOf(n1 + n2)

            val outDec = ByteArray(ct.size + 16)
            val dec = provider.getCipher(alg)
            dec.init(Cipher.CryptMode.DECRYPT, key16)
            val m1 = dec.update(ct, 0, ct.size, outDec, 0)
            val m2 = dec.doFinal(outDec, m1)
            assertArrayEquals(input, outDec.copyOf(m1 + m2))
        }

        // DES/ECB/NoPadding round-trip with 8-byte and 7-byte keys
        listOf(key8, key7).forEach { desKey ->
            val block8 = ByteArray(8) { (it + 0x30).toByte() }
            val ctBuf = ByteArray(16)
            val enc = provider.getCipher("DES/ECB/NoPadding")
            enc.init(Cipher.CryptMode.ENCRYPT, desKey)
            val e1 = enc.update(block8, 0, block8.size, ctBuf, 0)
            val e2 = enc.doFinal(ctBuf, e1)
            val ct = ctBuf.copyOf(e1 + e2)

            val ptBuf = ByteArray(16)
            val dec = provider.getCipher("DES/ECB/NoPadding")
            dec.init(Cipher.CryptMode.DECRYPT, desKey)
            val d1 = dec.update(ct, 0, ct.size, ptBuf, 0)
            val d2 = dec.doFinal(ptBuf, d1)
            assertArrayEquals(block8, ptBuf.copyOf(d1 + d2))
        }

        // SP800-108 counter-mode KDF
        val kdf = provider.getDerivationFunction("KDF/Counter/HMACSHA256")
        kdf.init(CounterDerivationParameters(key16, "SMB3SigningKey\u0000".toByteArray(), 32))
        val derived = ByteArray(48)
        assertEquals(48, kdf.generateBytes(derived, 0, derived.size))
        assertTrue(derived.any { it.toInt() != 0 })

        assertEquals(beforeProviders, Security.getProviders().map { it.name })

        // Confirm BouncyCastleInitializer does not hijack default SecureRandom() to HashSP800DRBG (32 KiB limit)
        val largeRandom = ByteArray(100_000)
        java.security.SecureRandom().nextBytes(largeRandom)
        assertTrue(largeRandom.any { it.toInt() != 0 })
    }

    @Test
    fun `SmbClientConfigFactory defaults isDfsEnabled to false and detects DFS referral errors`() {
        val provider = HybridHardwareAesSecurityProvider()
        assertFalse(SmbClientConfigFactory.buildSmbConfig(provider, isLocalTier = true).isDfsEnabled)
        assertFalse(SmbClientConfigFactory.buildSmbConfig(provider, isLocalTier = false).isDfsEnabled)
        assertTrue(
            SmbClientConfigFactory.buildSmbConfig(provider, isLocalTier = true, dfsEnabled = true).isDfsEnabled
        )

        val dfsErr = ExecutionException(
            SMBRuntimeException(
                SMBApiException(NtStatus.STATUS_PATH_NOT_COVERED.value, SMB2MessageCommandCode.SMB2_CREATE, null)
            )
        )
        val fsDriverErr = SMBApiException(
            0xC000019CL, // STATUS_FS_DRIVER_REQUIRED
            SMB2MessageCommandCode.SMB2_CREATE,
            null
        )
        val deniedErr = SMBApiException(
            NtStatus.STATUS_ACCESS_DENIED.value,
            SMB2MessageCommandCode.SMB2_CREATE,
            null
        )
        assertTrue(SmbClientConfigFactory.isDfsReferralRequiredError(dfsErr))
        assertTrue(SmbClientConfigFactory.isDfsReferralRequiredError(fsDriverErr))
        assertFalse(SmbClientConfigFactory.isDfsReferralRequiredError(deniedErr))
    }

    @Test
    fun `blank domainOrShare with smb prefix navigates IPC shares to DiskShare root subfolder and back`() = runBlocking {
        // Pure URI / host / VPN policy checks with placeholder host
        val wholeServerCfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            tier1LocalUrl = "smb://192.168.47.182/",
            username = "mediauser",
            password = "pw",
            domainOrShare = ""
        )
        val parsedRoot = SmbEndpointSpec.parse("smb://192.168.47.182", wholeServerCfg)
        assertTrue(parsedRoot.isWholeServerRoot)
        assertEquals("192.168.47.182", parsedRoot.host)
        assertEquals("", parsedRoot.shareName)

        val rootShareTarget = SmbUriAndHostResolver.resolveShareTarget(parsedRoot, "/Everything")
        assertEquals("Everything", rootShareTarget.shareName)
        assertEquals("", rootShareTarget.diskShareRelativePath)

        val fullUriShareTarget = SmbUriAndHostResolver.resolveShareTarget(parsedRoot, "smb://192.168.47.182/Everything")
        assertEquals("Everything", fullUriShareTarget.shareName)
        assertEquals("", fullUriShareTarget.diskShareRelativePath)

        val subTarget = SmbUriAndHostResolver.resolveShareTarget(parsedRoot, "/Everything/Subfolder/Deep")
        assertEquals("Everything", subTarget.shareName)
        assertEquals("Subfolder\\Deep", subTarget.diskShareRelativePath)

        assertEquals(
            "192.168.47.182",
            ServiceQuotaMonitor.normalizeEndpointHost("smb://mediauser:pw@192.168.47.182:445/")
        )
        assertEquals(
            "smb:192.168.47.182:445",
            ServiceTransferPolicy.canonicalSessionKey(RemoteServiceId.SMB, "smb://mediauser:pw@192.168.47.182:445/")
        )
        assertEquals(
            "192.168.47.182",
            RemoteEndpointHelper.extractUriHost("smb://192.168.47.182/")
        )
        assertTrue(
            TwoTierEndpointResolver.isInteractiveBrowsingPermitted(
                NetworkTopologySnapshot(
                    hasAnyNetwork = true,
                    transports = setOf(NetworkTransportKind.CELLULAR, NetworkTransportKind.VPN),
                    isUnmetered = false
                )
            )
        )

        // End-to-end live loopback server with blank domainOrShare
        val shareRoot = tempFolder.newFolder("everything_share")
        val subfolder = File(shareRoot, "Subfolder").apply { mkdirs() }
        File(subfolder, "hello.txt").writeText("1337 Suite SMB OK", StandardCharsets.UTF_8)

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
            val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
            repo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.SMB,
                    isEnabled = true,
                    tier1LocalUrl = "smb://127.0.0.1:${server.boundPort}/",
                    username = "mediauser",
                    password = "smbPassword42",
                    domainOrShare = ""
                )
            )
            val policy = ServiceTransferPolicy()
            val resolver = TwoTierEndpointResolver(repo)
            val usageDao = InMemoryServiceUsageDao()
            val monitor = ServiceQuotaMonitor(
                repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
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
                    ): List<ByteArray> = listOf(buildFakeShareListResponse("Everything", "Private"))
                }
            )
            val client = SmbStorageClient(
                serverConfigRepository = repo,
                endpointResolver = resolver,
                transferPolicy = policy,
                quotaMonitor = monitor,
                shareEnumerator = fakeEnumerator,
                thumbPackCache = SmbThumbnailPackCache(tempFolder.newFolder("tcache"), tempFolder.newFolder("tcfg"))
            )
            val fs = SmbExplorerFileSystem(client)
            try {
                assertEquals(TwoTierConnectionState.ACTIVE_TIER_1_LOCAL, resolver.resolve(RemoteServiceId.SMB).state)

                // 1. IPC$ share list at "/" (IPC$ never pooled)
                val shareNodes = fs.listDirectory("/")
                assertEquals(listOf("Everything", "Private"), shareNodes.map { it.name })
                assertEquals(0, client.sessionPool.activePoolCount())

                // 2. Open "Everything" (both virtual path & full smb:// URI) -> DiskShare("Everything"), relPath = ""
                val everythingNodes = fs.listDirectory("/Everything")
                assertEquals(listOf("Subfolder"), everythingNodes.map { it.name })
                assertEquals("/Everything/Subfolder", everythingNodes.first().path)
                assertEquals(1, client.sessionPool.activePoolCount())

                val viaFullUri = fs.listDirectory("smb://127.0.0.1:${server.boundPort}/Everything")
                assertEquals(listOf("Subfolder"), viaFullUri.map { it.name })

                // 3. Open "Subfolder" -> relPath = "Subfolder"
                val subNodes = fs.listDirectory("/Everything/Subfolder")
                assertEquals(listOf("hello.txt"), subNodes.map { it.name })
                assertEquals("/Everything/Subfolder/hello.txt", subNodes.first().path)

                // 4. Parent navigation back to share root and IPC$ share list
                val upToShare = ExplorerPathUtils.parentPath("/Everything/Subfolder", fs.rootPath)
                assertEquals("/Everything", upToShare)
                val upToServerRoot = ExplorerPathUtils.parentPath(upToShare!!, fs.rootPath)
                assertEquals("/", upToServerRoot)
                val backToShares = fs.listDirectory(upToServerRoot!!)
                assertEquals(listOf("Everything", "Private"), backToShares.map { it.name })
            } finally {
                client.sessionPool.evictAll()
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `LanServerScanner derives slash-24 targets from smb prefix when Wi-Fi is inactive`() = runBlocking {
        assertEquals(
            "192.168.47.182",
            LanSubnetTargetGenerator.extractIpv4FromEndpointHint("smb://mediauser:pw@192.168.47.182:445/Everything")
        )
        val targets = LanSubnetTargetGenerator.deriveScanTargets(
            activeInterfaceIps = emptyList(),
            routedSubnetIps = emptyList(),
            currentServerInput = "smb://192.168.47.182",
            savedTier1Endpoints = emptyList()
        )
        assertEquals(254, targets.size)
        assertEquals("192.168.47.182", targets.first())
        assertTrue("192.168.47.1" in targets)
        assertTrue("192.168.47.254" in targets)

        val savedTargets = LanSubnetTargetGenerator.deriveScanTargets(
            activeInterfaceIps = emptyList(),
            routedSubnetIps = emptyList(),
            currentServerInput = "",
            savedTier1Endpoints = listOf("smb://192.168.47.182/")
        )
        assertEquals(254, savedTargets.size)
        assertEquals("192.168.47.182", savedTargets.first())

        val scanner = LanServerScanner(context = null, tcpTimeoutMs = 40, maxConcurrentProbes = 16)
        val firstUpdate = scanner.scan(
            serviceId = RemoteServiceId.SMB,
            currentServerInput = "smb://192.168.47.182"
        ).first()
        assertTrue(firstUpdate.totalHosts >= 254)
    }

    @Test
    fun `UserFriendlyErrorMapper unwraps Error and wrapper chains and redacts secrets`() {
        val accessDenied = SMBApiException(
            NtStatus.STATUS_ACCESS_DENIED.value,
            SMB2MessageCommandCode.SMB2_CREATE,
            null
        )
        val wrapped = ExecutionException(
            InvocationTargetException(
                SMBRuntimeException(TransportException(accessDenied))
            )
        )
        assertEquals(UiText.StringResource(R.string.error_smb_permission_denied), UserFriendlyErrorMapper.map(wrapped))

        val linkage = IllegalAccessError(
            "Failed AESEngine on smb://mediauser:TopSecret99@192.168.47.182/Private?token=TOK_XYZ&password=PW1"
        )
        UserFriendlyErrorMapper.attachStageIfAbsent(linkage, "listDirectory")
        val wrappedLinkage = ExecutionException(InvocationTargetException(linkage))
        assertEquals(
            UiText.StringResource(R.string.error_smb_security_negotiation),
            UserFriendlyErrorMapper.map(wrappedLinkage)
        )

        val details = UserFriendlyErrorMapper.formatRedactedTechnicalDetails(wrappedLinkage, defaultStage = "open")
        assertTrue("Expected stage prefix, got: $details", details.startsWith("[listDirectory] "))
        assertTrue("Expected root class name, got: $details", details.contains("IllegalAccessError"))
        assertFalse("Secret leaked: $details", details.contains("TopSecret99"))
        assertFalse("Token leaked: $details", details.contains("TOK_XYZ"))
        assertFalse("Password leaked: $details", details.contains("PW1"))
        assertFalse("IP leaked: $details", details.contains("192.168.47.182"))
        assertFalse("User leaked: $details", details.contains("mediauser"))

        UserFriendlyErrorMapper.attachStageIfAbsent(accessDenied, "connectShare")
        val smbDetails = UserFriendlyErrorMapper.formatRedactedTechnicalDetails(
            SMBRuntimeException(accessDenied),
            defaultStage = "listDirectory"
        )
        assertTrue(smbDetails.startsWith("[connectShare] "))
        assertTrue(smbDetails.contains("STATUS_ACCESS_DENIED"))
        assertTrue(smbDetails.contains("0xC0000022"))
    }

    private fun buildFakeShareListResponse(vararg names: String): ByteArray {
        val stubOut = java.io.ByteArrayOutputStream()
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
        val buf = java.nio.ByteBuffer.allocate(total).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buf.put(5); buf.put(0); buf.put(2); buf.put(0x03)
        buf.put(0x10); buf.put(0); buf.put(0); buf.put(0)
        buf.putShort(total.toShort()); buf.putShort(0); buf.putInt(2)
        buf.putInt(stub.size); buf.putShort(0); buf.put(0); buf.put(0)
        buf.put(stub)
        return buf.array()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
}
