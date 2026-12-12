package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerEntry
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TwoTierFileSha256AndMirroredHashStoreTest {

    @Rule
    @JvmField
    val tempDir = TemporaryFolder()

    private fun newStore(root: File): MirroredThumbDbStore = MirroredThumbDbStore(
        webpMemory = ThumbWebpMemoryCache(maxBytes = 8 * 1024 * 1024),
        configuredRootProvider = { root.absolutePath },
        fallbackRootProvider = { root },
    )

    private fun deterministicBytes(size: Int, seed: Int): ByteArray =
        ByteArray(size) { i -> ((i * 131 + (i ushr 8) * 17 + seed) and 0xFF).toByte() }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun smbSpec(folderPath: String): MirroredThumbFolderSpec = MirroredThumbFolderSpec(
        mountId = "smb_kestrel04",
        providerType = ExplorerProviderType.SMB,
        folderPath = folderPath,
        serverLabelOrHost = "KESTREL04",
    )

    private fun smbNode(
        folderPath: String,
        name: String,
        isDirectory: Boolean = false,
        sizeBytes: Long = 2_048L,
        modifiedMs: Long = 1_760_000_000_000L,
        isHidden: Boolean = name.startsWith("."),
    ): ExplorerNode {
        val full = if (folderPath == "/") "/$name" else "${folderPath.trimEnd('/')}/$name"
        return ExplorerEntry(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            path = full,
            name = name,
            kind = if (isDirectory) ExplorerNodeKind.DIRECTORY else ExplorerNodeKind.FILE,
            sizeBytes = if (isDirectory) 0L else sizeBytes,
            lastModifiedMs = modifiedMs,
            uriString = "smb://KESTREL04$full",
            isHidden = isHidden,
        )
    }

    private fun packItem(
        name: String,
        bytes: ByteArray,
        sizeBytes: Long = 2_048L,
        modifiedMs: Long = 1_760_000_000_000L,
    ): PackWriteItem = PackWriteItem(
        fileName = name,
        sourceSizeBytes = sizeBytes,
        sourceModifiedMs = modifiedMs,
        width = 256,
        height = 256,
        format = ThumbPackFormatCode.WEBP,
        encodedBytes = bytes,
    )

    @Test
    fun `two tier hasher matches across tee streams file sync and 3-window reads at all sizes`() = runBlocking {
        val sizes = intArrayOf(
            0,
            65_536,
            196_608, // exact 192 KiB boundary (sample == full)
            196_609, // 192 KiB + 1 (8-byte BE size + 3 x 64 KiB windows)
            3 * 1024 * 1024,
            10 * 1024 * 1024,
            30 * 1024 * 1024,
        )
        for ((idx, size) in sizes.withIndex()) {
            val data = deterministicBytes(size, seed = idx + 7)
            val f = tempDir.newFile("sample_${size}_$idx.bin").apply { writeBytes(data) }
            val expectedFull = sha256Hex(data)

            val fileRes = TwoTierFileSha256Hasher.hashFileSync(f)
            assertEquals("size=$size full mismatch", expectedFull, fileRes.fullSha256)

            val teeIn = TwoTierTeeInputStream(ByteArrayInputStream(data), size.toLong())
            teeIn.use { s ->
                val sink = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                while (true) {
                    val n = s.read(buf)
                    if (n <= 0) break
                    sink.write(buf, 0, n)
                }
                assertEquals(size, sink.size())
            }
            val inRes = teeIn.hasher.finish()
            assertEquals("size=$size teeIn full", expectedFull, inRes.fullSha256)
            assertEquals("size=$size teeIn sample", fileRes.sampleSha256, inRes.sampleSha256)

            val rawOut = ByteArrayOutputStream()
            val teeOut = TwoTierTeeOutputStream(rawOut, size.toLong())
            teeOut.use { s -> s.write(data) }
            val outRes = teeOut.hasher.finish()
            assertEquals("size=$size teeOut full", expectedFull, outRes.fullSha256)
            assertEquals("size=$size teeOut sample", fileRes.sampleSha256, outRes.sampleSha256)

            val winRes = TwoTierFileSha256Hasher.computeSampleOnlyFromWindows(
                sizeBytes = size.toLong(),
                readWindow = { off, len ->
                    val start = off.toInt()
                    val end = (start + len).coerceAtMost(data.size)
                    data.copyOfRange(start, end)
                },
            )
            assertEquals("size=$size window sample", fileRes.sampleSha256, winRes.sampleSha256)
            if (size.toLong() <= TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES) {
                assertEquals("size=$size <=192KiB sample==full", expectedFull, fileRes.sampleSha256)
                assertEquals("size=$size <=192KiB win full", expectedFull, winRes.fullSha256)
            } else {
                assertNotEquals("size=$size >192KiB sample!=full", expectedFull, fileRes.sampleSha256)
                assertNull("size=$size >192KiB window fullSha256 must be null", winRes.fullSha256)
            }
        }
    }

    @Test
    fun `smart tiered threshold reads strictly 192KiB for 30MiB tier1 remote and full for smaller or complete streams`() = runBlocking {
        val threshold = ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE
        assertEquals(16L * 1024L * 1024L, threshold.maxFullReadBytes(isLocal = true, isTier1LanRemote = false))
        assertEquals(4L * 1024L * 1024L, threshold.maxFullReadBytes(isLocal = false, isTier1LanRemote = true))
        assertEquals(1L * 1024L * 1024L, threshold.maxFullReadBytes(isLocal = false, isTier1LanRemote = false))

        // 30 MiB Tier-1 remote RAW -> strictly 192 KiB (3 x 64 KiB) read, fullSha256 == null
        val remote30MiB = 30L * 1024L * 1024L
        val readBytesRemote = AtomicLong(0L)
        val fullStreamOpened = AtomicLong(0L)
        val res30 = TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = remote30MiB,
            threshold = threshold,
            isLocal = false,
            isTier1LanRemote = true,
            openFullStream = {
                fullStreamOpened.incrementAndGet()
                ByteArrayInputStream(ByteArray(0))
            },
            readWindow = { off, len ->
                readBytesRemote.addAndGet(len.toLong())
                ByteArray(len) { i -> (((off + i) * 29L) and 0xFFL).toByte() }
            },
        )
        assertEquals(0L, fullStreamOpened.get())
        assertEquals(TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES, readBytesRemote.get())
        assertNull(res30.fullSha256)
        assertTrue(TwoTierFileSha256Hasher.isValidSha256Hex(res30.sampleSha256))

        // 3 MiB Tier-1 remote -> full stream read
        val data3 = deterministicBytes(3 * 1024 * 1024, seed = 11)
        val res3 = TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = data3.size.toLong(),
            threshold = threshold,
            isLocal = false,
            isTier1LanRemote = true,
            openFullStream = { ByteArrayInputStream(data3) },
            readWindow = { _, _ -> throw AssertionError("Should stream in full") },
        )
        assertEquals(sha256Hex(data3), res3.fullSha256)

        // 10 MiB local -> full stream read
        val data10 = deterministicBytes(10 * 1024 * 1024, seed = 19)
        val res10 = TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = data10.size.toLong(),
            threshold = threshold,
            isLocal = true,
            isTier1LanRemote = false,
            openFullStream = { ByteArrayInputStream(data10) },
            readWindow = { _, _ -> throw AssertionError("Should stream in full") },
        )
        assertEquals(sha256Hex(data10), res10.fullSha256)

        // 512 KiB Tier-2 remote -> full stream read
        val data512k = deterministicBytes(512 * 1024, seed = 23)
        val res512 = TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = data512k.size.toLong(),
            threshold = threshold,
            isLocal = false,
            isTier1LanRemote = false,
            openFullStream = { ByteArrayInputStream(data512k) },
            readWindow = { _, _ -> throw AssertionError("Should stream in full") },
        )
        assertEquals(sha256Hex(data512k), res512.fullSha256)

        // Already-decoded complete stream -> always records both sample + full regardless of size
        val completeRes = TwoTierFileSha256Hasher.hashCompleteByteArray(data3)
        assertEquals(sha256Hex(data3), completeRes.fullSha256)
        assertTrue(TwoTierFileSha256Hasher.isValidSha256Hex(completeRes.sampleSha256))
    }

    @Test
    fun `mirrored hashes 1337hash co-locates with thumbs 1337db escapes TSV and honors thumbroot and cryptomator guards`() = runBlocking {
        val thumbRoot = tempDir.newFolder("thumb_root")
        val remoteShare = tempDir.newFolder("remote_share_192_168_47_182")
        val store = newStore(thumbRoot)
        val hashStore = store.hashListStore
        val spec = smbSpec("/Photos/Trip")

        val trickyName = "raw\tfile\\name\n1.JPG"
        val thumbBytes = deterministicBytes(2_048, seed = 3)
        val fullHex = "a".repeat(64)
        val sampleHex = "b".repeat(64)
        val sampleOnlyHex = "c".repeat(64)

        val dbFile = store.upsertEntries(spec, listOf(packItem(trickyName, thumbBytes, 4_000L, 1_760_000_000_000L)))
        assertNotNull(dbFile)
        val hashFile = hashStore.upsertEntries(
            spec,
            listOf(
                HashListEntry(trickyName, sampleHex, fullHex, 4_000L, 1_760_000_000_000L),
                HashListEntry("clip.mp4", sampleOnlyHex, null, 25_000_000L, 1_760_000_000_000L),
            ),
        )
        assertNotNull(hashFile)
        assertEquals(dbFile!!.parentFile!!.canonicalPath, hashFile!!.parentFile!!.canonicalPath)
        assertTrue(hashFile.name == MirroredHashListStore.HASH_FILE_NAME)
        assertTrue(remoteShare.listFiles().isNullOrEmpty())

        val lines = hashFile.readLines(Charsets.UTF_8)
        assertTrue(lines.first().startsWith("# 1337HASH2\t"))
        assertTrue(lines.any { it.startsWith("-\t$sampleOnlyHex\t25000000\t") && it.endsWith("\tclip.mp4") })

        val roundTripped = hashStore.lookupFreshEntry(spec, trickyName, 4_000L, 1_760_000_000_000L)
        assertNotNull(roundTripped)
        assertEquals(fullHex, roundTripped!!.fullSha256)
        assertEquals(sampleHex, roundTripped.sampleSha256)

        // Never writes inside <thumbnailsRootFolderPath>
        val insideSpec = MirroredThumbFolderSpec(
            mountId = "local_primary",
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = File(thumbRoot, "SMB/KESTREL04").absolutePath,
        )
        assertNull(hashStore.upsertEntry(insideSpec, HashListEntry("x.bin", sampleHex, fullHex, 100L, 1_760_000_000_000L)))

        // Cryptomator stays RAM-only (0 disk writes) and clears on lock
        val cryptoSpec = MirroredThumbFolderSpec(
            mountId = "crypto_vault_1",
            providerType = ExplorerProviderType.CRYPTOMATOR,
            folderPath = "/Unlocked",
        )
        assertNull(hashStore.upsertEntry(cryptoSpec, HashListEntry("secret.jpg", sampleHex, fullHex, 500L, 1_760_000_000_000L)))
        assertNotNull(hashStore.lookupFreshEntry(cryptoSpec, "secret.jpg", 500L, 1_760_000_000_000L))
        hashStore.clearCryptomatorHashes("crypto_vault_1")
        assertNull(hashStore.lookupFreshEntry(cryptoSpec, "secret.jpg", 500L, 1_760_000_000_000L))
    }

    @Test
    fun `reconcile prune rename and move keep thumbs 1337db and hashes 1337hash synchronized`() = runBlocking {
        val thumbRoot = tempDir.newFolder("thumb_sync")
        val store = newStore(thumbRoot)
        val hashStore = store.hashListStore
        val parentSpec = smbSpec("/Library/Album")
        val childSpec = smbSpec("/Library/Album/GoneSub")
        val destSpec = smbSpec("/Library/Archive")
        val t0 = 1_760_000_000_000L

        val keepThumb = deterministicBytes(3_000, seed = 1)
        val delThumb = deterministicBytes(3_000, seed = 2)
        val modThumb = deterministicBytes(3_000, seed = 3)
        val hiddenThumb = deterministicBytes(3_000, seed = 4)

        val dbFile = store.upsertEntries(
            parentSpec,
            listOf(
                packItem("keep.jpg", keepThumb, 1_000L, t0),
                packItem("deleted.jpg", delThumb, 2_000L, t0),
                packItem("modified.jpg", modThumb, 3_000L, t0),
                packItem(".secret.jpg", hiddenThumb, 4_000L, t0),
            ),
        )!!
        val hashFile = hashStore.upsertEntries(
            parentSpec,
            listOf(
                HashListEntry("keep.jpg", "1".repeat(64), "2".repeat(64), 1_000L, t0),
                HashListEntry("deleted.jpg", "3".repeat(64), "4".repeat(64), 2_000L, t0),
                HashListEntry("modified.jpg", "5".repeat(64), "6".repeat(64), 3_000L, t0),
                HashListEntry(".secret.jpg", "7".repeat(64), "8".repeat(64), 4_000L, t0),
            ),
        )!!
        val childDb = store.upsertEntries(childSpec, listOf(packItem("child.jpg", keepThumb, 900L, t0)))!!
        val childHash = hashStore.upsertEntry(childSpec, HashListEntry("child.jpg", "9".repeat(64), "a".repeat(64), 900L, t0))!!
        assertTrue(childDb.isFile && childHash.isFile)

        // Live listing excludes deleted.jpg and GoneSub/, updates modified.jpg, and hides dotfiles (showHiddenFiles=false)
        val reconcileRes = store.reconcileFolderListing(
            spec = parentSpec,
            liveEntries = listOf(
                smbNode("/Library/Album", "keep.jpg", sizeBytes = 1_000L, modifiedMs = t0),
                smbNode("/Library/Album", "modified.jpg", sizeBytes = 9_999L, modifiedMs = t0 + 90_000L),
            ),
            showHiddenFiles = false,
        )
        assertTrue(reconcileRes.prunedHashEntries >= 2)
        assertFalse("Child thumbs.1337db must be removed", childDb.exists())
        assertFalse("Child hashes.1337hash must be removed", childHash.exists())
        assertNotNull(hashStore.lookupFreshEntry(parentSpec, "keep.jpg", 1_000L, t0))
        assertNotNull("Dotfile hash must be preserved when showHiddenFiles=false", hashStore.lookupFreshEntry(parentSpec, ".secret.jpg", 4_000L, t0))
        assertNull(hashStore.lookupFreshEntry(parentSpec, "deleted.jpg", 2_000L, t0))
        assertNull(hashStore.lookupFreshEntry(parentSpec, "modified.jpg", 3_000L, t0))

        // Same-folder rename migrates both WebP slice and hash entry
        assertTrue(store.migrateThumbnailOnMoveOrRename(parentSpec, parentSpec, "keep.jpg", "renamed.jpg"))
        assertNull(hashStore.lookupFreshEntry(parentSpec, "keep.jpg", 1_000L, t0))
        assertEquals("2".repeat(64), hashStore.lookupFreshEntry(parentSpec, "renamed.jpg", 1_000L, t0)?.fullSha256)
        assertArrayEquals(keepThumb, store.readThumbnailWebpSync(parentSpec, "renamed.jpg", 1_000L, t0))

        // Cross-folder move migrates both slice and hash entry to Archive/
        assertTrue(store.migrateThumbnailOnMoveOrRename(parentSpec, destSpec, "renamed.jpg", "archived.jpg"))
        assertNull(hashStore.lookupFreshEntry(parentSpec, "renamed.jpg", 1_000L, t0))
        assertEquals("2".repeat(64), hashStore.lookupFreshEntry(destSpec, "archived.jpg", 1_000L, t0)?.fullSha256)
        assertArrayEquals(keepThumb, store.readThumbnailWebpSync(destSpec, "archived.jpg", 1_000L, t0))

        // Immediate delete removes surviving dotfile entry -> empties & deletes parent DB + hash file + empty dirs
        val delRes = store.pruneDeletedEntries(parentSpec, listOf(".secret.jpg"))
        assertTrue(delRes.deletedEmptyHashFile)
        assertFalse(dbFile.exists())
        assertFalse(hashFile.exists())
        assertFalse(dbFile.parentFile!!.exists())
    }
}
