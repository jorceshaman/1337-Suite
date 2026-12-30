package com.danielsapps.suite1337.ui.gallery

import android.content.Context
import android.content.IntentSender
import com.danielsapps.suite1337.R
import com.danielsapps.suite1337.core.ai.local.AutoTagWorkScheduler
import com.danielsapps.suite1337.core.ai.providers.AiExecutionTarget
import com.danielsapps.suite1337.core.ai.providers.AiVisionAndCloudCoordinator
import com.danielsapps.suite1337.core.ai.quota.CloudQuotaPreflightResult
import com.danielsapps.suite1337.core.gallery.FileTransferManager
import com.danielsapps.suite1337.core.gallery.GalleryFileOperations
import com.danielsapps.suite1337.core.gallery.GalleryMediaItem
import com.danielsapps.suite1337.core.gallery.MediaStoreRepository
import com.danielsapps.suite1337.core.gallery.RecycleBinManager
import com.danielsapps.suite1337.core.gallery.TransferDestination
import com.danielsapps.suite1337.core.settings.AppSettingsPreferences
import com.danielsapps.suite1337.core.ui.UiText
import com.danielsapps.suite1337.ui.ai.vision.QuotaBlockPromptState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Copy / move / delete / AI-tagging helpers extracted from [FolderDetailViewModel]. */
internal class FolderDetailFileAndAiOps(
    private val bucketId: String,
    private val folderName: String,
    private val repository: MediaStoreRepository,
    private val fileOperations: GalleryFileOperations,
    private val fileTransferManager: FileTransferManager?,
    private val recycleBinManager: RecycleBinManager?,
    private val settingsPreferences: AppSettingsPreferences?,
    private val appContext: Context?,
    private val aiCoordinator: AiVisionAndCloudCoordinator?,
    private val isTransferringFlow: MutableStateFlow<Boolean>,
    private val statusMessageFlow: MutableStateFlow<UiText?>,
    private val pendingDeleteSenderFlow: MutableStateFlow<IntentSender?>,
    private val cloudPreFlightFlow: MutableStateFlow<CloudBatchPreFlightState?>,
    private val quotaBlockFlow: MutableStateFlow<QuotaBlockPromptState?>,
    private val onRefreshLanAlbum: suspend () -> Unit
) {
    private var pendingTrashRollbackIds: List<String> = emptyList()

    private suspend fun refreshAll() {
        repository.refresh()
        onRefreshLanAlbum()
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
        refreshAll()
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
        refreshAll()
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
        refreshAll()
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
        refreshAll()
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

    suspend fun deleteItems(items: List<GalleryMediaItem>) {
        isTransferringFlow.value = true
        val settings = settingsPreferences?.settingsState?.value
        if (recycleBinManager != null && settings != null && settings.isRecycleBinActive) {
            val result = recycleBinManager.moveToTrash(items, settings.recycleBinRetentionDays)
            isTransferringFlow.value = false
            refreshAll()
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
            refreshAll()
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
        refreshAll()
        statusMessageFlow.value = UiText.StringResource(
            if (confirmed) R.string.folder_status_originals_removed else R.string.folder_status_deletion_cancelled
        )
    }

    fun enqueueAutoTagFolder(isInstalled: Boolean) {
        val ctx = appContext ?: return
        if (!isInstalled) {
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_tagger_model_required)
            return
        }
        AutoTagWorkScheduler.enqueueFolderAutoTag(ctx, bucketId, folderName)
        statusMessageFlow.value = UiText.StringResource(R.string.folder_status_auto_tag_started, folderName)
    }

    suspend fun requestAutoTagWithAiTarget(
        target: AiExecutionTarget,
        isAutoTaggerInstalled: Boolean,
        items: List<GalleryMediaItem>
    ) {
        val ctx = appContext ?: return
        if (target == AiExecutionTarget.ON_DEVICE) {
            enqueueAutoTagFolder(isAutoTaggerInstalled)
            return
        }
        val coord = aiCoordinator ?: return
        if (!target.isExternalCloud) {
            AutoTagWorkScheduler.enqueueFolderAutoTag(ctx, bucketId, folderName, executionTargetId = target.id)
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_vision_running, target.label)
            return
        }
        val photos = items.filter { !it.isVideo && !it.isAudio }
        val protectedIds = settingsPreferences?.settingsFlow?.first()?.protectedBucketIds.orEmpty()
        val skipped = photos.count { item ->
            coord.privacyGuard.isProtectedMediaLocation(item.uri.toString(), item.bucketId, protectedIds)
        }
        val eligibleCount = (photos.size - skipped).coerceAtLeast(0)
        if (eligibleCount == 0) {
            statusMessageFlow.value = UiText.StringResource(R.string.folder_status_vision_blocked_nomedia, folderName)
            return
        }
        when (val check = coord.preflightTarget(target, eligibleCount, strictBatchCheck = true)) {
            is CloudQuotaPreflightResult.Blocked -> quotaBlockFlow.value = QuotaBlockPromptState(
                serviceId = check.serviceId,
                reason = check.reason,
                capMetric = check.metric.label,
                usedValue = check.used,
                capValue = check.cap
            )
            is CloudQuotaPreflightResult.Allowed -> cloudPreFlightFlow.value = CloudBatchPreFlightState(
                target = target,
                plannedCount = eligibleCount,
                skippedProtectedCount = skipped,
                ledgerSummary = check.summary
            )
            null -> Unit
        }
    }

    fun confirmCloudBatchPreFlight() {
        val ctx = appContext ?: return
        val pending = cloudPreFlightFlow.value ?: return
        cloudPreFlightFlow.value = null
        AutoTagWorkScheduler.enqueueFolderAutoTag(ctx, bucketId, folderName, executionTargetId = pending.target.id)
        statusMessageFlow.value = UiText.PluralResource(
            R.plurals.folder_status_cloud_queued,
            pending.plannedCount,
            pending.plannedCount,
            pending.target.label
        )
    }
}
