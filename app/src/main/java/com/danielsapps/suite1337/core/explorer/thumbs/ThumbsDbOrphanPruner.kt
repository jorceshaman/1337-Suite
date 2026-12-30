package com.danielsapps.suite1337.core.explorer.thumbs

import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.worker.EditConversionJobActions
import com.danielsapps.suite1337.core.worker.EditConversionJobItem
import com.danielsapps.suite1337.core.worker.EditConversionJobState
import com.danielsapps.suite1337.core.worker.EditConversionKind
import com.danielsapps.suite1337.core.worker.UnifiedEditConversionRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class GlobalThumbsPruneSummary(
    val databasesScanned: Int = 0,
    val entriesPruned: Int = 0,
    val orphanDatabasesDeleted: Int = 0,
    val databasesCompacted: Int = 0,
    val skippedOfflineDatabases: Int = 0,
    val bytesReclaimed: Long = 0L
)

/** Builds [MirroredThumbFolderSpec] cleanly for Explorer mutations and Gallery local mutations. */
object MirroredThumbMutationHelper {

    fun specForLocalPath(
        localFilePath: String,
        mountId: String = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
        shareOrVolumeLabel: String = ""
    ): MirroredThumbFolderSpec {
        val parent = File(localFilePath).parent?.replace('\\', '/') ?: "/"
        return MirroredThumbFolderSpec(
            mountId = mountId,
            providerType = ExplorerProviderType.LOCAL_DIRECT,
            folderPath = ExplorerPathUtils.normalizePath(parent),
            shareOrVolumeLabel = shareOrVolumeLabel
        )
    }

    fun specForMountFolder(
        mountId: String,
        folderPath: String,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ): MirroredThumbFolderSpec? {
        val mount = mountRegistry?.getMount(mountId)
        val provider = mount?.providerType ?: return null
        if (provider == ExplorerProviderType.CRYPTOMATOR || provider == ExplorerProviderType.ARCHIVE) return null
        val serverLabel = if (!provider.isLocal) {
            remoteStorageCoordinator?.serverLabelForMountId(mountId).orEmpty()
        } else ""
        val shareOrVol = if (provider == ExplorerProviderType.SAF_TREE) mount.displayName else ""
        return MirroredThumbFolderSpec(
            mountId = mountId,
            providerType = provider,
            folderPath = ExplorerPathUtils.normalizePath(folderPath),
            serverLabelOrHost = serverLabel,
            shareOrVolumeLabel = shareOrVol
        )
    }

    suspend fun pruneDeletedNodes(
        store: MirroredThumbDbStore?,
        nodes: Collection<ExplorerNode>,
        mountRegistry: MountRegistry?,
        remoteStorageCoordinator: RemoteStorageCoordinator?
    ) {
        if (store == null || nodes.isEmpty()) return
        val grouped = nodes.groupBy { node ->
            val parent = ExplorerPathUtils.parentPath(node.path, "/") ?: "/"
            node.mountId to ExplorerPathUtils.normalizePath(parent)
        }
        for ((key, group) in grouped) {
            val spec = specForMountFolder(key.first, key.second, mountRegistry, remoteStorageCoordinator) ?: continue
            val files = ArrayList<String>()
            val dirs = ArrayList<String>()
            for (n in group) {
                if (n.isDirectory) dirs.add(n.name) else files.add(n.name)
            }
            runCatching { store.pruneDeletedEntries(spec, files, dirs) }
        }
    }

    suspend fun pruneDeletedLocalPaths(
        store: MirroredThumbDbStore?,
        localPaths: Collection<String>
    ) {
        if (store == null || localPaths.isEmpty()) return
        val byParent = localPaths.groupBy { File(it).parent?.replace('\\', '/') ?: "/" }
        for ((parent, paths) in byParent) {
            val spec = MirroredThumbFolderSpec(
                mountId = MountRegistry.PRIMARY_LOCAL_MOUNT_ID,
                providerType = ExplorerProviderType.LOCAL_DIRECT,
                folderPath = ExplorerPathUtils.normalizePath(parent)
            )
            val names = paths.map { File(it).name }
            runCatching { store.pruneDeletedEntries(spec, names, emptyList()) }
        }
    }

    suspend fun migrateLocalPathMove(
        store: MirroredThumbDbStore?,
        oldLocalPath: String,
        newLocalPath: String
    ) {
        if (store == null || oldLocalPath.isBlank() || newLocalPath.isBlank()) return
        val oldFile = File(oldLocalPath)
        val newFile = File(newLocalPath)
        val srcSpec = specForLocalPath(oldLocalPath)
        val dstSpec = specForLocalPath(newLocalPath)
        runCatching {
            store.migrateThumbnailOnMoveOrRename(
                srcSpec = srcSpec,
                dstSpec = dstSpec,
                srcName = oldFile.name,
                dstName = newFile.name,
                newSizeBytes = if (newFile.isFile) newFile.length() else -1L,
                newModifiedMs = if (newFile.isFile) newFile.lastModified() else -1L,
                isDirectory = newFile.isDirectory
            )
        }
    }
}

/**
 * Offline-safe global pruner & compactor across every mirrored `thumbs.1337db` beneath the
 * configured Thumbnails Root Folder.
 *
 * - Runs per storage location through [ThumbnailLocationQueueCoordinator] (never overlapping
 *   active thumbnail generation jobs on the same server/volume).
 * - Publishes live progress into [UnifiedEditConversionRegistry] (**Tab 2: Edits & Conversions**).
 * - Safely skips offline/unreachable remote servers and unmounted removable volumes without
 *   deleting their `thumbs.1337db` files (while still compacting local dead bytes when needed).
 */
class ThumbsDbOrphanPruner(
    private val mirroredStore: MirroredThumbDbStore,
    private val mountRegistryProvider: () -> MountRegistry?,
    private val remoteCoordinatorProvider: () -> RemoteStorageCoordinator?,
    private val locationQueueCoordinatorProvider: () -> ThumbnailLocationQueueCoordinator?,
    private val editConversionRegistryProvider: () -> UnifiedEditConversionRegistry?,
    private val isNetworkAvailable: () -> Boolean = { true },
    private val requiresLocalNetwork: (mountId: String) -> Boolean = { false },
    private val isLocalNetworkGranted: () -> Boolean = { true },
    private val isPrivacyLocked: () -> Boolean = { false },
    private val serverConfigRepositoryProvider: (() -> com.danielsapps.suite1337.core.remote.auth.ServerConfigRepository?)? = null
) {
    suspend fun pruneAndCompactSingleDatabase(
        dbFile: File,
        forceCompactAnyDeadBytes: Boolean = true
    ): GlobalThumbsPruneSummary = withContext(Dispatchers.IO) {
        val info = mirroredStore.inspectDatabase(dbFile)
        if (!info.exists && !info.hashFileExists) return@withContext GlobalThumbsPruneSummary()
        reconcileSingleInfo(info, forceCompactAnyDeadBytes)
    }

    suspend fun pruneMissingAndCompactAll(
        onProgress: ((done: Int, total: Int, currentLabel: String) -> Unit)? = null
    ): GlobalThumbsPruneSummary = withContext(Dispatchers.IO) {
        val jobId = "thumb_prune_${UUID.randomUUID()}"
        val cancelled = AtomicBoolean(false)
        val registry = editConversionRegistryProvider()
        val locCoord = locationQueueCoordinatorProvider()
        val root = mirroredStore.resolveEffectiveRootDir()

        // Heal legacy duplicate `<Protocol> • <Server>` / IP-alias / stray mountId trees first.
        serverConfigRepositoryProvider?.invoke()?.let { cfgRepo ->
            runCatching {
                cfgRepo.awaitInitialSnapshot()
                MirroredThumbDuplicateTreeMerger.mergeDuplicateServerTrees(
                    store = mirroredStore,
                    primaryConfigs = cfgRepo.configsFlow.value,
                    extraProfiles = cfgRepo.extraProfilesFlow.value
                )
            }
        }

        // Clean stray thumbs.1337db.tmp and hashes.1337hash.tmp left by interrupted writes.
        var reclaimed = 0L
        root.walkTopDown().forEach { f ->
            if (f.isFile && (f.name.equals(MirroredThumbDbStore.DB_TMP_FILE_NAME, ignoreCase = true) ||
                    f.name.equals(MirroredHashListStore.HASH_TMP_FILE_NAME, ignoreCase = true))
            ) {
                val sz = f.length().coerceAtLeast(0L)
                if (runCatching { f.delete() }.getOrDefault(false)) reclaimed += sz
            }
        }

        val allDbs = mirroredStore.listAllDatabases()
        val total = allDbs.size

        registry?.register(
            EditConversionJobItem(
                jobId = jobId,
                kind = EditConversionKind.THUMB_DB_PRUNE_COMPACT,
                rootLabel = root.name.ifBlank { "Thumbnails" },
                state = EditConversionJobState.RUNNING,
                percent = 0,
                unitsDone = 0,
                unitsTotal = total,
                itemsDone = 0,
                itemsTotal = total
            ),
            object : EditConversionJobActions {
                override fun pause() {}
                override fun resume() {}
                override fun cancel() { cancelled.set(true) }
                override fun retry() {}
            }
        )

        var scanned = 0
        var pruned = 0
        var orphansDeleted = 0
        var compacted = 0
        var skippedOffline = 0
        var doneCount = 0

        try {
            // Group databases by storage location so each location executes strictly 1-active FIFO.
            val groupedByLoc = allDbs.groupBy { info ->
                val mapped = info.mappedSource
                val provider = mapped?.providerTypeName?.let {
                    runCatching { ExplorerProviderType.valueOf(it) }.getOrNull()
                }
                if (mapped != null && provider != null && locCoord != null) {
                    locCoord.resolveQueueKey(mapped.mountId, provider, mapped.folderPath).keyId
                } else {
                    "local:unmapped"
                }
            }

            for ((locKeyId, dbList) in groupedByLoc) {
                if (cancelled.get()) throw CancellationException("Global thumbs prune cancelled")
                // Cooperatively wait briefly if a thumbnail job currently owns this storage location.
                if (locCoord != null && locKeyId != "local:unmapped") {
                    var waitedMs = 0L
                    while (locCoord.hasActiveJobForLocation(locKeyId) && waitedMs < MAX_LOCATION_WAIT_MS) {
                        if (cancelled.get()) throw CancellationException("Global thumbs prune cancelled")
                        delay(150L)
                        waitedMs += 150L
                    }
                }
                for (info in dbList) {
                    if (cancelled.get()) throw CancellationException("Global thumbs prune cancelled")
                    val label = info.mappedSource?.displayPath ?: info.mirroredRelativePath
                    onProgress?.invoke(doneCount, total, label)
                    val res = reconcileSingleInfo(info, forceCompactAnyDeadBytes = true)
                    scanned += res.databasesScanned
                    pruned += res.entriesPruned
                    orphansDeleted += res.orphanDatabasesDeleted
                    compacted += res.databasesCompacted
                    skippedOffline += res.skippedOfflineDatabases
                    reclaimed += res.bytesReclaimed
                    doneCount++
                    val pct = if (total <= 0) 100 else ((doneCount * 100) / total).coerceIn(0, 100)
                    registry?.publish(
                        EditConversionJobItem(
                            jobId = jobId,
                            kind = EditConversionKind.THUMB_DB_PRUNE_COMPACT,
                            rootLabel = root.name.ifBlank { "Thumbnails" },
                            activePath = label,
                            state = EditConversionJobState.RUNNING,
                            percent = pct,
                            unitsDone = doneCount,
                            unitsTotal = total,
                            itemsDone = pruned + orphansDeleted,
                            itemsTotal = total
                        )
                    )
                }
            }

            // Final pass: remove empty mirrored directories beneath root.
            root.walkBottomUp().forEach { dir ->
                if (dir != root && dir.isDirectory && dir.listFiles()?.isEmpty() == true) {
                    runCatching { dir.delete() }
                }
            }

            registry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.THUMB_DB_PRUNE_COMPACT,
                    rootLabel = root.name.ifBlank { "Thumbnails" },
                    state = EditConversionJobState.COMPLETED,
                    percent = 100,
                    unitsDone = total,
                    unitsTotal = total,
                    itemsDone = pruned + orphansDeleted,
                    itemsTotal = total
                )
            )
        } catch (ce: CancellationException) {
            registry?.publish(
                EditConversionJobItem(
                    jobId = jobId,
                    kind = EditConversionKind.THUMB_DB_PRUNE_COMPACT,
                    rootLabel = root.name.ifBlank { "Thumbnails" },
                    state = EditConversionJobState.CANCELLED,
                    percent = if (total <= 0) 0 else ((doneCount * 100) / total).coerceIn(0, 100),
                    unitsDone = doneCount,
                    unitsTotal = total,
                    itemsDone = pruned + orphansDeleted,
                    itemsTotal = total
                )
            )
            throw ce
        }

        GlobalThumbsPruneSummary(
            databasesScanned = scanned,
            entriesPruned = pruned,
            orphanDatabasesDeleted = orphansDeleted,
            databasesCompacted = compacted,
            skippedOfflineDatabases = skippedOffline,
            bytesReclaimed = reclaimed
        )
    }

    private suspend fun reconcileSingleInfo(
        info: ThumbsDbInspectionInfo,
        forceCompactAnyDeadBytes: Boolean
    ): GlobalThumbsPruneSummary {
        val dbFile = File(info.dbFilePath)
        val hashFile = dbFile.parentFile?.let { mirroredStore.hashListStore.resolveHashFileForMirroredDir(it) }
        if (!dbFile.isFile && (hashFile == null || !hashFile.isFile)) {
            return GlobalThumbsPruneSummary(databasesScanned = 1)
        }
        val mapped = info.mappedSource
        val provider = mapped?.providerTypeName?.let {
            runCatching { ExplorerProviderType.valueOf(it) }.getOrNull()
        }
        val compactLocalOnly: suspend () -> Pair<Int, Long> = {
            if (info.deadBytes > 0L && (forceCompactAnyDeadBytes || MirroredThumbDbHelpers.shouldAutoCompact(info.deadBytes, info.dbSizeBytes))) {
                val before = dbFile.length().coerceAtLeast(0L)
                val after = mirroredStore.compactDatabase(dbFile).dbSizeBytes
                1 to (before - after).coerceAtLeast(0L)
            } else 0 to 0L
        }

        if (mapped == null || provider == null || provider == ExplorerProviderType.CRYPTOMATOR || provider == ExplorerProviderType.ARCHIVE) {
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val mountRegistry = mountRegistryProvider()
        val remoteCoord = remoteCoordinatorProvider()
        val isRemote = !provider.isLocal
        if (isRemote && (!isNetworkAvailable() || (requiresLocalNetwork(mapped.mountId) && !isLocalNetworkGranted()))) {
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val fs = mountRegistry?.getFileSystem(mapped.mountId)
            ?: remoteCoord?.fileSystemForMountId(mapped.mountId)
        if (fs == null) {
            // Unmounted removable volume or disconnected remote server: never delete!
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val showHidden = !isPrivacyLocked()
        val folderPath = ExplorerPathUtils.normalizePath(mapped.folderPath)
        val statResult = runCatching { fs.stat(folderPath) }
        if (statResult.isFailure) {
            // Connection/timeout/auth failure -> offline safety guard!
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val statNode = statResult.getOrNull()
        if (statNode == null || !statNode.isDirectory) {
            // Double-check parent directory lists cleanly without this folder before deleting DB.
            val parentPath = ExplorerPathUtils.parentPath(folderPath, fs.rootPath)
            val folderName = folderPath.trimEnd('/').substringAfterLast('/')
            if (!showHidden && folderName.startsWith(".")) {
                val (c, r) = compactLocalOnly()
                return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
            }
            if (parentPath != null) {
                val parentList = runCatching { fs.listDirectory(parentPath, includeHidden = showHidden) }
                if (parentList.isSuccess && parentList.getOrThrow().none { it.isDirectory && it.name == folderName }) {
                    val oldBytes = dbFile.length().coerceAtLeast(0L)
                    mirroredStore.deleteDatabase(dbFile)
                    return GlobalThumbsPruneSummary(
                        databasesScanned = 1,
                        orphanDatabasesDeleted = 1,
                        bytesReclaimed = oldBytes
                    )
                }
            }
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val listResult = runCatching { fs.listDirectory(folderPath, includeHidden = showHidden) }
        if (listResult.isFailure) {
            val (c, r) = compactLocalOnly()
            return GlobalThumbsPruneSummary(databasesScanned = 1, databasesCompacted = c, skippedOfflineDatabases = 1, bytesReclaimed = r)
        }

        val serverLabel = if (isRemote) {
            remoteCoord?.serverLabelForMountId(mapped.mountId)?.takeIf { it.isNotBlank() }
                ?: mountRegistry?.getMount(mapped.mountId)?.displayName.orEmpty()
        } else ""
        val shareOrVol = if (provider == ExplorerProviderType.SAF_TREE) {
            mountRegistry?.getMount(mapped.mountId)?.displayName.orEmpty()
        } else ""
        val spec = MirroredThumbFolderSpec(
            mountId = mapped.mountId,
            providerType = provider,
            folderPath = folderPath,
            serverLabelOrHost = serverLabel,
            shareOrVolumeLabel = shareOrVol
        )
        val rec = mirroredStore.reconcileFolderListing(
            spec = spec,
            liveEntries = listResult.getOrThrow(),
            showHiddenFiles = showHidden,
            isFilteredOrPartial = false,
            listingSucceeded = true,
            explicitDbFile = dbFile
        )
        var compactedCount = if (rec.compactedDb) 1 else 0
        var totalReclaimed = rec.bytesReclaimed
        if (!rec.deletedEmptyDb && !rec.compactedDb && forceCompactAnyDeadBytes && dbFile.isFile) {
            val afterInfo = mirroredStore.inspectDatabase(dbFile)
            if (afterInfo.deadBytes > 0L) {
                val before = dbFile.length().coerceAtLeast(0L)
                val after = mirroredStore.compactDatabase(dbFile).dbSizeBytes
                compactedCount = 1
                totalReclaimed += (before - after).coerceAtLeast(0L)
            }
        }
        return GlobalThumbsPruneSummary(
            databasesScanned = 1,
            entriesPruned = rec.prunedEntries + rec.prunedHashEntries,
            orphanDatabasesDeleted = if (rec.deletedEmptyDb || rec.deletedEmptyHashFile) 1 else 0,
            databasesCompacted = compactedCount,
            bytesReclaimed = totalReclaimed
        )
    }

    private companion object {
        const val MAX_LOCATION_WAIT_MS = 5_000L
    }
}
