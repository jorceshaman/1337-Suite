package com.danielsapps.suite1337.ui.explorer

import android.content.res.Resources
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.VirtualProtocolRoots
import com.danielsapps.suite1337.core.explorer.fs.ExplorerMount
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNodeKind
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.thumbs.EnqueueThumbJobResult
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressPhase
import com.danielsapps.suite1337.core.explorer.thumbs.ExplorerThumbnailProgressState
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbnailJobManager
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobSpec
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbJobView
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbOptions
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbRoot
import com.danielsapps.suite1337.core.explorer.thumbs.RecursiveThumbStatus
import com.danielsapps.suite1337.core.worker.EditConversionJobText

/**
 * Chooses what a tab's header thumbnail strip shows: a foreground single-folder sweep always wins; otherwise,
 * when the tab's folder equals or sits inside an active recursive job's root, the live recursive progress
 * (`"Generating subfolder thumbnails: 3,420 / 12,800 (Folder 14/38)"` + `Stop`).
 */
internal fun recursiveAwareThumbnailProgress(
    single: ExplorerThumbnailProgressState?,
    recursive: RecursiveThumbJobView?
): ExplorerThumbnailProgressState {
    if (single != null && single.isVisible) return single
    if (recursive == null) return single ?: ExplorerThumbnailProgressState.IDLE
    val p = recursive.progress
    val phase = when (p.status) {
        RecursiveThumbStatus.PAUSING, RecursiveThumbStatus.PAUSED -> ExplorerThumbnailProgressPhase.PAUSED_BY_USER
        RecursiveThumbStatus.PAUSED_FOR_TRANSFER -> ExplorerThumbnailProgressPhase.PAUSED_FOR_TRANSFER
        RecursiveThumbStatus.WAITING_FOR_NETWORK -> ExplorerThumbnailProgressPhase.WAITING_FOR_NETWORK
        else -> ExplorerThumbnailProgressPhase.GENERATING
    }
    return ExplorerThumbnailProgressState(
        phase = phase,
        completedCount = p.itemsProcessed,
        totalEligibleCount = p.itemsDiscovered,
        percent = p.percent,
        recursiveJobId = recursive.jobId,
        recursiveFolderIndex = p.currentFolderOrdinal,
        recursiveFolderTotal = p.foldersDiscovered
    )
}

internal fun currentFolderRecursiveRoot(
    tab: ExplorerTabState?,
    mount: ExplorerMount?
): ExplorerNode? {
    if (tab == null || mount == null) return null
    if (VirtualProtocolRoots.isVirtualMountId(tab.mountId) || mount.providerType == ExplorerProviderType.ARCHIVE) return null
    return ExplorerNode(
        mountId = tab.mountId,
        providerType = mount.providerType,
        path = tab.currentPath,
        name = tab.currentPath.trimEnd('/').substringAfterLast('/').ifBlank { mount.displayName },
        kind = ExplorerNodeKind.DIRECTORY,
        sizeBytes = 0L,
        lastModifiedMs = 0L,
        uriString = "",
        isHidden = false
    )
}

internal fun buildRecursiveThumbJobSpec(
    roots: List<ExplorerNode>,
    options: RecursiveThumbOptions,
    mounts: List<ExplorerMount>,
    serverLabel: String,
    resources: Resources
): RecursiveThumbJobSpec? {
    val first = roots.firstOrNull() ?: return null
    val mount = mounts.firstOrNull { it.mountId == first.mountId }
    val rootLabel = if (roots.size == 1) {
        first.name
    } else {
        resources.getQuantityString(R.plurals.recursive_thumbs_root_label_many, roots.size, roots.size)
    }
    return RecursiveThumbJobSpec(
        jobId = RecursiveThumbnailJobManager.newJobId(),
        mountId = first.mountId,
        providerTypeName = first.providerType.name,
        rootLabel = rootLabel,
        roots = roots.map { RecursiveThumbRoot(it.path, it.name) },
        options = options,
        serverLabelOrHost = serverLabel,
        shareOrVolumeLabel = if (mount?.providerType == ExplorerProviderType.SAF_TREE) mount.displayName else ""
    )
}

internal fun formatRecursiveThumbEnqueueSnackbar(
    results: List<EnqueueThumbJobResult>,
    specLabels: List<String>,
    resources: Resources
): String {
    if (results.isEmpty()) return ""
    if (results.size == 1) {
        val res = results.first()
        val label = specLabels.firstOrNull().orEmpty()
        val locName = EditConversionJobText.resolveUiText(resources, res.locationKey.displayName)
        return when (res) {
            is EnqueueThumbJobResult.StartedImmediately ->
                resources.getString(R.string.recursive_thumbs_started_snackbar, label)
            is EnqueueThumbJobResult.QueuedBehindActive ->
                resources.getString(R.string.thumb_queue_snackbar_queued_pos, res.queuePosition, locName, label)
            is EnqueueThumbJobResult.Deduplicated -> {
                if (res.isActiveNow) {
                    resources.getString(R.string.thumb_queue_snackbar_dedup_active, locName, label)
                } else {
                    resources.getString(R.string.thumb_queue_snackbar_dedup_queued, res.displaySlot, locName, label)
                }
            }
        }
    }
    val added = results.count { it !is EnqueueThumbJobResult.Deduplicated }
    val locName = EditConversionJobText.resolveUiText(resources, results.first().locationKey.displayName)
    return if (added > 0) {
        resources.getQuantityString(R.plurals.thumb_queue_snackbar_batch_enqueued, added, added, locName)
    } else {
        val firstDedup = results.first() as EnqueueThumbJobResult.Deduplicated
        val firstLabel = specLabels.firstOrNull().orEmpty()
        if (firstDedup.isActiveNow) {
            resources.getString(R.string.thumb_queue_snackbar_dedup_active, locName, firstLabel)
        } else {
            resources.getString(R.string.thumb_queue_snackbar_dedup_queued, firstDedup.displaySlot, locName, firstLabel)
        }
    }
}
