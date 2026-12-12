package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.remote.smb.SmbThumbnailPackCache
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import kotlin.math.abs

/**
 * Canonical `(parentFolder, decodedEntryName)` keys shared by `RemoteExplorerCoilFetcher`,
 * `SmbThumbnailFolderScheduler`, and `.1337thumbs.pack` v2 index entries, so a Coil URI containing
 * `%20` always matches the raw `shot 1.jpg` filename written by the sweep.
 */
object ThumbCanonicalKeys {
    fun folderKey(mountId: String, folderPath: String): String =
        "$mountId::${SmbThumbnailPackCache.normalizeFolderPath(folderPath)}"

    fun entryName(rawName: String): String = SmbUriAndHostResolver.decodeSingleUriSegment(rawName)
}

/**
 * Pure-Kotlin bounded LRU (`512` entries / `<= 16 MiB`) of decoded `256x256` WebP thumbnails. Entries
 * are inserted immediately upon decode (or `Thumbs.db` / `@eaDir` seeding), long before the batched
 * `.1337thumbs.pack` v2 EOF append reaches the NAS, so visible rows never wait for a flush.
 */
class ThumbWebpMemoryCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val maxBytes: Long = DEFAULT_MAX_BYTES
) {
    private class Entry(val sizeBytes: Long, val modifiedMs: Long, val bytes: ByteArray)

    private val lock = Any()
    private val map = LinkedHashMap<String, Entry>(maxEntries + 1, 0.75f, true)
    private var totalBytes = 0L

    private fun key(folderKey: String, fileName: String) = "$folderKey\u0000${ThumbCanonicalKeys.entryName(fileName)}"

    fun put(folderKey: String, fileName: String, sourceSizeBytes: Long, sourceModifiedMs: Long, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size.toLong() > maxBytes) return
        synchronized(lock) {
            val k = key(folderKey, fileName)
            map.remove(k)?.let { totalBytes -= it.bytes.size }
            map[k] = Entry(sourceSizeBytes, sourceModifiedMs, bytes)
            totalBytes += bytes.size
            val iter = map.entries.iterator()
            while (iter.hasNext() && (map.size > maxEntries || totalBytes > maxBytes)) {
                val eldest = iter.next()
                totalBytes -= eldest.value.bytes.size
                iter.remove()
            }
        }
    }

    /** Returns cached WebP bytes when the stored source size/mtime still match (unknown expectations match). */
    fun get(folderKey: String, fileName: String, expectedSizeBytes: Long, expectedModifiedMs: Long): ByteArray? =
        synchronized(lock) {
            val e = map[key(folderKey, fileName)] ?: return@synchronized null
            if (expectedSizeBytes >= 0L && e.sizeBytes >= 0L && e.sizeBytes != expectedSizeBytes) return@synchronized null
            if (expectedModifiedMs > 0L && e.modifiedMs > 0L && abs(e.modifiedMs - expectedModifiedMs) > TIMESTAMP_TOLERANCE_MS) {
                return@synchronized null
            }
            e.bytes
        }

    fun remove(folderKey: String, fileName: String) {
        synchronized(lock) {
            map.remove(key(folderKey, fileName))?.let { totalBytes -= it.bytes.size }
        }
    }

    fun removeBatch(folderKey: String, fileNames: Collection<String>) {
        if (fileNames.isEmpty()) return
        synchronized(lock) {
            for (name in fileNames) {
                map.remove(key(folderKey, name))?.let { totalBytes -= it.bytes.size }
            }
        }
    }

    fun invalidateFolder(folderKey: String) {
        synchronized(lock) {
            val prefix = "$folderKey\u0000"
            val iter = map.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (e.key.startsWith(prefix)) {
                    totalBytes -= e.value.bytes.size
                    iter.remove()
                }
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            map.clear()
            totalBytes = 0L
        }
    }

    val entryCount: Int get() = synchronized(lock) { map.size }
    val byteCount: Long get() = synchronized(lock) { totalBytes }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 512
        const val DEFAULT_MAX_BYTES = 16L * 1024L * 1024L
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L
    }
}
