package com.danielsapps.suite1337.core.remote.smb

import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbMoveOverwriteAndDirectoryMergeTest {

    @Test
    fun `moving directory onto non-empty directory performs iterative merge-move and rmdir without overwrite rename`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf(
                "Source\\Instagram Descriptions",
                "Source\\Instagram Descriptions\\2025",
                "Source\\Instagram Descriptions\\BrandNew",
                "Dest\\Instagram Descriptions",
                "Dest\\Instagram Descriptions\\2025"
            ),
            files = mutableMapOf(
                "Source\\Instagram Descriptions\\readme.txt" to "new-readme",
                "Source\\Instagram Descriptions\\only-src.txt" to "only-src",
                "Source\\Instagram Descriptions\\2025\\post1.txt" to "new-post1",
                "Source\\Instagram Descriptions\\BrandNew\\clip.txt" to "brand-new",
                "Dest\\Instagram Descriptions\\readme.txt" to "old-readme",
                "Dest\\Instagram Descriptions\\only-dst.txt" to "old-dst",
                "Dest\\Instagram Descriptions\\2025\\post1.txt" to "old-post1"
            ),
            failDirOverwriteRename = true
        )

        val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Source\\Instagram Descriptions",
            dstBackslashPath = "Dest\\Instagram Descriptions",
            overwrite = true,
            knownIsDirectory = true,
            conflictPolicy = SmbServerMergeAndOverwriteOps.MergeConflictPolicy.OVERWRITE,
            sharingRetryBackoffMs = 0L
        )

        assertTrue(outcome.movedIsDirectory)
        assertTrue(outcome.mergedDirectory)
        assertEquals(0, outcome.skippedEntriesCount)
        assertTrue("Must never call directory rename with replaceIfExists=true", adapter.dirReplaceIfExistsCalls.isEmpty())
        assertEquals("new-readme", adapter.files["Dest\\Instagram Descriptions\\readme.txt"])
        assertEquals("only-src", adapter.files["Dest\\Instagram Descriptions\\only-src.txt"])
        assertEquals("old-dst", adapter.files["Dest\\Instagram Descriptions\\only-dst.txt"])
        assertEquals("new-post1", adapter.files["Dest\\Instagram Descriptions\\2025\\post1.txt"])
        assertEquals("brand-new", adapter.files["Dest\\Instagram Descriptions\\BrandNew\\clip.txt"])
        assertFalse("Emptied source subfolder must be removed", adapter.folderExists("Source\\Instagram Descriptions\\2025"))
        assertFalse("Emptied source root must be removed", adapter.folderExists("Source\\Instagram Descriptions"))
    }

    @Test
    fun `directory merge with SKIP policy preserves skipped files and source parent directory`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf("Src\\Folder", "Dst\\Folder"),
            files = mutableMapOf(
                "Src\\Folder\\dup.txt" to "src-dup",
                "Src\\Folder\\unique.txt" to "src-unique",
                "Dst\\Folder\\dup.txt" to "dst-dup"
            )
        )
        val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\Folder",
            dstBackslashPath = "Dst\\Folder",
            overwrite = true,
            knownIsDirectory = true,
            conflictPolicy = SmbServerMergeAndOverwriteOps.MergeConflictPolicy.SKIP,
            sharingRetryBackoffMs = 0L
        )
        assertEquals(1, outcome.skippedEntriesCount)
        assertEquals("dst-dup", adapter.files["Dst\\Folder\\dup.txt"])
        assertEquals("src-unique", adapter.files["Dst\\Folder\\unique.txt"])
        assertEquals("src-dup", adapter.files["Src\\Folder\\dup.txt"])
        assertTrue("Non-empty source parent must stay intact", adapter.folderExists("Src\\Folder"))
    }

    @Test
    fun `file overwrite clears read-only and swaps via ovw backup on STATUS_DIRECTORY_NOT_EMPTY or ACCESS_DENIED`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf("Src", "Dst"),
            files = mutableMapOf("Src\\photo.jpg" to "new-bytes", "Dst\\photo.jpg" to "old-bytes"),
            readOnlyPaths = mutableSetOf("Dst\\photo.jpg"),
            failFileReplaceWith = SMBApiException(
                NtStatus.STATUS_DIRECTORY_NOT_EMPTY.value,
                SMB2MessageCommandCode.SMB2_SET_INFO,
                null
            )
        )
        val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\photo.jpg",
            dstBackslashPath = "Dst\\photo.jpg",
            overwrite = true,
            knownIsDirectory = false,
            sharingRetryBackoffMs = 0L
        )
        assertFalse(outcome.movedIsDirectory)
        assertTrue("Read-only attribute should be cleared on target", "Dst\\photo.jpg" in adapter.clearedReadOnlyCalls)
        assertEquals("new-bytes", adapter.files["Dst\\photo.jpg"])
        assertFalse(adapter.fileExists("Src\\photo.jpg"))
        assertTrue("Backup .1337ovw file must be cleaned up", adapter.files.keys.none { it.contains(".1337ovw_") })
    }

    @Test
    fun `file overwrite restores ovw backup if moving source into destination fails mid-swap`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf("Src", "Dst"),
            files = mutableMapOf("Src\\doc.pdf" to "incoming", "Dst\\doc.pdf" to "existing-good"),
            failFileReplaceWith = SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2MessageCommandCode.SMB2_SET_INFO,
                null
            ),
            failRenameFromSourceTo = "Dst\\doc.pdf",
            failCopyFallback = true
        )
        val err = try {
            SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
                adapter = adapter,
                srcBackslashPath = "Src\\doc.pdf",
                dstBackslashPath = "Dst\\doc.pdf",
                overwrite = true,
                knownIsDirectory = false,
                sharingRetryBackoffMs = 0L
            )
            null
        } catch (t: Throwable) {
            t
        }
        assertNotNull(err)
        assertEquals("existing-good", adapter.files["Dst\\doc.pdf"])
        assertEquals("incoming", adapter.files["Src\\doc.pdf"])
        assertTrue("Backup must be restored leaving no orphan .1337ovw file", adapter.files.keys.none { it.contains(".1337ovw_") })
    }

    @Test
    fun `file overwrite falls back to copyOrStreamOverwriteFile and removes source when backup staging is rejected`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf("Src", "Dst"),
            files = mutableMapOf("Src\\clip.mp4" to "new-video", "Dst\\clip.mp4" to "old-video"),
            failFileReplaceWith = SMBApiException(
                NtStatus.STATUS_ACCESS_DENIED.value,
                SMB2MessageCommandCode.SMB2_SET_INFO,
                null
            ),
            failBackupStageRename = true
        )
        val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\clip.mp4",
            dstBackslashPath = "Dst\\clip.mp4",
            overwrite = true,
            knownIsDirectory = false,
            sharingRetryBackoffMs = 0L
        )
        assertFalse(outcome.movedIsDirectory)
        assertEquals(1, adapter.copyFallbackCalls)
        assertEquals("new-video", adapter.files["Dst\\clip.mp4"])
        assertFalse(adapter.fileExists("Src\\clip.mp4"))
    }

    @Test
    fun `file move passed destination parent directory appends filename and exact-case self-move is a no-op`() {
        val adapter = InMemorySmbAdapter(
            dirs = mutableSetOf("Src", "Dst\\Sub"),
            files = mutableMapOf("Src\\movie.mkv" to "data")
        )
        val resolved = SmbServerMergeAndOverwriteOps.resolveTargetChildBackslashPath(
            adapter = adapter,
            srcRelPath = "Src\\movie.mkv",
            candidateDstRelPath = "Dst\\Sub",
            targetUriIsFullCandidate = true,
            srcIsDirectory = false
        )
        assertEquals("Dst\\Sub\\movie.mkv", resolved)

        val selfOutcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\movie.mkv",
            dstBackslashPath = "Src\\movie.mkv",
            overwrite = true,
            knownIsDirectory = false,
            sharingRetryBackoffMs = 0L
        )
        assertTrue(selfOutcome.exactSelfNoOp)
        assertEquals(0, adapter.renameCallCount)

        // Case-only rename img.jpg -> IMG.jpg executes cleanly via intermediate hop
        adapter.files["Src\\img.jpg"] = "jpg-bytes"
        val caseOutcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\img.jpg",
            dstBackslashPath = "Src\\IMG.jpg",
            overwrite = false,
            knownIsDirectory = false,
            sharingRetryBackoffMs = 0L
        )
        assertFalse(caseOutcome.exactSelfNoOp)
        assertEquals("jpg-bytes", adapter.files["Src\\IMG.jpg"])
        assertFalse(adapter.files.containsKey("Src\\img.jpg"))
        assertTrue(adapter.renameCallCount >= 1)
    }

    private class InMemorySmbAdapter(
        val dirs: MutableSet<String> = mutableSetOf(),
        val files: MutableMap<String, String> = mutableMapOf(),
        private val readOnlyPaths: MutableSet<String> = mutableSetOf(),
        private val failDirOverwriteRename: Boolean = false,
        private val failFileReplaceWith: SMBApiException? = null,
        private val failRenameFromSourceTo: String? = null,
        private val failBackupStageRename: Boolean = false,
        private val failCopyFallback: Boolean = false
    ) : SmbServerCopyMoveOps.SmbDiskShareRenameAdapter {
        val dirReplaceIfExistsCalls = mutableListOf<Pair<String, String>>()
        val clearedReadOnlyCalls = mutableListOf<String>()
        var copyFallbackCalls = 0
        var renameCallCount = 0

        override fun folderExists(path: String): Boolean = norm(path) in dirs
        override fun fileExists(path: String): Boolean = norm(path) in files
        override fun mkdir(path: String) { dirs += norm(path) }
        override fun rm(path: String) { files.remove(norm(path)) }
        override fun rmdir(path: String, recursive: Boolean) {
            val n = norm(path)
            if (!recursive) {
                val hasChild = files.keys.any { it.startsWith("$n\\") } || dirs.any { it.startsWith("$n\\") }
                if (hasChild) {
                    throw SMBApiException(NtStatus.STATUS_DIRECTORY_NOT_EMPTY.value, SMB2MessageCommandCode.SMB2_CLOSE, null)
                }
            }
            dirs.remove(n)
        }

        override fun queryIsDirectoryOrNull(path: String): Boolean? = when {
            folderExists(path) -> true
            fileExists(path) -> false
            else -> null
        }

        override fun queryFileSizeOrZero(path: String): Long = files[norm(path)]?.length?.toLong() ?: 0L

        override fun clearReadOnlyAttributeIfSet(path: String): Boolean {
            val n = norm(path)
            clearedReadOnlyCalls += n
            return readOnlyPaths.remove(n)
        }

        override fun listDirectoryChildren(dirBackslashPath: String): List<SmbServerMergeAndOverwriteOps.SmbDirChildEntry> {
            val prefix = norm(dirBackslashPath) + "\\"
            val childMap = LinkedHashMap<String, SmbServerMergeAndOverwriteOps.SmbDirChildEntry>()
            dirs.forEach { d ->
                if (d.startsWith(prefix)) {
                    val name = d.removePrefix(prefix).substringBefore('\\')
                    if (name.isNotEmpty()) childMap[name] = SmbServerMergeAndOverwriteOps.SmbDirChildEntry(name, isDirectory = true)
                }
            }
            files.forEach { (f, content) ->
                if (f.startsWith(prefix)) {
                    val rest = f.removePrefix(prefix)
                    if ('\\' !in rest) {
                        childMap[rest] = SmbServerMergeAndOverwriteOps.SmbDirChildEntry(rest, isDirectory = false, sizeBytes = content.length.toLong())
                    }
                }
            }
            return childMap.values.toList()
        }

        override fun copyOrStreamOverwriteFile(srcPath: String, dstPath: String): Long {
            if (failCopyFallback) throw SMBApiException(NtStatus.STATUS_ACCESS_DENIED.value, SMB2MessageCommandCode.SMB2_WRITE, null)
            copyFallbackCalls++
            val data = files[norm(srcPath)] ?: error("Missing $srcPath")
            files[norm(dstPath)] = data
            return data.length.toLong()
        }

        override fun openDirectoryForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle = handleFor(norm(path), isDir = true)
        override fun openFileForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle = handleFor(norm(path), isDir = false)

        private fun handleFor(src: String, isDir: Boolean) = object : SmbServerCopyMoveOps.SmbRenameHandle {
            override fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean) {
                renameCallCount++
                val dst = norm(newShareRelativeBackslashPath)
                if (isDir) {
                    if (replaceIfExists) {
                        dirReplaceIfExistsCalls += src to dst
                        if (failDirOverwriteRename || folderExists(dst)) {
                            throw SMBApiException(NtStatus.STATUS_DIRECTORY_NOT_EMPTY.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                        }
                    }
                    if (!replaceIfExists && (folderExists(dst) || fileExists(dst))) {
                        throw SMBApiException(NtStatus.STATUS_OBJECT_NAME_COLLISION.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    }
                    val movedDirs = dirs.filter { it == src || it.startsWith("$src\\") }
                    movedDirs.forEach { d -> dirs.remove(d); dirs += dst + d.removePrefix(src) }
                    val movedFiles = files.entries.filter { it.key.startsWith("$src\\") }.map { it.key to it.value }
                    movedFiles.forEach { (k, v) -> files.remove(k); files[dst + k.removePrefix(src)] = v }
                } else {
                    if (failBackupStageRename && dst.contains(".1337ovw_")) {
                        throw SMBApiException(NtStatus.STATUS_ACCESS_DENIED.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    }
                    if (replaceIfExists && failFileReplaceWith != null && fileExists(dst)) {
                        throw failFileReplaceWith
                    }
                    if (!replaceIfExists && failRenameFromSourceTo != null && dst == norm(failRenameFromSourceTo) && !src.contains(".1337ovw_")) {
                        throw SMBApiException(NtStatus.STATUS_SHARING_VIOLATION.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    }
                    if (!replaceIfExists && fileExists(dst)) {
                        throw SMBApiException(NtStatus.STATUS_OBJECT_NAME_COLLISION.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    }
                    val data = files.remove(src) ?: throw SMBApiException(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    files[dst] = data
                }
            }
            override fun close() = Unit
        }

        private fun norm(path: String): String = SmbServerCopyMoveOps.formatDiskShareBackslashPath(path)
    }
}
