package com.danielsapps.suite1337.core.remote.smb

import android.app.Notification
import com.danielsapps.suite1337.core.explorer.ExplorerTransferQueueManager
import com.danielsapps.suite1337.core.explorer.ExplorerTransferStageEvent
import com.danielsapps.suite1337.core.explorer.ExplorerTransferStageFormatter
import com.danielsapps.suite1337.core.explorer.ExplorerTransferSummary
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.ExplorerRandomAccess
import com.danielsapps.suite1337.core.explorer.fs.ExplorerStorageQuota
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferProgressCallback
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferResult
import com.danielsapps.suite1337.core.explorer.fs.ServerTransferStats
import com.danielsapps.suite1337.core.remote.transfer.LiveTransferTelemetry
import com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
import com.danielsapps.suite1337.core.remote.transfer.TransferNotificationSink
import com.danielsapps.suite1337.core.remote.transfer.TransferProgressNotificationController
import com.danielsapps.suite1337.core.remote.transfer.TransferStage
import com.danielsapps.suite1337.core.remote.transfer.UnifiedTransferRegistry
import com.danielsapps.suite1337.data.local.InMemoryResumableTransferDao
import com.danielsapps.suite1337.data.local.ResumableTransferState
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2MessageCommandCode
import com.hierynomus.mssmb2.SMBApiException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerMoveTelemetryAndStatsTest {

    @Test
    fun `moving 3 SMB files via moveOnServerWithStats reports exact 3 files and 15 MiB across queue ledger and notifications`() = runBlocking {
        val sizes = mapOf(
            "a.bin" to 2L * 1024L * 1024L,
            "b.bin" to 5L * 1024L * 1024L,
            "c.bin" to 8L * 1024L * 1024L
        )
        val expectedTotal = 15L * 1024L * 1024L
        val fs = TelemetrySmbFakeFs(mountId = "smb_primary", fileSizes = sizes)
        val registry = MountRegistry.forTesting(
            listOf(
                ExplorerMount(
                    mountId = fs.mountId,
                    displayName = "KESTREL04",
                    subtitle = "192.168.47.182",
                    providerType = ExplorerProviderType.SMB,
                    rootPath = "/"
                ) to fs
            )
        )
        val dao = InMemoryResumableTransferDao()
        val ledger = ResumableTransferLedger(dao)
        val notifications = RecordingNotificationSink()
        val notifController = TransferProgressNotificationController(
            context = null,
            notificationSink = notifications,
            throttleIntervalMs = 0L,
            fgsPromotionDelayMs = -1L
        )
        val unifiedRegistry = UnifiedTransferRegistry(
            ledger = ledger,
            notificationController = notifController,
            ownsScope = true
        )
        var capturedSummary: ExplorerTransferSummary? = null
        val queue = ExplorerTransferQueueManager(
            mountRegistry = registry,
            context = null,
            onTransferCompleted = { _, summary -> capturedSummary = summary },
            notificationController = notifController,
            unifiedTransferRegistry = unifiedRegistry
        )
        val stageEvents = Collections.synchronizedList(mutableListOf<ExplorerTransferStageEvent>())
        val collectScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        collectScope.launch { queue.stageEvents.collect { stageEvents += it } }
        try {
            val nodes = sizes.entries.map { (name, sz) ->
                ExplorerNode(
                    mountId = fs.mountId,
                    providerType = ExplorerProviderType.SMB,
                    path = "/Private/Src/$name",
                    name = name,
                    kind = ExplorerNodeKind.FILE,
                    sizeBytes = sz,
                    lastModifiedMs = 1_000L,
                    mimeType = "application/octet-stream",
                    extension = "bin",
                    uriString = "smb://KESTREL04/Private/Src/$name",
                    isHidden = false
                )
            }
            queue.enqueueTransfer(nodes, fs.mountId, "/Private/Dst", isMove = true)
            queue.awaitIdleForTest()

            val summary = capturedSummary
            assertNotNull(summary)
            assertEquals(3, summary!!.succeededCount)
            assertEquals(3, summary.filesProcessed)
            assertEquals(0, summary.foldersProcessed)
            assertEquals(expectedTotal, summary.logicalBytesProcessed)
            assertFalse(summary.countTruncatedByBudget)

            val doneEvent = stageEvents.lastOrNull { it.stage == TransferStage.COMPLETED }
            assertNotNull(doneEvent)
            assertFalse("Summary must never say 0 B: ${doneEvent!!.detailText}", doneEvent.detailText.contains("0 B"))
            assertFalse("Summary must never say 0 files: ${doneEvent.detailText}", doneEvent.detailText.contains("0 files"))
            assertTrue("Expected '3 files' in '${doneEvent.detailText}'", doneEvent.detailText.contains("3 files"))
            assertTrue("Expected '15.0 MB' in '${doneEvent.detailText}'", doneEvent.detailText.contains("15.0 MB"))

            val summaryNotif = notifications.summaries.lastOrNull()
            assertNotNull(summaryNotif)
            assertTrue("Expected '3 files' in notification '${summaryNotif!!.second}'", summaryNotif.second.contains("3 files"))
            assertTrue("Expected '15.0 MB' in notification '${summaryNotif.second}'", summaryNotif.second.contains("15.0 MB"))

            val rows = dao.getAllSnapshot()
            assertEquals(3, rows.size)
            rows.forEach { row ->
                assertEquals(ResumableTransferState.COMPLETED, row.stateEnum)
                val expected = sizes[row.destDisplayName]!!
                assertEquals(expected, row.confirmedBytes)
                assertEquals(expected, row.totalBytes)
                assertEquals(100.0, row.progressPercentTenths, 0.01)
            }
        } finally {
            collectScope.cancel()
            unifiedRegistry.close()
        }
    }

    @Test
    fun `iterative directory merge-move sums FileIdBothDirectoryInformation sizes across 4 child files and emits progress`() {
        val adapter = SizedInMemorySmbAdapter(
            dirs = mutableSetOf("Src\\Album", "Src\\Album\\Sub", "Dst\\Album", "Dst\\Album\\Sub"),
            fileSizes = linkedMapOf(
                "Src\\Album\\one.jpg" to 1_024L,
                "Src\\Album\\two.jpg" to 4_096L,
                "Src\\Album\\Sub\\three.jpg" to 8_192L,
                "Src\\Album\\Sub\\four.jpg" to 16_384L,
                "Dst\\Album\\two.jpg" to 99L,
                "Dst\\Album\\Sub\\four.jpg" to 12L
            )
        )
        val progressCallbacks = mutableListOf<Triple<Int, Int, Long>>()
        val outcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapter,
            srcBackslashPath = "Src\\Album",
            dstBackslashPath = "Dst\\Album",
            overwrite = true,
            knownIsDirectory = true,
            conflictPolicy = SmbServerMergeAndOverwriteOps.MergeConflictPolicy.OVERWRITE,
            sharingRetryBackoffMs = 0L,
            clockMs = { 100L },
            onProgress = { filesDone, foldersDone, bytesDone, _ ->
                progressCallbacks += Triple(filesDone, foldersDone, bytesDone)
            }
        )
        assertTrue(outcome.mergedDirectory)
        assertEquals(4, outcome.filesProcessed)
        assertEquals(1, outcome.foldersProcessed)
        assertEquals(29_696L, outcome.logicalBytesProcessed)
        assertFalse(outcome.countTruncatedByBudget)
        assertTrue(progressCallbacks.isNotEmpty())
        assertEquals(Triple(4, 1, 29_696L), progressCallbacks.last())
        assertEquals(1_024L, adapter.fileSizes["Dst\\Album\\one.jpg"])
        assertEquals(4_096L, adapter.fileSizes["Dst\\Album\\two.jpg"])
        assertEquals(8_192L, adapter.fileSizes["Dst\\Album\\Sub\\three.jpg"])
        assertEquals(16_384L, adapter.fileSizes["Dst\\Album\\Sub\\four.jpg"])
    }

    @Test
    fun `atomic whole-folder move formats exact counts within budget and clean folder summary when budget expires`() {
        val adapterFast = SizedInMemorySmbAdapter(
            dirs = mutableSetOf("Src\\Photos"),
            fileSizes = linkedMapOf(
                "Src\\Photos\\p1.jpg" to 2_000_000L,
                "Src\\Photos\\p2.jpg" to 3_000_000L
            )
        )
        val fastOutcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapterFast,
            srcBackslashPath = "Src\\Photos",
            dstBackslashPath = "Dst\\Photos",
            overwrite = false,
            knownIsDirectory = true,
            countBudgetMs = 400L,
            clockMs = { 100L }
        )
        assertEquals(2, fastOutcome.filesProcessed)
        assertEquals(1, fastOutcome.foldersProcessed)
        assertEquals(5_000_000L, fastOutcome.logicalBytesProcessed)
        assertFalse(fastOutcome.countTruncatedByBudget)
        val fastText = ExplorerTransferStageFormatter.formatCompletionSummary(
            context = null,
            isMove = true,
            filesProcessed = fastOutcome.filesProcessed,
            foldersProcessed = fastOutcome.foldersProcessed,
            logicalBytesProcessed = fastOutcome.logicalBytesProcessed,
            countTruncatedByBudget = fastOutcome.countTruncatedByBudget,
            fallbackItemCount = 1
        )
        assertTrue("Expected 'Moved 2 files', got '$fastText'", fastText.contains("Moved 2 files"))
        assertFalse(fastText.contains("0 B"))

        // Exceeding 400 ms budget stops counting and emits a clean folder-based label (never 0 B / 0 files).
        val fakeClock = AtomicLong(0L)
        val adapterSlow = SizedInMemorySmbAdapter(
            dirs = mutableSetOf("Src\\Huge"),
            fileSizes = (1..100).associateTo(LinkedHashMap()) { "Src\\Huge\\f$it.bin" to 1_048_576L },
            onList = { fakeClock.addAndGet(500L) }
        )
        val slowOutcome = SmbServerMergeAndOverwriteOps.executeMoveOrMerge(
            adapter = adapterSlow,
            srcBackslashPath = "Src\\Huge",
            dstBackslashPath = "Dst\\Huge",
            overwrite = false,
            knownIsDirectory = true,
            countBudgetMs = 400L,
            clockMs = { fakeClock.get() }
        )
        assertTrue(slowOutcome.countTruncatedByBudget)
        assertEquals(1, slowOutcome.foldersProcessed)
        val slowText = ExplorerTransferStageFormatter.formatCompletionSummary(
            context = null,
            isMove = true,
            filesProcessed = slowOutcome.filesProcessed,
            foldersProcessed = slowOutcome.foldersProcessed,
            logicalBytesProcessed = slowOutcome.logicalBytesProcessed,
            countTruncatedByBudget = slowOutcome.countTruncatedByBudget,
            fallbackItemCount = 1
        )
        assertTrue("Expected folder summary, got '$slowText'", slowText.contains("1 folder"))
        assertFalse("Must never say '0 files moved': '$slowText'", slowText.contains("0 files"))
        assertFalse("Must never say '0 B': '$slowText'", slowText.contains("0 B"))

        val uncountedText = ExplorerTransferStageFormatter.formatCompletionSummary(
            context = null, isMove = true, filesProcessed = 0, foldersProcessed = 1,
            logicalBytesProcessed = 0L, countTruncatedByBudget = false, fallbackItemCount = 1
        )
        assertEquals("Moved 1 folder on server", uncountedText)
    }

    private class RecordingNotificationSink : TransferNotificationSink {
        val summaries = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        override fun notifyProgress(tag: String?, notificationId: Int, sessionId: String, snapshot: LiveTransferTelemetry, notification: Notification?) = Unit
        override fun notifySummary(tag: String?, notificationId: Int, sessionId: String, title: String, body: String, isError: Boolean, notification: Notification?) {
            summaries += title to body
        }
        override fun cancel(tag: String?, notificationId: Int) = Unit
    }

    private class TelemetrySmbFakeFs(
        override val mountId: String,
        private val fileSizes: Map<String, Long>
    ) : ExplorerFileSystem {
        override val displayName: String = "KESTREL04"
        override val providerType: ExplorerProviderType = ExplorerProviderType.SMB
        override val rootPath: String = "/"

        override suspend fun listDirectory(path: String, includeHidden: Boolean): List<ExplorerNode> = emptyList()
        override suspend fun stat(path: String): ExplorerNode? = null

        override suspend fun moveOnServerWithStats(
            sourceFs: ExplorerFileSystem,
            sourcePath: String,
            targetParentPath: String,
            targetName: String?,
            overwrite: Boolean,
            sourceIsDirectory: Boolean?,
            sourceSizeBytesHint: Long,
            onProgress: ServerTransferProgressCallback?
        ): ServerTransferResult {
            val name = targetName ?: sourcePath.substringAfterLast('/')
            val sz = fileSizes[name] ?: sourceSizeBytesHint
            onProgress?.invoke(1, 0, sz, name)
            val node = ExplorerNode(
                mountId = mountId, providerType = providerType,
                path = "$targetParentPath/$name", name = name,
                kind = ExplorerNodeKind.FILE, sizeBytes = sz,
                lastModifiedMs = 2_000L, mimeType = "application/octet-stream",
                extension = "bin", uriString = "smb://KESTREL04$targetParentPath/$name",
                isHidden = false
            )
            return ServerTransferResult(node, ServerTransferStats(true, 1, 0, sz))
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

    private class SizedInMemorySmbAdapter(
        val dirs: MutableSet<String> = mutableSetOf(),
        val fileSizes: MutableMap<String, Long> = linkedMapOf(),
        private val onList: () -> Unit = {}
    ) : SmbServerCopyMoveOps.SmbDiskShareRenameAdapter {
        override fun folderExists(path: String): Boolean = norm(path) in dirs
        override fun fileExists(path: String): Boolean = norm(path) in fileSizes
        override fun mkdir(path: String) { dirs += norm(path) }
        override fun rm(path: String) { fileSizes.remove(norm(path)) }
        override fun rmdir(path: String, recursive: Boolean) { dirs.remove(norm(path)) }
        override fun queryIsDirectoryOrNull(path: String): Boolean? = when {
            folderExists(path) -> true
            fileExists(path) -> false
            else -> null
        }
        override fun queryFileSizeOrZero(path: String): Long = fileSizes[norm(path)] ?: 0L

        override fun listDirectoryChildren(dirBackslashPath: String): List<SmbServerMergeAndOverwriteOps.SmbDirChildEntry> {
            onList()
            val prefix = norm(dirBackslashPath) + "\\"
            val childMap = LinkedHashMap<String, SmbServerMergeAndOverwriteOps.SmbDirChildEntry>()
            dirs.forEach { d ->
                if (d.startsWith(prefix)) {
                    val name = d.removePrefix(prefix).substringBefore('\\')
                    if (name.isNotEmpty()) childMap[name] = SmbServerMergeAndOverwriteOps.SmbDirChildEntry(name, isDirectory = true)
                }
            }
            fileSizes.forEach { (f, sz) ->
                if (f.startsWith(prefix)) {
                    val rest = f.removePrefix(prefix)
                    if ('\\' !in rest) childMap[rest] = SmbServerMergeAndOverwriteOps.SmbDirChildEntry(rest, isDirectory = false, sizeBytes = sz)
                }
            }
            return childMap.values.toList()
        }

        override fun openDirectoryForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle = handleFor(norm(path), isDir = true)
        override fun openFileForRename(path: String): SmbServerCopyMoveOps.SmbRenameHandle = handleFor(norm(path), isDir = false)

        private fun handleFor(src: String, isDir: Boolean) = object : SmbServerCopyMoveOps.SmbRenameHandle {
            override fun rename(newShareRelativeBackslashPath: String, replaceIfExists: Boolean) {
                val dst = norm(newShareRelativeBackslashPath)
                if (isDir) {
                    val movedDirs = dirs.filter { it == src || it.startsWith("$src\\") }
                    movedDirs.forEach { d -> dirs.remove(d); dirs += dst + d.removePrefix(src) }
                    val movedFiles = fileSizes.entries.filter { it.key.startsWith("$src\\") }.map { it.key to it.value }
                    movedFiles.forEach { (k, v) -> fileSizes.remove(k); fileSizes[dst + k.removePrefix(src)] = v }
                } else {
                    val sz = fileSizes.remove(src)
                        ?: throw SMBApiException(NtStatus.STATUS_OBJECT_NAME_NOT_FOUND.value, SMB2MessageCommandCode.SMB2_SET_INFO, null)
                    fileSizes[dst] = sz
                }
            }
            override fun close() = Unit
        }

        private fun norm(path: String): String = SmbServerCopyMoveOps.formatDiskShareBackslashPath(path)
    }
}
