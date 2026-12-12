package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.core.remote.provider.SyncUploadMetadata
import com.danielsapps.suite1337.core.remote.provider.SyncUploadResult
import com.danielsapps.suite1337.data.local.ActivityCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

/**
 * Planning behaviour of [FolderSyncEngine]: the 7 sync modes, ledger-tracked tombstones, offload
 * SHA-1 safety, Recycle Bin routing and the mass-delete circuit breaker.
 */
class FolderSyncPlannerTest : FolderSyncTestBase() {

    @Test
    fun `two way sync merges new files, propagates single-side edits, and honors ledger-tracked deletions`() = runBlocking {
        val h = createHarness()
        val t0 = h.clockRef[0]
        h.writeLocal("sub/from_local.txt", "local-v1", t0)
        h.writeLocal("shared_edit.txt", "shared-init", t0)
        h.writeLocal("to_delete_remote.txt", "delete-me-remote", t0)
        h.writeLocal("to_delete_local.txt", "delete-me-local", t0)

        h.writeRemote("from_remote.txt", "remote-v1", t0)
        h.writeRemote("shared_edit.txt", "shared-init", t0)
        h.writeRemote("to_delete_remote.txt", "delete-me-remote", t0)
        h.writeRemote("to_delete_local.txt", "delete-me-local", t0)

        val profile = baseProfile(h, FolderSyncMode.TWO_WAY)
        val firstRun = saveAndRun(h, profile)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, firstRun.status)
        assertEquals(1, firstRun.uploadedCount)
        assertEquals(1, firstRun.downloadedCount)
        assertEquals("remote-v1", h.localFile("from_remote.txt").readText())
        assertEquals("local-v1", h.remoteFile("sub/from_local.txt").readText())

        val initialLedger = h.dao.getLedgerForProfile(profile.profileId).associateBy { it.relativePath }
        assertEquals(5, initialLedger.size)
        assertNotNull(initialLedger["shared_edit.txt"])

        // Advance time beyond mtime tolerance, perform single-side edits, single-side deletions, and a new remote addition
        h.clockRef[0] = t0 + 60_000L
        val t1 = h.clockRef[0]
        h.writeLocal("shared_edit.txt", "local-updated-v2", t1)
        h.writeRemote("from_remote.txt", "remote-updated-v2", t1)
        assertTrue(h.localFile("to_delete_remote.txt").delete())
        assertTrue(h.remoteFile("to_delete_local.txt").delete())
        h.writeRemote("brand_new_remote.txt", "fresh-from-remote", t1)

        val secondRun = saveAndRun(h, profile)
        assertEquals(FolderSyncRunStatus.SUCCEEDED, secondRun.status)
        assertEquals(1, secondRun.uploadedCount)
        assertEquals(2, secondRun.downloadedCount)
        assertEquals(1, secondRun.deletedLocalCount)
        assertEquals(1, secondRun.movedToRecycleBinCount)
        assertEquals(1, secondRun.deletedRemoteCount)

        assertEquals("local-updated-v2", h.remoteFile("shared_edit.txt").readText())
        assertEquals("remote-updated-v2", h.localFile("from_remote.txt").readText())
        assertFalse(h.remoteFile("to_delete_remote.txt").exists())
        assertFalse(h.localFile("to_delete_local.txt").exists())
        assertEquals("fresh-from-remote", h.localFile("brand_new_remote.txt").readText())

        val finalLedger = h.dao.getLedgerForProfile(profile.profileId).associateBy { it.relativePath }
        assertNull(finalLedger["to_delete_remote.txt"])
        assertNull(finalLedger["to_delete_local.txt"])
        assertNotNull(finalLedger["brand_new_remote.txt"])

        // Recorded in Room Activity History
        val history = h.historyDao.observeAll().first()
        assertTrue(history.any { it.categoryEnum == ActivityCategory.SYNC && it.rerunPayload == profile.profileId })
    }

    @Test
    fun `upload only, offload, and upload mirror modes behave distinctly including offload SHA1 safety`() = runBlocking {
        // 1. UPLOAD_ONLY: uploads local new files, keeps remote-only files, never downloads
        run {
            val h = createHarness()
            h.writeLocal("a.txt", "alpha")
            h.writeRemote("remote_only.txt", "stay-remote")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.UPLOAD_ONLY))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.uploadedCount)
            assertEquals(0, summary.downloadedCount)
            assertEquals(0, summary.deletedRemoteCount)
            assertEquals("alpha", h.remoteFile("a.txt").readText())
            assertTrue(h.remoteFile("remote_only.txt").exists())
            assertFalse(h.localFile("remote_only.txt").exists())
        }

        // 2. UPLOAD_THEN_DELETE_LOCAL: deletes local only after verified upload
        run {
            val h = createHarness()
            h.writeLocal("DCIM/photo.jpg", "camera-payload-12345")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.uploadedCount)
            assertEquals(1, summary.deletedLocalCount)
            assertEquals(1, summary.movedToRecycleBinCount)
            assertFalse(h.localFile("DCIM/photo.jpg").exists())
            assertEquals("camera-payload-12345", h.remoteFile("DCIM/photo.jpg").readText())
        }

        // 3. UPLOAD_THEN_DELETE_LOCAL protects local copy when remote returns mismatched SHA-1
        run {
            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun uploadStream(
                            metadata: SyncUploadMetadata,
                            input: InputStream,
                            isCancelled: () -> Boolean,
                            onProgress: suspend (Long, Long) -> Unit
                        ): SyncUploadResult {
                            val res = delegate.uploadStream(metadata, input, isCancelled, onProgress)
                            return res.copy(
                                item = res.item.copy(checksumSha1 = "0000000000000000000000000000000000000000")
                            )
                        }
                    }
                }
            )
            h.writeLocal("critical.raw", "important-bytes")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL))
            assertEquals(FolderSyncRunStatus.FAILED, summary.status)
            assertTrue(summary.errors.any { it.contains("SHA-1 mismatch") })
            assertTrue(h.localFile("critical.raw").exists())
        }

        // 4. UPLOAD_MIRROR: remote matches local exactly
        run {
            val h = createHarness()
            h.writeLocal("keep.txt", "local-keep")
            h.writeRemote("extra_remote.txt", "remove-me")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.UPLOAD_MIRROR))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.uploadedCount)
            assertEquals(1, summary.deletedRemoteCount)
            assertEquals("local-keep", h.remoteFile("keep.txt").readText())
            assertFalse(h.remoteFile("extra_remote.txt").exists())
        }
    }

    @Test
    fun `download only, download offload, and download mirror modes behave distinctly`() = runBlocking {
        // 1. DOWNLOAD_ONLY
        run {
            val h = createHarness()
            h.writeRemote("r.txt", "remote-doc")
            h.writeLocal("l.txt", "local-doc")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.DOWNLOAD_ONLY))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.downloadedCount)
            assertEquals(0, summary.uploadedCount)
            assertEquals("remote-doc", h.localFile("r.txt").readText())
            assertTrue(h.localFile("l.txt").exists())
            assertFalse(h.remoteFile("l.txt").exists())
        }

        // 2. DOWNLOAD_THEN_DELETE_REMOTE
        run {
            val h = createHarness()
            h.writeRemote("inbox/clip.mp4", "remote-clip-bytes")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.downloadedCount)
            assertEquals(1, summary.deletedRemoteCount)
            assertEquals("remote-clip-bytes", h.localFile("inbox/clip.mp4").readText())
            assertFalse(h.remoteFile("inbox/clip.mp4").exists())
        }

        // 3. DOWNLOAD_MIRROR
        run {
            val h = createHarness()
            h.writeRemote("canon.txt", "mirror-source")
            h.writeLocal("extra_local.txt", "purge-me")
            val summary = saveAndRun(h, baseProfile(h, FolderSyncMode.DOWNLOAD_MIRROR))
            assertEquals(FolderSyncRunStatus.SUCCEEDED, summary.status)
            assertEquals(1, summary.downloadedCount)
            assertEquals(1, summary.deletedLocalCount)
            assertEquals("mirror-source", h.localFile("canon.txt").readText())
            assertFalse(h.localFile("extra_local.txt").exists())
        }
    }

    @Test
    fun `recycle bin routing toggle and mass-deletion circuit breaker protect against accidental wipes`() = runBlocking {
        // 1. Direct delete vs RecycleBin routing
        run {
            val h = createHarness()
            h.writeLocal("stale1.txt", "old1")
            h.writeLocal("stale2.txt", "old2")
            h.writeRemote("only.txt", "keep")
            h.writeLocal("only.txt", "keep")

            val directDeleteProfile = baseProfile(h, FolderSyncMode.DOWNLOAD_MIRROR).copy(
                useRecycleBinForLocalDeletes = false
            )
            // Keep stale2 by writing stale2 temporarily only on test 2
            val resDirect = saveAndRun(h, directDeleteProfile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, resDirect.status)
            assertEquals(2, resDirect.deletedLocalCount)
            assertEquals(0, resDirect.movedToRecycleBinCount)
            assertTrue(h.recycledPaths.isEmpty())

            h.writeLocal("stale3.txt", "old3")
            val recycledProfile = directDeleteProfile.copy(useRecycleBinForLocalDeletes = true)
            val resRecycled = saveAndRun(h, recycledProfile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, resRecycled.status)
            assertEquals(1, resRecycled.deletedLocalCount)
            assertEquals(1, resRecycled.movedToRecycleBinCount)
            assertEquals(1, h.recycledPaths.size)
        }

        // 2. Mass-Deletion Circuit Breaker trips on >25% deletion and on empty-source 100% wipe
        run {
            val h = createHarness()
            repeat(5) { idx ->
                h.writeRemote("img_$idx.jpg", "data-$idx")
            }
            // Local folder is empty, remote has 5 files -> UPLOAD_MIRROR would wipe 100% of remote!
            val guardProfile = baseProfile(h, FolderSyncMode.UPLOAD_MIRROR).copy(
                circuitBreakerEnabled = true,
                circuitBreakerMaxDeletePercent = 25,
                circuitBreakerMaxDeleteCount = 50
            )
            val tripped = saveAndRun(h, guardProfile)
            assertEquals(FolderSyncRunStatus.CIRCUIT_BREAKER_TRIPPED, tripped.status)
            assertNotNull(tripped.circuitBreakerAlert)
            assertTrue(tripped.circuitBreakerAlert!!.isEmptySourceWipe)
            assertEquals(0, tripped.deletedRemoteCount)
            repeat(5) { idx ->
                assertTrue(h.remoteFile("img_$idx.jpg").exists())
            }

            // Explicit one-shot override commits the mirror wipe cleanly
            val overridden = saveAndRun(h, guardProfile, approveCircuitBreakerOnce = true)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, overridden.status)
            assertEquals(5, overridden.deletedRemoteCount)
            repeat(5) { idx ->
                assertFalse(h.remoteFile("img_$idx.jpg").exists())
            }
        }
    }
}
