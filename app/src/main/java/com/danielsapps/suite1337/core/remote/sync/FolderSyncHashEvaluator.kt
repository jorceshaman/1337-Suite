package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.HashListEntry
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredHashListStore
import com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec
import com.danielsapps.suite1337.core.explorer.thumbs.StreamingTwoTierHasher
import com.danielsapps.suite1337.core.explorer.thumbs.ThumbHashFullReadThreshold
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierFileSha256Hasher
import com.danielsapps.suite1337.core.explorer.thumbs.TwoTierSha256Result
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.remote.provider.LocalStorageSyncProvider
import com.danielsapps.suite1337.core.remote.provider.SyncStorageProvider
import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class SameNameDifferentHashPolicy {
    /** Default: opens `SyncHashConflictSheet` on manual runs; safe Rename (Keep Both) in background. */
    ASK_ON_MANUAL_RENAME_BACKGROUND,
    /** Opens `SyncHashConflictSheet` on manual runs; holds & posts deep-linked notification in background. */
    ASK_ON_MANUAL_HOLD_AND_NOTIFY,
    /** Atomically overwrites destination via `.1337part` staging when same filename has different hash. */
    REPLACE,
    /** Keeps existing file and writes incoming copy as `<stem> (2).<ext>` without looping. */
    RENAME_KEEP_BOTH,
    /** Optional legacy timestamp-winner mode. */
    KEEP_NEWER_TIMESTAMP;

    val asksOnManual: Boolean
        get() = this == ASK_ON_MANUAL_RENAME_BACKGROUND || this == ASK_ON_MANUAL_HOLD_AND_NOTIFY

    companion object {
        fun fromStored(raw: String?): SameNameDifferentHashPolicy =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
                ?: ASK_ON_MANUAL_RENAME_BACKGROUND
    }
}

enum class SameNameConflictChoice {
    RENAME_KEEP_BOTH,
    REPLACE,
    SKIP,
}

data class SyncHashConflictCandidate(
    val relativePath: String,
    val localSizeBytes: Long,
    val localModifiedMs: Long,
    val localHashPreview: String?,
    val remoteSizeBytes: Long,
    val remoteModifiedMs: Long,
    val remoteHashPreview: String?,
    val proposedRenameRelativePath: String,
)

/**
 * Thread-safe handoff holding per-file user conflict choices picked in `SyncHashConflictSheet`
 * until `FolderSyncEngine` / `FolderSyncWorker` consumes them for that profile run.
 */
object FolderSyncConflictResolutionStore {
    private val byProfile = ConcurrentHashMap<String, Map<String, SameNameConflictChoice>>()

    fun putResolutions(profileId: String, choices: Map<String, SameNameConflictChoice>) {
        if (choices.isEmpty()) byProfile.remove(profileId)
        else byProfile[profileId] = LinkedHashMap(choices)
    }

    fun consumeResolutions(profileId: String): Map<String, SameNameConflictChoice> =
        byProfile.remove(profileId).orEmpty()

    fun peekResolutions(profileId: String): Map<String, SameNameConflictChoice> =
        byProfile[profileId].orEmpty()

    fun clear() = byProfile.clear()
}

internal sealed class SyncHashComparison {
    data class Identical(val fullSha256: String) : SyncHashComparison()
    data class Different(
        val reason: String,
        val localHash: TwoTierSha256Result? = null,
        val remoteHash: TwoTierSha256Result? = null,
    ) : SyncHashComparison()
}

internal object FolderSyncHashHelpers {

    /**
     * Dropbox `content_hash` is a 4 MiB block-tree hash, NOT raw-file SHA-256.
     * Never accept Dropbox's `checksumSha256` as raw-file `fullSha256`.
     */
    fun validNativeRawSha256(serviceId: RemoteServiceId?, raw: String?): String? {
        if (serviceId == RemoteServiceId.DROPBOX) return null
        return TwoTierFileSha256Hasher.normalizeSha256HexOrNull(raw)
    }

    fun computeCollisionFreeNumberedPath(
        relativePath: String,
        occupiedPaths: Set<String>,
    ): String {
        val normOccupied = occupiedPaths.mapTo(HashSet(occupiedPaths.size * 2)) {
            it.replace('\\', '/').trim('/').lowercase(Locale.ROOT)
        }
        val clean = relativePath.replace('\\', '/').trim('/')
        val parent = clean.substringBeforeLast('/', "")
        val fileName = clean.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var index = 2
        while (true) {
            val candidateName = "$stem ($index)$ext"
            val candidateRel = if (parent.isEmpty()) candidateName else "$parent/$candidateName"
            if (candidateRel.lowercase(Locale.ROOT) !in normOccupied) {
                return candidateRel
            }
            index++
        }
    }

    fun providerTypeForSyncProvider(provider: SyncStorageProvider): ExplorerProviderType =
        when (provider.remoteServiceId) {
            RemoteServiceId.SMB -> ExplorerProviderType.SMB
            RemoteServiceId.SFTP -> ExplorerProviderType.SFTP
            RemoteServiceId.FTPS -> ExplorerProviderType.FTPS
            RemoteServiceId.WEBDAV -> ExplorerProviderType.WEBDAV
            RemoteServiceId.NEXTCLOUD -> ExplorerProviderType.NEXTCLOUD
            RemoteServiceId.GOOGLE_DRIVE -> ExplorerProviderType.GOOGLE_DRIVE
            RemoteServiceId.DROPBOX -> ExplorerProviderType.DROPBOX
            RemoteServiceId.ONEDRIVE -> ExplorerProviderType.ONEDRIVE
            RemoteServiceId.BOX -> ExplorerProviderType.BOX
            RemoteServiceId.S3 -> ExplorerProviderType.S3
            null -> ExplorerProviderType.LOCAL_DIRECT
            else -> ExplorerProviderType.WEBDAV
        }

    fun localFolderSpec(profile: SyncProfile, relativePath: String): MirroredThumbFolderSpec {
        val relParent = relativePath.replace('\\', '/').trim('/').substringBeforeLast('/', "")
        val base = ExplorerPathUtils.normalizePath(profile.localPath).trimEnd('/')
        val fullParent = if (relParent.isEmpty()) base else "$base/$relParent"
        val providerType = if (profile.localMountId.startsWith("cryptomator:", ignoreCase = true)) {
            ExplorerProviderType.CRYPTOMATOR
        } else {
            ExplorerProviderType.LOCAL_DIRECT
        }
        return MirroredThumbFolderSpec(
            mountId = profile.localMountId.ifBlank { "local_primary" },
            providerType = providerType,
            folderPath = ExplorerPathUtils.normalizePath(fullParent),
        )
    }

    fun remoteFolderSpec(
        profile: SyncProfile,
        provider: SyncStorageProvider,
        relativePath: String,
    ): MirroredThumbFolderSpec {
        val relParent = relativePath.replace('\\', '/').trim('/').substringBeforeLast('/', "")
        val remoteBase = ExplorerPathUtils.normalizePath(profile.normalizedRemotePath).trimEnd('/')
        val fullParent = when {
            relParent.isEmpty() -> remoteBase.ifEmpty { "/" }
            remoteBase.isEmpty() || remoteBase == "/" -> "/$relParent"
            else -> "$remoteBase/$relParent"
        }
        val pType = providerTypeForSyncProvider(provider)
        val serverLabel = if (pType.isLocal) "" else provider.providerId
        return MirroredThumbFolderSpec(
            mountId = profile.remoteProviderId.ifBlank { provider.providerId },
            providerType = pType,
            folderPath = ExplorerPathUtils.normalizePath(fullParent),
            serverLabelOrHost = serverLabel,
        )
    }
}

/**
 * Per-plan 2-tier SHA-256 evaluator shared by `FolderSyncPlanner`:
 * - Reuses co-located local & remote-mirrored `hashes.1337hash`, unchanged `sync_state_ledger`
 *   SHA-256 rows, and native cloud `SHA-256` metadata (excluding Dropbox `content_hash`).
 * - Upgrades local sample-only entries on local flash with 0 download bytes when a same-size
 *   cloud file exposes native `fullSha256`.
 * - Reads strictly `192 KiB` (`3 × 64 KiB`) on uncached files above the active threshold and
 *   upgrades to `fullSha256` only on `(sizeBytes, sampleSha256)` match.
 */
internal class FolderSyncHashEvaluator(
    private val profile: SyncProfile,
    private val localEndpoint: LocalSyncEndpoint,
    private val provider: SyncStorageProvider,
    private val hashStore: MirroredHashListStore?,
    private val threshold: ThumbHashFullReadThreshold,
    private val connectionState: TwoTierConnectionState?,
    private val ledgerByPath: Map<String, SyncStateLedgerEntity>,
    private val mtimeToleranceMs: Long,
) {
    private val localMemo = HashMap<String, TwoTierSha256Result>()
    private val remoteMemo = HashMap<String, TwoTierSha256Result>()
    private val isRemoteLocal = provider.remoteServiceId == null && provider is LocalStorageSyncProvider
    private val isRemoteTier1Lan =
        connectionState == TwoTierConnectionState.ACTIVE_TIER_1_LOCAL ||
            provider.remoteServiceId == RemoteServiceId.SMB

    suspend fun compareSamePath(
        local: LocalSyncFileEntry,
        remote: RemoteSyncFileEntry,
    ): SyncHashComparison {
        if (local.sizeBytes != remote.sizeBytes) {
            return SyncHashComparison.Different("Size differs")
        }
        if (local.sizeBytes == 0L) {
            return SyncHashComparison.Identical(TwoTierFileSha256Hasher.EMPTY_SHA256)
        }
        val nativeRemoteFull = FolderSyncHashHelpers.validNativeRawSha256(
            provider.remoteServiceId,
            remote.checksumSha256,
        )
        if (nativeRemoteFull != null) {
            // Zero-download upgrade: compare native cloud SHA-256 against local flash directly.
            val localFull = resolveLocal(local, requireFull = true)
            val localFullHex = localFull?.fullSha256
            if (localFullHex != null) {
                return if (localFullHex == nativeRemoteFull) {
                    persistRemoteEntry(remote, localFull)
                    SyncHashComparison.Identical(localFullHex)
                } else {
                    SyncHashComparison.Different(
                        reason = "Content hash mismatch",
                        localHash = localFull,
                        remoteHash = TwoTierSha256Result(
                            sampleSha256 = localFull.sampleSha256,
                            fullSha256 = nativeRemoteFull,
                            sizeBytes = remote.sizeBytes,
                        ),
                    )
                }
            }
        }
        val localSample = resolveLocal(local, requireFull = false)
            ?: return SyncHashComparison.Different("Unable to hash local file")
        val remoteSample = resolveRemote(remote, requireFull = false)
            ?: return SyncHashComparison.Different("Unable to hash remote file")
        if (localSample.sampleSha256 != remoteSample.sampleSha256) {
            return SyncHashComparison.Different(
                reason = "Sample SHA-256 mismatch (192 KiB)",
                localHash = localSample,
                remoteHash = remoteSample,
            )
        }
        val localFull = if (localSample.fullSha256 != null) localSample else resolveLocal(local, requireFull = true)
        val remoteFull = if (remoteSample.fullSha256 != null) remoteSample else resolveRemote(remote, requireFull = true)
        val lFull = localFull?.fullSha256
        val rFull = remoteFull?.fullSha256
        if (lFull == null || rFull == null) {
            return SyncHashComparison.Different("Unable to verify full SHA-256", localFull ?: localSample, remoteFull ?: remoteSample)
        }
        return if (lFull == rFull) {
            SyncHashComparison.Identical(lFull)
        } else {
            SyncHashComparison.Different("Full SHA-256 mismatch", localFull, remoteFull)
        }
    }

    suspend fun findDuplicateOnRemote(
        local: LocalSyncFileEntry,
        remoteBySize: Map<Long, List<RemoteSyncFileEntry>>,
    ): RemoteSyncFileEntry? {
        if (local.sizeBytes <= 0L) return null
        val candidates = remoteBySize[local.sizeBytes].orEmpty()
        if (candidates.isEmpty()) return null
        val localSample = resolveLocal(local, requireFull = false) ?: return null
        var localFull: TwoTierSha256Result? = localSample.takeIf { it.fullSha256 != null }
        for (cand in candidates) {
            val nativeFull = FolderSyncHashHelpers.validNativeRawSha256(provider.remoteServiceId, cand.checksumSha256)
            if (nativeFull != null) {
                if (localFull == null) localFull = resolveLocal(local, requireFull = true)
                if (localFull?.fullSha256 == nativeFull) {
                    persistRemoteEntry(cand, localFull)
                    return cand
                }
                continue
            }
            val candSample = resolveRemote(cand, requireFull = false) ?: continue
            if (candSample.sampleSha256 != localSample.sampleSha256) continue
            if (localFull == null) localFull = resolveLocal(local, requireFull = true) ?: return null
            val candFull = if (candSample.fullSha256 != null) candSample else resolveRemote(cand, requireFull = true) ?: continue
            if (localFull.fullSha256 != null && localFull.fullSha256 == candFull.fullSha256) {
                return cand
            }
        }
        return null
    }

    suspend fun findDuplicateOnLocal(
        remote: RemoteSyncFileEntry,
        localBySize: Map<Long, List<LocalSyncFileEntry>>,
    ): LocalSyncFileEntry? {
        if (remote.sizeBytes <= 0L) return null
        val candidates = localBySize[remote.sizeBytes].orEmpty()
        if (candidates.isEmpty()) return null
        val nativeRemoteFull = FolderSyncHashHelpers.validNativeRawSha256(provider.remoteServiceId, remote.checksumSha256)
        if (nativeRemoteFull != null) {
            for (cand in candidates) {
                val candFull = resolveLocal(cand, requireFull = true) ?: continue
                if (candFull.fullSha256 == nativeRemoteFull) {
                    persistRemoteEntry(remote, candFull)
                    return cand
                }
            }
            return null
        }
        val remoteSample = resolveRemote(remote, requireFull = false) ?: return null
        var remoteFull: TwoTierSha256Result? = remoteSample.takeIf { it.fullSha256 != null }
        for (cand in candidates) {
            val candSample = resolveLocal(cand, requireFull = false) ?: continue
            if (candSample.sampleSha256 != remoteSample.sampleSha256) continue
            if (remoteFull == null) remoteFull = resolveRemote(remote, requireFull = true) ?: return null
            val candFull = if (candSample.fullSha256 != null) candSample else resolveLocal(cand, requireFull = true) ?: continue
            if (remoteFull.fullSha256 != null && remoteFull.fullSha256 == candFull.fullSha256) {
                return cand
            }
        }
        return null
    }

    suspend fun hasMatchingNumberedSiblingOnRemote(
        relativePath: String,
        source: LocalSyncFileEntry,
        remoteByPath: Map<String, RemoteSyncFileEntry>,
    ): Boolean {
        if (source.sizeBytes <= 0L) return false
        val siblings = findNumberedSiblings(relativePath, remoteByPath.keys)
            .mapNotNull { remoteByPath[it] }
            .filter { it.sizeBytes == source.sizeBytes }
        if (siblings.isEmpty()) return false
        return findDuplicateOnRemote(source, mapOf(source.sizeBytes to siblings)) != null
    }

    suspend fun hasMatchingNumberedSiblingOnLocal(
        relativePath: String,
        source: RemoteSyncFileEntry,
        localByPath: Map<String, LocalSyncFileEntry>,
    ): Boolean {
        if (source.sizeBytes <= 0L) return false
        val siblings = findNumberedSiblings(relativePath, localByPath.keys)
            .mapNotNull { localByPath[it] }
            .filter { it.sizeBytes == source.sizeBytes }
        if (siblings.isEmpty()) return false
        return findDuplicateOnLocal(source, mapOf(source.sizeBytes to siblings)) != null
    }

    suspend fun resolveLocal(entry: LocalSyncFileEntry, requireFull: Boolean): TwoTierSha256Result? {
        if (entry.sizeBytes == 0L) {
            return TwoTierSha256Result(
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                0L,
            )
        }
        localMemo[entry.relativePath]?.let { memo ->
            if (!requireFull || memo.fullSha256 != null) return memo
        }
        val spec = FolderSyncHashHelpers.localFolderSpec(profile, entry.relativePath)
        val cached = hashStore?.lookupFreshEntry(spec, entry.fileName, entry.sizeBytes, entry.lastModifiedMs)
        if (cached != null && (!requireFull || cached.fullSha256 != null)) {
            val res = TwoTierSha256Result(cached.sampleSha256, cached.fullSha256, entry.sizeBytes)
            localMemo[entry.relativePath] = res
            return res
        }
        val computed = runCatching {
            if (requireFull) {
                TwoTierFileSha256Hasher.computeFullFromStream(
                    sizeBytes = entry.sizeBytes,
                    openStream = { localEndpoint.openInputStream(entry.relativePath) },
                )
            } else {
                TwoTierFileSha256Hasher.computeForThreshold(
                    sizeBytes = entry.sizeBytes,
                    threshold = threshold,
                    isLocal = true,
                    isTier1LanRemote = false,
                    openFullStream = { localEndpoint.openInputStream(entry.relativePath) },
                    readWindow = { off, len -> localEndpoint.readWindowBytes(entry.relativePath, off, len) },
                )
            }
        }.getOrNull() ?: return null
        localMemo[entry.relativePath] = computed
        hashStore?.upsertEntry(
            spec,
            HashListEntry(
                fileName = entry.fileName,
                sampleSha256 = computed.sampleSha256,
                fullSha256 = computed.fullSha256,
                sizeBytes = entry.sizeBytes,
                modifiedMs = entry.lastModifiedMs.coerceAtLeast(0L),
            ),
        )
        return computed
    }

    suspend fun resolveRemote(entry: RemoteSyncFileEntry, requireFull: Boolean): TwoTierSha256Result? {
        if (entry.sizeBytes == 0L) {
            return TwoTierSha256Result(
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                TwoTierFileSha256Hasher.EMPTY_SHA256,
                0L,
            )
        }
        remoteMemo[entry.relativePath]?.let { memo ->
            if (!requireFull || memo.fullSha256 != null) return memo
        }
        val spec = FolderSyncHashHelpers.remoteFolderSpec(profile, provider, entry.relativePath)
        val cached = hashStore?.lookupFreshEntry(spec, entry.fileName, entry.sizeBytes, entry.lastModifiedMs)
        if (cached != null && (!requireFull || cached.fullSha256 != null)) {
            val res = TwoTierSha256Result(cached.sampleSha256, cached.fullSha256, entry.sizeBytes)
            remoteMemo[entry.relativePath] = res
            return res
        }
        val ledgerRow = ledgerByPath[entry.relativePath]
        val ledgerSha256 = TwoTierFileSha256Hasher.normalizeSha256HexOrNull(ledgerRow?.contentHash)
        if (ledgerRow != null && ledgerSha256 != null &&
            ledgerRow.remoteSize == entry.sizeBytes &&
            (entry.lastModifiedMs <= 0L || ledgerRow.remoteMtime <= 0L ||
                abs(ledgerRow.remoteMtime - entry.lastModifiedMs) <= mtimeToleranceMs) &&
            entry.sizeBytes <= TwoTierFileSha256Hasher.SAMPLE_THRESHOLD_BYTES
        ) {
            val res = TwoTierSha256Result(ledgerSha256, ledgerSha256, entry.sizeBytes)
            remoteMemo[entry.relativePath] = res
            return res
        }
        val computed = runCatching {
            if (requireFull) {
                computeRemoteFull(entry)
            } else {
                TwoTierFileSha256Hasher.computeForThreshold(
                    sizeBytes = entry.sizeBytes,
                    threshold = threshold,
                    isLocal = isRemoteLocal,
                    isTier1LanRemote = isRemoteTier1Lan,
                    openFullStream = { error("Use computeRemoteFull") },
                    readWindow = { off, len -> provider.readWindowBytes(entry.remoteTargetKey, off, len) },
                ).let { result -> result }
            }
        }.getOrElse {
            if (!requireFull && entry.sizeBytes <= threshold.maxFullReadBytes(isRemoteLocal, isRemoteTier1Lan)) {
                runCatching { computeRemoteFull(entry) }.getOrNull()
            } else null
        } ?: return null
        remoteMemo[entry.relativePath] = computed
        persistRemoteEntry(entry, computed)
        return computed
    }

    private suspend fun computeRemoteFull(entry: RemoteSyncFileEntry): TwoTierSha256Result {
        val hasher = StreamingTwoTierHasher(entry.sizeBytes)
        val sink = object : OutputStream() {
            override fun write(b: Int) = hasher.updateSingleByte(b)
            override fun write(b: ByteArray, off: Int, len: Int) = hasher.update(b, off, len)
        }
        provider.downloadStream(entry.remoteTargetKey, sink, offsetBytes = 0L)
        return hasher.finish()
    }

    private suspend fun persistRemoteEntry(entry: RemoteSyncFileEntry, res: TwoTierSha256Result) {
        val spec = FolderSyncHashHelpers.remoteFolderSpec(profile, provider, entry.relativePath)
        hashStore?.upsertEntry(
            spec,
            HashListEntry(
                fileName = entry.fileName,
                sampleSha256 = res.sampleSha256,
                fullSha256 = res.fullSha256,
                sizeBytes = entry.sizeBytes,
                modifiedMs = entry.lastModifiedMs.coerceAtLeast(0L),
            ),
        )
    }

    private fun findNumberedSiblings(relativePath: String, allPaths: Set<String>): List<String> {
        val clean = relativePath.replace('\\', '/').trim('/')
        val parent = clean.substringBeforeLast('/', "")
        val fileName = clean.substringAfterLast('/')
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        val regex = Regex("^" + Regex.escape(stem) + " \\(\\d+\\)" + Regex.escape(ext) + "$", RegexOption.IGNORE_CASE)
        return allPaths.filter { candidate ->
            val cClean = candidate.replace('\\', '/').trim('/')
            val cParent = cClean.substringBeforeLast('/', "")
            val cName = cClean.substringAfterLast('/')
            cParent == parent && regex.matches(cName)
        }
    }
}

internal enum class SameNameHashOutcome {
    UNCHANGED,
    ACTION_SCHEDULED,
    FALLBACK_TO_CONFLICT_POLICY,
}

internal fun isSyncLocalChanged(
    local: LocalSyncFileEntry,
    ledger: SyncStateLedgerEntity,
    mtimeToleranceMs: Long,
): Boolean {
    if (local.sizeBytes != ledger.localSize) return true
    return abs(local.lastModifiedMs - ledger.localMtime) > mtimeToleranceMs
}

internal fun isSyncRemoteChanged(
    remote: RemoteSyncFileEntry,
    ledger: SyncStateLedgerEntity,
    mtimeToleranceMs: Long,
): Boolean {
    if (remote.sizeBytes != ledger.remoteSize) return true
    val remoteToken = remote.toRevisionToken()
    if (remoteToken.startsWith("rev:") && ledger.remoteIdOrEtag.startsWith("rev:")) {
        return remoteToken != ledger.remoteIdOrEtag
    }
    if (remote.lastModifiedMs > 0L && ledger.remoteMtime > 0L) {
        return abs(remote.lastModifiedMs - ledger.remoteMtime) > mtimeToleranceMs
    }
    return remoteToken.isNotBlank() &&
        ledger.remoteIdOrEtag.isNotBlank() &&
        remoteToken != ledger.remoteIdOrEtag
}

internal suspend fun handleSameNameWithHashes(
    profile: SyncProfile,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    ledger: SyncStateLedgerEntity?,
    evaluator: FolderSyncHashEvaluator,
    mtimeToleranceMs: Long,
    isInteractiveManualRun: Boolean,
    conflictResolutions: Map<String, SameNameConflictChoice>,
    occupiedPaths: MutableSet<String>,
    filteredLocal: Map<String, LocalSyncFileEntry>,
    filteredRemote: Map<String, RemoteSyncFileEntry>,
    willUpload: MutableList<PlannedSyncItem>,
    willDownload: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    ledgerSeedItems: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>,
    promptCandidates: MutableList<SyncHashConflictCandidate>,
): SameNameHashOutcome {
    val relPath = local.relativePath
    val cmp = evaluator.compareSamePath(local, remote)
    if (cmp is SyncHashComparison.Identical) {
        val needSeed = ledger == null ||
            ledger.contentHash != cmp.fullSha256 ||
            abs(local.lastModifiedMs - ledger.localMtime) > mtimeToleranceMs ||
            (remote.lastModifiedMs > 0L && abs(remote.lastModifiedMs - ledger.remoteMtime) > mtimeToleranceMs)
        if (needSeed) {
            ledgerSeedItems += seedItem(local, remote).copy(contentSha256 = cmp.fullSha256)
        }
        return SameNameHashOutcome.UNCHANGED
    }

    val lc = ledger != null && isSyncLocalChanged(local, ledger, mtimeToleranceMs)
    val rc = ledger != null && isSyncRemoteChanged(remote, ledger, mtimeToleranceMs)

    // Loop prevention: if neither side changed since a previous RENAME_KEEP_BOTH / ledger snapshot, skip!
    if (ledger != null && !lc && !rc) {
        return SameNameHashOutcome.UNCHANGED
    }

    val explicitChoice = conflictResolutions[relPath]
    val diff = cmp as SyncHashComparison.Different

    // Propagate single-side ledger edits cleanly regardless of sameNameDifferentHashPolicy.
    if (explicitChoice == null && ledger != null) {
        when (profile.syncMode) {
            FolderSyncMode.TWO_WAY -> {
                if (lc && !rc) {
                    willUpload += uploadItem(local, remote.remoteTargetKey, "Edited locally")
                        .copy(replacesExistingDestination = true)
                    return SameNameHashOutcome.ACTION_SCHEDULED
                }
                if (!lc && rc) {
                    willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Edited remotely")
                        .copy(replacesExistingDestination = true)
                    return SameNameHashOutcome.ACTION_SCHEDULED
                }
            }
            FolderSyncMode.UPLOAD_ONLY -> {
                if (!lc) return SameNameHashOutcome.UNCHANGED
                if (lc && !rc) {
                    willUpload += uploadItem(local, remote.remoteTargetKey, "Local file updated")
                        .copy(replacesExistingDestination = true)
                    return SameNameHashOutcome.ACTION_SCHEDULED
                }
            }
            FolderSyncMode.DOWNLOAD_ONLY -> {
                if (!rc) return SameNameHashOutcome.UNCHANGED
                if (!lc && rc) {
                    willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Remote file updated")
                        .copy(replacesExistingDestination = true)
                    return SameNameHashOutcome.ACTION_SCHEDULED
                }
            }
            else -> Unit
        }
    }

    // Honor explicit non-KEEP_BOTH SyncConflictPolicy under default ASK_ON_MANUAL_RENAME_BACKGROUND.
    if (explicitChoice == null &&
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND &&
        profile.conflictPolicy != SyncConflictPolicy.KEEP_BOTH
    ) {
        return SameNameHashOutcome.FALLBACK_TO_CONFLICT_POLICY
    }

    val proposedRename = FolderSyncHashHelpers.computeCollisionFreeNumberedPath(relPath, occupiedPaths)
    val effectiveChoice: SameNameConflictChoice? = when {
        explicitChoice != null -> explicitChoice
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.REPLACE -> SameNameConflictChoice.REPLACE
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.RENAME_KEEP_BOTH -> SameNameConflictChoice.RENAME_KEEP_BOTH
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.ASK_ON_MANUAL_RENAME_BACKGROUND -> {
            if (isInteractiveManualRun) null else SameNameConflictChoice.RENAME_KEEP_BOTH
        }
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.ASK_ON_MANUAL_HOLD_AND_NOTIFY -> {
            if (isInteractiveManualRun) null else SameNameConflictChoice.SKIP
        }
        profile.sameNameDifferentHashPolicy == SameNameDifferentHashPolicy.KEEP_NEWER_TIMESTAMP -> {
            val localNewerOrTie = local.lastModifiedMs >= remote.lastModifiedMs
            when (profile.syncMode) {
                FolderSyncMode.UPLOAD_ONLY, FolderSyncMode.UPLOAD_MIRROR, FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL ->
                    if (localNewerOrTie) SameNameConflictChoice.REPLACE else SameNameConflictChoice.SKIP
                FolderSyncMode.DOWNLOAD_ONLY, FolderSyncMode.DOWNLOAD_MIRROR, FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE ->
                    if (!localNewerOrTie) SameNameConflictChoice.REPLACE else SameNameConflictChoice.SKIP
                FolderSyncMode.TWO_WAY -> SameNameConflictChoice.REPLACE
            }
        }
        else -> null
    }

    if (effectiveChoice == null) {
        promptCandidates += SyncHashConflictCandidate(
            relativePath = relPath,
            localSizeBytes = local.sizeBytes,
            localModifiedMs = local.lastModifiedMs,
            localHashPreview = (diff.localHash?.fullSha256 ?: diff.localHash?.sampleSha256)?.take(12),
            remoteSizeBytes = remote.sizeBytes,
            remoteModifiedMs = remote.lastModifiedMs,
            remoteHashPreview = (diff.remoteHash?.fullSha256 ?: diff.remoteHash?.sampleSha256)?.take(12),
            proposedRenameRelativePath = proposedRename,
        )
        conflicts += PlannedSyncConflict(
            relativePath = relPath,
            conflictKind = SyncConflictKind.PRE_EXISTING_DIVERGENT,
            policyApplied = profile.conflictPolicy,
            resolutionLabel = "Awaiting choice (Rename / Replace)",
            localSize = local.sizeBytes,
            localMtime = local.lastModifiedMs,
            remoteSize = remote.sizeBytes,
            remoteMtime = remote.lastModifiedMs,
            isSkippedAndFlagged = true,
        )
        return SameNameHashOutcome.ACTION_SCHEDULED
    }

    when (effectiveChoice) {
        SameNameConflictChoice.SKIP -> {
            conflicts += PlannedSyncConflict(
                relativePath = relPath,
                conflictKind = SyncConflictKind.PRE_EXISTING_DIVERGENT,
                policyApplied = SyncConflictPolicy.SKIP_AND_FLAG,
                resolutionLabel = "Skipped (different hash)",
                localSize = local.sizeBytes,
                localMtime = local.lastModifiedMs,
                remoteSize = remote.sizeBytes,
                remoteMtime = remote.lastModifiedMs,
                isSkippedAndFlagged = true,
            )
        }
        SameNameConflictChoice.REPLACE -> {
            val uploadWins = when (profile.syncMode) {
                FolderSyncMode.UPLOAD_ONLY, FolderSyncMode.UPLOAD_MIRROR, FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL -> true
                FolderSyncMode.DOWNLOAD_ONLY, FolderSyncMode.DOWNLOAD_MIRROR, FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE -> false
                FolderSyncMode.TWO_WAY -> local.lastModifiedMs >= remote.lastModifiedMs
            }
            if (uploadWins) {
                val action = if (profile.syncMode == FolderSyncMode.UPLOAD_THEN_DELETE_LOCAL) {
                    SyncActionType.UPLOAD_AND_DELETE_LOCAL
                } else SyncActionType.UPLOAD
                willUpload += uploadItem(local, remote.remoteTargetKey, "Replace existing remote copy (different hash)")
                    .copy(
                        action = action,
                        deleteSide = if (action == SyncActionType.UPLOAD_AND_DELETE_LOCAL) SyncDeleteSide.LOCAL else null,
                        willUseRecycleBin = profile.useRecycleBinForLocalDeletes,
                        replacesExistingDestination = true,
                    )
            } else {
                val action = if (profile.syncMode == FolderSyncMode.DOWNLOAD_THEN_DELETE_REMOTE) {
                    SyncActionType.DOWNLOAD_AND_DELETE_REMOTE
                } else SyncActionType.DOWNLOAD
                willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Replace existing local copy (different hash)")
                    .copy(
                        action = action,
                        deleteSide = if (action == SyncActionType.DOWNLOAD_AND_DELETE_REMOTE) SyncDeleteSide.REMOTE else null,
                        replacesExistingDestination = true,
                    )
            }
        }
        SameNameConflictChoice.RENAME_KEEP_BOTH -> {
            val checkRemoteSibling = profile.syncMode.canUpload && !profile.syncMode.canDownload
            val siblingExists = if (checkRemoteSibling) {
                evaluator.hasMatchingNumberedSiblingOnRemote(relPath, local, filteredRemote)
            } else if (!profile.syncMode.canUpload && profile.syncMode.canDownload) {
                evaluator.hasMatchingNumberedSiblingOnLocal(relPath, remote, filteredLocal)
            } else {
                evaluator.hasMatchingNumberedSiblingOnRemote(relPath, local, filteredRemote) &&
                    evaluator.hasMatchingNumberedSiblingOnLocal(relPath, remote, filteredLocal)
            }
            if (siblingExists) {
                ledgerSeedItems += seedItem(local, remote).copy(contentSha256 = diff.remoteHash?.fullSha256)
                return SameNameHashOutcome.UNCHANGED
            }
            occupiedPaths += proposedRename
            val winnerSide = if (local.lastModifiedMs >= remote.lastModifiedMs) SyncDeleteSide.LOCAL else SyncDeleteSide.REMOTE
            keepBothActions += PlannedSyncItem(
                relativePath = relPath,
                parentFolder = parentFolderOf(relPath),
                fileName = local.fileName,
                action = SyncActionType.KEEP_BOTH_CONFLICT,
                bytesToTransfer = if (winnerSide == SyncDeleteSide.LOCAL) local.sizeBytes else remote.sizeBytes,
                localSize = local.sizeBytes,
                localMtime = local.lastModifiedMs,
                remoteSize = remote.sizeBytes,
                remoteMtime = remote.lastModifiedMs,
                remoteTargetKey = remote.remoteTargetKey,
                remoteEtagOrId = remote.toRevisionToken(),
                remoteSha1 = remote.sha1Hex,
                keepBothSuffixedPath = proposedRename,
                keepBothWinnerSide = winnerSide,
                reason = "Rename (Keep Both) -> ${proposedRename.substringAfterLast('/')}",
            )
        }
    }
    return SameNameHashOutcome.ACTION_SCHEDULED
}
