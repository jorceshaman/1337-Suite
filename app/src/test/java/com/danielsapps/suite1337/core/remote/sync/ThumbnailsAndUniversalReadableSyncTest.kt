package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProviderRegistry
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM tests verifying:
 * - Syncing nested `1337 Suite/Thumbnails` with 0-byte `.nomedia`, `.mirrored_sources.idx`,
 *   deeply nested `SMB/KESTREL04/Private/My Photos 2026/thumbs.1337db`, arbitrary extensions
 *   (`.sqlite`, `.json`, `.kdbx`, `.custombin`), and skipping transient `thumbs.1337db.tmp` / `*.1337part`
 * - Cached parent directory creation (no duplicate `createRemoteFolder` RPCs)
 * - Immich-only media extension filtering
 * - `MirroredThumbDbStore.withLockedDbFile` mutex serialization
 * - Non-fatal unreadable-file isolation (`SecurityException` recorded in `warnings` without aborting run)
 */
class ThumbnailsAndUniversalReadableSyncTest : FolderSyncTestBase() {

    @Test
    fun `thumbnails tree syncs zero-byte nomedia, thumbs db, and arbitrary readable files while skipping transient tmp and part`() = runBlocking {
        val thumbsRoot = File(tempFolder.root, "1337 Suite/Thumbnails").apply { mkdirs() }
        val remoteRoot = File(tempFolder.root, "remote_thumbs").apply { mkdirs() }

        val nestedPackRel = "SMB/KESTREL04/Private/My Photos 2026/thumbs.1337db"
        val packBytes = byteArrayOf(0x31, 0x33, 0x33, 0x37, 0x50, 0x4B, 0x30, 0x32, 0x01, 0x02, 0x03)
        val sqliteBytes = "SQLite format 3\u0000payload".toByteArray(Charsets.ISO_8859_1)
        val customBytes = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01, 0x01)

        File(thumbsRoot, ".nomedia").writeBytes(ByteArray(0))
        File(thumbsRoot, ".mirrored_sources.idx").writeText("{\"v\":1}")
        File(thumbsRoot, nestedPackRel).apply {
            parentFile?.mkdirs()
            writeBytes(packBytes)
        }
        File(thumbsRoot, "SMB/KESTREL04/Private/My Photos 2026/thumbs.1337db.tmp").writeBytes(byteArrayOf(9, 9, 9))
        File(thumbsRoot, "partial.1337part").writeBytes(byteArrayOf(1, 2))
        File(thumbsRoot, "db/notes.sqlite").apply { parentFile?.mkdirs(); writeBytes(sqliteBytes) }
        File(thumbsRoot, "cfg/meta.json").apply { parentFile?.mkdirs(); writeText("{\"ok\":true}") }
        File(thumbsRoot, "vault/keys.kdbx").apply { parentFile?.mkdirs(); writeText("kdbx-data") }
        File(thumbsRoot, "misc/blob.custombin").apply { parentFile?.mkdirs(); writeBytes(customBytes) }

        val createdDirs = mutableSetOf<String>()
        val mkdirCalls = AtomicInteger(0)
        val baseProvider = LocalStorageSyncProvider(
            rootDir = remoteRoot,
            providerId = "smb_kestrel04",
            displayName = "KESTREL04"
        )
        val countingProvider = object : SyncStorageProvider by baseProvider {
            override val remoteServiceId: RemoteServiceId = RemoteServiceId.SMB
            override suspend fun createRemoteFolder(parentPathOrId: String, folderName: String) =
                baseProvider.createRemoteFolder(parentPathOrId, folderName).also {
                    val key = "${parentPathOrId.trimEnd('/')}/$folderName"
                    assertTrue("Duplicate createRemoteFolder for $key", createdDirs.add(key))
                    mkdirCalls.incrementAndGet()
                }
        }
        val dao = InMemoryFolderSyncDao()
        val registry = SyncStorageProviderRegistry().apply { register(countingProvider) }
        val localFs = LocalDirectFileSystem("local_primary", "Internal", thumbsRoot, enforceRootBoundary = true)
        val thumbStore = MirroredThumbDbStore(configuredRootProvider = { thumbsRoot.absolutePath })
        val engine = FolderSyncEngine(
            folderSyncDao = dao,
            providerRegistry = registry,
            localEndpointFactory = { p -> ExplorerFileSystemLocalSyncEndpoint(localFs, p.localPath) },
            tempScratchRoot = File(tempFolder.root, "scratch"),
            mirroredThumbDbStoreProvider = { thumbStore },
            configuredThumbnailsRootProvider = { thumbsRoot.absolutePath }
        )

        val profile = SyncProfile(
            profileId = "thumbs_backup_1",
            name = "Thumbnails Backup",
            localMountId = "local_primary",
            localPath = thumbsRoot.absolutePath,
            remoteProviderId = "smb_kestrel04",
            remoteServiceId = RemoteServiceId.SMB,
            remotePath = "/",
            syncMode = FolderSyncMode.UPLOAD_ONLY
        )
        dao.upsertProfile(profile.toEntity())
        val summary = engine.executeSync(profile, forceCellularOverride = true)

        assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
        assertTrue(mkdirCalls.get() > 0)

        // 0-byte .nomedia, .mirrored_sources.idx, binary thumbs.1337db, and all unknown extensions synced byte-identically
        assertTrue(File(remoteRoot, ".nomedia").exists())
        assertEquals(0L, File(remoteRoot, ".nomedia").length())
        assertEquals("{\"v\":1}", File(remoteRoot, ".mirrored_sources.idx").readText())
        assertArrayEquals(packBytes, File(remoteRoot, nestedPackRel).readBytes())
        assertArrayEquals(sqliteBytes, File(remoteRoot, "db/notes.sqlite").readBytes())
        assertEquals("{\"ok\":true}", File(remoteRoot, "cfg/meta.json").readText())
        assertEquals("kdbx-data", File(remoteRoot, "vault/keys.kdbx").readText())
        assertArrayEquals(customBytes, File(remoteRoot, "misc/blob.custombin").readBytes())

        // Transient staging artifacts are excluded
        assertFalse(File(remoteRoot, "SMB/KESTREL04/Private/My Photos 2026/thumbs.1337db.tmp").exists())
        assertFalse(File(remoteRoot, "partial.1337part").exists())
    }

    @Test
    fun `immich target restricts sync to images and videos while non-immich allows all extensions`() {
        val profile = SyncProfile(
            profileId = "filter_test",
            name = "Filter Test",
            localPath = "/storage/emulated/0/Download",
            remoteProviderId = "immich_primary",
            remotePath = "/Albums/Test"
        )
        val engine = SyncPathFilterEngine(profile)

        assertTrue(
            engine.evaluate("photo.jpg", 1024L, false, false, null, RemoteServiceId.IMMICH) is SyncItemEligibility.Allowed
        )
        assertTrue(
            engine.evaluate("clip.mp4", 4096L, false, false, null, RemoteServiceId.IMMICH) is SyncItemEligibility.Allowed
        )
        assertTrue(
            engine.evaluate("notes.sqlite", 512L, false, false, null, RemoteServiceId.IMMICH) is SyncItemEligibility.FilteredOut
        )
        assertTrue(
            engine.evaluate("blob.custombin", 512L, false, false, null, RemoteServiceId.IMMICH) is SyncItemEligibility.FilteredOut
        )
        assertTrue(
            engine.evaluate("notes.sqlite", 512L, false, false, null, RemoteServiceId.SMB) is SyncItemEligibility.Allowed
        )
        assertTrue(
            engine.evaluate("blob.custombin", 512L, false, false, null, RemoteServiceId.GOOGLE_DRIVE) is SyncItemEligibility.Allowed
        )
    }

    @Test
    fun `withLockedDbFile serializes concurrent access to the same thumbs db`() = runBlocking {
        val dbFile = File(tempFolder.root, "thumbs_lock_test/thumbs.1337db").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val store = MirroredThumbDbStore(configuredRootProvider = { tempFolder.root.absolutePath })
        val activeCount = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)

        val jobs = (1..4).map {
            async {
                store.withLockedDbFile(dbFile) {
                    val cur = activeCount.incrementAndGet()
                    maxConcurrent.updateAndGet { prev -> maxOf(prev, cur) }
                    delay(20L)
                    activeCount.decrementAndGet()
                }
            }
        }
        jobs.awaitAll()
        assertEquals(1, maxConcurrent.get())
    }

    @Test
    fun `unreadable file SecurityException is isolated without aborting remaining files`() = runBlocking {
        val localDir = File(tempFolder.root, "iso_local").apply { mkdirs() }
        val remoteDir = File(tempFolder.root, "iso_remote").apply { mkdirs() }
        File(localDir, "good_1.txt").writeText("alpha")
        File(localDir, "locked.txt").writeText("secret")
        File(localDir, "good_2.custombin").writeText("omega")

        val dao = InMemoryFolderSyncDao()
        val provider = LocalStorageSyncProvider(remoteDir, "smb_test", "KESTREL04")
        val registry = SyncStorageProviderRegistry().apply { register(provider) }
        val baseEndpoint = ExplorerFileSystemLocalSyncEndpoint(
            fileSystem = LocalDirectFileSystem("local_primary", "Internal", localDir, enforceRootBoundary = true),
            rootPath = localDir.absolutePath
        )
        val flakyEndpoint = object : LocalSyncEndpoint by baseEndpoint {
            override suspend fun openInputStream(relativePath: String): InputStream {
                if (relativePath == "locked.txt") throw SecurityException("Permission denied")
                return baseEndpoint.openInputStream(relativePath)
            }
        }
        val engine = FolderSyncEngine(
            folderSyncDao = dao,
            providerRegistry = registry,
            localEndpointFactory = { flakyEndpoint },
            tempScratchRoot = File(tempFolder.root, "iso_scratch")
        )
        val profile = SyncProfile(
            profileId = "iso_job",
            name = "Isolation Job",
            localPath = localDir.absolutePath,
            remoteProviderId = "smb_test",
            remotePath = "/",
            syncMode = FolderSyncMode.UPLOAD_ONLY
        )
        dao.upsertProfile(profile.toEntity())
        val summary = engine.executeSync(profile, forceCellularOverride = true)

        assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
        assertEquals(2, summary.uploadedCount)
        assertTrue(File(remoteDir, "good_1.txt").exists())
        assertTrue(File(remoteDir, "good_2.custombin").exists())
        assertFalse(File(remoteDir, "locked.txt").exists())
        assertTrue(summary.warnings.any { "locked.txt" in it })
    }
}
