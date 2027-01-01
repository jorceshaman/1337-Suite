package com.danielsapps.suite1337.ui.viewer

import androidx.lifecycle.viewModelScope
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.explorer.viewer.ExplorerMediaGalleryBridge
import com.danielsapps.suite1337.core.gallery.BatchRenameDateFixer
import com.danielsapps.suite1337.core.gallery.BatchRenamePreviewRow
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.storage.ScopedMediaStorage
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.gallery.viewer.QuickCropSaveMode
import com.danielsapps.suite1337.ui.gallery.viewer.QuickCropSaveResult
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropSaver
import com.danielsapps.suite1337.ui.gallery.viewer.QuickPhotoCropState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PendingCropWriteRetry(
    val item: GalleryMediaItem,
    val cropState: QuickPhotoCropState,
    val saveMode: QuickCropSaveMode
)

internal fun MediaViewerViewModel.saveQuickCroppedPhotoExt(
    item: GalleryMediaItem,
    cropState: QuickPhotoCropState,
    saveMode: QuickCropSaveMode,
    onCompleted: (Boolean) -> Unit
) {
    viewModelScope.launch {
        isTransferringFlow.value = true
        val remoteCoordinator = remoteStorageCoordinatorProvider?.invoke()
        val result = QuickPhotoCropSaver.executeSave(
            context = appContext,
            item = item,
            cropState = cropState,
            saveMode = saveMode,
            transcoder = imageFormatTranscoder,
            scopedStorage = scopedStorage,
            exportDestinationManager = exportDestinationManager,
            mountRegistry = mountRegistryProvider?.invoke(),
            remoteStorageCoordinator = remoteCoordinator,
            mirroredThumbDbStore = remoteCoordinator?.mirroredThumbDbStore,
            serverLabelProvider = { mountId -> remoteCoordinator?.serverLabelForMountId(mountId) ?: mountId }
        )
        isTransferringFlow.value = false
        when (result) {
            is QuickCropSaveResult.Success -> {
                if (result.replacedOriginal) {
                    ephemeralPhotoLoader.purgeAll()
                    cropRefreshEpochFlow.value = cropRefreshEpochFlow.value + 1
                }
                if (isExplorerSession && result.savedNode != null) {
                    ExplorerMediaGalleryBridge.recordEntryMutated(
                        sessionId = bucketId,
                        replacedName = if (result.replacedOriginal) item.displayName else null,
                        updatedNode = result.savedNode
                    )
                }
                repository.refresh()
                refreshActiveGallerySessionAfterMutation()
                statusMessageFlow.value = when {
                    result.fellBackToExportCopy -> UiText.StringResource(
                        R.string.viewer_status_crop_readonly_copy,
                        result.savedName
                    )
                    result.replacedOriginal -> UiText.StringResource(
                        R.string.viewer_status_crop_replaced,
                        result.savedName
                    )
                    else -> UiText.StringResource(
                        R.string.viewer_status_crop_saved_copy,
                        result.savedName
                    )
                }
                onCompleted(true)
            }
            is QuickCropSaveResult.NeedsWritePermission -> {
                pendingCropWriteRetry = PendingCropWriteRetry(item, cropState, saveMode)
                pendingCropWriteSenderFlow.value = result.intentSender
                onCompleted(false)
            }
            is QuickCropSaveResult.Failure -> {
                statusMessageFlow.value = UiText.StringResource(
                    R.string.viewer_status_crop_failed,
                    result.reason
                )
                onCompleted(false)
            }
        }
    }
}

internal fun MediaViewerViewModel.onSystemCropWriteCompletedExt(
    granted: Boolean,
    onDone: (Boolean) -> Unit
) {
    val retry = pendingCropWriteRetry
    pendingCropWriteRetry = null
    pendingCropWriteSenderFlow.value = null
    if (!granted || retry == null) {
        statusMessageFlow.value = UiText.StringResource(R.string.viewer_status_crop_write_denied)
        onDone(false)
        return
    }
    saveQuickCroppedPhotoExt(retry.item, retry.cropState, retry.saveMode, onDone)
}

internal fun MediaViewerViewModel.renameCurrentItemExt(
    item: GalleryMediaItem,
    requestedName: String
) {
    val trimmed = requestedName.trim()
    if (trimmed.isEmpty() || trimmed == item.displayName) return
    viewModelScope.launch {
        isTransferringFlow.value = true
        val uriStr = item.uri.toString()
        val isRemoteExplorer = ExplorerMediaGalleryBridge.isExplorerCustomStreamUri(uriStr)
        val okTriple: Triple<Boolean, String?, com.danielsapps.suite1337.core.explorer.fs.ExplorerNode?> = withContext(Dispatchers.IO) {
            if (isRemoteExplorer) {
                val parsed = ExplorerMediaGalleryBridge.parseCustomStreamUri(uriStr)
                val fs = parsed?.let { mountRegistryProvider?.invoke()?.getFileSystem(it.first) }
                if (parsed == null || fs == null) {
                    Triple(false, "Remote storage mount unavailable.", null)
                } else {
                    runCatching {
                        val renamed = fs.rename(parsed.second, trimmed)
                        val remoteCoord = remoteStorageCoordinatorProvider?.invoke()
                        if (remoteCoord != null) {
                            val srcParent = parsed.second.substringBeforeLast('/', "/")
                            val spec = com.danielsapps.suite1337.core.explorer.thumbs.MirroredThumbFolderSpec(
                                mountId = parsed.first,
                                providerType = fs.providerType,
                                folderPath = srcParent,
                                serverLabelOrHost = remoteCoord.serverLabelForMountId(parsed.first)
                            )
                            remoteCoord.mirroredThumbDbStore.migrateThumbnailOnMoveOrRename(
                                srcSpec = spec,
                                dstSpec = spec,
                                srcName = item.displayName,
                                dstName = renamed.name,
                                newSizeBytes = renamed.sizeBytes,
                                newModifiedMs = renamed.lastModifiedMs,
                                isDirectory = false
                            )
                        }
                        renamed
                    }.fold(
                        onSuccess = { Triple(true, it.name, it) },
                        onFailure = { Triple(false, it.message ?: "Rename failed.", null) }
                    )
                }
            } else {
                val fixer = batchRenameDateFixer ?: BatchRenameDateFixer(
                    appContext,
                    scopedStorage ?: ScopedMediaStorage(appContext)
                )
                val res = fixer.applyBatchRename(
                    listOf(BatchRenamePreviewRow(item = item, newDisplayName = trimmed))
                )
                if (res.succeededCount > 0) {
                    Triple(true, trimmed, null)
                } else {
                    Triple(false, res.failures.firstOrNull()?.second ?: "Rename failed.", null)
                }
            }
        }
        isTransferringFlow.value = false
        if (okTriple.first) {
            if (isExplorerSession) {
                val renamedNode = okTriple.third
                if (renamedNode != null) {
                    ExplorerMediaGalleryBridge.recordEntryMutated(
                        sessionId = bucketId,
                        replacedName = item.displayName,
                        updatedNode = renamedNode
                    )
                } else {
                    ExplorerMediaGalleryBridge.recordEntryRemoved(bucketId, item.displayName)
                }
            }
            repository.refresh()
            refreshActiveGallerySessionAfterMutation()
            statusMessageFlow.value = UiText.StringResource(
                R.string.viewer_status_renamed,
                okTriple.second ?: trimmed
            )
        } else {
            statusMessageFlow.value = UiText.StringResource(
                R.string.viewer_status_rename_failed,
                okTriple.second ?: appContext.getString(R.string.common_unknown)
            )
        }
    }
}
