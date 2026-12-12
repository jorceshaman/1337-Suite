package com.danielsapps.suite1337.data.local

import com.danielsapps.suite1337.core.scheduler.JobPriority
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RoomScaleAndChunkingTest {

    @Test
    fun `room batch chunker splits 60k items into sql-safe chunks in exact order`() = runBlocking {
        val total = 60_000
        val source = (0 until total).toList()

        val observedChunkSizes = mutableListOf<Int>()
        val collected = ArrayList<Int>(total)
        RoomBatchChunker.forEachChunk(source) { chunk ->
            assertTrue(
                "Chunk size ${chunk.size} exceeds SQLite-safe cap ${RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE}",
                chunk.size in 1..RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE
            )
            observedChunkSizes += chunk.size
            collected.addAll(chunk)
        }

        assertEquals(total, collected.size)
        assertEquals(source, collected)
        assertEquals((total + RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE - 1) / RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE, observedChunkSizes.size)

        val mapped = RoomBatchChunker.flatMapChunks(source) { chunk ->
            assertTrue(chunk.size <= RoomBatchChunker.SQLITE_SAFE_CHUNK_SIZE)
            chunk.map { it * 2 }
        }
        assertEquals(total, mapped.size)
        assertEquals(0, mapped.first())
        assertEquals((total - 1) * 2, mapped.last())

        var emptyChunks = 0
        RoomBatchChunker.forEachChunk(emptyList<String>()) { emptyChunks++ }
        assertEquals(0, emptyChunks)
    }

    @Test
    fun `external payload spill store keeps small payloads inline and spills large 60k uri manifests to file`() {
        val tempRoot = Files.createTempDirectory("suite1337_spill_test").toFile()
        try {
            val inlinePayload = "content://media/external/images/media/42"
            val inlineStored = ExternalPayloadSpillStore.writeOrInline(
                dir = tempRoot,
                fileStem = "small_job",
                payload = inlinePayload
            )
            assertFalse(ExternalPayloadSpillStore.isSpilled(inlineStored))
            assertEquals(inlinePayload, inlineStored)
            assertEquals(inlinePayload, ExternalPayloadSpillStore.readPayload(inlineStored))

            val largeManifest = buildString {
                repeat(1_000) { idx ->
                    append("content://media/external/images/media/")
                    append(10_000 + idx)
                    append('\n')
                }
            }
            assertTrue(largeManifest.length > ExternalPayloadSpillStore.INLINE_CHAR_LIMIT)

            val spilledRef = ExternalPayloadSpillStore.writeOrInline(
                dir = tempRoot,
                fileStem = "batch_60k_manifest",
                payload = largeManifest
            )
            assertTrue(ExternalPayloadSpillStore.isSpilled(spilledRef))
            val backingFile = File(spilledRef.removePrefix(ExternalPayloadSpillStore.FILE_POINTER_PREFIX))
            assertTrue(backingFile.exists())
            assertEquals(largeManifest, ExternalPayloadSpillStore.readPayload(spilledRef))

            ExternalPayloadSpillStore.deleteIfSpilled(spilledRef)
            assertFalse(backingFile.exists())
            assertEquals("", ExternalPayloadSpillStore.readPayload(spilledRef))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `normalized batch dao orders by priority and isolates per-item pause cancel retry state`() = runBlocking {
        val dao = InMemoryBatchJobDao()
        val low = BatchJobEntity(
            id = "batch_low",
            jobKind = "MEDIA",
            lane = "HEAVY_LOCAL_COMPUTE",
            priority = JobPriority.LOW_BACKGROUND.weight,
            title = "Low Export",
            status = "QUEUED",
            createdAtMs = 100L
        )
        val high = BatchJobEntity(
            id = "batch_high",
            jobKind = "MEDIA",
            lane = "HEAVY_LOCAL_COMPUTE",
            priority = JobPriority.INTERACTIVE.weight,
            title = "Interactive Export",
            status = "QUEUED",
            createdAtMs = 200L
        )
        val normalEarly = BatchJobEntity(
            id = "batch_norm",
            jobKind = "AI_ENHANCE",
            lane = "HEAVY_LOCAL_COMPUTE",
            priority = JobPriority.NORMAL.weight,
            title = "Normal Export",
            status = "RUNNING",
            createdAtMs = 50L
        )

        dao.insertBatchWithItems(
            job = normalEarly,
            items = listOf(
                BatchJobItemEntity(batchId = "batch_norm", itemId = "item_0", itemOrder = 0, displayName = "a.jpg"),
                BatchJobItemEntity(batchId = "batch_norm", itemId = "item_1", itemOrder = 1, displayName = "b.jpg"),
                BatchJobItemEntity(batchId = "batch_norm", itemId = "item_2", itemOrder = 2, displayName = "c.jpg")
            )
        )
        dao.upsertJob(low)
        dao.upsertJob(high)

        val orderedIds = dao.getActiveJobs().map { it.id }
        assertEquals(listOf("batch_high", "batch_norm", "batch_low"), orderedIds)

        // Raising priority moves batch_low to the front.
        dao.updateJobPriority("batch_low", JobPriority.INTERACTIVE.weight, updatedAtMs = 300L)
        val reordered = dao.getActiveJobs().map { it.id }
        assertEquals(listOf("batch_low", "batch_high", "batch_norm"), reordered)

        // Per-item pause/cancel does not mutate sibling items.
        dao.updateItemState(batchId = "batch_norm", itemId = "item_1", status = "PAUSED", progressPercent = 0)
        dao.updateItemState(batchId = "batch_norm", itemId = "item_2", status = "CANCELLED", progressPercent = 0)

        val fetched = dao.getWithItems("batch_norm")!!
        assertEquals("QUEUED", fetched.items[0].status)
        assertEquals("PAUSED", fetched.items[1].status)
        assertEquals("CANCELLED", fetched.items[2].status)
    }

    @Test
    fun `database retention pruner deletes aged spill files while keeping fresh ones`() = runBlocking {
        val tempFilesDir = Files.createTempDirectory("suite1337_retention").toFile()
        try {
            val nowMs = 1_000_000_000_000L
            val specsDir = File(tempFilesDir, "batch_specs").apply { mkdirs() }
            val masksDir = File(tempFilesDir, "iopaint_batch_masks").apply { mkdirs() }

            val staleSpec = File(specsDir, "stale_spec.json").apply {
                writeText("{}")
                setLastModified(nowMs - DatabaseRetentionPruner.TERMINAL_TASKS_MAX_AGE_MS - 10_000L)
            }
            val freshSpec = File(specsDir, "fresh_spec.json").apply {
                writeText("{}")
                setLastModified(nowMs - 5_000L)
            }
            val staleMask = File(masksDir, "stale_mask.png").apply {
                writeText("mask")
                setLastModified(nowMs - DatabaseRetentionPruner.TERMINAL_TASKS_MAX_AGE_MS - 10_000L)
            }
            val pausedJobSpec = File(specsDir, "paused_job_spec.json").apply {
                writeText("{}")
                setLastModified(nowMs - DatabaseRetentionPruner.TERMINAL_TASKS_MAX_AGE_MS - 10_000L)
            }

            val historyRepo = ActivityHistoryRepository(
                dao = InMemoryActivityHistoryDao(),
                clockMs = { nowMs },
                spillDir = File(tempFilesDir, "activity_spill")
            )
            val pruner = DatabaseRetentionPruner(
                activityHistoryRepository = historyRepo,
                serviceUsageDao = InMemoryServiceUsageDao(),
                remoteTransferDao = InMemoryRemoteTransferDao(),
                jobQueueRepository = null,
                appFilesDir = tempFilesDir,
                clockMs = { nowMs },
                activeSpillPathsProvider = { setOf(pausedJobSpec.canonicalPath) }
            )

            pruner.pruneAll()

            assertFalse(staleSpec.exists())
            assertFalse(staleMask.exists())
            assertTrue(freshSpec.exists())
            assertTrue(pausedJobSpec.exists())
        } finally {
            tempFilesDir.deleteRecursively()
        }
    }

    @Test
    fun `DB-1 FolderSyncDao upsertProfile and replaceProfilesTransactional preserve unchanged ledger and clear changed identity`() = runBlocking {
        val dao = InMemoryFolderSyncDao()
        val profile = SyncProfileEntity(
            profileId = "prof_1",
            name = "Camera",
            localMountId = "local",
            localPath = "/storage/emulated/0/DCIM/Camera",
            remoteProviderId = "webdav",
            remoteServiceId = "WEBDAV",
            remotePath = "/Camera",
            syncMode = "TWO_WAY",
            conflictPolicy = "KEEP_BOTH"
        )
        dao.upsertProfile(profile)
        dao.upsertLedgerEntry(
            SyncStateLedgerEntity(
                profileId = "prof_1",
                relativePath = "IMG_001.jpg",
                localMtime = 1000L,
                localSize = 1234L,
                remoteIdOrEtag = "etag-1",
                remoteMtime = 1000L,
                remoteSize = 1234L
            )
        )

        // Updating profile toggle/name without changing sync identity MUST keep ledger rows intact.
        dao.upsertProfile(profile.copy(isEnabled = false, name = "Camera Renamed"))
        assertEquals(1, dao.getLedgerForProfile("prof_1").size)

        dao.replaceProfilesTransactional(
            listOf(profile.copy(scheduleIntervalMinutes = 60)),
            merge = false
        )
        assertEquals(1, dao.getLedgerForProfile("prof_1").size)

        // Changing remotePath alters sync identity, so replaceProfilesTransactional clears stale ledger.
        dao.replaceProfilesTransactional(
            listOf(profile.copy(remotePath = "/OtherRemote")),
            merge = false
        )
        assertEquals(0, dao.getLedgerForProfile("prof_1").size)
    }

    @Test
    fun `DB-12 ExternalPayloadSpillStore propagates I-O error instead of truncating and hashes URIs via SHA-256`() {
        val h1 = ExternalPayloadSpillStore.sha256Hex("content://media/external/images/media/100")
        val h2 = ExternalPayloadSpillStore.sha256Hex("content://media/external/images/media/101")
        assertEquals(64, h1.length)
        assertNotEquals(h1, h2)

        val blockedAsFile = Files.createTempFile("suite1337_not_a_dir", ".tmp").toFile()
        try {
            val hugePayload = "{\"ok\":true,\"data\":\"" + "x".repeat(ExternalPayloadSpillStore.INLINE_CHAR_LIMIT + 100) + "\"}"
            assertThrows(Exception::class.java) {
                ExternalPayloadSpillStore.writeOrInline(
                    dir = blockedAsFile,
                    fileStem = "cannot_write",
                    payload = hugePayload
                )
            }
        } finally {
            blockedAsFile.delete()
        }
    }
}
