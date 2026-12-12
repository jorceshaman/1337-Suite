package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.testing.StressSupport
import com.danielsapps.suite1337.testing.baseSyncProfile
import com.danielsapps.suite1337.testing.createSyncHarness
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.InputStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-thread ledger-integrity checks for [FolderSyncEngine]: independent engines on 16 threads,
 * cancellation mid-run, and mutex recovery after a failing endpoint factory.
 */
class FolderSyncEngineConcurrencyTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `sixteen engines syncing in parallel each keep an exact ledger and are idempotent on re-run`() {
        val filesPerHarness = 40
        val failures = ConcurrentLinkedQueue<String>()

        StressSupport.runOnThreads { worker ->
            val h = createSyncHarness(tempFolder.newFolder("w$worker"))
            repeat(filesPerHarness) { i ->
                h.writeLocal("dir${i % 5}/file_$i.txt", "payload-$worker-$i")
            }
            val profile = h.baseSyncProfile(FolderSyncMode.TWO_WAY)
            runBlocking {
                h.dao.upsertProfile(profile.toEntity())
                val first = h.engine.executeSync(profile, forceCellularOverride = true)
                if (first.status != FolderSyncRunStatus.SUCCEEDED) failures += "w$worker run1 ${first.status}: ${first.summaryMessage}"
                if (first.uploadedCount != filesPerHarness) failures += "w$worker uploaded ${first.uploadedCount}"
                val ledger = h.dao.getLedgerForProfile(profile.profileId)
                if (ledger.size != filesPerHarness) failures += "w$worker ledger ${ledger.size}"
                if (ledger.map { it.relativePath }.toSet().size != ledger.size) failures += "w$worker duplicate ledger rows"
                repeat(filesPerHarness) { i ->
                    val remote = h.remoteFile("dir${i % 5}/file_$i.txt")
                    if (!remote.exists() || remote.readText() != "payload-$worker-$i") failures += "w$worker remote mismatch $i"
                }
                val second = h.engine.executeSync(profile, forceCellularOverride = true)
                if (second.uploadedCount != 0 || second.downloadedCount != 0 || second.deletedRemoteCount != 0) {
                    failures += "w$worker second run not idempotent: up=${second.uploadedCount} down=${second.downloadedCount}"
                }
            }
        }
        assertTrue(failures.toList().toString(), failures.isEmpty())
    }

    @Test
    fun `cancelling a run mid-transfer still persists ledger rows for the uploads that already finished`() = runBlocking {
        val total = 80
        val uploadsFinished = AtomicInteger(0)
        val h = createSyncHarness(
            tempRoot = tempFolder.newFolder("cancel"),
            providerDecorator = { delegate ->
                object : SyncStorageProvider by delegate {
                    override suspend fun uploadStream(
                        metadata: SyncUploadMetadata,
                        input: InputStream,
                        isCancelled: () -> Boolean,
                        onProgress: suspend (Long, Long) -> Unit
                    ): SyncUploadResult {
                        delay(10L)
                        val res = delegate.uploadStream(metadata, input, isCancelled, onProgress)
                        uploadsFinished.incrementAndGet()
                        return res
                    }
                }
            }
        )
        repeat(total) { i -> h.writeLocal("f_$i.txt", "content-$i") }
        val profile = h.baseSyncProfile(FolderSyncMode.UPLOAD_ONLY)
        h.dao.upsertProfile(profile.toEntity())

        withTimeout(60_000L) {
            val run = launch { h.engine.executeSync(profile, forceCellularOverride = true) }
            while (uploadsFinished.get() < 30) delay(5L)
            run.cancel()
            run.join()
        }

        val finished = uploadsFinished.get()
        val ledgerSize = h.dao.getLedgerForProfile(profile.profileId).size
        assertTrue("run finished before it could be cancelled ($finished/$total)", finished < total)
        // A handful of uploads can be in flight at cancellation; everything else must be recorded.
        assertTrue(
            "ledger lost completed uploads: finished=$finished ledger=$ledgerSize",
            ledgerSize >= finished - 16
        )
    }

    @Test
    fun `a failing local endpoint factory does not leave the profile permanently marked as syncing`() = runBlocking {
        val failFirst = AtomicBoolean(true)
        lateinit var realFactoryHarness: com.danielsapps.suite1337.testing.SyncHarness
        val h = createSyncHarness(
            tempRoot = tempFolder.newFolder("factory"),
            localEndpointFactoryOverride = { profile ->
                if (failFirst.getAndSet(false)) throw IllegalStateException("storage volume unavailable")
                ExplorerFileSystemLocalSyncEndpoint(
                    fileSystem = com.danielsapps.suite1337.core.explorer.fs.LocalDirectFileSystem(
                        mountId = "local_primary",
                        displayName = "Internal Storage",
                        rootDir = realFactoryHarness.localDir,
                        enforceRootBoundary = true
                    ),
                    rootPath = profile.localPath,
                    deleteHandler = LocalSyncDeleteHandler { fs, node, _ ->
                        LocalDeleteOutcome(deleted = fs.delete(node.path, recursive = false), movedToRecycleBin = false)
                    }
                )
            }
        )
        realFactoryHarness = h
        h.writeLocal("a.txt", "alpha")
        val profile = h.baseSyncProfile(FolderSyncMode.UPLOAD_ONLY)
        h.dao.upsertProfile(profile.toEntity())

        val first = h.engine.executeSync(profile, forceCellularOverride = true)
        assertEquals(FolderSyncRunStatus.FAILED, first.status)

        val second = h.engine.executeSync(profile, forceCellularOverride = true)
        assertFalse(
            "profile mutex leaked: ${second.summaryMessage}",
            second.summaryMessage.contains("already in progress", ignoreCase = true)
        )
        assertEquals(FolderSyncRunStatus.SUCCEEDED, second.status)
        assertEquals("alpha", h.remoteFile("a.txt").readText())
    }
}
