package com.danielsapps.suite1337.core.remote.smb

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.explorer.ExplorerSortConfig
import com.danielsapps.suite1337.core.explorer.ExplorerSortEngine
import com.danielsapps.suite1337.core.explorer.ExplorerSortField
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerSidecarFilter
import com.danielsapps.suite1337.core.explorer.thumbs.FolderThumbPackCodec
import com.danielsapps.suite1337.core.explorer.thumbs.LocalFolderThumbPackBackend
import com.danielsapps.suite1337.core.explorer.thumbs.PackWriteItem
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackFormatCode
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackSelfWriteGuard
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbPackStorageBackend
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries
import com.danielsapps.suite1337.ui.explorer.ExplorerDirectoryLruCache
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Smb20kDirectoryAndThumbPackV2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        ThumbPackSelfWriteGuard.clearForTest()
        ExplorerMediaGalleryBridge.clearAllForTest()
    }

    @Test
    fun `SmbClientConfigFactory enforces soTimeout 0, 60s timeouts, 1MiB rw, and 256KiB transact`() {
        val config = SmbClientConfigFactory.buildSmbConfig(
            securityProvider = HybridHardwareAesSecurityProvider(),
            isLocalTier = true
        )
        assertEquals(0, config.soTimeout)
        assertEquals(60_000L, config.readTimeout)
        assertEquals(60_000L, config.writeTimeout)
        assertEquals(60_000L, config.transactTimeout)
        assertEquals(1024 * 1024, config.readBufferSize)
        assertEquals(1024 * 1024, config.writeBufferSize)
        assertEquals(262_144, config.transactBufferSize)
        assertFalse(config.isDfsEnabled)
        assertEquals(TimeUnit.SECONDS.toMillis(60L), config.readTimeout)

        // Verify post-connect socket tuning on an ephemeral loopback socket
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val factory = SmbClientConfigFactory.DirectLiteralSmbSocketFactory(connectTimeoutMs = 2_500)
            factory.createSocket("127.0.0.1", server.localPort).use { client ->
                server.accept().use { accepted ->
                    assertEquals(0, client.soTimeout)
                    assertTrue(client.tcpNoDelay)
                    assertTrue(client.keepAlive)
                    assertNotNull(accepted)
                }
            }
        }
    }

    @Test
    fun `20k directory filtering captures sidecar hints, sorts naturally, hands off O(1), and LRU evicts`() {
        val totalPhotos = 20_000
        val rawNames = ArrayList<String>(totalPhotos + 8).apply {
            add(".")
            add("..")
            add(".1337thumbs.pack")
            add(".1337thumbs.pack.tmp")
            add("Thumbs.db")
            add("ehthumbs.db")
            add("@eaDir")
            add(".@__thumb")
            for (i in totalPhotos downTo 1) {
                add("IMG_$i.jpg")
            }
        }
        val hintsBuilder = ExplorerSidecarFilter.collectHintsBuilder()
        val visibleNodes = ArrayList<ExplorerNode>(totalPhotos)
        for (name in rawNames) {
            hintsBuilder.observe(name)
            val isHidden = name.startsWith(".")
            if (!ExplorerSidecarFilter.shouldHideFromListing(name, includeHidden = false, isHiddenAttrOrDot = isHidden)) {
                visibleNodes.add(
                    ExplorerNode(
                        mountId = "smb_kestrel04",
                        providerType = ExplorerProviderType.SMB,
                        path = "/photos/$name",
                        name = name,
                        kind = ExplorerNodeKind.FILE,
                        sizeBytes = 1024L,
                        lastModifiedMs = 1_700_000_000_000L,
                        mimeType = "image/jpeg",
                        extension = "jpg",
                        uriString = "smb://192.168.47.182/photos/$name",
                        isHidden = false
                    )
                )
            }
        }

        val hints = hintsBuilder.build()
        assertTrue(hints.hasWindowsThumbsDb)
        assertTrue(hints.hasWindowsEhThumbsDb)
        assertTrue(hints.hasSynologyEaDir)
        assertTrue(hints.hasQnapThumbDir)
        assertTrue(hints.hasAnyThumbSource)
        assertEquals(totalPhotos, visibleNodes.size)

        val sorted = ExplorerSortEngine.sort(
            visibleNodes,
            ExplorerSortConfig(field = ExplorerSortField.NATURAL_NUMERIC, ascending = true)
        )
        assertEquals("IMG_1.jpg", sorted.first().name)
        assertEquals("IMG_2.jpg", sorted[1].name)
        assertEquals("IMG_10.jpg", sorted[9].name)
        assertEquals("IMG_20000.jpg", sorted.last().name)

        // O(1) lazy session handoff
        ExplorerMediaGalleryBridge.uriParserOverrideForTest = TestUriSupport::parse
        val session = ExplorerMediaGalleryBridge.createSession(
            sourceTabId = "tab-1",
            mountId = "smb_kestrel04",
            folderPath = "/photos",
            folderNodes = sorted,
            tappedNode = sorted[15_000],
            hasNomediaSentinel = false
        )
        assertNotNull(session)
        assertEquals(totalPhotos, session!!.lazyMediaItems.size)
        assertEquals("IMG_15001.jpg", session.lazyMediaItems[15_000].displayName)
        ExplorerMediaGalleryBridge.releaseSession(session.sessionId)
        assertNull(ExplorerMediaGalleryBridge.getSession(session.sessionId))

        // Pull-to-refresh LRU eviction
        val lru = ExplorerDirectoryLruCache(maxEntries = 8)
        lru.put(
            "smb_kestrel04",
            "/photos",
            includeHidden = false,
            CachedDirectoryEntries(sorted.take(10), false, true, System.currentTimeMillis())
        )
        assertNotNull(lru.get("smb_kestrel04", "/photos", includeHidden = false))
        lru.invalidate("smb_kestrel04", "/photos")
        assertNull(lru.get("smb_kestrel04", "/photos", includeHidden = false))
    }

    @Test
    fun `UniversalFolderThumbPackStore v2 supports index-only load, range reads, EOF append, v1 upgrade, compaction, and read-only fallback`() = runBlocking {
        val folder = tempFolder.newFolder("local_photos")
        val fallbackRoot = tempFolder.newFolder("cache_fallback")
        val v1Decoded = ArrayList<PackWriteItem>()
        val store = UniversalFolderThumbPackStore(
            fallbackCacheRootDir = fallbackRoot,
            v1LegacyDecoder = { raw ->
                SmbThumbnailPackCache.decodePack(raw)?.entries?.values?.map { e ->
                    PackWriteItem(
                        fileName = e.fileName,
                        sourceSizeBytes = e.sourceSizeBytes,
                        sourceModifiedMs = e.sourceLastModifiedMs,
                        width = e.width,
                        height = e.height,
                        format = ThumbPackFormatCode.WEBP,
                        encodedBytes = e.encodedBytes
                    )
                }?.also { v1Decoded.addAll(it) }
            }
        )
        val backend = LocalFolderThumbPackBackend(folder, isReadOnlyMount = false)
        val blobA = "WEBP_BLOB_A".repeat(12).toByteArray()
        val blobB = "WEBP_BLOB_B".repeat(12).toByteArray()
        val blobC = "WEBP_BLOB_C".repeat(12).toByteArray()

        // Initial write + EOF append
        val out1 = store.appendBatch(
            folderKey = "local::${folder.absolutePath}",
            backend = backend,
            items = listOf(PackWriteItem("a.jpg", 100L, 1_000L, 128, 128, ThumbPackFormatCode.WEBP, blobA))
        )
        assertEquals(UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_WRITTEN, out1)
        val packFile = File(folder, ThumbPackSelfWriteGuard.PACK_FILE_NAME)
        assertTrue(packFile.isFile)
        assertTrue(ThumbPackSelfWriteGuard.shouldSuppressObserverEvent(packFile.absolutePath))

        val out2 = store.appendBatch(
            folderKey = "local::${folder.absolutePath}",
            backend = backend,
            items = listOf(PackWriteItem("b.jpg", 200L, 2_000L, 128, 128, ThumbPackFormatCode.WEBP, blobB))
        )
        assertEquals(UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_APPENDED, out2)

        // Fresh store simulates restart: index-only load + range-slice read
        store.evictMemoryCaches()
        val idx = store.loadIndexOnly("local::${folder.absolutePath}", backend)
        assertNotNull(idx)
        assertEquals(2, idx!!.entries.size)
        assertArrayEquals(blobA, store.lookupBlob("local::${folder.absolutePath}", backend, "a.jpg", 100L, 1_000L))
        assertArrayEquals(blobB, store.lookupBlob("local::${folder.absolutePath}", backend, "b.jpg", 200L, 2_000L))
        // Stale size returns null
        assertNull(store.lookupBlob("local::${folder.absolutePath}", backend, "a.jpg", 999L, 1_000L))

        // Compaction threshold policy check (> 8 MiB AND > 25%)
        assertFalse(UniversalFolderThumbPackStore.shouldCompact(deadBytes = 2L * 1024 * 1024, totalFileBytes = 3L * 1024 * 1024))
        assertFalse(UniversalFolderThumbPackStore.shouldCompact(deadBytes = 9L * 1024 * 1024, totalFileBytes = 50L * 1024 * 1024))
        assertTrue(UniversalFolderThumbPackStore.shouldCompact(deadBytes = 9L * 1024 * 1024, totalFileBytes = 20L * 1024 * 1024))

        // Transparent v1 -> v2 upgrade
        val v1Folder = tempFolder.newFolder("legacy_v1")
        val v1PackFile = File(v1Folder, ThumbPackSelfWriteGuard.PACK_FILE_NAME)
        val v1Bytes = SmbThumbnailPackCache.encodePack(
            SmbThumbnailPackCache.ParsedPack(
                generatedAtMs = 1_700_000_000_000L,
                entries = linkedMapOf(
                    "legacy.jpg" to SmbThumbnailPackCache.ThumbEntry(
                        fileName = "legacy.jpg",
                        sourceSizeBytes = 55L,
                        sourceLastModifiedMs = 5_000L,
                        width = 128,
                        height = 128,
                        format = SmbThumbnailPackCache.ThumbFormat.WEBP,
                        encodedBytes = blobA
                    )
                )
            )
        )
        assertTrue(FolderThumbPackCodec.isV1Header(v1Bytes))
        v1PackFile.writeBytes(v1Bytes)
        val v1Backend = LocalFolderThumbPackBackend(v1Folder, isReadOnlyMount = false)
        val upgraded = store.appendBatch(
            folderKey = "local::${v1Folder.absolutePath}",
            backend = v1Backend,
            items = listOf(PackWriteItem("c.jpg", 300L, 3_000L, 128, 128, ThumbPackFormatCode.WEBP, blobC))
        )
        assertEquals(UniversalFolderThumbPackStore.WriteOutcome.IN_FOLDER_WRITTEN, upgraded)
        assertEquals(1, v1Decoded.size)
        assertArrayEquals(blobA, store.lookupBlob("local::${v1Folder.absolutePath}", v1Backend, "legacy.jpg", 55L, 5_000L))
        assertArrayEquals(blobC, store.lookupBlob("local::${v1Folder.absolutePath}", v1Backend, "c.jpg", 300L, 3_000L))

        // Read-only mount fallback strictly uses cacheDir/thumb_pack_fallback/
        val roBackend = object : ThumbPackStorageBackend {
            override val isReadOnlyMount = true
            override val supportsInPlaceWrite = false
            override suspend fun fileLength(): Long? = null
            override suspend fun readRange(offset: Long, length: Int): ByteArray? = null
            override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean) = false
            override suspend fun writeAtomicFull(bytes: ByteArray) = false
        }
        val roKey = "ro::/mnt/readonly"
        val roOutcome = store.appendBatch(
            folderKey = roKey,
            backend = roBackend,
            items = listOf(PackWriteItem("ro.jpg", 400L, 4_000L, 128, 128, ThumbPackFormatCode.WEBP, blobB))
        )
        assertEquals(UniversalFolderThumbPackStore.WriteOutcome.READ_ONLY_FALLBACK, roOutcome)
        assertTrue(store.fallbackPackFile(roKey).isFile)
        assertArrayEquals(blobB, store.lookupBlob(roKey, roBackend, "ro.jpg", 400L, 4_000L))
    }
}
