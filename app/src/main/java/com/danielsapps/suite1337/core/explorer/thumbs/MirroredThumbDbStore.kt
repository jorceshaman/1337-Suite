package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.canonicalPathSafe
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.compactWithOverridesLocked
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureNomediaFile
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.ensureWritableDir
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.matchesRoot
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.pruneEmptyParentDirs
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.readIndexFromDisk
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.readManifest
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.readSlicePositional
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.relativeFromRoot
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.resolveFallbackMappedSource
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.writeFileAtomic
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbDbHelpers.writeManifest
import com.danielsapps.suite1337.core.settings.AppSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Local-only mirrored thumbnail database store writing **one packed binary v2 `thumbs.1337db`**
 * (`"1337PK02"` footer + compact index + `256×256` WebP slices) per browsed folder beneath the
 * user-chosen Thumbnails Root Folder.
 *
 * Guarantees:
 * - Zero loose viewable `.webp`/`.jpg`/`.png` files under the Thumbnails Root Folder.
 * - Zero `.1337thumbs.pack` writes onto remote servers or inside local media folders.
 * - Cryptomator vault thumbnails stay strictly RAM-only in [webpMemory].
 * - Automatically detects external or in-app deletion of any `thumbs.1337db` file or subtree and
 *   evicts cached index & RAM entries immediately.
 */
class MirroredThumbDbStore(
    val webpMemory: ThumbWebpMemoryCache = ThumbWebpMemoryCache(),
    private val configuredRootProvider: () -> String = { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH },
    private val fallbackRootProvider: () -> File? = { null },
    private val onRootChanged: (String) -> Unit = {}
) {
    internal data class CachedDbIndex(
        val dbFilePath: String,
        val fileLength: Long,
        val lastModifiedMs: Long,
        val index: PackV2Index
    )

    internal val indexCache = ConcurrentHashMap<String, CachedDbIndex>()
    internal val folderLocks = ConcurrentHashMap<String, Mutex>()
    internal val reverseMap = ConcurrentHashMap<String, MappedThumbSourceFolder>()
    internal val manifestLock = Any()

    /** Co-located `hashes.1337hash` store sharing every mirrored folder and per-folder lock. */
    val hashListStore: MirroredHashListStore = MirroredHashListStore(this)

    /** Per-mirrored-folder lock shared by both `thumbs.1337db` and `hashes.1337hash`. */
    internal fun lockForMirroredDir(mirroredDir: File): Mutex =
        folderLocks.computeIfAbsent(mirroredDir.canonicalPathSafe()) { Mutex() }

    internal fun lockForDbFile(dbFile: File): Mutex =
        lockForMirroredDir(dbFile.parentFile ?: dbFile)

    /** Runs [block] while holding the exact per-file [Mutex] guarding writes & atomic compaction. */
    suspend fun <T> withLockedDbFile(dbFile: File, block: suspend (File) -> T): T =
        lockForDbFile(dbFile).withLock { block(dbFile) }

    @Volatile
    private var loadedManifestRoot: String? = null

    @Volatile
    private var lastVerifiedEffectiveRoot: String? = null

    fun resolveEffectiveRootDir(): File {
        val configured = configuredRootProvider().trim()
            .ifBlank { AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH }
        val preferred = File(configured)
        val root = if (ensureWritableDir(preferred)) {
            preferred
        } else {
            val fallback = fallbackRootProvider()
                ?: File(System.getProperty("java.io.tmpdir", "."), "suite1337_thumbnails")
            ensureWritableDir(fallback)
            fallback
        }
        val rootPath = root.absolutePath
        if (lastVerifiedEffectiveRoot != rootPath) {
            lastVerifiedEffectiveRoot = rootPath
            ensureNomediaFile(root)
            ensureManifestLoaded(root)
        }
        return root
    }

    /** Returns the local mirrored directory for [spec], or `null` for Cryptomator/Archive. */
    fun resolveMirroredFolderDir(spec: MirroredThumbFolderSpec): File? {
        if (spec.isCryptomator) return null
        val root = resolveEffectiveRootDir()
        val relDir = computeMirroredRelativeDir(spec) ?: return null
        return File(root, relDir)
    }

    /** Returns `null` for Cryptomator vaults (RAM-only). */
    fun resolveDbFile(spec: MirroredThumbFolderSpec): File? =
        resolveMirroredFolderDir(spec)?.let { File(it, DB_FILE_NAME) }

    /**
     * Returns a local-only [ThumbPackStorageBackend] pointing at this folder's mirrored
     * `thumbs.1337db` file so `PremadeThumbDbSeeder` and `UniversalFolderThumbPackStore` can
     * seed remote or local pre-made caches strictly into local `thumbs.1337db` (zero remote writes).
     */
    fun asStorageBackend(spec: MirroredThumbFolderSpec): ThumbPackStorageBackend? {
        if (spec.isCryptomator) return null
        val dbFile = resolveDbFile(spec) ?: return null
        val parent = dbFile.parentFile ?: return null
        val tmpFile = File(parent, DB_TMP_FILE_NAME)
        val self = this
        return object : ThumbPackStorageBackend {
            override val isReadOnlyMount: Boolean = false
            override val supportsInPlaceWrite: Boolean = true

            override suspend fun fileLength(): Long? = withContext(Dispatchers.IO) {
                if (!dbFile.isFile) null else dbFile.length().takeIf { it >= 0L }
            }

            override suspend fun readRange(offset: Long, length: Int): ByteArray? = withContext(Dispatchers.IO) {
                if (!dbFile.isFile || offset < 0L || length <= 0) return@withContext null
                readSlicePositional(dbFile, offset, length)
            }

            override suspend fun writeAtOffsetAndTruncate(
                offset: Long,
                bytes: ByteArray,
                truncateToEnd: Boolean
            ): Boolean = withContext(Dispatchers.IO) {
                if (offset < 0L) return@withContext false
                val mutex = self.lockForDbFile(dbFile)
                mutex.withLock {
                    runCatching {
                        if (!ensureWritableDir(parent)) return@runCatching false
                        val root = resolveEffectiveRootDir()
                        ensureNomediaFile(root)
                        ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                        RandomAccessFile(dbFile, "rw").use { raf ->
                            raf.seek(offset)
                            raf.write(bytes)
                            if (truncateToEnd) raf.setLength(offset + bytes.size.toLong())
                        }
                        ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                        self.indexCache.remove(spec.folderKey)
                        self.recordSourceMapping(root, dbFile, spec)
                        true
                    }.getOrDefault(false)
                }
            }

            override suspend fun writeAtomicFull(bytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
                val mutex = self.lockForDbFile(dbFile)
                mutex.withLock {
                    runCatching {
                        if (!ensureWritableDir(parent)) return@runCatching false
                        val root = resolveEffectiveRootDir()
                        ensureNomediaFile(root)
                        ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                        ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                        writeFileAtomic(dbFile, tmpFile, bytes)
                        ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                        self.indexCache.remove(spec.folderKey)
                        self.recordSourceMapping(root, dbFile, spec)
                        true
                    }.getOrDefault(false)
                }
            }
        }
    }

    fun computeMirroredRelativeDir(spec: MirroredThumbFolderSpec): String? =
        MirroredThumbDbHelpers.computeMirroredRelativeDir(spec)

    /** Zero-I/O RAM-only lookup safe during high-velocity flings and active directory pagination. */
    fun readRamOnlyWebpSync(
        spec: MirroredThumbFolderSpec,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long
    ): ByteArray? = webpMemory.get(
        spec.folderKey,
        ThumbCanonicalKeys.entryName(fileName),
        expectedSizeBytes,
        expectedModifiedMs
    )

    /**
     * Checks `dbFile.exists()` before serving from [webpMemory] or [indexCache], then reads the
     * WebP slice via positional `FileChannel.read` (`< 0.5 ms` on local flash). Safe to call while
     * a directory is still paginating (`0` network I/O).
     */
    fun readThumbnailWebpSync(
        spec: MirroredThumbFolderSpec,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long
    ): ByteArray? = try {
        val canonicalName = ThumbCanonicalKeys.entryName(fileName)
        if (spec.isCryptomator) {
            webpMemory.get(spec.folderKey, canonicalName, expectedSizeBytes, expectedModifiedMs)
        } else {
            val dbFile = resolveDbFile(spec) ?: return null
            if (!dbFile.isFile) {
                evictFolderCaches(spec.folderKey, dbFile.absolutePath)
                null
            } else {
                webpMemory.get(spec.folderKey, canonicalName, expectedSizeBytes, expectedModifiedMs)
                    ?: run {
                        val index = loadIndexIfFresh(spec.folderKey, dbFile) ?: return null
                        val rec = index.entries[canonicalName] ?: return null
                        if (expectedSizeBytes >= 0L && rec.sourceSizeBytes >= 0L && rec.sourceSizeBytes != expectedSizeBytes) {
                            return null
                        }
                        if (expectedModifiedMs > 0L && rec.sourceModifiedMs > 0L &&
                            abs(rec.sourceModifiedMs - expectedModifiedMs) > TIMESTAMP_TOLERANCE_MS
                        ) {
                            return null
                        }
                        val slice = readSlicePositional(dbFile, rec.blobOffset, rec.blobLength) ?: return null
                        webpMemory.put(spec.folderKey, canonicalName, rec.sourceSizeBytes, rec.sourceModifiedMs, slice)
                        slice
                    }
            }
        }
    } catch (_: Throwable) {
        indexCache.remove(spec.folderKey)
        null
    }

    /**
     * Cheaply copies an already-cached RAM thumbnail entry from [srcSpec] to [dstSpec] after a
     * server-side move without triggering disk re-encoding or remote reads.
     */
    fun migrateEntryIfCached(
        srcSpec: MirroredThumbFolderSpec,
        dstSpec: MirroredThumbFolderSpec,
        fileName: String,
        targetFileName: String = fileName,
        expectedSizeBytes: Long = -1L,
        expectedModifiedMs: Long = 0L
    ): Boolean {
        val srcName = ThumbCanonicalKeys.entryName(fileName)
        val dstName = ThumbCanonicalKeys.entryName(targetFileName)
        val cached = webpMemory.get(srcSpec.folderKey, srcName, expectedSizeBytes, expectedModifiedMs)
            ?: return false
        webpMemory.put(dstSpec.folderKey, dstName, expectedSizeBytes, expectedModifiedMs, cached)
        return true
    }

    fun hasFreshLocalEntrySync(
        spec: MirroredThumbFolderSpec,
        fileName: String,
        expectedSizeBytes: Long,
        expectedModifiedMs: Long
    ): Boolean {
        val canonicalName = ThumbCanonicalKeys.entryName(fileName)
        if (spec.isCryptomator) {
            return webpMemory.get(spec.folderKey, canonicalName, expectedSizeBytes, expectedModifiedMs) != null
        }
        val dbFile = resolveDbFile(spec) ?: return false
        if (!dbFile.isFile) {
            evictFolderCaches(spec.folderKey, dbFile.absolutePath)
            return false
        }
        if (webpMemory.get(spec.folderKey, canonicalName, expectedSizeBytes, expectedModifiedMs) != null) {
            return true
        }
        val index = loadIndexIfFresh(spec.folderKey, dbFile) ?: return false
        val rec = index.entries[canonicalName] ?: return false
        if (expectedSizeBytes >= 0L && rec.sourceSizeBytes >= 0L && rec.sourceSizeBytes != expectedSizeBytes) return false
        if (expectedModifiedMs > 0L && rec.sourceModifiedMs > 0L &&
            abs(rec.sourceModifiedMs - expectedModifiedMs) > TIMESTAMP_TOLERANCE_MS
        ) return false
        return true
    }

    fun loadExistingIndexMapSync(spec: MirroredThumbFolderSpec): Map<String, PackV2IndexEntry> {
        if (spec.isCryptomator) return emptyMap()
        val dbFile = resolveDbFile(spec) ?: return emptyMap()
        if (!dbFile.isFile) {
            evictFolderCaches(spec.folderKey, dbFile.absolutePath)
            return emptyMap()
        }
        return loadIndexIfFresh(spec.folderKey, dbFile)?.entries?.toMap().orEmpty()
    }

    /**
     * Appends or replaces [items] in the folder's mirrored `thumbs.1337db` using EOF append (with
     * automatic compaction when `> 8 MiB` and `> 25%` dead bytes), and immediately populates
     * [webpMemory]. Cryptomator vaults stay strictly in RAM.
     */
    suspend fun upsertEntries(
        spec: MirroredThumbFolderSpec,
        items: List<PackWriteItem>
    ): File? = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext resolveDbFile(spec)
        items.forEach { item ->
            val name = ThumbCanonicalKeys.entryName(item.fileName)
            webpMemory.put(spec.folderKey, name, item.sourceSizeBytes, item.sourceModifiedMs, item.encodedBytes)
        }
        if (spec.isCryptomator) return@withContext null

        val dbFile = resolveDbFile(spec) ?: return@withContext null
        val mutex = lockForDbFile(dbFile)
        mutex.withLock {
            val parent = dbFile.parentFile ?: return@withLock null
            if (!ensureWritableDir(parent)) return@withLock null
            val root = resolveEffectiveRootDir()
            ensureNomediaFile(root)
            val tmpFile = File(parent, DB_TMP_FILE_NAME)
            try {
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)

                val dedup = LinkedHashMap<String, PackWriteItem>(items.size)
                items.forEach { raw ->
                    val clean = ThumbCanonicalKeys.entryName(raw.fileName)
                    if (clean.isNotBlank() && raw.encodedBytes.isNotEmpty()) {
                        dedup[clean] = raw.copy(fileName = clean)
                    }
                }
                if (dedup.isEmpty()) return@withLock dbFile

                val currentIndex = if (dbFile.isFile) loadIndexIfFresh(spec.folderKey, dbFile) else null
                if (currentIndex == null) {
                    val fullBytes = FolderThumbPackCodec.encodeFullV2(dedup.values.toList())
                    writeFileAtomic(dbFile, tmpFile, fullBytes)
                } else {
                    val mergedEntries = LinkedHashMap<String, PackV2IndexEntry>(currentIndex.entries)
                    var deadBytes = currentIndex.footer.deadBytes
                    var cursor = currentIndex.footer.indexOffset
                    val appendBlobs = ByteArrayOutputStream()
                    dedup.values.forEach { item ->
                        mergedEntries[item.fileName]?.let { old -> deadBytes += old.blobLength }
                        val off = cursor
                        appendBlobs.write(item.encodedBytes)
                        mergedEntries[item.fileName] = PackV2IndexEntry(
                            fileName = item.fileName,
                            sourceSizeBytes = item.sourceSizeBytes,
                            sourceModifiedMs = item.sourceModifiedMs,
                            blobOffset = off,
                            blobLength = item.encodedBytes.size,
                            width = item.width,
                            height = item.height,
                            format = item.format
                        )
                        cursor += item.encodedBytes.size.toLong()
                    }
                    val newTail = FolderThumbPackCodec.encodeIndexAndFooter(mergedEntries.values, cursor, deadBytes)
                    val projectedSize = cursor + newTail.size.toLong()
                    if (MirroredThumbDbHelpers.shouldAutoCompact(deadBytes.toLong(), projectedSize)) {
                        compactWithOverridesLocked(dbFile, tmpFile, currentIndex, dedup)
                    } else {
                        val blobBytes = appendBlobs.toByteArray()
                        RandomAccessFile(dbFile, "rw").use { raf ->
                            raf.seek(currentIndex.footer.indexOffset)
                            raf.write(blobBytes)
                            raf.write(newTail)
                            raf.setLength(currentIndex.footer.indexOffset + blobBytes.size.toLong() + newTail.size.toLong())
                        }
                    }
                }
                ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                indexCache.remove(spec.folderKey)
                recordSourceMapping(root, dbFile, spec)
                loadIndexIfFresh(spec.folderKey, dbFile)
                dbFile
            } catch (ce: kotlinx.coroutines.CancellationException) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                indexCache.remove(spec.folderKey)
                throw ce
            } catch (_: Throwable) {
                runCatching { if (tmpFile.exists()) tmpFile.delete() }
                indexCache.remove(spec.folderKey)
                null
            }
        }
    }

    /**
     * Reconciles a folder's mirrored `thumbs.1337db` and immediate mirrored child subtrees against
     * a full, uncancelled, unfiltered directory listing.
     *
     * - Preserves dot/hidden files and hidden child subdirectories when [showHiddenFiles] is `false`.
     * - Skips pruning when [isFilteredOrPartial] is `true`, [listingSucceeded] is `false`, or the
     *   mount is a Cryptomator vault.
     * - Rewrites index + `"1337PK02"` footer immediately even when `0` new thumbnails need decoding.
     * - Deletes `thumbs.1337db` + empty mirrored parent dirs when `0` entries survive.
     * - Atomically compacts (`thumbs.1337db.tmp` -> `thumbs.1337db`) when
     *   `(deadBytes >= 512 KiB && deadBytes * 5 >= dbFileBytes) || deadBytes >= 4 MiB`.
     */
    suspend fun reconcileFolderListing(
        spec: MirroredThumbFolderSpec, liveEntries: List<ExplorerNode>, showHiddenFiles: Boolean,
        isFilteredOrPartial: Boolean = false, listingSucceeded: Boolean = true, explicitDbFile: File? = null
    ): ThumbReconcileResult = MirroredThumbDbMaintenance.reconcileFolderListing(
        this, spec, liveEntries, showHiddenFiles, isFilteredOrPartial, listingSucceeded, explicitDbFile
    )

    suspend fun pruneDeletedEntries(
        spec: MirroredThumbFolderSpec, deletedFileNames: Collection<String>, deletedSubfolderNames: Collection<String> = emptyList()
    ): ThumbReconcileResult = MirroredThumbDbMaintenance.pruneDeletedEntries(this, spec, deletedFileNames, deletedSubfolderNames)

    suspend fun migrateThumbnailOnMoveOrRename(
        srcSpec: MirroredThumbFolderSpec, dstSpec: MirroredThumbFolderSpec, srcName: String, dstName: String,
        newSizeBytes: Long = -1L, newModifiedMs: Long = -1L, isDirectory: Boolean = false
    ): Boolean = MirroredThumbDbMaintenance.migrateThumbnailOnMoveOrRename(
        this, srcSpec, dstSpec, srcName, dstName, newSizeBytes, newModifiedMs, isDirectory
    )

    /** Enumerates every mirrored folder containing `thumbs.1337db` and/or `hashes.1337hash`. */
    fun listAllDatabases(): List<ThumbsDbInspectionInfo> {
        val root = resolveEffectiveRootDir()
        ensureManifestLoaded(root)
        if (!root.isDirectory) return emptyList()
        val seenDirs = LinkedHashSet<String>()
        val results = ArrayList<ThumbsDbInspectionInfo>()
        root.walkTopDown().forEach { f ->
            if (f.isFile && (f.name.equals(DB_FILE_NAME, ignoreCase = true) ||
                    MirroredHashListStore.isHashListFileName(f.name))
            ) {
                val parent = f.parentFile ?: return@forEach
                if (seenDirs.add(parent.canonicalPathSafe())) {
                    results.add(inspectDatabase(File(parent, DB_FILE_NAME)))
                }
            }
        }
        return results
    }

    internal fun evictAndRemoveManifestEntryLocked(root: File, folderKey: String, dbFile: File) {
        indexCache.remove(folderKey)
        webpMemory.invalidateFolder(folderKey)
        val rel = relativeFromRoot(root, dbFile)?.replace('\\', '/')
        if (rel != null && reverseMap.remove(rel) != null) {
            synchronized(manifestLock) { writeManifest(root, reverseMap) }
        }
        reverseMap.remove(dbFile.canonicalPathSafe())
    }

    /**
     * Delta-prunes `thumbs.1337db` entries whose canonical source names are no longer in
     * [keepCanonicalNames] (deleted/renamed media). Rebuilds the DB atomically from the surviving
     * slices, or deletes it when nothing survives. Returns the number of removed entries.
     */
    suspend fun pruneEntriesNotIn(spec: MirroredThumbFolderSpec, keepCanonicalNames: Set<String>): Int =
        withContext(Dispatchers.IO) {
            if (spec.isCryptomator) return@withContext 0
            val dbFile = resolveDbFile(spec) ?: return@withContext 0
            if (!dbFile.isFile) return@withContext 0
            val mutex = lockForDbFile(dbFile)
            mutex.withLock {
                val idx = loadIndexIfFresh(spec.folderKey, dbFile) ?: return@withLock 0
                val stale = idx.entries.keys.filter { it !in keepCanonicalNames }
                if (stale.isEmpty()) return@withLock 0
                val tmpFile = File(dbFile.parentFile ?: return@withLock 0, DB_TMP_FILE_NAME)
                try {
                    ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                    ThumbPackSelfWriteGuard.recordWrite(tmpFile.absolutePath)
                    val survivors = idx.entries.values.filter { it.fileName in keepCanonicalNames }
                    if (survivors.isEmpty()) {
                        dbFile.delete()
                    } else {
                        val rebuilt = survivors.mapNotNull { e ->
                            val slice = readSlicePositional(dbFile, e.blobOffset, e.blobLength) ?: return@mapNotNull null
                            PackWriteItem(
                                fileName = e.fileName, sourceSizeBytes = e.sourceSizeBytes,
                                sourceModifiedMs = e.sourceModifiedMs, width = e.width, height = e.height,
                                format = e.format, encodedBytes = slice
                            )
                        }
                        writeFileAtomic(dbFile, tmpFile, FolderThumbPackCodec.encodeFullV2(rebuilt))
                    }
                    ThumbPackSelfWriteGuard.recordWrite(dbFile.absolutePath)
                } finally {
                    runCatching { if (tmpFile.exists()) tmpFile.delete() }
                    indexCache.remove(spec.folderKey)
                    webpMemory.invalidateFolder(spec.folderKey)
                }
                stale.size
            }
        }

    /** Evicts this folder's parsed index table from RAM (flat-heap recursive sweeps); the file stays on disk. */
    fun releaseFolderIndex(spec: MirroredThumbFolderSpec) {
        indexCache.remove(spec.folderKey)
    }

    /** Number of parsed `thumbs.1337db` index tables currently held in RAM. */
    fun cachedIndexCount(): Int = indexCache.size

    /** Removes a stale `thumbs.1337db.tmp` left by an aborted write for [spec]'s mirrored folder. */
    fun deleteStaleTmp(spec: MirroredThumbFolderSpec): Boolean {
        if (spec.isCryptomator) return false
        val dir = resolveDbFile(spec)?.parentFile ?: return false
        val tmp = File(dir, DB_TMP_FILE_NAME)
        return tmp.isFile && runCatching { tmp.delete() }.getOrDefault(false)
    }

    /**
     * Imports any legacy `.1337thumbs.pack` (v2) inside a **local** directory into this store's
     * mirrored `thumbs.1337db` and removes the legacy local `.1337thumbs.pack` (+ `.tmp`) files.
     * Never called against remote shares for writes/deletes.
     */
    suspend fun importAndCleanupLegacyLocalPack(localFolder: File, spec: MirroredThumbFolderSpec): Int =
        withContext(Dispatchers.IO) {
            if (spec.isCryptomator || !localFolder.isDirectory) return@withContext 0
            val legacyPack = File(localFolder, ThumbPackSelfWriteGuard.PACK_FILE_NAME)
            val legacyTmp = File(localFolder, ThumbPackSelfWriteGuard.PACK_TMP_FILE_NAME)
            if (!legacyPack.isFile) {
                if (legacyTmp.isFile) runCatching { legacyTmp.delete() }
                return@withContext 0
            }
            val importedItems = runCatching {
                val bytes = legacyPack.readBytes()
                FolderThumbPackCodec.decodeV2All(bytes)?.map { d ->
                    PackWriteItem(
                        fileName = d.entry.fileName,
                        sourceSizeBytes = d.entry.sourceSizeBytes,
                        sourceModifiedMs = d.entry.sourceModifiedMs,
                        width = d.entry.width,
                        height = d.entry.height,
                        format = d.entry.format,
                        encodedBytes = d.encodedBytes
                    )
                }.orEmpty()
            }.getOrDefault(emptyList())
            if (importedItems.isNotEmpty()) {
                upsertEntries(spec, importedItems)
            }
            runCatching { legacyPack.delete() }
            if (legacyTmp.isFile) runCatching { legacyTmp.delete() }
            importedItems.size
        }

    /** Read-only import of pre-existing bytes (e.g. a legacy remote `.1337thumbs.pack`) into local DB. */
    suspend fun importPackBytesReadOnly(spec: MirroredThumbFolderSpec, packBytes: ByteArray): Int {
        val items = FolderThumbPackCodec.decodeV2All(packBytes)?.map { d ->
            PackWriteItem(
                fileName = d.entry.fileName,
                sourceSizeBytes = d.entry.sourceSizeBytes,
                sourceModifiedMs = d.entry.sourceModifiedMs,
                width = d.entry.width,
                height = d.entry.height,
                format = d.entry.format,
                encodedBytes = d.encodedBytes
            )
        }.orEmpty()
        if (items.isNotEmpty()) upsertEntries(spec, items)
        return items.size
    }

    fun inspectDatabase(dbFile: File): ThumbsDbInspectionInfo {
        val root = resolveEffectiveRootDir()
        ensureManifestLoaded(root)
        val relPath = relativeFromRoot(root, dbFile) ?: dbFile.name
        val mapped = resolveMappedSource(relPath)
        val hashFile = dbFile.parentFile?.let { hashListStore.resolveHashFileForMirroredDir(it) }
        val hashStats = if (hashFile != null) hashListStore.inspectHashFile(hashFile) else HashFileStats()
        if (!dbFile.isFile) {
            return ThumbsDbInspectionInfo(
                dbFilePath = dbFile.absolutePath,
                mirroredRelativePath = relPath,
                mappedSource = mapped,
                exists = false,
                entryCount = 0,
                dbSizeBytes = 0L,
                deadBytes = 0L,
                hashFileExists = hashStats.exists,
                fullHashCount = hashStats.fullHashCount,
                sampleOnlyHashCount = hashStats.sampleOnlyHashCount,
                hashFileSizeBytes = hashStats.fileSizeBytes,
            )
        }
        val idx = readIndexFromDisk(dbFile)
        return ThumbsDbInspectionInfo(
            dbFilePath = dbFile.absolutePath,
            mirroredRelativePath = relPath,
            mappedSource = mapped,
            exists = true,
            entryCount = idx?.footer?.entryCount ?: 0,
            dbSizeBytes = dbFile.length().coerceAtLeast(0L),
            deadBytes = (idx?.footer?.deadBytes ?: 0).toLong(),
            hashFileExists = hashStats.exists,
            fullHashCount = hashStats.fullHashCount,
            sampleOnlyHashCount = hashStats.sampleOnlyHashCount,
            hashFileSizeBytes = hashStats.fileSizeBytes,
        )
    }

    suspend fun compactDatabase(dbFile: File): ThumbsDbInspectionInfo = withContext(Dispatchers.IO) {
        if (!dbFile.isFile) return@withContext inspectDatabase(dbFile)
        val idx = readIndexFromDisk(dbFile) ?: return@withContext inspectDatabase(dbFile)
        val tmpFile = File(dbFile.parentFile ?: return@withContext inspectDatabase(dbFile), DB_TMP_FILE_NAME)
        val mutex = lockForDbFile(dbFile)
        mutex.withLock {
            compactWithOverridesLocked(dbFile, tmpFile, idx, emptyMap())
            invalidateDeletedLocalPath(dbFile.absolutePath)
        }
        inspectDatabase(dbFile)
    }

    suspend fun deleteDatabase(dbFile: File): Boolean = withContext(Dispatchers.IO) {
        val dir = dbFile.parentFile
        val deletedDb = runCatching { !dbFile.exists() || dbFile.delete() }.getOrDefault(false)
        val hashFile = dir?.let { hashListStore.resolveHashFileForMirroredDir(it) }
        val deletedHash = if (hashFile != null && hashFile.exists()) {
            runCatching { hashFile.delete() }.getOrDefault(false)
        } else false
        if (dir != null) {
            val hashTmp = File(dir, MirroredHashListStore.HASH_TMP_FILE_NAME)
            if (hashTmp.exists()) runCatching { hashTmp.delete() }
            val dbTmp = File(dir, DB_TMP_FILE_NAME)
            if (dbTmp.exists()) runCatching { dbTmp.delete() }
        }
        invalidateDeletedLocalPath(dbFile.absolutePath)
        hashFile?.let { hashListStore.invalidateDeletedLocalPath(it.absolutePath) }
        pruneEmptyParentDirs(dir, resolveEffectiveRootDir())
        deletedDb || deletedHash
    }

    suspend fun deleteSubtree(dir: File): Int = withContext(Dispatchers.IO) {
        var count = 0
        if (dir.exists()) {
            dir.walkBottomUp().forEach { f ->
                if (f.isFile && (f.name.equals(DB_FILE_NAME, ignoreCase = true) ||
                        MirroredHashListStore.isHashListFileName(f.name))
                ) count++
                runCatching { f.delete() }
            }
        }
        invalidateDeletedLocalPath(dir.absolutePath)
        hashListStore.invalidateDeletedLocalPath(dir.absolutePath)
        ensureNomediaFile(resolveEffectiveRootDir())
        count
    }

    /** Evicts cached indices and RAM entries after a `thumbs.1337db` file or mirrored folder is deleted. */
    suspend fun pruneDeletedEntries(
        spec: MirroredThumbFolderSpec,
        deletedNames: Collection<String>
    ): ThumbReconcileResult = pruneDeletedEntries(spec, deletedNames, emptyList())

    fun invalidateDeletedLocalPath(deletedPath: String) {
        val normTarget = deletedPath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        indexCache.entries.toList().forEach { (folderKey, cached) ->
            val normDb = cached.dbFilePath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
            if (normDb == normTarget || normDb.startsWith("$normTarget/")) {
                indexCache.remove(folderKey)
                webpMemory.invalidateFolder(folderKey)
            }
        }
        reverseMap.entries.toList().forEach { (canonKey, _) ->
            val normKey = canonKey.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
            if (normKey == normTarget || normKey.startsWith("$normTarget/")) {
                reverseMap.remove(canonKey)
            }
        }
        val rootNorm = resolveEffectiveRootDir().absolutePath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        if (normTarget == rootNorm) {
            indexCache.clear()
            webpMemory.clear()
            reverseMap.clear()
            hashListStore.evictMemoryCaches()
        } else {
            hashListStore.invalidateDeletedLocalPath(deletedPath)
        }
    }

    fun computeOverviewStats(): ThumbsDbOverviewStats =
        MirroredThumbDbMaintenance.computeOverviewStats(this)

    /** 1-tap root migration moving existing mirrored `thumbs.1337db` & `hashes.1337hash` trees to [newRootDir]. */
    suspend fun migrateToNewRoot(newRootDir: File): Result<Int> =
        MirroredThumbDbMaintenance.migrateToNewRoot(this, newRootDir)

    internal fun resetAfterRootMigration(newRootDir: File) {
        indexCache.clear()
        reverseMap.clear()
        hashListStore.evictMemoryCaches()
        loadedManifestRoot = null
        lastVerifiedEffectiveRoot = newRootDir.absolutePath
        ensureManifestLoaded(newRootDir)
        onRootChanged(newRootDir.absolutePath)
    }

    fun isInsideThumbnailsRoot(absolutePath: String): Boolean {
        val norm = absolutePath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        val effective = resolveEffectiveRootDir().absolutePath.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        val configured = configuredRootProvider().trim().replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        val defaultRoot = AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
        return matchesRoot(norm, effective) ||
            (configured.isNotEmpty() && matchesRoot(norm, configured)) ||
            matchesRoot(norm, defaultRoot)
    }

    fun specForNode(
        node: ExplorerNode,
        serverLabelOrHost: String = "",
        shareOrVolumeLabel: String = ""
    ): MirroredThumbFolderSpec {
        val parentPath = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
        return MirroredThumbFolderSpec(
            mountId = node.mountId,
            providerType = node.providerType,
            folderPath = parentPath,
            serverLabelOrHost = serverLabelOrHost,
            shareOrVolumeLabel = shareOrVolumeLabel
        )
    }

    internal fun loadIndexIfFresh(folderKey: String, dbFile: File): PackV2Index? {
        if (!dbFile.isFile) {
            evictFolderCaches(folderKey, dbFile.absolutePath)
            return null
        }
        val len = dbFile.length()
        val mtime = dbFile.lastModified()
        indexCache[folderKey]?.let { cached ->
            if (cached.dbFilePath == dbFile.absolutePath && cached.fileLength == len && cached.lastModifiedMs == mtime) {
                return cached.index
            }
        }
        val parsed = readIndexFromDisk(dbFile) ?: return null
        indexCache[folderKey] = CachedDbIndex(dbFile.absolutePath, len, mtime, parsed)
        return parsed
    }

    private fun evictFolderCaches(folderKey: String, dbFilePath: String) {
        indexCache.remove(folderKey)
        webpMemory.invalidateFolder(folderKey)
        reverseMap.remove(File(dbFilePath).canonicalPathSafe())
    }

    internal fun recordSourceMapping(root: File, dbFile: File, spec: MirroredThumbFolderSpec) {
        val rel = relativeFromRoot(root, dbFile) ?: return
        val display = if (spec.providerType == ExplorerProviderType.SMB && spec.serverLabelOrHost.isNotBlank()) {
            "smb://${spec.serverLabelOrHost}${spec.folderPath}"
        } else {
            spec.folderPath
        }
        val mapped = MappedThumbSourceFolder(
            mountId = spec.mountId,
            providerTypeName = spec.providerType.name,
            folderPath = ExplorerPathUtils.normalizePath(spec.folderPath),
            displayPath = display
        )
        reverseMap[rel.replace('\\', '/')] = mapped
        synchronized(manifestLock) { writeManifest(root, reverseMap) }
    }

    private fun resolveMappedSource(relPath: String): MappedThumbSourceFolder? {
        val key = relPath.replace('\\', '/')
        reverseMap[key]?.let { return it }
        return resolveFallbackMappedSource(key)
    }

    private fun ensureManifestLoaded(root: File) {
        val rootPath = root.absolutePath
        if (loadedManifestRoot == rootPath) return
        synchronized(manifestLock) {
            if (loadedManifestRoot == rootPath) return
            reverseMap.clear()
            reverseMap.putAll(readManifest(root))
            loadedManifestRoot = rootPath
        }
    }

    companion object {
        const val DB_FILE_NAME = "thumbs.1337db"
        const val DB_TMP_FILE_NAME = "thumbs.1337db.tmp"
        const val MANIFEST_FILE_NAME = ".mirrored_sources.idx"
        const val PRIMARY_INTERNAL_ROOT = "/storage/emulated/0"
        private const val TIMESTAMP_TOLERANCE_MS = 2_000L

        fun isThumbsDbFileName(name: String): Boolean =
            name.equals(DB_FILE_NAME, ignoreCase = true)
    }
}
