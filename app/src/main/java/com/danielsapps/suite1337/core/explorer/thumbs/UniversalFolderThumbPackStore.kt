package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.remote.smb.ExplorerRemoteThumbMode
import com.danielsapps.suite1337.core.remote.smb.SmbStorageClient
import com.danielsapps.suite1337.core.security.Hashing
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Universal index-only RAM + range-read + EOF-append `.1337thumbs.pack` v2 store shared by
 * Explorer and Gallery across all writable local, `.nomedia`, SAF, SMB, SFTP, FTPS, WebDAV,
 * Nextcloud, and Cryptomator folders. Falls back to `cacheDir/thumb_pack_fallback/` strictly on
 * read-only mounts or access-denied errors.
 */
class UniversalFolderThumbPackStore(
    val fallbackCacheRootDir: File,
    private val maxInMemoryIndices: Int = DEFAULT_MAX_IN_MEMORY_INDICES,
    private val maxCachedSlices: Int = DEFAULT_MAX_CACHED_SLICES,
    private val maxCachedSliceBytes: Long = DEFAULT_MAX_CACHED_SLICE_BYTES,
    private val v1LegacyDecoder: ((ByteArray) -> List<PackWriteItem>?)? = null
) {
    enum class WriteOutcome {
        IN_FOLDER_APPENDED,
        IN_FOLDER_COMPACTED,
        IN_FOLDER_WRITTEN,
        READ_ONLY_FALLBACK,
        FAILED
    }

    private data class SliceKey(
        val folderKey: String,
        val fileName: String,
        val sizeBytes: Long,
        val modifiedMs: Long
    )

    private val folderMutexes = ConcurrentHashMap<String, Mutex>()
    private val indexCache: MutableMap<String, PackV2Index> = Collections.synchronizedMap(
        object : LinkedHashMap<String, PackV2Index>(maxInMemoryIndices + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PackV2Index>?): Boolean =
                size > maxInMemoryIndices
        }
    )

    private val sliceLock = Any()
    private val sliceCache = LinkedHashMap<SliceKey, ByteArray>(maxCachedSlices + 1, 0.75f, true)
    private var sliceCacheBytes = 0L

    /**
     * Shared RAM LRU of decoded WebP thumbnails (512 entries / <= 16 MiB). Populated the moment a
     * thumbnail is decoded or seeded so rows render before the batched EOF append reaches the share.
     */
    val webpMemory = ThumbWebpMemoryCache()

    private val queuedAppends = ConcurrentHashMap<String, ConcurrentHashMap<String, PackWriteItem>>()

    fun putWebpImmediate(folderKey: String, fileName: String, sourceSizeBytes: Long, sourceModifiedMs: Long, bytes: ByteArray) =
        webpMemory.put(folderKey, fileName, sourceSizeBytes, sourceModifiedMs, bytes)

    fun getWebpImmediate(folderKey: String, fileName: String, expectedSizeBytes: Long, expectedModifiedMs: Long): ByteArray? =
        webpMemory.get(folderKey, fileName, expectedSizeBytes, expectedModifiedMs)

    /** Queues [item] for the next v2 append of [folderKey]; returns the queued count for that folder. */
    fun queueForAppend(folderKey: String, item: PackWriteItem): Int {
        val q = queuedAppends.computeIfAbsent(folderKey) { ConcurrentHashMap() }
        q[item.fileName] = item
        return q.size
    }

    fun queuedAppendCount(folderKey: String): Int = queuedAppends[folderKey]?.size ?: 0

    /** Appends everything queued for [folderKey] in one EOF batch; keeps items on failure. */
    suspend fun flushQueued(folderKey: String, backend: ThumbPackStorageBackend): WriteOutcome? {
        val q = queuedAppends[folderKey] ?: return null
        val snapshot = q.values.toList()
        if (snapshot.isEmpty()) return null
        val outcome = appendBatch(folderKey, backend, snapshot)
        if (outcome != WriteOutcome.FAILED) snapshot.forEach { q.remove(it.fileName, it) }
        return outcome
    }

    fun evictMemoryCaches() {
        webpMemory.clear()
        indexCache.clear()
        synchronized(sliceLock) {
            sliceCache.clear()
            sliceCacheBytes = 0L
        }
    }

    fun invalidateFolder(folderKey: String) {
        webpMemory.invalidateFolder(folderKey)
        indexCache.remove(folderKey)
        synchronized(sliceLock) {
            val iter = sliceCache.entries.iterator()
            while (iter.hasNext()) {
                val e = iter.next()
                if (e.key.folderKey == folderKey) {
                    sliceCacheBytes -= e.value.size
                    iter.remove()
                }
            }
        }
    }

    fun fallbackPackFile(folderKey: String): File {
        val dir = File(fallbackCacheRootDir, FALLBACK_DIR_NAME).apply { mkdirs() }
        return File(dir, "${Hashing.sha256Hex(folderKey, 16)}.pack")
    }

    suspend fun loadIndexOnly(folderKey: String, backend: ThumbPackStorageBackend): PackV2Index? =
        withContext(Dispatchers.IO) {
            indexCache[folderKey]?.let { return@withContext it }
            val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
            mutex.withLock {
                indexCache[folderKey]?.let { return@withLock it }
                val activeBackend = resolveReadableBackend(folderKey, backend) ?: return@withLock null
                val loaded = readIndexFromBackend(activeBackend) ?: return@withLock null
                indexCache[folderKey] = loaded
                loaded
            }
        }

    suspend fun lookupBlob(
        folderKey: String,
        backend: ThumbPackStorageBackend,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long
    ): ByteArray? = withContext(Dispatchers.IO) {
        val key = SliceKey(folderKey, fileName, expectedSizeBytes, expectedModifiedMs)
        getSliceFromRam(key)?.let { return@withContext it }

        val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
        mutex.withLock {
            getSliceFromRam(key)?.let { return@withLock it }
            val primaryIdx = indexCache[folderKey] ?: readIndexFromBackend(backend)?.also { indexCache[folderKey] = it }
            val entry = primaryIdx?.entries?.get(fileName)
            val resolvedBackend = if (entry != null) backend else {
                val fb = LocalFolderThumbPackBackend(fallbackPackFile(folderKey).parentFile ?: fallbackCacheRootDir)
                val fbFile = fallbackPackFile(folderKey)
                if (!fbFile.isFile) return@withLock null
                val fbIdx = readIndexFromSingleFile(fbFile) ?: return@withLock null
                val fbEntry = fbIdx.entries[fileName] ?: return@withLock null
                if (!isFresh(fbEntry, expectedSizeBytes, expectedModifiedMs)) return@withLock null
                val slice = readFileSlice(fbFile, fbEntry.blobOffset, fbEntry.blobLength) ?: return@withLock null
                putSliceInRam(key, slice)
                return@withLock slice
            }
            if (entry == null || !isFresh(entry, expectedSizeBytes, expectedModifiedMs)) return@withLock null
            val slice = resolvedBackend.readRange(entry.blobOffset, entry.blobLength) ?: return@withLock null
            putSliceInRam(key, slice)
            slice
        }
    }

    suspend fun appendBatch(
        folderKey: String,
        backend: ThumbPackStorageBackend,
        items: List<PackWriteItem>
    ): WriteOutcome = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext WriteOutcome.IN_FOLDER_APPENDED
        val mutex = folderMutexes.computeIfAbsent(folderKey) { Mutex() }
        mutex.withLock {
            val outcome = if (!backend.isReadOnlyMount) {
                writeIntoBackend(folderKey, backend, items)
            } else {
                null
            }
            if (outcome != null) {
                items.forEach {
                    putSliceInRam(SliceKey(folderKey, it.fileName, it.sourceSizeBytes, it.sourceModifiedMs), it.encodedBytes)
                    webpMemory.put(folderKey, it.fileName, it.sourceSizeBytes, it.sourceModifiedMs, it.encodedBytes)
                }
                return@withLock outcome
            }
            // Strict read-only / access-denied fallback
            val fbFile = fallbackPackFile(folderKey)
            val ok = writeIntoFallbackFile(fbFile, items)
            if (ok) {
                items.forEach {
                    putSliceInRam(SliceKey(folderKey, it.fileName, it.sourceSizeBytes, it.sourceModifiedMs), it.encodedBytes)
                    webpMemory.put(folderKey, it.fileName, it.sourceSizeBytes, it.sourceModifiedMs, it.encodedBytes)
                }
                WriteOutcome.READ_ONLY_FALLBACK
            } else {
                WriteOutcome.FAILED
            }
        }
    }

    private suspend fun writeIntoBackend(
        folderKey: String,
        backend: ThumbPackStorageBackend,
        items: List<PackWriteItem>
    ): WriteOutcome? {
        val len = backend.fileLength()
        if (len == null || len == 0L) {
            val bytes = FolderThumbPackCodec.encodeFullV2(items)
            if (!backend.writeAtomicFull(bytes)) return null
            val fresh = parseIndexFromFullBytes(bytes)
            if (fresh != null) indexCache[folderKey] = fresh
            return WriteOutcome.IN_FOLDER_WRITTEN
        }
        val existingIdx = indexCache[folderKey]?.takeIf { it.totalFileLength == len }
            ?: readIndexFromBackend(backend)
        if (existingIdx == null) {
            // Possible legacy v1 pack -> read & upgrade transparently to v2
            val raw = backend.readRange(0L, len.coerceAtMost(FolderThumbPackCodec.MAX_PACK_SIZE_BYTES).toInt())
            val merged = LinkedHashMap<String, PackWriteItem>()
            if (raw != null && FolderThumbPackCodec.isV1Header(raw)) {
                v1LegacyDecoder?.invoke(raw)?.forEach { merged[it.fileName] = it }
            }
            items.forEach { merged[it.fileName] = it }
            val bytes = FolderThumbPackCodec.encodeFullV2(merged.values.toList())
            if (!backend.writeAtomicFull(bytes)) return null
            parseIndexFromFullBytes(bytes)?.let { indexCache[folderKey] = it }
            return WriteOutcome.IN_FOLDER_WRITTEN
        }

        // Calculate new deadBytes if replacing existing entries
        val updatedEntries = LinkedHashMap(existingIdx.entries)
        var newDead = existingIdx.footer.deadBytes.toLong()
        val appendBuf = ByteArrayOutputStream(items.sumOf { it.encodedBytes.size })
        var cursorOffset = existingIdx.footer.indexOffset
        items.forEach { item ->
            updatedEntries[item.fileName]?.let { prev -> newDead += prev.blobLength.toLong() }
            val offset = cursorOffset
            appendBuf.write(item.encodedBytes)
            cursorOffset += item.encodedBytes.size.toLong()
            updatedEntries[item.fileName] = PackV2IndexEntry(
                fileName = item.fileName,
                sourceSizeBytes = item.sourceSizeBytes,
                sourceModifiedMs = item.sourceModifiedMs,
                blobOffset = offset,
                blobLength = item.encodedBytes.size,
                width = item.width,
                height = item.height,
                format = item.format
            )
        }
        val deadInt = newDead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val tail = FolderThumbPackCodec.encodeIndexAndFooter(updatedEntries.values, cursorOffset, deadInt)
        val estimatedTotal = cursorOffset + tail.size.toLong()

        if (shouldCompact(newDead, estimatedTotal)) {
            val compactedItems = compactAllFromBackend(backend, existingIdx, items)
            if (compactedItems != null) {
                val compactedBytes = FolderThumbPackCodec.encodeFullV2(compactedItems)
                if (!backend.writeAtomicFull(compactedBytes)) return null
                parseIndexFromFullBytes(compactedBytes)?.let { indexCache[folderKey] = it }
                return WriteOutcome.IN_FOLDER_COMPACTED
            }
        }

        if (backend.supportsInPlaceWrite) {
            val appendedBlobs = appendBuf.toByteArray()
            val payload = ByteArray(appendedBlobs.size + tail.size)
            System.arraycopy(appendedBlobs, 0, payload, 0, appendedBlobs.size)
            System.arraycopy(tail, 0, payload, appendedBlobs.size, tail.size)
            if (!backend.writeAtOffsetAndTruncate(existingIdx.footer.indexOffset, payload, truncateToEnd = true)) {
                return null
            }
            val newFooter = FolderThumbPackCodec.parseFooter(
                tail.copyOfRange(tail.size - FolderThumbPackCodec.FOOTER_SIZE_V2, tail.size),
                estimatedTotal
            )
            if (newFooter != null) {
                indexCache[folderKey] = PackV2Index(newFooter, estimatedTotal, updatedEntries)
            } else {
                indexCache.remove(folderKey)
            }
            return WriteOutcome.IN_FOLDER_APPENDED
        }

        // Provider without in-place write (Cryptomator/WebDAV/FTPS/SAF): rebuild atomically
        val fullItems = compactAllFromBackend(backend, existingIdx, items) ?: items
        val fullBytes = FolderThumbPackCodec.encodeFullV2(fullItems)
        if (!backend.writeAtomicFull(fullBytes)) return null
        parseIndexFromFullBytes(fullBytes)?.let { indexCache[folderKey] = it }
        return WriteOutcome.IN_FOLDER_WRITTEN
    }

    private suspend fun compactAllFromBackend(
        backend: ThumbPackStorageBackend,
        existingIdx: PackV2Index,
        newItems: List<PackWriteItem>
    ): List<PackWriteItem>? {
        val merged = LinkedHashMap<String, PackWriteItem>(existingIdx.entries.size + newItems.size)
        val newNames = newItems.mapTo(HashSet()) { it.fileName }
        for (entry in existingIdx.entries.values) {
            if (entry.fileName in newNames || entry.blobLength <= 0) continue
            val slice = backend.readRange(entry.blobOffset, entry.blobLength) ?: continue
            merged[entry.fileName] = PackWriteItem(
                fileName = entry.fileName,
                sourceSizeBytes = entry.sourceSizeBytes,
                sourceModifiedMs = entry.sourceModifiedMs,
                width = entry.width,
                height = entry.height,
                format = entry.format,
                encodedBytes = slice
            )
        }
        newItems.forEach { merged[it.fileName] = it }
        return merged.values.toList()
    }

    private fun writeIntoFallbackFile(fbFile: File, items: List<PackWriteItem>): Boolean = runCatching {
        fbFile.parentFile?.mkdirs()
        if (!fbFile.isFile || fbFile.length() < FolderThumbPackCodec.FOOTER_SIZE_V2) {
            val bytes = FolderThumbPackCodec.encodeFullV2(items)
            fbFile.writeBytes(bytes)
            return@runCatching true
        }
        val idx = readIndexFromSingleFile(fbFile)
        if (idx == null) {
            fbFile.writeBytes(FolderThumbPackCodec.encodeFullV2(items))
            return@runCatching true
        }
        val updated = LinkedHashMap(idx.entries)
        var dead = idx.footer.deadBytes.toLong()
        val appendBuf = ByteArrayOutputStream(items.sumOf { it.encodedBytes.size })
        var cursor = idx.footer.indexOffset
        items.forEach { item ->
            updated[item.fileName]?.let { dead += it.blobLength.toLong() }
            appendBuf.write(item.encodedBytes)
            updated[item.fileName] = PackV2IndexEntry(
                item.fileName, item.sourceSizeBytes, item.sourceModifiedMs,
                cursor, item.encodedBytes.size, item.width, item.height, item.format
            )
            cursor += item.encodedBytes.size.toLong()
        }
        val tail = FolderThumbPackCodec.encodeIndexAndFooter(updated.values, cursor, dead.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        if (shouldCompact(dead, cursor + tail.size)) {
            val merged = LinkedHashMap<String, PackWriteItem>()
            val newNames = items.mapTo(HashSet()) { it.fileName }
            idx.entries.values.forEach { rec ->
                if (rec.fileName in newNames) return@forEach
                readFileSlice(fbFile, rec.blobOffset, rec.blobLength)?.let { bytes ->
                    merged[rec.fileName] = PackWriteItem(rec.fileName, rec.sourceSizeBytes, rec.sourceModifiedMs, rec.width, rec.height, rec.format, bytes)
                }
            }
            items.forEach { merged[it.fileName] = it }
            val tmp = File(fbFile.parentFile, "${fbFile.name}.tmp")
            tmp.writeBytes(FolderThumbPackCodec.encodeFullV2(merged.values.toList()))
            if (fbFile.exists()) fbFile.delete()
            if (!tmp.renameTo(fbFile)) { fbFile.writeBytes(tmp.readBytes()); tmp.delete() }
            return@runCatching true
        }
        RandomAccessFile(fbFile, "rw").use { raf ->
            raf.seek(idx.footer.indexOffset)
            raf.write(appendBuf.toByteArray())
            raf.write(tail)
            raf.setLength(cursor + tail.size.toLong())
        }
        true
    }.getOrDefault(false)

    private suspend fun resolveReadableBackend(folderKey: String, primary: ThumbPackStorageBackend): ThumbPackStorageBackend? {
        if (primary.fileLength() != null) return primary
        val fb = fallbackPackFile(folderKey)
        return if (fb.isFile) object : ThumbPackStorageBackend {
            override val isReadOnlyMount = true
            override val supportsInPlaceWrite = false
            override suspend fun fileLength(): Long? = fb.length().takeIf { it > 0L }
            override suspend fun readRange(offset: Long, length: Int): ByteArray? = readFileSlice(fb, offset, length)
            override suspend fun writeAtOffsetAndTruncate(offset: Long, bytes: ByteArray, truncateToEnd: Boolean) = false
            override suspend fun writeAtomicFull(bytes: ByteArray) = false
        } else null
    }

    private suspend fun readIndexFromBackend(backend: ThumbPackStorageBackend): PackV2Index? {
        val len = backend.fileLength() ?: return null
        if (len < FolderThumbPackCodec.FOOTER_SIZE_V2 || len > FolderThumbPackCodec.MAX_PACK_SIZE_BYTES) return null
        val footerBytes = backend.readRange(len - FolderThumbPackCodec.FOOTER_SIZE_V2, FolderThumbPackCodec.FOOTER_SIZE_V2) ?: return null
        val footer = FolderThumbPackCodec.parseFooter(footerBytes, len) ?: return null
        val indexBytes = if (footer.indexLength == 0) ByteArray(0) else {
            backend.readRange(footer.indexOffset, footer.indexLength) ?: return null
        }
        return FolderThumbPackCodec.parseIndex(indexBytes, footer, len)
    }

    private fun readIndexFromSingleFile(file: File): PackV2Index? = runCatching {
        val len = file.length()
        if (len < FolderThumbPackCodec.FOOTER_SIZE_V2) return@runCatching null
        val footerBytes = readFileSlice(file, len - FolderThumbPackCodec.FOOTER_SIZE_V2, FolderThumbPackCodec.FOOTER_SIZE_V2) ?: return@runCatching null
        val footer = FolderThumbPackCodec.parseFooter(footerBytes, len) ?: return@runCatching null
        val idxBytes = if (footer.indexLength == 0) ByteArray(0) else readFileSlice(file, footer.indexOffset, footer.indexLength) ?: return@runCatching null
        FolderThumbPackCodec.parseIndex(idxBytes, footer, len)
    }.getOrNull()

    private fun readFileSlice(file: File, offset: Long, length: Int): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            if (offset < 0L || offset >= raf.length()) return@use null
            val want = minOf(length.toLong(), raf.length() - offset).toInt()
            val buf = ByteArray(want)
            raf.seek(offset)
            raf.readFully(buf)
            buf
        }
    }.getOrNull()

    private fun parseIndexFromFullBytes(bytes: ByteArray): PackV2Index? {
        if (bytes.size < FolderThumbPackCodec.FOOTER_SIZE_V2) return null
        val footer = FolderThumbPackCodec.parseFooter(bytes.copyOfRange(bytes.size - FolderThumbPackCodec.FOOTER_SIZE_V2, bytes.size), bytes.size.toLong()) ?: return null
        val idxStart = footer.indexOffset.toInt()
        return FolderThumbPackCodec.parseIndex(bytes.copyOfRange(idxStart, idxStart + footer.indexLength), footer, bytes.size.toLong())
    }

    private fun getSliceFromRam(key: SliceKey): ByteArray? = synchronized(sliceLock) { sliceCache[key] }

    private fun putSliceInRam(key: SliceKey, bytes: ByteArray) {
        synchronized(sliceLock) {
            sliceCache.remove(key)?.let { sliceCacheBytes -= it.size }
            sliceCache[key] = bytes
            sliceCacheBytes += bytes.size
            val iter = sliceCache.entries.iterator()
            while (iter.hasNext() && (sliceCache.size > maxCachedSlices || sliceCacheBytes > maxCachedSliceBytes)) {
                val removed = iter.next()
                sliceCacheBytes -= removed.value.size
                iter.remove()
            }
        }
    }

    private fun isFresh(entry: PackV2IndexEntry, expectedSize: Long, expectedModifiedMs: Long): Boolean {
        if (expectedSize >= 0L && entry.sourceSizeBytes != expectedSize) return false
        if (expectedModifiedMs > 0L && abs(entry.sourceModifiedMs - expectedModifiedMs) > TIMESTAMP_TOLERANCE_MS) return false
        return true
    }

    companion object {
        const val FALLBACK_DIR_NAME = "thumb_pack_fallback"
        const val V2_APPEND_BATCH_SIZE = 50
        const val COMPACTION_MIN_DEAD_BYTES = 8L * 1024L * 1024L
        const val COMPACTION_DEAD_RATIO = 0.25
        const val DEFAULT_MAX_IN_MEMORY_INDICES = 32
        const val DEFAULT_MAX_CACHED_SLICES = 256
        const val DEFAULT_MAX_CACHED_SLICE_BYTES = 16L * 1024L * 1024L
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L

        fun shouldCompact(deadBytes: Long, totalFileBytes: Long): Boolean =
            deadBytes > COMPACTION_MIN_DEAD_BYTES &&
                deadBytes.toDouble() / totalFileBytes.coerceAtLeast(1L).toDouble() > COMPACTION_DEAD_RATIO

        fun isFolderPackEnabled(
            globalMode: ExplorerRemoteThumbMode,
            mountId: String,
            folderPath: String,
            folderOverrides: Map<String, Boolean>
        ): Boolean {
            if (globalMode == ExplorerRemoteThumbMode.OFF) return false
            val key = "$mountId::${ExplorerPathUtils.normalizePath(folderPath)}"
            return folderOverrides[key] ?: true
        }
    }
}
