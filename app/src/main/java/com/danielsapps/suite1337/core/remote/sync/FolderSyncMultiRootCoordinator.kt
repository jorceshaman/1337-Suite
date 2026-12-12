package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.util.Locale

/**
 * Coordinates multi-root sync jobs across both [MultiFolderLayoutMode.SUBFOLDER_PER_SOURCE]
 * (each root scoped to `<Dest>/<ResolvedSubfolderName>` with isolated ledger prefixes) and
 * [MultiFolderLayoutMode.MERGE_INTO_DESTINATION_ROOT] (union virtual endpoint preventing
 * sibling-root deletions across all 7 sync modes).
 */
internal class FolderSyncMultiRootCoordinator(
    private val localEndpointFactory: (SyncProfile) -> LocalSyncEndpoint
) {
    data class RootSlice(
        val rootProfile: SyncProfile,
        val displayPrefix: String,
        val ledgerPrefix: String,
        val excludedPrefixes: Set<String>
    )

    fun expandSubfolderSlices(profile: SyncProfile): List<RootSlice> {
        val roots = profile.effectiveSourceRoots
        if (roots.size <= 1) {
            val singleRoot = roots.firstOrNull() ?: profile.localPath
            return listOf(
                RootSlice(
                    rootProfile = profile.copy(localPath = singleRoot, sourceFolderUris = listOf(singleRoot)),
                    displayPrefix = "",
                    ledgerPrefix = "",
                    excludedPrefixes = SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
                        rootPath = singleRoot,
                        excludedSubfolders = profile.excludedSubfolders
                    )
                )
            )
        }
        val names = SyncFolderSelectionAlgebra.resolveMultiRootSubfolderNames(roots)
        val baseRemote = profile.normalizedRemotePath
        return roots.mapIndexed { idx, root ->
            val subName = names[idx]
            val scopedRemote = ExplorerPathUtils.joinPath(baseRemote, subName)
            RootSlice(
                rootProfile = profile.copy(
                    localPath = root,
                    sourceFolderUris = listOf(root),
                    remotePath = scopedRemote
                ),
                displayPrefix = "$subName/",
                ledgerPrefix = "$subName/",
                excludedPrefixes = SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
                    rootPath = root,
                    excludedSubfolders = profile.excludedSubfolders
                )
            )
        }
    }

    fun buildMergedEndpoint(profile: SyncProfile): LocalSyncEndpoint {
        val roots = profile.effectiveSourceRoots
        val delegates = roots.map { root ->
            val ep = localEndpointFactory(profile.copy(localPath = root, sourceFolderUris = listOf(root)))
            val excluded = SyncFolderSelectionAlgebra.excludedRelativePrefixesForRoot(
                rootPath = root,
                excludedSubfolders = profile.excludedSubfolders
            )
            MergedRootDelegate(root, ep, excluded)
        }
        return MergedMultiRootLocalSyncEndpoint(delegates)
    }

    fun aggregatePlans(
        originalProfile: SyncProfile,
        slicePlans: List<Pair<RootSlice, FolderSyncPlan>>
    ): FolderSyncPlan {
        val first = slicePlans.first().second
        val willUpload = ArrayList<PlannedSyncItem>()
        val willDownload = ArrayList<PlannedSyncItem>()
        val willDelete = ArrayList<PlannedSyncItem>()
        val keepBoth = ArrayList<PlannedSyncItem>()
        val conflicts = ArrayList<PlannedSyncConflict>()
        val seedItems = ArrayList<PlannedSyncItem>()
        val prunePaths = ArrayList<String>()
        val treeFolders = ArrayList<SyncDiffTreeFolder>()
        val warnings = ArrayList<String>()
        var localCount = 0
        var remoteCount = 0
        var unchanged = 0
        var filteredOut = 0
        var protectedSkipped = 0
        var dupHashIgnored = 0
        val hashConflicts = ArrayList<SyncHashConflictCandidate>()
        var blockReason: String? = null
        var blockStatus: FolderSyncRunStatus? = null
        var alert: CircuitBreakerAlert? = null

        for ((slice, plan) in slicePlans) {
            val pfx = slice.displayPrefix
            willUpload += plan.willUpload.map { it.prefixPath(pfx) }
            willDownload += plan.willDownload.map { it.prefixPath(pfx) }
            willDelete += plan.willDelete.map { it.prefixPath(pfx) }
            keepBoth += plan.keepBothActions.map { it.prefixPath(pfx) }
            conflicts += plan.conflicts.map { it.copy(relativePath = "$pfx${it.relativePath}") }
            seedItems += plan.ledgerSeedItems.map { it.prefixPath(pfx) }
            prunePaths += plan.staleLedgerPathsToPrune.map { "$pfx$it" }
            treeFolders += plan.treeFolders
            warnings += plan.warnings
            localCount += plan.scannedLocalCount
            remoteCount += plan.scannedRemoteCount
            unchanged += plan.unchangedCount
            filteredOut += plan.filteredOutCount
            protectedSkipped += plan.protectedSkippedCount
            dupHashIgnored += plan.duplicateHashIgnoredCount
            hashConflicts += plan.hashConflictsRequiringPrompt.map { c ->
                c.copy(
                    relativePath = "$pfx${c.relativePath}",
                    proposedRenameRelativePath = "$pfx${c.proposedRenameRelativePath}"
                )
            }
            if (blockReason == null && plan.preFlightBlockReason != null) {
                blockReason = plan.preFlightBlockReason
                blockStatus = plan.preFlightStatus
            }
            if (alert == null && plan.circuitBreakerAlert != null) {
                alert = plan.circuitBreakerAlert
            }
        }

        return FolderSyncPlan(
            profile = originalProfile,
            generatedAtMs = first.generatedAtMs,
            activeTierLabel = first.activeTierLabel,
            connectionState = first.connectionState,
            willUpload = willUpload,
            willDownload = willDownload,
            willDelete = willDelete,
            conflicts = conflicts,
            keepBothActions = keepBoth,
            ledgerSeedItems = seedItems,
            staleLedgerPathsToPrune = prunePaths,
            treeFolders = treeFolders,
            scannedLocalCount = localCount,
            scannedRemoteCount = remoteCount,
            unchangedCount = unchanged,
            filteredOutCount = filteredOut,
            protectedSkippedCount = protectedSkipped,
            circuitBreakerAlert = alert,
            preFlightBlockReason = blockReason,
            preFlightStatus = blockStatus,
            warnings = warnings,
            duplicateHashIgnoredCount = dupHashIgnored,
            hashConflictsRequiringPrompt = hashConflicts
        )
    }

    private fun PlannedSyncItem.prefixPath(prefix: String): PlannedSyncItem {
        if (prefix.isEmpty()) return this
        val newRel = "$prefix$relativePath"
        return copy(relativePath = newRel, parentFolder = parentFolderOf(newRel))
    }

    private data class MergedRootDelegate(
        val rootPath: String,
        val endpoint: LocalSyncEndpoint,
        val excludedPrefixes: Set<String>
    )

    private class MergedMultiRootLocalSyncEndpoint(
        private val delegates: List<MergedRootDelegate>
    ) : LocalSyncEndpoint {
        override val rootDisplayPath: String
            get() = delegates.joinToString(", ") { it.rootPath }

        override val isReadOnly: Boolean
            get() = delegates.any { it.endpoint.isReadOnly }

        private val ownerByRelPath = LinkedHashMap<String, LocalSyncEndpoint>()

        override suspend fun checkRootAccessible(): LocalRootStatus {
            for (d in delegates) {
                val status = d.endpoint.checkRootAccessible()
                if (status is LocalRootStatus.UnmountedOrMissing) return status
            }
            return LocalRootStatus.Ready
        }

        override suspend fun scanFiles(excludedRelativePrefixes: Set<String>): LocalScanSnapshot {
            val merged = LinkedHashMap<String, LocalSyncFileEntry>()
            val nomediaDirs = LinkedHashSet<String>()
            val warnings = ArrayList<String>()
            synchronized(ownerByRelPath) { ownerByRelPath.clear() }
            for (d in delegates) {
                currentCoroutineContext().ensureActive()
                val combinedExcluded = d.excludedPrefixes + excludedRelativePrefixes
                val snap = d.endpoint.scanFiles(combinedExcluded)
                nomediaDirs += snap.nomediaRelativeDirs
                warnings += snap.skippedWarnings
                for (entry in snap.files) {
                    if (entry.relativePath in merged) {
                        warnings += "Merged layout skipped duplicate path from ${d.rootPath}: ${entry.relativePath}"
                    } else {
                        merged[entry.relativePath] = entry
                        synchronized(ownerByRelPath) { ownerByRelPath[entry.relativePath] = d.endpoint }
                    }
                }
            }
            return LocalScanSnapshot(
                files = merged.values.sortedBy { it.relativePath.lowercase(Locale.US) },
                nomediaRelativeDirs = nomediaDirs,
                skippedWarnings = warnings
            )
        }

        private fun endpointFor(relativePath: String): LocalSyncEndpoint =
            synchronized(ownerByRelPath) { ownerByRelPath[relativePath] } ?: delegates.first().endpoint

        override suspend fun statFile(relativePath: String): LocalSyncFileEntry? =
            endpointFor(relativePath).statFile(relativePath)

        override suspend fun openInputStream(relativePath: String): InputStream =
            endpointFor(relativePath).openInputStream(relativePath)

        override suspend fun writeAtomicFromTempFile(
            relativePath: String,
            tempFile: File,
            mimeType: String,
            lastModifiedMs: Long
        ): LocalSyncFileEntry =
            endpointFor(relativePath).writeAtomicFromTempFile(relativePath, tempFile, mimeType, lastModifiedMs)

        override suspend fun renameLocalFile(relativePath: String, newRelativePath: String): LocalSyncFileEntry =
            endpointFor(relativePath).renameLocalFile(relativePath, newRelativePath)

        override suspend fun deleteLocalFile(entry: LocalSyncFileEntry, routeToRecycleBin: Boolean): LocalDeleteOutcome =
            endpointFor(entry.relativePath).deleteLocalFile(entry, routeToRecycleBin)
    }
}
