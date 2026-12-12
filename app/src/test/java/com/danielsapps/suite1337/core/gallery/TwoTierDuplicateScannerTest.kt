package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbWebpMemoryCache
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TwoTierDuplicateScannerTest {

    @Rule
    @JvmField
    val tempDir = TemporaryFolder()

    private class FakeRemoteItem(
        val name: String,
        val bytes: ByteArray,
        val modifiedMs: Long = 1_760_000_000_000L,
        val spec: MirroredThumbFolderSpec,
    ) {
        val bytesRead = AtomicLong(0L)
        val fullReads = AtomicLong(0L)
    }

    private fun newStore(root: File): MirroredThumbDbStore = MirroredThumbDbStore(
        webpMemory = ThumbWebpMemoryCache(maxBytes = 4 * 1024 * 1024),
        configuredRootProvider = { root.absolutePath },
        fallbackRootProvider = { root },
    )

    private fun makeAccess(
        readCounterByName: ConcurrentHashMap<String, Pair<AtomicLong, AtomicLong>>? = null,
    ): TwoTierDuplicateAccess<FakeRemoteItem> = object : TwoTierDuplicateAccess<FakeRemoteItem> {
        override fun sizeBytes(item: FakeRemoteItem): Long = item.bytes.size.toLong()
        override fun modifiedMs(item: FakeRemoteItem): Long = item.modifiedMs
        override fun fileName(item: FakeRemoteItem): String = item.name
        override fun folderSpec(item: FakeRemoteItem): MirroredThumbFolderSpec = item.spec
        override fun isLocal(item: FakeRemoteItem): Boolean = false
        override fun isTier1LanRemote(item: FakeRemoteItem): Boolean = true

        override suspend fun computeForThreshold(
            item: FakeRemoteItem,
            threshold: ThumbHashFullReadThreshold,
        ): TwoTierSha256Result = TwoTierFileSha256Hasher.computeForThreshold(
            sizeBytes = item.bytes.size.toLong(),
            threshold = threshold,
            isLocal = false,
            isTier1LanRemote = true,
            openFullStream = {
                item.fullReads.incrementAndGet()
                item.bytesRead.addAndGet(item.bytes.size.toLong())
                readCounterByName?.get(item.name)?.second?.incrementAndGet()
                ByteArrayInputStream(item.bytes)
            },
            readWindow = { off, len ->
                item.bytesRead.addAndGet(len.toLong())
                readCounterByName?.get(item.name)?.first?.addAndGet(len.toLong())
                val start = off.toInt()
                item.bytes.copyOfRange(start, start + len)
            },
        )

        override suspend fun computeFull(item: FakeRemoteItem): TwoTierSha256Result {
            item.fullReads.incrementAndGet()
            item.bytesRead.addAndGet(item.bytes.size.toLong())
            return TwoTierFileSha256Hasher.computeFullFromStream(
                sizeBytes = item.bytes.size.toLong(),
                openStream = { ByteArrayInputStream(item.bytes) },
            )
        }
    }

    @Test
    fun `two same-size 25MiB remote files differing in middle or tail window reject after strictly 192KiB`() = runBlocking {
        val store = newStore(tempDir.newFolder("thumbs_dup_reject"))
        val spec = MirroredThumbFolderSpec(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            folderPath = "/RAW",
            serverLabelOrHost = "KESTREL04",
        )
        val size = 25 * 1024 * 1024
        val base = ByteArray(size) { i -> (i * 37 and 0xFF).toByte() }
        val midOffset = ((size.toLong() - 65_536L) / 2L).toInt() + 123
        val diffMid = base.copyOf().apply { this[midOffset] = (this[midOffset].toInt() xor 0xFF).toByte() }
        val diffTail = base.copyOf().apply { this[size - 10] = (this[size - 10].toInt() xor 0xFF).toByte() }

        val a = FakeRemoteItem("A.DNG", base, spec = spec)
        val b = FakeRemoteItem("B.DNG", diffMid, spec = spec)
        val c = FakeRemoteItem("C.DNG", diffTail, spec = spec)

        val clusters = TwoTierDuplicateFinderEngine.findExactDuplicateClusters(
            items = listOf(a, b, c),
            access = makeAccess(),
            hashStore = store.hashListStore,
            threshold = ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
            persistHashes = true,
        )
        assertTrue(clusters.isEmpty())
        listOf(a, b, c).forEach { item ->
            assertEquals("${item.name} must perform 0 full reads", 0L, item.fullReads.get())
            assertEquals(
                "${item.name} must read strictly 192 KiB",
                TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES,
                item.bytesRead.get(),
            )
        }
    }

    @Test
    fun `sample collision with hidden 1-byte diff is rejected after fullSha256 upgrade while true duplicates confirm and persist`() = runBlocking {
        val store = newStore(tempDir.newFolder("thumbs_dup_confirm"))
        val spec = MirroredThumbFolderSpec(
            mountId = "smb_kestrel04",
            providerType = ExplorerProviderType.SMB,
            folderPath = "/Videos",
            serverLabelOrHost = "KESTREL04",
        )
        val size = 5 * 1024 * 1024
        val original = ByteArray(size) { i -> ((i * 19 + 5) and 0xFF).toByte() }
        val clone = original.copyOf()
        // Offset 300_000 is strictly between head [0, 65_536) and mid [2_588_672, +65_536)
        val sneakyDiff = original.copyOf().apply { this[300_000] = (this[300_000].toInt() xor 0x01).toByte() }

        val itemOrig = FakeRemoteItem("orig.mp4", original, spec = spec)
        val itemClone = FakeRemoteItem("clone.mp4", clone, spec = spec)
        val itemSneaky = FakeRemoteItem("sneaky.mp4", sneakyDiff, spec = spec)

        val clusters = TwoTierDuplicateFinderEngine.findExactDuplicateClusters(
            items = listOf(itemOrig, itemClone, itemSneaky),
            access = makeAccess(),
            hashStore = store.hashListStore,
            threshold = ThumbHashFullReadThreshold.SMART_TIERED_16MB_LOCAL_4MB_REMOTE,
            persistHashes = true,
        )
        assertEquals(1, clusters.size)
        val names = clusters.single().items.map { it.name }.toSet()
        assertEquals(setOf("orig.mp4", "clone.mp4"), names)
        assertEquals(1L, itemOrig.fullReads.get())
        assertEquals(1L, itemClone.fullReads.get())
        assertEquals(1L, itemSneaky.fullReads.get())

        // Upgraded fullSha256 digests must be persisted into hashes.1337hash
        val cachedSneaky = store.hashListStore.lookupFreshEntry(spec, "sneaky.mp4", size.toLong(), 1_760_000_000_000L)
        assertNotNull(cachedSneaky)
        assertNotNull(cachedSneaky!!.fullSha256)
        val cachedOrig = store.hashListStore.lookupFreshEntry(spec, "orig.mp4", size.toLong(), 1_760_000_000_000L)
        assertEquals(clusters.single().fullSha256, cachedOrig?.fullSha256)
    }
}
