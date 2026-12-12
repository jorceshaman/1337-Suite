package com.danielsapps.suite1337.core.ai.tagging

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LibraryAutoTaggingTest {

    @Test
    fun `computeExistingTaggedUris chunks queries strictly under SQLite 900 bind limit and diffs untagged vs retag`() = runBlocking {
        val total = 2_530
        val inputUris = buildList {
            for (i in 0 until total) {
                add("content://media/external/images/media/$i")
            }
            // Add duplicates to ensure deduplication before chunking.
            add("content://media/external/images/media/0")
            add("content://media/external/images/media/1")
        }
        val chunkSizes = mutableListOf<Int>()
        val simulatedDbTagged = (0 until total step 3).map {
            "content://media/external/images/media/$it"
        }.toSet()

        val found = UntaggedPhotoDiffCalculator.computeExistingTaggedUris(
            uris = inputUris
        ) { chunk ->
            chunkSizes += chunk.size
            assertTrue("SQLite chunk must stay strictly below 900 params, was ${chunk.size}", chunk.size < 900)
            assertTrue(
                "SQLite chunk should obey SQLITE_BIND_CHUNK_LIMIT (450), was ${chunk.size}",
                chunk.size <= UntaggedPhotoDiffCalculator.SQLITE_BIND_CHUNK_LIMIT
            )
            chunk.filter { it in simulatedDbTagged }
        }

        assertEquals(6, chunkSizes.size) // 2530 / 450 = 5 full + 1 tail (280)
        assertEquals(simulatedDbTagged, found)

        val candidates = inputUris.mapIndexed { idx, uri ->
            LibraryAutoTagCandidate(uriString = uri, displayName = "img_$idx.jpg", bucketId = "b_cam")
        }
        val untaggedOnly = UntaggedPhotoDiffCalculator.filterToProcess(
            candidates = candidates,
            alreadyTaggedUris = found,
            scopeMode = AutoTagScopeMode.UNTAGGED_ONLY
        )
        assertEquals(total - simulatedDbTagged.size, untaggedOnly.size)
        assertTrue(untaggedOnly.none { it.uriString in simulatedDbTagged })

        val retagAll = UntaggedPhotoDiffCalculator.filterToProcess(
            candidates = candidates,
            alreadyTaggedUris = found,
            scopeMode = AutoTagScopeMode.RETAG_ALL
        )
        assertEquals(total, retagAll.size)
    }

    @Test
    fun `checkpoint store persists atomically, resumes skipping completed URIs, and deletes cleanly`() {
        val tempDir = Files.createTempDirectory("suite1337_autotag_ckpt").toFile()
        try {
            val store = LibraryAutoTagCheckpointStore(tempDir)
            val batchId = "lib-batch:01/alpha"

            assertNull(store.load(batchId))
            store.saveHeader(
                batchId = batchId,
                totalDiscovered = 100,
                taggedCount = 0,
                skippedPrivateCount = 0,
                failedCount = 0,
                updatedAtMs = 1_000L
            )

            val batch1 = listOf(
                "content://media/external/images/media/10",
                "file:///storage/emulated/0/DCIM/Hidden%20Folder/a=b&c=d.jpg"
            )
            store.appendCompletedBatch(
                batchId = batchId,
                processedUris = batch1,
                totalDiscovered = 100,
                taggedCount = 2,
                skippedPrivateCount = 1,
                failedCount = 0,
                updatedAtMs = 2_000L
            )

            val batch2 = listOf("content://media/external/images/media/11")
            store.appendCompletedBatch(
                batchId = batchId,
                processedUris = batch2,
                totalDiscovered = 100,
                taggedCount = 2,
                skippedPrivateCount = 1,
                failedCount = 1,
                updatedAtMs = 3_000L
            )

            val loaded = store.load(batchId)
            assertNotNull(loaded)
            assertEquals(batchId, loaded!!.batchId)
            assertEquals(100, loaded.totalDiscovered)
            assertEquals(2, loaded.taggedCount)
            assertEquals(1, loaded.skippedPrivateCount)
            assertEquals(1, loaded.failedCount)
            assertEquals(3_000L, loaded.updatedAtMs)
            assertEquals((batch1 + batch2).toSet(), loaded.completedUris)

            // Resume diff must skip already-completed URIs while preserving pending ones.
            val allCandidates = (batch1 + batch2 + "content://media/external/images/media/12").mapIndexed { idx, uri ->
                LibraryAutoTagCandidate(uriString = uri, displayName = "f_$idx.jpg", bucketId = "b_cam")
            }
            val remaining = allCandidates.filter { it.uriString !in loaded.completedUris }
            assertEquals(listOf("content://media/external/images/media/12"), remaining.map { it.uriString })

            store.delete(batchId)
            assertNull(store.load(batchId))
            assertTrue(tempDir.listFiles().isNullOrEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `privacy batch filter blocks nomedia hidden dot and vault items on external cloud BYOK`() {
        val guard = CloudAiPrivacyGuard()
        val tempRoot = Files.createTempDirectory("suite1337_nomedia_test").toFile()
        try {
            val nomediaDir = File(tempRoot, "PrivateAlbum").apply { mkdirs() }
            File(nomediaDir, ".nomedia").writeText("")
            val nomediaPhoto = File(nomediaDir, "secret.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }

            val protectedVaultBuckets = setOf("vault_bucket")
            val candidates = listOf(
                LibraryAutoTagCandidate(
                    uriString = "content://media/external/images/media/1",
                    displayName = "beach.jpg",
                    bucketId = "camera_bucket",
                    relativePath = "DCIM/Camera/"
                ),
                LibraryAutoTagCandidate(
                    uriString = "file://${nomediaPhoto.absolutePath}",
                    displayName = "secret.jpg",
                    bucketId = "album_nomedia",
                    relativePath = ""
                ),
                LibraryAutoTagCandidate(
                    uriString = "file:///storage/emulated/0/Pictures/.secret/hidden.jpg",
                    displayName = "hidden.jpg",
                    bucketId = "hidden:123",
                    isHiddenFile = true
                ),
                LibraryAutoTagCandidate(
                    uriString = "content://media/external/images/media/4",
                    displayName = "passport.jpg",
                    bucketId = "vault_bucket",
                    relativePath = "Pictures/Vault/"
                )
            )

            // External Cloud BYOK MUST skip all .nomedia, hidden:, dot-prefixed, and vault items
            // even when includeHiddenFolders = true and hiddenPermittedByLock = true.
            val cloudResult = UntaggedPhotoDiffCalculator.filterBatchForPrivacyGuard(
                candidates = candidates,
                executionTarget = AiExecutionTarget.GEMINI_CLOUD,
                includeHiddenFolders = true,
                hiddenPermittedByLock = true,
                protectedBucketIds = protectedVaultBuckets,
                isProtectedLocation = { c ->
                    guard.isProtectedMediaLocation(
                        localPathOrUri = c.uriString,
                        bucketId = c.bucketId,
                        protectedBucketIds = protectedVaultBuckets
                    )
                }
            )
            assertEquals(listOf("beach.jpg"), cloudResult.allowed.map { it.displayName })
            assertEquals(
                listOf("secret.jpg", "hidden.jpg", "passport.jpg"),
                cloudResult.skippedPrivate.map { it.displayName }
            )

            // On-Device locked / hidden toggle off skips hidden: / isHiddenFile only.
            val localLockedResult = UntaggedPhotoDiffCalculator.filterBatchForPrivacyGuard(
                candidates = candidates,
                executionTarget = AiExecutionTarget.ON_DEVICE,
                includeHiddenFolders = true,
                hiddenPermittedByLock = false,
                protectedBucketIds = protectedVaultBuckets
            )
            assertEquals(listOf("beach.jpg", "secret.jpg", "passport.jpg"), localLockedResult.allowed.map { it.displayName })
            assertEquals(listOf("hidden.jpg"), localLockedResult.skippedPrivate.map { it.displayName })

            // On-Device unlocked + includeHiddenFolders=true allows everything locally.
            val localUnlockedResult = UntaggedPhotoDiffCalculator.filterBatchForPrivacyGuard(
                candidates = candidates,
                executionTarget = AiExecutionTarget.ON_DEVICE,
                includeHiddenFolders = true,
                hiddenPermittedByLock = true,
                protectedBucketIds = protectedVaultBuckets
            )
            assertEquals(4, localUnlockedResult.allowed.size)
            assertTrue(localUnlockedResult.skippedPrivate.isEmpty())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
