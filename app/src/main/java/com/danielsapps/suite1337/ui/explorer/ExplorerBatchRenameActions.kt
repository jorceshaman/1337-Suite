package com.danielsapps.suite1337.ui.explorer

import android.content.Context
import android.media.MediaScannerConnection
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.fs.ExplorerNode
import com.danielsapps.suite1337.core.explorer.fs.ExplorerPathUtils
import com.danielsapps.suite1337.core.explorer.fs.ExplorerProviderType
import com.danielsapps.suite1337.core.explorer.fs.MountRegistry
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenameSpec
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Batch-rename sheet: preview building, spec edits and applying renames. Extracted from [ExplorerViewModel]; behavior unchanged. */
internal class ExplorerBatchRenameActions(
    private val scope: CoroutineScope,
    private val host: ExplorerActionHost,
    private val appContext: Context,
    private val mountRegistry: MountRegistry,
    private val batchRenameDateFixer: BatchRenameDateFixer,
    private val mediaStoreRepository: MediaStoreRepository,
    private val batchRenameStateFlow: MutableStateFlow<ExplorerBatchRenameSheetState?>,
    private val statusMessageFlow: MutableStateFlow<UiText?>,
    private val remoteStorageCoordinator: com.danielsapps.suite1337.core.remote.RemoteStorageCoordinator? = null
) {
    fun openBatchRenameSheet(nodes: List<ExplorerNode>) {
        if (nodes.isEmpty()) return
        val first = nodes.first()
        val fs = mountRegistry.getFileSystem(first.mountId) ?: return
        val parentPath = ExplorerPathUtils.parentPath(first.path, fs.rootPath) ?: fs.rootPath
        val folderName = host.tabTitleFor(first.mountId, parentPath)
        val spec = BatchRenameSpec(pattern = "{original}")
        val previews = batchRenameDateFixer.buildExplorerRenamePreviews(nodes, spec, folderName)
        batchRenameStateFlow.value = ExplorerBatchRenameSheetState(
            mountId = first.mountId,
            folderPath = parentPath,
            folderName = folderName,
            nodes = nodes,
            spec = spec,
            previews = previews
        )
    }

    fun updateBatchRenameSpec(transform: (BatchRenameSpec) -> BatchRenameSpec) {
        val current = batchRenameStateFlow.value ?: return
        val updatedSpec = transform(current.spec)
        val previews = batchRenameDateFixer.buildExplorerRenamePreviews(
            nodes = current.nodes,
            spec = updatedSpec,
            folderName = current.folderName
        )
        batchRenameStateFlow.value = current.copy(spec = updatedSpec, previews = previews)
    }

    fun dismissBatchRenameSheet() {
        batchRenameStateFlow.value = null
    }

    fun applyBatchRename() {
        val current = batchRenameStateFlow.value ?: return
        val fs = mountRegistry.getFileSystem(current.mountId) ?: return
        host.clearSelection()
        scope.launch {
            batchRenameStateFlow.value = current.copy(isApplying = true)
            val result = withContext(Dispatchers.IO) {
                batchRenameDateFixer.applyExplorerBatchRename(fs, current.previews)
            }
            if (result.renamedNodes.isNotEmpty()) {
                val store = remoteStorageCoordinator?.mirroredThumbDbStore
                val spec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbMutationHelper
                    .specForMountFolder(current.mountId, current.folderPath, mountRegistry, remoteStorageCoordinator)
                if (store != null && spec != null) {
                    withContext(Dispatchers.IO) {
                        current.previews.forEach { row ->
                            val newName = row.newName
                            if (newName.isNotBlank() && newName != row.node.name) {
                                runCatching {
                                    store.migrateThumbnailOnMoveOrRename(
                                        srcSpec = spec,
                                        dstSpec = spec,
                                        srcName = row.node.name,
                                        dstName = newName,
                                        newSizeBytes = row.node.sizeBytes,
                                        newModifiedMs = row.node.lastModifiedMs,
                                        isDirectory = row.node.isDirectory
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (fs.providerType == ExplorerProviderType.LOCAL_DIRECT && result.renamedNodes.isNotEmpty()) {
                val paths = (current.nodes.map { it.path } + result.renamedNodes.map { it.path }).distinct()
                MediaScannerConnection.scanFile(appContext, paths.toTypedArray(), null, null)
                mediaStoreRepository.refresh()
            }
            batchRenameStateFlow.value = null
            host.refreshMatchingTabs(current.mountId)
            val renamedBase = UiText.PluralResource(R.plurals.explorer_vm_renamed_count, result.succeededCount)
            statusMessageFlow.value = if (result.failures.isEmpty()) {
                renamedBase
            } else {
                UiText.StringResource(R.string.explorer_vm_renamed_failed, renamedBase, result.failures.size)
            }
        }
    }
}
