package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.data.local.SyncProfileEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID

enum class FolderSyncMode(
    val label: String,
    val shortBadge: String,
    val subtitle: String,
    val canUpload: Boolean,
    val canDownload: Boolean,
    val canDeleteLocal: Boolean,
    val canDeleteRemote: Boolean
) {
    TWO_WAY(
        label = "Two-Way",
        shortBadge = "⇄ Two-Way",
        subtitle = "Bidirectional sync propagating additions, edits, and ledger-tracked deletions",
        canUpload = true,
        canDownload = true,
        canDeleteLocal = true,
        canDeleteRemote = true
    ),
    UPLOAD_ONLY(
        label = "Upload Only",
        shortBadge = "↑ Upload",
        subtitle = "Upload new and modified local files without deleting remote files",
        canUpload = true,
        canDownload = false,
        canDeleteLocal = false,
        canDeleteRemote = false
    ),
    UPLOAD_THEN_DELETE_LOCAL(
        label = "Upload Then Delete Local",
        shortBadge = "↑🗑 Offload",
        subtitle = "Camera/export offload: delete local copy only after verified size & checksum match",
        canUpload = true,
        canDownload = false,
        canDeleteLocal = true,
        canDeleteRemote = false
    ),
    UPLOAD_MIRROR(
        label = "Upload Mirror",
        shortBadge = "↑= Mirror",
        subtitle = "Make remote folder match local folder exactly (deletes extra remote files)",
        canUpload = true,
        canDownload = false,
        canDeleteLocal = false,
        canDeleteRemote = true
    ),
    DOWNLOAD_ONLY(
        label = "Download Only",
        shortBadge = "↓ Download",
        subtitle = "Download new and modified remote files without deleting local files",
        canUpload = false,
        canDownload = true,
        canDeleteLocal = false,
        canDeleteRemote = false
    ),
    DOWNLOAD_THEN_DELETE_REMOTE(
        label = "Download Then Delete Remote",
        shortBadge = "↓🗑 Offload",
        subtitle = "Download remote files and delete remote copy only after verified local commit",
        canUpload = false,
        canDownload = true,
        canDeleteLocal = false,
        canDeleteRemote = true
    ),
    DOWNLOAD_MIRROR(
        label = "Download Mirror",
        shortBadge = "↓= Mirror",
        subtitle = "Make local folder match remote folder exactly (deletes extra local files)",
        canUpload = false,
        canDownload = true,
        canDeleteLocal = true,
        canDeleteRemote = false
    );

    val isMirrorMode: Boolean
        get() = this == UPLOAD_MIRROR || this == DOWNLOAD_MIRROR

    val isOffloadMode: Boolean
        get() = this == UPLOAD_THEN_DELETE_LOCAL || this == DOWNLOAD_THEN_DELETE_REMOTE

    companion object {
        fun fromName(raw: String?): FolderSyncMode =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: TWO_WAY
    }
}

enum class SyncConflictPolicy(
    val label: String,
    val subtitle: String
) {
    KEEP_BOTH(
        label = "Keep Both (Timestamp Suffix)",
        subtitle = "Preserve both versions by saving the displaced copy with a _conflict_yyyyMMdd_HHmmss suffix"
    ),
    PREFER_NEWER(
        label = "Prefer Newer",
        subtitle = "Overwrite the older modification timestamp with the newer copy"
    ),
    PREFER_LARGER(
        label = "Prefer Larger",
        subtitle = "Overwrite the smaller copy with the larger file (tie-breaker: newer)"
    ),
    PREFER_LOCAL(
        label = "Prefer Local",
        subtitle = "Local file always wins conflicts"
    ),
    PREFER_REMOTE(
        label = "Prefer Remote",
        subtitle = "Remote file always wins conflicts"
    ),
    SKIP_AND_FLAG(
        label = "Skip & Flag",
        subtitle = "Leave both files untouched and flag the conflict for manual review"
    );

    companion object {
        fun fromName(raw: String?): SyncConflictPolicy =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: KEEP_BOTH
    }
}

enum class HiddenDotfileSyncRule(val label: String, val subtitle: String) {
    EXCLUDE_DOTFILES(
        label = "Exclude Hidden Dotfiles",
        subtitle = "Skip files and folders starting with '.' (recommended)"
    ),
    INCLUDE_DOTFILES(
        label = "Include Hidden Dotfiles",
        subtitle = "Include dotfiles except internal sync/staging temps (still governed by .nomedia/cloud privacy guards)"
    );

    companion object {
        fun fromName(raw: String?): HiddenDotfileSyncRule =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: EXCLUDE_DOTFILES
    }
}

enum class NomediaSyncRule(val label: String, val subtitle: String) {
    EXCLUDE_NOMEDIA_FOLDERS(
        label = "Exclude .nomedia Folders",
        subtitle = "Preserve gallery privacy: skip folders containing .nomedia completely (default)"
    ),
    SYNC_NOMEDIA_TIER1_ONLY(
        label = "Allow .nomedia on Tier 1 LAN Only",
        subtitle = "Sync .nomedia folders only to local LAN Tier 1 servers; always blocked on external Cloud"
    ),
    INCLUDE_NOMEDIA_IF_PERMITTED(
        label = "Include .nomedia (Privacy Guarded)",
        subtitle = "Allow .nomedia folders on self-hosted/LAN routes; external Cloud BYOK/Drives remain blocked"
    );

    companion object {
        fun fromName(raw: String?): NomediaSyncRule =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: EXCLUDE_NOMEDIA_FOLDERS
    }
}

enum class FolderSyncRunStatus(val label: String) {
    IDLE("Ready"),
    RUNNING("Syncing…"),
    SUCCEEDED("Synced"),
    PARTIAL("Completed with Warnings"),
    CIRCUIT_BREAKER_TRIPPED("Paused • Mass-Delete Guard"),
    CONFLICTS_FLAGGED("Conflicts Flagged"),
    DEFERRED_TIER1("Deferred • Waiting for Tier 1 LAN"),
    WAITING_WIFI("Waiting for Wi-Fi"),
    CHECKPOINTED("Checkpointed • Will Resume"),
    FAILED("Failed");

    companion object {
        fun fromName(raw: String?): FolderSyncRunStatus =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: IDLE
    }
}

data class SyncProfile(
    val profileId: String = UUID.randomUUID().toString(),
    val name: String,
    val isEnabled: Boolean = true,
    val localMountId: String = "local_primary",
    val localPath: String,
    val remoteProviderId: String,
    val remoteServiceId: RemoteServiceId? = RemoteServiceId.fromId(remoteProviderId),
    val remotePath: String = "/",
    val syncMode: FolderSyncMode = FolderSyncMode.TWO_WAY,
    val conflictPolicy: SyncConflictPolicy = SyncConflictPolicy.KEEP_BOTH,
    val includeGlobs: List<String> = emptyList(),
    val excludeGlobs: List<String> = emptyList(),
    val includeRegex: String = "",
    val excludeRegex: String = "",
    val minSizeBytes: Long = 0L,
    val maxSizeBytes: Long = 0L,
    val hiddenDotfileRule: HiddenDotfileSyncRule = HiddenDotfileSyncRule.EXCLUDE_DOTFILES,
    val nomediaRule: NomediaSyncRule = NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS,
    val authorizeProtectedVaultFolders: Boolean = false,
    val useRecycleBinForLocalDeletes: Boolean = true,
    val circuitBreakerEnabled: Boolean = true,
    val circuitBreakerMaxDeletePercent: Int = DEFAULT_CIRCUIT_BREAKER_PERCENT,
    val circuitBreakerMaxDeleteCount: Int = DEFAULT_CIRCUIT_BREAKER_COUNT,
    val scheduleIntervalMinutes: Int = 0,
    val allowMobileData: Boolean = false,
    val tier1LanOnly: Boolean = false,
    val requiresCharging: Boolean = false,
    val requiresBatteryNotLow: Boolean = true,
    val lastSyncAtMs: Long = 0L,
    val lastSyncStatus: FolderSyncRunStatus = FolderSyncRunStatus.IDLE,
    val lastSyncSummary: String = "",
    val lastUploadedCount: Int = 0,
    val lastDownloadedCount: Int = 0,
    val lastDeletedCount: Int = 0,
    val lastConflictCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val sourceFolderUris: List<String> = emptyList(),
    val excludedSubfolders: List<String> = emptyList(),
    val multiFolderLayoutMode: MultiFolderLayoutMode = MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE,
    val useHashVerification: Boolean = true,
    val ignoreDuplicateHashFiles: Boolean = true,
    val sameNameDifferentHashPolicy: SameNameDifferentHashPolicy =
        SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND,
) {
    val effectiveSourceRoots: List<String>
        get() = SyncFolderSelectionAlgebra.resolveRoots(sourceFolderUris, localPath)

    val normalizedRemotePath: String
        get() {
            val clean = remotePath.trim().replace('\\', '/')
            if (clean.isEmpty() || clean == "/") return "/"
            val segments = clean.split('/').filter { it.isNotEmpty() && it != "." }
            if (segments.any { it == ".." }) {
                throw SecurityException("Invalid '..' traversal segment in remote sync path.")
            }
            return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
        }

    fun toEntity(): SyncProfileEntity {
        val resolvedRoots = effectiveSourceRoots
        val primaryLocal = resolvedRoots.firstOrNull() ?: localPath.trim()
        val coalescedExclusions = SyncFolderSelectionAlgebra.coalesceExclusions(resolvedRoots, excludedSubfolders)
        return SyncProfileEntity(
            profileId = profileId,
            name = name.trim().ifBlank { "Folder Sync" },
            isEnabled = isEnabled,
            localMountId = localMountId.trim().ifBlank { "local_primary" },
            localPath = primaryLocal,
            remoteProviderId = remoteProviderId.trim(),
            remoteServiceId = remoteServiceId?.id,
            remotePath = normalizedRemotePath,
            syncMode = syncMode.name,
            conflictPolicy = conflictPolicy.name,
            includeGlobsRaw = includeGlobs.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"),
            excludeGlobsRaw = excludeGlobs.map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"),
            includeRegex = includeRegex.trim(),
            excludeRegex = excludeRegex.trim(),
            minSizeBytes = minSizeBytes.coerceAtLeast(0L),
            maxSizeBytes = maxSizeBytes.coerceAtLeast(0L),
            hiddenDotfileRule = hiddenDotfileRule.name,
            nomediaRule = nomediaRule.name,
            authorizeProtectedVaultFolders = authorizeProtectedVaultFolders,
            useRecycleBinForLocalDeletes = useRecycleBinForLocalDeletes,
            circuitBreakerEnabled = circuitBreakerEnabled,
            circuitBreakerMaxDeletePercent = circuitBreakerMaxDeletePercent.coerceIn(1, 100),
            circuitBreakerMaxDeleteCount = circuitBreakerMaxDeleteCount.coerceAtLeast(1),
            scheduleIntervalMinutes = scheduleIntervalMinutes.coerceAtLeast(0),
            allowMobileData = allowMobileData,
            tier1LanOnly = tier1LanOnly,
            requiresCharging = requiresCharging,
            requiresBatteryNotLow = requiresBatteryNotLow,
            lastSyncAtMs = lastSyncAtMs,
            lastSyncStatus = lastSyncStatus.name,
            lastSyncSummary = lastSyncSummary,
            lastUploadedCount = lastUploadedCount,
            lastDownloadedCount = lastDownloadedCount,
            lastDeletedCount = lastDeletedCount,
            lastConflictCount = lastConflictCount,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            sourceFolderUrisJson = SyncFolderSelectionAlgebra.encodePathListJson(resolvedRoots),
            excludedSubfoldersJson = SyncFolderSelectionAlgebra.encodePathListJson(coalescedExclusions),
            multiFolderLayoutMode = multiFolderLayoutMode.name,
            useHashVerification = useHashVerification,
            ignoreDuplicateHashFiles = ignoreDuplicateHashFiles,
            sameNameDifferentHashPolicy = sameNameDifferentHashPolicy.name,
        )
    }

    companion object {
        const val DEFAULT_CIRCUIT_BREAKER_PERCENT = 25
        const val DEFAULT_CIRCUIT_BREAKER_COUNT = 50

        fun parseGlobList(raw: String): List<String> =
            raw.split('\n', ',', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
    }
}

fun SyncProfileEntity.toDomain(): SyncProfile = SyncProfile(
    profileId = profileId,
    name = name,
    isEnabled = isEnabled,
    localMountId = localMountId,
    localPath = localPath,
    remoteProviderId = remoteProviderId,
    remoteServiceId = RemoteServiceId.fromId(remoteServiceId) ?: RemoteServiceId.fromId(remoteProviderId),
    remotePath = remotePath,
    syncMode = FolderSyncMode.fromName(syncMode),
    conflictPolicy = SyncConflictPolicy.fromName(conflictPolicy),
    includeGlobs = SyncProfile.parseGlobList(includeGlobsRaw),
    excludeGlobs = SyncProfile.parseGlobList(excludeGlobsRaw),
    includeRegex = includeRegex,
    excludeRegex = excludeRegex,
    minSizeBytes = minSizeBytes.coerceAtLeast(0L),
    maxSizeBytes = maxSizeBytes.coerceAtLeast(0L),
    hiddenDotfileRule = HiddenDotfileSyncRule.fromName(hiddenDotfileRule),
    nomediaRule = NomediaSyncRule.fromName(nomediaRule),
    authorizeProtectedVaultFolders = authorizeProtectedVaultFolders,
    useRecycleBinForLocalDeletes = useRecycleBinForLocalDeletes,
    circuitBreakerEnabled = circuitBreakerEnabled,
    circuitBreakerMaxDeletePercent = circuitBreakerMaxDeletePercent.coerceIn(1, 100),
    circuitBreakerMaxDeleteCount = circuitBreakerMaxDeleteCount.coerceAtLeast(1),
    scheduleIntervalMinutes = scheduleIntervalMinutes.coerceAtLeast(0),
    allowMobileData = allowMobileData,
    tier1LanOnly = tier1LanOnly,
    requiresCharging = requiresCharging,
    requiresBatteryNotLow = requiresBatteryNotLow,
    lastSyncAtMs = lastSyncAtMs,
    lastSyncStatus = FolderSyncRunStatus.fromName(lastSyncStatus),
    lastSyncSummary = lastSyncSummary,
    lastUploadedCount = lastUploadedCount,
    lastDownloadedCount = lastDownloadedCount,
    lastDeletedCount = lastDeletedCount,
    lastConflictCount = lastConflictCount,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
    sourceFolderUris = SyncFolderSelectionAlgebra.resolveRoots(
        SyncFolderSelectionAlgebra.decodePathListJson(sourceFolderUrisJson),
        localPath
    ),
    excludedSubfolders = SyncFolderSelectionAlgebra.decodePathListJson(excludedSubfoldersJson),
    multiFolderLayoutMode = MultiFolderLayoutMode.fromName(multiFolderLayoutMode),
    useHashVerification = useHashVerification,
    ignoreDuplicateHashFiles = ignoreDuplicateHashFiles,
    sameNameDifferentHashPolicy = SameNameDifferentHashPolicy.fromStored(sameNameDifferentHashPolicy),
)

sealed interface LocalRootStatus {
    data object Ready : LocalRootStatus
    data class UnmountedOrMissing(val reason: String) : LocalRootStatus
}

data class LocalSyncFileEntry(
    val relativePath: String,
    val absoluteOrFsPath: String,
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
    val isHidden: Boolean,
    val insideNomediaFolder: Boolean,
    val explorerNode: ExplorerNode
) {
    val fileName: String
        get() = relativePath.substringAfterLast('/')
}

data class LocalScanSnapshot(
    val files: List<LocalSyncFileEntry>,
    val nomediaRelativeDirs: Set<String>,
    val skippedWarnings: List<String> = emptyList()
)

data class LocalDeleteOutcome(
    val deleted: Boolean,
    val movedToRecycleBin: Boolean = false,
    val detail: String? = null
)

fun interface LocalSyncDeleteHandler {
    suspend fun deleteLocalNode(
        fileSystem: ExplorerFileSystem,
        node: ExplorerNode,
        useRecycleBin: Boolean
    ): LocalDeleteOutcome
}

interface LocalSyncEndpoint {
    val rootDisplayPath: String
    val isReadOnly: Boolean
        get() = false

    suspend fun checkRootAccessible(): LocalRootStatus
    suspend fun scanFiles(excludedRelativePrefixes: Set<String> = emptySet()): LocalScanSnapshot
    suspend fun statFile(relativePath: String): LocalSyncFileEntry? = null
    suspend fun openInputStream(relativePath: String): InputStream
    suspend fun readWindowBytes(relativePath: String, offsetBytes: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        return openInputStream(relativePath).use { input ->
            var skipped = 0L
            while (skipped < offsetBytes) {
                val s = input.skip(offsetBytes - skipped)
                if (s > 0L) skipped += s else {
                    if (input.read() < 0) return ByteArray(0)
                    skipped++
                }
            }
            val buf = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(buf, got, length - got)
                if (n <= 0) break
                got += n
            }
            if (got == buf.size) buf else buf.copyOf(got)
        }
    }
    suspend fun writeAtomicFromTempFile(
        relativePath: String,
        tempFile: File,
        mimeType: String,
        lastModifiedMs: Long
    ): LocalSyncFileEntry

    suspend fun renameLocalFile(
        relativePath: String,
        newRelativePath: String
    ): LocalSyncFileEntry

    suspend fun deleteLocalFile(
        entry: LocalSyncFileEntry,
        routeToRecycleBin: Boolean
    ): LocalDeleteOutcome
}

class ExplorerFileSystemLocalSyncEndpoint(
    private val fileSystem: ExplorerFileSystem,
    private val rootPath: String,
    override val isReadOnly: Boolean = false,
    private val deleteHandler: LocalSyncDeleteHandler = DirectLocalDeleteHandler,
    private val onLocalPathMutated: (String) -> Unit = {}
) : LocalSyncEndpoint {

    private val normalizedRoot: String = ExplorerPathUtils.normalizePath(rootPath.ifBlank { fileSystem.rootPath })

    override val rootDisplayPath: String
        get() = normalizedRoot

    private val useDirectFileOps: Boolean = LocalSyncDirectFileOps.shouldUseDirectFileAccess(
        providerType = fileSystem.providerType,
        normalizedRoot = normalizedRoot
    )

    override suspend fun checkRootAccessible(): LocalRootStatus = withContext(Dispatchers.IO) {
        if (fileSystem.providerType == ExplorerProviderType.LOCAL_DIRECT &&
            fileSystem.rootPath == "/storage/emulated/0" &&
            normalizedRoot == "/"
        ) {
            return@withContext LocalRootStatus.UnmountedOrMissing("Invalid local sync root '/'.")
        }
        if (useDirectFileOps) {
            return@withContext LocalSyncDirectFileOps.checkRootAccessible(normalizedRoot)
        }
        val node = runCatching { fileSystem.stat(normalizedRoot) }.getOrNull()
        when {
            node == null -> LocalRootStatus.UnmountedOrMissing(
                "Local folder missing or unmounted: $normalizedRoot"
            )
            !node.isDirectory -> LocalRootStatus.UnmountedOrMissing(
                "Local sync path is not a folder: $normalizedRoot"
            )
            else -> LocalRootStatus.Ready
        }
    }

    override suspend fun scanFiles(excludedRelativePrefixes: Set<String>): LocalScanSnapshot = withContext(Dispatchers.IO) {
        if (useDirectFileOps) {
            return@withContext LocalSyncDirectFileOps.scanDirectTree(
                mountId = fileSystem.mountId,
                normalizedRoot = normalizedRoot,
                excludedRelativePrefixes = excludedRelativePrefixes
            )
        }
        val collected = ArrayList<LocalSyncFileEntry>()
        val nomediaDirs = LinkedHashSet<String>()
        val skippedWarnings = ArrayList<String>()
        val queue = ArrayDeque<Pair<String, Boolean>>()
        queue.addLast(normalizedRoot to false)
        var visitedDirs = 0

        while (queue.isNotEmpty() && visitedDirs < MAX_SCAN_DIRS) {
            currentCoroutineContext().ensureActive()
            val (dirPath, inheritedNomedia) = queue.removeFirst()
            visitedDirs++

            val dirRel = toRelativePath(dirPath)
            if (dirRel.isNotEmpty() && isRelativeExcluded(dirRel, excludedRelativePrefixes)) {
                continue
            }

            val children = try {
                fileSystem.listDirectory(dirPath, includeHidden = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                skippedWarnings += "Skipped unreadable folder (${t.message ?: t.javaClass.simpleName}): ${dirRel.ifEmpty { normalizedRoot }}"
                continue
            }
            val dirHasNomedia = inheritedNomedia ||
                runCatching { fileSystem.stat(dirPath)?.hasNomediaSentinel == true }.getOrDefault(false) ||
                children.any { !it.isDirectory && it.name.equals(".nomedia", ignoreCase = true) }

            if (dirHasNomedia) {
                nomediaDirs += dirRel
            }

            for (child in children) {
                if (child.isDirectory) {
                    val childRel = toRelativePath(child.path)
                    if (childRel.isNotEmpty() && !isRelativeExcluded(childRel, excludedRelativePrefixes)) {
                        queue.addLast(child.path to dirHasNomedia)
                    }
                } else if (child.isFile) {
                    val rel = toRelativePath(child.path)
                    if (rel.isEmpty()) continue
                    val hiddenBySegment = child.isHidden ||
                        rel.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
                    collected += LocalSyncFileEntry(
                        relativePath = rel,
                        absoluteOrFsPath = child.path,
                        uriString = child.uriString,
                        sizeBytes = child.sizeBytes.coerceAtLeast(0L),
                        lastModifiedMs = child.lastModifiedMs.coerceAtLeast(0L),
                        mimeType = child.mimeType.ifBlank {
                            ExplorerPathUtils.guessMimeType(child.name, isDirectory = false)
                                .ifBlank { "application/octet-stream" }
                        },
                        isHidden = hiddenBySegment,
                        insideNomediaFolder = dirHasNomedia || child.name.equals(".nomedia", ignoreCase = true),
                        explorerNode = child
                    )
                }
            }
        }

        LocalScanSnapshot(
            files = collected.sortedBy { it.relativePath.lowercase(Locale.US) },
            nomediaRelativeDirs = nomediaDirs,
            skippedWarnings = skippedWarnings
        )
    }

    private fun isRelativeExcluded(rel: String, prefixes: Set<String>): Boolean {
        if (prefixes.isEmpty()) return false
        val norm = rel.trim().replace('\\', '/').trim('/')
        return prefixes.any { raw ->
            val p = raw.trim().replace('\\', '/').trim('/')
            p.isNotEmpty() && (norm.equals(p, ignoreCase = true) || norm.startsWith("$p/", ignoreCase = true))
        }
    }

    override suspend fun statFile(relativePath: String): LocalSyncFileEntry? = withContext(Dispatchers.IO) {
        val clean = normalizeRelativeSyncPath(relativePath)
        if (useDirectFileOps) {
            return@withContext LocalSyncDirectFileOps.statDirect(fileSystem.mountId, normalizedRoot, clean)
        }
        val fsPath = resolveChildFsPath(clean)
        val node = fileSystem.stat(fsPath) ?: return@withContext null
        if (!node.isFile) return@withContext null
        toEntry(clean, node)
    }

    override suspend fun openInputStream(relativePath: String): InputStream {
        val clean = normalizeRelativeSyncPath(relativePath)
        if (useDirectFileOps) {
            return LocalSyncDirectFileOps.openDirectInputStream(normalizedRoot, clean)
        }
        val fsPath = resolveChildFsPath(clean)
        return fileSystem.openInputStream(fsPath)
    }

    override suspend fun readWindowBytes(relativePath: String, offsetBytes: Long, length: Int): ByteArray =
        withContext(Dispatchers.IO) {
            if (length <= 0) return@withContext ByteArray(0)
            val clean = normalizeRelativeSyncPath(relativePath)
            val fsPath = resolveChildFsPath(clean)
            if (useDirectFileOps) {
                val target = File(normalizedRoot, clean.replace('/', File.separatorChar))
                if (!target.isFile) return@withContext ByteArray(0)
                return@withContext java.io.RandomAccessFile(target, "r").use { raf ->
                    raf.seek(offsetBytes.coerceAtLeast(0L))
                    val buf = ByteArray(length)
                    var got = 0
                    while (got < length) {
                        val n = raf.read(buf, got, length - got)
                        if (n <= 0) break
                        got += n
                    }
                    if (got == buf.size) buf else buf.copyOf(got)
                }
            }
            fileSystem.openRandomAccess(fsPath).use { raf ->
                raf.seek(offsetBytes.coerceAtLeast(0L))
                val buf = ByteArray(length)
                var got = 0
                while (got < length) {
                    val n = raf.read(buf, got, length - got)
                    if (n <= 0) break
                    got += n
                }
                if (got == buf.size) buf else buf.copyOf(got)
            }
        }

    override suspend fun writeAtomicFromTempFile(
        relativePath: String,
        tempFile: File,
        mimeType: String,
        lastModifiedMs: Long
    ): LocalSyncFileEntry = withContext(Dispatchers.IO) {
        if (isReadOnly) {
            throw IOException("Local mount is read-only: ${fileSystem.displayName}")
        }
        val cleanRel = normalizeRelativeSyncPath(relativePath)
        if (useDirectFileOps) {
            val committed = LocalSyncDirectFileOps.writeAtomicDirect(
                mountId = fileSystem.mountId,
                normalizedRoot = normalizedRoot,
                relativePath = cleanRel,
                tempFile = tempFile,
                lastModifiedMs = lastModifiedMs
            )
            onLocalPathMutated(committed.absoluteOrFsPath)
            return@withContext committed
        }
        val segments = cleanRel.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "Empty relative path" }
        val fileName = ExplorerPathUtils.validateSingleName(segments.last())
        val parentDirPath = ensureFolderChain(segments.dropLast(1))
        val targetPath = ExplorerPathUtils.joinPath(parentDirPath, fileName)
        require(ExplorerPathUtils.isSameOrDescendantPath(normalizedRoot, targetPath)) {
            "Target escapes sync root: $cleanRel"
        }
        if (fileSystem.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            val localFile = File(targetPath)
            if (java.nio.file.Files.isSymbolicLink(localFile.toPath())) {
                throw SecurityException("Refusing to write through symbolic link: $cleanRel")
            }
            val canonicalRoot = File(normalizedRoot).canonicalFile
            val canonicalTarget = localFile.canonicalFile
            val rootPrefix = if (canonicalRoot.path.endsWith(File.separator)) {
                canonicalRoot.path
            } else {
                "${canonicalRoot.path}${File.separator}"
            }
            if (canonicalTarget.path != canonicalRoot.path && !canonicalTarget.path.startsWith(rootPrefix)) {
                throw SecurityException("Canonical sync target escapes root: $cleanRel")
            }
        }
        val expectedBytes = tempFile.length().coerceAtLeast(0L)
        val resolvedMime = mimeType.ifBlank { ExplorerPathUtils.guessMimeType(fileName, isDirectory = false) }

        val tempName = ".sync_dl_tmp_${UUID.randomUUID().toString().take(8)}_$fileName"
        val tempFsPath = ExplorerPathUtils.joinPath(parentDirPath, tempName)
        var bytesWritten = 0L
        val buf = ByteArray(STREAM_BUFFER_BYTES)

        try {
            tempFile.inputStream().use { input ->
                fileSystem.openOutputStream(tempFsPath, mimeType = resolvedMime, append = false).use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) {
                            out.write(buf, 0, n)
                            bytesWritten += n
                        }
                    }
                    out.flush()
                }
            }
            if (bytesWritten != expectedBytes) {
                throw IOException("Local write size mismatch for $cleanRel: expected $expectedBytes, wrote $bytesWritten")
            }

            val existing = fileSystem.stat(targetPath)
            if (existing != null) {
                if (existing.isDirectory) {
                    throw IOException("Cannot replace directory with file at $cleanRel")
                }
                if (!fileSystem.delete(targetPath, recursive = false)) {
                    throw IOException("Failed to remove old local file before commit: $cleanRel")
                }
            }
            val committed = fileSystem.rename(tempFsPath, fileName)
            applyMtimeIfDirectFile(committed, lastModifiedMs)
            val finalNode = fileSystem.stat(targetPath) ?: committed
            onLocalPathMutated(finalNode.path)
            toEntry(cleanRel, finalNode)
        } catch (t: Throwable) {
            runCatching { fileSystem.delete(tempFsPath, recursive = false) }
            if (t is CancellationException) throw t
            throw t
        }
    }

    override suspend fun renameLocalFile(
        relativePath: String,
        newRelativePath: String
    ): LocalSyncFileEntry = withContext(Dispatchers.IO) {
        if (isReadOnly) {
            throw IOException("Local mount is read-only: ${fileSystem.displayName}")
        }
        val cleanOld = normalizeRelativeSyncPath(relativePath)
        val cleanNew = normalizeRelativeSyncPath(newRelativePath)
        val oldFsPath = resolveChildFsPath(cleanOld)
        val oldParent = cleanOld.substringBeforeLast('/', "")
        val newParent = cleanNew.substringBeforeLast('/', "")
        val newName = ExplorerPathUtils.validateSingleName(cleanNew.substringAfterLast('/'))

        if (oldParent == newParent) {
            val renamed = fileSystem.rename(oldFsPath, newName)
            onLocalPathMutated(renamed.path)
            return@withContext toEntry(cleanNew, renamed)
        }

        val targetParentFsPath = ensureFolderChain(newParent.split('/').filter { it.isNotEmpty() })
        val moved = fileSystem.copyMoveStream(
            sourceFs = fileSystem,
            sourcePath = oldFsPath,
            targetParentPath = targetParentFsPath,
            targetName = newName,
            move = true,
            overwrite = true
        )
        onLocalPathMutated(moved.path)
        toEntry(cleanNew, moved)
    }

    override suspend fun deleteLocalFile(
        entry: LocalSyncFileEntry,
        routeToRecycleBin: Boolean
    ): LocalDeleteOutcome = withContext(Dispatchers.IO) {
        if (isReadOnly) {
            return@withContext LocalDeleteOutcome(
                deleted = false,
                detail = "Local mount is read-only"
            )
        }
        val outcome = deleteHandler.deleteLocalNode(
            fileSystem = fileSystem,
            node = entry.explorerNode,
            useRecycleBin = routeToRecycleBin
        )
        if (outcome.deleted) {
            onLocalPathMutated(entry.absoluteOrFsPath)
        }
        outcome
    }

    private suspend fun ensureFolderChain(relativeSegments: List<String>): String {
        var current = normalizedRoot
        val rootNode = fileSystem.stat(current)
        if (rootNode == null) {
            val parent = ExplorerPathUtils.parentPath(current, fileSystem.rootPath)
            val name = current.substringAfterLast('/')
            if (parent != null && name.isNotBlank()) {
                current = fileSystem.createDirectory(parent, name).path
            }
        }
        val localRootCanon = if (fileSystem.providerType == ExplorerProviderType.LOCAL_DIRECT) {
            File(normalizedRoot).canonicalFile
        } else null
        val localRootPrefix = localRootCanon?.let {
            if (it.path.endsWith(File.separator)) it.path else "${it.path}${File.separator}"
        }
        for (segment in relativeSegments) {
            val clean = ExplorerPathUtils.validateSingleName(segment)
            val next = ExplorerPathUtils.joinPath(current, clean)
            if (!ExplorerPathUtils.isSameOrDescendantPath(normalizedRoot, next)) {
                throw SecurityException("Folder chain escapes sync root: $next")
            }
            if (localRootCanon != null && localRootPrefix != null) {
                val nextFile = File(next)
                if (java.nio.file.Files.isSymbolicLink(nextFile.toPath())) {
                    throw SecurityException("Refusing symbolic link directory in sync root: $clean")
                }
                val canonNext = nextFile.canonicalFile
                if (canonNext.path != localRootCanon.path && !canonNext.path.startsWith(localRootPrefix)) {
                    throw SecurityException("Canonical directory escapes sync root: $clean")
                }
            }
            val existing = fileSystem.stat(next)
            current = when {
                existing == null -> fileSystem.createDirectory(current, clean).path
                existing.isDirectory -> existing.path
                else -> throw IOException("Path component is a file, not a directory: $next")
            }
        }
        return current
    }

    private fun resolveChildFsPath(relativePath: String): String {
        val clean = normalizeRelativeSyncPath(relativePath)
        var current = normalizedRoot
        clean.split('/').filter { it.isNotEmpty() }.forEach { seg ->
            current = ExplorerPathUtils.joinPath(current, seg)
        }
        require(ExplorerPathUtils.isSameOrDescendantPath(normalizedRoot, current)) {
            "Relative path escapes sync root: $relativePath"
        }
        return current
    }

    private fun toRelativePath(fsPath: String): String {
        val norm = ExplorerPathUtils.normalizePath(fsPath)
        if (norm == normalizedRoot) return ""
        val prefix = if (normalizedRoot.endsWith("/")) normalizedRoot else "$normalizedRoot/"
        return norm.removePrefix(prefix).trimStart('/')
    }

    private fun toEntry(relativePath: String, node: ExplorerNode): LocalSyncFileEntry {
        val isHidden = node.isHidden ||
            relativePath.split('/').any { seg -> seg.startsWith(".") && seg.length > 1 }
        return LocalSyncFileEntry(
            relativePath = relativePath,
            absoluteOrFsPath = node.path,
            uriString = node.uriString,
            sizeBytes = node.sizeBytes.coerceAtLeast(0L),
            lastModifiedMs = node.lastModifiedMs.coerceAtLeast(0L),
            mimeType = node.mimeType,
            isHidden = isHidden,
            insideNomediaFolder = false,
            explorerNode = node
        )
    }

    private fun applyMtimeIfDirectFile(node: ExplorerNode, lastModifiedMs: Long) {
        if (lastModifiedMs <= 0L) return
        val directPath = when {
            node.uriString.startsWith("file://") -> node.uriString.removePrefix("file://")
            fileSystem.providerType == ExplorerProviderType.LOCAL_DIRECT -> node.path
            else -> null
        } ?: return
        val file = File(directPath)
        if (file.exists()) {
            runCatching { file.setLastModified(lastModifiedMs) }
        }
    }

    private object DirectLocalDeleteHandler : LocalSyncDeleteHandler {
        override suspend fun deleteLocalNode(
            fileSystem: ExplorerFileSystem,
            node: ExplorerNode,
            useRecycleBin: Boolean
        ): LocalDeleteOutcome {
            val ok = fileSystem.delete(node.path, recursive = false)
            return LocalDeleteOutcome(
                deleted = ok,
                movedToRecycleBin = false,
                detail = if (ok) "Deleted locally" else "Failed to delete ${node.name}"
            )
        }
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val MAX_SCAN_DIRS = 8_192

        fun normalizeRelativeSyncPath(raw: String): String {
            val fixed = raw.trim().replace('\\', '/').trim('/')
            val parts = fixed.split('/').filter { it.isNotBlank() }
            require(parts.isNotEmpty()) { "Relative path cannot be empty: $raw" }
            parts.forEach { seg ->
                require(seg != "." && seg != ".." && '\u0000' !in seg) {
                    "Invalid relative path segment '$seg' in $raw"
                }
            }
            return parts.joinToString("/")
        }
    }
}

enum class SyncActionType(val label: String) {
    UPLOAD("Upload"),
    UPLOAD_AND_DELETE_LOCAL("Upload & Delete Local"),
    DOWNLOAD("Download"),
    DOWNLOAD_AND_DELETE_REMOTE("Download & Delete Remote"),
    DELETE_LOCAL("Delete Local"),
    DELETE_REMOTE("Delete Remote"),
    KEEP_BOTH_CONFLICT("Keep Both (Conflict)"),
    CONFLICT_SKIPPED("Skipped (Conflict)"),
    SEED_LEDGER_ONLY("Record Baseline");

    val isUpload: Boolean
        get() = this == UPLOAD || this == UPLOAD_AND_DELETE_LOCAL

    val isDownload: Boolean
        get() = this == DOWNLOAD || this == DOWNLOAD_AND_DELETE_REMOTE

    val isDelete: Boolean
        get() = this == DELETE_LOCAL || this == DELETE_REMOTE
}

enum class SyncDeleteSide {
    LOCAL,
    REMOTE
}

enum class SyncConflictKind(val label: String) {
    EDIT_EDIT("Modified on both sides"),
    LOCAL_EDIT_REMOTE_DELETE("Edited locally, deleted remotely"),
    LOCAL_DELETE_REMOTE_EDIT("Deleted locally, edited remotely"),
    PRE_EXISTING_DIVERGENT("Divergent pre-existing files")
}

data class PlannedSyncItem(
    val relativePath: String,
    val parentFolder: String,
    val fileName: String,
    val action: SyncActionType,
    val bytesToTransfer: Long = 0L,
    val localSize: Long? = null,
    val localMtime: Long? = null,
    val remoteSize: Long? = null,
    val remoteMtime: Long? = null,
    val remoteTargetKey: String? = null,
    val remoteEtagOrId: String? = null,
    val remoteSha1: String? = null,
    val deleteSide: SyncDeleteSide? = null,
    val willUseRecycleBin: Boolean = false,
    val keepBothSuffixedPath: String? = null,
    val keepBothWinnerSide: SyncDeleteSide? = null,
    val reason: String = "",
    val contentSha256: String? = null,
    val replacesExistingDestination: Boolean = false,
)

data class PlannedSyncConflict(
    val relativePath: String,
    val conflictKind: SyncConflictKind,
    val policyApplied: SyncConflictPolicy,
    val resolutionLabel: String,
    val localSize: Long?,
    val localMtime: Long?,
    val remoteSize: Long?,
    val remoteMtime: Long?,
    val isSkippedAndFlagged: Boolean
)

data class SyncDiffTreeFolder(
    val folderPath: String,
    val depth: Int,
    val uploadCount: Int,
    val downloadCount: Int,
    val deleteCount: Int,
    val conflictCount: Int,
    val items: List<PlannedSyncItem>,
    val conflicts: List<PlannedSyncConflict>
)

data class CircuitBreakerAlert(
    val plannedDeleteCount: Int,
    val localDeleteCount: Int,
    val remoteDeleteCount: Int,
    val referenceFileCount: Int,
    val deletePercent: Int,
    val maxPercentThreshold: Int,
    val maxCountThreshold: Int,
    val isEmptySourceWipe: Boolean,
    val message: String
)

data class FolderSyncPlan(
    val profile: SyncProfile,
    val generatedAtMs: Long,
    val activeTierLabel: String?,
    val connectionState: TwoTierConnectionState?,
    val willUpload: List<PlannedSyncItem>,
    val willDownload: List<PlannedSyncItem>,
    val willDelete: List<PlannedSyncItem>,
    val conflicts: List<PlannedSyncConflict>,
    val keepBothActions: List<PlannedSyncItem> = emptyList(),
    val ledgerSeedItems: List<PlannedSyncItem> = emptyList(),
    val staleLedgerPathsToPrune: List<String> = emptyList(),
    val treeFolders: List<SyncDiffTreeFolder> = emptyList(),
    val scannedLocalCount: Int = 0,
    val scannedRemoteCount: Int = 0,
    val unchangedCount: Int = 0,
    val filteredOutCount: Int = 0,
    val protectedSkippedCount: Int = 0,
    val totalUploadBytes: Long = willUpload.sumOf { it.bytesToTransfer },
    val totalDownloadBytes: Long = willDownload.sumOf { it.bytesToTransfer },
    val totalDeleteBytes: Long = willDelete.sumOf { item ->
        when (item.deleteSide) {
            SyncDeleteSide.LOCAL -> item.localSize ?: 0L
            SyncDeleteSide.REMOTE -> item.remoteSize ?: 0L
            null -> 0L
        }
    },
    val circuitBreakerAlert: CircuitBreakerAlert? = null,
    val preFlightBlockReason: String? = null,
    val preFlightStatus: FolderSyncRunStatus? = null,
    val cachedLocalScan: LocalScanSnapshot? = null,
    val existingRemoteDirs: Set<String> = emptySet(),
    val warnings: List<String> = emptyList(),
    val duplicateHashIgnoredCount: Int = 0,
    val hashConflictsRequiringPrompt: List<SyncHashConflictCandidate> = emptyList(),
) {
    val totalActionCount: Int
        get() = willUpload.size + willDownload.size + willDelete.size + keepBothActions.size

    val flaggedConflictCount: Int
        get() = conflicts.count { it.isSkippedAndFlagged }

    val hasAnyWork: Boolean
        get() = totalActionCount > 0 || ledgerSeedItems.isNotEmpty()
}

data class FolderSyncProgress(
    val profileId: String,
    val profileName: String,
    val completedItems: Int,
    val totalItems: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val currentRelativePath: String,
    val currentActionLabel: String
) {
    val progressPercent: Int
        get() = when {
            totalBytes > 0L -> ((bytesTransferred * 100L) / totalBytes).toInt().coerceIn(0, 100)
            totalItems > 0 -> ((completedItems * 100) / totalItems).coerceIn(0, 100)
            else -> 0
        }
}

data class FolderSyncExecutionSummary(
    val profileId: String,
    val profileName: String,
    val status: FolderSyncRunStatus,
    val uploadedCount: Int = 0,
    val downloadedCount: Int = 0,
    val deletedLocalCount: Int = 0,
    val movedToRecycleBinCount: Int = 0,
    val deletedRemoteCount: Int = 0,
    val conflictsResolvedCount: Int = 0,
    val conflictsFlaggedCount: Int = 0,
    val protectedSkippedCount: Int = 0,
    val bytesUploaded: Long = 0L,
    val bytesDownloaded: Long = 0L,
    val durationMs: Long = 0L,
    val wasCheckpointed: Boolean = false,
    val circuitBreakerAlert: CircuitBreakerAlert? = null,
    val errors: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val summaryMessage: String = "",
    val duplicateHashIgnoredCount: Int = 0,
) {
    val totalDeletedCount: Int
        get() = deletedLocalCount + deletedRemoteCount

    val isRetryableFailure: Boolean
        get() = status == FolderSyncRunStatus.CHECKPOINTED ||
            status == FolderSyncRunStatus.DEFERRED_TIER1 ||
            status == FolderSyncRunStatus.WAITING_WIFI
}
