package com.danielsapps.suite1337.core.gallery

import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

interface TwoTierDuplicateAccess<T> {
    fun sizeBytes(item: T): Long
    fun modifiedMs(item: T): Long
    fun fileName(item: T): String
    fun folderSpec(item: T): MirroredThumbFolderSpec?
    fun isLocal(item: T): Boolean
    fun isTier1LanRemote(item: T): Boolean
    suspend fun computeForThreshold(item: T, threshold: ThumbHashFullReadThreshold): TwoTierSha256Result?
    suspend fun computeFull(item: T): TwoTierSha256Result?
}

data class TwoTierDuplicateCluster<T>(
    val fullSha256: String,
    val items: List<T>,
)

/**
 * Pure-JVM 2-tier exact duplicate finder:
 * 1. Group `sizeBytes > 0` candidates by identical `sizeBytes`.
 * 2. Reuse cached `hashes.1337hash` entries or compute `192 KiB` `sampleSha256` for files above
 *    [threshold] (single-pass full+sample for files at/below cutoff), immediately discarding
 *    same-size files whose `sampleSha256` differs.
 * 3. Upgrade only `(sizeBytes, sampleSha256)`-colliding clusters to `fullSha256` before emitting
 *    confirmed duplicates, persisting upgraded digests back into `hashes.1337hash` when enabled.
 */
object TwoTierDuplicateFinderEngine {
    suspend fun <T> findExactDuplicateClusters(
        items: List<T>,
        access: TwoTierDuplicateAccess<T>,
        hashStore: MirroredHashListStore?,
        threshold: ThumbHashFullReadThreshold,
        persistHashes: Boolean,
        onStage1Progress: (processed: Int, total: Int) -> Unit = { _, _ -> },
        onStage2Progress: (processed: Int, total: Int) -> Unit = { _, _ -> },
    ): List<TwoTierDuplicateCluster<T>> {
        val candidates = items
            .filter { access.sizeBytes(it) > 0L }
            .groupBy { access.sizeBytes(it) }
            .values
            .filter { it.size >= 2 }
            .flatten()
        if (candidates.isEmpty()) return emptyList()

        data class SampleState<T>(
            val item: T,
            val spec: MirroredThumbFolderSpec?,
            val sampleSha256: String,
            val fullSha256: String?,
            val hadCachedEntry: Boolean,
        )

        val sampleBuckets = LinkedHashMap<String, MutableList<SampleState<T>>>()
        candidates.forEachIndexed { idx, item ->
            coroutineContext.ensureActive()
            onStage1Progress(idx + 1, candidates.size)
            val size = access.sizeBytes(item)
            val mtime = access.modifiedMs(item)
            val name = access.fileName(item)
            val spec = access.folderSpec(item)
            val cached = if (hashStore != null && spec != null) {
                hashStore.lookupFreshEntry(spec, name, size, mtime)
            } else null
            val state = if (cached != null) {
                SampleState(item, spec, cached.sampleSha256, cached.fullSha256, hadCachedEntry = true)
            } else {
                val computed = runCatching { access.computeForThreshold(item, threshold) }.getOrNull()
                    ?: return@forEachIndexed
                if (persistHashes && hashStore != null && spec != null) {
                    runCatching {
                        hashStore.upsertEntry(
                            spec,
                            HashListEntry(
                                fileName = name,
                                sampleSha256 = computed.sampleSha256,
                                fullSha256 = computed.fullSha256,
                                sizeBytes = size,
                                modifiedMs = mtime.coerceAtLeast(0L),
                            ),
                        )
                    }
                }
                SampleState(item, spec, computed.sampleSha256, computed.fullSha256, hadCachedEntry = false)
            }
            sampleBuckets.getOrPut("$size:${state.sampleSha256}") { mutableListOf() }.add(state)
        }

        val colliding = sampleBuckets.values.filter { it.size >= 2 }.flatten()
        if (colliding.isEmpty()) return emptyList()

        val fullBuckets = LinkedHashMap<String, MutableList<T>>()
        colliding.forEachIndexed { idx, st ->
            coroutineContext.ensureActive()
            onStage2Progress(idx + 1, colliding.size)
            val existingFull = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(st.fullSha256)
            val verifiedFull = if (existingFull != null) {
                existingFull
            } else {
                val upgraded = runCatching { access.computeFull(st.item) }.getOrNull()
                    ?: return@forEachIndexed
                val fullHex = upgraded.fullSha256 ?: return@forEachIndexed
                if (hashStore != null && st.spec != null && (persistHashes || st.hadCachedEntry)) {
                    runCatching {
                        hashStore.upgradeFullSha256(
                            spec = st.spec,
                            fileName = access.fileName(st.item),
                            sizeBytes = access.sizeBytes(st.item),
                            modifiedMs = access.modifiedMs(st.item),
                            sampleSha256 = upgraded.sampleSha256,
                            fullSha256 = fullHex,
                        )
                    }
                }
                fullHex
            }
            fullBuckets.getOrPut(verifiedFull) { mutableListOf() }.add(st.item)
        }

        return fullBuckets.entries
            .filter { it.value.size >= 2 }
            .map { (hash, list) -> TwoTierDuplicateCluster(hash, list) }
            .sortedByDescending { cluster -> cluster.items.sumOf { access.sizeBytes(it) } }
    }
}
