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
