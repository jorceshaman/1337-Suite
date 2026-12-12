package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.security.Hashing
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacyThumbMigrationAndPremadeSeederTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryRemoteBackend(override val isReadOnlyMount: Boolean = false) : ThumbPackStorageBackend {
        var bytes: ByteArray? = null
        override val supportsInPlaceWrite: Boolean = true
        override suspend fun fileLength(): Long? = bytes?.size?.toLong()
        override suspend fun readRange(offset: Long, length: Int): ByteArray? {
            val data = bytes ?: return null
            if (offset < 0L || offset >= data.size) return null
            val end = minOf(data.size, (offset + length).toInt())
            return data.copyOfRange(offset.toInt(), end)
        }
        override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean): Boolean {
            if (isReadOnlyMount) return false
            val existing = this.bytes ?: ByteArray(0)
            val needed = offset.toInt() + bytes.size
            val next = if (truncateToEnd) ByteArray(needed) else ByteArray(maxOf(existing.size, needed))
            val copyExisting = minOf(existing.size, next.size)
            System.arraycopy(existing, 0, next, 0, copyExisting)
            System.arraycopy(bytes, 0, next, offset.toInt(), bytes.size)
            this.bytes = next
            return true
        }
        override suspend fun writeAtomicFull(bytes: ByteArray): Boolean {
            if (isReadOnlyMount) return false
            this.bytes = bytes.copyOf()
            return true
        }
    }

    /** Synthesizes a valid VP8X WebP header parsed cleanly by [FolderThumbPackCodec.parseImageDimensions]. */
    private fun syntheticWebp(width: Int, height: Int, tag: Byte = 1): ByteArray {
        val out = ByteArrayOutputStream(64)
        out.write("RIFF".toByteArray(StandardCharsets.US_ASCII))
        // file size - 8 = 56
        out.write(byteArrayOf(56, 0, 0, 0))
        out.write("WEBP".toByteArray(StandardCharsets.US_ASCII))
        out.write("VP8X".toByteArray(StandardCharsets.US_ASCII))
        out.write(byteArrayOf(10, 0, 0, 0)) // chunk size
        out.write(byteArrayOf(0, 0, 0, 0))  // flags
        val wm1 = (width - 1).coerceAtLeast(0)
        val hm1 = (height - 1).coerceAtLeast(0)
        out.write(byteArrayOf((wm1 and 0xFF).toByte(), ((wm1 shr 8) and 0xFF).toByte(), ((wm1 shr 16) and 0xFF).toByte()))
        out.write(byteArrayOf((hm1 and 0xFF).toByte(), ((hm1 shr 8) and 0xFF).toByte(), ((hm1 shr 16) and 0xFF).toByte()))
        repeat(34) { out.write(tag.toInt()) }
        return out.toByteArray()
    }

    private fun syntheticJpegHeaderBytes(width: Int = 128, height: Int = 96, tag: Byte = 7): ByteArray {
        val out = ByteArrayOutputStream(64)
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08))
        out.write(byteArrayOf(((height shr 8) and 0xFF).toByte(), (height and 0xFF).toByte()))
        out.write(byteArrayOf(((width shr 8) and 0xFF).toByte(), (width and 0xFF).toByte()))
        repeat(53) { out.write(tag.toInt()) }
        return out.toByteArray()
    }

    @Test
    fun `LegacyAppCacheThumbnailMigrator salvages local and reachable remote, skips tiny, preserves staging dirs, purges legacy caches, and runs once`() = runBlocking {
        val cacheDir = tempFolder.newFolder("cache")
        val fallbackRoot = tempFolder.newFolder("fallback")
        val localPhotos = tempFolder.newFolder("local_photos")
        val coilTargetFile = File(localPhotos, "COIL_001.jpg").apply { writeBytes(ByteArray(32)) }

        val webp128Local = syntheticWebp(128, 128, tag = 11)
        val webp128Remote = syntheticWebp(128, 128, tag = 22)
        val webp128Offline = syntheticWebp(128, 128, tag = 33)
        val webp32Tiny = syntheticWebp(32, 32, tag = 44)
        val webp128Coil = syntheticWebp(128, 128, tag = 55)

        // Populate legacy smb_thumb_cache/
        val smbLegacy = File(cacheDir, "smb_thumb_cache").apply { mkdirs() }
        val localPhotoPath = File(localPhotos, "LOCAL_001.jpg").absolutePath
        File(smbLegacy, "k_local.webp").writeBytes(webp128Local)
        File(smbLegacy, "k_local.meta").writeText("$localPhotoPath\t1024\t1700000000000", StandardCharsets.UTF_8)

        val remoteReachableUri = "smb://192.168.47.182/photos/IMG_001.jpg"
        File(smbLegacy, "k_remote.webp").writeBytes(webp128Remote)
        File(smbLegacy, "k_remote.meta").writeText("$remoteReachableUri\t2048\t1700000001000", StandardCharsets.UTF_8)

        val remoteOfflineUri = "smb://KESTREL04/offline/IMG_002.jpg"
        File(smbLegacy, "k_offline.webp").writeBytes(webp128Offline)
        File(smbLegacy, "k_offline.meta").writeText("$remoteOfflineUri\t4096\t1700000002000", StandardCharsets.UTF_8)

        val tinyPath = File(localPhotos, "TINY_ICON.jpg").absolutePath
        File(smbLegacy, "k_tiny.webp").writeBytes(webp32Tiny)
        File(smbLegacy, "k_tiny.meta").writeText("$tinyPath\t512\t1700000003000", StandardCharsets.UTF_8)

        // Populate legacy Coil image_cache/ DiskLruCache
        val coilDir = File(cacheDir, "image_cache").apply { mkdirs() }
        val contentUri = "content://media/external/images/media/42"
        val diskKey = Hashing.sha256Hex(contentUri)
        File(coilDir, "journal").writeText(
            "libcore.io.DiskLruCache\n1\n1\n2\n\nCLEAN $diskKey 64 ${webp128Coil.size}\n",
            StandardCharsets.UTF_8
        )
        File(coilDir, "$diskKey.0").writeText("key=$contentUri\n", StandardCharsets.UTF_8)
        File(coilDir, "$diskKey.1").writeBytes(webp128Coil)

        // Functional staging directories that MUST survive untouched
        val apkKeep = File(File(cacheDir, "apk_install_staging").apply { mkdirs() }, "test.apk").apply { writeText("APK") }
        val shareKeep = File(File(cacheDir, "smart_share").apply { mkdirs() }, "keep.apk").apply { writeText("SHARE") }

        val completed = AtomicBoolean(false)
        val coilCleared = AtomicBoolean(false)
        val remoteBackend = InMemoryRemoteBackend()
        val store = UniversalFolderThumbPackStore(fallbackRoot)
        val mediaRef = LegacyMediaTargetRef(
            mountId = "local",
            absoluteOrVirtualPath = coilTargetFile.absolutePath,
            fileName = coilTargetFile.name,
            sizeBytes = coilTargetFile.length(),
            modifiedMs = coilTargetFile.lastModified(),
            contentUriString = contentUri,
            isRemote = false
        )

        val migrator = LegacyAppCacheThumbnailMigrator(
            cacheDirs = listOf(cacheDir),
            packStore = store,
            hasCompleted = { completed.get() },
            markCompleted = { completed.set(true) },
            clearCoilDiskCaches = { coilCleared.set(true) },
            localMediaIndexProvider = { listOf(mediaRef) },
            canAccessRemoteLan = { true },
            allowMobileDataTransfers = { true },
            isOnMeteredCellular = { false },
            remoteHostReachable = { uri -> uri.contains("192.168.47.182") },
            remoteBackendProvider = { parent ->
                if (parent == "smb://192.168.47.182/photos") "smb::photos" to remoteBackend else null
            },
            normalizer = PremadeThumbNormalizer { raw, _ ->
                FolderThumbPackCodec.parseImageDimensions(raw)?.let { raw to it }
            },
            remoteProbeStartDelayMs = 0L
        )

        val report = migrator.runIfNeeded()
        assertFalse(report.skippedAlreadyCompleted)
        assertTrue(completed.get())
        assertTrue(coilCleared.get())
        assertEquals(2, report.salvagedLocalCount) // LOCAL_001.jpg + COIL_001.jpg (TINY_ICON skipped)
        assertEquals(1, report.salvagedRemoteCount) // IMG_001.jpg (KESTREL04 unreachable skipped)

        // Legacy thumbnail directories completely removed
        assertFalse(smbLegacy.exists())
        assertFalse(coilDir.exists())
        // Functional staging files preserved
        assertTrue(apkKeep.isFile)
        assertTrue(shareKeep.isFile)

        // Salvaged blobs readable from target .1337thumbs.pack v2 files
        val localBackend = LocalFolderThumbPackBackend(localPhotos, isReadOnlyMount = false)
        assertTrue(File(localPhotos, ThumbPackSelfWriteGuard.PACK_FILE_NAME).isFile)
        assertArrayEquals(webp128Local, store.lookupBlob("local::${localPhotos.absolutePath}", localBackend, "LOCAL_001.jpg", 1024L, 1_700_000_000_000L))
        assertArrayEquals(webp128Coil, store.lookupBlob("local::${localPhotos.absolutePath}", localBackend, "COIL_001.jpg", mediaRef.sizeBytes, mediaRef.modifiedMs))
        assertNull(store.lookupBlob("local::${localPhotos.absolutePath}", localBackend, "TINY_ICON.jpg", 512L, 1_700_000_000_000L))
        assertNotNull(remoteBackend.bytes)
        assertArrayEquals(webp128Remote, store.lookupBlob("smb::photos", remoteBackend, "IMG_001.jpg", 2048L, 1_700_000_001_000L))

        // Second boot is a strict no-op
        val second = migrator.runIfNeeded()
        assertTrue(second.skippedAlreadyCompleted)
        assertEquals(0, second.deletedFilesCount)
    }

    @Test
    fun `Ole2CompoundFileReader handles reversed-ID ThumbsDb and malformed inputs safely while PremadeThumbDbSeeder seeds with zero source reads`() = runBlocking {
        val folder = tempFolder.newFolder("premade_folder")
        val fallback = tempFolder.newFolder("premade_fallback")
        val jpegA = syntheticJpegHeaderBytes(128, 96, tag = 1)
        val jpegSyno = syntheticJpegHeaderBytes(160, 120, tag = 2)
        val jpegQnap = syntheticJpegHeaderBytes(160, 120, tag = 3)
        val fixedMtime = 1_700_000_000_000L

        // Synthetic Windows Thumbs.db with multi-digit itemId 12 -> reversed stream name "21"
        val thumbsDbBytes = Ole2CompoundFileReader.buildSyntheticThumbsDbForTest(
            entries = linkedMapOf("WIN_PHOTO.jpg" to jpegA),
            fileTimeMs = fixedMtime
        )
        assertTrue(Ole2CompoundFileReader.isOle2CompoundFile(thumbsDbBytes))
        val extracted = Ole2CompoundFileReader.extractThumbsDbEntries(thumbsDbBytes)
        assertEquals(1, extracted.catalogEntryCount)
        assertEquals("21", extracted.byFileName["WIN_PHOTO.jpg"]?.streamName)
        assertArrayEquals(jpegA, extracted.byFileName["WIN_PHOTO.jpg"]?.imageBytes)

        // Malformed / truncated / non-OLE2 bounds safety checks
        assertEquals(0, Ole2CompoundFileReader.extractThumbsDbEntries(ByteArray(0)).catalogEntryCount)
        assertEquals(0, Ole2CompoundFileReader.extractThumbsDbEntries("not ole2".toByteArray()).catalogEntryCount)
        assertEquals(0, Ole2CompoundFileReader.extractThumbsDbEntries(thumbsDbBytes.copyOf(600)).catalogEntryCount)
        val corruptedFat = thumbsDbBytes.copyOf()
        corruptedFat[44] = 0x7F; corruptedFat[45] = 0x7F // bogus huge numFatSectors
        assertEquals(0, Ole2CompoundFileReader.extractThumbsDbEntries(corruptedFat).catalogEntryCount)

        // Seed Thumbs.db + Synology @eaDir + QNAP .@__thumb with 0 source-image reads
        val sourceReads = AtomicInteger(0)
        val sidecarReader = object : PremadeSidecarReader {
            override suspend fun readBoundedFile(relativePath: String, maxBytes: Int): ByteArray? = when (relativePath) {
                "Thumbs.db" -> thumbsDbBytes
                "@eaDir/SYNO.jpg/SYNOPHOTO_THUMB_XL.jpg" -> jpegSyno
                ".@__thumb/s800QNAP.jpg" -> jpegQnap
                else -> {
                    if (!relativePath.startsWith("@eaDir/") && !relativePath.startsWith(".@__thumb/") && relativePath.endsWith(".jpg")) {
                        sourceReads.incrementAndGet()
                    }
                    null
                }
            }
        }
        val nodes = listOf("WIN_PHOTO.jpg", "SYNO.jpg", "QNAP.jpg").map { name ->
            ExplorerNode(
                mountId = "smb_test",
                providerType = ExplorerProviderType.SMB,
                path = "/album/$name",
                name = name,
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 5000L,
                lastModifiedMs = fixedMtime,
                mimeType = "image/jpeg",
                extension = "jpg",
                uriString = "smb://192.168.47.182/album/$name",
                isHidden = false
            )
        }
        val store = UniversalFolderThumbPackStore(fallback)
        val backend = LocalFolderThumbPackBackend(folder, isReadOnlyMount = false)
        val seeder = PremadeThumbDbSeeder(
            packStore = store,
            normalizer = PremadeThumbNormalizer { raw, _ -> raw to (128 to 96) }
        )
        val result = seeder.seedFolder(
            folderKey = "smb_test::/album",
            folderNodes = nodes,
            hints = FolderAuxSidecarHints(
                hasWindowsThumbsDb = true,
                hasSynologyEaDir = true,
                hasQnapThumbDir = true
            ),
            sidecarReader = sidecarReader,
            packBackend = backend
        )
        assertEquals(0, sourceReads.get())
        assertEquals(3, result.seededCount)
        assertEquals(1, result.fromThumbsDb)
        assertEquals(1, result.fromSynologyEaDir)
        assertEquals(1, result.fromQnapThumb)
        assertArrayEquals(jpegA, store.lookupBlob("smb_test::/album", backend, "WIN_PHOTO.jpg", 5000L, fixedMtime))
        assertArrayEquals(jpegSyno, store.lookupBlob("smb_test::/album", backend, "SYNO.jpg", 5000L, fixedMtime))
        assertArrayEquals(jpegQnap, store.lookupBlob("smb_test::/album", backend, "QNAP.jpg", 5000L, fixedMtime))
    }
}
