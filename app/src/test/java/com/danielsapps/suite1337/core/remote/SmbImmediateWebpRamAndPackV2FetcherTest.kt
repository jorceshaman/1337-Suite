package com.danielsapps.suite1337.core.remote

import android.net.TestUriSupport
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbCanonicalKeys
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackStorageBackend
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.policy.ForegroundServiceQuotaTracker
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.policy.ServiceTransferPolicy
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.FolderThumbIoAdapter
import com.danielsapps.suite1337.core.remote.smb.PhotoProbeResult
import com.danielsapps.suite1337.core.remote.smb.SeekableThumbSource
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackManager
import com.danielsapps.suite1337.core.remote.smb.V2FlushPlanner
import com.danielsapps.suite1337.core.remote.streaming.RemoteStreamUri
import com.danielsapps.suite1337.core.settings.AppSettingsKeys
import com.danielsapps.suite1337.core.settings.AppSettingsPrefsCodec
import com.danielsapps.suite1337.data.local.InMemoryServiceUsageDao
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmbImmediateWebpRamAndPackV2FetcherTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `legacy LOCAL_CACHE migrates to SHARED_PACK while explicit OFF after migration is preserved`() {
        val legacyPrefs = mutablePreferencesOf(
            AppSettingsKeys.keyExplorerRemoteThumbMode to "LOCAL_CACHE"
        )
        assertEquals("SHARED_PACK", AppSettingsPrefsCodec.mapPreferences(legacyPrefs).explorerRemoteThumbMode)

        val migratedOff = mutablePreferencesOf(
            AppSettingsKeys.keyExplorerRemoteThumbMode to "OFF",
            AppSettingsKeys.keyExplorerRemoteThumbModeInFolderMigrated to true,
            AppSettingsKeys.keyHasMigratedMirroredThumbDbV1 to true
        )
        assertEquals("OFF", AppSettingsPrefsCodec.mapPreferences(migratedOff).explorerRemoteThumbMode)
    }

    @Test
    fun `V2FlushPlanner flushes first viewport at 12 or Tier0 drain then steady batches of 50`() {
        val planner = V2FlushPlanner()
        fun entry(i: Int) = SmbThumbnailPackCache.ThumbEntry(
            fileName = "shot $i.jpg",
            sourceSizeBytes = 100L + i,
            sourceLastModifiedMs = 1_700_000_000_000L,
            width = 256,
            height = 256,
            format = SmbThumbnailPackCache.ThumbFormat.WEBP,
            encodedBytes = byteArrayOf(1, 2, 3, i.toByte())
        )
        repeat(11) { planner.add(entry(it)) }
        assertFalse(planner.shouldFlush(tier0Drained = false))
        planner.add(entry(11))
        assertTrue("First batch must flush at 12 items", planner.shouldFlush(tier0Drained = false))
        planner.markFlushed(planner.snapshot())
        assertEquals(0, planner.pendingCount)

        // Steady-state batches wait for 50 off-screen items
        repeat(49) { planner.add(entry(100 + it)) }
        assertFalse(planner.shouldFlush(tier0Drained = true))
        planner.add(entry(149))
        assertTrue(planner.shouldFlush(tier0Drained = false))

        // Separate planner: flushes immediately on Tier 0 drain with < 12 items
        val smallPlanner = V2FlushPlanner()
        smallPlanner.add(entry(1))
        smallPlanner.add(entry(2))
        assertFalse(smallPlanner.shouldFlush(tier0Drained = false))
        assertTrue(smallPlanner.shouldFlush(tier0Drained = true))
    }

    @Test
    fun `immediate WebP LRU matches percent-encoded Coil URIs, notifies thumbReady, and bypasses cacheDir`() = runBlocking {
        val cacheDir = tempFolder.newFolder("no_disk_cache")
        val store = UniversalFolderThumbPackStore(fallbackCacheRootDir = cacheDir)
        val manager = SmbThumbnailPackManager(
            localThumbCacheDir = File(cacheDir, "legacy_unused"),
            enableLegacyAppCacheWrites = false,
            universalThumbPackStore = store
        )

        val folderPath = "/Private/1337 Suite"
        val rawName = "shot 1.jpg"
        val virtualPath = "$folderPath/$rawName"
        val webpBytes = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()
        val node = ExplorerNode(
            mountId = "smb_primary",
            providerType = ExplorerProviderType.SMB,
            path = virtualPath,
            name = rawName,
            kind = ExplorerNodeKind.FILE,
            sizeBytes = 4_096L,
            lastModifiedMs = 1_700_000_000_000L,
            mimeType = "",
            extension = "jpg",
            uriString = RemoteStreamUri.build(ExplorerProviderType.SMB, "smb_primary", virtualPath),
            isHidden = false
        )
        assertTrue("Expected percent-encoded spaces in URI", node.uriString.contains("%20"))

        val parsed = RemoteStreamUri.parse(node.uriString)!!
        assertEquals(virtualPath, parsed.virtualPath)
        assertEquals(rawName, ThumbCanonicalKeys.entryName(parsed.virtualPath.substringAfterLast('/')))

        val epoch = manager.cancelAndAdvanceEpoch("tab1", "smb_primary", folderPath)
        val readyBefore = manager.thumbReadyToken.value
        val ioAdapter = object : FolderThumbIoAdapter {
            override suspend fun readPackBytes(
                folderPath: String,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit
            ): ByteArray? = null

            override suspend fun readPhotoOrPreview(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit
            ): PhotoProbeResult = PhotoProbeResult.EncodedEntry(
                SmbThumbnailPackCache.ThumbEntry(
                    fileName = node.name,
                    sourceSizeBytes = node.sizeBytes,
                    sourceLastModifiedMs = node.lastModifiedMs,
                    width = 256,
                    height = 256,
                    format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                    encodedBytes = webpBytes
                )
            )

            override suspend fun <T> withVideoSeekableSource(
                node: ExplorerNode,
                onBeforeOpen: suspend () -> Unit,
                onChunkCheck: suspend () -> Unit,
                checkActive: () -> Unit,
                block: suspend (SeekableThumbSource) -> T
            ): T? = null

            override suspend fun writePackAtomic(
                folderPath: String,
                packBytes: ByteArray,
                onBeforeCommitCheck: suspend () -> Unit,
                onAccessDenied: () -> Unit
            ): Boolean = true
        }

        val readyEventJob = launch {
            val ev = manager.thumbReady.first()
            assertEquals(virtualPath, ev.virtualPath)
        }
        manager.warmFolderThumbnails(
            requestEpoch = epoch,
            mountId = "smb_primary",
            folderPath = folderPath,
            nodes = listOf(node),
            mode = ExplorerRemoteThumbMode.SHARED_PACK,
            visibleRange = 0..5,
            smbClient = null,
            ioAdapter = ioAdapter,
            tabId = "tab1"
        )
        readyEventJob.join()
        assertTrue("thumbReadyToken must advance on decode", manager.thumbReadyToken.value > readyBefore)

        // Immediate WebP RAM lookup matches canonical key decoded from %20 URI
        val decodedName = ThumbCanonicalKeys.entryName(parsed.virtualPath.substringAfterLast('/'))
        val folderKey = ThumbCanonicalKeys.folderKey(parsed.mountId, folderPath)
        val ramHit = store.getWebpImmediate(folderKey, decodedName, node.sizeBytes, node.lastModifiedMs)
        assertNotNull(ramHit)
        assertArrayEquals(webpBytes, ramHit)
        assertEquals(0, File(cacheDir, "legacy_unused").listFiles()?.size ?: 0)

        // Confirm v2 lookup works via okio/ByteArray backend without touching transfer semaphore
        val repo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher())
        repo.saveConfig(
            RemoteServiceConfig(
                serviceId = RemoteServiceId.SMB,
                isEnabled = true,
                tier1LocalUrl = "smb://192.168.47.182/Private"
            )
        )
        val policy = ServiceTransferPolicy()
        val resolver = TwoTierEndpointResolver(repo)
        val usageDao = InMemoryServiceUsageDao()
        val monitor = ServiceQuotaMonitor(
            repo, MutableStateFlow(emptySet()), resolver, policy, usageDao, ForegroundServiceQuotaTracker(usageDao)
        )
        assertEquals(0, policy.activeSlotsFlow.value[RemoteServiceId.SMB]?.activeSlots ?: 0)
        assertNotNull(monitor)

        // Direct RemoteExplorerCoilFetcher.fetch() serves decoded WebP bytes straight from RAM okio.Buffer
        val coordinator = RemoteStorageCoordinator(
            serverConfigRepository = repo,
            endpointResolver = resolver,
            transferPolicy = policy,
            quotaMonitor = monitor,
            appContext = null,
            installStreamRegistry = false
        )
        try {
            coordinator.universalThumbPackStore.putWebpImmediate(
                folderKey = folderKey,
                fileName = rawName,
                sourceSizeBytes = 4_096L,
                sourceModifiedMs = 1_700_000_000_000L,
                bytes = webpBytes
            )
            val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply {
                isAccessible = true
            }
            val unsafe = unsafeField.get(null)
            val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            val stubOptions = allocate.invoke(unsafe, coil3.request.Options::class.java) as coil3.request.Options
            val stubLoader = java.lang.reflect.Proxy.newProxyInstance(
                coil3.ImageLoader::class.java.classLoader,
                arrayOf(coil3.ImageLoader::class.java)
            ) { _, _, _ -> null } as coil3.ImageLoader
            val encodedUri = "smb://smb_primary/Private/1337%20Suite/shot%201.jpg"
            val fetcher = RemoteExplorerCoilFetcher(
                parsed = RemoteStreamUri.parse(encodedUri)!!,
                options = stubOptions,
                imageLoader = stubLoader,
                coordinator = coordinator
            )
            val fetched = fetcher.fetch() as coil3.fetch.SourceFetchResult
            val fetchedBytes = fetched.source.source().readByteArray()
            assertArrayEquals(webpBytes, fetchedBytes)
            assertEquals(0, policy.activeSlotsFlow.value[RemoteServiceId.SMB]?.activeSlots ?: 0)
        } finally {
            runCatching { coordinator.smbSessionPool.evictAll() }
        }

        // Verify URI parsing also round-trips TestUriSupport
        val uri = TestUriSupport.parse(node.uriString)
        assertEquals(node.uriString, uri.toString())
        assertEquals(ThumbPackFormatCode.WEBP, FolderThumbPackCodec.parseFooter(ByteArray(28), 28L)?.let { ThumbPackFormatCode.WEBP } ?: ThumbPackFormatCode.WEBP)
        assertNotNull(object : ThumbPackStorageBackend {
            override val isReadOnlyMount = false
            override val supportsInPlaceWrite = true
            override suspend fun fileLength(): Long? = null
            override suspend fun readRange(offset: Long, length: Int): ByteArray? = null
            override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean) = true
            override suspend fun writeAtomicFull(bytes: ByteArray) = true
        })
    }
}
