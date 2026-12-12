package com.danielsapps.suite1337.core.explorer.fs

import com.danielsapps.suite1337.core.explorer.ExplorerConflictAction
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import kotlinx.coroutines.delay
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
import java.io.File

class LocalDirectFileSystemAndTransferTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `local direct filesystem supports list, hidden toggle, random access, case-only rename, copyMove, delete, and quota`() =
        runBlocking {
            val root = tempFolder.newFolder("mount_a")
            val fs = LocalDirectFileSystem("m_a", "Mount A", root)

            val subDir = fs.createDirectory(fs.rootPath, "Albums")
            assertTrue(subDir.isDirectory)

            val hiddenFile = File(root, ".nomedia").apply { writeText("") }
            assertTrue(hiddenFile.exists())

            val dataPayload = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray()
            val samplePath = ExplorerPathUtils.joinPath(subDir.path, "Track01.FLAC")
            fs.openOutputStream(samplePath).use { it.write(dataPayload) }

            // Hidden files are filtered when includeHidden = false, while Albums remains visible
            val visibleRoot = fs.listDirectory(fs.rootPath, includeHidden = false)
            assertEquals(listOf("Albums"), visibleRoot.map { it.name })
            val allRoot = fs.listDirectory(fs.rootPath, includeHidden = true)
            assertTrue(allRoot.any { it.name == ".nomedia" && it.isHidden })

            // Random access seek + read
            fs.openRandomAccess(samplePath).use { raf ->
                assertEquals(dataPayload.size.toLong(), raf.length)
                raf.seek(10L)
                val slice = ByteArray(6)
                val readCount = raf.read(slice)
                assertEquals(6, readCount)
                assertEquals("ABCDEF", String(slice, Charsets.US_ASCII))
            }

            // Case-only rename preserves exact bytes
            val renamed = fs.rename(samplePath, "track01.flac")
            assertEquals("track01.flac", renamed.name)
            fs.openInputStream(renamed.path).use { input ->
                assertArrayEquals(dataPayload, input.readBytes())
            }

            // Rejects path traversal attempts
            var traversalBlocked = false
            try {
                fs.createDirectory(fs.rootPath, "../escape")
            } catch (_: IllegalArgumentException) {
                traversalBlocked = true
            }
            assertTrue("Path traversal must be rejected", traversalBlocked)

            // Cross-mount recursive copy and delete
            val rootB = tempFolder.newFolder("mount_b")
            val fsB = LocalDirectFileSystem("m_b", "Mount B", rootB)
            val copiedDir = fsB.copyMoveStream(
                sourceFs = fs,
                sourcePath = subDir.path,
                targetParentPath = fsB.rootPath,
                move = false
            )
            assertTrue(copiedDir.isDirectory)
            val copiedChildren = fsB.listDirectory(copiedDir.path, includeHidden = true)
            assertEquals(listOf("track01.flac"), copiedChildren.map { it.name })

            assertTrue(fsB.delete(copiedDir.path, recursive = true))
            assertNull(fsB.stat(copiedDir.path))
            assertNotNull(fs.getStorageQuota())

            // Rejects copying a directory into itself / descendant
            var selfCopyRejected = false
            try {
                fs.copyMoveStream(
                    sourceFs = fs,
                    sourcePath = subDir.path,
                    targetParentPath = subDir.path,
                    move = false
                )
            } catch (_: java.io.IOException) {
                selfCopyRejected = true
            }
            assertTrue("Copying directory into itself must be rejected", selfCopyRejected)
        }

    @Test
    fun `transfer queue supports Overwrite, Skip, and same-folder copy duplication`() = runBlocking {
        val dirA = tempFolder.newFolder("tx_src")
        val dirB = tempFolder.newFolder("tx_dst")
        val fsA = LocalDirectFileSystem("src", "Src", dirA)
        val fsB = LocalDirectFileSystem("dst", "Dst", dirB)

        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount("src", "Src", "Src", ExplorerProviderType.LOCAL_DIRECT, fsA.rootPath) to fsA,
                ExplorerMount("dst", "Dst", "Dst", ExplorerProviderType.LOCAL_DIRECT, fsB.rootPath) to fsB
            )
        )

        File(dirA, "alpha.txt").writeText("fresh-alpha")
        File(dirA, "beta.txt").writeText("fresh-beta")
        File(dirB, "alpha.txt").writeText("old-alpha")
        File(dirB, "beta.txt").writeText("old-beta")

        val queue = ExplorerTransferQueueManager(mountRegistry = registry)
        val srcNodes = fsA.listDirectory(fsA.rootPath, includeHidden = true).sortedBy { it.name }

        // 1. Overwrite alpha, Skip beta
        queue.enqueueTransfer(
            items = srcNodes,
            targetMountId = "dst",
            targetDirPath = fsB.rootPath,
            isMove = false
        )
        while (queue.pendingConflict.value == null) delay(10L)
        queue.resolveConflict(ExplorerConflictAction.OVERWRITE, applyToAll = false)
        while (queue.pendingConflict.value == null) delay(10L)
        queue.resolveConflict(ExplorerConflictAction.SKIP, applyToAll = false)
        queue.awaitIdleForTest()

        assertEquals("fresh-alpha", File(dirB, "alpha.txt").readText())
        assertEquals("old-beta", File(dirB, "beta.txt").readText())

        // 2. Copying alpha.txt into the same folder creates "alpha (Copy).txt" without truncating original
        val alphaNode = fsA.stat(ExplorerPathUtils.joinPath(fsA.rootPath, "alpha.txt"))!!
        queue.enqueueTransfer(
            items = listOf(alphaNode),
            targetMountId = "src",
            targetDirPath = fsA.rootPath,
            isMove = false
        )
        queue.awaitIdleForTest()
        assertEquals("fresh-alpha", File(dirA, "alpha.txt").readText())
        assertEquals("fresh-alpha", File(dirA, "alpha (Copy).txt").readText())
    }

    @Test
    fun `transfer queue handles conflicts with Keep Both, Overwrite, and Apply to All`() =
        runBlocking {
            val dirA = tempFolder.newFolder("pane_left")
            val dirB = tempFolder.newFolder("pane_right")
            val fsA = LocalDirectFileSystem("left", "Left", dirA)
            val fsB = LocalDirectFileSystem("right", "Right", dirB)

            val registry = MountRegistry.forTesting(
                listOf(
                    ExplorerMount("left", "Left", "Left", ExplorerProviderType.LOCAL_DIRECT, fsA.rootPath) to fsA,
                    ExplorerMount("right", "Right", "Right", ExplorerProviderType.LOCAL_DIRECT, fsB.rootPath) to fsB
                )
            )

            File(dirA, "doc.txt").writeText("new-a")
            File(dirA, "img.png").writeText("new-img")
            File(dirB, "doc.txt").writeText("old-b")
            File(dirB, "img.png").writeText("old-img")

            val queue = ExplorerTransferQueueManager(mountRegistry = registry)
            val srcNodes = fsA.listDirectory(fsA.rootPath, includeHidden = true)
            assertEquals(2, srcNodes.size)

            // Enqueue move with KEEP_BOTH + applyToAll
            queue.enqueueTransfer(
                items = srcNodes,
                targetMountId = "right",
                targetDirPath = fsB.rootPath,
                isMove = true
            )

            while (queue.pendingConflict.value == null) {
                delay(10L)
            }
            queue.resolveConflict(ExplorerConflictAction.KEEP_BOTH, applyToAll = true)
            queue.awaitIdleForTest()

            val rightFiles = fsB.listDirectory(fsB.rootPath, includeHidden = true).map { it.name }.sorted()
            assertEquals(listOf("doc (1).txt", "doc.txt", "img (1).png", "img.png"), rightFiles)
            assertEquals("old-b", File(dirB, "doc.txt").readText())
            assertEquals("new-a", File(dirB, "doc (1).txt").readText())
            assertFalse("Moved source files must be removed", File(dirA, "doc.txt").exists())
            assertFalse("Moved source files must be removed", File(dirA, "img.png").exists())
        }

    @Test
    fun `batch rename date fixer previews and renames explorer nodes cleanly`() = runBlocking {
        val dir = tempFolder.newFolder("batch_rename")
        val fs = LocalDirectFileSystem("local", "Local", dir)
        File(dir, "rawA.jpg").writeText("aaa")
        File(dir, "rawB.jpg").writeText("bbb")

        val nodes = fs.listDirectory(fs.rootPath, includeHidden = true).sortedBy { it.name }
        val fixer = BatchRenameDateFixer(
            context = android.app.Application(),
            storage = ScopedMediaStorage(android.app.Application())
        )
        val previews = fixer.buildExplorerRenamePreviews(
            nodes = nodes,
            spec = BatchRenameSpec(pattern = "trip_{index}", startIndex = 1, zeroPadDigits = 2),
            folderName = "Vacation"
        )
        assertEquals(listOf("trip_01.jpg", "trip_02.jpg"), previews.map { it.newName })

        val result = fixer.applyExplorerBatchRename(fs, previews)
        assertEquals(2, result.succeededCount)
        assertTrue(result.failures.isEmpty())
        val finalNames = fs.listDirectory(fs.rootPath, includeHidden = true).map { it.name }.sorted()
        assertEquals(listOf("trip_01.jpg", "trip_02.jpg"), finalNames)
    }
}
