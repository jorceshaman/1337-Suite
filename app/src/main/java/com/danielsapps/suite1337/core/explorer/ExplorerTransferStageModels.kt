package com.danielsapps.suite1337.core.explorer

import android.content.Context
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerFileSystem
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator
import com.danielsapps.suite1337.core.remote.policy.ServiceQuotaMonitor
import com.danielsapps.suite1337.core.remote.smb.SmbExplorerFileSystem
import com.danielsapps.suite1337.core.remote.smb.SmbUriAndHostResolver
import com.danielsapps.suite1337.core.remote.transfer.TransferStage
import com.danielsapps.suite1337.core.ui.UiText
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class ExplorerTransferErrorStripState(
    val titleText: UiText,
    val technicalDetails: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class ExplorerMovedItemEvent(
    val sourceMountId: String,
    val sourcePath: String,
    val sourceParentPath: String,
    val sourceName: String,
    val isDirectory: Boolean,
    val destMountId: String,
    val destParentPath: String,
    val destNode: ExplorerNode
)

data class ExplorerTransferStageEvent(
    val transferId: String,
    val stage: TransferStage,
    val detailText: String
)

/** Stage copy formatting and canonical same-share fast-move eligibility helpers. */
internal object ExplorerTransferStageFormatter {
    fun preparing(context: Context?, isMove: Boolean, count: Int): String {
        val ctx = context ?: return if (isMove) "Preparing move ($count items)…" else "Preparing copy ($count items)…"
        val countText = ctx.resources.getQuantityString(R.plurals.transfer_stage_item_count, count, count)
        return ctx.getString(if (isMove) R.string.transfer_stage_preparing_move else R.string.transfer_stage_preparing_copy, countText)
    }

    fun connecting(context: Context?, serverLabel: String): String =
        context?.getString(R.string.transfer_stage_connecting_share, serverLabel)
            ?: "Connecting to $serverLabel & verifying target folder…"

    fun scanning(context: Context?, itemsFound: Long, bytesFound: Long): String {
        val countText = context?.resources?.getQuantityString(
            R.plurals.transfer_stage_item_count,
            itemsFound.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            itemsFound.toInt()
        ) ?: "$itemsFound items"
        val bytesText = ServiceQuotaMonitor.formatBytes(bytesFound)
        return context?.getString(R.string.transfer_stage_scanning_subfolders, countText, bytesText)
            ?: "Scanning subfolders… $countText ($bytesText) found"
    }

    fun movingOnServer(context: Context?, idx1: Int, total: Int, name: String): String =
        context?.getString(R.string.transfer_stage_moving_on_server, idx1, total, name)
            ?: "Moving directly on server ($idx1 of $total): $name…"

    fun serverCopy(context: Context?, isMove: Boolean, idx1: Int, total: Int, name: String): String =
        context?.getString(
            if (isMove) R.string.transfer_stage_server_side_move_fallback else R.string.transfer_stage_server_side_copy,
            idx1, total, name
        ) ?: "Cross-share server copy ($idx1 of $total): $name…"

    fun transferring(
        context: Context?,
        isMove: Boolean,
        isFallbackStreamingMove: Boolean,
        idx1: Int,
        total: Int,
        name: String,
        pct: Int,
        speed: String
    ): String {
        val speedText = speed.ifBlank { context?.getString(R.string.transfer_stage_speed_placeholder) ?: "—" }
        val resId = when {
            isFallbackStreamingMove -> R.string.transfer_stage_streaming_move_fallback
            isMove -> R.string.transfer_stage_transferring_item
            else -> R.string.transfer_stage_copying_item
        }
        return context?.getString(resId, idx1, total, name, pct, speedText)
            ?: "${if (isMove) "Moving" else "Copying"} $idx1 of $total ($name) • $pct% • $speedText"
    }

    suspend fun isSameShareFastMoveCandidate(
        sourceNode: ExplorerNode,
        sourceFs: ExplorerFileSystem,
        targetFs: ExplorerFileSystem,
        targetDirPath: String,
        coordinatorProvider: (() -> RemoteStorageCoordinator?)?
    ): Boolean {
        if (sourceFs is SmbExplorerFileSystem && targetFs is SmbExplorerFileSystem) {
            val coord = coordinatorProvider?.invoke()
            val primary = coord?.configsFlow?.value.orEmpty()
            val extras = coord?.extraProfilesFlow?.value.orEmpty()
            val srcUri = sourceNode.uriString.takeIf { it.startsWith("smb://", ignoreCase = true) } ?: sourceNode.path
            val srcLoc = SmbUriAndHostResolver.resolveCanonicalSmbLocation(srcUri, fallbackServerIdOrHost = sourceFs.mountId, primaryConfigs = primary, extraProfiles = extras)
            val dstLoc = SmbUriAndHostResolver.resolveCanonicalSmbLocation(targetDirPath, fallbackServerIdOrHost = targetFs.mountId, primaryConfigs = primary, extraProfiles = extras)
            if (srcLoc != null && dstLoc != null && srcLoc.isSameShareAs(dstLoc)) return true
            val (srcRoot, _, srcCfg) = runCatching { sourceFs.client.resolveSpecAndTier() }.getOrNull() ?: return false
            val (dstRoot, _, dstCfg) = runCatching { targetFs.client.resolveSpecAndTier() }.getOrNull() ?: return false
            val (srcSpec, _) = runCatching { sourceFs.client.resolveTargetSpecAndPathInternal(srcRoot, sourceNode.path) }.getOrNull() ?: return false
            val (dstSpec, _) = runCatching { targetFs.client.resolveTargetSpecAndPathInternal(dstRoot, targetDirPath) }.getOrNull() ?: return false
            return !srcSpec.isWholeServerRoot && !dstSpec.isWholeServerRoot &&
                targetFs.client.isSameSmbServerInternal(srcSpec, srcCfg, dstSpec, dstCfg) &&
                srcSpec.shareName.equals(dstSpec.shareName, ignoreCase = true)
        }
        return sourceFs.mountId == targetFs.mountId
    }

    fun formatApproximateBytes(bytes: Long): String {
        val raw = ServiceQuotaMonitor.formatBytes(bytes.coerceAtLeast(0L))
        val space = raw.indexOf(' ')
        return if (space > 0) raw.substring(0, space) + "+" + raw.substring(space) else "$raw+"
    }

    private fun formatCount(count: Int): String =
        java.text.NumberFormat.getIntegerInstance(java.util.Locale.getDefault()).format(count.coerceAtLeast(0))

    /**
     * Formats a non-zero completion summary across banners, snackbars, notifications, and queue
     * cards. Never emits `"0 B"` or `"0 files moved"` when any file, folder, or item succeeded.
     */
    fun formatCompletionSummary(
        context: Context?,
        isMove: Boolean,
        filesProcessed: Int,
        foldersProcessed: Int,
        logicalBytesProcessed: Long,
        countTruncatedByBudget: Boolean,
        fallbackItemCount: Int = 0
    ): String = formatCompletionUiText(
        isMove = isMove,
        filesProcessed = filesProcessed,
        foldersProcessed = foldersProcessed,
        logicalBytesProcessed = logicalBytesProcessed,
        countTruncatedByBudget = countTruncatedByBudget,
        fallbackItemCount = fallbackItemCount
    ).let { ui ->
        if (context != null) ui.asString(context) else formatCompletionFallbackPlain(
            isMove, filesProcessed, foldersProcessed, logicalBytesProcessed, countTruncatedByBudget, fallbackItemCount
        )
    }

    fun formatCompletionUiText(
        isMove: Boolean,
        filesProcessed: Int,
        foldersProcessed: Int,
        logicalBytesProcessed: Long,
        countTruncatedByBudget: Boolean,
        fallbackItemCount: Int = 0
    ): UiText {
        val files = filesProcessed.coerceAtLeast(0)
        val folders = foldersProcessed.coerceAtLeast(0)
        val bytes = logicalBytesProcessed.coerceAtLeast(0L)
        return when {
            countTruncatedByBudget && folders > 0 -> {
                val filesText = formatCount(files)
                if (bytes > 0L) {
                    UiText.PluralResource(
                        if (isMove) R.plurals.transfer_done_moved_folders_partial_with_size
                        else R.plurals.transfer_done_copied_folders_partial_with_size,
                        folders,
                        folders,
                        filesText,
                        formatApproximateBytes(bytes)
                    )
                } else {
                    UiText.PluralResource(
                        if (isMove) R.plurals.transfer_done_moved_folders_partial_no_size
                        else R.plurals.transfer_done_copied_folders_partial_no_size,
                        folders,
                        folders,
                        filesText
                    )
                }
            }
            files > 0 && bytes > 0L -> UiText.PluralResource(
                if (isMove) R.plurals.transfer_done_moved_files_with_size
                else R.plurals.transfer_done_copied_files_with_size,
                files,
                formatCount(files),
                ServiceQuotaMonitor.formatBytes(bytes)
            )
            files > 0 -> UiText.PluralResource(
                if (isMove) R.plurals.transfer_done_moved_files_only
                else R.plurals.transfer_done_copied_files_only,
                files,
                formatCount(files)
            )
            folders > 0 -> UiText.PluralResource(
                if (isMove) R.plurals.transfer_done_moved_folders_server
                else R.plurals.transfer_done_copied_folders_server,
                folders,
                folders
            )
            else -> {
                val items = fallbackItemCount.coerceAtLeast(0)
                if (bytes > 0L && items > 0) {
                    UiText.PluralResource(
                        if (isMove) R.plurals.transfer_done_moved_files_with_size
                        else R.plurals.transfer_done_copied_files_with_size,
                        items,
                        formatCount(items),
                        ServiceQuotaMonitor.formatBytes(bytes)
                    )
                } else {
                    UiText.PluralResource(
                        if (isMove) R.plurals.transfer_stage_completed_moved
                        else R.plurals.transfer_stage_completed_copied,
                        items,
                        items
                    )
                }
            }
        }
    }

    fun formatNotificationDoneBody(
        context: Context?,
        kind: com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind,
        succeededCount: Int,
        finalBytes: Long,
        filesProcessed: Int,
        foldersProcessed: Int,
        countTruncatedByBudget: Boolean
    ): String {
        val isMove = kind == com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind.MOVE
        val isCopy = kind == com.danielsapps.suite1337.core.remote.transfer.TransferOperationKind.COPY
        if ((isMove || isCopy) && (foldersProcessed > 0 || countTruncatedByBudget || (filesProcessed > 0 && finalBytes <= 0L))) {
            return formatCompletionSummary(
                context = context,
                isMove = isMove,
                filesProcessed = filesProcessed,
                foldersProcessed = foldersProcessed,
                logicalBytesProcessed = finalBytes,
                countTruncatedByBudget = countTruncatedByBudget,
                fallbackItemCount = succeededCount
            )
        }
        val sizeText = ServiceQuotaMonitor.formatBytes(finalBytes.coerceAtLeast(0L))
        return context?.getString(R.string.xfer_notif_done_summary, maxOf(succeededCount, filesProcessed), sizeText)
            ?: "${maxOf(succeededCount, filesProcessed)} item(s) • $sizeText"
    }

    private fun formatCompletionFallbackPlain(
        isMove: Boolean,
        filesProcessed: Int,
        foldersProcessed: Int,
        logicalBytesProcessed: Long,
        countTruncatedByBudget: Boolean,
        fallbackItemCount: Int
    ): String {
        val verb = if (isMove) "Moved" else "Copied"
        val files = filesProcessed.coerceAtLeast(0)
        val folders = foldersProcessed.coerceAtLeast(0)
        val bytes = logicalBytesProcessed.coerceAtLeast(0L)
        return when {
            countTruncatedByBudget && folders > 0 -> {
                val fWord = if (folders == 1) "folder" else "folders"
                val sizePart = if (bytes > 0L) " • ${formatApproximateBytes(bytes)}" else ""
                "$verb $folders $fWord (${formatCount(files)}+ files$sizePart)"
            }
            files > 0 && bytes > 0L -> {
                val fWord = if (files == 1) "file" else "files"
                "$verb ${formatCount(files)} $fWord (${ServiceQuotaMonitor.formatBytes(bytes)})"
            }
            files > 0 -> {
                val fWord = if (files == 1) "file" else "files"
                "$verb ${formatCount(files)} $fWord"
            }
            folders > 0 -> {
                val fWord = if (folders == 1) "folder" else "folders"
                "$verb $folders $fWord on server"
            }
            else -> {
                val items = fallbackItemCount.coerceAtLeast(0)
                val iWord = if (items == 1) "item" else "items"
                if (bytes > 0L && items > 0) "$verb ${formatCount(items)} $iWord (${ServiceQuotaMonitor.formatBytes(bytes)})"
                else "$verb $items $iWord"
            }
        }
    }
}

/**
 * Recursive file-count + byte-size scanner that throttles progress updates to every `150 ms`
 * and is skipped completely when a same-share / same-volume server move fast-path applies.
 */
internal object ExplorerRecursiveByteScanner {
    private const val THROTTLE_MS = 150L

    suspend fun scanWithThrottledProgress(
        fs: ExplorerFileSystem,
        rootNode: ExplorerNode,
        onProgress: (itemCount: Long, bytesTotal: Long) -> Unit
    ): Long {
        if (!rootNode.isDirectory) return rootNode.sizeBytes.coerceAtLeast(0L)
        var itemCount = 0L
        var totalBytes = 0L
        var lastEmitMs = System.nanoTime() / 1_000_000L
        val stack = ArrayDeque<String>()
        stack.addLast(rootNode.path)
        while (stack.isNotEmpty()) {
            coroutineContext.ensureActive()
            val dirPath = stack.removeLast()
            val children = runCatching { fs.listDirectory(dirPath, includeHidden = true) }.getOrNull().orEmpty()
            for (child in children) {
                if (child.name == "." || child.name == "..") continue
                if (child.isDirectory) {
                    stack.addLast(child.path)
                } else {
                    itemCount++
                    totalBytes += child.sizeBytes.coerceAtLeast(0L)
                }
                val nowMs = System.nanoTime() / 1_000_000L
                if (nowMs - lastEmitMs >= THROTTLE_MS) {
                    lastEmitMs = nowMs
                    onProgress(itemCount, totalBytes)
                }
            }
        }
        onProgress(itemCount, totalBytes)
        return totalBytes
    }
}
