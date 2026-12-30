package com.danielsapps.suite1337.core.remote.smb

import android.net.TestUriSupport
import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerMovedItemEvent
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.ExplorerTransferStageEvent
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.SavedRemoteServerProfile
import com.danielsapps.suite1337.core.remote.transfer.TransferStage
import com.danielsapps.suite1337.ui.explorer.CachedDirectoryEntries
import com.danielsapps.suite1337.ui.explorer.ExplorerDirectoryLruCache
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbSameShareMoveFastPathAndTelemetryTest {

    @Test
    fun `resolveCanonicalSmbLocation matches serverId displayLabel IP and percent-encoded paths`() {
        val cfg = RemoteServiceConfig(
            serviceId = RemoteServiceId.SMB,
            isEnabled = true,
            displayLabel = "KESTREL04",
            tier1LocalUrl = "smb://192.168.47.182/",
            username = "mediauser"
        )
        val extra = SavedRemoteServerProfile(
            profileId = "srv_1",
            config = cfg
        )
        val src = SmbUriAndHostResolver.resolveCanonicalSmbLocation(
            uriOrParentPath = "smb://srv_1/Private/Source",
            entryName = "Clip 01.mp4",
            extraProfiles = listOf(extra)
        )
        val dst = SmbUriAndHostResolver.resolveCanonicalSmbLocation(
            uriOrParentPath = "smb://192.168.47.182/Private/Dest/My%20Videos",
            entryName = "Clip 01.mp4",
            extraProfiles = listOf(extra)
        )
        val compact = SmbUriAndHostResolver.resolveCanonicalSmbLocation(
            uriOrParentPath = "smb://KESTREL04/Private/Dest/My%20Videos",
            entryName = "Clip 01.mp4",
            extraProfiles = listOf(extra)
        )

        assertNotNull(src)
        assertNotNull(dst)
        assertNotNull(compact)
        assertTrue(src!!.isSameShareAs(dst!!))
        assertTrue(dst.isSameShareAs(compact!!))
        assertEquals("private", src.shareNameLower)
        assertEquals("Source\\Clip 01.mp4", src.diskShareBackslashPath)
        assertEquals("Dest\\My Videos\\Clip 01.mp4", dst.diskShareBackslashPath)
    }

    @Test
    fun `executeDiskEntryRename uses decoded backslash paths and retries overwrite collision`() {
        val fake = FakeRenameAdapter(
            dirs = mutableSetOf("Source/My Folder"),
            files = mutableSetOf("Source/Clip 01.mp4", "Dest/My Videos/Clip 01.mp4"),
            failFirstOverwriteWith = SMBApiException(
                NtStatus.STATUS_OBJECT_NAME_COLLISION.value,
                SMB2MessageCommandCode.SMB2_SET_INFO,
                null
            )
        )
        val movedIsDir = SmbServerCopyMoveOps.executeDiskEntryRename(
            adapter = fake,
            srcBackslashPath = "/Source/Clip%2001.mp4/",
            dstBackslashPath = "Dest/My%20Videos/Clip%2001.mp4",
            overwrite = true,
            knownIsDirectory = false,
            sharingRetryBackoffMs = 1L
        )
        assertFalse(movedIsDir)
        // Direct replaceIfExists throws collision -> rollback-safe two-step .1337ovw_* backup swap:
        // 1) rename dst -> backup, 2) rename src -> dst (false), 3) rm backup.
        assertEquals(1, fake.removedFiles.size)
        assertTrue(fake.removedFiles.single().startsWith("Dest\\My Videos\\Clip 01.mp4.1337ovw_"))
        assertEquals(3, fake.renameCalls.size)
        assertEquals(Triple("Source\\Clip 01.mp4", "Dest\\My Videos\\Clip 01.mp4", true), fake.renameCalls[0])
        assertTrue(fake.renameCalls[1].first == "Dest\\My Videos\\Clip 01.mp4" && fake.renameCalls[1].second.contains(".1337ovw_") && !fake.renameCalls[1].third)
        assertEquals(Triple("Source\\Clip 01.mp4", "Dest\\My Videos\\Clip 01.mp4", false), fake.renameCalls[2])

        val folderMoved = SmbServerCopyMoveOps.executeDiskEntryRename(
            adapter = fake,
            srcBackslashPath = "Source/My Folder",
            dstBackslashPath = "Dest/My%20Videos/My Folder",
            overwrite = false,
            knownIsDirectory = true,
            sharingRetryBackoffMs = 1L
        )
        assertTrue(folderMoved)
        assertEquals(listOf("Source\\My Folder"), fake.openedDirs)
        assertEquals(
            Triple("Source\\My Folder", "Dest\\My Videos\\My Folder", false),
            fake.renameCalls.last()
        )
    }

    @Test
    fun `executeDiskEntryRename surfaces non-overwrite access denied instead of swallowing`() {
        val fake = FakeRenameAdapter(
            files = mutableSetOf("Source/secret.mp4"),
            alwaysFailRenameWith = SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2MessageCommandCode.SMB2_SET_INFO,
                null
            )
        )
        val err = try {
            SmbServerCopyMoveOps.executeDiskEntryRename(
                adapter = fake,
                srcBackslashPath = "Source/secret.mp4",
                dstBackslashPath = "Dest/secret.mp4",
                overwrite = false,
                knownIsDirectory = false,
                sharingRetryBackoffMs = 1L
            )
            null
        } catch (e: SMBApiException) {
            e
        }
        assertNotNull(err)
        assertEquals(NtStatus.STATUS_ACCESS_DENIED, err!!.status)
    }

    @Test
    fun `same-share move fast-path skips recursive list emits ordered stages and clears clipboard`() = runBlocking {
        val fs = FastMoveFakeFs(mountId = "smb_extra_srv_1")
        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount(
                    mountId = fs.mountId,
                    displayName = "KESTREL04",
                    subtitle = "KESTREL04",
                    providerType = ExplorerProviderType.SMB,
                    rootPath = "/"
                ) to fs
            )
        )
        val queue = ExplorerTransferQueueManager(mountRegistry = registry)
        val observedStages = Collections.synchronizedList(mutableListOf<TransferStage>())
        val observedMoved = Collections.synchronizedList(mutableListOf<ExplorerMovedItemEvent>())
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        collectorScope.launch {
            queue.stageEvents.collect { ev: ExplorerTransferStageEvent ->
                observedStages += ev.stage
            }
        }
        collectorScope.launch {
            queue.movedItemEvents.collect { ev ->
                observedMoved += ev
            }
        }
        try {
            val folderNode = ExplorerNode(
                mountId = fs.mountId,
                providerType = ExplorerProviderType.SMB,
                path = "/Private/Source/My Videos",
                name = "My Videos",
                kind = ExplorerNodeKind.DIRECTORY,
                sizeBytes = 0L,
                lastModifiedMs = 1000L,
                mimeType = "inode/directory",
                extension = "",
                uriString = "smb://srv_1/Private/Source/My%20Videos",
                isHidden = false
            )
            queue.setClipboard(listOf(folderNode), isCut = true)
            assertNotNull(queue.clipboard.value)

            queue.pasteClipboardInto(fs.mountId, "/Private/Dest")
            // Immediately cleared at 0 ms on paste start!
            assertNull(queue.clipboard.value)
            queue.awaitIdleForTest()

            assertEquals(0, fs.listCalls.get())
            assertEquals(1, fs.moveCalls.get())
            assertEquals(listOf(true), fs.moveDirHints)
            assertEquals(1, observedMoved.size)
            assertEquals("/Private/Source", observedMoved.first().sourceParentPath)
            assertEquals("/Private/Dest", observedMoved.first().destParentPath)

            val expectedOrder = listOf(
                TransferStage.PREPARING,
                TransferStage.CONNECTING_SHARE,
                TransferStage.MOVING_ON_SERVER,
                TransferStage.FINALIZING_REFRESH,
                TransferStage.COMPLETED
            )
            var searchIdx = 0
            expectedOrder.forEach { expected ->
                val found = observedStages.drop(searchIdx).indexOf(expected)
                assertTrue(
                    "Expected stage $expected in $observedStages from index $searchIdx",
                    found >= 0
                )
                searchIdx += found + 1
            }

            // Directory LRU subtree invalidation removes source parent + moved subtree only.
            val cache = ExplorerDirectoryLruCache(maxEntries = 16)
            val dummy = CachedDirectoryEntries(emptyList(), false, null, 1L)
            cache.put(fs.mountId, "/Private/Source", false, dummy)
            cache.put(fs.mountId, "/Private/Source/My Videos", false, dummy)
            cache.put(fs.mountId, "/Private/Source/My Videos/Sub", false, dummy)
            cache.put(fs.mountId, "/Private/Unrelated", false, dummy)
            cache.invalidateSubtree(fs.mountId, "/Private/Source/My Videos")
            cache.invalidate(fs.mountId, "/Private/Source")
            assertNull(cache.get(fs.mountId, "/Private/Source", false))
            assertNull(cache.get(fs.mountId, "/Private/Source/My Videos", false))
            assertNull(cache.get(fs.mountId, "/Private/Source/My Videos/Sub", false))
            assertNotNull(cache.get(fs.mountId, "/Private/Unrelated", false))
        } finally {
            collectorScope.cancel()
        }
    }

    @Test
    fun `paste restores clipboard when user cancels during pre-execution conflict prompt`() = runBlocking {
        val fs = FastMoveFakeFs(
            mountId = "smb_extra_srv_1",
            existingTargetPaths = setOf("/Private/Dest/Clip 01.mp4")
        )
        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount(
                    mountId = fs.mountId,
                    displayName = "KESTREL04",
                    subtitle = "KESTREL04",
                    providerType = ExplorerProviderType.SMB,
                    rootPath = "/"
                ) to fs
            )
        )
        val queue = ExplorerTransferQueueManager(mountRegistry = registry)
        val fileNode = ExplorerNode(
            mountId = fs.mountId,
            providerType = ExplorerProviderType.SMB,
            path = "/Private/Source/Clip 01.mp4",
            name = "Clip 01.mp4",
            kind = ExplorerNodeKind.FILE,
            sizeBytes = 1024L,
            lastModifiedMs = 1000L,
            mimeType = "video/mp4",
            extension = "mp4",
            uriString = TestUriSupport.create().toString(),
            isHidden = false
        )
        queue.setClipboard(listOf(fileNode), isCut = true)
        queue.pasteClipboardInto(fs.mountId, "/Private/Dest")
        assertNull(queue.clipboard.value)
        withTimeout(2_000L) {
            queue.pendingConflict.first { it != null }
        }
        queue.resolveConflict(ExplorerConflictAction.CANCEL_ALL, applyToAll = true)
        queue.awaitIdleForTest()
        assertNotNull(queue.clipboard.value)
        assertEquals(listOf(fileNode), queue.clipboard.value?.items)
    }

    private class FakeRenameAdapter(
        private val dirs: MutableSet<String> = mutableSetOf(),
        private val files: MutableSet<String> = mutableSetOf(),
        private val failFirstOverwriteWith: SMBApiException? = null,
        private val alwaysFailRenameWith: SMBApiException? = null
    ) : SmbServerCopyMoveOps.SmbDiskShareRenameAdapter {
        val openedDirs = mutableListOf<String>()
        val openedFiles = mutableListOf<String>()
        val removedFiles = mutableListOf<String>()
        val renameCalls = mutableListOf<Triple<String, String, Boolean>>()
        private var failedOnce = false

        override fun folderExists(path: String): Boolean = path.replace('\\', '/') in dirs || path in dirs
        override fun fileExists(path: String): Boolean = path.replace('\\', '/') in files || path in files
        override fun mkdir(path: String) { dirs += path }
        override fun rm(path: String) {
            removedFiles += path
            files.remove(path)
            files.remove(path.replace('\\', '/'))
        }
        override fun rmdir(path: String, recursive: Boolean) { dirs.remove(path) }
        override fun queryIsDirectoryOrNull(path: String): Boolean? = when {
            folderExists(path) -> true
            fileExists(path) -> false
            else -> null
        }
        override fun queryFileSizeOrZero(path: String): Long = 1024L

        override fun openDirectoryForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle {
            openedDirs += path
            return handleFor(path)
        }

        override fun openFileForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle {
            openedFiles += path
            return handleFor(path)
        }

        private fun handleFor(srcPath: String) = object : SmbServerCopyMoveOps.SmbRenameHandle {
            override fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean) {
                renameCalls += Triple(srcPath, newShareRelativeBackslashPath, replaceIfExists)
                alwaysFailRenameWith?.let { throw it }
                if (replaceIfExists && !failedOnce && failFirstOverwriteWith != null) {
                    failedOnce = true
                    throw failFirstOverwriteWith
                }
                val normSrc = srcPath.replace('/', '\\')
                val normDst = newShareRelativeBackslashPath.replace('/', '\\')
                if (normSrc in files || normSrc.replace('\\', '/') in files) {
                    files.remove(normSrc); files.remove(normSrc.replace('\\', '/'))
                    files += normDst.replace('\\', '/')
                }
            }
            override fun close() = Unit
        }
    }

    private class FastMoveFakeFs(
        override val mountId: String,
        private val existingTargetPaths: Set<String> = emptySet()
    ) : ExplorerFileSystem {
        override val displayName: String = "KESTREL04"
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
        override val rootPath: String = "/"
        val listCalls = AtomicInteger(0)
        val moveCalls = AtomicInteger(0)
        val moveDirHints = Collections.synchronizedList(mutableListOf<Boolean?>())

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> {
            listCalls.incrementAndGet()
            return emptyList()
        }

        override suspend fun stat(path: String): ExplorerNode? {
            if (path !in existingTargetPaths) return null
            return ExplorerNode(
                mountId = mountId,
                providerType = providerType,
                path = path,
                name = path.substringAfterLast('/'),
                kind = ExplorerNodeKind.FILE,
                sizeBytes = 512L,
                lastModifiedMs = 500L,
                mimeType = "video/mp4",
                extension = "mp4",
                uriString = "smb://srv_1$path",
                isHidden = false
            )
        }

        override suspend fun moveOnServerWithHint(
            sourceFs: ExplorerFileSystem,
            sourcePath: String,
            targetParentPath: String,
            targetName: String?,
            overwrite: Boolean,
            sourceIsDirectory: Boolean?
        ): ExplorerNode {
            moveCalls.incrementAndGet()
            moveDirHints += sourceIsDirectory
            val name = targetName ?: sourcePath.substringAfterLast('/')
            return ExplorerNode(
                mountId = mountId,
                providerType = providerType,
                path = "$targetParentPath/$name",
                name = name,
                kind = if (sourceIsDirectory == true) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
                sizeBytes = 0L,
                lastModifiedMs = 2000L,
                mimeType = if (sourceIsDirectory == true) "inode/directory" else "video/mp4",
                extension = if (sourceIsDirectory == true) "" else "mp4",
                uriString = "smb://srv_1$targetParentPath/$name",
                isHidden = false
            )
        }

        override suspend fun openInputStream(path: String): InputStream = ByteArrayInputStream(ByteArray(0))
        override suspend fun openOutputStream(path: String, mimeType: String, append: Boolean): OutputStream = ByteArrayOutputStream()
        override suspend fun openRandomAccess(path: String): ExplorerRandomAccess = throw IOException("unused")
        override suspend fun createDirectory(parentPath: String, name: String): ExplorerNode = throw IOException("unused")
        override suspend fun rename(path: String, newName: String): ExplorerNode = throw IOException("unused")
        override suspend fun copyMoveStream(
            sourceFs: ExplorerFileSystem, sourcePath: String, targetParentPath: String, targetName: String?,
            move: Boolean, overwrite: Boolean, onProgress: (Long, Long) -> Unit
        ): ExplorerNode = throw IOException("must not stream")
        override suspend fun delete(path: String, recursive: Boolean): Boolean = true
        override suspend fun getStorageQuota(): ExplorerStorageQuota? = null
    }
}
