package com.danielsapps.suite1337.ui.gallery

import android.content.IntentSender
import android.net.Uri
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Copy / move / delete / recycle-bin operations extracted from [GalleryViewModel]. */
internal class GalleryViewModelFileOps(
    private val repository: MediaStoreRepository,
    private val fileOperations: GalleryFileOperations,
    private val fileTransferManager: FileTransferManager?,
    private val recycleBinManager: RecycleBinManager?,
    private val settingsPreferences: AppSettingsPreferences?,
    private val isTransferringFlow: MutableStateFlow<Boolean>,
    private val statusMessageFlow: MutableStateFlow<UiText?>,
    private val pendingDeleteSenderFlow: MutableStateFlow<IntentSender?>
) {
    private var pendingTrashRollbackIds: List<String> = emptyList()

    suspend fun collectMediaInFolders(
        leafIds: List<String>,
        onReady: (photos: List<Uri>, videos: List<Uri>) -> Unit
    ) {
        isTransferringFlow.value = true
        val collected = mutableListOf<GalleryMediaItem>()
        leafIds.forEach { leafId ->
            val items = runCatching { repository.observeMediaInFolder(leafId).first() }.getOrDefault(emptyList())
            collected.addAll(items)
        }
        isTransferringFlow.value = false
        val photos = collected.filter { it.isImage }.map { it.uri }
        val videos = collected.filter { it.isVideo }.map { it.uri }
        if (photos.isEmpty() && videos.isEmpty()) {
            statusMessageFlow.value = UiText.StringResource(R.string.gallery_status_no_convertible)
        } else {
            onReady(photos, videos)
        }
    }

    suspend fun deleteFolders(leafIds: List<String>) {
        isTransferringFlow.value = true
        val itemsToDelete = mutableListOf<GalleryMediaItem>()
        leafIds.forEach { leafId ->
            val items = runCatching { repository.observeMediaInFolder(leafId).first() }.getOrDefault(emptyList())
            itemsToDelete.addAll(items)
        }
        if (itemsToDelete.isEmpty()) {
            isTransferringFlow.value = false
            statusMessageFlow.value = UiText.StringResource(R.string.gallery_status_no_removable)
            return
        }
        performDeleteItems(itemsToDelete)
    }

    suspend fun copyToDestination(items: List<GalleryMediaItem>, destination: TransferDestination) {
        val manager = fileTransferManager
        if (manager == null) {
            copyItemsToAlbum(items, destination.displayLabel)
            return
        }
        isTransferringFlow.value = true
        val result = manager.copyItemsToDestination(items, destination)
        isTransferringFlow.value = false
        repository.refresh()
        val baseMsg = UiText.PluralResource(
            R.plurals.gallery_status_copied_to_album,
            result.succeededItems.size,
            result.succeededItems.size,
            destination.displayLabel
        )
        statusMessageFlow.value = if (result.failures.isEmpty()) baseMsg
        else UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
    }

    suspend fun moveToDestination(items: List<GalleryMediaItem>, destination: TransferDestination) {
        val manager = fileTransferManager
        if (manager == null) {
            moveItemsToAlbum(items, destination.displayLabel)
            return
        }
        isTransferringFlow.value = true
        val result = manager.moveItemsToDestination(items, destination)
        isTransferringFlow.value = false
        repository.refresh()
        if (result.pendingDeleteIntentSender != null) {
            pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
            statusMessageFlow.value = UiText.PluralResource(
                R.plurals.gallery_status_confirm_move_to_album,
                result.copiedCount,
                result.copiedCount,
                destination.displayLabel
            )
        } else {
            val baseMsg = UiText.PluralResource(
                R.plurals.gallery_status_moved_to_album,
                result.copiedCount,
                result.copiedCount,
                destination.displayLabel
            )
            statusMessageFlow.value = if (result.failures.isEmpty()) baseMsg
            else UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
        }
    }

    suspend fun copyItemsToAlbum(items: List<GalleryMediaItem>, albumName: String) {
        isTransferringFlow.value = true
        val result = fileTransferManager?.copyItemsToAlbum(items, albumName)
            ?: fileOperations.copyItemsToAlbum(items, albumName)
        isTransferringFlow.value = false
        repository.refresh()
        val baseMsg = UiText.PluralResource(
            R.plurals.gallery_status_copied_to_album,
            result.succeededItems.size,
            result.succeededItems.size,
            albumName
        )
        statusMessageFlow.value = if (result.failures.isEmpty()) baseMsg
        else UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
    }

    suspend fun moveItemsToAlbum(items: List<GalleryMediaItem>, albumName: String) {
        isTransferringFlow.value = true
        val result = fileTransferManager?.moveItemsToAlbum(items, albumName)
            ?: fileOperations.moveItemsToAlbum(items, albumName)
        isTransferringFlow.value = false
        repository.refresh()
        if (result.pendingDeleteIntentSender != null) {
            pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
            statusMessageFlow.value = UiText.PluralResource(
                R.plurals.gallery_status_confirm_move_to_album,
                result.copiedCount,
                result.copiedCount,
                albumName
            )
        } else {
            val baseMsg = UiText.PluralResource(
                R.plurals.gallery_status_moved_to_album,
                result.copiedCount,
                result.copiedCount,
                albumName
            )
            statusMessageFlow.value = if (result.failures.isEmpty()) baseMsg
            else UiText.StringResource(R.string.folder_status_copy_partial, baseMsg, result.failures.size)
        }
    }

    suspend fun performDeleteItems(items: List<GalleryMediaItem>) {
        val settings = settingsPreferences?.settingsState?.value
        if (recycleBinManager != null && settings != null && settings.isRecycleBinActive) {
            val result = recycleBinManager.moveToTrash(items, settings.recycleBinRetentionDays)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingTrashRollbackIds = result.pendingRollbackEntryIds
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_backed_up_to_bin,
                    result.backedUpCount
                )
            } else {
                pendingTrashRollbackIds = emptyList()
                statusMessageFlow.value = UiText.PluralResource(
                    R.plurals.gallery_status_moved_to_bin,
                    result.backedUpCount
                )
            }
        } else {
            pendingTrashRollbackIds = emptyList()
            val result = fileTransferManager?.deleteItems(items) ?: fileOperations.deleteItems(items)
            isTransferringFlow.value = false
            repository.refresh()
            if (result.pendingDeleteIntentSender != null) {
                pendingDeleteSenderFlow.value = result.pendingDeleteIntentSender
            } else {
                statusMessageFlow.value = if (result.failedHiddenFiles.isNotEmpty()) {
                    UiText.PluralResource(
                        R.plurals.gallery_status_deleted_with_failures,
                        result.deletedDirectlyCount,
                        result.deletedDirectlyCount,
                        result.failedHiddenFiles.size
                    )
                } else {
                    UiText.PluralResource(
                        R.plurals.gallery_status_deleted_items,
                        result.deletedDirectlyCount
                    )
                }
            }
        }
    }

    suspend fun onSystemDeleteCompleted(confirmed: Boolean) {
        val rollbackIds = pendingTrashRollbackIds
        pendingTrashRollbackIds = emptyList()
        pendingDeleteSenderFlow.value = null
        fileTransferManager?.completePendingMoveMigrations(confirmed)
        if (!confirmed && rollbackIds.isNotEmpty() && recycleBinManager != null) {
            recycleBinManager.rollbackPendingTrash(rollbackIds)
        }
        repository.refresh()
        statusMessageFlow.value = UiText.StringResource(
            if (confirmed) R.string.folder_status_originals_removed else R.string.folder_status_deletion_cancelled
        )
    }
}
