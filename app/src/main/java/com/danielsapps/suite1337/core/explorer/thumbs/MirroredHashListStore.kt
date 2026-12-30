package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.canonicalPathSafe
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureNomediaFile
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureWritableDir
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.pruneEmptyParentDirs
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class HashListEntry(
    val fileName: String,
    val sampleSha256: String,
    val fullSha256: String?,
    val sizeBytes: Long,
    val modifiedMs: Long,
) {
    fun isFreshFor(expectedSizeBytes: Long, expectedModifiedMs: Long): Boolean {
        if (expectedSizeBytes >= 0L && sizeBytes != expectedSizeBytes) return false
        if (expectedModifiedMs > 0L && modifiedMs > 0L &&
            abs(modifiedMs - expectedModifiedMs) > TIMESTAMP_TOLERANCE_MS
        ) return false
        return TwoTierFileSha256Hasher.isValidSha256Hex(sampleSha256)
    }

    companion object {
        const val TIMESTAMP_TOLERANCE_MS: Long = 2_000L
    }
}

data class HashFileStats(
    val exists: Boolean = false,
    val fullHashCount: Int = 0,
    val sampleOnlyHashCount: Int = 0,
    val fileSizeBytes: Long = 0L,
)

data class HashReconcileResult(
    val prunedEntries: Int = 0,
    val deletedEmptyHashFile: Boolean = false,
    val bytesReclaimed: Long = 0L,
    val fileStillExists: Boolean = false,
)

/**
 * Co-located per-folder 2-tier SHA-256 hash list store writing UTF-8 TSV `hashes.1337hash`
 * files inside the **exact same mirrored folders** as [MirroredThumbDbStore] (`thumbs.1337db`):
 * `<thumbnailsRootFolderPath>/<Protocol>/<ServerOrVolume>/<RelativePath>/hashes.1337hash`.
 *
 * Guarantees:
 * - Zero writes to remote NAS/cloud shares.
 * - Zero hashing/persistence for paths inside `<thumbnailsRootFolderPath>`.
 * - Cryptomator vault entries live strictly in bounded RAM (0 bytes on disk), cleared on lock/stop.
 * - Shares the exact per-folder non-reentrant `Mutex` with [MirroredThumbDbStore].
 * - Atomic write via `hashes.1337hash.tmp` -> `hashes.1337hash` (`.tmp` skipped by Folder Sync).
 */
class MirroredHashListStore(
    private val thumbDbStore: MirroredThumbDbStore,
) {
    private data class CachedHashMap(
        val filePath: String,
        val fileLength: Long,
        val lastModifiedMs: Long,
        val entries: LinkedHashMap<String, HashListEntry>,
    )

    private val diskCache = object : LinkedHashMap<String, CachedHashMap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedHashMap>?): Boolean =
            size > MAX_CACHED_DISK_FOLDERS
    }
    private val diskCacheLock = Any()

    // Bounded RAM-only map for Cryptomator vaults (zero disk writes).
    private val cryptomatorRamHashes = ConcurrentHashMap<String, LinkedHashMap<String, HashListEntry>>()

    fun resolveHashFile(spec: MirroredThumbFolderSpec): File? {
        if (spec.isCryptomator || spec.providerType == ExplorerProviderType.ARCHIVE) return null
        if (spec.providerType.isLocal && thumbDbStore.isInsideThumbnailsRoot(spec.folderPath)) return null
        val dir = thumbDbStore.resolveMirroredFolderDir(spec) ?: return null
        return File(dir, HASH_FILE_NAME)
    }

    fun resolveHashFileForMirroredDir(mirroredDir: File): File = File(mirroredDir, HASH_FILE_NAME)

    suspend fun lookupFreshEntry(
        spec: MirroredThumbFolderSpec,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long,
    ): HashListEntry? = withContext(Dispatchers.IO) {
        val canonicalName = ThumbCanonicalKeys.entryName(fileName)
        if (spec.isCryptomator) {
            val map = cryptomatorRamHashes[spec.folderKey] ?: return@withContext null
            val entry = synchronized(map) { map[canonicalName] } ?: return@withContext null
            return@withContext entry.takeIf { it.isFreshFor(expectedSizeBytes, expectedModifiedMs) }
        }
        val hashFile = resolveHashFile(spec) ?: return@withContext null
        val dir = hashFile.parentFile ?: return@withContext null
        thumbDbStore.lockForMirroredDir(dir).withLock {
            if (!hashFile.isFile) {
                evictFolderCache(spec.folderKey)
                return@withLock null
            }
            val map = loadEntriesLocked(spec.folderKey, hashFile)
            val entry = map[canonicalName] ?: return@withLock null
            entry.takeIf { it.isFreshFor(expectedSizeBytes, expectedModifiedMs) }
        }
    }

    suspend fun loadFolderEntries(spec: MirroredThumbFolderSpec): Map<String, HashListEntry> =
        withContext(Dispatchers.IO) {
            if (spec.isCryptomator) {
                val map = cryptomatorRamHashes[spec.folderKey] ?: return@withContext emptyMap()
                return@withContext synchronized(map) { LinkedHashMap(map) }
            }
            val hashFile = resolveHashFile(spec) ?: return@withContext emptyMap()
            val dir = hashFile.parentFile ?: return@withContext emptyMap()
            thumbDbStore.lockForMirroredDir(dir).withLock {
                if (!hashFile.isFile) {
                    evictFolderCache(spec.folderKey)
                    return@withLock emptyMap()
                }
                LinkedHashMap(loadEntriesLocked(spec.folderKey, hashFile))
            }
        }

    suspend fun upsertEntry(spec: MirroredThumbFolderSpec, entry: HashListEntry): File? =
        upsertEntries(spec, listOf(entry))

    suspend fun upsertEntries(
        spec: MirroredThumbFolderSpec,
        entries: Collection<HashListEntry>,
    ): File? = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext resolveHashFile(spec)
        if (spec.providerType == ExplorerProviderType.ARCHIVE) return@withContext null
        if (spec.providerType.isLocal && thumbDbStore.isInsideThumbnailsRoot(spec.folderPath)) {
            return@withContext null
        }
        if (spec.isCryptomator) {
            upsertCryptomatorRam(spec.folderKey, entries)
            return@withContext null
        }
        val hashFile = resolveHashFile(spec) ?: return@withContext null
        val dir = hashFile.parentFile ?: return@withContext null
        thumbDbStore.lockForMirroredDir(dir).withLock {
            upsertEntriesLocked(spec, hashFile, entries)
        }
    }

    suspend fun upgradeFullSha256(
        spec: MirroredThumbFolderSpec,
        fileName: String,
        sizeBytes: Long,
        modifiedMs: Long,
        sampleSha256: String,
        fullSha256: String,
    ): File? {
        val normSample = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(sampleSha256) ?: return null
        val normFull = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(fullSha256) ?: return null
        return upsertEntry(
            spec,
            HashListEntry(
                fileName = ThumbCanonicalKeys.entryName(fileName),
                sampleSha256 = normSample,
                fullSha256 = normFull,
                sizeBytes = sizeBytes,
                modifiedMs = modifiedMs.coerceAtLeast(0L),
            ),
        )
    }

    suspend fun pruneDeletedEntries(
        spec: MirroredThumbFolderSpec,
        deletedFileNames: Collection<String>,
    ): HashReconcileResult = withContext(Dispatchers.IO) {
        if (deletedFileNames.isEmpty()) return@withContext HashReconcileResult()
        if (spec.isCryptomator) {
            val map = cryptomatorRamHashes[spec.folderKey] ?: return@withContext HashReconcileResult()
            var removed = 0
            synchronized(map) {
                for (name in deletedFileNames) {
                    if (map.remove(ThumbCanonicalKeys.entryName(name)) != null) removed++
                }
            }
            return@withContext HashReconcileResult(prunedEntries = removed)
        }
        val hashFile = resolveHashFile(spec) ?: return@withContext HashReconcileResult()
        val dir = hashFile.parentFile ?: return@withContext HashReconcileResult()
        thumbDbStore.lockForMirroredDir(dir).withLock {
            pruneEntriesLocked(spec, hashFile, deletedFileNames)
        }
    }

    suspend fun reconcileFolderListing(
        spec: MirroredThumbFolderSpec,
        liveEntries: List<ExplorerNode>,
        showHiddenFiles: Boolean,
        explicitHashFile: File? = null,
    ): HashReconcileResult = withContext(Dispatchers.IO) {
        if (spec.isCryptomator) return@withContext HashReconcileResult()
        val hashFile = explicitHashFile ?: resolveHashFile(spec) ?: return@withContext HashReconcileResult()
        val dir = hashFile.parentFile ?: return@withContext HashReconcileResult()
        thumbDbStore.lockForMirroredDir(dir).withLock {
            reconcileListingLocked(spec, hashFile, liveEntries, showHiddenFiles)
        }
    }

    /** Caller MUST hold `thumbDbStore.lockForMirroredDir(hashFile.parentFile)`. */
    internal fun upsertEntriesLocked(
        spec: MirroredThumbFolderSpec,
        hashFile: File,
        entries: Collection<HashListEntry>,
    ): File? {
        if (entries.isEmpty()) return hashFile.takeIf { it.isFile }
        val dir = hashFile.parentFile ?: return null
        if (!ensureWritableDir(dir)) return null
        val root = thumbDbStore.resolveEffectiveRootDir()
        ensureNomediaFile(root)
        val merged = if (hashFile.isFile) LinkedHashMap(loadEntriesLocked(spec.folderKey, hashFile)) else LinkedHashMap()
        var changed = false
        for (raw in entries) {
            val cleanName = ThumbCanonicalKeys.entryName(raw.fileName)
            val normSample = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(raw.sampleSha256) ?: continue
            val normFull = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(raw.fullSha256)
            if (cleanName.isBlank()) continue
            val existing = merged[cleanName]
            // Avoid downgrading a fresh fullSha256 back to sample-only for identical size/mtime.
            val effectiveFull = if (
                normFull == null &&
                existing != null &&
                existing.fullSha256 != null &&
                existing.sizeBytes == raw.sizeBytes &&
                existing.sampleSha256 == normSample &&
                (raw.modifiedMs <= 0L || existing.modifiedMs <= 0L ||
                    abs(existing.modifiedMs - raw.modifiedMs) <= HashListEntry.TIMESTAMP_TOLERANCE_MS)
            ) {
                existing.fullSha256
            } else {
                normFull
            }
            val next = HashListEntry(
                fileName = cleanName,
                sampleSha256 = normSample,
                fullSha256 = effectiveFull,
                sizeBytes = raw.sizeBytes.coerceAtLeast(0L),
                modifiedMs = raw.modifiedMs.coerceAtLeast(0L),
            )
            if (existing != next) {
                merged[cleanName] = next
                changed = true
            }
        }
        if (!changed && hashFile.isFile) return hashFile
        if (merged.isEmpty()) {
            deleteHashFileLocked(spec.folderKey, hashFile)
            return null
        }
        val written = writeHashFileAtomicLocked(spec, hashFile, merged)
        if (written) {
            thumbDbStore.recordSourceMapping(root, File(dir, MirroredThumbDbStore.DB_FILE_NAME), spec)
            updateDiskCache(spec.folderKey, hashFile, merged)
            return hashFile
        }
        return null
    }

    /** Caller MUST hold `thumbDbStore.lockForMirroredDir(hashFile.parentFile)`. */
    internal fun pruneEntriesLocked(
        spec: MirroredThumbFolderSpec,
        hashFile: File,
        deletedFileNames: Collection<String>,
    ): HashReconcileResult {
        if (!hashFile.isFile || deletedFileNames.isEmpty()) {
            return HashReconcileResult(fileStillExists = hashFile.isFile)
        }
        val toDrop = deletedFileNames.mapTo(HashSet()) { ThumbCanonicalKeys.entryName(it) }
        val current = LinkedHashMap(loadEntriesLocked(spec.folderKey, hashFile))
        var removed = 0
        val it = current.entries.iterator()
        while (it.hasNext()) {
            if (it.next().key in toDrop) {
                it.remove()
                removed++
            }
        }
        if (removed == 0) return HashReconcileResult(fileStillExists = true)
        val beforeLen = hashFile.length().coerceAtLeast(0L)
        if (current.isEmpty()) {
            deleteHashFileLocked(spec.folderKey, hashFile)
            return HashReconcileResult(
                prunedEntries = removed,
                deletedEmptyHashFile = true,
                bytesReclaimed = beforeLen,
                fileStillExists = false,
            )
        }
        writeHashFileAtomicLocked(spec, hashFile, current)
        updateDiskCache(spec.folderKey, hashFile, current)
        val afterLen = hashFile.length().coerceAtLeast(0L)
        return HashReconcileResult(
            prunedEntries = removed,
            bytesReclaimed = (beforeLen - afterLen).coerceAtLeast(0L),
            fileStillExists = true,
        )
    }

    /** Caller MUST hold `thumbDbStore.lockForMirroredDir(hashFile.parentFile)`. */
    internal fun reconcileListingLocked(
        spec: MirroredThumbFolderSpec,
        hashFile: File,
        liveEntries: List<ExplorerNode>,
        showHiddenFiles: Boolean,
    ): HashReconcileResult {
        if (!hashFile.isFile) return HashReconcileResult(fileStillExists = false)
        val current = loadEntriesLocked(spec.folderKey, hashFile)
        if (current.isEmpty()) {
            val oldLen = hashFile.length().coerceAtLeast(0L)
            deleteHashFileLocked(spec.folderKey, hashFile)
            return HashReconcileResult(deletedEmptyHashFile = true, bytesReclaimed = oldLen)
        }
        val liveFilesByName = HashMap<String, ExplorerNode>((liveEntries.size * 4 / 3) + 1)
        for (i in liveEntries.indices) {
            val n = liveEntries[i]
            if (!n.isDirectory) {
                liveFilesByName[ThumbCanonicalKeys.entryName(n.name)] = n
            }
        }
        val survivors = LinkedHashMap<String, HashListEntry>(current.size)
        var pruned = 0
        for ((name, entry) in current) {
            if (!showHiddenFiles && name.startsWith(".")) {
                survivors[name] = entry
                continue
            }
            val live = liveFilesByName[name]
            if (live != null && entry.isFreshFor(live.sizeBytes, live.modifiedMs)) {
                survivors[name] = entry
            } else {
                pruned++
            }
        }
        if (pruned == 0) return HashReconcileResult(fileStillExists = true)
        val beforeLen = hashFile.length().coerceAtLeast(0L)
        if (survivors.isEmpty()) {
            deleteHashFileLocked(spec.folderKey, hashFile)
            return HashReconcileResult(
                prunedEntries = pruned,
                deletedEmptyHashFile = true,
                bytesReclaimed = beforeLen,
                fileStillExists = false,
            )
        }
        writeHashFileAtomicLocked(spec, hashFile, survivors)
        updateDiskCache(spec.folderKey, hashFile, survivors)
        val afterLen = hashFile.length().coerceAtLeast(0L)
        return HashReconcileResult(
            prunedEntries = pruned,
            bytesReclaimed = (beforeLen - afterLen).coerceAtLeast(0L),
            fileStillExists = true,
        )
    }

    /** Caller MUST hold `thumbDbStore.lockForMirroredDir(hashFile.parentFile)`. */
    internal fun migrateSameFolderLocked(
        spec: MirroredThumbFolderSpec,
        hashFile: File,
        srcName: String,
        dstName: String,
        newSizeBytes: Long,
        newModifiedMs: Long,
    ): Boolean {
        if (!hashFile.isFile) return false
        val cSrc = ThumbCanonicalKeys.entryName(srcName)
        val cDst = ThumbCanonicalKeys.entryName(dstName)
        val current = LinkedHashMap(loadEntriesLocked(spec.folderKey, hashFile))
        val entry = current.remove(cSrc) ?: return false
        val effSize = if (newSizeBytes >= 0L) newSizeBytes else entry.sizeBytes
        val effMtime = if (newModifiedMs > 0L) newModifiedMs else entry.modifiedMs
        current[cDst] = entry.copy(fileName = cDst, sizeBytes = effSize, modifiedMs = effMtime)
        writeHashFileAtomicLocked(spec, hashFile, current)
        updateDiskCache(spec.folderKey, hashFile, current)
        return true
    }

    /** Caller MUST hold `thumbDbStore.lockForMirroredDir(srcDir)` (or both src/dst locks). */
    internal fun takeEntryForMoveLocked(
        srcSpec: MirroredThumbFolderSpec,
        srcHashFile: File,
        srcName: String,
    ): HashListEntry? {
        if (srcSpec.isCryptomator) {
            val map = cryptomatorRamHashes[srcSpec.folderKey] ?: return null
            return synchronized(map) { map.remove(ThumbCanonicalKeys.entryName(srcName)) }
        }
        if (!srcHashFile.isFile) return null
        val cSrc = ThumbCanonicalKeys.entryName(srcName)
        val current = LinkedHashMap(loadEntriesLocked(srcSpec.folderKey, srcHashFile))
        val entry = current.remove(cSrc) ?: return null
        if (current.isEmpty()) {
            deleteHashFileLocked(srcSpec.folderKey, srcHashFile)
        } else {
            writeHashFileAtomicLocked(srcSpec, srcHashFile, current)
            updateDiskCache(srcSpec.folderKey, srcHashFile, current)
        }
        return entry
    }

    suspend fun migrateCrossFolderMove(
        srcSpec: MirroredThumbFolderSpec,
        dstSpec: MirroredThumbFolderSpec,
        srcName: String,
        dstName: String,
        newSizeBytes: Long,
        newModifiedMs: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        if (srcSpec.isCryptomator || dstSpec.isCryptomator) return@withContext false
        val srcFile = resolveHashFile(srcSpec) ?: return@withContext false
        val dstFile = resolveHashFile(dstSpec) ?: return@withContext false
        val srcDir = srcFile.parentFile ?: return@withContext false
        val dstDir = dstFile.parentFile ?: return@withContext false
        val cSrc = ThumbCanonicalKeys.entryName(srcName)
        val cDst = ThumbCanonicalKeys.entryName(dstName)
        val srcCanon = srcDir.canonicalPathSafe()
        val dstCanon = dstDir.canonicalPathSafe()
        if (srcCanon.equals(dstCanon, ignoreCase = true)) {
            return@withContext thumbDbStore.lockForMirroredDir(srcDir).withLock {
                migrateSameFolderLocked(srcSpec, srcFile, cSrc, cDst, newSizeBytes, newModifiedMs)
            }
        }
        val firstDir = if (srcCanon <= dstCanon) srcDir else dstDir
        val secondDir = if (srcCanon <= dstCanon) dstDir else srcDir
        thumbDbStore.lockForMirroredDir(firstDir).withLock {
            thumbDbStore.lockForMirroredDir(secondDir).withLock {
                val moved = takeEntryForMoveLocked(srcSpec, srcFile, cSrc) ?: return@withLock false
                val effSize = if (newSizeBytes >= 0L) newSizeBytes else moved.sizeBytes
                val effMtime = if (newModifiedMs > 0L) newModifiedMs else moved.modifiedMs
                upsertEntriesLocked(
                    dstSpec,
                    dstFile,
                    listOf(moved.copy(fileName = cDst, sizeBytes = effSize, modifiedMs = effMtime)),
                )
                val root = thumbDbStore.resolveEffectiveRootDir()
                val srcThumbDb = File(srcDir, MirroredThumbDbStore.DB_FILE_NAME)
                if (!srcThumbDb.isFile && !srcFile.isFile) {
                    thumbDbStore.evictAndRemoveManifestEntryLocked(root, srcSpec.folderKey, srcThumbDb)
                    pruneEmptyParentDirs(srcDir, root)
                }
                true
            }
        }
    }

    internal fun deleteHashFileLocked(folderKey: String, hashFile: File): Boolean {
        val dir = hashFile.parentFile
        ThumbPackSelfWriteGuard.recordWrite(hashFile.absolutePath)
        val deleted = runCatching { !hashFile.exists() || hashFile.delete() }.getOrDefault(false)
        if (dir != null) {
            val tmp = File(dir, HASH_TMP_FILE_NAME)
            if (tmp.exists()) runCatching { tmp.delete() }
        }
        evictFolderCache(folderKey)
        return deleted
    }

    fun inspectHashFile(hashFile: File): HashFileStats {
        if (!hashFile.isFile) return HashFileStats()
        var fullCount = 0
        var sampleOnlyCount = 0
        runCatching {
            BufferedReader(InputStreamReader(hashFile.inputStream(), StandardCharsets.UTF_8), 16 * 1024).use { reader ->
                var first = true
                while (true) {
                    val line = reader.readLine() ?: break
                    if (first) {
                        first = false
                        if (line.startsWith(HEADER_PREFIX)) continue
                    }
                    if (line.isBlank() || line.startsWith("#")) continue
                    val tab1 = line.indexOf('\t')
                    if (tab1 <= 0) continue
                    val fullField = line.substring(0, tab1)
                    if (fullField == "-") sampleOnlyCount++ else if (fullField.length == 64) fullCount++
                }
            }
        }
        return HashFileStats(
            exists = true,
            fullHashCount = fullCount,
            sampleOnlyHashCount = sampleOnlyCount,
            fileSizeBytes = hashFile.length().coerceAtLeast(0L),
        )
    }

    fun releaseFolderCache(spec: MirroredThumbFolderSpec) {
        if (!spec.isCryptomator) {
            evictFolderCache(spec.folderKey)
        }
    }

    fun invalidateDeletedLocalPath(deletedPath: String) {
        val normTarget = deletedPath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        synchronized(diskCacheLock) {
            val it = diskCache.entries.iterator()
            while (it.hasNext()) {
                val cachedPath = it.next().value.filePath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
                if (cachedPath == normTarget || cachedPath.startsWith("$normTarget/")) {
                    it.remove()
                }
            }
        }
    }

    /** Clears all RAM hash caches (called on app stop, trim memory, or Cryptomator vault lock). */
    fun evictMemoryCaches() {
        synchronized(diskCacheLock) { diskCache.clear() }
        cryptomatorRamHashes.clear()
    }

    fun clearCryptomatorHashes(folderKeyPrefix: String? = null) {
        if (folderKeyPrefix == null) {
            cryptomatorRamHashes.clear()
        } else {
            cryptomatorRamHashes.keys.removeAll { it.startsWith(folderKeyPrefix) }
        }
    }

    fun cachedDiskFolderCount(): Int = synchronized(diskCacheLock) { diskCache.size }

    fun cryptomatorRamFolderCount(): Int = cryptomatorRamHashes.size

    private fun evictFolderCache(folderKey: String) {
        synchronized(diskCacheLock) { diskCache.remove(folderKey) }
    }

    private fun upsertCryptomatorRam(folderKey: String, entries: Collection<HashListEntry>) {
        if (cryptomatorRamHashes.size >= MAX_CRYPTOMATOR_FOLDERS && !cryptomatorRamHashes.containsKey(folderKey)) {
            val firstKey = cryptomatorRamHashes.keys().let { if (it.hasMoreElements()) it.nextElement() else null }
            if (firstKey != null) cryptomatorRamHashes.remove(firstKey)
        }
        val map = cryptomatorRamHashes.computeIfAbsent(folderKey) { LinkedHashMap() }
        synchronized(map) {
            for (raw in entries) {
                val cleanName = ThumbCanonicalKeys.entryName(raw.fileName)
                val normSample = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(raw.sampleSha256) ?: continue
                val normFull = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(raw.fullSha256)
                map[cleanName] = HashListEntry(
                    fileName = cleanName,
                    sampleSha256 = normSample,
                    fullSha256 = normFull,
                    sizeBytes = raw.sizeBytes.coerceAtLeast(0L),
                    modifiedMs = raw.modifiedMs.coerceAtLeast(0L),
                )
            }
        }
    }

    private fun loadEntriesLocked(folderKey: String, hashFile: File): LinkedHashMap<String, HashListEntry> {
        val len = hashFile.length()
        val mtime = hashFile.lastModified()
        synchronized(diskCacheLock) {
            diskCache[folderKey]?.let { cached ->
                if (cached.filePath == hashFile.absolutePath &&
                    cached.fileLength == len &&
                    cached.lastModifiedMs == mtime
                ) {
                    return cached.entries
                }
            }
        }
        val parsed = readHashFileFromDisk(hashFile)
        updateDiskCache(folderKey, hashFile, parsed)
        return parsed
    }

    private fun updateDiskCache(
        folderKey: String,
        hashFile: File,
        entries: LinkedHashMap<String, HashListEntry>,
    ) {
        if (!hashFile.isFile) {
            evictFolderCache(folderKey)
            return
        }
        synchronized(diskCacheLock) {
            diskCache[folderKey] = CachedHashMap(
                filePath = hashFile.absolutePath,
                fileLength = hashFile.length(),
                lastModifiedMs = hashFile.lastModified(),
                entries = LinkedHashMap(entries),
            )
        }
    }

    private fun readHashFileFromDisk(hashFile: File): LinkedHashMap<String, HashListEntry> {
        val out = LinkedHashMap<String, HashListEntry>()
        if (!hashFile.isFile) return out
        runCatching {
            BufferedReader(InputStreamReader(hashFile.inputStream(), StandardCharsets.UTF_8), 32 * 1024).use { reader ->
                var firstLine = true
                while (true) {
                    val line = reader.readLine() ?: break
                    if (firstLine) {
                        firstLine = false
                        if (line.startsWith(HEADER_PREFIX)) continue
                    }
                    if (line.isBlank() || line.startsWith("#")) continue
                    val entry = parseTsvLine(line) ?: continue
                    out[entry.fileName] = entry
                }
            }
        }
        return out
    }

    private fun writeHashFileAtomicLocked(
        spec: MirroredThumbFolderSpec,
        hashFile: File,
        entries: Map<String, HashListEntry>,
    ): Boolean {
        val dir = hashFile.parentFile ?: return false
        val tmpFile = File(dir, HASH_TMP_FILE_NAME)
        val sourceFolderUri = formatSourceFolderUri(spec)
        return runCatching {
            ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
            ThumbPackSelfWriteGuard.recordWrite(hashFile.absolutePath)
            val sorted = entries.values.sortedBy { it.fileName }
            BufferedWriter(OutputStreamWriter(tmpFile.outputStream(), StandardCharsets.UTF_8), 32 * 1024).use { w ->
                w.write(HEADER_PREFIX)
                w.write(escapeTsv(sourceFolderUri))
                w.append('\n')
                for (entry in sorted) {
                    w.write(entry.fullSha256 ?: "-")
                    w.append('\t')
                    w.write(entry.sampleSha256)
                    w.append('\t')
                    w.write(entry.sizeBytes.toString())
                    w.append('\t')
                    w.write(entry.modifiedMs.toString())
                    w.append('\t')
                    w.write(escapeTsv(entry.fileName))
                    w.append('\n')
                }
            }
            runCatching {
                Files.move(
                    tmpFile.toPath(),
                    hashFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.onFailure {
                Files.move(tmpFile.toPath(), hashFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            ThumbPackSelfWriteGuard.recordWrite(hashFile.absolutePath)
            true
        }.getOrElse {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            false
        }
    }

    private fun formatSourceFolderUri(spec: MirroredThumbFolderSpec): String {
        val norm = ExplorerPathUtils.normalizePath(spec.folderPath)
        val cleanServer = com.danielsapps.suite1337.core.remote.smb.RemoteCanonicalIdentity.stripProtocolBadgePrefix(spec.serverLabelOrHost)
        return when {
            spec.providerType == ExplorerProviderType.SMB && cleanServer.isNotBlank() ->
                "smb://$cleanServer$norm"
            spec.providerType.isLocal -> norm
            cleanServer.isNotBlank() ->
                "${spec.providerType.name.lowercase(Locale.ROOT)}://$cleanServer$norm"
            else -> "${spec.mountId}:$norm"
        }
    }

    companion object {
        const val HASH_FILE_NAME = "hashes.1337hash"
        const val HASH_TMP_FILE_NAME = "hashes.1337hash.tmp"
        const val HEADER_PREFIX = "# 1337HASH2\t"
        private const val MAX_CACHED_DISK_FOLDERS = 16
        private const val MAX_CRYPTOMATOR_FOLDERS = 64

        fun isHashListFileName(name: String): Boolean =
            name.equals(HASH_FILE_NAME, ignoreCase = true)

        internal fun escapeTsv(value: String): String {
            val sb = StringBuilder(value.length)
            for (c in value) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '\t' -> sb.append("\\t")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        internal fun unescapeTsv(value: String): String {
            if (value.indexOf('\\') < 0) return value
            val sb = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '\\' && i + 1 < value.length) {
                    when (val next = value[i + 1]) {
                        '\\' -> sb.append('\\')
                        't' -> sb.append('\t')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        else -> {
                            sb.append('\\')
                            sb.append(next)
                        }
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }

        internal fun parseTsvLine(line: String): HashListEntry? {
            val parts = line.split('\t', limit = 5)
            if (parts.size != 5) return null
            val fullRaw = parts[0]
            val full = if (fullRaw == "-") null else TwoTierFileSha256Hasher.normalizeSha256HexOrNull(fullRaw) ?: return null
            val sample = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(parts[1]) ?: return null
            val size = parts[2].toLongOrNull() ?: return null
            val mtime = parts[3].toLongOrNull() ?: return null
            val name = ThumbCanonicalKeys.entryName(unescapeTsv(parts[4]))
            if (name.isBlank()) return null
            return HashListEntry(
                fileName = name,
                sampleSha256 = sample,
                fullSha256 = full,
                sizeBytes = size,
                modifiedMs = mtime,
            )
        }
    }
}
