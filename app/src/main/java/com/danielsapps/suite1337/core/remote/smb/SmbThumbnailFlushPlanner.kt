package com.danielsapps.suite1337.core.remote.smb

import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache.ThumbEntry
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Flush cadence for `.1337thumbs.pack` v2 EOF appends from a folder sweep:
 * 1. The **first visible-viewport batch** flushes as soon as Tier 0 drains or after [FIRST_BATCH_COUNT]
 *    (`12`) new thumbnails;
 * 2. then every [STEADY_BATCH_COUNT] (`50`) off-screen Tier 2 items;
 * 3. plus a final drain / abort flush driven by the caller.
 *
 * Only entries produced since the previous successful flush are ever appended (never the whole folder).
 */
internal class V2FlushPlanner(
    private val firstBatchCount: Int = FIRST_BATCH_COUNT,
    private val steadyBatchCount: Int = STEADY_BATCH_COUNT
) {
    private val pending = ConcurrentHashMap<String, ThumbEntry>()
    private val firstViewportFlushed = AtomicBoolean(false)

    val pendingCount: Int get() = pending.size

    fun add(entry: ThumbEntry) {
        pending[entry.fileName] = entry
    }

    fun snapshot(): List<ThumbEntry> = pending.values.toList()

    fun markFlushed(flushed: List<ThumbEntry>) {
        flushed.forEach { pending.remove(it.fileName, it) }
    }

    fun shouldFlush(tier0Drained: Boolean): Boolean {
        val n = pending.size
        if (n == 0) return false
        if (!firstViewportFlushed.get()) {
            if (n >= firstBatchCount || tier0Drained) {
                firstViewportFlushed.set(true)
                return true
            }
            return false
        }
        return n >= steadyBatchCount
    }

    companion object {
        const val FIRST_BATCH_COUNT = 12
        const val STEADY_BATCH_COUNT = 50
    }
}

/** Fired the moment a thumbnail's WebP bytes become servable from RAM (decode, seed, or pack read). */
data class ThumbReadyEvent(val mountId: String, val folderPath: String, val virtualPath: String)
