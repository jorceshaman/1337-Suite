package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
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

class MirroredThumbDbAutoPruneAndCompactionTest {

    @Rule
    @JvmField
    val tempDir = TemporaryFolder()

    private fun newStore(root: File): MirroredThumbDbStore = MirroredThumbDbStore(
        webpMemory = ThumbWebpMemoryCache(maxBytes = 8 * 1024 * 1024),
        configuredRootProvider = { root.absolutePath },
        fallbackRootProvider = { root }
    )

    private fun fakeBytes(size: Int, seed: Int): ByteArray =
        ByteArray(size) { idx -> ((idx * 31 + seed) and 0xFF).toByte() }

    private fun smbSpec(folderPath: String): MirroredThumbFolderSpec = MirroredThumbFolderSpec(
        mountId = "smb_kestrel04",
        providerType = ExplorerProviderType.SMB,
        folderPath = folderPath,
        serverLabelOrHost = "KESTREL04"
    )

    private fun smbNode(
        folderPath: String,
        name: String,
        isDirectory: Boolean = false,
        sizeBytes: Long = 2048L,
        modifiedMs: Long = 1_700_000_000_000L,
        isHidden: Boolean = name.startsWith(".")
    ): ExplorerNode {
        val fullPath = if (folderPath == "/") "/$name" else "${folderPath.trimEnd('/')}/$name"
        return ExplorerEntry(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            path = fullPath,
            name = name,
            kind = if (isDirectory) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = if (isDirectory) 0L else sizeBytes,
            lastModifiedMs = modifiedMs,
            uriString = "smb://KESTREL04$fullPath",
            isHidden = isHidden
        )
    }

    private fun packItem(
        name: String,
        bytes: ByteArray,
        sizeBytes: Long = 2048L,
        modifiedMs: Long = 1_700_000_000_000L
    ): PackWriteItem = PackWriteItem(
        fileName = name,
        sourceSizeBytes = sizeBytes,
        sourceModifiedMs = modifiedMs,
        width = 256,
        height = 256,
        format = ThumbPackFormatCode.WEBP,
        encodedBytes = bytes
    )

    private class FakeRemoteFs(
        override val mountId: String = "smb_kestrel04",
        override val displayName: String = "KESTREL04",
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB,
        override val rootPath: String = "/",
        private val statImpl: (String) -> ExplorerNode?,
        private val listImpl: (String, Boolean) -> List<ExplorerNode>
    ) : ExplorerFileSystem {
        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> =
            listImpl(path, includeHidden)
        override suspend fun stat(path: String): ExplorerNode? = statImpl(path)
        override suspend fun openInputStream(path: String): InputStream = ByteArrayInputStream(ByteArray(0))
        override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream =
            ByteArrayOutputStream()
        override suspend fun openRandomAccess(path: String): ExplorerRandomAccess =
            throw UnsupportedOperationException("Not used in test")
        override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode =
            throw UnsupportedOperationException("Not used in test")
        override suspend fun rename(path: String, newName: String): ExplorerNode =
            throw UnsupportedOperationException("Not used in test")
        override suspend fun copyMoveStream(
            sourceFs: ExplorerFileSystem,
            sourcePath: String,
            targetParentPath: String,
            targetName: String?,
            move: Boolean,
            overwrite: Boolean,
            onProgress: (Long, Long) -> Unit
        ): ExplorerNode = throw UnsupportedOperationException("Not used in test")
        override suspend fun delete(path: String, recursive: Boolean): Boolean = false
        override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
    }

    @Test
    fun `reconcileFolderListing prunes missing and modified entries rewrites footer and deletes empty db and parent dirs`() = runBlocking {
        val root = tempDir.newFolder("thumbs_reconcile")
        val store = newStore(root)
        val spec = smbSpec("/Media/Photos")
        val keepBytes = fakeBytes(4096, seed = 1)
        val deletedBytes = fakeBytes(4096, seed = 2)
        val modifiedBytes = fakeBytes(4096, seed = 3)

        val dbFile = store.upsertEntries(
            spec,
            listOf(
                packItem("keep.jpg", keepBytes, sizeBytes = 1000L, modifiedMs = 1_700_000_000_000L),
                packItem("deleted.jpg", deletedBytes, sizeBytes = 2000L, modifiedMs = 1_700_000_000_000L),
                packItem("modified.jpg", modifiedBytes, sizeBytes = 3000L, modifiedMs = 1_700_000_000_000L)
            )
        )
        assertNotNull(dbFile)
        assertTrue(dbFile!!.isFile)

        // Live listing retains keep.jpg unchanged, modified.jpg with new size/mtime, and omits deleted.jpg.
        val res = store.reconcileFolderListing(
            spec = spec,
            liveEntries = listOf(
                smbNode("/Media/Photos", "keep.jpg", sizeBytes = 1000L, modifiedMs = 1_700_000_000_000L),
                smbNode("/Media/Photos", "modified.jpg", sizeBytes = 9999L, modifiedMs = 1_700_000_050_000L)
            ),
            showHiddenFiles = true
        )
        assertEquals(2, res.prunedEntries)
        assertFalse(res.deletedEmptyDb)
        assertFalse(res.skipped)

        val indexAfter = store.loadExistingIndexMapSync(spec)
        assertEquals(setOf("keep.jpg"), indexAfter.keys)
        assertArrayEquals(keepBytes, store.readThumbnailWebpSync(spec, "keep.jpg", 1000L, 1_700_000_000_000L))
        assertNull(store.webpMemory.get(spec.folderKey, "deleted.jpg", 2000L, 1_700_000_000_000L))
        assertNull(store.webpMemory.get(spec.folderKey, "modified.jpg", 3000L, 1_700_000_000_000L))

        val info = store.inspectDatabase(dbFile)
        assertTrue(info.exists)
        assertEquals(1, info.entryCount)
        assertTrue("Expected 1337PK02 footer version, got ${info.formatVersion}", info.formatVersion.contains("1337PK02"))

        // Reconciling against an empty live listing deletes thumbs.1337db and empty mirrored parent dirs.
        val emptyRes = store.reconcileFolderListing(
            spec = spec,
            liveEntries = emptyList(),
            showHiddenFiles = true
        )
        assertEquals(1, emptyRes.prunedEntries)
        assertTrue(emptyRes.deletedEmptyDb)
        assertFalse(dbFile.exists())
        assertFalse("Empty mirrored parent directory should be removed", dbFile.parentFile!!.exists())
        assertTrue("Thumbs root itself must stay intact", root.isDirectory)
    }

    @Test
    fun `reconcileFolderListing deletes orphaned child subfolder subtrees and keeps surviving sibling`() = runBlocking {
        val root = tempDir.newFolder("thumbs_subtrees")
        val store = newStore(root)
        val parentSpec = smbSpec("/Media/Photos")
        val deletedAlbumSpec = smbSpec("/Media/Photos/DeletedAlbum")
        val deletedNestedSpec = smbSpec("/Media/Photos/DeletedAlbum/Nested")
        val survivingAlbumSpec = smbSpec("/Media/Photos/SurvivingAlbum")

        val deletedDb = store.upsertEntries(deletedAlbumSpec, listOf(packItem("a.jpg", fakeBytes(1024, 1))))!!
        val deletedNestedDb = store.upsertEntries(deletedNestedSpec, listOf(packItem("b.jpg", fakeBytes(1024, 2))))!!
        val survivingDb = store.upsertEntries(survivingAlbumSpec, listOf(packItem("c.jpg", fakeBytes(1024, 3))))!!
        assertTrue(deletedDb.isFile && deletedNestedDb.isFile && survivingDb.isFile)

        val res = store.reconcileFolderListing(
            spec = parentSpec,
            liveEntries = listOf(smbNode("/Media/Photos", "SurvivingAlbum", isDirectory = true)),
            showHiddenFiles = true
        )
        assertEquals(1, res.deletedChildSubtrees)
        assertFalse(deletedDb.parentFile!!.exists())
        assertFalse(deletedNestedDb.exists())
        assertTrue(survivingDb.isFile)
    }

    @Test
    fun `shouldAutoCompact thresholds and live reconciliation atomically compact dead bytes`() = runBlocking {
        // Pure threshold checks: (dead >= 512 KiB && dead * 5 >= total) || dead >= 4 MiB.
        assertFalse(MirroredThumbDbHelpers.shouldAutoCompact(400L * 1024L, 500L * 1024L))
        assertTrue(MirroredThumbDbHelpers.shouldAutoCompact(600L * 1024L, 2L * 1024L * 1024L))
        assertFalse(MirroredThumbDbHelpers.shouldAutoCompact(600L * 1024L, 5L * 1024L * 1024L))
        assertTrue(MirroredThumbDbHelpers.shouldAutoCompact(4_200_000L, 40L * 1024L * 1024L))

        val root = tempDir.newFolder("thumbs_compact")
        val store = newStore(root)
        val spec = smbSpec("/Media/Big")
        val keepBytes = fakeBytes(32 * 1024, seed = 7)
        val staleBigBytes = fakeBytes(600 * 1024, seed = 9)
        val dbFile = store.upsertEntries(
            spec,
            listOf(
                packItem("keep.jpg", keepBytes, sizeBytes = 5000L),
                packItem("stale_big.jpg", staleBigBytes, sizeBytes = 900_000L)
            )
        )!!
        val sizeBefore = dbFile.length()

        val res = store.reconcileFolderListing(
            spec = spec,
            liveEntries = listOf(smbNode("/Media/Big", "keep.jpg", sizeBytes = 5000L)),
            showHiddenFiles = true
        )
        assertEquals(1, res.prunedEntries)
        assertTrue(res.compactedDb)
        assertTrue("Expected compacted DB to shrink ($sizeBefore -> ${dbFile.length()})", dbFile.length() < sizeBefore)
        assertEquals(0L, store.inspectDatabase(dbFile).deadBytes)
        assertFalse(File(dbFile.parentFile, MirroredThumbDbStore.DB_TMP_FILE_NAME).exists())
        assertArrayEquals(keepBytes, store.readThumbnailWebpSync(spec, "keep.jpg", 5000L, 1_700_000_000_000L))
    }

    @Test
    fun `safety guards preserve hidden entries skip filtered or failed listings and protect offline servers`() = runBlocking {
        val root = tempDir.newFolder("thumbs_guards")
        val store = newStore(root)
        val parentSpec = smbSpec("/Media/Guarded")
        val hiddenFolderSpec = smbSpec("/Media/Guarded/.HiddenFolder")
        val hiddenFolderDb = store.upsertEntries(hiddenFolderSpec, listOf(packItem("secret.jpg", fakeBytes(1024, 5))))!!
        val parentDb = store.upsertEntries(
            parentSpec,
            listOf(
                packItem(".hidden.jpg", fakeBytes(1024, 6), sizeBytes = 100L),
                packItem("visible.jpg", fakeBytes(1024, 7), sizeBytes = 200L)
            )
        )!!

        // showHiddenFiles = false must preserve both .hidden.jpg and .HiddenFolder.
        val hiddenRes = store.reconcileFolderListing(
            spec = parentSpec,
            liveEntries = listOf(smbNode("/Media/Guarded", "visible.jpg", sizeBytes = 200L)),
            showHiddenFiles = false
        )
        assertEquals(0, hiddenRes.prunedEntries)
        assertEquals(0, hiddenRes.deletedChildSubtrees)
        assertTrue(hiddenFolderDb.isFile)
        assertEquals(setOf(".hidden.jpg", "visible.jpg"), store.loadExistingIndexMapSync(parentSpec).keys)

        // Filtered/partial and failed listings must be skipped.
        assertTrue(store.reconcileFolderListing(parentSpec, emptyList(), showHiddenFiles = true, isFilteredOrPartial = true).skipped)
        assertTrue(store.reconcileFolderListing(parentSpec, emptyList(), showHiddenFiles = true, listingSucceeded = false).skipped)
        assertTrue(parentDb.isFile)

        // ThumbsDbOrphanPruner: offline network skips deletion and still completes Tab 2 job.
        val registry = UnifiedEditConversionRegistry()
        val offlinePruner = ThumbsDbOrphanPruner(
            mirroredStore = store,
            mountRegistryProvider = { null },
            remoteCoordinatorProvider = { null },
            locationQueueCoordinatorProvider = { null },
            editConversionRegistryProvider = { registry },
            isNetworkAvailable = { false }
        )
        val offlineSummary = offlinePruner.pruneMissingAndCompactAll()
        assertTrue(offlineSummary.skippedOfflineDatabases >= 1)
        assertEquals(0, offlineSummary.orphanDatabasesDeleted)
        assertTrue(parentDb.isFile)
        val offlineJob = registry.items.value.lastOrNull()
        assertNotNull(offlineJob)
        assertEquals(EditConversionKind.THUMB_DB_PRUNE_COMPACT, offlineJob!!.kind)
        assertEquals(EditConversionJobState.COMPLETED, offlineJob.state)

        // Unreachable stat() throwing IOException also preserves DB safely.
        val mount = ExplorerMount("smb_kestrel04", "KESTREL04", "SMB", ExplorerProviderType.SMB, "/")
        val unreachableFs = FakeRemoteFs(
            statImpl = { throw IOException("Host 192.168.47.182 unreachable") },
            listImpl = { _, _ -> throw IOException("Host 192.168.47.182 unreachable") }
        )
        val unreachableRegistry = MountRegistry.forTesting(listOf(mount to unreachableFs))
        val unreachablePruner = ThumbsDbOrphanPruner(
            mirroredStore = store,
            mountRegistryProvider = { unreachableRegistry },
            remoteCoordinatorProvider = { null },
            locationQueueCoordinatorProvider = { null },
            editConversionRegistryProvider = { registry },
            isNetworkAvailable = { true }
        )
        val unreachableSummary = unreachablePruner.pruneMissingAndCompactAll()
        assertTrue(unreachableSummary.skippedOfflineDatabases >= 1)
        assertEquals(0, unreachableSummary.orphanDatabasesDeleted)
        assertTrue(parentDb.isFile)

        // Online sweep prunes deleted entry and compacts dead bytes.
        val onlineFs = FakeRemoteFs(
            statImpl = { path -> smbNode("/", path.trimStart('/').ifEmpty { "Media" }, isDirectory = true) },
            listImpl = { path, includeHidden ->
                if (path == "/Media/Guarded") {
                    buildList {
                        add(smbNode("/Media/Guarded", "visible.jpg", sizeBytes = 200L))
                        if (includeHidden) {
                            add(smbNode("/Media/Guarded", ".HiddenFolder", isDirectory = true))
                        }
                    }
                } else {
                    listOf(smbNode("/Media/Guarded/.HiddenFolder", "secret.jpg", sizeBytes = 2048L))
                }
            }
        )
        val onlineMountRegistry = MountRegistry.forTesting(listOf(mount to onlineFs))
        val onlinePruner = ThumbsDbOrphanPruner(
            mirroredStore = store,
            mountRegistryProvider = { onlineMountRegistry },
            remoteCoordinatorProvider = { null },
            locationQueueCoordinatorProvider = { null },
            editConversionRegistryProvider = { registry },
            isNetworkAvailable = { true },
            isPrivacyLocked = { false } // showHidden = true
        )
        val onlineSummary = onlinePruner.pruneMissingAndCompactAll()
        assertEquals(1, onlineSummary.entriesPruned)
        assertTrue(onlineSummary.databasesCompacted >= 1)
        assertEquals(setOf("visible.jpg"), store.loadExistingIndexMapSync(parentSpec).keys)
        assertTrue(hiddenFolderDb.isFile)
    }

    @Test
    fun `pruneDeletedEntries and migrateThumbnailOnMoveOrRename handle delete rename cross-folder move and dir move`() = runBlocking {
        val root = tempDir.newFolder("thumbs_mutate")
        val store = newStore(root)

        // 1) Immediate delete of file + child subfolder subtree.
        val parentSpec = smbSpec("/Media/Work")
        val childDirSpec = smbSpec("/Media/Work/OldSub")
        val parentDb = store.upsertEntries(
            parentSpec,
            listOf(
                packItem("drop.jpg", fakeBytes(2048, 10), sizeBytes = 500L),
                packItem("old.jpg", fakeBytes(2048, 11), sizeBytes = 600L)
            )
        )!!
        val childDb = store.upsertEntries(childDirSpec, listOf(packItem("nested.jpg", fakeBytes(1024, 12))))!!
        val delRes = store.pruneDeletedEntries(parentSpec, listOf("drop.jpg"), listOf("OldSub"))
        assertEquals(1, delRes.prunedEntries)
        assertEquals(1, delRes.deletedChildSubtrees)
        assertFalse(childDb.exists())
        assertTrue(parentDb.isFile)

        // 2) In-folder file rename (old.jpg -> new.jpg).
        val oldBytes = fakeBytes(2048, 11)
        assertTrue(
            store.migrateThumbnailOnMoveOrRename(
                srcSpec = parentSpec,
                dstSpec = parentSpec,
                srcName = "old.jpg",
                dstName = "new.jpg",
                newSizeBytes = 600L,
                newModifiedMs = 1_700_000_000_000L
            )
        )
        assertEquals(setOf("new.jpg"), store.loadExistingIndexMapSync(parentSpec).keys)
        assertArrayEquals(oldBytes, store.readThumbnailWebpSync(parentSpec, "new.jpg", 600L, 1_700_000_000_000L))

        // 3) Cross-folder file move (/Media/Inbox/a.jpg -> /Media/Archive/b.jpg), deleting empty source DB.
        val inboxSpec = smbSpec("/Media/Inbox")
        val archiveSpec = smbSpec("/Media/Archive")
        val moveBytes = fakeBytes(3072, 13)
        val inboxDb = store.upsertEntries(inboxSpec, listOf(packItem("a.jpg", moveBytes, sizeBytes = 700L)))!!
        assertTrue(
            store.migrateThumbnailOnMoveOrRename(
                srcSpec = inboxSpec,
                dstSpec = archiveSpec,
                srcName = "a.jpg",
                dstName = "b.jpg",
                newSizeBytes = 700L,
                newModifiedMs = 1_700_000_000_000L
            )
        )
        assertFalse("Empty source DB should be deleted after cross-folder move", inboxDb.exists())
        assertArrayEquals(moveBytes, store.readThumbnailWebpSync(archiveSpec, "b.jpg", 700L, 1_700_000_000_000L))

        // 4) Directory move/rename (/Media/DirA -> /Media/DirB).
        val dirASpec = smbSpec("/Media/DirA")
        val dirBSpec = smbSpec("/Media/DirB")
        val dirBytes = fakeBytes(2048, 14)
        val dirADb = store.upsertEntries(dirASpec, listOf(packItem("pic.jpg", dirBytes, sizeBytes = 800L)))!!
        val mediaParentSpec = smbSpec("/Media")
        assertTrue(
            store.migrateThumbnailOnMoveOrRename(
                srcSpec = mediaParentSpec,
                dstSpec = mediaParentSpec,
                srcName = "DirA",
                dstName = "DirB",
                isDirectory = true
            )
        )
        assertFalse(dirADb.exists())
        assertArrayEquals(dirBytes, store.readThumbnailWebpSync(dirBSpec, "pic.jpg", 800L, 1_700_000_000_000L))
    }
}
