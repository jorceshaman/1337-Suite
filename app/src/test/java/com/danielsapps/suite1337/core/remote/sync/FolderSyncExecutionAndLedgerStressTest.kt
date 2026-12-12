package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.remote.auth.InMemoryEncryptedVaultStore
import com.danielsapps.suite1337.core.remote.auth.JvmAesGcmTestCipher
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceConfig
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository
import com.danielsapps.suite1337.core.remote.network.EndpointProber
import com.danielsapps.suite1337.core.remote.network.NetworkChangeMonitor
import com.danielsapps.suite1337.core.remote.network.NetworkTransportKind
import com.danielsapps.suite1337.core.remote.network.TierProbeOutcome
import com.danielsapps.suite1337.core.remote.network.TwoTierEndpointResolver
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.data.local.InMemoryFolderSyncDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import com.danielsapps.suite1337.data.local.FolderSyncDao
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import com.danielsapps.suite1337.testing.StressSupport
import java.io.IOException

/**
 * Execution-time behaviour of [FolderSyncEngine]: dry run, tier gates, `isStopped` byte-offset
 * resume, mid-sync safety invariants, and 16-thread [SyncLedgerWriter] batching stress.
 */
class FolderSyncExecutionAndLedgerStressTest : FolderSyncTestBase() {

    @Test
    fun `dry run preview, tier 1 LAN gate, waiting wifi, and cooperative isStopped byte-offset resume work`() = runBlocking {
        // 1. Interactive Dry-Run Preview inspects tree without mutating disk or ledger
        run {
            val h = createHarness()
            h.writeLocal("Docs/new_up.txt", "upload-me")
            h.writeRemote("Photos/new_down.jpg", "download-me")
            val profile = baseProfile(h, FolderSyncMode.TWO_WAY)
            val plan = h.engine.previewDryRun(profile)
            assertEquals(1, plan.willUpload.size)
            assertEquals(1, plan.willDownload.size)
            assertEquals(0, plan.willDelete.size)
            assertTrue(plan.treeFolders.any { it.folderPath == "/Docs" && it.uploadCount == 1 })
            assertTrue(plan.treeFolders.any { it.folderPath == "/Photos" && it.downloadCount == 1 })
            assertFalse(h.remoteFile("Docs/new_up.txt").exists())
            assertFalse(h.localFile("Photos/new_down.jpg").exists())
            assertTrue(h.dao.getLedgerForProfile(profile.profileId).isEmpty())
        }

        // 2. Tier 1 LAN-Only & Wi-Fi gates
        run {
            var nowMs = 1_760_000_000_000L
            val tier1Reachable = AtomicBoolean(false)
            val configRepo = ServerConfigRepository(InMemoryEncryptedVaultStore(), JvmAesGcmTestCipher()) { nowMs }
            configRepo.saveConfig(
                RemoteServiceConfig(
                    serviceId = RemoteServiceId.WEBDAV,
                    isEnabled = true,
                    tier1LocalUrl = "http://192.168.1.25:8080",
                    tier2HostedUrl = "https://dav.example.com",
                    username = "user",
                    password = "pw"
                )
            )
            val resolver = TwoTierEndpointResolver(
                configRepository = configRepo,
                prober = EndpointProber { _, _, tier, baseUrl, _, _ ->
                    val ok = if (tier == 1) tier1Reachable.get() else true
                    TierProbeOutcome(tier, baseUrl, ok, if (ok) 8L else null, message = if (ok) "OK" else "LAN Down")
                },
                clockMs = { nowMs }
            )
            resolver.resolve(RemoteServiceId.WEBDAV)
            val netMonitor = NetworkChangeMonitor(null, configRepo, resolver, debounceMs = 20L)
            netMonitor.onNetworkAvailable(1L, setOf(NetworkTransportKind.CELLULAR), isUnmetered = false)

            val h = createHarness(
                serviceId = RemoteServiceId.WEBDAV,
                endpointResolver = resolver,
                networkMonitor = netMonitor
            )
            h.writeLocal("sync.txt", "payload")
            val lanProfile = baseProfile(h, FolderSyncMode.UPLOAD_ONLY).copy(
                allowMobileData = false,
                tier1LanOnly = true
            )
            h.dao.upsertProfile(lanProfile.toEntity())

            // When not on Wi-Fi and forceCellularOverride = false -> WAITING_WIFI
            val waitingWifi = h.engine.executeSync(lanProfile, forceCellularOverride = false)
            assertEquals(FolderSyncRunStatus.WAITING_WIFI, waitingWifi.status)

            // Switch to Wi-Fi, still only Tier 2 reachable -> DEFERRED_TIER1
            netMonitor.onNetworkAvailable(2L, setOf(NetworkTransportKind.WIFI), isUnmetered = true)
            val deferredTier1 = h.engine.executeSync(lanProfile, forceCellularOverride = false)
            assertEquals(FolderSyncRunStatus.DEFERRED_TIER1, deferredTier1.status)
            assertFalse(h.remoteFile("sync.txt").exists())

            // Bring Tier 1 LAN online -> executes immediately
            tier1Reachable.set(true)
            val syncedOnLan = h.engine.executeSync(lanProfile, forceCellularOverride = false)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, syncedOnLan.status)
            assertTrue(h.remoteFile("sync.txt").exists())
            netMonitor.close()
        }

        // 3. Cooperative isStopped checkpointing & byte-offset resume on partial download
        run {
            val recordedOffsets = mutableListOf<Pair<String, Long>>()
            val stopTrigger = AtomicBoolean(false)
            val chunkCount = AtomicInteger(0)

            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun downloadStream(
                            remotePathOrId: String,
                            output: OutputStream,
                            offsetBytes: Long,
                            isCancelled: () -> Boolean,
                            onProgress: suspend (Long, Long) -> Unit
                        ): Long {
                            recordedOffsets += remotePathOrId to offsetBytes
                            return delegate.downloadStream(
                                remotePathOrId = remotePathOrId,
                                output = output,
                                offsetBytes = offsetBytes,
                                isCancelled = {
                                    // Interrupt only after the first 64 KB chunk of 02_large.bin is flushed
                                    (remotePathOrId.contains("02_large.bin") && chunkCount.get() >= 1 && stopTrigger.get()) || isCancelled()
                                },
                                onProgress = { read, total ->
                                    if (remotePathOrId.contains("02_large.bin")) {
                                        chunkCount.incrementAndGet()
                                    }
                                    onProgress(read, total)
                                }
                            )
                        }
                    }
                }
            )

            // Create one small completed file + one 192 KB multi-chunk file
            val smallBytes = "small-ok".toByteArray()
            h.remoteFile("01_small.bin").writeBytes(smallBytes)
            val largeBytes = ByteArray(192 * 1024) { idx -> (idx % 251).toByte() }
            h.remoteFile("02_large.bin").writeBytes(largeBytes)

            val profile = baseProfile(h, FolderSyncMode.DOWNLOAD_ONLY)
            stopTrigger.set(true)
            val checkpointRun = saveAndRun(h, profile, isStopped = { false })
            assertEquals(FolderSyncRunStatus.CHECKPOINTED, checkpointRun.status)
            assertTrue(checkpointRun.wasCheckpointed)
            // 01_small.bin completed and was checkpointed in ledger; 02_large.bin was interrupted mid-stream
            assertTrue(h.localFile("01_small.bin").exists())
            assertFalse(h.localFile("02_large.bin").exists())
            assertNotNull(h.dao.getLedgerForProfile(profile.profileId).firstOrNull { it.relativePath == "01_small.bin" })

            // Resume without stop trigger -> 02_large.bin resumes from non-zero byte offset & completes bit-identically
            stopTrigger.set(false)
            chunkCount.set(0)
            val resumeRun = saveAndRun(h, profile, isStopped = { false })
            assertEquals(FolderSyncRunStatus.SUCCEEDED, resumeRun.status)
            assertEquals(1, resumeRun.downloadedCount)
            assertArrayEquals(largeBytes, h.localFile("02_large.bin").readBytes())
            val largeResumeCall = recordedOffsets.lastOrNull { it.first.contains("02_large.bin") }
            assertNotNull(largeResumeCall)
            assertTrue("Expected positive resume offset, got $largeResumeCall", largeResumeCall!!.second > 0L)
        }
    }

    @Test
    fun `safety invariants protect mtime zero offload, mid-sync edits, concurrent same-profile runs, stale part files, and remote dir truncation`() = runBlocking {
        // 1. SYNC-3: mtime == 0 with no SHA-1 does NOT match equal for UPLOAD_THEN_DELETE_LOCAL; mid-sync remote edit aborts DELETE_REMOTE
        run {
            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun listChangesOrChildren(request: com.danielsapps.suite1337.core.remote.provider.SyncListingRequest): com.danielsapps.suite1337.core.remote.provider.SyncListingPage {
                            val page = delegate.listChangesOrChildren(request)
                            return page.copy(
                                items = page.items.map { item ->
                                    if (item.name == "zero_mtime.bin") item.copy(lastModifiedMs = 0L, checksumSha1 = null) else item
                                }
                            )
                        }
                    }
                }
            )
            h.writeLocal("zero_mtime.bin", "local-bytes", 0L)
            h.writeRemote("zero_mtime.bin", "remotebytes", 0L)
            val profile = baseProfile(h, FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL, SyncConflictPolicy.SKIP_AND_FLAG)
            val summary = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.CONFLICTS_FLAGGED, summary.status)
            assertTrue("Local file must NOT be deleted blindly on mtime==0", h.localFile("zero_mtime.bin").exists())
        }

        // 2. SYNC-3: Mid-sync remote edit aborts DELETE_REMOTE before deletion
        run {
            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun statRemote(remotePathOrId: String): com.danielsapps.suite1337.core.remote.provider.SyncRemoteItem? {
                            val item = delegate.statRemote(remotePathOrId) ?: return null
                            return if (item.name == "orphan.txt") item.copy(sizeBytes = item.sizeBytes + 100L) else item
                        }
                    }
                }
            )
            h.writeRemote("orphan.txt", "changed-remotely")
            val profile = baseProfile(h, FolderSyncMode.UPLOAD_MIRROR)
            val summary = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.FAILED, summary.status)
            assertTrue(h.remoteFile("orphan.txt").exists())
        }

        // 3. SYNC-4: Concurrent executeSync on same profileId is safely skipped
        run {
            val gate = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun listChangesOrChildren(request: com.danielsapps.suite1337.core.remote.provider.SyncListingRequest): com.danielsapps.suite1337.core.remote.provider.SyncListingPage {
                            entered.complete(Unit)
                            gate.await()
                            return delegate.listChangesOrChildren(request)
                        }
                    }
                }
            )
            val profile = baseProfile(h, FolderSyncMode.UPLOAD_ONLY)
            val first = async { saveAndRun(h, profile) }
            entered.await()
            val duplicate = h.engine.executeSync(profile, forceCellularOverride = true)
            assertTrue(duplicate.summaryMessage.contains("already in progress", ignoreCase = true))
            gate.complete(Unit)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, first.await().status)
        }

        // 4. SYNC-5: Changed remote revision discards stale .part file instead of appending corrupted tail
        run {
            val stopTrigger = AtomicBoolean(true)
            val chunkCount = AtomicInteger(0)
            val h = createHarness(
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun downloadStream(
                            remotePathOrId: String,
                            output: OutputStream,
                            offsetBytes: Long,
                            isCancelled: () -> Boolean,
                            onProgress: suspend (Long, Long) -> Unit
                        ): Long {
                            return delegate.downloadStream(
                                remotePathOrId = remotePathOrId,
                                output = output,
                                offsetBytes = offsetBytes,
                                isCancelled = {
                                    (chunkCount.get() >= 1 && stopTrigger.get()) || isCancelled()
                                },
                                onProgress = { read, total ->
                                    chunkCount.incrementAndGet()
                                    onProgress(read, total)
                                }
                            )
                        }
                    }
                }
            )
            val v1 = ByteArray(192 * 1024) { 1 }
            h.remoteFile("edit_mid_resume.bin").writeBytes(v1)
            val profile = baseProfile(h, FolderSyncMode.DOWNLOAD_ONLY)
            val first = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.CHECKPOINTED, first.status)

            // Remote file changes completely and grows larger
            stopTrigger.set(false)
            chunkCount.set(0)
            val v2 = ByteArray(256 * 1024) { idx -> (idx % 197 + 10).toByte() }
            h.clockRef[0] += 5_000L
            h.remoteFile("edit_mid_resume.bin").apply {
                writeBytes(v2)
                setLastModified(h.clockRef[0])
            }
            val second = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.SUCCEEDED, second.status)
            assertArrayEquals(v2, h.localFile("edit_mid_resume.bin").readBytes())
        }

        // 5. SYNC-6: Remote folder tree truncation throws instead of falsely deleting local files
        run {
            val h = createHarness(
                maxRemoteDirs = 2,
                providerDecorator = { delegate ->
                    object : SyncStorageProvider by delegate {
                        override suspend fun listChangesOrChildren(
                            request: com.danielsapps.suite1337.core.remote.provider.SyncListingRequest
                        ): com.danielsapps.suite1337.core.remote.provider.SyncListingPage {
                            return delegate.listChangesOrChildren(request.copy(recursive = false))
                        }
                    }
                }
            )
            h.writeRemote("d1/a.txt", "a")
            h.writeRemote("d2/b.txt", "b")
            h.writeRemote("d3/c.txt", "c")
            h.writeLocal("d3/c.txt", "c")
            val profile = baseProfile(h, FolderSyncMode.DOWNLOAD_MIRROR)
            val summary = saveAndRun(h, profile)
            assertEquals(FolderSyncRunStatus.FAILED, summary.status)
            assertTrue(summary.errors.any { it.contains("exceeds", ignoreCase = true) })
            assertTrue("Local file in unscanned remote dir must NOT be deleted", h.localFile("d3/c.txt").exists())
        }
    }

    private fun ledgerRow(profileId: String, path: String) = SyncStateLedgerEntity(
        profileId = profileId,
        relativePath = path,
        localMtime = 1L,
        localSize = 1L,
        remoteIdOrEtag = "rev:1",
        remoteMtime = 1L,
        remoteSize = 1L,
        contentHash = null,
        syncedAtMs = 1L
    )

    @Test
    fun `sixteen threads buffering ledger rows persist every upsert and delete exactly once`() {
        val profileId = "ledger_stress"
        val perWorker = 250
        val dao = InMemoryFolderSyncDao()
        // Pre-seed the rows that the workers will tombstone so deletes have something to remove.
        runBlocking {
            dao.upsertLedgerEntriesChunked(
                (0 until StressSupport.STRESS_THREADS).flatMap { w ->
                    (0 until perWorker step 7).map { i -> ledgerRow(profileId, "w$w/gone_$i.txt") }
                }
            )
        }
        val writer = SyncLedgerWriter(dao, profileId, flushThreshold = 8)

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(perWorker) { i ->
                    writer.enqueueUpsert(ledgerRow(profileId, "w$worker/f_$i.txt"))
                    if (i % 7 == 0) writer.enqueueDelete("w$worker/gone_$i.txt")
                    writer.flush(force = false)
                }
            }
        }
        runBlocking { writer.flush(force = true) }

        val rows = runBlocking { dao.getLedgerForProfile(profileId) }
        assertEquals(StressSupport.STRESS_THREADS * perWorker, rows.size)
        assertEquals("duplicate ledger rows", rows.size, rows.map { it.relativePath }.toSet().size)
        assertTrue("tombstoned rows survived", rows.none { it.relativePath.contains("gone_") })
        assertEquals(0, writer.pendingUpsertCount)
        assertEquals(0, writer.pendingDeleteCount)
    }

    @Test
    fun `a failed ledger flush re-queues its batch so a later flush loses nothing under contention`() {
        val profileId = "ledger_flaky"
        val perWorker = 100
        val delegate = InMemoryFolderSyncDao()
        val failuresLeft = AtomicInteger(6)
        val flaky = object : FolderSyncDao by delegate {
            override suspend fun upsertLedgerEntriesChunked(entries: List<SyncStateLedgerEntity>) {
                if (failuresLeft.getAndDecrement() > 0) throw IOException("disk full")
                delegate.upsertLedgerEntriesChunked(entries)
            }
        }
        val writer = SyncLedgerWriter(flaky, profileId, flushThreshold = 4)
        val observedFailures = AtomicInteger(0)

        StressSupport.runOnThreads { worker ->
            runBlocking {
                repeat(perWorker) { i ->
                    writer.enqueueUpsert(ledgerRow(profileId, "w$worker/f_$i.txt"))
                    try {
                        writer.flush(force = false)
                    } catch (_: IOException) {
                        observedFailures.incrementAndGet()
                    }
                }
            }
        }
        // Drain whatever the failed batches left behind; failures are exhausted by now.
        runBlocking { writer.flush(force = true) }

        assertTrue("fault injection never fired", observedFailures.get() > 0)
        val rows = runBlocking { delegate.getLedgerForProfile(profileId) }
        assertEquals(StressSupport.STRESS_THREADS * perWorker, rows.size)
        assertEquals(0, writer.pendingUpsertCount)
    }
}
