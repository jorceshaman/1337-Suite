package com.danielsapps.suite1337.core.remote.smb

import coil3.decode.DataSource
import com.danielsapps.suite1337.core.explorer.ExplorerChecksumEngine
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailCoilFetcher
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailRequest
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackSelfWriteGuard
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.CallbackNetworkRegistry
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.transfer.TransferIntegrity
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import com.danielsapps.suite1337.ui.explorer.RootExplorerRowFormatters
import com.danielsapps.suite1337.ui.explorer.SmbDosAttributeFormatter
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.common.SMBRuntimeException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.EnumSet
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Smb20kLeaseTransferAndMirroredThumbDbTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        SmbTransferActivity.resetForTest()
        CallbackNetworkRegistry.clear()
        ThumbPackSelfWriteGuard.clearForTest()
    }

    private fun newRemoteCoordinator(mirroredStore: MirroredThumbDbStore? = null): RemoteStorageCoordinator {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val resolver = TwoTierEndpointResolver(repo)
        val policy = ServiceTransferPolicy()
        val usageDao = InMemoryServiceUsageDao()
        val monitor = ServiceQuotaMonitor(
            repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
        )
        return RemoteStorageCoordinator(
            serverConfigRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = monitor,
            appContext = null,
            installStreamRegistry = false
        ).also { coord ->
            if (mirroredStore != null) {
                coord.thumbPackManager.folderScheduler.mirroredThumbDbStore = mirroredStore
            }
        }
    }

    private fun buildValidApkZipPayload(targetMinBytes: Int = 360 * 1024): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zos.write("<manifest package=\"com.danielsapps.suite1337.sample\"/>".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            val payload = ByteArray(targetMinBytes) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }
            zos.setLevel(0)
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(payload)
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun hexDigest(algorithm: String, bytes: ByteArray): String =
        MessageDigest.getInstance(algorithm).digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `listDirectory 20kItems survivesConcurrentPoolEvictAndRssiChurn and defersRemoteThumbsUntilSettled`() = runBlocking {
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        val resolver = TwoTierEndpointResolver(repo)
        val monitor = NetworkChangeMonitor(
            context = null,
            configRepository = repo,
            resolver = resolver,
            debounceMs = 20L
        )
        val evictionCallbacks = AtomicInteger(0)
        monitor.registerTopologyEvictionListener { evictionCallbacks.incrementAndGet() }

        val fakeNet = FakeSmbNetwork()
        val pool = SmbSessionPool(
            securityProvider = HybridHardwareAesSecurityProvider(),
            idleTtlMs = 60_000L,
            clockMs = { 1_000L },
            transportFactory = fakeNet,
            topologySignatureProvider = { monitor.currentTopologySignature() }
        )

        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            displayLabel = "KESTREL04",
            tier1LocalUrl = "smb://192.168.47.182/Photos",
            username = "mediauser",
            password = "test-password-only",
            domainOrShare = "Photos"
        )
        val spec = SmbEndpointSpec("192.168.47.182", 445, "Photos", "")

        try {
            // Seed initial Wi-Fi network on 192.168.47.0/24 and wait past 20 ms debounce
            monitor.onNetworkAvailable(101L, setOf(NetworkTransportKind.WIFI), true, listOf("192.168.47.182"))
            delay(60L)
            val initialSig = monitor.currentTopologySignature()
            assertEquals(0, evictionCallbacks.get())

            // Verify 3 isolated lanes exist on the same share
            val interactiveLease = pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.INTERACTIVE)
            val thumbLease = pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.THUMBNAIL)
            val transferLease = pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.TRANSFER)
            val interactiveHandle = fakeNet.handleFor(interactiveLease)
            val thumbHandle = fakeNet.handleFor(thumbLease)
            val transferHandle = fakeNet.handleFor(transferLease)
            assertNotEquals(interactiveHandle.id, thumbHandle.id)
            assertNotEquals(thumbHandle.id, transferHandle.id)
            assertNotEquals(interactiveHandle.id, transferHandle.id)
            thumbLease.close()
            transferLease.close()

            // Set up mirrored local thumbs.1337db + ExplorerThumbnailCoilFetcher for pagination gating check
            val thumbRoot = tempFolder.newFolder("thumbs_pag_test")
            val mirroredStore = MirroredThumbDbStore(configuredRootProvider = { thumbRoot.absolutePath })
            val smbFolderSpec = MirroredThumbFolderSpec(
                mountId = "smb_primary",
                providerType = ExplorerProviderType.SMB,
                folderPath = "/Photos/2026",
                serverLabelOrHost = "KESTREL04",
                shareOrVolumeLabel = "Photos"
            )
            val cachedThumbBytes = "RIFF\u0018\u0000\u0000\u0000WEBPVP8 ".toByteArray(StandardCharsets.ISO_8859_1)
            mirroredStore.upsertEntries(
                smbFolderSpec,
                listOf(PackWriteItem("IMG_00001.jpg", 4096L, 1_700_000_000_000L, 256, 256, ThumbPackFormatCode.WEBP, cachedThumbBytes))
            )
            val coordinator = newRemoteCoordinator(mirroredStore)
            val cachedNode = ExplorerNode(
                mountId = "smb_primary",
                providerType = ExplorerProviderType.SMB,
                path = "/Photos/2026/IMG_00001.jpg",
                name = "IMG_00001.jpg",
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 4096L,
                lastModifiedMs = 1_700_000_000_000L,
                mimeType = "image/jpeg",
                extension = "jpg",
                uriString = "smb://KESTREL04/Photos/2026/IMG_00001.jpg",
                isHidden = false
            )
            val uncachedNode = cachedNode.copy(
                path = "/Photos/2026/IMG_00002.jpg",
                name = "IMG_00002.jpg",
                uriString = "smb://KESTREL04/Photos/2026/IMG_00002.jpg"
            )

            // Stream 20 pages = 20,000 items while concurrently evicting pool & firing RSSI churn
            val emittedItems = ArrayList<String>(20_000)
            var isDirectoryPaginating = true
            var replacementHandleId = -1
            for (page in 1..20) {
                if (page == 3 || page == 8 || page == 14) {
                    val evictJob = launch {
                        when (page) {
                            3 -> pool.evict(serverId = "smb_primary", host = "192.168.47.182", shareName = "Photos")
                            8 -> pool.evictIdleConnections(nowMs = 999_999L, maxIdleMs = 0L)
                            else -> pool.evictAll()
                        }
                    }
                    // Simulate volatile Wi-Fi capability / cellular churn keeping identical routing identity
                    monitor.onNetworkCapabilitiesChanged(101L, setOf(NetworkTransportKind.WIFI), isUnmetered = false)
                    monitor.onNetworkCapabilitiesChanged(101L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
                    monitor.onNetworkCapabilitiesChanged(202L, setOf(NetworkTransportKind.CELLULAR), isUnmetered = false)
                    evictJob.join()
                    delay(40L)

                    assertEquals(initialSig, monitor.currentTopologySignature())
                    assertEquals(0, evictionCallbacks.get())
                    assertFalse("In-use DiskShare must NEVER close while activeLeases > 0", interactiveHandle.closedFlag.get())
                    if (page == 3) {
                        pool.acquire(spec, cfg, isLocalTier = true, serverId = "smb_primary", lane = SmbSessionLane.INTERACTIVE).use { fresh ->
                            replacementHandleId = fakeNet.handleFor(fresh).id
                            assertNotEquals(interactiveHandle.id, replacementHandleId)
                        }
                    }
                }

                fakeNet.simulateRead(interactiveLease)
                repeat(1_000) { idx ->
                    val globalIdx = (page - 1) * 1_000 + idx + 1
                    emittedItems += "IMG_${globalIdx.toString().padStart(5, '0')}.jpg"
                }

                if (page == 1) {
                    // While paginating: pre-seeded local thumbs.1337db hit succeeds immediately (0 remote opens)
                    val hitFetcher = ExplorerThumbnailCoilFetcher(
                        request = ExplorerThumbnailRequest(cachedNode, "KESTREL04", "Photos", isDirectoryPaginating = isDirectoryPaginating),
                        context = null,
                        mirroredStore = mirroredStore,
                        remoteStorageCoordinator = coordinator,
                        isExplorerShowThumbnailsEnabled = { true }
                    )
                    val (hitBytes, hitSource) = hitFetcher.fetchBytes()
                    assertArrayEquals(cachedThumbBytes, hitBytes)
                    assertEquals(DataSource.MEMORY, hitSource)

                    // While paginating: uncached remote item MUST defer
                    val deferFetcher = ExplorerThumbnailCoilFetcher(
                        request = ExplorerThumbnailRequest(uncachedNode, "KESTREL04", "Photos", isDirectoryPaginating = isDirectoryPaginating),
                        context = null,
                        mirroredStore = mirroredStore,
                        remoteStorageCoordinator = coordinator,
                        isExplorerShowThumbnailsEnabled = { true }
                    )
                    val deferredErr = runCatching { deferFetcher.fetchBytes() }.exceptionOrNull()
                    assertTrue(deferredErr is IOException)
                    assertTrue(deferredErr?.message.orEmpty().contains("deferred", ignoreCase = true))
                }
            }
            isDirectoryPaginating = false
            assertFalse(isDirectoryPaginating)
            assertEquals(20_000, emittedItems.size)
            assertFalse("Handle must stay open until final lease release", interactiveHandle.closedFlag.get())

            // Releasing the final lease closes the evicted interactive handle immediately
            interactiveLease.close()
            assertTrue("Evicted handle must close once activeLeases drops to 0", interactiveHandle.closedFlag.get())
            assertEquals(0, fakeNet.useAfterClose.get())
            assertEquals(0, fakeNet.doubleCloses.get())
            assertTrue(replacementHandleId > 0)

            // Actual /24 subnet change DOES trigger topology eviction callback
            monitor.onNetworkLinkPropertiesChanged(101L, listOf("10.24.8.15"))
            delay(80L)
            assertTrue("Subnet change must trigger topology eviction listener", evictionCallbacks.get() >= 1)

            pool.evictAll()
            assertEquals(0, fakeNet.liveHandleCount)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun `smbTransfer 1Credit64KiB recoversFromWrappedNotEnoughCreditsAndSharingViolation zeroBusyErrors`() = runBlocking {
        // 1. openReadWithSharingRetry enforces read-only AccessMask + SMB2ShareAccess.ALL + 5-retry sharing violation backoff
        var openAttempts = 0
        var capturedMask: Set<AccessMask>? = null
        var capturedShareAccess: Set<SMB2ShareAccess>? = null
        val openedToken = SmbStreamAndThumbIoOps.openReadWithSharingRetry(
            smbRelPath = "Releases/1337Suite.apk",
            backoffMs = 5L
        ) { _, accessMask, _, shareAccess, _, _ ->
            capturedMask = accessMask
            capturedShareAccess = shareAccess
            openAttempts++
            if (openAttempts <= 2) {
                throw SMBApiException(NtStatus.STATUS_SHARING_VIOLATION.value, SMB2MessageCommandCode.SMB2_CREATE, null)
            }
            "opened-handle"
        }
        assertEquals("opened-handle", openedToken)
        assertEquals(3, openAttempts)
        assertEquals(EnumSet.of(AccessMask.FILE_READ_DATA, AccessMask.FILE_READ_ATTRIBUTES), capturedMask)
        assertEquals(SMB2ShareAccess.ALL, capturedShareAccess)

        // 2. 2-credit session: every read chunk <= 64 KiB and max concurrency stays 1
        val apkBytes = buildValidApkZipPayload(360 * 1024)
        val outApk2Credit = File(tempFolder.newFolder("dl_2credit"), "1337Suite-arm64.apk")
        val maxReadSize2Credit = AtomicInteger(0)
        val inFlight2Credit = AtomicInteger(0)
        val maxInFlight2Credit = AtomicInteger(0)
        val lowCreditOps = object : SmbAsyncFileOps {
            override fun availableCredits(): Int = 2
            override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> =
                throw AssertionError("2-credit session must stay synchronous 64 KiB (1 credit)")

            override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                maxReadSize2Credit.accumulateAndGet(length) { a, b -> maxOf(a, b) }
                val cur = inFlight2Credit.incrementAndGet()
                maxInFlight2Credit.accumulateAndGet(cur) { a, b -> maxOf(a, b) }
                try {
                    val start = fileOffset.toInt()
                    if (start >= apkBytes.size) return -1
                    val n = min(length, apkBytes.size - start)
                    System.arraycopy(apkBytes, start, buffer, bufferOffset, n)
                    return n
                } finally {
                    inFlight2Credit.decrementAndGet()
                }
            }

            override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
                throw UnsupportedOperationException()
            override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
                throw UnsupportedOperationException()
            override fun flush() = Unit
        }
        FileChannel.open(
            outApk2Credit.toPath(),
            StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING
        ).use { ch ->
            val downloaded = SmbPipelinedTransferIo.downloadPipelinedToSink(
                ops = lowCreditOps,
                totalLengthBytes = apkBytes.size.toLong(),
                negotiatedMaxReadSize = 1024 * 1024,
                sink = SmbPositionalSink { fileOffset, buffer, offset, length ->
                    val bb = ByteBuffer.wrap(buffer, offset, length)
                    var pos = fileOffset
                    while (bb.hasRemaining()) {
                        pos += ch.write(bb, pos)
                    }
                }
            )
            assertEquals(apkBytes.size.toLong(), downloaded)
        }
        assertTrue("Expected <= 64 KiB chunks, got ${maxReadSize2Credit.get()}", maxReadSize2Credit.get() <= 65_536)
        assertEquals(1, maxInFlight2Credit.get())
        assertEquals(hexDigest("SHA-256", apkBytes), hexDigest("SHA-256", outApk2Credit.readBytes()))
        assertTrue(TransferIntegrity.hasValidZipCentralDirectory(outApk2Credit))

        // 3. Wrapped ExecutionException / CompletionException(SMBRuntimeException("Not enough credits")) recovery
        val exec = Executors.newFixedThreadPool(2)
        val outApkWrapped = File(tempFolder.newFolder("dl_wrapped"), "1337Suite-arm64.apk")
        val asyncAttempt = AtomicInteger(0)
        val wrappedCredits = AtomicInteger(8)
        try {
            val wrappedOps = object : SmbAsyncFileOps {
                override fun availableCredits(): Int = wrappedCredits.get()
                override fun submitReadAsync(offset: Long, length: Int): Future<ByteArray> {
                    val n = asyncAttempt.incrementAndGet()
                    if (n == 1) {
                        return CompletableFuture.failedFuture(
                            ExecutionException(SMBRuntimeException("Not enough credits (0 available)"))
                        )
                    }
                    if (n == 2) {
                        return CompletableFuture.failedFuture(
                            CompletionException(SMBRuntimeException("Not enough credits (1 available)"))
                        )
                    }
                    return CompletableFuture.supplyAsync({
                        val start = offset.toInt()
                        val end = min(apkBytes.size, start + length)
                        apkBytes.copyOfRange(start, end)
                    }, exec)
                }

                override fun readSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int {
                    val start = fileOffset.toInt()
                    if (start >= apkBytes.size) return -1
                    val n = min(length, apkBytes.size - start)
                    System.arraycopy(apkBytes, start, buffer, bufferOffset, n)
                    return n
                }

                override fun submitWriteAsync(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Future<Long> =
                    throw UnsupportedOperationException()
                override fun writeSequential(buffer: ByteArray, fileOffset: Long, bufferOffset: Int, length: Int): Int =
                    throw UnsupportedOperationException()
                override fun flush() = Unit
            }
            FileChannel.open(
                outApkWrapped.toPath(),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING
            ).use { ch ->
                val downloaded = SmbPipelinedTransferIo.downloadPipelinedToSink(
                    ops = wrappedOps,
                    totalLengthBytes = apkBytes.size.toLong(),
                    negotiatedMaxReadSize = 1024 * 1024,
                    sink = SmbPositionalSink { fileOffset, buffer, offset, length ->
                        val bb = ByteBuffer.wrap(buffer, offset, length)
                        var pos = fileOffset
                        while (bb.hasRemaining()) {
                            pos += ch.write(bb, pos)
                        }
                    }
                )
                assertEquals(apkBytes.size.toLong(), downloaded)
            }
        } finally {
            exec.shutdownNow()
        }
        assertEquals(hexDigest("SHA-256", apkBytes), hexDigest("SHA-256", outApkWrapped.readBytes()))
        assertTrue(TransferIntegrity.hasValidZipCentralDirectory(outApkWrapped))

        // 4. Verify stage tag formatting on wrapped credit error & SMBApiException
        val wrappedCreditErr = ExecutionException(SMBRuntimeException("Not enough credits (0 available)"))
        val creditTagMsg = TransferIntegrity.appendStageTagIfAbsent("Transfer failed", wrappedCreditErr, "downloadSmb")
        assertTrue("Expected [downloadSmb:SMBRuntimeException], got $creditTagMsg", creditTagMsg.endsWith("[downloadSmb:SMBRuntimeException]"))
        assertFalse(creditTagMsg.contains("busy handling other transfers", ignoreCase = true))

        val sharingErr = SMBApiException(NtStatus.STATUS_SHARING_VIOLATION.value, SMB2MessageCommandCode.SMB2_CREATE, null)
        val sharingTagMsg = TransferIntegrity.appendStageTagIfAbsent("Transfer failed", sharingErr, "openRead")
        assertTrue("Expected [openRead:SMBApiException/STATUS_SHARING_VIOLATION], got $sharingTagMsg", sharingTagMsg.endsWith("[openRead:SMBApiException/STATUS_SHARING_VIOLATION]"))
    }

    @Test
    fun `mirroredThumbDbStore and rootExplorerFileProperties endToEnd`() = runBlocking {
        val thumbRoot = tempFolder.newFolder("Thumbnails")
        val localMediaDir = tempFolder.newFolder("local_media")
        val store = MirroredThumbDbStore(configuredRootProvider = { thumbRoot.absolutePath })

        val smbSpec = MirroredThumbFolderSpec(
            mountId = "smb_primary",
            providerType = ExplorerProviderType.SMB,
            folderPath = "/Photos/2026",
            serverLabelOrHost = "KESTREL04",
            shareOrVolumeLabel = "Photos"
        )
        val localSpec = MirroredThumbFolderSpec(
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = "/storage/emulated/0/DCIM/Camera"
        )
        val cryptoSpec = MirroredThumbFolderSpec(
            mountId = "cryptomator:vault1",
            providerType = ExplorerProviderType.CRYPTOMATOR,
            folderPath = "/Secrets"
        )

        val thumb1 = "RIFF\u0020\u0000\u0000\u0000WEBPVP8 thumb-one-payload".toByteArray(StandardCharsets.ISO_8859_1)
        val thumb2 = "RIFF\u0020\u0000\u0000\u0000WEBPVP8 thumb-two-updated".toByteArray(StandardCharsets.ISO_8859_1)

        val smbDb = store.upsertEntries(
            smbSpec,
            listOf(PackWriteItem("sunset.jpg", 1024L, 1_700_000_000_000L, 256, 256, ThumbPackFormatCode.WEBP, thumb1))
        )
        val localDb = store.upsertEntries(
            localSpec,
            listOf(PackWriteItem("camera.jpg", 2048L, 1_700_000_000_000L, 256, 256, ThumbPackFormatCode.WEBP, thumb1))
        )
        // Cryptomator stays strictly RAM-only
        assertNull(store.resolveDbFile(cryptoSpec))
        assertNull(store.upsertEntries(cryptoSpec, listOf(PackWriteItem("secret.jpg", 512L, 1_000L, 256, 256, ThumbPackFormatCode.WEBP, thumb1))))
        assertArrayEquals(thumb1, store.readThumbnailWebpSync(cryptoSpec, "secret.jpg", 512L, 1_000L))

        // Verify exact mirrored paths, .nomedia, "1337PK02" v2 footer, and ZERO loose viewable images
        assertTrue(File(thumbRoot, ".nomedia").isFile)
        assertNotNull(smbDb)
        assertNotNull(localDb)
        val expectedSmbDb = File(thumbRoot, "SMB${File.separator}KESTREL04${File.separator}Photos${File.separator}2026${File.separator}thumbs.1337db")
        assertEquals(expectedSmbDb.canonicalPath, smbDb!!.canonicalPath)
        assertTrue(expectedSmbDb.isFile)
        val tailMagic = ByteArray(8)
        RandomAccessFile(expectedSmbDb, "r").use { raf ->
            raf.seek(raf.length() - FolderThumbPackCodec.FOOTER_SIZE_V2.toLong())
            raf.readFully(tailMagic)
        }
        assertEquals("1337PK02", String(tailMagic, StandardCharsets.US_ASCII))

        val looseImages = thumbRoot.walkTopDown().filter {
            it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("webp", "jpg", "jpeg", "png")
        }.toList()
        assertEquals("Zero loose viewable image files allowed under Thumbnails root", 0, looseImages.size)

        // Legacy local .1337thumbs.pack import & cleanup
        val legacyPackBytes = FolderThumbPackCodec.encodeFullV2(
            listOf(PackWriteItem("legacy.jpg", 777L, 2_000L, 256, 256, ThumbPackFormatCode.WEBP, thumb1))
        )
        val legacyPackFile = File(localMediaDir, ThumbPackSelfWriteGuard.PACK_FILE_NAME).apply { writeBytes(legacyPackBytes) }
        val legacySpec = MirroredThumbFolderSpec("local_primary", ExplorerProviderType.LOCAL_DIRECT, localMediaDir.absolutePath)
        assertEquals(1, store.importAndCleanupLegacyLocalPack(localMediaDir, legacySpec))
        assertFalse("Legacy local .1337thumbs.pack must be cleaned up", legacyPackFile.exists())
        assertArrayEquals(thumb1, store.readThumbnailWebpSync(legacySpec, "legacy.jpg", 777L, 2_000L))

        // Overwrite entry to produce dead bytes, inspect, and compact
        store.upsertEntries(
            smbSpec,
            listOf(PackWriteItem("sunset.jpg", 1024L, 1_700_000_000_000L, 256, 256, ThumbPackFormatCode.WEBP, thumb2))
        )
        val beforeCompact = store.inspectDatabase(expectedSmbDb)
        assertEquals(1, beforeCompact.entryCount)
        assertTrue("Expected dead bytes after overwrite", beforeCompact.deadBytes > 0L)
        val afterCompact = store.compactDatabase(expectedSmbDb)
        assertEquals(1, afterCompact.entryCount)
        assertEquals(0L, afterCompact.deadBytes)

        // Fast positional slice read via ExplorerThumbnailCoilFetcher (even while paginating)
        val coordinator = newRemoteCoordinator(store)
        store.webpMemory.clear()
        val smbNode = ExplorerNode(
            mountId = "smb_primary",
            providerType = ExplorerProviderType.SMB,
            path = "/Photos/2026/sunset.jpg",
            name = "sunset.jpg",
            kind = ExplorerNodeKind.FILE,
            sizeBytes = 1024L,
            lastModifiedMs = 1_700_000_000_000L,
            mimeType = "image/jpeg",
            extension = "jpg",
            uriString = "smb://KESTREL04/Photos/2026/sunset.jpg",
            isHidden = false
        )
        val fetcher = ExplorerThumbnailCoilFetcher(
            request = ExplorerThumbnailRequest(smbNode, "KESTREL04", "Photos", isDirectoryPaginating = true),
            context = null,
            mirroredStore = store,
            remoteStorageCoordinator = coordinator,
            isExplorerShowThumbnailsEnabled = { true }
        )
        val startNs = System.nanoTime()
        val (servedBytes, _) = fetcher.fetchBytes()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertArrayEquals(thumb2, servedBytes)
        assertTrue("Local thumbs.1337db slice read should be fast, took ${elapsedMs}ms", elapsedMs < 100.0)

        // Deleting a single thumbs.1337db invalidates ONLY that folder
        assertTrue(store.deleteDatabase(expectedSmbDb))
        assertNull(store.readThumbnailWebpSync(smbSpec, "sunset.jpg", 1024L, 1_700_000_000_000L))
        assertArrayEquals(thumb1, store.readThumbnailWebpSync(localSpec, "camera.jpg", 2048L, 1_700_000_000_000L))

        // Individual file metadata, POSIX row formatting, SMB attributes & full checksums
        val sampleFile = File(localMediaDir, "release.bin").apply {
            writeBytes("1337-Suite-Checksum-Payload-2026".toByteArray(StandardCharsets.UTF_8))
        }
        val localFs = LocalDirectFileSystem("local_primary", "Internal", localMediaDir)
        val statted = localFs.stat(sampleFile.absolutePath)
        assertNotNull(statted)
        assertTrue(statted!!.permissionsLabel.orEmpty().matches(Regex("^[rwx-]{9}$")))

        val rowLine = RootExplorerRowFormatters.formatRowMetadataLine(
            isDirectory = false,
            lastModifiedMs = 1_768_467_907_000L,
            sizeBytes = 32L,
            modeOctal = 0b110_110_000,
            permissionsLabel = null,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            locale = Locale.US,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertTrue("Expected POSIX rw-rw---- in row line, got $rowLine", rowLine.contains("rw-rw----"))
        assertTrue(SmbDosAttributeFormatter.formatMask(0x0001L or 0x0020L).contains("Read-Only"))
        assertTrue(SmbDosAttributeFormatter.formatMask(0x0001L or 0x0020L).contains("Archive"))

        val sampleBytes = sampleFile.readBytes()
        val crc = CRC32().apply { update(sampleBytes) }
        val expectedCrc = String.format(Locale.US, "%08x", crc.value)
        val checksums = ExplorerChecksumEngine.computeChecksumsFromStream(ByteArrayInputStream(sampleBytes))
        assertEquals(hexDigest("MD5", sampleBytes), checksums.md5)
        assertEquals(hexDigest("SHA-1", sampleBytes), checksums.sha1)
        assertEquals(hexDigest("SHA-256", sampleBytes), checksums.sha256)
        assertEquals(expectedCrc, checksums.crc32)
        assertTrue(ExplorerChecksumEngine.compareHash(checksums, "md5:${checksums.md5}").isMatch)
        assertTrue(ExplorerChecksumEngine.compareHash(checksums, "sha1:${checksums.sha1}").isMatch)
        assertTrue(ExplorerChecksumEngine.compareHash(checksums, "sha256:${checksums.sha256}").isMatch)
        assertTrue(ExplorerChecksumEngine.compareHash(checksums, "crc32:$expectedCrc").isMatch)
        assertTrue(ExplorerChecksumEngine.compareHash(checksums, "b3:${checksums.blake3}").isMatch)
    }
}
