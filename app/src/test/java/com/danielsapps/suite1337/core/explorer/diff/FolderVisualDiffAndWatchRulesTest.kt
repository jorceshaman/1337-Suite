package com.danielsapps.suite1337.core.explorer.diff

import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderLoopGuard
import com.danielsapps.suite1337.core.explorer.watch.WatchFolderRuleCodec
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FolderVisualDiffAndWatchRulesTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private fun hex(fill: Char): String = fill.toString().repeat(64)

    @Test
    fun classifySnapshotsUsesCachedTwoTierHashesWithoutReadingStreams() = runBlocking {
        val leftHashReads = AtomicInteger(0)
        val rightHashReads = AtomicInteger(0)

        val left = mapOf(
            "only_left.txt" to FolderVisualDiffEngine.ScannedFileItem("only_left.txt", 10L, 1000L, "/l/only_left.txt"),
            "same_cached.bin" to FolderVisualDiffEngine.ScannedFileItem(
                "same_cached.bin", 500_000L, 2_000L, "/l/same_cached.bin",
                cachedHash = HashListEntry("same_cached.bin", hex('a'), hex('b'), 500_000L, 2_000L)
            ),
            "mod_cached.bin" to FolderVisualDiffEngine.ScannedFileItem(
                "mod_cached.bin", 500_000L, 3_000L, "/l/mod_cached.bin",
                cachedHash = HashListEntry("mod_cached.bin", hex('c'), hex('d'), 500_000L, 3_000L)
            ),
            "size_diff.bin" to FolderVisualDiffEngine.ScannedFileItem("size_diff.bin", 100L, 4_000L, "/l/size_diff.bin")
        )
        val right = mapOf(
            "only_right.txt" to FolderVisualDiffEngine.ScannedFileItem("only_right.txt", 20L, 1000L, "/r/only_right.txt"),
            "same_cached.bin" to FolderVisualDiffEngine.ScannedFileItem(
                "same_cached.bin", 500_000L, 2_000L, "/r/same_cached.bin",
                cachedHash = HashListEntry("same_cached.bin", hex('a'), hex('b'), 500_000L, 2_000L)
            ),
            "mod_cached.bin" to FolderVisualDiffEngine.ScannedFileItem(
                "mod_cached.bin", 500_000L, 3_000L, "/r/mod_cached.bin",
                cachedHash = HashListEntry("mod_cached.bin", hex('c'), hex('e'), 500_000L, 3_000L)
            ),
            "size_diff.bin" to FolderVisualDiffEngine.ScannedFileItem("size_diff.bin", 200L, 4_000L, "/r/size_diff.bin")
        )

        val entries = FolderVisualDiffEngine.classifySnapshots(
            leftMap = left,
            rightMap = right,
            verifyContent = true,
            leftHashReader = { leftHashReads.incrementAndGet(); null },
            rightHashReader = { rightHashReads.incrementAndGet(); null }
        ).associateBy { it.relativePath }

        assertEquals(0, leftHashReads.get())
        assertEquals(0, rightHashReads.get())
        assertEquals(VisualDiffStatus.ONLY_LEFT, entries["only_left.txt"]!!.status)
        assertEquals(VisualDiffStatus.ONLY_RIGHT, entries["only_right.txt"]!!.status)
        assertEquals(VisualDiffStatus.IDENTICAL, entries["same_cached.bin"]!!.status)
        assertEquals(VisualDiffVerification.CACHED_HASH_FILE, entries["same_cached.bin"]!!.verification)
        assertEquals(VisualDiffStatus.MODIFIED, entries["mod_cached.bin"]!!.status)
        assertEquals(VisualDiffStatus.MODIFIED, entries["size_diff.bin"]!!.status)
        assertEquals(VisualDiffVerification.SIZE_MISMATCH, entries["size_diff.bin"]!!.verification)
    }

    @Test
    fun watchFolderLoopGuardSuppressesSelfWritesTempFilesAndReprocessing() {
        var now = 1_000_000L
        val guard = WatchFolderLoopGuard(suppressionTtlMs = 30_000L, clockMs = { now })
        val outFile = File(tempDir.newFolder("watch"), "photo.webp").apply { writeText("data") }

        assertFalse(guard.isSelfWriteSuppressed(outFile))
        guard.markSelfWrite(outFile)
        assertTrue(guard.isSelfWriteSuppressed(outFile))
        now += 31_000L
        assertFalse(guard.isSelfWriteSuppressed(outFile))

        assertTrue(WatchFolderLoopGuard.isIgnoredFileName("upload.1337part"))
        assertTrue(WatchFolderLoopGuard.isIgnoredFileName("file.crdownload"))
        assertTrue(WatchFolderLoopGuard.isIgnoredFileName(".nomedia"))
        assertTrue(WatchFolderLoopGuard.isIgnoredFileName("thumbs.1337db"))
        assertTrue(WatchFolderLoopGuard.isIgnoredFileName("hashes.1337hash"))
        assertFalse(WatchFolderLoopGuard.isIgnoredFileName("IMG_1024.JPG"))

        assertTrue(WatchFolderRuleCodec.matchesGlob("IMG_1024.JPG", "*.jpg; *.png"))
        assertTrue(WatchFolderRuleCodec.matchesGlob("shot_a.png", "shot_?.png"))
        assertFalse(WatchFolderRuleCodec.matchesGlob("notes.txt", "*.jpg; *.png"))

        assertFalse(guard.ledger.wasProcessedUnchanged("r1", outFile))
        guard.ledger.markProcessed("r1", outFile)
        assertTrue(guard.ledger.wasProcessedUnchanged("r1", outFile))
        outFile.writeText("changed-content-length")
        assertFalse(guard.ledger.wasProcessedUnchanged("r1", outFile))
    }
}
