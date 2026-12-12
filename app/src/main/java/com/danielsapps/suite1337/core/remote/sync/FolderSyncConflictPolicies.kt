package com.danielsapps.suite1337.core.remote.sync

import com.danielsapps.suite1337.data.local.SyncStateLedgerEntity

internal fun resolveTwoWayDeleteConflict(
    profile: SyncProfile,
    kind: SyncConflictKind,
    local: LocalSyncFileEntry?,
    remote: RemoteSyncFileEntry?,
    ledger: SyncStateLedgerEntity,
    willUpload: MutableList<PlannedSyncItem> = mutableListOf(),
    willDownload: MutableList<PlannedSyncItem> = mutableListOf(),
    willDelete: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val relPath = local?.relativePath ?: remote?.relativePath ?: ledger.relativePath
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.PREFER_LOCAL -> {
            if (local != null) {
                willUpload += uploadItem(local, remoteTargetKey = null, reason = "Conflict (Prefer Local): re-upload edited local")
                "Uploaded local copy" to false
            } else if (remote != null) {
                willDelete += deleteRemoteItem(remote, "Conflict (Prefer Local): delete remote copy")
                "Deleted remote copy" to false
            } else "Skipped" to true
        }
        SyncConflictPolicy.PREFER_REMOTE -> {
            if (remote != null) {
                willDownload += downloadItem(remote, reason = "Conflict (Prefer Remote): re-download edited remote")
                "Downloaded remote copy" to false
            } else if (local != null) {
                willDelete += deleteLocalItem(local, profile.useRecycleBinForLocalDeletes, null, ledger.remoteSize, ledger.contentHash, "Conflict (Prefer Remote): delete local copy")
                "Deleted local copy" to false
            } else "Skipped" to true
        }
        SyncConflictPolicy.KEEP_BOTH,
        SyncConflictPolicy.PREFER_NEWER,
        SyncConflictPolicy.PREFER_LARGER -> {
            // Survive edit over deletion so no user data is lost
            if (local != null) {
                willUpload += uploadItem(local, remoteTargetKey = null, reason = "Preserved local edit over remote delete")
                "Preserved local edit" to false
            } else if (remote != null) {
                willDownload += downloadItem(remote, reason = "Preserved remote edit over local delete")
                "Preserved remote edit" to false
            } else "Skipped" to true
        }
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = relPath,
        conflictKind = kind,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local?.sizeBytes,
        localMtime = local?.lastModifiedMs,
        remoteSize = remote?.sizeBytes,
        remoteMtime = remote?.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun resolveBothSidesConflict(
    profile: SyncProfile,
    nowMs: Long,
    kind: SyncConflictKind,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    willUpload: MutableList<PlannedSyncItem>,
    willDownload: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.KEEP_BOTH -> {
            val suffixed = generateKeepBothPath(local.relativePath, nowMs)
            val winner = if (local.lastModifiedMs > remote.lastModifiedMs) {
                SyncDeleteSide.LOCAL
            } else {
                SyncDeleteSide.REMOTE
            }
            keepBothActions += keepBothItem(local, remote, suffixed, winner, "Keep both versions ($suffixed)")
            "Keep both ($suffixed)" to false
        }
        SyncConflictPolicy.PREFER_NEWER -> {
            if (local.lastModifiedMs >= remote.lastModifiedMs) {
                willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict resolved: local is newer")
                "Prefer newer (Local wins)" to false
            } else {
                willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict resolved: remote is newer")
                "Prefer newer (Remote wins)" to false
            }
        }
        SyncConflictPolicy.PREFER_LARGER -> {
            val localWins = local.sizeBytes > remote.sizeBytes ||
                (local.sizeBytes == remote.sizeBytes && local.lastModifiedMs >= remote.lastModifiedMs)
            if (localWins) {
                willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict resolved: local is larger")
                "Prefer larger (Local wins)" to false
            } else {
                willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict resolved: remote is larger")
                "Prefer larger (Remote wins)" to false
            }
        }
        SyncConflictPolicy.PREFER_LOCAL -> {
            willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict resolved: Prefer Local")
            "Local wins" to false
        }
        SyncConflictPolicy.PREFER_REMOTE -> {
            willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict resolved: Prefer Remote")
            "Remote wins" to false
        }
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged for review" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = local.relativePath,
        conflictKind = kind,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun resolveUploadOnlyConflict(
    profile: SyncProfile,
    nowMs: Long,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    willUpload: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.KEEP_BOTH -> {
            val suffixed = generateKeepBothPath(local.relativePath, nowMs)
            keepBothActions += keepBothItem(local, remote, suffixed, SyncDeleteSide.REMOTE, "Upload conflict copy ($suffixed)")
            "Keep both (Upload as $suffixed)" to false
        }
        SyncConflictPolicy.PREFER_LOCAL -> {
            willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict: overwrite remote (Prefer Local)")
            "Local wins (Overwrite remote)" to false
        }
        SyncConflictPolicy.PREFER_NEWER -> {
            if (local.lastModifiedMs >= remote.lastModifiedMs) {
                willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict: local is newer")
                "Local newer (Overwrite remote)" to false
            } else {
                "Remote newer (Kept remote untouched)" to false
            }
        }
        SyncConflictPolicy.PREFER_LARGER -> {
            if (local.sizeBytes > remote.sizeBytes ||
                (local.sizeBytes == remote.sizeBytes && local.lastModifiedMs >= remote.lastModifiedMs)
            ) {
                willUpload += uploadItem(local, remote.remoteTargetKey, "Conflict: local is larger")
                "Local larger (Overwrite remote)" to false
            } else {
                "Remote larger (Kept remote untouched)" to false
            }
        }
        SyncConflictPolicy.PREFER_REMOTE -> "Remote wins (Kept remote untouched)" to false
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = local.relativePath,
        conflictKind = SyncConflictKind.EDIT_EDIT,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun resolveUploadThenDeleteConflict(
    profile: SyncProfile,
    nowMs: Long,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    willUpload: MutableList<PlannedSyncItem>,
    willDelete: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.KEEP_BOTH -> {
            val suffixed = generateKeepBothPath(local.relativePath, nowMs)
            keepBothActions += keepBothItem(local, remote, suffixed, SyncDeleteSide.REMOTE, "Upload as $suffixed & delete local")
            "Keep both (Upload as $suffixed)" to false
        }
        SyncConflictPolicy.PREFER_LOCAL -> {
            willUpload += PlannedSyncItem(
                relativePath = local.relativePath,
                parentFolder = parentFolderOf(local.relativePath),
                fileName = local.fileName,
                action = SyncActionType.UPLOAD_AND_DELETE_LOCAL,
                bytesToTransfer = local.sizeBytes,
                localSize = local.sizeBytes,
                localMtime = local.lastModifiedMs,
                remoteTargetKey = remote.remoteTargetKey,
                deleteSide = SyncDeleteSide.LOCAL,
                willUseRecycleBin = profile.useRecycleBinForLocalDeletes,
                reason = "Conflict (Prefer Local): overwrite remote & delete local"
            )
            "Local wins & offload" to false
        }
        SyncConflictPolicy.PREFER_NEWER -> {
            if (local.lastModifiedMs >= remote.lastModifiedMs) {
                willUpload += PlannedSyncItem(
                    relativePath = local.relativePath,
                    parentFolder = parentFolderOf(local.relativePath),
                    fileName = local.fileName,
                    action = SyncActionType.UPLOAD_AND_DELETE_LOCAL,
                    bytesToTransfer = local.sizeBytes,
                    localSize = local.sizeBytes,
                    localMtime = local.lastModifiedMs,
                    remoteTargetKey = remote.remoteTargetKey,
                    deleteSide = SyncDeleteSide.LOCAL,
                    willUseRecycleBin = profile.useRecycleBinForLocalDeletes,
                    reason = "Conflict (Local newer): overwrite remote & delete local"
                )
                "Local newer & offload" to false
            } else {
                willDelete += deleteLocalItem(local, profile.useRecycleBinForLocalDeletes, remote.remoteTargetKey, remote.sizeBytes, remote.sha1Hex, "Conflict (Remote newer): discard older local")
                "Remote newer (Delete older local)" to false
            }
        }
        SyncConflictPolicy.PREFER_LARGER -> {
            if (local.sizeBytes > remote.sizeBytes ||
                (local.sizeBytes == remote.sizeBytes && local.lastModifiedMs >= remote.lastModifiedMs)
            ) {
                willUpload += PlannedSyncItem(
                    relativePath = local.relativePath,
                    parentFolder = parentFolderOf(local.relativePath),
                    fileName = local.fileName,
                    action = SyncActionType.UPLOAD_AND_DELETE_LOCAL,
                    bytesToTransfer = local.sizeBytes,
                    localSize = local.sizeBytes,
                    localMtime = local.lastModifiedMs,
                    remoteTargetKey = remote.remoteTargetKey,
                    deleteSide = SyncDeleteSide.LOCAL,
                    willUseRecycleBin = profile.useRecycleBinForLocalDeletes,
                    reason = "Conflict (Local larger): overwrite remote & delete local"
                )
                "Local larger & offload" to false
            } else {
                willDelete += deleteLocalItem(local, profile.useRecycleBinForLocalDeletes, remote.remoteTargetKey, remote.sizeBytes, remote.sha1Hex, "Conflict (Remote larger): discard smaller local")
                "Remote larger (Delete local)" to false
            }
        }
        SyncConflictPolicy.PREFER_REMOTE -> {
            willDelete += deleteLocalItem(local, profile.useRecycleBinForLocalDeletes, remote.remoteTargetKey, remote.sizeBytes, remote.sha1Hex, "Conflict (Prefer Remote): delete local")
            "Remote wins (Delete local)" to false
        }
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged (Local preserved)" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = local.relativePath,
        conflictKind = SyncConflictKind.EDIT_EDIT,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun resolveDownloadOnlyConflict(
    profile: SyncProfile,
    nowMs: Long,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    willDownload: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.KEEP_BOTH -> {
            val suffixed = generateKeepBothPath(local.relativePath, nowMs)
            keepBothActions += keepBothItem(local, remote, suffixed, SyncDeleteSide.LOCAL, "Download conflict copy ($suffixed)")
            "Keep both (Download as $suffixed)" to false
        }
        SyncConflictPolicy.PREFER_REMOTE -> {
            willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict: overwrite local (Prefer Remote)")
            "Remote wins (Overwrite local)" to false
        }
        SyncConflictPolicy.PREFER_NEWER -> {
            if (remote.lastModifiedMs > local.lastModifiedMs) {
                willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict: remote is newer")
                "Remote newer (Overwrite local)" to false
            } else {
                "Local newer (Kept local untouched)" to false
            }
        }
        SyncConflictPolicy.PREFER_LARGER -> {
            if (remote.sizeBytes > local.sizeBytes ||
                (remote.sizeBytes == local.sizeBytes && remote.lastModifiedMs > local.lastModifiedMs)
            ) {
                willDownload += downloadItem(remote, local.sizeBytes, local.lastModifiedMs, "Conflict: remote is larger")
                "Remote larger (Overwrite local)" to false
            } else {
                "Local larger (Kept local untouched)" to false
            }
        }
        SyncConflictPolicy.PREFER_LOCAL -> "Local wins (Kept local untouched)" to false
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = local.relativePath,
        conflictKind = SyncConflictKind.EDIT_EDIT,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun resolveDownloadThenDeleteConflict(
    profile: SyncProfile,
    nowMs: Long,
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    willDownload: MutableList<PlannedSyncItem>,
    willDelete: MutableList<PlannedSyncItem>,
    keepBothActions: MutableList<PlannedSyncItem>,
    conflicts: MutableList<PlannedSyncConflict>
) {
    val policy = profile.conflictPolicy
    val (resolutionLabel, skipped) = when (policy) {
        SyncConflictPolicy.KEEP_BOTH -> {
            val suffixed = generateKeepBothPath(local.relativePath, nowMs)
            keepBothActions += keepBothItem(local, remote, suffixed, SyncDeleteSide.LOCAL, "Download as $suffixed & delete remote")
            "Keep both (Download as $suffixed)" to false
        }
        SyncConflictPolicy.PREFER_REMOTE -> {
            willDownload += PlannedSyncItem(
                relativePath = remote.relativePath,
                parentFolder = parentFolderOf(remote.relativePath),
                fileName = remote.fileName,
                action = SyncActionType.DOWNLOAD_AND_DELETE_REMOTE,
                bytesToTransfer = remote.sizeBytes,
                localSize = local.sizeBytes,
                localMtime = local.lastModifiedMs,
                remoteSize = remote.sizeBytes,
                remoteMtime = remote.lastModifiedMs,
                remoteTargetKey = remote.remoteTargetKey,
                remoteEtagOrId = remote.toRevisionToken(),
                remoteSha1 = remote.sha1Hex,
                deleteSide = SyncDeleteSide.REMOTE,
                reason = "Conflict (Prefer Remote): overwrite local & delete remote"
            )
            "Remote wins & offload" to false
        }
        SyncConflictPolicy.PREFER_NEWER -> {
            if (remote.lastModifiedMs > local.lastModifiedMs) {
                willDownload += PlannedSyncItem(
                    relativePath = remote.relativePath,
                    parentFolder = parentFolderOf(remote.relativePath),
                    fileName = remote.fileName,
                    action = SyncActionType.DOWNLOAD_AND_DELETE_REMOTE,
                    bytesToTransfer = remote.sizeBytes,
                    localSize = local.sizeBytes,
                    localMtime = local.lastModifiedMs,
                    remoteSize = remote.sizeBytes,
                    remoteMtime = remote.lastModifiedMs,
                    remoteTargetKey = remote.remoteTargetKey,
                    remoteEtagOrId = remote.toRevisionToken(),
                    remoteSha1 = remote.sha1Hex,
                    deleteSide = SyncDeleteSide.REMOTE,
                    reason = "Conflict (Remote newer): overwrite local & delete remote"
                )
                "Remote newer & offload" to false
            } else {
                willDelete += deleteRemoteItem(remote, "Conflict (Local newer): discard older remote")
                "Local newer (Delete older remote)" to false
            }
        }
        SyncConflictPolicy.PREFER_LARGER -> {
            if (remote.sizeBytes > local.sizeBytes ||
                (remote.sizeBytes == local.sizeBytes && remote.lastModifiedMs > local.lastModifiedMs)
            ) {
                willDownload += PlannedSyncItem(
                    relativePath = remote.relativePath,
                    parentFolder = parentFolderOf(remote.relativePath),
                    fileName = remote.fileName,
                    action = SyncActionType.DOWNLOAD_AND_DELETE_REMOTE,
                    bytesToTransfer = remote.sizeBytes,
                    localSize = local.sizeBytes,
                    localMtime = local.lastModifiedMs,
                    remoteSize = remote.sizeBytes,
                    remoteMtime = remote.lastModifiedMs,
                    remoteTargetKey = remote.remoteTargetKey,
                    remoteEtagOrId = remote.toRevisionToken(),
                    remoteSha1 = remote.sha1Hex,
                    deleteSide = SyncDeleteSide.REMOTE,
                    reason = "Conflict (Remote larger): overwrite local & delete remote"
                )
                "Remote larger & offload" to false
            } else {
                willDelete += deleteRemoteItem(remote, "Conflict (Local larger): discard smaller remote")
                "Local larger (Delete remote)" to false
            }
        }
        SyncConflictPolicy.PREFER_LOCAL -> {
            willDelete += deleteRemoteItem(remote, "Conflict (Prefer Local): delete remote")
            "Local wins (Delete remote)" to false
        }
        SyncConflictPolicy.SKIP_AND_FLAG -> "Skipped & flagged (Remote preserved)" to true
    }
    conflicts += PlannedSyncConflict(
        relativePath = local.relativePath,
        conflictKind = SyncConflictKind.EDIT_EDIT,
        policyApplied = policy,
        resolutionLabel = resolutionLabel,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        isSkippedAndFlagged = skipped
    )
}

internal fun uploadItem(
    local: LocalSyncFileEntry,
    remoteTargetKey: String?,
    reason: String
): PlannedSyncItem = PlannedSyncItem(
    relativePath = local.relativePath,
    parentFolder = parentFolderOf(local.relativePath),
    fileName = local.fileName,
    action = SyncActionType.UPLOAD,
    bytesToTransfer = local.sizeBytes,
    localSize = local.sizeBytes,
    localMtime = local.lastModifiedMs,
    remoteTargetKey = remoteTargetKey,
    reason = reason
)

internal fun downloadItem(
    remote: RemoteSyncFileEntry,
    localSize: Long? = null,
    localMtime: Long? = null,
    reason: String
): PlannedSyncItem = PlannedSyncItem(
    relativePath = remote.relativePath,
    parentFolder = parentFolderOf(remote.relativePath),
    fileName = remote.fileName,
    action = SyncActionType.DOWNLOAD,
    bytesToTransfer = remote.sizeBytes,
    localSize = localSize,
    localMtime = localMtime,
    remoteSize = remote.sizeBytes,
    remoteMtime = remote.lastModifiedMs,
    remoteTargetKey = remote.remoteTargetKey,
    remoteEtagOrId = remote.toRevisionToken(),
    remoteSha1 = remote.sha1Hex,
    reason = reason
)

internal fun deleteLocalItem(
    entry: LocalSyncFileEntry,
    useRecycleBin: Boolean,
    remoteTargetKey: String?,
    remoteSize: Long?,
    remoteSha1: String?,
    reason: String
): PlannedSyncItem = PlannedSyncItem(
    relativePath = entry.relativePath,
    parentFolder = parentFolderOf(entry.relativePath),
    fileName = entry.fileName,
    action = SyncActionType.DELETE_LOCAL,
    localSize = entry.sizeBytes,
    localMtime = entry.lastModifiedMs,
    remoteSize = remoteSize,
    remoteTargetKey = remoteTargetKey,
    remoteSha1 = remoteSha1,
    deleteSide = SyncDeleteSide.LOCAL,
    willUseRecycleBin = useRecycleBin,
    reason = reason
)

internal fun deleteRemoteItem(
    remote: RemoteSyncFileEntry,
    reason: String
): PlannedSyncItem = PlannedSyncItem(
    relativePath = remote.relativePath,
    parentFolder = parentFolderOf(remote.relativePath),
    fileName = remote.fileName,
    action = SyncActionType.DELETE_REMOTE,
    remoteSize = remote.sizeBytes,
    remoteMtime = remote.lastModifiedMs,
    remoteTargetKey = remote.remoteTargetKey,
    remoteEtagOrId = remote.toRevisionToken(),
    deleteSide = SyncDeleteSide.REMOTE,
    reason = reason
)

internal fun keepBothItem(
    local: LocalSyncFileEntry,
    remote: RemoteSyncFileEntry,
    suffixedPath: String,
    winnerSide: SyncDeleteSide,
    reason: String
): PlannedSyncItem = PlannedSyncItem(
    relativePath = local.relativePath,
    parentFolder = parentFolderOf(local.relativePath),
    fileName = local.fileName,
    action = SyncActionType.KEEP_BOTH_CONFLICT,
    bytesToTransfer = local.sizeBytes + remote.sizeBytes,
    localSize = local.sizeBytes,
    localMtime = local.lastModifiedMs,
    remoteSize = remote.sizeBytes,
    remoteMtime = remote.lastModifiedMs,
    remoteTargetKey = remote.remoteTargetKey,
    remoteEtagOrId = remote.toRevisionToken(),
    remoteSha1 = remote.sha1Hex,
    keepBothSuffixedPath = suffixedPath,
    keepBothWinnerSide = winnerSide,
    reason = reason
)

internal fun seedItem(local: LocalSyncFileEntry, remote: RemoteSyncFileEntry): PlannedSyncItem =
    PlannedSyncItem(
        relativePath = local.relativePath,
        parentFolder = parentFolderOf(local.relativePath),
        fileName = local.fileName,
        action = SyncActionType.SEED_LEDGER_ONLY,
        localSize = local.sizeBytes,
        localMtime = local.lastModifiedMs,
        remoteSize = remote.sizeBytes,
        remoteMtime = remote.lastModifiedMs,
        remoteTargetKey = remote.remoteTargetKey,
        remoteEtagOrId = remote.toRevisionToken(),
        remoteSha1 = remote.sha1Hex
    )
