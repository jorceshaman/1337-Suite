package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.core.ai.privacy.CloudAiPrivacyGuard
import com.danielsapps.suite1337.core.ai.privacy.CloudPrivacyDecision
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.media.MediaFormatRegistry
import com.danielsapps.suite1337.core.remote.auth.RemoteServiceId
import com.danielsapps.suite1337.core.remote.network.TwoTierConnectionState
import com.danielsapps.suite1337.core.settings.AppSettings
import java.util.Locale

sealed interface SyncItemEligibility {
    data object Allowed : SyncItemEligibility
    data class FilteredOut(val reason: String) : SyncItemEligibility
    data class ProtectedBlocked(val reason: String) : SyncItemEligibility
}

/**
 * Pure-Kotlin path filter evaluator supporting glob patterns (`*`, `**`, `?`, `{a,b}`),
 * optional include/exclude regular expressions, min/max byte size bounds, internal staging
 * artifact exclusion, hidden dotfiles, and `.nomedia` folder preservation.
 */
class SyncPathFilterEngine(
    profile: SyncProfile,
    private val isThumbnailsTree: Boolean = isThumbnailsFolderTree(profile.localPath)
) {
    private val includeGlobRegexes: List<Pair<Boolean, Regex>> = profile.includeGlobs
        .mapNotNull { glob -> compileGlobOrNull(glob) }
    private val excludeGlobRegexes: List<Pair<Boolean, Regex>> = profile.excludeGlobs
        .mapNotNull { glob -> compileGlobOrNull(glob) }

    private val includeRegexCompiled: Regex? = compileUserRegexOrNull(profile.includeRegex)
    private val excludeRegexCompiled: Regex? = compileUserRegexOrNull(profile.excludeRegex)

    private val minSizeBytes = profile.minSizeBytes.coerceAtLeast(0L)
    private val maxSizeBytes = profile.maxSizeBytes.coerceAtLeast(0L)
    private val hiddenDotfileRule = profile.hiddenDotfileRule
    private val nomediaRule = profile.nomediaRule
    private val allowExplicitTrashRoot = ExplorerPathUtils.normalizePath(profile.localPath)
        .split('/').any { it.equals(".1337trash", ignoreCase = true) }

    fun evaluate(
        relativePath: String,
        sizeBytes: Long,
        isHiddenDotfile: Boolean,
        insideNomediaFolder: Boolean,
        connectionState: TwoTierConnectionState?,
        targetServiceId: RemoteServiceId? = null
    ): SyncItemEligibility {
        val cleanRel = relativePath.trim().replace('\\', '/').trim('/')
        val fileName = cleanRel.substringAfterLast('/')

        if (isInternalSyncArtifact(fileName, cleanRel, allowExplicitTrashRoot)) {
            return SyncItemEligibility.FilteredOut("Internal temporary/cache file")
        }

        val isThumbStoreFile = isThumbnailsTree && isThumbnailsStoreEntry(fileName)
        val isNomediaSentinel = fileName.equals(".nomedia", ignoreCase = true)

        // Immich accepts image/video assets only; all other filesystem/cloud targets accept every readable file.
        if (targetServiceId == RemoteServiceId.IMMICH) {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
            val isMedia = ext.isNotEmpty() && (
                ext in MediaFormatRegistry.IMAGE_EXTENSIONS || ext in MediaFormatRegistry.VIDEO_EXTENSIONS
            )
            if (!isMedia) {
                return SyncItemEligibility.FilteredOut("Immich supports image and video files only")
            }
        }

        if (!isThumbnailsTree && !isThumbStoreFile) {
            if (isNomediaSentinel) {
                if (nomediaRule == NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS) {
                    return SyncItemEligibility.FilteredOut(".nomedia sentinel excluded by profile rule")
                }
            } else {
                if (insideNomediaFolder) {
                    when (nomediaRule) {
                        NomediaSyncRule.EXCLUDE_NOMEDIA_FOLDERS -> {
                            return SyncItemEligibility.FilteredOut("Inside .nomedia folder")
                        }
                        NomediaSyncRule.SYNC_NOMEDIA_TIER1_ONLY -> {
                            if (connectionState != TwoTierConnectionState.ACTIVE_TIER_1_LOCAL) {
                                return SyncItemEligibility.ProtectedBlocked(
                                    ".nomedia folder restricted to Tier 1 Local LAN"
                                )
                            }
                        }
                        NomediaSyncRule.INCLUDE_NOMEDIA_IF_PERMITTED -> Unit
                    }
                }
                if (isHiddenDotfile && hiddenDotfileRule == HiddenDotfileSyncRule.EXCLUDE_DOTFILES) {
                    return SyncItemEligibility.FilteredOut("Hidden dotfile excluded")
                }
            }
        }

        if (minSizeBytes > 0L && sizeBytes < minSizeBytes) {
            return SyncItemEligibility.FilteredOut("Below minimum size ($minSizeBytes bytes)")
        }
        if (maxSizeBytes > 0L && sizeBytes > maxSizeBytes) {
            return SyncItemEligibility.FilteredOut("Exceeds maximum size ($maxSizeBytes bytes)")
        }

        if (excludeGlobRegexes.any { (matchesFullPath, rx) ->
                val target = if (matchesFullPath) cleanRel else fileName
                rx.matches(target)
            }
        ) {
            return SyncItemEligibility.FilteredOut("Matched exclude glob")
        }

        if (excludeRegexCompiled != null && excludeRegexCompiled.containsMatchIn(cleanRel)) {
            return SyncItemEligibility.FilteredOut("Matched exclude regex")
        }

        if (includeGlobRegexes.isNotEmpty() &&
            includeGlobRegexes.none { (matchesFullPath, rx) ->
                val target = if (matchesFullPath) cleanRel else fileName
                rx.matches(target)
            }
        ) {
            return SyncItemEligibility.FilteredOut("Did not match include glob")
        }

        if (includeRegexCompiled != null && !includeRegexCompiled.containsMatchIn(cleanRel)) {
            return SyncItemEligibility.FilteredOut("Did not match include regex")
        }

        return SyncItemEligibility.Allowed
    }

    companion object {
        private val TRANSIENT_PREFIXES = listOf(
            ".sync_tmp_",
            ".sync_dl_tmp_",
            ".copy_",
            ".ren_dir_"
        )

        private val TRANSIENT_SUFFIXES = listOf(
            ".1337part",
            ".part",
            ".tmp",
            ".1337db.tmp",
            ".1337thumbs.pack.tmp"
        )

        fun isThumbnailsFolderTree(
            rootPath: String?,
            configuredThumbRoot: String? = null
        ): Boolean {
            val clean = rootPath?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val norm = ExplorerPathUtils.normalizePath(clean).lowercase(Locale.US)
            val defaultThumb = ExplorerPathUtils.normalizePath(
                AppSettings.DEFAULT_THUMBNAILS_ROOT_FOLDER_PATH
            ).lowercase(Locale.US)
            if (ExplorerPathUtils.isSameOrDescendantPath(defaultThumb, norm)) return true
            if (norm.contains("/1337 suite/thumbnails")) return true
            val cfg = configuredThumbRoot?.trim()?.takeIf { it.isNotEmpty() }?.let {
                ExplorerPathUtils.normalizePath(it).lowercase(Locale.US)
            }
            if (cfg != null && ExplorerPathUtils.isSameOrDescendantPath(cfg, norm)) return true
            return false
        }

        fun isThumbnailsStoreEntry(fileName: String): Boolean {
            val lower = fileName.lowercase(Locale.US)
            return lower == "thumbs.1337db" ||
                lower == "hashes.1337hash" ||
                lower == ".nomedia" ||
                lower == ".mirrored_sources.idx"
        }

        fun isTransientFileName(fileName: String): Boolean {
            val lowerName = fileName.lowercase(Locale.US)
            if (TRANSIENT_PREFIXES.any { lowerName.startsWith(it) }) return true
            if (TRANSIENT_SUFFIXES.any { lowerName.endsWith(it) }) return true
            return com.danielsapps.suite1337.core.remote.transfer.ResumableTransferLedger
                .isStagingPartFileName(lowerName)
        }

        fun isInternalSyncArtifact(
            fileName: String,
            relativePath: String,
            allowExplicitTrashRoot: Boolean = false
        ): Boolean {
            if (isTransientFileName(fileName)) return true
            return relativePath.split('/').any { seg ->
                val lowerSeg = seg.lowercase(Locale.US)
                if (!allowExplicitTrashRoot && lowerSeg == ".1337trash") return@any true
                isTransientFileName(lowerSeg)
            }
        }

        fun validateRegexPattern(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            return runCatching { Regex(trimmed) }
                .exceptionOrNull()
                ?.message
                ?: null
        }

        fun validateGlobSyntax(raw: String): String? {
            val lines = SyncProfile.parseGlobList(raw)
            for (g in lines) {
                val err = runCatching { globToRegex(g) }.exceptionOrNull()?.message
                if (err != null) return "Invalid glob '$g': $err"
            }
            return null
        }

        /**
         * Translates a user-friendly glob (supporting `*`, `**`, `?`, `[abc]`, and `{jpg,png}`)
         * into a case-insensitive anchored [Regex].
         */
        fun globToRegex(rawGlob: String): Pair<Boolean, Regex> {
            val clean = rawGlob.trim().replace('\\', '/').trimStart('/')
            val matchesFullPath = '/' in clean
            val sb = StringBuilder("^")
            var i = 0
            while (i < clean.length) {
                val c = clean[i]
                when (c) {
                    '*' -> {
                        if (i + 1 < clean.length && clean[i + 1] == '*') {
                            if (i + 2 < clean.length && clean[i + 2] == '/') {
                                sb.append("(?:.*/)?")
                                i += 3
                            } else {
                                sb.append(".*")
                                i += 2
                            }
                        } else {
                            sb.append("[^/]*")
                            i++
                        }
                    }
                    '?' -> {
                        sb.append("[^/]")
                        i++
                    }
                    '{' -> {
                        val closeIdx = clean.indexOf('}', i + 1)
                        if (closeIdx > i + 1) {
                            val group = clean.substring(i + 1, closeIdx)
                                .split(',')
                                .joinToString("|") { Regex.escape(it.trim()) }
                            sb.append("(?:").append(group).append(')')
                            i = closeIdx + 1
                        } else {
                            sb.append("\\{")
                            i++
                        }
                    }
                    '[' -> {
                        val closeIdx = clean.indexOf(']', i + 1)
                        if (closeIdx > i + 1) {
                            sb.append(clean.substring(i, closeIdx + 1))
                            i = closeIdx + 1
                        } else {
                            sb.append("\\[")
                            i++
                        }
                    }
                    '\\', '.', '^', '$', '|', '+', '(', ')' -> {
                        sb.append('\\').append(c)
                        i++
                    }
                    else -> {
                        sb.append(c)
                        i++
                    }
                }
            }
            sb.append('$')
            return matchesFullPath to Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE))
        }

        private fun compileGlobOrNull(glob: String): Pair<Boolean, Regex>? {
            val clean = glob.trim()
            if (clean.isEmpty()) return null
            return runCatching { globToRegex(clean) }.getOrNull()
        }

        private fun compileUserRegexOrNull(raw: String): Regex? {
            val clean = raw.trim()
            if (clean.isEmpty()) return null
            return runCatching { Regex(clean, setOf(RegexOption.IGNORE_CASE)) }.getOrNull()
        }
    }
}

data class PrivacyVaultContext(
    val requirePrivacyAuth: Boolean = false,
    val isPrivacyUnlocked: Boolean = true,
    val protectedBucketIds: Set<String> = emptySet(),
    val appPrivateBlockedPaths: Set<String> = emptySet()
)

/**
 * Enforces hard exclusion of app-private storage, biometric-locked vault folders (unless unlocked
 * and explicitly authorized on the profile), and [CloudAiPrivacyGuard] blocks on `.nomedia` / hidden
 * files targeting external Cloud providers.
 */
class SyncPrivacyVaultGuard(
    private val cloudPrivacyGuard: CloudAiPrivacyGuard
) {
    fun evaluateProfileRoot(
        profile: SyncProfile,
        vault: PrivacyVaultContext
    ): String? {
        val roots = profile.effectiveSourceRoots.ifEmpty { listOf(profile.localPath) }
        for (rawRoot in roots) {
            val normLocal = ExplorerPathUtils.normalizePath(rawRoot)
            for (privateRoot in vault.appPrivateBlockedPaths) {
                val normPrivate = ExplorerPathUtils.normalizePath(privateRoot)
                if (ExplorerPathUtils.isSameOrDescendantPath(normPrivate, normLocal) ||
                    ExplorerPathUtils.isSameOrDescendantPath(normLocal, normPrivate)
                ) {
                    return "App-private storage ($normPrivate) cannot be synced."
                }
            }

            val protectedPathMatches = isPathInProtectedVault(
                candidateFsPath = normLocal,
                protectedBucketIds = vault.protectedBucketIds
            )
            if (protectedPathMatches) {
                if (!profile.authorizeProtectedVaultFolders) {
                    return "Local folder belongs to a privacy-locked vault directory. Enable vault authorization in profile settings to sync."
                }
                if (vault.requirePrivacyAuth && !vault.isPrivacyUnlocked) {
                    return "Privacy Lock is active. Unlock biometric/device authentication before syncing vault folders."
                }
            }
        }
        return null
    }

    fun evaluateItemTransfer(
        profile: SyncProfile,
        serviceId: RemoteServiceId?,
        connectionState: TwoTierConnectionState?,
        localFsPath: String,
        relativePath: String,
        isHiddenDotfile: Boolean,
        insideNomediaFolder: Boolean,
        vault: PrivacyVaultContext,
        isThumbnailsSourceRoot: Boolean = false
    ): String? {
        val isVaultProtected = isPathInProtectedVault(localFsPath, vault.protectedBucketIds)
        if (isVaultProtected) {
            if (!profile.authorizeProtectedVaultFolders) {
                return "Excluded: privacy-locked vault folder"
            }
            if (vault.requirePrivacyAuth && !vault.isPrivacyUnlocked) {
                return "Excluded: biometric vault is locked"
            }
        }

        val fileName = relativePath.substringAfterLast('/')
        if (isThumbnailsSourceRoot) {
            // Mirrored local thumbs.1337db / .nomedia / .mirrored_sources.idx trees are safe to back up on all targets.
            return null
        }

        if (insideNomediaFolder || isHiddenDotfile) {
            if (vault.requirePrivacyAuth && !vault.isPrivacyUnlocked) {
                return "Excluded: hidden/.nomedia path requires unlocked Privacy Lock"
            }
            if (serviceId != null) {
                val syntheticPath = buildString {
                    val normBase = ExplorerPathUtils.normalizePath(profile.localPath)
                    append(normBase.trimEnd('/'))
                    if (insideNomediaFolder && "/.nomedia" !in localFsPath.lowercase(Locale.US)) {
                        append("/.nomedia")
                    }
                    append('/')
                    append(relativePath.trimStart('/'))
                }
                val decision = cloudPrivacyGuard.evaluateTarget(
                    serviceId = serviceId,
                    activeConnectionState = connectionState,
                    localPathOrUri = syntheticPath,
                    protectedBucketIds = vault.protectedBucketIds,
                    isBatchOrAutoUpload = true
                )
                if (decision is CloudPrivacyDecision.Blocked) {
                    return decision.reason
                }
            }
        }

        return null
    }

    companion object {
        fun isPathInProtectedVault(
            candidateFsPath: String,
            protectedBucketIds: Set<String>
        ): Boolean {
            if (protectedBucketIds.isEmpty()) return false
            val normCandidate = ExplorerPathUtils.normalizePath(candidateFsPath)
            val candidateName = normCandidate.substringAfterLast('/')
            for (rawBucket in protectedBucketIds) {
                val clean = rawBucket.trim()
                if (clean.isEmpty()) continue
                if (clean == candidateName) return true
                val extractedPath = when {
                    clean.startsWith("hidden:", ignoreCase = true) -> clean.substring(7)
                    clean.startsWith("disk:", ignoreCase = true) -> clean.substring(5)
                    clean.startsWith("/") -> clean
                    else -> null
                } ?: continue
                val normProtected = ExplorerPathUtils.normalizePath(extractedPath)
                if (ExplorerPathUtils.isSameOrDescendantPath(normProtected, normCandidate) ||
                    ExplorerPathUtils.isSameOrDescendantPath(normCandidate, normProtected)
                ) {
                    return true
                }
            }
            return false
        }
    }
}

/**
 * Prevents accidental mirror or bidirectional wipes caused by an empty/unmounted volume,
 * revoked permission, or bulk accidental deletion (`>25%` or `>N` files by default).
 */
object MassDeleteCircuitBreaker {

    private const val MIN_SAMPLE_FOR_PERCENT_CHECK = 4

    fun evaluate(
        profile: SyncProfile,
        plannedDeletes: List<PlannedSyncItem>,
        eligibleLocalCount: Int,
        eligibleRemoteCount: Int,
        ledgerEntryCount: Int
    ): CircuitBreakerAlert? {
        if (!profile.circuitBreakerEnabled || plannedDeletes.isEmpty()) return null

        val localDeleteCount = plannedDeletes.count { it.deleteSide == SyncDeleteSide.LOCAL }
        val remoteDeleteCount = plannedDeletes.count { it.deleteSide == SyncDeleteSide.REMOTE }
        val totalDeleteCount = plannedDeletes.size

        // 1. Detect 100% wipe triggered by an empty/unmounted source against a non-empty mirror/ledger
        val emptyLocalMirrorWipe = remoteDeleteCount > 0 &&
            eligibleLocalCount == 0 &&
            eligibleRemoteCount > 0 &&
            remoteDeleteCount >= eligibleRemoteCount &&
            (profile.syncMode == FolderSyncMode.UPLOAD_MIRROR ||
                (profile.syncMode == FolderSyncMode.TWO_WAY && ledgerEntryCount > 0))

        val emptyRemoteMirrorWipe = localDeleteCount > 0 &&
            eligibleRemoteCount == 0 &&
            eligibleLocalCount > 0 &&
            localDeleteCount >= eligibleLocalCount &&
            (profile.syncMode == FolderSyncMode.DOWNLOAD_MIRROR ||
                (profile.syncMode == FolderSyncMode.TWO_WAY && ledgerEntryCount > 0))

        if (emptyLocalMirrorWipe || emptyRemoteMirrorWipe) {
            val referenceCount = maxOf(eligibleLocalCount, eligibleRemoteCount, ledgerEntryCount, totalDeleteCount)
            return CircuitBreakerAlert(
                plannedDeleteCount = totalDeleteCount,
                localDeleteCount = localDeleteCount,
                remoteDeleteCount = remoteDeleteCount,
                referenceFileCount = referenceCount,
                deletePercent = 100,
                maxPercentThreshold = profile.circuitBreakerMaxDeletePercent,
                maxCountThreshold = profile.circuitBreakerMaxDeleteCount,
                isEmptySourceWipe = true,
                message = "Mass-Deletion Circuit Breaker tripped: 100% of files ($totalDeleteCount) would be deleted because the opposite side returned 0 files."
            )
        }

        // 2. Absolute count ceiling
        val maxCount = profile.circuitBreakerMaxDeleteCount.coerceAtLeast(1)
        val referenceCount = maxOf(eligibleLocalCount, eligibleRemoteCount, ledgerEntryCount, totalDeleteCount)
        val localPct = if (eligibleLocalCount >= MIN_SAMPLE_FOR_PERCENT_CHECK) {
            ((localDeleteCount * 100.0) / eligibleLocalCount).toInt().coerceIn(0, 100)
        } else 0
        val remotePct = if (eligibleRemoteCount >= MIN_SAMPLE_FOR_PERCENT_CHECK) {
            ((remoteDeleteCount * 100.0) / eligibleRemoteCount).toInt().coerceIn(0, 100)
        } else 0
        val pairPct = if (referenceCount >= MIN_SAMPLE_FOR_PERCENT_CHECK) {
            ((totalDeleteCount * 100.0) / referenceCount).toInt().coerceIn(0, 100)
        } else 0
        val effectivePct = maxOf(localPct, remotePct, pairPct)
        val maxPct = profile.circuitBreakerMaxDeletePercent.coerceIn(1, 100)

        if (totalDeleteCount > maxCount) {
            return CircuitBreakerAlert(
                plannedDeleteCount = totalDeleteCount,
                localDeleteCount = localDeleteCount,
                remoteDeleteCount = remoteDeleteCount,
                referenceFileCount = referenceCount,
                deletePercent = effectivePct,
                maxPercentThreshold = maxPct,
                maxCountThreshold = maxCount,
                isEmptySourceWipe = false,
                message = "Mass-Deletion Circuit Breaker tripped: $totalDeleteCount deletions exceed limit ($maxCount max files)."
            )
        }

        // 3. Percentage threshold (active when side has >= 4 files so small folders of 1-3 files aren't blocked)
        if (effectivePct > maxPct) {
            return CircuitBreakerAlert(
                plannedDeleteCount = totalDeleteCount,
                localDeleteCount = localDeleteCount,
                remoteDeleteCount = remoteDeleteCount,
                referenceFileCount = referenceCount,
                deletePercent = effectivePct,
                maxPercentThreshold = maxPct,
                maxCountThreshold = maxCount,
                isEmptySourceWipe = false,
                message = "Mass-Deletion Circuit Breaker tripped: $totalDeleteCount deletions ($effectivePct%) exceed ${maxPct}% safety limit."
            )
        }

        return null
    }
}
