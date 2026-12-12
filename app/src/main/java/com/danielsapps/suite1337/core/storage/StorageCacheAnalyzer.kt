package com.danielsapps.suite1337.core.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import coil3.ImageLoader
import com.danielsapps.suite1337.core.explorer.apk.ApkArchiveIconFetcher
import com.danielsapps.suite1337.core.explorer.apk.ApkStagingCachePolicy
import com.danielsapps.suite1337.core.explorer.thumbs.UniversalFolderThumbPackStore
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.WideFormatImageLoader
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class StorageBucketId(
    val isDataBucket: Boolean,
    val isSafeCache: Boolean,
    val isClearable: Boolean
) {
    // App Data (counted under Android System Settings -> App "Data")
    AI_MODELS(isDataBucket = true, isSafeCache = false, isClearable = false),
    AI_MODEL_ORPHAN_PARTS(isDataBucket = true, isSafeCache = true, isClearable = true),
    RECYCLE_BIN(isDataBucket = true, isSafeCache = false, isClearable = true),
    OFFLINE_MUSIC(isDataBucket = true, isSafeCache = false, isClearable = true),
    OFFLINE_AUDIOBOOKS(isDataBucket = true, isSafeCache = false, isClearable = true),
    OFFLINE_PODCASTS(isDataBucket = true, isSafeCache = false, isClearable = true),
    OFFLINE_VIDEOS(isDataBucket = true, isSafeCache = false, isClearable = true),
    STUDIO_DRAFTS(isDataBucket = true, isSafeCache = false, isClearable = true),
    ORPHAN_PARTS_AND_TEMP_DATA(isDataBucket = true, isSafeCache = true, isClearable = true),
    DATABASES(isDataBucket = true, isSafeCache = false, isClearable = true),
    OTHER_APP_DATA(isDataBucket = true, isSafeCache = false, isClearable = false),

    // Temporary Caches (counted under Android System Settings -> App "Cache")
    MEDIA_SCRATCH(isDataBucket = false, isSafeCache = true, isClearable = true),
    WAVEFORMS(isDataBucket = false, isSafeCache = true, isClearable = true),
    SMART_SHARE(isDataBucket = false, isSafeCache = true, isClearable = true),
    APK_INSTALL_STAGING(isDataBucket = false, isSafeCache = true, isClearable = true),
    THUMBNAILS(isDataBucket = false, isSafeCache = true, isClearable = true),
    OTHER_CACHE(isDataBucket = false, isSafeCache = true, isClearable = true)
}

data class StorageRoots(
    val filesDir: File,
    val noBackupFilesDir: File? = null,
    val externalFilesDirs: List<File> = emptyList(),
    val databasesDir: File? = null,
    val databaseNamesProvider: () -> List<String> = { emptyList() },
    val databaseFileResolver: (String) -> File? = { name -> databasesDir?.let { File(it, name) } },
    val cacheDir: File,
    val externalCacheDirs: List<File> = emptyList()
) {
    companion object {
        fun fromContext(context: Context): StorageRoots {
            val appCtx = context.applicationContext
            val extFiles = runCatching { appCtx.getExternalFilesDirs(null)?.filterNotNull().orEmpty() }
                .getOrDefault(emptyList())
                .ifEmpty { listOfNotNull(runCatching { appCtx.getExternalFilesDir(null) }.getOrNull()) }
                .distinctBy { StorageCacheAnalyzer.canonicalKey(it) }
            val extCaches = runCatching { appCtx.externalCacheDirs?.filterNotNull().orEmpty() }
                .getOrDefault(emptyList())
                .ifEmpty { listOfNotNull(runCatching { appCtx.externalCacheDir }.getOrNull()) }
                .distinctBy { StorageCacheAnalyzer.canonicalKey(it) }
            val dbNames = runCatching { appCtx.databaseList()?.toList().orEmpty() }.getOrDefault(emptyList())
            val firstDbParent = dbNames.firstOrNull()?.let { runCatching { appCtx.getDatabasePath(it).parentFile }.getOrNull() }
                ?: runCatching { appCtx.getDatabasePath("placeholder").parentFile }.getOrNull()
            return StorageRoots(
                filesDir = appCtx.filesDir,
                noBackupFilesDir = runCatching { appCtx.noBackupFilesDir }.getOrNull(),
                externalFilesDirs = extFiles,
                databasesDir = firstDbParent,
                databaseNamesProvider = { runCatching { appCtx.databaseList()?.toList().orEmpty() }.getOrDefault(emptyList()) },
                databaseFileResolver = { name -> runCatching { appCtx.getDatabasePath(name) }.getOrNull() },
                cacheDir = appCtx.cacheDir,
                externalCacheDirs = extCaches
            )
        }
    }
}

data class StorageBucketUsage(
    val id: StorageBucketId,
    val bytes: Long,
    val fileCount: Int
)

data class DatabaseStorageEntry(
    val name: String,
    val mainBytes: Long,
    val walBytes: Long,
    val shmBytes: Long,
    val totalBytes: Long
)

data class DataSubfolderUsage(
    val displayPath: String,
    val bytes: Long,
    val fileCount: Int
)

data class StorageAnalysisReport(
    val buckets: List<StorageBucketUsage> = emptyList(),
    val databaseEntries: List<DatabaseStorageEntry> = emptyList(),
    val largeOtherDataSubfolders: List<DataSubfolderUsage> = emptyList(),
    val scannedAtMs: Long = System.currentTimeMillis()
) {
    val totalDataBytes: Long
        get() = buckets.filter { it.id.isDataBucket }.sumOf { it.bytes }

    val totalDataFileCount: Int
        get() = buckets.filter { it.id.isDataBucket }.sumOf { it.fileCount }

    val totalCacheBytes: Long
        get() = buckets.filter { !it.id.isDataBucket }.sumOf { it.bytes }

    val totalCacheFileCount: Int
        get() = buckets.filter { !it.id.isDataBucket }.sumOf { it.fileCount }

    val totalSafeCacheBytes: Long
        get() = buckets.filter { it.id.isSafeCache }.sumOf { it.bytes }

    val totalAppStorageBytes: Long
        get() = totalDataBytes + totalCacheBytes
}

/**
 * Full-coverage analyzer & safe 1-tap reclaimer across 100% of app-owned private directories:
 * `filesDir`, `noBackupFilesDir`, `getExternalFilesDirs`, `databases` (including `-wal`/`-shm`),
 * `cacheDir`, and `externalCacheDirs`. Deduplicates every regular file by canonical path and never
 * deletes `datastore/`, `noBackupFilesDir`, Room user tables, or active/paused `.part`/`.1337part`.
 */
class StorageCacheAnalyzer private constructor(
    private val context: Context?,
    private val roots: StorageRoots,
    private val imageLoader: ImageLoader?,
    private val remoteImageLoader: ImageLoader?,
    private val recycleBinManager: RecycleBinManager?,
    private val imageLoaderProvider: (() -> ImageLoader?)?,
    private val remoteImageLoaderProvider: (() -> ImageLoader?)?,
    private val onClearExtraThumbCaches: (() -> Unit)?,
    private val activeProtectedPartPathsProvider: suspend () -> Set<String>,
    private val onClearOfflineMusic: (suspend () -> Unit)?,
    private val onClearOfflineAudiobooks: (suspend () -> Unit)?,
    private val onClearOfflinePodcasts: (suspend () -> Unit)?,
    private val onClearOfflineVideos: (suspend () -> Unit)?,
    private val onClearStudioDrafts: (suspend () -> Unit)?,
    private val onCompactDatabasesWal: (suspend () -> Unit)?,
    private val largeSubfolderThresholdBytes: Long
) {
    constructor(
        context: Context,
        imageLoader: ImageLoader? = null,
        remoteImageLoader: ImageLoader? = null,
        recycleBinManager: RecycleBinManager? = null,
        imageLoaderProvider: (() -> ImageLoader?)? = null,
        remoteImageLoaderProvider: (() -> ImageLoader?)? = null,
        onClearExtraThumbCaches: (() -> Unit)? = null,
        activeProtectedPartPathsProvider: suspend () -> Set<String> = { emptySet() },
        onClearOfflineMusic: (suspend () -> Unit)? = null,
        onClearOfflineAudiobooks: (suspend () -> Unit)? = null,
        onClearOfflinePodcasts: (suspend () -> Unit)? = null,
        onClearOfflineVideos: (suspend () -> Unit)? = null,
        onClearStudioDrafts: (suspend () -> Unit)? = null,
        onCompactDatabasesWal: (suspend () -> Unit)? = null,
        largeSubfolderThresholdBytes: Long = DEFAULT_LARGE_SUBFOLDER_THRESHOLD_BYTES
    ) : this(
        context = context.applicationContext,
        roots = StorageRoots.fromContext(context),
        imageLoader = imageLoader,
        remoteImageLoader = remoteImageLoader,
        recycleBinManager = recycleBinManager,
        imageLoaderProvider = imageLoaderProvider,
        remoteImageLoaderProvider = remoteImageLoaderProvider,
        onClearExtraThumbCaches = onClearExtraThumbCaches,
        activeProtectedPartPathsProvider = activeProtectedPartPathsProvider,
        onClearOfflineMusic = onClearOfflineMusic,
        onClearOfflineAudiobooks = onClearOfflineAudiobooks,
        onClearOfflinePodcasts = onClearOfflinePodcasts,
        onClearOfflineVideos = onClearOfflineVideos,
        onClearStudioDrafts = onClearStudioDrafts,
        onCompactDatabasesWal = onCompactDatabasesWal,
        largeSubfolderThresholdBytes = largeSubfolderThresholdBytes
    )

    constructor(
        roots: StorageRoots,
        recycleBinManager: RecycleBinManager? = null,
        onClearExtraThumbCaches: (() -> Unit)? = null,
        activeProtectedPartPathsProvider: suspend () -> Set<String> = { emptySet() },
        onClearOfflineMusic: (suspend () -> Unit)? = null,
        onClearOfflineAudiobooks: (suspend () -> Unit)? = null,
        onClearOfflinePodcasts: (suspend () -> Unit)? = null,
        onClearOfflineVideos: (suspend () -> Unit)? = null,
        onClearStudioDrafts: (suspend () -> Unit)? = null,
        onCompactDatabasesWal: (suspend () -> Unit)? = null,
        largeSubfolderThresholdBytes: Long = DEFAULT_LARGE_SUBFOLDER_THRESHOLD_BYTES
    ) : this(
        context = null,
        roots = roots,
        imageLoader = null,
        remoteImageLoader = null,
        recycleBinManager = recycleBinManager,
        imageLoaderProvider = null,
        remoteImageLoaderProvider = null,
        onClearExtraThumbCaches = onClearExtraThumbCaches,
        activeProtectedPartPathsProvider = activeProtectedPartPathsProvider,
        onClearOfflineMusic = onClearOfflineMusic,
        onClearOfflineAudiobooks = onClearOfflineAudiobooks,
        onClearOfflinePodcasts = onClearOfflinePodcasts,
        onClearOfflineVideos = onClearOfflineVideos,
        onClearStudioDrafts = onClearStudioDrafts,
        onCompactDatabasesWal = onCompactDatabasesWal,
        largeSubfolderThresholdBytes = largeSubfolderThresholdBytes
    )

    private class ClassifiedFile(
        val file: File,
        val bucketId: StorageBucketId,
        val bytes: Long,
        val otherDataSubfolderKey: String? = null
    )

    suspend fun analyze(): StorageAnalysisReport = withContext(Dispatchers.IO) {
        val protectedPaths = loadNormalizedProtectedPaths()
        val classified = scanAllFiles(protectedPaths)

        val bytesByBucket = LongArray(StorageBucketId.entries.size)
        val countByBucket = IntArray(StorageBucketId.entries.size)
        val otherSubfolderBytes = HashMap<String, Long>()
        val otherSubfolderCounts = HashMap<String, Int>()
        val dbGroups = HashMap<String, LongArray>() // [main, wal, shm, journal]

        for (item in classified) {
            val idx = item.bucketId.ordinal
            bytesByBucket[idx] += item.bytes
            countByBucket[idx]++
            if (item.bucketId == StorageBucketId.OTHER_APP_DATA && item.otherDataSubfolderKey != null) {
                otherSubfolderBytes[item.otherDataSubfolderKey] =
                    (otherSubfolderBytes[item.otherDataSubfolderKey] ?: 0L) + item.bytes
                otherSubfolderCounts[item.otherDataSubfolderKey] =
                    (otherSubfolderCounts[item.otherDataSubfolderKey] ?: 0) + 1
            }
            if (item.bucketId == StorageBucketId.DATABASES) {
                val (baseName, slot) = parseDatabaseNameAndSlot(item.file.name)
                val arr = dbGroups.getOrPut(baseName) { LongArray(4) }
                arr[slot] += item.bytes
            }
        }

        val buckets = StorageBucketId.entries.map { id ->
            StorageBucketUsage(id = id, bytes = bytesByBucket[id.ordinal], fileCount = countByBucket[id.ordinal])
        }
        val dbEntries = dbGroups.entries.map { (name, arr) ->
            DatabaseStorageEntry(
                name = name,
                mainBytes = arr[0],
                walBytes = arr[1],
                shmBytes = arr[2],
                totalBytes = arr[0] + arr[1] + arr[2] + arr[3]
            )
        }.sortedByDescending { it.totalBytes }
        val largeSubfolders = otherSubfolderBytes.entries
            .filter { it.value >= largeSubfolderThresholdBytes }
            .map { (key, bytes) ->
                DataSubfolderUsage(displayPath = key, bytes = bytes, fileCount = otherSubfolderCounts[key] ?: 0)
            }
            .sortedByDescending { it.bytes }

        StorageAnalysisReport(
            buckets = buckets,
            databaseEntries = dbEntries,
            largeOtherDataSubfolders = largeSubfolders
        )
    }

    suspend fun clearBucket(bucketId: StorageBucketId): Long = withContext(Dispatchers.IO) {
        if (!bucketId.isClearable) return@withContext 0L
        val protectedPaths = loadNormalizedProtectedPaths()
        val beforeItems = scanAllFiles(protectedPaths).filter { it.bucketId == bucketId }
        val beforeBytes = beforeItems.sumOf { it.bytes }

        when (bucketId) {
            StorageBucketId.DATABASES -> {
                compactDatabasesWal()
                val afterBytes = scanAllFiles(protectedPaths)
                    .filter { it.bucketId == StorageBucketId.DATABASES }
                    .sumOf { it.bytes }
                return@withContext (beforeBytes - afterBytes).coerceAtLeast(0L)
            }
            StorageBucketId.RECYCLE_BIN -> {
                if (recycleBinManager != null) runCatching { recycleBinManager.emptyTrash() }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.OFFLINE_MUSIC -> {
                onClearOfflineMusic?.let { runCatching { it() } }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.OFFLINE_AUDIOBOOKS -> {
                onClearOfflineAudiobooks?.let { runCatching { it() } }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.OFFLINE_PODCASTS -> {
                onClearOfflinePodcasts?.let { runCatching { it() } }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.OFFLINE_VIDEOS -> {
                onClearOfflineVideos?.let { runCatching { it() } }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.STUDIO_DRAFTS -> {
                onClearStudioDrafts?.let { runCatching { it() } }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.THUMBNAILS -> {
                val localLoader = imageLoader ?: imageLoaderProvider?.invoke()
                val netLoader = remoteImageLoader ?: remoteImageLoaderProvider?.invoke()
                runCatching { localLoader?.memoryCache?.clear() }
                runCatching { localLoader?.diskCache?.clear() }
                runCatching { netLoader?.memoryCache?.clear() }
                runCatching { netLoader?.diskCache?.clear() }
                runCatching { onClearExtraThumbCaches?.invoke() }
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.AI_MODEL_ORPHAN_PARTS,
            StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA,
            StorageBucketId.MEDIA_SCRATCH,
            StorageBucketId.WAVEFORMS,
            StorageBucketId.SMART_SHARE,
            StorageBucketId.APK_INSTALL_STAGING,
            StorageBucketId.OTHER_CACHE -> {
                deleteFilesAndPruneParents(beforeItems)
                return@withContext beforeBytes
            }
            StorageBucketId.AI_MODELS,
            StorageBucketId.OTHER_APP_DATA -> return@withContext 0L
        }
    }

    suspend fun clearAllSafeCaches(): Long = withContext(Dispatchers.IO) {
        var reclaimed = 0L
        StorageBucketId.entries.filter { it.isSafeCache }.forEach { reclaimed += clearBucket(it) }
        reclaimed
    }

    /** Automatic startup sweep removing orphaned `.part` / `.1337part` / temp data files safely. */
    suspend fun sweepOrphanedPartAndTempDataFiles(): Long = withContext(Dispatchers.IO) {
        clearBucket(StorageBucketId.AI_MODEL_ORPHAN_PARTS) +
            clearBucket(StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA)
    }

    private suspend fun compactDatabasesWal() {
        val compactHook = onCompactDatabasesWal
        if (compactHook != null) {
            runCatching { compactHook() }
            return
        }
        val ctx = context ?: return
        roots.databaseNamesProvider().forEach { name ->
            val dbFile = roots.databaseFileResolver(name) ?: return@forEach
            if (!dbFile.isFile || isDatabaseAuxiliaryFile(dbFile.name)) return@forEach
            runCatching {
                SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)?.use { it.moveToFirst() }
                }
            }
        }
        runCatching { ctx.databaseList() }
    }

    private suspend fun loadNormalizedProtectedPaths(): Set<String> {
        val raw = runCatching { activeProtectedPartPathsProvider() }.getOrDefault(emptySet())
        return raw.mapNotNullTo(HashSet(raw.size)) { path ->
            path.takeIf { it.isNotBlank() }?.let { canonicalKey(File(it)) }
        }
    }

    private fun scanAllFiles(protectedPaths: Set<String>): List<ClassifiedFile> {
        val seen = HashSet<String>()
        val results = ArrayList<ClassifiedFile>(256)

        // 1. Databases (including -wal, -shm, -journal siblings)
        roots.databaseNamesProvider().forEach { dbName ->
            val main = roots.databaseFileResolver(dbName) ?: return@forEach
            listOf(main, File("${main.absolutePath}-wal"), File("${main.absolutePath}-shm"), File("${main.absolutePath}-journal"))
                .forEach { f ->
                    if (f.isFile && seen.add(canonicalKey(f))) {
                        results += ClassifiedFile(f, StorageBucketId.DATABASES, f.length().coerceAtLeast(0L))
                    }
                }
        }
        roots.databasesDir?.let { dbDir ->
            walkRegularFiles(dbDir) { f ->
                if (seen.add(canonicalKey(f))) {
                    results += ClassifiedFile(f, StorageBucketId.DATABASES, f.length().coerceAtLeast(0L))
                }
            }
        }

        // 2. Protected noBackupFilesDir (always OTHER_APP_DATA; visible in >1 MB subfolder list)
        roots.noBackupFilesDir?.let { nbDir ->
            walkRegularFiles(nbDir) { f ->
                val canon = canonicalKey(f)
                if (seen.add(canon)) {
                    val rel = relativeUnixPath(nbDir, f)
                    val top = rel.substringBefore('/', missingDelimiterValue = "")
                    val subKey = if (top.isEmpty()) "noBackupFilesDir" else "noBackupFilesDir/$top"
                    results += ClassifiedFile(f, StorageBucketId.OTHER_APP_DATA, f.length().coerceAtLeast(0L), subKey)
                }
            }
        }

        // 3. filesDir + getExternalFilesDirs(null)
        classifyDataRoot(roots.filesDir, "filesDir", protectedPaths, seen, results)
        roots.externalFilesDirs.forEachIndexed { idx, extDir ->
            val label = if (idx == 0) "externalFilesDir" else "externalFilesDir[$idx]"
            classifyDataRoot(extDir, label, protectedPaths, seen, results)
        }

        // 4. cacheDir + externalCacheDirs
        classifyCacheRoot(roots.cacheDir, seen, results)
        roots.externalCacheDirs.forEach { extCache -> classifyCacheRoot(extCache, seen, results) }

        return results
    }

    private fun classifyDataRoot(
        rootDir: File,
        rootLabel: String,
        protectedPaths: Set<String>,
        seen: HashSet<String>,
        out: MutableList<ClassifiedFile>
    ) {
        walkRegularFiles(rootDir) { file ->
            val canon = canonicalKey(file)
            if (!seen.add(canon)) return@walkRegularFiles
            val rel = relativeUnixPath(rootDir, file)
            val top = if ('/' in rel) rel.substringBefore('/') else ""
            val bytes = file.length().coerceAtLeast(0L)
            val lowerName = file.name.lowercase(Locale.ROOT)
            val isProtected = canon in protectedPaths
            val bucket = when {
                top == "datastore" -> StorageBucketId.OTHER_APP_DATA
                top == "ai_models" -> {
                    val isOrphanModelArtifact = !isProtected && isModelOrphanPartName(lowerName)
                    if (isOrphanModelArtifact) StorageBucketId.AI_MODEL_ORPHAN_PARTS else StorageBucketId.AI_MODELS
                }
                top == "recycle_bin" -> StorageBucketId.RECYCLE_BIN
                top == "navidrome_offline_cache" -> StorageBucketId.OFFLINE_MUSIC
                top == "abs_offline_cache" -> StorageBucketId.OFFLINE_AUDIOBOOKS
                top == "podcasts" -> StorageBucketId.OFFLINE_PODCASTS
                top == "jellyfin_offline_cache" -> StorageBucketId.OFFLINE_VIDEOS
                top == "studio_drafts" -> StorageBucketId.STUDIO_DRAFTS
                top == "iopaint_batch_masks" || top == "smb_thumb_packs" -> StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA
                !isProtected && isOrphanPartOrTempName(lowerName) -> StorageBucketId.ORPHAN_PARTS_AND_TEMP_DATA
                else -> StorageBucketId.OTHER_APP_DATA
            }
            val subKey = if (bucket == StorageBucketId.OTHER_APP_DATA) {
                if (top.isEmpty()) rootLabel else "$rootLabel/$top"
            } else null
            out += ClassifiedFile(file, bucket, bytes, subKey)
        }
    }

    private fun classifyCacheRoot(
        rootDir: File,
        seen: HashSet<String>,
        out: MutableList<ClassifiedFile>
    ) {
        walkRegularFiles(rootDir) { file ->
            val canon = canonicalKey(file)
            if (!seen.add(canon)) return@walkRegularFiles
            val rel = relativeUnixPath(rootDir, file)
            val top = if ('/' in rel) rel.substringBefore('/') else ""
            val bucket = when (top) {
                in MEDIA_SCRATCH_DIRS -> StorageBucketId.MEDIA_SCRATCH
                in SMART_SHARE_DIRS -> StorageBucketId.SMART_SHARE
                ApkStagingCachePolicy.STAGING_DIR_NAME -> StorageBucketId.APK_INSTALL_STAGING
                in THUMB_CACHE_DIRS -> StorageBucketId.THUMBNAILS
                "waveforms" -> StorageBucketId.WAVEFORMS
                else -> StorageBucketId.OTHER_CACHE
            }
            out += ClassifiedFile(file, bucket, file.length().coerceAtLeast(0L))
        }
    }

    private fun deleteFilesAndPruneParents(items: List<ClassifiedFile>) {
        val parents = LinkedHashSet<File>()
        val protectedRoots = listOfNotNull(
            roots.filesDir,
            roots.noBackupFilesDir,
            roots.databasesDir,
            roots.cacheDir
        ) + roots.externalFilesDirs + roots.externalCacheDirs
        val protectedRootKeys = protectedRoots.mapTo(HashSet()) { canonicalKey(it) }

        items.forEach { item ->
            runCatching {
                item.file.parentFile?.let(parents::add)
                item.file.delete()
            }
        }
        parents.sortedByDescending { it.absolutePath.length }.forEach { dir ->
            var cur: File? = dir
            while (cur != null && canonicalKey(cur) !in protectedRootKeys) {
                val children = cur.listFiles()
                if (children != null && children.isEmpty()) {
                    val parent = cur.parentFile
                    runCatching { cur.delete() }
                    cur = parent
                } else {
                    break
                }
            }
        }
    }

    private fun walkRegularFiles(root: File, onFile: (File) -> Unit) {
        if (!root.exists()) return
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            val children = current.listFiles() ?: continue
            for (child in children) {
                if (child.isDirectory) stack.add(child)
                else if (child.isFile) onFile(child)
            }
        }
    }

    private fun relativeUnixPath(root: File, file: File): String {
        val rootPath = runCatching { root.canonicalFile.toPath() }.getOrElse { root.toPath().toAbsolutePath().normalize() }
        val filePath = runCatching { file.canonicalFile.toPath() }.getOrElse { file.toPath().toAbsolutePath().normalize() }
        return runCatching { rootPath.relativize(filePath).toString().replace('\\', '/') }
            .getOrDefault(file.name)
    }

    private fun isModelOrphanPartName(lowerName: String): Boolean =
        lowerName.endsWith(".part") ||
            lowerName.endsWith(".part.etag") ||
            lowerName.endsWith(".bak") ||
            lowerName.endsWith(".1337part")

    private fun isOrphanPartOrTempName(lowerName: String): Boolean =
        lowerName.endsWith(".part") ||
            lowerName.endsWith(".1337part") ||
            lowerName.endsWith(".part.etag") ||
            lowerName.endsWith(".tmp")

    private fun isDatabaseAuxiliaryFile(name: String): Boolean {
        val l = name.lowercase(Locale.ROOT)
        return l.endsWith("-wal") || l.endsWith("-shm") || l.endsWith("-journal")
    }

    private fun parseDatabaseNameAndSlot(name: String): Pair<String, Int> = when {
        name.endsWith("-wal") -> name.removeSuffix("-wal") to 1
        name.endsWith("-shm") -> name.removeSuffix("-shm") to 2
        name.endsWith("-journal") -> name.removeSuffix("-journal") to 3
        else -> name to 0
    }

    companion object {
        const val DEFAULT_LARGE_SUBFOLDER_THRESHOLD_BYTES = 1_000_000L

        private val MEDIA_SCRATCH_DIRS = setOf(
            "media_scratch", "enhancer_scratch", "workflow_scratch",
            "studio_preview", "explorer_staging", "immich_working_cache", "immich_transfer_tmp"
        )
        private val SMART_SHARE_DIRS = setOf("smart_share", "incoming_share", "external_handoff")
        private val THUMB_CACHE_DIRS = setOf(
            UniversalFolderThumbPackStore.FALLBACK_DIR_NAME,
            WideFormatImageLoader.DISK_CACHE_DIR_NAME,
            WideFormatImageLoader.REMOTE_DISK_CACHE_DIR_NAME,
            WideFormatImageLoader.FFMPEG_THUMB_DIR_NAME,
            ApkArchiveIconFetcher.ICON_CACHE_DIR_NAME
        )

        internal fun canonicalKey(file: File): String =
            runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
    }
}
